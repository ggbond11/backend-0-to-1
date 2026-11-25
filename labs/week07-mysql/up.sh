#!/usr/bin/env bash
# 启动 MySQL 并等待 init 脚本跑完。
# 第一次启动要建 100 万行数据，通常 30 秒~3 分钟；后续启动是秒级。
set -euo pipefail
cd "$(dirname "$0")"

docker compose up -d

echo "等待 MySQL healthy（首次初始化会久一点）..."
for i in $(seq 1 180); do
  status=$(docker inspect -f '{{.State.Health.Status}}' pagehub-mysql-w7 2>/dev/null || echo starting)
  if [ "$status" = "healthy" ]; then
    echo "MySQL 已就绪：127.0.0.1:3307  user=root  password=pagehub  db=pagehub"
    exit 0
  fi
  if [ "$status" = "unhealthy" ]; then
    echo "容器 unhealthy，看日志：docker logs pagehub-mysql-w7"
    exit 1
  fi
  sleep 2
done

echo "等了 6 分钟还没 healthy，看日志：docker logs pagehub-mysql-w7"
exit 1
