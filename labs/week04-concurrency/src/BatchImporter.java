import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 批量导入：读 TSV 文件，把行变成 NewPost，再交给 PostService。
 *
 * 只负责「文件 → 三条字段 → 调 Service」，不直接碰 PostStorage，
 * 也不管 ID 和落盘 —— 那是业务层和存储层的事。
 *
 * 三个版本，写盘次数不同：
 *
 *   importSequential       单线程解析 + 一次 createAll      写 1 次
 *   importConcurrent       多线程解析 + 主线程一次 createAll 写 1 次（推荐）
 *   importConcurrentBatched 多线程各自 createAll            写 N 次，锁会串行化
 *
 * 文件格式（每行 3 个制表符分隔的字段）：
 *
 *   title \t content \t author
 */
public class BatchImporter {

    /** 导入结果：成功几条、跳过/失败几条、花了多久。 */
    public record ImportResult(int success, int failed, long elapsedMs) {
    }

    /** 一块解析出来的一批笔记，以及这块钱解析失败的行数。 */
    private record ParseResult(List<NewPost> posts, int failed) {
    }

    /** 一个并发批次的结果。 */
    private record ChunkResult(int success, int failed) {
    }

    /**
     * 顺序版：整个文件解析成 List&lt;NewPost&gt;，再一次性 createAll。
     *
     * 「顺序」指的是解析和提交的顺序，落盘只发生一次。
     */
    public ImportResult importSequential(Path file, PostService service) {
        List<String> lines = readLines(file);
        long start = System.currentTimeMillis();

        ParseResult parsed = parse(lines);
        int failed = parsed.failed();
        int success = 0;

        if (!parsed.posts().isEmpty()) {
            try {
                success = service.createAll(parsed.posts()).size();
            } catch (RuntimeException e) {
                // createAll 失败时内存不会被弄脏，所以这一批整体算失败即可。
                failed += parsed.posts().size();
                System.err.println("导入失败：" + describe(e));
            }
        }

        return new ImportResult(success, failed, System.currentTimeMillis() - start);
    }

    /**
     * 并发版（推荐）：线程池只负责解析，写盘还是主线程做一次。
     *
     * 结构：读文件 → 按块切分 → 并行解析成 List&lt;NewPost&gt; → 按块顺序合并 → 一次 createAll。
     *
     * 为什么不一行一个 Future：1000 行就是 1000 个任务，提交和调度开销比解析本身还大。
     * 为什么按块顺序合并：futures 按提交顺序 get，合并出来的批次就是文件顺序，
     * 新笔记的 ID 也和文件行序一致，出问题时好对照。
     */
    public ImportResult importConcurrent(Path file, PostService service, int threads) {
        List<String> lines = readLines(file);
        List<List<String>> chunks = chunk(lines, threads);
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));

        long start = System.currentTimeMillis();
        try {
            List<Future<ParseResult>> futures = new ArrayList<>(chunks.size());
            for (List<String> chunk : chunks) {
                futures.add(pool.submit(() -> parse(chunk)));
            }

            List<NewPost> batch = new ArrayList<>(lines.size());
            int failed = 0;

            for (Future<ParseResult> future : futures) {
                try {
                    ParseResult parsed = future.get(); // 不 get 就可能丢掉结果和异常
                    batch.addAll(parsed.posts());
                    failed += parsed.failed();
                } catch (ExecutionException e) {
                    // 解析任务里的异常不能吞：包一层抛出去，交给 CLI 统一提示。
                    throw new StorageException("并行解析失败：" + describe(e.getCause()), e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new StorageException("并行解析被中断", e);
                }
            }

            int success = 0;
            if (!batch.isEmpty()) {
                try {
                    success = service.createAll(batch).size();
                } catch (RuntimeException e) {
                    failed += batch.size();
                    System.err.println("导入失败：" + describe(e));
                }
            }

            return new ImportResult(success, failed, System.currentTimeMillis() - start);
        } finally {
            pool.shutdown(); // 无论如何都要关，否则 JVM 不退出
        }
    }

    /**
     * 对照版：每个线程拿到一块，自己解析、自己 createAll。
     *
     * 写盘次数等于块数（≈ 线程数），比「一次写」多；
     * 而且 createAll 是 synchronized 的，多个线程其实在排队。
     * 留着它就是为了用数据说明：并发不一定更快，先看瓶颈是不是同一把锁、同一个文件。
     */
    public ImportResult importConcurrentBatched(Path file, PostService service, int threads) {
        List<String> lines = readLines(file);
        List<List<String>> chunks = chunk(lines, threads);
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));

        long start = System.currentTimeMillis();
        try {
            List<Future<ChunkResult>> futures = new ArrayList<>(chunks.size());
            for (List<String> chunk : chunks) {
                futures.add(pool.submit(() -> {
                    ParseResult parsed = parse(chunk);
                    int created = service.createAll(parsed.posts()).size();
                    return new ChunkResult(created, parsed.failed());
                }));
            }

            int success = 0;
            int failed = 0;

            for (int i = 0; i < futures.size(); i++) {
                try {
                    ChunkResult result = futures.get(i).get();
                    success += result.success();
                    failed += result.failed();
                } catch (ExecutionException e) {
                    // 这一批全部算失败：createAll 失败时内存是干净的，不会留下半批脏数据。
                    failed += chunks.get(i).size();
                    System.err.println("批次失败：" + describe(e.getCause()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new StorageException("批量导入被中断", e);
                }
            }

            return new ImportResult(success, failed, System.currentTimeMillis() - start);
        } finally {
            pool.shutdown();
        }
    }

    /**
     * 读文件，跳过表头行。表头不是数据，导进去会多一条奇怪的笔记。
     */
    public List<String> readLines(Path file) {
        if (!Files.exists(file)) {
            // 报绝对路径 + 当前目录：相对路径找不到时，用户能一眼看出差在哪。
            throw new StorageException("导入文件不存在：" + file.toAbsolutePath()
                    + "；当前目录是 " + Path.of("").toAbsolutePath()
                    + "（可输入绝对路径，或从 labs/week04-concurrency 目录运行）");
        }

        try {
            List<String> lines = new ArrayList<>(
                    Files.readAllLines(file, StandardCharsets.UTF_8));

            // 第一行可能是 title/content/author 表头，跳过它。
            if (!lines.isEmpty() && lines.get(0).trim().equals("title\tcontent\tauthor")) {
                lines.remove(0);
            }
            return lines;
        } catch (IOException e) {
            throw new StorageException("读取导入文件失败：" + file, e);
        }
    }

    /**
     * 解析一块行。纯函数：只读入参，不碰 Service，所以可以放心并行。
     */
    private ParseResult parse(List<String> lines) {
        List<NewPost> posts = new ArrayList<>(lines.size());
        int failed = 0;

        for (String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }

            String[] parts = line.split("\t", -1);
            if (parts.length != 3) {
                failed++;
                continue;
            }

            posts.add(new NewPost(parts[0], parts[1], parts[2]));
        }

        return new ParseResult(posts, failed);
    }

    /**
     * 把行切成 threads 块左右，每块是一段连续的行。
     */
    private static List<List<String>> chunk(List<String> lines, int threads) {
        int threadCount = Math.max(1, threads);
        int chunkSize = Math.max(1, (lines.size() + threadCount - 1) / threadCount);

        List<List<String>> chunks = new ArrayList<>();
        for (int start = 0; start < lines.size(); start += chunkSize) {
            int end = Math.min(start + chunkSize, lines.size());
            chunks.add(new ArrayList<>(lines.subList(start, end)));
        }
        return chunks;
    }

    /**
     * 把异常压成一行：类名 + 消息 + cause。
     *
     * cause 必须打出来 —— StorageException 只是包装，
     * 真正的原因可能是里面那个 IOException。
     */
    private static String describe(Throwable error) {
        if (error == null) {
            return "未知异常";
        }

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
}
