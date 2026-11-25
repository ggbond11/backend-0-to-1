SET NAMES utf8mb4;

-- 生成实验数据：5 万用户、约 105 万帖子、105 万评论、52 万点赞。
-- 首次初始化 1~3 分钟，属于正常现象。
USE pagehub;

SET SESSION cte_max_recursion_depth = 100000;

-- 1) 用户：5 万
INSERT INTO users (id, email, nickname, password_hash, status, created_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1
  UNION ALL
  SELECT n + 1 FROM seq WHERE n < 50000
)
SELECT n,
       CONCAT('user', n, '@pagehub.dev'),
       CONCAT('用户', n),
       '$2a$10$labonlynotarealbcrypthashxxxxxxxxxxxxxxxxxxxxxxxxxxxxx',
       1,
       TIMESTAMP('2025-01-01 00:00:00') + INTERVAL n MINUTE
FROM seq;

-- 2) 帖子：从 1 行反复翻倍，20 次 = 1,048,576 行
DROP PROCEDURE IF EXISTS seed_posts;
DELIMITER $$
CREATE PROCEDURE seed_posts()
BEGIN
  DECLARE i INT DEFAULT 0;

  INSERT INTO posts (author_id, title, content_md, status, like_count, comment_count, view_count, created_at, updated_at)
  VALUES (12345, '第 1 篇：MySQL 索引笔记',
          CONCAT('这是第 1 篇用于索引实验的正文。', REPEAT('索引让查询从全表扫描变成定位。', 4)),
          1, 0, 0, 0, '2025-01-01 00:00:00', '2025-01-01 00:00:00');

  WHILE i < 20 DO
    INSERT INTO posts (author_id, title, content_md, status, like_count, comment_count, view_count, created_at, updated_at)
    SELECT 1 + (id * 7919) % 50000,
           CONCAT('第 ', id, ' 篇：MySQL 索引笔记'),
           CONCAT('这是第 ', id, ' 篇用于索引实验的正文。', REPEAT('索引让查询从全表扫描变成定位。', 4)),
           IF(id % 10 = 0, 0, 1),
           id % 100,
           id % 20,
           (id * 37) % 100000,
           TIMESTAMP('2025-01-01 00:00:00') + INTERVAL ((id * 7919) % 31536000) SECOND,
           TIMESTAMP('2025-01-01 00:00:00') + INTERVAL ((id * 7919) % 31536000) SECOND
    FROM posts;
    SET i = i + 1;
  END WHILE;
END$$
DELIMITER ;
CALL seed_posts();
DROP PROCEDURE seed_posts;

-- 3) 评论：约 105 万
INSERT INTO comments (post_id, user_id, parent_id, content, status, like_count, created_at)
SELECT 1 + (id % 1048576),
       1 + (id * 31) % 50000,
       NULL,
       CONCAT('评论 #', id, '：这篇把回表讲清楚了。'),
       IF(id % 20 = 0, 0, 1),
       id % 10,
       TIMESTAMP('2025-02-01 00:00:00') + INTERVAL (id % 2592000) SECOND
FROM posts;

-- 4) 点赞：约 52 万
INSERT INTO post_likes (user_id, target_type, target_id, created_at)
SELECT 1 + (id % 50000), 1, id,
       TIMESTAMP('2025-03-01 00:00:00') + INTERVAL (id % 2592000) SECOND
FROM posts
WHERE id % 2 = 0;

-- 5) 关注：约 30 万
-- 注意：不能直接从 posts 取 id 做取模。id 以 5 为步长时，
-- (id % 50000, id * 17 % 50000) 只有 1 万种组合，唯一键会把大部分行 IGNORE 掉。
-- 用递增 n + 每 5 万行换一次偏移，才能得到分散且不重复的关注对。
SET SESSION cte_max_recursion_depth = 400000;
INSERT IGNORE INTO follows (follower_id, followee_id, created_at)
WITH RECURSIVE seq(n) AS (
  SELECT 1
  UNION ALL
  SELECT n + 1 FROM seq WHERE n < 300000
)
SELECT 1 + (n % 50000),
       1 + ((n * 13 + FLOOR(n / 50000)) % 50000),
       TIMESTAMP('2025-01-15 00:00:00') + INTERVAL (n % 2592000) SECOND
FROM seq
WHERE 1 + (n % 50000) <> 1 + ((n * 13 + FLOOR(n / 50000)) % 50000);

-- 6) 标签 20 个 + 帖子标签约 35 万
INSERT INTO tags (id, name)
WITH RECURSIVE seq(n) AS (
  SELECT 1
  UNION ALL
  SELECT n + 1 FROM seq WHERE n < 20
)
SELECT n, CONCAT('tag-', LPAD(n, 2, '0')) FROM seq;

INSERT IGNORE INTO post_tags (post_id, tag_id)
SELECT id, 1 + id % 20 FROM posts WHERE id % 3 = 0;

-- 7) 通知：约 10 万
INSERT INTO notifications (user_id, type, actor_id, target_type, target_id, content, is_read, created_at)
SELECT 1 + (id % 50000), 1 + id % 3, 1 + (id * 7) % 50000, 1, id,
       CONCAT('有人赞了你的第 ', id, ' 篇帖子'), IF(id % 3 = 0, 1, 0),
       TIMESTAMP('2025-04-01 00:00:00') + INTERVAL (id % 2592000) SECOND
FROM posts
WHERE id % 10 = 0;

-- 8) 余额账户：事务实验用
INSERT INTO accounts (user_id, balance) VALUES (1, 1000), (2, 1000);

ANALYZE TABLE users, posts, comments, post_likes, follows, tags, post_tags, notifications, accounts;

SELECT 'seed done' AS msg,
       (SELECT COUNT(*) FROM users)      AS users,
       (SELECT COUNT(*) FROM posts)      AS posts,
       (SELECT COUNT(*) FROM comments)   AS comments,
       (SELECT COUNT(*) FROM post_likes) AS likes;
