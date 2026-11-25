-- 实验 3：联合索引 (author_id, created_at) 的最左前缀
USE pagehub;

-- 3a 用 author_id：能用索引
EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts WHERE author_id = 12345;

-- 3b author_id + created_at：两列都能用
EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts
WHERE author_id = 12345 AND created_at >= '2025-06-01';

-- 3c 只用 created_at：跳过最左列，索引失效，走全表
EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts WHERE created_at >= '2025-06-01';

-- 3d 范围条件放第一列：author_id 之后的那一列无法再用于定位
EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts
WHERE author_id > 10000 AND created_at >= '2025-06-01';
