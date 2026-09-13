# The verifier boundary

The seam between Modulus consensus and zkFOL proof verification: the interface,
the stub standing in for the real verifier, the choice of bridge to the Rust
implementation, and the exact proof-carrying transaction format.

Evidence labels: `[E]` executed here, `[S]` read from source at the pinned
commits, `[A]` argued.

## 1. The interface

`ergo-core/src/main/scala/org/ergoplatform/modulus/PredicateVerifier.scala`:

```scala
trait PredicateVerifier {
  def verify(commitment: PredicateCommitment,
             publicInputs: Array[Byte],
             proof: Array[Byte]): Boolean
}
```

A `PredicateCommitment` is a fixed 32 bytes, built only through
`PredicateCommitment.fromBytes: Array[Byte] => Try[PredicateCommitment]`, which
defensively copies and compares by value. It is a type rather than a raw
`Array[Byte]` because it crosses a module boundary and carries a width invariant
that consensus depends on.

**Latency budget: single digit milliseconds per call on commodity hardware.**
Taken from the project brief as a constraint, and since met: real predicates
verify in 0.6 to 1.8 ms (section 3.4a).

### 1.1 The contract, and why each clause is load bearing

Four clauses, documented on the trait and enforced by the integration in Phase 3.

**Total.** Every call returns for every input, including malformed proofs and
malformed public inputs. It must not hang.

**No timeouts. Ever.** This is the sharpest constraint and it drives the bridge
choice in section 2. A timeout makes the verdict depend on wall-clock time, so
two nodes with different load, hardware, or scheduling can reach opposite
conclusions about the same transaction. Opposite conclusions about a transaction
are a chain split. A verifier that can hang must be fixed, not bounded by a timer.

**Deterministic.** Same triple, same answer, on every node and platform, forever.
No clocks, no randomness, no ambient state, no dependence on allocation addresses
or iteration order.

**Pure.** No observable side effects, so verdicts may be cached and calls
reordered or skipped. The node already relies on this: the mempool verifies a
transaction on admission and the block path verifies it again on application.

**Throwing means the verifier is broken, not that the proof is invalid.** A
thrown exception is a fault to report, never a normal rejection. Callers treat it
as fail-closed, refusing the transaction, which matches how Ergo already handles
an interpreter failure: `ErgoTransaction.verifyInput` converts a `Failure` into
`(false, maxCost + 1)` and lets rule `txScriptValidation` reject it `[S]`.

### 1.2 What is deliberately not in the interface

**Cost.** Ergo's interpreter returns `Try[(Boolean, Long)]`, the `Long` being the
script cost that feeds block cost accounting `[S]`. `PredicateVerifier` returns a
plain `Boolean` because a zkFOL proof verifies in time essentially independent of
the predicate it proves, so there is no meaningful per-predicate cost for the
verifier to report. Costing becomes a node policy applied at the call site rather
than a verifier output. What that policy should be is still open, and is listed
in section 6.

**The spending context.** The verifier is given public inputs, not a transaction.
Deciding which parts of the spending context are bound into the public inputs is
a consensus question, settled in section 3, and it belongs at the call site where
the context exists.

## 2. The bridge to Rust

Phase 4 implements this. The choice is made now because it constrains the
interface, and because one option turns out to be unavailable.

### 2.1 The options

**Panama / FFM (`java.lang.foreign`). Ruled out, not chosen against.** The
baseline runs JDK 8, matching Ergo CI, which uses `java: [adopt@1.8]` on every
job `[S]`. Checked directly `[E]`:

```
$ javap java.lang.foreign.Linker
Error: class not found: java.lang.foreign.Linker
```

FFM was finalised in JDK 22. Using it means moving the whole project off JDK 8,
which changes the baseline, the CI matrix, and the bytecode target (`build.sbt`
compiles with `-release 8` throughout `[S]`). That is a large, separate decision
and it is not worth taking to get an FFI mechanism when JNI is already present.

**JNI.** In-process, roughly tens of nanoseconds of call overhead, which is
nothing against a millisecond-scale verification. Needs a native library on
`java.library.path` and a per-platform build. Ergo already does exactly this on a
consensus-critical path: `org.ethereum:leveldbjni-all:1.18.3` is the AVL+ state
database `[S]`. So the packaging and deployment problem is one the project has
already accepted.

**JNA.** Also in-process, no C shim, pure Java plus libffi. Per-call overhead is
microseconds rather than nanoseconds, which against a 5 ms budget is under a
tenth of a percent, so performance is not what separates it from JNI. It is
simpler to build and harder to get subtly wrong.

**Subprocess / IPC.** A separate process, length-prefixed protocol over pipes or
a socket. The attraction is fault isolation: a panic or a segfault kills the
child, not the node.

### 2.2 The choice: JNI, with JNA as the fallback

The tempting answer is the subprocess, because crash isolation sounds like
exactly what consensus-critical code wants. It is the wrong answer, for one
reason that outweighs the rest.

**A subprocess forces a timeout, and a timeout is a consensus bug.** Any IPC
design has to decide what to do when the child does not answer. There are only
two options and both are bad:

- Impose a timeout. Now the verdict depends on wall-clock time. A node under load
  times out and rejects a transaction that a faster node accepted, and the chain
  splits. This converts a performance problem into a correctness problem.
- Impose no timeout. A hung child hangs the node exactly as an in-process hang
  would, and the isolation that motivated the subprocess is gone.

In-process has no such dilemma. The call either returns or the JVM dies, and a
dead node is fail-stop: it produces no verdict at all rather than a wrong one,
and it cannot disagree with the network about a block.

The secondary arguments point the same way `[A]`. The subprocess needs a
persistent worker pool to avoid paying process spawn per verification, and that
pool is real machinery with its own failure modes: restart storms, request and
response correlation, backpressure, file descriptor exhaustion. Every one of
those is new consensus-adjacent code. The in-process options add none of it.

So: **JNI**, via the Rust `jni` crate, subject to hard rules on the Rust side.

1. `catch_unwind` at every boundary function. A Rust panic unwinding into the JVM
   is undefined behaviour. Panics become a typed error return, which the Scala
   side turns into an exception, which is fail-closed per section 1.1.
2. No timeouts, no threads, no clocks, no global mutable state anywhere on the
   verification path.
3. Verification is total and bounded: every input returns, memory use is bounded
   by the input sizes, and there is no allocation that can fail unrecoverably.
4. The proof and public input buffers are copied across the boundary, not shared.
   Consensus correctness is worth one memcpy of at most 64 KiB.
5. The library is version-pinned and its build is reproducible, since two nodes
   running different verifier builds is the same chain split by another route.

**JNA is the fallback** if the JNI glue proves painful to build or package. It
has identical semantics for everything above, since it is also in-process, and
its extra microseconds per call do not matter. The decision between them is an
ergonomics question, not a correctness one, so it can be deferred to Phase 4
without re-opening this analysis.

### 2.3 What would change the decision

Stated so this is falsifiable rather than a preference `[A]`:

- If the zkFOL verifier turns out **not** to be provably terminating on adversarial
  input, in-process becomes untenable, because there is then no way to bound a
  malicious proof without a timer. The answer in that case is not a subprocess
  with a timeout, it is to make verification total, because a timeout splits the
  chain either way.
- If the project moves to JDK 22 or later for unrelated reasons, FFM becomes
  available and is strictly better than JNI on packaging and safety. Revisit then.
- If measured verification latency is far above the single digit millisecond
  budget, the bottleneck is the prover system, not the bridge, and none of this
  analysis changes.

## 3. The proof-carrying transaction format

### 3.1 Serialization changes: none

The surgery map established that both wire slots already carry opaque bytes. The
format below is built to exploit that, so **no Ergo serialization format is
changed by Phase 2**. This is the single most useful property of the design: it
keeps the P2P protocol, the transaction encoding, the box encoding, and box ids
all identical to mainline, and it keeps the Phase 3 diff confined to validation
logic.

### 3.2 The box: locked by a predicate commitment

The box script slot holds 36 bytes:

```
  offset  size  value  field
  0       1     0x08   ErgoTree header: language version 0, size bit set
  1       1     0x22   VLQ length of the body that follows (34)
  2       1     0xBC   Modulus marker
  3       1     0x01   Modulus proposition format version
  4       32    ...    the predicate commitment
                --
                36     total, against a MaxPropositionBytes cap of 4096
```

Three fields need justifying.

**The size bit in the header (0x08) is mandatory.** Without it, sigma turns an
unparsable body into a hard `SerializerException` instead of an
`UnparsedErgoTree`. Measured `[E]`:

| Script slot | Result |
|---|---|
| `0x08` + VLQ(n) + body | `UnparsedErgoTree`, bytes preserved |
| `0x00` + body (no size bit) | `SerializerException: Cannot handle ValidationException, ErgoTree serialized without size bit` |

**The marker byte 0xBC is load bearing, and choosing it badly breaks the chain.**
This is the part that is easy to get wrong, and an earlier draft of this design
did get it wrong.

A commitment is a hash, so its bytes are effectively uniform. Putting a bare
commitment in the script slot means asking sigma's parser to accept 32 uniformly
random bytes. Fuzzed over 100000 random commitments `[E]`:

| Script slot body | Unparsed | Hard throw | **Parsed as a real tree** |
|---|---|---|---|
| bare random 32 bytes | 76284 | 23610 | **106** |
| `MDLS` + `0x01` + random 32 bytes | 100000 | 0 | 0 |
| `0xBC` + random 33 bytes | 50000 of 50000 | 0 | 0 |

Two failure modes, both fatal. A hard throw means the box, and therefore any
transaction or block containing it, cannot be deserialized at all: roughly one
commitment in four would be unspendable and un-relayable. Worse, **106 in 100000
random commitments parse as genuine, evaluatable ErgoScript**, which means about
one Modulus box in a thousand would be governed by an arbitrary script nobody
chose.

A fixed ASCII magic like `MDLS` happened to pass the 100000 sample, but that is
an accident of those particular bytes, not a property. When the randomness was
moved to start immediately after the marker, `0x4D` (the `M`) failed `[E]`. A
consensus format must not rest on an accident.

`0xBC` is safe structurally, not empirically. Reading sigma's dispatch `[S]`:

```scala
// ValueSerializer.deserialize
val firstByte = toUByte(r.peekByte())
val v = if (firstByte <= LastConstantCode) {   // LastConstantCode = 112
  constantSerializer.deserialize(r)            // length-dependent, fragile
} else {
  val opCode = r.getByte().asInstanceOf[OpCode]
  val ser = getSerializer(opCode)               // CheckValidOpCode(serializer, opCode)
  ser.parse(r)
}
```

`0xBC` is 188, above `LastConstantCode`, so it dispatches as an opcode. It has no
registered serializer, so `getSerializer` raises `CheckValidOpCode`, a
`ValidationRule`, which throws a `ValidationException`, which
`deserializeErgoTree` catches and converts to `UnparsedErgoTree` `[S]`. **That
happens at the first byte of the body, before any following byte is read**, so the
outcome cannot depend on the commitment at all.

Selection rule, so the choice is reproducible: of the 143 bytes in the opcode
region, 42 have no registered serializer in sigma 6.0.6 `[E]`. `0xBC` is the
midpoint of the largest contiguous run of undefined opcodes, 184 to 192
inclusive, placing it as far as possible from any allocated opcode on either
side.

**The version byte is separate from the ErgoTree language version** in the header,
which stays 0 because that is what stock Ergo requires. Version `0x01` governs
the commitment encoding and, for now, the proof encoding with it.

### 3.3 The input: proof and public inputs

```
Input.boxId                       32 bytes, unchanged
Input.spendingProof.proof         the zkFOL proof, raw, at most 65535 bytes
Input.spendingProof.extension     ContextExtension with one entry:
                                    key 0x00 -> ByteArrayConstant(publicInputs)
```

**The proof field carries raw proof bytes with no envelope.** No magic, no
version. The box proposition already carries a version byte, and the proof is
only ever read once the proposition has identified the box as Modulus's, so a
second version would be a second source of truth for one decision. If the proof
encoding ever needs to change independently, the proposition version bumps.

Capacity is 65535 bytes, measured, with a VLQ length prefix costing 1 byte below
128, 2 below 16384, and 3 up to the ceiling `[E]`.

**Public inputs go in context extension variable 0.** Ids 126 and 127 are already
taken, by pay-to-script-hash and by storage rent respectively `[S]`; no other id
is reserved. Variable 0 is free.

The reason to put them there rather than anywhere else is that
`ErgoLikeTransaction.bytesToSign` strips every proof but **retains every context
extension** `[S]`. So the public inputs are covered by the message the proof is
made against and by the transaction id, and cannot be altered in flight by a
relaying node. The proof itself is not covered, which is the same
proof-malleability property segwit gives Bitcoin, and is why the proof must not
be trusted to describe its own inputs.

### 3.4 Worked size

A minimal Modulus spend, one input and one output:

| Part | Bytes |
|---|---|
| input boxId | 32 |
| proof length prefix | 1 to 3 |
| proof | up to 65535 |
| extension count + key | 2 |
| public inputs constant | 2 + len |
| output box (36 byte proposition, no tokens, no registers) | 73 |

A 32-byte-commitment box is 73 bytes end to end, confirmed through the real box
serializer with a stable box id `[E]`.

### 3.4a Measured on real predicates `[E]`

The figures in 3.5 were measured at the Rust layer against a synthetic trace,
because the Elixir frontend could not run. It can now, and the real numbers
confirm them.

| predicate | program steps | proof_bytes | prove_ms | verify_ms | fits 65535? |
|---|---|---|---|---|---|
| `power(8)` | 179 | 40916 | 4.0 | **0.8** | yes |
| `fibonacci(8)` | 187 | 35340 | 2.5 | **0.6** | yes |
| `hop(16)` | 231 | **112886** | 2.8 | **1.8** | **no** |

Proved and verified through `Examples.EBench.measurement/4`, so `Uair.emit` then
`Prover.prove_uair` through the real Rustler NIF. Backend `zinc-plus-7cf72c4`.
Raw capture in `docs/devnet-evidence/real-predicate-measurement.txt`.

Three things this settles.

**Verification is comfortably inside budget.** 0.6 to 1.8 ms against the single
digit millisecond constraint in section 1. The contract holds and so does the
JNI choice in section 2.

**The synthetic figures were sound.** The Rust-layer estimate for a small trace
was 40680 bytes; real `power(8)` is 40916. The roughly 40 KiB floor is a property
of the proof system, not of the measuring harness.

**The input proof field is unusable, confirmed on a real predicate.** `hop(16)`
is a small program, 231 steps, and produces 112886 bytes, well past the 65535
ceiling. This is why the proofs move to their own block section.

One further limit surfaced, unrelated to proof size. The default
`measured_fibonacci(32)` refuses before proving at all:

```
{:error, Zkfol.Witness, {:heap_exhausted, "the derivation exceeded 256000000 heap words"}}
```

A typed refusal from the AL derivation rather than a prover failure. Predicate
size is bounded by derivation memory well before proof size binds, which matters
when sizing a real contract.

### 3.5 The constraint this format inherits, now measured

**This is the finding that most affects the design, and it is bad news.**

zkFOL proofs do not fit the input proof field at realistic trace sizes. Measured
by proving a per-row AIR through the real Zinc+ prover `[E]`:

| num_vars | rows | cols | proof_bytes | prove_ms | verify_ms | fits 65535? | per 512 KiB block |
|---|---|---|---|---|---|---|---|
| 6 | 64 | 4 | 40680 | 5.5 | 2.6 | yes | ~12 |
| 8 | 256 | 4 | 56624 | 7.4 | 3.3 | yes, barely | ~9 |
| 10 | 1024 | 4 | **100216** | 12.1 | 6.0 | **no** | ~5 |
| 10 | 1024 | 8 | **106760** | 16.1 | 5.5 | **no** | ~4 |
| 12 | 4096 | 8 | **260944** | 42.3 | 13.2 | **no** | ~2 |

Provenance: zkFOL `b6866d60`, zinc-plus rev `b87cbc7c`, rustc 1.91.0, cargo
release profile, `parallel` on and `simd` off, on an Intel Xeon at 2.80GHz with
4 cores and 16 GiB, the host in `docs/baseline.md` section 3. Harness:
`native/zkfol_zinc_plus/src/measure.rs` in the zkFOL repository, run with
`cargo test --release -- --nocapture --test-threads=1 measure`.

Read carefully, because the caveats matter:

- The constraint proved is `col0 + col1 = 0` per row, not a real predicate.
  Proof size in this system is governed by trace shape, `num_vars` and column
  count, rather than by constraint complexity, so these figures are
  representative **for size**. They are not a real zkFOL predicate end to end:
  the Elixir frontend could not be run here because `repo.hex.pm` and
  `builds.hex.pm` are blocked by egress policy, so the trace was constructed
  directly at the Rust layer.
- Timings are from one run on a shared 4 core container and should be treated as
  order of magnitude, not as benchmarks.
- Proof size has a large floor. Even 64 rows costs 40680 bytes, already two
  thirds of the whole input proof field, so the problem is a constant, not just
  growth.

**Consequences.**

1. The single digit millisecond latency budget in section 1 is **met** for small
   traces: 2.6 to 6.0 ms up to 1024 rows. That assumption survives.
2. The 65535 byte input proof field is **not** viable. It is exceeded somewhere
   between 256 and 1024 trace rows, which is a small predicate.
3. Even ignoring the field limit, 512 KiB blocks hold only a handful of
   predicate spends. Block throughput is bounded by proof size, not by cost.

None of the fixes are free, and all of them need sign-off:

- **Widen the proof field.** `ProverResult.serializer` writes the length with
  `putUShort`, capping it at 65535 `[S]`. Changing it to `putUInt` is a
  serialization change, the exact category the project brief says to ask about
  first.
- **Move proofs out of the input.** Carry them in a separate block section, the
  way Ergo already carries `ADProofs`, leaving a digest in the input. Larger
  change, but it stops proofs counting against transaction size.
- **Raise `MaxBlockSize`.** It is a voted consensus parameter with a hard
  `MaxBlockSizeMax` of 1 MiB `[S]`, so this buys a factor of two at most.
- **Shrink the proof.** A prover-side question about PCS parameters, outside this
  repository.

The first two are real options; the third is not enough on its own.

## 4. The stub

`TestVectorPredicateVerifier` accepts exactly the `(commitment, publicInputs,
proof)` triples it is constructed with and rejects everything else, including any
triple with a single component altered. `TestVectorPredicateVerifier.rejectAll`
rejects unconditionally.

It exists so Phase 3 can build and test the whole chain surgery before the Rust
verifier exists. **It proves nothing.** It must never run on a network holding
value, and Phase 3 should make that hard to do by accident.

## 5. Tests

12 properties, all passing `[E]`, in
`ergo-core/src/test/scala/org/ergoplatform/modulus/ModulusPredicateSpec.scala`:

```
[info] ModulusPredicateSpec:
[info] - PredicateCommitment accepts exactly 32 bytes
[info] - PredicateCommitment rejects null rather than throwing
[info] - PredicateCommitment compares by value and defends its bytes
[info] - proposition round-trips and is fixed width
[info] - parse returns None for non-Modulus bytes and never throws
[info] - parse rejects a proposition with any header byte altered
[info] - every proposition parses as UnparsedErgoTree with bytes preserved
[info] - a Modulus box survives a stock ErgoBox round-trip with a stable id
[info] - stub accepts exactly its vectors
[info] - stub rejects a vector with any component changed
[info] - stub does not let a proof cross between commitments
[info] - rejectAll rejects everything, including nulls
[info] Tests: succeeded 12, failed 0, canceled 0, ignored 0, pending 0
```

Two of these are the ones that matter. `every proposition parses as
UnparsedErgoTree` and `a Modulus box survives a stock ErgoBox round-trip` go
through sigma's real serializers rather than asserting on byte layout, because
the entire claim of section 3.1 is that stock Ergo accepts this encoding
unchanged, and only the real parser can demonstrate that.

Reproduce with:

```sh
. ./env8.sh
sbt -batch -Denv=test "++2.12.20" "ergoCore/testOnly org.ergoplatform.modulus.ModulusPredicateSpec"
```

## 6. Still open after Phase 2

1. **The soft-fork trap is not yet closed.** Surgery map section 2.4: an
   `UnparsedErgoTree` becomes `TrueSigmaProp`, spendable by anyone, if the
   validation rule that rejected it is disabled by vote. Modulus propositions are
   `UnparsedErgoTree`, so this applies to every Modulus box. Phase 3 must make the
   predicate path take precedence over the soft-fork path, and should disable the
   rule-disabling vote entirely on a chain that has no rules to fork away from.
2. **Cost policy.** What a predicate verification contributes to block cost.
3. **Storage rent ordering.** `checkExpiredBox` must be preserved and must run
   ahead of the predicate path, keeping its empty-proof discriminator.
4. **Address derivation.** A new address type prefix for predicate commitments.
5. **Proof size against block size**, per section 3.5.

## 6. The Phase 4 blocker is not the language boundary

Measured 2026-09-13 against zkFOL 0.5.0 (`a99ce40`), zinc-plus pin `66776a3`.

The question put to Jeremy was how Rust code answers a question asked by Java
code. Their answer was JVM to BEAM to Rust, by JInterface jars or an Elixir
daemon, and they called it janky. Reading the code says the jank is avoidable
and also beside the point.

### The call needs no Elixir `[S]`

`ZincPlusPiop::verify` takes public parameters, the proof, the public trace,
`num_vars`, and two pure Rust projection functions. No callback into the BEAM,
no clock, no randomness. So a Rust verify-only library called from the JVM
through JNI would do, and neither JInterface nor a daemon is needed.

### But the verifier needs the statement, and the statement moves `[E]`

`RuntimeUair::signature()` reads a `Spec`: column counts, shifts, the constraint
program, word lookups, selected groups, point ties, composed reads. None of it
is in the proof. Today it is set by Elixir immediately before proving.

The question that matters is whether that `Spec` is a function of the predicate,
because a Modulus box commits to a predicate in 32 bytes and nothing else.
Measured, one predicate (`fib`, identical `pred` hash `79186830`) against five
honest witnesses:

| n | len | num_vars | cols | program ops | last shift |
|---|----:|---------:|-----:|------------:|-----------:|
| 1 | 1 | 3 | 4 | 115 | `{1,2}` |
| 5 | 5 | 3 | 5 | 167 | `{4,4}` |
| 8 | 8 | 4 | 5 | 167 | `{4,9}` |
| 13 | 13 | 4 | 5 | 167 | `{4,4}` |
| 16 | 16 | 5 | 5 | 167 | `{4,17}` |

So the spec is **not** a function of the predicate. What varies and what does not
is worth separating, because it decides how hard this is to fix:

- **Predicate-determined, and stable** `[E]`: the constraint program itself
  (hash `95451040`, 0 of 167 ops differ between n=5, 8 and 13), `word_lookups`,
  `point_ties`.
- **Witness-determined** `[E]`: `len`, `num_vars`, the column count, and the
  shift list. The last shift is `{ones_col, 2^num_vars - len + 1}`, which is the
  index pin: it is where the claimed `n` actually lives.

### Why that is a soundness problem and not an inconvenience

If the spec travels with the spend, the spender chooses it. A box committed to
"fib holds" could be spent by supplying the `n=1` spec, four columns and 115
ops, together with a perfectly valid `n=1` proof. The verifier checks the proof
against the spec it was handed, it passes, and the spender has proven `fib(1)`
to open a box that meant `fib(16)`. The commitment never had a chance to object,
because it commits to the predicate and the claim lives in a shift.

Putting Elixir on the node does not help. Deriving the spec requires the
witness, and only the spender has it; a node that tried would be proving, not
verifying.

### What has to change, and where

Not in the node, and not in the transport. In `lib/zkfol/uair.ex`:

1. **Fix the trace height per predicate** rather than sizing it to the witness,
   so `num_vars` and the column count stop moving. Padding already exists.
2. **Get the claim out of the shift list.** The claimed `n` must be public data
   the verifier reads and the node can compare against the spend, not a
   structural field the spender picks.

Do those two and the spec becomes predicate-determined, the 32 bytes can digest
it, and everything downstream is ordinary engineering: one JNI entry point and a
canonical spec encoding.

Until then, no transport is safe, because every one of them lets the spender
choose what was proved.
