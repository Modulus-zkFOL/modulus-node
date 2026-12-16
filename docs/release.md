# Releasing Modulus, and what a release is not

The first Modulus release is `v0.1.0-testnet.1`. It is a testnet release, and the
tag says so because a chain is the one kind of artefact where a name mistaken for
something more finished cannot be taken back.

## What this is

A node that runs the Modulus testnet: an Ergo fork where a spend is authorised by
a zkFOL proof rather than by ErgoScript. Everything Ergo does that is not the
validator is Ergo's, unchanged, and every place it is not is a numbered row in
`DIVERGENCE.md`.

It has been driven end to end on a three node chain. A box locked by a first order
logic predicate was funded, and then spent by presenting a 161323 byte proof, with
a tampered proof and an absent proof both refused against the same box while it
was still unspent. A node started with an empty data directory synchronised the
whole chain past that block, fetched the proof as a separate section, and refused
nothing. `docs/testnet-run.md` section 8 records the runs with the numbers.

## What this is not

- **Not audited, and not reviewed by a human.** Every line of the Modulus work was
  written by a machine and read by the same machine. `docs/review-guide.md` names
  the five files where a wrong line changes whether a spend is valid, and lists
  six things this work got wrong, so a reviewer knows where to push.
- **Not a mainnet.** There is no genesis distribution, `foundersInitialReward` is
  zero because there is nobody to pay, and `noPremineProof` carries a placeholder
  rather than real data. The mainnet address prefix, 64, is reserved and unused.
- **Not a promise about the proposition formats.** Three exist, and whether
  version 1 survives is an open decision. It cannot be an open decision on a chain
  that holds anything.
- **Not a chain you should keep.** A testnet is disposable. Expect to restart from
  genesis.

## Building a release

```sh
git tag v0.1.0-testnet.1
bin/build-release.sh /path/to/zkFOL
```

`release/` then holds the node jar, the verifier library, `SHA256SUMS`, and
`MANIFEST.txt` recording what built them. The script refuses a dirty tree and
refuses an untagged commit, because the version comes from the tag and an artefact
named `-SNAPSHOT` should not reach anyone.

## The two artefacts, and which of their numbers mean anything

**The node jar** is Scala 2.12.20 on JDK 8. Its checksum identifies the file you
were handed, so check it against the one published beside the artefact rather
than against a build of your own. Whether it is byte reproducible was unmeasured
for the first release: two builds here agreed, but they had identical compiled
inputs, which is weak evidence and not a claim. For `v0.2.0-testnet.1` it was
measured once `[E]`: a fresh clone of the tag from GitHub, built with
`sbt -batch "++2.12.20" assembly` on 2026-12-15, a day after the release and in
another directory of the machine that built it (OpenJDK 1.8.0_514, sbt 1.11.1),
gave the published jar byte for byte, sha256 `35435ec1...2daf8`. No other
machine or JDK was tried. So a build of your own that matches is evidence the
jar is the tag's, and one that differs is not evidence of anything yet.

**The verifier library** is not byte reproducible, and that is measured: two
builds of the same commit, same toolchain, same lockfile, differ in `.strtab` and
so in the build id. A differing checksum here is not evidence of tampering. The
stake is higher than the jar's, because which verifier a node runs is consensus:
two operators whose libraries disagree about a spend have a chain split. What
pins that is not the checksum but these two:

| | `v0.1.0-testnet.1`, the first chain | `v0.2.0-testnet.1`, the second chain |
|---|---|---|
| verifier id | `zkfol-native:zkfol-statement-v1/zinc-plus-66776a3` | `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e` |
| zkFOL commit | `1f710154ff80a4bc8320c45d45eaf368ebca419c` | `c3df89abb745c3e08652a45d16c76c9062b18cde` |
| backend, as zkFOL's lockfile pins it | `mariari/zinc-plus` at `66776a3` | `Modulus-zkFOL/zinc-plus` at `ad21f9e522cdcc21e82e81963d636c27ccad5594` |
| toolchain | rustc 1.91.0, cargo 1.91.0, pinned by `rust-toolchain.toml` | the same |

The second column is section "The second chain" below. Its zkFOL commit is on
zkFOL's `main`, merged there as `3c4a2c7`, and its backend commit is on the
fork's `base`, merged there as `d3374b9`. A build fetches the backend from the
fork, so the fork has to stay where the lockfile says, readable by whoever
builds.

The id is what the library reports about itself and what
`chain.predicateVerifierId` in `src/main/resources/testnet.conf` must equal. A node
whose library reports something else refuses every predicate spend at startup,
loudly, rather than disagreeing quietly. That is the design: a wrong verifier
should stop a node, not fork a chain.

Build it yourself with `bin/build-verifier.sh /path/to/zkFOL`, which prints the id
and the checksum, or take the published one and check the checksum matches.

## What was checked about these artefacts `[E]`

2026-09-15, from `release/`, on the host in `docs/baseline.md` section 3. A node
started from the published jar and the published library, with a config generated
by `testnet/make-configs.sh` and an empty data directory, printed all three lines
section 5 of the runbook requires:

```
Modulus predicate verifier registered from the zkFOL library,
  as zkfol-native:zkfol-statement-v1/zinc-plus-66776a3.
Modulus predicate verifier zkfol-native:zkfol-statement-v1/zinc-plus-66776a3
  matches chainSettings.predicateVerifierId.
Genesis UTXO state generated with hex digest
  396c9b7fadbc4e2f96ab3a86bdef133f82617bca22481e3231d4d8f40e53d8b402
```

It reported `appVersion 0.1.0-testnet.1`, so the tag reached the artefact, and
logged no errors. That genesis digest is the one in the runbook, which is the
check that matters: a node on a different genesis never agrees with anyone and
this is how you find out in the first minute rather than the first hour.

## The second chain

`testnet.conf` on `main`, and so in `v0.2.0-testnet.1`, names another
verifier and other magic bytes (`DIVERGENCE.md` rows 75 and 76), and a contract
height (row 77). It is a release for another chain than `v0.1.0-testnet.1`'s,
starting at its own first block:

- The verifier is the library zkFOL's public line builds. It reads statement
  version 2, and each library answers no to the other's statements, so a box
  locked on the first chain could not be opened here even if it were carried
  over. Nothing is carried over.
- The magic is `MOT2`. A node of `v0.1.0-testnet.1` and a node of
  `v0.2.0-testnet.1` drop each other at the handshake `[E]`.
- Contracts are read from the first block: `contractsFromHeight = 1`. From
  the same block a wallet's own boxes can be spent and a contract can ask who
  signed. `v0.1.0-testnet.1` named no height and read none of it.
- The genesis state digest is the one above. It is derived from the genesis
  boxes, and none of these changes touches them `[E]`.

Checked on that branch `[E]`, 2026-12-13: `bin/build-verifier.sh` against a
checkout of zkFOL `38cca7b` prints
`id : zkfol-native:zkfol-statement-v2/zinc-plus-55bf115`, and a node started
from the branch's jar with that library and an empty data directory prints the
three lines of the runbook's section 5 with that id. `docs/testnet-run.md`
section 9 has the rehearsal. No release was built or tagged: the tag is the
owner's, and so is restarting a network.

On 2026-12-14 the second column moved from zkFOL `38cca7b` to `05801cf`, the same
line with the library's guard against crafted statements merged in
(`docs/verifier-boundary.md` 6.2). The id did not move, so `testnet.conf` did
not either: `bin/build-verifier.sh` against a checkout of `05801cf` prints
`id : zkfol-native:zkfol-statement-v2/zinc-plus-55bf115` `[E]`. The same section
has why a release for an open network should wait: a crafted proof stops any
node that verifies it, and nothing here fixes that yet.

Later on 2026-12-14 the second column moved again, to zkFOL `c3df89a`, the same
line with the backend pinned to the Modulus fork, where a crafted proof is
refused instead of ending the library (`DIVERGENCE.md` row 79,
`docs/verifier-boundary.md` 6.3). That moves the id, and `testnet.conf` with it:
`bin/build-verifier.sh` against a checkout of `c3df89a` prints
`id : zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e`, sha256
`75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c` for that one
build `[E]`, and a node started from the branch's jar with that library and an
empty data directory prints the three lines of the runbook's section 5 with
that id `[E]`. Both libraries answer an honest proof the same, so this is the
same second chain.

## `v0.2.0-testnet.1`, built and checked `[E]`

2026-12-14. The tag is on `ff5767e`, the merge that also carries the test fixes
of `DIVERGENCE.md` rows 80 to 83. CI passed on that commit before it was tagged
and again after: run 49386476072, every job, on both attempts.
`bin/build-release.sh` against zkFOL `c3df89a` wrote `MANIFEST.txt`,
`SHA256SUMS` and:

| file | sha256 |
|---|---|
| `modulus-node-0.2.0-testnet.1.jar` | `35435ec1ac9815379f3aaa65810a7184f1479d86173da82f007ea7938e32daf8` |
| `libzkfol_zinc_plus.so` | `75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c` |

The library is byte for byte the build that the verifier move rehearsal and
the devnet's contract runs used (`docs/testnet-run.md` 9.8,
`docs/contracts-devnet-run.md` section 18): cargo found it current and reused
it, so the checksum is the one recorded above. The jar was assembled from the tag, version
`0.2.0-testnet.1`, with OpenJDK 1.8.0_514 and sbt 1.11.1.

A node started from those two files, with a config from
`testnet/make-configs.sh` and an empty data directory, printed the three lines
of the runbook's section 5:

```
Modulus predicate verifier registered from the zkFOL library,
  as zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e.
Modulus predicate verifier zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e
  matches chainSettings.predicateVerifierId.
Genesis UTXO state generated with hex digest
  396c9b7fadbc4e2f96ab3a86bdef133f82617bca22481e3231d4d8f40e53d8b402
```

It logged no errors, and its `/info` reported `appVersion` `0.2.0-testnet.1`
on network `testnet`.

**Published** `[E]`, 2026-12-15, by the owner, as a prerelease:
https://github.com/Modulus-zkFOL/modulus-node/releases/tag/v0.2.0-testnet.1.
The tag `v0.2.0-testnet.1` is on `ff5767e`. The four files GitHub holds have the
checksums of the files built above, as GitHub reports them: the jar and the
library as in the table, `MANIFEST.txt`
`bc704da9b11e5d6e45ef17693c1272ac90c2a071527a749b7136980cf239b903` and
`SHA256SUMS` `005e656dd302b57bb520d59e6fbc4ce00af1e30f548e20adc90d6de8eee77563`.
The release text is `docs/release-notes-v0.2.0-testnet.1.md`, word for word.

The owner published it because the session that built it could not: that
session could push branches but not tags, which the proxy refused with HTTP 403,
and it may not create releases, also 403. Before publishing, the three
workflows inherited from Ergo that run when a release is published were
disabled through the API, at the owner's word: `release.yml` publishes to
Sonatype, `release-binaries.yml` downloads release assets named `ergo*`, and
`docker-publish.yml` pushes the image `ergoplatform/ergo`. All three report
`disabled_manually`, `ci.yml` stays active, and no workflow ran on the release
`[E]`. Enabling one again is a button in the Actions tab.

**Rehearsed as published** `[E]`, 2026-12-15. The four files were downloaded
back from the release and are byte for byte the files built above. Seven nodes
ran the jar and the library as a chain from genesis on the testnet's
configuration for 111 minutes: three mining, one on OpenJDK 21, one started
with nothing at the end. The wallet's payments, predicate spends in each of the
three ways a proof travels, the signed, ownership and escrow contract runs (27,
29 and 76 checks, every one as expected), three crafted proofs refused with the
nodes left standing, and two nodes restarted are in `docs/testnet-run.md` 9.9,
with what the run found about several nodes mining at once. It was one
machine. No network has run this release.

**Since the release** `[E]`, 2026-12-15. Branch `claude/internal-miner` mended
the two faults of the internal miner that the rehearsal met with three nodes
mining, and a third that its tests turned up (`DIVERGENCE.md` rows 84 to 86).
This release does not have them. The same work found that the competing blocks
of that rehearsal have another cause, a block announced before its miner has
stored it (`docs/testnet-run.md` 9.10, `docs/outstanding-actions.md` item 13).
Neither is a rule of the chain: nodes of this release and nodes of the branch
were on one chain in every run.

That second cause was mended on branch `claude/announce-when-applied`
(`DIVERGENCE.md` row 87, `docs/testnet-run.md` 9.11), which this release does
not have either. Both branches are merged into `main`, as `572275d` and
`194e3d0`, and `v0.2.0-testnet.2` below is built from the second.

## `v0.2.0-testnet.2`, built and checked `[E]`

2026-12-15. Built from `main` at `18176d4`, the merge that carries
`DIVERGENCE.md` rows 84 to 89: the internal miner's three faults, a mined block
announced once it is applied, one test made patient, and a request for a proof
beside a transaction that ends. CI passed on that commit: run 49613636967,
every job, on the first attempt. Four source files differ from the first
release's commit, in the miner and the synchronizer, and no resource file
does: `testnet.conf` is the one of `v0.2.0-testnet.1`. `bin/build-release.sh`
against zkFOL `c3df89a` wrote:

| file | sha256 |
|---|---|
| `modulus-node-0.2.0-testnet.2.jar` | `405f44587890b3ca4767a660746145cb2d2ead2fd0f95601b8736233331d34c7` |
| `libzkfol_zinc_plus.so` | `75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c` |
| `MANIFEST.txt` | `d3b7e6b41105a20a8579ad0968d8dbe03db79ba34df95943337bbbdc001acd96` |
| `SHA256SUMS` | `667ac5acea320be0595ee98a665660581c02a2d2656630266c4e7df7760ff1e1` |

The library is byte for byte the file of `v0.2.0-testnet.1`: cargo found it
current and reused it. The jar was assembled with OpenJDK 1.8.0_514 and sbt
1.11.1, and a second build from a fresh clone of the tag, on the same machine,
gave the same jar byte for byte. `MANIFEST.txt` still says the jar's
reproducibility is unmeasured. That sentence is the build script's, and one
rebuild on one machine is all that was measured.

A node started from the two files printed the three lines of the runbook's
section 5 with the id and the genesis digest above, and its `/info` reported
`appVersion` `0.2.0-testnet.2` on network `testnet`.

**Rehearsed** `[E]`, 2026-12-15, `docs/testnet-run.md` 9.14. Six nodes ran the
jar and the library as a chain from genesis for 43 minutes, 770 blocks: three
mining from height 514, and one started with nothing at the end. Over heights
531 to 768 no height held a second block, no node reorganised, every block
reached the other nodes whole within half a second of its header, and no
miner's generator ended. Predicate spends in each of the three ways a proof
travels, a second version 2 spend with the same proof, and the signed contract
run with its version 4 and version 5 spends were mined by three nodes, every
check as expected. No node asked for a proof twice: each was sent each proof it
did not hold once. The node started with nothing held the chain 25 seconds
later with its three proofs sections. It was one machine. The ownership and
escrow contract runs, a node on OpenJDK 21, crafted proofs, a restart and a
node of the first release beside this one were not run on these files. 9.13
has a restart, on the branch jar this build's code came from.

A node of `v0.2.0-testnet.1` is upgraded in place: stop it, replace the jar,
start it on the same data directory. In the runs of 9.10 and 9.11 node 1
continued, on jars with this release's miner and announcement code, a data
directory that the published `v0.2.0-testnet.1` had written, and nodes of that
release followed the chain it mined `[E]`. No storage format and no rule
changed since `[S]`.

**Published** `[E]`, 2026-12-16, by the owner, as a prerelease:
https://github.com/Modulus-zkFOL/modulus-node/releases/tag/v0.2.0-testnet.2.
The tag `v0.2.0-testnet.2` is on `18176d4`. The four files GitHub holds have
the names and the checksums of the files built above, as GitHub reports them,
and the release text is `docs/release-notes-v0.2.0-testnet.2.md`, word for
word. The owner published it because the session that built it can push
branches and not tags, and may not create releases. The files were not
downloaded back and run again: 9.14 is the rehearsal of the same bytes.

## `v0.2.0-testnet.2`: the first build, set aside `[E]`

2026-12-15. A local tag on `main` at `194e3d0`, the merge that carries
`DIVERGENCE.md` rows 84 to 88: the internal miner's three faults, a mined block
announced once it is applied, and one test made patient. CI passed on that
commit: run 49583107690, every job, on the first attempt. Four source files
differ between the two release commits, in the miner and in the code that
announces blocks, and no resource file does: `testnet.conf` is the one of
`v0.2.0-testnet.1`. `bin/build-release.sh` against zkFOL `c3df89a` wrote:

| file | sha256 |
|---|---|
| `modulus-node-0.2.0-testnet.2.jar` | `82cef1bd1281850a33838ec8b5989a0480ce7440cc86c97657a4cf1bab28aad8` |
| `libzkfol_zinc_plus.so` | `75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c` |
| `MANIFEST.txt` | `b48bdbd08fc6dc91ee7f0b1871ef573c3a63ef85ed254dd63c4760352c17f963` |
| `SHA256SUMS` | `e0ca84c9705eea19bfd986b09204d04b443bf738f67f54a12f762273163ae7b7` |

The library is byte for byte the file of `v0.2.0-testnet.1`: cargo found it
current and reused it. The jar was assembled with OpenJDK 1.8.0_514 and sbt
1.11.1, and a second build from a fresh clone of the tag, on the same machine,
gave the same jar byte for byte. `MANIFEST.txt` still says the jar's
reproducibility is unmeasured. That sentence is the build script's, and one
rebuild on one machine is all that was measured.

A node started from the two files printed the three lines of the runbook's
section 5 with the id and the genesis digest above, and its `/info` reported
`appVersion` `0.2.0-testnet.2` on network `testnet`.

**Rehearsed** `[E]`, 2026-12-15, `docs/testnet-run.md` 9.12. Six nodes ran the
jar and the library as a chain from genesis for 35 minutes, 741 blocks: three
mining from height 513, and one started with nothing at the end. Over heights
531 to 740, 1 height of 210 held a second block, the one reorganisation was one
block deep, every block reached the other nodes whole within half a second of
its header, and no miner's generator ended. Predicate spends in each of the
three ways a proof travels were mined by three nodes, each after a tampered
proof and an empty or absent proof were refused against the same box. The node
started with nothing held the chain 35 seconds later, proofs section included.
It was one machine. The contract runs, a node on OpenJDK 21, crafted proofs
and a restart were not repeated on these files.

A node of `v0.2.0-testnet.1` is upgraded in place. In the runs of 9.10 and
9.11 node 1 continued, on a jar with this release's node code, a data directory
that the published `v0.2.0-testnet.1` had written, and nodes of that release
followed the chain it mined `[E]`.

**One fault found, which `v0.2.0-testnet.1` has too** `[E]`. After a spend
whose proof travels beside its transaction (proposition versions 2 and 5),
every node asks a peer for that proof again every 10 seconds, is sent it, and
asks again, until the node is restarted. It is traffic and log lines and no
rule of the chain. `docs/outstanding-actions.md` item 14 has the evidence and
the cause. It is not mended.

**Not published.** The session that built it can push branches and not tags,
and may not create releases, as with `v0.2.0-testnet.1`. Publishing is the
owner's, and so is the decision whether this release goes out as built or
waits for item 14. The release text is `docs/release-notes-v0.2.0-testnet.2.md`.

**Not the build to publish** `[E]`, 2026-12-15. The owner chose to have item
14 mended first. It is, on branch `claude/mempool-proof-delivery`
(`DIVERGENCE.md` row 89, `docs/testnet-run.md` 9.13), and the release is to be
built again from the commit that carries it, under the same name: no tag of
this name was pushed and nothing was published. The checksums in this section
are the first build's. The release's are in the section above, and so is the
build that took its place.

## Running one

`docs/testnet-run.md`. Section 1 is the four things every operator must have
identical, section 5 is the three log lines that tell you whether a node came up
correctly, and section 8 is what has actually been run rather than what should
work.

## Before this is a public testnet

Four things that are not code, and two that are:

1. **Seed nodes.** `knownPeers` is empty on purpose, because Ergo's seeds point at
   a chain with different magic bytes. The first operators name each other by
   hand, and once one node is stable its address belongs in the config.
2. **A published verifier.** Done for `v0.2.0-testnet.1`: the library is
   published beside the jar with its checksum.
3. **A real API key.** Every config in this tree ships `blake2b256("hello")`.
4. **A human review.** See above.
5. **More than one mining node.** With one, the chain is smooth. With three on
   one machine `v0.2.0-testnet.1` was not: its miner sends a solution several
   times and its generator fails on the copies, and a mined block reaches the
   other nodes late. Both are mended in `v0.2.0-testnet.2`
   (`docs/outstanding-actions.md` items 11 and 13), which is published.
   Every measurement of it was one machine.
6. **A proof beside a transaction is asked for again without end.** The
   published release and the second release's first build do it after a
   version 2 or version 5 spend. It costs traffic and log lines and breaks no
   rule. It is mended in `v0.2.0-testnet.2` as it was built for release
   (`docs/outstanding-actions.md` item 14).

`docs/outstanding-actions.md` section 1b is the live version of this list.
