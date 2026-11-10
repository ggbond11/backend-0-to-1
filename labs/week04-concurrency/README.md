# Week 04：并发入门 + CLI v1.0

用线程池批量导入 1000 条笔记，先观察数据错乱，再用锁修好；最后打成可执行 jar。
起点是 W3 的四层结构，讲义见 `docs/week-04.md`。

一句话结论：**这一周最大的性能收益来自「批量写盘」，不是来自多线程。** 线程只让解析变快，落盘始终只有一个写者。

## 本周完成

- [x] `BatchImporter`：顺序版 + 并行解析版 + 多线程各自写盘版
- [x] `ConcurrencyTest`：8 线程 × 100 条，断言数量 / ID 唯一 / ID 范围 / 重启后条数
- [x] `CreateAllAtomicTest`：保存失败时内存和 ID 都不脏
- [x] `PostService`：`createAll` 批量保存 + 所有读写方法 `synchronized`
- [x] CLI 菜单 7：批量导入
- [x] `build.sh`：打出可执行的 `pagehub-cli.jar`
- [x] 冒烟测试覆盖批量导入 + jar

## 分层

```text
PageHubCli（界面层）  —— 菜单、输入、输出
     ↓ 调用                      ↘ 菜单 7
PostService（业务层）  ←──────────  BatchImporter（读 TSV，批量交给 createAll）
     ↓ 管理
PostStorage（存储层） —— 文件 ↔ List<Post>
     ↓
data/posts.db
```

| 类 | 职责 | 不应该做什么 |
|---|---|---|
| `Post` | 保存字段，提供 getter / `update` / `preview` | 不读输入，不碰文件 |
| `NewPost` | 批量创建的入参（title/content/author） | 不带 id —— ID 只能由 Service 发 |
| `PostService` | 集合、ID、增删改查、落盘；方法级 `synchronized` | 不解析文件，不知道 TSV/JSON |
| `PostStorage` | 序列化 / 反序列化、原子写入 | 不分配 ID，不打印 |
| `BatchImporter` | 读文件、切字段、并行解析、统计结果 | 不直接碰存储，不分配 ID |
| `PageHubCli` | 菜单、输入、输出、异常提示 | 不写业务规则 |

## 三个导入版本

| 版本 | 谁解析 | 写盘次数 | 预期 |
|---|---|---|---|
| 逐条 `create` | 主线程 | N 次 | 最慢，O(n²) 写放大 |
| `importSequential` | 主线程 | 1 次 | 快，代码简单 |
| `importConcurrent` | 线程池分块 | 1 次 | 写盘最少，推荐 |
| `importConcurrentBatched` | 线程池分块 | 批次数（≈线程数） | 锁串行化，通常不会更快 |

实测（10000 行、4 线程）：

| 版本 | 写盘次数 | 耗时 |
|---|---|---|
| 逐条 `create` | 10000 | 8660 ms |
| 并行解析 + 一次写盘 | 1 | 10 ms |
| 多线程各自 `createAll` | 4 | 7 ms |

后两行属于同一量级的噪声：它们都快，真正的差别是写盘次数从 10000 次降到个位数。
单次运行不足以比较 1 次和 4 次写盘，需要 warmup + 多轮 + 中位数。

## 两个关键修复

### 1. 先把共享状态圈起来：`synchronized`

无锁基线上跑 8×100，稳定复现：

```text
count()：108（期望 800）
线程异常：7  ← StorageException ← NoSuchFileException: posts.db.tmp -> posts.db
```

8 个线程写同一个固定名 `.tmp`，先完成的线程把目录项 move 走了，后面的线程 move 时文件已经不存在。
加锁把「发 ID + `posts.add` + `storage.save`」圈成一个临界区之后：

| 检查项 | 无锁 | 加锁后 |
|---|---|---|
| `count()` | 108 | 800 |
| 重复 ID | 0 | 0 |
| ID 范围 | 1 ~ 108 | 1 ~ 800 |
| 线程异常 | 7 | 0 |
| 重启后 | 108 | 800 |

主测试全绿**不代表** `nextId++` 本身安全。隔离实验（把 `save` 换成空操作）里，800000 次自增只剩 207465 个唯一 ID —— 它只是被锁保护住了。

### 2. 保存失败时内存不能脏：`createAll` 的提交顺序

W3 的写法是「先改内存，再存盘」：

```text
posts.add(...)     ← 内存已经变了
storage.save(...)  ← 这里抛异常
```

调用方看到「导入失败」，但 `list` 里已经能查到这批数据，下一次任意一次成功的保存还会把它们写进磁盘，失败批次消耗的 ID 也回不来。

现在改成「先算好 → 存成功 → 再提交」：

```text
用局部变量 id 推演新 ID（不动 nextId）
拼出保存后的完整列表 next（不动 posts）
storage.save(next)      ← 失败就抛，内存保持原样
posts.addAll(created); nextId = id;
```

`CreateAllAtomicTest` 用可切换失败的 `PostStorage` 子类验证：失败后 `count()` 仍是 1、磁盘仍是 1 条、下一次创建的 ID 是 2（不是 1001）。

## 运行

```bash
cd outputs/pagehub
source scripts/java-env.sh
cd labs/week04-concurrency
./run.sh          # 菜单里有 7. 批量导入
```

菜单 7：

```text
文件路径（回车默认 samples/import-sample.tsv）：
线程数（回车默认 4）：
导入完成：成功 8 条，失败 0 条，耗时 8 ms。
```

导入失败只提示、不退出：`导入失败：导入文件不存在：nope.tsv`，用户可以继续操作。

默认文件 `samples/import-sample.tsv` 不是死盯着当前工作目录：按「当前目录 → 类文件所在目录 → 它的上一级」依次找，
所以从 `pagehub/` 根目录跑 `java -cp labs/week04-concurrency/out PageHubCli`、或用 `java -jar` 启动，也能找到样本文件。
自己输入路径时按原样使用（相对当前目录）；找不到会打印绝对路径和当前目录，一眼看出差在哪。

打 jar：

```bash
./build.sh
java -jar pagehub-cli.jar
```

`build.sh` 编译到 `build/classes`，只打包生产类；用 `out/` 直接打会把测试生成的 `.db` 一起装进去。

## 验证

```bash
javac -encoding UTF-8 -d out src/*.java

java -cp out CreateAllAtomicTest          # 失败原子性
for i in $(seq 1 10); do java -cp out ConcurrencyTest | tail -1; done
java -cp out ImportBenchmark 10000        # 三种导入方式对比

./build.sh && jar tf pagehub-cli.jar      # jar 里不应出现 .db / 测试类
./smoke-test.sh                           # 导入 + 重启 + jar 全流程
```

冒烟测试覆盖：普通增删改查与重启、菜单 7 导入 8 条并重启校验、损坏文件提示、jar 内容干净、`java -jar` 能启动。

## 已知限制（故意保留）

1. 每次改动仍全量重写整个文件 → W9 接数据库。
2. 锁里含磁盘 IO，多线程导入实际在排队；正确性优先，提速方向见讲义 Step 4。
3. `findAll` 是浅拷贝：列表结构保护住了，`Post` 字段仍可被 `update` 改；服务端要返回 DTO 或不可变快照（W9）。
4. `readLines` 全量读文件，百万行要改成流式。
5. 单进程内的锁，多进程同时写同一个文件仍会打架。

## 与 W3 的差异

| 项 | W3 | W4 |
|---|---|---|
| 写入方式 | 逐条全量重写 | `createAll` 批量写一次 |
| 并发安全 | 无 | 方法级 `synchronized` |
| 失败语义 | 内存已改、磁盘没改 | 磁盘失败 → 内存与 ID 都不动 |
| 批量导入 | 无 | 菜单 7，线程池并行解析 |
| 交付物 | 源码 + `run.sh` | 另加 `pagehub-cli.jar` |

## 练习

见 `docs/week-04.md` 第 10 节验收清单与第 13 节面试延伸。
