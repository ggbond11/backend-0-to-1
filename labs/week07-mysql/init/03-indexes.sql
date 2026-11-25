SET NAMES utf8mb4;

-- 生产形态的二级索引。实验脚本会先删掉再逐条加回来，用来对比执行计划。
USE pagehub;

ALTER TABLE posts
  ADD INDEX idx_posts_author_created (author_id, created_at),
  ADD INDEX idx_posts_status_created (status, created_at),
  ADD INDEX idx_posts_title (title);

ALTER TABLE comments
  ADD INDEX idx_comments_post_created (post_id, created_at),
  ADD INDEX idx_comments_user (user_id);

ALTER TABLE post_likes
  ADD INDEX idx_likes_target (target_type, target_id);

ALTER TABLE follows
  ADD INDEX idx_follows_followee (followee_id);

ALTER TABLE notifications
  ADD INDEX idx_notifications_user_read_created (user_id, is_read, created_at);

ANALYZE TABLE posts, comments, post_likes, follows, notifications;
