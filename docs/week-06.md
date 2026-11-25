# W6：操作系统与 IO 模型：为什么高并发不靠加线程

> 本周目标：把 W5 的「一连接一线程」拆开，理解进程、线程、内存、文件描述符、系统调用，掌握 5 种 IO 模型，并用 Java NIO 写一个单线程 Echo Server。  
> 产物：`labs/week06-os/` 的阻塞版 / NIO 版对照实验 + `notes/linux-commands.md` + 一张 IO 模型对比图。  
> 起点：W5 的 `TcpEchoServer`，固定线程池 + 阻塞 `readLine()`，8 个 worker 之外的第 9 个连接只能排队。  
> 本周不碰 MySQL，不写 Spring，也不要求读内核源码。目标是把「为什么」讲清楚，而不是背 `epoll` 的源码。

---

## 本周怎么用这份讲义

W6 的概念比 W5 更抽象。建议按「先建立模型 → 再做实验 → 最后用数据说话」拆成 5 天：

| 天 | 输入 | 动手 |
|---|---|---|
| 周一 | 进程/线程、上下文切换、Java 线程模型 | `jps`、`jstack` 看一个正在跑的 Java 进程 |
| 周二 | 虚拟内存、堆栈、page cache、OOM | `ps` / `free` / `jcmd` 看自己进程的内存 |
| 周三 | 文件描述符、系统调用、`strace` | `lsof -p`、`ls /proc/<pid>/fd`，数一次连接前后的 fd |
| 周四 | 5 种 IO 模型、select/poll/epoll、LT/ET | 画 IO 模型对比图，跑通阻塞版 Echo |
| 周五 | Java NIO、Reactor、零拷贝 | 写 NIO 版 Echo，10 个并发客户端 |
| 周六 | 对比与测量 | `jstack` 对比线程数，补 `notes/linux-commands.md` |
| 周日 | 输出 | 公众号 / 小红书提纲或成稿 |

只有 8 小时的话，走最小路径：

```text
第 2 节（进程/线程）
  + 第 3 节（内存，理解 RSS / page cache 即可）
  + 第 4 节（fd）
  + 第 6 节（5 种 IO 模型）
  + 第 7 节（epoll + LT/ET）
  + 第 10、11 节（两个 Echo 实验）
```

零拷贝、`strace`、惊群可以放到下周补，但 **NIO 实验必须自己写一遍**。看别人写 Tencent/Netty 的代码，和自己处理一次「只读了一半」「只写了一半」，是两种理解。

---

## 1. 为什么 W6 学操作系统

W5 结束时，我们的服务端长这样：

```java
ExecutorService pool = Executors.newFixedThreadPool(8);

while (true) {
    Socket socket = server.accept();
    pool.execute(() -> handle(socket));   // handle 里 readLine() 阻塞
}
```

8 个客户端时一切正常；第 9 个连接连上来，`accept()` 仍然会把它接住，但任务只能在队列里等——因为 8 个 worker 全卡在 `readLine()` 上。

这不是代码写错了，而是模型的上限：

- 一个连接占一个线程；
- 一个线程默认占约 1MB 栈（JVM `-Xss`，Linux pthread 默认 8MB 虚拟地址）；
- 线程切换要保存/恢复寄存器、污染 CPU 缓存；
- 1 万个连接就是 1 万个线程，光栈就是 10GB 虚拟内存，调度器也忙不过来。

于是有三个问题必须回答：

1. **线程到底贵在哪？** —— 第 2 节。
2. **一个线程怎么同时盯住几千个连接？** —— 第 6、7 节的 IO 多路复用。
3. **连接多了以后，内存和 fd 又是怎么被吃掉的？** —— 第 3、4 节。

W5 我们关注「字节怎么从 A 到 B」；W6 关注「操作系统怎么同时管理很多个 A 和 B」。

一句话：

> 网络编程的上半场是协议，下半场是操作系统。

---

## 2. 进程、线程与上下文切换

### 2.1 进程：资源隔离的单位

进程是操作系统分配资源的基本单位。一个进程拥有：

- 独立的虚拟地址空间；
- 独立的文件描述符表；
- 独立的信号处理、凭据、环境变量；
- 至少一个线程（主线程）。

进程之间默认不能直接读写对方内存。要共享，得走管道、共享内存、socket、文件等机制。

这种隔离的价值是「一个进程崩了，通常不影响另一个」。代价是通信和切换更贵。

### 2.2 线程：CPU 调度的单位

线程是操作系统调度的基本单位。同一进程内的线程共享：

- 地址空间（堆、全局变量、代码段）；
- 文件描述符表；
- 进程级资源（打开的文件、socket）。

每个线程独有：

- 程序计数器（PC）；
- 寄存器上下文；
- 栈（局部变量、调用链）；
- 线程本地存储（TLS）。

在 Linux 内核里，线程和进程都用 `task_struct` 表示，区别主要在创建时共享哪些资源（`clone()` 的 `CLONE_VM`、`CLONE_FILES` 等标志）。所以常听到一句话：**Linux 不区分进程和线程，只区分是否共享地址空间。**

### 2.3 上下文切换到底贵在哪

一次线程切换大致要做：

1. 保存当前线程的寄存器、PC、栈指针；
2. 更新调度器的运行队列；
3. 恢复下一个线程的寄存器；
4. 切换栈、地址空间（如果是不同进程）；
5. 可能刷新 TLB、污染 L1/L2 cache、影响分支预测。

直接成本通常是 **微秒级**（1~10µs，取决于 CPU 和是否跨核），看起来不多。但：

- 1 万个线程，每秒钟切换几万次，就是几十毫秒的纯开销；
- cache 被冲掉后，业务代码要重新预热，间接成本远高于寄存器保存；
- 线程栈本身占内存，10k × 1MB = 10GB 虚拟地址。

所以「多开线程」不是免费的。W4 学线程池，是为了复用线程；W6 学 IO 多路复用，是为了**减少需要同时存在的线程**。

### 2.4 Java 的两种线程

| | 平台线程（Platform Thread） | 虚拟线程（Virtual Thread，JDK 21+） |
|---|---|---|
| 映射 | 1 Java 线程 : 1 OS 线程 | M Java 虚拟线程 : N 载体线程 |
| 创建成本 | 较高，受 OS 限制 | 很低，可创建百万级 |
| 栈 | 固定大小（`-Xss`） | 按需增长，存在堆里 |
| 适合 | CPU 密集、需要线程本地状态 | 大量阻塞 IO |
| 不适合 | 数量极大 | CPU 密集、长时间 `synchronized` 阻塞（JDK 21 会 pin 住载体线程） |
| 池化 | 需要 | **不要池化**，用完即弃 |

虚拟线程的关键点是：当它执行 JVM 能感知的阻塞操作（`Socket.read`、`Selector.select`、`Thread.sleep`、`BlockingQueue.take` 等）时，JVM 会把虚拟线程从载体线程上卸载，载体线程去跑别的虚拟线程。所以「一个线程等 IO」不再等于「一个 OS 线程被占住」。文件 IO 这类 native 阻塞调用通常不会卸载，仍会占住载体线程。

但虚拟线程不是银弹：

- CPU 密集任务用它没有收益；
- JDK 21 里 `synchronized` 块中阻塞会 pin 住载体线程（JDK 24 的 JEP 491 才解决）；
- 它降低的是「线程内存 + 切换」成本，不改变「下游数据库连接池只有 20 个」这种资源上限。

W6 的实验仍然用平台线程 + NIO，因为要看清「一个线程怎么管理多个连接」；虚拟线程是另一条路线，W9 之后可以对比。

### 2.5 线程池该开多大

经验公式：

```text
CPU 密集型：N + 1
IO 密集型：N × (1 + 等待时间 / 计算时间)
```

其中 N 是 CPU 核数。比如 8 核，任务 90% 时间在等 IO：

```text
8 × (1 + 0.9 / 0.1) = 80
```

但这只是起点。真实系统还要考虑：

- 内存：80 个线程 × 1MB 栈，还是 80MB；
- 下游连接池：数据库只有 20 个连接，开 200 个线程也只会在池上排队；
- 尾延迟：线程太多会加剧切换和排队。

所以线程池大小不是背公式，而是「先算一个起点，再用压测和监控修正」。

---

## 3. 内存：虚拟内存、堆栈与 page cache

### 3.1 每个进程都以为自己独占内存

程序里打印一个指针，得到的是**虚拟地址**，不是物理内存地址。

```text
CPU 发出虚拟地址
   ↓
MMU 查页表（TLB 命中则跳过）
   ↓
物理地址
   ↓
内存 / page cache
```

每个进程有独立的页表，所以两个进程可以把同一个虚拟地址映射到不同物理页；也可以把同一个物理页映射到不同虚拟地址（共享内存、`mmap`）。

几个关键词：

- **页（page）**：通常 4KB，内存映射的最小单位；
- **页表**：虚拟页 → 物理页的映射，多级结构；
- **缺页异常（page fault）**：访问的页不在内存，触发内核加载；
- **TLB**：页表的 CPU 缓存，上下文切换可能失效。

### 3.2 进程内存布局

```text
高地址
┌─────────────────────────┐
│ 栈 stack（向下增长）      │  ← 每个线程一份
├─────────────────────────┤
│ 共享库 / mmap 区域        │  ← 文件映射、DirectByteBuffer
├─────────────────────────┤
│ 堆 heap（向上增长）       │  ← malloc / new
├─────────────────────────┤
│ BSS（未初始化全局变量）    │
│ Data（已初始化全局变量）   │
│ Text（代码）              │
└─────────────────────────┘
低地址
```

Java 进程还要在这个布局上叠加 JVM 自己的区域：

| 区域 | 存什么 | 相关参数 | 会不会 OOM |
|---|---|---|---|
| Java 堆 | 对象实例、数组 | `-Xms` / `-Xmx` | `OutOfMemoryError: Java heap space` |
| Metaspace | 类元数据、方法字节码 | `-XX:MaxMetaspaceSize` | `Metaspace` |
| Code Cache | JIT 编译后的机器码 | `-XX:ReservedCodeCacheSize` | `CodeCache` |
| 线程栈 | 每个线程的调用栈 | `-Xss` | `unable to create native thread` |
| Direct Memory | `DirectByteBuffer`、Netty 堆外内存 | `-XX:MaxDirectMemorySize` | `Direct buffer memory` |
| GC 自身 | 标记位、卡表等 | — | 计入 native memory |

一个常见误解：`-Xmx4g` 不代表进程只占 4GB。实际 RSS 可能是 5~7GB，因为还有 Metaspace、线程栈、Direct Memory、JIT code、JNI、GC 结构。

### 3.3 RSS 和 VSZ 不是一回事

```bash
ps -o pid,rss,vsz,nlwp,cmd -p <pid>
```

- **VSZ**：虚拟内存大小，包含已保留但未使用的地址空间；
- **RSS**：常驻物理内存，当前真正占用的 RAM；
- **NLWP**：线程数（Linux）。

Java 进程的 VSZ 经常几十 GB，不代表真的用了那么多物理内存；看 RSS 和容器限制更有意义。

### 3.4 page cache：读文件为什么第二次快

Linux 会把读过的文件页缓存在内存里，叫 page cache。

- 第一次读文件：磁盘 → page cache → 用户缓冲区；
- 第二次读同一文件：直接从 page cache → 用户缓冲区，不碰磁盘。

写文件也不是立刻落盘：先写进 page cache，标记为 dirty，由内核在合适时机刷盘。`fsync()` 强制刷盘。

```bash
free -m
#               total        used        free      shared  buff/cache   available
# Mem:           16384        6000        2000         300        8384        9800
```

`buff/cache` 不是「被浪费的内存」；内存不够时内核会回收干净的缓存页。看 `available` 比看 `free` 更准确。

这也是为什么数据库、Kafka、Nginx 都重度依赖 page cache：顺序读写接近内存速度，是因为大部分请求打到了缓存。

### 3.5 OOM 的几种典型形态

| 现象 | 原因 | 先看什么 |
|---|---|---|
| `OutOfMemoryError: Java heap space` | 堆里对象太多 / 泄漏 | `jcmd <pid> GC.heap_info`、heap dump |
| `OutOfMemoryError: Direct buffer memory` | 堆外内存超限 | `-XX:MaxDirectMemorySize`、Netty 泄漏检测 |
| `OutOfMemoryError: unable to create native thread` | 线程太多 / 栈太大 / 进程数限制 | `ulimit -u`、`-Xss`、线程数 |
| 进程直接消失，exit code 137 | 容器 cgroup 内存超限，被 OOM Killer 杀 | `dmesg -T \| grep -i oom`、`memory.max` |
| `Metaspace` | 动态生成类太多 | `-XX:MaxMetaspaceSize`、类加载器泄漏 |

容器里尤其要注意：JVM 的默认堆大小按「物理机内存」算，可能远超容器 limit。用 `-XX:MaxRAMPercentage=75` 或显式 `-Xmx`。

### 3.6 本周要会用的内存命令

```bash
# 进程内存与线程数
ps -o pid,rss,vsz,nlwp,cmd -p <pid>

# 系统内存
free -m                 # Linux
vm_stat                 # macOS

# JVM 堆
jcmd <pid> GC.heap_info
jstat -gcutil <pid> 1000

# JVM native memory（需要启动参数 -XX:NativeMemoryTracking=summary）
jcmd <pid> VM.native_memory summary

# 容器 OOM
dmesg -T | grep -i oom
```

---

## 4. 文件描述符：Linux 把一切当文件

### 4.1 fd 是什么

文件描述符（file descriptor，fd）是一个非负整数，是**进程级 fd 表的下标**。

```text
进程 A 的 fd 表
┌────┬──────────────────────────┐
│ 0  │ → 标准输入（键盘 / 管道）  │
│ 1  │ → 标准输出（终端）         │
│ 2  │ → 标准错误                 │
│ 3  │ → socket（监听 9000）      │
│ 4  │ → socket（客户端连接）     │
│ 5  │ → posts.db                │
└────┴──────────────────────────┘
          │
          ▼
    打开文件描述（offset、flags）
          │
          ▼
        inode
```

几个容易混的点：

- **fd 是进程级的**：不同进程可以有相同的 fd 数字，指向不同的文件；
- **打开文件描述是系统级的**：`fork()` 后父子进程共享同一个 offset；`dup()` 也让两个 fd 指向同一个描述；
- **fd 只是索引**：关闭 fd 只是删掉表项，真正释放 inode 要等所有引用都关闭。

### 4.2 socket 也是 fd

在 Linux 上，socket、管道、eventfd、epoll 实例都是 fd。所以：

```bash
lsof -p <pid>                 # 这个进程打开了哪些文件 / socket
lsof -iTCP:9000 -sTCP:LISTEN  # 谁在监听 9000
ls -l /proc/<pid>/fd          # Linux：直接看 fd 表
```

一个 Echo Server 跑起来，至少占：

- 1 个监听 socket fd；
- 每个客户端连接 1 个 fd；
- 打开的数据文件、日志文件、epoll 实例各占 fd。

10 个并发连接 = 1 个 listen fd + 10 个 conn fd + 标准 fd + 杂项，大约 15~20 个。

### 4.3 fd 泄漏：服务跑久了就 `Too many open files`

每个进程能打开的 fd 有上限：

```bash
ulimit -n        # soft limit
ulimit -Hn       # hard limit
cat /proc/<pid>/limits | grep 'open files'
```

常见泄漏场景：

- `accept()` 后异常，没 `close()`；
- `new FileInputStream` 没关；
- HTTP 客户端连接池没关；
- 每次请求 new 一个 `Selector` / `Channel` 不释放；
- 日志框架每次 new `FileWriter`。

Java 里用 try-with-resources：

```java
try (Socket socket = server.accept();
     InputStream in = socket.getInputStream()) {
    // ...
}
```

W5 的 `try (socket; in; out)` 已经做对了，W6 的 NIO 版本也要在 `key.cancel()` 后 `close()` channel，否则 fd 会一直涨。

### 4.4 一条连接到底占多少资源

| 资源 | 阻塞 + 一线程 | NIO 单线程 |
|---|---|---|
| fd | 1 | 1 |
| 内核 socket 缓冲区 | 有（`SO_RCVBUF` / `SO_SNDBUF`） | 有 |
| 线程栈 | 约 1MB 虚拟 | 0 |
| 应用缓冲区 | 视实现 | 每连接一个 ByteBuffer |
| 调度对象 | 1 个线程 | 1 个 SelectionKey |

所以 NIO 不是「不占内存」，而是把「每连接 1MB 栈」换成了「每连接几个 KB 缓冲区」。连接数上万时，这个差别是数量级的。

---

## 5. 用户态、内核态与系统调用

### 5.1 为什么要分态

CPU 有特权级。用户态程序不能直接：

- 改页表；
- 关中断；
- 直接读写磁盘 / 网卡寄存器；
- 任意访问其他进程内存。

这些操作必须通过**系统调用**交给内核。内核先检查参数和权限，再执行。

### 5.2 一次系统调用发生了什么

```text
用户态：read(fd, buf, len)
   │  syscall 指令 / int 0x80
   ▼
内核态：保存现场 → 查 fd 表 → 执行读 → 拷贝数据 → 恢复现场
   │  sysret
   ▼
用户态：read 返回字节数
```

一次系统调用本身通常在几百纳秒到几微秒。但它会：

- 切换特权级；
- 可能触发调度（如果数据没准备好）；
- 污染部分 CPU 缓存。

所以高性能代码会尽量减少系统调用次数：`BufferedReader` 一次读 8KB，比逐字节 `read()` 快得多。

### 5.3 阻塞到底阻塞在哪

`read()` 一个没有数据的 socket 时：

1. 用户线程进入内核；
2. 内核发现接收缓冲区为空；
3. 把当前线程标记为 sleeping，放进 socket 的等待队列；
4. 调度器切换到别的线程；
5. 数据到达，网卡中断 → 内核唤醒等待队列；
6. 线程重新变成可运行，等 CPU；
7. 回到用户态，`read()` 返回。

注意：**阻塞不占 CPU**。线程在睡觉，CPU 去跑别人。问题不在「浪费 CPU」，而在「每个阻塞连接都要占一个线程」，线程的内存和切换成本随连接数线性增长。

### 5.4 用 strace 看系统调用

Linux：

```bash
strace -f -p <pid>                 # 跟踪所有线程
strace -f -c -p <pid>              # 统计每个 syscall 的次数和耗时
strace -e trace=network -f java ... # 只看网络相关
```

典型输出：

```text
% time     seconds  usecs/call     calls    errors syscall
------ ----------- ----------- --------- --------- ----------------
 45.00    0.120000          12     10000           read
 30.00    0.080000           8     10000           write
 10.00    0.026000          26      1000           epoll_wait
  5.00    0.013000          13      1000           accept4
```

macOS 没有 `strace`，对应工具是 `dtruss`（需要 sudo，且受 SIP 限制）。做实验时可以在 Linux 容器 / 云主机上跑，macOS 上用 `jcmd`、`lsof`、`sample` 代替。

### 5.5 模式切换 ≠ 上下文切换

这两个概念经常被混：

- **模式切换**：同一线程从用户态进内核态，再回来。系统调用会发生，线程没变；
- **上下文切换**：CPU 从一个线程/进程切到另一个，保存和恢复执行上下文。

一次阻塞 `read()` 可能包含：模式切换（进内核）+ 上下文切换（睡眠）+ 模式切换（唤醒后返回）。非阻塞 `read()` 只有模式切换，没有上下文切换。

这就是为什么「减少不必要的系统调用」和「减少线程数」是两个独立的优化方向。

---

## 6. 五种 IO 模型

这是 W6 的核心。先记住：一次网络 IO 分两个阶段。

```text
阶段 1：等数据
  数据从网卡 → 内核 socket 接收缓冲区

阶段 2：拷贝数据
  内核缓冲区 → 用户态缓冲区（你的 byte[] / ByteBuffer）
```

五种模型的区别，就是「这两个阶段分别由谁等、谁拷贝、调用什么时候返回」。

### 6.1 阻塞 IO（Blocking IO）

```text
用户线程：  read() ───────────────────────────────────► 返回数据
内核：      等数据（线程睡眠）        数据到    拷贝到用户缓冲区
```

- 阶段 1、2 都阻塞；
- 线程睡眠时不占 CPU；
- 一个线程只能管一个连接；
- Java 的 `InputStream.read()`、`Socket.getInputStream().read()` 默认就是这种。

W5 的 Echo Server 就是阻塞 IO + 线程池：8 个线程最多同时处理 8 个「正在说话」的连接。

### 6.2 非阻塞 IO（Non-blocking IO）

把 fd 设置成 `O_NONBLOCK`：

```text
read() → 没有数据，返回 -1 / EAGAIN
read() → 没有数据，返回 -1 / EAGAIN
read() → 没有数据，返回 -1 / EAGAIN
read() → 数据到了，拷贝，返回字节数
```

- 阶段 1 不阻塞，但应用要**不断轮询**；
- 轮询会空转 CPU，连接多了非常浪费；
- 单独使用很少见，通常和 IO 多路复用配合。

Java 的 `SocketChannel.configureBlocking(false)` 就是这个模式。

### 6.3 IO 多路复用（IO Multiplexing）

用一个系统调用同时等多个 fd：

```text
用户线程：  epoll_wait() ──────────────► 返回「fd 3、7 可读」
内核：      同时监听 fd 3,4,5,6,7...     有数据就标记就绪
用户线程：  read(3) → 拷贝 → 处理
            read(7) → 拷贝 → 处理
```

- 阶段 1 由 `select` / `poll` / `epoll` 阻塞等待；
- 阶段 2 的 `read` 仍然由应用执行，数据就绪后拷贝通常很快，但理论上仍可能阻塞；
- 一个线程可以管理成千上万个连接；
- Java 的 `Selector` 就是这种。

严格来说，**IO 多路复用是「同步非阻塞 IO」**：等待阶段不阻塞在单个连接上，但真正的 `read` 拷贝还是同步的。

### 6.4 信号驱动 IO（Signal-driven IO）

```text
应用：sigaction(SIGIO) → 继续干别的
内核：数据到达 → 发 SIGIO 信号
应用：信号处理函数里 read() → 拷贝
```

- 阶段 1 不阻塞，内核通知；
- 阶段 2 仍然要应用自己 `read`；
- 信号处理有很多限制（可重入、不能随便调用库函数），实际用得少。

### 6.5 异步 IO（Asynchronous IO）

```text
应用：aio_read() → 立刻返回，继续干别的
内核：等数据 + 拷贝到用户缓冲区
内核：完成后通知应用（信号 / 回调 / 完成队列）
```

- 阶段 1、2 都由内核完成；
- 应用收到通知时，数据已经在用户缓冲区里；
- Linux 的代表是 `io_uring`（以及早期的 POSIX AIO）；
- Windows 的 IOCP 是典型实现。

### 6.6 一张表看清

| 模型 | 阶段 1：等数据 | 阶段 2：拷贝 | `read` 何时返回 | CPU 占用 | 典型实现 |
|---|---|---|---|---|---|
| 阻塞 IO | 应用阻塞 | 应用阻塞 | 数据拷贝完 | 等待时不占 CPU | `InputStream.read` |
| 非阻塞 IO | 应用轮询 | 应用拷贝 | 有数据才返回，否则 `EAGAIN` | 轮询空转 | `O_NONBLOCK` |
| IO 多路复用 | `select/epoll` 阻塞 | 应用 `read` 拷贝 | 有 fd 就绪后，再 `read` | 等待时睡眠 | `Selector`、Nginx、Redis |
| 信号驱动 | 内核通知 | 应用 `read` 拷贝 | 信号到达后 `read` | 等待时睡眠 | `SIGIO` |
| 异步 IO | 内核完成 | 内核完成 | 立即返回，完成时通知 | 等待时睡眠 | `io_uring`、IOCP |

### 6.7 Java NIO 不是「异步 IO」

这是最常见的误解。

| 名字 | 实际模型 |
|---|---|
| Java IO（`InputStream`） | 阻塞 IO |
| Java NIO（`Channel` + `Selector`） | IO 多路复用（同步非阻塞） |
| Java AIO（`AsynchronousSocketChannel`） | 异步 API；Linux 上 OpenJDK 常用 epoll + 线程池模拟，不一定是内核级异步 |
| Netty | 基于 NIO 的 Reactor 框架，默认不是 AIO |

所以「NIO 的 N 是 Non-blocking」是对的；但它**不是**「异步 IO」。真正的异步 IO 要求「拷贝完成」也不阻塞应用，而 `Selector` 只负责告诉你「可以读了」，读还得你自己来。

---

## 7. select、poll、epoll：多路复用怎么实现

### 7.1 select：第一代

```c
fd_set readfds;
FD_ZERO(&readfds);
FD_SET(fd, &readfds);
select(maxfd + 1, &readfds, NULL, NULL, &timeout);
```

问题：

- `fd_set` 是位图，默认最大 1024 个 fd（`FD_SETSIZE`）；
- 每次调用都要把整个集合从用户态拷到内核态；
- 返回后要遍历所有 fd，检查哪一位被置位，O(n)；
- `select` 会修改集合，下次调用前要重新构造；
- 有 `maxfd + 1` 参数，fd 很大时效率低。

### 7.2 poll：去掉 1024 限制

```c
struct pollfd fds[N];
fds[0].fd = fd;
fds[0].events = POLLIN;
poll(fds, N, timeout);
```

改进：用数组代替位图，没有 1024 上限。但仍然是：

- 每次调用拷贝整个数组；
- 返回后遍历所有 fd，O(n)。

连接数到万级，O(n) 的扫描和拷贝就成为瓶颈。

### 7.3 epoll：内核帮你维护「就绪列表」

epoll 把「注册」和「等待」拆成三个系统调用：

```c
int epfd = epoll_create1(0);                 // 创建一个 epoll 实例（也是一个 fd）
epoll_ctl(epfd, EPOLL_CTL_ADD, fd, &event);  // 注册关心的 fd（只需一次）
int n = epoll_wait(epfd, events, maxevents, timeout); // 等就绪事件
```

内核里的结构大致是：

```text
epoll 实例
├── interest list（红黑树）: fd → 关心的事件
│     3 → EPOLLIN
│     7 → EPOLLIN | EPOLLOUT
│     ...
└── ready list（链表）: 当前就绪的 fd
      7, 3, ...
```

当网卡收到数据：

```text
网卡中断 → 协议栈 → socket 接收缓冲区有数据
  → 触发 socket 等待队列的回调 ep_poll_callback
  → 把这个 fd 加到 ready list
  → 唤醒正在 epoll_wait 的线程
```

`epoll_wait` 只返回 ready list 里的 fd，不需要遍历所有注册的 fd。

| | select | poll | epoll |
|---|---|---|---|
| fd 上限 | 1024（默认） | 无硬上限 | 受 `ulimit -n` 限制 |
| 每次调用拷贝 | 整个 fd 集合 | 整个数组 | 只在 `epoll_ctl` 时注册 |
| 查找就绪 fd | O(n) 遍历 | O(n) 遍历 | O(1) 返回 ready list |
| 注册/修改 | 每次调用重建 | 每次调用重建 | `epoll_ctl` 一次 |
| 适合 | 少量连接、跨平台 | 中等数量 | 大量连接（Linux） |

注意：epoll 的「O(1)」指的是**返回就绪 fd**，不是「注册」也 O(1)。`epoll_ctl` 往红黑树里加节点是 O(log n)，但每个连接只做一次，摊薄后可忽略。

### 7.4 水平触发（LT）与边缘触发（ET）

这是 epoll 最容易考、也最容易写错的点。

**水平触发（Level Triggered，LT）**

只要 fd 还有数据没读完，每次 `epoll_wait` 都会返回它。

```text
缓冲区: [data data data]
epoll_wait → fd 可读
read 只读了 2 字节，还剩数据
epoll_wait → 还是返回 fd 可读
...
直到读完
```

- epoll 默认模式；
- 可以用阻塞 fd；
- 编程简单：这次没读完，下次还会通知；
- 风险：如果应用一直不读，会反复被唤醒，形成 busy loop。

**边缘触发（Edge Triggered，ET）**

只在「状态发生变化」时通知一次：从无数据 → 有数据。

```text
缓冲区: [] → [data data data]
epoll_wait → fd 可读（只通知这一次）
read 只读了 2 字节，还剩数据
epoll_wait → 不返回（没有新的「从无到有」）
剩下的数据就卡住了
```

- 必须配合非阻塞 fd；
- 必须**循环读到 `EAGAIN`**，把缓冲区读空；
- 通知次数少，适合高并发；
- 写错就会「连接卡死 / 数据丢失」，而且很难复现。

| | LT | ET |
|---|---|---|
| 通知时机 | fd 仍可读就通知 | 状态变化时通知一次 |
| 默认 | epoll 默认 | 需显式 `EPOLLET` |
| fd 阻塞模式 | 可以阻塞 | 必须非阻塞 |
| 读取要求 | 可以只读一部分 | 必须读到 `EAGAIN` |
| 编程难度 | 低 | 高 |
| 典型使用 | Java NIO `Selector` | Netty 原生 epoll transport |

Java 的 `Selector` 在 Linux 上默认使用 LT，所以你不用手动「读到 EAGAIN」；Netty 的 native epoll 默认用 ET，这也是它性能更高、但实现更复杂的原因之一。

### 7.5 epoll 不是万能的：它管不了普通文件

这是一个非常实用的冷知识：

```c
epoll_ctl(epfd, EPOLL_CTL_ADD, regular_file_fd, ...);
// 返回 EPERM
```

普通文件（磁盘上的文件）**永远处于「就绪」状态**：`read()` 不会因为「磁盘还没准备好」而阻塞在 socket 那种等待队列上（它可能阻塞在磁盘 IO，但 epoll 不跟踪这个）。

所以：

- epoll / select / poll 主要用于 **socket、pipe、eventfd、timerfd** 等「可 poll」的 fd；
- 普通文件的读写通常走 page cache + 阻塞 IO，或者用 io_uring 做异步磁盘 IO；
- 这就是为什么 Java NIO 的 `FileChannel` 不能注册到 `Selector` 上。

W8 手写 HTTP Server 时，监听 socket 和客户端 socket 可以用 Selector；如果要读磁盘上的静态文件，仍然要用阻塞的文件 IO 或额外的线程池。

### 7.6 惊群（thundering herd）

多个线程 / 进程同时阻塞在同一个监听 socket 上，一个新连接到来时，内核把大家都唤醒，但只有一个能 `accept()` 成功，其他人白醒一次。

```text
连接到达
   ↓
内核唤醒 8 个 accept 线程
   ↓
1 个成功，7 个返回 EAGAIN
```

解决思路：

- 只让一个线程 `accept()`（Netty 的 bossGroup 默认 1 个线程）；
- Linux 4.5+ 的 `EPOLLEXCLUSIVE`；
- `SO_REUSEPORT` 让每个进程有自己的监听队列；
- 应用层加锁 / 令牌。

W6 的 NIO 实验只有一个 selector 线程，不会遇到惊群；但这是 W17 高并发章节的伏笔。

---

## 8. Reactor 模式：NIO 的组织方式

### 8.1 单 Reactor 单线程

```text
┌─────────────────────────────────────────┐
│               一个线程                    │
│  while (true) {                         │
│    selector.select();                   │
│    for (key : selectedKeys) {           │
│      accept / read / write / 业务处理     │
│    }                                    │
│  }                                      │
└─────────────────────────────────────────┘
```

- 所有 IO 和业务都在一个线程；
- 没有锁、没有线程切换；
- 一旦业务里有一次阻塞（查数据库、读大文件、`Thread.sleep`），整个事件循环停摆。

Redis 的单线程模型类似：命令处理在主线程串行执行，所以 Redis 要求每个命令都很快；慢命令会阻塞所有客户端。

### 8.2 多 Reactor 多线程

```text
                 ┌──────────────┐
连接 ──────────► │  main reactor │  accept
                 └──────┬───────┘
                        │ 注册到 sub reactor
        ┌───────────────┼───────────────┐
        ▼               ▼               ▼
   sub reactor 1   sub reactor 2   sub reactor 3
   (1 个线程)       (1 个线程)       (1 个线程)
        │               │               │
        └───────────────┴───────────────┘
                        │
                 业务线程池（可选）
```

Netty 的结构：

- `bossGroup`：通常 1 个线程，只负责 `accept`；
- `workerGroup`：N 个 EventLoop，每个 EventLoop 一个线程，管理多个 Channel；
- 一个 Channel 一生绑定一个 EventLoop，所以对单个连接的处理天然串行，不需要加锁；
- 业务里的阻塞操作要丢到 `DefaultEventExecutorGroup` 或业务线程池，不能卡 EventLoop。

### 8.3 背压：写不出去怎么办

NIO 的 `write()` 不保证一次写完。如果对端读得慢，socket 发送缓冲区满了，`write()` 返回 0 或只写一部分。

正确做法：

1. 把没写完的字节放进该连接的输出队列；
2. 注册 `OP_WRITE`；
3. 下次可写时继续写；
4. 队列空了，取消 `OP_WRITE`。

如果不做背压，只是一直往队列里塞，内存会涨到 OOM。Netty 用 `ChannelOutboundBuffer` + 高低水位线（watermark）处理，并在队列过高时关闭 `autoRead`，让上游慢下来。

### 8.4 NIO 解决的是「等」，不是「算」

NIO 让一个线程能等很多连接，但：

- 如果每个请求要算 100ms，单线程一秒只能处理 10 个；
- 如果业务要查数据库，仍然会阻塞（除非用异步客户端或虚拟线程）；
- CPU 密集任务不会因为用了 NIO 变快。

所以真实系统通常是：

```text
IO 线程（少量，Selector）
   → 解析协议
   → 丢给业务线程池 / 虚拟线程
   → 业务里阻塞查库
   → 结果回到 IO 线程写回
```

W6 的实验只做「IO 线程」这一层，业务就是原样回显，不涉及线程池交接。W8 的 HTTP Server 会在这个骨架上加路由和业务。

---

## 9. Java NIO 关键 API

### 9.1 ByteBuffer 的三个指针

```text
capacity: 总容量，创建后不变
position: 下一个读写位置
limit:   最多能读到 / 写到哪
```

状态变化：

```text
初始:      position=0, limit=capacity
写入 5 字节: position=5, limit=capacity
flip():    position=0, limit=5        ← 切换成读模式
读完:      position=5, limit=5
clear():   position=0, limit=capacity ← 切换成写模式（不擦数据）
compact(): 把未读字节移到开头，position=剩余字节数，limit=capacity
```

最常用的组合：

```java
buffer.clear();          // 准备写
channel.read(buffer);    // 从 channel 读到 buffer
buffer.flip();           // 准备读
while (buffer.hasRemaining()) {
    byte b = buffer.get();
}
```

常见 bug：

- 写完直接 `get()`，忘了 `flip()`，读到的是 position 之后的空数据；
- 读完忘了 `clear()` / `compact()`，下一次 `read()` 没有空间；
- 多线程共用一个 `ByteBuffer`（它不是线程安全的）。

### 9.2 堆内 vs 堆外

| | HeapByteBuffer | DirectByteBuffer |
|---|---|---|
| 内存位置 | JVM 堆 | 堆外（native） |
| 分配/回收 | 快，GC 管理 | 慢，需手动/`Cleaner` |
| IO 拷贝 | 通常要额外拷贝到临时直接缓冲 | 可直接用于 IO |
| 适合 | 业务数据、短生命周期 | 网络 IO、Netty |

Netty 默认用池化的直接内存（`PooledByteBufAllocator`），就是为了减少拷贝和 GC 压力。代价是堆外内存不受 `-Xmx` 限制，要单独监控。

### 9.3 Channel 与 Selector

| 类型 | 作用 |
|---|---|
| `ServerSocketChannel` | 监听端口，接受连接 |
| `SocketChannel` | 一条 TCP 连接 |
| `DatagramChannel` | UDP |
| `Selector` | 多路复用器，管理多个 Channel |
| `SelectionKey` | Channel 在 Selector 上的注册凭证 |

注册规则：

```java
ServerSocketChannel server = ServerSocketChannel.open();
server.bind(new InetSocketAddress("127.0.0.1", 9000), 50);
server.configureBlocking(false);              // 必须先非阻塞
server.register(selector, SelectionKey.OP_ACCEPT);
```

四个事件：

| 常量 | 含义 |
|---|---|
| `OP_ACCEPT` | 有新的连接可以 accept |
| `OP_CONNECT` | 客户端连接建立完成 |
| `OP_READ` | 有数据可读 / 对端关闭 |
| `OP_WRITE` | 发送缓冲区有空间，可以写 |

三个必须记住的点：

1. **`selectedKeys()` 用完必须 `iterator.remove()`**，否则下一轮还会处理同一个 key，导致重复读 / 空转；
2. **`OP_WRITE` 绝大多数时候都是就绪的**，只在「有积压数据」时注册，写完就取消，否则会 busy loop；
3. **`read()` 返回 -1 表示对端关闭**，要 `key.cancel()` + `channel.close()`，否则 fd 泄漏。

---

## 10. 动手实验 1：阻塞版对照组

目录已经搭好：

```text
labs/week06-os/
├── src/
│   ├── BlockingEchoServer.java   # 对照组：一线程一连接 + 阻塞 readLine
│   ├── EchoClient.java           # 从 W5 复制，按行发送
│   └── NioEchoServer.java        # 你要写的：Selector 单线程
├── notes/
│   └── linux-commands.md         # 记录真实命令输出
└── README.md
```

先跑对照组：

```bash
cd outputs/pagehub/labs/week06-os
source ../../scripts/java-env.sh
mkdir -p out
javac -encoding UTF-8 -d out src/*.java

# 终端 1
java -cp out BlockingEchoServer 19010 8
```

开 10 个并发客户端：

```bash
for i in $(seq 1 10); do
  (printf 'hello-%s\n' "$i" | java -cp out EchoClient 127.0.0.1 19010 > /tmp/w6-block-$i.out) &
done
wait
cat /tmp/w6-block-*.out
```

你应该看到 10 行 `hello-1` 到 `hello-10`，没有串包。

看线程：

```bash
jps -l | grep BlockingEchoServer
jcmd <pid> Thread.print | grep -c 'echo-worker-'
# 期望：8
```

看 fd：

```bash
lsof -p <pid> | wc -l
lsof -p <pid> | grep -E 'TCP|IPv4|IPv6'
```

10 个客户端连接期间，服务端应该有 1 个监听 socket + 10 个已连接 socket；客户端退出后回落到 1 个监听 socket。

**这一步的结论**：阻塞版不是不能用，而是「并发上限 = 工作线程数」。8 个 worker 被占满后，第 9 个连接即使已经握手成功，也只能在队列里等。

---

## 11. 动手实验 2：NIO 单线程 Echo

### 11.1 目标

用**一个线程 + 一个 Selector**，同时处理：

- 监听 socket 的 `accept`；
- 多个客户端 socket 的 `read` / `write`；
- 客户端关闭时的清理。

协议和 W5 一样：按行发送，原样回显。客户端可以直接复用 `EchoClient`。

验收时 10 个并发客户端全部回显正确，服务端没有 `echo-worker-*` 线程。

### 11.2 先自己想这三个问题

1. `accept()` 之后，新 Channel 要怎么注册到 Selector？注册什么事件？
2. 一次 `read()` 只读到半行怎么办？下一次 `read()` 的数据接在哪里？
3. `write()` 只写出去一部分怎么办？剩下的什么时候写？

如果这三个问题能答出来，代码只是翻译；答不出来，先回看第 9 节。

### 11.3 参考实现

先自己写，卡住再看。下面这份是可以跑通的单线程版本：

```java
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Iterator;

public class NioEchoServer {

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 9000;

        Selector selector = Selector.open();

        ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress("127.0.0.1", port), 50);
        server.configureBlocking(false);                 // 注册前必须非阻塞
        server.register(selector, SelectionKey.OP_ACCEPT);

        System.out.println("NIO Echo Server listening on 127.0.0.1:" + port);

        while (true) {
            selector.select();                           // 阻塞，直到有事件
            Iterator<SelectionKey> it = selector.selectedKeys().iterator();

            while (it.hasNext()) {
                SelectionKey key = it.next();
                it.remove();                             // 必须移除，否则下一轮重复处理

                if (!key.isValid()) {
                    continue;
                }

                try {
                    if (key.isAcceptable()) {
                        accept(selector, key);
                    }
                    if (key.isValid() && key.isReadable()) {
                        read(key);
                    }
                    if (key.isValid() && key.isWritable()) {
                        write(key);
                    }
                } catch (IOException e) {
                    close(key);                          // 单个连接出错，不能拖垮整个 selector
                }
            }
        }
    }

    private static void accept(Selector selector, SelectionKey key) throws IOException {
        ServerSocketChannel server = (ServerSocketChannel) key.channel();
        SocketChannel client;

        // 一次事件可能带来多个连接，循环 accept 到 null
        while ((client = server.accept()) != null) {
            client.configureBlocking(false);
            SelectionKey clientKey = client.register(selector, SelectionKey.OP_READ);
            clientKey.attach(new ClientState());
            System.out.println("client connected: " + client.getRemoteAddress());
        }
    }

    private static void read(SelectionKey key) throws IOException {
        SocketChannel client = (SocketChannel) key.channel();
        ClientState state = (ClientState) key.attachment();

        int n = client.read(state.in);
        if (n == -1) {                                   // 对端关闭
            close(key);
            return;
        }
        if (n == 0) {
            return;                                      // 没有新数据，等下一次事件
        }

        state.in.flip();
        state.append(state.in);                          // 追加到待发送缓冲区
        state.in.clear();

        flush(client, key, state);
    }

    private static void write(SelectionKey key) throws IOException {
        SocketChannel client = (SocketChannel) key.channel();
        ClientState state = (ClientState) key.attachment();
        flush(client, key, state);
    }

    private static void flush(SocketChannel client, SelectionKey key, ClientState state)
            throws IOException {
        state.out.flip();
        client.write(state.out);                         // 可能只写一部分
        state.out.compact();                             // 剩下的移到开头，等下次写

        int ops = SelectionKey.OP_READ;
        if (state.out.position() > 0) {                  // 还有积压，才关心可写
            ops |= SelectionKey.OP_WRITE;
        }
        key.interestOps(ops);
    }

    private static void close(SelectionKey key) {
        try {
            key.cancel();
            key.channel().close();
        } catch (IOException ignored) {
            // 关闭失败也没法补救，至少不要把主循环带崩
        }
    }

    /** 每个连接独立的读缓冲和待发送缓冲。 */
    static final class ClientState {
        final ByteBuffer in = ByteBuffer.allocate(1024);
        ByteBuffer out = ByteBuffer.allocate(1024);

        void append(ByteBuffer src) {
            while (src.hasRemaining()) {
                if (!out.hasRemaining()) {
                    ByteBuffer bigger = ByteBuffer.allocate(out.capacity() * 2);
                    out.flip();
                    bigger.put(out);
                    out = bigger;
                }
                out.put(src.get());
            }
        }
    }
}
```

### 11.4 代码在做什么

```text
selector.select()
   │
   ├── OP_ACCEPT → accept 循环 → 新 SocketChannel 注册 OP_READ
   │
   ├── OP_READ   → read() → 追加到 out → flush()
   │
   └── OP_WRITE  → flush() → 还有剩就继续注册 OP_WRITE
```

三个关键设计：

1. **每个连接一个 `ClientState`**：`in` 解决「半包」——一次没读完的数据留在自己的缓冲里，下一次接着读；`out` 解决「半写」——没写完的字节排队，等 `OP_WRITE`。
2. **`OP_WRITE` 按需注册**：只有 `out` 里还有积压时才关心可写。否则 `OP_WRITE` 几乎永远就绪，Selector 会一直空转。
3. **异常只关当前连接**：`close(key)` 只影响一条连接，主循环继续跑。这是「一个客户端不能拖垮整个服务」的实现方式。

### 11.5 跑起来

```bash
javac -encoding UTF-8 -d out src/*.java

# 终端 1
java -cp out NioEchoServer 19011

# 终端 2：同样 10 个并发
for i in $(seq 1 10); do
  (printf 'nio-%s\n' "$i" | java -cp out EchoClient 127.0.0.1 19011 > /tmp/w6-nio-$i.out) &
done
wait
cat /tmp/w6-nio-*.out
```

期望：10 行 `nio-1` 到 `nio-10`，没有串包。

线程：

```bash
jpid=$(jps -l | grep NioEchoServer | awk '{print $1}')
jcmd "$jpid" Thread.print | grep -c 'echo-worker-'
# 期望：0
jcmd "$jpid" Thread.print | grep '^"' | wc -l
# 期望：只有 main + JVM 内部线程，通常 18 个左右（JDK 21 / macOS），不会随连接数增长
```

再开 100 个客户端，线程数应该还是不变：

```bash
for i in $(seq 1 100); do
  (printf 'load-%s\n' "$i" | java -cp out EchoClient 127.0.0.1 19011 > /dev/null) &
done
wait
```

这一步是 W6 的核心体验：**连接数涨了，线程数没涨。**

---

## 12. 两种方案对比：用数据说话

| 指标 | 阻塞 + 线程池 | NIO 单线程 |
|---|---|---|
| 每连接线程 | 1 | 0 |
| 10 连接时的业务线程 | 8 个 worker + 1 个 accept | 1 个 selector |
| 1 万空闲连接 | 1 万线程，基本不可行 | 1 万 fd + 缓冲区，调高 `ulimit` 后可行 |
| 每连接内存 | 约 1MB 栈 + 缓冲区 | 约几 KB 缓冲区 |
| 编程复杂度 | 低，顺序代码 | 高，状态机 + 半包/半写 |
| 吞吐瓶颈 | 线程数 / 阻塞 | 单核 CPU / 业务处理 |
| 适合 | 连接少、逻辑阻塞 | 连接多、IO 密集 |
| 典型框架 | Tomcat 传统线程模型 | Netty、Nginx、Redis |

本机用讲义 11.3 的参考实现实测（JDK 21 / macOS）：

| 场景 | BlockingEchoServer | NioEchoServer |
|---|---|---|
| 10 个客户端保持连接 | 26 个 Java 线程（基础 18 + 8 个 worker） | 18 个 Java 线程 |
| 100 个并发客户端 | 未测（worker 只有 8 个，会排队） | 18 个 Java 线程，100/100 回显正确 |
| `echo-worker-*` | 8 | 0 |

### 12.1 记录这些数据

```bash
# Linux：线程数（NLWP）
ps -o pid,nlwp,rss,vsz,cmd -p <pid>

# macOS：线程数
ps -M <pid> | wc -l

# Java 线程栈
jcmd <pid> Thread.print > /tmp/threads.txt
grep -c '^"' /tmp/threads.txt

# fd 数
lsof -p <pid> | wc -l

# 连接状态
ss -s
ss -tan | awk '{print $1}' | sort | uniq -c

# 系统调用统计（Linux）
strace -f -c -p <pid>
```

### 12.2 不要把「NIO 更快」当成结论

这个实验只能证明：

- NIO 用更少的线程处理了同样数量的连接；
- 线程数不随连接数线性增长；
- 代码复杂度明显上升。

它不能证明：

- NIO 的吞吐一定更高（单线程可能先打满一个核）；
- NIO 的延迟一定更低（半包/半写处理不好会更差）；
- 所有场景都该用 NIO（连接少、业务阻塞时，阻塞 + 线程池更简单）。

正确的结论是：

> NIO 用「事件驱动 + 少量线程」换掉了「每连接一个线程」，适合大量并发连接；代价是代码复杂度和对阻塞操作的敏感性。

---

## 13. Linux 排查命令速查

| 命令 | 看什么 | 典型信号 |
|---|---|---|
| `top` / `htop` | CPU、内存、load average | `wa` 高 = IO 等待；`sy` 高 = 系统调用多 |
| `top -H -p <pid>` | 进程内各线程 CPU | 哪个线程在烧 CPU |
| `ps -o pid,nlwp,rss,vsz,cmd -p <pid>` | 线程数、RSS、VSZ | 线程数是否随连接涨 |
| `lsof -p <pid>` | 打开的文件 / socket | fd 泄漏、连接数 |
| `lsof -iTCP:9000 -sTCP:LISTEN` | 谁在监听 | 端口被谁占了 |
| `ss -lntp` | 监听端口和进程 | 监听地址、backlog |
| `ss -s` | 连接状态汇总 | TIME_WAIT、ESTAB 数量 |
| `ss -tan state time-wait` | TIME_WAIT 明细 | 短连接过多 |
| `free -m` | 内存、buff/cache | available 是否充足 |
| `vmstat 1` | CPU、内存、IO、上下文切换 | `cs` 高 = 切换频繁；`wa` 高 = IO 慢 |
| `iostat -x 1` | 磁盘 IO | `%util`、`await` |
| `df -h` / `du -sh *` | 磁盘空间 | 日志把盘写满 |
| `strace -f -c -p <pid>` | 系统调用统计 | read/write/epoll_wait 占比 |
| `jcmd <pid> Thread.print` | Java 线程栈 | 线程阻塞在哪 |
| `jcmd <pid> GC.heap_info` | 堆使用 | 是否接近 `-Xmx` |
| `jcmd <pid> VM.native_memory summary` | 堆外内存 | Direct / Thread / Metaspace |
| `cat /proc/<pid>/fd/*` | fd 指向 | 泄漏的文件 / socket |
| `cat /proc/<pid>/limits` | 进程资源限制 | `open files`、`max processes` |
| `dmesg -T \| grep -i oom` | 内核 OOM 记录 | 容器被杀原因 |

### 13.1 一个真实的排查顺序

服务「变慢 / 不响应」时：

```text
1. top：CPU 高吗？load 高吗？wa 高吗？
2. 如果 CPU 不高但 load 高 → 看 IO / D 状态进程
3. ps -o nlwp：线程数是不是异常增长？
4. jcmd Thread.print：线程卡在 read / epoll_wait / 数据库连接？
5. lsof -p：fd 是不是接近上限？
6. ss -s：连接是 ESTAB 多，还是 TIME_WAIT / CLOSE_WAIT 多？
7. free -m：内存是否吃紧？page cache 是否被误判？
8. strace -c：系统调用是否异常？有没有大量 EAGAIN？
```

`CLOSE_WAIT` 过多通常是应用没 `close()`；`TIME_WAIT` 过多通常是短连接太多；`D` 状态（不可中断睡眠）通常是磁盘 / NFS IO 卡住。这三个状态的区别，比背命令更有用。

### 13.2 macOS 的差异

- 没有 `strace`，用 `dtruss`（需要 sudo，受 SIP 限制）；
- `free` 不存在，用 `vm_stat`；
- `ss` 可能没有，用 `netstat -an`；
- `ps -M <pid>` 看线程；
- `lsof`、`jcmd`、`jstack` 都能用。

W6 的实验在 macOS 上完成「线程数 / fd / jstack」三项就够了；`strace` 和 `ss` 可以在一台 Linux 云主机或 Docker 容器里补。

---

## 14. 零拷贝：从 4 次拷贝到 2 次

W5 讲「一个请求的旅程」，W6 再往下一层：文件内容从磁盘到网卡，内核到底拷贝了几次？

### 14.1 传统 read + write

```java
byte[] buf = new byte[8192];
while ((n = fileInputStream.read(buf)) > 0) {
    socketOutputStream.write(buf, 0, n);
}
```

数据流：

```text
磁盘 ──DMA──► 内核 page cache ──CPU──► 用户缓冲区 ──CPU──► socket 发送缓冲区 ──DMA──► 网卡
```

- 4 次拷贝：DMA 2 次 + CPU 2 次；
- 2 个系统调用：`read` + `write`；
- 4 次模式切换（每个 syscall 进出各一次）。

### 14.2 sendfile

```c
sendfile(socket_fd, file_fd, &offset, count);
```

数据流：

```text
磁盘 ──DMA──► 内核 page cache ──CPU──► socket 发送缓冲区 ──DMA──► 网卡
```

- 3 次拷贝（如果网卡支持 SG-DMA，可降到 2 次）；
- 1 个系统调用；
- 2 次模式切换；
- 数据不经过用户态。

Nginx 的 `sendfile on`、Kafka 的消费读取都靠它。Java 里对应：

```java
fileChannel.transferTo(position, count, socketChannel);
```

### 14.3 mmap + write

```text
磁盘 ──DMA──► page cache ──(mmap 映射，不拷贝)──► 用户地址空间
                                      │
                                      └──CPU 拷贝──► socket 缓冲区 ──DMA──► 网卡
```

- 3 次拷贝；
- 2 个系统调用；
- 适合「需要读写文件内容」的场景，不适合纯转发。

### 14.4 对比

| 方式 | 拷贝次数 | 系统调用 | 数据经过用户态 | 典型场景 |
|---|---|---|---|---|
| read + write | 4 | 2 | 是 | 普通文件处理 |
| mmap + write | 3 | 2 | 映射，不拷贝 | 需要访问文件内容 |
| sendfile | 3（SG-DMA 可 2） | 1 | 否 | 静态文件、Kafka |
| splice | 2 | 2 | 否 | 管道转发 |

### 14.5 一个重要的限制：TLS 会破坏零拷贝

`sendfile` 要求数据原样从 page cache 发到网卡。但 HTTPS 需要在用户态加密，数据必须经过用户缓冲区，零拷贝就失效了。

所以：

- 纯 HTTP 静态文件：`sendfile` 效果最好；
- HTTPS：通常要在用户态加密，或者用 kTLS（内核 TLS）把加密下推到内核；
- 反向代理场景要具体看 Nginx 的配置和 TLS  termination 位置。

---

## 15. 常见坑

1. **把 NIO 当异步 IO**  
   `Selector` 只告诉你「可以读了」，`read` 拷贝仍由你完成；真正的异步是 `io_uring` / IOCP 那一类。

2. **`selectedKeys()` 不 `remove()`**  
   下一轮还会处理同一个 key，表现为重复读、空转、CPU 100%。

3. **注册阻塞 Channel**  
   `channel.register(selector, ...)` 前必须 `configureBlocking(false)`，否则抛 `IllegalBlockingModeException`。

4. **ET 模式不读到 `EAGAIN`**  
   边缘触发只通知一次，没读完的数据不会再通知，连接看起来「卡死」。

5. **一直注册 `OP_WRITE`**  
   发送缓冲区通常有空间，`OP_WRITE` 几乎一直就绪，Selector 会空转。只在有积压时注册。

6. **`ByteBuffer` 忘记 `flip()`**  
   写完直接读，position 在末尾，读到 0 字节。记住「写后 flip，读完 clear/compact」。

7. **`read()` 返回 0 当成关闭**  
   `0` 可能只是这次没读到；`-1` 才是对端关闭。非阻塞模式下尤其要注意。

8. **`write()` 假设一次写完**  
   对端读得慢时会只写一部分，剩下的必须排队 + `OP_WRITE`。

9. **在 EventLoop 里做阻塞操作**  
   查数据库、读大文件、`Thread.sleep` 都会卡住整个 selector；要丢到业务线程池。

10. **线程池按「核数」配置 IO 密集型任务**  
    8 核配 8 个线程，90% 时间在等 IO，CPU 大量空闲。先算等待比例，再压测修正。

11. **fd 泄漏**  
    连接关闭、异常路径、`Selector` 重建都要关 fd；`Too many open files` 先查 `lsof -p`。

12. **看到 load average 高就以为 CPU 忙**  
    Linux 的 load 包含不可中断睡眠（D 状态），磁盘 IO 卡住也会拉高 load；看 `top` 的 `wa` 和 `vmstat`。

13. **容器里 JVM 按物理机内存算堆**  
    容器 limit 2GB，JVM 可能默认开 1/4 物理机内存，直接被 OOMKilled。用 `-XX:MaxRAMPercentage` 或显式 `-Xmx`。

14. **epoll 监听普通文件**  
    `epoll_ctl` 会返回 `EPERM`；普通文件永远「就绪」，磁盘 IO 要靠 page cache / 线程池 / io_uring。

---

## 16. W6 验收标准

### 功能

- [x] `BlockingEchoServer` 能处理 10 个并发客户端，回显不串包。
- [x] `NioEchoServer` 用单线程处理 10 个并发客户端，回显不串包。
- [x] 客户端关闭后，NIO 版的 `SelectionKey` 和 Channel 被正确清理，fd 回落。
- [x] 连续跑 5 次，NIO 版没有偶发卡死 / 丢数据。

### 测量

- [x] 用 `jcmd <pid> Thread.print` 对比两种方案的线程数，记录到 `notes/linux-commands.md`。
- [x] 用 `lsof -p <pid>` 记录 10 个连接前后的 fd 数量。
- [x] 用 `ss -s` 或 `netstat -an` 记录一次连接关闭后的状态（ESTAB / TIME_WAIT）。
- [x] 记录两种方案的 RSS、线程数、代码行数，填入 README 的对比表。

### 原理

- [x] 能画出进程地址空间，并指出堆、栈、mmap、fd 表的位置。
- [x] 能解释一次阻塞 `read()` 从用户态到内核态再到唤醒的完整过程。
- [x] 能说出 5 种 IO 模型，以及「等数据 / 拷贝数据」两个阶段分别由谁完成。
- [x] 能解释 select / poll / epoll 的差别，为什么 epoll 在大量连接下更高效。
- [x] 能解释 LT 和 ET 的区别，ET 为什么必须读到 `EAGAIN`。
- [x] 能解释为什么 epoll 管不了普通文件。
- [x] 能解释「NIO 是同步非阻塞，不是异步 IO」。
- [x] 能说出零拷贝省掉了哪几次拷贝，为什么 HTTPS 下会失效。

### 交付物

- [x] `labs/week06-os/src/BlockingEchoServer.java`
- [x] `labs/week06-os/src/NioEchoServer.java`
- [x] `labs/week06-os/src/EchoClient.java`
- [x] `labs/week06-os/notes/linux-commands.md`（含真实输出与解释）
- [x] `labs/week06-os/README.md`（运行方式、对比数据、已知限制）
- [ ] 一张 IO 模型对比图（5 种模型的时间线）
- [ ] 公众号 + 小红书提纲或成稿

---

## 17. 内容选题

### 小红书 1：《1 个线程怎么扛住 1 万个连接？》

结构：

1. 先抛问题：8 个线程的服务器，第 9 个连接在等什么？
2. 一张图对比「一连接一线程」和「一个 Selector 管一堆连接」；
3. 解释「等数据」和「拷贝数据」两个阶段；
4. 用 `epoll_wait` 的 ready list 说明为什么不用遍历所有连接；
5. 结尾：NIO 不是银弹，业务阻塞一样会卡死。

配图：

- 图 1：阻塞版 8 个线程各自卡在 `readLine()`；
- 图 2：NIO 单线程 + 多个 Channel；
- 图 3：epoll 的 interest list / ready list。

### 小红书 2：《epoll 的 LT 和 ET，到底差在哪？》

结构：

1. 用「水龙头」类比：LT 是「还有水就一直提醒」，ET 是「开水那一刻提醒一次」；
2. ET 必须读到 `EAGAIN`，否则剩下的数据没人再通知；
3. 一张对比表：通知时机、阻塞模式、编程难度、典型框架；
4. 踩坑：为什么你的 Netty / NIO 连接会「卡住不读」。

配图：

- 图 1：缓冲区有数据时 LT / ET 的通知次数对比；
- 图 2：ET 没读到 EAGAIN 导致数据滞留；
- 图 3：Java NIO 默认 LT，Netty native epoll 默认 ET。

### 公众号：《为什么高并发不能靠加线程：从阻塞 IO 到 epoll》

结构：

1. 从 W5 的 Echo Server 讲起：8 个 worker，第 9 个连接在排队；
2. 线程贵在哪：栈、上下文切换、调度；
3. 一次网络 IO 的两个阶段；
4. 5 种 IO 模型一张表；
5. select → poll → epoll 的演进；
6. LT / ET 的差别与踩坑；
7. Reactor 模式：单 Reactor、多 Reactor、Netty；
8. 实验数据：同样 10 个连接，线程数从 9 降到 1；
9. 结论：NIO 解决「等」，不解决「算」。

标题备选：

- 《为什么高并发不能靠加线程：从阻塞 IO 到 epoll》
- 《8 个线程的服务器，第 9 个连接在等什么？》
- 《一个线程管理一万个连接：IO 多路复用到底怎么回事》

---

## 18. 面试延伸

### 操作系统基础

- 进程和线程的区别？为什么线程切换比进程切换便宜？
- 什么是虚拟内存？为什么每个进程都以为自己有连续的内存？
- 缺页异常是什么？minor fault 和 major fault 的区别？
- 什么是 page cache？为什么数据库喜欢它？
- 文件描述符是什么？`fork` 之后父子进程的 fd 怎么共享？
- 用户态和内核态的区别？一次系统调用发生了什么？
- 模式切换和上下文切换的区别？

### IO 模型

- 阻塞 IO、非阻塞 IO、IO 多路复用、信号驱动、异步 IO 的区别？
- 为什么说「阻塞 IO 不占 CPU」？那它的代价是什么？
- Java NIO 是异步 IO 吗？AIO 呢？
- 同步 IO 和异步 IO 的分界线是什么？
- 为什么 Redis 单线程还快？（内存 + epoll + 无锁 + 避免上下文切换；慢命令会阻塞）
- 虚拟线程和 NIO 分别解决什么问题？能不能一起用？

### 多路复用

- select、poll、epoll 的区别？
- epoll 为什么高效？红黑树和 ready list 各起什么作用？
- LT 和 ET 的区别？ET 为什么必须非阻塞 + 读到 EAGAIN？
- epoll 能不能监听普通文件？为什么？
- 什么是惊群？怎么解决？
- `EPOLLONESHOT` 有什么用？

### 架构与工程

- Reactor 模式是什么？单 Reactor 和多 Reactor 的区别？
- Netty 的 bossGroup / workerGroup 分别做什么？
- 为什么不能在 EventLoop 里做阻塞操作？
- 什么是背压？Netty 怎么处理写不出去的数据？
- 零拷贝有哪几种实现？为什么 HTTPS 下 sendfile 会失效？
- 线程池大小怎么定？CPU 密集和 IO 密集有什么不同？

答题时不要只背结论，尽量落到：

```text
它解决什么问题
没有它会怎样
代价是什么
在 PageHub 的哪一段会用到
```

---

## 19. 连接下一周

W6 的 NIO Echo Server 已经能「一个线程管很多连接」，但它还只会原样回显字节。

W7 进入数据库原理：

```text
B+ 树索引
  → 为什么 InnoDB 用 B+ 树而不是二叉树 / 哈希
  → 聚簇索引 vs 二级索引
  → 回表、覆盖索引、最左前缀

事务
  → ACID
  → 隔离级别
  → MVCC、undo log、read view
  → 幻读到底怎么解决

日志
  → redo log（崩溃恢复）
  → undo log（回滚 + MVCC）
  → binlog（复制 / 归档）

排查
  → 慢查询日志
  → EXPLAIN
  → 索引失效的常见原因
```

W6 的 page cache、fd、系统调用知识会直接用到：

- MySQL 的 buffer pool 和 OS page cache 是两层缓存；
- 每个连接是一个 fd，连接数上限和 `ulimit` 有关；
- 慢查询可能表现为 `wa` 高、`iostat` 打满，而不是 CPU 高。

W8 会把 NIO Echo Server 推进成能解析 HTTP 的只读服务，浏览器能访问 `/feed`。那时候你会用到：

- 第 9 节的 ByteBuffer 状态机；
- 第 11 节的半包 / 半写处理；
- 第 8 节的 Reactor 结构；
- W5 的 HTTP 报文知识。

所以本周的验收不是「NIO 代码写得多漂亮」，而是：

> 你能不能指着 `epoll_wait` 那一行说清楚：它在等什么、谁唤醒它、醒来之后为什么只读这几个 fd。

把这个问题回答清楚，W7 的数据库、W8 的 HTTP Server、W17 的高并发都会顺很多。
