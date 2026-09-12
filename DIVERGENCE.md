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
