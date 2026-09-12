# DIVERGENCE.md

Every deviation of Modulus from mainline Ergo, one line per deviation, newest
phase last. This file is append-only in spirit: entries are never silently
edited, only superseded by a later entry that references the earlier one.

Evidence labels used throughout the Modulus docs:

- `[E]` confirmed by execution in this environment (command and output recorded)
- `[S]` verified by direct reading of source in the pinned upstream commits
- `[A]` argued or inferred, not yet executed or read out of source

Fork base: `ergoplatform/ergo` master @ `5528ef569a41ebccbc8658212e6ee3c97d990b96`
(tag `v6.0.5`). Script engine source of record: `ScorexFoundation/sigmastate-interpreter`
@ `ab0b15ceb9d34f2ccd6e68e3e2a8aa27cd16a042` (tag `v6.0.6`), consumed by the node
as the binary artifact `org.scorexfoundation:sigma-state_2.12:6.0.6`.

| # | Phase | Area | Divergence | Consensus-affecting | Evidence |
|---|-------|------|------------|---------------------|----------|
| 1 | 0 | build | Repository forked privately as `Modulus-zkFOL/modulus-node`; `upstream-master` branch is a pristine mirror of the fork base, all Modulus work lands on `main`. | no | [E] |
| 2 | 2 | new code | Adds `org.ergoplatform.modulus`: `PredicateVerifier` (the zkFOL seam), `PredicateCommitment` (32 bytes), `PredicateProposition` (box script slot codec), `TestVectorPredicateVerifier` (stub). Purely additive, nothing existing calls it yet. | no | [E] |
| 3 | 2 | box format | Modulus boxes put a 36 byte predicate proposition in the script slot: `0x08` ErgoTree header (size bit set), VLQ(34), marker `0xBC`, version `0x01`, 32 byte commitment. **Not a serialization change**: stock Ergo parses it as `UnparsedErgoTree`, preserves the bytes verbatim, and the box id is unchanged. | yes, new spend rule | [E] |
| 4 | 2 | reserved byte | `0xBC` is reserved as the Modulus proposition marker. It is an opcode with no serializer in sigma 6.0.6, chosen as the midpoint of the largest contiguous undefined-opcode run (184 to 192). Modulus must never register a serializer for it. | yes | [E] |
| 5 | 2 | reserved var | Context extension variable `0x00` is reserved for Modulus public inputs, as `ByteArrayConstant`. Ids 126 (pay-to-script-hash) and 127 (storage rent) were already taken upstream. | yes | [S] |
| 6 | 2 | input format | Modulus spends carry raw zkFOL proof bytes in `Input.spendingProof.proof`, no envelope, ceiling 65535 bytes. **Not a serialization change**: the field is already an opaque length-prefixed byte string. | yes, new spend rule | [E] |

## Phase 0 notes

No source changes were made in Phase 0. The table entry above records only the
repository topology, so that a later reader can reproduce the exact diff against
mainline with `git diff upstream-master..main`.

## Phase 1 notes

No source changes were made in Phase 1 either. `docs/ergo-surgery-map.md` is the
deliverable and `docs/probes/` holds the four programs behind its executed claims.

Two findings from the map are recorded here in advance, because they are deviations
Modulus will be *forced* to make and the reasoning should not be rediscovered later.
Neither is applied yet.

- **Pending, consensus-affecting.** Ergo's soft-fork handler turns an unparsable box
  proposition into `TrueSigmaProp`, i.e. anyone-can-spend, whenever the validation
  rule that rejected it has been disabled by vote
  (`Interpreter.propositionFromErgoTree`). If Modulus stores predicate commitments in
  the script slot, that path must be closed or the commitment must move. See surgery
  map section 2.4.
- **Pending, consensus-affecting.** Storage rent is implemented inside
  `ErgoInterpreter.verify`, not beside it. Any replacement of that method must carry
  `checkExpiredBox` and its empty-proof discriminator across deliberately, or storage
  rent disappears silently. See surgery map section 5.1.


## Phase 2 notes

**No serialization format was changed.** Rows 3 and 6 describe how Modulus uses
byte ranges that Ergo already treats as opaque, verified by round-tripping through
sigma's own serializers rather than by reading the spec. Nothing was deleted, no
dependency was added, and no consensus parameter was touched.

Rows 4 and 5 reserve identifiers rather than change behaviour. They are recorded
because a future change that allocates `0xBC` as an opcode, or context extension
variable 0 for another purpose, would silently break every Modulus box.

The pending entries recorded under Phase 1 are both still pending. The soft-fork
trap in particular now applies to real code: Modulus propositions are
`UnparsedErgoTree`, which is exactly the shape that becomes anyone-can-spend if the
rejecting validation rule is ever disabled by vote. Closing that is Phase 3 work
and is the first item in `docs/verifier-boundary.md` section 6.
