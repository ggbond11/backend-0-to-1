#!/usr/bin/env bash
# 停止容器，保留数据。
set -euo pipefail
cd "$(dirname "$0")"
docker compose down
