-- 实验 2：覆盖索引 vs 回表
USE pagehub;

-- 2a 覆盖索引：COUNT(*) 和 SUM(author_id) 需要的列都在
--    idx_posts_author_created(author_id, created_at) 里，不需要回表
EXPLAIN ANALYZE
SELECT COUNT(*), SUM(author_id)
FROM posts
WHERE author_id BETWEEN 1 AND 1000;

-- 2b 回表：view_count 不在索引里，2 万行每行都要回聚簇索引取一次
EXPLAIN ANALYZE
SELECT COUNT(*), SUM(view_count)
FROM posts
WHERE author_id BETWEEN 1 AND 1000;

-- 2c 列表页：只取索引里已有的列，ORDER BY created_at DESC 也能直接用索引顺序
EXPLAIN ANALYZE
SELECT id, author_id, created_at
FROM posts
WHERE author_id = 12345
ORDER BY created_at DESC
LIMIT 20;
