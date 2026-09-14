#!/usr/bin/env bash
# Build the zkFOL predicate verifier and put it where the node and the image
# expect it, at native/libzkfol_zinc_plus.so.
#
# Which verifier a node runs is consensus. Two operators whose libraries differ
# answer some spend differently, and that is a chain split, so this exists to make
# the build a recipe rather than a favour someone did you. It prints the id the
# library reports and the SHA-256 of the bytes; both go in the release notes, and
# an operator who gets a different id from the one in the network's config has a
# node that will refuse every predicate spend rather than disagree quietly.
#
#   bin/build-verifier.sh [path-to-zkfol-checkout]
#
# The compiler is pinned by native/zkfol_zinc_plus/rust-toolchain.toml inside the
# zkFOL tree, currently 1.91.0, and rustup honours it. Do not override it: the
# default toolchain on a machine is not the one that built the measurements or the
# released library.
set -euo pipefail

ZKFOL="${1:-${ZKFOL_SRC:-../zkFOL}}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
CRATE="$ZKFOL/native/zkfol_zinc_plus"

[ -d "$CRATE" ] || {
  echo "no zkFOL crate at $CRATE" >&2
  echo "pass a checkout: bin/build-verifier.sh /path/to/zkFOL" >&2
  exit 1
}

echo "zkFOL      : $(cd "$ZKFOL" && git rev-parse HEAD 2>/dev/null || echo 'not a git checkout')"
echo "toolchain  : $(cd "$CRATE" && rustc --version)"
echo "cargo      : $(cd "$CRATE" && cargo --version)"
echo

# --locked so the lockfile decides the dependency versions rather than whatever
# resolves today. Without it two builds a week apart are two different libraries.
(cd "$CRATE" && cargo build --release --locked)

mkdir -p "$HERE/native"
cp "$CRATE/target/release/libzkfol_zinc_plus.so" "$HERE/native/libzkfol_zinc_plus.so"

echo
echo "library    : $HERE/native/libzkfol_zinc_plus.so"
echo "sha256     : $(sha256sum "$HERE/native/libzkfol_zinc_plus.so" | cut -d' ' -f1)"
echo "size       : $(stat -c%s "$HERE/native/libzkfol_zinc_plus.so") bytes"

# What that sha256 is and is not. It identifies the file, so an operator handed a
# published library can check they got the bytes that were published. It does not
# identify the source: two builds of the same commit with the same toolchain and
# the same lockfile differ, measured here, in .strtab and so in the build id.
# Rust's release profile is not byte reproducible at the default codegen-units.
# So do not read a differing sha256 as a differing verifier. What pins the rules
# is the id below and the zkFOL commit above; the sha256 pins one build of them.

# Ask the library what it calls itself rather than assuming. This is the string
# that has to match `predicateVerifierId` in the network's config.
ID=$(python3 - "$HERE/native/libzkfol_zinc_plus.so" <<'PY'
import ctypes, sys
lib = ctypes.CDLL(sys.argv[1])
lib.zkfol_verifier_id.restype = ctypes.c_char_p
print(lib.zkfol_verifier_id().decode())
PY
)
echo "id         : zkfol-native:$ID"
echo
echo "The network config must name that id in chain.predicateVerifierId."
