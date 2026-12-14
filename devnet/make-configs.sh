#!/bin/bash
# Generate the three Modulus devnet node configs.
# usage: make-configs.sh [base-dir]   (default /home/user/devnet)
#
# Environment, all optional:
#   VERIFIER_ID      chain.predicateVerifierId. Default "unchecked", which the stub
#                    flow of e2e.sh needs. A run with the zkFOL library names its id.
#   CONTRACTS_FROM   chain.contractsFromHeight: the height contract boxes are read
#                    from. Unset writes no line, so no node reads one.
#   CONTRACTS_NODES  which nodes are told that height. Default "1 2": node 3 is left
#                    out, to show what a node that was not told does with the first
#                    block that spends a contract box.
#   PREDICATE_ONLY_FROM  chain.predicateOnlyFromHeight, for every node: rule 312 on
#                    from that height, as the testnet has it from 1. Unset writes no
#                    line and the rule is off.
set -e
BASE="${1:-/home/user/devnet}"
HERE="$(cd "$(dirname "$0")" && pwd)"
VERIFIER_ID="${VERIFIER_ID:-unchecked}"
CONTRACTS_NODES="${CONTRACTS_NODES:-1 2}"
mkdir -p "$BASE"
for N in 1 2 3; do
  P2P=$((9020 + N)); API=$((9051 + N))
  if [ "$N" = "1" ]; then MINING=true; OFFLINE=true; PEERS=""
  else MINING=false; OFFLINE=false; PEERS='"127.0.0.1:9021"'; fi
  PREDICATE_ONLY="# predicateOnlyFromHeight is not set: rule 312 is off"
  [ -z "${PREDICATE_ONLY_FROM:-}" ] || PREDICATE_ONLY="predicateOnlyFromHeight = $PREDICATE_ONLY_FROM"
  CONTRACTS="# contractsFromHeight is not set on this node"
  if [ -n "${CONTRACTS_FROM:-}" ]; then
    for TOLD in $CONTRACTS_NODES; do
      [ "$TOLD" = "$N" ] && CONTRACTS="contractsFromHeight = $CONTRACTS_FROM"
    done
  fi
  sed -e "s|__BASE__|$BASE|g" -e "s|__N__|$N|g" -e "s|__P2P__|$P2P|g" \
      -e "s|__API__|$API|g" -e "s|__MINING__|$MINING|g" \
      -e "s|__OFFLINE__|$OFFLINE|g" -e "s|__PEERS__|$PEERS|g" \
      -e "s|__VERIFIER__|$VERIFIER_ID|g" -e "s|__CONTRACTS__|$CONTRACTS|g" \
      -e "s|__PREDICATE_ONLY__|$PREDICATE_ONLY|g" \
      "$HERE/node.conf.template" > "$BASE/node$N.conf"
  echo "wrote $BASE/node$N.conf  (p2p $P2P, api $API, mining $MINING, $CONTRACTS, $PREDICATE_ONLY)"
done
