-- 实验 10：skip scan 只救「低基数前导列」
--
-- 这个实验会临时删掉 idx_posts_status_created，结束时会加回来。
-- 如果中途 Ctrl-C，先手动确认索引是否存在：
--   SHOW INDEX FROM posts;
USE pagehub;

-- 12a 前导列 status 只有 0/1 两个值：skip scan 很划算
EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts WHERE created_at >= '2025-06-01';

-- 12b 临时删掉 status 索引，只剩 (author_id, created_at)
--     前导列 author_id 有 5 万个不同值
ALTER TABLE posts DROP INDEX idx_posts_status_created;
ANALYZE TABLE posts;

EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts WHERE created_at >= '2025-06-01';

-- 12c 强制走 author 索引，确认它也不会变成 skip scan
EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts FORCE INDEX (idx_posts_author_created)
WHERE created_at >= '2025-06-01';

-- 12d 恢复生产索引
ALTER TABLE posts ADD INDEX idx_posts_status_created (status, created_at);
ANALYZE TABLE posts;
