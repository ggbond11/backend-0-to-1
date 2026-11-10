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
     * 顺序版：先把整个文件解析成 List&lt;NewPost&gt;，再一次性 createAll。
     *
     * 注意「顺序」指的是解析和提交的顺序，落盘只发生一次。
     * 如果这里改成逐条 create，导入 N 条就要写 N 次文件 —— 那才是慢的根源，
     * 和用几个线程没关系。
     */
    public ImportResult importSequential(Path file, PostService service) {
        List<String> lines = readLines(file);
        long start = System.currentTimeMillis();

        List<NewPost> batch = new ArrayList<>();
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

            batch.add(new NewPost(parts[0], parts[1], parts[2]));
        }

        int success = 0;
        if (!batch.isEmpty()) {
            try {
                success = service.createAll(batch).size();
            } catch (RuntimeException e) {
                // 批量保存是「全成或全败」：一次写盘失败，这一批都算失败。
                failed += batch.size();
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
