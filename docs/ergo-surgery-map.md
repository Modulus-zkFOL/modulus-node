# Ergo surgery map

Where the script engine touches the node, what the wire formats actually are, how
much consensus logic we inherit, and what is safe to keep. No code was changed to
produce this document.

Pinned to `ergoplatform/ergo` @ `5528ef569a41ebccbc8658212e6ee3c97d990b96` (`v6.0.5`)
and `ScorexFoundation/sigmastate-interpreter` @ `ab0b15ceb9d34f2ccd6e68e3e2a8aa27cd16a042`
(`v6.0.6`), which is the exact source of the `sigma-state_2.12:6.0.6` jar the node
resolves.

Evidence labels: `[E]` executed here, `[S]` read from source at those commits,
`[A]` argued.

## 0. The short version

Four claims, each defended below.

1. **The evaluation seam is one line.** Every consensus-path ErgoTree evaluation in
   the node flows through `verifier.verify(box.ergoTree, ctx, proof, messageToSign)`
   at `ergo-core/.../modifiers/mempool/ErgoTransaction.scala:138` `[S]`.
2. **Both wire slots already carry arbitrary bytes.** A box locked by a 32-byte
   predicate commitment and an input carrying up to 65535 proof bytes both
   round-trip through *unmodified* Ergo serialization `[E]`. The starting
   hypothesis, that the input proof field can carry zkFOL proof bytes with
   minimal format change, survives, and more cleanly than stated (section 2.3).
3. **We inherit 81 registered consensus-visible validation rules**, 64 in the node
   and 17 in the engine, of which 59 are fatal and 38 are fatal and not
   soft-forkable off `[E]`.
4. **The sigma-state jar cannot be removed, only bypassed.** Autolykos v2 and the
   block header depend on `sigma.crypto` and `sigma.data.ProveDlog` `[S]`. This is
   the single biggest correction to the assumption this survey started from
   (section 4.1).

## 1. Call sites

### 1.1 The evaluation point

One place in the entire node evaluates an ErgoTree on the consensus path `[S]`:

```
ergo-core/src/main/scala/org/ergoplatform/modifiers/mempool/ErgoTransaction.scala:138
    val costTry = verifier.verify(box.ergoTree, ctx, proof, messageToSign)
```

inside `private def verifyInput(...)` (line 110). It builds the context immediately
above:

```scala
val proof = input.spendingProof                                   // line 129
val transactionContext = TransactionContext(boxesToSpend, dataBoxes, this)
val inputContext = InputContext(inputIndex, proof.extension)
val ctx = new ErgoContext(stateContext, transactionContext, inputContext,
                          costLimit = maxCost - currentTxCost, initCost = 0)
```

A failure is converted to `(false, maxCost + 1)`, i.e. a cost overflow, and then
checked by rule `txScriptValidation` (line 185).

### 1.2 The invocation graph

`verifyInput` is reached only from `validateStateful` (line 360), which iterates
inputs last, after the cheap checks (line 434: "Check inputs, the most expensive
check usually, so done last"). `statefulValidity` (line 446) is a `Try` wrapper
over it. Complete set of callers in main sources `[S]`:

```
ErgoTransaction.verifyInput          (the one verify() call)
  ^
ErgoTransaction.validateStateful / .statefulValidity
  ^                          ^                        ^
  |                          |                        |
ErgoState.execTransactions   UtxoStateReader          CandidateGenerator:995
  :154                       .validateWithCost:56     (fee tx check)
  |                          |
  |                          +-- ErgoMemPool:267            mempool admission
  |                          +-- CleanupWorker:90           mempool revalidation
  |                          +-- ErgoBaseApiRoute:139       POST /transactions/check
  |                          +-- CandidateGenerator:980     block candidate assembly
  |
  +-- UtxoState / DigestState block application
```

So the script check is reached through exactly five entry points:

| Category | Entry point |
|---|---|
| Stateful transaction validation | `ErgoState.execTransactions` (`nodeView/state/ErgoState.scala:154`) |
| Mempool admission | `ErgoMemPool:267` via `UtxoStateReader.validateWithCost` |
| Mempool revalidation | `CleanupWorker:90` via the same |
| Block candidate generation and mining | `CandidateGenerator:980` and `:995` |
| API transaction check | `ErgoBaseApiRoute:139` |

There is no separate "mining validates differently" path. Mining reuses
`validateWithCost`, passing a shared `ErgoInterpreter` for reuse across the
assembly loop (`CandidateGenerator.scala:956`).

### 1.3 Cost accounting

Costing is not a separate subsystem to intercept. It is the return value of
`verify`, which yields `(isValid, scriptCost)` `[S]`. Costs accumulate through the
`ValidationState[Long]` payload threaded across `validateStateful`. The fixed
components, all consensus parameters:

| Constant | Value | Source |
|---|---|---|
| `ErgoInterpreter.interpreterInitCost` | 10000, once per transaction | `ErgoInterpreter.scala:95` |
| `InputCostDefault` | 2000 per input | `Parameters.scala:308` |
| `DataInputCostDefault` | 100 per data input | `Parameters.scala:310` |
| `OutputCostDefault` | 100 per output | `Parameters.scala:312` |
| `MaxBlockCostDefault` | 1000000 per block | `Parameters.scala:318` |
| `TokenAccessCostDefault` | 100 | `Parameters.scala:306` |

Consequence for Modulus: a predicate verification has to report *some* cost so the
block cost accounting stays meaningful. A zkFOL proof verifies in roughly constant
time regardless of predicate complexity, which is a real change in the economics of
`maxBlockCost`. Flagged for Phase 2, not decided here.

### 1.4 Deserialization

This is the one place where bypassing rather than deleting meets a structural
constraint.

`ErgoBoxCandidate.serializer.parseBodyWithIndexedDigests` calls `[S]`:

```scala
val tree = DefaultSerializer.deserializeErgoTree(r, SigmaSerializer.MaxPropositionSize)
```

inline, with **no external length prefix**. The ErgoTree is self-delimiting, so the
box parser cannot skip it without parsing it. Box deserialization is therefore
coupled to the ErgoTree parser whether or not we ever evaluate a tree.

Section 2.3 shows why this turns out not to matter.

### 1.5 Wallet (out of scope for the devnet, mapped for later)

The wallet is the proving side, `ErgoProvingInterpreter extends ErgoInterpreter
with ProverInterpreter` (`ErgoProvingInterpreter.scala:44`). Entry points `[S]`:

| Path | File |
|---|---|
| `ErgoWalletService.signTransaction` | `nodeView/wallet/ErgoWalletService.scala:226, 658` |
| `prover.sign(...)` | `ErgoWalletService.scala:480, 677` |
| Prover construction from mnemonic | `ErgoWalletSupport.scala:38, 42, 83, 147` |
| Prover held in wallet state | `WalletVars.scala:25, 65` |
| Unsafe prover (no hints) | `ergo-wallet/.../ErgoUnsafeProver.scala:24, 39` |

For a devnet these can be left entirely alone: they produce sigma proofs for
sigma-locked boxes, and Modulus boxes will be locked by predicate commitments that
the wallet does not know how to spend. The wallet becomes inert rather than wrong.
Making it produce zkFOL proofs is a later project.

## 2. Binary formats

### 2.1 Where the script bytes live

`ErgoBoxCandidate` serializes as `[S]`:

```
putULong(value)
putBytes(serializeErgoTree(ergoTree))     <- the script slot, self-delimiting
putUInt(creationHeight)
putUByte(nTokens); tokens...
putUByte(nRegs);   registers R4..R9...
```

The ErgoTree itself is `header byte, [optional size], [optional constants], body`.
Header bit layout `[S]`:

```
  7  6  5  4  3  2  1  0
  |  |  |  |  |  +--+--+-- language version (currently 0)
  |  |  |  |  +----------- size bit: whole-tree size follows the header
  |  |  |  +-------------- constant segregation
  |  |  +----------------- reserved
  |  +-------------------- reserved for GZIP
  +----------------------- header continues into more bytes (VLQ)
```

Caps: `MaxPropositionBytes = 4096`, `MaxBoxSize = 4096`, `MaxRegisters = 10`,
`MaxTokens = 255` `[S]`, all from `sigma.data.SigmaConstants`.

### 2.2 Where the spending proof lives

`Input = (boxId: 32 bytes, spendingProof: ProverResult)` and `[S]`:

```scala
ProverResult.serializer.serialize:
  w.putUShort(obj.proof.length)          // VLQ-encoded unsigned short
  w.putBytes(obj.proof)
  ContextExtension.serializer.serialize(obj.extension, w)
```

Measured round-trip capacity of that field `[E]`:

| Proof bytes | Serialized `Input` | Overhead over proof+boxId | Round-trip |
|---|---|---|---|
| 0 | 34 | 2 | ok |
| 127 | 161 | 2 | ok |
| 128 | 163 | 3 | ok |
| 16383 | 16418 | 3 | ok |
| 16384 | 16420 | 4 | ok |
| **65535** | **65571** | **4** | **ok** |
| 65536 | - | - | `IllegalArgumentException: Value 65536 is out of unsigned short range` |

So the proof field is a VLQ-length-prefixed opaque byte string with a hard ceiling
of **65535 bytes**, and the length prefix costs 1 byte below 128, 2 below 16384,
3 up to 65535.

### 2.3 Verdict on the starting hypothesis

The hypothesis was that the existing input proof field can carry zkFOL proof bytes
with minimal format change.

**It survives, and the required format change is zero, on both sides.**

The proof side is straightforward: `ProverResult.proof` is already an opaque
`Array[Byte]`, never interpreted by the serializer, capped at 65535 bytes.

The box side is the surprising half. ErgoTree already has an escape hatch for bytes
it cannot parse: `UnparsedErgoTree`, introduced so old nodes can tolerate
soft-forked script features. If the size bit is set, an unparsable body is caught
and wrapped, with the reader correctly advanced. Measured `[E]`:

| Script slot content | Result |
|---|---|
| header `0x08` (v0 + size bit) + VLQ(32) + 32 junk bytes | parses as `UnparsedErgoTree`, 34 bytes preserved |
| header `0x00` (v0, no size bit) + 32 junk bytes | throws `SerializerException: Cannot handle ValidationException, ErgoTree serialized without size bit` |
| header `0x1a` (v2 + size bit + segregation) + junk | parses as `UnparsedErgoTree` |
| header `0x28` (reserved bit 5 + v0 + size bit) + junk | parses as `UnparsedErgoTree` |
| header `0x0f` (version 7 + size bit) + junk | throws `Tree version (7) is above activated script version (3)` |

And end to end through the real box serializer `[E]`:

```
tree.root.isLeft (UnparsedErgoTree)          = true
tree.bytes = 34 bytes, equal to input        = true
box serialized                               = 73 bytes
box round-trip propositionBytes preserved    = true
parsed back root.isLeft                      = true
box id stable                                = true
```

A box locked by a 32-byte predicate commitment is 73 bytes and survives unmodified
Ergo serialization with a stable box id. The encoding is:

```
0x08              1 byte    ErgoTree header: version 0, size bit set
VLQ(len)          1 byte    length of the commitment (32 -> single byte)
<commitment>     32 bytes   the predicate commitment
                 --------
                 34 bytes   total in the script slot, against a 4096 cap
```

### 2.4 The trap in that escape hatch

This is the most important security finding in this document.

`Interpreter.propositionFromErgoTree` `[S]`:

```scala
case Left(UnparsedErgoTree(_, error)) if validationSettings.isSoftFork(error) =>
  TrueSigmaProp
case Left(UnparsedErgoTree(_, error)) =>
  throw new InterpreterException("Script has not been recognized ...")
```

An unparsed tree is rejected by default, but if the validation rule that rejected
it has been **soft-fork-disabled**, the proposition becomes `TrueSigmaProp`: the box
becomes spendable by anyone, with no proof at all.

Those settings are consensus state. `ErgoValidationSettings` carries
`sigmaSettings: SigmaValidationSettings`, is serialized into the block `Extension`
(`ErgoValidationSettings.toExtensionCandidate`), and is mutated by on-chain voting
through `ErgoValidationSettingsUpdate` `[S]`.

So if Modulus stores predicate commitments as `UnparsedErgoTree` and leaves Ergo's
soft-fork voting machinery intact, a future vote can silently convert every Modulus
box into an anyone-can-spend box. **Phase 2 must either neuter that voting path or
put the commitment somewhere the soft-fork handler cannot reinterpret.** This is a
decision, not a detail, and it is listed as an open question in section 6.

### 2.5 What the context extension carries

`ContextExtension` is `Map[Byte, EvaluatedValue[SType]]`, i.e. typed sigma constants
keyed by a byte `[S]`. Limits: at most `Byte.MaxValue` = 127 entries, negative keys
rejected on parse, and each value goes through sigma's `ValueSerializer`.

Two ids are already reserved `[S]`:

| Id | Use |
|---|---|
| 127 | storage rent, `Constants.StorageIndexVarId`, read in `ErgoInterpreter.verify` |
| 126 | pay-to-script-hash script, `Pay2SHAddress.scriptId` |

Modulus public inputs must avoid both.

Note the coupling: context extension values are sigma typed constants, so putting
public inputs there keeps a dependency on sigma's value serializer even if nothing
is evaluated. That is a cost, not a blocker, since section 4 shows the jar stays
anyway.

### 2.6 What the proof commits to

`messageToSign = ErgoLikeTransaction.bytesToSign(tx)`, which serializes the whole
transaction with every proof replaced by an empty one but **context extensions
retained** (`inputToSign = Input(boxId, ProverResult(Array[Byte](), extension))`)
`[S]`.

Two consequences:

- Public inputs placed in the context extension are covered by the signed message
  and cannot be malleated by a relayer. Good.
- `tx.id = Blake2b256.hash(messageToSign)` excludes proofs, so proofs are malleable
  with respect to the transaction id, the same property segwit gives Bitcoin `[S]`.
  Swapping a valid proof for another valid proof does not change the txid.

### 2.7 Addresses

`ErgoAddressEncoder.toBytes` is `(networkPrefix + addressTypePrefix) byte, content,
checksum = hash256(prefix ++ content).take(ChecksumLength)`, Base58 `[S]`.

| Type | Prefix | Content |
|---|---|---|
| P2PK | 1 | serialized group element, a `ProveDlog` |
| Pay2SH | 2 | 24 bytes, a 192-bit script hash |
| Pay2S | 3 | the full serialized ErgoTree |

Network prefixes: mainnet 0, testnet 16 `[S]`. `devnet.conf` already sets
`addressPrefix = 16`.

Pay2SH is the closest existing analogue to a predicate-commitment address: a short
hash rather than an inline script. Its 24-byte content is narrower than a 32-byte
commitment, so Modulus needs either its own address type prefix or a widened
content field. Phase 2 decision.

## 3. Consensus-critical validation clause census

### 3.1 Counting method

"Consensus-critical validation clause" is ambiguous, so four distinct numbers are
reported under explicit definitions rather than one number under a vague one.

- **Definition A, registered rules.** An entry in a validation rule registry, each
  with a stable numeric id that is part of consensus state and can be referenced by
  soft-fork votes. Two registries exist: `org.ergoplatform.settings.ValidationRules.rulesSpec`
  in the node (ids 100 to 501) and sigma's `ValidationRules.ruleSpecs` (ids from
  1000). Counted by instantiating `ErgoValidationSettings.initial` and reading
  `.rules.size` and `.sigmaSettings.size`.
- **Definition B, fatal rules.** Registered rules whose handler produces a fatal
  rather than recoverable result. The registry's own doc comment says "Fatal errors
  are consensus-critical, while recoverable errors are implementation-specific",
  so this is upstream's definition, not mine. Counted by invoking each
  `RuleStatus.invalidMod(...)` and reading `.isFatal`.
- **Definition C, hard rules.** Fatal and `mayBeDisabled = false`, so not
  removable by a soft-fork vote. This is the irreducible core.
- **Definition D, call sites.** Textual `.validate*(...)` invocations in the main
  source trees. A single rule id may be checked at several sites, and some checks
  bypass the registry entirely, so this counts enforcement points rather than rules.

### 3.2 The numbers

Definitions A to C, obtained by execution `[E]`:

| Measure | Count |
|---|---|
| Node registry `ValidationRules.rulesSpec` | **64** |
| of which fatal (consensus-critical) | **59** |
| of which recoverable | 5 |
| of which `mayBeDisabled = false` | 42 |
| of which fatal **and** not disableable | **38** |
| Node rule id range | 100 to 501 |
| Engine registry `sigmaSettings` | **17** (ids 1000 to 1015, 1019) |
| **Total registered, consensus-visible** | **81** |

Definition D, by direct count of the main trees `[S]`:

| File | `.validate*` sites |
|---|---|
| `ErgoTransaction.scala` | 30 |
| `HeadersProcessor.scala` | 16 |
| `ErgoStateContext.scala` | 15 |
| `ExtensionValidator.scala` | 7 |
| `FullBlockSectionProcessor.scala` | 6 |
| `ErgoState.scala` | 3 |
| `UtxoState.scala` | 2 |
| `CandidateGenerator.scala` | 2 |
| `BlocksApiRoute.scala` | 1 |
| `NipopowAlgos.scala` | 1 |
| **Total** | **85** |

**The headline number for what this fork inherits and maintains is 81 registered
consensus-visible validation rules, 59 of them fatal, 38 of them fatal and not
soft-forkable off** `[E]`.

### 3.3 Limits of this count

Stated so the number is not over-read:

- It excludes checks not routed through a registry: bare `require`, `sys.error`,
  and plain conditionals inside serializers and `ErgoInterpreter.checkExpiredBox`.
  Those are consensus-critical too but have no id and cannot be counted the same way.
- The sigma count is the *active* rule set. `ruleSpecs` differs between v5 and v6
  activation (v6 swaps `CheckAndGetMethod` for `CheckAndGetMethodV6`), so 17 is the
  size, not a fixed identity set.
- Exactly **one** of the 81 is the script check we are replacing: `txScriptValidation`,
  "Scripts of all transaction inputs should pass verification", fatal,
  `mayBeDisabled = false` `[S]`. The other 80 are inherited unchanged.

That last point is the real content of the number. Replacing ErgoScript changes one
rule. Forking Ergo means owning the other eighty.

## 4. Blast radius

### 4.1 Correcting the starting assumption

The starting assumption was that the script engine largely lives in
`sigmastate-interpreter` and is consumed by the node as a library dependency.

True for the *evaluator*. Not true for the *jar*. The node's keep-list modules
depend on non-script parts of sigma-state `[S]`:

| Module we keep | sigma import | What it is |
|---|---|---|
| `mining/AutolykosPowScheme.scala` | `sigma.crypto.CryptoFacade`, `sigma.data.ProveDlog` | secp256k1 ops; miner public key |
| `mining/AutolykosSolution.scala` | `sigma.crypto.{CryptoConstants, EcPointType}` | solution is over EC points |
| `mining/mining.scala` | `sigma.crypto.{BcDlogGroup, CryptoConstants, EcPointType}`, `sigma.serialization.GroupElementSerializer`, `sigmastate.crypto.DLogProtocol.DLogProverInput` | the group itself |
| `modifiers/history/header/Header.scala` | `sigma.{Colls, VersionContext}`, `sigma.crypto.EcPointType`, `sigma.data.{CBigInt, CGroupElement, CHeader}` | header is exposed to scripts as `CHeader` |
| `modifiers/history/ADProofs.scala` | `sigmastate.utils.Helpers` | utility |

`AutolykosSolution.pk: EcPointType` and `AutolykosPowScheme.deriveExternalCandidate(candidate, pk: ProveDlog)`
mean the miner's identity is literally a sigma proposition `[S]`.

**Conclusion `[A]`:** removing the `sigma-state` dependency is not on the table for
this project. The realistic goal is to stop *evaluating* ErgoTree on the validation
path while keeping the library for crypto, collections, and serialization. The plan
was already to bypass rather than delete, so it does not change, only the
expectation of what a clean end state looks like.

`build.sbt` already provides the lever if we later need a modified engine build:
`SIGMASTATE_VERSION` overrides the dependency pin `[S]`.

### 4.2 Files touched by the replacement

Ranked by how much has to change.

| Tier | Files | Nature of change |
|---|---|---|
| Core | `ergo-core/.../ErgoTransaction.scala` | route `verifyInput` through `PredicateVerifier` |
| Core | `ergo-wallet/.../ErgoInterpreter.scala` | the `verify` override is where storage rent already special-cases; the natural interception point |
| New | `PredicateVerifier` interface and stub | new files, no upstream diff |
| Config | `settings/`, `src/main/resources/devnet.conf` | network magic, genesis, difficulty |
| Untouched but affected | `ErgoState`, `UtxoStateReader`, `CandidateGenerator`, `ErgoMemPool`, `CleanupWorker`, `ErgoBaseApiRoute` | call the same seam; no edit expected |

Coupling context: 79 of 337 files in the four `src/main` trees import sigma `[E]`,
but the great majority are API codecs, wallet, and indexer paths, not validation.

### 4.3 Network protocol and address formats

| Question | Answer |
|---|---|
| Does the P2P protocol change? | No `[A]`. Messages carry serialized transactions and blocks. If box and input encodings are unchanged (section 2.3), nothing in the protocol changes. |
| Does the network magic change? | Yes, deliberately. 4 bytes `[S]`: mainnet `[1,0,2,4]`, testnet `[2,3,2,3]`, devnet `[2,2,4,4]`, default `[2,2,2,2]`. Modulus needs a distinct value so it can never handshake with Ergo. |
| Do addresses change? | Yes, a new derivation is needed (section 2.7), but the *encoder* format, prefix plus content plus checksum, is reusable. |
| Does the transaction serialization change? | No, on the evidence in section 2.3. |

### 4.4 What a fresh genesis lets us skip

| Skipped | Why |
|---|---|
| Migration of any kind | Chain starts empty. |
| Soft-fork activation logic | No deployed rules to fork away from. Note this is *skippable*, not *harmless*: section 2.4 shows the soft-fork path is actively dangerous if left live. |
| Ergo mainnet compatibility | Distinct magic guarantees isolation. |
| Checkpoint logic | `ErgoState.execTransactions` short-circuits all transaction validation below `nodeSettings.checkpoint.height` `[S]`. Irrelevant at genesis, but worth knowing it exists: it is an existing whole-validation bypass. |
| NiPoPoW and UTXO snapshot bootstrapping | Optional sync modes, not needed for a three-node devnet. |
| EIP-27 re-emission rules | `txReemission` is gated on `chainSettings.reemission.checkReemissionRules` `[S]` and can stay off. |

## 5. Keep list

Each item confirmed separable from script evaluation, or flagged where it is not.

| Item | Separable? | Evidence |
|---|---|---|
| **Autolykos v2** | Yes from the *evaluator*, **no** from the sigma *jar* | `AutolykosPowScheme` imports only `sigma.crypto.CryptoFacade` and `sigma.data.ProveDlog`; it never touches `ErgoTree` or `Interpreter` `[S]`. PoW verification is `CryptoFacade.exponentiatePoint` / `multiplyPoints` on secp256k1 `[S]`. |
| **P2P networking** | Yes | `network/message/*` deals in magic bytes and serialized modifiers. `MagicLength = 4`, `HeaderLength = MagicLength + 5` `[S]`. No script types. |
| **Block headers** | Yes, with a caveat | `Header.scala` imports `sigma.data.CHeader`, the script-visible view of a header `[S]`. That is a one-way adapter: headers do not depend on evaluation, evaluation depends on headers. Safe to keep; the adapter becomes dead weight once nothing evaluates. |
| **AVL+ state and proofs** | Yes, cleanly | `avldb` is its own sbt module and imports no sigma at all `[E]`, 15 files, 1591 lines. `ADProofs.scala` uses `BatchAVLVerifier` and imports only `sigmastate.utils.Helpers` `[S]`. `DigestState` verifies via `proofs.verify(stateChanges, rootDigest, expectedHash)` `[S]`, independent of scripts. |
| **Data inputs** | Yes mechanically, **but they lose their purpose** | Data inputs exist to enrich script context: they flow into `TransactionContext(boxesToSpend, dataBoxes, this)` and then into `ErgoContext` `[S]`. They are validated for existence (`txDataBoxes`) and charged for (`dataInputCost`), and otherwise only scripts read them. Keeping the mechanism is free; making it *useful* means surfacing data-input contents to predicates as public inputs. Phase 2 question. |
| **Storage rent** | **No. This is entangled with the cut.** | The storage rent rule is implemented *inside* `ErgoInterpreter.verify` `[S]`. If `hasEnoughTimeToBeSpent && proof.length == 0 && extension contains var 127`, it calls `checkExpiredBox` and returns `Constants.StorageContractCost` **without evaluating the ErgoTree at all**. `checkExpiredBox` enforces the fee, creation height, output value, and preservation of all registers except R0 and R3. |

### 5.1 The storage rent finding, expanded

Replacing `ErgoInterpreter.verify` wholesale would silently delete storage rent, a
consensus rule on the keep list. It must be preserved deliberately.

The same code is also the best news in this document: **Ergo already has a
non-ErgoTree admission path discriminated by an empty proof plus a context extension
variable.** Modulus needs exactly that shape, with a non-empty proof and a different
variable. The precedent for the seam is already in the file we need to edit.

## 6. Open questions for Phase 2

Decisions, not findings. Listed so they are made deliberately.

1. **Where does the predicate commitment live?** `UnparsedErgoTree` in the script
   slot works today with zero format change (2.3) but carries the soft-fork
   anyone-can-spend trap (2.4). Alternatives: a register, or a reserved ErgoTree
   version number. Requires a decision and, if the script slot wins, disabling the
   soft-fork reinterpretation path.
2. **What cost does a predicate verification report?** Constant-time verification
   breaks the assumption behind `maxBlockCost`. Options: a flat per-proof cost, or a
   cost derived from the public input size.
3. **Where do public inputs go?** Context extension is covered by `messageToSign`
   (2.6) and so is malleation-safe, but its values are sigma typed constants, which
   keeps a serializer dependency. Ids 126 and 127 are taken.
4. **Storage rent.** Preserve `checkExpiredBox` verbatim as a pre-check ahead of the
   predicate path, keeping the empty-proof discriminator.
5. **Data inputs.** Decide whether predicates can read them, and if so how they
   reach the proof as public inputs.
6. **Address type.** New prefix, or widen Pay2SH content from 24 to 32 bytes.
7. **Proof size budget.** 65535 bytes is the hard input cap (2.2), and
   `MaxBlockSizeDefault` is 512 KiB `[S]`. A worst-case 64 KiB proof means about 8
   spends per block. If zkFOL proofs are near that size, either block size or proof
   size has to move. Needs a real proof size from the zkFOL side.

## Appendix: reproducing the measurements

The three probes behind the `[E]` claims in sections 2 and 3 are in
`docs/probes/`. Each compiles against the node's own test classpath:

```sh
. ./env8.sh
sbt -batch -Denv=test "++2.12.20" "export ergoCore/Test/fullClasspath" | tail -1 > /tmp/cp.txt
CP=$(cat /tmp/cp.txt)
SCALAC=/root/.cache/coursier/v1/https/repo1.maven.org/maven2/org/scala-lang/scala-compiler/2.12.20/scala-compiler-2.12.20.jar
SCALALIB=$(find /root/.cache/coursier -name "scala-library-2.12.20.jar" | head -1)
SCALAREFL=$(find /root/.cache/coursier -name "scala-reflect-2.12.20.jar" | head -1)
java -cp "$SCALAC:$SCALALIB:$SCALAREFL" scala.tools.nsc.Main -classpath "$CP" -d docs/probes docs/probes/*.scala
java -cp "docs/probes:$CP" Probe   # input proof field capacity      (section 2.2)
java -cp "docs/probes:$CP" Tree    # ErgoTree opaque-byte acceptance  (section 2.3)
java -cp "docs/probes:$CP" Box     # full box round-trip              (section 2.3)
java -cp "docs/probes:$CP" Count   # validation rule census           (section 3.2)
```
