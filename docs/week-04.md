# W4：并发入门与 CLI v1.0

> 本周目标：用线程池批量导入 1000 条笔记，先观察并发下的数据错乱，再用锁修好，最后打成可执行 jar。  
> 本周最重要的不是「会用线程池」，而是理解：**哪些状态是共享的、可变的，谁负责保护它。**

---

## 1. 为什么现在学并发

W3 的程序是单线程的：用户按一个键，主线程做一件事。

现在要加一个「批量导入」：从文件里读 1000 条笔记，一次性写进系统。单线程能做，但你会自然想：

> 8 个线程一起导入，是不是快 8 倍？

答案通常不是。因为 `PostService` 里有三块共享可变状态：

```java
private final List<Post> posts = new ArrayList<>();
private long nextId;
private final PostStorage storage;
```

多个线程同时碰它们，会出现：

- `nextId++` 竞争，两条笔记拿到同一个 ID；
- `ArrayList.add` 竞争，数据丢失或数组越界；
- 一个线程在 `save` 遍历，另一个线程在 `add`，抛 `ConcurrentModificationException`；
- 两个线程同时写同一个 `.tmp`，文件互相覆盖；
- 每条都全量重写文件，越导越慢。

这一周就是把这五个问题逐个看见、逐个修掉。

---

## 2. 线程基础

### 2.1 进程 vs 线程

- **进程**：一个运行中的程序，有独立内存空间。
- **线程**：进程里的执行流，共享进程的堆内存。

你启动一次 `java -cp out PageHubCli`，就是一个进程；进程里至少有一个主线程。

### 2.2 创建线程的两种方式

方式一：直接 `new Thread`

```java
Thread t = new Thread(() -> System.out.println("hello"));
t.start();
t.join(); // 等它结束
```

方式二：线程池（推荐）

```java
ExecutorService pool = Executors.newFixedThreadPool(4);
Future<Integer> future = pool.submit(() -> 1 + 1);
Integer result = future.get(); // 阻塞，直到任务完成
pool.shutdown();               // 不 shutdown，JVM 不会退出
```

### 2.3 本周用到的工具

| 工具 | 作用 |
|---|---|
| `ExecutorService` | 线程池，复用线程 |
| `Executors.newFixedThreadPool(n)` | 固定 n 个线程 |
| `Future.get()` | 等任务结束，拿结果/异常 |
| `CountDownLatch` | 让所有线程同时起跑，放大竞争 |
| `shutdown()` | 关闭线程池 |
| `synchronized` | 同一时刻只允许一个线程进入临界区 |

---

## 3. 先写顺序版

`BatchImporter` 负责读文件 + 调 Service，不直接碰存储。

```java
public record ImportResult(int success, int failed, long elapsedMs) {}

public ImportResult importSequential(Path file, PostService service) {
    List<String> lines = readLines(file);
    long start = System.currentTimeMillis();

    int success = 0;
    int failed = 0;

    for (String line : lines) {
        if (line.isBlank() || line.startsWith("#")) continue;

        String[] parts = line.split("\t", -1);
        if (parts.length != 3) {
            failed++;
            continue;
        }

        try {
            service.create(parts[0], parts[1], parts[2]);
            success++;
        } catch (RuntimeException e) {
            failed++;
        }
    }

    return new ImportResult(success, failed, System.currentTimeMillis() - start);
}
```

先跑 1000 条，记录耗时。你会看到它很慢，因为 `create` 每加一条就全量重写文件。

---

## 4. 再写并发版

```java
public ImportResult importConcurrent(Path file, PostService service, int threads) {
    List<String> lines = readLines(file);
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    long start = System.currentTimeMillis();

    List<Future<Boolean>> futures = new ArrayList<>();

    for (String line : lines) {
        if (line.isBlank() || line.startsWith("#")) continue;

        String[] parts = line.split("\t", -1);
        if (parts.length != 3) continue;

        futures.add(pool.submit(() -> {
            service.create(parts[0], parts[1], parts[2]);
            return true;
        }));
    }

    int success = 0;
    int failed = 0;

    for (Future<Boolean> future : futures) {
        try {
            if (future.get()) success++;
        } catch (Exception e) {
            failed++;
        }
    }

    pool.shutdown();
    return new ImportResult(success, failed, System.currentTimeMillis() - start);
}
```

> 这是第一版：一行一个 Future。最终实现见 `BatchImporter.importConcurrent`：
> 先把行切成 `threads` 块，只提交 `threads` 个解析任务，按块序合并，再由主线程调用一次 `createAll`。
> 一行一个 Future 在 1000 行时，任务提交和调度开销就可能超过解析本身。

### 4.1 为什么要 `future.get()`

`submit` 只是把任务丢进队列，方法立刻返回。  
不 `get()`，主线程可能在任务还没跑完时就打印结果、退出程序。

### 4.2 为什么异常会被吞掉

`Future.get()` 会把任务里的异常包成 `ExecutionException` 抛出。  
如果你只 `catch (Exception e) { failed++; }`，就看不到原因。调试时至少打印：

```java
catch (Exception e) {
    failed++;
    System.err.println("导入失败：" + e.getCause());
}
```

---

## 5. 先看它坏在哪

写一个 `ConcurrencyTest`：

```text
8 个线程 × 100 条 = 800 条
所有线程用 CountDownLatch 同时起跑
等所有 Future 结束
检查：
  - service.count() == 800
  - ID 不重复
  - 最小 ID = 1，最大 ID = 800
  - 重新 new PostService(storage) 后还是 800 条
```

在**没有加锁**的 W3 代码上跑，大概率会看到其中几种：

| 现象 | 原因 |
|---|---|
| 两条笔记 ID 相同 | `nextId++` 是读-改-写，不是原子操作 |
| `count()` 小于 800 | `ArrayList.add` 并发写，元素丢失 |
| `ArrayIndexOutOfBoundsException` | `ArrayList` 扩容时内部数组被并发修改 |
| `ConcurrentModificationException` | 一个线程 `save` 遍历，另一个线程 `add` |
| `NoSuchFileException: posts.db.tmp` | 两个线程同时 move 同一个 tmp |
| 越导越慢 | 每条都全量重写文件，O(n²) |

> 这些不是「偶现 bug」，是共享可变状态没有保护的必然结果。线程越多，越容易复现。

---

## 6. 修复顺序

### Step 1：批量保存，先解决 O(n²)

给 `PostService` 加一个批量创建方法：

```java
public record NewPost(String title, String content, String author) {}

public synchronized List<Post> createAll(List<NewPost> newPosts) {
    List<Post> created = new ArrayList<>();

    for (NewPost p : newPosts) {
        Post post = new Post(nextId++, p.title(), p.content(), p.author());
        posts.add(post);
        created.add(post);
    }

    storage.save(posts); // 只写一次
    return created;
}
```

`BatchImporter` 先把文件解析成 `List<NewPost>`，再调用一次 `createAll`。  
这样 1000 条只写一次文件，而不是 1000 次。

> 注意：上面是最初版本，先 `posts.add` 再 `save`。最终版把顺序反过来：
> 先用局部变量推演 ID、拼出 `next` 列表，`storage.save(next)` 成功后才提交 `posts` 和 `nextId`。
> 否则保存失败会留下「导入失败，但内存里多出 N 条」的脏状态。见 `CreateAllAtomicTest`。

### Step 2：加锁，解决竞争

最直接的做法：把所有会读写共享状态的方法加 `synchronized`。

```java
public synchronized Post create(String title, String content, String author) { ... }
public synchronized List<Post> createAll(List<NewPost> newPosts) { ... }
public synchronized List<Post> findAll() { ... }
public synchronized Post findById(long id) { ... }
public synchronized List<Post> search(String keyword) { ... }
public synchronized boolean update(long id, String title, String content) { ... }
public synchronized boolean delete(long id) { ... }
public synchronized int count() { ... }
```

`synchronized` 方法锁的是 `this`。同一时刻只有一个线程能进入这些方法。

### Step 3：为什么 `AtomicLong` 不够

很多人第一反应是把 `nextId` 换成 `AtomicLong`：

```java
private final AtomicLong nextId = new AtomicLong(1);
```

它只解决 ID 自增，解决不了：

- `ArrayList` 并发 `add`；
- `save` 遍历时被修改；
- 两个线程同时写 tmp 文件。

所以当前阶段用 `synchronized` 把「ID + 集合 + 文件」作为一个整体保护起来，更简单、更正确。

### Step 4：为什么并发可能更慢

加锁后，8 个线程实际上在排队进入 `createAll`。  
如果临界区里还有磁盘 IO，吞吐可能还不如单线程。

这不是锁写错了，而是：

> **并发只有在「任务能真正并行」时才有收益。**  
> 如果所有任务都要抢同一把锁、写同一个文件，线程只是增加了切换成本。

想真正提速，方向是：

- 解析文件并行，写盘串行且批量；
- 单写者线程 + 队列：其他线程只投递任务，一个线程负责改集合和落盘；
- 换数据库，让数据库处理并发和事务。

这些是后面 W9/W17 的内容。

---

## 7. JVM 内存：为什么共享状态危险

| 区域 | 存什么 | 线程关系 |
|---|---|---|
| 栈（Stack） | 局部变量、方法调用帧 | 每个线程私有 |
| 堆（Heap） | `new` 出来的对象、`Post`、`ArrayList` | 所有线程共享 |
| 元空间（Metaspace） | 类元数据、方法字节码 | 所有线程共享 |

`PostService` 对象在堆上，`posts` 和 `nextId` 是它的字段，所以多个线程看到的是**同一份**。

`synchronized` 除了互斥，还提供 **happens-before**：前一个线程释放锁之前的修改，后一个线程拿到锁之后能看到。这一点比「加锁就不会乱」更准确。

`volatile` 只保证可见性和有序性，**不保证 `i++` 的原子性**。所以 `volatile int nextId` 仍然会重复。

---

## 8. 并发测试怎么写

```java
int threads = 8;
int perThread = 100;
int total = threads * perThread;

ExecutorService pool = Executors.newFixedThreadPool(threads);
CountDownLatch start = new CountDownLatch(1);
List<Future<?>> futures = new ArrayList<>();

for (int t = 0; t < threads; t++) {
    int threadNo = t;
    futures.add(pool.submit(() -> {
        start.await(); // 所有线程在这里等
        for (int i = 0; i < perThread; i++) {
            service.create("t" + threadNo + "-" + i, "content", "tester");
        }
        return null;
    }));
}

start.countDown(); // 同时放行
for (Future<?> f : futures) {
    f.get(); // 有异常会在这里抛出
}
pool.shutdown();

// 断言
if (service.count() != total) throw new AssertionError("数量不对: " + service.count());
Set<Long> ids = new HashSet<>();
for (Post p : service.findAll()) {
    if (!ids.add(p.getId())) throw new AssertionError("重复 ID: " + p.getId());
}
if (ids.size() != total) throw new AssertionError("ID 数量不对");
```

建议连续跑 10 次。并发 bug 的特点是「不是每次都出现」，跑一次通过不代表没问题。

---

## 9. CLI v1.0 与 jar

菜单加一项：

```text
7. 批量导入
```

流程：

```text
输入文件路径（默认 samples/import-sample.tsv）
输入线程数（默认 4）
调用 BatchImporter
打印 success / failed / elapsedMs
```

打包脚本 `build.sh`：

```bash
#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"
source ../../scripts/java-env.sh > /dev/null 2>&1

# 编译到独立目录，避免把 out/ 里的测试 .db / .tsv 打进 jar
BUILD_DIR=build/classes
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR"

# 只编译生产类，测试类和基准类留在外面
PROD_SOURCES=()
for file in src/*.java; do
  case "$file" in
    *Test.java | *Benchmark.java) continue ;;
  esac
  PROD_SOURCES+=("$file")
done

javac -encoding UTF-8 -d "$BUILD_DIR" "${PROD_SOURCES[@]}"

OUT_JAR="$PWD/pagehub-cli.jar"
(
  cd "$BUILD_DIR"
  jar --create --file "$OUT_JAR" --main-class PageHubCli .
)
echo "built pagehub-cli.jar"
```

> 不要直接 `jar -C out .`：`out/` 里混着测试生成的 `concurrency-*.db`、`benchmark-*.tsv`，
> 会被一起打进 jar。打包前先确认 `jar tf pagehub-cli.jar` 里没有 `.db` / `.tsv` / `*Test.class`。

运行：

```bash
java -jar pagehub-cli.jar
```

注意：数据文件默认相对于**当前工作目录**，不是 jar 所在目录。  
从不同目录运行，会读写不同的 `data/posts.db`。这是后面要改成配置项/绝对路径的点。

---

## 10. 验收标准

- [x] `BatchImporter` 有顺序版、并行解析版和多线程各自写盘版。
- [x] `PostService.createAll` 批量保存，1000 条只写一次文件。
- [x] `PostService` 的读写方法线程安全。
- [x] `ConcurrencyTest`：8 × 100，数量 800、ID 唯一、重启后 800，连续 10 次通过。
- [x] CLI 菜单 7 能导入 `samples/import-sample.tsv` 并打印耗时。
- [x] `build.sh` 能打出 `pagehub-cli.jar`，`java -jar` 能运行。
- [x] 冒烟测试覆盖批量导入 + 重启 + jar。
- [x] 没有残留 `.tmp` 文件。

### 验收结果（2026-11-10）

- `CreateAllAtomicTest`：9 项断言全过（失败后内存 1 条、磁盘 1 条、下一个 ID 仍是 2）。
- `ConcurrencyTest`：连续 10 次全绿；800 条、ID 1~800、0 线程异常、重启后 800。
- `smoke-test.sh`：通过；覆盖增删改查、菜单 7 导入 8 条、损坏文件、jar 内容干净。
- `java -jar`：从非项目目录启动也能找到默认 `samples/import-sample.tsv`，重启后 8 条还在。
- `ImportBenchmark`（10000 行、4 线程、单次运行）：逐条 `create` 约 8.9 s；
  并行解析 + 一次写盘约 10~16 ms；多线程各自 `createAll`（4 次写盘）约 7~8 ms。

> 这个基准是**单次、顺序执行**，JIT、线程池启动和文件系统缓存都会污染结果。
> 它能证明「N 次写盘 → 常数次写盘」是数量级收益，不能证明 1 次写盘一定比 4 次快。
> 真要比较 1 次 vs 4 次，需要 warmup + 多轮 + 中位数。

---

## 11. 常见坑

1. **忘记 `pool.shutdown()`**：JVM 不退出。
2. **不调用 `Future.get()`**：主线程先跑完，结果还没写完。
3. **吞掉 `ExecutionException`**：只看 failed 数量，不知道失败原因。
4. **只给 `add` 加锁，不给 `save` 加锁**：遍历时仍可能被修改。
5. **用 `Collections.synchronizedList` 就以为万事大吉**：遍历仍需手动同步。
6. **用 `ConcurrentHashMap` 存列表**：结构选错了，它解决的是 key-value 并发。
7. **锁对象不一致**：`synchronized(this)` 和 `synchronized(PostService.class)` 锁的不是同一个东西。
8. **嵌套锁顺序不一致**：可能死锁。
9. **在锁里做耗时 IO**：吞吐下降；但正确性优先，先正确再优化。
10. **并发测试只跑一次**：偶发失败被忽略。

---

## 12. 内容选题

- 小红书：《8 个线程同时写，我的 ID 重复了》
- 小红书：《并发不是加个线程池：5 个真实 bug》
- 公众号：《给 CLI 加并发导入：一次 race condition 复盘》

文章结构：

1. 单线程顺序导入有多慢；
2. 加线程池后出现的 5 种错乱；
3. 用 `synchronized` 修好，但为什么没变快；
4. 批量写盘才是最大的性能收益；
5. 下一步：单写者队列/数据库。

---

## 13. 面试延伸

- `synchronized` 和 `ReentrantLock` 的区别？
- `volatile` 能保证 `i++` 安全吗？为什么？
- `ArrayList` 为什么线程不安全？`CopyOnWriteArrayList` 适合什么场景？
- 线程池的 core/max/queue/拒绝策略怎么设？
- 什么是 happens-before？
- 如何设计一个「单写者 + 队列」的导入服务？
