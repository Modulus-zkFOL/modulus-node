#!/bin/bash
# Generate three Modulus testnet node configs for one machine.
# usage: make-configs.sh [base-dir] [node-count]   (default /home/user/testnet, 3)
set -e
BASE="${1:-/home/user/testnet}"
COUNT="${2:-3}"
# Miner threads on the mining node. One core is left for the node itself.
MINERS="${3:-$(( $(nproc) > 1 ? $(nproc) - 1 : 1 ))}"
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$BASE"
for N in $(seq 1 "$COUNT"); do
  P2P=$((9030 + N)); API=$((9061 + N))
  if [ "$N" = "1" ]; then MINING=true; OFFLINE=true; PEERS=""
  else MINING=false; OFFLINE=false; PEERS='"127.0.0.1:9031"'; fi
  sed -e "s|__BASE__|$BASE|g" -e "s|__N__|$N|g" -e "s|__P2P__|$P2P|g" \
      -e "s|__API__|$API|g" -e "s|__MINING__|$MINING|g" -e "s|__MINERS__|$MINERS|g" \
      -e "s|__OFFLINE__|$OFFLINE|g" -e "s|__PEERS__|$PEERS|g" \
      "$HERE/node.conf.template" > "$BASE/node$N.conf"
  echo "wrote $BASE/node$N.conf  (p2p $P2P, api $API, mining $MINING, miner threads $MINERS)"
done
