-- 实验收尾：把 00-drop-indexes.sql 删掉的二级索引全部加回来。
-- 用存储过程包一层，重复执行不会报 1061（duplicate key name）。
USE pagehub;

DROP PROCEDURE IF EXISTS add_idx_if_missing;
DELIMITER $$
CREATE PROCEDURE add_idx_if_missing(IN tbl VARCHAR(64), IN idx VARCHAR(64), IN cols VARCHAR(255))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = tbl AND index_name = idx
  ) THEN
    SET @ddl = CONCAT('ALTER TABLE `', tbl, '` ADD INDEX `', idx, '` (', cols, ')');
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_idx_if_missing('posts', 'idx_posts_author_created', 'author_id, created_at');
CALL add_idx_if_missing('posts', 'idx_posts_status_created', 'status, created_at');
CALL add_idx_if_missing('posts', 'idx_posts_title', 'title');
CALL add_idx_if_missing('comments', 'idx_comments_post_created', 'post_id, created_at');
CALL add_idx_if_missing('comments', 'idx_comments_user', 'user_id');
CALL add_idx_if_missing('post_likes', 'idx_likes_target', 'target_type, target_id');
CALL add_idx_if_missing('follows', 'idx_follows_followee', 'followee_id');
CALL add_idx_if_missing('notifications', 'idx_notifications_user_read_created', 'user_id, is_read, created_at');
DROP PROCEDURE add_idx_if_missing;

ANALYZE TABLE posts, comments, post_likes, follows, notifications;
