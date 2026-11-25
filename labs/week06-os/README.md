# Week 06：操作系统与 IO 模型实验室

从 W5 的「一连接一线程」走到「一个线程管理多个连接」：

- 对照组：`BlockingEchoServer`（阻塞 IO + 固定线程池）
- 实验组：`NioEchoServer`（Selector 单线程，需要你实现）
- 测量：用 `jstack` / `lsof` / `ss` 证明线程数和 fd 的变化

讲义见 [`docs/week-06.md`](../../docs/week-06.md)。先读第 6、7、9、11 节，再动手。

## 目录

```text
labs/week06-os/
├── src/
│   ├── BlockingEchoServer.java   # 对照组：阻塞 IO + 8 个 worker
│   ├── EchoClient.java           # 按行发送的客户端，两个服务端共用
│   └── NioEchoServer.java        # 实验组：1 线程 + 1 Selector
├── notes/
│   └── linux-commands.md         # 实测输出和解释
├── smoke-test.sh                 # 功能 + 线程数 + fd 回收 + 边界场景
└── README.md
```

## 编译与运行

```bash
cd outputs/pagehub/labs/week06-os
source ../../scripts/java-env.sh
mkdir -p out
javac -encoding UTF-8 -d out src/*.java
```

### 0. 一键冒烟（推荐先跑这个）

```bash
bash smoke-test.sh
```

它会自己起 `NioEchoServer`，依次验证：10 并发不串包 → 10 连接时线程数/fd → 100 并发线程数不变 →
4MB 先写后读（半写）、逐字节发（半包）、`shutdown(SHUT_WR)` 半关闭、RST 强关 → 全部关闭后 fd 回落。
需要 `jcmd` / `lsof`；100 并发和边界场景用 `python3`，没有就跳过那一段。

### 1. 先跑阻塞版

```bash
# 终端 1
java -cp out BlockingEchoServer 19010 8
```

```bash
# 终端 2：10 个并发客户端
for i in $(seq 1 10); do
  (printf 'block-%s\n' "$i" | java -cp out EchoClient 127.0.0.1 19010 > /tmp/w6-block-$i.out) &
done
wait
cat /tmp/w6-block-*.out
```

期望 10 行 `block-1` 到 `block-10`，没有串包。

### 2. 写 NIO 版

要求：

1. 只用一个线程 + 一个 `Selector`；
2. 监听 `127.0.0.1:19011`（端口可通过参数覆盖）；
3. 支持多个客户端并发，按字节原样回显（客户端仍按行读）；
4. 正确处理半包、半写、对端关闭、异常；
5. 不在 selector 线程里做任何阻塞操作。

卡住时看讲义 11.3 的参考实现，但建议先自己写一版，再对照。

### 2.1 `NioEchoServer` 的实现要点

5 条要求分别落在这些位置（都在 `src/NioEchoServer.java`）：

| 要求 | 做法 |
|---|---|
| 1 线程 + 1 Selector | `main` 里只有 `selector.select()` 会阻塞，其余全是非阻塞调用 |
| 半包 | 每连接一个 `ClientState`：复用 8KB 读缓冲，读到的字节拷进**这条连接自己的** `pending` 队列；连接之间零共享，所以不会串包 |
| 半写 | `pending` 是 `ArrayDeque<ByteBuffer>`：`write()` 只写一半时队头不动，下次从队头继续；只有积压时才 `interestOps |= OP_WRITE`，写完立刻摘掉，避免 selector 空转 |
| 对端关闭 / 异常 | `read() == -1` 且队列已清空才 `close(key)`；`IOException` 只关当前 key。`close()` 里固定顺序 `key.cancel()` → `channel.close()` |
| 不阻塞 selector | `accept` 循环到 `null`、每次事件最多读写 4 轮（`MAX_IO_ROUNDS`），其余时间回 `select()` 等下次就绪 |

两个在参考实现上额外补的点，都能在验收时被问出来：

- **半关闭不丢数据**：客户端 `shutdown(SHUT_WR)` 后服务端会先收到 `-1`，但队列里可能还有没写完的回显。
  所以先摘掉 `OP_READ` 继续写，队列空了才关连接。
- **单连接积压有安全阀**：待发送超过 8MiB（`-Dpagehub.maxPendingBytes` 可调）就暂停读，
  把压力交还给 TCP 窗口。默认值足够「一次写 4MB 再读」这种客户端，又不会让慢客户端把堆吃光。

### 3. 跑 NIO 版

```bash
# 终端 1
java -cp out NioEchoServer 19011

# 终端 2
for i in $(seq 1 10); do
  (printf 'nio-%s\n' "$i" | java -cp out EchoClient 127.0.0.1 19011 > /tmp/w6-nio-$i.out) &
done
wait
cat /tmp/w6-nio-*.out
```

期望 10 行 `nio-1` 到 `nio-10`。

## 必做测量

### 线程数

```bash
jps -l | grep -E 'BlockingEchoServer|NioEchoServer'
jcmd <pid> Thread.print | grep -c 'echo-worker-'   # 阻塞版期望 8，NIO 期望 0
jcmd <pid> Thread.print | grep '^"' | wc -l
```

Linux 还可以：

```bash
ps -o pid,nlwp,rss,vsz,cmd -p <pid>
```

macOS：

```bash
ps -M <pid> | wc -l
```

### fd 数

```bash
lsof -p <pid> | wc -l
lsof -p <pid> | grep -E 'TCP|IPv4|IPv6'
```

记录：启动后、10 个连接期间、全部关闭后，三个时间点。

### 连接状态

```bash
ss -s
ss -tan state established
ss -tan state time-wait
# macOS 没有 ss 时
netstat -an | grep -E 'ESTABLISHED|TIME_WAIT' | wc -l
```

### 可选：系统调用

Linux：

```bash
strace -f -c -p <pid>
```

macOS 没有 `strace`，可以跳过，或用 `sudo dtruss -c -p <pid>`。

## 对比表（实测填写）

环境：JDK 21.0.13 / macOS（darwin 26.6.2），两个服务端都用 `-cp out` 默认参数启动，无额外 JVM 调优。

| 指标 | BlockingEchoServer（8 worker） | NioEchoServer |
|---|---|---|
| 业务线程数（10 连接） | 8 个 `echo-worker-*` + 1 个 accept | 0（只有 1 个 main 跑 selector） |
| Java 总线程数（空载 / 10 连接 / 100 连接） | 18 / 26 / 26 | 18 / 18 / 18 |
| 虚拟内存增量（10 连接时） | +15.8 MB（8 个线程栈，每个工具实测约 2 MB） | ≈ 0（空闲时每连接 8 KB 读缓冲；积压上限 8 MiB） |
| 常驻内存 RSS（空载 / 10 连接） | 33.9 / 39.2 MB（另一次 45.7 / 40.5 MB） | 35.7 / 36.7 MB（另一次 46.0 / 24.9 MB） |
| fd 数（空载 / 10 连接 / 关闭后） | 25 / 35 / 25 | 28 / 38 / 28 |
| 代码行数（总行 / 非空非注释） | 89 / 66 | 230 / 153 |
| 10 并发是否串包 | 否，10/10 正确 | 否，10/10 正确 |
| 100 并发短连接（发一行就关） | 100/100，0.1s，26 线程 | 100/100，1s 内，18 线程 |
| 100 个长连接（每条保持 2s） | 100/100，**26.1s**（排队），26 线程 | 100/100，**2.0s**，18 线程 |
| 主要瓶颈 | worker 数量；一条连接阻塞一个线程 | 单核 CPU；任何阻塞调用都会卡住所有连接 |

两点容易被误读：

1. **阻塞版在 100 并发短连接下并不慢**：每个请求几毫秒就结束，8 个 worker 快速轮转就够。
   只有连接**长驻**（上表每条保持 2s）时排队才暴露出来：100 条连接要分 13 批，26.1s 才跑完。
2. **NIO 的 fd 基线比阻塞版多 3 个**：`Selector` 本身要占 kqueue 和唤醒管道等 fd，
   这不是连接泄漏；连接部分两边完全一样，都是每连接 1 个 fd。

## 参考结果（用讲义 11.3 实现实测）

环境：JDK 21 / macOS。数字会因 JDK 版本和 JVM 参数略有差异，重点看「是否随连接数增长」。

| 场景 | BlockingEchoServer | NioEchoServer |
|---|---|---|
| 10 个客户端保持连接 | 26 个 Java 线程（基础 18 + 8 worker） | 18 个 Java 线程 |
| 100 个并发客户端 | 未测 | 18 个 Java 线程，100/100 回显正确 |
| `echo-worker-*` | 8 | 0 |

`BlockingEchoServer` 的 10 并发已验证 10/10 回显正确；NIO 参考实现的 10 并发和 100 并发也都验证过。
你自己的实现只要做到「线程数不随连接数增长」，数字差几个都正常。

## 验收标准

- [x] 两种服务端都能处理 10 个并发客户端，回显正确（各 10/10，见 `smoke-test.sh`）
- [x] `jstack` 能看到阻塞版有 8 个 `echo-worker-*`，NIO 版没有（26 vs 18 线程）
- [x] 100 个并发客户端时，NIO 版线程数不增长（短连接、2s 长连接都是 18）
- [x] 客户端关闭后，NIO 版 fd 回落到监听 socket + 标准 fd（38 → 28，CLOSE_WAIT 为 0）
- [x] 能解释 `Selector` 为什么不会「一个连接卡住所有人」（`notes` 第 7 节第 2 问）
- [x] 能说出 LT 和 ET 的区别，以及 ET 为什么必须读到 `EAGAIN`（第 3 问）
- [x] 能解释为什么 epoll 不能监听普通文件（第 4 问）
- [x] `notes/linux-commands.md` 里有真实输出和解释

## 已知限制（可以故意保留）

1. 单线程 NIO 只做回显；如果加业务计算（查库、读大文件），会阻塞所有连接——这是它和「一连接一线程」的等价代价，只是把阻塞点从线程挪到了事件循环。
2. 没有连接数上限、没有空闲连接超时、没有优雅停机（`kill` 时直接断，不回 `FIN` 握手）。
3. 单连接待发送队列有 8MiB 安全阀（见 2.1），超过就暂停读；不是严格意义上的内存上限，
   但慢客户端最多把每条连接撑到 8MiB，不会再无限增长。
4. 回显按字节原样返回，不解析行边界；要做「按行处理」得在 `ClientState` 里自己切分，并在半行时保留剩余字节。
5. 没有处理 `OP_CONNECT`（客户端非阻塞连接），本实验只做服务端。
6. 没有 TLS、没有 HTTP，W8 再往上加协议。

## 下一步

W7 进入 MySQL：B+ 树索引、事务、MVCC。W6 的 page cache、fd、IO 模型会在那里反复出现。
