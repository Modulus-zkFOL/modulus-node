#!/bin/bash
# A box somebody owns, on a devnet with rule 312 on: DIVERGENCE row 72.
#
#   own     the wallet pays itself, which makes a box under its key. Below the
#           chain's contractsFromHeight a transaction that spends it is refused as
#           locked by ErgoScript, and the same transaction is admitted when the
#           next block is that height (skipped if the chain is already past it)
#   fee     a vesting box pays its beneficiary, the fee coming from a box under a
#           key and signed by it. Unsigned, or signed by another key, it is refused
#   spend   the beneficiary spends what the contract paid
#
# usage: ownership-e2e.sh [base-dir]
#
# Needs what vesting-e2e.sh needs, on configs from make-configs.sh with
# PREDICATE_ONLY_FROM=1 as well as CONTRACTS_FROM and VERIFIER_ID.
#
# make-configs.sh leaves node 3 untold of the contract height, and the last step
# expects it to stop where the first owned box is spent. On a chain whose own file
# names the height, as the testnet's does, every node has it: TOLD=all says so, and
# the last step then expects node 3 to hold the same blocks as node 1.
#
# Every line that starts "CHECK" is an expectation and what was seen. The exit code
# is the number of those that did not match.
set -u
# The helpers of the vesting run, and none of its steps.
source <(sed '/^say "0. the contract"/,$d' "$(cd "$(dirname "$0")" && pwd)/vesting-e2e.sh")
VESTED="${VESTED:-1300000000}"   # A: one payment of CAP, 0.3 ERG left
OWNED=1000000000
FEE=1000000                      # the node's minimal fee, which its mempool insists on

raw() { curl -sS -m 10 "$N1/utxo/byIdBinary/$1" | py "print(d['bytes'])"; }
# wallet <box id> <address> <value> <file>: node 1's wallet signs a transaction that
# spends exactly that box, and does not send it.
wallet() {
  curl -sS -m 60 -o "$4" -w "%{http_code}" -X POST "$N1/wallet/transaction/generate" \
    -H "Content-Type: application/json" -H "$KEY" \
    -d "{\"requests\":[{\"address\":\"$2\",\"value\":$3}],\"fee\":$FEE,\"inputsRaw\":[\"$(raw "$1")\"],\"dataInputsRaw\":[]}"
}
said() { grep -q "$1" "$WORK/reply" && echo yes || echo no; }
BY_THE_RULE="is locked by ErgoScript"

say "0. the chain, the keys and the contract"
PAYEE=$(curl -sS -m 10 "$N1/wallet/addresses" -H "$KEY" | py "print(d[0])")
PAYEEHASH=$(mtx scripthash "$PAYEE")
read -r FEEKEY FEEADDR <<< "$(mtx keygen)"
read -r OTHERKEY OTHERADDR <<< "$(mtx keygen)"
( cd "$ZKFOL" && CAP=$CAP FLOOR=$FLOOR PERIOD=$PERIOD PAYEE=$PAYEEHASH OUT="$LOCK" MIX_ENV=test \
    mix run "$HERE/vesting.exs" 2>&1 | grep -v "^Picked up" | tail -1 )
COMMITMENT=$(cat "$LOCK/commitment.hex")
ADDRESS=$(mtx address "$COMMITMENT" "$MODULUS_PREFIX" 4)
GATE=$(grep -o 'contractsFromHeight = [0-9]*' "$BASE/node1.conf" | grep -o '[0-9]*$')
if [ "${TOLD:-}" = "all" ]; then
  echo "rule 312           : named in the chain's own file, for every node"
  echo "contracts and keys : named in the chain's own file, for every node"
else
  echo "rule 312           : $(grep -o 'predicateOnlyFromHeight[^"]*' "$BASE/node1.conf" | head -1) on every node"
  echo "contracts and keys : from height ${GATE:-unset} on nodes 1 and 2; node 3: $(grep -o 'contractsFromHeight[^"]*' "$BASE/node3.conf" | head -1)"
fi
echo "the wallet, which is also the beneficiary : $PAYEE"
echo "a key for fees, made for this run         : $FEEADDR"
echo "vesting address                           : $ADDRESS"

say "1. fund, from the miner's reward"
START=$(height $N1)
R4=$(mtx longs "$START")
pay() { echo "{\"address\":\"$1\",\"value\":$2$3}"; }
REQUEST="[$(pay "$PAYEE" $OWNED ""),$(pay "$ADDRESS" $VESTED ",\"registers\":{\"R4\":\"$R4\"}"),$(pay "$FEEADDR" $FEEBOX ""),$(pay "$FEEADDR" $FEEBOX "")]"
FUNDING=$(curl -sS -m 60 -X POST "$N1/wallet/payment/send" -H "Content-Type: application/json" -H "$KEY" -d "$REQUEST" | tr -d '" \n')
echo "funding transaction: $FUNDING"
for i in $(seq 1 30); do
  curl -sS -m 10 "$N1/transactions/unconfirmed/byTransactionId/$FUNDING" > "$WORK/funding.json" 2>/dev/null
  grep -q '"outputs"' "$WORK/funding.json" && break; sleep 1
done
grep -q '"outputs"' "$WORK/funding.json" || { echo "FAIL: funding not seen: $FUNDING"; exit 99; }
ids() { py "print(' '.join(o['boxId'] for o in d['outputs'] if o['value']==$1 and o['ergoTree'].startswith('$2')))" < "$WORK/funding.json"; }
X=$(ids $OWNED 0008cd)
A=$(ids $VESTED 0822bc04)
read -r F1 F2 <<< "$(ids $FEEBOX 0008cd)"
until [ "$(unspent $N1 "$A" "$WORK/A.json")" = "200" ]; do sleep 1; done
for b in X F1 F2; do unspent $N1 "${!b}" "$WORK/$b.json" > /dev/null; done
echo "X   $X  $(field "$WORK/X.json" "['value']") nanoERG, the wallet's own"
echo "A   $A  $(field "$WORK/A.json" "['value']") nanoERG, vesting from height $START"
echo "F1  $F1  $(field "$WORK/F1.json" "['value']") nanoERG, the fee key's"
check "the reward's inputs were the protocol's own, so the rule let the wallet fund" "200" "$(unspent $N1 "$X" /dev/null)"
check "X is a pay-to-public-key box" "0008cd" "$(field "$WORK/X.json" "['ergoTree']" | cut -c1-6)"

say "2. the wallet spends its own box"
check "the wallet signs a spend of X" "200" "$(wallet "$X" "$PAYEE" 400000000 "$WORK/own.json")"
X2=$(txfield "$WORK/own.json" "['outputs'][0]['boxId']")
NOW=$(height $N1)
if [ -n "${GATE:-}" ] && [ "$NOW" -lt $((GATE - 12)) ]; then
  echo "node 1 is at $NOW, below $GATE: under rule 312 a public key is still ErgoScript"
  until [ "$(unspent $N2 "$X" /dev/null)" = "200" ]; do sleep 1; done
  check "below the height, node 2 refuses it" "400" "$(post $N2 "$WORK/own.json")"
  check "below the height, node 2 says it is locked by ErgoScript" "yes" "$(said "$BY_THE_RULE")"
  check "below the height, node 1 refuses it" "400" "$(post $N1 "$WORK/own.json")"
  check "below the height, node 1 says it is locked by ErgoScript" "yes" "$(said "$BY_THE_RULE")"
  echo "      node said: $(why)"
  # As in vesting-e2e.sh: the same transaction again and again as the height
  # comes, with node 1's best block read on both sides of each attempt.
  wait_height $N1 $((GATE - 8))
  LATEST_REFUSAL=0; ADMITTED=""; SEEN=""; TIMES=0
  told() { [ -z "$SEEN" ] || echo "  refused $TIMES times with node 1's best block between ${SEEN% *} and ${SEEN#* }"; }
  for i in $(seq 1 2000); do
    before=$(height $N1); code=$(post $N1 "$WORK/own.json"); after=$(height $N1)
    if [ "$code" = "200" ]; then ADMITTED="$before $after"; break; fi
    [ "$before $after" = "$SEEN" ] || { told; SEEN="$before $after"; TIMES=0; }
    TIMES=$((TIMES + 1))
    [ "$before" -gt "$LATEST_REFUSAL" ] && LATEST_REFUSAL=$before
    sleep 0.1
  done
  told
  read -r before after <<< "$ADMITTED"
  echo "  admitted with node 1's best block between $before and $after"
  check "never refused once the next block was $GATE" "yes" "$([ "$LATEST_REFUSAL" -le $((GATE - 2)) ] && echo yes || echo "no, at $LATEST_REFUSAL")"
  check "not admitted before the next block was $GATE" "yes" "$([ "$after" -ge $((GATE - 1)) ] && echo yes || echo "no, at $after")"
  mined own "$X" "$X2" "$before"
  check "the first spend of an owned box is in a block at or after $GATE" "yes" "$([ "$BLOCK_own" -ge "$GATE" ] && echo yes || echo "no, $BLOCK_own")"
else
  accepted own "$X" "$X2"
fi

say "3. a contract spend whose fee a key pays"
NOW=$(height $N2)
vest facts continue "$WORK/A.json" "$WORK/F1.json" "$NOW" > "$WORK/first.facts"
compile "$(cat "$WORK/first.facts")" "$WORK/first" || { echo "FAIL: no proof"; exit 99; }
built() { vest tx continue "$WORK/A.json" "$WORK/F1.json" "$NOW" "rule=@$LOCK/rule.hex" "proof=@$WORK/first/proof.hex" "$@"; }
built > "$WORK/unsigned.json"
check "the fee input unsigned, node" "400" "$(post $N1 "$WORK/unsigned.json")"
check "refused for the signature, not by the rule" "no" "$(said "$BY_THE_RULE")"
echo "      node said: $(why)"
built "key=$OTHERKEY" > "$WORK/otherkey.json"
check "the fee input signed by another key, node" "400" "$(post $N1 "$WORK/otherkey.json")"
check "refused for the signature, not by the rule" "no" "$(said "$BY_THE_RULE")"
echo "      node said: $(why)"
built "key=$FEEKEY" > "$WORK/first.json"
echo "first: transaction of $(txfield "$WORK/first.json" "['size']") bytes, fee input signed by its key, sent to node 2"
A1=$(txfield "$WORK/first.json" "['outputs'][0]['boxId']"); P1=$(txfield "$WORK/first.json" "['outputs'][1]['boxId']")
accepted first "$A" "$A1" $N2
unspent $N1 "$A1" "$WORK/A1.json" > /dev/null; unspent $N1 "$P1" "$WORK/P1.json" > /dev/null
check "remainder" "$((VESTED - CAP))" "$(field "$WORK/A1.json" "['value']")"
check "payment" "$CAP" "$(field "$WORK/P1.json" "['value']")"
check "payment is tagged with the box it came from" "0e20$A" "$(field "$WORK/P1.json" "['additionalRegisters']['R4']")"
check "payment is under the beneficiary's key" "$(field "$WORK/X.json" "['ergoTree']")" "$(field "$WORK/P1.json" "['ergoTree']")"
check "the change went back under the fee key" "$(field "$WORK/F1.json" "['ergoTree']")" "$(txfield "$WORK/first.json" "['outputs'][3]['ergoTree']")"

say "4. the beneficiary spends what the contract paid"
check "the wallet signs a spend of the payment" "200" "$(wallet "$P1" "$PAYEE" 600000000 "$WORK/paid.json")"
accepted paid "$P1" "$(txfield "$WORK/paid.json" "['outputs'][0]['boxId']")"

say "5. the three nodes"
FIRST=${BLOCK_own:-0}; TOP=${BLOCK_paid:-0}
for i in $(seq 1 120); do [ "$(height $N2)" -ge "$TOP" ] && break; sleep 1; done
N=0
for NODE in $N1 $N2 $N3; do
  N=$((N + 1))
  curl -sS -m 10 "$NODE/info" \
    | py "print('node$N: full height', d.get('fullHeight'), 'headers', d.get('headersHeight'), 'best full block', str(d.get('bestFullHeaderId'))[:16])"
done
for h in $FIRST $TOP; do
  check "node 2 has node 1's block at $h" "$(curl -sS -m 10 "$N1/blocks/at/$h" | py "print(d[0])")" "$(curl -sS -m 10 "$N2/blocks/at/$h" | py "print(d[0])")"
done
if [ "${TOLD:-}" = "all" ]; then
  for i in $(seq 1 180); do [ "$(height $N3)" -ge "$TOP" ] 2>/dev/null && break; sleep 1; done
  for h in $FIRST $TOP; do
    check "node 3, told the height as the others are, has node 1's block at $h" "$(curl -sS -m 10 "$N1/blocks/at/$h" | py "print(d[0])")" "$(curl -sS -m 10 "$N3/blocks/at/$h" | py "print(d[0])")"
  done
else
  check "node 3, never told the height, stops below the first spend of an owned box" "$((FIRST - 1))" "$(height $N3)"
  echo "the first spend of an owned box is in block $FIRST. Node 3's log for that block:"
  grep "Error while applying full block with header $(curl -sS -m 10 "$N1/blocks/at/$FIRST" | py "print(d[0])")" "$BASE/node3.log" | head -1 | sed 's/ to UTXOState with root [0-9a-f]*//' | cut -c1-420
fi

say "SUMMARY"
echo "blocks: the wallet's own box ${BLOCK_own:-?}, the contract's payment ${BLOCK_first:-?}, the beneficiary's spend of it ${BLOCK_paid:-?}"
echo "checks that did not match: $FAILED"
exit "$FAILED"
