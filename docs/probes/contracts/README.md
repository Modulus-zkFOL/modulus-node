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

## Phase 7: an escrow

Nothing under `src/main` changed, so there is no new group of faults. Three
things about the runner did.

**What one spec catches by itself.** `AGAINST` names the specs to run the
chosen faults against, in place of the ones they were written for. Forty of
the faults that bear on an escrow were run against `EscrowSpec` alone, with the
library: every N, and the F, I and S faults about words, registers, which box
is `self`, where a script hash comes from, the commitment, the variables and
how a statement is laid out.

```sh
AGAINST="EscrowSpec" ZKFOL_LIBRARY=$LIB python3 docs/probes/contracts/mutants.py \
  N "F1 " "F2 " "F3 " "F6 " "F7 " "F8 " "F9 " "F16 " "F19 " "F20 " \
  "I2 " "I3 " "I7 " "I8 " "I9 " "I11 " "S16 " "S17 " "S18 "
```

A name is matched by how it starts, so `"F1 "` with its space is F1 alone and
`F1` is F1 and F10 to F19. `EscrowSpec` alone caught 25 of the 40: 21 on the
first run, and I7, I11, N8 and N18 on a second after what the next two
paragraphs describe. The 15 it leaves are each caught by the spec written for
them and are not an escrow's to catch: a register of another type or length
(F6, F7), a descriptor entry that names a register no box has (N21), a script
hash cached wrongly or read as spelled (F9, F19, F20), a commitment or a fact
count not checked (I2, I3), the descriptor's variable moved in step with the
test (I9), the slot's flags and lengths changed in step with the code that
writes them (N1, N2, N3, N6), a signature charged nothing (N10), and an entry
past the answers given (N14). Those 15 were not run again after the two cases
below were added, which could only have caught more.

**Three faults had stopped applying.** I6, I7 and I11 change lines that phase
6 (b) rewrote, and a run of group I would have said `SKIPPED` for each. Phase
6 (b) ran group N only and did not see it. They are rewritten for the code as
it is, and group I was run again whole against its own specs with the library:
13 caught of 13. To see whether any entry has gone stale without running one,
count how often each entry's line occurs in its file; the runner refuses an
entry whose line does not occur exactly once.

**An aborted suite is a catch.** With N18 in, `EscrowSpec` cannot be built:
its fixture parses the escrow's descriptor and throws. The runner read that as
`SURVIVED (0 passed)`. It now reports a suite that aborted before a property
ran as caught.

**N8 found a hole in the new spec, which is closed.** A signature that is not
checked at all survived the first run: the spec tried another party's good
signature in a slot and never a forged one under the right key. Two cases were
added, the buyer's key over a signature the buyer did not make and over the
buyer's signature of something else, and N8 is caught.

### The escrow's vectors are made at a box the node builds

`escrow-release` to `escrow-reclaim` carry the facts of the box and the
transactions `EscrowSpec` builds, the box's id among them, and zkFOL's
`Examples.EContract` holds that id and the seller's key id as constants. A
box's id is a hash over the box, and the box holds the commitment. So when the
rule, the descriptor or the box `EscrowSpec` builds changes, redo it in this
order:

1. In zkFOL, write the vectors with `analysis/contract_vectors.exs`. The
   commitment does not depend on any fact, so it is already the new one.
2. Copy them here and run `EscrowSpec`. Its first property fails on the id of
   the box it built under the new commitment, and the failure prints that id.
3. Put the id in `@escrowed` in `Examples.EContract`, write the vectors again
   and copy them here. The commitment has not moved, so the id has not, and
   the spec passes.

The devnet run is `devnet/escrow-e2e.sh`, with `devnet/escrow.exs` as the
compiler's half, described in `docs/contracts-devnet-run.md` section 15.

## Phase P: the public compiler line

From this phase the vectors in this tree are written by zkFOL
`claude/public-line`, which is 0.7.0, and the library is the one that branch
builds: `LIB` below is its `libzkfol_zinc_plus.so`, id
`zkfol-statement-v2/zinc-plus-55bf115`. Sections above that name the testnet
line's checkout ran there. The scripts that take a checkout run on either line.

**The version check has six faults where it had one.**
`ContractStatement.shapeOf` takes a version of 1 or 2, so the fault that
removed its one comparison is now S10, no upper bound, and five beside it: no
lower bound (S20), version 3 read (S21), version 0 read (S22), version 1 not
read (S23), version 2 not read (S24). All six are caught, by
`ContractStatementSpec` and by the case in `ContractValidationSpec` that spends
one transaction under a rule of each version.

**Every group, against the new vectors.** The vectors are what most specs hold
the code to, so every fault was run again: 133 in eleven groups, 126 with the
library and the seven of group V without it. 133 caught, none skipped, none
without a result.

```sh
. ./env8.sh
ZKFOL_LIBRARY=$LIB python3 docs/probes/contracts/mutants.py S M P I G H F D K N
python3 docs/probes/contracts/mutants.py V       # without the library, as its header says
```

**Crafted statements in the library's own version.** `statement_shapes.py`
reads the statement version out of the library's id and writes its sixteen
shapes in it, forty-two bytes at version 1 and forty-six at version 2. On the
public line's library and on the testnet line's, run one after the other, the
same four end the process.

**What each library says to the other's statements, and to a wide number.**
Two scripts of this phase:

```sh
# every name.stmt and name.proof in a directory, put to a library's entry point
python3 docs/probes/contracts/pairs.py $LIB /some/dir

# in a zkFOL checkout: five settlements of an escrow whose timeout is at 2^62 and around it
OUT=/some/dir MIX_ENV=test mix run <node>/docs/probes/contracts/wide_escrow.exs
```

`pairs.py` on the directory `analysis/dump_uairs.exs` fills and the crate's
tests add proofs to, with the other line's library: every answer is 0, thirteen
on one side and five on the other. With the line's own library: every answer is
1.

`wide_escrow.exs` on the compiler as it is builds the settlement whose timeout
is `2^62 - 1` and is refused the other four by the value. In a scratch copy
with `@i64_bound` in `lib/zkfol/zinc_plus.ex` raised to `Integer.pow(2, 63)` it
builds all five at the plain backend, and `pairs.py` with the unmodified
library answers 1 to each. That was done on both lines. It shows that a box
with such a register can be opened by a prover built for it. It does not show
that the bound is safe to raise: no rule that adds two such numbers was tried.

**The escrow's vectors were remade in the order the phase 7 section gives.**
The commitment moved with the compiler line, so the box `EscrowSpec` builds has
another id, `360a1606...` where it was `d615c30d...`, and
`Examples.EContract` holds it on that branch.

**`devnet/owned.exs` writes its rule for the line it runs on.** The surface
changed between the lines, `rel :owned do` to `rel do`, so the script puts the
rule's text together for whichever the checkout has. On each line the
commitment it writes for the key whose secret is 1 is the `signed-whole`
vector's commitment of that line.

## The library guard, and a crafted proof

`statement_shapes.py` exits 0 on the library built from zkFOL `05801cf`, the
public line with the guard merged in: none of the sixteen shapes ends the
process, and each is answered 0. On the libraries before it, both lines, the
same four end it as before. `docs/verifier-boundary.md` 6.2.

A crafted proof does end it, on every library this tree has used. The proof is
a real one with one `u32` count in its combined sumcheck set to `2^32 - 1`,
found by walking the framing `zinc-protocol` writes: three commitments of 40
bytes, a little-endian length and the Zip+ bytes, then the ideal check, the
resolver and the combined sumcheck, each a little-endian length and its bytes;
inside the last, the field modulus of 32 bytes and then the group count and the
variable count. The script that does it is kept out of this tree while what it
reproduces is not fixed.

From row 79 the library the testnet names, built from zkFOL `c3df89a` on the
Modulus fork of the backend, answers 0 to those crafted proofs and to a third
kind: a real proof whose first Merkle path in the Zip+ bytes names a leaf count
of `2^63 + 1`. That one is found by scanning the Zip+ bytes for three
little-endian `u64`, a leaf index below a leaf count and a path length that the
BLAKE3 split walk of that count and index gives, followed by that many hashes
of 32 bytes; a real `hop(64)` proof holds a hundred such paths, each over 64
leaves. On the libraries before it the walk never ends. `statement_shapes.py`
exits 0 on the new library as on `05801cf`. The scripts for the crafted proofs
stay out of this tree: the older libraries still end on them.
`docs/verifier-boundary.md` 6.3.
