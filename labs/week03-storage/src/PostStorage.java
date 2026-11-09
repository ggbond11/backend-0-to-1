import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 存储层：只做两件事 —— 文件 → 对象列表、对象列表 → 文件。
 *
 * 不打印菜单、不处理输入、不分配 ID。格式，PostService 不用关心。
 *
 * 文件格式（TSV + Base64）：
 *
 *   # PageHub v1
 *   id \t base64(title) \t base64(content) \t base64(author)
 *
 * Base64 只产生 A-Z a-z 0-9 + / =，不会和制表符、换行打架；
 * 代价是文件不直观，W9 换成 JSON/数据库时只需替换这个类。
 */
public class PostStorage {

    private static final String HEADER = "# PageHub v1";

    private final Path file;

    public PostStorage(Path file) {
        this.file = file;
    }

    public Path getFile() {
        return file;
    }

    /**
     * 读文件。文件不存在按空列表处理 —— 第一次运行不该报错。
     */
    public List<Post> load() {
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }

        List<Post> posts = new ArrayList<>();

        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int lineNo = 0;

            while ((line = reader.readLine()) != null) {
                lineNo++;
                // 跳过空行和 # 开头的版本头/注释，方便以后加元信息。
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }

                // -1 保留末尾空字段，否则空作者会把字段数变成 3。
                String[] parts = line.split("\t", -1);
                if (parts.length != 4) {
                    throw new StorageException("第 " + lineNo + " 行格式错误：应有 4 个字段，实际 " + parts.length);
                }

                try {
                    long id = Long.parseLong(parts[0]);
                    String title = decode(parts[1]);
                    String content = decode(parts[2]);
                    String author = decode(parts[3]);
                    posts.add(new Post(id, title, content, author));
                } catch (IllegalArgumentException e) {
                    // 同时覆盖 NumberFormatException 和 Base64 解码失败。
                    throw new StorageException("第 " + lineNo + " 行无法解析", e);
                }
            }
        } catch (IOException e) {
            throw new StorageException("读取数据文件失败：" + file, e);
        }

        return posts;
    }

    /**
     * 写文件。先写 .tmp，再原子 move —— 中途失败时旧文件仍然完整。
     */
    public void save(List<Post> posts) {
        try {
            // 路径可能没有父目录（如 posts.db），所以先取绝对路径再判空。
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");

            try (BufferedWriter writer = Files.newBufferedWriter(
                    tmp, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {

                writer.write(HEADER);
                writer.newLine();

                for (Post post : posts) {
                    writer.write(post.getId() + "\t"
                            + encode(post.getTitle()) + "\t"
                            + encode(post.getContent()) + "\t"
                            + encode(post.getAuthor()));
                    writer.newLine();
                }
            }

            try {
                Files.move(tmp, file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // 跨文件系统等场景不支持原子移动，退回普通替换。
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new StorageException("保存数据文件失败：" + file, e);
        }
    }

    private String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private String decode(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
