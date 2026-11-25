-- 把所有二级索引删掉，回到「只有主键」的基线。
-- 用存储过程包一层，重复执行不会报 1091（index doesn't exist）。
USE pagehub;

DROP PROCEDURE IF EXISTS drop_idx_if_exists;
DELIMITER $$
CREATE PROCEDURE drop_idx_if_exists(IN tbl VARCHAR(64), IN idx VARCHAR(64))
BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = tbl AND index_name = idx
  ) THEN
    SET @ddl = CONCAT('ALTER TABLE `', tbl, '` DROP INDEX `', idx, '`');
    PREPARE stmt FROM @ddl;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL drop_idx_if_exists('posts', 'idx_posts_author_created');
CALL drop_idx_if_exists('posts', 'idx_posts_status_created');
CALL drop_idx_if_exists('posts', 'idx_posts_title');
CALL drop_idx_if_exists('comments', 'idx_comments_post_created');
CALL drop_idx_if_exists('comments', 'idx_comments_user');
CALL drop_idx_if_exists('post_likes', 'idx_likes_target');
CALL drop_idx_if_exists('follows', 'idx_follows_followee');
CALL drop_idx_if_exists('notifications', 'idx_notifications_user_read_created');
DROP PROCEDURE drop_idx_if_exists;

ANALYZE TABLE posts, comments, post_likes, follows, notifications;
