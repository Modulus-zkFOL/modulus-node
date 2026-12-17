The node for the Modulus testnet's second chain, with mining by several nodes mended and a request for a proof beside a transaction that ends. The verifier library is the file of `v0.2.0-testnet.1`, unchanged.

**Not audited** (an external audit is in progress), **not a mainnet**, and a testnet can be restarted from genesis. The proofs are Zinc+ proofs, which are succinct and not zero knowledge: a proof can reveal part of its witness.

## What changed since `v0.2.0-testnet.1`

No rule of the chain changed. `testnet.conf`, the genesis state, the verifier id and what makes a block or a transaction valid are those of `v0.2.0-testnet.1`: four source files differ, in the miner and the synchronizer. A node is upgraded in place: stop it, replace the jar, start it on the same data directory and configuration, and unlock the wallet again if it mines.

- **The internal miner sends each solution once.** It sent a copy for every candidate it had been handed since its last solution (`DIVERGENCE.md` row 84).
- **A late solution is refused and the candidate generator stays up.** A solution for a candidate that had been replaced ended the generator with `None.get` (row 85). The mining thread logs the refusal at `ERROR`, and it needs no action.
- **A mining node starts on a chain of exactly one block** (row 86).
- **A mined block is announced once its node has applied it.** It was announced before it was stored, so the other nodes asked for a body that was not there yet and then waited out the delivery timeout: 10 seconds, on a chain whose blocks are 10 seconds apart (row 87).
- **A proof that travels beside its transaction is asked for once.** After a spend of proposition version 2 or 5, every node asked a peer for that proof again every 10 seconds, was sent it, and asked again until it was restarted. A delivered proof now closes its request, and a node does not ask for a proof it holds (row 89).

## Measured

Three nodes mining and two following, on one machine: Intel Xeon at 2.30 GHz, 4 cores, 15 GiB, Linux 6.18.44, OpenJDK 1.8.0_514, every node a process on loopback. No network of separate machines has run either release.

| | `v0.2.0-testnet.1` | this release |
|---|---|---|
| heights with more than one block | 53 of 110 | 0 of 238 |
| deepest reorganisation | 6 blocks | none |
| median time from a miner to another node | 20.05 s | 0.057 s |
| `None.get` in the three miners' logs | 493, 308, 284 | 0 |
| seconds per block | 17.93 | 8.55 |
| requests for one proof beside its transaction | 283 by one node in 47 minutes | 1 by each node that did not hold it |

The first column is `docs/testnet-run.md` 9.10, heights 531 to 640 at difficulty 19911, and 9.9 for its last row. The second is 9.14, the rehearsal of these files from genesis, heights 531 to 768 at difficulties 18492 and 40107.

That rehearsal also spent predicate boxes in each of the three ways a proof travels, each after a tampered proof and an empty or absent proof were refused against the same box. It spent a second box with the same proof beside another transaction, ran the signed contract with its version 4 and version 5 spends, 27 checks all as expected, and started a node with an empty directory at height 765, which held the chain 25 seconds later with its proofs sections.

## Pinned

| | |
|---|---|
| node commit | `18176d4291e6272733d24b162286aace7fb2b51d` (this tag) |
| zkFOL commit the verifier is built from | `c3df89abb745c3e08652a45d16c76c9062b18cde`, on zkFOL `main` |
| verifier backend | `Modulus-zkFOL/zinc-plus` at `ad21f9e522cdcc21e82e81963d636c27ccad5594`, on its `base` |
| verifier id | `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e` |
| toolchains | rustc 1.91.0 for the verifier; Scala 2.12.20 and OpenJDK 1.8.0_514 for the node |

## Files

| File | sha256 |
|---|---|
| `modulus-node-0.2.0-testnet.2.jar` | `405f44587890b3ca4767a660746145cb2d2ead2fd0f95601b8736233331d34c7` |
| `libzkfol_zinc_plus.so` | `75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c` |

The library is byte for byte the file of `v0.2.0-testnet.1`. `MANIFEST.txt` records what built them. The verifier library is not byte reproducible: a build of your own from the commits above reports the same id with another checksum. The id and the zkFOL commit pin the rules a node enforces, and `chain.predicateVerifierId` in `testnet.conf` must equal the id.

The library is for Linux on x86_64. Building it yourself needs zkFOL (github.com/Modulus-zkFOL/zkFOL) at the commit above and the backend fork (github.com/Modulus-zkFOL/zinc-plus).

## Starting or upgrading a node

A new node: `docs/testnet-run.md` section 9.2, with an empty data directory, `--testnet`, and the three log lines of section 5 with the id above and genesis digest `396c9b7f...b402`. A node of `v0.2.0-testnet.1`: stop it, replace the jar, and start it on the same data directory.
