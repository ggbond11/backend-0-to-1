#!/usr/bin/env bash
# 当前机器用 Homebrew 安装了 JDK 21，但没有链接到系统 PATH。
# 如果你的 JDK 路径不同，改这一行即可。
export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"

echo "JAVA_HOME=$JAVA_HOME"
java -version
