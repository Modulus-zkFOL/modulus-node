#!/bin/bash
# Spend a version 2 predicate box on the Modulus testnet, proof and transaction
# travelling separately, and check the block that results actually carries it.
#
#   testnet/spend-v2.sh <spend-dir> [base-dir] [api]
#
# <spend-dir> holds three files as `Zkfol.Spend.hex/1` writes them:
#   commitment.hex   the 32 bytes the box is locked by
#   statement.hex    the canonical statement, context extension variable 0
#   proof.hex        the Zinc+ proof, raw
#
# The difference from spend.sh, which drives version 3, is the whole point of
# version 2: the input carries a 32 byte digest instead of the proof, the proof
# is submitted beside the transaction, and the block that mines it carries a
# proofs section its header commits to. Nothing is deflated, because nothing has
# to fit in the 65535 byte input field.
set -u
SCR="${1:?usage: testnet/spend-v2.sh <spend-dir> [base-dir] [api]}"
BASE="${2:-/home/user/testnet}"
API="${3:-http://127.0.0.1:9062}"
REPO="$(cd "$(dirname "$0")/.." && pwd)"
PREFIX=48
VERSION=2
KEY="${API_KEY:-hello}"
. "$REPO/testnet/fund.sh"
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}
export PATH="$JAVA_HOME/bin:$PATH"
export _JAVA_OPTIONS="-Dzkfol.library=${ZKFOL_LIBRARY:-$REPO/native/libzkfol_zinc_plus.so}"
cd "$REPO"
JAR=$(ls -t target/scala-2.12/modulus-node-*.jar | head -1)
M2=${SCALA_HOME_M2:-/root/.cache/coursier/v1/https/repo1.maven.org/maven2/org/scala-lang}
mkdir -p "$BASE/tool"
java -cp "$M2/scala-compiler/2.12.20/scala-compiler-2.12.20.jar:$M2/scala-library/2.12.20/scala-library-2.12.20.jar:$M2/scala-reflect/2.12.20/scala-reflect-2.12.20.jar" \
  scala.tools.nsc.Main -classpath "$JAR" -d "$BASE/tool" devnet/ModulusTx.scala 2>/dev/null || exit 1
T="$BASE/tool:$JAR"
tx() { java -cp "$T" ModulusTx "$@" | grep -v "Picked up"; }

COMMIT=$(cat "$SCR/commitment.hex"); PI=$(cat "$SCR/statement.hex")
# A raw proof is hundreds of kilobytes of hex, past the 128 KiB a single argv
# entry holds, so it reaches the tool by file. Version 3's script deflates first
# and squeaks under; version 2 does not compress at all and never could.
PROOFLEN=$(( $(wc -c < "$SCR/proof.hex") / 2 ))
# Tamper the last byte, so refusal one is the verifier's verdict on a well formed
# proof rather than a parse failure.
python3 - "$SCR/proof.hex" > "$BASE/proof-bad-v2.hex" <<'PY'
import sys
p = open(sys.argv[1]).read().strip()
sys.stdout.write(p[:-2] + "%02x" % (int(p[-2:], 16) ^ 0xff))
PY
ADDR=$(tx address "$COMMIT" $PREFIX $VERSION)
TREE=$(tx ergotree "$COMMIT" $VERSION)
echo "commitment : $COMMIT"
echo "address    : $ADDR   (network prefix $PREFIX, proposition version $VERSION)"
echo "proof      : $PROOFLEN bytes, carried beside the transaction, not in it"

BAL=$(curl -sS -m 10 $API/wallet/balances -H "api_key: $KEY" | python3 -c "
import sys,json
try: print(json.load(sys.stdin).get('balance') or 0)
except Exception: print(0)")
echo "spendable  : $BAL nanoErg"
[ "${BAL:-0}" -gt 10000000000 ] || {
  echo "FAIL: no matured miner reward. minerRewardDelay is 720 blocks; see docs/testnet-run.md section 8.2."
  exit 1
}

TXID=$(fund "$ADDR")
echo "funding tx : $TXID"
case "$TXID" in *error*|"") echo "FAIL: funding refused"; exit 1;; esac

BOXID=""
for _ in $(seq 1 60); do
  BOXID=$(curl -sS -m 10 "$API/transactions/unconfirmed/byTransactionId/$TXID" 2>/dev/null | python3 -c "
import sys,json
try:
  d=json.load(sys.stdin); print(next((o['boxId'] for o in d.get('outputs',[]) if o.get('ergoTree','')=='$TREE'),''))
except Exception: print('')")
  [ -n "$BOXID" ] && break
  sleep 3
done
[ -n "$BOXID" ] || { echo "FAIL: predicate output not found"; exit 1; }
echo "box        : $BOXID"

BOX=""
for _ in $(seq 1 240); do
  BOX=$(curl -sS -m 10 "$API/utxo/byId/$BOXID" 2>/dev/null)
  echo "$BOX" | grep -q '"boxId"' && break
  sleep 5
done
echo "$BOX" | grep -q '"boxId"' || { echo "FAIL: box never confirmed"; exit 1; }

OUT=$(curl -sS -m 10 $API/wallet/addresses -H "api_key: $KEY" | python3 -c "import sys,json;print(json.load(sys.stdin)[0])")
H=$(curl -sS -m 10 $API/info | python3 -c "import sys,json;print(json.load(sys.stdin)['fullHeight'])")

# $1 is a path to a proof's hex, or `-` for no proof at all.
post() {
  arg="-"; [ "$1" = "-" ] || arg="@$1"
  tx spend "$BOX" "$OUT" "$arg" "$PI" "$H" $PREFIX > "$BASE/tx-v2.json"
  [ -s "$BASE/tx-v2.json" ] || { echo "FAIL: the tool built no submission"; exit 1; }
  # the tool emits {transaction, proofs} for a version 2 box; refuse to post
  # anything else, since posting a bare transaction here would 400 for the wrong
  # reason and read like a verifier verdict
  python3 -c "
import json,sys
d=json.load(open('$BASE/tx-v2.json'))
sys.exit(0 if 'transaction' in d and 'proofs' in d else 1)" || {
    echo "FAIL: the tool did not build a withProofs body; is the box version 2?"; exit 1; }
  curl -sS -m 180 -o "$BASE/$2.out" -w "%{http_code}" -X POST $API/transactions/withProofs \
    -H "Content-Type: application/json" -H "api_key: $KEY" -d @"$BASE/tx-v2.json"
}

echo; echo "=== 1. tampered proof, box unspent ==="
BADCODE=$(post "$BASE/proof-bad-v2.hex" bad-v2); echo "HTTP $BADCODE"; cat "$BASE/bad-v2.out"; echo
echo -n "box still unspent: "; curl -sS -m 10 "$API/utxo/byId/$BOXID" | grep -c '"boxId"'

echo; echo "=== 2. no proof at all, same box ==="
NILCODE=$(post "-" nil-v2); echo "HTTP $NILCODE"; cat "$BASE/nil-v2.out"; echo

echo; echo "=== 3. the real proof, same box ==="
CODE=$(post "$SCR/proof.hex" good-v2); echo "HTTP $CODE"; cat "$BASE/good-v2.out"; echo
SPENDID=$(tr -d '"' < "$BASE/good-v2.out" | tr -d ' \n')

G=1
for _ in $(seq 1 240); do
  G=$(curl -sS -m 10 "$API/utxo/byId/$BOXID" | grep -c '"boxId"')
  [ "$G" = "0" ] && break
  sleep 5
done

echo; echo "=== the block that carried it ==="
BLOCKID=$(curl -sS -m 10 "$API/blockchain/transaction/byId/$SPENDID" 2>/dev/null | python3 -c "
import sys,json
try: print(json.load(sys.stdin).get('blockId',''))
except Exception: print('')")
if [ -z "$BLOCKID" ]; then
  # No indexer: walk back a few heights for the transaction. The walk starts above
  # the height /info gives. Started at that height it missed the block once, on a
  # chain with three miners (docs/testnet-run.md 9.9): the block was one above, as
  # it would be if /info trailed the UTXO set the box had just left. Every block
  # at a height is looked at, the best chain's first, since miners can make more
  # than one.
  TOP=$(curl -sS -m 10 $API/info | python3 -c "import sys,json;print(json.load(sys.stdin)['fullHeight'])")
  for h in $(seq $((TOP + 2)) -1 $((TOP - 10))); do
    for ID in $(curl -sS -m 10 "$API/blocks/at/$h" 2>/dev/null | python3 -c "
import sys,json
try:
  ids = json.load(sys.stdin)
  print(' '.join(ids) if isinstance(ids, list) else '')
except Exception: print('')"); do
      if curl -sS -m 20 "$API/blocks/$ID" 2>/dev/null | grep -q "$SPENDID"; then BLOCKID=$ID; break 2; fi
    done
  done
fi
echo "block      : ${BLOCKID:-not found}"
[ -n "$BLOCKID" ] && curl -sS -m 30 "$API/blocks/$BLOCKID" | python3 -c "
import sys,json
b=json.load(sys.stdin)
h=b['header']; p=b.get('blockProofs')
print('header unparsedBytes :', h.get('unparsedBytes'))
print('proofs section       :', 'absent' if not p else str(len(p['proofs'])) + ' proof(s), ' + str(sum(len(x)//2 for x in p['proofs'])) + ' bytes')
print('section digest       :', (p or {}).get('digest'))
print('transactions         :', len(b['blockTransactions']['transactions']))
"

echo; echo "=== every node's view ==="
for N in 1 2 3; do
  P=$((9061 + N))
  echo -n "node$N: "
  curl -sS -m 8 "http://127.0.0.1:$P/info" 2>/dev/null | python3 -c "
import sys,json
d=json.load(sys.stdin); print('height', d.get('fullHeight'), 'peers', d.get('peersCount'))" 2>/dev/null || echo "not running"
done

echo; echo "=== SUMMARY ==="
echo "tampered proof : HTTP $BADCODE (expect 400)"
echo "no proof       : HTTP $NILCODE (expect 400)"
echo "real proof     : HTTP $CODE (expect 200)"
echo "box spent      : $([ "$G" = "0" ] && echo yes || echo no)"
echo "spend tx       : $SPENDID"
echo "in block       : ${BLOCKID:-not found}"
