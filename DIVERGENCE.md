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
