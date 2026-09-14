#!/bin/bash
# End to end Modulus devnet flow.
#
#   1. pay to an address locked by a predicate commitment
#   2. try to spend it with an INVALID proof   -> refused at mempool admission
#   3. spend it with a VALID proof             -> confirmed in a block
#   4. node3, which has no verifier vectors, must refuse that block
#
# usage: e2e.sh [base-dir]
set -u
BASE="${1:-/home/user/devnet}"
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR="$( ls -t /home/user/modulus-node/target/scala-2.12/modulus-node-*.jar | head -1)"
TOOL="$BASE/tool"
KEY="api_key: hello"
N1=http://127.0.0.1:9052; N2=http://127.0.0.1:9053; N3=http://127.0.0.1:9054

# The box is locked to the whole statement, not just to a predicate: ModulusInterpreter
# refuses a spend whose public inputs do not hash to the commitment, ahead of any
# verifier. So the commitment is derived from the statement rather than made up.
PI="01020304"
COMMIT=$(python3 -c "
import hashlib
print(hashlib.sha256(bytes.fromhex('$PI')).hexdigest())")
PROOF=$(python3 -c "print(''.join('%02x'%((i*3)%256) for i in range(64)))")
BADPROOF=$(python3 -c "p=''.join('%02x'%((i*3)%256) for i in range(64)); print('ff'+p[2:])")

say() { echo; echo "=== $* ==="; }
jq_py() { python3 -c "import sys,json;d=json.load(sys.stdin);$1"; }

say "0. predicate address"
ADDR=$(java -cp "$TOOL:$JAR" ModulusTx address "$COMMIT" 2>/dev/null | grep -v "Picked up")
echo "commitment : $COMMIT"
echo "ergoTree   : $(java -cp "$TOOL:$JAR" ModulusTx ergotree "$COMMIT" 2>/dev/null | grep -v 'Picked up')"
echo "address    : $ADDR"

say "1. pay 10 Erg to the predicate address"
SEND=$(curl -sS -m 30 -X POST "$N1/wallet/payment/send" -H "Content-Type: application/json" -H "$KEY" \
  -d "[{\"address\":\"$ADDR\",\"value\":10000000000}]")
echo "$SEND"
TXID=$(echo "$SEND" | tr -d '"' | tr -d ' \n')
[ -n "$TXID" ] || { echo "FAIL: no txid"; exit 1; }

say "2. find the predicate box in that transaction"
BOXID=""
for i in $(seq 1 60); do
  UNCONF=$(curl -sS -m 10 "$N1/transactions/unconfirmed/byTransactionId/$TXID" 2>/dev/null)
  BOXID=$(echo "$UNCONF" | jq_py "print(next((o['boxId'] for o in d.get('outputs',[]) if o.get('ergoTree','').startswith('0822bc01')),''))" 2>/dev/null)
  [ -n "$BOXID" ] && break
  sleep 2
done
echo "predicate box: $BOXID"
[ -n "$BOXID" ] || { echo "FAIL: predicate output not found"; exit 1; }

say "3. wait for the funding transaction to confirm"
for i in $(seq 1 90); do
  BOX=$(curl -sS -m 10 "$N1/utxo/byId/$BOXID" 2>/dev/null)
  echo "$BOX" | grep -q '"boxId"' && break
  sleep 2
done
echo "$BOX" | head -c 400; echo
echo "$BOX" | grep -q '"boxId"' || { echo "FAIL: box never appeared in the UTXO set"; exit 1; }

# /wallet/addresses, not /wallet/status. The two disagree about the network: on a
# devnet at prefix 32 the wallet's own addresses come back at 32 and its
# changeAddress comes back at 16, and the node's own address validator refuses the
# latter. Any address the wallet owns will do here, so take one that parses.
OUTADDR=$(curl -sS -m 10 "$N1/wallet/addresses" -H "$KEY" | jq_py "print(d[0])")
HEIGHT=$(curl -sS -m 10 "$N1/info" | jq_py "print(d['fullHeight'])")
echo "paying back to : $OUTADDR"
echo "creationHeight : $HEIGHT"

say "4. INVALID proof, submitted to the mempool"
BADTX=$(java -cp "$TOOL:$JAR" ModulusTx spend "$BOX" "$OUTADDR" "$BADPROOF" "$PI" "$HEIGHT" 2>/dev/null | grep -v "Picked up")
BADCODE=$(curl -sS -m 30 -o /tmp/bad.out -w "%{http_code}" -X POST "$N1/transactions" \
  -H "Content-Type: application/json" -H "$KEY" -d "$BADTX")
echo "HTTP $BADCODE"
head -c 400 /tmp/bad.out; echo

say "5. VALID proof, submitted to the mempool"
GOODTX=$(java -cp "$TOOL:$JAR" ModulusTx spend "$BOX" "$OUTADDR" "$PROOF" "$PI" "$HEIGHT" 2>/dev/null | grep -v "Picked up")
GOODCODE=$(curl -sS -m 30 -o /tmp/good.out -w "%{http_code}" -X POST "$N1/transactions" \
  -H "Content-Type: application/json" -H "$KEY" -d "$GOODTX")
echo "HTTP $GOODCODE"
SPENDTX=$(cat /tmp/good.out | tr -d '"' | tr -d ' \n')
echo "spend txid: $SPENDTX"

say "6. wait for the spend to confirm (box leaves the UTXO set)"
for i in $(seq 1 90); do
  GONE=$(curl -sS -m 10 -o /dev/null -w "%{http_code}" "$N1/utxo/byId/$BOXID")
  [ "$GONE" != "200" ] && break
  sleep 2
done
echo "utxo/byId after spend: HTTP $GONE  (404 means spent)"

say "7. node heights: node3 has no vectors and must stall on the block"
sleep 12
for N in 1 2 3; do P=$((9051+N)); echo -n "node$N: "; curl -sS -m 8 "http://127.0.0.1:$P/info" \
  | jq_py "print('height',d.get('fullHeight'),'best',str(d.get('bestFullHeaderId'))[:16])"; done

say "SUMMARY"
echo "invalid proof at mempool : HTTP $BADCODE (expect 400)"
echo "valid proof at mempool   : HTTP $GOODCODE (expect 200)"
echo "predicate box after spend: HTTP $GONE (expect 404)"
