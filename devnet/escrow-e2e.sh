#!/bin/bash
# An escrow on a devnet with rule 312 on: docs/contracts-design.md section 16.
#
#   lock    five boxes under the one escrow commitment, for a buyer, a seller and an
#           arbiter made here: four of proposition version 4 and one of version 5
#   wait    the buyer tries to take one back before its timeout: dated now, which
#           the rule refuses, and dated at the timeout, which the chain refuses
#           until it gets there
#   refuse  while the first box is unspent, each settlement its rule must not allow
#   settle  released by the buyer; released by the arbiter; refunded by the seller;
#           under version 5, refunded by the arbiter with signature and proof beside
#           the transaction; and at the timeout, taken back by the buyer with the
#           transaction that was refused before it
#
# usage: escrow-e2e.sh [base-dir]
#
# Needs what signed-e2e.sh needs, with the zkFOL checkout on a branch that has the
# escrow (claude/contract-escrow, or claude/public-line with the library built
# from it), and every node told the contract height.
#
# Every line that starts "CHECK" is an expectation and what was seen. The exit code
# is the number of those that did not match.
set -u
# The helpers of the vesting run, and none of its steps.
source <(sed '/^say "0. the contract"/,$d' "$(cd "$(dirname "$0")" && pwd)/vesting-e2e.sh")
WORK="$BASE/escrow"; LOCK="$WORK/lock"; mkdir -p "$WORK" "$LOCK"
WAIT="${WAIT:-240}"   # blocks from funding to the timeout of the box the buyer takes back

said() { grep -q "$1" "$WORK/reply" && echo yes || echo no; }
reached() { for i in $(seq 1 180); do [ "$(height "$1")" -ge "$2" ] 2>/dev/null && break; sleep 1; done; }
# The compiler at a set of facts. Prints its one line; exit 1 means no derivation.
proving() {
  ( cd "$ZKFOL" && OUT="$2" FACTS="$1" MIX_ENV=test mix run "$HERE/escrow.exs" 2>&1 \
      | grep -v "^Picked up" | tail -1
    exit "${PIPESTATUS[0]}" )
}
# settle <facts|tx> <box file> <fee box file> <payee address> <height> [options]
settle() {
  local mode="$1" box="$2" fee="$3" to="$4" at="$5"; shift 5
  mtx own "$mode" "@$box" "@$fee" "$to" "$at" "@$LOCK/descriptor.hex" "$@"
}
# allowed <name> <box file> <fee box file> <payee address> <height> <signers>
#   the facts, the proof and the transaction of a settlement the rule allows
allowed() {
  local name="$1" box="$2" fee="$3" to="$4" at="$5" sign="$6"
  settle facts "$box" "$fee" "$to" "$at" tag=self "sign=$sign" > "$WORK/$name.facts"
  proving "$(cat "$WORK/$name.facts")" "$WORK/$name" || { echo "FAIL: no proof for $name"; exit 99; }
  settle tx "$box" "$fee" "$to" "$at" tag=self "sign=$sign" "rule=@$LOCK/rule.hex" \
    "proof=@$WORK/$name/proof.raw.hex" "key=$FEEKEY" > "$WORK/$name.json"
  echo "$name: transaction of $(txfield "$WORK/$name.json" "['size']") bytes"
}
# refused <label> <box file> <fee box file> <payee address> <height> <proof file> [options]
#   a settlement the rule does not allow. The compiler must have no derivation at
#   its facts, and node 1 must refuse it when it carries a proof made for another.
refused() {
  local label="$1" box="$2" fee="$3" to="$4" at="$5" proof="$6"; shift 6
  local facts told
  facts=$(settle facts "$box" "$fee" "$to" "$at" "$@")
  if told=$(proving "$facts" "$WORK/refused"); then told="PROVED"; fi
  check "$label: compiler" "no derivation" "$(underivable "$told")"
  settle tx "$box" "$fee" "$to" "$at" "rule=@$LOCK/rule.hex" "proof=@$proof" "key=$FEEKEY" "$@" > "$WORK/refused.json"
  check "$label: node" "400" "$(post $N1 "$WORK/refused.json")"
  echo "      node said: $(why)"
}
# paid <label> <payment box id> <value> <payee address> <escrow box id>
paid() {
  unspent $N1 "$2" "$WORK/paid.json" > /dev/null
  check "$1: the payment holds the whole value" "$3" "$(field "$WORK/paid.json" "['value']")"
  check "$1: it is under the payee's key" "$(curl -sS -m 10 "$N1/script/addressToTree/$4" | py "print(d['tree'])")" \
    "$(field "$WORK/paid.json" "['ergoTree']")"
  check "$1: it carries the id of the box it answers to" "0e20$5" "$(field "$WORK/paid.json" "['additionalRegisters']['R4']")"
}

say "0. the three, and the contract"
read -r BUYERKEY BUYER <<< "$(mtx keygen)"
read -r SELLERKEY SELLER <<< "$(mtx keygen)"
read -r ARBITERKEY ARBITER <<< "$(mtx keygen)"
read -r STRANGERKEY STRANGER <<< "$(mtx keygen)"
read -r FEEKEY FEEADDR <<< "$(mtx keygen)"
BUYERID=$(mtx scripthash "$BUYER"); SELLERID=$(mtx scripthash "$SELLER"); ARBITERID=$(mtx scripthash "$ARBITER")
( cd "$ZKFOL" && OUT="$LOCK" MIX_ENV=test mix run "$HERE/escrow.exs" 2>&1 | grep -v "^Picked up" | tail -1 )
COMMITMENT=$(cat "$LOCK/commitment.hex")
ADDRESS=$(mtx address "$COMMITMENT" 32 4)
ADDRESS5=$(mtx address "$COMMITMENT" 32 5)
echo "rule 312      : $(grep -o 'predicateOnlyFromHeight[^"]*' "$BASE/node1.conf" | head -1)"
echo "contracts     : $(for N in 1 2 3; do grep -o 'contractsFromHeight[^"]*' "$BASE/node$N.conf" | head -1 | tr '\n' ';'; done)"
echo "the buyer     : $BUYER   known by $BUYERID"
echo "the seller    : $SELLER   known by $SELLERID"
echo "the arbiter   : $ARBITER   known by $ARBITERID"
echo "every escrow  : $ADDRESS   (version 4)"
echo "                $ADDRESS5   (version 5)"

say "1. lock five boxes, from the miner's reward"
START=$(height $N1)
FAR=$((START + 100000)); SOON=$((START + WAIT))
# What a box's creator writes: the three by their key ids, and the timeout.
NAMED="\"R4\":\"$(mtx bytes "$BUYERID")\",\"R5\":\"$(mtx bytes "$SELLERID")\",\"R6\":\"$(mtx bytes "$ARBITERID")\""
LATER=",\"registers\":{$NAMED,\"R7\":\"$(mtx longs "$FAR")\"}}"
SHORTLY=",\"registers\":{$NAMED,\"R7\":\"$(mtx longs "$SOON")\"}}"
pay() { echo "{\"address\":\"$1\",\"value\":$2$3"; }
V1=1000000000; V2=1100000000; V3=1200000000; V4=1300000000; V5=1400000000
REQUEST="[$(pay "$ADDRESS" $V1 "$LATER"),$(pay "$ADDRESS" $V2 "$LATER"),$(pay "$ADDRESS" $V3 "$LATER")"
REQUEST="$REQUEST,$(pay "$ADDRESS" $V4 "$SHORTLY"),$(pay "$ADDRESS5" $V5 "$LATER")"
for i in 1 2 3 4 5 6; do REQUEST="$REQUEST,$(pay "$FEEADDR" $FEEBOX "}")"; done
REQUEST="$REQUEST]"
FUNDING=$(curl -sS -m 60 -X POST "$N1/wallet/payment/send" -H "Content-Type: application/json" -H "$KEY" -d "$REQUEST" | tr -d '" \n')
echo "funding transaction: $FUNDING"
for i in $(seq 1 30); do
  curl -sS -m 10 "$N1/transactions/unconfirmed/byTransactionId/$FUNDING" > "$WORK/funding.json" 2>/dev/null
  grep -q '"outputs"' "$WORK/funding.json" && break; sleep 1
done
grep -q '"outputs"' "$WORK/funding.json" || { echo "FAIL: funding not seen: $FUNDING"; exit 99; }
ids() { py "print(' '.join(o['boxId'] for o in d['outputs'] if o['value']==$1 and o['ergoTree'].startswith('$2')))" < "$WORK/funding.json"; }
E1=$(ids $V1 0822bc04); E2=$(ids $V2 0822bc04); E3=$(ids $V3 0822bc04); E4=$(ids $V4 0822bc04); E5=$(ids $V5 0822bc05)
read -r F1 F2 F3 F4 F5 F6 <<< "$(ids $FEEBOX 0008cd)"
until [ "$(unspent $N2 "$E1" "$WORK/E1.json")" = "200" ]; do sleep 1; done
for b in E2 E3 E4 E5 F1 F2 F3 F4 F5 F6; do unspent $N1 "${!b}" "$WORK/$b.json" > /dev/null; done
for b in E1 E2 E3 E4 E5; do
  echo "$b  ${!b}  $(field "$WORK/$b.json" "['value']") nanoERG  $(field "$WORK/$b.json" "['ergoTree']" | cut -c1-8)...  timeout $(field "$WORK/$b.json" "['additionalRegisters']['R7']")"
done
check "the five boxes are under one script but for the version byte" "1" \
  "$(for b in E1 E2 E3 E4 E5; do field "$WORK/$b.json" "['ergoTree']" | cut -c9-; done | sort -u | wc -l | tr -d ' ')"
check "a box's registers name the three by their key ids" "0e20$BUYERID 0e20$SELLERID 0e20$ARBITERID" \
  "$(field "$WORK/E1.json" "['additionalRegisters']['R4']") $(field "$WORK/E1.json" "['additionalRegisters']['R5']") $(field "$WORK/E1.json" "['additionalRegisters']['R6']")"

say "2. the buyer, before the timeout of E4, which is height $SOON"
NOW=$(height $N2)
# Dated at the timeout, the transaction is one the rule allows, and has a proof.
allowed reclaimed "$WORK/E4.json" "$WORK/F4.json" "$BUYER" "$SOON" "$BUYERKEY,-,-"
check "dated at the timeout and sent at height $NOW: node" "400" "$(post $N1 "$WORK/reclaimed.json")"
echo "      node said: $(why)"
# Dated now, it is one the rule does not allow.
refused "the buyer alone to the buyer, dated $NOW" "$WORK/E4.json" "$WORK/F4.json" "$BUYER" "$NOW" \
  "$WORK/reclaimed/proof.raw.hex" tag=self "sign=$BUYERKEY,-,-"
check "E4 is still unspent" "200" "$(unspent $N1 "$E4" /dev/null)"

say "3. the release the buyer signs"
NOW=$(height $N2)
allowed released "$WORK/E1.json" "$WORK/F1.json" "$SELLER" "$NOW" "$BUYERKEY,-,-"
echo "its facts: $(cat "$WORK/released.facts")"
OPEN="$WORK/released/proof.raw.hex"
e1() { local label="$1" to="$2"; shift 2; refused "$label" "$WORK/E1.json" "$WORK/F1.json" "$to" "$NOW" "$OPEN" "$@"; }

say "4. what E1 is refused for, while it is unspent"
e1 "nobody signs" "$SELLER" tag=self
e1 "the seller signs a release to the seller" "$SELLER" tag=self "sign=-,$SELLERKEY,-"
e1 "the buyer signs a payment to a key the box does not name" "$STRANGER" tag=self "sign=$BUYERKEY,-,-"
e1 "all three sign a payment to that key" "$STRANGER" tag=self "sign=$BUYERKEY,$SELLERKEY,$ARBITERKEY"
e1 "the buyer signs a release one nanoERG short" "$SELLER" tag=self "sign=$BUYERKEY,-,-" "value=$((V1 - 1))"
e1 "the buyer signs a release that carries no id" "$SELLER" "sign=$BUYERKEY,-,-"
e1 "the buyer signs a release that carries another box's id" "$SELLER" "tag=$E2" "sign=$BUYERKEY,-,-"
e1 "the buyer signs a payment to the buyer, long before the timeout" "$BUYER" tag=self "sign=$BUYERKEY,-,-"

# A slot that says signed and is not. The facts do not say who signed, so these are
# facts the rule allows, and the node refuses before it looks at a proof.
spent() { settle tx "$WORK/E1.json" "$WORK/F1.json" "$SELLER" "$NOW" tag=self "rule=@$LOCK/rule.hex" "proof=@$OPEN" "key=$FEEKEY" "$@"; }
check "a stranger in the buyer's slot: the facts are the buyer's release, since they do not say who" "$(cat "$WORK/released.facts")" \
  "$(settle facts "$WORK/E1.json" "$WORK/F1.json" "$SELLER" "$NOW" tag=self "sign=$STRANGERKEY,-,-")"
spent "sign=$STRANGERKEY,-,-" > "$WORK/stranger.json"
check "a stranger in the buyer's slot: node" "400" "$(post $N1 "$WORK/stranger.json")"
check "refused before the proof was looked at: the base cost alone" "yes" "$(said "false,10000")"
echo "      node said: $(why)"

ASARBITER=$(settle facts "$WORK/E1.json" "$WORK/F1.json" "$SELLER" "$NOW" tag=self "sign=-,-,$BUYERKEY")
if told=$(proving "$ASARBITER" "$WORK/asarbiter"); then told="PROVED"; fi
check "the buyer's signature in the arbiter's slot: those facts say the arbiter signed, and the compiler" "PROVED" "$told"
settle tx "$WORK/E1.json" "$WORK/F1.json" "$SELLER" "$NOW" tag=self "rule=@$LOCK/rule.hex" \
  "proof=@$WORK/asarbiter/proof.raw.hex" "key=$FEEKEY" "sign=-,-,$BUYERKEY" > "$WORK/asarbiter.json"
check "the buyer's signature in the arbiter's slot, with that proof: node" "400" "$(post $N1 "$WORK/asarbiter.json")"
check "refused before the proof was looked at: the base cost alone" "yes" "$(said "false,10000")"
echo "      node said: $(why)"

spent "sign=$BUYERKEY,-,-" "value=$((V1 - 1))" > "$WORK/other.json"
spent "sign=$BUYERKEY,-,-" "over=@$WORK/other.json" > "$WORK/replayed.json"
check "the buyer's signature of another transaction: node" "400" "$(post $N1 "$WORK/replayed.json")"
check "refused before the proof was looked at: the base cost alone" "yes" "$(said "false,10000")"
check "after every refusal, E1 is still unspent" "200" "$(unspent $N1 "$E1" /dev/null)"

say "5. released by the buyer"
PAID1=$(txfield "$WORK/released.json" "['outputs'][0]['boxId']")
echo "sent to node 2, which does not mine:"
accepted released "$E1" "$PAID1" $N2
reached $N3 "${BLOCK_released:-0}"
check "node 3 holds the payment as well" "200" "$(unspent $N3 "$PAID1" /dev/null)"
paid "released" "$PAID1" "$V1" "$SELLER" "$E1"

say "6. released by the arbiter"
NOW=$(height $N2)
allowed arbitrated "$WORK/E2.json" "$WORK/F2.json" "$SELLER" "$NOW" "-,-,$ARBITERKEY"
PAID2=$(txfield "$WORK/arbitrated.json" "['outputs'][0]['boxId']")
accepted arbitrated "$E2" "$PAID2" $N2
paid "released by the arbiter" "$PAID2" "$V2" "$SELLER" "$E2"

say "7. refunded by the seller"
NOW=$(height $N2)
allowed refunded "$WORK/E3.json" "$WORK/F3.json" "$BUYER" "$NOW" "-,$SELLERKEY,-"
PAID3=$(txfield "$WORK/refunded.json" "['outputs'][0]['boxId']")
accepted refunded "$E3" "$PAID3" $N2
paid "refunded by the seller" "$PAID3" "$V3" "$BUYER" "$E3"

say "8. under version 5, refunded by the arbiter: signature and proof beside the transaction"
NOW=$(height $N2)
allowed fifth "$WORK/E5.json" "$WORK/F5.json" "$BUYER" "$NOW" "-,-,$ARBITERKEY"
py "t=d['transaction']; print('the input carries', len(t['inputs'][0]['spendingProof']['proofBytes'])//2, 'bytes, a digest; beside the transaction:', [len(p)//2 for p in d['proofs']], 'bytes: two empty slots, one of 90, and the proof')" < "$WORK/fifth.json"
settle tx "$WORK/E5.json" "$WORK/F5.json" "$BUYER" "$NOW" tag=self "rule=@$LOCK/rule.hex" \
  "proof=@$WORK/fifth/proof.raw.hex" "key=$FEEKEY" > "$WORK/fifth-unsigned.json"
check "version 5 unsigned, node" "400" "$(post $N1 "$WORK/fifth-unsigned.json")"
echo "      node said: $(why)"
PAID5=$(txfield "$WORK/fifth.json" "['outputs'][0]['boxId']")
accepted fifth "$E5" "$PAID5" $N2
reached $N3 "${BLOCK_fifth:-0}"
check "node 3 holds the payment as well" "200" "$(unspent $N3 "$PAID5" /dev/null)"
paid "refunded by the arbiter" "$PAID5" "$V5" "$BUYER" "$E5"
sleep 20
AFTER=$(height $N1)
check "the chain goes on after that block's proofs section" "yes" "$([ "$AFTER" -gt "${BLOCK_fifth:-0}" ] && echo yes || echo "no: node 1 is still at $AFTER")"

say "9. at the timeout, the buyer takes E4 back"
echo "node 2 is at $(height $N2); waiting for it to reach $SOON"
wait_height $N2 "$SOON"
PAID4=$(txfield "$WORK/reclaimed.json" "['outputs'][0]['boxId']")
echo "the transaction refused in step 2, unchanged:"
accepted reclaimed "$E4" "$PAID4" $N2
check "the block it is in is not before the timeout" "yes" "$([ "${BLOCK_reclaimed:-0}" -ge "$SOON" ] && echo yes || echo "no: ${BLOCK_reclaimed:-?}")"
paid "taken back" "$PAID4" "$V4" "$BUYER" "$E4"

say "10. the three nodes"
TOP=${BLOCK_reclaimed:-0}
for i in $(seq 1 120); do [ "$(height $N2)" -ge "$TOP" ] && [ "$(height $N3)" -ge "$TOP" ] && break; sleep 1; done
for N in 1 2 3; do
  curl -sS -m 10 "http://127.0.0.1:$((9051 + N))/info" \
    | py "print('node$N: full height', d.get('fullHeight'), 'best full block', str(d.get('bestFullHeaderId'))[:16])"
done
for h in ${BLOCK_released:-0} ${BLOCK_arbitrated:-0} ${BLOCK_refunded:-0} ${BLOCK_fifth:-0} $TOP; do
  ONE=$(curl -sS -m 10 "$N1/blocks/at/$h" | py "print(d[0])")
  check "nodes 2 and 3 have node 1's block at $h" "$ONE $ONE" \
    "$(curl -sS -m 10 "$N2/blocks/at/$h" | py "print(d[0])") $(curl -sS -m 10 "$N3/blocks/at/$h" | py "print(d[0])")"
done

say "SUMMARY"
echo "blocks: released ${BLOCK_released:-?}, by the arbiter ${BLOCK_arbitrated:-?}, refunded ${BLOCK_refunded:-?}, version 5 ${BLOCK_fifth:-?}, taken back ${BLOCK_reclaimed:-?} (timeout $SOON)"
echo "checks that did not match: $FAILED"
exit "$FAILED"
