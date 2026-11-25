-- 实验 5：深分页 OFFSET 为什么会慢，keyset 怎么救
USE pagehub;

-- 5a OFFSET 900000：要沿着主键扫 900020 行，再扔掉前 900000 行
EXPLAIN ANALYZE
SELECT id, title FROM posts ORDER BY id LIMIT 900000, 20;

-- 5b keyset：从上一页最后一个 id 之后取，只扫 20 行
EXPLAIN ANALYZE
SELECT id, title FROM posts WHERE id > 900000 ORDER BY id LIMIT 20;
