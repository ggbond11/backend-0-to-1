# W3：文件持久化

> 本周目标：把 `List<Post>` 从内存搬到磁盘。  
> 验收标准：关掉程序再打开，数据还在；删除后重启，ID 不回退；文件损坏时给出明确错误，而不是一堆堆栈。

---

## 1. 为什么现在做持久化

W2 结束时，程序结构已经清楚了：

```text
PageHubCli → PostService → List<Post>
```

但 `List<Post>` 在内存里，进程一退出就没了。真实后端不会这样：数据要落到数据库/文件，服务重启后还能恢复。

这一步会接触四个后端核心概念：

| 概念 | 本周对应 |
|---|---|
| 序列化 / 反序列化 | 对象 ↔ 文本行 |
| 文件 IO | `Files` / `BufferedReader` / `BufferedWriter` |
| 异常处理 | `IOException` → `StorageException` |
| 原子写入 | 先写临时文件，再 `move` 替换 |

---

## 2. 为什么先不用 JSON

JSON 更适合接口，但需要库、转义规则和解析器。W3 的重点不是 JSON 语法，而是「对象怎么变成字节、怎么安全地写回磁盘」。

所以本周用一个**自己能完全看懂**的格式：

```text
# PageHub v1
1	5L2g5aW977yM5LiW55WM	5raI5oGv...
```

每行四个字段，用制表符 `\t` 分隔：

```text
id \t base64(title) \t base64(content) \t base64(author)
```

为什么用 Base64：

- 标题/正文可能包含制表符、换行、引号、中文；
- Base64 只产生 `A-Z a-z 0-9 + / =`，不会和分隔符冲突；
- 编解码各一行，注意力可以放在 IO 和异常上。

代价：文件不直观，不能直接改。可以接受；W9 会用 Jackson/数据库替换掉这层。

**关键思想**：存储格式是可替换的，`PostService` 不应该关心文件里是 TSV 还是 JSON。

---

## 3. 新增 StorageException

`IOException` 是受检异常，而且消息通常是英文路径/系统错误。直接抛给用户不友好。

```java
public class StorageException extends RuntimeException {
    public StorageException(String message) {
        super(message);
    }

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

为什么用 `RuntimeException`：

- 不想让每个 Service 方法都写 `throws StorageException`；
- 在 CLI 的最外层统一捕获，打印友好提示；
- 保留 `cause`，需要排查时能看到原始 `IOException`。

这是一个取舍。真实项目里也有用受检异常的写法；关键是团队统一。

---

## 4. PostStorage：load

### 4.1 职责

`PostStorage` 只做两件事：

- `List<Post> load()`：文件 → 对象列表；
- `void save(List<Post> posts)`：对象列表 → 文件。

它不打印菜单，不处理用户输入，也不分配 ID。

### 4.2 骨架

```java
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

public class PostStorage {

    private final Path file;

    public PostStorage(Path file) {
        this.file = file;
    }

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
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }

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
                    throw new StorageException("第 " + lineNo + " 行无法解析", e);
                }
            }
        } catch (IOException e) {
            throw new StorageException("读取数据文件失败：" + file, e);
        }

        return posts;
    }

    private String decode(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
```

### 4.3 这里在教什么

- `Files.newBufferedReader` + try-with-resources：自动关闭文件句柄；
- `readLine()` 返回 `null` 表示读完；
- 跳过空行和 `#` 注释，方便以后加版本头；
- `split("\t", -1)` 的 `-1` 保留末尾空字段；
- 行号从 1 开始，报错时用户能定位；
- `IllegalArgumentException` 覆盖 `Long.parseLong` 和 Base64 解码失败；
- 捕获 `IOException` 后包装成 `StorageException`，保留 `cause`。

---

## 5. PostStorage：save 与原子写入

### 5.1 最朴素的写法

```java
Files.write(file, lines, StandardCharsets.UTF_8);
```

问题：写到一半进程被杀/磁盘满，文件就损坏了，原数据也没了。

### 5.2 正确姿势：临时文件 + 原子移动

```java
public void save(List<Post> posts) {
    try {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");

        try (BufferedWriter writer = Files.newBufferedWriter(
                tmp, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {

            writer.write("# PageHub v1");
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
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    } catch (IOException e) {
        throw new StorageException("保存数据文件失败：" + file, e);
    }
}

private String encode(String value) {
    return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
}
```

### 5.3 为什么这样安全

```text
写 tmp 文件（旧文件不动）
        ↓
写完、flush、close
        ↓
原子 move 覆盖旧文件
```

- 写 tmp 失败：旧文件完好；
- 进程在写 tmp 时被杀：旧文件完好，最多留下一个 `.tmp`；
- move 是同一文件系统内的原子操作：要么旧文件，要么新文件，不会出现半个文件。

这是后端「先写临时文件再替换」的常见套路，配置文件、日志滚动、数据库 WAL 都能看到类似思想。

---

## 6. 改 PostService

### 6.1 构造时加载

```java
public class PostService {
    private final List<Post> posts = new ArrayList<>();
    private final PostStorage storage;
    private long nextId = 1;

    public PostService(PostStorage storage) {
        this.storage = storage;
        posts.addAll(storage.load());

        // 关键：重启后不能从 1 开始，否则会复用旧 ID。
        nextId = posts.stream()
                .mapToLong(Post::getId)
                .max()
                .orElse(0) + 1;
    }
}
```

### 6.2 每次修改后保存

```java
public Post create(String title, String content, String author) {
    Post post = new Post(nextId++, title, content, author);
    posts.add(post);
    storage.save(posts);
    return post;
}

public boolean update(long id, String title, String content) {
    Post post = findById(id);
    if (post == null) return false;
    post.update(title, content);
    storage.save(posts);
    return true;
}

public boolean delete(long id) {
    Post post = findById(id);
    if (post == null) return false;
    posts.remove(post);
    storage.save(posts);
    return true;
}
```

### 6.3 如果 save 失败怎么办

当前取舍：**抛出 `StorageException`，CLI 打印错误并退出。**

因为进程退出后内存状态也没了，所以不需要在内存里回滚。真实服务不退出，就要考虑：

- 先写数据库再更新内存；
- 或者内存修改后保存失败，回滚内存；
- 或者引入重试/补偿。

W3 先不展开，但要知道这个不一致存在。

---

## 7. 改 PageHubCli

启动时创建 Storage，并捕获异常：

```java
public static void main(String[] args) {
    Path dataFile = Path.of(System.getProperty("pagehub.data", "data/posts.db"));

    try {
        service = new PostService(new PostStorage(dataFile));
    } catch (StorageException e) {
        System.err.println("启动失败：" + e.getMessage());
        System.exit(1);
        return;
    }

    // ...原来的菜单循环
}
```

用系统属性 `pagehub.data` 是为了让冒烟测试可以指定独立文件，不污染真实数据：

```bash
java -Dpagehub.data=out/test-posts.db -cp out PageHubCli
```

---

## 8. 验收标准

### 功能

- [ ] 发布 2 条 → 退出 → 重新启动 → 还能看到 2 条。
- [ ] 删除 id=1 → 退出 → 重启 → id=2 仍然是 2。
- [ ] 删除 id=1 后新发布 → 新 ID 是 3，不是 2。
- [ ] 编辑后退出重启，修改仍在。
- [ ] 搜索、列表、删除、编辑全部正常。

### 异常

- [ ] `data/posts.db` 不存在时，启动不报错，按空列表处理。
- [ ] 文件里有一行格式错误时，启动提示「第 N 行格式错误」，不打印原始堆栈。
- [ ] 数据目录不存在时，第一次保存能自动创建。
- [ ] 保存过程中旧文件不会被破坏（可以手动检查 `.tmp` 逻辑）。

### 测试

- [ ] `smoke-test.sh` 用独立数据文件，重复运行结果一致。
- [ ] 至少有两个独立的 `java` 进程，模拟「重启」。

---

## 9. 冒烟测试建议

不要把所有场景塞进一次进程。用多次 `java` 调用模拟重启：

```bash
DATA="out/test-posts-$$.db"

# 第一次启动：发布 2 条
printf '1\nA\nAA\n\n1\nB\nBB\n\n6\n' | java -Dpagehub.data="$DATA" -cp out PageHubCli

# 第二次启动：应该看到 2 条
printf '2\n6\n' | java -Dpagehub.data="$DATA" -cp out PageHubCli

# 第三次启动：删除 id=1，再发布 C
printf '4\n1\n1\nC\nCC\n\n6\n' | java -Dpagehub.data="$DATA" -cp out PageHubCli

# 第四次启动：应该看到 B(#2) 和 C(#3)
printf '2\n6\n' | java -Dpagehub.data="$DATA" -cp out PageHubCli
```

断言：

- 第二次输出包含 `共 2 条笔记`；
- 第四次输出包含 `#2  B` 和 `#3  C`；
- 第四次不包含 `#1`。

---

## 10. 常见坑

1. **`file.getParent()` 为 null**  
   如果路径是 `posts.db`，没有父目录。用 `toAbsolutePath().getParent()` 并判空。

2. **忘记 `TRUNCATE_EXISTING`**  
   新内容比旧内容短时，文件尾部会残留旧数据。用 `TRUNCATE_EXISTING` 或每次写新 tmp。

3. **重启后 `nextId` 从 1 开始**  
   必须 `maxId + 1`，否则新笔记会和旧笔记撞 ID。

4. **直接 `Files.write(file, ...)`**  
   写一半失败会损坏原文件。用临时文件 + move。

5. **吞掉异常**  
   `catch (IOException e) { }` 会让问题消失但数据没保存。至少包装成 `StorageException` 并保留 cause。

6. **Base64 用了默认字符集**  
   必须显式 `StandardCharsets.UTF_8`，否则跨平台可能乱码。

7. **测试污染真实数据**  
   用 `-Dpagehub.data=...` 指向 `out/` 下的临时文件。

---

## 11. 内容选题

- 小红书：《程序一关数据就没了？给 CLI 加持久化》
- 小红书：《为什么写文件要先写 .tmp 再改名》
- 公众号：《从内存到磁盘：文件 IO、异常与原子写入》

文章可以重点讲：

1. 为什么不能直接 `Files.write`；
2. 临时文件 + 原子移动的时序图；
3. 重启后 `nextId` 为什么要 `max + 1`；
4. 存储格式（TSV/Base64）与 JSON 的取舍。

---

## 12. 面试延伸

- 什么是原子操作？`ATOMIC_MOVE` 能保证什么？
- 如果两台机器同时写同一个文件会怎样？（引出分布式锁/数据库）
- 为什么数据库需要事务和 WAL？
- 如果保存失败但内存已修改，如何保证一致性？
- Base64 解决了什么问题？代价是什么？
