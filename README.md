# Modulus

A layer one chain whose contracts are first order logic predicates, and whose
state transitions are admitted by a zkFOL proof rather than by a script. The
proofs are Zinc+ proofs: succinct, and not zero knowledge. A proof can reveal
part of its witness (`docs/outstanding-actions.md` item 15).

Predicates are written and proved with
[zkFOL Plus](https://github.com/Modulus-zkFOL/zkFOL-Plus), which the documents
here call zkFOL because most were written before it took that name. zkFOL Plus
also has provers over prime and binary fields, some with private proofs. This
node verifies Zinc+ proofs only.

Modulus is a fork of the [Ergo](https://ergoplatform.org/) reference client. It
keeps everything Ergo ships that has nothing to do with scripting: Autolykos v2
proof of work, the peer to peer layer, AVL+ authenticated state, data inputs,
storage rent, and the block structure. What it replaces is the validator: where
Ergo evaluates an ErgoTree, Modulus checks a proof that a committed predicate
holds.

## Where the difference lives

The surgery is contained. Measured against `upstream-master` on 2026-12-15, in
production Scala: 20 new files of 3,250 lines, 19 of them in one package,
`org.ergoplatform.modulus`, and 38 of upstream's files touched, with 815 lines
added to them and 116 deleted. No upstream file is deleted, and 58 of the
tree's 355 files differ from upstream at all. It is a bypass, not a rewrite.

The one file to read first is
`ergo-core/src/main/scala/org/ergoplatform/modulus/ModulusInterpreter.scala`:
it is where ErgoScript stops being consulted.

- **`DIVERGENCE.md`** is the register of every deviation from mainline Ergo, one
  row each, with whether it changes consensus and whether it was measured or
  argued. Read it before assuming anything here behaves the way Ergo does.
- **`docs/ergo-surgery-map.md`** is the survey the work was planned from.
- **`docs/verifier-boundary.md`** is the contract the proof verifier answers to.
- **`docs/outstanding-actions.md`** is what is left.
- **`docs/review-guide.md`** lists the files where a mistake changes whether a
  spend is valid, and six mistakes this work has already made.
- **`docs/contracts-design.md`** is the design of box contracts, and
  **`docs/contracts-devnet-run.md`** is what was run of them.
- **`docs/testnet-run.md`** is how to run a testnet node, and
  **`docs/release.md`** is what the published release is and is not.
- **`branch upstream-master`** is Ergo at `5528ef56`, untouched, so
  `git diff upstream-master..main` is exactly what Modulus is and nothing else.

## What a contract can be, measured

A predicate is proved over a trace, and the proof has to reach the node inside a
transaction. Both ends are bounded, and the numbers below are measured rather
than estimated: zkFOL `analysis/PROOF_SIZE.md` has the method in section 2c, and
in section 2d the figures for zkFOL 0.7.0, the version behind the testnet's
second chain. The figures here are from 2d, measured on 2026-12-12 and 13.

- **A trace of 512 rows is the practical ceiling** for a register recurrence
  taken modulo a number, which commits 25 columns. Ergo's spending proof field
  holds 65535 bytes. A recurrence of 256 steps, on 512 rows, proves to 129138
  bytes, which deflates to 62542 and fits with 2993 to spare. One of 512 steps
  needs 1024 rows, proves to 171163, deflates to 85404, and is 19869 over. A
  length between the two has to be measured.
- **Rows are not the only axis.** The doubled `fibonacci` kernel is sixteen rows
  and 71 columns and already costs 50742 deflated, so a wide shallow predicate
  can come near the ceiling as a narrow deep one does.
- **Compression is not a lever you can count on.** Over these predicates it runs
  from about 3.7x on an eight row `hop` trace to about 1.7x on a 2048 row
  recurrence, because a shallow trace opens the same codeword positions repeatedly
  and a deep one does not.
- **A claim has to be public to mean anything.** Two witnesses of one predicate at
  one trace length emit byte identical specs: `hop(5)` and `hop(16)` differ only
  in a committed cell. A box pinned to the spec alone is opened by either. Naming
  the cell as a claim lifts it into a public column the verifier reads in the
  clear, and the box commits to spec and claim together.

Past that ceiling, a proof travels in the block's own section rather than in
the input: `PredicateProposition` version `0x02`, where the input carries the
proof's digest and the block's header commits to the section (`BlockProofs`,
`ProofResolver`). That works end to end. A spend of that form is in a block of
the testnet's first chain, and a node started with nothing synced past it
(`docs/testnet-run.md` 8.7).

## Box contracts

A box can also be locked by a contract: proposition versions `0x04` and `0x05`
commit to a rule and to a descriptor of the facts the rule reads, and the node
assembles the statement the proof must open from the spending transaction
itself, so a rule can depend on the height, on what the transaction pays, and
on who signed it. Ownership, signed payments and escrow have run end to end
on the testnet's configuration (`docs/testnet-run.md` 9.7 and 9.9), and vesting
on a devnet, refusals included. A chain reads contracts from the height
it names in `contractsFromHeight` and not before; the testnet's second chain
names 1. `docs/contracts-design.md` is the design and its decisions,
`docs/contracts-devnet-run.md` the runs, and `DIVERGENCE.md` rows 62 to 77
every change it made to the node.

## The Ergo names in this tree

Package paths and many type names still read `ergo`. That is not an oversight.
`org.ergoplatform` is a package the sigmastate dependency ships classes in, so
`ErgoBox`, `ErgoTree`, `ErgoAddressEncoder` and their neighbours are not this
repository's to rename. Renaming the rest would turn a 1,200 line diff against
upstream into a six figure one and forfeit the ability to take Ergo's security
fixes by merge. The names that a user or another node actually sees, the network
agent name, the node name and the artifact, say Modulus.

## Building and running

To run a node of the testnet, start at `docs/testnet-run.md`: the release
`v0.2.0-testnet.2` carries the node's jar and the verifier library, and the
runbook says what every operator must have identical and which three log lines
tell you a node came up on the right chain. It is a testnet release: not
audited, not a mainnet, and a chain that can be restarted from genesis
(`docs/release.md`).

Ergo's instructions below still apply to building. For a local multi node
network see `docs/devnet-run.md`, which also records the two things a modern
Docker needs that are not discoverable from the errors it gives you.

---

# Upstream: the Ergo reference client

Everything below is Ergo's own README, kept because its build and configuration
guidance is still accurate for this fork. Ergo is released under CC0 1.0; the
licence is at `LICENSE` and a copy with its digest at `docs/licenses/`.

*The World still needs for better money. Join us in this quest.* 

# Ergo

Welcome to the repository for the [Ergo Platform](https://ergoplatform.org/). Ergo is a Proof-of-Work cryptocurrency protocol that has been designed to offer a secure environment for new kinds of money, peer-to-peer interactions, trust-minimized financial tooling and derivatives. This repository contains the reference client, also known as the node, for Ergo.

The reference client is primarily written in Scala. While certain components of the protocol are implemented in other languages (for instance, [sigma-rust](https://github.com/ergoplatform/sigma-rust) is a Rust-based implementation of the ErgoScript cryptocurrency scripting language), the reference client provides the most complete and comprehensive implementation of the Ergo protocol at the moment.

## Key Features of Ergo

Ergo, while sharing some commonalities with Bitcoin as a UTXO Proof-of-Work cryptocurrency, stands out due to its unique design and features. It has been built from the ground up to achieve its goals 
, introducing several innovative elements:

* **ErgoScript**: A powerful contract language in the multi-stage extended UTXO model. More details can be found in the [ErgoScript whitepaper](https://ergoplatform.org/docs/ErgoScript.pdf).
* **Autolykos2**: A memory-hard Proof-of-Work function, providing enhanced security. Learn more about it [here](https://docs.ergoplatform.com/ErgoPow.pdf).
* Support for Stateless Clients: Ergo supports asymmetric stateless clients, based on [this paper](https://eprint.iacr.org/2016/994), and includes features like NiPoPoWs and hybrid modes.
* **Advanced Transactional Language**: Ergo introduces an [alternative transactional language](https://github.com/ScorexFoundation/sigmastate-interpreter) that is more powerful than Bitcoin Script and is designed to be safe against heavy validation attacks.
* **Innovative Fee Model**: Ergo implements an alternative fee model with a [mandatory storage-rent component](https://fc18.ifca.ai/bitcoin/papers/bitcoin18-final18.pdf ) (also known as demurrage). It provides truly fixed supply in the long-term, protection from UTXO dust bloating, and additional rewards stream for miners.

## Specifications

* [white paper](https://ergoplatform.org/docs/whitepaper.pdf) - a brief description of the protocol
* [ErgoScript white paper](https://ergoplatform.org/docs/ErgoScript.pdf) - describes ErgoScript, a Cryptocurrency Scripting Language Supporting Noninteractive Zero-Knowledge Proofs used in Ergo

More papers can be found at [docs.ergoplatform.com/documents](https://docs.ergoplatform.com/documents/).

## Security Assumptions

The Ergo client operates under certain assumptions about its environment:

* The execution environment is trusted. Although the seed is stored in an encrypted file, and the client's wallet attempts to purge the secret key from memory as soon as it is no longer needed, the client does not have defenses against side-channel attacks, memory scans, etc.
* Clocks are expected to be synchronized to a reasonable degree. If a block's timestamp is more than 20 minutes into the future, the block will be temporarily rejected. The client does not utilize NTP or other time synchronization protocols.

## Building and Running the Node and UI

For instructions on how to build and run the node and UI, refer to the [official documentation](https://docs.ergoplatform.com/node/install/). 

By default, the node processes all blocks from the genesis block. However, there are other options available that may be more suitable for hardware with limited resources.

* **Bootstrapping with a UTXO set snapshot:** This works similarly to Ethereum's snap-sync. The node first downloads a UTXO set snapshot from a secure point in the past, then downloads blocks following the UTXO set snapshot and applies them to the set. For more details and security proofs, refer to the ["Multi-mode cryptocurrency systems" paper](https://eprint.iacr.org/2018/129.pdf). To enable this feature add the following to your configuration file: 
```

ergo {
  ...
  node.utxo.utxoBootstrap = true
  ...
}
```

* The UTXO set snapshot bootstrapping can be further optimized by combining it with NiPoPoW (Non-Interactive Proofs of Proof-of-Work). This method allows for syncing the headers-chain in logarithmic time, as opposed to the linear time required by the standard SPV sync for headers. For more details, refer to the [NiPoPoW paper](https://eprint.iacr.org/2017/963.pdf).
```

ergo{
  ...
  node.nipopow.nipopowBootstrap = true
  node.utxo.utxoBootstrap = true
  ...
}
```

* The stateless mode provides full-node security without the need to hold the entire UTXO set. This is achieved through the methods detailed in the ["Improving Authenticated Dynamic Dictionaries, with Applications to Cryptocurrencies" paper](https://eprint.iacr.org/2016/994.pdf). In this mode, it's possible to download and validate an arbitrary-sized suffix of the blockchain. Here's an example of how to configure this mode:

```
ergo {
   ...
   node.stateType = "digest"
   node.blocksToKeep = 2160 # store and process last three days only
   node.nipopow.nipopowBootstrap = true   # compatible with NiPoPoWs 
   ...
}
```


For more detailed information on different modes of node operation, please visit [docs.ergoplatform.com/node/modes](https://docs.ergoplatform.com/node/modes).

## Testing Procedures

Ergo utilizes three types of tests: 

1) Unit and property tests: These can be run using the `sbt test` command.
2) Integration tests: These tests require Docker to be installed. Run them with the `sudo sbt it:test` command.
3) Bootstrapping tests: These tests are time-consuming as they verify that the node is syncing with the main network in various modes. Docker is also required for these tests. Run them with the `sudo sbt it2:test` command.

## Setting up the Project in an IDE

You can use either [IntelliJ IDEA](https://www.jetbrains.com/idea/) (Community or Ultimate edition) or [VSCode](https://code.visualstudio.com/) with the [Metals](https://scalameta.org/metals/) extension. 

Ensure that the project can be built with sbt before opening it in an IDE. You may need to resolve any dependency errors first.

To open the project in IntelliJ IDEA, select File / Open and navigate to the project folder. This will initiate the Project Import Wizard, which uses the SBT configuration (build.sbt file) to generate the project configuration files for IDEA. You can view the project configuration in the `File / Project Structure...` dialog. If the import is successful, you should be able to compile the project in the IDE. 

## Modules

This repository has modular structure, so only parts which are needed for an application could be used:

* [avldb](avldb/README.md) - implementation of authenticated AVL+ tree used in Ergo, with persistence
* [ergo-core](ergo-core/README.md) - functionality needed for an SPV client (P2P messages, block section stuctures, PoW, NiPoPoW)
* ergo-wallet - Java and Scala functionalities to sign and verify transactions

Using IntelliJ IDEA be sure to set Build Tools / sbt -> `sbt shell` / `use for` / builds, to avoid compilation errors

## Contributing to Ergo

Ergo is an open-source project and we welcome contributions from developers and testers! Join the discussion over [Ergo Discord](https://discord.gg/kj7s7nb) in #development channel, or Telegram: https://t.me/ErgoDevelopers. Please also check out our [Contributing documentation](https://docs.ergoplatform.com/contribute/).

## Frequently Asked Questions

For common queries, please refer to our [Frequently Asked Questions](FAQ.md) page.

