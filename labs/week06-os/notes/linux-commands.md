# W6 排查命令记录

> 规则：每条命令先贴真实输出，再用一句话写「这说明什么」。不要只贴命令不贴结果。

## 0. 环境

- 日期：2026-11-24
- 机器 / 系统：macOS（darwin 26.6.2，Apple Silicon）；`ss`、`strace`、`ps -o nlwp` 这些 Linux 专属命令不可用，已注明替代方案
- JDK：OpenJDK 21.0.13.0.2（Homebrew）
- 服务端：`BlockingEchoServer`（19010，8 worker）/ `NioEchoServer`（19011）
- 并发客户端数：10（长驻）、100（短连接、每条保持 2s 两种）
- 复现方式：`bash smoke-test.sh`（功能 + 线程 + fd + 边界场景）

## 1. 线程数对比

### 阻塞版

```bash
jps -l | grep BlockingEchoServer
jcmd <pid> Thread.print | grep -c 'echo-worker-'
jcmd <pid> Thread.print | grep '^"' | wc -l
```

输出：

```text
$ jps -l | grep BlockingEchoServer
21233 BlockingEchoServer
$ jcmd 21233 Thread.print | grep -c 'echo-worker-'
8
$ jcmd 21233 Thread.print | grep '^"' | wc -l
      26
```

说明：

- `echo-worker-*` 数量：8（空载 0，来连接才创建，上限由 `newFixedThreadPool(8)` 决定）
- 总线程数：空载 18 → 10 连接 26（= 18 + 8）
- 连接数变化时线程数是否变化：前 8 条连接会各占一个 worker；第 9 条起不再涨，连接被 accept 后进线程池队列；100 条连接时仍是 26

### NIO 版

```bash
jps -l | grep NioEchoServer
jcmd <pid> Thread.print | grep -c 'echo-worker-'
jcmd <pid> Thread.print | grep '^"' | wc -l
```

输出：

```text
$ jps -l | grep NioEchoServer
921 NioEchoServer
$ jcmd 921 Thread.print | grep -c 'echo-worker-'
0
$ jcmd 921 Thread.print | grep '^"' | wc -l
      18
```

说明：

- `echo-worker-*` 数量：0
- 总线程数：空载 18 / 10 连接 18 / 100 连接 18
- 10 连接 / 100 连接时的差异：没有差异，线程数完全不随连接数增长

两边「卡在哪里」也值得看（服务端空闲、只有 1 条连接在等数据时）：

```text
# NioEchoServer
"main" #1 ... runnable
   java.lang.Thread.State: RUNNABLE
        at sun.nio.ch.KQueue.poll(java.base@21.0.13.0.2/Native Method)
        at sun.nio.ch.KQueueSelectorImpl.doSelect(KQueueSelectorImpl.java:125)
        at sun.nio.ch.SelectorImpl.lockAndDoSelect(SelectorImpl.java:130)

# BlockingEchoServer
"main" #1 ... runnable
   java.lang.Thread.State: RUNNABLE
        at sun.nio.ch.Net.accept(java.base@21.0.13.0.2/Native Method)
        at sun.nio.ch.ServerSocket.implAccept(ServerSocket.java:698)

"echo-worker-1" #20 ... runnable
   java.lang.Thread.State: RUNNABLE
        at sun.nio.ch.SocketDispatcher.read0(java.base@21.0.13.0.2/Native Method)
        at sun.nio.ch.NioSocketImpl.read(NioSocketImpl.java:346)
```

说明：NIO 只有一个线程卡在 `KQueue.poll`（macOS 上的 `epoll_wait` 等价物），阻塞版是 main 卡 `accept` + 8 个 worker 各卡一个 `read`。
另外注意：JDK 把 native 阻塞调用显示成 `RUNNABLE`，不代表它在消耗 CPU——判断要看调用栈最后一行是不是 `poll` / `read0` / `accept`。

## 2. 文件描述符

```bash
lsof -p <pid> | wc -l
lsof -p <pid> | grep -E 'TCP|IPv4|IPv6'
```

输出（NIO 版，10 个连接保持期间）：

```text
$ lsof -p 921 | wc -l
      38
$ lsof -p 921 | grep TCP
java 921 ... 8u  IPv6 ... TCP localhost:19011 (LISTEN)
java 921 ... 10u IPv6 ... TCP localhost:19011->localhost:53690 (ESTABLISHED)
java 921 ... 11u IPv6 ... TCP localhost:19011->localhost:53691 (ESTABLISHED)
...（共 10 行 ESTABLISHED，fd 10u~19u）
```

三个时间点：

| 时间点 | 阻塞版 fd | NIO fd | 监听的 socket | 已连接 socket |
|---|---|---|---|---|
| 刚启动 | 25 | 28 | 1 | 0 |
| 10 个连接中 | 35 | 38 | 1 | 10 |
| 全部关闭后 | 25 | 28 | 1 | 0 |

说明：

- 两边都是「每连接恰好 +1 个 fd」，关闭后精确回落，没有泄漏。
- NIO 的基线比阻塞版多 3 个：`Selector` 自己要用 kqueue + 唤醒管道等 fd，不是连接泄漏。
- `lsof` 总行数包含 cwd、jar、dylib 等，不同次运行会浮动 ±1~3（有一次 NIO 基线是 27）。所以判断泄漏要看「10 连接与基线的差值」和「关闭后是否回到基线」，不要死盯绝对值。

## 3. 连接状态

```bash
ss -s
ss -tan state established | wc -l
ss -tan state time-wait | wc -l
```

macOS 没有 `ss`，用：

```bash
netstat -an | grep 19011 | awk '{print $6}' | sort | uniq -c
```

输出（10 个客户端跑完、服务端仍存活）：

```text
   1 LISTEN
  10 TIME_WAIT
```

100 个连接保持期间：

```text
$ netstat -an | grep 19011 | grep -c ESTABLISHED
     200
```

说明：

- `ESTAB 200` = 服务端 100 + 客户端 100：同一台机器上两端都算一条连接，不是服务端开了 200 个。
- `TIME_WAIT` 都是「本地临时端口 → 127.0.0.1.19011」，即**客户端主动关闭**产生的；服务端 fd 这时已经释放，所以 TIME_WAIT 多不代表服务端泄漏。
- CLOSE_WAIT 为 0。如果 CLOSE_WAIT 一路上涨，才是应用收到 FIN 却没 `close()`——本实验用 `key.cancel()` + `channel.close()` 堵住了这条路径，日志里 10 条 `client closed` 与 10 条 `client connected` 一一对应。
- 本机的 TIME_WAIT 是之前 100 并发测试留下的（客户端侧端口），一两分钟后自己消失。

## 4. 内存

```bash
ps -o pid,nlwp,rss,vsz,cmd -p <pid>
```

macOS 的 `ps` 没有 `nlwp` 列，线程数用 `jcmd <pid> Thread.print | grep -c '^"'`；`rss` / `vsz` 单位是 KB。

输出：

```text
# BlockingEchoServer
空载    18 线程   rss 33856   vsz 441307728
10 连接 26 线程   rss 39200   vsz 441323936

# NioEchoServer
空载    18 线程   rss 35696   vsz 441315904
10 连接 18 线程   rss 36672   vsz 441315344
```

说明：

- VSZ：阻塞版 10 连接增加 **15.8 MB**（8 个线程栈，每个约 2 MB），NIO 基本为 0（空闲时每连接 8 KB 读缓冲；积压上限 8 MiB）。
- RSS：**这个指标不能用来下结论**。同一台机器上另一次测量，NIO 从 46.0 MB 掉到 24.9 MB、阻塞版从 45.7 MB 掉到 40.5 MB，波动比两者差异还大（GC、JIT、共享内存统计都会影响）。
- VSZ 里那 441 GB 是 macOS 把共享缓存等大块虚拟地址都算进来，绝对值没意义，只看增量。
- 和 `-Xmx` 的差异来自：Metaspace、code cache、线程栈、direct buffer、JVM 自身（解释器/GC 结构），RSS 不等于堆。

## 5. 系统调用（Linux，可选）

```bash
strace -f -c -p <pid>
```

输出：

```text
未做
```

说明：macOS 没有 `strace`，替代品 `dtruss` 需要关闭 SIP 或用 root，本机没开。如果要看 `epoll_wait` 调用次数和占比，需要在 Linux 上跑同一份 `NioEchoServer`：
预期是 `epoll_wait` 次数 ≈ 事件轮数 + 空闲超时次数，`read`/`write` 次数与数据块数同阶，并且非阻塞 socket 上会出现 `EAGAIN`（LT 下没读完的数据下一轮还会报；本实现每次事件最多读 4 轮，所以 `EAGAIN` 会比「只读一轮」的版本少）。

## 6. 结论

1. 同样 10 个连接，线程数差 8：阻塞版 26（18 + 8 worker），NIO 18（0 worker）；连接涨到 100，NIO 还是 18。
2. NIO 省下的是「每连接一个线程」的栈和调度成本（内存 + 上下文切换），不是 CPU 总量——字节还是得一个核去搬。
   100 个长连接（每条保持 2s）的差距很直观：阻塞版 26.1s（分 13 批排队），NIO 2.0s。
3. 单线程 NIO 的瓶颈会先出现在「单次事件的处理时间」：某个连接数据量大、或者业务里有一次慢调用，所有连接跟着等。
4. 业务要查数据库时，selector 线程只做 IO 编解码；查询丢给独立业务线程池 + DB 连接池，结果进队列，再回到 selector 线程写出去。
5. 最反直觉的一点：阻塞版跑 100 个短连接（发一行就关）只要 0.1s、100/100 正确，并不慢。
   「线程数不随连接增长」不等于「更快」，真正的差别在连接长驻、或对端慢慢不发数据的时候。

## 7. 本周必须能回答的 5 个问题

1. **8 个 worker 的服务器，第 9 个连接到底在等什么？**
   等线程池里有人空出来。连接已经被 `accept()` 拿走、fd 也已经占住（所以 fd 照涨），但 `pool.execute` 把任务放进了
   `newFixedThreadPool` 的无界队列，没有空闲 worker 就不会有人去跑它的 `readLine()`。
   只要前 8 个连接不收尾，第 9 个连接就一条字节也处理不了——它没坏，只是没轮到。

2. **`epoll_wait` 在等什么、谁唤醒它、醒来后为什么只读那几个 fd？**
   - 等：它注册过的那批 fd 上的事件（新连接、可读、可写），没事件时线程睡眠，不占 CPU。
   - 谁唤醒：内核。网卡收到数据、发送缓冲腾空、三次握手完成时，内核把对应 fd 放进就绪队列并唤醒等待者。
   - 为什么只读那几个：`epoll_wait` 返回的是「就绪队列」，不是「全部注册的 fd」。Java 里就是 `selector.selectedKeys()`。
   macOS 上用 kqueue 实现同一套语义（jstack 里是 `KQueue.poll`）。

3. **LT 和 ET 的区别，ET 为什么必须读到 EAGAIN？**
   - LT（默认）：只要 fd 还有没读完的数据，每次等待都会再报一次，所以读不完也不会丢事件。
   - ET（`EPOLLET`，kqueue 里是 `EV_CLEAR`）：只在「状态变化」的那一下报一次，之后不再提醒。
   - ET 下如果只读了一次就回去等，内核里剩下的数据没有新的边沿，就再也不会通知 → 连接假死。
     所以 ET 必须循环读到返回 `EAGAIN`（Java 里是非阻塞 `read()` 返回 0 / `-1` 两种情况要分清），一次把内核缓冲抽干。
   - 本实现用的是 Java 的 LT 语义，所以每次事件只读一轮也安全；但换成 Netty 那种 ET/边沿模型，`readReady` 的循环就得跑到读不出来为止。

4. **为什么 epoll 管不了普通文件？**
   epoll 依赖「文件有就绪回调、能在数据可用时唤醒等待者」。socket 和 pipe 有（网卡中断/写端写入时触发）；
   普通文件的读写走 page cache，永远「就绪」，内核没有也就没有就绪通知机制，`epoll_ctl` 对普通文件直接返回 `EPERM`。
   对磁盘文件，要快就靠 page cache，要异步就用 AIO / io_uring，而不是 epoll。

5. **NIO 省掉的是 CPU 还是内存？业务里一次阻塞查询为什么会卡死整个 selector？**
   省的是**内存和调度**：每连接 1 MB 栈、每线程的内核结构与上下文切换都没了；CPU 总量不会减少，单线程反而更容易打满一个核。
   阻塞查询（比如 JDBC）会占住 selector 线程：这段时间里 `select()` 不返回，已经就绪的其他 fd 一个也处理不了，
   所以所有连接一起卡——这也是 README 里「NIO 版要查库必须把查询丢到业务线程池」的原因。
