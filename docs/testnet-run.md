# Running a Modulus testnet node

The Modulus testnet is not Ergo's testnet. This fork replaces the validator, so
the two can never share a chain, and everything that identifies a network is its
own: the genesis, the magic bytes, the address prefix, and the verifier. A node
that gets any of those wrong is on a different network, usually silently.

Evidence labels: `[E]` executed here, `[S]` read from source, `[A]` argued.

## 1. The four things every operator must have identical

Consensus is not only the code. Two operators who agree on the jar and disagree
on any of these four are running two chains.

| What | Value | Where it comes from |
|---|---|---|
| network config | `src/main/resources/testnet.conf`, compiled into the jar | selected by the `--testnet` flag, **not** by `networkType` in your own file |
| genesis state digest | `396c9b7fadbc4e2f96ab3a86bdef133f82617bca22481e3231d4d8f40e53d8b402` | derived from the genesis boxes; printed at startup |
| verifier | `zkfol-native:zkfol-statement-v1/zinc-plus-66776a3` | the zkFOL library reports it; the config names it; the node checks |
| network magic | `[77, 79, 68, 84]`, ASCII `MODT` | `testnet.conf`; a wrong value means no handshake at all |

The address prefix is 48. Ergo uses 0 for mainnet and 16 for testnet, the Modulus
devnet uses 32, and 64 is reserved for a Modulus mainnet. An address minted here
cannot be spelled on any of them.

A node whose registered verifier does not match `chain.predicateVerifierId`
refuses every predicate spend rather than substituting its own answer. That is
deliberate: a node that guesses is a node that can split the chain.

## 2. Build

Java 8 and a Rust toolchain. The Rust compiler version is pinned inside the zkFOL
tree by `native/zkfol_zinc_plus/rust-toolchain.toml`; do not override it.

```sh
# 1. the verifier. Needs a zkFOL checkout; prints the id and the SHA-256.
bin/build-verifier.sh /path/to/zkFOL

# 2. the node
. ./env8.sh
sbt -batch "++2.12.20" assembly
```

`bin/build-verifier.sh` puts the library at `native/libzkfol_zinc_plus.so` and
prints three lines that belong in your notes:

```
library    : .../native/libzkfol_zinc_plus.so
sha256     : <64 hex>
id         : zkfol-native:zkfol-statement-v1/zinc-plus-66776a3
```

If the id differs from the table in section 1, your library is not this network's
verifier and the node will say so and refuse predicate spends. Rebuild from the
pinned zkFOL commit rather than editing the config to agree with your library.

**A differing sha256 is not a differing verifier** `[E]`. Two consecutive
`cargo build --release --locked` runs over the same commit, same toolchain, same
lockfile produced different bytes here: 7418576 against 7418632, differing in
`.strtab` and so in the ELF build id. The cause was not chased down; the fact is
enough. The sha256 therefore identifies one build, which is what you want when
checking that a library someone published is the one you received, and it is not
a way to confirm you compiled the same source. What pins the rules is the id and
the zkFOL commit.

Build it with `bin/build-verifier.sh` rather than `mix compile` `[S]`. Both
compile the same crate in release mode, but the script is the recipe the
published id and sha256 come from, it passes `--locked` so the lockfile rather
than today's resolution picks the dependency versions, and it puts the library
where the node and the image look for it. `mix compile` builds for the BEAM and
copies its result to `priv/native/`, which is a different file in a different
place.

The Docker image carries the library and points at it already; see `Dockerfile`.

## 3. Configure

`testnet/make-configs.sh` writes one config per node for a single machine. Read
`testnet/node.conf.template` before trusting it: it holds only local matters,
because everything consensus-bearing is in the jar.

```sh
bash testnet/make-configs.sh /home/user/testnet 3
```

Node 1 mines with `offlineGeneration = true`; nodes 2 and 3 validate only. On a
real deployment across machines, set `declaredAddress` to your reachable address
and put the other operators in `knownPeers`.

**Change the API key.** The template ships `blake2b256("hello")`, which is public.

## 4. Bootstrapping: there are no seed nodes

`knownPeers` in `testnet.conf` is empty and Ergo's seeds were deliberately not
inherited: pointing a Modulus node at them only wastes handshakes against a chain
with different magic bytes. The first operators name each other directly:

```
scorex.network.knownPeers = ["1.2.3.4:9023", "5.6.7.8:9023"]
```

Once the network has a stable node, its address can go into `testnet.conf` and be
released as a seed. Until then, a node with no peers and no `offlineGeneration`
sits at height 0 and looks broken. It is not; it has nobody to talk to.

## 5. Start, and check the three lines that matter

```sh
bash testnet/start-node.sh 1 /home/user/testnet
```

`--testnet` is what selects the network config **for a running node**.
`networkType = "testnet"` in your own file does not: `ErgoSettingsReader.readConfig`
takes the network file from `args.networkTypeOpt`, so a node started without the
flag comes up on Ergo's mainnet genesis and will never agree with anyone. This
cost real time to find, so it is stated twice.

**It is not the whole rule, and the other half cost more** `[S]`.
`ChainSettingsReader.read`, which is what every test that builds chain settings
uses, hardcodes the path:

```scala
val network = ConfigFactory.parseFile(new File("src/main/resources/testnet.conf"))
```

layered as user config over `testnet.conf` over `src/main/resources/application.conf`.
So `testnet.conf` is on the test path whatever any flag says, and a key the test
configs do not set is whatever this network chooses. Setting
`foundersInitialReward = 0` here dropped the treasury box from the genesis the
node suite is built on and broke about a hundred tests; the test configs now pin
that value rather than inherit it. Upstream code, unmodified, and it means
**a change to `testnet.conf` can retune the test suite**. Run the node suite, not
just `ergoCore`, after touching this file.

Three lines must appear in the log before you trust the node `[E]`:

```
INFO org.ergoplatform.ErgoApp$ - Modulus predicate verifier registered from the zkFOL
  library, as zkfol-native:zkfol-statement-v1/zinc-plus-66776a3.
INFO org.ergoplatform.ErgoApp$ - Modulus predicate verifier
  zkfol-native:zkfol-statement-v1/zinc-plus-66776a3 matches chainSettings.predicateVerifierId.
INFO o.e.n.state.ErgoState$ - Genesis UTXO state generated with hex digest
  396c9b7fadbc4e2f96ab3a86bdef133f82617bca22481e3231d4d8f40e53d8b402
```

What the alternatives mean:

| Line | Meaning |
|---|---|
| `No zkFOL library ...` | `-Dzkfol.library` unset or the file missing. The node refuses every predicate spend. |
| `Modulus STUB verifier registered ...` | a devnet test-vector file was found. It proves nothing. Never on a network holding value. |
| `predicateVerifierId is <id> but this node registered <other>` | your library is not this network's verifier. Rebuild, do not edit the config. |
| a different genesis digest | your chain settings are not this network's. Almost always a missing `--testnet`. |

To mine, the wallet must exist and be unlocked:

```sh
curl -sS -X POST http://127.0.0.1:9062/wallet/init \
  -H "Content-Type: application/json" -H "api_key: hello" \
  -d '{"pass":"<yours>","mnemonicPass":""}'
```

Stop with `bash testnet/stop-nodes.sh /home/user/testnet`, which kills by pid file
only and so can never kill your own shell.

## 6. Chain parameters, and why

Everything not about identity is Ergo's, unchanged, because it is known-good and
a testnet gains nothing from being different. What is not:

| Parameter | Modulus testnet | Ergo testnet | Why |
|---|---|---|---|
| `addressPrefix` | 48 | 16 | its own network. Section 1. |
| `blockInterval` | 10s | 45s | two hours from a cold genesis to a spendable reward, rather than nine. Ample margin over the 3.2ms to 7.9ms a predicate spend costs to verify on honest proofs. |
| `foundersInitialReward` | 0 | 7500000000 | there is nobody to pay, and the box would be locked by an ErgoScript vesting contract on a chain whose premise is that the validator is not ErgoScript. At zero the box is omitted rather than built with a negative value. Per-network: a mainnet may set whatever it likes. |
| `magicBytes` | `MODT` | `[2,3,2,3]` | no handshake with Ergo. |
| `knownPeers` | empty | Ergo's seeds | section 4. |
| `predicateVerifierId` | the zkFOL library id | absent upstream | section 1. |
| `noPremineProof` | placeholder strings that say they are placeholders | newspaper headlines | an offline build has no public data. A mainnet genesis must carry real unpredictable public data from its own date. |

`minerRewardDelay` stays at Ergo's 720 blocks. The emission curve is Ergo's,
unchanged: 75 coins a block for 525600 blocks, then 3 less every 64800.

Every one of these is in `DIVERGENCE.md`.

## 7. Spending a predicate box

A Modulus contract is a first-order logic predicate. The box commits to the whole
statement, and the spend carries the statement and a Zinc+ proof of it.

Author the spend in zkFOL, which returns the three things a spend needs:

```elixir
{:ok, spend} = Zkfol.Spend.build(pred, witness, claims: [{"n", 1, 2}], len: 2)
Zkfol.Spend.hex(spend)   # => %{commitment: ..., statement: ..., proof: ...}
```

The commitment is SHA-256 of the canonical statement encoding, so the box is
pinned to the statement and not merely to a hash somebody chose. Build the
address and the transaction with `devnet/ModulusTx.scala`, which also serves the
testnet:

```sh
JAR=$(ls -t target/scala-2.12/modulus-node-*.jar | head -1)
java -cp "$TOOL:$JAR" ModulusTx address  <commitmentHex> 48 3   # prefix 48, version 3
java -cp "$TOOL:$JAR" ModulusTx deflate  @proof.hex             # @file: argv holds 128 KiB
java -cp "$TOOL:$JAR" ModulusTx spend    <boxJson> <outAddr> <deflatedProofHex> <statementHex> <height>
```

Three proposition versions carry the proof differently, and the input's spending
proof field holds 65535 bytes, which decides between them. Version 1 carries the
proof raw and so cannot hold a real one. Version 3 carries it under raw DEFLATE:
the proof measured here is 161323 bytes raw and 19074 deflated `[E]`, so it fits.
Cost is charged on the inflated length, not the compressed one, so cheap
admission cannot buy expensive verification.

Version 2 does not put the proof in the transaction at all. The input names it by
32 byte digest and the proof travels separately: beside the transaction into the
mempool, then in the block's own proofs section, which the header commits to.
Nothing has to compress, because nothing has to fit in the input field.

```sh
java -cp "$TOOL:$JAR" ModulusTx address <commitmentHex> 48 2   # prefix 48, version 2
# spend reads the version off the input box and prints the right body for it:
# {transaction, proofs} for a version 2 box, a bare transaction otherwise
java -cp "$TOOL:$JAR" ModulusTx spend <boxJson> <outAddr> @proof.hex <statementHex> <height> 48
curl -X POST $API/transactions/withProofs -d @body.json    # not POST /transactions
```

`POST /transactions` cannot take a version 2 spend. It would decline it as an
unresolvable reference and have nowhere to learn the proof from, which is the
whole reason the second route exists. `testnet/spend-v2.sh` drives the flow end to
end, as `testnet/spend.sh` does for version 3.

## 8. What has actually been run `[E]`

2026-09-14, on the host in `docs/baseline.md` section 3. Jar
`modulus-node-6.0.5-33-78056e02`, verifier sha256 `791a88fd...1735e4`.

### 8.1 The chain exists and three nodes agree on it

```
node1: height 577 peers 2   (mining, offlineGeneration)
node2: height 577 peers 1   (validating)
node3: height 577 peers 1   (validating)
```

Nodes 2 and 3 were started against an empty data directory and synced the whole
chain from node 1 over P2P. All three printed the same genesis digest and the
same verifier line:

```
Modulus predicate verifier registered from the zkFOL library, as
  zkfol-native:zkfol-statement-v1/zinc-plus-66776a3.
Modulus predicate verifier zkfol-native:zkfol-statement-v1/zinc-plus-66776a3
  matches chainSettings.predicateVerifierId.
Genesis UTXO state generated with hex digest
  396c9b7fadbc4e2f96ab3a86bdef133f82617bca22481e3231d4d8f40e53d8b402
```

That is the check working end to end rather than in principle: the chain names a
verifier, the library reports one, and the node compares them. The devnet's
`unchecked` path is not what ran here.

### 8.2 Difficulty from a cold start, measured

The number in section 6 that surprises an operator. Measured on one machine, one
miner:

| height | difficulty | seconds per block over the epoch |
|---|---|---|
| 1 to 256 | 1 | 0.22 |
| 257 to 384 | 45 | 0.24 |
| 385 to 512 | 3687 | 4.4 |
| 513 on | 11884 | 25 to 55 |

The target is 10s. A cold chain at difficulty 1 makes its first epochs about
forty times too fast, so the retarget corrects hard and then overcorrects: 1 to
45 to 3687 to 11884, the middle step an 82x jump in one epoch. The chain is
correct throughout and settles, but between the overshoot and the next retarget
one machine is slower than the target rather than faster.

This is Ergo's classic difficulty rule, which has no per-epoch step limit; EIP-37
adds one and is mainnet-only and gated on a hardcoded height. `initialDifficultyHex`
stays at Ergo's `01` deliberately: it is what lets any machine bootstrap the
chain at all, which matters more for a testnet than a smooth first hour. Expect
the stretch, and prefer several miners from genesis over one.

### 8.2a Do not raise `internalMinersCount` `[E]`

The obvious response to 8.2 is more miner threads, and it makes things worse.
Ergo's internal miner races itself above one thread: a solution that arrives for
a candidate which has since been replaced fails `powScheme.validate`, and the
fallback at `CandidateGenerator.scala:262` does
`state.cachedPreviousCandidate.get` on a `None`, which kills the
`CandidateGenerator` actor. It restarts, and the work is gone.

Measured on the same node and the same chain:

| `internalMinersCount` | crashes | blocks mined | over | seconds per block |
|---|---|---|---|---|
| 3 | 76 | 3 | 12 minutes | 240 |
| 1 | 0 | 10 | 2.3 minutes | 14 |

Upstream code, unmodified here: the only Modulus edits to `CandidateGenerator`
are the interpreter it builds and the proofs section, and on a chain with no
predicate spends the header bytes it emits are byte-identical to upstream's. Use
an external miner to go wider; `internalMinersCount` stays at 1.

### 8.3 The predicate address at prefix 48

```
commitment 960c8a3ca32bec94c21b7213cdf9ea6630326d6626f55dbc425d1705d3f4a89d
version 1  ergoTree 0822bc01960c...  CC8CBwCFSuF1dbHmiLYohd9ft1nAwmPtLL3jMnLFZVLSnZhrJAeXdh7G
version 3  ergoTree 0822bc03960c...  CC8CBwG8wFhuhJ98AcBy7SJusvRNVbd7mdTR7McPmydpaZ1s59xRXvxS
```

Neither address decodes on Ergo mainnet, Ergo testnet or the Modulus devnet.

### 8.4 The verifier against the real proof

The real library, the real statement and the real proof, no chain involved:

```
statement  : 2581 bytes        proof : 161323 bytes
pins       : true              deflated : 19074 bytes, ratio 8.46, round trip true
real proof : true  in 6.0 ms
last byte  : false in 2.9 ms      first byte : false in 1.1 ms
truncated  : false in 0.4 ms      bent statement : false in 0.1 ms
```

Under four threads at once, 40 verifications of two known-good proofs, none
refused. That last line is a regression check rather than a formality: before
`runtime::WRITING` existed, 6, 13 and 18 of 40 came back refused on three runs,
because two verifications in flight crossed a spec global. `DIVERGENCE.md` row 40.

### 8.5 A real predicate spend, confirmed on the testnet `[E]`

The whole thing, on this chain rather than the devnet. `testnet/spend.sh` funded
a box at the real commitment, then submitted three transactions against it, in an
order chosen so each refusal means something: both bad proofs go first, while the
box is still in the UTXO set. A tamper sent after the box is already spent gets a
400 about a missing input, which says nothing about the verifier, and an earlier
run of this made exactly that mistake.

```
commitment 960c8a3ca32bec94c21b7213cdf9ea6630326d6626f55dbc425d1705d3f4a89d
address    CC8CBwG8wFhuhJ98AcBy7SJusvRNVbd7mdTR7McPmydpaZ1s59xRXvxS
proof      161323 bytes raw, 19074 deflated, proposition version 3
box        5872f28b0a51cc083bea7e284125a2e3f38aba27f42ca9ef3a7271c00d37d9f8
```

| Submitted | HTTP | Node's verdict | Box after |
|---|---|---|---|
| proof with one raw byte flipped, then deflated | 400 | `Success((false,50331))` | still unspent |
| empty proof | 400 | `Success((false,10000))` | still unspent |
| the real Zinc+ proof | 200 | accepted, mined | spent |

```
tx 22463a07037723c5b22509a4009dc1cf75b4927002602c04881aba32249b3e1c
node1 height 750   node2 height 749   node3 height 748
```

`50331` is `PredicateBaseCost` 10000 plus one unit per four bytes of the
**inflated** proof, 161323 / 4 rounded up: a compressed proof is priced by what
it costs to verify, not by what it costs to send. `10000` is the base alone, so
an empty proof is refused before anything is inflated and is not free to submit.
The tamper was applied before compression deliberately, so the bytes inflate
cleanly to 161323 and the refusal is the verifier's rather than the
decompressor's.

Node 1 mined the block; nodes 2 and 3 accepted it. All three run the same
verifier, checked against `chain.predicateVerifierId` at startup, and none
diverged.

All three submissions carry one transaction id. That is proof malleability, not a
mistake: `bytesToSign` strips proofs, so swapping a bad proof for a good one does
not move the id. It is why the statement travels in the context extension, which
the id does cover.

### 8.6 One tool bug this found

`ModulusTx spend` built its address encoder from
`ModulusNetworkEncoder.NetworkPrefix`, the devnet's 32, with no way to say
otherwise, so it could not decode a testnet output address:
`address is for network 0x30, not 0x20`. The prefix is an argument now. The
symptom is worth knowing because it does not look like itself: the tool wrote
nothing, the script posted an empty body, and the node answered
`400 Request entity expected but not supplied` three times, which reads exactly
like three refusals and is not one. `testnet/spend.sh` now refuses to post an
empty transaction.

### 8.7 A version 2 spend, confirmed, and a fresh node syncing past it `[E]`

2026-09-14, same host. Jar `modulus-node-6.0.5-54-e41c0763`, three nodes,
`testnet/spend-v2.sh` against the same predicate as 8.5: `hop_64`, commitment
`960c8a3c...d3f4a89d`, proof 161323 bytes raw and **not compressed at all**,
because a version 2 input carries a 32 byte digest instead of the proof.

| Submission to `POST /transactions/withProofs` | HTTP | Node's answer |
|---|---|---|
| tampered proof, last byte flipped, box unspent | 400 | `Scripts of all transaction inputs should pass verification ... Success((false,50331))` |
| no proof at all, same box | 400 | `... Success((false,10000))` |
| the real proof, same box | 200 | tx `248388ce...6b72e21a` |

The order matters for the same reason it did in 8.5: both refusals are against a
box still in the UTXO set, so neither is a missing input dressed up as a verdict.
The cost in the first refusal is 50331 and in the second 10000, which is the
difference between verifying a well formed proof and refusing an empty field.

The block that carried it, `1f2de6d3...c4948f6d`, height 995:

```
header unparsedBytes : 01c4db18c3239e74c6fc9097701d8d68fa3e336b6421d1c2f8d3b58b8240e64fac
proofs section       : 1 proof, 161323 bytes
section digest       : c4db18c3239e74c6fc9097701d8d68fa3e336b6421d1c2f8d3b58b8240e64fac
transactions         : 3
```

The `01` is the Modulus tag and the rest is the section digest, byte for byte.
The commitment is inside the Autolykos preimage, so the miner solved for exactly
this block. Nodes 2 and 3 received the block and its section over P2P and
accepted both.

Then node3's data directory was deleted entirely and it was restarted with
nothing: no history, no state, no wallet. It synced all 996 blocks from its
peers, requested the type 110 section, validated the version 2 spend and refused
nothing `[E]`. A fresh node bootstrapping past a spend authorised by a proof it
had to fetch separately is the strongest end to end evidence available, and it is
what closes the reachability of the referenced format.

One thing this found, and it is the same bug as 8.6 in a new place: a raw proof is
322646 characters of hex, past the 128 KiB Linux allows in one argv entry, so
`spend` has to be handed `@proof.hex` rather than the hex itself. Version 3 hides
this because it deflates first and squeaks under the limit; version 2 never
compresses and so always hits it. `testnet/spend-v2.sh` passes the file.
