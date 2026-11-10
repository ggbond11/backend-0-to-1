#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"

# 加载 JDK 21
source ../../scripts/java-env.sh > /dev/null 2>&1

# 编译到独立的构建目录，不要用 out/：
# out/ 里混着测试和基准生成的 .db、.tsv，直接 jar -C out . 会把它们一起打进 jar。
BUILD_DIR=build/classes
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR"

# 只编译生产类：ConcurrencyTest / CreateAllAtomicTest / ImportBenchmark 留在外面。
# 用「排除规则」而不是手写类名清单，加了新的嵌套 record 也不会漏（踩过一次）。
PROD_SOURCES=()
for file in src/*.java; do
  case "$file" in
    *Test.java | *Benchmark.java) continue ;;
  esac
  PROD_SOURCES+=("$file")
done

javac -encoding UTF-8 -d "$BUILD_DIR" "${PROD_SOURCES[@]}"

# 整个目录打进去，嵌套类（如 BatchImporter$ImportResult）自动包含。
OUT_JAR="$PWD/pagehub-cli.jar"
(
  cd "$BUILD_DIR"
  jar --create --file "$OUT_JAR" --main-class PageHubCli .
)

echo "built pagehub-cli.jar"
