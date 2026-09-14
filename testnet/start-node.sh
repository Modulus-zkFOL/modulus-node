#!/bin/bash
# Start one Modulus testnet node.
# usage: start-node.sh <n> [base-dir] [jar]
#
# --testnet is what selects src/main/resources/testnet.conf. `networkType` in the
# node's own file does not: it names the network for the node's own bookkeeping
# and leaves the chain settings at mainnet, which is a different genesis.
set -e
N="$1"; BASE="${2:-/home/user/testnet}"
JAR="${3:-$( ls -t "$(cd "$(dirname "$0")/.." && pwd)"/target/scala-2.12/modulus-node-*.jar | head -1)}"
LIB="${ZKFOL_LIBRARY:-$(cd "$(dirname "$0")/.." && pwd)/native/libzkfol_zinc_plus.so}"
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p "$BASE/node$N/.ergo" "$BASE/node$N/scorex/log"
java -Xmx2G -Dzkfol.library="$LIB" -jar "$JAR" --testnet --config "$BASE/node$N.conf" \
  > "$BASE/node$N.log" 2>&1 &
echo $! > "$BASE/node$N.pid"
echo "node$N started, pid $(cat "$BASE/node$N.pid")"
