import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 三种导入方式的对比。
 *
 *   java -cp out ImportBenchmark [行数] [线程数]     默认 10000 行、4 线程
 *
 * 目的不是选出一个「最快」，而是看清快慢由什么决定：
 * 写盘次数（O(n²) vs O(n)）和锁的争用，比线程数重要得多。
 *
 * 注意：这是单次、顺序执行。JIT、线程池启动和文件系统缓存都会影响结果，
 * 所以它能证明「N 次写盘 → 常数次写盘」是数量级收益，
 * 但不足以比较「1 次写盘」和「4 次写盘」谁更快 —— 那需要 warmup + 多轮 + 中位数。
 */
public class ImportBenchmark {

    public static void main(String[] args) throws IOException {
        int rows = args.length > 0 ? Integer.parseInt(args[0]) : 10000;
        int threads = args.length > 1 ? Integer.parseInt(args[1]) : 4;

        Path tsv = generate(rows);
        System.out.println("样本：" + tsv + "（" + rows + " 行），线程数：" + threads);
        System.out.println();

        BatchImporter importer = new BatchImporter();

        System.out.printf("%-22s %10s %8s %8s %10s%n", "版本", "写盘次数", "成功", "失败", "耗时");

        // 1. 逐条 create：每条都全量重写文件，写 rows 次
        PostService perRowService = new PostService(open("bench-per-row.db"));
        long start = System.currentTimeMillis();
        int perRowSuccess = 0;
        for (String line : importer.readLines(tsv)) {
            String[] parts = line.split("\t", -1);
            perRowService.create(parts[0], parts[1], parts[2]);
            perRowSuccess++;
        }
        long perRowMs = System.currentTimeMillis() - start;
        print("逐条 create", rows, perRowSuccess, 0, perRowMs);

        // 2. 并行解析 + 主线程一次 createAll
        PostService onceService = new PostService(open("bench-once.db"));
        BatchImporter.ImportResult once = importer.importConcurrent(tsv, onceService, threads);
        print("并行解析 + 一次写盘", 1, once.success(), once.failed(), once.elapsedMs());

        // 3. 多线程各自 createAll：锁串行化，写盘次数 = 批次数
        PostService batchedService = new PostService(open("bench-batched.db"));
        BatchImporter.ImportResult batched = importer.importConcurrentBatched(tsv, batchedService, threads);
        print("多线程各自 createAll", chunksOf(rows, threads), batched.success(), batched.failed(),
                batched.elapsedMs());

        System.out.println();
        System.out.printf("逐条 create 用了 %d ms；一次写盘用了 %d ms，快 %.1f 倍。%n",
                perRowMs, once.elapsedMs(), perRowMs / (double) Math.max(1, once.elapsedMs()));
        System.out.println("注：单次运行，后两行差异在噪声范围内，不能据此比较 1 次 vs 4 次写盘。");
    }

    /** 生成 rows 行假数据，返回文件路径。 */
    private static Path generate(int rows) throws IOException {
        Path file = Path.of("out", "benchmark-" + rows + ".tsv");

        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {

            writer.write("title\tcontent\tauthor");
            writer.newLine();

            for (int i = 1; i <= rows; i++) {
                writer.write("标题" + i + "\t这是第 " + i + " 条正文\t阿舟");
                writer.newLine();
            }
        }
        return file;
    }

    /** 每次都从空文件开始，避免上一次的数据混进条数。 */
    private static PostStorage open(String name) throws IOException {
        Path file = Path.of("out", name);
        Files.deleteIfExists(file);
        Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".tmp"));
        return new PostStorage(file);
    }

    /** 和 BatchImporter.chunk 同一套切法：块数就是写盘次数。 */
    private static int chunksOf(int rows, int threads) {
        int chunkSize = Math.max(1, (rows + Math.max(1, threads) - 1) / Math.max(1, threads));
        return (rows + chunkSize - 1) / chunkSize;
    }

    private static void print(String version, int writes, int success, int failed, long ms) {
        System.out.printf("%-22s %10d %8d %8d %8d ms%n", version, writes, success, failed, ms);
    }
}
