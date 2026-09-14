#!/bin/bash
# usage: start-node.sh <n> [base-dir] [jar]
set -e
N="$1"; BASE="${2:-/home/user/devnet}"
JAR="${3:-$( ls -t /home/user/modulus-node/target/scala-2.12/modulus-node-*.jar | head -1)}"
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p "$BASE/node$N/.ergo" "$BASE/node$N/scorex/log"
java -Xmx2G -jar "$JAR" --config "$BASE/node$N.conf" > "$BASE/node$N.log" 2>&1 &
echo $! > "$BASE/node$N.pid"
echo "node$N started, pid $(cat "$BASE/node$N.pid")"
