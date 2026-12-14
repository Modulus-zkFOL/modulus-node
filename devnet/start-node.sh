#!/bin/bash
# usage: start-node.sh <n> [base-dir] [jar]
#
# ZKFOL_LIBRARY, if set, is the zkFOL verifier library this node loads
# (-Dzkfol.library): the node then answers predicate spends with the real verifier
# and ignores any stub vectors file. Unset, it looks on the usual library path and
# falls back to the stub, as ErgoApp.installPredicateVerifier says.
set -e
N="$1"; BASE="${2:-/home/user/devnet}"
JAR="${3:-$( ls -t /home/user/modulus-node/target/scala-2.12/modulus-node-*.jar | head -1)}"
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p "$BASE/node$N/.ergo" "$BASE/node$N/scorex/log"
java -Xmx2G ${ZKFOL_LIBRARY:+-Dzkfol.library="$ZKFOL_LIBRARY"} -jar "$JAR" --config "$BASE/node$N.conf" \
  > "$BASE/node$N.log" 2>&1 &
echo $! > "$BASE/node$N.pid"
echo "node$N started, pid $(cat "$BASE/node$N.pid")"
