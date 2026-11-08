# W2：面向对象重构

> 本周目标：把 W1 的「三个平行数组 + 一堆 static 方法」重构成 `Post` + `PostService` + `PageHubCli`。  
> 产物：`labs/week02-oop/`，功能不变，但 ID 稳定、结构可扩展。

---

## 1. 先看清 W1 的问题

```java
static String[] titles = new String[100];
static String[] contents = new String[100];
static String[] authors = new String[100];
static int count = 0;
```

一条笔记的信息被拆成三个数组，靠「同一个下标」关联：

```text
titles[0]   contents[0]   authors[0]   → 第 1 条
titles[1]   contents[1]   authors[1]   → 第 2 条
```

问题：

1. 删除时要同时挪三个数组，漏一个就错位；
2. 编号就是下标，删除后编号会变；
3. 所有方法都是 `static`，数据和行为绑在类上，没法创建多个独立实例；
4. `PageHubCli` 同时负责菜单、输入、校验、存储、搜索，职责太多。

W2 要做的不是「加功能」，而是**换一种组织数据的方式**。

---

## 2. 目标结构

```text
PageHubCli（界面层）
    ↓ 调用
PostService（业务层）
    ↓ 管理
List<Post>（数据层）
```

| 类 | 职责 | 不应该做什么 |
|---|---|---|
| `Post` | 表示一条笔记，保存字段，提供摘要/更新方法 | 不读 `Scanner`，不打印菜单 |
| `PostService` | 管理集合，负责增删改查、分配 ID | 不读输入，不关心菜单 |
| `PageHubCli` | 菜单、输入、输出、调用 Service | 不直接操作集合，不写业务规则 |

这就是最朴素的「分层」。后面学 Spring Boot，你会看到同样的分层：Controller → Service → Repository。

---

## 3. 类与对象

### 3.1 类 vs 对象

- **类**是模板：`Post` 描述「一条笔记有哪些字段、能做什么」。
- **对象**是实例：`new Post(1, "标题", "正文", "作者")` 创建出来的一条具体笔记。

```java
Post a = new Post(1, "Redis 入门", "缓存穿透...", "阿舟");
Post b = new Post(2, "MySQL 索引", "B+ 树...", "阿舟");

System.out.println(a.getTitle()); // Redis 入门
System.out.println(b.getTitle()); // MySQL 索引
```

`a` 和 `b` 是同一个类的两个对象，各自有独立的数据。

### 3.2 `this`

```java
public Post(long id, String title, String content, String author) {
    this.id = id;
    this.title = title;
    this.content = content;
    this.author = author;
}
```

`this.id` 是「当前对象的 id 字段」，右边的 `id` 是构造方法参数。同名时用 `this` 区分。

### 3.3 封装

字段用 `private`，外部只能通过方法访问：

```java
public class Post {
    private final long id;      // 创建后不变
    private String title;
    private String content;
    private String author;

    public long getId() { return id; }
    public String getTitle() { return title; }
    // ...
}
```

好处：

- 外部不能随便把 `title` 改成 `null`；
- 以后要在 `update` 里加校验、打日志，只改一个地方；
- 字段可以改名字，不影响调用方。

---

## 4. Post 类骨架

```java
public class Post {
    private final long id;
    private String title;
    private String content;
    private String author;

    public Post(long id, String title, String content, String author) {
        this.id = id;
        this.title = title;
        this.content = content;
        this.author = author;
    }

    public long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getContent() {
        return content;
    }

    public String getAuthor() {
        return author;
    }

    public void update(String title, String content) {
        this.title = title;
        this.content = content;
    }

    public String preview(int maxLength) {
        // TODO: 超过 maxLength 时截断并加 "..."
    }
}
```

注意：

- `id` 是 `final`，创建后不能改；
- `update` 只负责赋值，不负责判断「空字符串要不要保留」——那是界面层的输入语义；
- `preview` 从 CLI 搬到 `Post`，因为它描述的是「一条笔记如何展示自己」。

---

## 5. PostService 类骨架

```java
import java.util.ArrayList;
import java.util.List;

public class PostService {
    private final List<Post> posts = new ArrayList<>();
    private long nextId = 1;

    public Post create(String title, String content, String author) {
        // TODO: new Post(nextId++, ...), add 到 posts, 返回
    }

    public List<Post> findAll() {
        // TODO: 返回一个副本，避免外部直接改内部集合
    }

    public Post findById(long id) {
        // TODO: 遍历 posts，找到 id 相同的返回；找不到返回 null
    }

    public List<Post> search(String keyword) {
        // TODO: 标题/正文/作者包含关键词，忽略大小写
    }

    public boolean update(long id, String title, String content) {
        // TODO: findById，找不到返回 false；找到则 post.update(...)，返回 true
    }

    public boolean delete(long id) {
        // TODO: 找到并删除，返回是否删除成功
    }

    public int count() {
        return posts.size();
    }
}
```

### 5.1 为什么用 `List<Post>` 而不是数组

```java
List<Post> posts = new ArrayList<>();
posts.add(post);          // 追加
posts.get(0);             // 按下标取
posts.size();             // 当前数量
posts.remove(0);          // 按下标删
```

`ArrayList` 内部还是数组，但它帮你处理了扩容和挪动。你只需要关心「集合里有什么」，不用维护 `count`。

### 5.2 为什么 `nextId++` 能解决 ID 变化

```java
Post post = new Post(nextId++, title, content, author);
```

- 第 1 条：id=1，nextId 变 2；
- 第 2 条：id=2，nextId 变 3；
- 删除第 1 条：集合里只剩 id=2，nextId 仍然是 3；
- 再发一条：id=3。

**删除不会让 ID 回退，也不会让后面的笔记改号。** 这就是「稳定 ID」。

### 5.3 `findById` 是 O(n)

```java
for (Post post : posts) {
    if (post.getId() == id) {
        return post;
    }
}
return null;
```

数据量小的时候完全够用。等数据量大了，可以加一个 `Map<Long, Post>` 做索引——这是后面「用空间换时间」的伏笔。

---

## 6. 重构步骤

### Step 1：复制 W1 代码

```bash
cd outputs/pagehub/labs
cp -r week01-cli week02-oop
cd week02-oop
```

### Step 2：新建 `Post.java`

把字段、构造方法、getter、`update`、`preview` 放进去。  
删掉 `PageHubCli` 里的 `titles` / `contents` / `authors`。

### Step 3：新建 `PostService.java`

把 `publish` / `listPosts` / `search` / `deletePost` / `editPost` 里的数据操作搬进来。  
`PageHubCli` 只保留输入输出。

### Step 4：改写 `PageHubCli`

```java
private static final PostService service = new PostService();
```

- 发布：`service.create(title, content, author)`
- 列表：`for (Post post : service.findAll())`
- 搜索：`service.search(keyword)`
- 编辑：先 `findById`，空回车用旧值，再 `service.update(...)`
- 删除：`service.delete(id)`

### Step 5：改编译脚本

`run.sh` 和 `smoke-test.sh` 里的：

```bash
javac -encoding UTF-8 -d out src/PageHubCli.java
```

改成：

```bash
javac -encoding UTF-8 -d out src/*.java
```

### Step 6：补测试

在冒烟测试里加这个场景：

```text
发布 A（id=1）
发布 B（id=2）
删除 id=1
再发布 C → 应该是 id=3，而不是 id=2
编辑 id=2 → 仍然改的是 B
```

这个场景能同时验证「稳定 ID」和「删除后不串号」。

---

## 7. 验收标准

- [ ] `Post` 字段全部 `private`，`id` 是 `final`。
- [ ] `Post` 有构造方法、getter、`update`、`preview`。
- [ ] `PostService` 用 `List<Post>` 和 `nextId`，没有数组和 `count`。
- [ ] `PageHubCli` 不直接操作集合，只调用 Service。
- [ ] 删除 id=1 后，id=2 仍然是 2；新发布的 id=3。
- [ ] 编辑、搜索、删除、列表全部正常。
- [ ] `./smoke-test.sh` 通过。

---

## 8. 常见坑

1. **`List.remove(int)` vs `remove(Object)`**  
   `posts.remove(1)` 删的是下标 1；`posts.remove(post)` 删的是对象。想按 id 删，先 `findById` 再 `remove(post)`，或者用下标循环。

2. **直接返回内部集合**  
   `return posts;` 会让外部能 `clear()` 你的数据。返回 `new ArrayList<>(posts)` 或 `List.copyOf(posts)`。

3. **`nextId` 在删除时被重置**  
   只在创建时 `nextId++`，删除时不要动它。

4. **把 `Scanner` 传进 Service**  
   Service 不应该知道「用户怎么输入」。它只接收已经校验好的参数。

5. **`==` 比较字符串**  
   id 是 `long`，用 `==` 没问题；字符串内容一律用 `equals`。

6. **空回车语义**  
   「空 = 保留原值」是界面层的规则，不要写进 `Post.update`。`Post` 只负责「把值改成什么」。

---

## 9. 内容选题

- 小红书：《三个数组 vs 一个对象：我第一次重构》
- 小红书：《为什么删除后 ID 会变？》
- 公众号：《从数组到对象：一次后端初学者必须经历的重构》

文章结构建议：

1. W1 的写法与三个问题；
2. 类、对象、封装分别解决什么；
3. 稳定 ID 的设计；
4. 分层：UI / Service / Domain；
5. 重构前后的代码对比；
6. 下一步：文件持久化。

---

## 10. 面试延伸

- 为什么领域对象不应该依赖 `Scanner`？
- 为什么 Service 返回集合副本？
- `findById` 是 O(n)，数据量大时怎么优化？（`Map<Long, Post>`）
- 如果多线程同时创建，`nextId++` 会有什么问题？（W4 并发会讲）
