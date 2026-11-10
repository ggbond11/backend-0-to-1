import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 批量导入：读 TSV 文件，逐行交给 PostService。
 *
 * 只负责「文件 → 三条字段 → 调 Service」，不直接碰 PostStorage，
 * 也不管 ID 和落盘 —— 那是业务层和存储层的事。
 *
 * 文件格式（每行 3 个制表符分隔的字段）：
 *
 *   title \t content \t author
 */
public class BatchImporter {

    /** 导入结果：成功几条、跳过/失败几条、花了多久。 */
    public record ImportResult(int success, int failed, long elapsedMs) {
    }

    /**
     * 顺序版：一条一条 create。
     *
     * 因为 create 每次都会全量重写文件，导入 N 条就要写 N 次，
     * 单线程也慢 —— 这就是后面要用 createAll 批量写盘的原因。
     */
    public ImportResult importSequential(Path file, PostService service) {
        List<String> lines = readLines(file);
        long start = System.currentTimeMillis();

        int success = 0;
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

            try {
                service.create(parts[0], parts[1], parts[2]);
                success++;
            } catch (RuntimeException e) {
                failed++;
                System.err.println("导入失败：" + e.getMessage());
            }
        }

        return new ImportResult(success, failed, System.currentTimeMillis() - start);
    }

    /**
     * 读文件，跳过表头行。表头不是数据，导进去会多一条奇怪的笔记。
     */
    public List<String> readLines(Path file) {
        if (!Files.exists(file)) {
            throw new StorageException("导入文件不存在：" + file);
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
}
