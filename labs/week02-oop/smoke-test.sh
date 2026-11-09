#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

source ../../scripts/java-env.sh > /dev/null 2>&1

mkdir -p out
javac -encoding UTF-8 -d out src/*.java

# 场景：发布 A、发布 B → 编辑 B（空正文保留原值）→ 搜索新标题 → 删除 A → 再发布 C。
# 关键断言：删除 id=1 后，B 仍然是 #2，新发布的 C 是 #3（ID 不回退、不串号）。
output=$(printf '1\n第一篇\n这是第一篇的正文。\n阿舟\n1\n第二篇\n这是第二篇的正文。\n阿舟\n2\n5\n2\n第二篇改\n\n3\n第二篇改\n4\n1\n1\n第三篇\n这是第三篇。\n\n2\n6\n' | java -cp out PageHubCli)

echo "$output" | grep -q "共 2 条笔记"
echo "$output" | grep -q "已更新 #2"
echo "$output" | grep -q "第二篇改"
echo "$output" | grep -q "共找到 1 条"
echo "$output" | grep -q "已删除 #1"
echo "$output" | grep -q "编号 #3"
echo "$output" | grep -q "#2  第二篇改"
echo "$output" | grep -q "#3  第三篇"

echo "✅ smoke test passed"
