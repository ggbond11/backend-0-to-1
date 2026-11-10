import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 把 nextId++ 的竞态从 ArrayList / 文件 IO 里隔离出来。
 *
 * 这个测试不碰集合、不写文件，只让多个线程同时做 nextId++。
 * 如果这里都能看到重复/丢失，就说明问题不在存储层，而在自增本身。
 */
public class IdRaceTest {

    private static long nextId = 1;

    public static void main(String[] args) throws Exception {
        int threads = args.length > 0 ? Integer.parseInt(args[0]) : 8;
        int perThread = args.length > 1 ? Integer.parseInt(args[1]) : 100_000;
        int total = threads * perThread;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<Long>>> futures = new ArrayList<>();

        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                start.await();
                List<Long> ids = new ArrayList<>(perThread);
                for (int i = 0; i < perThread; i++) {
                    ids.add(nextId++);
                }
                return ids;
            }));
        }

        start.countDown();

        Set<Long> unique = new HashSet<>();
        long duplicates = 0;
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;

        for (Future<List<Long>> future : futures) {
            for (long id : future.get()) {
                if (!unique.add(id)) {
                    duplicates++;
                }
                min = Math.min(min, id);
                max = Math.max(max, id);
            }
        }
        pool.shutdown();

        System.out.println("线程数：" + threads + "，每线程：" + perThread + "，总自增：" + total);
        System.out.println("唯一 ID：" + unique.size());
        System.out.println("重复次数：" + duplicates);
        System.out.println("ID 范围：" + min + " ~ " + max);
        System.out.println("丢失的 ID 数量：" + (total - unique.size()));
    }
}
