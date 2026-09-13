#!/bin/bash
# Generate the three Modulus devnet node configs.
# usage: make-configs.sh [base-dir]   (default /home/user/devnet)
set -e
BASE="${1:-/home/user/devnet}"
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$BASE"
for N in 1 2 3; do
  P2P=$((9020 + N)); API=$((9051 + N))
  if [ "$N" = "1" ]; then MINING=true; OFFLINE=true; PEERS=""
  else MINING=false; OFFLINE=false; PEERS='"127.0.0.1:9021"'; fi
  sed -e "s|__BASE__|$BASE|g" -e "s|__N__|$N|g" -e "s|__P2P__|$P2P|g" \
      -e "s|__API__|$API|g" -e "s|__MINING__|$MINING|g" \
      -e "s|__OFFLINE__|$OFFLINE|g" -e "s|__PEERS__|$PEERS|g" \
      "$HERE/node.conf.template" > "$BASE/node$N.conf"
  echo "wrote $BASE/node$N.conf  (p2p $P2P, api $API, mining $MINING)"
done
