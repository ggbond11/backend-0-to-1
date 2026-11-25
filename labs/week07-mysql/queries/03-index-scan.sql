-- 实验 1c：同一个查询，有索引之后
USE pagehub;

EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts WHERE author_id = 12345;

-- 对比：优化器怎么看这条 SQL
EXPLAIN
SELECT COUNT(*) FROM posts WHERE author_id = 12345;
