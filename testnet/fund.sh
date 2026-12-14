#!/bin/bash
# Sourced by spend.sh and spend-v2.sh, which set API and KEY before they call it.
#
#   fund <address>    pay 10 ERG to it, and print the transaction's id or the
#                     node's refusal as it came
#
# The payment spends one matured miner's reward, named by its box. The wallet's own
# `payment/send` chooses the inputs itself, and it adds the smallest boxes it holds
# until there are three (`ReplaceCompactCollectBoxSelector`, its fourth step). After
# one payment the smallest box a wallet holds is its own change, under its public
# key, and on a chain with rule 312 on and no contract height an input like that is
# refused (DIVERGENCE.md rows 61 and 72). So on such a chain a wallet's first payment
# goes through and its second does not, which is how docs/testnet-run.md section 9.5
# met it. A reward's script is on the rule's short list at every height.
#
# The testnet has named a contract height since (row 77), and a wallet there pays as
# a wallet does. This way of funding stays because it is right on either kind of chain.
#
# A reward can be spent 720 blocks after the block that made it (`minerRewardDelay`).
REWARD_DELAY=${REWARD_DELAY:-720}

fund() {
  local box raw
  box=$(curl -sS -m 20 \
    "$API/wallet/boxes/unspent?minConfirmations=$REWARD_DELAY&minInclusionHeight=0" \
    -H "api_key: $KEY" | python3 -c "
import sys, json
try:
    held = [b for b in json.load(sys.stdin) if not b['box']['ergoTree'].startswith('0008cd')]
    held = [b for b in held if b['box']['value'] > 10001000000]
    print(min(held, key=lambda b: b['inclusionHeight'])['box']['boxId'] if held else '')
except Exception:
    print('')")
  [ -n "$box" ] || { echo "error: the wallet holds no matured reward"; return; }
  raw=$(curl -sS -m 10 "$API/utxo/byIdBinary/$box" | python3 -c "
import sys, json
try: print(json.load(sys.stdin)['bytes'])
except Exception: print('')")
  [ -n "$raw" ] || { echo "error: reward box $box is not in the UTXO set"; return; }
  curl -sS -m 30 -X POST "$API/wallet/transaction/send" \
    -H "Content-Type: application/json" -H "api_key: $KEY" \
    -d "{\"requests\":[{\"address\":\"$1\",\"value\":10000000000}],\"fee\":1000000,\"inputsRaw\":[\"$raw\"],\"dataInputsRaw\":[]}" \
    | tr -d '"' | tr -d ' \n'
}
