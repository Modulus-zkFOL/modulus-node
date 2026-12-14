#!/bin/bash
# Vesting end to end on the devnet: docs/contracts-design.md sections 8 and 13.
#
#   fund      a vesting box A, two identical ones B1 and B2, one more under the
#             referenced version C, and boxes to pay fees from
#   gate      below the chain's contractsFromHeight the first spend is refused, and
#             the same transaction is admitted when the next block is that height
#             (skipped if the chain is already past it)
#   pay       A continues twice and then closes: every payment to the beneficiary,
#             tagged with the box it came from
#   refuse    while a box is unspent, each transaction its rule must not allow: the
#             compiler finds no proof at that transaction's facts, and the node
#             refuses it when it carries the proof of the transaction the rule
#             does allow
#   beside    last, C pays once with its proof beside the transaction, and the
#             chain is watched for the block after that one
#
# usage: vesting-e2e.sh [base-dir]
#
# Needs three nodes from start-node.sh, started with ZKFOL_LIBRARY and with configs
# from make-configs.sh with CONTRACTS_FROM and VERIFIER_ID; node 1's wallet
# initialised and holding matured rewards; ModulusTx compiled into <base-dir>/tool;
# and ZKFOL, a zkFOL checkout with Zkfol.Contract, its deps fetched and compiled
# under MIX_ENV=test, with mix on the PATH.
#
# Every line that starts "CHECK" is an expectation and what was seen. The exit code
# is the number of those that did not match.
set -u
BASE="${1:-/home/user/devnet}"
HERE="$(cd "$(dirname "$0")" && pwd)"
ZKFOL="${ZKFOL:-/home/user/zkfol}"
JAR="${JAR:-$(ls -t "$HERE"/../target/scala-2.12/modulus-node-*.jar | head -1)}"
TOOL="$BASE/tool"
WORK="$BASE/vesting"; LOCK="$WORK/lock"
KEY="api_key: hello"
# The three nodes, and the network their addresses are spelled for. A devnet's, unless
# the environment says otherwise: a rehearsal of the testnet's configuration runs these
# same steps with N1 to N3 at its ports and MODULUS_PREFIX=48, which ModulusTx reads too.
N1="${N1:-http://127.0.0.1:9052}"; N2="${N2:-http://127.0.0.1:9053}"; N3="${N3:-http://127.0.0.1:9054}"
export MODULUS_PREFIX="${MODULUS_PREFIX:-32}"
# Seconds given to the chain to build a block on top of one that carries a proofs
# section, before asking whether it did. A devnet's blocks come every second. A chain
# with real difficulty needs several of its block times here.
AFTERWARDS="${AFTERWARDS:-30}"
# Where the two heights a run depends on are named. make-configs.sh writes them into
# each node's own file, and a run reads them back from there. Where the chain's own
# file names them, as the testnet's does, a node's file says nothing of either, and
# TOLD=all stands for that: every node has them, from the jar.
heights_named() {
  if [ "${TOLD:-}" = "all" ]; then
    echo "rule 312      : named in the chain's own file, for every node"
    echo "contracts     : named in the chain's own file, for every node"
  else
    echo "rule 312      : $(grep -o 'predicateOnlyFromHeight[^"]*' "$BASE/node1.conf" | head -1)"
    echo "contracts     : $(for N in 1 2 3; do grep -o 'contractsFromHeight[^"]*' "$BASE/node$N.conf" | head -1 | tr '\n' ';'; done)"
  fi
}

CAP="${CAP:-1000000000}"        # 1 ERG a period
FLOOR="${FLOOR:-10000000}"      # 0.01 ERG
PERIOD="${PERIOD:-150}"         # blocks
FUNDED="${FUNDED:-2300000000}"  # A: two payments of CAP and a last one of 0.3 ERG
TWIN="${TWIN:-1500000000}"      # B1 and B2
FIFTH="${FIFTH:-1200000000}"    # C, proposition version 5
FEEBOX=50000000

[ -f "$TOOL/ModulusTx.class" ] || { echo "no ModulusTx in $TOOL: compile devnet/ModulusTx.scala into it"; exit 99; }
[ -f "$ZKFOL/lib/zkfol/contract.ex" ] || { echo "no Zkfol.Contract in $ZKFOL: set ZKFOL"; exit 99; }
mkdir -p "$WORK" "$LOCK"
FAILED=0

say() { echo; echo "=== $* ==="; }
py() { python3 -c "import sys,json;d=json.load(sys.stdin);$1"; }
mtx() { java -cp "$TOOL:$JAR" ModulusTx "$@" 2>&1 | grep -v "^Picked up"; }
height() { curl -sS -m 10 "$1/info" | py "print(d.get('fullHeight') or 0)"; }
wait_height() { until [ "$(height "$1")" -ge "$2" ]; do sleep 1; done; }
unspent() { curl -sS -m 10 -o "$3" -w "%{http_code}" "$1/utxo/byId/$2"; }
field() { py "print(d$2)" < "$1"; }
# A field of a transaction, whether the file is one or a withProofs body around one.
txfield() { py "print(d.get('transaction', d)$2)" < "$1"; }

# check <what> <expected> <seen>
check() {
  if [ "$2" = "$3" ]; then echo "CHECK ok    $1: $3"
  else echo "CHECK FAIL  $1: expected $2, saw $3"; FAILED=$((FAILED + 1)); fi
}

# The compiler at a set of facts. Prints its one line; exit 1 means no derivation.
compile() {
  ( cd "$ZKFOL" && CAP=$CAP FLOOR=$FLOOR PERIOD=$PERIOD PAYEE=$PAYEEHASH OUT="$2" FACTS="$1" \
      MIX_ENV=test mix run "$HERE/vesting.exs" 2>&1 | grep -v "^Picked up" | tail -1
    exit "${PIPESTATUS[0]}" )
}
underivable() { echo "$1" | grep -q "nothing derives" && echo "no derivation" || echo "$1"; }

# post <node> <file>: prints the HTTP code, leaves the body in $WORK/reply. A file
# that is a withProofs body, which is what spends a version 5 box, goes there.
post() {
  local path=/transactions
  head -c 16 "$2" | grep -q '^{"transaction"' && path=/transactions/withProofs
  curl -sS -m 60 -o "$WORK/reply" -w "%{http_code}" -X POST "$1$path" \
    -H "Content-Type: application/json" -H "$KEY" -d "@$2"
}
why() { head -c 4000 "$WORK/reply" | py "print(str(d.get('detail',d))[:${1:-250}])" 2>/dev/null || head -c 250 "$WORK/reply"; }

# The block that holds a transaction, searched from a height on.
block_of() {
  local id="$1" h="$2" top; top=$(height $N1)
  while [ "$h" -le "$top" ]; do
    for header in $(curl -sS -m 10 "$N1/blocks/at/$h" | py "print(' '.join(d))"); do
      curl -sS -m 10 "$N1/blocks/$header/transactions" | grep -q "\"id\" *: *\"$id\"" && { echo "$h"; return; }
    done
    h=$((h + 1))
  done
  echo "?"
}

# The proof of a spend as its box carries it: deflated in the input for version 4,
# raw beside the transaction for version 5.
proof_file() { case "$(field "$1" "['ergoTree']")" in 0822bc05*) echo proof.raw.hex;; *) echo proof.hex;; esac; }

# vest <facts|tx> <branch> <box file> <fee box file> <height> [options]
vest() {
  local mode="$1" branch="$2" box="$3" fee="$4" at="$5"; shift 5
  mtx vest "$mode" "$branch" "@$box" "@$fee" "$PAYEE" "$CAP" "$PERIOD" "$at" "@$LOCK/descriptor.hex" "$@"
}

# allowed <name> <branch> <box file> <fee box file> <height>
#   the facts, the proof and the transaction of a spend the rule allows:
#   $WORK/<name>.facts, $WORK/<name>/proof.hex and proof.raw.hex, $WORK/<name>.json
allowed() {
  local name="$1" branch="$2" box="$3" fee="$4" at="$5"
  vest facts "$branch" "$box" "$fee" "$at" > "$WORK/$name.facts"
  compile "$(cat "$WORK/$name.facts")" "$WORK/$name" || { echo "FAIL: no proof for $name"; exit 99; }
  vest tx "$branch" "$box" "$fee" "$at" "rule=@$LOCK/rule.hex" "proof=@$WORK/$name/$(proof_file "$box")" > "$WORK/$name.json"
  echo "$name: transaction of $(txfield "$WORK/$name.json" "['size']") bytes, id $(txfield "$WORK/$name.json" "['id']")"
}

# refused <label> <branch> <box file> <fee box file> <height> <proof file> [overrides]
#   a transaction the rule does not allow. The compiler must have no derivation at
#   its facts, and node 1 must refuse it when it carries a proof made for others.
refused() {
  local label="$1" branch="$2" box="$3" fee="$4" at="$5" proof="$6"; shift 6
  local facts said
  facts=$(vest facts "$branch" "$box" "$fee" "$at" "$@")
  if said=$(compile "$facts" "$WORK/refused"); then said="PROVED"; fi
  check "$label, compiler" "no derivation" "$(underivable "$said")"
  vest tx "$branch" "$box" "$fee" "$at" "rule=@$LOCK/rule.hex" "proof=@$proof" "$@" > "$WORK/refused.json"
  check "$label, node" "400" "$(post $N1 "$WORK/refused.json")"
  echo "      node said: $(why)"
}

# mined <name> <spent box id> <new box id> <height it was sent at>: wait for the
# block, then ask node 2, which did not build it.
mined() {
  local name="$1" spent="$2" made="$3" from="$4" id at
  id=$(txfield "$WORK/$name.json" "['id']")
  for i in $(seq 1 180); do [ "$(unspent $N1 "$spent" /dev/null)" != "200" ] && break; sleep 1; done
  check "$name, mined by node 1" "404" "$(unspent $N1 "$spent" /dev/null)"
  at=$(block_of "$id" "$from")
  echo "$name: in block $at"
  for i in $(seq 1 180); do [ "$(height $N2)" -ge "$at" ] 2>/dev/null && break; sleep 1; done
  check "$name, node 2 took the block: the spent box is gone there" "404" "$(unspent $N2 "$spent" /dev/null)"
  check "$name, node 2 holds the box it made" "200" "$(unspent $N2 "$made" /dev/null)"
  eval "BLOCK_$name=$at"
}

# accepted <name> <spent box id> <new box id> [node to send it to]
accepted() {
  local name="$1" spent="$2" made="$3" to="${4:-$N1}" from code
  from=$(height $N1)
  code=$(post "$to" "$WORK/$name.json")
  check "$name, admitted" "200" "$code"
  [ "$code" = "200" ] || { echo "      node said: $(why 600)"; return; }
  mined "$name" "$spent" "$made" "$from"
}

say "0. the contract"
PAYEE=$(curl -sS -m 10 "$N1/wallet/addresses" -H "$KEY" | py "print(d[0])")
PAYEEHASH=$(mtx scripthash "$PAYEE")
OTHER=$(mtx true-address)
( cd "$ZKFOL" && CAP=$CAP FLOOR=$FLOOR PERIOD=$PERIOD PAYEE=$PAYEEHASH OUT="$LOCK" MIX_ENV=test \
    mix run "$HERE/vesting.exs" 2>&1 | grep -v "^Picked up" | tail -1 )
COMMITMENT=$(cat "$LOCK/commitment.hex")
ADDRESS=$(mtx address "$COMMITMENT" "$MODULUS_PREFIX" 4)
ADDRESS5=$(mtx address "$COMMITMENT" "$MODULUS_PREFIX" 5)
GATE=$(grep -o 'contractsFromHeight = [0-9]*' "$BASE/node1.conf" | grep -o '[0-9]*$')
echo "beneficiary        : $PAYEE"
echo "its script hash    : $PAYEEHASH"
echo "cap, floor, period : $CAP, $FLOOR nanoERG, $PERIOD blocks"
echo "commitment         : $COMMITMENT"
echo "vesting address    : $ADDRESS   (proposition version 4, proof in the input)"
echo "                     $ADDRESS5   (version 5, proof beside the transaction)"
echo "contracts from     : height ${GATE:-unset} on nodes 1 and 2; node 3: $(grep -o 'contractsFromHeight[^"]*' "$BASE/node3.conf" | head -1)"

say "1. fund"
START=$(height $N1)
R4=$(mtx longs "$START")
pay() { echo "{\"address\":\"$1\",\"value\":$2$3}"; }
STATE=",\"registers\":{\"R4\":\"$R4\"}"
REQUEST="[$(pay "$ADDRESS" $FUNDED "$STATE"),$(pay "$ADDRESS" $TWIN "$STATE"),$(pay "$ADDRESS" $TWIN "$STATE"),$(pay "$ADDRESS5" $FIFTH "$STATE")"
for i in 1 2 3 4 5 6; do REQUEST="$REQUEST,$(pay "$OTHER" $FEEBOX "")"; done
REQUEST="$REQUEST]"
FUNDING=$(curl -sS -m 60 -X POST "$N1/wallet/payment/send" -H "Content-Type: application/json" -H "$KEY" -d "$REQUEST" | tr -d '" \n')
echo "funding transaction: $FUNDING"
echo "every box starts at height $START: R4 = $R4"
for i in $(seq 1 30); do
  curl -sS -m 10 "$N1/transactions/unconfirmed/byTransactionId/$FUNDING" > "$WORK/funding.json" 2>/dev/null
  grep -q '"outputs"' "$WORK/funding.json" && break; sleep 1
done
grep -q '"outputs"' "$WORK/funding.json" || { echo "FAIL: funding not seen: $FUNDING"; exit 99; }
ids() { py "print(' '.join(o['boxId'] for o in d['outputs'] if o['value']==$1 and o['ergoTree'].startswith('$2')))" < "$WORK/funding.json"; }
A=$(ids $FUNDED 0822bc04)
read -r B1 B2 <<< "$(ids $TWIN 0822bc04)"
C=$(ids $FIFTH 0822bc05)
read -r F1 F2 F3 F4 F5 F6 <<< "$(ids $FEEBOX 1001)"
until [ "$(unspent $N1 "$A" "$WORK/A.json")" = "200" ]; do sleep 1; done
for b in B1 B2 C F1 F2 F3 F4 F5 F6; do unspent $N1 "${!b}" "$WORK/$b.json" > /dev/null; done
for b in A B1 B2 C; do
  echo "$b  ${!b}  $(field "$WORK/$b.json" "['value']") nanoERG  $(field "$WORK/$b.json" "['ergoTree']" | cut -c1-8)..."
done
check "A carries the version 4 proposition of the commitment" "0822bc04$COMMITMENT" "$(field "$WORK/A.json" "['ergoTree']")"
check "C carries the version 5 proposition of the same commitment" "0822bc05$COMMITMENT" "$(field "$WORK/C.json" "['ergoTree']")"

say "2. first payment (continue)"
NOW=$(height $N1)
allowed first continue "$WORK/A.json" "$WORK/F1.json" "$NOW"
echo "the facts the proof is made at, as the node will derive them: $(cat "$WORK/first.facts")"
A1=$(txfield "$WORK/first.json" "['outputs'][0]['boxId']"); P1=$(txfield "$WORK/first.json" "['outputs'][1]['boxId']")
if [ -n "${GATE:-}" ] && [ "$NOW" -lt $((GATE - 12)) ]; then
  echo "node 1 is at $NOW, below $GATE: a contract box is not read as one yet"
  # Node 2 runs a few blocks behind node 1, and the question is for a node that
  # holds A: one that does not refuses the transaction for its missing input.
  until [ "$(unspent $N2 "$A" /dev/null)" = "200" ]; do sleep 1; done
  check "below the height, node 2 refuses it" "400" "$(post $N2 "$WORK/first.json")"
  echo "      node said: $(why)"
  check "below the height, node 1 refuses it" "400" "$(post $N1 "$WORK/first.json")"
  echo "      node said: $(why)"
  check "below the height, A is still unspent" "200" "$(unspent $N1 "$A" /dev/null)"
  # The same transaction, sent again and again as the height comes. A transaction is
  # validated for the next block, so it must be refused while node 1's best block is
  # below GATE - 1 and admitted from then on. The height is read on both sides of
  # each attempt, since a block can arrive during one.
  wait_height $N1 $((GATE - 8))
  LATEST_REFUSAL=0; ADMITTED=""; SEEN=""; TIMES=0
  told() { [ -z "$SEEN" ] || echo "  refused $TIMES times with node 1's best block between ${SEEN% *} and ${SEEN#* }"; }
  for i in $(seq 1 2000); do
    before=$(height $N1); code=$(post $N1 "$WORK/first.json"); after=$(height $N1)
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
  mined first "$A" "$A1" "$before"
  check "the first contract spend is in a block at or after $GATE" "yes" "$([ "$BLOCK_first" -ge "$GATE" ] && echo yes || echo "no, $BLOCK_first")"
else
  accepted first "$A" "$A1"
fi
unspent $N1 "$A1" "$WORK/A1.json" > /dev/null; unspent $N1 "$P1" "$WORK/P1.json" > /dev/null
check "remainder" "$((FUNDED - CAP))" "$(field "$WORK/A1.json" "['value']")"
check "remainder is under the same proposition" "$(field "$WORK/A.json" "['ergoTree']")" "$(field "$WORK/A1.json" "['ergoTree']")"
check "remainder's next height" "$(mtx longs $((START + PERIOD)))" "$(field "$WORK/A1.json" "['additionalRegisters']['R4']")"
check "payment" "$CAP" "$(field "$WORK/P1.json" "['value']")"
check "payment is tagged with the box it came from" "0e20$A" "$(field "$WORK/P1.json" "['additionalRegisters']['R4']")"

say "3. second payment: refused before its height"
NEXT=$((START + PERIOD))
allowed second continue "$WORK/A1.json" "$WORK/F3.json" "$NEXT"
A2=$(txfield "$WORK/second.json" "['outputs'][0]['boxId']"); P2=$(txfield "$WORK/second.json" "['outputs'][1]['boxId']")
NOW=$(height $N1)
echo "node 1 is at $NOW and the box says not before $NEXT"
check "in time to try it early" "yes" "$([ "$NOW" -lt $((NEXT - 5)) ] && echo yes || echo "no: raise PERIOD")"
if [ "$NOW" -lt $((NEXT - 5)) ]; then
  check "early, with the height it will be valid at: node" "400" "$(post $N1 "$WORK/second.json")"
  echo "      node said: $(why 160)"
  refused "early, with today's height" continue "$WORK/A1.json" "$WORK/F3.json" "$NOW" "$WORK/second/proof.hex"
fi

say "4. two identical boxes, one payment between them"
NOW=$(height $N2)
allowed twin continue "$WORK/B1.json" "$WORK/F2.json" "$NOW"
SHARED=$(vest facts continue "$WORK/B1.json" "$WORK/F2.json" "$NOW" "second=@$WORK/B2.json")
check "B1's facts are the same with B2 beside it" "$(cat "$WORK/twin.facts")" "$SHARED"
SECOND=$(vest facts continue "$WORK/B1.json" "$WORK/F2.json" "$NOW" "second=@$WORK/B2.json" self=1)
if said=$(compile "$SECOND" "$WORK/refused"); then said="PROVED"; fi
check "B2 beside B1, compiler" "no derivation" "$(underivable "$said")"
vest tx continue "$WORK/B1.json" "$WORK/F2.json" "$NOW" "second=@$WORK/B2.json" "rule=@$LOCK/rule.hex" \
  "proof=@$WORK/twin/proof.hex" "proof2=@$WORK/twin/proof.hex" > "$WORK/both.json"
check "B1 and B2 in one transaction, node" "400" "$(post $N1 "$WORK/both.json")"
echo "      node said: $(why)"
echo "B1 alone, with the same proof, sent to node 2, which does not mine:"
accepted twin "$B1" "$(txfield "$WORK/twin.json" "['outputs'][0]['boxId']")" $N2
check "B2 was not spent" "200" "$(unspent $N1 "$B2" /dev/null)"

say "5. second payment: every other way to get it wrong, at its height"
wait_height $N1 $((NEXT - 1))
V1=$((FUNDED - CAP)); SECONDPROOF="$WORK/second/proof.hex"
refused "over the cap" continue "$WORK/A1.json" "$WORK/F3.json" "$NEXT" "$SECONDPROOF" pay=$((CAP + 1)) keep=$((V1 - CAP - 1))
refused "under the cap" continue "$WORK/A1.json" "$WORK/F3.json" "$NEXT" "$SECONDPROOF" pay=$((CAP - 1)) keep=$((V1 - CAP + 1))
refused "to another script" continue "$WORK/A1.json" "$WORK/F3.json" "$NEXT" "$SECONDPROOF" "to=$OTHER"
refused "short remainder" continue "$WORK/A1.json" "$WORK/F3.json" "$NEXT" "$SECONDPROOF" keep=$((V1 - CAP - 1000000))
refused "closed while it must continue" close "$WORK/A1.json" "$WORK/F3.json" "$NEXT" "$SECONDPROOF"
vest tx continue "$WORK/A1.json" "$WORK/F3.json" "$NEXT" "rule=@$LOCK/rule.hex" "proof=@$WORK/first/proof.hex" > "$WORK/replay.json"
check "the right transaction with the first payment's proof, node" "400" "$(post $N1 "$WORK/replay.json")"
echo "      node said: $(why)"
check "after every refusal, A1 is still unspent" "200" "$(unspent $N1 "$A1" /dev/null)"

say "6. second payment (continue): the transaction refused in step 3, unchanged"
accepted second "$A1" "$A2"
unspent $N1 "$A2" "$WORK/A2.json" > /dev/null; unspent $N1 "$P2" "$WORK/P2.json" > /dev/null
check "remainder" "$((FUNDED - 2 * CAP))" "$(field "$WORK/A2.json" "['value']")"
check "remainder's next height" "$(mtx longs $((START + 2 * PERIOD)))" "$(field "$WORK/A2.json" "['additionalRegisters']['R4']")"
check "payment" "$CAP" "$(field "$WORK/P2.json" "['value']")"
check "payment is tagged with the box it came from" "0e20$A1" "$(field "$WORK/P2.json" "['additionalRegisters']['R4']")"

say "7. last payment (close): refused before its height"
LAST=$((START + 2 * PERIOD)); V2=$((FUNDED - 2 * CAP))
allowed last close "$WORK/A2.json" "$WORK/F4.json" "$LAST"
P3=$(txfield "$WORK/last.json" "['outputs'][0]['boxId']")
NOW=$(height $N1)
echo "node 1 is at $NOW and the box says not before $LAST"
check "in time to try it early" "yes" "$([ "$NOW" -lt $((LAST - 5)) ] && echo yes || echo "no: raise PERIOD")"
if [ "$NOW" -lt $((LAST - 5)) ]; then
  check "early, with the height it will be valid at: node" "400" "$(post $N1 "$WORK/last.json")"
  echo "      node said: $(why 160)"
  refused "closed early, with today's height" close "$WORK/A2.json" "$WORK/F4.json" "$NOW" "$WORK/last/proof.hex"
fi

say "8. last payment: every other way to get it wrong, at its height"
wait_height $N1 $((LAST - 1))
LASTPROOF="$WORK/last/proof.hex"
refused "closed to another script" close "$WORK/A2.json" "$WORK/F4.json" "$LAST" "$LASTPROOF" "to=$OTHER"
refused "closed for less than it holds" close "$WORK/A2.json" "$WORK/F4.json" "$LAST" "$LASTPROOF" pay=$((V2 - 1000000))
refused "continued while it must close" continue "$WORK/A2.json" "$WORK/F4.json" "$LAST" "$LASTPROOF" pay=$((V2 - FLOOR)) keep=$FLOOR
check "after every refusal, A2 is still unspent" "200" "$(unspent $N1 "$A2" /dev/null)"

say "9. last payment (close): the transaction refused in step 7, unchanged"
accepted last "$A2" "$P3"
unspent $N1 "$P3" "$WORK/P3.json" > /dev/null
check "payment is everything the box held" "$V2" "$(field "$WORK/P3.json" "['value']")"
check "payment is tagged with the box it came from" "0e20$A2" "$(field "$WORK/P3.json" "['additionalRegisters']['R4']")"

say "10. what the beneficiary holds"
PAYEETREE=$(field "$WORK/P1.json" "['ergoTree']")
check "all three payments are under one script" "$PAYEETREE $PAYEETREE" "$(field "$WORK/P2.json" "['ergoTree']") $(field "$WORK/P3.json" "['ergoTree']")"
check "that script's hash is the one in the rule" "$PAYEEHASH" "$(python3 -c "import hashlib;print(hashlib.blake2b(bytes.fromhex('$PAYEETREE'),digest_size=32).hexdigest())")"
check "paid from A in all" "$FUNDED" "$(( $(field "$WORK/P1.json" "['value']") + $(field "$WORK/P2.json" "['value']") + $(field "$WORK/P3.json" "['value']") ))"
sleep 3
curl -sS -m 20 "$N1/wallet/boxes/unspent?minConfirmations=0&minInclusionHeight=0" -H "$KEY" > "$WORK/wallet.json"
python3 - "$WORK/wallet.json" "$P1" "$P2" "$P3" <<'EOF'
import json, sys
held = {b["box"]["boxId"]: b["box"] for b in json.load(open(sys.argv[1]))}
for name, box in zip(("first", "second", "last"), sys.argv[2:]):
    b = held.get(box)
    print("in the beneficiary's wallet, %-6s payment: %s" % (name, "%d nanoERG, from box %s" % (b["value"], b["additionalRegisters"]["R4"][4:]) if b else "NOT HELD"))
EOF
check "the wallet holds all three" "3" "$(python3 -c "
import json,sys
held={b['box']['boxId'] for b in json.load(open('$WORK/wallet.json'))}
print(sum(1 for b in ('$P1','$P2','$P3') if b in held))")"

say "11. the three nodes"
FIRST=${BLOCK_first:-0}; TOP=${BLOCK_last:-0}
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
check "node 3, never told the height, stops below the first contract spend" "$((FIRST - 1))" "$(height $N3)"
echo "the first contract spend is in block $FIRST. Node 3's log for that block:"
grep "Error while applying full block with header $(curl -sS -m 10 "$N1/blocks/at/$FIRST" | py "print(d[0])")" "$BASE/node3.log" | head -1 | cut -c1-760

say "12. the same contract with its proof beside the transaction (version 5)"
NOW=$(height $N2)
allowed fifth continue "$WORK/C.json" "$WORK/F5.json" "$NOW"
py "t=d['transaction']; print('the input names its proof:', t['inputs'][0]['spendingProof']['proofBytes'], '\nbeside the transaction:', [len(p)//2 for p in d['proofs']], 'bytes')" < "$WORK/fifth.json"
refused "version 5, to another script" continue "$WORK/C.json" "$WORK/F5.json" "$NOW" "$WORK/fifth/proof.raw.hex" "to=$OTHER"
echo "sent to node 2, which must pass the proof on with the transaction:"
C1=$(txfield "$WORK/fifth.json" "['outputs'][0]['boxId']")
accepted fifth "$C" "$C1" $N2
unspent $N1 "$C1" "$WORK/C1.json" > /dev/null
check "remainder is under the same version 5 proposition" "$(field "$WORK/C.json" "['ergoTree']")" "$(field "$WORK/C1.json" "['ergoTree']")"
check "remainder" "$((FIFTH - CAP))" "$(field "$WORK/C1.json" "['value']")"
# A block that carries a proofs section says so in its header. Whether the chain
# goes on from such a block is its own question, asked last because a chain that
# does not go on can show nothing after it.
sleep "$AFTERWARDS"
AFTER=$(height $N1)
check "the chain goes on after a block that carries a proofs section" "yes" "$([ "$AFTER" -gt "${BLOCK_fifth:-0}" ] && echo yes || echo "no: node 1 is still at $AFTER")"
if [ "$AFTER" -le "${BLOCK_fifth:-0}" ]; then
  echo "node 1's log, the first of $(grep -c "Candidate generation failed" "$BASE/node1.log") failures to build the next block:"
  grep -m1 "Not included transaction .* due to requirement failed" "$BASE/node1.log" | cut -c1-330
  curl -sS -m 10 "$N1/blocks/$(curl -sS -m 10 "$N1/blocks/at/$BLOCK_fifth" | py "print(d[0])")/header" \
    | py "print('the header of block', d['height'], 'has unparsedBytes', d['unparsedBytes'])"
  echo "an ordinary payment from node 1's wallet, asked for now:"
  curl -sS -m 30 -X POST "$N1/wallet/payment/send" -H "Content-Type: application/json" -H "$KEY" \
    -d "[{\"address\":\"$PAYEE\",\"value\":1000000}]" | tr -d '\n' | sed 's/.*requirement failed/  ... requirement failed/' | cut -c1-200
  echo
fi

say "SUMMARY"
echo "blocks: first payment ${BLOCK_first:-?}, twin ${BLOCK_twin:-?}, second ${BLOCK_second:-?}, version 5 ${BLOCK_fifth:-?}, last ${BLOCK_last:-?}"
echo "checks that did not match: $FAILED"
exit "$FAILED"
