# The Modulus devnet

A three node local network where every spend of a predicate-committed box is
admitted by the `PredicateVerifier` seam, and ErgoScript is out of that path.

Evidence labels: `[E]` executed here, `[S]` read from source at the pinned
commits, `[A]` argued.

## 1. What changed in the node

Four one-line call-site changes and two new files. Nothing was deleted.

| File | Change |
|---|---|
| `nodeView/state/ErgoState.scala:111` | `ErgoInterpreter(...)` becomes `ModulusInterpreter(...)` (block application) |
| `nodeView/state/UtxoStateReader.scala:53` | same (mempool admission, mempool cleanup, API check) |
| `mining/CandidateGenerator.scala:957` | same (block candidate assembly) |
| `ErgoApp.scala` | install the node's predicate verifier at startup |
| `modulus/ModulusInterpreter.scala` | new: the predicate path in front of `ErgoInterpreter` |
| `modulus/ModulusVerifier.scala` | new: the verifier this process runs |

Those three call sites are every place the node constructs an interpreter, which
the surgery map established reaches the single ErgoTree evaluation at
`ErgoTransaction.scala:138` `[S]`.

`ModulusInterpreter extends ErgoInterpreter` and overrides `verify`. A
proposition that is not a Modulus predicate commitment is passed to `super`
untouched, so ErgoScript is bypassed rather than removed and the diff stays
reviewable. Two orderings inside that override are consensus-critical:

- **Storage rent keeps precedence.** Upstream implements it inside
  `ErgoInterpreter.verify`, keyed on an empty spending proof plus context
  variable 127. An empty-proof spend is delegated to `super`, so the rule is
  preserved verbatim rather than reimplemented.
- **The predicate path outranks the soft-fork path.** A Modulus proposition is an
  `UnparsedErgoTree`, and `Interpreter.propositionFromErgoTree` turns one of
  those into `TrueSigmaProp`, spendable by anyone, when the rejecting validation
  rule has been disabled by vote `[S]`. A predicate spend therefore never reaches
  the ErgoTree path at all.

## 2. Chain parameters

| Parameter | Value | Why |
|---|---|---|
| network magic | `[77, 79, 68, 85]`, ASCII `MODU` | Distinct from every Ergo network, so a Modulus node can never handshake with Ergo. Ergo uses mainnet `[1,0,2,4]`, testnet `[2,3,2,3]`, devnet `[2,2,4,4]`, default `[2,2,2,2]` `[S]`. |
| genesis | fresh, `networkType = devnet` | No migration, no mainnet compatibility. |
| `initialDifficultyHex` | `01` | Trivial: every nonce wins, so blocks arrive at `blockInterval`. |
| `blockInterval` | 1s | Fast enough to watch, slow enough to stay stable on 4 cores. |
| `addressPrefix` | 16 | Unchanged from Ergo's devnet config. See section 3 for why this is not yet a Modulus-specific prefix. |
| `minerRewardDelay` | 720 | **Unchanged from Ergo.** The run below waits for it rather than shortening it, so no consensus parameter is touched. |

Everything else, Autolykos v2, storage rent, the fee model, emission, is
mainline Ergo.

## 3. Address scheme

A box locked by a predicate commitment is addressed as a **Pay2S address whose
script is the Modulus proposition**. Derivation, using Ergo's existing encoder
with no change to it:

```
proposition = 0x08 || VLQ(34) || 0xBC || 0x01 || commitment[32]      (36 bytes)
content     = proposition
prefixByte  = networkPrefix + Pay2SAddress.addressTypePrefix          (16 + 3 = 19)
checksum    = blake2b256(prefixByte || content)[0 .. ChecksumLength)
address     = Base58(prefixByte || content || checksum)
```

Worked example `[E]`, for commitment `0102...1f20`:

```
$ ModulusTx ergotree 0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20
0822bc010102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20

$ ModulusTx address 0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20
5B5t77QMB5NWL6LZxRYQ9msdbYm2DB1LKi2H8Dmmhd7ZbVAZUNxcEwA2
```

The `ergotree` output is exactly the specified layout: `08` header with the size
bit, `22` VLQ length 34, `bc` marker, `01` version, then the 32 byte commitment.

This works because `ErgoAddressEncoder.fromBytes` for a Pay2S address calls
`deserializeErgoTree(contentBytes)` `[S]`, which accepts a Modulus proposition as
an `UnparsedErgoTree`. So the whole existing address toolchain, encoding,
decoding, checksums, and the wallet's payment API, handles predicate addresses
with no code change at all.

**Known limitation, deliberately not fixed here `[S]`.** Modulus reuses Ergo's
testnet address prefix 16, so a Modulus address is textually indistinguishable
from an Ergo testnet address. Giving Modulus its own prefix is not just a config
change: `ErgoAddressEncoder.fromBytes` matches the network prefix against exactly
`MainnetNetworkPrefix` and `TestnetNetworkPrefix` and has no other case, so a
third prefix makes every decode throw a `MatchError` inside a `Try`, silently
turning into a parse failure. Note this is already true of upstream
`NetworkType.DevNet`, which declares `addressPrefix = 32` while `devnet.conf`
overrides it back to 16. Fixing it means touching the encoder, which is a
serialization-adjacent change and needs sign-off.

## 4. The stub verifier and its vectors

Each node loads `<dataDir>/modulus-test-vectors.txt` at startup. One vector per
line, three Base16 fields: commitment, public inputs, proof. `-` means empty.

```
# commitment publicInputs proof
0102...1f20 01020304 0003...babd
```

The file must be identical on every node: two nodes with different vectors
disagree about which spends are valid, which is a chain split. Startup logs it at
warn `[E]`:

```
WARN org.ergoplatform.ErgoApp$ - Modulus STUB verifier installed from
/home/user/devnet/node1/.ergo/modulus-test-vectors.txt with 1 test vectors.
This proves nothing and must never run on a network holding value.
```

A node with no such file keeps the reject-everything default and says so, also at
warn. A node that cannot check predicates refuses them rather than admitting them.

## 5. Running it

```sh
# 0. toolchain, per docs/baseline.md
. ./env8.sh

# 1. build
sbt -batch "++2.12.20" assembly

# 2. generate the three node configs
bash devnet/make-configs.sh /home/user/devnet

# 3. install the same stub vectors on every node. The commitment is the digest of
#    the public inputs, not an arbitrary 32 bytes: ModulusInterpreter refuses a
#    spend whose statement does not hash to the box, ahead of any verifier.
PI="01020304"
COMMIT=$(python3 -c "
import hashlib
print(hashlib.sha256(bytes.fromhex('$PI')).hexdigest())")
PROOF=$(python3 -c "print(''.join('%02x'%((i*3)%256) for i in range(64)))")
for N in 1 2 3; do
  mkdir -p /home/user/devnet/node$N/.ergo
  printf '# commitment publicInputs proof\n%s %s %s\n' "$COMMIT" "$PI" "$PROOF" \
    > /home/user/devnet/node$N/.ergo/modulus-test-vectors.txt
done

# 4. start all three
for N in 1 2 3; do bash devnet/start-node.sh $N /home/user/devnet; sleep 3; done

# 5. give node 1 a miner key
curl -sS -X POST http://127.0.0.1:9052/wallet/init \
  -H "Content-Type: application/json" -H "api_key: hello" \
  -d '{"pass":"modulus-devnet","mnemonicPass":""}'

# 6. watch
for N in 1 2 3; do P=$((9051+N)); curl -sS http://127.0.0.1:$P/info; done

# stop
bash devnet/stop-nodes.sh /home/user/devnet
```

Node 1 mines with `offlineGeneration = true`; nodes 2 and 3 have `mining = false`
and only validate. That is deliberate: it makes every block a block the other two
nodes did not build, so acceptance of a predicate spend is a real validation
result on those nodes and not a side effect of having assembled it.

The API key is `hello`, whose hash is in the config. Devnet only.

### Two upstream gotchas this configuration works around `[S]`

Both cost real time to find, so they are recorded rather than left in the config
as unexplained lines.

1. **`allowLocal = true` is required.** Without it `NetworkController.connectTo`
   refuses every loopback peer: `Prevented attempt to connect to local peer
   /127.0.0.1:9021. (scorex.network.allowLocal is false)`.
2. **`declaredAddress` must NOT be set.** `NetworkController.getPeerAddress`
   compares a peer's declared address to this node's external address by
   `InetAddress` only, ignoring the port. On loopback every peer therefore looks
   like this node itself, and resolution falls through to a UPnP lookup that is
   disabled, producing `Can't obtain remote address for peer` and no connection
   at all. This is subtler than the first gotcha because nothing is logged as a
   refusal.

## 6. The run `[E]`

Executed on the host in `docs/baseline.md` section 3, JDK 8u502, Scala 2.12.20.
Raw captures in `docs/devnet-evidence/`.

### 6.1 Three nodes, blocks, and a live network

```
node1: height 838 peers 2 best 1a32f92b6e08b517...   (mining)
node2: height 825 peers 1 best 49cb68cfd5742d83...   (validating, has vectors)
node3: height 788 peers 1 best 9dab98d45149c984...   (validating, NO vectors)
```

Node 1 mined continuously from genesis at roughly 46 to 56 blocks per minute with
`initialDifficultyHex = "01"`. Nodes 2 and 3 followed it over P2P.

Verifier state at startup:

```
node1  WARN Modulus STUB verifier installed from .../modulus-test-vectors.txt with 1 test vectors.
node2  WARN Modulus STUB verifier installed from .../modulus-test-vectors.txt with 1 test vectors.
node3  WARN No .../modulus-test-vectors.txt, so every Modulus predicate spend will be rejected.
```

Node 3 is deliberately left without vectors. It is the same experiment as an
invalid proof, run at the block level: from node 3's point of view the proof in
the block does not verify.

### 6.2 A box locked by a predicate commitment

Paid 10 Erg to the predicate address. The resulting UTXO, read back from the
node's own UTXO set:

```json
{
  "boxId" : "5ef47f79aa6655086cce89ae241ebf71e46b1f048c89b8f39a29dfc5c1e82985",
  "value" : 10000000000,
  "ergoTree" : "0822bc010102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20",
  "creationHeight" : 726
}
```

The `ergoTree` field is the Modulus proposition byte for byte: `08` header,
`22` VLQ length 34, `bc` marker, `01` version, then the commitment. The box was
created, relayed, mined and stored by unmodified Ergo machinery.

### 6.3 Invalid proof, refused at mempool admission

```
POST /transactions   ->   HTTP 400
{
  "error" : 400,
  "reason" : "bad.request",
  "detail" : "Malformed transaction: Scripts of all transaction inputs should pass
              verification. 8587e648...: #0 => Success((false,10000))"
}
```

`Success((false,10000))` is the whole claim in one line. The interpreter did not
throw and did not evaluate a script: it returned a verdict of `false` at a cost of
exactly `ModulusInterpreter.PredicateVerificationCost`, and rule
`txScriptValidation` rejected the transaction. The `PredicateVerifier` was
consulted and said no.

### 6.4 Valid proof, admitted and confirmed

```
POST /transactions   ->   HTTP 200
"8587e64855e91080900add254787249b1faa085b6fdd99a0ef1ae790d716676d"

GET /utxo/byId/5ef47f79...   ->   HTTP 404
```

The predicate box left the UTXO set, so the spend was mined into a block.

**Both submissions carry the same transaction id.** That is not a mistake: it is
the proof malleability predicted in the surgery map section 2.6.
`ErgoLikeTransaction.bytesToSign` strips proofs, so the id covers the context
extension and the outputs but not the proof. Swapping an invalid proof for a valid
one leaves the id unchanged. Seeing it on a live chain confirms the analysis, and
it is the reason public inputs must live in the context extension, which the id
does cover, rather than inside the proof.

### 6.5 Invalid proof, refused at block validation

Node 3 received the block containing the spend and refused to apply it:

```
WARN o.e.n.state.UtxoState - Error while applying full block with header
  1c9ba623e7cb6d24957a8b037759388c79170456f01f2e10274cee75d2146cc5 to UTXOState
  with root 66ab018cc0f3e34e..., reason:
  org.ergoplatform.validation.MalformedModifierError: Scripts of all transaction
  inputs should pass verification.
  8587e64855e91080900add254787249b1faa085b6fdd99a0ef1ae790d716676d: #0 => Success((false,10000))

WARN o.e.n.UtxoNodeViewHolder - Invalid modifier! Typeid: -127 id: 1c9ba623...
```

Node 3 then stopped following the chain, sitting at height 788 while node 1
reached 838 and node 2 reached 825. Node 2, which has the vectors, logged no
validation error at all.

This is the strongest single result in the phase. The block was built by node 1,
so its acceptance on node 2 and rejection on node 3 are genuine block validation
outcomes on nodes that did not assemble it, and the only difference between those
two nodes is the verifier behind the `PredicateVerifier` seam.

### 6.6 What this run demonstrates

| Requirement | Result |
|---|---|
| Three node local devnet producing blocks | node1 mining, nodes 2 and 3 following over P2P |
| Box locked by a predicate commitment | `0822bc01...` in the UTXO set at height 726 |
| Spent with a stub proof, confirmed | HTTP 200, box gone from the UTXO set |
| Invalid proof refused at mempool | HTTP 400, `Success((false,10000))` |
| Invalid proof refused at block validation | node3 refused the block, stalled at 788 |
| ErgoScript out of the predicate path | the predicate spend never reached the interpreter; ordinary script boxes, including the miner fee output in this very transaction, still validate through sigma |

That last row is worth stating plainly: the spend that carried a zkFOL-shaped
proof also created an ordinary ErgoScript fee output, and both were validated in
the same transaction by the same node. ErgoScript is bypassed for predicate boxes,
not removed from the node.

### 6.7 Regression against the Phase 0 baseline `[E]`

The full node suite, the same command CI runs, after the Phase 3 changes:

```
sbt -batch -Denv=test "++2.12.20" test

[info] Run completed in 10 minutes, 36 seconds.
[info] Total number of tests run: 803
[info] Suites: completed 87, aborted 0
[info] Tests: succeeded 803, failed 0, canceled 0, ignored 2, pending 0
[info] All tests passed.
```

| Suite | Phase 0 baseline | After Phase 3 |
|---|---|---|
| ergo (node) | 87 suites, 803 tests, 0 failed, 2 ignored | 87 suites, 803 tests, 0 failed, 2 ignored |
| ergo-core | 20 suites, 108 tests | 32 suites, 132 tests (24 new Modulus properties) |

**Zero regressions.** The node suite result is identical to the baseline in
`docs/baseline.md` section 5, including the same two ignored tests. Routing
validation through `ModulusInterpreter` did not disturb a single existing
assertion, which is the point of subclassing rather than editing
`ErgoTransaction.verifyInput`. Full log in
`docs/baseline-logs/03-phase3-node-suite.txt`.

Still not run, here or at baseline: the Docker-dependent `it:test` and `it2:test`
suites, for the reason in `docs/baseline.md` section 6.

## 7. Reproducing the end to end flow

`devnet/e2e.sh` runs sections 6.2 to 6.5 unattended:

```sh
bash devnet/e2e.sh /home/user/devnet
```

It needs the devnet already running per section 5, node 1's wallet initialised,
and its miner rewards matured. With Ergo's stock `minerRewardDelay = 720` and a
1 second block interval that is roughly 13 minutes from a cold genesis. The delay
was deliberately not shortened: it is a consensus parameter, and waiting costs
less than a divergence.

The helper `devnet/ModulusTx.scala` builds the addresses and transactions. Compile
it against the assembly jar:

```sh
JAR=$(ls -t target/scala-2.12/modulus-node-*.jar | head -1)
SCALAC=.../scala-compiler-2.12.20.jar
java -cp "$SCALAC:$SCALALIB:$SCALAREFL" scala.tools.nsc.Main \
  -classpath "$JAR" -d /home/user/devnet/tool devnet/ModulusTx.scala
java -cp "/home/user/devnet/tool:$JAR" ModulusTx address <commitmentHex>
```

## 8. Known gaps after Phase 3

Stated so they are not mistaken for finished work.

1. **The soft-fork trap is narrowed, not closed.** A predicate spend with a
   non-empty proof never reaches the ErgoTree path, so the common case is safe.
   An empty-proof spend is still delegated to `ErgoInterpreter`, and if upstream's
   storage rent check throws, upstream recovers into the ErgoTree path where a
   vote-disabled rule could admit an `UnparsedErgoTree` as `TrueSigmaProp`. A
   fresh genesis chain that never disables a rule cannot reach this. The durable
   fix is to refuse rule-disabling votes outright.
2. **`ModulusVerifier` is a process-global.** It is installed once at startup and
   defaults to rejecting everything. The real verifier has landed since this was
   written, and `ErgoApp` now prefers it over the stub, but the registry itself is
   still a global rather than settings plumbing.
3. **Verification is priced by proof length**, `PredicateBaseCost` plus one unit
   per `BytesPerCostUnit` bytes, since measured verification runs about 1.5 ms to
   40 ms across trace shapes and a single price is wrong in both directions. The
   constant itself is still provisional.
4. ~~**Addresses reuse Ergo's testnet prefix 16.**~~ Closed. `ModulusNetworkEncoder`
   widened the one decoder method that refused a third network, and the devnet now
   runs on prefix `32`, the value upstream declares for `NetworkType.DevNet` and
   then works around. `DIVERGENCE.md` rows 25 and 31.
5. **The stub is file-driven and unauthenticated.** Every node must be given the
   same `modulus-test-vectors.txt` by hand. Divergent files mean divergent chains.
6. **The wallet reports two networks for one key** `[E]`, found on the prefix 32
   devnet and not yet located. `/wallet/addresses` returns the key on network 32
   and `/wallet/status` returns the same key as `changeAddress` on network 16:

   ```
   /wallet/addresses            prefix 0x21  network 0x20  pubkey 0242cdee78...dd09
   /wallet/status changeAddress prefix 0x11  network 0x10  pubkey 0242cdee78...dd09
   ```

   The node's own validator then refuses its own change address, with
   `address is for network 0x10, not 0x20`. What has been ruled out: it is the
   same key, not a second one; `P2PKAddress` carries its encoder and renders with
   it, so the object was built at 16; every construction site in the wallet,
   `ErgoWalletActor`, `ErgoWalletState.getChangeAddress`, `ErgoWalletSupport` and
   `WalletCache`, reads `settings.addressEncoder`, which is demonstrably at 32
   because `/wallet/addresses` and `/utils/address` both answer at 32; and
   `WalletStorage.readChangeAddress` cannot return a 16 address, because it parses
   with the same 32 encoder and that parse fails. `ErgoWalletSupport`'s
   "Update change address" line never appears in the log, so the value comes from
   the fallback branch, which uses the actor's encoder.

   None of that is consistent with the observation, which means the missing piece
   is somewhere this has not read rather than somewhere it has. Unreachable on
   mainnet and testnet, where a stock encoder handles both networks. `e2e.sh`
   works around it by taking an address from `/wallet/addresses`, which is all it
   needed.


## 9. The real proof, end to end `[E]`

Sections 6.2 to 6.5 ran against the stub verifier and a 64 byte proof. This is
the same flow with the real one: a Zinc+ proof produced by zkFOL, the zkFOL
library bound over JNA on all three nodes, and nothing about the node's
validation path changed between the two runs.

Run 2026-09-14 on the host in `docs/baseline.md` section 3, jar
`modulus-node-6.0.5-33-78056e02`, library sha256 `791a88fd...1735e4`, id
`zkfol-native:zkfol-statement-v1/zinc-plus-66776a3`.

### 9.1 What was spent

`Zkfol.Spend.build/3` on the `hop` predicate at trace length 2, one published
claim:

```
commitment 960c8a3ca32bec94c21b7213cdf9ea6630326d6626f55dbc425d1705d3f4a89d
statement  2581 bytes      proof 161323 bytes      13 columns
```

The proof does not fit an input's spending proof field, which Ergo caps at 65535,
so the box was locked by a **version 3** proposition, which carries the proof
under raw DEFLATE. Deflated it is 19074 bytes, a ratio of 8.46. That is far better
than the 2.5x `analysis/PROOF_SIZE.md` measured across deeper traces, because
compression decays with trace depth and this trace is shallow.

### 9.2 All three nodes ran the real verifier

```
node1: Modulus predicate verifier registered from the zkFOL library, as
       zkfol-native:zkfol-statement-v1/zinc-plus-66776a3.
node2: same
node3: same
```

Unlike the section 6 run, no node was left without a verifier. The refusals below
are the real verifier saying no, not a node that could not answer.

### 9.3 A fresh box, refused twice and then opened

Order matters and the first attempt at this got it wrong: submitting the tamper
*after* the box was already spent produced a 400 about a missing input, which
says nothing about the verifier. Both refusals below are against a box that is
still in the UTXO set.

| Submitted | HTTP | Node's verdict | Box after |
|---|---|---|---|
| proof with one raw byte flipped, then deflated | 400 | `Success((false,50331))` | still unspent |
| empty proof | 400 | `Success((false,10000))` | still unspent |
| the real proof | 200 | accepted, mined | spent |

Two things to read off the costs. `50331` is `PredicateBaseCost` 10000 plus one
unit per four bytes of the **inflated** proof, 161323 / 4 rounded up, so a
compressed proof is priced by what it costs to verify and not by what it costs to
send. `10000` is the base alone: an empty proof is refused before anything is
inflated, and is not free.

The tampered proof was tampered *before* compression on purpose. Flipping a byte
of the deflated bytes would usually fail to inflate, and the refusal would be the
decompressor's. This one inflates cleanly to 161323 bytes and is refused by the
verifier.

### 9.4 The spend on the chain

```
POST /transactions -> 200
"205f51c559b73aa11e6e3c9442954cc999b49f525a0b07da15c3af5d6c6d3c91"
GET /utxo/byId/b0cbc759... -> gone

node1 height 738   node2 height 727   node3 height 727
```

Node 1 mined it; nodes 2 and 3 accepted the block. All three ran the same
verifier and none diverged.

All three submissions carry one transaction id, which is section 6.4's proof
malleability again: `bytesToSign` strips proofs, so swapping a bad proof for a
good one does not move the id. It is why the statement travels in the context
extension, which the id does cover.

## Running the harness after the toolchain moved on

Two things this repository's age makes necessary, neither discoverable from the
error they produce. Both measured 2026-09-13 against Docker 29.3.1.

1. **`dockerd` must run behind the egress proxy.** Started plain it connects
   directly, bypasses the environment's allowlist, and dies pulling image layers
   with a 403 from `production.cloudfront.docker.com` after the manifest fetch
   has already succeeded:

   ```
   env HTTPS_PROXY="$HTTPS_PROXY" SSL_CERT_FILE=/root/.ccr/ca-bundle.crt dockerd &
   ```

2. **`DOCKER_BUILDKIT=0` for the integration suites.** Docker 29 builds through
   buildkit into the containerd image store, which exports a manifest list rather
   than a legacy image id. `sbt-docker` parses the old format, so the build
   succeeds and then tagging fails with `No such image: sha256:...`. The legacy
   builder prints `Successfully built <id>` and tags cleanly:

   ```
   DOCKER_BUILDKIT=0 sbt it:test
   ```

## A note on the files in `devnet/`

`.gitignore` carries `devnet` from upstream Ergo, where it names a node's data
directory. Our harness collided with that name, so the scripts here are tracked
by force-add and `devnet/ergo.log` and any node data directory stay ignored.
**A new file added to `devnet/` will be silently untracked** unless it is
force-added too. Renaming the harness directory would remove the trap.
