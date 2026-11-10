import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 并发测试：THREADS 个线程 × PER_THREAD 条，全部同时起跑。
 *
 * 检查五件事：
 *   1. count() == 总数；
 *   2. ID 不重复；
 *   3. 最小 ID = 1，最大 ID = 总数；
 *   4. 重新 new PostService(storage) 之后还是总数（落盘没丢）；
 *   5. 没有残留 .tmp 文件。
 *
 * 用来验证加锁后的 PostService：8 个线程同时 create，共享状态不会被踩坏。
 * 注意这里走的是「每条 create 都 save」的慢路径；
 * 批量导入的 createAll 路径由 BatchImporter 的测试覆盖。
 * 失败信息全部收集后一起打印，避免第一个异常就把画面刷没了。
 *
 * 用法：java -cp out ConcurrencyTest [线程数] [每线程条数]
 */
public class ConcurrencyTest {

    private static final int DEFAULT_THREADS = 8;
    private static final int DEFAULT_PER_THREAD = 100;

    public static void main(String[] args) throws Exception {
        int threads = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_THREADS;
        int perThread = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_PER_THREAD;
        int total = threads * perThread;

        // 每次都用新文件，保证从 0 条开始；留在 out/ 下，已被 .gitignore 忽略。
        Path dataFile = Path.of("out", "concurrency-" + System.currentTimeMillis() + ".db");
        PostStorage storage = new PostStorage(dataFile);
        PostService service = new PostService(storage);

        System.out.println("=== ConcurrencyTest ===");
        System.out.println("线程数：" + threads + "，每线程：" + perThread + "，期望总数：" + total);
        System.out.println("数据文件：" + dataFile);
        System.out.println();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        long begin = System.currentTimeMillis();

        for (int t = 0; t < threads; t++) {
            int threadNo = t;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(); // 所有线程在这里等，确保一起冲进 create
                for (int i = 0; i < perThread; i++) {
                    service.create("t" + threadNo + "-" + i, "content-" + threadNo + "-" + i, "tester");
                }
                return null;
            }));
        }

        ready.await();
        start.countDown(); // 同时放行

        // 收集每个线程抛出的异常（get() 会把任务里的异常包成 ExecutionException）
        List<Throwable> threadErrors = new ArrayList<>();
        for (Future<?> future : futures) {
            try {
                future.get();
            } catch (ExecutionException e) {
                threadErrors.add(e.getCause());
            }
        }
        pool.shutdown();

        long elapsed = System.currentTimeMillis() - begin;

        // ---- 诊断：先把现场全部打出来，再判断成败 ----
        List<Post> all = service.findAll();
        Map<Long, Integer> idCount = new HashMap<>();
        for (Post post : all) {
            idCount.merge(post.getId(), 1, Integer::sum);
        }

        Set<Long> duplicatedIds = new HashSet<>();
        long minId = Long.MAX_VALUE;
        long maxId = Long.MIN_VALUE;
        for (Post post : all) {
            if (idCount.get(post.getId()) > 1) {
                duplicatedIds.add(post.getId());
            }
            minId = Math.min(minId, post.getId());
            maxId = Math.max(maxId, post.getId());
        }

        System.out.println("耗时：" + elapsed + " ms");
        System.out.println("service.count()：" + service.count() + "（期望 " + total + "）");
        System.out.println("内存中条数：" + all.size());
        System.out.println("ID 去重后数量：" + idCount.size());
        System.out.println("重复 ID 个数：" + duplicatedIds.size()
                + (duplicatedIds.isEmpty() ? "" : "，示例：" + firstFew(duplicatedIds)));
        System.out.println("ID 范围：" + (all.isEmpty() ? "空" : minId + " ~ " + maxId));
        System.out.println("线程异常数：" + threadErrors.size());

        Map<String, Integer> errorSummary = new HashMap<>();
        for (Throwable error : threadErrors) {
            String key = describe(error);
            errorSummary.merge(key, 1, Integer::sum);
        }
        errorSummary.forEach((key, count) -> System.out.println("  × " + count + "  " + key));
        System.out.println();

        // ---- 断言 ----
        List<String> failures = new ArrayList<>();

        if (service.count() != total) {
            failures.add("数量不对：count() = " + service.count() + "，期望 " + total);
        }

        if (!duplicatedIds.isEmpty()) {
            failures.add("重复 ID：" + duplicatedIds.size() + " 个，示例 " + firstFew(duplicatedIds));
        }

        if (!all.isEmpty() && (minId != 1 || maxId != total)) {
            failures.add("ID 范围不对：" + minId + " ~ " + maxId + "，期望 1 ~ " + total);
        }

        if (!threadErrors.isEmpty()) {
            failures.add("有 " + threadErrors.size() + " 个线程抛异常，首个：" + describe(threadErrors.get(0)));
        }

        // 模拟重启：新 PostService 从同一个文件重新加载
        try {
            int reloaded = new PostService(storage).count();
            System.out.println("重启后条数：" + reloaded + "（期望 " + total + "）");
            if (reloaded != total) {
                failures.add("重启后只剩 " + reloaded + " 条，期望 " + total);
            }
        } catch (RuntimeException e) {
            System.out.println("重启加载失败：" + describe(e));
            failures.add("重启加载失败：" + describe(e));
        }

        if (Files.exists(dataFile.resolveSibling(dataFile.getFileName() + ".tmp"))) {
            failures.add("留下了 .tmp 临时文件");
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("✅ 全部通过");
        } else {
            for (String failure : failures) {
                System.out.println("❌ " + failure);
            }
            throw new AssertionError("并发测试失败：" + failures.get(0));
        }
    }

    /**
     * 把异常压成一行：类名 + 消息 + cause。
     *
     * cause 必须打出来 —— StorageException 只是包装，
     * 真正的原因是里面那个 IOException（比如 NoSuchFileException）。
     */
    private static String describe(Throwable error) {
        StringBuilder text = new StringBuilder(error.getClass().getSimpleName());
        if (error.getMessage() != null) {
            text.append("：").append(error.getMessage());
        }

        Throwable cause = error.getCause();
        if (cause != null) {
            text.append(" ← ").append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null) {
                text.append("：").append(cause.getMessage());
            }
        }
        return text.toString();
    }

    private static List<Long> firstFew(Set<Long> ids) {
        List<Long> sorted = new ArrayList<>(ids);
        sorted.sort(Long::compareTo);
        return sorted.size() <= 5 ? sorted : sorted.subList(0, 5);
    }
}
