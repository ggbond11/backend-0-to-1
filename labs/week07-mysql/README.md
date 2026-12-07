# W7 MySQL 实验：100 万行数据上的索引、事务与执行计划

配套讲义：[`docs/week-07.md`](../../docs/week-07.md)

## 这个实验要回答的问题

1. 没有索引时，`WHERE author_id = ?` 到底扫了多少行？
2. 加了 `(author_id, created_at)` 之后，`EXPLAIN` 的哪几个字段变了？
3. 覆盖索引和回表的差别，能不能在 `EXPLAIN ANALYZE` 里看见？
4. 联合索引为什么讲「最左前缀」？`WHERE created_at > ?` 什么时候能用 skip scan、什么时候退回全表？
5. `LIKE '%关键词%'` 为什么必然全表扫描？
6. `LIMIT 900000, 20` 为什么慢？keyset 分页为什么快？
7. `READ COMMITTED` 和 `REPEATABLE READ` 在同一段代码下，读到的值有什么不同？
8. 幻读在 RR 下真的被解决了吗？间隙锁锁的是什么？
9. 死锁长什么样？MySQL 会牺牲谁？

## 快速开始

```bash
cd labs/week07-mysql

./up.sh          # 第一次会灌 100 万行，约 30 秒~3 分钟
./mysql.sh       # 进入交互式 shell
```

连接信息：

| 项 | 值 |
|---|---|
| host | `127.0.0.1` |
| port | `3307` |
| user | `root` |
| password | `pagehub` |
| database | `pagehub` |

也可以不用脚本，直接：

```bash
docker compose exec -e MYSQL_PWD=pagehub mysql mysql -uroot pagehub
```

## 数据规模

| 表 | 行数 | 用途 |
|---|---:|---|
| `users` | 50,000 | 作者分布 |
| `posts` | 1,048,576 | 索引 / 分页 / 执行计划 |
| `comments` | 1,048,576 | 评论列表索引 |
| `post_likes` | 524,288 | 唯一索引幂等 |
| `follows` | ~310,000 | 关注流 JOIN |
| `post_tags` | ~349,000 | 多对多 |
| `notifications` | ~104,000 | 未读通知联合索引 |
| `accounts` | 2 | 事务 / 锁 |

`posts.author_id` 均匀落在 1~50000，所以每个作者大约 21 篇；`status` 只有 0/1，10% 是 0。

## 实验目录

| 文件 | 内容 |
|---|---|
| `queries/00-drop-indexes.sql` | 删掉所有二级索引，回到基线 |
| `queries/01-full-scan.sql` | 无索引全表扫描 |
| `queries/02-add-index.sql` | 建回 posts 的三个索引（实验 1 用） |
| `queries/03-index-scan.sql` | 同一查询走索引 |
| `queries/04-covering-index.sql` | 覆盖索引 vs 回表 |
| `queries/05-leftmost-prefix.sql` | 联合索引最左前缀 |
| `queries/06-like.sql` | `LIKE` 与索引 |
| `queries/07-deep-pagination.sql` | 深分页 vs keyset |
| `queries/08-join-groupby.sql` | JOIN / GROUP BY / 关注流 |
| `queries/09-window.sql` | 窗口函数 |
| `queries/10-slow-log.sql` | 慢查询日志 |
| `queries/11-index-stats.sql` | 索引基数与体积 |
| `queries/12-skip-scan.sql` | skip scan 与前导列基数 |
| `queries/13-restore-indexes.sql` | 幂等恢复全部生产索引（脚本收尾用） |

一键跑索引实验：

```bash
./scripts/run-index-experiments.sh | tee notes/index-experiments-raw.txt
```

> 脚本开头会删掉**所有**二级索引，结尾用 `queries/13-restore-indexes.sql` 幂等加回来。中途 Ctrl-C 后，手动执行 `./mysql.sh < queries/13-restore-indexes.sql`，否则 comments / follows / notifications 会一直裸奔。

两个会话的事务实验：

```bash
./scripts/run-isolation.sh
./scripts/run-deadlock.sh
```

> 事务脚本会临时改动 `accounts` 和 `author_id = 999999` 的数据，脚本结束会自己复原。

## 已记录的结果

- [`notes/experiments.md`](notes/experiments.md)：整理后的结论、对照表、待你补充的问题
- [`notes/index-experiments-raw.txt`](notes/index-experiments-raw.txt)：索引 / EXPLAIN 原始输出
- [`notes/isolation-raw.txt`](notes/isolation-raw.txt)：RC vs RR、间隙锁原始输出
- [`notes/deadlock-raw.txt`](notes/deadlock-raw.txt)：死锁 + `INNODB STATUS` 原始输出
- [`notes/skip-scan-raw.txt`](notes/skip-scan-raw.txt)：低基数 vs 高基数前导列的 skip scan 对比
- [`../../docs/week-07-homework.md`](../../docs/week-07-homework.md)：20 条 SQL + ER 图 + 10 道自测答案 + 300 字总结

三个最能说明问题的对比（12-03 复跑，毫秒数为多次测量区间）：

| 对比 | 结果 |
|---|---|
| 无索引 vs 有索引（`author_id=12345`） | 扫 1,048,576 行 / 96–160ms（冷读 573ms）→ 扫 19 行 / 0.01ms |
| 覆盖索引 vs 回表（2 万行） | 3.5–3.8ms → 20–57ms |
| OFFSET 900000 vs keyset | 82–102ms / 900,020 行 → 0.02ms / 20 行 |

## 常用排查

```sql
-- 当前隔离级别
SELECT @@transaction_isolation;

-- 正在运行的事务
SELECT * FROM information_schema.innodb_trx\G

-- 锁等待
SELECT * FROM performance_schema.data_lock_waits\G

-- 表大小
SELECT table_name,
       ROUND((data_length + index_length) / 1024 / 1024, 1) AS total_mb
FROM information_schema.tables
WHERE table_schema = 'pagehub'
ORDER BY total_mb DESC;

-- 清空慢日志表
TRUNCATE mysql.slow_log;
```

## 已知限制

- 这套配置只用于本地学习：root 密码明文写在 `docker-compose.yml` 里，端口暴露到宿主机，**不要照搬到生产**。

- 实验库**没有建外键**。100 万行灌数据时外键检查会明显拖慢初始化；生产里是否使用外键是团队取舍，讲义第 2 节有讨论。
- 容器只给了 512MB buffer pool，足够放下索引但放不下全部数据，所以能观察到真实的磁盘读。
- 时间统一用 UTC，避免 `NOW()` 受容器时区影响。
- 3307 端口是刻意的：不占用你本机可能已有的 3306。

## 重置

```bash
./reset.sh   # 删除数据卷
./up.sh      # 重新初始化
```
