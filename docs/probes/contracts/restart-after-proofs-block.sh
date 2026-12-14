#!/bin/bash
# A devnet that stopped after a block with a proofs section (DIVERGENCE row 70),
# restarted on a jar that has row 71's fix.
#
#   1  node 1 on the fixed jar builds the block the chain stopped before, and
#      node 2, still on the unfixed jar, refuses it
#   2  node 2, emptied and restarted on the fixed jar, syncs from nothing through
#      the proofs block and past it
#   3  a second block with a proofs section, and the chain after that one
#   4  both proofs headers as a script context holds them, on each jar
#   5  an ordinary payment from the wallet
#
# usage: restart-after-proofs-block.sh <base-dir> <fixed jar> <unfixed jar>
#
# <base-dir> is one devnet/vesting-e2e.sh ran in to its end, with its nodes stopped
# since. Needs what that script needs, ZKFOL_LIBRARY as start-node.sh takes it, and
# PROBE, a directory holding HeaderId compiled (see this directory's README).
#
# Every line that starts "CHECK" is an expectation and what was seen. The exit code
# is the number of those that did not match.
set -u
BASE="$1"; FIXED="$2"; UNFIXED="$3"
REPO="$(cd "$(dirname "$0")/../../.." && pwd)"
export JAR="$FIXED"
# The helpers of the run this continues, and nothing of its steps.
source <(sed '/^say "0. the contract"/,$d' "$REPO/devnet/vesting-e2e.sh")
HERE="$REPO/devnet"

up() {
  bash "$HERE/start-node.sh" "$1" "$BASE" "$2" > /dev/null
  until curl -sS -m 3 "http://127.0.0.1:$((9051 + $1))/info" > /dev/null 2>&1; do sleep 2; done
}
down() {
  kill "$(cat "$BASE/node$1.pid")"; rm -f "$BASE/node$1.pid"
  while curl -sS -m 2 "http://127.0.0.1:$((9051 + $1))/info" > /dev/null 2>&1; do sleep 1; done
}
header_at() { curl -sS -m 10 "$1/blocks/at/$2" | py "print(d[0] if d else 'none')"; }
within() { local n="$1"; shift; for i in $(seq 1 "$n"); do "$@" && return 0; sleep 1; done; return 1; }

say "1. node 1 on the fixed jar, node 2 still on the unfixed one"
echo "fixed   : $(basename "$FIXED")"
echo "unfixed : $(basename "$UNFIXED")"
up 1 "$FIXED"; up 2 "$UNFIXED"
curl -sS -m 30 -X POST "$N1/wallet/unlock" -H "Content-Type: application/json" -H "$KEY" \
  -d '{"pass":"modulus-devnet"}' > /dev/null
STOPPED=$(height $N1)
echo "both nodes start where the chain stopped: $STOPPED and $(height $N2)"
mining() { [ "$(height $N1)" -ge $((STOPPED + 10)) ]; }
within 180 mining
check "node 1 builds blocks again" "yes" "$(mining && echo yes || echo "no: still at $(height $N1)")"
sleep 20
check "node 2, unfixed, stays at the block the chain stopped at" "$STOPPED" "$(height $N2)"
NEXT_ID=$(header_at $N1 $((STOPPED + 1)))
echo "node 2's log for block $((STOPPED + 1)), $NEXT_ID:"
grep "$NEXT_ID" "$BASE/node2.log" | grep -m1 "Error while applying\|requirement failed\|Invalid modifier" | cut -c1-420

say "2. node 2 from nothing, on the fixed jar"
down 2
mv "$BASE/node2" "$BASE/node2-unfixed"
up 2 "$FIXED"
caught_up() { [ "$(height $N2)" -ge $(( $(height $N1) - 20 )) ] && [ "$(height $N2)" -gt "$STOPPED" ]; }
within 900 caught_up
echo "node 1 is at $(height $N1), node 2 at $(height $N2)"
check "node 2 synced through the proofs block and past it" "yes" "$(caught_up && echo yes || echo no)"
for h in $STOPPED $((STOPPED + 1)); do
  check "node 2 has node 1's block at $h" "$(header_at $N1 $h)" "$(header_at $N2 $h)"
done

say "3. a second block with a proofs section"
PAYEE=$(curl -sS -m 10 "$N1/wallet/addresses" -H "$KEY" | py "print(d[0])")
PAYEEHASH=$(mtx scripthash "$PAYEE")
C1=$(field "$WORK/C1.json" "['boxId']")
check "the version 5 box the stopped chain left is still unspent" "200" "$(unspent $N2 "$C1" /dev/null)"
NOW=$(height $N2)
allowed sixth close "$WORK/C1.json" "$WORK/F6.json" "$NOW"
P6=$(txfield "$WORK/sixth.json" "['outputs'][0]['boxId']")
echo "sent to node 2:"
accepted sixth "$C1" "$P6" $N2
unspent $N1 "$P6" "$WORK/P6.json" > /dev/null
check "payment is everything the box held" "$(field "$WORK/C1.json" "['value']")" "$(field "$WORK/P6.json" "['value']")"
check "payment is tagged with the box it came from" "0e20$C1" "$(field "$WORK/P6.json" "['additionalRegisters']['R4']")"
SECOND=${BLOCK_sixth:-0}
after() { [ "$(height $N1)" -ge $((SECOND + 20)) ] && [ "$(height $N2)" -ge $((SECOND + 10)) ]; }
within 180 after
echo "node 1 is at $(height $N1), node 2 at $(height $N2)"
check "the chain goes on after the second proofs block, on both nodes" "yes" "$(after && echo yes || echo no)"

say "4. the two proofs headers, as a script context holds them"
for h in $STOPPED $SECOND; do curl -sS -m 10 "$N1/blocks/$(header_at $N1 $h)/header" > "$WORK/header$h.json"; done
for jar in "$UNFIXED" "$FIXED"; do
  echo "on $(basename "$jar"):"
  java -cp "$PROBE:$jar" HeaderId "$WORK/header$STOPPED.json" "$WORK/header$SECOND.json" 2>&1 | grep -v "^Picked up"
done
check "on the fixed jar both keep their ids" "2" \
  "$(java -cp "$PROBE:$FIXED" HeaderId "$WORK/header$STOPPED.json" "$WORK/header$SECOND.json" 2>&1 | grep -c "same: true")"
check "on the unfixed jar neither does" "2" \
  "$(java -cp "$PROBE:$UNFIXED" HeaderId "$WORK/header$STOPPED.json" "$WORK/header$SECOND.json" 2>&1 | grep -c "same: false")"

say "5. an ordinary payment from node 1's wallet"
PAID=$(curl -sS -m 60 -X POST "$N1/wallet/payment/send" -H "Content-Type: application/json" -H "$KEY" \
  -d "[{\"address\":\"$PAYEE\",\"value\":1000000}]" | tr -d '" \n')
check "the wallet's payment is a transaction id" "64" "${#PAID}"
echo "$PAID" | cut -c1-200

say "SUMMARY"
echo "the chain stopped at $STOPPED; second proofs block $SECOND; node 1 now at $(height $N1), node 2 at $(height $N2)"
echo "checks that did not match: $FAILED"
exit "$FAILED"
