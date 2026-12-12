#!/bin/bash
# A box only its key moves, on a devnet with rule 312 on: DIVERGENCE row 73.
#
#   lock    two boxes under the contract of devnet/owned.exs, for a key made here:
#           one of proposition version 4 and one of version 5
#   refuse  while the first is unspent: unsigned; signed by another key; signed by
#           its key for another transaction; signed, and one nanoERG short
#   spend   signed by its key. Then the second, with signature and proof beside
#           the transaction, and the chain watched for the block after
#
# usage: signed-e2e.sh [base-dir]
#
# Needs what ownership-e2e.sh needs, with the zkFOL checkout on a branch that has the
# signature facts. Every node may be told the contract height: CONTRACTS_NODES="1 2 3".
#
# Every line that starts "CHECK" is an expectation and what was seen. The exit code
# is the number of those that did not match.
set -u
# The helpers of the vesting run, and none of its steps.
source <(sed '/^say "0. the contract"/,$d' "$(cd "$(dirname "$0")" && pwd)/vesting-e2e.sh")
HELD=1000000000

said() { grep -q "$1" "$WORK/reply" && echo yes || echo no; }
# The compiler at a set of facts. Prints its one line; exit 1 means no derivation.
proving() {
  ( cd "$ZKFOL" && KEY=$OWNERID OUT="$2" FACTS="$1" MIX_ENV=test mix run "$HERE/owned.exs" 2>&1 \
      | grep -v "^Picked up" | tail -1
    exit "${PIPESTATUS[0]}" )
}
# own <facts|tx> <box file> <fee box file> <height> [options]
own() {
  local mode="$1" box="$2" fee="$3" at="$4"; shift 4
  mtx own "$mode" "@$box" "@$fee" "$PAYEE" "$at" "@$LOCK/descriptor.hex" "$@"
}

# Node 3 validates too, and runs as far behind node 1 as node 2 does: wait for it
# to reach a block before asking it what that block made.
reached() { for i in $(seq 1 180); do [ "$(height "$1")" -ge "$2" ] 2>/dev/null && break; sleep 1; done; }

say "0. the keys and the contract"
PAYEE=$(curl -sS -m 10 "$N1/wallet/addresses" -H "$KEY" | py "print(d[0])")
read -r OWNERKEY OWNERADDR <<< "$(mtx keygen)"
read -r STRANGERKEY STRANGERADDR <<< "$(mtx keygen)"
read -r FEEKEY FEEADDR <<< "$(mtx keygen)"
OWNERID=$(mtx scripthash "$OWNERADDR")
( cd "$ZKFOL" && KEY=$OWNERID OUT="$LOCK" MIX_ENV=test mix run "$HERE/owned.exs" 2>&1 | grep -v "^Picked up" | tail -1 )
COMMITMENT=$(cat "$LOCK/commitment.hex")
ADDRESS=$(mtx address "$COMMITMENT" 32 4)
ADDRESS5=$(mtx address "$COMMITMENT" 32 5)
echo "rule 312      : $(grep -o 'predicateOnlyFromHeight[^"]*' "$BASE/node1.conf" | head -1)"
echo "contracts     : $(for N in 1 2 3; do grep -o 'contractsFromHeight[^"]*' "$BASE/node$N.conf" | head -1 | tr '\n' ';'; done)"
echo "the owner     : $OWNERADDR"
echo "known by      : $OWNERID"
echo "descriptor    : $(cat "$LOCK/descriptor.hex")"
echo "the contract  : $ADDRESS   (version 4)"
echo "                $ADDRESS5   (version 5)"
check "the descriptor's last entry is SIGNED and the owner's key id" "20$OWNERID" "$(tail -c 66 "$LOCK/descriptor.hex")"

say "1. fund, from the miner's reward"
pay() { echo "{\"address\":\"$1\",\"value\":$2}"; }
REQUEST="[$(pay "$ADDRESS" $HELD),$(pay "$ADDRESS5" $HELD),$(pay "$FEEADDR" $FEEBOX),$(pay "$FEEADDR" $FEEBOX)]"
FUNDING=$(curl -sS -m 60 -X POST "$N1/wallet/payment/send" -H "Content-Type: application/json" -H "$KEY" -d "$REQUEST" | tr -d '" \n')
echo "funding transaction: $FUNDING"
for i in $(seq 1 30); do
  curl -sS -m 10 "$N1/transactions/unconfirmed/byTransactionId/$FUNDING" > "$WORK/funding.json" 2>/dev/null
  grep -q '"outputs"' "$WORK/funding.json" && break; sleep 1
done
grep -q '"outputs"' "$WORK/funding.json" || { echo "FAIL: funding not seen: $FUNDING"; exit 99; }
ids() { py "print(' '.join(o['boxId'] for o in d['outputs'] if o['value']==$1 and o['ergoTree'].startswith('$2')))" < "$WORK/funding.json"; }
O=$(ids $HELD 0822bc04); O5=$(ids $HELD 0822bc05)
read -r F1 F2 <<< "$(ids $FEEBOX 0008cd)"
until [ "$(unspent $N2 "$O" "$WORK/O.json")" = "200" ]; do sleep 1; done
for b in O5 F1 F2; do unspent $N1 "${!b}" "$WORK/$b.json" > /dev/null; done
echo "O   $O  $(field "$WORK/O.json" "['value']") nanoERG  $(field "$WORK/O.json" "['ergoTree']" | cut -c1-8)..."
echo "O5  $O5  $(field "$WORK/O5.json" "['value']") nanoERG  $(field "$WORK/O5.json" "['ergoTree']" | cut -c1-8)..."

say "2. the spend its owner signs"
NOW=$(height $N2)
own facts "$WORK/O.json" "$WORK/F1.json" "$NOW" "sign=$OWNERKEY" > "$WORK/signed.facts"
echo "the facts, a signature among them: $(cat "$WORK/signed.facts")"
proving "$(cat "$WORK/signed.facts")" "$WORK/signed" || { echo "FAIL: no proof"; exit 99; }
spent() { own tx "$WORK/O.json" "$WORK/F1.json" "$NOW" "rule=@$LOCK/rule.hex" "proof=@$WORK/signed/proof.raw.hex" "key=$FEEKEY" "$@"; }
spent "sign=$OWNERKEY" > "$WORK/signed.json"
echo "signed: transaction of $(txfield "$WORK/signed.json" "['size']") bytes"

say "3. what it is refused for, while the box is unspent"
UNSIGNED=$(own facts "$WORK/O.json" "$WORK/F1.json" "$NOW")
echo "unsigned, the facts are: $UNSIGNED"
if told=$(proving "$UNSIGNED" "$WORK/refused"); then told="PROVED"; fi
check "unsigned, compiler" "no derivation" "$(underivable "$told")"
spent > "$WORK/unsigned.json"
check "unsigned, carrying the signed spend's proof, node" "400" "$(post $N1 "$WORK/unsigned.json")"
echo "      node said: $(why)"

check "signed by another key, the facts are the same: they do not say who" "$(cat "$WORK/signed.facts")" \
  "$(own facts "$WORK/O.json" "$WORK/F1.json" "$NOW" "sign=$STRANGERKEY")"
spent "sign=$STRANGERKEY" > "$WORK/stranger.json"
check "signed by another key, node" "400" "$(post $N1 "$WORK/stranger.json")"
check "refused before the proof was looked at: the base cost alone" "yes" "$(said "false,10000")"
echo "      node said: $(why)"

spent "sign=$OWNERKEY" "value=$((HELD - 1))" > "$WORK/other.json"
spent "sign=$OWNERKEY" "over=@$WORK/other.json" > "$WORK/replayed.json"
check "signed by its key, for another transaction: node" "400" "$(post $N1 "$WORK/replayed.json")"
check "refused before the proof was looked at: the base cost alone" "yes" "$(said "false,10000")"
echo "      node said: $(why)"

SHORT=$(own facts "$WORK/O.json" "$WORK/F1.json" "$NOW" "sign=$OWNERKEY" "value=$((HELD - 1))")
if told=$(proving "$SHORT" "$WORK/refused"); then told="PROVED"; fi
check "signed, and one nanoERG short: compiler" "no derivation" "$(underivable "$told")"
check "signed, and one nanoERG short: node" "400" "$(post $N1 "$WORK/other.json")"
echo "      node said: $(why)"
check "after every refusal, the box is still unspent" "200" "$(unspent $N1 "$O" /dev/null)"

say "4. signed by its key"
MOVED=$(txfield "$WORK/signed.json" "['outputs'][0]['boxId']")
echo "sent to node 2, which does not mine:"
accepted signed "$O" "$MOVED" $N2
reached $N3 "${BLOCK_signed:-0}"
check "node 3 holds the box it made as well" "200" "$(unspent $N3 "$MOVED" /dev/null)"
unspent $N1 "$MOVED" "$WORK/moved.json" > /dev/null
check "the whole value moved" "$HELD" "$(field "$WORK/moved.json" "['value']")"

say "5. the same contract under version 5: signature and proof beside the transaction"
NOW=$(height $N2)
own facts "$WORK/O5.json" "$WORK/F2.json" "$NOW" "sign=$OWNERKEY" > "$WORK/fifth.facts"
proving "$(cat "$WORK/fifth.facts")" "$WORK/fifth" || { echo "FAIL: no proof"; exit 99; }
beside() { own tx "$WORK/O5.json" "$WORK/F2.json" "$NOW" "rule=@$LOCK/rule.hex" "proof=@$WORK/fifth/proof.raw.hex" "key=$FEEKEY" "$@"; }
beside "sign=$OWNERKEY" > "$WORK/fifth.json"
py "t=d['transaction']; print('the input carries', len(t['inputs'][0]['spendingProof']['proofBytes'])//2, 'bytes, a digest; beside the transaction:', [len(p)//2 for p in d['proofs']], 'bytes, which is a slot of 90 and the proof')" < "$WORK/fifth.json"
beside > "$WORK/fifth-unsigned.json"
check "version 5 unsigned, node" "400" "$(post $N1 "$WORK/fifth-unsigned.json")"
echo "      node said: $(why)"
beside "sign=$STRANGERKEY" > "$WORK/fifth-stranger.json"
check "version 5 signed by another key, node" "400" "$(post $N1 "$WORK/fifth-stranger.json")"
MOVED5=$(txfield "$WORK/fifth.json" "['outputs'][0]['boxId']")
echo "sent to node 2:"
accepted fifth "$O5" "$MOVED5" $N2
reached $N3 "${BLOCK_fifth:-0}"
check "node 3 holds the box it made as well" "200" "$(unspent $N3 "$MOVED5" /dev/null)"
sleep 20
AFTER=$(height $N1)
check "the chain goes on after that block's proofs section" "yes" "$([ "$AFTER" -gt "${BLOCK_fifth:-0}" ] && echo yes || echo "no: node 1 is still at $AFTER")"

say "6. the three nodes"
TOP=${BLOCK_fifth:-0}
for i in $(seq 1 120); do [ "$(height $N2)" -ge "$TOP" ] && [ "$(height $N3)" -ge "$TOP" ] && break; sleep 1; done
for N in 1 2 3; do
  curl -sS -m 10 "http://127.0.0.1:$((9051 + N))/info" \
    | py "print('node$N: full height', d.get('fullHeight'), 'best full block', str(d.get('bestFullHeaderId'))[:16])"
done
for h in ${BLOCK_signed:-0} $TOP; do
  ONE=$(curl -sS -m 10 "$N1/blocks/at/$h" | py "print(d[0])")
  check "nodes 2 and 3 have node 1's block at $h" "$ONE $ONE" \
    "$(curl -sS -m 10 "$N2/blocks/at/$h" | py "print(d[0])") $(curl -sS -m 10 "$N3/blocks/at/$h" | py "print(d[0])")"
done

say "SUMMARY"
echo "blocks: signed ${BLOCK_signed:-?}, version 5 ${BLOCK_fifth:-?}"
echo "checks that did not match: $FAILED"
exit "$FAILED"
