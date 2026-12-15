The node for the Modulus testnet's second chain, with mining by several nodes mended. The verifier library is the file of `v0.2.0-testnet.1`, unchanged.

**Not audited** (an external audit is in progress), **not a mainnet**, and a testnet can be restarted from genesis.

## What changed since `v0.2.0-testnet.1`

No rule of the chain changed. `testnet.conf`, the genesis state, the verifier id and what makes a block or a transaction valid are those of `v0.2.0-testnet.1`: four source files differ, in the miner and in the code that announces blocks. A node is upgraded in place: stop it, replace the jar, start it on the same data directory and configuration, and unlock the wallet again if it mines.

- **The internal miner sends each solution once.** It sent a copy for every candidate it had been handed since its last solution (`DIVERGENCE.md` row 84).
- **A late solution is refused and the candidate generator stays up.** A solution for a candidate that had been replaced ended the generator with `None.get` (row 85). The mining thread logs the refusal at `ERROR`, and it needs no action.
- **A mining node starts on a chain of exactly one block** (row 86).
- **A mined block is announced once its node has applied it.** It was announced before it was stored, so the other nodes asked for a body that was not there yet and then waited out the delivery timeout: 10 seconds, on a chain whose blocks are 10 seconds apart (row 87).

## Measured

Three nodes mining and two following, on one machine: Intel Xeon at 2.30 GHz, 4 cores, 15 GiB, Linux 6.18.44, OpenJDK 1.8.0_514, every node a process on loopback. No network of separate machines has run either release.

| | `v0.2.0-testnet.1` | this node code, same start | these files, from genesis |
|---|---|---|---|
| heights with more than one block | 53 of 110 | 1 of 110 | 1 of 210 |
| deepest reorganisation | 6 blocks | 1 block | 1 block |
| median time from a miner to another node | 20.05 s | 0.05 s | 0.05 s |
| `None.get` in the three miners' logs | 493, 308, 284 | 0 | 0 |
| seconds per block | 17.93 | 5.87 | 7.11 |

The first two columns are `docs/testnet-run.md` 9.10 and 9.11, heights 531 to 640 at difficulty 19911. The third is 9.12, heights 531 to 740 at difficulties 20363 and 45089. That rehearsal also spent predicate boxes in each of the three ways a proof travels, in blocks mined by three nodes, each after a tampered proof and an empty or absent proof were refused against the same box. A node started with an empty directory at height 738 held the chain 35 seconds later, proofs section included.

## Known in this release

**A proof that travels beside its transaction is sent again every 10 seconds.** After a spend of proposition version 2 or 5, each node keeps asking a peer for that proof and the peer keeps sending it, until the node is restarted. `v0.2.0-testnet.1` does the same. It costs traffic and two log lines every 10 seconds for each such proof, 46,506 bytes for the `hop(64)` proof, and it touches no rule of the chain. Versions 1, 3 and 4 carry their proof in the transaction and are not affected. `docs/outstanding-actions.md` item 14.

## Pinned

| | |
|---|---|
| node commit | `194e3d0d17e7a43f8903dda10c3de52603860337` (this tag) |
| zkFOL commit the verifier is built from | `c3df89abb745c3e08652a45d16c76c9062b18cde`, on zkFOL `main` |
| verifier backend | `Modulus-zkFOL/zinc-plus` at `ad21f9e522cdcc21e82e81963d636c27ccad5594`, on its `base` |
| verifier id | `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e` |
| toolchains | rustc 1.91.0 for the verifier; Scala 2.12.20 and OpenJDK 1.8.0_514 for the node |

## Files

| File | sha256 |
|---|---|
| `modulus-node-0.2.0-testnet.2.jar` | `82cef1bd1281850a33838ec8b5989a0480ce7440cc86c97657a4cf1bab28aad8` |
| `libzkfol_zinc_plus.so` | `75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c` |

The library is byte for byte the file of `v0.2.0-testnet.1`. `MANIFEST.txt` records what built them. The verifier library is not byte reproducible: a build of your own from the commits above reports the same id with another checksum. The id and the zkFOL commit pin the rules a node enforces, and `chain.predicateVerifierId` in `testnet.conf` must equal the id.

The library is for Linux on x86_64. zkFOL and the backend fork are private repositories, so building the library yourself needs read access to both.

## Starting or upgrading a node

A new node: `docs/testnet-run.md` section 9.2, with an empty data directory, `--testnet`, and the three log lines of section 5 with the id above and genesis digest `396c9b7f...b402`. A node of `v0.2.0-testnet.1`: stop it, replace the jar, and start it on the same data directory.
