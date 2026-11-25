#!/usr/bin/env bash
# 两个事务反序更新同一组行 -> 死锁。MySQL 会立刻回滚其中一个（ERROR 1213）。
set -uo pipefail
cd "$(dirname "$0")/.."

Q() { docker compose exec -T -e MYSQL_PWD=pagehub mysql \
        mysql -uroot -N -B --default-character-set=utf8mb4 pagehub -e "$1" 2>&1; }

Q "UPDATE accounts SET balance = 1000;" >/dev/null
echo "初始余额："; Q "SELECT id, balance FROM accounts ORDER BY id;"

echo
echo "A: 锁 id=1 -> 等 1s -> 锁 id=2"
echo "B: 锁 id=2 -> 等 1s -> 锁 id=1"
echo

( Q "START TRANSACTION;
     UPDATE accounts SET balance = balance + 10 WHERE id = 1;
     DO SLEEP(1);
     UPDATE accounts SET balance = balance + 10 WHERE id = 2;
     COMMIT;
     SELECT 'A 提交成功' AS result;" | sed 's/^/[A] /' ) &

( sleep 0.2
  Q "START TRANSACTION;
     UPDATE accounts SET balance = balance + 10 WHERE id = 2;
     DO SLEEP(1);
     UPDATE accounts SET balance = balance + 10 WHERE id = 1;
     COMMIT;
     SELECT 'B 提交成功' AS result;" | sed 's/^/[B] /' ) &

wait
echo
echo "结束后余额（只会有一边 +10）："
Q "SELECT id, balance FROM accounts ORDER BY id;"
echo
echo "最近一次死锁："
Q "SHOW ENGINE INNODB STATUS\G" | sed -n '/LATEST DETECTED DEADLOCK/,/TRANSACTIONS/p' | head -40
