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
than a verifier output. That policy is item 2 of section 6: a flat
`PredicateBaseCost` plus one unit per 4 proof bytes. What it does not price is
item 7, the work a crafted statement can ask the verifier for.

**The spending context.** The verifier is given public inputs, not a transaction.
Deciding which parts of the spending context are bound into the public inputs is
a consensus question, and it belongs at the call site where the context exists.
As built the answer is none of it: section 3.3 sets out what the statement
carries, and it carries nothing about the spend. That is an open gap rather than
a decision, and it is item 6 in section 6.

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
   is undefined behaviour. As built there is no typed error return to make: the
   ABI is `zkfol_verify(statement, statementLen, proof, proofLen) -> int`, so a
   caught panic comes back as 0 and the Scala side reads it as an ordinary
   refusal rather than as a fault. That is still fail-closed, and still
   deterministic, since a panic is a function of the input bytes and every node
   panics on the same proof. What it costs is that a broken verifier and an
   invalid proof are indistinguishable to consensus, and since `DIVERGENCE.md`
   row 41 removed the log line, to the operator as well. `[S]`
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
relaying node. The proof itself is not covered, and nothing else covers it
either. This is unlike segwit, where the witness is malleable but the signature
inside it still commits to the transaction through the sighash. Here no part of
the spend reaches the verifier at all: `verifyPredicate`
(`ModulusInterpreter.scala:174-185`) never consults `message`, and neither the
`PredicateVerifier` trait nor the C ABI has a parameter for it. So a
`(statement, proof)` pair that opens a commitment opens it in any transaction,
against any box carrying that commitment, for anyone who has seen the bytes,
and the proof must not be trusted to describe its own inputs. Closing this does
not need a change to the C entry point, which can keep taking a statement and a
proof. It needs a change to what the box's 32 bytes commit to, with a matching
check at the node's call site. It is item 6 in section 6. `[S]`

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

**The input proof field is unusable raw, confirmed on a real predicate.**
`hop(16)` is a small program, 231 steps, and produces 112886 bytes, well past
the 65535 ceiling. This is why the proofs move to their own block section, and
why version `0x03` deflates. Section 3.4b measures what deflate actually buys
on these predicates, and the answer moves the wall rather than removing it.

One further limit surfaced, unrelated to proof size. The default
`measured_fibonacci(32)` refuses before proving at all:

```
{:error, Zkfol.Witness, {:heap_exhausted, "the derivation exceeded 256000000 heap words"}}
```

A typed refusal from the AL derivation rather than a prover failure. Predicate
size is bounded by derivation memory well before proof size binds, which matters
when sizing a real contract.

### 3.4b Deflated, on real predicates `[E]`

Version `0x03` of `PredicateProposition` carries the proof deflated, and 3.4a's
raw figures say nothing about whether that is enough. The band recorded in the
zkFOL repository, 2.40x to 2.91x, came from synthetic proofs, and the synthetic
and real proofs diverged when the backend pin moved to 0.5.0: the real ones grew
about 40% and the synthetic ones grew by a flat five bytes. So this is measured on the
bytes of proofs of predicates the pipeline actually emits.

Method: `analysis/dump_uairs.exs` in the zkFOL repository writes each UAIR out as
the NIF receives it, and the Rust test `how_far_a_real_proof_compresses` proves
each dump and compresses the proof it produced. Intel Xeon @ 2.10GHz, 4 cores,
15 GiB, Linux 6.18.44-fc-v24, rustc 1.91.0, cargo release, backend
`zinc-plus-66776a3`, gzip 1.12 and xz 5.4.5.

| statement | rows | cols | raw | gzip -9 | ratio | fits 65535 deflated? |
|---|---:|---:|---:|---:|---:|---|
| `hop(5)` | 8 | 12 | 161291 | 19265 | 8.37x | yes |
| `hop(16)` | 8 | 12 | 161291 | 19023 | 8.48x | yes |
| `hop(64)` | 8 | 12 | 161291 | 18929 | 8.52x | yes |
| `fibonacci(10000)` doubled mod | 16 | 38 | 269790 | 54546 | 4.95x | yes |
| `fibonacci(32)` registers | 64 | 6 | 65102 | 28255 | 2.30x | yes |
| `power(2^32)` | 64 | 7 | 67258 | 29778 | 2.26x | yes |
| `fibonacci(32)` registers mod | 64 | 8 | 96777 | 33542 | 2.89x | yes |
| `fibonacci(64)` registers mod | 128 | 8 | 104830 | 39672 | 2.64x | yes |
| `fibonacci(128)` registers mod | 256 | 8 | 116055 | 48617 | 2.39x | yes |
| `fibonacci(256)` registers mod | 512 | 8 | 130900 | 58413 | 2.24x | yes |
| `fibonacci(512)` registers mod | 1024 | 8 | 148501 | 74546 | 1.99x | **no** |
| `fibonacci(1000)` registers mod | 1024 | 8 | 148501 | 79640 | 1.86x | **no** |
| `fibonacci(2000)` registers mod | 2048 | 8 | 176410 | 95055 | 1.86x | **no** |

The `registers mod` rows are one predicate at seven trace lengths, so depth is
the only thing that varies across them. Figures are gzip, which wraps the same
deflate stream `ProofCompression` reads in an 18 byte container; raw deflate is
that much smaller.

**The wall is trace shape, not the 40 KiB floor.** Down the `registers mod`
sweep, 512 rows deflates to 58413 with 7122 bytes of headroom and 1024 rows
deflates to 74546, which is 9011 over; `num_vars` is an integer so there is no
shape in between. Section 3.5's conclusion 2, that the field is exceeded
somewhere between 256 and 1024 rows, was right about the location and measured
the wrong thing: raw it is 64 to 256 rows, deflated it is 512 to 1024. Rows are
not the only axis either. The doubled kernel is sixteen rows and 38 columns and
already costs 54546 deflated, so a wide shallow predicate reaches the wall as
fast as a narrow deep one.

**Compression ratio decays with trace depth**, from 8.5x at 8 rows to 1.86x at
2048. A shallow trace takes a hundred openings from a codeword only a few dozen
positions long, so positions are opened more than once and deflate eats the
repeats; deeper, the repetition stops. This is why no single ratio can be used to size the format,
and why the 2.40x floor that made version 2 look deferrable was the wrong number
to defer against.

**`MaxInflatedBytes` was below a real proof, and below its own rationale.
Removed.** `ProofCompression` used to cap inflation at 256 KiB, sized against the
largest proof then measured, 140880 bytes. Its docstring said the cap was "where
inline stops being the right answer". The doubled `fibonacci` kernel deflates to
54546 bytes, so by that test it is inline, and it inflates to 269790, 7646 over
the cap. The proof went into the field and then could not come back out.

That was not an off-by-a-bit. Because the ratio decays with depth, inline
eligibility and inflated size are different axes: an 8 row proof buys 8.5x and a
2048 row proof buys 1.86x, so the largest inline-eligible proof is roughly 557 KB
raw at the shallow end and 122 KB at the deep end. A single constant cannot
express "inline stops here" across that spread.

The constant is gone and the bound is now the cost model's, which was already
exact. A proof of n bytes costs `PredicateBaseCost` plus one unit per
`BytesPerCostUnit`, so anything past
`(maxBlockCost - PredicateBaseCost) * BytesPerCostUnit` cannot fit under
`maxBlockCost` in any block and could never have been admitted. Refusing to
inflate past that loses nothing legitimate, and a bomb still pays for every byte
it makes a node hold, because inflation is still counted as it is produced.
`inflate` takes the cap as a required argument with no default, so a caller has
to say what it can afford rather than inherit a guess. At the stock
`maxBlockCost` of 1000000 that bound is 3960000 bytes.

**What this does to version 2.** It stays deferred for everything the examples
run today, `hop` included, which was the open question. It becomes required as
soon as a predicate's trace passes the shape measured here, and that is a bound
on what a Modulus contract can be, not a performance note.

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

Status at `e6786dc05`. Items 1 to 5 were the Phase 2 list and four of them are
closed; items 6 and 7 are the ones to read.

1. ~~**The soft-fork trap is not yet closed.**~~ Closed. Surgery map section
   2.4: an `UnparsedErgoTree` becomes `TrueSigmaProp`, spendable by anyone, if
   the validation rule that rejected it is disabled by vote, and every Modulus
   proposition is an `UnparsedErgoTree`. `ModulusInterpreter.verify` answers a
   non-empty proof on a Modulus proposition itself and never consults
   `super.verify`, so a predicate spend cannot reach the ErgoTree path at all
   (`ModulusInterpreter.scala:52-62`, reasoning at :28-33). `[S]`
2. ~~**Cost policy.**~~ Answered, and item 7 is what it does not cover. A
   predicate spend is charged `PredicateBaseCost` (10000) plus one unit per 4
   proof bytes, read before any verification is attempted and charged on a
   refusal too. `DIVERGENCE.md` row 9. `[S]`
3. ~~**Storage rent ordering.**~~ Closed. `isStorageRentSpend` is checked
   before the predicate branch and keeps the empty-proof discriminator verbatim
   against `ErgoInterpreter.verify` so the two cannot drift
   (`ModulusInterpreter.scala:52-55` and :153-156). `[S]`
4. ~~**Address derivation.**~~ Closed. `ModulusAddress.AddressTypePrefix = 4`,
   beside Ergo's 1, 2 and 3, with Ergo's Base58 and checksum unchanged.
   `DIVERGENCE.md` rows 21, 25 and 43. `[S]`
5. ~~**Proof size against block size**, per section 3.5.~~ Closed by the
   version 2 and version 3 propositions. A version 2 input carries a 32 byte
   digest and the proof travels in the `BlockProofs` section, which is capped
   at 2,048,576 bytes by rule 311 and is not counted against `maxBlockSize`, so
   the 65535 byte proof field and the 512 KiB transactions section stop bounding
   throughput. Version 3 relieves the field for compressible proofs without a
   section. `DIVERGENCE.md` rows 50 to 53. `[S]`
6. **The proof is not bound to the spend it authorises.** The box commits to
   `Sha256(statement)`, and the statement is spec plus public columns: no
   transaction id, no box id, no input index, no outputs, no height. So a
   `(statement, proof)` pair is replayable into any transaction by anyone who
   has seen it, which is front-running in the mempool and permanent reuse
   against any other box on the same predicate. Closing it does not need a
   change to the C entry point: `zkfol_verify` can keep taking a statement and
   a proof. It needs a change to what the box commitment covers, together with
   a check the node makes at the call site, because the circuit sees only
   integers and has no transaction context, so the comparison has to happen
   outside the proof. Writing the spending transaction's id into a public
   column is not available under the present rule: the digest covers the
   public columns, which fixes them when the box is created, and the statement
   travels inside the very transaction whose id it would have to contain. Read
   against the zkFOL tree at `1f71015` (`lib/zkfol/uair/wire.ex:83`,
   `native/zkfol_zinc_plus/src/statement.rs:309-315`). See sections 1.2 and
   3.3. `[S]`
7. **Nothing bounds the work one verification can ask for.**
   `predicateVerificationCost` reads proof length and nothing else, and the
   cost ceiling is checked after `verifier.verify` has returned
   (`ErgoTransaction.scala:139` against :168), so the cost model bills for work
   it cannot refuse. There is no timeout, by the section 1.1 contract. Nothing
   caps the statement: it rides in `ContextExtension` variable 0 and only the
   enclosing transaction's size bounds it. In the public zkFOL 0.6.1 crate the
   statement declares `num_vars` and verifier setup allocates `1 << num_vars`
   (`native/zkfol_zinc_plus/src/lib.rs:76-79` and `config.rs:157`), with no
   check between the two, and a box can be funded against any 32 bytes the
   attacker likes. Whether the pinned private tree bounds `num_vars` in
   `statement.rs` is not known here and is the first thing to establish. Until
   a worst case is measured on a crafted input rather than an honest one, the
   168 ms per full block in `ModulusInterpreter`'s cost scaladoc is a statement
   about honest traffic.

### 6.1 Items 6 and 7 on 2026-12-11

Added with phase 4 of `docs/contracts-design.md`. The items above are left as
they were written.

**Item 6 is closed for proposition versions 4 and 5, and stays open for 1 to
3.** A contract box commits to a rule and a context descriptor, and the node
writes the statement's public columns from the spending transaction
(`DIVERGENCE.md` rows 64 to 67). The comparison happens outside the proof, at
the call site, as this item said it would have to, and the C entry point is
unchanged. A proof for such a box is bound to every fact its descriptor names
and to nothing else, so two transactions that agree on all of those share it:
that is what lets a fee input or a change output differ. Executed through
`statefulValidity` with the real verifier: a proof opens the box for the
transaction it was made for, and for no transaction that moves one nanoERG
less to the output the descriptor names `[E]` (`ContractValidationSpec`). A box
of versions 1 to 3 is as replayable as it was.

**Item 7, measured on a crafted input** `[E]`
(`docs/probes/contracts/statement_shapes.py`, the release library at zkFOL
`1f71015`, a 15 GiB machine). The pinned tree does bound `num_vars`, to 1 to
32 `[S]` (`statement.rs`, `parse`). It then reserves the public columns before
reading them: one vector of `num_public` columns, and for each a vector of
`2^num_vars` cells. Neither count is held to the bytes that remain, as the
counted sections are. So a statement of forty-two bytes that declares a cube
and carries no cells asks for the whole allocation:

| Header | Asked for | Outcome |
|---|---|---|
| `num_vars` 30, one public column, no cells | 8 GiB | verdict 0 |
| `num_vars` 31, one public column, no cells | 16 GiB | the process aborts |
| `num_vars` 32, one public column, no cells | 32 GiB | the process aborts |
| `num_vars` 1, `2^32 - 1` public columns, no cells | 96 GiB | the process aborts |

The abort is Rust's allocation failure, which is not a panic and is not caught
by the handler `verify` installs. In a node the library runs inside the JVM, so
the node dies with it. Reaching it needs no permission `[A]`: a version 1 or 3
box can be created against any 32 bytes, among them the digest of such a
statement, and its spend passes `ModulusStatement.pins` and goes to the
library. The mempool validates what it is sent, so one transaction is enough
for each node that receives it. Whether the first two rows abort depends on
the machine's memory and overcommit setting; the last does not on any machine
this is likely to run on.

Statements that carry every cell they declare came back with verdict 0 in
under 50 ms at every shape tried, including `2^32 - 1` columns declared and
`2^20` rows present. That is a garbage proof against a well-formed statement,
so it is a floor and not a worst case: the work a crafted proof can ask for is
still not measured.

The contract path does not reach this. For versions 4 and 5 the node computes
the statement's length from the header, refuses one a block could not pay for
before allocating it, and hands the library a statement with every declared
cell present (row 67). Versions 1 to 3 do reach it, today, on `main`.

Two fixes, neither made in phase 4 because neither is part of it. In the
library, reserve nothing a remaining byte does not account for, which changes
no verdict. Or in the node, in front of the library: refuse a statement shorter
than the cells its own header declares, which the library would refuse anyway
once it had survived asking.

The second is built, on the branch `claude/verifier-statement-guard`, as
`DIVERGENCE.md` row 68: `NativePredicateVerifier.carriesItsCells`. With it the
four shapes above are answered `false` through the node's binding and the JVM
is still there; with the check switched off and nothing else changed, the same
test ends the JVM with `memory allocation of 17179869184 bytes failed` `[E]`
(`NativePredicateVerifierSpec`, with the release library). The first fix is
still wanted. The library has other callers than this node, and the node's
check is one more thing that must agree with the parser it stands in front of.

**The same on the public line's library, 2026-12-13** `[E]`. Phase P of
`docs/contracts-design.md` builds the library from zkFOL 0.7.0, which reads
statement version 2 and says so in its id,
`zkfol-statement-v2/zinc-plus-55bf115`. A version 2 statement has seven
sections between the header and the cells where version 1 has six, so the
crafted statements are forty-six bytes where they were forty-two. The probe
now writes them in the version the library names. The result is the one above:
of sixteen shapes the same four end the process, with the same allocation
sizes, on that library and on the version 1 library run again beside it. The
header is laid out alike in both versions, so `carriesItsCells` reads the same
two counts at the same offsets and is unchanged, and
`NativePredicateVerifierSpec` holds it to both. The library still wants the
first fix on either line.

## 7. The Phase 4 blocker is not the language boundary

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

### What changed, and where `[E]`

Not in the node, and not in the transport. In `lib/zkfol/uair.ex`, on zkFOL
`fcae385`: `Uair.emit/4` now takes the trace length as an input and refuses a
witness that does not stand at it, with a typed
`{:witness_length_not_declared, _}`. `Zkfol.Prover.prove/3` passes it through as
`:len`.

That one input pins everything structural, because every moving part was
downstream of the length. Pinning `len` pins `num_vars`; `num_vars` pins the `mu`
bit rows `Composed.lower/3` allocates per dynamic pointer, which is one extra
committed column and 24 extra ops per doubling of the trace `[E]`; that pins the
column count and the program. The region shift still carries the length, and that
is now correct rather than dangerous, because the length is the box's to declare
instead of the spender's to imply.

Two things this mapping turned up that the plan above had wrong.

**The program was never predicate-determined in general.** `:len` is an AST leaf
that `resolve/4` substitutes as a literal, and it reaches the program by three
routes: a pointer read's cube index, a naturality in `lib/zkfol/nodes.ex`, and the
relational surface directly, where a user may simply write `len`. `[E]` One
pointer predicate at trace lengths 5 and 7 emits program constants
`[-1,5,2,4,-2,1]` and `[-1,7,2,4,-2,5,3,1]`, 451 ops against 859. The earlier
claim that the program was stable held for the predicates probed, not for the
emitter.

**The shift list is verifier-visible, demonstrated rather than argued.** `[E]`
Forging one unused duplicate shift onto an otherwise valid UAIR turns a passing
proof into `verifier_rejected`; a shift amount equal to the cube height panics
inside the pinned zinc instead.

### What a fixed spec does not settle

Determinism was half the problem and the smaller half. `[E]` `hop(5)` and
`hop(16)` already emit byte-identical specs, all nine spec lines, differing only
in cells, which is exactly what a declared length now buys every predicate. They
are still two different statements. What separates them is a cell, and a cell is
committed, so it is the prover's. A box that pins only the spec is opened by
either.

The claim is what lifts it. Emitted with a claim on that cell, `n` heads a public
column: `num_public` becomes 1, the column reads `[5, 1, 1, …]` against
`[16, 1, 1, …]`, and the verifier holds it in the clear and absorbs it into its
own transcript rather than taking the prover's word `[S]`. So the box must commit
to the spec **and** the claim, and the node must compare the public column
against the box. The first is now well defined; the second is node work and is
not written.

What remains for Phase 4 is therefore what it always was, minus the blocker: a
canonical spec encoding, a digest the box can carry, one JNI entry point, and the
public-column check on the spend.

### 6.2 The library guard, and a crafted proof, 2026-12-14

**The first fix of 6.1 is made, in the library** `[E]`. zkFOL topic
`claude/guard-public-cells` at `b501917`, based on `1a2902b`, the commit that
introduced the reservation, and merged into `claude/public-line` as `a583822`,
with `05801cf` setting its test to version 2's seven sections. `parse` now holds
the public cells to the bytes left after the sections before it reserves
anything for them, and refuses a header that declares more. No verdict moves: a
statement whose cells do not fill the rest exactly was refused before as well,
whenever the reservation did not end the process first.

| Check | Library of `38cca7b` | Library of `05801cf` |
|---|---|---|
| `statement_shapes.py`, sixteen shapes | four end the process | none does, every one answered 0 |
| verifier id | `zkfol-statement-v2/zinc-plus-55bf115` | the same |
| the thirteen real statements, from their wire form | verify | verify |
| the node's Modulus specs | 321 of 321 | 321 of 321 |

The id did not move because neither the statement format nor the backend did.
At `05801cf` the crate's ten tests pass, run one at a time since they share the
spec a run reads, and the compiler's 234 examples pass with and without
proving, with dialyzer clean `[E]`.
On the testnet line the same topic was run where it was made: before the guard
its new test took the test binary down with `memory allocation of 17179869184
bytes failed`, after it the test passes and that line's thirteen real
statements still verify. `carriesItsCells` (row 68) stays: the first chain's
library does not have the guard, and the node's check costs nothing.

**A crafted proof ends the process, and a node with it** `[E]`. 6.1 left the
work a crafted proof can ask for unmeasured. It is measured now, and the answer
is not a cost. The backend's proof decoder reserves memory from counts that the
proof itself declares. In `zinc-protocol` at both pins,
`Proof::read_transcription_bytes_exact` decodes nested parts that each read a
`u32` count and call `Vec::with_capacity` with it before reading a single
element: the combined sumcheck's group count and variable count
(`piop/src/sumcheck/multi_degree.rs`), a sumcheck's message count
(`piop/src/sumcheck.rs`), and the lookup proof's group count, its parents and
its chunk lifts (`piop/src/lookup/gkr_logup/structs.rs`) `[S]`. A panic in that
decoder is caught and answered false. A failed reservation is not.

The crafted proofs are a real one with one count changed and nothing else: the
proof's framing walked to the combined sumcheck, past three commitments, the
Zip+ bytes, the ideal check and the resolver, and its group or variable count
set to `2^32 - 1`.

| Proof | Library | Outcome |
|---|---|---|
| the real `hop(64)` proof | the public line's, `38cca7b` and `05801cf` | verdict 1 |
| the same, the combined sumcheck's variable count `2^32 - 1` | both | the process aborts, `memory allocation of 103079215080 bytes failed` |
| the same, its group count `2^32 - 1` | both | the process aborts, 34359738360 bytes |
| a real `hop(64)` proof of the testnet line, the same two changes | `zkfol-statement-v1/zinc-plus-66776a3` | both abort, at the same sizes |

Through a node: a devnet of two nodes, the jar of `b196e41`, the public line's
library. A version 1 box was funded at the `hop(64)` commitment, and node 2 was
sent a spend of it whose proof was the real one with the variable count
changed. The HTTP call got no answer, node 2's process was gone, and the last
line of its log was `memory allocation of 103079215080 bytes failed`. Node 1,
which was not sent it, went on. The statement was the real one, so
`ModulusStatement.pins` and `carriesItsCells` passed it to the library as they
should. Every proposition version reaches the decoder, contracts among them,
since the proof is the spender's in all of them `[A]`.

**Why the bytes alone cannot bound it** `[S]`. Some elements decode from no
bytes at all: a sumcheck message of degree 0 is zero field elements. A proof
that declares four billion of them needs no more bytes than one that declares
one, so holding each count to the bytes that remain, as the statement's
sections are held, would still let it ask for 100 GB one element at a time.
The bound has to come from the shape the statement fixes, which the decoder is
not given: a variable count is at most 32, and the group count follows from
the spec.

**Not fixed.** Three ways, and which is the owner's to choose:

1. Fix the decoders in the backend. Hold each count to what the bytes and the
   statement's shape allow, and decode to an error where it reserves today.
   That is where the bug was born. It needs a commit of `zinc-plus` the project
   controls, so a fork of `mariari/zinc-plus`, and a new pin, which moves the
   verifier id and with it `testnet.conf`. Before the testnet's restart is the
   cheapest moment for that.
2. A pre-check in zkFOL, in front of the decoder: walk the proof's framing at
   this pin and refuse a count the statement's shape cannot need. The id
   stays. It writes the backend's format down a second time, must accept every
   proof the decoder accepts, and must move with every pin.
3. Verify out of process in the node, so that a library that dies takes only
   its helper with it. That covers every way the library can die and not only
   this one, and it needs care that a crash on one node never becomes a
   refusal of a block the others accept.

Until one of them is in, any node an attacker can reach is stopped by one
transaction. The script that made the crafted proofs is not in this tree,
because what it reproduces is not fixed.

The first way is taken, in 6.3.

### 6.3 The backend fixed in a Modulus fork, 2026-12-14

**The first way of 6.2 is taken** `[E]`. The owner chose the fix in the
backend. `Modulus-zkFOL/zinc-plus` is a fork of `mariari/zinc-plus` with its
history, and its branch `claude/bound-proof-counts` is three commits on
`55bf115`, the commit the public line pinned:

| Commit | What a proof could name | At `55bf115` | At `ad21f9e` |
|---|---|---|---|
| `52ac220` | eleven counts the decoders read: a sumcheck's messages; the combined sumcheck's groups and a group's rounds; the lookup proof's groups, parents, chunk lifts, multiplicity vectors, batched layers and layers; a lookup table type's pairs and selections | each reserved before a byte of what it counts was read; a failed reservation aborts | each vector grows as its elements are read, so a short proof panics on the read that runs off its end, which is caught. A degree-0 group's rounds spend no bytes, so their count is held below 64, the width of an index into the hypercube |
| `616b9b5` | the leaf count of a Merkle path in the Zip+ bytes, a `u64` not absorbed into the transcript | above 2^63 the split of the path walk was `next_power_of_two() / 2`, which a release build wraps to 0: the walk never shrank and grew its path until an allocation failed | above the top power of two the split is the top power of two; the walk is at most 64 steps, and a count that disagrees with the tree fails the path's checks |
| `ad21f9e` | the witness length in a lookup group's meta | not held to anything; the group verifiers take the row count from it, and in an int group whose column count is not a power of two they size an eq table of 2^w_num_vars entries by it | must be the trace's rows, as every prover writes it, or the group is an `UndeclaredGroup` |

The third is argued from the code and was not run `[A]`: reaching that table
needs a witness tree that passes its layer checks, which bind nothing until
the leaves, and so a prover written to fake one. The first two were run.

zkFOL carries the pin as the topic `claude/pin-bounded-zinc-plus` at
`2b9494d`, based on `d6b8b2d`, the commit that set the `55bf115` pin, and merged
into `claude/public-line` as `c3df89a`. No zkFOL source changed: the backend's
name in the verifier id is read from the lockfile, so the id moves by itself, to
`zkfol-statement-v2/zinc-plus-ad21f9e`. Each changed file of the fork carries a
line saying it was modified, as the Apache 2.0 licence asks of a modified file.

**What the audit covered** `[S]`. Every decoder reachable from
`Proof::read_transcription_bytes_exact` (fourteen files), the reads of the
Zip+ bytes during verification, and each value a proof supplies that the
verifier then uses as a size: the commitments' batch sizes, held to the
UAIR's signature before the verifier uses the proof for anything; a group's
lookup count, chunk count and table type, held to the declared groups or
asserted; a sumcheck's degrees, which are byte-backed; the Merkle leaf count;
and the witness length. Reads that split a slice before they allocate, such as
`read_f_inner_slice`, `read_counts` and `read_const_many`, were already bounded
and are unchanged.

**Run** `[E]`, on an Intel Xeon @ 2.30GHz, 4 cores, 15 GiB, Linux 6.18.44, with
rustc 1.91.0 for the backend and the library:

| Check | `55bf115` | `ad21f9e` |
|---|---|---|
| each of the eleven new decoder tests, run alone | kills its test binary, `memory allocation of N bytes failed`, N from 34 to 584 GB | passes |
| the new Merkle test | fails in a debug build, `attempt to add with overflow` | passes |
| the new test that doubles each group's witness length in a two-group proof | group 0 refused late, as `FinalEvaluationMismatch` | both refused at the declaration, as `UndeclaredGroup` |
| the backend's whole workspace, debug | | 395 passed, 0 failed, 7 ignored |
| clippy of stable 1.97 on the four changed crates, capped to warnings | | 402 findings, all on lines the fork did not touch |
| nightly rustfmt, file by file | | no difference beyond what upstream's own files already show |

The library, built by `bin/build-verifier.sh` from `c3df89a`: id
`zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e`, sha256
`75feb68314c9cb3df50ca87d450bef37b730b3e3dd8644e0620465675387550c`, 8135104
bytes. Against it and the library of `05801cf`, each case in a child process
with a 4 GB address-space limit:

| Input | `05801cf` (`55bf115`) | `c3df89a` (`ad21f9e`) |
|---|---|---|
| the real `hop(64)` proof | verdict 1 | verdict 1 |
| the same, its first Merkle leaf count `2^63 + 1` | aborts after 11 s, `memory allocation of 4294967296 bytes failed` | verdict 0 |
| the same, the combined sumcheck's variable count `2^32 - 1` | aborts, 103079215080 bytes | verdict 0 |
| the same, its group count `2^32 - 1` | aborts, 34359738360 bytes | verdict 0 |
| `statement_shapes.py`, sixteen shapes | none ends the process | none ends the process |
| the thirteen real version 2 statements, from their wire form, with each tampered form | verify, tampered forms refused | the same, case for case |

At `c3df89a` the crate's ten tests pass, run one at a time since they share
the spec a run reads (2012 s), the compiler's 234 examples pass with and
without proving (24 s and 95 s), and dialyzer and the formatter are clean
`[E]`. The NIF those examples loaded reports `zkfol-statement-v2/zinc-plus-ad21f9e`.
With the new library the node's Modulus specs pass, 321 of 321 at each of Scala
2.12.20, 2.13.18 and 2.11.12, with the thirteen real pairs as their vectors `[E]`.

The first chain's library, `zkfol-statement-v1/zinc-plus-66776a3`, aborts on
the leaf count too, after 14 s, and on both sumcheck counts (6.2). Nothing
fixes it, and `testnet.conf` no longer names it.

**Through nodes** `[E]` (`docs/devnet-evidence/verifier-move-rehearsal.txt`).
A devnet of two nodes on the jar of `b196e41`. Node 1 ran the library of
`05801cf` under its id, mined, and accepted and mined an honest spend of a box
at the `hop(64)` commitment. Node 2 started empty, with the library of `c3df89a`
under its id, and synced node 1's chain from genesis through that spend in 28
seconds. Node 2 was then sent three spends of a second box carrying the three
crafted proofs above, and answered each with HTTP 400, "Scripts of all
transaction inputs should pass verification", and stayed up; the honest spend
of the same box was then accepted, and both nodes mined it. Last, node 1 was
sent the leaf-count spend of a third box: no answer, the process gone, and the
last line of its log `memory allocation of 8589934592 bytes failed`, at the
12 GB cap each node ran under. Node 2 went on.

The devnet's four contract scripts then ran on three fresh chains with the new
library and the compiler at `c3df89a`: 81, 34, 27 and 76 checks, every one as
expected, as with the old library (`docs/contracts-devnet-run.md` section 18)
`[E]`.

**What it does not settle.**

- A crafted proof still costs the work its bytes ask for. That is bounded by
  its size, but not every byte costs the same: a multiplicity vector written
  with a width of one or two bytes builds a table of 256 or 65536 entries even
  when it carries no counts `[S]`. Not measured. The node's bound on a
  transaction's size and the charge of row 67 are what limit it.
- The verifier no longer loops on a Merkle leaf count, but it does not hold the
  count to the codeword's length either. Whether another count could make a
  path verify for another column was not studied `[A]`.
- Panics are still how the library refuses: `verify` catches them. One raised
  in a worker thread is carried to the caller and caught, as rayon documents;
  that was not checked here `[A]`. A panic during
  a panic, or a stack overflow, would still end the process. None was found,
  and they were not searched for exhaustively.
- The fork's commits are not signed, which the backend's `CONTRIBUTING.md` asks
  for; this environment cannot sign. `cargo deny`, `cargo sort` and `typos`,
  which its pre-push hook runs, were not run: none is installed here, and the
  fork changes no dependency.

The scripts that made the crafted proofs stay out of this tree: the libraries
of the first chain and of `55bf115` still end on them.
