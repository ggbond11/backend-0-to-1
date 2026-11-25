# W7 实验记录

> 这里记录本机跑出来的真实数字，以及每个实验「应该看懂什么」。
> 换一台机器，毫秒数会变；`rows` 的数量级不变。如果你那边的 `rows` 也差很多，先确认数据量。

## 环境

| 项 | 值 |
|---|---|
| MySQL | 8.4.13 |
| 容器 | `mysql:8.4`，Apple Silicon |
| buffer pool | 512 MB |
| 数据量 | posts 1,048,576 / comments 1,048,576 / likes 524,288 |
| 隔离级别 | REPEATABLE-READ |

> 时间受 Buffer Pool 影响很大：同一个全表扫描，冷读 2.2s，热缓存 0.22s。下面的数字都标注了冷/热。

---

## 1. 无索引 vs 有索引

```sql
SELECT COUNT(*) FROM posts WHERE author_id = 12345;
```

| | 无索引 | 有 `(author_id, created_at)` |
|---|---:|---:|
| 扫描行数 | 1,048,576 | 19 |
| 时间（本次半冷） | 476 ms | 0.018 ms |
| 时间（热 / 完全冷） | 219 ms / 2.2 s | ~0.01 ms |
| type | ALL | ref |
| Extra | - | Using index |

**看懂什么**：差别不在「磁盘更快」，在「扫 105 万行 vs 19 行」。索引把 O(n) 变成 O(log n)。

---

## 2. 覆盖索引 vs 回表

```sql
-- 2a 覆盖：author_id 在索引里
SELECT COUNT(*), SUM(author_id) FROM posts WHERE author_id BETWEEN 1 AND 1000;

-- 2b 回表：view_count 不在索引里
SELECT COUNT(*), SUM(view_count) FROM posts WHERE author_id BETWEEN 1 AND 1000;
```

| 查询 | 扫描行数 | 是否回表 | 时间 |
|---|---:|---|---:|
| `SUM(author_id)` | 20,988 | 否 | 3.2 ms |
| `SUM(view_count)` | 20,988 | 是，2 万次 | 65.8 ms |

第一次冷缓存跑时是 3.0 ms vs 148 ms。**回表是随机 IO，缓存越冷、差距越大。**

列表页：

```sql
SELECT id, author_id, created_at
FROM posts WHERE author_id = 12345
ORDER BY created_at DESC LIMIT 20;
```

`Covering index lookup ... (reverse)`，0.035 ms，无 filesort。

---

## 3. 最左前缀

索引：`(author_id, created_at)`、`(status, created_at)`。

| 条件 | 计划 | 扫描/返回 | 时间 |
|---|---|---:|---:|
| `author_id = 12345` | covering index lookup | 19 / 19 | 0.010 ms |
| `author_id = 12345 AND created_at >= '2025-06-01'` | covering range | 10 / 10 | 0.015 ms |
| `created_at >= '2025-06-01'` | **skip scan** on `(status, created_at)` | 603,309 / 603,309 | 97 ms |
| `author_id > 10000 AND created_at >= ...` | range on author_id | 838,838 / 482,629 | 156 ms |

**反直觉点**：第三行没有全表扫描，因为 MySQL 8 会做 skip scan（枚举 status 的 2 个值）。但如果前导列基数很高，skip scan 不划算，就会退回全表。

第四行说明：`author_id` 是范围条件，后面的 `created_at` 只能过滤，不能用于定位。

---

## 4. LIKE

| 写法 | 扫描 | 返回 | 时间 |
|---|---:|---:|---:|
| `title LIKE '第 10000 篇%'` | 7 | 7 | 0.011 ms |
| `title LIKE '%10000 篇%'` | 1,048,576 | 12 | 221 ms |

**看懂什么**：`%` 在开头，B+ 树无法定位起点，只能扫完整棵索引。

---

## 5. 深分页

| 写法 | 扫描 | 时间 |
|---|---:|---:|
| `ORDER BY id LIMIT 900000, 20` | 900,020 | 142 ms |
| `WHERE id > 900000 ORDER BY id LIMIT 20` | 20 | 0.022 ms |

**看懂什么**：OFFSET 的成本与页码成正比；keyset 只和页大小有关。

---

## 6. JOIN / GROUP BY

**GROUP BY 作者发帖数**：

```text
Group aggregate: count(0)  (actual time=0.314..90 rows=50000)
  -> Covering index scan on posts using idx_posts_author_created  (rows=1.05e+6)
Sort: post_count DESC  (actual time=94.2..94.2)
```

105 万行索引扫描 + 5 万组聚合 + 排序，约 94ms，全程无回表。

**关注流**：

```text
Nested loop inner join  (actual time=0.0791..0.51 rows=143)
  -> Covering index lookup on f using uk_follows_pair (follower_id=1)  (rows=6)
  -> Index lookup on p using idx_posts_author_created (author_id=f.followee_id)  (rows=23.8)
```

用户 1 关注 6 人，每人约 24 篇，143 行排序取 20，3.9ms。

**最新流**：

```text
Index lookup on posts using idx_posts_status_created (status=1) (reverse)
  (actual time=0.582..0.583 rows=20)
```

`(status, created_at)` 同时完成过滤和排序。

---

## 7. 隔离级别（两会话）

| 场景 | READ COMMITTED | REPEATABLE READ |
|---|---|---|
| 不可重复读：A 读 1000，B +100 并提交，A 再读 | 1100 | 1000 |
| 幻读：A count 0，B 插入并提交，A 再 count | 1 | 0 |

**看懂什么**：RC 每条 SELECT 新 Read View；RR 复用事务第一条 SELECT 的 Read View。

---

## 8. 间隙锁

| 隔离级别 | A: `WHERE author_id=999 FOR UPDATE` | B: `INSERT author_id=999` |
|---|---|---|
| RR | 锁住不存在的范围 | **阻塞 1s 后 1205** |
| RC | 只锁已存在的行 | 立即成功 |

```text
RR: ERROR 1205 (HY000): Lock wait timeout exceeded
RC: B 插入成功（RC 没有间隙锁）
```

**看懂什么**：RR 用间隙锁阻止幻读，代价是并发插入被阻塞。

---

## 9. 死锁

```text
[B] ERROR 1213 (40001): Deadlock found when trying to get lock; try restarting transaction
[A] A 提交成功

结束后余额：id=1 1010, id=2 1010
```

B 的两条 UPDATE 全部回滚，A 的两条都生效。

看 `SHOW ENGINE INNODB STATUS` 的 `LATEST DETECTED DEADLOCK`：先看两个事务在做什么，再看 HOLDS / WAITING，就能还原环。

---

## 10. 慢查询日志

```text
query_time  rows_examined  rows_sent  sql_text
0.364811    1048576        1          SELECT COUNT(*) FROM posts WHERE content_md LIKE '%第 10000 篇%'
```

扫 105 万行，返回 1 行。`rows_examined / rows_sent` 是最直观的「低效指标」。

---

## 11. 索引体积

| 索引 | 大小 |
|---|---:|
| PRIMARY | 354.9 MB |
| idx_posts_title | 57.7 MB |
| idx_posts_author_created | 31.6 MB |
| idx_posts_status_created | 22.5 MB |

三个二级索引合计 111.8MB，约占主键数据的 31%。

---

## 待你补充

1. 你的机器上，实验 1 的冷读/热读分别是多少？
2. 你的 `EXPLAIN` 里 `idx_posts_author_created` 的 `cardinality` 是多少？
3. 把实验 3 第三行的 `status` 换成高基数列（比如 `author_id`），skip scan 还会发生吗？为什么？

把答案写在这里，再开始写公众号。
