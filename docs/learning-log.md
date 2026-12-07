# 学习日志

> 记录「今天做了什么、学会了什么、卡在哪里」。这是写文章和面试复盘的原始素材。

## 2026-11-08｜W0–W1 Day 1

### 今天做了什么

- 检查本机环境：macOS、JDK 21.0.13（Homebrew）、Git 2.50.1、Maven 3.10.0（本地缓存）、Docker 29.7.2（未启动）。
- JDK 没有链接到系统 PATH，创建 `scripts/java-env.sh`，用 `JAVA_HOME` 临时加载。
- 创建 PageHub CLI v0.1：发布、查看、搜索、删除。
- 用管道输入跑通完整流程：发布 2 条 → 查看 → 搜索 Redis → 删除第 1 条 → 退出。
- 建立项目目录和第一周学习笔记。

### 今天学到的

- `main` 方法是 Java 程序的入口，`String[] args` 是命令行参数。
- 数组长度固定，删除元素要手动把后面的元素往前挪。
- `static` 方法属于类，可以直接在 `main` 里调用，不需要 new 对象。
- `Scanner.nextLine()` 读一整行，适合读标题和正文；读数字后紧接着读一行会有换行符残留的坑。
- `switch` 表达式（`case "1" ->`）比传统写法更简洁，Java 14+ 可用。
- 字符串比较用 `equals`，不要用 `==`。

### 还没搞懂 / 下周解决

- 删除后编号会变化，因为现在用数组下标当 ID → W2 用 `Post` 对象和唯一 ID。
- 程序退出数据就没了 → W3 用文件 IO / JSON 持久化。
- 输入非数字、超长文本、特殊字符的边界还没测完 → 本周练习补。
- 搜索现在是 `contains`，大小写和分词都很粗糙 → 后面用数据库全文索引/ES。

### 数据

- 发布 2 条，删除 1 条，最终剩 1 条。
- 代码约 180 行，0 个第三方依赖。

### 明天/下周

- 把三个平行数组重构成 `Post` 类。
- 用 `List<Post>` 替代数组。
- 增加「编辑笔记」功能。
- 写第一篇小红书：环境搭建 + 第一个 CLI。

## 2026-11-08｜W1 练习完成：编辑功能

### 做了什么

- 菜单加入「5. 编辑」，退出改为 6；`switch`、默认提示同步修改。
- `editPost` 复用删除功能的校验结构：空列表 → 列表展示 → 读编号 → 解析数字 → 校验范围。
- 标题/正文用 `readLine`，空回车保留原值；这是「不改」和「改成空」不可区分的合理取舍。
- 更新冒烟测试：覆盖编辑成功、编辑后搜索、删除、最终数量。
- 冒烟测试通过。

### 学到的一个编译错误

```text
The method editPost(Scanner) is undefined for the type PageHubCli
```

原因不是「方法调用写在定义前面」——Java 不在意同一个类里的方法顺序。真正原因是当时 `editPost` 方法还不存在。补上方法体后，编译器能看到声明，错误消失。

记法：**Java 看的是「整个类里有没有这个方法」，不是「写到第几行」。**

### 还可以再改进的一点

如果编辑时标题和正文都直接回车，程序仍然打印「已更新」，但实际上什么都没改。可以加一个 `changed` 标记，两个都为空时提示「未修改」。

### 下一周

- 把三个平行数组重构成 `Post` 类 + `List<Post>`。
- 用自增 `nextId` 生成稳定 ID，删除后不再复用/改变编号。
- 把业务逻辑从 `PageHubCli` 抽到 `PostService`。

## 2026-11-09｜W2 重构完成

### 做了什么

- 新增 `Post`：private 字段、构造方法、getter、`update`、`preview`。
- 新增 `PostService`：`List<Post>`、`nextId`、create/findAll/findById/search/update/delete/count。
- `PageHubCli` 不再持有数组和 `count`，只负责菜单、输入输出、调用 Service。
- `findAll` 返回 `List.copyOf(posts)`，避免外部修改内部集合。
- 删除改成 `posts.remove(post)`，绕开 `remove(int)` 的下标歧义。
- 冒烟测试加入关键场景：发布 A/B → 删除 A → 发布 C，C 的 id 必须是 3。

### 结果

- `./smoke-test.sh` 通过。
- 删除 id=1 后，B 仍是 #2；新发布的 C 是 #3，ID 稳定。
- 编辑 id=2 仍然改的是 B，没有串号。

### 设计上做对的地方

- `Post` 不依赖 `Scanner`，`PostService` 不打印，`PageHubCli` 不直接操作集合。
- 「空回车保留原值」留在界面层翻译，`Post.update` 只负责赋值。
- `parseId` 返回 `Long`，调用方先判 null，避免拆箱空指针。

### 小尾巴

- 编辑时标题和正文都直接回车，仍会打印「已更新」。可以加 `changed` 标记，改为「未修改」。
- `editPost` 先 `findById` 再 `service.update`，查了两次；数据量小无所谓，后面可以合并。

### 下一步

- W3：`PostStorage` 把 `List<Post>` 写到文件，启动时读回来。
- 重点：try-with-resources、`IOException`、原子写入、重启后 `nextId = maxId + 1`。

## 2026-11-09｜W3 文件持久化完成

### 做了什么

- 新增 `StorageException`：继承 `RuntimeException`，保留 `cause`。
- 新增 `PostStorage`：`load()` / `save()`，UTF-8 + Base64 + TSV，`split("\t", -1)` 保留空字段。
- `save()` 先写 `.tmp` 再 `ATOMIC_MOVE`，不支持原子移动时退回 `REPLACE_EXISTING`。
- `PostService` 构造时 `storage.load()`，`nextId = max(id) + 1`；create/update/delete 之后立刻 `save`。
- `PageHubCli` 用 `-Dpagehub.data` 定位数据文件，启动失败和保存失败都在最外层捕获，只打一行提示。
- 冒烟测试改成 4 个独立 `java` 进程模拟 3 次重启，数据文件放 `out/` 下的 `mktemp` 目录。

### 结果

- `./smoke-test.sh` 通过：重启后 2 条还在；删除 #1 后重启，B 仍是 #2，新发的 C 是 #3。
- 父目录不存在时第一次保存会自动创建；损坏文件提示「第 2 行格式错误」，不打印堆栈。
- 手动验证正文里的制表符和引号经 Base64 往返后完好。

### 想清楚的一处取舍

保存失败时内存已改、磁盘没改。因为进程马上就要退出，内存状态随之消失，所以 W3 不回滚、不重试，直接报错退出。真实服务不退出，就必须先落库再改内存，或者保存失败回滚内存。

### 小尾巴

- 每次改动都全量重写文件，O(n) 写放大，数据量大了要换数据库。
- 编辑的「都回车＝没改」仍然会打印「已更新」；可以和上面一起在 W4 处理。

## 2026-11-10｜W4 并发导入与 CLI v1.0

### 做了什么

- `BatchImporter`：顺序版、`importConcurrent`（并行解析 + 主线程一次写盘）、`importConcurrentBatched`（多线程各自写盘）三个版本。
- `PostService`：`createAll` 批量保存 + 所有读写方法 `synchronized`。
- `createAll` 改成「先算好 → 存成功 → 再提交内存」，保存失败时不脏内存、不吃 ID。
- `CreateAllAtomicTest`：用可切换失败的 `PostStorage` 子类验证失败原子性。
- `ImportBenchmark`：三种导入方式对比；`build.sh` 打 `pagehub-cli.jar`；菜单 7 接批量导入。

### 结果

- `ConcurrencyTest` 8×100 连续 10 次全绿；`CreateAllAtomicTest` 9 项断言全过；`smoke-test.sh` 通过。
- 10000 行导入：逐条 `create` 8660 ms（写盘 10000 次）→ 并行解析 + 一次写盘 10 ms（写盘 1 次）。

### 学到的两件事

1. **先改内存再存盘，失败就会留下半批脏数据。** 失败路径要单独设计：用局部变量推演，等落盘成功再提交 `posts` 和 `nextId`。
2. **并发不一定更快。** 逐条 `create` 慢一个数量级；后两个版本都在 10 ms 量级，单次运行分不出 1 次和 4 次写盘。真正的结论是：把 N 次写盘降到常数次，而不是线程越多越快。锁里含 IO 时，线程只是在排队。

### 踩到的坑

- `jar -C dir` 只对紧随其后的一个文件生效，逐个列类名又漏掉了嵌套 record（`BatchImporter$ParseResult`）→ 改成「排除测试类后整目录打包」，并且编译到 `build/`，避免把 `out/` 里的 `.db` 打进 jar。

## 2026-11-12｜W5 网络实验：TCP Echo + HTTP 观察

### 做了什么

- `TcpEchoServer`：`ServerSocket` 监听 `127.0.0.1`，主线程只 `accept`，连接交给固定线程池；用 `AtomicInteger` 记录 `active` 连接数。
- `TcpEchoClient`：标准输入读一行 → 发一行 → 收一行；非交互模式不打印 banner，方便脚本断言。
- `smoke-test.sh`：单客户端回显 + 3 客户端并发，校验不串包、连接关闭、`active` 回落。
- `notes/curl-v-notes.md`：逐行拆 `curl -v`，补了 404/HEAD、IPv6 `localhost`、`nc` 手写请求、缺空行、POST body、缺 Host 的对照实验。
- `docs/network-request-lifecycle.md`：DNS → TCP → TLS → HTTP → 服务端 → 响应的时序图、RTT 预算、`curl -w` 实测和排查顺序。

### 结果

- `smoke-test.sh` 通过：4 次连接、4 次关闭，最后一条 `active=0`，全部回显正确。
- 额外压测 10 个并发客户端：10/10 回显正确，`max_active=10`，0 个 `client error`。
- Java 源码编译通过；客户端连接不存在的端口时，现在会以非 0 退出码结束，便于脚本判断。

### 学到的几件事

1. **TCP 是字节流，不是消息流。** 这次靠换行符 `\n` 给消息划边界；没有换行，服务端 `readLine()` 就一直阻塞。
2. **线程池要配连接数上限。** `new Thread` 能跑，但连接数一多线程数就失控；固定线程池 + backlog 才是可解释的行为。
3. **测试断言要看“最后一次状态”，不能只看“曾经出现过”。** 原来的 `grep active=0` 会被单客户端结束时的旧日志骗过，改成检查 `client closed` 次数和最后一条 `active`。
4. **`localhost` 不一定等于 `127.0.0.1`。** 服务端只绑 IPv4 时，客户端可能先走 `::1`，表现为“明明启动了却连不上”。
5. **HTTP 的空行不是格式洁癖。** 它是请求头结束的唯一信号；`Content-Length` 再告诉服务端 body 有多长。
6. **并发日志本身也会乱序。** `active.decrementAndGet()` 和 `println` 不在同一把锁里时，线程可能在这两步之间被切走，日志会出现 `2 → 0 → 1` 这种倒序；把「改计数 + 打印」放进同一个 `synchronized` 块，最后一行才稳定是 `active=0`，测试断言才不会偶发失败。

### 小尾巴

- 没有 `setSoTimeout`：客户端连上不说话，工作线程会一直阻塞在 `readLine()`。
- 线程池队列无界：连接涨得比处理快时，任务会堆在队列里，而不是尽早拒绝。
- 没有优雅停机：`Ctrl-C` 直接结束进程，队列里的连接不会被逐个关闭。
- `tcpdump` 抓握手、`openssl s_client` 看真实证书链还没做；内容草稿也还没写。

## 2026-11-13｜W6 开工：操作系统与 IO 模型

### 做了什么

- 写 `docs/week-06.md`：进程/线程与上下文切换、虚拟内存与 page cache、文件描述符、系统调用、5 种 IO 模型、select/poll/epoll、LT/ET、Reactor、Java NIO、零拷贝。
- 搭 `labs/week06-os/`：提供 `BlockingEchoServer`（对照组）和 `EchoClient`，`NioEchoServer` 留给本周自己实现。
- 用讲义 11.3 的参考实现做了预验证：10 并发 10/10、100 并发 100/100；NIO 线程数稳定在 18，阻塞版 10 连接时是 26（基础 18 + 8 个 worker）。

### 本周要回答的三个问题

1. 8 个 worker 的服务器，第 9 个连接到底在等什么？
2. 一个线程怎么同时盯住几千个连接？`epoll_wait` 在等什么、谁唤醒它？
3. NIO 省掉的是 CPU 还是内存？为什么业务里一次阻塞查询仍会卡死整个 selector？

### 下一步

- 自己写 `NioEchoServer`，先不看 11.3；
- 用 `jcmd Thread.print`、`lsof -p`、`ss -s` 记录真实数据到 `notes/linux-commands.md`；
- 填完 README 的对比表，再决定 NIO 版要不要加业务线程池。

## 2026-11-25｜W6 NIO 实验完成

### 实现

`NioEchoServer` 用 1 个线程 + 1 个 `Selector`，在参考实现上多做了三件事：

- 每连接独立 `ClientState`：8KB 复用读缓冲 + `ArrayDeque<ByteBuffer>` 待发送队列，半包/半写都不串；
- 半关闭：`read() == -1` 时先摘掉 `OP_READ`，把队列里的回显写完再关，避免丢最后一行；
- 背压：单连接积压超过 8MiB（`-Dpagehub.maxPendingBytes` 可调）就暂停读；每次事件最多读写 4 轮，避免一个连接占死 selector。

### 实测

`smoke-test.sh` 连续 5 次全部通过：

```text
基线：Java 线程 18 个，fd 26 个
10 并发：10/10，线程 18，echo-worker 0，fd 36
全部关闭：fd 26
100 并发：100/100，线程 18，fd 126
4MB 半写：OK（4194304/4194304）
逐字节半包：OK
shutdown(SHUT_WR) 半关闭：OK
RST 强关后继续服务：OK
```

阻塞版对照：10 连接 26 线程（18 + 8 worker）；100 个保持 2s 的长连接要 26.1s 才跑完，NIO 2.0s。
阻塞版 100 个短连接并不慢（0.1s），说明「线程少」不等于「更快」，差别在长连接和等待时间。

### 修掉的两个问题

1. `pendingBytes` 原来只在队头写空时扣整个 `capacity()`，半写期间会把已经写出去的字节也算成积压，背压会提前触发。
   改成每次 `write()` 按实际写出的 `n` 扣减。用 `-Dpagehub.maxPendingBytes=16384` + 1MiB 边发边收复测，仍然 1MiB 全量回显正确。
2. `accept()` 抛 IOException（如 fd 耗尽）时，外层 catch 会把监听 key 也关掉，整个服务直接失去监听。
   改成 accept 异常只记日志、保留监听；同时每次 accept 事件最多接 16 个，避免连接风暴饿死已建立连接。

### 还留着的尾巴

- 没有空闲连接超时、没有优雅停机；
- 每 8KB 读块 new 一个 ByteBuffer，GC 压力比池化方案大；
- `strace` / `dtruss` 没做，系统调用统计留到 Linux 环境补。

### 下一步

W7 MySQL：B+ 树索引、事务、MVCC、redo/undo、EXPLAIN。W6 的 page cache、fd、IO 模型会在数据库里反复出现。

## 2026-11-25｜W7 MySQL：100 万行上的索引与事务

### 今天做了什么

- 用 `mysql:8.4` 起了实验库（3307 端口，512MB buffer pool），建了 PageHub 的 9 张表。
- 灌了 1,048,576 篇帖子、1,048,576 条评论、524,288 个点赞、299,993 条关注、104,857 条通知。
- 写了 12 个可直接执行的 SQL 实验文件，3 个脚本：
  - `run-index-experiments.sh`：无索引 / 有索引 / 覆盖 / 最左前缀 / LIKE / 深分页 / JOIN / 窗口 / 慢日志；
  - `run-isolation.sh`：两个会话跑 RC vs RR 的不可重复读、幻读、间隙锁；
  - `run-deadlock.sh`：反序更新制造死锁，抓 `SHOW ENGINE INNODB STATUS`。
- 写了 `docs/week-07.md`（约 2100 行）和 `notes/experiments.md`。

### 实测数据

```text
无索引 COUNT(author_id=12345)：扫 1,048,576 行，476ms（半冷）/ 219ms（热）/ 2.2s（冷）
有索引：扫 19 行，0.018ms
覆盖索引 vs 回表（2 万行）：3.2ms vs 65.8ms（更冷的缓存下 3.0ms vs 148ms）
LIKE '前缀%' vs '%中缀%'：0.011ms / 7 行 vs 221ms / 104 万行
深分页 OFFSET 900000 vs keyset：142ms / 900,020 行 vs 0.022ms / 20 行
RC 不可重复读：1000 → 1100；RR：1000 → 1000
RR 间隙锁：B 插入 999999 阻塞 1s，ERROR 1205；RC 下插入成功
死锁：B 被回滚（ERROR 1213），A 提交成功
慢查询：rows_examined=1,048,576，rows_sent=1，365ms
```

### 踩到的坑

1. **init 脚本的字符集**：`docker-entrypoint-initdb.d` 里的 SQL 文件默认按 latin1 解释，中文被双重编码，`LIKE '%索引笔记%'` 匹配 0 行。在每个 init 文件开头加 `SET NAMES utf8mb4;` 解决。
2. **唯一键把 30 万行 IGNORE 成 1 万**：从 posts 取 `id % 50000` 和 `id * 17 % 50000` 做关注对，id 以 5 为步长时只有 1 万种组合。改成递增 n + 每 5 万行换偏移。
3. **bash 的 `$level：`**：中文全角冒号紧跟在变量名后面，bash 把多字节字符当成变量名的一部分，`set -u` 报 `level�: unbound variable`。写成 `${level}` 解决。
4. **`EXPLAIN ANALYZE` 输出被转义成 `\n`**：mysql 客户端默认转义换行，加 `--raw` 才能看到树形结构。
5. **深分页的 900,000 行不是「返回 90 万行」**：是扫过 90 万行再丢掉，`rows_examined` 才是成本。

### 学到的

- B+ 树的高度是按「页」算的：16KB 页、1170 个分支、80 行/叶，3 层能放 1 亿行。
- 回表不是「多一次查询」，是「每行多一次随机主键查找」；2 万行就是 2 万次。
- `(status, created_at)` 的价值不在 `status` 的选择性，而在「过滤 + 排序」一次完成。
- MySQL 8 的 skip scan 能救「缺最左列」的查询，但代价是枚举前导值；前导列基数高时会退回全表。
- RR 的普通 SELECT 是快照读，看不到别人新提交的行；`FOR UPDATE` 是当前读，靠间隙锁阻止插入。
- 死锁检测会回滚「权重小」的事务，另一个继续；应用层要捕获 1213/1205 并重试。

### 还留着的尾巴

- W7 的内容输出还没写：公众号《索引为什么是 B+ 树》、小红书《2 秒到 0.008ms》《RR vs RC》。
- 热榜缺 `(status, hot_score)`，粉丝列表缺 `(followee_id, created_at)`，留到 W17。
- 没做 `EXPLAIN FORMAT=JSON`、optimizer trace、`pt-query-digest`。
- 没测主从复制和 binlog 恢复，留到 W13 上线阶段。

### 下一步

W8 数据结构：手写动态数组 / 链表 / BST / 堆 / LRU，再用它们写一个不带框架的 HTTP Server。W7 的 B+ 树 = 多叉平衡树 + 叶子链表，正好在 W8 拆开看。

## 2026-12-03｜W7 复跑：冷读/热读、skip scan、修掉隔离脚本的副作用

### 做了什么

- 重置数据库（1,048,576 篇帖子），重跑索引 / 隔离 / 死锁全部实验。
- 加了一组「冷读 vs 热读」测量：删索引 → 重启 MySQL 清空 Buffer Pool → 第一条查询 → 连续 4 次热跑。
- 补了第 12 个实验：把 `(status, created_at)` 换成 `(author_id, created_at)`，验证高基数前导列不会触发 skip scan。
- 修了一个 bug：`run-isolation.sh` 原来用 `author_id = 999`，而 999 在种子数据里，每次跑都会删掉 24 篇真实帖子。改成 `999999`（种子范围 1..50000 之外）。

### 新数据

```text
无索引：冷读 573ms，热读 96–160ms（连续 4 次：138 / 96.1 / 96.4 / 96.0）
有索引：0.010–0.013ms
覆盖索引 vs 回表：3.45–3.78ms vs 20.4–57.4ms
LIKE 前缀 vs 中缀：0.011–0.014ms vs 235–298ms
深分页：82–102ms vs keyset 0.017–0.024ms
慢查询：rows_examined=1,048,576，rows_sent=1，324ms
skip scan：status 前导（2 值）走 skip scan；author_id 前导（49,704 值）退化成 full index scan，扫 1,048,576 项
```

### 学到的

- 「冷读 2 秒」和「热读 96ms」是同一个 SQL。讲性能必须说清缓存状态，否则数字没有意义。
- skip scan 不是免费的最左前缀豁免：代价和前导列基数成正比。前导列 2 个值时划算，5 万个值时优化器直接放弃。
- 测试脚本的副作用也要当代码 review：删测试数据时，条件必须落在种子数据范围之外。

### 下一步

W7 内容输出：公众号《索引为什么是 B+ 树》、小红书《96ms 到 0.013ms》《RR vs RC》。

## 2026-12-04｜W7 内容输出：1 篇公众号 + 2 篇小红书初稿

### 做了什么

- 公众号初稿《索引为什么是 B+ 树：我在 100 万行数据上跑了 12 组实验》，约 4200 字，包含 16KB 页、三层 B+ 树、聚簇/二级索引、回表、覆盖索引、最左前缀、skip scan、LIKE、深分页、慢查询、索引体积。
- 小红书 01《100 万行到 19 行，我只加了一个索引》：8 张图文卡片，主线是「全表扫描 → 索引 → 回表 → 覆盖索引」。
- 小红书 02《RR 和 RC 到底差在哪？两个终端跑给你看》：8 张图文卡片，主线是不可重复读、幻读、间隙锁。
- 讲义第 11 节补上三份草稿的链接，并把旧的 219ms / 0.008ms / 142ms 同步成 12-03 复跑区间。

### 写稿时暴露的问题

- 旧稿里写「0.008ms」是单次热缓存数字，读者复现不出来。文章里改成「0.01ms 量级」，并明确「573ms 不是纯磁盘冷读，OS page cache 可能还是热的」。
- 公众号不渲染 Markdown 表格和 Mermaid，所以正文的 6 张图、3 张表格必须在排版时转图，不能直接粘贴。
- 「索引从 573ms 到 0.01ms」严格说省略了缓存条件，正确说法是「缓存状态相同时，扫描行数从 105 万降到 19」。

### 下一步

配图与发布；补 W7 的 20 条 SQL、ER 图、10 道自测题、300 字总结；W5/W6 还有 4 篇小红书欠账。

## 2026-12-07｜W7 配图 + 书面作业，顺手抓到索引恢复的 bug

### 做了什么

- 用 PIL 生成两张图：公众号封面 `docs/content/images/cover.png`（1200×510）、回表示意图 `docs/content/images/lookup.png`（1200×1600），源文件 `render.py` 可复现。
- 写完 `docs/week-07-homework.md`：20 条 SQL（逐条标注走什么索引）、9 张表 ER 图、10 道自测答案、300 字总结。
- 读查询全部 `EXPLAIN ANALYZE` 实跑；写查询在事务里跑完 `ROLLBACK`，验证前后行数一致。
- 补了 `queries/13-restore-indexes.sql`，并接进 `run-index-experiments.sh` 的第 11 节。

### 抓到的 bug

`run-index-experiments.sh` 开头删掉所有二级索引，但中间只加回 posts 的三个，结尾没有恢复 comments / post_likes / follows / notifications。跑完实验后：

- 评论列表 `post_id=2`：884ms（全表扫 105 万行）
- 粉丝列表 `followee_id=14`：256ms（全表扫 30 万行）

恢复索引后分别变成 0.03ms 和 1.03ms。这个问题之前一直存在，只是没有查询去踩它。

### 新数字

```text
作者主页：19 行，0.43ms
首页最新：20 行，2.42ms
关注流：143 行输入，1.10ms
热榜（12 月窗口）：77,313 行输入 filesort，130ms
标签下帖子：17,479 行 join + sort，825ms（典型索引缺口）
通知未读：覆盖索引，0.007ms
```

### 学到的

- 实验脚本的「收尾」和「开头」一样重要：只恢复自己用到的索引，会把别的查询悄悄打回全表扫描。
- 20 条 SQL 一条条跑，比看讲义更容易发现索引缺失；标签下帖子 825ms 就是「多对多 + 按另一张表排序」的真实代价。
- 配图用代码画（PIL）比手工拖拽更可复现，改数字只要重跑脚本。

### 下一步

W8 数据结构：动态数组、链表、BST、堆、LRU，最后写一个不带框架的 HTTP Server。
