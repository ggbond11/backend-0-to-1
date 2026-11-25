-- 索引长什么样：基数、选择性、索引占用的空间
USE pagehub;

SELECT index_name, seq_in_index, column_name, cardinality, non_unique
FROM information_schema.statistics
WHERE table_schema = 'pagehub' AND table_name = 'posts'
ORDER BY index_name, seq_in_index;

SELECT COUNT(*) AS total_rows,
       COUNT(DISTINCT author_id) AS distinct_authors,
       COUNT(DISTINCT status) AS distinct_status,
       ROUND(COUNT(DISTINCT author_id) / COUNT(*), 4) AS author_selectivity,
       ROUND(COUNT(DISTINCT status) / COUNT(*), 6) AS status_selectivity
FROM posts;

SELECT table_name, index_name,
       ROUND(stat_value * @@innodb_page_size / 1024 / 1024, 1) AS size_mb
FROM mysql.innodb_index_stats
WHERE database_name = 'pagehub'
  AND stat_name = 'size'
ORDER BY size_mb DESC
LIMIT 10;
