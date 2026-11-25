SET NAMES utf8mb4;

-- W7 实验库：PageHub 的核心表
--
-- 和 docs/product-spec.md 的差异只有命名：
--   user -> users, post -> posts, like -> post_likes ...
-- 因为 `like` 是 SQL 关键字，单数表名在查询里要一直加反引号，实验代码会很吵。
--
-- 这里先不建二级索引，03-indexes.sql 在灌完数据后再建。
-- 这样你能亲眼看到「有索引 / 没索引」的差别，而不是一上来就已经优化好了。

CREATE DATABASE IF NOT EXISTS pagehub
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;

USE pagehub;

DROP TABLE IF EXISTS notifications;
DROP TABLE IF EXISTS post_tags;
DROP TABLE IF EXISTS tags;
DROP TABLE IF EXISTS follows;
DROP TABLE IF EXISTS post_likes;
DROP TABLE IF EXISTS comments;
DROP TABLE IF EXISTS posts;
DROP TABLE IF EXISTS accounts;
DROP TABLE IF EXISTS users;

CREATE TABLE users (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  email         VARCHAR(120)    NOT NULL,
  nickname      VARCHAR(40)     NOT NULL,
  password_hash VARCHAR(100)    NOT NULL,
  bio           VARCHAR(200)    NOT NULL DEFAULT '',
  role          TINYINT         NOT NULL DEFAULT 0 COMMENT '0=普通用户 1=管理员',
  status        TINYINT         NOT NULL DEFAULT 1 COMMENT '1=正常 0=禁用',
  created_at    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_users_email (email)
) ENGINE=InnoDB COMMENT='用户';

CREATE TABLE posts (
  id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  author_id     BIGINT UNSIGNED NOT NULL,
  title         VARCHAR(120)    NOT NULL,
  content_md    MEDIUMTEXT      NOT NULL,
  status        TINYINT         NOT NULL DEFAULT 1 COMMENT '1=已发布 0=草稿/删除',
  like_count    INT             NOT NULL DEFAULT 0,
  comment_count INT             NOT NULL DEFAULT 0,
  view_count    INT             NOT NULL DEFAULT 0,
  created_at    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id)
) ENGINE=InnoDB COMMENT='帖子';

CREATE TABLE comments (
  id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  post_id    BIGINT UNSIGNED NOT NULL,
  user_id    BIGINT UNSIGNED NOT NULL,
  parent_id  BIGINT UNSIGNED NULL COMMENT '二级评论指向父评论',
  content    VARCHAR(500)    NOT NULL,
  status     TINYINT         NOT NULL DEFAULT 1,
  like_count INT             NOT NULL DEFAULT 0,
  created_at DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id)
) ENGINE=InnoDB COMMENT='评论';

CREATE TABLE post_likes (
  id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id     BIGINT UNSIGNED NOT NULL,
  target_type TINYINT         NOT NULL COMMENT '1=帖子 2=评论',
  target_id   BIGINT UNSIGNED NOT NULL,
  created_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  -- 同一个用户对同一个对象只能点一次：幂等由数据库兜底，而不是靠应用先查再插
  UNIQUE KEY uk_likes_user_target (user_id, target_type, target_id)
) ENGINE=InnoDB COMMENT='点赞';

CREATE TABLE follows (
  id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  follower_id BIGINT UNSIGNED NOT NULL,
  followee_id BIGINT UNSIGNED NOT NULL,
  created_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_follows_pair (follower_id, followee_id)
) ENGINE=InnoDB COMMENT='关注关系';

CREATE TABLE tags (
  id   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  name VARCHAR(30)     NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_tags_name (name)
) ENGINE=InnoDB COMMENT='标签';

CREATE TABLE post_tags (
  post_id BIGINT UNSIGNED NOT NULL,
  tag_id  BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (post_id, tag_id),
  KEY idx_post_tags_tag (tag_id, post_id)
) ENGINE=InnoDB COMMENT='帖子-标签';

CREATE TABLE notifications (
  id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id     BIGINT UNSIGNED NOT NULL COMMENT '收通知的人',
  type        TINYINT         NOT NULL COMMENT '1=点赞 2=评论 3=关注',
  actor_id    BIGINT UNSIGNED NOT NULL COMMENT '触发的人',
  target_type TINYINT         NOT NULL,
  target_id   BIGINT UNSIGNED NOT NULL,
  content     VARCHAR(200)    NOT NULL DEFAULT '',
  is_read     TINYINT         NOT NULL DEFAULT 0,
  created_at  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id)
) ENGINE=InnoDB COMMENT='通知';

-- 事务 / 锁实验用：余额表
CREATE TABLE accounts (
  id      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  balance BIGINT          NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_accounts_user (user_id)
) ENGINE=InnoDB COMMENT='账户余额，仅用于事务实验';
