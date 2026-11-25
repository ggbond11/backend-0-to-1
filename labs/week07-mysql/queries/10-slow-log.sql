-- 实验 8：慢查询日志（log_output=TABLE，超过 200ms 自动记录）
USE pagehub;

-- 故意跑一条慢 SQL
SELECT COUNT(*) FROM posts WHERE content_md LIKE '%第 10000 篇%';

SELECT start_time, query_time, lock_time, rows_examined, rows_sent,
       LEFT(sql_text, 120) AS sql_text
FROM mysql.slow_log
ORDER BY start_time DESC
LIMIT 5;
