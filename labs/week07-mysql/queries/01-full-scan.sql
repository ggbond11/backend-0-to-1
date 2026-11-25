-- 实验 1a：没有索引时，按作者查帖子 = 全表扫描
USE pagehub;

EXPLAIN ANALYZE
SELECT COUNT(*) FROM posts WHERE author_id = 12345;
