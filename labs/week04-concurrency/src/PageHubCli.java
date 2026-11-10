import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

/**
 * PageHub CLI v1.0
 *
 * 第四周：加菜单 7 批量导入，并给业务层的读写方法加锁。
 *
 *   PageHubCli（界面层）  —— 菜单、输入、输出
 *        ↓ 调用                        ↘ 菜单 7 批量导入
 *   PostService（业务层）  ←──────────── BatchImporter（读 TSV，批量交给 createAll）
 *        ↓ 管理
 *   PostStorage（存储层） —— 文件 ↔ List&lt;Post&gt;，UTF-8 + Base64 + 原子写入
 *        ↓
 *   data/posts.db
 *
 * 已知限制（故意保留，后面几周解决）：
 * 1. 全量重写整个文件，数据量大时效率低 —— W9 接数据库。
 * 2. 锁里含磁盘 IO，多线程导入实际是排队的 —— 先正确，再谈快。
 * 3. 不支持标签、图片 —— 后续逐步添加。
 */
public class PageHubCli {

    private static final int PREVIEW_LENGTH = 24;

    // 默认数据文件；冒烟测试用 -Dpagehub.data=... 指向临时文件，避免污染真实数据。
    private static final String DEFAULT_DATA_FILE = "data/posts.db";

    // 默认导入文件。相对路径是按「当前工作目录」解析的，
    // 从别的目录启动就会找不到 —— 所以下面加了一层候选路径兜底。
    private static final String DEFAULT_IMPORT_FILE = "samples/import-sample.tsv";

    // 不再是 final：存储初始化失败时根本不会有 service。
    private static PostService service;
    private static Path dataFile;

    public static void main(String[] args) {
        dataFile = Path.of(System.getProperty("pagehub.data", DEFAULT_DATA_FILE));

        try {
            service = new PostService(new PostStorage(dataFile));
        } catch (StorageException e) {
            System.err.println("启动失败：" + e.getMessage());
            System.exit(1);
            return;
        }

        Scanner scanner = new Scanner(System.in);
        printWelcome();

        try {
            runMenuLoop(scanner);
        } catch (StorageException e) {
            // 保存失败时内存和磁盘已经不一致，继续操作只会更乱 —— 直接退出。
            System.err.println("保存失败：" + e.getMessage());
            System.err.println("本次改动可能没有落盘，请检查目录权限后重试。");
            System.exit(1);
        } finally {
            scanner.close();
        }
    }

    private static void runMenuLoop(Scanner scanner) {
        boolean running = true;
        while (running) {
            printMenu();
            String choice = readLine(scanner, "请选择：");

            switch (choice) {
                case "1" -> publish(scanner);
                case "2" -> listPosts();
                case "3" -> search(scanner);
                case "4" -> deletePost(scanner);
                case "5" -> editPost(scanner);
                case "6" -> {
                    running = false;
                    System.out.println("\n已退出。数据已保存在 " + dataFile + "，下次见！");
                }
                case "7" -> batchImport(scanner);
                default -> System.out.println("无效选项，请输入 1-7。");
            }
        }
    }

    private static void printWelcome() {
        System.out.println("========================================");
        System.out.println("  PageHub CLI v1.0");
        System.out.println("  把学到的东西，写成能被看见的页面。");
        System.out.println("========================================");
    }

    private static void printMenu() {
        System.out.println();
        System.out.println("----- 菜单 -----");
        System.out.println("1. 发布笔记");
        System.out.println("2. 查看全部");
        System.out.println("3. 搜索");
        System.out.println("4. 删除");
        System.out.println("5. 编辑");
        System.out.println("6. 退出");
        System.out.println("7. 批量导入");
    }

    private static void publish(Scanner scanner) {
        String title = readRequired(scanner, "标题：");
        String content = readRequired(scanner, "正文：");
        String author = readLine(scanner, "作者（回车默认匿名）：");
        if (author.isBlank()) {
            author = "匿名";
        }

        // 能存多少条由 ArrayList 决定，界面层不用再管容量。
        Post post = service.create(title, content, author);
        System.out.println("发布成功，编号 #" + post.getId() + "。");
    }

    private static void listPosts() {
        List<Post> posts = service.findAll();
        if (posts.isEmpty()) {
            System.out.println("还没有笔记，先发布一条吧。");
            return;
        }

        System.out.println();
        System.out.println("共 " + posts.size() + " 条笔记：");
        for (Post post : posts) {
            printPost(post);
        }
    }

    private static void search(Scanner scanner) {
        if (service.count() == 0) {
            System.out.println("还没有笔记可搜索。");
            return;
        }

        String keyword = readRequired(scanner, "关键词：");
        List<Post> matches = service.search(keyword);

        for (Post post : matches) {
            printPost(post);
        }

        if (matches.isEmpty()) {
            System.out.println("没有找到包含「" + keyword + "」的笔记。");
        } else {
            System.out.println("共找到 " + matches.size() + " 条。");
        }
    }

    private static void deletePost(Scanner scanner) {
        if (service.count() == 0) {
            System.out.println("还没有笔记可删除。");
            return;
        }

        listPosts();
        String input = readRequired(scanner, "要删除的编号（输入 0 取消）：");

        Long id = parseId(input);
        if (id == null) {
            System.out.println("编号必须是数字。");
            return;
        }
        if (id == 0) {
            System.out.println("已取消。");
            return;
        }

        // 编号存不存在由 Service 判断，界面层不用再比 count。
        if (!service.delete(id)) {
            System.out.println("编号不存在。");
            return;
        }

        System.out.println("已删除 #" + id + "。");
    }

    private static void editPost(Scanner scanner) {
        if (service.count() == 0) {
            System.out.println("还没有笔记可编辑。");
            return;
        }

        listPosts();
        String input = readRequired(scanner, "要编辑的编号（输入 0 取消）：");

        Long id = parseId(input);
        if (id == null) {
            System.out.println("编号必须是数字。");
            return;
        }
        if (id == 0) {
            System.out.println("已取消。");
            return;
        }

        Post post = service.findById(id);
        if (post == null) {
            System.out.println("编号不存在。");
            return;
        }

        // 直接回车（空串）表示保留原值，所以这里用 readLine 而不是 readRequired。
        String newTitle = readLine(scanner, "新标题（回车保留「" + post.getTitle() + "」）：");
        String newContent = readLine(scanner, "新正文（回车保留原文）：");

        // 「空 = 保留旧值」由界面层翻译成具体值，Post.update 只负责赋值。
        String title = newTitle.isBlank() ? post.getTitle() : newTitle;
        String content = newContent.isBlank() ? post.getContent() : newContent;

        service.update(id, title, content);
        System.out.println("已更新 #" + id + "。");
    }

    /**
     * 菜单 7：从 TSV 批量导入。
     *
     * 解析交给线程池，写盘由 Service 一次完成，所以线程数只影响解析。
     * 导入失败只提示、不退出 —— 用户还能继续用 CLI，数据也没被弄脏。
     */
    private static void batchImport(Scanner scanner) {
        String pathInput = readLine(scanner, "文件路径（回车默认 " + DEFAULT_IMPORT_FILE + "）：");
        Path file = resolveImportFile(pathInput.isBlank() ? DEFAULT_IMPORT_FILE : pathInput);

        String threadsInput = readLine(scanner, "线程数（回车默认 4）：");
        int threads = 4;
        if (!threadsInput.isBlank()) {
            Long parsed = parseId(threadsInput);
            if (parsed == null || parsed < 1 || parsed > 64) {
                System.out.println("线程数需要是 1-64 之间的整数。");
                return;
            }
            threads = parsed.intValue();
        }

        try {
            BatchImporter.ImportResult result = new BatchImporter()
                    .importConcurrent(file, service, threads);
            System.out.printf("导入完成：成功 %d 条，失败 %d 条，耗时 %d ms。%n来源：%s%n",
                    result.success(), result.failed(), result.elapsedMs(), file.toAbsolutePath());
        } catch (StorageException e) {
            System.out.println("导入失败：" + e.getMessage());
        }
    }

    /**
     * 用默认文件时，按「当前目录 → 类文件所在目录 → 它的上一级」依次找。
     *
     * 起因：从 pagehub/ 根目录跑 `java -cp labs/week04-concurrency/out PageHubCli`，
     * samples/import-sample.tsv 相对当前目录并不存在，导入直接失败。
     * 用户自己输入了路径就尊重原样，不再猜。
     */
    private static Path resolveImportFile(String raw) {
        Path given = Path.of(raw);
        if (given.isAbsolute() || !DEFAULT_IMPORT_FILE.equals(raw)) {
            return given;
        }

        for (Path candidate : defaultImportCandidates()) {
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        // 都没找到：返回原值，让 BatchImporter 报出绝对路径和当前目录，用户知道该改什么。
        return given;
    }

    private static List<Path> defaultImportCandidates() {
        List<Path> candidates = new ArrayList<>();
        candidates.add(Path.of(DEFAULT_IMPORT_FILE));

        Path base = codeBaseDir();
        if (base != null) {
            candidates.add(base.resolve(DEFAULT_IMPORT_FILE));
            if (base.getParent() != null) {
                candidates.add(base.getParent().resolve(DEFAULT_IMPORT_FILE));
            }
        }
        return candidates;
    }

    /**
     * 类和 jar 所在目录：-cp out 时是 out/，java -jar 时是 jar 所在目录。
     * 拿不到（安全管理器/路径异常）就返回 null，不影响主流程。
     */
    private static Path codeBaseDir() {
        try {
            Path location = Path.of(PageHubCli.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return Files.isDirectory(location) ? location : location.getParent();
        } catch (Exception e) {
            return null;
        }
    }

    private static void printPost(Post post) {
        System.out.printf("#%d  %s  by %s%n", post.getId(), post.getTitle(), post.getAuthor());
        System.out.println("     " + post.preview(PREVIEW_LENGTH));
    }

    /**
     * 把用户输入的编号解析成 long；不是数字时返回 null。
     * 调用方必须先判 null，再参与比较，避免拆箱空指针。
     */
    private static Long parseId(String input) {
        try {
            return Long.parseLong(input);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String readRequired(Scanner scanner, String prompt) {
        while (true) {
            String value = readLine(scanner, prompt);
            if (!value.isBlank()) {
                return value;
            }
            System.out.println("不能为空，请重新输入。");
        }
    }

    private static String readLine(Scanner scanner, String prompt) {
        System.out.print(prompt);

        // 管道输入提前结束（EOF）时，Scanner.nextLine() 会抛 NoSuchElementException，
        // 而 main 只兜 StorageException —— 于是进程直接崩，IDE 里就显示「运行失败」。
        // 这里当成「用户按了 Ctrl-D」处理：干净退出。
        if (!scanner.hasNextLine()) {
            System.out.println();
            System.out.println("输入已结束，退出。");
            System.exit(0);
        }

        return scanner.nextLine().trim();
    }
}
