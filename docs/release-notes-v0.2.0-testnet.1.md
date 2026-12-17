The node and the zkFOL predicate verifier for the Modulus testnet's second chain.

**Not audited** (an external audit is in progress), **not a mainnet**, and a testnet can be restarted from genesis.

## What is in it

- **The second chain.** `testnet.conf` names the verifier of zkFOL's public compiler line, which reads statement version 2, network magic `MOT2`, and reads contracts from block 1 (`DIVERGENCE.md` rows 75 to 77). The genesis state digest is the first chain's, `396c9b7f...b402`; the magic is what keeps the two chains apart.
- **Box contracts.** A box can be locked by a contract (proposition versions 4 and 5) whose rule reads facts about the spending transaction, and a contract can ask who signed (rows 62 to 74). Vesting, ownership, signed payments and escrow ran end to end on a devnet with this verifier library: 81, 34, 27 and 76 checks, all as expected (`docs/contracts-devnet-run.md` section 18, on the commit before the header-race fix was merged in).
- **A crafted proof is refused** instead of stopping the node. The verifier's backend is `Modulus-zkFOL/zinc-plus`, a fork of `mariari/zinc-plus` at `55bf115` with three fixes (row 79).
- **A header race fixed** that could leave a mining node on its own fork (row 78).

## Pinned

| | |
|---|---|
| node commit | `ff5767e168c0622b123b51304b14191b7f391e82` (this tag) |
| zkFOL commit the verifier is built from | `c3df89abb745c3e08652a45d16c76c9062b18cde`, on zkFOL `main` |
| verifier backend | `Modulus-zkFOL/zinc-plus` at `ad21f9e522cdcc21e82e81963d636c27ccad5594`, on its `base` |
| verifier id | `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e` |
| toolchains | rustc 1.91.0 for the verifier; Scala 2.12.20 and OpenJDK 1.8.0_514 for the node |

## Files

| File | sha256 |
|---|---|
| `modulus-node-0.2.0-testnet.1.jar` | `35435ec1ac9815379f3aaa65810a7184f1479d86173da82f007ea7938e32daf8` |
| `libzkfol_zinc_plus.so` | `75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c` |

`MANIFEST.txt` records what built them. The verifier library is not byte reproducible: a build of your own from the commits above reports the same id with another checksum. The id and the zkFOL commit pin the rules a node enforces, and `chain.predicateVerifierId` in `testnet.conf` must equal the id.

The library is for Linux on x86_64. Building it yourself needs zkFOL (github.com/Modulus-zkFOL/zkFOL) at the commit above and the backend fork (github.com/Modulus-zkFOL/zinc-plus).

## Starting a node

`docs/testnet-run.md` section 9.2: an empty data directory, `--testnet`, and the three log lines of section 5, with the id above and the genesis digest above. A node whose library reports another id says so at startup and refuses every predicate spend.
