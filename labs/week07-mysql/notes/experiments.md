# W7 实验记录

> 2026-12-03 在 `mysql:8.4.13` 上复跑，并与 11-25 那轮对照。所有数字都是本机真实输出；毫秒数随缓存波动，所以表格给的是 **多次测量区间**，`rows` 的数量级才稳定。代码块里的 EXPLAIN 可能来自其中某一轮。

## 环境与测量方法

| 项 | 值 |
|---|---|
| MySQL | 8.4.13（`mysql:8.4` 镜像） |
| 平台 | Apple Silicon / Docker Desktop |
| buffer pool | 512 MB |
| 数据量 | posts 1,048,576 / comments 1,048,576 / likes 524,288 / follows 299,993 |
| 隔离级别 | REPEATABLE-READ |
| 索引 | `(author_id, created_at)`、`(status, created_at)`、`(title)` |

**冷读怎么测**：先 `ALTER TABLE ... DROP INDEX` 删掉二级索引，再 `docker compose restart mysql`，让 InnoDB Buffer Pool 清空；重启后的第一条查询记为冷读。之后连续跑 4 次，取稳定值作为热读。

**索引怎么恢复**：`run-index-experiments.sh` 开头会删掉**所有**二级索引，结尾执行 `queries/13-restore-indexes.sql` 幂等加回来（posts / comments / post_likes / follows / notifications）。如果中途 Ctrl-C，手动跑一次这个脚本，否则 comments、follows、notifications 的查询会退化成全表扫描。

> 注意：这只清空了 InnoDB 的 Buffer Pool，Docker VM 的 OS page cache 可能还是热的。所以这里的「冷读 573ms」不是真正的磁盘冷读；第一次灌完数据时我见过 2.2s。

---

## 1. 无索引 vs 有索引

```sql
SELECT COUNT(*) FROM posts WHERE author_id = 12345;
```

无索引（重启后第一条，Buffer Pool 为空）：

```text
-> Aggregate: count(0)  (cost=131494 rows=1) (actual time=573..573 rows=1 loops=1)
    -> Filter: (posts.author_id = 12345)  (cost=121485 rows=100095) (actual time=9.93..573 rows=19 loops=1)
        -> Table scan on posts  (cost=121485 rows=1e+6) (actual time=9.89..548 rows=1.05e+6 loops=1)
```

同一查询连续热跑 4 次：`138ms / 96.1ms / 96.4ms / 96.0ms`；12-03 脚本复跑（未重启）为 `160ms`。

有索引：

```text
-> Aggregate: count(0)  (cost=4.85 rows=1) (actual time=0.0132..0.0132 rows=1 loops=1)
    -> Covering index lookup on posts using idx_posts_author_created (author_id=12345)
       (cost=2.95 rows=19) (actual time=0.00733..0.00912 rows=19 loops=1)
```

| | 无索引 | 有索引 |
|---|---:|---:|
| 扫描行数 | 1,048,576 | 19 |
| 冷读（重启后第一次） | 573 ms（更早一次见过 2.2 s） | — |
| 热读（多次） | 96–160 ms | 0.010–0.013 ms |
| `type` | `ALL` | `ref` |
| `Extra` | - | `Using index` |

**结论**：索引的收益不是常数，它取决于缓存。冷读 573ms、热读 96–160ms、真正磁盘冷读见过 2.2s；走索引始终在 0.01ms 量级，因为它只需要读 19 行。

---

## 2. 覆盖索引 vs 回表

```sql
-- 2a 覆盖：author_id 在索引里
SELECT COUNT(*), SUM(author_id) FROM posts WHERE author_id BETWEEN 1 AND 1000;

-- 2b 回表：view_count 不在索引里
SELECT COUNT(*), SUM(view_count) FROM posts WHERE author_id BETWEEN 1 AND 1000;
```

```text
2a: Aggregate ... (actual time=3.45..3.45 rows=1)   ← 较早一轮；12-03 复跑为 3.78
      -> Covering index range scan on posts using idx_posts_author_created
         over (1 <= author_id <= 1000)  (actual time=0.131..2.01 rows=20988)

2b: Aggregate ... (actual time=57.4..57.4 rows=1)   ← 较早一轮；12-03 复跑为 20.4
      -> Index range scan on posts using idx_posts_author_created
         over (1 <= author_id <= 1000), with index condition  (actual time=1.75..56.8 rows=20988)
```

| 查询 | 扫描行数 | 是否回表 | 时间 |
|---|---:|---|---:|
| `SUM(author_id)` | 20,988 | 否 | 3.45–3.78 ms |
| `SUM(view_count)` | 20,988 | 是，2 万次 | 20.4–57.4 ms |

回表让时间变成 5–17 倍，缓存越冷差距越大（11-25 冷缓存一轮是 3.0ms vs 148ms）。

列表页：

```sql
SELECT id, author_id, created_at
FROM posts WHERE author_id = 12345
ORDER BY created_at DESC LIMIT 20;
```

`Covering index lookup ... (reverse)`，0.038ms，无 filesort。

---

## 3. 最左前缀

索引：`(author_id, created_at)`、`(status, created_at)`。

| 条件 | 计划 | 扫描/返回 | 时间 |
|---|---|---:|---:|
| `author_id = 12345` | covering index lookup | 19 / 19 | 0.008 ms |
| `author_id = 12345 AND created_at >= '2025-06-01'` | covering range | 10 / 10 | 0.008 ms |
| `created_at >= '2025-06-01'` | **skip scan** on `(status, created_at)` | 603,309 / 603,309 | 74–99 ms |
| `author_id > 10000 AND created_at >= ...` | range on author_id | 838,838 / 482,629 | 117–129 ms |

**反直觉点**：第三行没有全表扫描，因为 MySQL 8 会做 skip scan——`status` 只有 0/1 两个值，它枚举两个值，分别扫每段里的 `created_at` 范围。

第四行说明「范围截断」：`author_id > 10000` 是范围，后面的 `created_at` 只能逐行过滤。

第三行还能不能更差？看第 12 节的高基数列实验。

---

## 4. LIKE

| 写法 | 扫描 | 返回 | 时间 |
|---|---:|---:|---:|
| `title LIKE '第 10000 篇%'` | 7 | 7 | 0.011–0.014 ms |
| `title LIKE '%10000 篇%'` | 1,048,576 | 12 | 235–298 ms |

```text
前缀：Covering index range scan ... (actual time=0.0107..0.0117 rows=7)
中缀：Covering index scan ... (actual time=0.0212..224 rows=1.05e+6)
```

**结论**：`%` 在开头，B+ 树不知道从哪里开始找，只能扫完整棵索引。

---

## 5. 深分页

| 写法 | 扫描 | 时间 |
|---|---:|---:|
| `ORDER BY id LIMIT 900000, 20` | 900,020 | 82–102 ms |
| `WHERE id > 900000 ORDER BY id LIMIT 20` | 20 | 0.017–0.024 ms |

```text
OFFSET：Limit/Offset: 20/900000  (actual time=102..102)   ← 12-03 复跑 82.1ms
        -> Index scan on posts using PRIMARY  (rows=900020)
keyset：Limit: 20  (actual time=0.0217..0.0238)
        -> Index range scan on posts using PRIMARY over (900000 < id)  (rows=20)
```

**结论**：OFFSET 的成本与页码成正比；keyset 只和页大小有关。

---

## 6. JOIN / GROUP BY

**GROUP BY 作者发帖数**：

```text
Group aggregate: count(0)  (actual time=0.233..83.5 rows=50000)
  -> Covering index scan on posts using idx_posts_author_created  (rows=1.05e+6)
Sort: post_count DESC  (actual time=89.5..89.5)
```

105 万行索引扫描 + 5 万组聚合 + 排序，约 90ms，全程无回表。

**关注流**：

```text
Nested loop inner join  (actual time=0.0328..0.274 rows=143)
  -> Covering index lookup on f using uk_follows_pair (follower_id=1)  (rows=6)
  -> Filter: (p.status = 1)  (actual rows=23.8)
     -> Index lookup on p using idx_posts_author_created (author_id=f.followee_id)
```

用户 1 关注 6 人，每人约 24 篇，143 行排序取 20，2.36ms。

**最新流**：

```text
Index lookup on posts using idx_posts_status_created (status=1) (reverse)
  (actual time=0.339..0.346 rows=20)
```

`(status, created_at)` 同时完成过滤和排序。

---

## 7. 隔离级别（两会话）

| 场景 | READ COMMITTED | REPEATABLE READ |
|---|---|---|
| 不可重复读：A 读 1000，B +100 并提交，A 再读 | 1100 | 1000 |
| 幻读：A count 0，B 插入并提交，A 再 count | 1 | 0 |

原始输出见 [`isolation-raw.txt`](isolation-raw.txt)。

**结论**：RC 每条 SELECT 新 Read View；RR 复用事务第一条 SELECT 的 Read View。

---

## 8. 间隙锁

| 隔离级别 | A: `WHERE author_id=999999 FOR UPDATE` | B: `INSERT author_id=999999` |
|---|---|---|
| RR | 锁住不存在的范围 | **阻塞 1s 后 1205** |
| RC | 只锁已存在的行 | 立即成功 |

```text
RR: A 锁住了范围，count=0
    B 尝试插入 author_id=999999（最多等 1 秒）...
    ERROR 1205 (HY000): Lock wait timeout exceeded
RC: B 插入成功（RC 没有间隙锁）
```

> 测试作者用 `999999`，在种子数据的 1..50000 之外。之前用 999 会把种子里真实存在的 24 篇帖子删掉，已修。

**结论**：RR 用间隙锁阻止幻读，代价是并发插入被阻塞。

---

## 9. 死锁

```text
[B] ERROR 1213 (40001): Deadlock found when trying to get lock; try restarting transaction
[A] A 提交成功

结束后余额：id=1 1010, id=2 1010
```

B 的两条 UPDATE 全部回滚，A 的两条都生效。完整 `INNODB STATUS` 见 [`deadlock-raw.txt`](deadlock-raw.txt)。

看死锁日志的顺序：先看两个事务在做什么，再看 HOLDS / WAITING，就能还原环。

---

## 10. 慢查询日志

```text
query_time  rows_examined  rows_sent  sql_text
0.323977    1048576        1          SELECT COUNT(*) FROM posts WHERE content_md LIKE '%第 10000 篇%'
```

扫 105 万行，返回 1 行，324ms。`rows_examined / rows_sent` 是最直观的低效指标。

> 日志里还混着死锁脚本的 `DO SLEEP(1)` 和一条 `UPDATE accounts`，那是因为 12-03 先跑了死锁实验。这里只取 `content_md LIKE` 这一行。

---

## 11. 索引体积与基数

```text
posts  PRIMARY                     354.9 MB
posts  idx_posts_title              57.7 MB
posts  idx_posts_author_created     31.6 MB
posts  idx_posts_status_created     22.5 MB
```

| 列 | cardinality | 说明 |
|---|---:|---|
| `author_id` | 49,704 | 约 5 万作者，每作者约 21 篇 |
| `created_at`（索引第二列） | 521,855 | 近似唯一 |
| `status` | 1（统计采样） | 实际只有 2 个值 |
| `title` | 539,591 | 标题重复率高，但前缀区分度够 |

三个二级索引合计 111.8MB，约占主键数据的 31%。

---

## 12. 三个问题的答案

### Q1：冷读 / 热读分别是多少？

- 冷读（重启 MySQL 清空 Buffer Pool 后的第一条）：**573ms**
- 热读（多次）：96–160ms；连续 4 次那组是 138 / 96.1 / 96.4 / 96.0ms，中位数 **96ms**
- 走索引：**0.010–0.013ms**

冷热差约 6 倍。原因不是 SQL 变了，是 1,048,576 个数据页里有多少已经在 Buffer Pool。

### Q2：`idx_posts_author_created` 的 cardinality 是多少？

```text
author_id   49,704
created_at  521,855
```

选择性 = 49,704 / 1,048,576 ≈ **4.74%**，平均每个作者 21 行。这就是它比 `status` 适合做索引的原因。

### Q3：把 `status` 换成高基数列，skip scan 还会发生吗？

不会。实验过程：

**A. 有 `(status, created_at)`（前导列 2 个值）：**

```text
-> Covering index skip scan on posts using idx_posts_status_created
   over '2025-06-01' <= created_at  (actual rows=603309)
总耗时 74–99ms
```

**B. 删掉 `(status, created_at)`，只剩 `(author_id, created_at)`（前导列 49,704 个值）：**

```text
-> Covering index scan on posts using idx_posts_author_created
   (cost=105775 rows=1e+6) (actual rows=1.05e+6)
总耗时 88–96ms
```

计划从 **skip scan** 退化成了 **full index scan**，扫了 1,048,576 个索引项。即使 `FORCE INDEX` 也是 full index scan，不会变成 skip scan。原始输出见 [`skip-scan-raw.txt`](skip-scan-raw.txt)。

**原因**：skip scan 的代价 ≈ 前导列不同值个数 × 每个值的范围扫描成本。前导列只有 2 个值时很划算；有 5 万个值时，枚举成本超过了直接全索引扫描，优化器就放弃。

所以「最左前缀」的教科书结论仍然成立：**能跳过最左列，是优化器的特例，不是你的权利。**

---

## 一句话总结

| 现象 | 数字 |
|---|---|
| 索引把「扫 105 万行」变成「扫 19 行」 | 96–160ms → 0.01ms |
| 回表是 2 万次随机主键查找 | 3.5ms → 20–57ms |
| 前导通配符让索引完全失效 | 0.011ms → 235–298ms |
| 深分页的成本与页码成正比 | 82–102ms → 0.02ms |
| RR 的间隙锁会挡住插入 | 1205 / RC 成功 |
| skip scan 只救低基数前导列 | 2 个值可以，5 万个值退化 |

下一步：把这几个数字写成公众号和小红书，具体结构见 `docs/week-07.md` 第 11 节。
