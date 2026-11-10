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
