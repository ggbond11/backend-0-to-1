#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

source ../../scripts/java-env.sh > /dev/null 2>&1

mkdir -p out
rm -f out/client-*.txt
javac -encoding UTF-8 -d out src/*.java

# 用 19000 而不是 9000：避免和手动的实验服务端抢端口
PORT="${PORT:-19000}"
LOG=$(mktemp -t echo-server-XXXXXX)
SERVER_PID=""

cleanup() {
  if [ -n "$SERVER_PID" ]; then
    kill "$SERVER_PID" 2>/dev/null || true
    wait "$SERVER_PID" 2>/dev/null || true
  fi
  rm -f "$LOG" out/client-*.txt
}
trap cleanup EXIT

# 服务端前台启动会一直跑，所以放后台，日志落到临时文件
java -cp out TcpEchoServer "$PORT" 4 > "$LOG" 2>&1 &
SERVER_PID=$!

for _ in $(seq 1 50); do
  grep -q "listening on" "$LOG" && break
  sleep 0.1
done
if ! grep -q "listening on 127.0.0.1:$PORT" "$LOG"; then
  echo "❌ 服务端没有启动"
  cat "$LOG"
  exit 1
fi

# 1. 单客户端：发一行，原样收回一行
got=$(printf 'ping\n' | java -cp out TcpEchoClient 127.0.0.1 "$PORT")
if [ "$got" != "ping" ]; then
  echo "❌ 回显不一致：期望 [ping]，实际 [$got]"
  exit 1
fi

# 2. 多客户端并发：三个客户端同时连，各自收到自己的回显，不串行
PIDS=()
for i in 1 2 3; do
  printf 'ping-%s\n第二行-%s\n' "$i" "$i" \
    | java -cp out TcpEchoClient 127.0.0.1 "$PORT" > "out/client-$i.txt" &
  PIDS+=($!)
done
for pid in "${PIDS[@]}"; do
  wait "$pid"
done

for i in 1 2 3; do
  expected=$(printf 'ping-%s\n第二行-%s' "$i" "$i")
  actual=$(cat "out/client-$i.txt")
  if [ "$actual" != "$expected" ]; then
    echo "❌ 客户端 $i 回显串了：期望 [$expected]，实际 [$actual]"
    exit 1
  fi
done

# 3. 服务端视角：连接数上去又回落，没有 client error
sleep 0.3
if grep -q "client error" "$LOG"; then
  echo "❌ 服务端记录了客户端异常"
  cat "$LOG"
  exit 1
fi

connects=$(grep -c "client connected" "$LOG")
if [ "$connects" -lt 4 ]; then
  echo "❌ 期望至少 4 次连接，实际 $connects 次"
  cat "$LOG"
  exit 1
fi
# 所有客户端都关闭后 active 回到 0，说明工作线程没残留。
# 不能只 grep 任意 active=0：单发客户端结束时也会打一条，
# 并发阶段即使有 worker 泄漏，旧日志也会让断言误通过。
closes=$(grep -c "client closed" "$LOG")
if [ "$closes" -lt 4 ]; then
  echo "❌ 期望至少 4 次 client closed，实际 $closes 次"
  cat "$LOG"
  exit 1
fi
last_active=$(grep -o 'active=[0-9]*' "$LOG" | tail -n 1 | cut -d= -f2)
if [ "$last_active" != "0" ]; then
  echo "❌ 最后一条 active 应为 0，实际 [$last_active]"
  cat "$LOG"
  exit 1
fi

# 变量后面紧跟中文标点时必须用 ${}：全角逗号会被 shell 当成变量名的一部分（踩过一次）
echo "✅ smoke test passed（1 个单发 + 3 个并发，连接数 ${connects}，全部回显正确）"
