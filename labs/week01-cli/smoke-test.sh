#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

source ../../scripts/java-env.sh > /dev/null 2>&1

mkdir -p out
javac -encoding UTF-8 -d out src/PageHubCli.java

output=$(printf '1\n我的第一篇笔记\n今天开始学后端，先写一个能跑的小工具。\n阿舟\n1\nRedis 缓存入门\n缓存穿透、击穿、雪崩，先搞清楚区别。\n阿舟\n2\n5\n2\nRedis 缓存实战\n\n3\n缓存实战\n4\n1\n2\n6\n' | java -cp out PageHubCli)

echo "$output" | grep -q "共 2 条笔记"
echo "$output" | grep -q "Redis 缓存入门"
echo "$output" | grep -q "已更新 #2"
echo "$output" | grep -q "Redis 缓存实战"
echo "$output" | grep -q "共找到 1 条"
echo "$output" | grep -q "共 1 条笔记"
echo "$output" | grep -q "已删除 #1"

echo "✅ smoke test passed"
