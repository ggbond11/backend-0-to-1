#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

source ../../scripts/java-env.sh > /dev/null 2>&1

mkdir -p out
javac -encoding UTF-8 -d out src/*.java

# 每次运行都用新的临时目录，重复运行互不干扰；
# 而且 posts.db 的父目录一开始并不存在，顺带验证「第一次保存自动建目录」。
DATA_DIR=$(mktemp -d out/test-data-XXXXXX)
DATA="$DATA_DIR/nested/posts.db"
BROKEN="$DATA_DIR/broken.db"
trap 'rm -rf "$DATA_DIR"' EXIT

# 每次调用都是一次独立的 java 进程，相当于一次「重启」。
run() {
  java -Dpagehub.data="$DATA" -cp out PageHubCli
}

# 第 1 次启动：发布 A、B
out1=$(printf '1\n第一篇\n这是第一篇的正文。\n阿舟\n1\n第二篇\n这是第二篇的正文。\n阿舟\n6\n' | run)
echo "$out1" | grep -q "编号 #1"
echo "$out1" | grep -q "编号 #2"

# 第 2 次启动：数据应该还在
out2=$(printf '2\n6\n' | run)
echo "$out2" | grep -q "共 2 条笔记"
echo "$out2" | grep -q "#1  第一篇"
echo "$out2" | grep -q "#2  第二篇"

# 第 3 次启动：编辑 B（空正文保留原值）→ 删除 A → 再发布 C
out3=$(printf '5\n2\n第二篇改\n\n4\n1\n1\n第三篇\n这是第三篇。\n\n6\n' | run)
echo "$out3" | grep -q "已更新 #2"
echo "$out3" | grep -q "已删除 #1"
echo "$out3" | grep -q "编号 #3"

# 第 4 次启动：只剩 B(#2) 和 C(#3)，ID 不回退、不串号
out4=$(printf '2\n6\n' | run)
echo "$out4" | grep -q "共 2 条笔记"
echo "$out4" | grep -q "#2  第二篇改"
echo "$out4" | grep -q "#3  第三篇"
if echo "$out4" | grep -q "#1  "; then
  echo "❌ id=1 还活着，删除没有落盘"
  exit 1
fi

# 文件本身：版本头 + 每行 4 个字段 + 没有残留的 .tmp
head -n 1 "$DATA" | grep -qx "# PageHub v1"
awk -F'\t' 'NR > 1 && NF != 4 { exit 1 }' "$DATA"
if [ -e "$DATA.tmp" ]; then
  echo "❌ 留下了 .tmp 临时文件"
  exit 1
fi

# 损坏文件：启动应提示行号，而不是甩一堆堆栈
printf '# PageHub v1\n1\tonly-two-fields\n' > "$BROKEN"
if err=$(printf '6\n' | java -Dpagehub.data="$BROKEN" -cp out PageHubCli 2>&1 >/dev/null); then
  echo "❌ 损坏文件应该启动失败"
  exit 1
fi
echo "$err" | grep -q "启动失败"
echo "$err" | grep -q "第 2 行格式错误"
if echo "$err" | grep -q "Exception"; then
  echo "❌ 不应该把原始堆栈打给用户"
  exit 1
fi

echo "✅ smoke test passed"
