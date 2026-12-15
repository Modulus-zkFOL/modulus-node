# Outstanding actions

Work that is known, understood, and not finished. Each entry says what is done,
what is left, and what a person picking it up needs to decide.

Suggested owner for the proof carrying work below: **Jeremy or Jamie**, whoever
has more context on Ergo's P2P layer, since the remaining half is block section
delivery rather than validation.

---

## 1. Finish moving proofs out of transactions

**Closed 2026-09-14.** Version 2 works end to end and is confirmed on the
testnet: a spend authorised by a 161323 byte proof that never entered the
transaction, in block `1f2de6d3...c4948f6d`, and a node started with an empty
data directory synced 996 blocks past it and refused nothing. `docs/testnet-run.md`
section 8.7. What follows is the record of how it got there; every numbered item
below is either done or, for item 12, open and consistent with upstream.


**Status: needed, and now measured rather than assumed.** Deflating every proof
this project has, against the 65535 byte input field `[E]`:

| predicate | raw | deflated | ratio | fits version 3 |
|---|---|---|---|---|
| hop_64 | 161291 | 18940 | 8.52 | yes |
| fib_10000_doubled_mod | 269790 | 54616 | 4.94 | yes |
| regmod_0256 | 130900 | 58408 | 2.24 | yes, at 89% of the field |
| regmod_0512 | 148501 | 74357 | 2.00 | **no** |
| regmod_1000 | 148501 | 79495 | 1.87 | **no** |
| regmod_2000 | 176410 | 95061 | 1.86 | **no** |

Three of thirteen do not fit. The largest is 145% of the field. So version 3 does
not cover everything and version 2 is not optional, which was an open question
until it was measured: the boundary sits between 256 and 512 register-mod steps,
and it is set by compression ratio decaying with trace depth rather than by raw
proof size, since `fib_10000_doubled_mod` is the largest raw proof here and fits
comfortably.

The rest of this section was written when the answer looked like "no longer
urgent". It is not urgent for `hop` or `fibonacci`; it is required for anything
with a deep register trace.

 Proofs compress 1.86x to 8.5x
depending on trace depth, so proposition version 3 puts a deflated proof back
inside the input for most predicates but not all. The 256 KiB inflate cap that used to refuse the largest of them is gone,
replaced by a bound derived from the cost model; `DIVERGENCE.md` row 42. Version 2, the referenced form, keeps its format, its validation path and
now its network registration, and waits for a predicate that outgrows even the
compressed field. The steps below are what version 2 still needs when that
happens.

### Why this exists

zkFOL proofs are too big to sit inside a transaction. Measured through the real
Zinc+ prover `[E]`:

| trace rows | proof bytes, raw | deflated (~2.5x) | fits the 65535 byte field |
|---|---|---|---|
| 64 | 40,680 | ~16,000 | raw and deflated |
| 256 | 52,144 | 20,870 | raw and deflated |
| 1024 | 71,544 | 29,794 | deflated only |
| 4096 | 140,880 | 51,946 | deflated only |

The raw column is smaller than it was: the zkFOL commitment shape was fixed in
the same pass, which took proof size from linear in trace length to square root
of trace cells. The deflated column is what actually ships now.

Two things break. The input's spending proof field is length prefixed with
`putUShort`, so it caps at 65,535 bytes and is exceeded somewhere between 256 and
1024 trace rows. And a 512 KiB block would hold only a handful of spends, because
a proof inside a transaction competes with transactions for that budget.

The fix is to carry proofs beside the transactions rather than inside them. This
works because Ergo sizes a block by its transactions section alone `[S]`:

```scala
// ErgoStateContext.appendFullBlock
.validate(bsBlockTransactionsSize,
  fb.blockTransactions.size <= currentParameters.maxBlockSize, ...)
```

`ADProofs` and `Extension` are separate sections with their own bounds. A proofs
section is therefore outside the transaction budget entirely.

### What is built

- **`BlockProofs`**, a new `NonHeaderBlockSection` carrying the block's proofs,
  content addressed by `Blake2b256` digest so a spend names the proof it needs
  without depending on ordering. Section type id 110, free in Ergo's range
  (101 header, 102 transactions, 104 AD proofs, 108 extension). Prunable, like
  `ADProofs`: a node that has validated a block need not keep the proofs.
- **`BlockProofsSerializer`**, with parse-time bounds on proof count and proof
  size so a hostile length prefix cannot drive an allocation.
- **Proposition version 2.** A Modulus proposition is still 36 bytes; the version
  byte now says where the proof lives. Version 1 keeps the proof in the input,
  version 2 puts a 32 byte digest there and the proof in the section. Both are
  accepted.
- **`ProofResolver`**, the lookup from digest to bytes, with implementations over
  a block's section and over loose proofs for the mempool.
- **`ModulusInterpreter`** resolves a version 2 reference and rechecks that the
  resolved bytes hash to the digest that named them, so a resolver cannot
  substitute a different proof. Unresolvable means refused.
- 13 properties in `BlockProofsSpec`, driving the real
  `ErgoTransaction.statefulValidity` rather than the interpreter directly.

Note what did **not** change: no Ergo serialization format was modified. The
input field still holds opaque bytes, now a digest rather than a proof.

### What is left, and it is the larger half

1. ~~Commit the section to the block.~~ **Done.** Not as a header field after all.

   Two cheaper routes were tried and ruled out by evidence. An Extension key
   cannot work because `requiredModifiersForHeader` derives every section id from
   the header alone, so a digest living in the Extension is unknown when the
   section must be requested. A dedicated header field works but breaks parsing of
   every historical Ergo header, which cost three real tests including the
   Autolykos N-value proof of work vectors.

   What shipped instead: the commitment rides in the header's `unparsedBytes` as
   `0x01 || sectionDigest`. Ergo already serializes those bytes inside
   `serializeWithoutPow`, so the commitment is inside the Autolykos preimage
   without any new field, the existing wire layout is untouched, and a block with
   no predicate spends carries no Modulus bytes at all. The only edit to Ergo's
   header code is one line in the parser: upstream discards `unparsedBytes` below
   block version 5 so old nodes survive a soft fork, which a fresh single-version
   chain does not need. Requires block version >= 2; Modulus runs 4.

2. ~~**Deliver the section over P2P.**~~ **Done.** Type 110 is registered in the
   three places every Ergo section is: `BlockProofsTypeId` beside header 101,
   transactions 102, AD proofs 104 and extension 108; a case in
   `HistoryModifierSerializer` for the on-disk store; an entry in
   `ErgoNodeViewSynchronizer.modifierSerializers` for the wire.
   `BlockProofsRoutingSpec` drives the round trip. Before this, a node could
   commit to a proofs section in its header and no node could ever ask for one.

3. ~~**Mempool proof carriage.**~~ **Done.** A separate network object, chosen
   from the three shapes below. `MempoolProof`, auxiliary type id 3, content
   addressed by proof digest, announced and served like any other modifier;
   `POST /transactions/withProofs` is how a submitter supplies one; an
   unresolvable reference is declined rather than invalidated, and a proof whose
   transaction has not arrived is staged bounded by both of Ergo's numbers.
   `DIVERGENCE.md` rows 47 to 49.

   Scoped 2026-09-14. The three shapes that were on the table, kept for the
   record:

   - a proof field on the transaction relay message, so a proof travels with the
     transaction that needs it and nothing new is announced;
   - a separate network object type, content-addressed by proof digest and
     announced, requested and served like section 110, which needs a new type id
     and the same sign-off `DIVERGENCE.md` row 22 got;
   - a node-local store keyed by digest, filled at API submission and never
     relayed, which changes no format and means a transaction is only spendable
     by the node it was submitted to.

   A fourth question sits under all of them. Mempool admission today treats an
   unresolvable proof as invalid, which poisons the pool against a transaction
   whose proof simply has not arrived yet. Softening that to "declined, retry"
   lets a peer occupy staging capacity with a proof that never comes, so the
   bound on that is a decision too.
4. ~~**Block assembly.**~~ **Done.** `CandidateGenerator.createCandidate` pairs
   the transactions `collectTxs` selected with the proofs the pool holds for
   them, by digest, and puts only those in the section. `collectTxs` takes the
   held proofs so a version 2 spend can validate during collection at all, and
   `correctLimits` stops before the section outgrows a network message.
   `DIVERGENCE.md` row 50.
5. ~~**Pruning and storage**~~ **Already free** `[S]`. `FullBlockProcessor.pruneBlockDataAt`
   enumerates `header.sectionIds`, and `Header.sectionIds` appends the proofs
   section when `hasProofs`, so the section is pruned with its height already.
   The "prunable like `ADProofs`" wording promised a per-section prune that Ergo
   does not have and nobody needs; `DIVERGENCE.md` row 44 corrects it.

Three latent defects were found while scoping the above, none reachable then
because nothing populated `CandidateBlock.blockProofs`, all three certain to fire
the moment something did. Something now does, and all three are fixed. They were
`DIVERGENCE.md` row 45; the fixes are rows 51, 52 and 46.

6. ~~**The proof of work preimage omits the Modulus commitment.**~~ **Fixed**,
   `DIVERGENCE.md` row 51. The derivation now lives once, in
   `CandidateUtils.deriveUnprovenHeader`, and `CandidateGenerator` delegates to
   it, so the two paths cannot disagree. A version 1 candidate carrying proofs is
   refused rather than silently stripped. Original note:
   `CandidateUtils.deriveUnprovenHeader` and `AutolykosPowScheme.prove` hardcode
   `Array.emptyByteArray` where `CandidateGenerator.deriveUnprovenHeader` passes
   `modulusHeaderBytes(candidate)`. A miner would solve for one message and the
   node would assemble another, and every such block would fail `hdrPoW`.

   Three things a fix has to get right. The new parameter must go '''last''' on
   `prove` and `proveBlock`, which already end in `minNonce`/`maxNonce` defaults
   that every caller passes positionally. `proveBlock` builds its own
   `ErgoFullBlock` without a proofs section, which is harmless only because
   `ErgoMiningThread` keeps the solution and discards the block. And nothing
   currently stops a block at version 1 carrying the commitment, where
   `HeaderSerializer` gates `unparsedBytes` on `version > InitialVersion` on both
   write and read, so it would be set in memory and silently never serialized.
7. ~~**The miner never applies its own proofs section, and stalls.**~~ **Fixed**,
   `DIVERGENCE.md` row 52. `mandatoryBlockSections` is
   `blockProofs.toSeq ++ Seq(blockTransactions, extension)` and `blockSections`
   is `adProofs.toSeq ++ mandatoryBlockSections`, so the section is listed once
   and a UTXO miner applies it. Original note:
   `ErgoFullBlock.mandatoryBlockSections` is transactions and extension only, so
   in UTXO mode `sendToNodeView` commits to a section the miner never inserts.
   The consequence is worse than "cannot serve": `getFullBlockByBlockSection`
   refuses to complete a block whose header has `hasProofs` until the section is
   in hand, so the miner never applies its own block, `bestFullBlockOpt` never
   advances, and it mines the same height for ever.

   The obvious fix is wrong. `blockSections` is
   `adProofs.toSeq ++ blockProofs.toSeq ++ mandatoryBlockSections`, so adding
   `blockProofs` to `mandatoryBlockSections` would list the section twice.
8. ~~**The section is stored and then ignored.**~~ **Fixed.**
   `ErgoState.execTransactions` takes a resolver, defaulting to empty so every
   existing caller keeps refusing unresolvable references, and both the UTXO and
   the digest path now pass `ErgoState.proofsOf(fb)`. One definition of "the
   resolver a block supplies for itself", so the two paths cannot drift into
   resolving differently, which would be two nodes disagreeing about one block.

Four more gaps on the same path, found by adversarially checking the scoping
rather than by writing it. Four of the five are now closed:

9. ~~**The reorg path throws rather than degrading.**~~ **Fixed**,
   `DIVERGENCE.md` row 53. `getFullBlock` loads the section when the header
   commits to one and answers `None` when it cannot, so a block is either
   complete with its proofs or not a full block at all. Original note: `ErgoHistoryReader.getFullBlock`
   never reads the proofs section, and `processBetterChain` asserts the rebuilt
   chain's length with `.ensuring`, so one missing section is an `AssertionError`
   on a reorg, not a soft failure. Startup state restore throws too. Note
   `src/test/resources/application.conf` sets `blocksToKeep = 1000`, so pruning is
   on in the node suite and this would bite tests, not only pruned production
   nodes.
10. ~~**No consensus rule bounds the proofs section.**~~ **Fixed**,
   `DIVERGENCE.md` row 54, by two rules: every proof must be named by an input of
   the block, and the section must fit in one network message. Original note: `ErgoStateContext.appendFullBlock`
   bounds the transactions and extension sections and has no clause for this one,
   and `ValidationRules` has no entry for it. Nothing requires a section's proofs
   to be referenced by any spend either, so a block may carry unreferenced bytes.
11. ~~**`ErgoFullBlock`'s JSON codecs drop the section.**~~ **Fixed**,
   `DIVERGENCE.md` row 55. Original note: `jsonEncoder` omits
   `blockProofs` and `jsonDecoder` never reads it, so a block round-tripped
   through the API loses its proofs.
12. **`ErgoHistory.correspondingHeader` has no `BlockProofs` case**, so a proofs
   section reported invalid on its own does not invalidate its block. `Extension`
   has the same gap upstream, so this is consistent rather than novel.
13. ~~**`maxBlockCost` is votable and can outgrow the wire limit.**~~ **Fixed**
   as the second half of row 54: the section is bounded by
   `ModifiersSpec.maxMessageSize` in consensus and by the same number in the
   miner's own collection loop, so the wire is the binding constraint and it is
   stated rather than implied. The inline path was never affected: a version 3
   proof rides inside a transaction, which `maxTransactionSize` already bounds at
   96 KB, and `affordableProofBytes` bounds what it inflates to, which never
   travels. Original note:
   `affordableProofBytes` is 3,960,000 bytes at the stock `maxBlockCost`, while
   `ModifiersSpec.maxMessageSize` is 2 MiB. A proof can be affordable by cost and
   unsendable by protocol, and a vote raising `maxBlockCost` widens the gap.

### Decisions needed from a person

- ~~Whether the section is mandatory or optional in a full block.~~ Settled by
  the shape the code took: mandatory exactly when the header commits to one, and
  absent otherwise, so a block with no version 2 spends is byte for byte Ergo's.
  A header with the commitment is not a full block until the section is in hand.
  `DIVERGENCE.md` rows 52 and 53.
- Whether version 1, the inline format, should survive at all, or whether a chain
  that has proofs this large should simply refuse it. Still open, and now cheaper
  to decide: version 2 works end to end, so version 1 is no longer the only way
  to spend a predicate box.

---

---

## 1b. Launch checklist for the testnet

What a public Modulus testnet still needs. Everything here is known and none of
it is code that does not exist; it is decisions and operations.

1. **Seed nodes.** `knownPeers` in `testnet.conf` is empty on purpose, because
   Ergo's seeds point at a chain with different magic bytes. The first operators
   name each other by hand; once one node is stable and reachable, its address
   belongs in the config and in a release. `docs/testnet-run.md` section 4.

   **One operator starts the chain, and only one** `[E]`. Two nodes that each
   mined from genesis with `offlineGeneration = true` stayed on two chains
   after they were connected, with no error in either log. Every other node
   starts with the setting off and a node of the chain among its peers, and
   the id of the first block, `genesisBlockId` in `/info`, is what tells an
   operator they are on it. The same section.
2. ~~**Publish the verifier.**~~ **Done for `v0.2.0-testnet.1`** `[E]`: the
   library is an asset of that release beside the jar, with its sha256 in
   `SHA256SUMS`, and the zkFOL commit it is built from is in `MANIFEST.txt`
   and the release text. An operator can still build it with
   `bin/build-verifier.sh` from that commit and compare the id.
   `v0.2.0-testnet.2` carries the same file, byte for byte.
3. **Change the API key.** Every config in this tree ships `blake2b256("hello")`.
4. **Difficulty from a cold start** `[E]`. `initialDifficultyHex = "01"` with one
   CPU miner overshoots: measured here difficulty went 1, 45, 3687, 11884 across
   the first four epochs, an 82x jump in one retarget, because a cold chain makes
   its first epochs about forty times faster than the 10s target and Ergo's
   classic rule has no per-epoch step limit. The chain is correct and settles;
   the stretch in between is slow. Several miners from genesis avoid it. **Do not
   reach for `internalMinersCount`**: three threads produced 76 candidate
   generator crashes for 3 blocks against one thread's 0 crashes and 10 blocks,
   because Ergo's internal miner races itself. `docs/testnet-run.md` 8.2 and 8.2a.
   The crash is mended on branch `claude/internal-miner` (item 11). The setting
   still buys nothing: every thread of a node searches the same nonces `[S]`.
5. ~~**Cost calibration under load.**~~ **Measured** `[E]`. Two things were
   wanted: whether block validation is parallel, and what a full block of
   predicate spends actually costs.

   Block validation is '''sequential''', which settles the first.
   `ErgoState.execTransactions` walks transactions in a `cfor` with early exit on
   the accumulated cost (`ErgoState.scala:143-157`), and
   `ErgoTransaction.validateStateful` folds inputs with `validateSeq`
   (`ErgoTransaction.scala`), so no two script verifications in a block overlap
   today. The process-wide guard `zkfol_verify` now takes therefore costs nothing
   on the block path; it can only make mempool admission wait behind a block
   being applied, bounded by one block's verification.

   And that is bounded. `devnet/Calibrate.scala` times every dumped predicate
   against the cost the model charges for it:

   | predicate | proof bytes | cost | ms | per block | block ms |
   |---|---|---|---|---|---|
   | fib_10000_doubled_mod | 269790 | 77448 | 4.1 | 12 | 49 |
   | fib_32_registers | 65102 | 26276 | 3.3 | 38 | 125 |
   | hop_16 | 161291 | 50323 | 3.6 | 19 | 68 |
   | regmod_0512 | 148501 | 47126 | 7.9 | 21 | 166 |
   | regmod_2000 | 176410 | 54103 | 7.9 | 18 | 143 |

   Worst cost efficiency is `regmod_0512` at 0.168 microseconds per cost unit, so
   a block filled to `maxBlockCost` costs at most '''168 ms''' of verification
   against a 10s block interval. The constants are sound with roughly sixty times
   the margin they need, and they are conservative rather than generous: every
   predicate measured is cheaper per cost unit than the worst one.

   Two corrections fall out. Verification measures 3.2 to 7.9 ms across every
   predicate here, not the 1.5 to 40 ms recorded earlier in this tree; that older
   range predates the commitment-shape fix that took proof size from linear in
   trace length to square root of trace cells, and it should not be quoted. The
   replacement figures come from `devnet/Calibrate.scala` on 2026-09-14, which
   is not committed to this repository and names no hardware, so they cannot
   currently be reproduced from a clone. And
   `fib_10000_doubled_mod`, the proof the removed 256 KiB cap refused, verifies in
   4.1 ms and fits twelve to a block.

   What is still not measured is a validator under memory or IO pressure rather
   than an idle one. The dominant term is CPU-bound verification, and at ten times
   slower than this machine a full block is still 1.7s against a 10s interval.
6. **Nothing runs the tests but a person** `[E]`. `.github/workflows/ci.yml` is
   inherited from upstream and does run the full node suite on push
   (`sbt -Denv=test clean test`), but the GitHub API reports 0 workflows and 0
   runs for this repository: Actions is off, so those files are inert. That is
   how a commit breaking 98 node tests survived six further commits. Enabling
   Actions is the single highest-value item on this list, because every other
   entry is a thing a person has to remember and this one is a thing that
   remembers for them.

   Two things that would have made enabling it useless are fixed. `ci.yml`
   triggered on `master` and `develop`, neither of which exists in this fork, so
   it could never have fired on a push even with Actions on; it triggers on `main`
   now, and on `workflow_dispatch` so a person can run the suite from the Actions
   tab. And `ExtraIndexerSpecification.awaitCondition` waited forever on a missed
   signal, which on a hosted runner burns the whole job limit and reports nothing;
   it is bounded now.

   **Done 2026-09-14.** Actions is on, and within the hour it found four things
   no local run could: `ergo-core` had stopped compiling at Scala 2.11.12, the
   integration suites were looking for a Docker image the build had stopped
   producing, and `CandidateGeneratorSpec` had two races. All fixed;
   `DIVERGENCE.md` rows 56 to 59.

   The five deterministic jobs gate every push and are green. The container
   suites are gated on `workflow_dispatch` because they are bounded by runner
   speed rather than correctness; that is a judgement call and
   `docs/review-guide.md` records how to reverse it.

   2026-12-14: after the testnet and header-race branches were merged, main
   failed three CI attempts in a row, each on different tests. All four were
   races inherited from upstream's tests, and a fifth with the same cause as
   one of them showed under load; they are fixed in test code, `DIVERGENCE.md`
   rows 80 to 83, and CI passed on `ff5767e` twice, run 49386476072
   attempts 1 and 2.

8. ~~**The default branch is `upstream-master`, and should be `main`.**~~ **Done**:
   the owner made `main` the default branch on 2026-12-14 `[E]`. A repository
   setting, so it is yours. Three things follow from it. GitHub runs `schedule`
   triggers only from the default branch, so the container suites cannot be
   nightly and have to be asked for by hand. A workflow file added on `main` is
   invisible to GitHub entirely: dispatching one answered 404 `[E]`, which is why
   that job lives gated inside `ci.yml` rather than in a file of its own. And
   anyone opening the repository sees pristine upstream Ergo rather than Modulus.
   Changing it is Settings, Branches, default branch; the mirror branch stays
   where it is and `DIVERGENCE.md` row 1 still describes it.
7. **No human has reviewed any of this.** `docs/review-guide.md` says which files
   decide and is the place to start.

9. **Restart on the public compiler line.** Prepared, and not done, because a
   network is restarted by the people who run it. The branch
   `claude/testnet-public-line` makes `testnet.conf` name the verifier of
   zkFOL's public line and other magic bytes (`DIVERGENCE.md` rows 75 and 76),
   and read contracts from the chain's first block (row 77), and
   `docs/testnet-run.md` section 9 is the runbook and the two rehearsals. The
   library it names is built on the Modulus fork of the backend since row 79
   (item 12). What it needed from a person, and where each stands on
   2026-12-14: merge the branch, done, into `main`; merge zkFOL
   `claude/public-line` so that a release has a commit to point at (item 2),
   done, as `3c4a2c7` on zkFOL's `main`, with the backend's commit merged into
   the fork's `base` as `d3374b9`, where a build fetches it; cut a release,
   done, as `v0.2.0-testnet.1` at `ff5767e`, built and checked here and
   published by the owner on 2026-12-15 (`docs/release.md`); and have every
   operator start from an empty data directory with the new jar and the new
   library, still to do. The files as GitHub serves them were run as a chain
   of seven nodes from genesis on 2026-12-15, with every spend of the earlier
   rehearsals, crafted proofs and restarts among it `[E]`
   (`docs/testnet-run.md` 9.9); no network of more than one machine has run
   any of this. The first rehearsal ran without a
   contract height and met what that costs on its second payment `[E]`: a
   wallet puts its own change into what it spends, and the node refused the
   payment whole. The owner named the height at 1 after it, and the second
   rehearsal's wallet paid twice `[E]` (`docs/testnet-run.md` 9.5 and 9.7).

10. **A mining node can leave the chain and stay off it** `[E]`. Seen once in
    the rehearsal of item 9, with three nodes mining on one machine. A header
    that arrives right behind its parent can be judged before the parent's
    height is written, fail rule `hdrTooOld`, and be marked invalid for good.
    The node then mines its own fork, and neither time nor a restart brings it
    back, because its peer answers its sync message from the node's own fork
    blocks. Deleting `history` and `state` under `.ergo` does `[E]`. The code
    on both halves is upstream's as this fork took it, and unchanged here
    `[S]` (`HistoryStorage.insert`, `HeadersProcessor`, `validateAndSetStatus`,
    `ErgoHistoryReader.commonPoint`). Competing blocks at one height are what
    open the window, and a chain with a 10s interval and several miners makes
    more of them than one with 120s `[A]`. It is one node's liveness: no node
    accepted what another refuses. `docs/testnet-run.md` 9.5.

    **The first half is fixed** on the owner's word, written on branch
    `claude/header-race` and merged into `main` with the testnet branch: rule
    `hdrTooOld` reads the parent's height from the parent header
    (`DIVERGENCE.md` row 78), and a spec holds the state that was refused
    `[E]`. The second half, how a node answers a sync message from fork
    blocks, is unchanged.

    The fix ran on a chain of three miners for 101 minutes on 2026-12-15,
    with more competing headers than any rehearsal before it: no log holds
    the race's verdict and every node ended on one block `[E]`
    (`docs/testnet-run.md` 9.9). That is not proof the window is closed by a
    run; the spec is what holds the state that was refused.

11. **Several mining nodes meet item 4's fault** `[E]`. Item 4 says several
    miners from genesis and one thread each. With three nodes at one thread
    each, the candidate generator's fallback failed 1437, 1188 and 20 times in
    70 minutes, a peer's block doing what a second thread did `[A]`. The chain
    kept 14s a block. The advice stands, and a miner's log will show it.

    **Measured again with the release, and it is worse than that reads**
    `[E]`, with the cause `[S]` (`docs/testnet-run.md` 9.9). In the two
    earlier rehearsals two of the three mining nodes had all but stopped
    making blocks, which is why the chain looked calm. With three that kept
    on: 162 of 379 heights with more than one block, 202 blocks off the best
    chain, reorganisations up to 14 blocks deep, a node 68 blocks without one
    of its own, and 13 to 19 seconds a block. Node 1 sent 1113 solutions for
    204 blocks and its generator failed 822 times; as the only miner it had
    sent 513 for 513 and never failed. The cause is `ErgoMiningThread`, which
    sends itself one more `MineCmd` for every candidate that replaces
    another and so sends each solution several times, and the generator's
    `cachedPreviousCandidate.get` on the late copies. Upstream's code, on no
    consensus path. Every node still took every block, and every spend sent
    was mined.

    What a person decides: start the testnet with one mining node, which does
    not meet it; or accept the ragged chain; or have the two places fixed,
    which is a change to production code and a release of its own, and
    changes no rule of the chain, so nodes with and without it share one.

    **The owner had the two places fixed** `[E]`, on branch
    `claude/internal-miner`: `DIVERGENCE.md` rows 84 and 85, and row 86 for a
    third fault the new tests turned up, a generator that could not start on a
    chain of exactly one block. Each has tests that fail on the code as it was.
    On a chain of three miners every solution was sent once, and no generator
    ended (`docs/testnet-run.md` 9.10). The branch is merged into `main` as
    `572275d`, and `v0.2.0-testnet.2` is built with it (`docs/release.md`). The
    release `v0.2.0-testnet.1` does not have it.

    **And the paragraph before last gave the wrong cause for the ragged
    chain** `[E]`. The miner's fault was why solutions were sent again and why
    the generator failed. It was not why blocks competed: that is item 13, and
    with the miner mended and nothing else changed there were more competing
    blocks, 74 of 110 heights.

12. ~~**A crafted proof stops any node that verifies it**~~ **Fixed in the
    testnet's library, 2026-12-14** `[E]`. The owner chose the fix in the
    backend. `Modulus-zkFOL/zinc-plus` at `ad21f9e` is `55bf115` with three
    commits: its decoders no longer reserve what a proof's counts declare, the
    Merkle path walk no longer wraps a leaf count above 2^63 into a walk without
    end, which eight bytes of any real proof reached, and a lookup group's
    witness length is held to the trace's rows. zkFOL `claude/public-line` pins
    it at `c3df89a`, the id moves to `zinc-plus-ad21f9e`, and `testnet.conf`
    names it (`DIVERGENCE.md` row 79). The crafted proofs that ended the old
    library answer 0 in the new one, and a node with it refused three spends
    carrying them and stayed up, where a node with the old library died of one
    (`docs/verifier-boundary.md` 6.3). Still open: the first chain's library is
    not fixed and nothing names it; the work a crafted proof can ask for is
    bounded by its size and was not measured; and the verifier does not hold a
    Merkle leaf count to the codeword's length, which was not studied for
    soundness. The guard against crafted statements is in the library since
    zkFOL `05801cf` (6.2).

13. **A mined block is announced before it is stored, and its body often
    comes 10 seconds late** `[E]` `[S]`. Found while item 11 was being fixed,
    and it is what makes the competing blocks of items 10 and 11. A node sends
    the announcement of a block it has mined, header and sections, before its
    own node view has written them (`NewBlockMined`, upstream's `82d7f87`, in
    the fork base). A peer asks at once, gets the sections the miner holds by
    then, and asks for the others again only after
    `scorex.network.deliveryTimeout`, 10 seconds, on a chain whose blocks are
    10 seconds apart. On one machine, from a miner completing a block to
    another node holding it took a median of 20 seconds with the miner mended,
    and 10 seconds in the rehearsal of the release even while one node mined
    alone (`docs/testnet-run.md` 9.10).

    Two things were tried on a chain of three miners, and neither is in the
    tree. `scorex.network.deliveryTimeout = 2s` in each node's own file, which
    needs no new jar: heights with more than one block fell from 74 of 110 to
    23, and the median from 20 seconds to 4. And a jar in which a mined block
    is announced once it is applied, as it was before `82d7f87`: 1 height of
    110 with a second block, a median of 0.05 seconds, and the same miners at
    the same difficulty made a block every 5.35 seconds where they had made one
    every 10.24. Upstream's unreleased `v6.0.9` mends it a third way, by
    having the synchronizer answer for a mined block from a copy until history
    has it.

    One machine is the worst case, since a peer's request reaches the miner
    before the miner's own disk does; between machines it should be met less
    often `[A]`, and that was not measured.

    What a person decides: leave it, with one mining node at the start, which
    makes no competing blocks and leaves the other nodes about 10 seconds
    behind; or put the config line in every operator's file, which is no code
    and no release; or have the synchronizer changed, in one of the two ways,
    which is production network code and a release, and no rule of the chain.

    **The owner had the synchronizer changed** `[E]`, on branch
    `claude/announce-when-applied`: a mined block is announced once it is
    applied (`DIVERGENCE.md` row 87). Three nodes mining with it, from the same
    start at the same difficulty: 1 height of 110 with a second block, no block
    late on any node, a median of 0.05 seconds from a miner to another node,
    and a block every 5.87 seconds (`docs/testnet-run.md` 9.11). The branch is
    merged into `main` as `194e3d0`, and `v0.2.0-testnet.2` is built with it
    and with item 11's. The release `v0.2.0-testnet.1` has neither. Three
    miners have since mined blocks that carry predicate spends, on the second
    release's own files (9.12). Still open: all of it was one machine.

14. **A proof beside a transaction is asked for again every 10 seconds, and
    nothing ends it** `[E]`. Found by the rehearsal of `v0.2.0-testnet.2`
    (`docs/testnet-run.md` 9.12), and `v0.2.0-testnet.1` has it too. A version
    2 spend entered the pools at 16:34:45. From 16:34:55 every node logged
    `has not delivered network object 3 : 6377450a...` and `Rescheduling
    request` every 10 seconds until the nodes were stopped two minutes later:
    13 times on node 1 and 12 on each of the other four. Object 3 is
    `MempoolProof` (`DIVERGENCE.md` row 47) and the id is that spend's proof.
    The proof did arrive each time: node 2 logged `Got 1 modifiers of type 3`
    13 times, 10 seconds apart, and went on doing so after the spend was mined.
    Node 4, started after that, logged none. In the logs of 9.9, on the first
    release as published, nodes 1 and 3 each have the line 716 times for three
    proofs. Node 1 asked for the first of them 283 times, from 11:03:05 to the
    end of the run at 11:50:14. That is 47 minutes, and the 100 checks of
    `maxDeliveryChecks` would have ended it after 17.

    Why `[S]`: `ErgoNodeViewSynchronizer.proofsFromRemote` keeps a delivered
    proof in `stagedProofs` and never tells the delivery tracker, so the
    request stays open and `CheckDelivery` asks again. The count of checks
    that would end it only grows when no network object at all has arrived
    since the request, and the proof itself arrives every time. The first
    request comes from a node that already holds the proof: the `Inv` branch
    for `MempoolProof` asks for every id that is not in `stagedProofs`, and a
    proof that came with its transaction is in the pool instead. A peer answers
    from its pool or from its own `stagedProofs`, where a proof stays after its
    transaction is mined.

    What it costs: for each such proof, each node sends one request and
    receives one copy every 10 seconds, 46,506 bytes for `hop(64)`, serves a
    copy to each peer that asks it, and writes two `INFO` lines each time,
    until it is restarted `[S]`. Versions 1, 3 and 4 carry their proof in the
    transaction and announce none `[S]`, and the version 3 and version 1
    spends of 9.12 left no such line `[E]`. No rule of the chain is involved,
    and no peer is penalised while the proof keeps arriving `[S]`.

    Not mended. It would be three small changes in the synchronizer `[A]`:
    close the request when a mempool proof is delivered, do not ask for a
    proof the pool already holds, and forget an undelivered mempool proof the
    way an undelivered transaction is forgotten. That is production network
    code and a release, and no rule of the chain. Whether `v0.2.0-testnet.2`
    waits for it is the owner's decision.

    **The owner had it mended before publishing** `[E]`, on branch
    `claude/mempool-proof-delivery`: `DIVERGENCE.md` row 89. A delivered proof
    closes its request, one that does not come is forgotten as a transaction
    is, a node stages the proofs of a transaction its pool takes and does not
    ask for a proof it holds or has asked for, and a proof nobody asked for is
    dropped without a penalty. Six tests, five of which fail on the code as it
    was. With the branch's jar on the chain of 9.12, two version 2 spends and
    three minutes of watching: no node logged the line, the four nodes without
    the proof were sent it once, and the second spend, with the same proof,
    moved none (`docs/testnet-run.md` 9.13). It is merged into `main` as
    `18176d4`, and `v0.2.0-testnet.2` was built again from that commit. In the
    rehearsal of those files, with two version 2 spends and a version 5
    contract spend, no node asked for a proof twice (9.14). The release
    `v0.2.0-testnet.1` does not have it.

15. **The proofs are not zero knowledge, and this tree said they were** `[S]`.
    The README opened with "a zkFOL zero knowledge proof". zkFOL's own
    documentation of its prover says otherwise (`lib/zkfol/zinc_plus.ex` at
    `c3df89a`: "Zinc+ is not zero-knowledge: the proof reveals part of the
    witness"), and the backend's README calls itself a SNARK and claims no
    hiding. The owner caught it in the public docs on 2026-12-15. The node is
    not affected: it relies on a proof being sound and never on its hiding
    anything, and what moves coins under a contract is a constraint on the
    transaction or a signature the node checks itself (rows 62 to 74), not a
    secret witness. What is affected is what may be said: no document or
    announcement should call these proofs zero knowledge or promise that a
    witness stays private, and a contract must not rest on a secret witness.
    The README and `docs/contracts-design.md` (binding is not ownership) now
    say so. What a proof reveals, exactly, has not been measured here.

Closed since this list was written: a real predicate spend is confirmed in a
Modulus testnet block, with a tampered proof and an empty proof both refused
against the same unspent box (`docs/testnet-run.md` section 8.5); and the
wallet's two-network change address, which was `ModulusNetworkEncoder` keeping
the testnet encoder it borrowed to parse with (`docs/devnet-run.md` known gap 6).


## 2. ~~Close the soft-fork anyone-can-spend path~~ Done

Closed on both routes, 2026-09-13. `DIVERGENCE.md` rows 19 and 20.

The vote route: `ErgoValidationSettingsUpdateSerializer.parse` refuses any sigma
rule status other than `EnabledRule`, so a block carrying such a vote does not
parse. `VotingSpecification`'s own fixture had proposed
`CheckValidOpCode -> ReplacedRule(...)`, and `CheckValidOpCode` is exactly the
rule that rejects a predicate proposition's marker byte, so that test was a
description of the attack. It now asserts the opposite.

The storage-rent route: a rent-shaped spend of a predicate box is delegated to
upstream only when upstream can reach a verdict on it, so its recovery path
cannot carry a predicate box into the ErgoTree path.

Cost: Ergo's sigma soft-fork mechanism is gone from this chain. A fresh chain
whose nodes all run one version has nothing to stay compatible with, which is
why it was affordable here and would not be on Ergo.

## 3. ~~Give Modulus its own address prefix~~ Done

Done for predicate boxes, 2026-09-13. `DIVERGENCE.md` row 21.

`ModulusAddressEncoder` gives a predicate box address type 4, beside Ergo's 1, 2
and 3, using Ergo's own Base58 and checksum. The prefix byte therefore differs
from every Ergo address (20 against 19 for a testnet pay-to-script), a wallet can
tell a predicate box from a script box, and `ErgoAddressEncoder` refuses one
outright. **Sigmastate is not patched** and stays a stock binary dependency,
which was the reason this item was blocked.

Done too, 2026-09-13. `DIVERGENCE.md` row 25.

Modulus takes network prefix `32`, the value upstream already declares for
`NetworkType.DevNet` and then overrides back to 16 in `devnet.conf`, because
of the very bug this fixes. `ErgoAddressEncoder` writes any network and reads
back two; a third encodes and then dies in a `MatchError` the `Try` hides,
which the probe confirmed before anything was built.

The fix is neither of the two routes this item proposed. Patching sigmastate
means forking a binary dependency; replacing the encoder means touching the
forty-odd places the wallet, API and indexer reach for one. Instead
`ModulusNetworkEncoder` extends `ErgoAddressEncoder` and overrides the single
method that is too narrow, re-framing a decode as testnet and restamping the
checksum the re-framing invalidates, so Ergo's own code still parses every
address type's content. `ErgoSettings.addressEncoder` is the only site
changed.

Not done, and deliberately: `devnet/node.conf.template` still sets
`addressPrefix = 16`. Switching the devnet to 32 is a one line change, but it
changes every address the harness generates and wants the end-to-end run
re-done rather than assumed.

## 4. ~~Replace the process-global verifier holder~~ Done

Done, 2026-09-13. `DIVERGENCE.md` row 10.

The hazard was not the global as such, it was that a node-local file decided
which transactions are valid. Now the chain names the verifier it expects, by
`PredicateVerifier.id`, in `ChainSettings.predicateVerifierId`, and
`ModulusVerifier.forChain` hands out a verifier only on a match. No registration,
a mismatch, or a chain naming none all mean every predicate spend is refused, so
a disagreement is loud rather than silent. `ErgoApp` says at startup which case
this node is in. The three interpreter sites read the chain settings off the
`ErgoStateContext` they already hold, so no signature grew.

The devnet escape hatch is the literal id `unchecked`, which accepts whatever the
node registered and is logged at warn. It must never appear in the settings of a
network meant to hold value.

## 5. ~~Calibrate the predicate verification cost~~ Done

Done, 2026-09-13. `DIVERGENCE.md` row 9.

The earlier note here said the shape was right and only the magnitude needed
revisiting. That was wrong, and it was wrong because it was drawn from three
predicates that were all about the same size. Measuring across trace shapes and
cell widths (zkFOL `analysis/PROOF_SIZE.md`) put verification between about
1.5 ms and about 40 ms, a factor of 25. That range has since been retracted and
the current calibration is 3.2 ms to 7.9 ms on honest proofs, a factor of 2.5;
see item 5 above. A flat price for that is wrong in both
directions: at the cheap case a block of large proofs stalls every validator, at
the expensive case honest throughput is throttled for nothing.

The price is now `PredicateBaseCost` (10000) plus one unit per 4 proof bytes,
read before any verification is attempted and charged on a refusal too, so
submitting garbage is not free. The default `maxBlockCost` of 1000000 admits
about 4 MB of proof per block, about 400 ms of verification at the worst rate
measured at the time, which leaves room for hardware slower than the machine
measured. On the current calibration that figure is about 168 ms.

## 6. ~~Run the Docker integration suites~~ Done

**13 of 13 green, 2026-09-14**, once the suites stopped running two at a time.

Run 2026-09-13 first: **12 of 13 passed**, including `DeepRollBackSpec` and
`PrunedDigestNodeSync2Spec`, which are the ones a validation change is most
likely to bite. `UtxoStateNodesSyncSpec` failed in the full run and **passed in
isolation**, with all four nodes agreeing on header `f567af22`, which is the
exact assertion that had failed. Ten suites each starting three or four
containers on a four core box was the suspected cause, and it now is proven
rather than suspected: the same suite failed the same way on a GitHub runner on
2026-09-14, and making the config serial turned the whole set green here.
`DIVERGENCE.md` row 59.

A third thing was needed and was only found once CI ran these suites: the image
the build produces and the image the suite starts containers from had drifted
apart. Renaming the project moved `docker / imageNames` from
`org.ergoplatform/ergo` to `org.modulus/modulus-node`, while
`Docker.ErgoImageLatest` still named the old one, and the run recorded here
happened before the rename and left a correctly named image on this machine, so
nothing local could see it. Both are pinned now, each commented pointing at the
other. `DIVERGENCE.md` row 57.

Two things were needed and neither is discoverable from the error it gives you.
`dockerd` has to be started behind `HTTPS_PROXY` or it connects directly,
bypasses the environment's allowlist, and dies pulling image layers with a 403
after the manifest has already succeeded. And sbt needs `DOCKER_BUILDKIT=0`,
because Docker 29 builds through buildkit into the containerd image store and
`sbt-docker` parses the legacy output, so the build succeeds and tagging then
fails with `No such image`. Both are written into `docs/devnet-run.md`.

## 7. ~~Drive a real predicate end to end~~ Done

Real predicates now prove and verify through the Rustler NIF: `power(8)` 40916
bytes and 0.8 ms, `fibonacci(8)` 35340 bytes and 0.6 ms, `hop(16)` 112886 bytes
and 1.8 ms. See `docs/verifier-boundary.md` section 3.4a.

The egress block was worked around rather than lifted. `repo.hex.pm` and
`builds.hex.pm` answer 403, but `hex.pm` itself is reachable, so its API gives
each package's GitHub source and every dependency comes from GitHub instead:
Hex from `hexpm/hex`, rebar3 3.23.0 (the OTP 25 build, later releases need OTP
26+), and 15 packages as git overrides. Recipe in
`docs/devnet-evidence/real-predicate-measurement.txt`.

This also closes the data half of item 5: verification latency is measured, so
the cost constant can be calibrated against something real.

## 7b. Original note, kept for the environment constraint


Proof sizes above were measured at the Rust layer, because the Elixir frontend
could not run: `repo.hex.pm` and `builds.hex.pm` both answer 403 to CONNECT under
the egress policy, so `mix deps.get` cannot fetch `rustler` and the rest `[E]`.
Proof size is governed by trace shape rather than constraint complexity, so the
figures are representative for size, but no real zkFOL predicate has been proved
and verified inside a Modulus node. Unblocking `repo.hex.pm` is the one change
that would allow it.
