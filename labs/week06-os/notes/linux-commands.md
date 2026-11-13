# W6 排查命令记录

> 规则：每条命令先贴真实输出，再用一句话写「这说明什么」。不要只贴命令不贴结果。

## 0. 环境

- 日期：
- 机器 / 系统：
- JDK：
- 服务端：`BlockingEchoServer` / `NioEchoServer`
- 并发客户端数：

## 1. 线程数对比

### 阻塞版

```bash
jps -l | grep BlockingEchoServer
jcmd <pid> Thread.print | grep -c 'echo-worker-'
jcmd <pid> Thread.print | grep '^"' | wc -l
```

输出：

```text
（粘贴）
```

说明：

- `echo-worker-*` 数量：
- 总线程数：
- 连接数变化时线程数是否变化：

### NIO 版

```bash
jps -l | grep NioEchoServer
jcmd <pid> Thread.print | grep -c 'echo-worker-'
jcmd <pid> Thread.print | grep '^"' | wc -l
```

输出：

```text
（粘贴）
```

说明：

- `echo-worker-*` 数量：
- 总线程数：
- 10 连接 / 100 连接时的差异：

## 2. 文件描述符

```bash
lsof -p <pid> | wc -l
lsof -p <pid> | grep -E 'TCP|IPv4|IPv6'
```

三个时间点：

| 时间点 | fd 总数 | 监听的 socket | 已连接 socket |
|---|---|---|---|
| 刚启动 |  |  |  |
| 10 个连接中 |  |  |  |
| 全部关闭后 |  |  |  |

说明：

## 3. 连接状态

```bash
ss -s
ss -tan state established | wc -l
ss -tan state time-wait | wc -l
```

输出：

```text
（粘贴）
```

说明：

- ESTAB 数量是否符合预期：
- TIME_WAIT 是谁产生的（客户端还是服务端）：
- 有没有 CLOSE_WAIT（有的话通常是应用没 close）：

## 4. 内存

```bash
ps -o pid,nlwp,rss,vsz,cmd -p <pid>
```

输出：

```text
（粘贴）
```

说明：

- RSS：
- VSZ：
- 线程数：
- 和 `-Xmx` 的差异可能来自哪里（Metaspace / 线程栈 / Direct Memory）：

## 5. 系统调用（Linux，可选）

```bash
strace -f -c -p <pid>
```

输出：

```text
（粘贴）
```

说明：

- `read` / `write` 次数：
- `epoll_wait` 次数：
- 有没有大量 `EAGAIN`：
- 哪个系统调用占比最高：

> macOS 没有 `strace`，这一节可以写「未做，原因：macOS 使用 dtruss，受 SIP 限制」。

## 6. 结论

用 3~5 句话回答：

1. 同样 10 个连接，两种方案的线程数差多少？
2. NIO 省下来的主要是什么资源？
3. 单线程 NIO 的瓶颈会先出现在哪里？
4. 如果业务里要查数据库，NIO 版应该怎么改？
5. 这次实验最反直觉的一个现象是什么？
