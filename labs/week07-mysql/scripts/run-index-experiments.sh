#!/usr/bin/env bash
# 索引 / 执行计划实验：按顺序跑，输出直接可贴进笔记。
# 用法：./scripts/run-index-experiments.sh | tee notes/index-experiments-raw.txt
set -euo pipefail
cd "$(dirname "$0")/.."

MYSQL=./mysql.sh
section() { printf '\n\n===== %s =====\n' "$1"; }

section "0. 删除二级索引，回到只有主键的基线"
$MYSQL < queries/00-drop-indexes.sql

section "1a. 无索引：WHERE author_id = 12345"
$MYSQL < queries/01-full-scan.sql

section "1b. 建回 (author_id, created_at) 等索引"
$MYSQL < queries/02-add-index.sql

section "1c. 有索引：同一个查询"
$MYSQL < queries/03-index-scan.sql

section "2. 覆盖索引 vs 回表"
$MYSQL < queries/04-covering-index.sql

section "3. 联合索引最左前缀"
$MYSQL < queries/05-leftmost-prefix.sql

section "4. LIKE 与索引"
$MYSQL < queries/06-like.sql

section "5. 深分页 vs keyset"
$MYSQL < queries/07-deep-pagination.sql

section "6. JOIN / GROUP BY / 关注流"
$MYSQL < queries/08-join-groupby.sql

section "7. 窗口函数：每个作者最新 3 篇"
$MYSQL < queries/09-window.sql

section "8. 慢查询日志"
$MYSQL < queries/10-slow-log.sql

section "9. 索引统计"
$MYSQL < queries/11-index-stats.sql

section "10. skip scan 与前导列基数"
$MYSQL < queries/12-skip-scan.sql

section "11. 恢复全部生产索引"
$MYSQL < queries/13-restore-indexes.sql
