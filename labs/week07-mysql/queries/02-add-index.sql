-- 实验 1b：加回 (author_id, created_at) 联合索引
USE pagehub;

ALTER TABLE posts
  ADD INDEX idx_posts_author_created (author_id, created_at),
  ADD INDEX idx_posts_status_created (status, created_at),
  ADD INDEX idx_posts_title (title);

ANALYZE TABLE posts;
