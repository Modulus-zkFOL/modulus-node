#!/bin/bash
# Stop devnet nodes by pid file only. Never pattern-matches, so it cannot kill its own shell.
BASE="${1:-/home/user/devnet}"
for p in "$BASE"/node*.pid; do
  [ -f "$p" ] || continue
  pid=$(cat "$p")
  if kill -0 "$pid" 2>/dev/null; then kill "$pid"; echo "stopped $(basename "$p" .pid) pid $pid"; fi
  rm -f "$p"
done
