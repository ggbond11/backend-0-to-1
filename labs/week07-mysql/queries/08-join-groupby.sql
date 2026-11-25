-- 实验 6：JOIN / GROUP BY / 关注流
USE pagehub;

-- 6a 发帖最多的 10 个作者：GROUP BY 走覆盖索引
EXPLAIN ANALYZE
SELECT author_id, COUNT(*) AS post_count
FROM posts
GROUP BY author_id
ORDER BY post_count DESC
LIMIT 10;

-- 6b 用户 1 的关注流：先查关注关系，再按作者取帖子
EXPLAIN ANALYZE
SELECT p.id, p.title, p.created_at
FROM follows f
JOIN posts p ON p.author_id = f.followee_id
WHERE f.follower_id = 1 AND p.status = 1
ORDER BY p.created_at DESC
LIMIT 20;

-- 6c 首页最新流：status + created_at 联合索引直接给出顺序
EXPLAIN ANALYZE
SELECT id, title, created_at
FROM posts
WHERE status = 1
ORDER BY created_at DESC
LIMIT 20;
