-- 实验 4：LIKE 能不能用索引，看通配符位置
USE pagehub;

-- 4a 前缀匹配：能用 idx_posts_title 做范围扫描
EXPLAIN ANALYZE
SELECT id FROM posts WHERE title LIKE '第 10000 篇%';

-- 4b 前后都有 %：只能全表扫描
EXPLAIN ANALYZE
SELECT id FROM posts WHERE title LIKE '%10000 篇%';

-- 4c 统计一下 4b 到底匹配了多少行（区分度低，索引用处也不大）
SELECT COUNT(*) AS matched FROM posts WHERE title LIKE '%10000 篇%';
