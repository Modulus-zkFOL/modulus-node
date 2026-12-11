# Probes behind docs/contracts-design.md

Run from a zkFOL checkout at `1f710154` (the testnet line), after `mix deps.get`
and `MIX_ENV=test mix compile`. `OUT` is any empty directory; the scripts write
statements, proofs and context vectors there.

```sh
export OUT=/some/empty/dir
LIB=native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so

MIX_ENV=test mix run e1.exs        # an unread public column, and a read one
python3 verify.py $LIB $OUT        # every cell of both is bound by the verifier

MIX_ENV=test mix run vest.exs      # narrow vesting rule, 32-bit guards, sizes
MIX_ENV=test mix run vest2.exs     # one-branch rule, 30 facts; rule bytes across spends
python3 node_sim.py $LIB $OUT      # the node's part: assemble the statement, verify, replay
MIX_ENV=test mix run forge.exs     # a prover that changes one context column (needs vest_rule.exs in $OUT)
MIX_ENV=test mix run forge2.exs    # presence set to 0 makes the rule vacuous
MIX_ENV=test mix run hop.exs       # the testnet hop statement, columns zeroed one at a time
MIX_ENV=test mix run vest3.exs     # the rule of section 8: both branches, sizes, forgery sweep
```

`forge.exs` and `forge2.exs` load `vest_rule.exs` from `$OUT`; copy it there first.
`verify.py` and `node_sim.py` call `zkfol_verify` through the C ABI with ctypes
and need nothing from the BEAM.

## Phase 2: do the tests have teeth

`mutants.py` puts one fault at a time into `ContextFacts.scala` and
`ContextDescriptor.scala` (a byte order, a bound, a type check, a refusal),
runs the two contract specs against each, and reports which properties
noticed. It needs only the node tree, sbt and a JDK:

```sh
. ./env8.sh
python3 docs/probes/contracts/mutants.py          # all 36, about a minute each
python3 docs/probes/contracts/mutants.py F19      # the script-spelling fault alone
```

A line reading `SURVIVED` is a fault no property caught. When the code it
edits changes, a line reading `SKIPPED` means the fault no longer applies as
written and wants rewriting, not deleting.
