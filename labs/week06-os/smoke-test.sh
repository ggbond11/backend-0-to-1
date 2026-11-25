#!/usr/bin/env bash
# W6 冒烟测试：NioEchoServer 的回显正确性 + 线程数不随连接增长 + fd 回收。
# 需要 java / jcmd / lsof；100 并发和边界场景用 python3（没有就跳过 100 并发那一段）。
set -euo pipefail
cd "$(dirname "$0")"

source ../../scripts/java-env.sh > /dev/null 2>&1

mkdir -p out
rm -f out/client-*.txt
javac -encoding UTF-8 -d out src/*.java

# 用 19011 而不是 9000：避免和手动的实验服务端抢端口
PORT="${PORT:-19011}"
LOG=$(mktemp -t nio-echo-XXXXXX)
SERVER_PID=""

cleanup() {
  if [ -n "$SERVER_PID" ]; then
    kill "$SERVER_PID" 2>/dev/null || true
    wait "$SERVER_PID" 2>/dev/null || true
  fi
  rm -f "$LOG" out/client-*.txt
}
trap cleanup EXIT

java -cp out NioEchoServer "$PORT" > "$LOG" 2>&1 &
SERVER_PID=$!

for _ in $(seq 1 50); do
  grep -q "listening on" "$LOG" && break
  sleep 0.1
done
if ! grep -q "listening on 127.0.0.1:${PORT}" "$LOG"; then
  echo "❌ 服务端没有启动"
  cat "$LOG"
  exit 1
fi

threads() { jcmd "$SERVER_PID" Thread.print 2>/dev/null | grep -c '^"' || true; }
workers() { jcmd "$SERVER_PID" Thread.print 2>/dev/null | grep -c 'echo-worker-' || true; }
fds() { lsof -p "$SERVER_PID" 2>/dev/null | wc -l | tr -d ' '; }

BASE_THREADS=$(threads)
BASE_FDS=$(fds)
echo "基线：Java 线程 ${BASE_THREADS} 个，fd ${BASE_FDS} 个"

# 1. 单客户端
got=$(printf 'ping\n' | java -cp out EchoClient 127.0.0.1 "$PORT")
if [ "$got" != "ping" ]; then
  echo "❌ 单客户端回显不一致：期望 [ping]，实际 [$got]"
  exit 1
fi

# 2. 10 个并发客户端：各收各的回显，不串包
PIDS=()
for i in $(seq 1 10); do
  printf 'nio-%s\n' "$i" | java -cp out EchoClient 127.0.0.1 "$PORT" > "out/client-$i.txt" &
  PIDS+=($!)
done
for p in "${PIDS[@]}"; do
  wait "$p"
done
for i in $(seq 1 10); do
  if [ "$(cat "out/client-$i.txt")" != "nio-$i" ]; then
    echo "❌ 客户端 $i 回显串了：$(cat "out/client-$i.txt")"
    exit 1
  fi
done
echo "✅ 10 并发回显 10/10，不串包"

# 3. 保持 10 条连接打开，量线程数和 fd
if command -v python3 > /dev/null 2>&1; then
  python3 - "$PORT" <<'PY' &
import socket, sys, time
port = int(sys.argv[1])
socks = []
for i in range(1, 11):
    s = socket.create_connection(('127.0.0.1', port))
    s.sendall(('hold-%d\n' % i).encode())
    socks.append(s)
ok = 0
for i, s in enumerate(socks, 1):
    d = b''
    while not d.endswith(b'\n'):
        d += s.recv(1024)
    ok += d == ('hold-%d\n' % i).encode()
print('hold10 correct=%d/10' % ok, flush=True)
time.sleep(8)
for s in socks:
    s.close()
PY
  HOLD_PID=$!
  sleep 3
  T10=$(threads)
  W10=$(workers)
  F10=$(fds)
  echo "10 连接：Java 线程 ${T10} 个，echo-worker ${W10} 个，fd ${F10} 个"
  wait "$HOLD_PID"
  sleep 0.5
  F_AFTER=$(fds)
  echo "全部关闭后：fd ${F_AFTER} 个"

  if [ "$W10" != "0" ]; then
    echo "❌ 不该有 echo-worker-* 线程，实际 ${W10} 个"
    exit 1
  fi
  if [ "$T10" != "$BASE_THREADS" ]; then
    echo "❌ 线程数随连接增长了：基线 ${BASE_THREADS}，10 连接 ${T10}"
    exit 1
  fi
  if [ "$F10" -ne $((BASE_FDS + 10)) ]; then
    echo "❌ 10 连接时 fd 应为 $((BASE_FDS + 10))，实际 ${F10}"
    exit 1
  fi
  if [ "$F_AFTER" -ne "$BASE_FDS" ]; then
    echo "❌ 连接关闭后 fd 没回落：基线 ${BASE_FDS}，现在 ${F_AFTER}"
    lsof -p "$SERVER_PID" | grep TCP || true
    exit 1
  fi

  # 4. 100 并发：线程数必须还是基线，回显 100/100
  python3 - "$PORT" > out/client-100.txt <<'PY' &
import socket, sys, threading, time
port = int(sys.argv[1])
N = 100
results = [None] * N

def worker(i):
    payload = ('load-%d-' % i).encode() + b'x' * 40 + b'\n'
    try:
        s = socket.create_connection(('127.0.0.1', port), timeout=15)
        s.sendall(payload)
        buf = b''
        while len(buf) < len(payload):
            chunk = s.recv(65536)
            if not chunk:
                break
            buf += chunk
        results[i] = buf == payload
        time.sleep(12)
        s.close()
    except Exception as e:
        results[i] = repr(e)

ts = [threading.Thread(target=worker, args=(i,)) for i in range(N)]
for t in ts: t.start()
for t in ts: t.join()
print('load100 correct=%d/%d' % (sum(1 for r in results if r is True), N), flush=True)
PY
  LOAD_PID=$!
  sleep 5
  T100=$(threads)
  W100=$(workers)
  F100=$(fds)
  echo "100 连接：Java 线程 ${T100} 个，echo-worker ${W100} 个，fd ${F100} 个"
  wait "$LOAD_PID"
  cat out/client-100.txt
  if ! grep -q "load100 correct=100/100" out/client-100.txt; then
    echo "❌ 100 并发没有全部回显正确"
    exit 1
  fi
  if [ "$T100" != "$BASE_THREADS" ]; then
    echo "❌ 100 连接时线程数变了：基线 ${BASE_THREADS}，现在 ${T100}"
    exit 1
  fi
  sleep 0.5
  F_END=$(fds)
  if [ "$F_END" -ne "$BASE_FDS" ]; then
    echo "❌ 100 连接关闭后 fd 没回落：基线 ${BASE_FDS}，现在 ${F_END}"
    exit 1
  fi
  echo "✅ 100 并发线程数仍为 ${BASE_THREADS}，关闭后 fd 回落到 ${F_END}"

  # 5. 边界场景：4MB 先写后读（半写）、半关闭、逐字节发（半包）、RST 强关
  python3 - "$PORT" <<'PY'
import socket, struct, sys, time
port = int(sys.argv[1])

# 半写：客户端一次写 4MiB 再开始读，服务端必然出现 write() 只写出去一部分
payload = b'0123456789abcdef' * 262144
s = socket.create_connection(('127.0.0.1', port), timeout=30)
s.sendall(payload)
got = bytearray()
while len(got) < len(payload):
    chunk = s.recv(65536)
    if not chunk:
        break
    got += chunk
s.close()
print('half-write 4MiB: %s (sent=%d, got=%d)'
      % ('OK' if bytes(got) == payload else 'FAIL', len(payload), len(got)))

# 半包：一行拆成逐字节发，中间带间隔
s = socket.create_connection(('127.0.0.1', port), timeout=5)
for ch in b'byte-by-byte\n':
    s.sendall(bytes([ch]))
    time.sleep(0.02)
buf = b''
while not buf.endswith(b'\n'):
    buf += s.recv(1024)
s.close()
print('half-packet byte-by-byte: %s (%r)' % ('OK' if buf == b'byte-by-byte\n' else 'FAIL', buf))

# 半关闭：发完就 shutdown(SHUT_WR)，服务端要先写完回显再关
s = socket.create_connection(('127.0.0.1', port), timeout=5)
s.sendall(b'last-line\n')
s.shutdown(socket.SHUT_WR)
buf = b''
while True:
    chunk = s.recv(1024)
    if not chunk:
        break
    buf += chunk
s.close()
print('half-close: %s (%r)' % ('OK' if buf == b'last-line\n' else 'FAIL', buf))

# RST 强关：发半行就重置连接，服务端应清理并继续服务
s = socket.create_connection(('127.0.0.1', port), timeout=5)
s.sendall(b'boom')
s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack('ii', 1, 0))
s.close()
time.sleep(0.5)
s = socket.create_connection(('127.0.0.1', port), timeout=5)
s.sendall(b'alive\n')
alive = s.recv(1024)
s.close()
print('after RST still alive: %s (%r)' % ('OK' if alive == b'alive\n' else 'FAIL', alive))
PY
else
  echo "（没有 python3，跳过 100 并发和边界场景）"
fi

if grep -q "Exception" "$LOG"; then
  echo "❌ 服务端日志里有异常"
  cat "$LOG"
  exit 1
fi

echo "✅ smoke test passed（10 并发不串包，100 并发 ${BASE_THREADS} 线程，fd 回落 ${BASE_FDS}）"
