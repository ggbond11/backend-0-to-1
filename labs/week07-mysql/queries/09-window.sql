-- 实验 7：窗口函数——每个作者最新 3 篇
USE pagehub;

WITH ranked AS (
  SELECT id, author_id, title, created_at,
         ROW_NUMBER() OVER (PARTITION BY author_id ORDER BY created_at DESC, id DESC) AS rn
  FROM posts
  WHERE author_id BETWEEN 1 AND 200
)
SELECT author_id, rn, id, title, created_at
FROM ranked
WHERE rn <= 3
ORDER BY author_id, rn
LIMIT 15;
