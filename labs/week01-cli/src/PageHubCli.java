import java.util.Scanner;

/**
 * PageHub CLI v0.1
 *
 * 第一周：用数组和方法实现一个内存版内容管理器。
 *
 * 已知限制（故意保留，后面几周解决）：
 * 1. 数据只存在内存，退出即丢失 —— W3 用文件 IO 持久化。
 * 2. 用数组下标当编号，删除后编号会变化 —— W2 用 Post 对象 + 唯一 ID。
 * 3. 不支持标签、图片 —— 后续逐步添加。
 */
public class PageHubCli {

    private static final int MAX_POSTS = 100;
    private static final int PREVIEW_LENGTH = 24;

    // 三条平行数组：同一个下标 i 的三个值，组成一条笔记。
    private static final String[] titles = new String[MAX_POSTS];
    private static final String[] contents = new String[MAX_POSTS];
    private static final String[] authors = new String[MAX_POSTS];

    // 当前已经存了多少条。有效下标是 0 .. count - 1。
    private static int count = 0;

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);
        printWelcome();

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
                    System.out.println("\n已退出。数据只保存在内存里，下次见！");
                }
                default -> System.out.println("无效选项，请输入 1-6。");
            }
        }

        scanner.close();
    }

    private static void printWelcome() {
        System.out.println("========================================");
        System.out.println("  PageHub CLI v0.1");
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
    }

    private static void publish(Scanner scanner) {
        if (count >= MAX_POSTS) {
            System.out.println("存储已满（最多 " + MAX_POSTS + " 条）。");
            return;
        }

        String title = readRequired(scanner, "标题：");
        String content = readRequired(scanner, "正文：");
        String author = readLine(scanner, "作者（回车默认匿名）：");
        if (author.isBlank()) {
            author = "匿名";
        }

        titles[count] = title;
        contents[count] = content;
        authors[count] = author;
        count++;

        System.out.println("发布成功，编号 #" + count + "。");
    }

    private static void listPosts() {
        if (count == 0) {
            System.out.println("还没有笔记，先发布一条吧。");
            return;
        }

        System.out.println();
        System.out.println("共 " + count + " 条笔记：");
        for (int i = 0; i < count; i++) {
            System.out.printf("#%d  %s  by %s%n", i + 1, titles[i], authors[i]);
            System.out.println("     " + preview(contents[i]));
        }
    }

    private static void search(Scanner scanner) {
        if (count == 0) {
            System.out.println("还没有笔记可搜索。");
            return;
        }

        String keyword = readRequired(scanner, "关键词：").toLowerCase();
        int matches = 0;

        for (int i = 0; i < count; i++) {
            boolean hit = titles[i].toLowerCase().contains(keyword)
                    || contents[i].toLowerCase().contains(keyword)
                    || authors[i].toLowerCase().contains(keyword);

            if (hit) {
                matches++;
                System.out.printf("#%d  %s  by %s%n", i + 1, titles[i], authors[i]);
                System.out.println("     " + preview(contents[i]));
            }
        }

        if (matches == 0) {
            System.out.println("没有找到包含「" + keyword + "」的笔记。");
        } else {
            System.out.println("共找到 " + matches + " 条。");
        }
    }

    private static void deletePost(Scanner scanner) {
        if (count == 0) {
            System.out.println("还没有笔记可删除。");
            return;
        }

        listPosts();
        String input = readRequired(scanner, "要删除的编号（输入 0 取消）：");

        int id;
        try {
            id = Integer.parseInt(input);
        } catch (NumberFormatException e) {
            System.out.println("编号必须是数字。");
            return;
        }

        if (id == 0) {
            System.out.println("已取消。");
            return;
        }
        if (id < 1 || id > count) {
            System.out.println("编号不存在。");
            return;
        }

        // 数组删除：把后面的元素依次往前挪一位。
        int index = id - 1;
        for (int i = index; i < count - 1; i++) {
            titles[i] = titles[i + 1];
            contents[i] = contents[i + 1];
            authors[i] = authors[i + 1];
        }

        titles[count - 1] = null;
        contents[count - 1] = null;
        authors[count - 1] = null;
        count--;

        System.out.println("已删除 #" + id + "。");
    }

    private static void editPost(Scanner scanner) {
        if (count == 0) {
            System.out.println("还没有笔记可编辑。");
            return;
        }

        listPosts();
        String input = readRequired(scanner, "要编辑的编号（输入 0 取消）：");

        int id;
        try {
            id = Integer.parseInt(input);
        } catch (NumberFormatException e) {
            System.out.println("编号必须是数字。");
            return;
        }

        if (id == 0) {
            System.out.println("已取消。");
            return;
        }
        if (id < 1 || id > count) {
            System.out.println("编号不存在。");
            return;
        }

        // 直接回车（空串）表示保留原值，所以这里用 readLine 而不是 readRequired。
        int index = id - 1;
        String newTitle = readLine(scanner, "新标题（回车保留「" + titles[index] + "」）：");
        String newContent = readLine(scanner, "新正文（回车保留原文）：");

        if (!newTitle.isBlank()) {
            titles[index] = newTitle;
        }
        if (!newContent.isBlank()) {
            contents[index] = newContent;
        }

        System.out.println("已更新 #" + id + "。");
    }

    private static String preview(String text) {
        if (text.length() <= PREVIEW_LENGTH) {
            return text;
        }
        return text.substring(0, PREVIEW_LENGTH) + "...";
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
        return scanner.nextLine().trim();
    }
}
