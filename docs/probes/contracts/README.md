# Probes behind docs/contracts-design.md

Run from a zkFOL checkout at `1f710154` (the testnet line), after `mix deps.get`
and `MIX_ENV=test mix compile`. `OUT` is any empty directory; the scripts write
statements, proofs and context vectors there.

```sh
export OUT=/some/empty/dir
LIB=native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so

MIX_ENV=test mix run e1.exs        # an unread public column, and a read one
python3 verify.py $LIB $OUT        # every cell of both is bound by the verifier

MIX_ENV=test mix run vest.exs      # narrow vesting rule, 32-bit guards, sizes
MIX_ENV=test mix run vest2.exs     # one-branch rule, 30 facts; rule bytes across spends
python3 node_sim.py $LIB $OUT      # the node's part: assemble the statement, verify, replay
MIX_ENV=test mix run forge.exs     # a prover that changes one context column (needs vest_rule.exs in $OUT)
MIX_ENV=test mix run forge2.exs    # presence set to 0 makes the rule vacuous
MIX_ENV=test mix run hop.exs       # the testnet hop statement, columns zeroed one at a time
MIX_ENV=test mix run vest3.exs     # the rule of section 8: both branches, sizes, forgery sweep
```

`forge.exs` and `forge2.exs` load `vest_rule.exs` from `$OUT`; copy it there first.
`verify.py` and `node_sim.py` call `zkfol_verify` through the C ABI with ctypes
and need nothing from the BEAM.

## Phase 2: do the tests have teeth

`mutants.py` puts one fault at a time into `ContextFacts.scala` and
`ContextDescriptor.scala` (a byte order, a bound, a type check, a refusal),
runs the two contract specs against each, and reports which properties
noticed. It needs only the node tree, sbt and a JDK:

```sh
. ./env8.sh
python3 docs/probes/contracts/mutants.py          # all 36, about a minute each
python3 docs/probes/contracts/mutants.py F19      # the script-spelling fault alone
```

A line reading `SURVIVED` is a fault no property caught. When the code it
edits changes, a line reading `SKIPPED` means the fault no longer applies as
written and wants rewriting, not deleting.

## Phase 3: the node's part, from the compiler's vectors

`contract_vectors.py` reads the file `analysis/contract_vectors.exs` writes in
the zkFOL repository (branch `claude/contract-spend`), and for each spend does
what a node will: recompute the commitment from the rule and the descriptor,
assemble the statement from the rule and the facts, inflate the proof and call
`zkfol_verify` through the C ABI. Then it moves every fact by one, one at a
time, and replays each proof against the other spends' facts.

```sh
# in the zkFOL checkout
MIX_ENV=test VECTORS=/some/dir/contract-vectors.txt mix run analysis/contract_vectors.exs
# anywhere
python3 contract_vectors.py $LIB /some/dir/contract-vectors.txt
```

The same file is checked in as
`ergo-core/src/test/resources/modulus/contract-vectors.txt`, and
`ContractVectorsSpec` does these checks through the node's own code. Regenerate
it with the command above when the compiler's emission changes; it came out
byte for byte the same on two runs.

## Phase 4: faults in the validation path, and a crafted statement

`mutants.py` now carries the phase 4 faults as well: S for
`ContractStatement.scala`, I for `ModulusInterpreter.scala`, P for
`PredicateProposition.scala`, M for `MempoolProof.scala`. They run against the
contract specs, with the real-proof properties included when `ZKFOL_LIBRARY`
names the zkFOL shared object.

```sh
. ./env8.sh
ZKFOL_LIBRARY=$LIB python3 docs/probes/contracts/mutants.py S I P M
```

`statement_shapes.py` hands the verifier library statements whose headers ask
for more than they carry, each in a child process. It exits 1 if any case took
the process down, which at zkFOL `1f71015` four of sixteen do. See
`docs/verifier-boundary.md` section 6.1.

```sh
python3 docs/probes/contracts/statement_shapes.py $LIB
```

## Phase 5: the header a script context holds

`HeaderId.scala` reads header JSON as a node serves it and prints, for each, the
header's id and the id it has once `Header.toSigma` has turned it into the
header a script context holds. They differ for a header that commits to a
proofs section, which is `DIVERGENCE.md` row 70 and the reason a chain stops
after such a block. Compile it against the node's jar, as `devnet/ModulusTx.scala`
is compiled:

```sh
java -cp "$SCALAC:$SCALALIB:$SCALAREFL" scala.tools.nsc.Main -classpath "$JAR" -d /some/dir \
  docs/probes/contracts/HeaderId.scala
curl -sS http://127.0.0.1:9052/blocks/<header id>/header > header.json
java -cp "/some/dir:$JAR" HeaderId header.json
```

The devnet run itself is `devnet/vesting-e2e.sh`, described in
`docs/contracts-devnet-run.md`.

## After phase 5: the fix for the header, on its own branch

`mutants.py` carries group H, three faults in `Header.toSigma`, the first of
them the line as upstream has it. They run against `ProofsHeaderContextSpec`
alone and need no library:

```sh
python3 docs/probes/contracts/mutants.py H
```

`restart-after-proofs-block.sh` takes a devnet that `devnet/vesting-e2e.sh` ran
in to its end, which on a tree without the fix is a devnet stopped at its first
proofs block, and restarts it on a jar that has the fix: node 1 first, with
node 2 still on the old jar to see what a node without the fix does with the
next block, then node 2 from nothing. It spends the version 5 box the stopped
run left, for a second proofs block, and prints both proofs headers through
`HeaderId` on each jar.

```sh
export ZKFOL=/home/user/zkfol ZKFOL_LIBRARY=$LIB PROBE=/some/dir   # where HeaderId was compiled
bash docs/probes/contracts/restart-after-proofs-block.sh $BASE $FIXED_JAR $UNFIXED_JAR
```

## Phase 6 (a): a public key under rule 312

`mutants.py` carries group K: fourteen faults in `PublicKeyProposition`, in
where rule 312 asks it and in the setting it is read from. They run against
`PublicKeyInputSpec` alone and need no library:

```sh
python3 docs/probes/contracts/mutants.py K
```

The devnet run is `devnet/ownership-e2e.sh`, on configs made with
`PREDICATE_ONLY_FROM=1`, described in `docs/contracts-devnet-run.md` section 13.

## Phase 6 (b): who signed

`mutants.py` carries group N: twenty-one faults in `ContractSignatures`, in
where `ModulusInterpreter` checks a slot, in how `ContextFacts` answers a
signature entry and in the two descriptor kinds. They run against
`ContractSignatureSpec` and `ContextDescriptorSpec` and need no library:

```sh
python3 docs/probes/contracts/mutants.py N
```

The vectors `signed-whole` and `signed-register` come from
`analysis/contract_vectors.exs` on zkFOL branch `claude/contract-signed`, with
the five before them unchanged. The devnet run is `devnet/signed-e2e.sh`, with
`devnet/owned.exs` as the compiler's half, described in
`docs/contracts-devnet-run.md` section 14.

