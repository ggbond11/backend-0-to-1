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
│   ├── BlockingEchoServer.java   # 对照组，已提供
│   ├── EchoClient.java           # 按行发送的客户端，已提供
│   └── NioEchoServer.java        # 你要写的
├── notes/
│   └── linux-commands.md         # 边做边填真实输出
└── README.md
```

## 编译与运行

```bash
cd outputs/pagehub/labs/week06-os
source ../../scripts/java-env.sh
mkdir -p out
javac -encoding UTF-8 -d out src/*.java
```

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

## 对比表（做完填）

| 指标 | BlockingEchoServer | NioEchoServer |
|---|---|---|
| 业务线程数（10 连接） |  |  |
| Java 总线程数 |  |  |
| RSS |  |  |
| fd 数（10 连接） |  |  |
| 代码行数 |  |  |
| 10 并发是否串包 |  |  |
| 100 并发是否卡死 |  |  |
| 主要瓶颈 |  |  |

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

- [ ] 两种服务端都能处理 10 个并发客户端，回显正确
- [ ] `jstack` 能看到阻塞版有 8 个 `echo-worker-*`，NIO 版没有
- [ ] 100 个并发客户端时，NIO 版线程数不增长
- [ ] 客户端关闭后，NIO 版 fd 回落到监听 socket + 标准 fd
- [ ] 能解释 `Selector` 为什么不会「一个连接卡住所有人」
- [ ] 能说出 LT 和 ET 的区别，以及 ET 为什么必须读到 `EAGAIN`
- [ ] 能解释为什么 epoll 不能监听普通文件
- [ ] `notes/linux-commands.md` 里有真实输出和解释

## 已知限制（可以故意保留）

1. 单线程 NIO 只做回显；如果加业务计算，会阻塞所有连接。
2. 没有连接数上限、没有空闲连接超时、没有优雅停机。
3. 每连接缓冲区会随数据增长，理论上可以被慢客户端撑大（背压只做了一半）。
4. 没有处理 `OP_CONNECT`（客户端非阻塞连接），本实验只做服务端。
5. 没有 TLS、没有 HTTP，W8 再往上加协议。

## 下一步

W7 进入 MySQL：B+ 树索引、事务、MVCC。W6 的 page cache、fd、IO 模型会在那里反复出现。
