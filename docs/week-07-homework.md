# W7 书面作业：20 条 SQL、ER 图、10 道自测、300 字总结

> 完成日期：2026-12-07
> 验证环境：MySQL 8.4.13 / `pagehub` 库 / posts 1,048,576 行
> 验证方式：读查询用 `EXPLAIN ANALYZE` 实跑；写查询在事务里执行后 `ROLLBACK`，前后行数一致
> 对应讲义：[`week-07.md`](week-07.md) 第 3、4、5 节

---

## 1. 20 条 PageHub 常用 SQL

### 1. 注册

```sql
INSERT INTO users (email, nickname, password_hash)
VALUES (?, ?, ?);
```

- 走什么索引：`uk_users_email` 唯一索引防重。
- 注意：只存 `password_hash`，不存明文；重复邮箱报 `1062`，应用层转成「邮箱已存在」。

### 2. 登录

```sql
SELECT id, nickname, password_hash, status
FROM users
WHERE email = ?;
```

- 走什么索引：`uk_users_email`，`type=const`。
- 注意：`status=0`（禁用）要在应用层拒绝，不要只靠密码。

### 3. 发帖

```sql
INSERT INTO posts (author_id, title, content_md, status)
VALUES (?, ?, ?, 1);
```

- 走什么索引：主键自增，追加到聚簇索引最右叶子。
- 注意：`status=1` 已发布，`0` 是草稿/删除；不要物理删除。

### 4. 帖子详情

```sql
SELECT id, author_id, title, content_md,
       like_count, comment_count, view_count, created_at
FROM posts
WHERE id = ? AND status = 1;
```

- 走什么索引：`PRIMARY`，一次 B+ 树查找拿到整行。
- 注意：`status=1` 是软删除过滤；作者本人看草稿要另走一条不带 `status` 的查询并校验权限。

### 5. 作者主页第一页

```sql
SELECT id, title, created_at
FROM posts
WHERE author_id = ? AND status = 1
ORDER BY created_at DESC, id DESC
LIMIT 20;
```

- 走什么索引：`idx_posts_author_created (author_id, created_at)`。
- 注意：等值列 `author_id` 在前，排序列 `created_at` 在后，所以能直接反向扫索引，不需要 filesort；`status` 是索引外的残余过滤。草稿占比高时，可考虑 `(author_id, status, created_at)`。

### 6. 作者主页下一页（keyset）

```sql
SELECT id, title, created_at
FROM posts
WHERE author_id = ?
  AND status = 1
  AND (created_at, id) < (?, ?)
ORDER BY created_at DESC, id DESC
LIMIT 20;
```

- 走什么索引：同上，`created_at` 部分用于范围定位。
- 注意：游标必须带 `id` 做 tie-breaker，否则同一秒发布的多篇帖子会漏或重复。

### 7. 首页最新

```sql
SELECT id, author_id, title, created_at
FROM posts
WHERE status = 1
ORDER BY created_at DESC, id DESC
LIMIT 20;
```

- 走什么索引：`idx_posts_status_created (status, created_at)`。
- 注意：`status=1` 选择性差，但这里索引的价值是**过滤 + 排序**：只读 20 个索引项，不 filesort。

### 8. 关注流

```sql
SELECT p.id, p.author_id, p.title, p.created_at
FROM follows f
JOIN posts p
  ON p.author_id = f.followee_id
 AND p.status = 1
WHERE f.follower_id = ?
ORDER BY p.created_at DESC, p.id DESC
LIMIT 20;
```

- 走什么索引：`uk_follows_pair (follower_id, followee_id)` 找关注列表；`idx_posts_author_created` 逐个作者取帖子。
- 注意：关注 6 人、每人约 24 篇时，排序输入只有 143 行；关注几千人时这条 SQL 会变成「N 次索引查找 + 大排序」，要改成推模式（写扩散）或限制关注上限。

### 9. 热榜

```sql
SELECT id, title, like_count, comment_count, view_count,
       like_count * 3 + comment_count * 5 + view_count AS hot_score
FROM posts
WHERE status = 1
  AND created_at >= '2025-12-01'
ORDER BY hot_score DESC
LIMIT 50;
```

- 走什么索引：`idx_posts_status_created` 先圈定时间窗，再 filesort。
- 注意：排序字段是**表达式**，索引无法直接提供顺序。实测 77,313 行输入、130ms。正确做法是把 `hot_score` 落成真实列，建 `(status, hot_score)`，由定时任务更新。

### 10. 评论列表

```sql
SELECT id, user_id, parent_id, content, like_count, created_at
FROM comments
WHERE post_id = ? AND status = 1
ORDER BY created_at ASC, id ASC
LIMIT 20;
```

- 走什么索引：`idx_comments_post_created (post_id, created_at)`。
- 注意：二级评论用 `parent_id` 自关联；帖子详情页只取一级评论，二级评论按需展开。

### 11. 发评论 + 更新计数

```sql
START TRANSACTION;

INSERT INTO comments (post_id, user_id, content)
VALUES (?, ?, ?);

UPDATE posts
SET comment_count = comment_count + 1
WHERE id = ?;

COMMIT;
```

- 走什么索引：`comments` 主键插入；`posts` 主键更新。
- 注意：两条语句必须在同一事务；`UPDATE` 会对帖子行加 X 锁，事务要短，不要在中间做 RPC。

### 12. 点赞

```sql
INSERT INTO post_likes (user_id, target_type, target_id)
VALUES (?, 1, ?)
ON DUPLICATE KEY UPDATE id = id;
```

- 走什么索引：`uk_likes_user_target (user_id, target_type, target_id)`。
- 注意：用唯一索引保证幂等，不要「先查再插」；`ON DUPLICATE KEY UPDATE id = id` 比 `INSERT IGNORE` 安全，后者会吞掉其他错误。

### 13. 取消赞

```sql
DELETE FROM post_likes
WHERE user_id = ? AND target_type = 1 AND target_id = ?;
```

- 走什么索引：`uk_likes_user_target`，三列全等值。
- 注意：重复取消返回 0 行，应用层当成功处理即可。

### 14. 是否已赞

```sql
SELECT 1
FROM post_likes
WHERE user_id = ? AND target_type = 1 AND target_id = ?
LIMIT 1;
```

- 走什么索引：`uk_likes_user_target`，覆盖索引。
- 注意：列表页不要逐条查，改成一次 `WHERE (user_id, target_type, target_id) IN (...)` 批量查。

### 15. 关注

```sql
INSERT INTO follows (follower_id, followee_id)
VALUES (?, ?)
ON DUPLICATE KEY UPDATE id = id;
```

- 走什么索引：`uk_follows_pair (follower_id, followee_id)`。
- 注意：要禁止自己关注自己，这是业务规则，唯一索引管不了。

### 16. 取关

```sql
DELETE FROM follows
WHERE follower_id = ? AND followee_id = ?;
```

- 走什么索引：`uk_follows_pair`。
- 注意：取关后粉丝数、关注数如果是冗余字段，要在同一事务里减。

### 17. 粉丝列表

```sql
SELECT f.follower_id, u.nickname, f.created_at
FROM follows f
JOIN users u ON u.id = f.follower_id
WHERE f.followee_id = ?
ORDER BY f.created_at DESC, f.follower_id DESC
LIMIT 50;
```

- 走什么索引：`idx_follows_followee (followee_id)`，然后回表取昵称。
- 注意：这是讲义里故意留的索引缺口：只有 `followee_id`，按 `created_at` 排序要 filesort。补 `(followee_id, created_at)` 才能消掉排序。

### 18. 未读数

```sql
SELECT COUNT(*)
FROM notifications
WHERE user_id = ? AND is_read = 0;
```

- 走什么索引：`idx_notifications_user_read_created (user_id, is_read, created_at)`，覆盖索引。
- 注意：每次进页面都 `COUNT(*)` 也会扫一遍；量大时用 Redis 计数器或未读表。

### 19. 通知列表

```sql
SELECT n.id, n.type, n.actor_id, u.nickname AS actor_name,
       n.target_type, n.target_id, n.content, n.is_read, n.created_at
FROM notifications n
JOIN users u ON u.id = n.actor_id
WHERE n.user_id = ?
ORDER BY n.created_at DESC, n.id DESC
LIMIT 20;
```

- 走什么索引：`idx_notifications_user_read_created` 的最左列 `user_id`。
- 注意：`(user_id, is_read, created_at)` 里 `is_read` 在中间，所以「全部通知按时间」只能用到 `user_id`，排序仍需 filesort；如果两种查询都高频，考虑 `(user_id, created_at)` + `(user_id, is_read)` 两个索引。

### 20. 标签下帖子

```sql
SELECT p.id, p.title, p.created_at
FROM post_tags pt
JOIN posts p ON p.id = pt.post_id
WHERE pt.tag_id = ? AND p.status = 1
ORDER BY p.created_at DESC, p.id DESC
LIMIT 20;
```

- 走什么索引：`idx_post_tags_tag (tag_id, post_id)` 找帖子 ID，再按主键回表。
- 注意：一个标签有 17,479 篇帖子时，要先取 1.7 万个 ID、逐个回表、再排序，实测 825ms。这是「多对多 + 按另一张表排序」的典型缺口；要么在 `post_tags` 冗余 `created_at`，要么走搜索索引。

### 实测汇总

| # | 查询 | 扫描/返回 | 时间 |
|---|---|---:|---:|
| 5 | 作者主页 | 19 / 19 | 0.43ms |
| 6 | 作者主页下一页 | 19 / 9 | 0.04ms |
| 7 | 首页最新 | 20 / 20 | 2.42ms |
| 8 | 关注流 | 143 / 20 | 1.10ms |
| 9 | 热榜（12 月窗口） | 77,313 / 50 | 130ms |
| 10 | 评论列表 | 2 / 2 | 0.03ms |
| 17 | 粉丝列表 | 6 / 6 | 1.03ms |
| 18 | 未读数 | 14 / 1 | 0.007ms |
| 19 | 通知列表 | 20 / 20 | 0.36ms |
| 20 | 标签下帖子 | 17,479 / 20 | 825ms |

> 写查询（1、3、11、12、15、16）在事务中执行后已 `ROLLBACK`，验证前后 `users/posts/comments/post_likes/follows` 行数完全一致。

---

## 2. ER 图（9 张表）

```mermaid
erDiagram
    users {
        BIGINT id PK "自增主键"
        VARCHAR email UK "登录唯一"
        VARCHAR nickname "昵称"
        VARCHAR password_hash "密码哈希"
        TINYINT status "1 正常 0 禁用"
        DATETIME created_at "注册时间"
    }
    posts {
        BIGINT id PK "自增主键"
        BIGINT author_id "作者 users.id"
        VARCHAR title "标题"
        MEDIUMTEXT content_md "Markdown 正文"
        TINYINT status "1 发布 0 草稿/删除"
        INT like_count "点赞数冗余"
        INT comment_count "评论数冗余"
        INT view_count "浏览数冗余"
        DATETIME created_at "发布时间"
    }
    comments {
        BIGINT id PK "自增主键"
        BIGINT post_id "所属帖子"
        BIGINT user_id "评论者"
        BIGINT parent_id "父评论，可空"
        VARCHAR content "评论内容"
        TINYINT status "1 正常 0 删除"
        DATETIME created_at "评论时间"
    }
    post_likes {
        BIGINT id PK "自增主键"
        BIGINT user_id "点赞人"
        TINYINT target_type "1 帖子 2 评论"
        BIGINT target_id "目标 ID"
        DATETIME created_at "点赞时间"
    }
    follows {
        BIGINT id PK "自增主键"
        BIGINT follower_id "关注者"
        BIGINT followee_id "被关注者"
        DATETIME created_at "关注时间"
    }
    tags {
        BIGINT id PK "自增主键"
        VARCHAR name UK "标签名"
    }
    post_tags {
        BIGINT post_id PK "帖子 ID"
        BIGINT tag_id PK "标签 ID"
    }
    notifications {
        BIGINT id PK "自增主键"
        BIGINT user_id "接收者"
        TINYINT type "1 赞 2 评论 3 关注"
        BIGINT actor_id "触发者"
        TINYINT target_type "目标类型"
        BIGINT target_id "目标 ID"
        TINYINT is_read "0 未读 1 已读"
        DATETIME created_at "通知时间"
    }
    accounts {
        BIGINT id PK "自增主键"
        BIGINT user_id UK "所属用户"
        BIGINT balance "余额，事务实验用"
    }

    users ||--o{ posts : "author_id"
    users ||--o{ comments : "user_id"
    posts ||--o{ comments : "post_id"
    comments ||--o{ comments : "parent_id"

    users ||--o{ post_likes : "user_id"
    posts ||..o{ post_likes : "target_type=1"
    comments ||..o{ post_likes : "target_type=2"

    users ||--o{ follows : "follower_id"
    users ||--o{ follows : "followee_id"

    posts ||--o{ post_tags : "post_id"
    tags ||--o{ post_tags : "tag_id"

    users ||--o{ notifications : "user_id 接收"
    users ||--o{ notifications : "actor_id 触发"

    users ||--|| accounts : "user_id"
```

### 关系说明

| 关系 | 基数 | 说明 |
|---|---|---|
| `users → posts` | 1:N | 一个作者多篇帖子 |
| `posts → comments` | 1:N | 一篇帖子多条评论 |
| `comments → comments` | 1:N | `parent_id` 自关联，二级评论 |
| `users ↔ follows ↔ users` | 多对多 | 拆成两条 1:N，`(follower_id, followee_id)` 唯一 |
| `posts ↔ tags` | 多对多 | 通过 `post_tags` 连接 |
| `users → notifications` | 1:N ×2 | `user_id` 是接收者，`actor_id` 是触发者 |
| `users → accounts` | 1:1 | 事务实验用，`user_id` 唯一 |

**两个刻意的设计**：

1. **点赞是多态关联**：`post_likes` 同时指向帖子和评论，靠 `target_type` 区分，所以没有物理外键，只能逻辑关联（图中用虚线）。
2. **实验库没有建外键**：关系由应用层保证，方便灌 100 万行数据。生产是否建 FK，要权衡「一致性」和「写入/运维成本」，不是越多越好。

---

## 3. 10 道自测答案

### 1. `SELECT * FROM posts WHERE author_id = ? ORDER BY created_at DESC LIMIT 20` 需要几个索引？列顺序是什么？

一个联合索引 `(author_id, created_at)` 就够：`author_id` 等值定位，`created_at` 提供排序，反向扫 20 个叶子项即可。

如果所有查询都带 `status = 1`，更好的顺序是 `(author_id, status, created_at)`，把低基数的 `status` 放在排序列前面，减少回表前的候选行。`SELECT *` 需要回表；只查列表列时，可以把这些列加进索引做覆盖。

### 2. 为什么 `WHERE status = 1` 通常不走索引，但 `(status, created_at)` 仍然值得建？

`status` 只有 0/1，`status=1` 可能返回 90% 的行，选择性极差。走二级索引要回表 90 万次，随机 IO 比顺序全表扫更贵，优化器会放弃。

但 `(status, created_at)` 的价值不是「过滤」，是「过滤 + 排序」：`WHERE status=1 ORDER BY created_at DESC LIMIT 20` 只需要读 20 个索引项，而且不需要 filesort。

### 3. `key_len = 8` 说明联合索引用到了几列？

对 `BIGINT UNSIGNED NOT NULL` 来说，一列正好 8 字节，所以只用到了第一列。

如果列可空，要 +1 字节存 NULL 标记；`VARCHAR` 还要加长度字节（utf8mb4 通常 2 字节）和字符集宽度。判断时不能只看数字，要结合列类型和是否可空。

### 4. RR 下，事务 A 第一次 `SELECT` 后，B 插入并提交，A 再 `SELECT` 会看到吗？如果 A 用 `FOR UPDATE` 呢？

普通 `SELECT` 是快照读，A 复用事务第一条 SELECT 生成的 Read View，所以**看不到** B 新插入的行，第二次 count 仍是 0。

`FOR UPDATE` 是当前读，会读最新提交版本，所以**能看到** B 的行，并给它加锁。注意：如果 A 第一次就用 `FOR UPDATE`，RR 会锁住间隙，B 的插入会先被挡住，根本提交不了。

### 5. 为什么 binlog 用 `ROW` 格式时，批量更新 100 万行可能打爆磁盘？

`ROW` 格式记录每一行的 before image 和 after image，100 万行就是 100 万组行镜像；行越宽、索引越多，binlog 越大。

大事务还会让 binlog cache 溢出到临时文件，并长时间占着 undo、redo 和锁。解决方式是按主键分批（如每批 1000 行）提交，必要时用 `binlog_row_image=MINIMAL` 只记录被改的列。

### 6. 一条 `UPDATE` 从收到 SQL 到返回客户端，redo/undo/binlog 的写入顺序是什么？

简化版：

```text
读页到 Buffer Pool → 加 X 锁 → 写 undo（旧值）
→ 修改内存页并生成 redo
→ 提交：redo prepare → 写 binlog → redo commit → 返回客户端
```

要点是：undo 在修改前写，保证能回滚和 MVCC；redo 在修改页的过程中产生，提交时先进入 prepare，再写 binlog，最后 commit。两阶段提交保证 redo 和 binlog 要么都生效、要么都不生效。脏页刷盘是后台异步做的，不在返回客户端之前。

### 7. 深分页为什么慢？keyset 分页的缺点是什么？

`LIMIT 900000, 20` 不是「跳过」90 万行，而是真的读出 90 万行再丢掉，成本与 offset 成正比。

keyset 用上一页最后一个 `(created_at, id)` 作为游标，从索引位置继续，成本只和页大小有关。缺点是：不能随机跳到第 N 页；必须有稳定且唯一的排序键；游标要防篡改；排序键被更新时可能漏行或重复。

### 8. 唯一索引能不能完全替代「先查再插」？为什么？

能解决**并发重复插入**：唯一约束在数据库内部是原子的，两个事务同时插，只有一个成功，另一个报 `1062`。先查再插存在 TOCTOU 窗口，两个事务都可能查到「不存在」。

但不能替代所有业务校验：它管不了「一天最多发 3 篇」「不能关注自己」这类规则；软删除后唯一键仍可能冲突；应用还必须处理重复键异常，不能假设插入一定成功。

### 9. 为什么长事务会导致 undo 表空间膨胀？

MVCC 的旧版本要保留给活跃 Read View。长事务一直持有很早的 Read View，purge 线程就不能删除它之后的 undo 版本，历史版本链越积越长，undo 表空间随之膨胀。

同时长事务还长期持锁、放大 redo/binlog、拖慢崩溃恢复。监控 `history list length`，把大事务拆小、尽快提交。

### 10. `EXPLAIN` 的 `rows` 和 `EXPLAIN ANALYZE` 的 `actual rows` 不一致，说明什么？

`rows` 是优化器基于统计信息/采样做的**估算**，`actual rows` 是真实执行结果。两者差很多，说明统计信息过期、数据分布倾斜、列之间有相关性，或者谓词没法被准确估算。

先 `ANALYZE TABLE` 更新统计，再考虑直方图、联合索引、改写 SQL；不要只看 `cost` 选计划，最终以 `EXPLAIN ANALYZE` 的实际行数和时间为准。

---

## 4. 300 字总结：这周最反直觉的发现

这周最反直觉的发现，不是「B+ 树很厉害」，而是**同一个 SQL 的 573ms 和 96ms 可以同时为真**。

第一次在 100 万行表上跑无索引查询，冷读 573ms；重启后连续热跑，变成 96ms；而第一次灌完数据时，我甚至见过 2.2 秒。SQL 没变，变的只是 Buffer Pool 里有多少页。所以讲性能必须先说缓存状态，否则数字没有意义。

第二个反直觉点是 skip scan。查询只带 `created_at`，按理说用不上 `(status, created_at)`，但 MySQL 8 枚举了 status 的两个值，硬是绕过了最左前缀。可当我把前导列换成 49,704 个作者的 `author_id`，它立刻退化成 full index scan。原来「最左前缀」不是被推翻了，只是优化器在算一笔账：枚举成本划不划算。

现在我判断一条查询，先不看「有没有索引」，而是问三件事：扫多少行？返回多少行？要不要回表？索引不是魔法，它只是让你少读几个 16KB 的页。

---

## 5. 验收清单

- [x] 20 条 SQL 能独立写出，并说清走什么索引
- [x] ER 图覆盖 9 张表，标出 1:N、多对多、多态关联
- [x] 10 道自测题能用自己的话回答
- [x] 300 字总结写完
- [x] 读查询在本机实跑，写查询事务回滚验证
- [x] 发现并修复 `run-index-experiments.sh` 跑完后不恢复 comments/follows/notifications 索引的问题（新增 `queries/13-restore-indexes.sql`）
