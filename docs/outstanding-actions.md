# Outstanding actions

Work that is known, understood, and not finished. Each entry says what is done,
what is left, and what a person picking it up needs to decide.

Suggested owner for the proof carrying work below: **Jeremy or Jamie**, whoever
has more context on Ergo's P2P layer, since the remaining half is block section
delivery rather than validation.

---

## 1. Finish moving proofs out of transactions

**Status: half built. The format and the validation path are done and tested. The
delivery path is not.**

### Why this exists

zkFOL proofs are too big to sit inside a transaction. Measured through the real
Zinc+ prover `[E]`:

| trace rows | proof bytes |
|---|---|
| 64 | 40,680 |
| 256 | 56,624 |
| 1024 | 100,216 |
| 4096 | 260,944 |

Two things break. The input's spending proof field is length prefixed with
`putUShort`, so it caps at 65,535 bytes and is exceeded somewhere between 256 and
1024 trace rows. And a 512 KiB block would hold only a handful of spends, because
a proof inside a transaction competes with transactions for that budget.

The fix is to carry proofs beside the transactions rather than inside them. This
works because Ergo sizes a block by its transactions section alone `[S]`:

```scala
// ErgoStateContext.appendFullBlock
.validate(bsBlockTransactionsSize,
  fb.blockTransactions.size <= currentParameters.maxBlockSize, ...)
```

`ADProofs` and `Extension` are separate sections with their own bounds. A proofs
section is therefore outside the transaction budget entirely.

### What is built

- **`BlockProofs`**, a new `NonHeaderBlockSection` carrying the block's proofs,
  content addressed by `Blake2b256` digest so a spend names the proof it needs
  without depending on ordering. Section type id 110, free in Ergo's range
  (101 header, 102 transactions, 104 AD proofs, 108 extension). Prunable, like
  `ADProofs`: a node that has validated a block need not keep the proofs.
- **`BlockProofsSerializer`**, with parse-time bounds on proof count and proof
  size so a hostile length prefix cannot drive an allocation.
- **Proposition version 2.** A Modulus proposition is still 36 bytes; the version
  byte now says where the proof lives. Version 1 keeps the proof in the input,
  version 2 puts a 32 byte digest there and the proof in the section. Both are
  accepted.
- **`ProofResolver`**, the lookup from digest to bytes, with implementations over
  a block's section and over loose proofs for the mempool.
- **`ModulusInterpreter`** resolves a version 2 reference and rechecks that the
  resolved bytes hash to the digest that named them, so a resolver cannot
  substitute a different proof. Unresolvable means refused.
- 13 properties in `BlockProofsSpec`, driving the real
  `ErgoTransaction.statefulValidity` rather than the interpreter directly.

Note what did **not** change: no Ergo serialization format was modified. The
input field still holds opaque bytes, now a digest rather than a proof.

### What is left, and it is the larger half

1. **Commit the section to the block, and it has to be a header field.**

   This was an open question. It is now answered, and the answer is the more
   expensive of the two routes.

   The Extension route is built and tested (`ModulusExtension`, reserved key
   space `0x03`) and it is sufficient for *validation*: given a block, a node can
   check that the proofs section matches what the Extension commits to. It is
   **not** sufficient for *delivery*, and that is fatal to it on its own.

   Ergo's download scheduler derives every section id from the header alone
   `[S]`:

   ```scala
   /** @return block sections needed to be downloaded after header `h`,
     *         and defined by the header */
   def requiredModifiersForHeader(h: Header): Seq[(NetworkObjectTypeId.Value, ModifierId)] =
     ... h.sectionIds ...
   ```

   A `BlockProofs` id is `computeId(typeId, headerId, sectionDigest)`. With the
   digest in the Extension, that id is unknown until the Extension has been
   downloaded, so the proofs section cannot be requested alongside the other
   sections. Making it work would mean a second download pass triggered when an
   Extension lands, which is a deeper change to sync than adding a header field.

   So: add **`Header.proofsRoot`** beside `ADProofsRoot` and `transactionsRoot`,
   and give `Header.sectionIds` a `proofsId`. This changes header serialization
   and therefore the Autolykos preimage, which is a real consensus change and
   needs sign-off, but on a fresh-genesis chain it costs only a devnet restart.

   `ModulusExtension` should then be deleted rather than kept as an alternative.
   Everything else built here is independent of where the digest lives: the
   section, the resolver, the versioned proposition and the validation path are
   unchanged by this decision.
2. **Deliver the section over P2P.** Register type 110 so the section is
   requested, relayed, and stored like `ADProofs`, and decide whether it is
   mandatory or optional in `ErgoFullBlock`.
3. **Mempool proof carriage.** A transaction reaches the mempool before any block
   exists, so its proof must travel with it. `ProofResolver.fromProofs` is the
   hook; what is missing is how a submitter supplies the proof and how it is
   relayed. Bitcoin's segwit solves the same problem and is worth reading first.
4. **Block assembly.** `CandidateGenerator` must gather the proofs of the
   transactions it selects into a `BlockProofs` section and commit it.
5. **Pruning and storage**, following what `ADProofs` already does.

### Decisions needed from a person

- Sign-off on changing the header, per point 1. The alternative has been tried
  and does not reach.
- Whether the section is mandatory or optional in a full block.
- Whether version 1, the inline format, should survive at all, or whether a chain
  that has proofs this large should simply refuse it.

---

## 2. Close the soft-fork anyone-can-spend path

Narrowed in Phase 3, not closed. A Modulus proposition is an `UnparsedErgoTree`,
which `Interpreter.propositionFromErgoTree` turns into `TrueSigmaProp`, spendable
by anyone, when the validation rule that rejected it has been disabled by vote
`[S]`. A spend with a non-empty proof never reaches that path. An empty-proof
spend is still delegated to `ErgoInterpreter` so storage rent survives, and
upstream's recovery from a throwing storage rent check can reach it.

Unreachable on a chain that never disables a validation rule. The durable fix is
to refuse rule-disabling votes outright, which is a consensus behaviour change.

## 3. Give Modulus its own address prefix

Modulus reuses Ergo's testnet prefix 16, so addresses are textually
indistinguishable from Ergo testnet addresses. Not a config change:
`ErgoAddressEncoder.fromBytes` matches the network prefix against exactly
`MainnetNetworkPrefix` and `TestnetNetworkPrefix` and has no other case, so a
third prefix makes every decode throw a `MatchError` swallowed by a `Try` `[S]`.
Already true of upstream `NetworkType.DevNet`, which declares prefix 32 while
`devnet.conf` overrides it back to 16. Fixing it means touching the encoder.

## 4. Replace the process-global verifier holder

`ModulusVerifier` is installed once at startup from
`<dataDir>/modulus-test-vectors.txt` and defaults to rejecting everything. Honest
for a devnet with one stub verifier; it should become ordinary settings plumbing
when the real Rust verifier lands.

## 5. Calibrate the predicate verification cost

Currently a flat 10,000, chosen as `ErgoInterpreter.interpreterInitCost`, capping
a block at 100 predicate spends against the default `maxBlockCost`. Measured
verification is 2.6 to 6.0 ms up to 1024 trace rows, inside the single digit
millisecond budget, so the shape is right and only the magnitude needs revisiting
against real predicates.

## 6. Run the Docker integration suites

Ergo's `it:test` and `it2:test` have never run, at baseline or since, because the
Docker daemon is unreachable in the build container `[E]`. They cover fork
resolution, deep rollback and long chain sync, which is where a validation change
is most likely to bite. The three node devnet in `docs/devnet-run.md` is a
substitute, not a replacement.

## 7. Drive a real predicate end to end

Proof sizes above were measured at the Rust layer, because the Elixir frontend
could not run: `repo.hex.pm` and `builds.hex.pm` both answer 403 to CONNECT under
the egress policy, so `mix deps.get` cannot fetch `rustler` and the rest `[E]`.
Proof size is governed by trace shape rather than constraint complexity, so the
figures are representative for size, but no real zkFOL predicate has been proved
and verified inside a Modulus node. Unblocking `repo.hex.pm` is the one change
that would allow it.
