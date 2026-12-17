#!/usr/bin/env bash
# Build the artefacts of a Modulus release and write a manifest describing them.
#
#   bin/build-release.sh [path-to-zkfol-checkout]
#
# Produces, in release/:
#   modulus-node-<version>.jar      the node
#   libzkfol_zinc_plus.so           the predicate verifier
#   SHA256SUMS                      checksums of both
#   MANIFEST.txt                    what they are and what built them
#   THIRD-PARTY-NOTICES.md          licences of everything linked into the library
#
# The version comes from the git tag, through sbt-dynver. Run this on a tagged,
# clean commit or the jar will be named `<something>-SNAPSHOT` and should not be
# handed to anyone.
#
# The verifier library is not byte reproducible: measured, twice, same toolchain
# and `--locked`, differing in `.strtab`. The jar's reproducibility is unmeasured.
# So the checksums identify the artefacts published with this manifest and nothing
# wider. What pins the consensus rules is the verifier id and the zkFOL commit,
# both recorded below.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
ZKFOL="${1:-${ZKFOL_SRC:-../zkFOL}}"
OUT="$HERE/release"
cd "$HERE"

[ -z "$(git status --porcelain)" ] || {
  echo "working tree is dirty; a release has to be built from a commit that exists" >&2
  exit 1
}

VERSION=$(git describe --tags --exact-match 2>/dev/null | sed 's/^v//') || {
  echo "HEAD is not tagged; tag it first, the version comes from the tag" >&2
  exit 1
}

rm -rf "$OUT"; mkdir -p "$OUT"

echo "==> verifier"
VERIFIER_LOG=$(bash "$HERE/bin/build-verifier.sh" "$ZKFOL")
echo "$VERIFIER_LOG"

echo
echo "==> node"
# env8.sh takes the first JDK that is present; the project sets -release 8, so
# the class files are Java 8 whichever one that is. Its output is not swallowed:
# a release should record which JDK built the artefact, and a missing toolchain
# should say so here rather than surface as an opaque assembly failure.
source "$HERE/env8.sh" || true
command -v java >/dev/null || { echo "no java on PATH after env8.sh" >&2; exit 1; }
command -v sbt  >/dev/null || { echo "no sbt on PATH after env8.sh" >&2; exit 1; }
sbt -batch "++2.12.20" assembly > "$OUT/assembly.log" 2>&1 || {
  echo "assembly failed; see $OUT/assembly.log" >&2
  exit 1
}
JAR=$(ls -t "$HERE"/target/scala-2.12/modulus-node-*.jar | head -1)

cp "$JAR" "$OUT/"
cp "$HERE/native/libzkfol_zinc_plus.so" "$OUT/"
python3 "$HERE/bin/third-party-notices.py" "$ZKFOL" "$OUT/THIRD-PARTY-NOTICES.md"
( cd "$OUT" && sha256sum "$(basename "$JAR")" libzkfol_zinc_plus.so > SHA256SUMS )

{
  echo "Modulus node, version $VERSION"
  echo
  echo "node commit    : $(git rev-parse HEAD)"
  echo "node tag       : $(git describe --tags --exact-match)"
  echo "built          : $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "scala          : 2.12.20"
  # grep away the JAVA_TOOL_OPTIONS banner this environment prepends
  echo "jdk            : $(java -version 2>&1 | grep -v "^Picked up" | head -1)"
  echo "sbt            : $(grep sbt.version project/build.properties | cut -d= -f2)"
  echo
  echo "$VERIFIER_LOG" | grep -E "^(zkFOL|toolchain|cargo|sha256|size|id) " || true
  echo
  echo "network        : testnet, address prefix 48"
  echo "verifier id must equal chain.predicateVerifierId in the network config:"
  grep -n "predicateVerifierId" src/main/resources/testnet.conf | sed 's/^/  /'
  echo
  echo "checksums"
  sed 's/^/  /' "$OUT/SHA256SUMS"
  echo
  echo "The verifier library is not byte reproducible, measured; the jar's"
  echo "reproducibility is unmeasured. These checksums identify these artefacts,"
  echo "not the source. The verifier id and the zkFOL commit are what pin the"
  echo "rules a node enforces."
} > "$OUT/MANIFEST.txt"

rm -f "$OUT/assembly.log"
echo
cat "$OUT/MANIFEST.txt"
