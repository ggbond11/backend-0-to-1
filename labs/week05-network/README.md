# Week 05：网络基础实验室

从单机 CLI 走到网络世界的第一步：用 `ServerSocket` / `Socket` 写一个 TCP Echo 服务，
把「三次握手之后，字节是怎么流进来的」摸一遍。讲义见 `docs/week-05.md` 第 10 节。

## 目录

```text
labs/week05-network/
├── src/
│   ├── TcpEchoServer.java   # 监听 127.0.0.1:9000，收一行回一行
│   └── TcpEchoClient.java   # 标准输入读一行 → 发一行 → 收一行
├── notes/
│   └── curl-v-notes.md      # 任务 2：curl -v 逐行对照 + 404/HEAD/连接失败对照
├── smoke-test.sh            # 单发 + 3 并发自动验证
└── README.md
```

## 运行

```bash
cd outputs/pagehub/labs/week05-network
source ../../scripts/java-env.sh
mkdir -p out
javac -encoding UTF-8 -d out src/*.java

# 终端 1
java -cp out TcpEchoServer 9000

# 终端 2
java -cp out TcpEchoClient 127.0.0.1 9000
```

在客户端输入 `ping` 回车：

```text
ping
```

服务端终端同时打印：

```text
Echo Server listening on 127.0.0.1:9000 (workers=8)
client connected: /127.0.0.1:51017, active=1
client closed: /127.0.0.1:51017, active=0
```

再开第二个、第三个客户端，`active` 会累加，各自关闭后回落。
客户端里 `Ctrl-D`（输入流结束）断开连接，服务端对应的工作线程随之结束。

服务端可选参数：`java -cp out TcpEchoServer <port> <workers>`，默认 `9000` / `8`。
客户端默认连接 `127.0.0.1:9000`，也可以只给一个参数改 host。

## 代码里值得注意的几处

| 位置 | 为什么这么写 |
|---|---|
| `new ServerSocket(port, 50, 127.0.0.1)` | `50` 是 backlog：已完成握手、还没被 `accept()` 取走的连接队列长度；只绑回环地址，避免把无认证服务暴露到局域网 |
| `Executors.newFixedThreadPool(workers)` | 「一个连接一个任务」跑得通，但线程数不能随连接数无限涨；这正是 W4 的线程池知识落地的地方 |
| 先取 `peer` 再交出 `socket` | `Socket` 关闭后 `getRemoteSocketAddress()` 返回 `null`，日志里会变成 `null`（踩过） |
| `new PrintWriter(out, true)` | autoFlush 不打开，客户端 `readLine()` 会一直等；注意 `true` 主要对 `println` / `printf` 生效 |
| `out.println(line)` | 补上 `\n`，对端的 `readLine()` 才有消息边界 |
| `try (socket; ...)` | 连接和它的读写流一起关，异常路径不泄漏 fd |
| `synchronized (logLock)` 包住「改 `active` + `println`」 | 只保证计数原子还不够：两步之间被切走，日志会倒序成 `2 → 0 → 1`，看起来像泄漏；同一把锁才能让最后一行稳定是 `active=0` |

日志里 `active` 用 `AtomicInteger` 记，是为了直观看到「连接数上去、关闭后回落」，不是业务需要。
`accept` 线程负责加、worker 线程负责减，本身就是多个写者；`AtomicInteger` 只保证计数正确，
保证不了打印顺序，所以加减和打印必须放进同一把 `logLock`。

## 验证

```bash
./smoke-test.sh
```

它做四件事：起一个后台服务端（端口 `19000`，避免和手跑的 `9000` 抢）→ 单个客户端发 `ping` 校验回显 →
三个客户端并发各发两行，校验没有串包 → 检查服务端日志里连接数 ≥ 4、`client closed` ≥ 4，且**最后一条** `active=0`。

最近一次结果：连续 5 次 `./smoke-test.sh` 全部通过，每次 `4` 次连接、`4` 次 `client closed`、最后一条 `active=0`；
额外用 10 个并发客户端各发一行，10/10 回显正确，0 个 `client error`。

手动观察连接状态：

```bash
lsof -iTCP:9000 -sTCP:LISTEN    # 谁在监听
lsof -iTCP:9000                 # 这条连接的两端
```

## 与讲义的差异

讲义 10.1 的示例回显是 `echo: ping`，本实验按任务要求改成**原样回显**，输出更干净、也更好断言。
想还原讲义效果，只改服务端一行：

```java
out.println("echo: " + line);
```

## 相关产出

| 文件 | 内容 |
|---|---|
| [`notes/curl-v-notes.md`](notes/curl-v-notes.md) | `curl -v` 逐行对照、404/HEAD 对比、`nc` 手写请求与「空行为什么必须」的反证实验 |
| [`../../docs/network-request-lifecycle.md`](../../docs/network-request-lifecycle.md) | 请求生命周期时序图、RTT 预算、两步 `curl -w` 实测、keep-alive vs 四次挥手、排查顺序 |

## 已知限制（故意保留）

1. 没有 `setSoTimeout`：客户端连上不说话，工作线程会一直阻塞在 `readLine()`。
2. 没有连接上限：线程池满了以后新连接只能在 backlog 里排队，超了才被拒。
3. 消息边界只有「换行符」一种，没有长度前缀或二进制模式。
4. 没有优雅停机：`Ctrl-C` 直接结束进程。
5. 只支持纯文本，没有 HTTP。W8 会在这一层上解析请求行、路由 `/feed`。

## 下一步（讲义 10.7）

- 给 `Socket` 加 `setSoTimeout(5000)`，观察超时后线程如何退出；
- 把「换行分隔」换成「4 字节长度前缀 + 内容」，理解二进制协议；
- 加 `/quit` 命令主动关连接；
- 用 `tcpdump` 抓一次本地回环流量，对照三次握手（`sudo tcpdump -i lo0 port 9000`）。
