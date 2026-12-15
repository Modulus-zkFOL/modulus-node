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
| verifier | `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e` | the zkFOL library reports it; the config names it; the node checks |
| network magic | `[77, 79, 84, 50]`, ASCII `MOT2` | `testnet.conf`; a peer with another value is dropped at the handshake |

**This is the testnet's second chain.** The first named the verifier
`zkfol-native:zkfol-statement-v1/zinc-plus-66776a3` and the magic `MODT`, and
everything in section 8 was run on it. The second names the library of zkFOL's
public line and starts from its own first block: section 9 says what changed,
what an operator does, and what was rehearsed. The genesis state digest is the
same on both, so it no longer tells the two apart. The verifier line and the
magic do.

The address prefix is 48. Ergo uses 0 for mainnet and 16 for testnet, the Modulus
devnet uses 32, and 64 is reserved for a Modulus mainnet. An address minted here
cannot be spelled on any of them.

A node whose registered verifier does not match `chain.predicateVerifierId`
refuses every predicate spend rather than substituting its own answer. That is
deliberate: a node that guesses is a node that can split the chain.

## 2. Get the node and the verifier, or build them

**The release.** A release on the repository's releases page carries the two
files a node of the second chain runs, with their checksums and a manifest of
what built them. `v0.2.0-testnet.1` is published. `v0.2.0-testnet.2` is that
node with mining by several nodes mended (section 4) and the same verifier
library, byte for byte: it was built and rehearsed on 2026-12-15 (9.14) `[E]`
and is the owner's to publish, and `docs/release.md` says where that stands.

```sh
sha256sum -c SHA256SUMS
# modulus-node-0.2.0-testnet.2.jar: OK      (0.2.0-testnet.1 in the first release)
# libzkfol_zinc_plus.so: OK
```

The four files of `v0.2.0-testnet.1` as GitHub serves them were downloaded
again on 2026-12-15, they are byte for byte the files built from the tag, and a chain was run on them
(9.9) `[E]`. The node needs a Java runtime: Java 8 is what it is built and
tested with, and one node of 9.9 ran on Java 21 `[E]`.

The library is for Linux on x86_64 and asks for glibc 2.34 or newer `[E]`, the
highest symbol version in it; by their published versions that is Ubuntu 22.04,
Debian 12 or RHEL 9 and later. It is built for the plain x86_64 instruction
set: the only wider code in it is BLAKE3's three AVX routines, which BLAKE3
picks at run time `[E]`. Where it cannot be loaded, the node says
`No zkFOL library ...` at startup (section 5) and refuses every predicate
spend, and the way out is to build the library on that system, below. With the
two files in hand, go to section 3.

**Building them yourself** needs Java 8, sbt and a Rust toolchain. The Rust
compiler version is pinned inside the zkFOL tree by
`native/zkfol_zinc_plus/rust-toolchain.toml`; do not override it. The zkFOL
commit of the release is `c3df89abb745c3e08652a45d16c76c9062b18cde`, and the
node's is the tag.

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
id         : zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e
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
The node holds the hash and not the key: put the Blake2b-256 of a key of your own
in `scorex.restApi.apiKeyHash`, and send the key itself in the `api_key` header.

```sh
python3 -c "import hashlib, sys; print(hashlib.blake2b(sys.argv[1].encode(), digest_size=32).hexdigest())" '<your key>'
```

For `hello` that prints the template's value, `324dcf02...72cf`, and so does the
node's own `/utils/hash/blake2b` `[E]`. The scripts under `testnet/` send `hello`
unless `API_KEY` is set. The template binds the API to `127.0.0.1`; a config of
your own that leaves `restApi.bindAddress` out binds it to every interface.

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

**One node starts the chain, and only one** `[E]`. `offlineGeneration = true`
lets a node mine with nobody to hear it, which the first node needs and no
other node does. Two nodes that each began a chain that way do not come
together: started apart from the release's files, they were at blocks 401 and
384 of two chains when one was told of the other, and four minutes later at 458
and 418 of the same two, each counting the other as its peer (section 12 of the
evidence file of 9.9). Neither log holds an error. The node with more work
logs `Extension is empty while comparison is younger` for as long as it lasts,
86 times in those four minutes: a node answers a peer from a header the two
share, and two chains with different first blocks share none `[S]`.

So one operator starts the first node with `offlineGeneration = true`, and
every other node, mining or not, starts with it `false` and with a node of the
chain among its `knownPeers`. The two extra mining nodes of each rehearsal were
started that way and mined on the one chain `[E]`. A node that began a chain of
its own is brought back by stopping it, deleting its `.ergo` directory and
starting it with the setting off.

To tell, compare `genesisBlockId` in `/info`: it is the id of the node's block
1, and every node of one chain reports the same one `[E]`. The genesis state
digest of section 1 cannot tell, since it is the same before any block exists.
So the id of the first block is worth publishing to every operator as soon as
the first node has mined it.

**How many nodes mine** `[E]`. A chain with one mining node wastes none of its
work: as the only miner, node 1 of 9.9 sent 513 solutions for 513 blocks. With
three nodes mining on the release, 162 of 379 heights held more than one
block, a node went 68 blocks without making one, nodes reorganised up to 14
blocks deep, and the miners' logs filled with `None.get` (9.9). It stayed one
chain and every transaction sent was mined.

Two things are behind that, and 9.10 has them apart. The internal miner sent
each solution several times, and its generator ended on the late copies. That
is mended by `DIVERGENCE.md` rows 84 to 86, which the release
`v0.2.0-testnet.1` does not have. And a node of that release announces a
block it has mined before it has stored it, so the other nodes often wait
`scorex.network.deliveryTimeout`, 10 seconds, for the block's body, on a chain
whose blocks are 10 seconds apart. That is what makes the competing blocks:
with the miner mended and nothing else changed, 74 of 110 heights held more
than one block. It is mended by `DIVERGENCE.md` row 87, where a node announces
a mined block once it has applied it: 1 of 110 (9.11). Without that change,
`scorex.network.deliveryTimeout = 2s` in each node's file had 23 of 110.

So with both mended, three nodes mining on one machine made a smooth chain.
`v0.2.0-testnet.2` is built with both, and the rehearsal of its own files had
no height of 238 with a second block (9.14). The release `v0.2.0-testnet.1` has
neither. On it, one mining node makes no
competing blocks and the other nodes hold each block about 10 seconds after it
was mined, and several mining nodes make what 9.9 saw. All of this was measured
on one machine, which is the worst case for the second thing (9.10).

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
  library, as zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e.
INFO org.ergoplatform.ErgoApp$ - Modulus predicate verifier
  zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e matches chainSettings.predicateVerifierId.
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
| `predicateVerifierId is unset`, and a different genesis digest, with `--testnet` given | another node on this machine was started in the same instant. Stop this one, delete its `.ergo`, start it again. |

That last one is one machine's trouble and not a network's `[E]` (9.10). A node
copies its network's config out of the jar to `java.io.tmpdir/testnet.conf`
before it reads it, so of two nodes started together one can read an empty file
`[S]`. It still logs `Running in testnet network mode`. Start nodes on one
machine one at a time.

To mine, the wallet must exist and be unlocked:

```sh
curl -sS -X POST http://127.0.0.1:9062/wallet/init \
  -H "Content-Type: application/json" -H "api_key: hello" \
  -d '{"pass":"<yours>","mnemonicPass":""}'
```

The answer is the wallet's mnemonic, once: keep it, and keep it out of any log.
After every restart the wallet is locked again, and a mining node does not mine
until it is unlocked `[E]` (9.9): its log says `Miner can't load secret key from
wallet: Wallet is locked` every four seconds until then.

```sh
curl -sS -X POST http://127.0.0.1:9062/wallet/unlock \
  -H "Content-Type: application/json" -H "api_key: hello" \
  -d '{"pass":"<yours>"}'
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
| `magicBytes` | `MOT2` | `[2,3,2,3]` | no handshake with Ergo, nor with the testnet's first chain, which was `MODT`. |
| `knownPeers` | empty | Ergo's seeds | section 4. |
| `predicateVerifierId` | the id of the library zkFOL's public line builds | absent upstream | section 1, and section 9 for why it moved. |
| `predicateOnlyFromHeight` | 1 | absent upstream | a box is locked by a predicate, by a few propositions the protocol spends itself, or, with the next row, by a key. `DIVERGENCE.md` row 61. |
| `contractsFromHeight` | 1 | absent upstream | contract boxes, a key's own boxes and signatures from the first block. Section 9.1, row 77. |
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
proof raw, so it holds a proof only if the proof is shorter than that. Version 3
carries it under raw DEFLATE. On the first chain the proof measured was 161323
bytes raw and 19074 deflated `[E]`: version 3 held it and version 1 could not. On
the second chain the same predicate's proof is 46506 bytes raw and 12895 deflated,
and a box of each version was spent with it `[E]` (section 9.4). Another
statement's proof is another size: a vesting spend's is 96417 bytes on the same
line (`docs/contracts-design.md` section 11.1), past what a raw field holds. So
version 1 is for a proof that has been measured, and version 3 is the one to
reach for. Cost is charged on the inflated
length, not the compressed one, so cheap admission cannot buy expensive
verification.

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

**On the testnet's first chain.** Everything in this section was run under the
verifier `zkfol-native:zkfol-statement-v1/zinc-plus-66776a3` and the magic
`MODT`, with statements zkFOL 0.5.0 wrote. It is kept as it was written. What
was run on the second chain is section 9.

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

One thread on each of several nodes meets the same fault, since a peer's block
replaces a candidate as a second thread's does, and 9.9 has where the late
solutions come from: the mining thread sends each solution once for every
candidate it was handed since its last one.

**Mended since, and `v0.2.0-testnet.2` is built with it**. The release
`v0.2.0-testnet.1` does not have it: `DIVERGENCE.md` rows 84 and 85, and 9.10 has
three nodes mining with them. The table above was measured before them and not
again. The setting still buys nothing: every thread of a node starts at nonce 0
with the same candidate and the same key, and under Autolykos 2 a nonce's hit
does not depend on which thread tries it, so more threads search the same
nonces `[S]`.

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

## 9. The second chain: the testnet on the public compiler line

Branch `claude/testnet-public-line`, 2026-12-13. The owner's choice, put in
`docs/contracts-design.md` decision 16: the testnet moves to the verifier of
zkFOL's public line by starting again from genesis, where the other way was to
keep the chain and carry both verifier libraries on every node.

Nothing in this section restarted a network. What was run is a rehearsal: one
machine, every node a process on loopback (9.3).

Since 2026-12-15 the second chain's node and verifier are release
`v0.2.0-testnet.1`, cut from `main` at `ff5767e` (`docs/release.md`), and 9.9
is the rehearsal of the files as published. `v0.2.0-testnet.2`, built from
`main` at `18176d4` the same day, is that node with `DIVERGENCE.md` rows 84 to
89 and the same verifier library, and 9.14 is its rehearsal. 9.12 is the
rehearsal of a first build, which was set aside for the fault it found. The
release is not published at the time of writing.

### 9.1 What changed, and what did not

| | First chain | Second chain | `DIVERGENCE.md` |
|---|---|---|---|
| verifier | `zkfol-native:zkfol-statement-v1/zinc-plus-66776a3` | `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e` | rows 75 and 79 |
| backend the library is built on | `mariari/zinc-plus` at `66776a3` | `Modulus-zkFOL/zinc-plus` at `ad21f9e`: `55bf115` and three fixes | row 79 |
| statements | version 1, as zkFOL 0.5.0 writes them | version 2, as zkFOL 0.7.0 writes them | row 74 |
| backend's projecting prime | fixed | drawn from the transcript | `[S]`, the design's section 11.1 |
| network magic | `MODT` | `MOT2` | row 76 |
| zkFOL commit the library is built from | `1f710154` | `c3df89a`, branch `claude/public-line` | |
| genesis state digest | `396c9b7f...b402` | the same | |
| address prefix, block interval, emission, rule 312 from height 1 | | the same | |
| `contractsFromHeight` | unset | 1 | rows 69 and 77 |

The verifier is the reason. The first chain's backend builds its field from one
fixed prime, and the public line's draws the prime from the transcript after
the witness commitments `[S]`, which is what the design gives as the reason for
the port (its section 11.1). Moving to that backend is moving to another
statement format with it, and each library answers no to the other's
statements `[E]`.
A predicate box is locked to the digest of its statement, so a box of the first
chain can never be opened by the second chain's verifier. There is nothing to
carry over, and nothing is.

The magic changed because the genesis did not. With one genesis state, the
first chain's blocks are valid on the second up to the first that spends a
predicate box, and its headers are valid all the way, since no verifier is
asked about a header. So two nodes with different verifiers share a chain until
the first predicate spend and part there. That was seen `[E]`: a node of this
branch with the first chain's library followed the rehearsal's chain for 726
blocks and refused block 727 (9.3). A restarted node that peered with a node
still on the first chain would be the same case from the other side: it would
be offered more work and would follow it `[A]`. With other magic the two drop
each other at the handshake `[E]` (9.3). The magic is a commit of its own on
the branch, so it can be dropped without the rest.

Other magic does not make another genesis. A chain with its own genesis state
would be apart from the first by construction, with no handshake to rely on.
That is a consensus parameter, nobody asked for it to change, and it has not.

`contractsFromHeight` is 1, named on the owner's decision after the rehearsal
of 9.3 showed what an unnamed one costs (row 77). It is one height for three
things: a box of proposition version 4 or 5 is a contract (rows 64 to 67),
rule 312 admits an input under a bare public key (row 72), and a contract may
ask who signed (row 73). Rule 312 is on from the first block as well, so
without the height a wallet's change, a box under its key, could not be spent,
and a wallet's second ordinary payment was refused `[E]` (9.5). Named at the
restart, it holds from block 1, no block of the chain is judged under two
rules, and no operator has to upgrade by a date. 9.7 has the configuration
rehearsed with it.

### 9.2 What an operator does

Nothing in this tree restarts a network. These are the steps, and every
operator takes them or is on another chain.

**A crafted proof is refused, from row 79.** The libraries this branch named
before ended on a crafted proof, and so did any node that verified one
(`docs/verifier-boundary.md` 6.2). The library step 1 builds refuses those
proofs and its node stays up (6.3, and 9.8 here). What 6.3 leaves open, the
work a crafted proof's bytes can ask for among it, is there for whoever decides
when this network opens to everyone.

1. Take the verifier of the release, `libzkfol_zinc_plus.so`, the same file in
   `v0.2.0-testnet.1` and `v0.2.0-testnet.2`,
   and check it against the release's `SHA256SUMS` (section 2). Or build it
   from the pinned zkFOL commit, and check the id.

   ```sh
   bin/build-verifier.sh /path/to/zkFOL      # a checkout of c3df89a
   # id : zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e
   ```

   cargo fetches the backend from `Modulus-zkFOL/zinc-plus`. While that
   repository is private, cargo needs credentials that can read it, for
   instance `CARGO_NET_GIT_FETCH_WITH_CLI=true` and a git credential helper
   with access to the organization's repositories. A library of your own build
   has another checksum than the published one and the same id (section 2).

2. Take the node of the newest published release and check it the same way:
   `modulus-node-0.2.0-testnet.2.jar` once `v0.2.0-testnet.2` is published
   (`docs/release.md`), `modulus-node-0.2.0-testnet.1.jar` until then. Or build
   it from the release's commit, `ff5767e` for the first and `18176d4` for the
   second.

   ```sh
   . ./env8.sh
   sbt -batch "++2.12.20" assembly
   ```

3. Start from an **empty data directory**. A node does not check again what it
   has stored: restarted with the other library on a directory that held four
   blocks that library refuses, a node came up at its stored height and went
   on `[E]` (9.3). A node started on a first-chain directory is the same thing
   with the libraries the other way round, and goes on from the first chain's
   tip `[A]`. The magic is no help there, because that node speaks the new
   magic. Delete `.ergo` under the node's directory, wallet included, since the
   wallet's record is of the first chain's boxes `[A]`, or point the node at a
   new directory.

4. Start with `--testnet`, and read the three lines of section 5. The verifier
   line must name `zkfol-statement-v2`. A node that says
   `predicateVerifierId is ... but this node registered ...` has the first
   chain's library: it refuses every predicate spend and stops at the first
   block that carries one `[E]` (9.3).

5. Name your peers by hand, as section 4 says. A node of the old release
   cannot be one of them: it is dropped at the handshake.

6. Statements and proofs come from the same zkFOL commit as the library. A
   spend built by zkFOL 0.5.0 is a version 1 statement and opens nothing here.
   `testnet/hop-spend.exs` writes the three files `testnet/spend.sh` and
   `testnet/spend-v2.sh` read, from whichever checkout it is run in.

7. If a node falls behind its peers and its log calls a header they hold
   `permanently invalid`, restarting it is not enough: stop it, delete
   `history` and `state` under `.ergo`, keep `wallet`, and start it again
   (9.5). A node built with row 78, which `main` carries, does not refuse a
   header that way.

### 9.3 What was rehearsed `[E]`

2026-12-13, 14:15:50 to 15:39:05 UTC, on one machine: Intel Xeon @ 2.30GHz, 4
cores, 15 GiB, Linux 6.18.44, OpenJDK 1.8.0_514. Jar
`modulus-node-0.0.0-624-3286511c`, built at `3286511`, sha256 `1af5620f...9ab6e`.
Verifier library built from zkFOL `38cca7b`, sha256 `68a9d699...4339`. The log
lines and the scripts' output are in
`docs/devnet-evidence/testnet-second-chain-rehearsal.txt`.

`testnet/make-configs.sh` and `testnet/start-node.sh` started the nodes, so
every one of them ran with `--testnet` and read `testnet.conf` from the jar.

| What ran | What it did |
|---|---|
| Three nodes of this branch, from genesis. Node 1 mined; nodes 2 and 3 validated, and mined as well from block 516. | Each registered `zkfol-native:zkfol-statement-v2/zinc-plus-55bf115`, logged that it matches `chainSettings.predicateVerifierId`, and generated the genesis digest `396c9b7f...b402`. The chain reached block 820. Node 2 was off it from block 785 until its history was deleted (9.5). |
| A node of the old release dialling node 1: this tree at `c70d4b7`, with the first chain's configuration and library. | A handshake went each way and both sides logged `Enforced to abort communication`, 14 times in the minute it ran. It stayed at no height with no peer. |
| Two nodes of the old release, as the control. | They peered with each other, 1 peer each. |
| A node of this branch with the first chain's library. | `predicateVerifierId is ...v2... but this node registered {...v1...}, so every Modulus predicate spend will be rejected`. It followed the chain for 726 blocks and refused block 727, the first with a predicate spend, at `Success((false,21627))`. It was still at 726 when the others were at 820. |
| A node of this branch started with an empty directory, with node 1 at height 770. | A minute later it was at 772 and node 1 at 773. It asked for and got the proofs section of block 750 (type 110), and its log calls nothing invalid. |
| That node stopped at 777 and started again on its directory with the first chain's library. | It came up where it had stopped, with four blocks in its directory that its library refuses, and followed the chain to 784. It refused block 785, which carries one more predicate spend. |

Difficulty from the cold start, from node 1's log:

| height | difficulty | seconds per block | mining nodes |
|---|---|---|---|
| 1 to 256 | 1 | 0.22 | 1 |
| 257 to 384 | 45 | 0.23 | 1 |
| 385 to 512 | 3915 | 4.64 | 1 |
| 513 to 640 | 11928 | 14.33 | 1 to block 516, then 3 |
| 641 to 768 | 12533 | 13.38 | 3 |
| 769 to 820 | 13153 | 14.43 | 3 to block 784, then 2 (9.5) |

The shape is 8.2's again: 1, 45, 3915, 11928. Block 721, where the first
reward can be spent, came 59 minutes 34 seconds after block 1. The three mining
nodes shared four cores, so this says nothing about three machines.

### 9.4 The spends `[E]`

The predicate is `hop` at 64 hops, the one 8.5 spent, written by
`testnet/hop-spend.exs` in a checkout of zkFOL `38cca7b`:

```
commitment 26d78155cd0ce0607caf1aa66a32043d7ba8dab88ca715c37ca65048800923b8
statement  2309 bytes, version 2        proof 46506 bytes
version 3  CC8CBwFHxciFwwh47ju5NUnZip8SWjkAxGvkZkLWZM6kP8d71jhQZBCN
version 2  CC8CBwDMDSUov6GNtc5VfaCwiroqjpdZEdDugxhST6x4V8y6dF5Lh4Wy
version 1  CC8CBwBQUGFMtEqhfUFuxfdKiuVExuWwWyX4pB4NLroNb9K6EkWdZhXc
```

Each run funded a box of 10 ERG and sent three transactions against it in the
order of 8.5, the two bad ones while the box was still unspent.

| Box | How the proof travels | Tampered proof | No proof | Real proof | Spend |
|---|---|---|---|---|---|
| version 3 | deflated in the input, 12895 bytes | 400, `(false,21627)` | 400, `(false,10000)` | 200 | 15404 bytes, block 727 |
| version 2 | beside the transaction; the input holds its 32 byte digest | 400, `(false,21627)` | 400, `(false,10000)` | 200 | 2540 bytes, block 750 |
| version 1 | raw in the input, 46506 bytes | 400, `(false,21627)` | 400, `(false,10000)` | 200 | 49016 bytes, block 759 |
| version 3, with the script as committed | deflated in the input, 12895 bytes | 400, `(false,21627)` | 400, `(false,10000)` | 200 | 15404 bytes, block 766 |

`21627` is `PredicateBaseCost` 10000 plus one unit for each four bytes of the
proof as the verifier reads it, 46506 / 4 rounded up. It is the same for the
three versions, because a deflated proof is charged at its inflated length.

The block that carried the version 2 spend, `dc0eafa9...33567be0`, height 750:

```
header unparsedBytes : 01fb9f0697698a84ad11a1a16996c45eb5c68e3cf520abf6978b5844a8786c97d9
proofs section       : 1 proof(s), 46506 bytes
section digest       : fb9f0697698a84ad11a1a16996c45eb5c68e3cf520abf6978b5844a8786c97d9
```

Version 1 held this proof because it is shorter than the 65535 bytes the field
holds. The first chain's proof of the same predicate was 161323 bytes and was
not.

### 9.5 What the rehearsal found

**A wallet's second payment is refused** `[E]`. The first run of
`testnet/spend.sh` funded its box with the wallet's `payment/send`, as on the
first chain, and it went through: the wallet held matured rewards and nothing
else. The next funding came back 400:

```
Every input must be locked by a zkFOL predicate, except the propositions the
protocol spends itself. 602e8b8b...26174559: #1 is locked by ErgoScript
```

By then the wallet held two boxes under its own key, the change of the first
funding and what the first spend paid back. A wallet adds the smallest boxes it
holds to a payment until the payment has three inputs `[S]`
(`ReplaceCompactCollectBoxSelector`, `optimalInputs = 3`), so one of the two
went in, and rule 312 refuses an input under a public key on a chain with no
contract height (rows 61 and 72). The node built the transaction and refused it
itself, so nothing was sent and nothing was lost. `testnet/fund.sh` now does
the funding for both scripts and names one matured reward as the only input,
and the four runs after it went through.

That is the configuration doing what it says. It is also what an operator meets
on the second payment from any wallet, and it ends at the height a chain reads
contracts from, if one is named. The second chain names one from block 1 since
(row 77), and its rehearsal saw a wallet's second payment, its own change among
its inputs, mined `[E]` (9.7).

**A header refused by a race, and a node that stays on its fork.** `[E]` for
what happened, `[S]` for why. The code is upstream's and this tree has not
changed it.

Three blocks were mined at height 784. Node 2 was on one of them when node 1
sent it another and, 25 ms later, that block's child, the header of block 785:

```
Modifier 227b58d5...42b35d6f is permanently invalid
MalformedModifierError: A header height should not be older than current
  height minus <config.keepVersions>. None
```

Nodes 1 and 3 hold that header as valid. `None` is the parent's height as node
2 read it. `HistoryStorage.insert` writes a header and then its indexes, one
store after the other. The synchronizer checks an arriving header on its own
thread (`validateAndSetStatus`) while the view holder writes, and rule
`hdrTooOld` reads the parent's height from the index. Caught between the two
writes, it finds the parent and no height, fails, and the synchronizer marks
the child invalid for good and penalizes the peer that sent it.

Node 2 then mined three blocks alone. Restarting it changed nothing in 3
minutes 40 seconds: it logged `Parent header with id ... is not defined` 18
times and was at 787 on its own fork with the others at 814. That is the second
half. A node answers a peer's sync message from the first header in it that the
node has ever seen, on its best chain or off it (`commonPoint`), and node 1 had
seen node 2's own blocks. So node 1 sent what follows height 787 on its chain,
and node 2 never got blocks 785 to 787 of it.

What brought it back: stop it, delete `history` and `state` under `.ergo`, keep
`wallet`, start it. It was at 819 with the others 75 seconds later.

It happened once, in a rehearsal where three nodes mined on one machine for 70
minutes and each logged 30 to 41 competing headers. A node that does not mine
stays on the block it was on, and after a restart the first header its peer
sends is the one it refused, whose parent it holds. So a restart should be
enough there `[A]`. It is a liveness fault of one node: the chain went on, and
no node accepted anything the others refuse.

The first half is fixed by row 78, written on `claude/header-race` and merged
into `main`: rule `hdrTooOld` takes the parent's height from the parent header,
which the validator holds, where it read it back from the index written after
the header. `HeaderParentHeightSpecification` builds the state the node was
caught in, a parent stored and its index not yet, and against upstream's line
it fails with the message node 2 logged, `None` included; with the fix it
passes `[E]`. The second half, a peer answering from fork blocks it has seen,
is unchanged. With the first half fixed, what put node 2 there is gone; a node
that mined on past a header it never received could meet the second half
still `[A]`, and deleting its history and state is the way back.

**Several mining nodes meet the fault of 8.2a** `[E]`. Each node ran one miner
thread, and with three nodes mining the same fallback failed:
`NoSuchElementException: None.get` 1437 times on node 1, 1188 on node 2 and 20
on node 3. A peer's block replacing the candidate under a solution on its way
would do what a second thread did in 8.2a `[A]`; why node 3 saw so few was not
looked into. The generator restarts each time and the chain kept the pace of
9.3. So 8.2a's advice holds for one node's threads, and 8.2's advice to start
with several miners comes with this noise in the miners' logs.

### 9.6 Not run

- A network. Every node was on one machine, on loopback.
- A first-chain data directory under this jar. Step 3 of 9.2 rests on the same
  thing with the libraries swapped.
- A node of this branch peering with a first chain that holds predicate spends.
  Making that chain is 720 blocks of mining before its first spend.
- A contract box on this configuration, as 9.3 to 9.5 ran it. It had no
  contract height. 9.7 is the configuration with one, and it has them.
- A reorganisation deeper than competing blocks at one height. 9.9 has them
  since, up to 14 blocks deep.
- A fix for the candidate generator's fault, or for the second half of the
  race (9.5). The first half is fixed by row 78, now on `main`, and that fix
  was not run on a chain of several miners: the race came once in 70
  minutes, and a rehearsal that does not meet it shows nothing. 9.9 is that
  run, and says what it does and does not show.

### 9.7 The configuration with a contract height, rehearsed `[E]`

2026-12-13, 16:06 to 17:53 UTC, on the machine of 9.3. Jar
`modulus-node-0.0.0-630-b196e416`, built at `b196e41`, sha256 `dbe12a3b...84bd`,
whose `testnet.conf` names `contractsFromHeight = 1`. The library of 9.3. The
log lines and every run's output are in
`docs/devnet-evidence/testnet-contracts-rehearsal.txt`.

Node 1 mined from genesis and held the wallet every run paid from. Nodes 2 and
3 validated. Two more mining nodes joined at block 518 and nothing asked them
anything. One node ran the jar of 9.3: the same verifier and magic, and no
contract height. At the end a node was started with nothing.

| What ran | What it did |
|---|---|
| Three nodes of this branch, from genesis | The genesis digest `396c9b7f...b402`, as without the height: the height is not in the genesis state. The chain reached block 908. |
| The wallet paid itself 1 ERG, and then again | The second payment's three inputs held two of the first payment's outputs under the wallet's key, its change among them, and it was mined in block 725. On 9.3's configuration this payment was refused (9.5). |
| A node of the jar of 9.3 | It followed the chain for 724 blocks and refused block 725: `... 6f71a0fb...: #0 is locked by ErgoScript`. It was still at 724 when the others were at 908. |
| `testnet/spend.sh` and `testnet/spend-v2.sh` | As in 9.4: a tampered proof refused at `(false,21627)`, an empty one at `(false,10000)`, the real one mined. The version 2 spend's block, 737, carries a proofs section of 46506 bytes. |
| `devnet/signed-e2e.sh`: a box only its key moves, versions 4 and 5 | 27 checks, 27 as expected. The signed spend is a transaction of 1198 bytes. |
| `devnet/ownership-e2e.sh`: the wallet spends its own box; a vesting box pays, its fee from a box under a key; the beneficiary spends what it was paid | 29 checks, 29 as expected. The vesting proof is 96257 bytes, 20556 deflated. |
| `devnet/escrow-e2e.sh`: released by the buyer and by the arbiter, refunded by the seller and, under version 5, by the arbiter, and taken back by the buyer at the timeout | 76 checks, 76 as expected. In the first pass the five settlements are in blocks 780, 783, 787, 790 and 810, the timeout being 808. |
| A node with an empty directory, started with node 1 at 897 | At 899 within 46 seconds. It fetched five proofs sections and its log calls nothing invalid. |

Each contract run went twice, with the devnet's scripts pointed at this chain:
the testnet's API ports in `N1` to `N3`, `MODULUS_PREFIX=48` for its addresses,
and `TOLD=all`, which says the chain's own file names both heights for every
node. Between the two passes only the lines each script prints at its head
changed, and both passes gave the counts above. With none of these set, the
scripts do what they did on a devnet.

Difficulty from the cold start, from node 1's log:

| height | difficulty | seconds per block | mining nodes |
|---|---|---|---|
| 1 to 256 | 1 | 0.22 | 1 |
| 257 to 384 | 45 | 0.23 | 1 |
| 385 to 512 | 3933 | 4.63 | 1 |
| 513 to 640 | 12008 | 15.96 | 1 to block 518, then 3 |
| 641 to 768 | 11821 | 16.20 | 3 |
| 769 to 896 | 11094 | 11.86 | 3 |

Block 721 came 69 minutes 30 seconds after block 1. The test suites shared the
machine until 16:54.

The verdict of 9.5's race, `... <config.keepVersions>. None`, is in no log of
this rehearsal. The synchronizer marked one modifier invalid, on node 1, for
`Double application of a modifier is prohibited`: a header it already held. The
candidate generator's fallback of 8.2a failed 1555, 1658 and 181 times on the
three mining nodes.

Not run with the height: a contract box that a node without it is asked about
before the height, since there is no before on this chain; that is what the
devnet runs of `docs/contracts-devnet-run.md` cover, at heights 800 and 1.

### 9.8 The verifier move, rehearsed `[E]`

Row 79 moves the second chain from the library of zkFOL `05801cf` to the
library of `c3df89a`, whose backend is the Modulus fork. Both answer an honest
proof the same, so the move does not start another chain. If the second chain
has not started yet, it starts with the new library, as 9.2 says. If it has,
each operator moves in place:

1. Build the new library (9.2, step 1) and the jar of this branch, which names
   its id.
2. Stop the node, put both in place, and start it on the same data directory.
   Its verifier line must name `zinc-plus-ad21f9e`.

A node that replaces one of the two and not the other refuses every predicate
spend (row 10), and leaves the chain at the first block that carries one. A
node that replaces neither stays on the chain until it is handed a crafted
proof, which ends it.

Rehearsed on a devnet of two nodes, on the jar of `b196e41`, with each node
under a 12 GB address-space cap
(`docs/devnet-evidence/verifier-move-rehearsal.txt`):

| Step | Node 1, library of `05801cf` | Node 2, library of `c3df89a` |
|---|---|---|
| mines from genesis; honest spend of box A at the `hop(64)` commitment | HTTP 200, mined by block 734 | not started |
| starts empty at 15:23:40 | | synced to block 747 by 15:24:08, A spent there too |
| three spends of box B carrying crafted proofs: leaf count `2^63 + 1`, variable count and group count `2^32 - 1` | | HTTP 400 each, "Scripts of all transaction inputs should pass verification", and up |
| the honest spend of B | spent by block 802 | HTTP 200, spent by block 789 |
| the leaf-count spend of box C | no answer; the process gone, `memory allocation of 8589934592 bytes failed` | up, at block 815 |

On the testnet's own configuration `[E]`: the jar built from this branch, with
`testnet.conf` naming `zinc-plus-ad21f9e`, started with `--testnet` on an empty
data directory, printed the three lines of section 5 with the new id and the
genesis digest `396c9b7f...b402` with the library of `c3df89a`. With the library
of `05801cf` it printed `predicateVerifierId is ...-ad21f9e but this node
registered {...-55bf115}, so every Modulus predicate spend will be` refused.
Both are in the same evidence file.

### 9.9 The release as published, rehearsed `[E]`

2026-12-15, 09:59:02 to 11:50:14 UTC, on the machine of 9.3. Nothing before
this had run the release itself as a chain. 9.7 ran the jar of `b196e41` with
the library of zkFOL `38cca7b`, and 9.8 and the contract runs of
`docs/contracts-devnet-run.md` section 18 ran the new library on a devnet. The
release is `main` at `ff5767e`, which has rows 78 and 79 together.

The jar and the library are the files the GitHub release serves: downloaded
through its API, checked against its `SHA256SUMS`, and byte for byte the files
`bin/build-release.sh` wrote. The scripts are the tag's. The statement and the
proof of 9.4 were written again by `testnet/hop-spend.exs` in a checkout of
zkFOL `c3df89a`, and came out byte for byte as `38cca7b` wrote them. The log
lines and every run's output are in
`docs/devnet-evidence/testnet-release-rehearsal.txt`.

Node 1 mined from genesis and held the wallet every run paid from. Nodes 2 and
3 validated, node 3 under a 12 GB address-space cap. Node 4 validated on
OpenJDK 21, where every other node ran OpenJDK 8. Nodes 5 and 6 joined as
miners at block 513. Node 9 ran the same jar with the library of zkFOL
`05801cf`, the one this chain named before row 79. Node 7 was started with
nothing at the end.

| What ran | What it did |
|---|---|
| Seven nodes of the release | Each registered `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e`, logged that it matches `chainSettings.predicateVerifierId`, and generated the genesis digest `396c9b7f...b402`. The chain reached block 892, and at the last reading all seven were at 892 on one best block. No log holds a block marked invalid. |
| The node on OpenJDK 21 | It took the chain from block 1 to block 892, every spend below among it, with no `ERROR` line. |
| The node with the older library | At startup: `predicateVerifierId is ...-ad21f9e but this node registered {...-55bf115}, so every Modulus predicate spend will be rejected`. It followed the chain for 732 blocks and refused block 733, the first that spends a predicate box. It was still at 732 at the end. |
| The wallet paid itself 1 ERG, and then again | The second payment's three inputs held two of the first payment's outputs under the wallet's key, and it was mined in block 727. |
| `testnet/spend.sh`, `testnet/spend-v2.sh`, and `spend.sh` with `VERSION=1` | As in 9.4, for each of the three: a tampered proof refused at `(false,21627)`, an empty one at `(false,10000)`, the real one mined, in blocks 733, 738 and 743. Block 738 carries a proofs section of 46506 bytes that its header commits to. |
| `devnet/signed-e2e.sh` | 27 checks, 27 as expected. |
| `devnet/ownership-e2e.sh` | 29 checks, 29 as expected. |
| `devnet/escrow-e2e.sh` | 76 checks, 76 as expected: settlements in blocks 790, 792, 795 and 798, and the buyer's box taken back in block 822, the timeout being 820. |
| Three crafted proofs against one more box at the `hop(64)` commitment, sent to node 3 and then to node 1, the miner: a Merkle leaf count of `2^63 + 1`, and a variable count and a group count of `2^32 - 1` | HTTP 400 each of the six times, within 0.13 s, "Scripts of all transaction inputs should pass verification". Both nodes stayed up and the box stayed unspent. The honest proof, sent to node 3, was mined in block 827. |
| A node with an empty directory, started with node 1 at 827 | At 827 after 57 seconds. It held the three proofs sections the chain had by then, of blocks 738, 754 and 798. |
| Node 2 stopped and started again on its directory | With the chain again 9 seconds after it was started, 4 blocks on. |
| Node 6, a mining node, stopped and started again | It logged `Miner can't load secret key from wallet: Wallet is locked` every four seconds and mined none of the next 21 blocks. After `/wallet/unlock` it mined 10 of the next 20. A mining node that is restarted does not mine until its wallet is unlocked. |

Difficulty from the cold start, from node 1:

| height | difficulty | seconds per block | mining nodes |
|---|---|---|---|
| 1 to 256 | 1 | 0.22 | 1 |
| 257 to 384 | 45 | 0.22 | 1 |
| 385 to 512 | 4047 | 3.46 | 1 |
| 513 to 640 | 16252 | 13.22 | 3 |
| 641 to 768 | 18118 | 15.97 | 3 |
| 769 to 892 | 17338 | 19.21 | 3 |

Block 721 came 59 minutes 4 seconds after block 1. The machine was also
building the jar, running the two nodes of section 4's experiment, proving for
the contract runs and answering the scripts that read it, so the pace is this
machine under that load and says nothing of three machines. At the end a node
held 390 to 1265 MB of resident memory under `-Xmx2G` and 11 to 18 MB of data.

**Row 78 on a chain of several miners.** 9.6 had this as not run. Three nodes
mined for 101 minutes, 162 of the 379 heights from 513 hold more than one
block, and the nodes that ran throughout reorganised 43 to 48 times each, 5 or
6 blocks deep at the deepest and 14 on node 5. The verdict of 9.5's race,
`... <config.keepVersions>. None`, is in no log, the synchronizer marked no
modifier invalid on any node, and all seven ended on one block. The race came
once in 70 minutes before the fix, so a run without it is weak evidence about
the race. What the run does show is the changed rule on a chain with more
competing headers than any before it, refusing none.

**Three miners make far more competing blocks than two rehearsals suggested**
`[E]`, and why `[S]`. In the rehearsal of 9.7, read back from its data, 37 of
396 heights hold more than one block, and one key mined 357 of blocks 519 to
908: two of its three mining nodes had all but stopped making blocks by block
579. Here the three mined 147, 117 and 114 of blocks 514 to 891, in bursts: in
stretches of 20 blocks one node often made nearly all, and node 6 made none of
blocks 764 to 831. 202 blocks ended off the best chain, 85 of them built on
another such block.

The cause is in Ergo's internal miner, unchanged in this tree.
`ErgoMiningThread` sends itself one more `MineCmd` each time a candidate
replaces the one it is working on, and withdraws none. A solution ends only the
`MineCmd` that found it, so each of the others finds the same solution again
and sends it again. A copy that arrives after the block is applied meets a
generator with a new candidate and no previous one, and that is the
`cachedPreviousCandidate.get` on `None` of 8.2a. A peer's block replaces a
candidate as a second thread's did there. Node 1 as the only miner sent 513
solutions for 513 blocks and its generator never failed. As one of three it
sent 1113 for 204 blocks, in runs of up to 22 with no new nonce tried in
between, and its generator failed 822 times; node 5's numbers are 1327, 186
and 1039.

It is a waste of work and a ragged chain, and not a fault of validity: every
node took every block of the best chain and every spend above was mined. A
chain with one mining node does not meet it. A fix would be two small changes
to mining code that is the node's own business and no rule of the chain; it is
not made here.

**Corrected by 9.10.** The three paragraphs above have the cause of the
solutions sent again and of the generator's failures, and both are mended on
branch `claude/internal-miner`. They are wrong to give it as the cause of the
competing blocks. Those come from a block being announced before its miner has
stored it, which 9.10 found in this rehearsal's own logs, and with the miner
mended and nothing else changed there were more of them.

**One script's check failed, and the node had not.** `testnet/spend-v2.sh`
printed `block : not found` for its spend, which was in block 738 with its
proofs section. The script walked down from the height `/info` gave and the
block was one above, as it would be if `/info` trailed the UTXO set the box had
just left `[A]`. The script now starts two heights higher and looks at every
block of a height. Run again at the end, it found its spend in block 891.

**Two first miners.** Section 4 has what two nodes that each start a chain do,
run beside this rehearsal from the same two files.

Not run: more than one machine; a Docker image; a JDK other than 8 and 21; the
library on another distribution; an external miner; a fix for the internal
miner.

### 9.10 The internal miner mended, and what makes three miners ragged `[E]`

2026-12-15, 12:51 to 15:03 UTC, on the machine of 9.3 with nothing else
running. Branch `claude/internal-miner`: `DIVERGENCE.md` rows 84 to 86,
which are not in the release `v0.2.0-testnet.1`. Its jar, built at `81852e0`, is
`modulus-node-0.2.0-testnet.1-14-81852e0c-SNAPSHOT.jar`, sha256
`9fe2c829...38ff`. The library is the release's. Every run's output is in
`docs/devnet-evidence/testnet-miner-rehearsal.txt`.

9.9 ended with a fault of Ergo's internal miner and called it the cause of the
competing blocks. It was the cause of half of what 9.9 saw. This section has
the fault mended and the other half found.

**What was mended.** The mining thread held one search for every candidate it
had been given since its last solution, and sent a solution once for each (row
84). The candidate generator ended on `None.get` when a copy came after the
block was applied (row 85). And a generator could not start on a chain of
exactly one block (row 86), which the tests for row 85 turned up and no
rehearsal had met. Each has tests that fail on the code as it was and pass
now, and the node suite is 835 passed, 0 failed, 2 ignored.

**How it was run.** One cold start on the published release: node 1 mined
alone to block 514, nodes 2 and 3 followed, and the three directories were
copied. Every run began from that copy, so every run had the same blocks up to
514 and the same difficulty from 513 to 640, 19911. In each, node 1's wallet
was unlocked, nodes 5 and 6 were started with nothing and a wallet each, and
the three mined to block 641. Nodes 2 and 3 ran the published release in every
run, so each run is also nodes with the changes and nodes without them on one
chain. What is counted is heights 531 to 640, 110 heights, from every node's
API and log.

| | the release | the branch | the branch, `deliveryTimeout = 2s` | the branch and the experiment |
|---|---|---|---|---|
| solutions the three miners sent | 555, 406, 385 | 72, 67, 73 | 49, 44, 47 | 40, 28, 50 |
| blocks completed from them | 31, 66, 78 | 72, 65, 71 | 45, 42, 47 | 38, 26, 47 |
| answered with an error | 31, 32, 23, as `Block already solved` | 0, 2, 2, as found for a block that had been overtaken | 4, 2, 0 | 2, 2, 3 |
| times a generator ended on `None.get` | 493, 308, 284 | 0 | 0 | 0 |
| heights with more than one block | 53 of 110 | 74 of 110 | 23 of 110 | 1 of 110 |
| blocks that ended off the best chain | 62 | 98 | 24 | 1 |
| reorganisations on a node, and the deepest | 12 to 17, 6 blocks | 14 to 28, 11 blocks | 5 to 10, 2 blocks | 0 or 1, 1 block |
| seconds per block | 17.93 | 10.24 | 7.50 | 5.35 |
| on nodes 2 and 3, a peer's block that came 2 s or more after its header | 71 and 78 of 110 | 75 of 109 and 79 of 110 | 72 and 74 of 110 | 0 of 110 on both |
| from a miner completing a block to nodes 2 and 3 holding it, median | 20.05 s | 20.05 s | 4.04 s | 0.05 s |
| `has not delivered network object ... on time`, nodes 2 and 3 | 981, 975 | 1246, 1142 | 955, 876 | 0, 0 |

In every run all five nodes held node 1's block at height 640, and no log
holds a block marked invalid.

**The miner is mended.** In the three runs of the branch every solution a
miner sent was either made into a block or refused once, and no generator
ended. On the release node 1 sent 555 solutions for 31 blocks, in runs of up to
49 with no new nonce tried between them, its generator ended 493 times, and
it made 8 of the 110 blocks, where on the branch the three made 37, 22 and
51. A solution that is refused is one a miner found for
a block that a peer's block had just overtaken, and it is answered with
`Invalid solution for current candidate and no previous candidate available`.
The mining thread logs that at `ERROR`, as it logs every reply that is not a
yes. It is a lost race and nothing to act on.

**The chain is not, and the miner was not why.** With the miner mended and
nothing else changed, 74 of 110 heights held more than one block and 98 blocks
ended off the chain, against 53 and 62 with the release's miners. A mended miner wastes less of its time, so
blocks come faster, and what makes the competing blocks has more to work on.

What makes them `[S]`: a node announces a block it has mined before it has
stored it. `CandidateGenerator.sendToNodeView` publishes `NewBlockMined`, and
`ErgoNodeViewSynchronizer` sends the announcement of the header and of every
section at once, where the block's own node has not yet written them (upstream's
`82d7f87`, "immediately announce a new block before validation", in the fork
base). A peer asks for the sections the moment it has the header. The miner
answers with the sections it holds by then and says nothing of the others, and
the peer asks again only after `scorex.network.deliveryTimeout`, which is 10
seconds, of a peer picked at random that may not hold the block either. The
chain's block interval is 10 seconds.

It is in 9.9's own logs, and it does not need a second miner. Node 3 got the header of block 611 from node 1 at
10:29:46.919 and the block's transactions at .926, logged `has not delivered
network object ... on time` for the other two sections at 10:29:56.930, asked
again and had the block at .950. From block 513 of that run, 83 of the 380
blocks node 3 took came 2 seconds or more after their headers, 55 of them
between 9 and 11. And in the five minutes before that, while node 1 mined
alone, node 3 held each of its blocks a median of 10.03 seconds after node 1
had completed it.

**Two ways it was made better, neither on the branch.**

*A line of config.* `scorex.network.deliveryTimeout = 2s` in every node's own
file: the third column. A late block costs 2 seconds where it cost 10, heights with a second block fall from 74 to 23, no node reorganises more than 2 blocks deep
and the same miners make a block every 7.5 seconds where they made one every
10.2. It needs no new jar. It leaves the fault where it is: two blocks in
three still come late. And a node gives up on something a peer never sends
five times sooner, which showed once: a miner announces the AD proofs of a
block it mined and then lost the race for, never stores them, and the three
other nodes each logged `Exceeded max delivery attempts(100)` for them, 5 to
7.5 minutes after the block was mined.

*One more change to the code, as an experiment.* A jar of the branch with the
synchronizer announcing a mined block when `LocalBlockApplied` arrives, which
is when it did before `82d7f87`: the fourth column. One height in 110 held a
second block, no block was late on any node, and the same miners made a block
every 5.35 seconds, nearly twice the work of the second column out of the same
machines. That jar came from a scratch branch that is not pushed, sha256
`8bc4277f...f1f5`, and nothing of it is in this tree. Upstream's unreleased
`v6.0.9` mends the same thing another way: it keeps the early announcement and
has the synchronizer hold a copy of the mined block to answer from until
history has it. Either is a change to network code, and neither is a rule of
the chain.

**What one machine does to these numbers** `[A]`. A request from a peer on the
same machine reaches the miner in well under a millisecond, which is the worst
case for a race against the miner's own disk. Between machines the request
comes later and should be too early less often. That was not measured, so the
second and third columns say that the fault is real and what it costs when it
is met, and not how often a network of separate machines meets it.

**Two nodes started in the same instant.** The first attempt at these runs
started nodes 5 and 6 together, and node 5 came up on another chain: `Running
in testnet network mode`, then `predicateVerifierId is unset` and a genesis
digest of `cb63aa99...4502`, and node 1 dropped it at every handshake. A node
copies its network's config out of the jar to `java.io.tmpdir/testnet.conf`
before reading it (`ErgoSettingsReader.readConfig`, upstream's), so two that
start together on one machine can leave one reading an empty file `[S]`. The
three lines of section 5 show it. Nodes on one machine are started one at a
time; the run was thrown away and done again.

Not run: any of this on more than one machine; the published release with the
2 second timeout; a chain with predicate spends in its blocks under three
miners; more than one miner thread; an external miner.

### 9.11 A mined block announced once it is applied `[E]`

2026-12-15, 15:23 to 15:38 UTC, on the machine of 9.3 with nothing else
running, from the cold start of 9.10. Branch `claude/announce-when-applied` at
`cf33567`: `DIVERGENCE.md` row 87 on top of rows 84 to 86, none of them in the
release `v0.2.0-testnet.1`. Jar
`modulus-node-0.2.0-testnet.1-18-cf335674-SNAPSHOT.jar`, sha256
`dfa5d217...da70`. The run's output is in
`docs/devnet-evidence/testnet-announcement-rehearsal.txt`.

This is 9.10's experiment made in the tree. The synchronizer sends the
announcement of a mined block when `LocalBlockApplied` arrives and nothing when
`NewBlockMined` does, which is when upstream sent it before its `82d7f87`. Five
of upstream's tests said the old order and now say this one, three of them
fail on the code as it was, and the node suite is 835 passed, 0 failed, 2
ignored.

Run as in 9.10: nodes 1, 5 and 6 mining on the branch's jar, nodes 2 and 3 on
the published release, heights 531 to 640 at difficulty 19911.

| | the release | rows 84 to 86 | and row 87 |
|---|---|---|---|
| solutions the three miners sent | 555, 406, 385 | 72, 67, 73 | 39, 40, 36 |
| blocks completed from them | 31, 66, 78 | 72, 65, 71 | 35, 40, 36 |
| times a generator ended on `None.get` | 493, 308, 284 | 0 | 0 |
| heights with more than one block | 53 of 110 | 74 of 110 | 1 of 110 |
| blocks that ended off the best chain | 62 | 98 | 1 |
| the deepest reorganisation on a node | 6 blocks | 11 blocks | 1 block |
| seconds per block | 17.93 | 10.24 | 5.87 |
| from a miner completing a block to nodes 2 and 3 holding it, median | 20.05 s | 20.05 s | 0.05 s |
| `has not delivered network object ... on time`, nodes 2 and 3 | 981, 975 | 1246, 1142 | 0, 0 |

The first two columns are 9.10's. In the third, all five nodes held node 1's
block at height 640, the three miners made 35, 39 and 36 of the 110 blocks, the
four solutions that made no block were refused once each as found for a block
that had been overtaken, and the slowest block reached nodes 2 and 3 in 0.73
seconds. The same miners at the same difficulty made three blocks in the time
the release's made one.

**What it costs.** A mined block is announced after its miner has applied it,
and no longer while it does. From a miner completing a block to its announcing
it took a median of 13 ms, the longest 116 ms, over 131 blocks that held one
transaction each. A block of many predicate spends takes its miner longer to
apply, and its announcement waits that long `[A]`; three miners were not run on
such blocks.

**What is as it was.** `scorex.network.deliveryTimeout` is 10 seconds, so a
request that goes unanswered for any other reason waits that long. And it was
one machine: 9.10 has why that is the worst case for the fault, and so the
best case for showing it gone.

Not run: more than one machine; three miners on blocks with predicate spends;
the contract runs of 9.9 on this jar.

### 9.12 `v0.2.0-testnet.2`, the first build, rehearsed from genesis `[E]`

2026-12-15, 16:01 to 16:37 UTC. The jar and the library of `v0.2.0-testnet.2`
as `bin/build-release.sh` wrote them (`docs/release.md`), on the machine of
9.10 and 9.11: Intel Xeon at 2.30 GHz, 4 cores, 15 GiB, Linux 6.18.44, OpenJDK
1.8.0_514, every node a process on loopback. Six nodes, all on the release's
jar, with configs from `testnet/make-configs.sh`, started one at a time
(section 5). The outputs are in
`docs/devnet-evidence/testnet-release-2-rehearsal.txt`.

**From nothing.** Node 1 mined alone from an empty directory with nodes 2 and
3 following it, and nodes 5 and 6 began to mine at height 513. Node 1's first
reward matured at height 721, 31 minutes 14 seconds after block 1.

| heights | difficulty | seconds per block |
|---|---|---|
| 1 to 256 | 1 | 0.22 |
| 257 to 384 | 45 | 0.22 |
| 385 to 512 | 4043 | 2.73 |
| 513 to 640 | 20363 | 5.40 |
| 641 to 741 | 45089 | 9.33 |

**Three nodes mining, heights 531 to 740.**

| | |
|---|---|
| heights with more than one block | 1 of 210 |
| blocks off the best chain | 1 of the 211 made |
| reorganisations | 1, one block deep, on node 5 |
| best chain by miner | 72, 63, 75 |
| seconds per block | 7.11 |
| a peer's block held whole within 0.5 s of its header | every time, on all five nodes: 138, 210, 210, 146 and 135 times |
| from a miner completing a block to nodes 2 and 3 holding it | median 0.051 and 0.050 s, 90th percentile 0.105 and 0.110 s, longest 1.10 s, 211 blocks |
| solutions each miner sent | 76, 67, 78 |
| blocks each completed | 72, 64, 75 |
| solutions refused as fitting no candidate (row 85) | 4, 3, 3 |
| generator ended on `None.get` or `MatchError` | 0 |
| nonces a second, each miner | 1299, 1297, 1291 |

`ERROR` lines in the whole run: 5 on node 1, 11 on node 5, 22 on node 6, none
on nodes 2, 3 and 4. All five on node 1 are the mining thread's line for a
refused solution, which nodes 5 and 6 have 4 and 3 times. The rest, 7 and 19,
are `Failed to produce proofs for transactions, but emission box is found`, the
line a joining miner has logged in every run since 9.10 (`DIVERGENCE.md`,
internal miner notes). No node logged `is marked as invalid` or `Error while
applying full block`.

**Spends, in blocks mined by three nodes.** `testnet/spend.sh`,
`testnet/spend-v2.sh` and `VERSION=1 testnet/spend.sh` with the `hop(64)`
statement and proof, between heights 721 and 738:

| version | the proof travels | tampered proof | empty or absent proof | real proof |
|---|---|---|---|---|
| 3 | deflated in the input, 46,506 bytes as 12,895 | HTTP 400 | HTTP 400 | HTTP 200, box spent |
| 2 | beside the transaction, 46,506 bytes | HTTP 400 | HTTP 400 | HTTP 200, box spent, in block 733 |
| 1 | raw in the input, 46,506 bytes | HTTP 400 | HTTP 400 | HTTP 200, box spent |

**A node from nothing.** Node 4 was started with an empty directory when node
1 was at height 738. 35 seconds later it was at height 741 with the others. It
logged no `ERROR` line, and it holds block 733 with its proofs section, one
proof of 46,506 bytes.

**At the end** all six nodes were at height 741 on the same block,
`6f578cf12dcd5adf`, with the same `genesisBlockId`, `848521f122c7930b`, and
`appVersion` `0.2.0-testnet.2`. Their data directories held 11 to 16 MB.

**What it found.** After the version 2 spend, every node asked a peer for that
spend's proof again every 10 seconds and was sent it each time, until the
nodes were stopped: `docs/outstanding-actions.md` item 14. The release
`v0.2.0-testnet.1` does the same, and the logs of 9.9 have it for 47 minutes.
No rule of the chain is involved. It costs traffic and log lines.

Not run on these files: more than one machine; the contract runs of 9.9 (four
source files differ between the releases, in the miner and the block
announcement, and none of them is contract code); a node on OpenJDK 21; crafted
proofs; a restart.

### 9.13 The proof request mended, rehearsed `[E]`

2026-12-15, 17:21 to 17:27 UTC, on the machine of 9.12. The jar of branch
`claude/mempool-proof-delivery` at `7313609`
(`modulus-node-0.2.0-testnet.2-1-73136099-SNAPSHOT.jar`, sha256
`7061b463bfe1a4c6f46c0862e96f19bac5d22a86c3de53d2160593ad6cf16a70`), which is
the node of 9.12 with `DIVERGENCE.md` row 89, and the same verifier library.
The outputs are in `docs/devnet-evidence/testnet-proof-request-rehearsal.txt`.

Nodes 1, 2, 3, 5 and 6 were started on the data directories 9.12 had left at
height 741, and the three miners' wallets were unlocked. They were mining again
15 seconds later. That is also a restart, and a newer jar continuing what the
first build wrote, neither of which 9.12 had.

Two version 2 spends followed, each of a new box, with the same `hop(64)`
proof. For each, a tampered proof and an absent proof were refused with HTTP
400 and the real one was mined. The nodes were then left to mine for three
minutes.

| | 9.12, first build | this jar |
|---|---|---|
| `has not delivered network object 3`, each node | 13, 12, 12, 12, 12 in two minutes, and going on | 0 in the four minutes to the end |
| times node 1 was sent the proof | 15 | 0 |
| times each other node was sent the proof | 13 | 1, at the first spend |
| proofs sent for the second spend | not run | none: every node held it |

Node 1 took both spends from its API and never asked for the proof. The second
transaction entered the pools of nodes 2 and 3 as the first had, with no line
of failure, on the proof they had kept from the first. No node logged `Spam
attempt`, `is marked as invalid` or `Error while applying full block`. The only
`ERROR` lines were two of the mining thread's line for a refused solution, on
node 5. At the end the five nodes were at height 772 on the same block.

Not run: a proof that does not come, and a proof that comes late. Both are in
`MempoolProofDeliverySpec` and in no rehearsal. A version 5 contract spend
takes the same path as a version 2 spend `[S]` and was not run here.

### 9.14 `v0.2.0-testnet.2` as built for release, rehearsed from genesis `[E]`

2026-12-15, 18:21 to 19:05 UTC. The jar and the library of `v0.2.0-testnet.2`
built from `main` at `18176d4` (`docs/release.md`), which is the first build of
9.12 with `DIVERGENCE.md` row 89, on the same machine: Intel Xeon at 2.30 GHz,
4 cores, 15 GiB, Linux 6.18.44, OpenJDK 1.8.0_514, every node a process on
loopback. Six nodes, all on the release's jar, started one at a time. The
outputs are in `docs/devnet-evidence/testnet-release-2-final-rehearsal.txt`.

**From nothing.** Node 1 mined alone with nodes 2 and 3 following it, and
nodes 5 and 6 began to mine at height 514. Node 1's first reward matured at
height 722, 35 minutes 24 seconds after block 1.

| heights | difficulty | seconds per block |
|---|---|---|
| 1 to 256 | 1 | 0.22 |
| 257 to 384 | 45 | 0.22 |
| 385 to 512 | 4051 | 3.03 |
| 513 to 640 | 18492 | 5.53 |
| 641 to 768 | 40107 | 10.95 |

**Three nodes mining, heights 531 to 768.**

| | |
|---|---|
| heights with more than one block | 0 of 238 |
| blocks off the best chain | 0 |
| reorganisations | 0 on every node |
| best chain by miner | 79, 69, 90 |
| seconds per block | 8.55 |
| a peer's block held whole within 0.5 s of its header | every time, on all five nodes: 159, 238, 238, 169 and 148 times |
| from a miner completing a block to nodes 2 and 3 holding it | median 0.057 s on both, 90th percentile 0.107 and 0.124 s, longest 0.73 and 0.74 s, 239 blocks |
| `has not delivered network object`, of any kind, whole run | 0 on every node |
| solutions each miner sent | 83, 73, 93 |
| blocks each completed | 79, 69, 90 |
| solutions refused as fitting no candidate (row 85) | 4, 4, 3 |
| generator ended on `None.get` or `MatchError` | 0 |
| nonces a second, each miner | 1242, 1240, 1242 |

`ERROR` lines in the whole run: 4 on node 1, 22 on node 5, 15 on node 6, none
on nodes 2, 3 and 4. The four on node 1 are the mining thread's line for a
refused solution, which nodes 5 and 6 have 4 and 3 times. The rest, 18 and 12,
are `Failed to produce proofs for transactions, but emission box is found`, the
line a joining miner has logged in every run since 9.10. No node logged `is
marked as invalid` or `Error while applying full block`.

**Spends, in blocks mined by three nodes**, with the `hop(64)` statement and
proof, between heights 722 and 745:

| version | the proof travels | tampered proof | empty or absent proof | real proof |
|---|---|---|---|---|
| 3 | deflated in the input, 46,506 bytes as 12,895 | HTTP 400 | HTTP 400 | HTTP 200, box spent |
| 2 | beside the transaction, 46,506 bytes | HTTP 400 | HTTP 400 | HTTP 200, box spent, in block 735 |
| 1 | raw in the input, 46,506 bytes | HTTP 400 | HTTP 400 | HTTP 200, box spent |
| 2 again | the same proof beside another transaction | HTTP 400 | HTTP 400 | HTTP 200, box spent, in block 745 |

**A contract.** `devnet/signed-e2e.sh`, a box only its key moves, with spends
of proposition versions 4 and 5: 27 checks, every one as expected. The
version 5 spend, sent through node 2, is in block 758 with a proofs section of
1,354 bytes.

**No proof asked for twice.** No node logged `has not delivered network object
3`. Each node was sent each proof it did not hold once: the `hop(64)` proof
went to nodes 2, 3, 5 and 6 at the first version 2 spend and to nobody at the
second, and the contract's proof went to nodes 1, 3, 5 and 6. Node 1 was never
sent the proof of a spend it had taken from its own API, and neither was node
2. In 9.12 the same first spend had every node asking again every 10 seconds.

**A node from nothing.** Node 4 was started with an empty directory when node
1 was at height 765. 25 seconds later it was at height 769 with the others. It
logged no `ERROR` line, and it holds blocks 735, 745 and 758 with their proofs
sections.

**At the end** all six nodes were at height 770 on the same block,
`77297f01260c4c38`, with the same `genesisBlockId`, `776a2412c83bd46c`, and
`appVersion` `0.2.0-testnet.2`. Their data directories held 12 to 17 MB.

Not run on these files: more than one machine; the ownership and escrow
contract runs; a node on OpenJDK 21; crafted proofs; a restart, which 9.13 has
on the branch's jar; and a node of the first release beside this one.
