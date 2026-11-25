#!/usr/bin/env bash
# 停止容器并删除数据卷，下次 up.sh 会重新建表 + 灌 100 万行。
set -euo pipefail
cd "$(dirname "$0")"
docker compose down -v
