# What to review, and what to look for

An independent audit of the Modulus work is in progress and isn't finished yet.
For anyone else reviewing it, reading more of the tree is not what helps most: the
useful thing is to read the small part where a mistake changes whether a spend is
valid.

Five files decide that for a predicate spend, in the sense that a wrong line in
one of them changes whether a transaction is accepted. They are the five
`ModulusInterpreter.verify` consults, in the order it consults them, plus the
Rust the fifth is a bridge to, listed as 5b because it is in the compiler's
repository and in another language rather than because it matters less. That
repository, called zkFOL below, is now
[zkFOL Plus](https://github.com/Modulus-zkFOL/zkFOL-Plus). Read it at the commit
the release pins, `c3df89a`, since its `main` has moved on.

A contract spend, proposition version 4 or 5, is decided by four more files as
well: `ContractStatement.scala`, `ContextDescriptor.scala`, `ContextFacts.scala`
and `ContractSignatures.scala`, which `ModulusInterpreter.verifyContract`
consults. Section 4.3 of `docs/contracts-design.md` is the procedure they carry
out. Two smaller pieces decide one too: `ChainSettings.contractsAt` says from
which height such a box is a contract, and the constants in
`PublicKeyProposition.scala` go into the id by which a contract names a signer's
key (`KeyId.of`).

On the testnet a box that is neither a predicate nor a contract is rule 312's to
admit or refuse, in `ErgoTransaction.verifyInput`: `PublicKeyProposition.scala`
admits one under a key, and `ProtocolPropositions.scala` the few the protocol
spends itself. Everything else either fails loudly or is measurement.

Two more are worth a reader's time for different reasons, and are listed after,
rather than pretending they are on the same path.

## The five on the consensus path

### 1. `ModulusInterpreter.scala`

Where ErgoScript stops being consulted, and the file that sequences the other
four. Three orderings in `verify` are load bearing and each is there for a
reason stated in the file: storage rent keeps precedence, the predicate path
outranks the soft fork path, and the statement is checked against the box before
any verifier is asked.

Worth checking hardest: that no path reaches `super.verify` with a Modulus
proposition and a non-empty proof, because `Interpreter.propositionFromErgoTree`
turns an `UnparsedErgoTree` into `TrueSigmaProp`, spendable by anyone, whenever
the rule that rejected it has been disabled by vote.

### 2. `PredicateProposition.scala`

Decides whether a spend is a predicate spend at all. `parseVersioned` is the
discriminator, and a false negative is the dangerous direction: the spend falls
through to the ErgoTree path described above. A false positive merely refuses a
script spend, which is loud.

Worth checking: that it is total for every input including null and truncated
bytes, and that the marker byte still lands on sigma's unparsed path for every
commitment value rather than most of them, which is the property the whole
encoding rests on.

### 3. `ProofCompression.scala`

Decides whether the proof bytes can be recovered at all. `inflate` returning
`None` refuses the spend, so both a too-permissive and a too-strict answer here
change validity. It was too strict, at a fixed 256 KiB that refused a real proof
deflating to 54546 bytes; the constant is gone and the cap is now supplied by the
caller, which on the consensus path is
`ModulusInterpreter.affordableProofBytes`.

Worth checking: that inflation is bounded as it is produced rather than after;
that malformed, truncated and trailing-padded inputs are all refused so one proof
has one spelling; and that the derived cap is genuinely a function of parameters
every node agrees on at a height, because a cap that differed between nodes would
be a chain split rather than a refusal.

### 4. `ModulusStatement.scala`

Twelve lines, and the whole soundness argument rests on them. The box is 32
bytes; the spender supplies the statement and the proof. If the digest check is
wrong or skippable, the spender picks what was proved.

Worth checking: that `pins` is total, that it compares the full digest, and that
nothing else in the tree can construct a `PredicateCommitment` that bypasses it.

### 5. `NativePredicateVerifier.scala`

The bridge to the Rust verifier. The contract it has to honour is in
`PredicateVerifier`: total, deterministic, no timeouts, and a throw means broken
rather than invalid.

Worth checking: the `LinkageError` catch, which was a bug (`Try` does not catch
`Error`, so every node without the library died at startup); and that nothing
past construction can throw on spender-supplied bytes.

### 5b. `native/zkfol_zinc_plus/src/statement.rs` (zkFOL repository)

What file 5 is a bridge to, and so the last thing between a spend and a verdict.
Scala cannot be read to find a bug here. `parse` is a hand-written reader over
spender-chosen bytes and `verify` is the entry point a JVM binds.

Worth checking: that every read in `Reader` is fallible and none can run off the
end; that `count` bounds a declared length by the bytes that remain, so four
billion elements allocate nothing; that `r.done()` still refuses trailing bytes,
which is what keeps one statement to one digest; that the `catch_unwind` is not
defeated by a profile setting `panic = "abort"`; and that `runtime::WRITING` is
held by every writer of the spec global, because a verdict that depends on which
thread wrote last is two nodes disagreeing about one block. That last one was a
real bug, found by running four threads at it rather than by reading it.

## Two more, not on that path

### `ChainSettings.scala`

This file is here for one line, `addressEncoder`, which is not a validity
decision: on chain a box is its proposition bytes, and the encoder only decides
how addresses parse for wallets and the API. The activation heights in the same
file are validity decisions: `contractsAt` says from which height a contract box
is read as one, and `predicateOnlyFromHeight` from which height rule 312 applies.
The encoder was wrong in a way nobody noticed for a whole phase: the widened
encoder was installed on
`ErgoSettings` alone while nine other sites built their own, and the claim that
one site covered the node sat in a docstring being false. It is now the only
construction site.

Worth checking, and verified as written:

```
grep -rn "new ErgoAddressEncoder\|ErgoAddressEncoder(" --include=*.scala \
  src ergo-core ergo-wallet | grep -v /test/
```

should find this file, `ModulusNetworkEncoder` itself (its class declaration and
the deliberate testnet reframing inside `fromBytes`), and the reemission tool,
which hardcodes mainnet and testnet for a standalone script and never sees a
third network. Anything else is a new bypass.

### `lib/zkfol/uair.ex`, `emit/4` and `stands/2` (zkFOL repository)

Prover-side, so the node never runs it, and it is here because the soundness
property the node relies on is established here rather than there. The emitted
spec used to be a function of the witness, which meant the spender chose the
circuit. It is now held to a declared
trace length and a witness of another length is refused.

Worth checking: that the property actually holds, which
`Examples.EUair.spec_belongs_to_the_statement` claims and can be run; and that
nothing downstream still derives a spec quantity from the witness.

## Six things this work got wrong

Offered not as confession but as a map of where the reasoning is weakest, which
is where a reviewer should push.

1. **A soundness "finding" that was an artefact.** One bit flip on an eight row
   trace where a third of the columns are identical, generalised into "the
   verifier does not bind this field". Swept across values, the field is bound.
   Labelled `[E]` because it had genuinely been executed, which made a bad
   inference look like a measured fact.
2. **A fallback that was a crash.** `Try(Native.load(...))` reads as a graceful
   fallback and is not one, because `UnsatisfiedLinkError` is an `Error`. Found
   by the devnet, not by a unit test, because a unit test with the library
   present cannot see it.
3. **An inherited claim repeated without checking.** "`ErgoSettings.addressEncoder`
   is the single site changed" was in a docstring, and was false in nine places.
4. **An invariant that was true when it was written.** The prover thread's own
   comment says it is "the spec's only writer", and it was, until a C entry point
   callable from any thread became the second. Nothing flagged it: the comment was
   accurate about the code it sat next to, the new code was correct in isolation,
   and the two were only wrong together. Found by running four threads at two
   statements and counting how many good proofs came back refused.
5. **A rule learned once and over-generalised.** "`networkType` in a config does
   not select the network file, the CLI flag does" was established by watching a
   node come up on the wrong genesis, and it is true of `ErgoSettingsReader`. It
   is false of `ChainSettingsReader`, which hardcodes
   `src/main/resources/testnet.conf` and is what every test that builds chain
   settings uses. Acting on the general version, a testnet config value was
   changed and about a hundred node tests broke; the commit shipped on "ergo-core
   208 tests green" because the node suite was not run. Found by bisecting, six
   commits later. Two lessons, neither about config: a claim established on one
   code path is not a claim about the codebase, and a partial test run is not
   evidence for the part that did not run.
6. **This document, on its first draft.** It named five files as the ones
   deciding validity and two of them were not on the path, while two that are,
   `PredicateProposition` and `ProofCompression`, were missing. A guide whose only
   job is to aim attention had aimed it at the wrong place. Checking what
   "five files decide" means against the code is what showed it: a plain question
   found something careful reading had not.

The pattern in all of them: reading the code carefully produced a confident wrong
answer, and running the system produced the right one. Weight the review
accordingly, and prefer "run this and see" over "this looks right".

## Judgement calls worth second-guessing

Decisions that rest on judgement, where a reasonable person could choose
differently, and where the choice is easy to reverse. Listed so a reviewer does
not have to reconstruct them from a diff.

### The container suites no longer gate a push

`test_it` in `ci.yml` is gated on `if: github.event_name == 'workflow_dispatch'`,
so it runs when a person presses Run workflow and not on a push. Until
2026-09-15 it ran on every push.

**Why.** The suite starts real nodes in Docker and mines hundreds of blocks in
them: `DeepRollBackSpec` mines 200 on one node and 50 on another, then allows ten
minutes for the second to download and switch to the longer chain. It takes 28
minutes, against thirteen for everything else put together. On GitHub's hosted
runners it came out 12 of 13 twice, with a different suite timing out each time,
while the same commits were 13 of 13 on a developer box. So the red mark was
reporting how fast the machine was, and a red mark that usually means that is a
red mark people stop reading. This repository has already lost 98 node tests for
six commits to nobody watching, which is the failure this is meant to avoid
repeating.

**It should be nightly and is not.** GitHub runs `schedule` triggers only from a
repository's default branch. When this was decided, that branch was
`upstream-master`, the pristine fork mirror, and a workflow file that existed
only on `main` was invisible to GitHub: a separate `integration.yml` was tried,
and asking the API to dispatch it answered 404. Gating the job inside `ci.yml`
worked because `ci.yml` was on the default branch as well. `main` has been the
default branch since 2026-12-14 (`docs/outstanding-actions.md` 1b, item 8), so a
nightly is possible now. None is set up.

**What it costs, and why it might be reversed.** Those are the only tests that
start separate nodes and make them talk over a real network. Everything else runs
in one process. They are therefore the tests most likely to catch a mistake in
exactly the area the version 2 work touched: block section requests, what a miner
applies, what a node does reading a block back off disk. Nightly means a sync
regression sits until morning and arrives tangled with whatever else landed. The
other choice is a slow, noisy gate: put the job back in `ci.yml` and accept the
false reds.

**The alternative I rejected.** Raising the ten minute window in
`DeepRollBackSpec` would go green next run. It also makes a 28 minute job longer
and hands the problem to whichever suite is next slowest. I did not want to start
tuning timeouts one at a time against hardware we do not control.

**How to check the claim rather than take it.** `DOCKER_BUILDKIT=0 sbt -Denv=test
it:test` on a machine you control; it was 13 of 13 here. The two hosted-runner
failures are runs 8 and 9 of the CI workflow. `DIVERGENCE.md` rows 57, 59 and 60
cover the image name, the serialisation, and this.

## What is not worth reviewing

`analysis/` in the zkFOL repository, the measurement harnesses, and the devnet
scripts. They are evidence and tooling. If a number in them is wrong, the fix is
to re-run them, and they say how.
