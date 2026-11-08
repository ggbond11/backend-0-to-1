#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"

# 加载 JDK 21
source ../../scripts/java-env.sh > /dev/null 2>&1

mkdir -p out
javac -encoding UTF-8 -d out src/PageHubCli.java
java -cp out PageHubCli
