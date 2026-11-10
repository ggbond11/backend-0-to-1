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

# 菜单 7：批量导入（并行解析 + 一次写盘），重启后仍在
IMPORT_DATA="$DATA_DIR/import/posts.db"
out5=$(printf '7\nsamples/import-sample.tsv\n4\n6\n' | java -Dpagehub.data="$IMPORT_DATA" -cp out PageHubCli)
echo "$out5" | grep -q "成功 8 条"
echo "$out5" | grep -q "失败 0 条"

out6=$(printf '2\n6\n' | java -Dpagehub.data="$IMPORT_DATA" -cp out PageHubCli)
echo "$out6" | grep -q "共 8 条笔记"
echo "$out6" | grep -q "#1  Redis 缓存入门"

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

# 默认导入文件不能只靠当前工作目录：从 pagehub 根目录启动也要能找到 samples/
LAB_DIR="$PWD"
out7=$(cd ../.. && printf '7\n\n\n6\n' \
  | java -Dpagehub.data="$LAB_DIR/$DATA_DIR/other-cwd/posts.db" -cp labs/week04-concurrency/out PageHubCli)
echo "$out7" | grep -q "成功 8 条"

# 管道输入提前结束：应该干净退出，而不是抛 NoSuchElementException
eofout=$(printf '7\n' | java -Dpagehub.data="$DATA_DIR/eof/posts.db" -cp out PageHubCli 2>&1)
echo "$eofout" | grep -q "输入已结束"
if echo "$eofout" | grep -q "Exception"; then
  echo "❌ 输入结束不应该抛异常"
  exit 1
fi

# 打 jar：只装生产类，不能混进 out/ 里的测试数据和测试类
./build.sh > /dev/null

if jar tf pagehub-cli.jar | grep -qE '\.(db|tsv)$'; then
  echo "❌ jar 里混进了测试数据"
  exit 1
fi
if jar tf pagehub-cli.jar | grep -qE 'ConcurrencyTest|CreateAllAtomicTest|ImportBenchmark'; then
  echo "❌ jar 里混进了测试类"
  exit 1
fi

jarout=$(printf '6\n' | java -Dpagehub.data="$DATA_DIR/jar/posts.db" -jar pagehub-cli.jar)
echo "$jarout" | grep -q "PageHub CLI v1.0"

echo "✅ smoke test passed"
