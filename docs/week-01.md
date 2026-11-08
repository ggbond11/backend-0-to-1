# W1：Java 基础语法与第一个 CLI

> 本周目标：不靠框架，用最基础的语法写出一个能增删查的内容管理器。  
> 产物：`labs/week01-cli/src/PageHubCli.java`。

---

## 1. 先跑起来

```bash
cd outputs/pagehub
source scripts/java-env.sh
cd labs/week01-cli
./run.sh
```

看到菜单后，按 1 发布一条笔记，再按 2 查看。

---

## 2. 这个程序由什么组成

```text
PageHubCli
├── main            程序入口，循环显示菜单
├── publish         发布：读标题/正文/作者，存进数组
├── listPosts       查看：遍历数组，打印摘要
├── search          搜索：标题/正文/作者包含关键词
├── deletePost      删除：把后面的元素往前挪
├── preview         截断正文，生成摘要
└── readLine/readRequired  输入工具
```

### 2.1 为什么用三个数组

```java
static String[] titles = new String[MAX_POSTS];
static String[] contents = new String[MAX_POSTS];
static String[] authors = new String[MAX_POSTS];
static int count = 0;
```

一条笔记有标题、正文、作者。零基础阶段先学「数组 + 下标」：

```text
titles[0]   contents[0]   authors[0]   → 第 1 条
titles[1]   contents[1]   authors[1]   → 第 2 条
```

这样写很原始，但能让你看清「数据是怎么存的」。下周会用 `Post` 对象把它重构掉。

### 2.2 为什么用 static

`main` 是 static 方法，不能直接调用普通方法。第一周先用 static，避免引入 `new` 和对象的概念：

```java
static void listPosts() { ... }

public static void main(String[] args) {
    listPosts(); // 可以直接调用
}
```

下周学了面向对象，再把这些方法变成 `PostService` 的实例方法。

### 2.3 菜单循环

```java
boolean running = true;
while (running) {
    printMenu();
    String choice = scanner.nextLine().trim();
    switch (choice) {
        case "1" -> publish(scanner);
        // ...
        case "5" -> running = false;
        default -> System.out.println("无效选项");
    }
}
```

你需要理解的三件事：

1. `while` 让程序一直运行，直到用户选 5；
2. `scanner.nextLine()` 每次读一整行；
3. `switch` 根据字符串走不同分支。

### 2.4 删除为什么要循环挪动

数组长度固定，不能真的「删掉」中间一个位置。做法是：

```text
删除 #2：
[ A ][ B ][ C ][ D ][   ]
       ↑
[ A ][ C ][ D ][   ][   ]
```

把 C 挪到 B 的位置，D 挪到 C 的位置，最后把末尾置空，`count--`。

这也是为什么删除后编号会变：编号就是下标，下标变了，ID 就变了。下周用 `Post.id` 解决。

---

## 3. 五个必须掌握的知识点

### 3.1 变量与类型

```java
int count = 0;          // 整数
String title = "Redis"; // 字符串（引用类型）
boolean running = true; // 布尔
```

### 3.2 数组

```java
String[] titles = new String[100]; // 长度 100，下标 0..99
titles[0] = "第一篇";
System.out.println(titles.length); // 100
```

常见错误：`titles[100] = ...` 会抛 `ArrayIndexOutOfBoundsException`。

### 3.3 方法

```java
static String preview(String text) {
    if (text.length() <= 24) return text;
    return text.substring(0, 24) + "...";
}
```

方法 = 名字 + 参数 + 返回值。把重复逻辑抽出来，主流程才读得懂。

### 3.4 Scanner 输入

```java
Scanner scanner = new Scanner(System.in);
String line = scanner.nextLine(); // 读一整行
```

**坑**：如果先用 `nextInt()` 读数字，再 `nextLine()`，会读到一个空行。因为 `nextInt()` 不消费换行符。第一周统一用 `nextLine()`，需要数字时再 `Integer.parseInt()`。

### 3.5 字符串比较

```java
String a = "redis";
String b = "redis";
a == b        // 可能是 false（比较引用）
a.equals(b)   // true（比较内容）
```

规则：**字符串内容比较永远用 `equals`**。忽略大小写用 `equalsIgnoreCase`。

---

## 4. 三个常见坑

1. **数组越界**：`count` 是「已存数量」，最后一个元素是 `count - 1`。
2. **空输入**：标题/正文用 `readRequired` 循环，直到非空。
3. **删除后编号变化**：这是本版本的已知限制，下周用对象 + 唯一 ID 修掉。

---

## 5. 练习（必须动手）

### 练习 1：增加「编辑」功能

菜单加一项 `5. 编辑`，输入编号后修改标题和正文。  
提示：先 `listPosts()`，再读编号，校验 `1 <= id <= count`。

### 练习 2：按作者筛选

输入作者名，只显示该作者的笔记。  
提示：和 `search` 几乎一样，只是比较 `authors[i]`。

### 练习 3：按标题排序

把笔记按标题的字典序排序后输出。  
提示：可以先复制标题数组，用 `Arrays.sort`；但要注意正文和作者也要跟着换，想一想怎么处理（这题会自然引出下周的 `Post` 对象）。

### 练习 4：补边界测试

至少测试：

- 空标题、空正文；
- 删除不存在的编号；
- 删除编号输入字母；
- 搜索不存在的关键词；
- 连续发布 100 条后再发一条。

把你遇到的报错记到 `docs/learning-log.md`。

---

## 6. 验收标准

- [ ] 能不看代码，说出 `main` / `publish` / `listPosts` / `search` / `deletePost` 各自做什么。
- [ ] 能解释为什么删除后编号会变化。
- [ ] 能独立加上「编辑」功能。
- [ ] 能说出 `==` 和 `equals` 的区别。
- [ ] 程序能连续运行，输入错误不崩溃。

---

## 7. 本周内容选题

- 小红书：《0 基础学 Java 第 1 天：环境搭建 + 第一个程序》
- 小红书：《用数组写一个能增删查的小工具》
- 公众号：《从 0 写一个命令行内容管理器：变量、数组、方法与输入》

写文章时重点讲「为什么这么设计」，而不是贴完整代码。
