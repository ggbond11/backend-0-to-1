#!/usr/bin/env bash
# 两个会话演示：不可重复读、幻读、间隙锁。
# 用法：./scripts/run-isolation.sh
set -uo pipefail
cd "$(dirname "$0")/.."

Q() { docker compose exec -T -e MYSQL_PWD=pagehub mysql \
        mysql -uroot -N -B -n --default-character-set=utf8mb4 pagehub -e "$1"; }

# 999999 在种子数据范围 1..50000 之外，保证这个作者一开始没有任何帖子；
# 不要用 999，那会删掉种子数据里真实存在的帖子。
reset() {
  Q "UPDATE accounts SET balance = 1000; DELETE FROM posts WHERE author_id = 999999;" >/dev/null
}

echo "MySQL 默认隔离级别："
Q "SELECT @@transaction_isolation;"

for level in "READ-COMMITTED" "REPEATABLE-READ"; do
  reset
  echo
  echo "===== ${level}：不可重复读（A 读两次，B 中间改一次并提交） ====="
  (
    Q "SET SESSION transaction_isolation = '${level}';
       START TRANSACTION;
       SELECT CONCAT('A 第一次读: ', balance) FROM accounts WHERE id = 1;
       DO SLEEP(2);
       SELECT CONCAT('A 第二次读: ', balance) FROM accounts WHERE id = 1;
       COMMIT;"
  ) &
  sleep 0.5
  Q "UPDATE accounts SET balance = balance + 100 WHERE id = 1;" >/dev/null
  wait

  reset
  echo
  echo "===== ${level}：幻读（A 数两次，B 中间插入一篇 author_id=999999） ====="
  (
    Q "SET SESSION transaction_isolation = '${level}';
       START TRANSACTION;
       SELECT CONCAT('A 第一次 count: ', COUNT(*)) FROM posts WHERE author_id = 999999 AND status = 1;
       DO SLEEP(2);
       SELECT CONCAT('A 第二次 count: ', COUNT(*)) FROM posts WHERE author_id = 999999 AND status = 1;
       COMMIT;"
  ) &
  sleep 0.5
  Q "INSERT INTO posts (author_id, title, content_md, status, created_at, updated_at)
     VALUES (999999, '幻读实验：B 插入的帖子', 'x', 1, NOW(), NOW());" >/dev/null
  wait
done

reset
echo
echo "===== REPEATABLE-READ：间隙锁（A 对不存在的 author_id=999999 加 FOR UPDATE） ====="
(
  Q "SET SESSION transaction_isolation = 'REPEATABLE-READ';
     START TRANSACTION;
     SELECT CONCAT('A 锁住了范围，count=', COUNT(*)) FROM posts WHERE author_id = 999999 FOR UPDATE;
     DO SLEEP(3);
     COMMIT;"
) &
sleep 0.5
echo "B 尝试插入 author_id=999999（最多等 1 秒）..."
Q "SET SESSION innodb_lock_wait_timeout = 1;
   INSERT INTO posts (author_id, title, content_md, status, created_at, updated_at)
   VALUES (999999, 'B 被间隙锁挡住', 'x', 1, NOW(), NOW());" \
   && echo "B 插入成功（没有被锁）" || echo "B 插入失败：被间隙锁挡住（ERROR 1205）"
wait

reset
echo
echo "===== READ-COMMITTED：同样的 FOR UPDATE，没有间隙锁 ====="
(
  Q "SET SESSION transaction_isolation = 'READ-COMMITTED';
     START TRANSACTION;
     SELECT CONCAT('A 只锁住已存在的行，count=', COUNT(*)) FROM posts WHERE author_id = 999999 FOR UPDATE;
     DO SLEEP(3);
     COMMIT;"
) &
sleep 0.5
echo "B 尝试插入 author_id=999999..."
Q "SET SESSION innodb_lock_wait_timeout = 1;
   INSERT INTO posts (author_id, title, content_md, status, created_at, updated_at)
   VALUES (999999, 'B 插入成功', 'x', 1, NOW(), NOW());" \
   && echo "B 插入成功（RC 没有间隙锁）" || echo "B 插入失败（意外）"
wait
reset
