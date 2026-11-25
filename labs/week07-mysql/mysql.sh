#!/usr/bin/env bash
# 用法：
#   ./mysql.sh                         进入交互式 shell
#   ./mysql.sh -e "SELECT 1"           执行一条 SQL
#   ./mysql.sh < queries/01.sql         执行 SQL 文件
set -euo pipefail
cd "$(dirname "$0")"
exec docker compose exec -T -e MYSQL_PWD=pagehub mysql \
  mysql -uroot --raw --default-character-set=utf8mb4 pagehub "$@"
