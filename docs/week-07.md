# W7：MySQL：一条查询是怎么被索引、事务和日志接住的

> 本周目标：把 W3 的「文件 + 自己写解析」升级成真正的关系数据库。理解 B+ 树索引、聚簇索引与回表、事务隔离与 MVCC、redo/undo/binlog，并能用 `EXPLAIN ANALYZE` 解释一条 SQL 为什么快或慢。  
> 产物：`labs/week07-mysql/` 的 100 万行实验库 + 9 组可复现实验 + `notes/experiments.md` 的真实输出。  
> 起点：W3 的 `PostStorage`（TSV + Base64 + 全量读写）和 W4 的并发导入。  
> 本周不写 Spring、不接 MyBatis，先用 `mysql` 客户端把数据库本身摸清楚。

---

## 本周怎么用这份讲义

W7 的概念密度比 W6 高，而且很多结论必须靠数据验证。建议拆成 6 天：

| 天 | 输入 | 动手 |
|---|---|---|
| 周一 | 关系模型、表设计、范式 | 读 `init/01-schema.sql`，画出 9 张表的 ER 图 |
| 周二 | SQL：CRUD / JOIN / GROUP BY / 窗口函数 | 手写 20 条 PageHub 查询，不看答案 |
| 周三 | B+ 树、聚簇索引、二级索引、回表 | 跑实验 1–2，记录 `EXPLAIN ANALYZE` |
| 周四 | 联合索引、最左前缀、索引失效 | 跑实验 3–6，自己改条件做对照 |
| 周五 | 事务、隔离级别、MVCC、间隙锁 | 跑实验 8.8–8.10，两个终端同时操作 |
| 周六 | redo/undo/binlog、慢查询 | 读日志章节，跑实验 8.11，整理笔记 |
| 周日 | 输出 | 公众号 / 小红书提纲或成稿 |

只有 8 小时的话，走最小路径：

```text
第 2 节（表设计）
  + 第 3.2–3.5 节（CRUD / JOIN / GROUP BY）
  + 第 4.1–4.7 节（B+ 树 / 聚簇 / 回表 / 覆盖 / 最左前缀）
  + 第 5.1–5.4 节（ACID / 隔离级别 / MVCC）
  + 第 8.1–8.4 节（四个索引实验）
```

日志（第 6 节）和间隙锁（第 5.6 节）可以放到周末补，但 **实验 8.1 必须自己跑一遍**。看别人写「全表扫描 1 秒、索引 0.01 毫秒」，和自己盯着 `rows=1048576` 变成 `rows=19`，是两种理解。

---

## 1. 为什么 W7 学数据库

### 1.1 W3 的文件存储，在哪里撞墙

W3 的 `PostStorage` 做了三件事：启动时把整个 TSV 读进内存、查询在 `ArrayList` 上遍历、保存时全量重写。

数据量小的时候它很好：简单、可调试、没有依赖。但把 `count` 从 100 加到 100 万，会同时遇到四个问题：

| 问题 | 文件方案的现实 |
|---|---|
| 查询 | `WHERE author_id = 12345` 要遍历 100 万条，O(n) |
| 并发 | 两个线程同时写，要么加锁排队，要么互相覆盖 |
| 崩溃 | 写到一半断电，文件处于「半新半旧」状态 |
| 事务 | 发帖要同时写 post、tag、feed，任何一步失败都要能整体回滚 |

你当然可以自己实现：建倒排索引、写 WAL、做 MVCC、加锁……做完之后，你得到的就是一个数据库。W7 不再重复造，而是学会**使用和诊断**它。

### 1.2 数据库替你接住的四件事

```text
应用
  │  SQL
  ▼
┌─────────────────────────────────────────────┐
│ 连接管理 / 权限                              │
│ 解析器 → 优化器 → 执行器                     │  ← Server 层
├─────────────────────────────────────────────┤
│ 事务 / 锁 / MVCC                             │
│ Buffer Pool（内存里的页）                    │
│ B+ 树索引 / 聚簇索引                         │
│ redo log / undo log / binlog                 │  ← 存储引擎层 + 日志
└─────────────────────────────────────────────┘
  │  16KB 页
  ▼
磁盘
```

1. **定位**：B+ 树把「找一行」从 O(n) 变成 O(log n)，100 万行只要 3 次页访问。
2. **并发**：锁 + MVCC 让读写可以并行，且各自看到一致的快照。
3. **持久**：redo log 先落盘，崩溃后能重放；binlog 还能做主从和按时间点恢复。
4. **回滚**：undo log 记录反向操作，事务失败时把数据改回去。

这四件事，正好对应本周的四块：索引、事务、日志、执行计划。

### 1.3 一条查询的完整路径

以 PageHub 的「作者主页」为例：

```sql
SELECT id, title, created_at
FROM posts
WHERE author_id = 12345 AND status = 1
ORDER BY created_at DESC
LIMIT 20;
```

它大致经历：

```mermaid
flowchart LR
    A[客户端] -->|TCP 3306| B[连接线程]
    B --> C[解析 SQL<br/>语法树]
    C --> D[优化器<br/>选索引/ join 顺序]
    D --> E[执行器]
    E --> F[InnoDB]
    F --> G{Buffer Pool<br/>有页吗?}
    G -->|有| H[内存读]
    G -->|没有| I[磁盘读 16KB 页]
    I --> H
    H --> J[二级索引<br/>author_id=12345]
    J --> K[拿到主键]
    K --> L[回表取 title/status]
    L --> M[排序/过滤/LIMIT]
    M --> A
```

W5 关心「请求怎么到服务端」，W6 关心「服务端怎么管理连接」，W7 关心「服务端拿到 SQL 之后，怎么在磁盘上找到那 20 行」。

一句话：

> 后端性能问题，最后大多落在数据库；数据库性能问题，最后大多落在索引和访问路径。

---

## 2. 关系模型与 PageHub 表设计

### 2.1 表、行、列、主键

关系模型把数据看成「一张二维表」：

- 一行 = 一个实体（一个用户、一篇帖子）；
- 一列 = 一个属性（昵称、标题）；
- 主键 = 唯一标识一行的列（或列组合）。

主键在 InnoDB 里不只是约束，它决定了**数据在磁盘上怎么排**（见 4.4）。所以主键的选择很具体：

| 方案 | 优点 | 问题 |
|---|---|---|
| 自增 `BIGINT` | 顺序写入，页分裂少，索引小 | 暴露业务量；分库分表要换方案 |
| `UUID` | 全局唯一，客户端可生成 | 16 字节、随机写入、页分裂、二级索引变大 |
| 业务 ID（如手机号） | 可读 | 会变、可能复用、太长 |

PageHub 用自增 `BIGINT UNSIGNED`。对外暴露的 ID 以后可以加一层「短码」映射，但存储层保持自增。

> 为什么是 `BIGINT UNSIGNED` 而不是 `INT`？`INT UNSIGNED` 上限约 42 亿，看起来够用；但点赞、通知这类表增长很快，改主键类型要重建整张表。直接用 8 字节，省掉一次未来的迁移。

### 2.2 外键：要不要用

外键能在数据库层保证「评论的 `post_id` 一定存在」。但它有代价：

- 每次写入都要检查父表，高并发下多一次锁；
- 分库分表后外键跨库无法生效；
- 删父行时的级联行为容易出乎意料。

互联网业务常见的做法是：**逻辑上保留外键关系，物理上不建 FK，由应用层 + 定期校验保证**。PageHub 的实验库就没有建外键，原因写在 `labs/week07-mysql/README.md`：100 万行灌数据时，FK 检查会明显拖慢初始化。

但如果你的团队更看重一致性、数据量也不大，建 FK 完全合理。这不是「对错」，是取舍。

### 2.3 范式：1NF / 2NF / 3NF 够用版

不需要背定义，记住三个「不要」：

1. **1NF**：列里不要塞数组/逗号分隔的多个值。
   - 反例：`post.tags = 'java,mysql,redis'`，想查「所有 java 帖子」只能 `LIKE '%java%'`。
   - 正解：`tags` + `post_tags` 两张表。
2. **2NF**：联合主键的表，非主键列要依赖**整个**主键，而不是其中一部分。
   - 反例：`post_tags(post_id, tag_id, tag_name)`，`tag_name` 只依赖 `tag_id`。
   - 正解：`tag_name` 放 `tags` 表。
3. **3NF**：非主键列不要依赖另一个非主键列。
   - 反例：`posts(author_id, author_nickname)`，昵称改了要更新所有帖子。
   - 正解：只存 `author_id`，昵称查 `users`。

### 2.4 反范式：什么时候故意冗余

范式减少重复，但会增加 JOIN。读多写少的场景，适当冗余更快。

PageHub 里有两个典型反范式：

| 冗余字段 | 为什么 | 怎么保证一致 |
|---|---|---|
| `posts.like_count` | 列表页要显示点赞数，不能每行 `COUNT(*)` | 点赞/取消赞在同一事务里 `UPDATE ... +1/-1` |
| `posts.comment_count` | 同上 | 发评论/删评论时更新 |
| `posts.hot_score` | 热榜排序要预计算 | 定时任务或写时更新 |

代价是：**计数可能不准**。所以要有对账任务：

```sql
-- 每天跑一次，修正漂移
UPDATE posts p
JOIN (
  SELECT target_id, COUNT(*) AS c
  FROM post_likes
  WHERE target_type = 1
  GROUP BY target_id
) l ON l.target_id = p.id
SET p.like_count = l.c;
```

> 这不是「数据库设计不严谨」，而是把「每次读都算」换成「偶尔算一次 + 定期校正」。缓存、计数器、搜索索引都是同一个思路。

### 2.5 PageHub 的 9 张表

```mermaid
erDiagram
    users ||--o{ posts : author
    users ||--o{ comments : writes
    posts ||--o{ comments : has
    posts ||--o{ post_likes : receives
    users ||--o{ post_likes : gives
    users ||--o{ follows : follower
    users ||--o{ follows : followee
    posts ||--o{ post_tags : tagged
    tags ||--o{ post_tags : contains
    users ||--o{ notifications : receives
```

| 表 | 关键字段 | 关键索引 | 说明 |
|---|---|---|---|
| `users` | id, email, nickname, password_hash, status | `uk(email)` | 登录靠 email 唯一 |
| `posts` | id, author_id, title, content_md, status, 计数 | `idx(author_id, created_at)`、`idx(status, created_at)` | 作者主页 / 最新流 |
| `comments` | id, post_id, user_id, parent_id, content | `idx(post_id, created_at)`、`idx(user_id)` | 评论列表 / 我的评论 |
| `post_likes` | user_id, target_type, target_id | `uk(user_id, target_type, target_id)` | 唯一索引保证幂等 |
| `follows` | follower_id, followee_id | `uk(follower_id, followee_id)`、`idx(followee_id)` | 关注 / 粉丝 |
| `tags` | id, name | `uk(name)` | 标签 |
| `post_tags` | post_id, tag_id | `pk(post_id, tag_id)`、`idx(tag_id, post_id)` | 多对多 |
| `notifications` | user_id, type, is_read, created_at | `idx(user_id, is_read, created_at)` | 未读数 / 列表 |
| `accounts` | user_id, balance | `uk(user_id)` | 只用于事务实验 |

这张表就是 `labs/week07-mysql/init/01-schema.sql` 的目录。建议对照 DDL 看一遍，特别注意每个索引的**列顺序**——第 4 节会解释为什么顺序不能随便换。

### 2.6 软删除与状态位

PageHub 的帖子有 `status`：

- `1` = 已发布
- `0` = 草稿 / 已删除

为什么不用 `DELETE`？

- 误删要能恢复；
- 评论、点赞还引用着它，物理删除会留下孤儿数据；
- 审计和风控需要历史。

代价是：**每个查询都要带 `status = 1`**，而且索引要把它考虑进去。比如最新流：

```sql
SELECT id, title, created_at
FROM posts
WHERE status = 1
ORDER BY created_at DESC
LIMIT 20;
```

对应索引 `(status, created_at)`：第一列定位 `status=1`，第二列直接给出顺序，不需要额外排序。

### 2.7 游标分页为什么不用 offset

`LIMIT 20 OFFSET 900000` 的语义是「先数过 900000 行，再取 20 行」。数过的行也要被读出来、丢掉。

游标分页（keyset pagination）改成「从上一页最后一行的位置继续」：

```sql
-- 第一页
SELECT id, title, created_at
FROM posts
WHERE status = 1
ORDER BY id DESC
LIMIT 20;

-- 下一页：last_id 是上一页最后一行的 id
SELECT id, title, created_at
FROM posts
WHERE status = 1 AND id < :last_id
ORDER BY id DESC
LIMIT 20;
```

两种分页的差别，实验 8.5 会用 100 万行数据量出来。这里先记住结论：

| | OFFSET | keyset |
|---|---|---|
| 第 1 页 | 快 | 快 |
| 第 5 万页 | 越来越慢 | 一样快 |
| 能否跳页 | 能 | 不能（只能上一页/下一页） |
| 数据变动 | 可能重复/漏行 | 稳定 |

内容社区的信息流不需要「跳到第 500 页」，所以 keyset 是更合适的选择。

---

## 3. SQL：从 CRUD 到窗口函数

### 3.1 类型选择：几个会影响性能的决定

| 场景 | 选择 | 原因 |
|---|---|---|
| 主键 / 外键 | `BIGINT UNSIGNED` | 8 字节，顺序写入；`INT` 42 亿在点赞表上不够用 |
| 金额 | `BIGINT` 存分，或 `DECIMAL(18,2)` | 不用 `FLOAT`，二进制浮点会丢精度 |
| 时间 | `DATETIME`（UTC） | 不受 `TIMESTAMP` 2038 年限制；时区在展示层转 |
| 字符串 | `VARCHAR(n)` + `utf8mb4` | 支持 emoji；`n` 是字符数不是字节数 |
| 状态 | `TINYINT` | 1 字节；配注释说明枚举值 |
| 大文本 | `TEXT` / `MEDIUMTEXT` | 避免把大字段塞进主表，影响行密度 |
| 布尔 | `TINYINT(1)` | MySQL 没有真正的 `BOOLEAN` |

两个容易踩的点：

1. **`utf8` 不是 utf8mb4**。MySQL 的 `utf8` 最多 3 字节，存不了 emoji。建库建表一律 `utf8mb4`。
2. **`DATETIME` 不存时区**。`NOW()` 取的是服务器时区。容器里我们固定 `--default-time-zone=+00:00`，应用层统一用 UTC，展示时再转。

### 3.2 CRUD：PageHub 的五个基本操作

```sql
-- 注册
INSERT INTO users (email, nickname, password_hash)
VALUES ('a@pagehub.dev', '阿吉', '$2a$10$...');

-- 查用户（登录）
SELECT id, nickname, password_hash
FROM users
WHERE email = 'a@pagehub.dev' AND status = 1;

-- 发帖
INSERT INTO posts (author_id, title, content_md, status)
VALUES (1, '索引为什么是 B+ 树', '# 正文...', 1);

-- 改标题（只改自己的）
UPDATE posts
SET title = '索引为什么是 B+ 树（修订）'
WHERE id = 10 AND author_id = 1;

-- 软删除
UPDATE posts SET status = 0 WHERE id = 10 AND author_id = 1;
```

`UPDATE` / `DELETE` 一定要带完整条件。线上最危险的两类 SQL：

```sql
-- 灾难 1：忘了 WHERE
DELETE FROM posts;

-- 灾难 2：WHERE 命中太多行，长事务锁住整张表
UPDATE posts SET status = 0 WHERE created_at < '2024-01-01';
```

安全习惯：先 `SELECT COUNT(*)` 用同样的 `WHERE` 数一遍，再改；生产环境开 `sql_safe_updates`。

### 3.3 JOIN：四种连接

```sql
-- INNER JOIN：两边都匹配才出现
SELECT p.id, p.title, u.nickname
FROM posts p
JOIN users u ON u.id = p.author_id
WHERE p.status = 1
LIMIT 10;

-- LEFT JOIN：左表全保留，右表没有就是 NULL
-- 场景：帖子列表 + 当前用户是否点过赞
SELECT p.id, p.title, l.id IS NOT NULL AS liked
FROM posts p
LEFT JOIN post_likes l
  ON l.target_type = 1 AND l.target_id = p.id AND l.user_id = 7
WHERE p.status = 1
ORDER BY p.id DESC
LIMIT 10;

-- 自连接：评论 + 父评论
SELECT c.id, c.content, parent.content AS parent_content
FROM comments c
LEFT JOIN comments parent ON parent.id = c.parent_id
WHERE c.post_id = 100
LIMIT 20;
```

`RIGHT JOIN` 很少用，改成把表顺序换一下写 `LEFT JOIN`，可读性更好。`FULL JOIN` MySQL 不支持，用 `UNION` 模拟。

**JOIN 的性能关键**：被驱动表的连接列必须有索引。

```sql
-- 如果 post_likes(target_type, target_id) 没索引，
-- 每条帖子都要全表扫一遍点赞表
FROM posts p
LEFT JOIN post_likes l ON l.target_type = 1 AND l.target_id = p.id
```

`EXPLAIN` 里看到 `Using join buffer (hash join)` 不一定是坏事（MySQL 8 的 hash join 很快），但 `type=ALL` + 大表被驱动，就要警惕。

### 3.4 GROUP BY 与 HAVING

```sql
-- 每个作者的发布数，只要 ≥ 20 篇的
SELECT author_id, COUNT(*) AS post_count
FROM posts
WHERE status = 1
GROUP BY author_id
HAVING post_count >= 20
ORDER BY post_count DESC
LIMIT 20;
```

执行顺序和书写顺序不一样：

```text
FROM → WHERE → GROUP BY → HAVING → SELECT → ORDER BY → LIMIT
```

所以：

- `WHERE` 里不能用聚合函数（还没分组）；
- `HAVING` 在分组之后，可以用 `COUNT(*)`；
- 能在 `WHERE` 过滤的，不要拖到 `HAVING`，否则先分组再丢掉，白算。

### 3.5 子查询：什么时候该改成 JOIN

```sql
-- 相关子查询：每篇帖子都查一次作者（N+1 的 SQL 版）
SELECT p.id, p.title,
       (SELECT nickname FROM users u WHERE u.id = p.author_id) AS author
FROM posts p
WHERE p.status = 1
LIMIT 20;
```

MySQL 8 会把这种标量子查询优化成类似 JOIN 的执行方式，但不要依赖优化器。更清晰的写法：

```sql
SELECT p.id, p.title, u.nickname AS author
FROM posts p
JOIN users u ON u.id = p.author_id
WHERE p.status = 1
LIMIT 20;
```

`IN` 子查询在大结果集上要小心：

```sql
-- 如果子查询返回 10 万个 id，IN 列表会很大
SELECT * FROM posts
WHERE author_id IN (SELECT followee_id FROM follows WHERE follower_id = 1);
```

这种「关注流」用 `JOIN` 更自然，也能让优化器选驱动表：

```sql
SELECT p.*
FROM follows f
JOIN posts p ON p.author_id = f.followee_id
WHERE f.follower_id = 1 AND p.status = 1
ORDER BY p.created_at DESC
LIMIT 20;
```

### 3.6 窗口函数：分组内排名，但不合并行

`GROUP BY` 会把每组压成一行；窗口函数保留每一行，额外算一个「组内排名/累计值」。

```sql
-- 每个作者最新 3 篇
WITH ranked AS (
  SELECT id, author_id, title, created_at,
         ROW_NUMBER() OVER (
           PARTITION BY author_id
           ORDER BY created_at DESC, id DESC
         ) AS rn
  FROM posts
  WHERE status = 1
)
SELECT author_id, rn, id, title, created_at
FROM ranked
WHERE rn <= 3
ORDER BY author_id, rn;
```

三个常用函数：

| 函数 | 并列时 | 例子 |
|---|---|---|
| `ROW_NUMBER()` | 1,2,3（不并列） | 每个作者最新 3 篇 |
| `RANK()` | 1,1,3（跳号） | 排行榜 |
| `DENSE_RANK()` | 1,1,2（不跳号） | 分数档位 |

窗口函数不能直接写在 `WHERE` 里（`WHERE` 比窗口早执行），所以要套一层 CTE 或子查询。这是新手最常问的「为什么 `WHERE rn <= 3` 报错」。

### 3.7 PageHub 的 20 条常用 SQL

下面这些不是背诵题，而是「看到需求，能立刻想到索引」的练习。建议先自己写，再对照。

| # | 需求 | SQL 要点 | 走什么索引 |
|---|---|---|---|
| 1 | 注册 | `INSERT users` | `uk(email)` 防重 |
| 2 | 登录 | `WHERE email = ?` | `uk(email)` |
| 3 | 发帖 | `INSERT posts` | 主键自增 |
| 4 | 帖子详情 | `WHERE id = ? AND status = 1` | 主键 |
| 5 | 作者主页第一页 | `WHERE author_id = ? ORDER BY created_at DESC LIMIT 20` | `(author_id, created_at)` |
| 6 | 作者主页下一页 | 加 `AND created_at < :cursor` | 同上 |
| 7 | 首页最新 | `WHERE status = 1 ORDER BY created_at DESC LIMIT 20` | `(status, created_at)` |
| 8 | 关注流 | `follows JOIN posts` | `uk(follower_id, followee_id)` + `(author_id, created_at)` |
| 9 | 热榜 | `WHERE status = 1 ORDER BY hot_score DESC LIMIT 50` | `(status, hot_score)`（需要补） |
| 10 | 评论列表 | `WHERE post_id = ? ORDER BY created_at LIMIT 20` | `(post_id, created_at)` |
| 11 | 发评论 | `INSERT comments` + `UPDATE posts.comment_count` | 主键 + 行锁 |
| 12 | 点赞 | `INSERT IGNORE post_likes` | `uk(user_id, target_type, target_id)` |
| 13 | 取消赞 | `DELETE ... WHERE user_id=? AND target_type=? AND target_id=?` | 同上 |
| 14 | 是否已赞 | `SELECT 1 ... LIMIT 1` | 同上 |
| 15 | 关注 | `INSERT IGNORE follows` | `uk(follower_id, followee_id)` |
| 16 | 取关 | `DELETE ...` | 同上 |
| 17 | 粉丝列表 | `WHERE followee_id = ? ORDER BY created_at` | `idx(followee_id)`（需要补 `created_at`） |
| 18 | 未读数 | `WHERE user_id=? AND is_read=0` | `(user_id, is_read, created_at)` |
| 19 | 通知列表 | `WHERE user_id=? ORDER BY created_at DESC LIMIT 20` | 同上（最左 `user_id`） |
| 20 | 标签下帖子 | `post_tags JOIN posts` | `pk(post_id, tag_id)` + `idx(tag_id, post_id)` |

第 9 条和第 17 条是故意留的「索引缺口」：产品文档里没有 `(status, hot_score)` 和 `(followee_id, created_at)`。等 W17 做热榜和粉丝列表时，你会亲手补上。

---

## 4. 索引：从磁盘页到 B+ 树

### 4.1 先理解磁盘：为什么一次读 16KB

磁盘（包括 SSD）不是按字节随机访问的。SSD 的最小读写单位通常是 4KB 页，文件系统块常见 4KB，InnoDB 的页是 **16KB**。

读一行数据，实际会发生：

```text
定位页号 → 读 16KB 到 Buffer Pool → 在页内按 slot 目录二分查找
```

所以数据库优化的核心不是「少读几个字节」，而是 **少读几个页**。

顺序读 1MB 和随机读 256 个 4KB 页，数据量一样，耗时可能差几十倍。这也是 B+ 树把「树高」看得比「单节点大小」更重要的原因。

### 4.2 为什么是 B+ 树，不是二叉树 / 哈希 / 跳表

| 结构 | 问题 |
|---|---|
| 二叉搜索树 | 100 万节点树高约 20，最坏 20 次随机 IO；退化成链表更糟 |
| 平衡二叉树（AVL/红黑） | 树高 log₂N ≈ 20，仍是 20 次页访问 |
| B 树 | 非叶节点也存数据，同样页数能放的 key 更少；范围查询要在树中回溯 |
| 哈希索引 | 等值查询 O(1)，但**不支持范围、排序、最左前缀**；InnoDB 只有自适应哈希 |
| 跳表 | 内存结构（Redis 在用），磁盘上指针跳转仍是随机 IO |
| LSM Tree | 写优化（LevelDB/RocksDB），读要合并多层，适合写多读少 |

B+ 树赢在三点：

1. **矮胖**：一个 16KB 页放上千个 key，100 万行只要 3 层。
2. **非叶节点只存 key + 指针**：同样一页能覆盖更大的 key 范围。
3. **叶子节点用双向链表串起来**：范围查询 `WHERE id BETWEEN 100 AND 200` 找到起点后顺序扫叶子，不用回到上层。

### 4.3 一棵 B+ 树长什么样

以 `posts` 的主键为例（简化成每页 3 个 key）：

```text
                    [ 100 | 200 | 300 ]            ← 根页（常驻内存）
                   /       |       |      \
          [10|40|70]   [120|150]  [220|260]  [320|380]   ← 内部页
          /   |   \      ...        ...         ...
         ↓    ↓    ↓
    ┌──────────────────────────────────────────────┐
    │ 叶子页：1,2,3 → 4,5,6 → ... → 100,101,102 ... │
    │ 每行完整数据；叶子之间双向链表                 │
    └──────────────────────────────────────────────┘
```

按我们的数据估算：

- 非叶页：key 8B + 页指针 6B ≈ 14B → 16384 / 14 ≈ **1170 个分支**；
- 叶子页：一行约 200B（含 title/content 指针、事务 ID 等）→ 约 **80 行/页**；
- 3 层可覆盖：1170 × 1170 × 80 ≈ **1.09 亿行**。

100 万行落在 3 层：根页（1 次）→ 内部页（1 次）→ 叶子页（1 次）。根页和热内部页通常在 Buffer Pool 里，真实磁盘 IO 往往只有 1 次。

> 这就是「索引让查询从 O(n) 变成 O(log n)」的具体含义：不是数学公式，是**最多 3 次页访问**。

### 4.4 聚簇索引：表就是一棵 B+ 树

InnoDB 的主键索引叫 **聚簇索引（clustered index）**：

- 叶子节点存的是**整行数据**；
- 数据行按主键顺序物理排列；
- 一张表只能有一个聚簇索引。

```text
PRIMARY (id)
叶子页：
  id=1  →  [author_id, title, content, status, ...]  ← 完整行
  id=2  →  [author_id, title, content, status, ...]
  id=3  →  [author_id, title, content, status, ...]
```

推论：

1. **按主键查最快**：一次 B+ 树查找就拿到整行。
2. **主键不能太大**：每个二级索引的叶子都要存一份主键；主键 16 字节 vs 8 字节，乘以几亿行就是几个 GB。
3. **主键不要随机**：UUID 插入会落在树的任意位置，导致页分裂；自增 ID 总是追加到最右叶子。
4. **没有主键时**，InnoDB 会选第一个 `UNIQUE NOT NULL` 索引；都没有就生成 6 字节隐藏 `row_id`。

### 4.5 二级索引与回表

在 `author_id` 上建索引，InnoDB 会建另一棵 B+ 树：

```text
idx_posts_author_created (author_id, created_at)
叶子页：
  (12345, 2025-03-01) → id=900
  (12345, 2025-03-02) → id=1200
  (12345, 2025-03-05) → id=1500
```

注意叶子存的是 **索引列 + 主键**，不是整行。

所以这条查询：

```sql
SELECT * FROM posts WHERE author_id = 12345;
```

要走两棵树：

```mermaid
flowchart LR
    A[二级索引<br/>author_id=12345] -->|拿到 id=900,1200,1500...| B[聚簇索引<br/>按 id 查]
    B --> C[取出整行]
```

第二次查找就叫 **回表**。回表是随机 IO：19 行就是 19 次主键查找；如果结果有 2 万行，就是 2 万次。

实测（`notes/experiments.md`）：

| 查询 | 执行方式 | 时间 |
|---|---|---:|
| `COUNT(*), SUM(author_id)`，2 万行 | 覆盖索引，不回表 | 3–7 ms |
| `COUNT(*), SUM(view_count)`，2 万行 | 每行回表取 `view_count` | 37–148 ms |

同样的 `WHERE`，差了 10–50 倍，差别只在「要不要回表」。

### 4.6 覆盖索引：把要查的列放进索引

如果查询需要的列**全在二级索引里**，就不需要回表，这叫覆盖索引。

```sql
-- 覆盖：id 是主键，天然在二级索引叶子；author_id/created_at 是索引列
SELECT id, author_id, created_at
FROM posts
WHERE author_id = 12345
ORDER BY created_at DESC
LIMIT 20;
```

`EXPLAIN` 的 `Extra` 会出现 `Using index`，`EXPLAIN ANALYZE` 会写 `Covering index lookup`。

设计上的启示：

- 列表页只查「卡片需要的字段」，不要 `SELECT *`；
- 高频列表可以把 `(author_id, created_at, title)` 做成联合索引，直接覆盖标题；
- 但索引列越多，索引越大、写入越慢，要按查询频率取舍。

一个常见误区：`SELECT *` 在 19 行的详情页上，回表开销可能只有 0.3ms，看起来无所谓；但在 2 万行的导出/统计上，就是几十倍。**覆盖索引是给批量查询用的，不是所有查询都要覆盖。**

### 4.7 联合索引与最左前缀

联合索引 `(a, b, c)` 的排序规则是：先按 `a` 排，`a` 相同再按 `b`，再按 `c`。

```text
(a=1,b=1,c=1)
(a=1,b=1,c=2)
(a=1,b=2,c=1)
(a=2,b=1,c=1)
```

所以它能支持的查询是「从左往右的连续前缀」：

| 查询条件 | 能否用索引 | 用到哪几列 |
|---|---|---|
| `a = ?` | ✅ | a |
| `a = ? AND b = ?` | ✅ | a, b |
| `a = ? AND b = ? AND c = ?` | ✅ | a, b, c |
| `b = ?` | ❌ | 无法定位 |
| `b = ? AND c = ?` | ❌ | 无法定位 |
| `a = ? AND c = ?` | ⚠️ | a 用于定位，c 只能过滤（或 ICP） |
| `a > ? AND b = ?` | ⚠️ | a 用于范围，b 不能继续定位 |

最后一行是重点：**范围条件会截断后面的列**。因为 `a > 10` 之后，`b` 在索引里不是全局有序的，只能逐个检查。

`ORDER BY` 也吃这个规则：

```sql
-- 能直接用索引顺序，不需要 filesort
WHERE author_id = ? ORDER BY created_at DESC

-- 不能：created_at 单独没有索引
ORDER BY created_at DESC
```

### 4.8 索引下推（ICP）

MySQL 5.6 引入 Index Condition Pushdown：把「索引列上的过滤条件」下推到存储引擎，在回表前先过滤。

```sql
SELECT * FROM posts
WHERE author_id = 12345 AND created_at >= '2025-06-01';
```

没有 ICP：二级索引取出所有 `author_id=12345` 的行 → 全部回表 → Server 层再判断 `created_at`。

有 ICP：在二级索引里就能判断 `created_at`（因为它就在索引里），不满足的行根本不回表。

`EXPLAIN` 的 `Extra` 显示 `Using index condition`。

注意：ICP 只对**索引里已有的列**生效。`WHERE view_count > 1000` 这种不在索引里的列，还是要回表后才能过滤。

### 4.9 选择性：索引值不值得建

选择性 = 不同值的个数 / 总行数。

| 列 | distinct | 总行数 | 选择性 | 平均每个值多少行 |
|---|---:|---:|---:|---:|
| `author_id` | 50,000 | 1,048,576 | 4.8% | 21 |
| `status` | 2 | 1,048,576 | 0.0002% | 52 万 |

- `author_id` 选择性好：查一个作者只回 21 行，索引非常划算。
- `status` 选择性极差：`WHERE status = 1` 要返回 90% 的行，优化器会直接全表扫描，走索引反而更慢（随机回表 > 顺序扫描）。

但 `status` 不是完全没用：`(status, created_at)` 的价值在于**过滤 + 排序**。`WHERE status=1 ORDER BY created_at DESC LIMIT 20` 只需要读 20 行索引，不需要排序。

> 判断索引是否值得建，不要只看「有没有 WHERE」，要看「过滤后剩多少行」和「是否能避免排序」。

### 4.10 索引失效的 8 种情况

| # | 写法 | 为什么失效 | 改法 |
|---|---|---|---|
| 1 | `WHERE DATE(created_at) = '2025-01-01'` | 对列做函数运算 | `created_at >= '2025-01-01' AND created_at < '2025-01-02'` |
| 2 | `WHERE phone = 13800138000`（phone 是 varchar） | 隐式类型转换，相当于对列做函数 | 传字符串 `'13800138000'` |
| 3 | `WHERE title LIKE '%索引%'` | 前导通配符无法定位起点 | 前缀匹配 `'索引%'`，或全文索引/ES |
| 4 | `WHERE a = 1 OR b = 2`（b 无索引） | OR 要求两边都能走索引 | 拆成 `UNION ALL`，或给 b 建索引 |
| 5 | `WHERE b = 2`（索引是 `(a,b)`） | 违反最左前缀 | 调整索引顺序或补索引 |
| 6 | `WHERE a > 1 AND b = 2`（索引 `(a,b)`） | 范围截断后续列 | 把等值列放前面：`(b,a)` |
| 7 | `WHERE status != 0` | 低选择性 + 不等于，优化器倾向全表 | 改成枚举正向条件，或接受全表 |
| 8 | JOIN 两边字符集/排序规则不一致 | 无法使用索引做连接 | 统一 `utf8mb4` + 同一 collation |

第 2 条最隐蔽：`phone` 是 `VARCHAR`，传数字时 MySQL 会把**列**转成数字比较，索引直接失效。这种 bug 在线上很常见。

### 4.11 索引不是越多越好

每个二级索引都要付出：

- **空间**：100 万行帖子，`idx_posts_title` 占 57.7MB，`idx_posts_author_created` 占 31.6MB；
- **写入**：每插一行，所有索引都要更新一次 B+ 树；
- **Buffer Pool**：索引页会挤占数据页的缓存；
- **优化器负担**：索引太多，选错计划的概率上升。

经验法则：

- 单表 5–8 个索引已经不少；
- 联合索引能覆盖的，不要拆成多个单列索引；
- 定期用 `performance_schema.table_io_waits_summary_by_index_usage` 找「从没被用过」的索引；
- 上线前用真实数据量测，不要在小表上判断。

---

## 5. 事务：ACID 不是口号

### 5.1 四个字母分别靠什么实现

```sql
START TRANSACTION;
UPDATE accounts SET balance = balance - 100 WHERE id = 1;
UPDATE accounts SET balance = balance + 100 WHERE id = 2;
COMMIT;
```

| 特性 | 含义 | InnoDB 靠什么 |
|---|---|---|
| **A** 原子性 | 要么全成功，要么全失败 | undo log（回滚日志） |
| **C** 一致性 | 约束、外键、业务规则始终成立 | 数据库约束 + 应用逻辑 + 事务 |
| **I** 隔离性 | 并发事务互不干扰 | 锁 + MVCC |
| **D** 持久性 | 提交后断电也不丢 | redo log + binlog + doublewrite + fsync |

注意：**一致性不是数据库单独保证的**。数据库能保证「余额不能为负」这种约束，但「转账前后总额不变」需要应用写对 SQL。ACID 里的 C 更像是一个目标，A/I/D 是手段。

### 5.2 四种并发异常

用两个会话（A、B）操作同一行来理解：

| 异常 | 场景 | 结果 |
|---|---|---|
| **脏读** | A 改了未提交，B 读到了 | B 读到一个可能回滚的值 |
| **不可重复读** | A 读一次，B 改了并提交，A 再读 | 同一个事务里两次读到不同值 |
| **幻读** | A 按条件查两次，B 插入/删除了符合条件的行 | 第二次多出/少了行 |
| **丢失更新** | A、B 都读 100，各自 +10 写回 | 最终 110 而不是 120 |

「不可重复读」针对**同一行**的值变了；「幻读」针对**结果集的行数**变了。这是面试最常考的区别。

### 5.3 四种隔离级别

| 隔离级别 | 脏读 | 不可重复读 | 幻读 | InnoDB 实现 |
|---|---|---|---|---|
| READ UNCOMMITTED | 可能 | 可能 | 可能 | 几乎不加隔离 |
| READ COMMITTED | 不会 | 可能 | 可能 | 每条语句生成新 Read View |
| REPEATABLE READ（默认） | 不会 | 不会 | 不会* | 事务第一条读生成 Read View；当前读加间隙锁 |
| SERIALIZABLE | 不会 | 不会 | 不会 | 读也加锁，基本退化成串行 |

\* SQL 标准里 RR 允许幻读；InnoDB 的 RR 通过 **next-key lock**（记录锁 + 间隙锁）在「当前读」下也阻止了幻读。这是 InnoDB 和标准不一样的地方，面试常问。

实验 8.8 的真实输出：

```text
===== READ-COMMITTED：不可重复读 =====
A 第一次读: 1000
A 第二次读: 1100      ← B 在中间提交了 +100

===== REPEATABLE-READ：不可重复读 =====
A 第一次读: 1000
A 第二次读: 1000      ← 快照没变

===== READ-COMMITTED：幻读 =====
A 第一次 count: 0
A 第二次 count: 1     ← 看到了 B 新插入的行

===== REPEATABLE-READ：幻读 =====
A 第一次 count: 0
A 第二次 count: 0     ← 普通 SELECT 走快照
```

### 5.4 MVCC：版本链 + Read View

MVCC（Multi-Version Concurrency Control）让「读不加锁、读写不阻塞」。InnoDB 的实现是：

**每行有两个隐藏列：**

| 隐藏列 | 大小 | 作用 |
|---|---|---|
| `DB_TRX_ID` | 6B | 最后修改这行的事务 ID |
| `DB_ROLL_PTR` | 7B | 指向 undo log 里的上一个版本 |

**更新一行时：**

```text
当前行 (balance=1100, trx_id=200)
   │ roll_ptr
   ▼
undo log: (balance=1000, trx_id=100)
   │ roll_ptr
   ▼
undo log: (balance=900,  trx_id=50)
```

这就是**版本链**。旧版本不删除，直到没有事务需要它（purge 线程清理）。

**Read View** 是「我这个事务能看到哪些版本」的快照，包含：

| 字段 | 含义 |
|---|---|
| `m_ids` | 生成快照时，所有活跃（未提交）的事务 ID 列表 |
| `min_trx_id` | `m_ids` 里最小的 |
| `max_trx_id` | 下一个将要分配的事务 ID |
| `creator_trx_id` | 当前事务自己的 ID |

判断一行版本是否可见（简化）：

```text
trx_id == creator_trx_id        → 可见（自己的修改）
trx_id < min_trx_id             → 可见（早就提交了）
trx_id >= max_trx_id            → 不可见（快照之后才开始的）
trx_id in m_ids                 → 不可见（生成快照时还没提交）
否则                             → 可见
```

不可见就顺着 `roll_ptr` 找上一个版本，直到找到可见的。

**RC 和 RR 的唯一区别是 Read View 的生成时机：**

```text
READ COMMITTED：每条 SELECT 都生成一个新 Read View
REPEATABLE READ：事务里第一条 SELECT 生成一次，之后复用
```

所以：

- RC 下，B 提交后，A 的下一条 SELECT 用新快照，能看到 1100（不可重复读）；
- RR 下，A 一直用第一条 SELECT 的快照，永远看到 1000。

### 5.5 快照读 vs 当前读

| 类型 | SQL | 读什么 |
|---|---|---|
| 快照读 | 普通 `SELECT` | Read View 对应的历史版本 |
| 当前读 | `SELECT ... FOR UPDATE` | 最新已提交版本 + 加锁 |
| 当前读 | `SELECT ... FOR SHARE` | 最新版本 + 共享锁 |
| 当前读 | `UPDATE` / `DELETE` / `INSERT` | 最新版本 + 排他锁 |

```sql
-- 快照读：不加锁，可能读到旧版本
SELECT balance FROM accounts WHERE id = 1;

-- 当前读：读到最新值，并锁住这一行
SELECT balance FROM accounts WHERE id = 1 FOR UPDATE;
```

这解释了一个常见困惑：

> 为什么我在事务里 `SELECT` 看不到别人刚提交的数据，但 `UPDATE` 却更新成功了？

因为 `SELECT` 是快照读，`UPDATE` 是当前读。UPDATE 会基于最新版本修改，而不是基于你看到的旧快照。

### 5.6 间隙锁与 next-key lock

RR 下，`SELECT ... FOR UPDATE` 不只会锁住「存在的行」，还会锁住「行之间的间隙」。

假设索引里有 `author_id = 100, 200, 300`：

```text
(-∞, 100)  (100, 200)  (200, 300)  (300, +∞)
```

`WHERE author_id = 150 FOR UPDATE` 没有命中任何行，但会锁住 `(100, 200)` 这个间隙。别人想插入 `author_id = 150`，就会被挡住。

实测（实验 8.9）：

```text
===== REPEATABLE-READ：间隙锁 =====
A 锁住了范围，count=0
B 尝试插入 author_id=999999（最多等 1 秒）...
ERROR 1205: Lock wait timeout exceeded

===== READ-COMMITTED：同样的 FOR UPDATE =====
A 只锁住已存在的行，count=0
B 尝试插入 author_id=999999...
B 插入成功（RC 没有间隙锁）
```

规则（简化版）：

| 场景 | 加什么锁 |
|---|---|
| 唯一索引等值命中 | 记录锁（record lock） |
| 唯一索引等值未命中 | 间隙锁（gap lock） |
| 非唯一索引范围扫描 | next-key lock（记录 + 间隙） |
| RC 级别 | 基本只有记录锁，间隙锁关闭（外键/唯一性检查除外） |

间隙锁的代价：

- 锁的范围变大，并发插入容易互相阻塞；
- 两个事务以不同顺序锁范围，容易死锁；
- 所以很多互联网业务把隔离级别设成 **RC**，用「应用层重试 + 唯一索引」保证一致性。

但 RC 也有代价：同一事务内两次读可能不一致，binlog 需要 `ROW` 格式。选 RC 不是「更先进」，是「用隔离性换并发」。

### 5.7 死锁：MySQL 会牺牲谁

死锁的必要条件：两个事务各自持有对方需要的锁，形成环。

```text
A: 锁 id=1 ──等待──> id=2
B: 锁 id=2 ──等待──> id=1
```

InnoDB 有死锁检测（wait-for graph），发现环后**回滚「权重较小」的事务**（通常是修改行数少、undo 少的那一个），另一个继续。

实测（实验 8.10）：

```text
[B] ERROR 1213 (40001): Deadlock found when trying to get lock; try restarting transaction
[A] A 提交成功

结束后余额：
1  1010
2  1010      ← A 的两条 UPDATE 都生效，B 整体回滚
```

`SHOW ENGINE INNODB STATUS` 的 `LATEST DETECTED DEADLOCK` 会打印两个事务分别持有什么锁、等待什么锁。这是排查死锁的第一手资料。

**减少死锁的四个习惯：**

1. 固定加锁顺序（比如永远先扣转出账户，再增加入账户）；
2. 事务尽量短，不要在事务里做 RPC、发消息、等用户输入；
3. 更新条件走索引，避免锁范围扩大；
4. 捕获 `1213` / `1205` 后重试（重试要加次数上限和退避）。

### 5.8 事务的最佳实践

```java
// 反例：事务里调用外部服务
@Transactional
public void createPost(Post post) {
    postMapper.insert(post);          // 持锁
    searchClient.index(post);         // 网络抖动 3 秒，锁一直不放
    notificationService.push(post);   // 再抖 3 秒
}
```

正确做法：

- 事务只包住数据库写；
- 发消息、写搜索、推通知放到事务提交后（本地消息表 / outbox / 事件监听）；
- 事务里不要 `SELECT` 大量数据再逐行更新；
- 批量操作分批提交，避免长事务撑爆 undo log。

---

## 6. 日志：redo / undo / binlog

### 6.1 三种日志，各管一件事

| 日志 | 属于 | 记什么 | 用途 |
|---|---|---|---|
| **redo log** | InnoDB | 物理页的修改（「页 X 偏移 Y 改成 Z」） | 崩溃恢复，保证持久性 |
| **undo log** | InnoDB | 逻辑反向操作（「把 balance 改回 1000」） | 事务回滚 + MVCC |
| **binlog** | MySQL Server | 逻辑变更（SQL 或行变更） | 主从复制、按时间点恢复 |

最容易混的是 redo 和 binlog：

- redo 是 **InnoDB 私有**的，循环写，崩溃后重放；
- binlog 是 **Server 层**的，追加写，给从库和备份工具用；
- 一个事务要保证两者一致，所以有 **两阶段提交**。

### 6.2 redo log：先写日志，再刷数据页

修改一行时，InnoDB 不会立刻把 16KB 的数据页写回磁盘，而是：

1. 在 Buffer Pool 里修改页（此时页是「脏页」）；
2. 把修改记到 redo log（顺序写，快）；
3. 事务提交时，按 `innodb_flush_log_at_trx_commit` 决定是否 `fsync` redo；
4. 后台线程慢慢把脏页刷回磁盘（checkpoint）。

这叫 **WAL（Write-Ahead Logging）**：日志顺序写，数据页随机写，把随机 IO 变成顺序 IO。

redo log 是**固定大小、循环写**的：

```text
┌──────┬──────┬──────┬──────┐
│ ib_logfile0 │ ib_logfile1 │ ... │  ← 写满一圈从头覆盖
└──────┴──────┴──────┴──────┘
   ↑ write pos        ↑ checkpoint
```

- `write pos`：当前写到哪里；
- `checkpoint`：哪些脏页已经刷盘、对应的 redo 可以覆盖；
- 如果 `write pos` 追上 `checkpoint`，说明脏页刷得太慢，会触发「log file full」，此时写入会卡住（经典故障）。

`innodb_flush_log_at_trx_commit`：

| 值 | 行为 | 丢数据风险 |
|---|---|---|
| `1`（默认） | 每次提交都 `fsync` | 不丢（最安全） |
| `2` | 每次提交写 OS cache，每秒 `fsync` | 掉电丢 1 秒 |
| `0` | 每秒写 + `fsync` | 掉电丢 1 秒，MySQL 崩溃也可能丢 |

金融场景必须 `1`；日志/内容类业务可以评估 `2` 换吞吐。

### 6.3 undo log：回滚与 MVCC 的共同底座

undo log 记录的是**逻辑反向操作**：

```sql
UPDATE accounts SET balance = 1100 WHERE id = 1;
-- undo: UPDATE accounts SET balance = 1000 WHERE id = 1;
```

两个用途：

1. **回滚**：事务失败或死锁被选中时，按 undo 逆序执行；
2. **MVCC**：版本链的旧版本就存在 undo 里（见 5.4）。

undo 不是永久保留的。当没有 Read View 需要某个旧版本时，purge 线程会清理。**长事务会阻止 purge**，导致 undo 表空间膨胀——这是「长事务」最直接的代价之一。

```sql
-- 找超过 60 秒的事务
SELECT trx_id, trx_started, trx_mysql_thread_id,
       TIMESTAMPDIFF(SECOND, trx_started, NOW()) AS seconds
FROM information_schema.innodb_trx
WHERE TIMESTAMPDIFF(SECOND, trx_started, NOW()) > 60;
```

### 6.4 binlog：主从复制与时间点恢复

binlog 是 Server 层日志，记录所有**改变数据**的语句（`SELECT` 不记）。三种格式：

| 格式 | 记什么 | 优点 | 缺点 |
|---|---|---|---|
| `STATEMENT` | 原始 SQL | 日志小 | `NOW()`、`UUID()` 等不确定函数会导致主从不一致 |
| `ROW`（推荐） | 每行变更前后值 | 绝对一致 | 日志大（批量更新会膨胀） |
| `MIXED` | 自动选择 | 折中 | 仍有边界情况 |

`ROW` 格式下，`UPDATE posts SET status=0` 更新 100 万行，binlog 会记录 100 万行的变更，可能瞬间几十 GB。所以批量更新要分批。

binlog 的两个关键参数：

- `sync_binlog=1`：每次提交都刷 binlog，最安全；
- `binlog_expire_logs_seconds`：保留天数，太小会导致从库延迟时日志已被删。

binlog 的典型用途：

```bash
# 按时间点恢复：全量备份 + 重放 binlog 到某个时刻
mysqlbinlog --start-datetime="2025-01-01 10:00:00" \
            --stop-datetime="2025-01-01 10:05:00" \
            binlog.000123 | mysql -uroot -p
```

### 6.5 两阶段提交：redo 和 binlog 怎么对齐

一个事务提交时：

```mermaid
sequenceDiagram
    participant C as 客户端
    participant S as Server
    participant I as InnoDB
    C->>S: COMMIT
    S->>I: prepare（写 redo，状态 prepared）
    I-->>S: OK
    S->>S: 写 binlog + fsync
    S->>I: commit（redo 状态 committed）
    I-->>S: OK
    S-->>C: 提交成功
```

为什么需要 prepare 阶段？考虑两种崩溃：

| 崩溃点 | redo 状态 | binlog | 恢复动作 |
|---|---|---|---|
| 写 binlog 前 | prepared | 没有 | 回滚 |
| 写 binlog 后、commit 前 | prepared | 完整 | **提交**（binlog 已完整） |
| commit 后 | committed | 完整 | 已提交，无需动作 |

恢复时用「redo 里有没有对应的 prepare + binlog 是否完整」来判断。这样主库和从库不会出现「主库有、从库没有」的半事务。

### 6.6 一条 UPDATE 的完整生命周期

```sql
UPDATE accounts SET balance = balance + 100 WHERE id = 1;
```

```mermaid
flowchart TD
    A[连接线程收到 SQL] --> B[解析/优化: 走主键索引]
    B --> C[Buffer Pool 找 id=1 的页]
    C -->|命中| D[加行锁]
    C -->|未命中| E[从磁盘读 16KB 页到 Buffer Pool]
    E --> D
    D --> F[写 undo log: 旧值 1000]
    F --> G[修改内存页: 1100，标记脏页]
    G --> H[写 redo log: 页修改]
    H --> I[写 binlog]
    I --> J[redo commit]
    J --> K[返回客户端]
    K --> L[后台 checkpoint 刷脏页]
```

注意顺序：**undo 先于修改，redo 先于提交，binlog 在 commit 前**。

还有一个容易被忽略的组件：**doublewrite buffer**。InnoDB 刷 16KB 页时，如果写到一半断电，页会损坏（torn page）。doublewrite 先把页写到一块连续区域，再写真实位置，崩溃后可以用副本修复。这也是为什么 `innodb_doublewrite` 默认开启。

### 6.7 日志相关的配置取舍

| 参数 | 默认 | 调大/调小的代价 |
|---|---|---|
| `innodb_log_file_size` | 受版本影响 | 太小 → 频繁 checkpoint；太大 → 崩溃恢复慢 |
| `innodb_flush_log_at_trx_commit` | 1 | 改 2 提升吞吐，掉电丢 1 秒 |
| `sync_binlog` | 1 | 改 0/100 提升吞吐，掉电丢事务 |
| `innodb_doublewrite` | ON | 关闭提升写入，但 torn page 风险 |
| `binlog_expire_logs_seconds` | 30 天 | 太短 → 从库延迟时日志被删，复制中断 |

这些参数没有「最优值」，只有「你的业务能接受丢多少数据」。

---

## 7. 慢查询与执行计划

### 7.1 优化流程：先测量，再改

```text
1. 找到慢 SQL        → 慢查询日志 / APM / performance_schema
2. 看执行计划        → EXPLAIN
3. 看实际行数        → EXPLAIN ANALYZE
4. 判断瓶颈          → 扫描行数？回表？排序？临时表？锁等待？
5. 改 SQL 或索引     → 一次只改一个变量
6. 用同样的数据量复测 → 对比 rows / actual time
```

最忌讳的：**不看执行计划，凭感觉加索引**。

### 7.2 EXPLAIN 的每一列

```sql
EXPLAIN
SELECT COUNT(*) FROM posts WHERE author_id = 12345;
```

实测输出：

```text
id  select_type  table  partitions  type  possible_keys              key                        key_len  ref    rows  filtered  Extra
1   SIMPLE       posts  NULL        ref   idx_posts_author_created   idx_posts_author_created   8        const  19    100.00    Using index
```

| 列 | 含义 | 重点看什么 |
|---|---|---|
| `id` | 查询序号 | 子查询/UNION 会有多行 |
| `select_type` | 查询类型 | `SIMPLE` / `PRIMARY` / `SUBQUERY` / `DERIVED` |
| `table` | 涉及的表 | 多表时看驱动顺序 |
| `type` | 访问类型 | **最重要**，见 7.3 |
| `possible_keys` | 可能用的索引 | 为空说明没有可用索引 |
| `key` | 实际用的索引 | 为 `NULL` 说明没走索引 |
| `key_len` | 用了索引的多少字节 | 判断联合索引用到第几列 |
| `ref` | 和索引比较的值 | `const` / 列名 / `NULL` |
| `rows` | 预估扫描行数 | 越大越可疑 |
| `filtered` | 过滤后剩余百分比 | 低说明索引选择性差 |
| `Extra` | 额外信息 | **第二重要**，见 7.4 |

`key_len` 的计算（utf8mb4）：

- `BIGINT` = 8；
- `INT` = 4；
- `DATETIME` = 5；
- `VARCHAR(120) utf8mb4` 可空 = 120×4 + 2（长度）+ 1（NULL 标志）= 483。

如果联合索引 `(a,b,c)` 的 `key_len` 只等于 a 的长度，说明只用了第一列。

### 7.3 type 的等级：从好到坏

```text
system > const > eq_ref > ref > range > index > ALL
```

| type | 含义 | 例子 |
|---|---|---|
| `system` | 表只有一行 | 配置表 |
| `const` | 主键/唯一索引等值，最多一行 | `WHERE id = 1` |
| `eq_ref` | 联表时被驱动表用唯一索引 | `JOIN users u ON u.id = p.author_id` |
| `ref` | 非唯一索引等值 | `WHERE author_id = 12345` |
| `range` | 索引范围扫描 | `WHERE id > 100`、`BETWEEN` |
| `index` | 全索引扫描 | 扫完整个索引，但仍比全表小 |
| `ALL` | 全表扫描 | 没有索引或优化器放弃索引 |

经验：

- OLTP 查询尽量到 `ref` / `range`；
- 出现 `ALL` 且表很大，必须看 `rows` 和业务频率；
- `index` 不等于「用了索引就快」，它可能是扫了整个索引。

### 7.4 Extra 里最重要的几个

| Extra | 含义 | 好还是坏 |
|---|---|---|
| `Using index` | 覆盖索引，不回表 | 好 |
| `Using index condition` | 索引下推（ICP） | 好 |
| `Using where` | Server 层还要过滤 | 中性，看过滤比例 |
| `Using filesort` | 需要额外排序 | 看数据量，大结果集要优化 |
| `Using temporary` | 用了临时表（GROUP BY/UNION） | 看数据量 |
| `Using join buffer` | 被驱动表没有索引，用 join buffer | 大表要警惕 |
| `Select tables optimized away` | 优化器直接用索引统计 | 很好 |

`Using filesort` 不一定是磁盘排序，可能在内存里完成。但 `ORDER BY` 能走索引顺序时，应该尽量走索引。

### 7.5 EXPLAIN ANALYZE：看真实行数和真实时间

`EXPLAIN` 的 `rows` 是**预估**，可能差很多。`EXPLAIN ANALYZE`（MySQL 8.0.18+）会真正执行，返回实际行数和耗时。

无索引时（实验 8.1）：

```text
-> Aggregate: count(0)  (cost=130069 rows=1) (actual time=476..476 rows=1 loops=1)
    -> Filter: (posts.author_id = 12345)  (cost=120048 rows=100209) (actual time=8.03..476 rows=19 loops=1)
        -> Table scan on posts  (cost=120048 rows=1e+6) (actual time=8.01..452 rows=1.05e+6 loops=1)
```

读法：

- `actual time=8.01..452`：第一行返回耗时 .. 全部返回耗时（毫秒）；
- `rows=1.05e+6`：实际扫了 105 万行；
- `loops=1`：这个节点执行了几次。

加索引后：

```text
-> Aggregate: count(0)  (cost=4.85 rows=1) (actual time=0.0176..0.0176 rows=1 loops=1)
    -> Covering index lookup on posts using idx_posts_author_created (author_id=12345)
       (cost=2.95 rows=19) (actual time=0.00879..0.0103 rows=19 loops=1)
```

同样返回 1 行，实际扫描从 **104 万行** 变成 **19 行**，时间从 **476ms**（本次半冷；热缓存 219ms，完全冷读约 2.2s）变成 **0.01ms**。

> `EXPLAIN ANALYZE` 会真的执行 SQL，包括 `UPDATE`/`DELETE`。生产上对写语句用之前要开事务并回滚，或者只对 `SELECT` 用。

### 7.6 慢查询日志

配置（`docker-compose.yml` 里已经开好）：

```ini
slow_query_log = 1
long_query_time = 0.2
log_output = TABLE
```

超过 200ms 的 SQL 会写进 `mysql.slow_log`：

```sql
SELECT start_time, query_time, rows_examined, rows_sent,
       LEFT(sql_text, 120) AS sql_text
FROM mysql.slow_log
ORDER BY start_time DESC
LIMIT 5;
```

实测：

```text
query_time   rows_examined  rows_sent  sql_text
0.364811     1048576        1          SELECT COUNT(*) FROM posts WHERE content_md LIKE '%第 10000 篇%'
```

`rows_examined` 105 万、`rows_sent` 1，这是典型的「扫了很多、返回很少」，说明缺索引或条件无法走索引。

生产上更常用 `pt-query-digest` 做聚合：

```bash
pt-query-digest /var/log/mysql/slow.log
```

它会按「总耗时」排序，告诉你哪类 SQL 最值得优化，而不是哪条最慢。

### 7.7 优化清单

按优先级：

1. **能不能不加索引就解决？**
   - 去掉 `SELECT *`，只查需要的列；
   - 把 `LIMIT` 加上；
   - 避免在循环里查（N+1）。
2. **WHERE / ORDER BY / JOIN 的列有索引吗？**
   - 联合索引顺序：等值列在前，范围列在后；
   - 排序方向要和索引一致。
3. **能不能覆盖索引？**
   - 列表页把展示字段放进联合索引。
4. **能不能减少回表？**
   - 先分页拿 id，再按 id 查详情（延迟关联）。
5. **能不能改写 SQL？**
   - 深分页改 keyset；
   - `OR` 改 `UNION ALL`；
   - 子查询改 JOIN；
   - 批量操作分批。
6. **是不是锁/事务问题？**
   - 看 `innodb_trx`、`data_lock_waits`；
   - 缩短事务，固定加锁顺序。

### 7.8 三个真实案例

**案例 1：深分页**

```sql
-- 142ms，扫描 900,020 行
SELECT id, title FROM posts ORDER BY id LIMIT 900000, 20;

-- 0.022ms，扫描 20 行
SELECT id, title FROM posts WHERE id > 900000 ORDER BY id LIMIT 20;
```

**案例 2：前置通配符**

```sql
-- 0.011ms，索引范围扫 7 行
SELECT id FROM posts WHERE title LIKE '第 10000 篇%';

-- 221ms，扫 105 万行，返回 12 行
SELECT id FROM posts WHERE title LIKE '%10000 篇%';
```

**案例 3：关注流 JOIN**

```sql
SELECT p.id, p.title
FROM follows f
JOIN posts p ON p.author_id = f.followee_id
WHERE f.follower_id = 1 AND p.status = 1
ORDER BY p.created_at DESC
LIMIT 20;
```

`EXPLAIN ANALYZE`：

```text
-> Nested loop inner join
    -> Covering index lookup on f using uk_follows_pair (follower_id=1)  (rows=6)
    -> Index lookup on p using idx_posts_author_created (author_id=f.followee_id)  (rows=23.8)
```

先查关注关系（6 行），再按作者查帖子（每个作者约 24 行），最后排序取 20 条。**小表驱动大表**，每一步都有索引。

---

## 8. 动手实验：100 万行上的十二组对照

### 8.0 起环境

```bash
cd labs/week07-mysql
./up.sh
```

第一次会初始化：

| 表 | 行数 |
|---|---:|
| `users` | 50,000 |
| `posts` | 1,048,576 |
| `comments` | 1,048,576 |
| `post_likes` | 524,288 |
| `follows` | 299,993 |
| `notifications` | 104,857 |

进入 shell：

```bash
./mysql.sh
```

一键跑全部索引实验：

```bash
./scripts/run-index-experiments.sh | tee notes/index-experiments-raw.txt
```

> 下面引用的是本机真实输出。你的机器上毫秒数会不同，但 `rows` 的数量级应该一致。如果 `rows` 也不一致，先检查数据量。
>
> 讲义里的数字来自 2026-11-25 的一次运行；2026-12-03 的复跑（含冷读/热读、高基数列 skip scan 实验）在 [`labs/week07-mysql/notes/experiments.md`](../labs/week07-mysql/notes/experiments.md)。两次的毫秒数不同，扫描行数一致。

### 8.1 无索引 vs 有索引

先删掉所有二级索引：

```bash
./mysql.sh < queries/00-drop-indexes.sql
./mysql.sh < queries/01-full-scan.sql
```

```text
-> Aggregate: count(0)  (cost=130069 rows=1) (actual time=476..476 rows=1 loops=1)
    -> Filter: (posts.author_id = 12345)  (cost=120048 rows=100209) (actual time=8.03..476 rows=19 loops=1)
        -> Table scan on posts  (cost=120048 rows=1e+6) (actual time=8.01..452 rows=1.05e+6 loops=1)
```

翻译：

- 扫了 `1.05e+6` 行；
- 过滤出 19 行；
- 本次 476ms（半冷），热缓存 219ms，完全冷读约 2.2s。

加回索引：

```bash
./mysql.sh < queries/02-add-index.sql
./mysql.sh < queries/03-index-scan.sql
```

```text
-> Aggregate: count(0)  (cost=4.85 rows=1) (actual time=0.0176..0.0176 rows=1 loops=1)
    -> Covering index lookup on posts using idx_posts_author_created (author_id=12345)
       (cost=2.95 rows=19) (actual time=0.00879..0.0103 rows=19 loops=1)

type  key                        key_len  ref    rows  filtered  Extra
ref   idx_posts_author_created   8        const  19    100.00    Using index
```

| | 无索引 | 有索引 |
|---|---:|---:|
| 扫描行数 | 1,048,576 | 19 |
| 时间（本次） | 476 ms | 0.018 ms |
| 时间（热缓存 / 冷读） | 219 ms / 2.2 s | ~0.01 ms |
| `type` | `ALL` | `ref` |
| `Extra` | - | `Using index` |

**结论**：索引不是「让磁盘更快」，是「让数据库少读 5 万倍的行」。

### 8.2 覆盖索引 vs 回表

```bash
./mysql.sh < queries/04-covering-index.sql
```

```text
-- 2a 覆盖索引：COUNT + SUM(author_id)
-> Aggregate: count(0), sum(posts.author_id)  (actual time=3.17..3.17 rows=1 loops=1)
    -> Covering index range scan on posts using idx_posts_author_created
       over (1 <= author_id <= 1000)  (actual time=0.143..1.72 rows=20988 loops=1)

-- 2b 回表：SUM(view_count)
-> Aggregate: count(0), sum(posts.view_count)  (actual time=65.8..65.8 rows=1 loops=1)
    -> Index range scan on posts using idx_posts_author_created
       over (1 <= author_id <= 1000), with index condition  (actual time=1.86..65.2 rows=20988 loops=1)
```

| 查询 | 是否回表 | 时间 |
|---|---|---:|
| `SUM(author_id)` | 否 | 3.17 ms |
| `SUM(view_count)` | 是，20,988 次 | 65.8 ms |

同一批 2 万行，回表让时间变成约 20 倍。缓存更冷时差距会到 50 倍（第一次跑是 3.0ms vs 148ms）。

再看列表页：

```text
-> Limit: 20 row(s)  (actual time=0.0286..0.0345 rows=19 loops=1)
    -> Covering index lookup on posts using idx_posts_author_created
       (author_id=12345) (reverse)  (actual time=0.0235..0.0288 rows=19 loops=1)
```

`(reverse)` 表示反向扫描索引，直接满足 `ORDER BY created_at DESC`，不需要 filesort。

### 8.3 最左前缀：能用到第几列

```bash
./mysql.sh < queries/05-leftmost-prefix.sql
```

| 条件 | 计划 | 时间 |
|---|---|---:|
| `author_id = 12345` | 覆盖索引查找，19 行 | 0.010 ms |
| `author_id = 12345 AND created_at >= '2025-06-01'` | 索引范围扫描，10 行 | 0.015 ms |
| `created_at >= '2025-06-01'` | **skip scan**，60 万索引项 | 97 ms |
| `author_id > 10000 AND created_at >= ...` | 只按 author_id 范围扫，83 万项 | 156 ms |

第三行值得单独说。按教科书，`created_at` 不是任何索引的最左列，应该全表扫描；但 MySQL 8 做了 **skip scan**：

```text
-> Covering index skip scan on posts using idx_posts_status_created
   over '2025-06-01' <= created_at  (actual rows=603309)
```

它知道 `status` 只有 0/1 两个值，于是分别扫 `status=0` 和 `status=1` 两段里的 `created_at` 范围。**能走索引，但不等于高效**：还是扫了 60 万个索引项。

如果前导列有 5 万个不同值，skip scan 要枚举 5 万次，优化器就会放弃，退回全表。

第四行也说明了「范围截断」：`author_id > 10000` 是范围，后面的 `created_at` 只能逐行过滤，所以扫了 83 万项。

### 8.4 LIKE：通配符的位置决定一切

```bash
./mysql.sh < queries/06-like.sql
```

```text
-- 前缀匹配
-> Covering index range scan on posts using idx_posts_title
   over ('第 10000 篇' <= title <= ...)  (actual time=0.00825..0.00938 rows=7 loops=1)

-- 前后通配
-> Covering index scan on posts using idx_posts_title  (actual time=0.0238..145 rows=1.05e+6 loops=1)
```

| 写法 | 扫描 | 时间 | 返回 |
|---|---:|---:|---:|
| `title LIKE '第 10000 篇%'` | 7 行 | 0.011 ms | 7 |
| `title LIKE '%10000 篇%'` | 104 万行 | 221 ms | 12 |

同样的结果集，差了 2 万倍。`%` 在前面时，B+ 树不知道从哪里开始找，只能扫完整棵树。

需要「包含关键词」的搜索时：

- 数据量小：MySQL 全文索引（`FULLTEXT`）；
- 数据量大 / 要分词 / 要高亮：Elasticsearch；
- 不要用 `LIKE '%x%'` 硬扛。

### 8.5 深分页 vs keyset

```bash
./mysql.sh < queries/07-deep-pagination.sql
```

```text
-- OFFSET 900000
-> Limit/Offset: 20/900000 row(s)  (actual time=142..142 rows=20 loops=1)
    -> Index scan on posts using PRIMARY  (actual time=0.0325..126 rows=900020 loops=1)

-- keyset
-> Limit: 20 row(s)  (actual time=0.0193..0.0216 rows=20 loops=1)
    -> Index range scan on posts using PRIMARY over (900000 < id)  (actual time=0.0182..0.0193 rows=20 loops=1)
```

| | OFFSET | keyset |
|---|---:|---:|
| 扫描行数 | 900,020 | 20 |
| 时间 | 142 ms | 0.022 ms |

`OFFSET` 的成本和页码成正比。内容社区的信息流不需要跳页，直接用「上一页最后一个 id」做游标即可。

如果业务一定要跳页（比如后台管理），可以：

- 限制最大页数；
- 用「延迟关联」：先只查 id，再按 id 查详情；
- 或者用覆盖索引 + 预先计算页码。

### 8.6 JOIN / GROUP BY / 关注流

```bash
./mysql.sh < queries/08-join-groupby.sql
```

**GROUP BY：**

```text
-> Group aggregate: count(0)  (actual time=0.314..90 rows=50000 loops=1)
    -> Covering index scan on posts using idx_posts_author_created  (actual rows=1.05e+6)
-> Sort: post_count DESC, limit input to 10 row(s) per chunk  (actual time=94.2..94.2)
```

扫 105 万行索引、聚合成 5 万组、排序取前 10，约 94ms。这里没有回表，因为 `COUNT(*)` 只需要索引。

**关注流：**

```text
-> Nested loop inner join  (actual time=0.0791..0.51 rows=143 loops=1)
    -> Covering index lookup on f using uk_follows_pair (follower_id=1)  (rows=6)
    -> Index lookup on p using idx_posts_author_created (author_id=f.followee_id)  (rows=23.8)
```

用户 1 关注了 6 个人，每人约 24 篇，取出 143 篇后排序取 20。**小表驱动大表**，被驱动表的 `author_id` 有索引，所以是 3.9ms。

如果 `posts.author_id` 没索引，这个 JOIN 会变成：6 × 105 万 = 630 万行扫描。

**最新流：**

```text
-> Index lookup on posts using idx_posts_status_created (status=1) (reverse)
   (actual time=0.582..0.583 rows=20 loops=1)
```

`(status, created_at)` 让「过滤 status + 按时间倒序 + LIMIT 20」一次完成，不需要排序。

### 8.7 窗口函数：每个作者最新 3 篇

```bash
./mysql.sh < queries/09-window.sql
```

```text
author_id  rn  id       title                        created_at
1          1   1005352  第 350000 篇：MySQL 索引笔记   2025-11-21 06:46:40
1          2   677677   第 350000 篇：MySQL 索引笔记   2025-11-21 06:46:40
1          3   1289819  第 700000 篇：MySQL 索引笔记   2025-10-11 13:33:20
2          1   821332   第 67679 篇：MySQL 索引笔记    2025-12-30 03:00:01
...
```

标题重复是因为种子数据「整行复制」造成的，不影响 `ROW_NUMBER()` 的语义：在每个 `author_id` 分区内按时间倒序编号，只取前 3。

这个查询在 200 个作者（约 4,200 行）上跑，适合用窗口函数。如果要在 5 万个作者、100 万行上跑，需要：

- 先按作者过滤（`WHERE author_id IN (...)`）；
- 或者用 `LATERAL` / 每作者单独查（N+1 在这里反而可控）；
- 或者预计算「作者最新 N 篇」的缓存。

### 8.8 隔离级别：两个会话的真实差异

```bash
./scripts/run-isolation.sh
```

```text
MySQL 默认隔离级别：
REPEATABLE-READ

===== READ-COMMITTED：不可重复读 =====
A 第一次读: 1000
A 第二次读: 1100

===== READ-COMMITTED：幻读 =====
A 第一次 count: 0
A 第二次 count: 1

===== REPEATABLE-READ：不可重复读 =====
A 第一次读: 1000
A 第二次读: 1000

===== REPEATABLE-READ：幻读 =====
A 第一次 count: 0
A 第二次 count: 0
```

解释：

- RC 每条 SELECT 新 Read View → 看得到 B 的提交；
- RR 复用第一条 SELECT 的 Read View → 看不到；
- RR 的「幻读不会发生」只针对快照读；当前读靠间隙锁（下一节）。

### 8.9 幻读与间隙锁

```text
===== REPEATABLE-READ：间隙锁 =====
A 锁住了范围，count=0
B 尝试插入 author_id=999999（最多等 1 秒）...
ERROR 1205 (HY000): Lock wait timeout exceeded; try restarting transaction
B 插入失败：被间隙锁挡住

===== READ-COMMITTED：同样的 FOR UPDATE =====
A 只锁住已存在的行，count=0
B 尝试插入 author_id=999999...
B 插入成功（RC 没有间隙锁）
```

关键点：

- `author_id=999999` 一行都不存在，但 RR 仍然锁住了 `(?, 999999)` 这个间隙；
- 因此 B 的 `INSERT` 被挡住，1 秒后报 `1205`；
- RC 只锁存在的行，不锁间隙，所以插入成功。

这就是「RR 用并发换一致性」的具体代价。

### 8.10 死锁

```bash
./scripts/run-deadlock.sh
```

```text
[B] ERROR 1213 (40001): Deadlock found when trying to get lock; try restarting transaction
[A] A 提交成功

结束后余额：
1  1010
2  1010
```

A、B 各自锁住一行，再互相等待，形成环。InnoDB 选择回滚 B，A 正常提交。

`SHOW ENGINE INNODB STATUS` 会打印：

```text
LATEST DETECTED DEADLOCK
*** (1) TRANSACTION: ... UPDATE accounts ... WHERE id = 2
*** (1) HOLDS THE LOCK(S): ... index PRIMARY ... id=1
*** (1) WAITING FOR THIS LOCK TO BE GRANTED: ... id=2
*** (2) TRANSACTION: ... UPDATE accounts ... WHERE id = 1
```

看死锁日志的顺序：先看两个事务各自在做什么，再看 HOLDS / WAITING，就能还原环。

### 8.11 慢查询日志

```bash
./mysql.sh < queries/10-slow-log.sql
```

```text
query_time   rows_examined  rows_sent  sql_text
0.364811     1048576        1          SELECT COUNT(*) FROM posts WHERE content_md LIKE '%第 10000 篇%'
```

`content_md` 上没有索引（也不该给大文本建普通索引），所以 105 万行全扫，耗时 365ms。这类查询要么改成全文索引/ES，要么加缓存，要么异步导出。

### 8.12 索引体积

```bash
./mysql.sh < queries/11-index-stats.sql
```

```text
posts  PRIMARY                     354.9 MB
posts  idx_posts_title              57.7 MB
posts  idx_posts_author_created     31.6 MB
posts  idx_posts_status_created     22.5 MB
```

三个二级索引合计 111.8MB，是主键数据的 31%。索引不是免费的：它占磁盘、占 Buffer Pool、拖慢写入。

---

## 9. 常见坑

### 9.1 「加了索引就一定快」

不一定。三种反例：

- 选择性差：`status` 只有两个值，走索引要回表 90% 的行，不如全表扫；
- 查询返回大量列：`SELECT *` 让覆盖索引失效；
- 索引扫描本身很贵：`type=index` 是扫整个索引，不是「精确定位」。

判断标准永远是 `EXPLAIN ANALYZE` 的 **实际扫描行数**，不是「key 不为 NULL」。

### 9.2 联合索引的列顺序随便写

`(a, b)` 和 `(b, a)` 支持的查询完全不同。设计时按这个顺序排：

1. 等值条件列（`WHERE a = ?`）；
2. 范围/排序条件列（`ORDER BY b`、`b > ?`）；
3. 覆盖查询需要的列（`SELECT c`）。

一个索引不可能同时服务「按 A 查」和「按 B 查」，除非建两个。

### 9.3 隐式类型转换

```sql
-- phone 是 VARCHAR(20)，传了数字
SELECT * FROM users WHERE phone = 13800138000;
```

MySQL 会把 `phone` 转成数字再比较，索引失效。**参数类型和列类型必须一致**。

同理，JOIN 两边的字符集/collation 不一致，也无法用索引连接。

### 9.4 在索引列上做运算

```sql
-- 失效
WHERE DATE(created_at) = '2025-01-01'
WHERE id + 1 = 100
WHERE SUBSTRING(title, 1, 3) = 'MySQL'

-- 改成范围
WHERE created_at >= '2025-01-01' AND created_at < '2025-01-02'
WHERE id = 99
WHERE title LIKE 'MySQL%'
```

### 9.5 用 `SELECT *`

除了回表变多，还会：

- 把 `content_md` 这种大字段读进内存；
- 让覆盖索引失效；
- 表结构变更时，应用层可能拿到意料外的列。

列表页明确写字段，详情页再按需取大字段。

### 9.6 深分页

`LIMIT 1000000, 20` 在数据量大时必然慢。改 keyset，或者限制最大页数。

后台管理系统如果一定要跳页，可以先用覆盖索引查 id：

```sql
SELECT id FROM posts ORDER BY id LIMIT 1000000, 20;
-- 再
SELECT * FROM posts WHERE id IN (...);
```

但这也只是把回表延后，扫描量没变。

### 9.7 长事务

长事务会：

- 阻止 undo purge，undo 表空间膨胀；
- 持有锁，阻塞 DDL 和其他事务；
- 让主从延迟变大；
- 崩溃恢复时间变长。

排查：

```sql
SELECT trx_id, trx_started, trx_mysql_thread_id,
       TIMESTAMPDIFF(SECOND, trx_started, NOW()) AS seconds,
       LEFT(trx_query, 100) AS query
FROM information_schema.innodb_trx
ORDER BY seconds DESC;
```

### 9.8 RR 下以为能读到最新数据

普通 `SELECT` 是快照读。要读最新值：

```sql
SELECT ... FOR UPDATE;   -- 当前读，加排他锁
SELECT ... FOR SHARE;    -- 当前读，加共享锁
```

但不要为了「读最新」到处加 `FOR UPDATE`，会把读变成串行。

### 9.9 批量更新/删除一次做完

```sql
-- 100 万行一个事务：锁多、undo 大、binlog 大、主从延迟
DELETE FROM notifications WHERE created_at < '2024-01-01';
```

改成分批：

```sql
DELETE FROM notifications
WHERE created_at < '2024-01-01'
ORDER BY id
LIMIT 1000;
-- 循环执行，直到 affected rows = 0
```

### 9.10 用 `COUNT(*)` 做分页总数

`COUNT(*)` 在 InnoDB 上要扫索引（MVCC 下不能只读元数据）。100 万行可能几十毫秒，几千万行就是秒级。

内容社区可以：

- 不显示总页数，只显示「加载更多」；
- 用近似值（`SHOW TABLE STATUS` 的 `Rows`）；
- 缓存总数，定时更新。

### 9.11 时区

`DATETIME` 不存时区，`NOW()` 取服务器时区。容器、数据库、应用、前端任何一处时区不一致，就会出现「刚发的帖子显示 8 小时前」。

约定：**数据库存 UTC，应用层转，前端按用户时区展示**。

### 9.12 靠应用层判重，不建唯一索引

```java
// 并发下两个请求都查到「不存在」，然后都插入
if (likeMapper.find(userId, postId) == null) {
    likeMapper.insert(userId, postId);
}
```

正确做法：数据库建 `UNIQUE(user_id, target_type, target_id)`，插入时捕获 `DuplicateKeyException`，当作「已点赞」处理。**唯一性必须由数据库保证**，应用层的「先查再插」永远有竞态。

### 9.13 在事务里做 RPC / 发消息

事务持有行锁期间调用外部服务，网络抖动会把锁持有时间放大几十倍。用 outbox 模式：

```text
事务内：写业务表 + 写 outbox 表
事务提交后：后台任务读 outbox，发消息，标记已发送
```

### 9.14 直接物理删除大表数据

`DELETE FROM posts WHERE ...` 删 100 万行会：

- 产生大量 undo/binlog；
- 锁住大量行；
- 表空间不释放（需要 `OPTIMIZE TABLE` 或重建）。

大表清理用「分批删除 + 低峰期 + 监控主从延迟」，或者用分区表直接 `DROP PARTITION`。

---

## 10. W7 验收标准

做完这一周，你应该能拿出下面这些东西。不是「看过」，是「能独立复现」。

### 10.1 必须能解释

- [ ] 为什么 InnoDB 用 B+ 树，而不是二叉树/哈希；
- [ ] 聚簇索引和二级索引的叶子节点分别存什么；
- [ ] 什么是回表，什么时候可以避免；
- [ ] 联合索引 `(a,b,c)` 能支持哪些 WHERE / ORDER BY；
- [ ] 为什么 `LIKE '%x%'` 用不上索引；
- [ ] RC 和 RR 的 Read View 生成时机差异；
- [ ] 什么是当前读、什么是快照读；
- [ ] 间隙锁解决什么问题，代价是什么；
- [ ] redo / undo / binlog 各自的作用；
- [ ] 两阶段提交解决什么问题；
- [ ] `EXPLAIN` 的 `type`、`rows`、`Extra` 怎么看。

### 10.2 必须能跑出数据

- [ ] 100 万行表上，无索引 vs 有索引的 `EXPLAIN ANALYZE` 对比；
- [ ] 覆盖索引 vs 回表的耗时对比；
- [ ] 最左前缀四组条件的执行计划；
- [ ] `LIKE` 前缀 vs 前后通配的扫描行数；
- [ ] 深分页 vs keyset 的扫描行数；
- [ ] 两个会话演示 RC/RR 的不可重复读与幻读；
- [ ] 间隙锁导致 `1205`、RC 下插入成功；
- [ ] 死锁 `1213` + `SHOW ENGINE INNODB STATUS`；
- [ ] 慢查询日志里 `rows_examined` 远大于 `rows_sent` 的案例。

### 10.3 必须能写

- [x] 20 条 PageHub 常用 SQL（不看讲义）；
- [x] 一张 ER 图（9 张表）；
- [x] 一份 `notes/experiments.md`，包含你的机器上的真实输出；
- [x] 一段 300 字总结：这周最反直觉的一个发现。

> 已完成：[`week-07-homework.md`](week-07-homework.md)（20 条 SQL + ER 图 + 10 道自测答案 + 300 字总结）。

### 10.4 自测题

1. `SELECT * FROM posts WHERE author_id = ? ORDER BY created_at DESC LIMIT 20` 需要几个索引？列顺序是什么？
2. 为什么 `WHERE status = 1` 通常不走索引，但 `(status, created_at)` 仍然值得建？
3. `key_len = 8` 说明联合索引用到了几列？
4. RR 下，事务 A 第一次 `SELECT` 后，B 插入并提交，A 再 `SELECT` 会看到吗？如果 A 用 `FOR UPDATE` 呢？
5. 为什么 binlog 用 `ROW` 格式时，批量更新 100 万行可能打爆磁盘？
6. 一条 `UPDATE` 从收到 SQL 到返回客户端，redo/undo/binlog 的写入顺序是什么？
7. 深分页为什么慢？keyset 分页的缺点是什么？
8. 唯一索引能不能完全替代「先查再插」？为什么？
9. 为什么长事务会导致 undo 表空间膨胀？
10. `EXPLAIN` 的 `rows` 和 `EXPLAIN ANALYZE` 的 `actual rows` 不一致，说明什么？

答案都能在前面的章节里找到。如果有一题卡住，回到对应小节重读，不要背结论。我的答案在 [`week-07-homework.md`](week-07-homework.md) 第 3 节。

---

## 11. 内容选题

### 11.1 公众号（1 篇）

**标题**：《索引为什么是 B+ 树：我在 100 万行数据上跑了 12 组实验》

> 草稿：[`content/week-07-draft.md`](content/week-07-draft.md)。数字已同步为 12-03 复跑区间。

**结构**：

1. 开头：W3 的 TSV 文件，查一个作者要遍历 100 万行；
2. 问题：为什么数据库能在 0.01ms 量级找到 19 行？
3. B+ 树：16KB 页、3 层树、叶子链表（配图）；
4. 聚簇索引 vs 二级索引 vs 回表（配图）；
5. 实验：无索引冷读 573ms / 热读 96–160ms → 有索引 0.01ms；
6. 联合索引最左前缀：四组 `EXPLAIN` 对比；
7. 深分页 82–102ms → keyset 0.02ms；
8. 结论：索引不是魔法，是「少读页」；
9. 预告：下一篇写事务和 MVCC。

**配图**：

- 一张 B+ 树结构图；
- 一张「二级索引 → 主键 → 聚簇索引」的回表图；
- 一张 `EXPLAIN ANALYZE` 前后对比截图。

### 11.2 小红书（2 篇）

**第 1 篇**：《100 万行到 19 行，我只加了一个索引》

> 草稿：[`content/week-07-xhs-01.md`](content/week-07-xhs-01.md)。

- 封面：左边 `rows=1048576 / 573ms`，右边 `rows=19 / 0.01ms`；
- 正文：7–8 张图讲清「全表扫描 → 建索引 → 覆盖索引」；
- 钩子：「你以为加了索引就快了？先看它扫了多少行」；
- 结尾：评论区领实验 SQL。

**第 2 篇**：《RR 和 RC 到底差在哪？两个终端跑给你看》

> 草稿：[`content/week-07-xhs-02.md`](content/week-07-xhs-02.md)。

- 封面：两个终端窗口，一个读到 1000，一个读到 1100；
- 正文：不可重复读、幻读、间隙锁三段录屏/截图；
- 钩子：「为什么你的事务里读不到别人刚提交的数据？」；
- 结尾：「默认 RR 不一定适合你，互联网公司为什么常用 RC？」

### 11.3 还可以拆的选题

- 《深分页为什么慢？OFFSET 的代价》
- 《为什么唯一索引能防止重复点赞》
- 《一条 UPDATE 到底写了几个日志》
- 《MySQL 死锁日志怎么看》
- 《为什么我不建议给大文本建索引》

W5、W6 还欠着 4 篇小红书（三次握手、HTTPS、高并发线程、LT/ET），可以和 W7 的选题交替发，避免连续四周都是数据库。

---

## 12. 面试延伸

W7 是后端面试数据库部分的核心。下面 20 个问题，建议每个都能讲 1–2 分钟。

| # | 问题 | 一句话答案 |
|---|---|---|
| 1 | 为什么用 B+ 树不用 B 树 | B+ 树非叶只存 key，扇出更大、树更矮；叶子链表适合范围查询 |
| 2 | 聚簇索引和非聚簇索引的区别 | 聚簇索引叶子存整行；二级索引叶子存索引列 + 主键 |
| 3 | 什么是回表 | 二级索引拿到主键后，再去聚簇索引查整行 |
| 4 | 如何避免回表 | 覆盖索引：查询列都在二级索引里 |
| 5 | 最左前缀原则 | 联合索引只能从最左列开始连续使用；范围条件截断后续列 |
| 6 | 索引失效的场景 | 函数、隐式转换、前导通配、OR、违反最左前缀、低选择性 |
| 7 | 为什么索引不是越多越好 | 占空间、拖慢写入、挤占 Buffer Pool、优化器选择变难 |
| 8 | 什么是 MVCC | 多版本 + Read View，让读不加锁也能看到一致快照 |
| 9 | RC 和 RR 的区别 | Read View 生成时机：每条语句 vs 事务第一次读 |
| 10 | RR 如何避免幻读 | 快照读靠 MVCC；当前读靠 next-key lock（间隙锁） |
| 11 | 什么是间隙锁 | 锁住索引记录之间的空隙，阻止其他事务插入 |
| 12 | 间隙锁的代价 | 锁范围大、并发插入阻塞、容易死锁 |
| 13 | redo log 的作用 | 崩溃恢复，保证已提交事务不丢（WAL） |
| 14 | undo log 的作用 | 回滚 + MVCC 版本链 |
| 15 | binlog 的作用 | 主从复制、按时间点恢复 |
| 16 | 两阶段提交 | redo prepare → binlog → redo commit，保证两者一致 |
| 17 | 一条 UPDATE 的流程 | 读页 → 加锁 → undo → 改内存 → redo → binlog → commit |
| 18 | 死锁怎么排查 | `SHOW ENGINE INNODB STATUS` 看 LATEST DETECTED DEADLOCK |
| 19 | 如何优化慢查询 | 慢日志定位 → EXPLAIN → 看 rows/回表/排序 → 改 SQL 或索引 |
| 20 | 深分页怎么优化 | keyset 游标；或延迟关联 + 限制页数 |

进阶问题（W9 之后再深入）：

- 为什么 binlog 要 `ROW` 格式？`STATEMENT` 在什么情况下主从不一致？
- 什么是索引下推？`Using index condition` 和 `Using index` 的区别？
- 为什么 `COUNT(*)` 在 InnoDB 上慢？MyISAM 为什么快？
- 什么是自适应哈希索引？
- 分库分表后，自增主键怎么办？
- 主从延迟怎么监控？读到旧数据怎么处理？

---

## 13. 连接下一周：W8 数据结构

W7 讲了 B+ 树「是什么、为什么快」，但还没有自己实现过一棵树。

W8 会回到代码：

- 手写动态数组、链表、栈、队列；
- 手写二叉搜索树，理解为什么它会退化；
- 手写堆，做 Top K；
- 用哈希表 + 链表实现 LRU；
- 最后用这些结构写一个不带框架的 HTTP Server。

B+ 树是「多叉平衡搜索树 + 叶子链表」，你会在 W8 的 BST 和链表里看到它的两个组成部分。W7 的索引实验也会在 W9 接 Spring Boot + MyBatis 时反复用到：那时候你写的每条 Mapper SQL，都要能说出它走哪个索引。

---

## 附：本周产出清单

```text
docs/week-07.md                      ← 这份讲义
labs/week07-mysql/
├── docker-compose.yml               ← MySQL 8.4
├── up.sh / down.sh / reset.sh
├── mysql.sh
├── init/
│   ├── 01-schema.sql                ← 9 张表
│   ├── 02-seed.sql                  ← 100 万行
│   └── 03-indexes.sql               ← 生产索引
├── queries/
│   ├── 00-drop-indexes.sql
│   ├── 01-full-scan.sql
│   ├── 02-add-index.sql
│   ├── 03-index-scan.sql
│   ├── 04-covering-index.sql
│   ├── 05-leftmost-prefix.sql
│   ├── 06-like.sql
│   ├── 07-deep-pagination.sql
│   ├── 08-join-groupby.sql
│   ├── 09-window.sql
│   ├── 10-slow-log.sql
│   ├── 11-index-stats.sql
│   ├── 12-skip-scan.sql
│   └── 13-restore-indexes.sql
├── scripts/
│   ├── run-index-experiments.sh
│   ├── run-isolation.sh
│   └── run-deadlock.sh
└── notes/
    ├── index-experiments-raw.txt    ← 原始输出
    ├── skip-scan-raw.txt            ← 高基数前导列对比
    └── experiments.md               ← 整理后的结论

docs/week-07-homework.md             ← 20 SQL + ER 图 + 自测 + 总结
docs/content/week-07-draft.md        ← 公众号草稿
docs/content/week-07-xhs-01.md       ← 小红书 1
docs/content/week-07-xhs-02.md       ← 小红书 2
docs/content/images/cover.png        ← 公众号封面
docs/content/images/lookup.png       ← 回表示意图
```

下一步：

```bash
cd labs/week07-mysql
./up.sh
./scripts/run-index-experiments.sh | tee notes/index-experiments-raw.txt
./scripts/run-isolation.sh
./scripts/run-deadlock.sh
```

跑完把 `notes/experiments.md` 里的「我的机器上的数字」填上，W7 就算完成。
