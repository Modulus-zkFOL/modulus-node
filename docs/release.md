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
than against a build of your own. Whether it is byte reproducible is unmeasured:
two builds here agreed, but they had identical compiled inputs, which is weak
evidence and not a claim.

**The verifier library** is not byte reproducible, and that is measured: two
builds of the same commit, same toolchain, same lockfile, differ in `.strtab` and
so in the build id. A differing checksum here is not evidence of tampering. The
stake is higher than the jar's, because which verifier a node runs is consensus:
two operators whose libraries disagree about a spend have a chain split. What
pins that is not the checksum but these two:

| | `v0.1.0-testnet.1`, the first chain | the next release, the second chain |
|---|---|---|
| verifier id | `zkfol-native:zkfol-statement-v1/zinc-plus-66776a3` | `zkfol-native:zkfol-statement-v2/zinc-plus-55bf115` |
| zkFOL commit | `1f710154ff80a4bc8320c45d45eaf368ebca419c` | `05801cf2e25ef8ce63f9b94bcee1b793684f2133` |
| toolchain | rustc 1.91.0, cargo 1.91.0, pinned by `rust-toolchain.toml` | the same |

The second column is section "The second chain" below. Its zkFOL commit is the
head of the branch `claude/public-line`, which is not merged or tagged in that
repository yet; a release should point at a commit that is.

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

`testnet.conf` on the branch `claude/testnet-public-line` names another
verifier and other magic bytes (`DIVERGENCE.md` rows 75 and 76), and a contract
height (row 77). A release cut from it is a release for another chain than
`v0.1.0-testnet.1`'s, starting at its own first block:

- The verifier is the library zkFOL's public line builds. It reads statement
  version 2, and each library answers no to the other's statements, so a box
  locked on the first chain could not be opened here even if it were carried
  over. Nothing is carried over.
- The magic is `MOT2`. A node of `v0.1.0-testnet.1` and a node of the next
  release drop each other at the handshake `[E]`.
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

## Running one

`docs/testnet-run.md`. Section 1 is the four things every operator must have
identical, section 5 is the three log lines that tell you whether a node came up
correctly, and section 8 is what has actually been run rather than what should
work.

## Before this is a public testnet

Four things, none of them code:

1. **Seed nodes.** `knownPeers` is empty on purpose, because Ergo's seeds point at
   a chain with different magic bytes. The first operators name each other by
   hand, and once one node is stable its address belongs in the config.
2. **A published verifier.** The library is not in the repository. Publish it
   beside the jar with its checksum, or every operator builds it and compares ids.
3. **A real API key.** Every config in this tree ships `blake2b256("hello")`.
4. **A human review.** See above.

`docs/outstanding-actions.md` section 1b is the live version of this list.
