# Box contracts on Modulus: design

Status: approved on 2026-12-11 with the choices recorded in section 15. Phases 2
to 7 of section 14 are built. Phase 2 is the descriptor codec and fact
evaluation of section 3.4 in the node. Phase 3 is the compiler's half:
`Zkfol.Context` and `Zkfol.Contract` on the testnet line, branch
`claude/contract-spend` (now at `2b77026`), with the vesting rule of section 8
as its example and vectors this tree checks. Phase 4 is the consensus change: a
node built from this tree accepts proposition versions 4 and 5 and assembles
their statements as section 4.3 says (`DIVERGENCE.md` rows 64 to 67), from the
height a chain names in `contractsFromHeight` and not before (row 69, decision
10). Phase 5 is the vesting rule end to end on a devnet, with its refusals
(`docs/contracts-devnet-run.md`, section 9.6). It also found that a block which
carries a proofs section stops the chain, which is not in the contract code and
is decision 12, and its fix (row 71) is under this branch. Phase 6 (a) is
ownership: where rule 312 is on, an input under a bare public key is admitted
from the same height (row 72, section 9.7, decision 13). Phase 6 (b) is the
`SIGNED` fact: a contract can ask whether a key signed the transaction (row 73,
sections 3.4, 4.2, 6.4 and 9.8, decision 14). Phase 7 is the escrow of section
16: a rule, its tests and a devnet run, with nothing changed that a node
accepts (section 9.9, decision 15). Phase P is the port to the public compiler
line: zkFOL `claude/public-line` is 0.7.0 with the node-facing verifier and the
contract work on it, and on branch `claude/contracts-public-line` the node
reads the statement version that line writes beside the one it read before
(row 74, sections 3.2, 9.10 and 11.1, decision 16). The tests and vectors of
this tree are that line's from phase P on. Phase P moved no chain. The branch
after it, `claude/testnet-public-line`, is the testnet's restart as the owner
chose it (decision 16): `testnet.conf` names the version 2 verifier and other
magic bytes (rows 75 and 76), and reads contracts from the chain's first block
(row 77), and `docs/testnet-run.md` section 9 has what an operator does and what
was rehearsed. The library it names is built on a Modulus fork of the backend
since row 79, where a crafted proof is refused instead of ending the node
(decision 16 (vii)). Restarting a network is its operators'
to do and was not done here. Sections 9.1 to 9.10 are measured on the code as
built, the rest of section 9 on prototypes that ran outside both trees. The
scripts behind both are in `docs/probes/contracts/`.

Evidence labels, as everywhere in this repository: `[E]` executed in this
session, `[S]` read from source at the pinned commits, `[A]` argued or inferred.

Pinned commits this was written against:

- node: `Modulus-zkFOL/modulus-node` `269376e`
- compiler, testnet line: `Modulus-zkFOL/zkFOL` `1f710154` (0.5.0 plus the
  node-facing verifier, Zinc+ `66776a3`)
- compiler, public line: `zkFOL/zkfol` tag `v0.7.0` `b7800687` (Zinc+ `55bf115`)
- backend: `mariari/zinc-plus`, both pins above
- from phase P, the compiler the vectors here come from: `Modulus-zkFOL/zkFOL`
  `claude/public-line` at `38cca7b`, which is that tag merged into the testnet
  line, and the library it builds, `zkfol-statement-v2/zinc-plus-55bf115`
- from row 79, the library the testnet names: the same line at `c3df89a`, with
  the backend pinned to `Modulus-zkFOL/zinc-plus` `ad21f9e` (`55bf115` and
  three fixes), `zkfol-statement-v2/zinc-plus-ad21f9e`

Machine for every measured figure: Intel Xeon @ 2.30GHz, 4 cores, 15 GiB, Linux
6.18.44, rustc 1.91.0 (cargo release), Elixir 1.18.4 on OTP 25, OpenJDK 21 for
the prototypes and OpenJDK 1.8.0 for every node test from phase 2 on, backend
`zinc-plus-66776a3` up to phase 7 and `zinc-plus-55bf115` in phase P. Timings
are single runs on a shared container and are order of magnitude only.

## 1. What a contract is, in one page

Today a Modulus box is locked by `SHA-256(statement)`, and the statement is the
spec plus the public columns. Everything the proof says is fixed when the box is
created, the verifier is told nothing about the spending transaction, and so a
box is a puzzle that anyone who can prove the statement may spend in any
transaction `[S]` (`ModulusInterpreter.verifyPredicate` never reads `message`).

This design changes one thing and derives the rest from it:

> The box commits to the **rule** (the spec, without the public columns) and to
> a **context descriptor** (a list saying which fact about the spending
> transaction fills each public column). At spend time the **node** computes
> those facts from the transaction, writes the public columns itself, and asks
> the unchanged verifier whether the proof establishes the resulting statement.

The spender never supplies a public column. The node does not compare what the
proof says about the transaction with the transaction: it builds the statement
from the transaction, so there is nothing to compare and nothing to forget to
compare.

Three consequences, each measured on a prototype in section 9:

1. A proof made for one transaction is refused in any other, because the other
   transaction produces different public columns `[E]`.
2. A rule that constrains a fact (for example "output 0 carries this same
   script") cannot be proved by a transaction that violates it `[E]`.
3. `zkfol_verify(statement, proof)` does not change. The node hands it a
   statement it assembled instead of one the spender carried `[E]`.

State is carried in registers of the box, read as context facts on both the box
being spent and the box that replaces it. Ownership is a signature the node
checks natively (section 6).

## 2. Hypotheses from the brief, checked

| Hypothesis | Verdict | Evidence |
|---|---|---|
| The circuit sees only integers; the tie to the transaction must be made by the node at the call site | Holds. Cells are non-negative integers below 2^63 on the wire (`wire.ex`, `ZincPlus.fits/1`). The tie can be made inside `ModulusInterpreter.verifyPredicate`, which already holds the full `ErgoLikeContext` (self box, spending transaction, data boxes, pre-header), so `ErgoTransaction.verifyInput` need not change | `[S]` |
| The digest covers the public columns, so a transaction id in the statement is circular | Holds. `Wire.encode/1` appends every public cell and `ModulusStatement.pins` hashes all of it; the statement rides in context extension variable 0, which `bytesToSign` retains | `[S]` |
| A public column binds nothing unless the predicate constrains it; the compiler can emit one the program never reads | Half right, and the difference matters. The compiler does emit an unread public column: `Uair.emit` on `C@1 = 2` with a claim on row 2 gives a program that reads only column 1. But the verifier still **binds** every cell of that column: flipping any of its 8 cells makes the same proof fail. What an unread column does not do is **restrict** which values can be proved, since the prover can prove afresh for any value | `[E]` `e1.exs`, `verify.py` |
| `zkfol_verify(statement, proof)` need not change | Holds for this design: the prototype in section 9 drives the unmodified release library | `[E]` |
| Rule 312 checks inputs, not outputs; wallet addresses are unspendable under it | Holds. `verifyInput` carries `txNonPredicateProposition`; `verifyOutput` has no language check | `[S]` |
| Tokens and registers are inherited and usable for state | Holds. Storage rent also preserves them: `checkExpiredBox` requires every register except value and creation reference to be unchanged in the recreated box, which covers script, tokens and R4 to R9 | `[S]` |
| The testnet line is honest-prover-only; the newer backend draws the prime from the transcript | Holds. At `66776a3` `fixed_prime.rs` replaces the transcript draw outright. At `55bf115` the draw is the default (`FIXED_PROJECTING_PRIME = None`) and public zkFOL 0.7.0 does not override it. A stale comment in its `config.rs` still says the prime is fixed | `[S]` |

Three things the brief did not say, found while checking:

- **A zero presence column makes a rule vacuous.** The compiler gates a
  relation's constraints on a presence column (named `in`). If the prover sets
  it to 0, any values prove: on the vesting rule, a trace with the remainder
  short by 1 ERG is rejected with presence 1 and **proved** with presence 0,
  both when the columns are public and when nothing is public `[E]`
  (`forge2.exs`). In this design the node writes that column as the constant 1,
  which closes it. For boxes on today's versions 1 to 3 it means a statement
  that does not publish its presence proves nothing about the relation. I did
  not find a working forgery against the testnet `hop` statement: zeroing its
  presence column alone is rejected, and I did not attempt a coordinated one
  `[E]` (`hop.exs`). The first draft said this belonged in front of the
  auditors; decision 7 in section 15 has why that was too strong.
- **Guards are 32-bit.** `a > b` lowers to a slack with a 32-bit range lookup.
  A guard on ERG amounts derives and then fails in the prover with
  `Lookup(FinalEvaluationMismatch)` once the difference passes 2^32 nanoERG,
  about 4.29 ERG `[E]`. Amount comparisons must be written with explicit
  32-bit limbs (section 7).
- **The current height cannot be a context fact.** A proof is fixed bytes. If
  the exact inclusion height were a public input, a transaction would be valid
  in one block only. Section 3.3 gives the way round it, which needs no new
  consensus rule `[A]`.

## 3. The transaction context

### 3.1 Principle

A context fact is a function of the spending transaction and of the boxes it
spends or reads. Nothing that depends on which block the transaction lands in
is a fact. This keeps a transaction's validity stable while it waits in the
mempool, and it keeps the verifier contract's "pure, so verdicts may be cached"
clause true.

### 3.2 Encoding

Each fact is one integer in `[0, 2^63)` and fills one public column of the
statement: every one of the column's `2^num_vars` cells holds the fact. That is
what the compiler already produces for a parameter of a non-recursive relation
(trace length 1, constant columns) `[E]`, so the node can write the column
without knowing anything else about the trace.

- A 64-bit quantity (value, token amount, height, register element) is one fact.
- A 32-byte quantity (box id, token id, script hash) is eight facts, big-endian
  32-bit words. Cells are non-negative, so four 64-bit limbs are not available,
  and 32-bit words match the width of the compiler's range lookup.
- A box's script is represented by `Blake2b256` of its proposition as the node
  writes it into the box. For a Modulus box the proposition is 36 bytes holding
  the version and the commitment, so equal script hash means same rule, same
  parameters, same proof carriage.

The last point was first drafted as `Blake2b256(propositionBytes)` and that
would have been a consensus fault, found while building phase 2 `[E]`. sigma
keeps the bytes a proposition was read from and `propositionBytes` returns
them, and sigma reads more than one spelling of a proposition it can parse: a
length written in two bytes where one will do is accepted, for the script, the
value, the height and a register alike. A node writes a transaction into a
block in its own spelling. So a miner that received a transaction holds one
spelling of an output's script while every node reading its block holds
another, and a fact over the bytes as held would have the miner accept a proof
that nobody else can, and mine a block that nobody else takes. Every fact is
therefore read from what a node writes, which is also what box and transaction
ids are hashes of, and never from what it was sent. A predicate proposition is
not affected either way: sigma does not parse it and writes back the bytes it
read.

Public columns are cheap. They are not committed, so publishing a column makes
the proof smaller, and the 49 extra facts between the narrow and the full
vesting prototype cost about 3.5 KB of deflated proof in total `[E]`.

**What the compiler proves is narrower than what the node writes.** Found in
phase P. The node writes any fact in `[0, 2^63)`, and a register that holds a
negative number reads as 0 `[S]` (`ContextFacts.unsigned`). zkFOL's prover takes
a trace at i64 cells only while every cell of it is under `2^62`, the facts and
whatever the rule works out from them, and takes the whole trace at 768-bit
cells otherwise `[S]` (`Zkfol.ZincPlus`, whose comment calls the bound one
addition of headroom). A statement on the wire says i64, and the entry point a
node calls verifies at the width the statement says. Until phase P the compiler
built such a spend all the same, a proof made at the wide cells beside a
statement that says i64, and the node's verifier answers no to it: the boundary
is exact, a fact of `2^62 - 1` verifies and `2^62` does not `[E]`. The compiler
now refuses to write the statement and names the value (zkFOL
`claude/fix-statement-width`, based on the commit that introduced the statement
format, and merged into both lines).

The bound is the released compiler's, and it is lower than what the backend
takes. With the bound raised to `2^63` in a scratch copy of the compiler, the
escrow of section 16 was proved at i64 with its timeout register at `2^62` and
at `2^63 - 1`, released and taken back, and the unmodified verifier library
accepted every proof, on each compiler line with its own library `[E]`
(section 9.10). So a box that hands its rule a number from `2^62` up can be
spent by a prover built for it, and by nobody who has only the compiler as it
is. Whether the bound can be raised for everyone is the compiler authors' to
say: a rule that adds two such cells would overflow where the escrow does not
`[A]`. Until they do, an author keeps every number a box can hand its rule
under `2^62`. Section 16.4 says what that means for an escrow's timeout.

### 3.3 Height

Ergo already requires `output.creationHeight <= currentHeight` (`txFuture`) and
`>= ` the largest creation height among inputs (`txMonotonicHeight`) `[S]`. So
an output's creation height is a transaction-determined **lower bound** on the
inclusion height that consensus already enforces. A rule that needs "not before
height T" reads `CREATION(OUT 0)` and requires it to be at least T. The spender
sets it to the height they are building at, and the transaction stays valid in
every later block.

An **upper bound** ("only before T") has no such free carrier. It needs a
declared expiry the node checks and the mempool evicts on. Vesting does not
need one. Escrow can be written without one (refund after T, release any time
with signatures). It is deferred, and listed as a possible later row in
section 10.

### 3.4 The descriptor

The descriptor is a canonical byte string, committed to by the box and carried
by the spend. Entry `j` says what fills public column `j`. As built in
`ContextDescriptor.scala`, with integers big-endian as in the statement:

```
magic     4   "ZKFC"
version   1   0x01
count     1   k, 1 to 255, must equal num_public in the rule header
entries   k x entry

entry     kind u8, then the fields that kind takes
box       ref u8 (0 self, 1 input, 2 output, 3 data input), index u16
          index is 0 for self
```

| Code | Kind | Fields after the kind byte | Bytes | Value |
|---|---|---|---|---|
| `0x00` | `ONE` | none | 1 | 1. The compiler's presence column |
| `0x01` | `CONST` | i64, not negative | 9 | the constant. A public parameter of the rule |
| `0x02` | `COUNT` | u8: 0 inputs, 1 outputs, 2 data inputs | 2 | how many |
| `0x03` | `SELFINDEX` | none | 1 | index of the spent box among the inputs |
| `0x10` | `VALUE` | box | 4 | nanoERG in the box |
| `0x11` | `CREATION` | box | 4 | the box's creation height |
| `0x12` | `SCRIPT` | box, word u8 (0 to 7) | 5 | one word of `Blake2b256` of the proposition as the node writes it (section 3.2) |
| `0x13` | `BOXID` | box (not an output), word u8 | 5 | one word of the box id |
| `0x14` | `REGLEN` | box, register u8 (4 to 9) | 5 | element count, if the register is a constant `Coll[Long]` |
| `0x15` | `REGLONG` | box, register u8, index u16 | 7 | that element, if the register is a constant `Coll[Long]` and the element exists and is not negative |
| `0x16` | `REGWORD` | box, register u8, word u8 | 6 | one word, if the register is a constant `Coll[Byte]` of exactly 32 bytes |
| `0x17` | `TOKENS` | box | 4 | number of token entries |
| `0x18` | `TOKENID` | box, slot u8, word u8 | 6 | one word of the token id in that slot |
| `0x19` | `TOKENAMT` | box, slot u8 | 5 | amount in that slot |
| `0x20` | `SIGNED` | key id, 32 bytes | 33 | 1 if that key signed the spending transaction, else 0 (section 6.4) |
| `0x21` | `SIGNEDBY` | box, register u8 | 5 | the same, for the key id the register holds as a constant `Coll[Byte]` of exactly 32 bytes; 0 if it holds none |

One entry of every kind, as a format vector the node's tests pin and the
compiler's will have to reproduce: the facts `ONE`, `CONST(10^12)`,
`COUNT(outputs)`, `SELFINDEX`, `VALUE(SELF)`, `CREATION(OUT 0)`,
`SCRIPT(OUT 1, 7)`, `BOXID(SELF, 0)`, `REGLEN(IN 2, R4)`, `REGLONG(SELF, R4, 0)`,
`REGWORD(OUT 1, R5, 3)`, `TOKENS(DATA 0)`, `TOKENID(SELF, 0, 0)`,
`TOKENAMT(OUT 300, 254)`, `SIGNED` of the key id `00 01 .. 1f` and
`SIGNEDBY(SELF, R5)` are

```
5a4b4643 01 10
00
01 000000e8d4a51000
02 01
03
10 00 0000
11 02 0000
12 02 0001 07
13 00 0000 00
14 01 0002 04
15 00 0000 04 0000
16 02 0001 05 03
17 03 0000
18 00 0000 00 00
19 02 012c fe
20 000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f
21 00 0000 05
```

Rules that make this safe to put on a consensus path. The first four are tested
in `ContextDescriptorSpec` and `ContextFactsSpec` `[E]`; the last is a property
of the vocabulary:

- **Total.** Every entry yields a value for every transaction. A box that does
  not exist, a register that is absent or of another type, an element or a
  token slot out of range: all yield 0. So does a quantity the JVM holds as
  negative, since sigma reads a box's value and token amounts as unsigned and a
  cell has no negative. There is no "undefined" and no partial read. A rule
  that must tell 0 from absent reads `COUNT`, `TOKENS` or `REGLEN` too.
- **Canonical.** An unknown kind, a field out of range, a count that disagrees,
  or a trailing byte is not a descriptor: the parser answers nothing, and phase
  4 will refuse the spend that carried it. Self has one spelling: any index but
  0 beside it is refused. The parser accepts exactly the byte strings the
  writer produces.
- **Strict about types.** A register is read only as a constant of the one type
  the fact names. A bare `Long` is not read as a collection of one, and longs
  written as a collection node in place of a constant are not read at all,
  because each such courtesy is a second box that yields the same facts.
- **Blind to spelling.** Two encodings of one box yield the same facts, because
  every fact is read from what the node writes and none from what it was sent
  (section 3.2). Tested on a box with every length and number sigma lets be
  written the long way written so. It leans on what box and transaction ids
  already lean on, that a node writes back what it read from its own writing,
  and is not proved for every spelling sigma accepts.
- **No interpretation.** The descriptor is a list of lookups. It has no
  arithmetic, no branching and no reference from one entry to another. All
  logic lives in the relation.

The two signature kinds are the one place a fact is not read from a box. A
signature is not in the transaction it signs, so their answer comes from what
the spend carries beside its proof (section 4.2), checked by the node before
any fact is evaluated. They are still total: 0 where nothing is signed, and
where a register names no key.

Two limits are part of version 1 and would need a version 2 to move: at most
255 facts, because the count is one byte, and a 32-byte quantity costs eight of
them. The vesting rule uses 55.

Vesting uses seven kinds. Tokens and data inputs are built now so the format
does not need a second version for the escrow.

## 4. What the box commits to, and what the node does

### 4.1 Commitment

```
rule        = the ZKFS statement bytes up to, and not including, the public cells
commitment  = SHA-256( "ZKFC" || 0x01 || u32be(len(rule)) || rule || descriptor )
```

The rule is exactly what `Zkfol.Uair.Wire` writes today with the trailing cells
cut off: header, shifts, program, lookups, selections, ties, reads. The public
cells are last in that format and uncounted `[S]`, so the full statement is the
plain concatenation `rule || cells` and no field has to be rewritten.

The rule bytes do not depend on the spend. Two spends of the vesting rule with
different heights and amounts, and a third taking the rule's other branch,
produce byte-identical rule bytes while their full statements differ `[E]`
(6021 bytes in the prototype, 5589 for the rule as built). The commitment
depends on that property, so the compiler now checks it as an example
(`Examples.EContract.one_commitment_opens_every_spend`), and this tree checks
it again on the vectors (`ContractVectorsSpec`).

Parameters of a contract (a cap, a period, a beneficiary) are constants of the
relation and so live in the rule bytes. Changing a parameter changes the
commitment. Parameters that should be shared across many boxes of one rule go
in registers instead and are read as facts.

### 4.2 Box and spend formats

Two new proposition versions, same 36 bytes, same marker:

| Version | Commitment covers | Proof travels |
|---|---|---|
| `0x04` | rule and descriptor | in the input, raw DEFLATE (as version 3) |
| `0x05` | rule and descriptor | in the block proofs section, named by digest (as version 2) |

Versions 1 to 3 are unchanged and stay accepted.

A spend of a version 4 or 5 box carries:

- context extension variable 0: the rule bytes
- context extension variable 1: the descriptor (new reservation)
- the proof field: as version 3 or 2 respectively
- where the descriptor has `SIGNED` or `SIGNEDBY` entries, one slot for each in
  front of the proof, in the bytes that field deflates or names by digest:
  `0x00`, or `0x01` then a 33 byte key and a 56 byte signature (phase 6 (b),
  `ContractSignatures`)

Both variables are inside `bytesToSign`, so they are covered by the transaction
id. Neither depends on the transaction, so nothing is circular.

Built in phase 4 as `PredicateProposition.VersionContract` (4) and
`VersionContractReferenced` (5), and `ModulusInterpreter.ContextDescriptorVarId`
(1). Everything written for version 2's way of carrying a proof applies to
version 5 by the one test `PredicateProposition.isReferenced`: the resolver, the
mempool's question about proofs it does not hold yet, mining, and the bounds on
a block's proofs section `[E]`.

### 4.3 The node's procedure

Built in phase 4 as `ModulusInterpreter.verifyContract` over
`ContractStatement`, for versions 4 and 5 `[E]`:

1. Read variables 0 and 1. Check the commitment over them. Refuse on mismatch.
2. Parse the descriptor (section 3.4). Refuse if malformed.
3. Read the fixed-offset rule header: magic `ZKFS`, version 1, `num_vars`,
   `num_public`, width. Refuse unless the width is i64, `num_vars` is 1 to 32
   (the verifier's own bound `[S]`), and `num_public` equals the entry count,
   which makes it 1 to 255. These are four reads at fixed offsets, not a parse
   of the statement.
4. Price the assembled statement before allocating it:
   `k * 2^num_vars * 8` cell bytes plus the rule bytes, at the existing rate of
   one cost unit per 4 bytes. Refuse if it cannot fit under `maxBlockCost`:
   past `(maxBlockCost - PredicateBaseCost) * 4` bytes, 3960000 at the stock
   parameter, which is the bound an inflated proof already has.
5. Take the signature slots off the front of what the spend carried, one for
   each entry that asks who signed. Every slot that says signed must hold the
   key its entry names and a signature of the transaction by it (section 6.4).
   Added in phase 6 (b); for a descriptor with no such entry this step does
   nothing.
6. Evaluate each entry against the context: one integer per entry.
7. Assemble `rule || cells`, column major, each fact repeated `2^num_vars`
   times as a big-endian i64.
8. Call the verifier with the assembled statement and the proof. Charge
   `PredicateBaseCost`, the proof bytes, the statement bytes and what each
   signature cost to check.

Steps 1 to 5 each refuse at `PredicateBaseCost` and before the verifier is
consulted. Step 8 charges in full whichever way the verifier answers.

Storage rent keeps precedence exactly as today; nothing above runs for an
empty-proof rent spend.

The `PredicateVerifier` trait keeps its signature. Its native implementation
re-checks `SHA-256(statement)` against the commitment it is handed `[S]`, which
for a contract box is no longer the box's 32 bytes. So for versions 4 and 5 the
node passes the digest of the statement it assembled, the box's own commitment
having been checked in step 1. That is a change inside `ModulusInterpreter`,
not to the trait or the library.

### 4.4 What a rule may be

Three limits follow from step 7, and the compiler holds a rule to each `[E]`:

- **The trace is one row.** The node has one number per column and fills the
  column with it. A rule that recurses stands different values along the trace
  and has no such assembly, so `Zkfol.Contract` declares a trace of length 1 and
  a longer witness is refused. Vesting and escrow do not recurse. A rule that
  sums over an unknown number of outputs would, and cannot be written until a
  descriptor can say where along a column a fact stands.
- **One fact, one scalar parameter.** A parameter bound twice, or one that has
  no cell of its own, is refused.
- **The presence is column 0.** The compiler opens the rule's presence before
  any binding and binds it to `ONE`, whatever the bindings are, none included.
  A rule bound to no fact at all is therefore still a statement the node
  claims, with a seven byte descriptor. The node does not check that entry 0 is
  `ONE`, and cannot tell which column a rule's presence is; this is the
  compiler's guarantee, and section 5 says why it matters.

### 4.5 What this closes and what it does not

Closed: item 6 of `docs/verifier-boundary.md` section 6. A proof for a version
4 or 5 box is bound to the facts its descriptor lists. A descriptor that
includes the spent box's id is bound to that box. I recommend the compiler
always emit `BOXID(SELF)` so every contract proof is bound to one box, which
costs eight facts.

Not closed: binding is not ownership. If a rule's witness is not secret, anyone
can prove afresh for their own transaction. Only a rule that constrains the
transaction (pay here, recreate there) or requires a signature controls who
benefits. A witness cannot be counted on to stay secret either: Zinc+ is not
zero knowledge, and zkFOL's own documentation says a proof reveals part of the
witness `[S]` (`docs/outstanding-actions.md` item 15).

Not closed: a proof is not bound to the whole transaction, only to the listed
facts. Two transactions that agree on every listed fact share proofs. That is
intended: it is what lets a fee output or a change output vary.

## 5. How context columns are guaranteed to be constrained

Two different guarantees, kept apart because the first is free and the second
is not.

**Bound.** Every context column is bound to the proof by the verifier whether
or not the program reads it `[E]`. The node writes all of them. No action
needed.

**Constrained.** Whether a fact restricts spending is a property of the rule.
The design makes it hard to get wrong in four ways:

1. **The node writes presence.** The compiler opens the rule's presence first
   and binds it to `ONE` (section 4.4) `[E]`. With it the forgery sweep on the
   prototype rejected every single-fact forgery on facts the taken branch reads
   (93 of 93 on the continue path, 57 of 57 on the close path, after removing
   the facts that branch does not mention) `[E]`.
2. **A descriptor is generated, never written.** In the compiler a context fact
   exists only as a relation parameter bound to a fact. The descriptor is
   emitted from those bindings, in column order. There is no way to list a fact
   the relation does not have a parameter for. Built: `Zkfol.Contract.build/3`
   takes the bindings and nothing accepts descriptor bytes `[E]`.
3. **Unread facts are refused at compile time.** After lowering, the compiler
   checks that each context column is read by the program, and returns a typed
   refusal (`fact_unread`) otherwise `[E]`. A fact one branch reads and another
   does not is free on the second, which is correct for some rules and is the
   thing an author must look at. What is built for that is an example and not
   yet a tool: `Examples.EContract.a_clause_leaves_only_what_it_does_not_read`
   moves each fact of a spend up by one with everything else held, and asks the
   compiler's oracle whether the predicate still holds. For vesting it lists the
   creation height (bounded from below only) and, continuing, the tag on output
   0; closing, the spent box's script and everything about output 1 `[E]`. It
   is a lower bound, in two ways. It moves a fact one way, by one, at one spend:
   away from the height boundary it also lists `next` when closing, which that
   branch holds only from above. And a fact that could move if a private value
   moved with it is not found by moving one cell.
4. **The commitment is reproducible from source.** A counterparty checks a
   contract by compiling the published relation and comparing 32 bytes. This
   needs the rule bytes to be a function of the relation, its parameters and
   the declared trace length only, and not of any context value. That is now an
   example in the compiler, over two heights, two values and both branches
   `[E]`. It is three spends of one rule, not a proof about every rule.

What cannot be guaranteed by machinery: that a rule reads a fact and uses it
well. `h >= next` with the operands swapped is a bug in any language.

## 6. Signatures

### 6.1 The two options

**In the relation.** The newer backend pin carries a design and Rust
implementation of an ECDSA verification UAIR (`documentation/ecdsa-uair-doc`,
`test-uair/src/ecdsa*.rs`). Read, not run `[S]`:

- 257 active rows in a 512-row trace, 23 columns (8 witness, 15 public),
  13 constraints of degree up to 7.
- Its constraints are identities modulo the secp256k1 base prime, so it
  **requires the fixed projecting prime**. That is the same setting that makes
  every other statement honest-prover-only. A contract's integer logic wants
  the transcript-drawn prime; the two cannot share one proof as the backend
  stands.
- It is ECDSA. Ergo's signatures, and every wallet built on `ergo-wallet`, are
  Schnorr proofs of `ProveDlog`.
- It is a hand-written UAIR, not something the zkFOL surface language can
  express today. The scalar bits are public columns the verifier is expected to
  compute and inspect, so the signature is not hidden and the node would need
  new verifier-side code anyway.
- At 512 rows an 8-column trace already deflates to 58413 bytes against the
  65535-byte field (`verifier-boundary.md` 3.4b); a 23-column one would need
  the block proofs path. Not measured here `[A]`.

**Native, beside the predicate.** The node checks a Schnorr signature with the
code Ergo already ships, and the rule sees the result. Two forms, which are
complementary:

- *(a) Plain ownership.* Admit the 36-byte pay-to-public-key proposition
  (`0x00 0x08 0xcd` and a 33-byte key) under rule 312, matched by shape exactly
  as the miner reward script already is in `ProtocolPropositions`. Such a box
  is spent by the unmodified sigma path with a 56-byte proof (both sizes read
  off the vector in `ErgoTransactionSpec` `[S]`). Existing wallets work. No
  zkFOL proof is involved.
- *(b) A `SIGNED` fact.* A descriptor entry names a key (33 bytes inline, or a
  register of a box). The spender puts a signature over `messageToSign` in the
  proof field, beside the proof, because the context extension is inside the
  signed message and a signature cannot sign itself. The node verifies it by
  building `ProveDlog(key)` and calling the stock sigma verifier, and the fact
  is 1 or 0. The rule decides what a signature means: required on one branch,
  not on another, two of three, and so on.

### 6.2 Comparison

| | In the relation | Native (a) | Native (b) |
|---|---|---|---|
| Works with the sound (transcript) prime | no `[S]` | yes | yes |
| Compiler work | a non-native field arithmetic library or a second, merged proof | none | one descriptor kind |
| Node work | verifier-side public-trace checks, new | a shape match in rule 312 | signature carriage in the proof field, one sigma call |
| Spender must run a prover | yes | no | yes, for the contract logic |
| Bytes per signature | a proof past the inline field `[A]` | 56 `[S]` | 56 plus the contract proof |
| Wallet compatibility | none | existing Ergo wallets | signing is standard, proving is new |
| Cost to verify | not measured | Ergo's existing cost model | not measured |
| New consensus surface | large | small | medium |

No timing is claimed for either: I did not run the ECDSA bench or time a sigma
verification in this session.

### 6.3 Recommendation

Native, both forms, (a) first.

(a) is the fastest route to "someone can own a box", and it fixes something
that is wrong on the testnet today: a miner's reward can be spent, but only
into boxes nobody owns. It also gives contracts a clean way to say "pay this
key": compare an output's script hash with the hash of that key's
pay-to-public-key proposition, a constant of the rule. It does narrow the claim
in `DIVERGENCE.md` row 61. A pay-to-public-key proposition is a single sigma
proposition with no script, so "zkFOL is the only language" still holds; "every
user box is a predicate" would not.

(b) is what the escrow needs and what lets vesting say "at most N" safely
(section 8.4).

In-relation signatures are not worth pursuing until the backend can mix a
curve-specific prime with a transcript-drawn one, and the comparison should be
rerun then.

**(a) as built**, phase 6 (a) `[E]`. `PublicKeyProposition` is the shape: 36
bytes, `0x00 0x08 0xcd` and the key, compared as bytes with nothing parsed.
Rule 312 asks it beside the predicate and protocol checks, from the height a
chain reads contracts from and not before (decision 13). Two things the sketch
above did not say. sigma reads the same proposition from two other spellings,
with a size field or with the constant in the tree's table, and those are not
admitted: one spelling, the one wallets and addresses write. And the 33 bytes
need not be checked for being a point, because a script without a size field
does not deserialize unless it parses, so no box holds one that is not. The
key that is the group's identity does parse, and its box is anyone's.

### 6.4 (b) as built

Phase 6 (b) `[E]`, in both repositories. A descriptor entry asks whether a key
signed the spending transaction and the answer is 1 or 0 in that entry's public
column. The rule decides what it means: required, or required on one clause
only, or any two of three by adding them.

**How a key is named.** By 32 bytes: `Blake2b256` of its pay-to-public-key
proposition, the 36 bytes of section 6.3 (a). `SIGNED` carries them in the
descriptor. `SIGNEDBY` reads them from a register of a box, as a constant
`Coll[Byte]` of exactly 32 bytes. This departs from the sketch in 6.1, which
had the key's own 33 bytes, and is decision 14. A digest is what a `SCRIPT`
fact yields for a box the key owns, so a rule says "paid to the key that
signed" with one value, and it is what `REGWORD` reads, so a rule can hold a
key in a register, compare it and carry it forward. Nothing reads 33 bytes.

**Where the signature goes.** Not in the context extension, which is in the
signed message. In front of the proof, inside the bytes the proof field
deflates (version 4) or names by digest (version 5): one slot for each such
entry, in entry order.

```
slot   0x00                          not signed
       0x01, key 33, signature 56    a compressed key, and what sigma writes for
                                     a proof of its discrete log over the
                                     transaction's bytes to sign
```

So a version 5 input is still exactly a digest, and everything that finds a
referenced proof by that shape is untouched. A descriptor that asks for no
signature carries its proof alone, as before.

**What the node checks.** For each slot that says signed: its entry names a
key; the slot's key hashes to it; the 33 bytes are a point; and
`ErgoInterpreter.verify` accepts the signature for that key's
pay-to-public-key proposition over the transaction's bytes to sign. That is
the call a pay-to-public-key input of the same transaction gets, so a
signature a wallet makes for the transaction is one, and it costs what sigma
says it costs. A slot that fails any of this refuses the spend before any
proof is checked. A slot that is absent is 0 and costs nothing.

**What a signature covers.** The whole transaction, as on Ergo, and so every
contract input in it that names the key. There is no narrower message. A
signer who signs a transaction others built has agreed to all of it.

**The compiler's side.** `Zkfol.Context` writes the two kinds, `{:signed, key}`
and `{:signed_by, box, register}`, and a rule binds one to a parameter like any
other fact. `a_box_only_its_key_moves` is the smallest rule that wants one: 321
bytes, a descriptor of 48 or 20, a proof of 1268.

## 7. State and self-recreation

**Where state lives.** In `R4` as `Coll[Long]`, one fact per element through
`REGLONG`. One register type, one cell per element, no decoding choices. A
32-byte value in state is a `Coll[Byte]` register read through `REGWORD`.

**Self-recreation.** A rule that continues requires, of a chosen output:

- `SCRIPT(OUT j)` equals `SCRIPT(SELF)`, eight equalities
- the value relation it wants, for example `VALUE(SELF) = VALUE(OUT j) + paid`
- each state element of `OUT j` as a function of the state of `SELF`

All three are equalities over integers and cost nothing unusual. Storage rent
preserves script, tokens and registers `[S]`, so a contract's state survives a
rent collection; its value drops by the fee and its box id changes.

**Amounts need limbs.** Because guards are 32-bit `[E]`, `a <= b` on amounts is
written as `b = a + hi * 2^32 + lo` with `hi >= 0`, `lo >= 0`, `lo < 2^32`,
where `hi` and `lo` are private arguments the prover supplies. This works today
and is what the prototype does. The first draft said it should become a library
relation. Phase 3 found the library already has one that does it, `mod/4`, and
the rule as built uses that (sections 8.2 and 9.3).

**Two boxes, one output.** The standing hazard of this style of contract: two
boxes under the same rule spent in one transaction, both satisfied by the same
output, with the second box's value going to whoever built the transaction.
Indexing outputs relative to the input does not fully prevent it across
different rules. Two ways to close it:

- *Tags (chosen, decision 4).* An output a rule pays must carry the spent
  box's id in a register (`REGWORD(OUT j, R4)` equals `BOXID(SELF)`). Box ids
  are unique, so a tagged output answers to one input only. No new consensus
  rule; 16 facts; the rule is safe on its own whatever other rules do. One
  tagged output per branch is enough when outputs are addressed absolutely,
  because two boxes of the rule then cannot both be satisfied.
- *Exclusive claims (not chosen).* A descriptor marks output references as claimed, and a
  new transaction-level rule refuses a transaction in which two inputs claim
  the same output. No facts spent and nothing for an author to forget, but it
  is a new consensus rule that looks across inputs, which nothing in
  `verifyInput` does today.

Not protected by anything here: tokens in a contract box whose rule does not
mention tokens. The first vesting contract is ERG only and says so.

## 8. Vesting

### 8.1 The rule in words

A box holds ERG for a beneficiary. Its state is `next`, the earliest height of
the next payment. A spend is valid in one of two ways, and which one is the
box's value to say, never the spender's:

- **Continue.** Not before `next`, and only when at least `FLOOR` would be left.
  Pays exactly `CAP` to the beneficiary's script, tagged with this box's id.
  Puts exactly the remainder back under this same script with `next` advanced
  by `PERIOD`.
- **Close.** Not before `next`, and only when the box holds less than
  `CAP + FLOOR`. Pays everything to the beneficiary's script, tagged.

`FLOOR` is a constant of the rule, set above the most a box's minimum value can
be voted to (section 8.4). The last payment alone is not exactly `CAP`: it is
under it, or over it by less than `FLOOR`.

Nobody signs. Anyone may build the transaction; the money can only go to the
beneficiary or back into the box.

### 8.2 The relation

This is the relation as the compiler holds it `[E]`
(`Examples.EContract.vesting/4` on `claude/contract-spend` at `2b77026`), with
the word equalities written as ranges. `^cap`, `^floor` and `^period` are
constants fixed when the rule is built. `B1..B8` stand for the eight words of
the beneficiary's script hash.

```elixir
rel :vest do
  # continue
  vest(h, v, nx, s1..s8, i1..i8, av, anx, a1..a8, t1..t8, bv, b1..b8, u1..u8) do
    h >= nx                                  # not before the next payment height
    bv = ^cap                                # the payment is exactly the cap
    v = av + bv                              # remainder plus payment is the whole box
    _ = mod(av - ^floor, 4294967296)         # and the remainder is at least the floor
    anx = nx + ^period                       # state advances by one period
    a1 = s1  ...  a8 = s8                    # remainder is under this same script
    b1 = B1  ...  b8 = B8                    # payment goes to the beneficiary
    u1 = i1  ...  u8 = i8                    # payment is tagged with this box's id
  end

  # close
  vest(h, v, nx, s1..s8, i1..i8, av, anx, a1..a8, t1..t8, bv, b1..b8, u1..u8) do
    h >= nx
    _ = mod(^(cap + floor - 1) - v, 4294967296)   # less than cap + floor remains
    av = v                                   # all of it is paid
    a1 = B1  ...  a8 = B8                    # to the beneficiary
    t1 = i1  ...  t8 = i8                    # tagged with this box's id
  end
end
```

There are no private parameters: every one of the 54 is a context fact, and the
compiler adds the presence in front.

| Column | Parameter | Descriptor entry | Columns |
|---|---|---|---|
| 0 | presence | `ONE` | 1 |
| 1 | `h` | `CREATION(OUT 0)` | 1 |
| 2 | `v` | `VALUE(SELF)` | 1 |
| 3 | `nx` | `REGLONG(SELF, R4, 0)` | 1 |
| 4 to 11 | `s1..s8` | `SCRIPT(SELF, 0..7)` | 8 |
| 12 to 19 | `i1..i8` | `BOXID(SELF, 0..7)` | 8 |
| 20 | `av` | `VALUE(OUT 0)` | 1 |
| 21 | `anx` | `REGLONG(OUT 0, R4, 0)` | 1 |
| 22 to 29 | `a1..a8` | `SCRIPT(OUT 0, 0..7)` | 8 |
| 30 to 37 | `t1..t8` | `REGWORD(OUT 0, R4, 0..7)` | 8 |
| 38 | `bv` | `VALUE(OUT 1)` | 1 |
| 39 to 46 | `b1..b8` | `SCRIPT(OUT 1, 0..7)` | 8 |
| 47 to 54 | `u1..u8` | `REGWORD(OUT 1, R4, 0..7)` | 8 |

55 public columns, which is the `num_public` the compiler emits, and a 293 byte
descriptor. The compiler writes that descriptor from the bindings, and
`ContractVectorsSpec` holds its bytes to the fixture this tree's fact tests
evaluate `[E]`. The prototype had the presence second; the compiler as built
puts it first for every rule, and the fixture moved with it.

**The comparison past a word.** A guard such as `v <= cap` costs one 32 bit
slack, so it cannot compare amounts further apart than 2^32 nanoERG, about 4.3
ERG. The prototype carried the difference as two limbs in private parameters
the spender computed. The library already had the relation for it: `mod(e, m)`
is `e = m * q + r` with `r < m` and both `q` and `r` held to a word `[S]`
(`Zkfol.Prims`), so `_ = mod(cap - v, 2^32)` holds exactly when
`0 <= cap - v < 2^64`, and the solver finds `q` and `r` itself. The rule has two
such comparisons, one in each branch, and they meet at `cap + floor`: a box
holding exactly that continues and has no closing derivation, and a box holding
one nanoERG less closes and has no continuing one `[E]`. No relation was added
to the library. Section 9.3 has what the general relation costs over
hand-written limbs.

**Digests in the surface language.** A digest is eight parameters and an
equality of two digests is eight equations. The surface has no word for either,
and a head of 54 names written out is reflowed by the formatter to one name per
line, so the example writes the scalar logic in the surface language and appends
the word equalities as data. It reads well enough for one rule. A way to say
"these two digests agree" is the first thing contracts want from the language.

Output 0's `R4` is read twice, as state (`anx`) and as a tag (`t`). The two
never both read something: a register is one type, so on the continue path the
tag words are 0 and on the close path the state is 0, and each branch mentions
only the one it means. The tag is in `R4` and not `R5`, as an earlier draft had
it, because a box's registers are densely packed from `R4` `[S]`
(`ErgoBoxCandidate.serializer`): a payment tagged in `R5` would have to carry a
filler `R4`.

### 8.3 Transaction shapes

**Fund.** Any transaction. One output: value `V`, proposition version 4 with
the vesting commitment, `R4 = Coll[Long](start)`.

**Continue.**

| | Box | Must hold |
|---|---|---|
| input 0 | the vesting box | |
| input 1.. | whatever pays the fee | |
| output 0 | the vesting box again | same proposition, value `V - CAP` and at least `FLOOR`, `R4 = [next + PERIOD]`, creation height `h >= next` |
| output 1 | the beneficiary's box | beneficiary script, value exactly `CAP`, `R4` = id of input 0 as `Coll[Byte]` |
| output 2.. | fee, change | unconstrained |

**Close.** Input 0 the vesting box with `V < CAP + FLOOR`; output 0 the beneficiary's
box with value `V` and `R4` = id of input 0; fee and change after it.

The rule pays its whole value to the two named outputs, so the fee comes from
another input. Under rule 312 that input is a predicate box or, with section
6.3 (a), an ordinary wallet box. The second was run on a devnet in phase 6 (a)
(`docs/contracts-devnet-run.md` section 13).

### 8.4 What the rule does not do, deliberately or otherwise

- `next` advances by `PERIOD` from its old value, not from the current height,
  so missed periods can be collected one transaction after another. That is
  `CAP` per period as an average, which is the usual meaning of vesting.
- **Why the floor.** Paying exactly `CAP` with a close at `CAP` or less, as
  first approved, could strand a box `[A]`. Write the funded value as
  `V = k * CAP + r` with `0 <= r < CAP`. After `k - 1` payments the box holds
  `CAP + r`. If `r` is above 0 and under the minimum box value, continuing
  would leave an output Ergo's dust rule refuses (`txDust`, rule 111, checked
  on every output `[S]`), and closing was for `CAP` or less: a whole payment
  and a little more, with no spend. The minimum is the box's size in bytes
  times `minValuePerByte`, which is 360 nanoERG today and can be voted anywhere
  from 0 to 10000 `[S]` (`BoxUtils.minimalErgoAmount`, `Parameters`). For a box
  of about a hundred bytes `[A]` that is 0.000036 ERG now and 0.001 ERG at the
  most. Decision 8, settled: the rule closes below `CAP + FLOOR`.
- **Why the two branches do not overlap.** With only the close moved, a box
  holding a little under `CAP + FLOOR` could still be continued by whoever
  built the transaction, leaving a remainder under `FLOOR`. The payment box is
  some twenty bytes larger than the vesting box (a 32 byte tag against one
  long), so a remainder between the two minimum values would be a box that
  exists and whose closing payment cannot `[A]`. Continuing therefore requires
  that at least `FLOOR` is left, which costs a second wide comparison (section
  9.4). Then every remainder is at least `FLOOR`, and with `FLOOR` above the
  largest minimum either box can have, every state reachable from a box funded
  with at least `FLOOR` has exactly one spend `[A]`. The example uses 0.01 ERG,
  about eight times the most a box of that size can be made to need.
- A box funded with less than the payment box's minimum value is stranded as
  any dust is. No rule can help that, since the rule does not see the funding.
- Tokens in the box are not protected.
- Two vesting boxes cannot be spent in one transaction: each reads outputs 0
  and 1 as its own, and a tag names one box `[A]`.

## 9. Prototype results

Everything here ran against the unmodified testnet-line compiler and the
release build of its verifier library, with a 60-line script standing in for
the node (`node_sim.py`: cut the public cells off, rebuild them from a list of
integers, call `zkfol_verify` through the C ABI). Machine and versions are at
the top of this document.

| Rule | Trace | Columns (public) | Program ops | Rule bytes | Proof raw | Proof deflated | Prove | Verify |
|---|---|---|---|---|---|---|---|---|
| vesting, 5 facts, 32-bit guards | 8 rows | 10 (6) | 99 | 969 | 63441 | 12666 | 8.4 ms | 1.8 ms |
| vesting, one branch, 30 facts | 8 rows | 38 (31) | 315 | 2961 | 105817 | 16155 | 8.1 ms | 3.0 ms |
| vesting as in section 8, continue | 8 rows | 62 (55) | 655 | 6021 | 106777 | 16204 | 11.3 ms | 2.3 ms |
| same rule, second continue spend | 8 rows | 62 (55) | 655 | 6021 | 106393 | 14739 | 15.2 ms | 2.7 ms |
| same rule, close | 8 rows | 62 (55) | 655 | 6021 | 106425 | 15088 | 10.5 ms | 3.5 ms |

Every one fits the inline deflated field, with room. A spend carries about
6 KB of rule and 16 KB of proof.

What was checked, on the one-branch rule unless stated:

- The statement the script assembled from the rule bytes and the integers is
  byte-identical to the one the prover wrote, for both spends.
- Each proof verifies against its own context.
- Each proof is refused against the other spend's context.
- Proof 1 is refused against its own context with any one of the 31 facts moved
  by +1, by -1 or by 2^32: 0 of 91 accepted.
- A prover that changes one context column of an honest trace and proves again
  is rejected by the verifier for every fact the branch reads, and succeeds for
  presence and for facts the branch does not read (section 5).
- The compiler refuses to derive: too early, over the cap, remainder under
  another script, remainder short, state not advanced, close with more than the
  cap left.
- Through the node's own JNA binding, `NativePredicateVerifierSpec` passes 7 of
  7 against the release library and two of these statement and proof pairs.

What was not checked: any of this inside the node; registers, box ids and
script hashes as real bytes (the prototype used stand-in integers); recursion
or a trace longer than one row; the public compiler line; a malicious prover
beyond single-column edits of an honest trace. And every result above is on a
backend whose soundness against a malicious prover is not claimed by its own
README.

### 9.1 The rule as built

Phase 3, through `Zkfol.Contract.build/3` on `claude/contract-spend` at
`178548b`. One run each, figures as the prover reported them. This is the rule
before it had a floor; section 9.4 has it as it stands.

| Spend | Trace | Columns (public) | Program ops | Rule bytes | Statement | Proof raw | Proof deflated | Prove | Verify |
|---|---|---|---|---|---|---|---|---|---|
| vesting, continue | 8 rows | 61 (55) | 611 | 5589 | 9109 | 77322 | 12282 | 9.9 ms | 2.1 ms |
| same rule, continue later | 8 rows | 61 (55) | 611 | 5589 | 9109 | 77322 | 12362 | 8.2 ms | 3.8 ms |
| same rule, close | 8 rows | 61 (55) | 611 | 5589 | 9109 | 77930 | 14310 | 9.4 ms | 2.4 ms |
| same relation, no fact bound | 8 rows | 61 (1) | 611 | 5589 | 5653 | 168786 | 26126 | 10.7 ms | 2.8 ms |

The three vesting spends share rule, descriptor (293 bytes) and commitment
(`e5038f24...f94ac6`) byte for byte. A spend carries about 5.6 KB of rule, 0.3
KB of descriptor and 12 to 14 KB of proof. The last row is the same relation
with every parameter left to the prover: its proof is more than twice the size
raw, past the 65535 byte field until deflated, because 54 more columns are
committed and not read in the clear.

### 9.2 What was checked in phase 3

All `[E]`, in the compiler's suite unless a file is named:

- The descriptor writer reproduces the bytes the node's tests pin: one entry of
  every kind and the widest value of each field. It refuses what the node
  refuses: a ninth word, a register outside R4 to R9, the id of an output, a
  field past its width, a negative constant, an unknown kind, no facts, more
  than 255.
- Rule, descriptor and commitment are identical across two continuing spends
  and a closing one; the three statements differ.
- The statement the prover proved is the rule followed by each fact at every
  cell of its column, rebuilt in the example from the parts alone.
- The facts stand in the order the head lists them, down both clauses. The two
  clauses between them tell every pair of columns apart.
- Refusals: before the height, one short of it when closing, `cap + 1` and
  `3 * cap` when closing (no derivation); a fact nothing reads; a parameter
  bound twice; a fact outside the format; a recursive rule (trace of 4 against
  a declared 1).
- With the presence set to 0 the predicate holds for a spend that pays five
  times the cap, which is why the node writes it.
- `mix test` 205 tests, 0 failures (196 before), the same with `ZKFOL_PROVE=1`;
  `mix dialyzer` 0 errors; `mix format --check-formatted` clean.
- Through the C entry point the node calls (`contract_vectors.py`, ctypes, the
  release library): each of the four vectors verifies against a statement
  assembled from its rule and facts alone; with any one fact moved by one, read
  by the rule or not, 0 of 166 verify; a proof replayed against another spend's
  facts, 0 of 6.
- In this tree (`ContractVectorsSpec`, Scala 2.12.20, 2.13.18 and 2.11.12,
  OpenJDK 1.8.0): the node parses each descriptor and writes it back byte for
  byte; the vesting descriptor equals the fixture the fact tests evaluate; the
  commitment and the assembled statement, computed in the test as section 4
  states them, match the compiler's; and with the release library, through the
  node's own JNA binding, the proofs verify, and do not with a fact moved or
  against another spend's facts. Without the library those three cancel.

Not checked: anything on the node's validation path, which does not exist until
phase 4; facts derived from a real transaction meeting a proof made for them,
which is phase 5 (the compiler side still uses stand-in integers for digests,
and the node's fact evaluation over real boxes is tested on its own); the
public compiler line; a malicious prover. The backend is the one whose own
README does not claim soundness against one.

### 9.3 What the general comparison costs

The close branch compares through `mod/4`. Written instead with two limbs as
private parameters the spender computes, as the prototype had it, the same rule
measures `[E]`:

| Close branch written with | Columns | Program ops | Word lookups | Rule bytes | Proof raw | Proof deflated |
|---|---|---|---|---|---|---|
| `mod/4` (as built) | 61 | 611 | 4 | 5589 | 77322 to 77930 | 12282 to 14310 |
| two limbs by hand | 58 | 547 | 3 | 5001 | 63205 to 63621 | 11348 to 12707 |

`mod/4` proves `r < m` as well, which a 32 bit modulus makes redundant, and
that is the difference. A relation specialised to a word-sized split would get
the lower row with the solver still finding the limbs. It was not added: it is
a second way to say something the library says, for one caller so far, and
about a tenth of the rule bytes.

### 9.4 The rule with the floor, and the smallest contract

Phase 4, `claude/contract-spend` at `2b77026`. One run each `[E]`.

| Spend | Columns (public) | Program ops | Word lookups | Rule bytes | Statement | Proof raw | Proof deflated | Prove | Verify |
|---|---|---|---|---|---|---|---|---|---|
| vesting, continue | 66 (55) | 691 | 7 | 6345 | 9865 | 113225 | 15729 | 7.1 ms | 2.0 ms |
| same rule, continue later | 66 (55) | 691 | 7 | 6345 | 9865 | 113225 | 15829 | 8.7 ms | 2.3 ms |
| same rule, close | 66 (55) | 691 | 7 | 6345 | 9865 | 113225 | 15753 | 8.8 ms | 2.0 ms |
| same relation, no fact bound | 66 (1) | 691 | 7 | 6345 | 6409 | 204689 | 30101 | 10.5 ms | 2.8 ms |
| whole value to output 0 | 3 (3) | 23 | 0 | 249 | 441 | 1236 | 317 | 0.9 ms | 0.3 ms |

The vesting box's commitment is now `b5ebb165...2400c9a1`. Against section 9.1
the second comparison costs five columns, 80 program operations, three word
lookups, 756 bytes of rule and 36 KB of raw proof, which is 1.5 to 3.5 KB once
deflated. Raw, the proof is nearly twice the 65535 byte field, and was past it
before the floor as well, so a vesting proof always travels deflated or by
digest.

At the node a vesting spend is charged 40774 units `[A]`, from the formula of
row 67: 10000, then 28307 for the proof and 2467 for the statement. About 24 of
them fill a block at the stock `maxBlockCost`, and the proof is nine tenths of
the price.

The last row is `Examples.EContract.a_box_that_moves_whole`: a rule of one
equation, `VALUE(OUT 0) = VALUE(SELF)`, three facts with the presence. It
exists so that a node test can build the transaction its facts are true of. It
is also the cheapest contract there can usefully be: 249 bytes of rule, 15 of
descriptor, 317 of deflated proof.

### 9.5 What was checked in phase 4

All `[E]` on the machine at the top of this document, node tests on OpenJDK
1.8.0_514.

- **A real box, a real proof, the real path.** The compiler's `whole-value`
  contract locks a box of one coin. Through `ErgoTransaction.statefulValidity`
  with the release library: the proof opens the box for the transaction it was
  made for, as version 4 and as version 5; it opens it for a transaction that
  adds an input and two outputs the descriptor does not name; it does not open
  it for a transaction that moves one nanoERG less, or one more, to output 0;
  and a proof with one byte changed opens nothing (`ContractValidationSpec`).
- **The same spends against a stand-in verifier**, so they hold where the
  library is absent: the verifier is asked about exactly the statement the node
  assembled from this transaction's facts, with the digest of that statement as
  its commitment.
- **Refusals ahead of the verifier**, each against a verifier that would have
  said yes and was not asked: another rule, another descriptor, either missing,
  mistyped or in the other's variable; a box locked to something that does not
  parse as a descriptor or does not open as a rule; a rule and a descriptor
  that disagree on the count; a cube no block could pay for, declared in
  eighteen bytes; a contract box offered a whole statement; a statement box
  offered a rule and a descriptor.
- **The limit, exactly.** A statement of 3960000 bytes is assembled and
  charged; one of 3960001 is refused at the base cost and never built.
- **What a contract box shares with the others.** Storage rent still collects
  an expired one. Rule 312 admits it. A node with no verifier refuses it. A
  version 5 spend is answered by the proof it names and by no other a resolver
  offers, and the mempool asks after one it does not hold.
- **The bytes.** The commitment against an independent SHA-256, the split
  between rule and descriptor, the header's offsets and bounds, the layout of
  the cells (`ContractStatementSpec`); and the compiler's five vectors through
  the node's own code (`ContractVectorsSpec`).
- **Counts.** Every Modulus spec with the library, at Scala 2.12.20, 2.13.18
  and 2.11.12: 236 passed, 0 failed, 5 cancelled (the cases of
  `NativePredicateVerifierSpec` that want a directory of statement and proof
  pairs). `ergoCore/test` whole, no library, at each of the three: 336 passed,
  0 failed, 13 cancelled (every case that needs the library), 2 ignored. It
  was 296 and 9 before this phase. The node suite whole,
  `sbt -Denv=test ++2.12.20 test`: 819 passed, 0 failed, 2 ignored, the count
  it had before.
- **Faults.** 37 single-line faults put into the four files the phase touched,
  one at a time (`mutants.py S I P M`): a tag, an offset, a bound, a byte
  order, a check removed. 36 made a property fail on the first run. The one
  that survived removed the recheck of a referenced proof against the digest
  that named it, which the phase did not write but does rely on for version 5;
  the spec that covers it for version 2 was not in the run, and no test asked
  it of version 5. Both are fixed, and that fault now fails two properties.

Not checked: a devnet, or any block built or applied by a node with a contract
spend in it, which is phase 5; the vesting rule through the validation path,
because its vectors stand numbers in for hashes and no transaction has those
facts; what a crafted proof can make the verifier do; the public compiler line.
The backend is still the one whose README does not claim soundness against a
malicious prover.

### 9.6 What was run in phase 5

All `[E]`, one run of `devnet/vesting-e2e.sh` on three nodes with the release
verifier library. The record is `docs/contracts-devnet-run.md`.

- **The rule of section 8 through the node.** A box of 2.3 ERG paid 1, 1 and
  0.3 ERG, in blocks 801, 895 and 1038, each payment under the beneficiary's
  script and tagged. The facts every proof was made at came from the node's
  own `ContextFacts` over the transaction, real hashes included, which is what
  section 9.5 could not check.
- **The refusals of section 13**, and a few more: twelve transactions the rule
  must never allow, each with no derivation in the compiler and a 400 from the
  node when it carried the right transaction's proof. The time lock from both
  sides: an output dated honestly has no proof, and one dated late is refused
  by Ergo until its height and was then accepted unchanged.
- **Two identical boxes** cannot share a payment, as section 8.4 argued: the
  second has no proof, and the node refused the pair on that input.
- **The height gate** of decision 10 on a live chain, and the fork between
  nodes that disagree about it.
- **Version 5**, one spend, with a proof of 113065 bytes beside a transaction
  of 7004.
- **The cost of row 67 as charged**: 40686 units for a refused spend with a
  112873 byte proof, which is the formula to the unit.

What it found is decision 12. What it does not show is section 11 of the run
document.

### 9.7 What was checked in phase 6 (a)

All `[E]`, on the machine at the top of this document, OpenJDK 1.8.0_514.

- **The shape, against sigma.** For random keys, what
  `ErgoTree.fromSigmaBoolean` writes and what a Modulus address decodes to are
  the 36 bytes the rule matches. Every other value of each of the three shape
  bytes, one byte shorter, one longer, and both of sigma's other spellings of
  the same key are not.
- **The rule, through `statefulValidity` with real signatures.** With rule 312
  on, a box under a key is spent by that key's signature from the height and
  refused one block sooner, and on a chain that names no height it is refused
  at any. With the rule off nothing changes.
- **Admitted is not spent.** Another key's signature, none, and a signature
  made for another transaction are refused by the script check after the rule
  has passed the input. Every other script, a Diffie-Hellman tuple and sigma's
  other spellings of a key among them, is still refused by the rule, and an
  owned input does not carry a refused one in beside it.
- **What it is for.** An owned input pays beside a contract box in one
  transaction, signed over the transaction with the rule and descriptor in it.
  An expired owned box is collectable for storage rent from the height.
- **Counts.** Every Modulus spec with the library, at Scala 2.12.20, 2.13.18
  and 2.11.12: 267 passed, 0 failed, 5 cancelled. `ergoCore/test` whole, no
  library, at each of the three: 366 passed, 0 failed, 14 cancelled, 2
  ignored. Both are 15 more than with row 71, the 15 properties of
  `PublicKeyInputSpec`. The node suite whole at 2.12.20: 819 passed, 0 failed,
  2 ignored, the count it has had since phase 2.
- **Faults.** 14 single-line faults in the shape, the rule and the setting
  (`mutants.py K`). 14 made a property fail.
- **A devnet with rule 312 on**, which no earlier run had
  (`docs/contracts-devnet-run.md` section 13): the wallet's own box refused
  below the height in the rule's words and spent from it; a vesting payment
  whose fee a key paid and signed for; the beneficiary spending the payment;
  and a node not told the height refusing the first block that spent an owned
  box. 34 checks, 34 as expected.

Not checked: the wallet. Nothing was done to make the node's wallet aware of
rule 312, and below the height it will pick its own change as an input and be
refused `[A]`. Not checked on the testnet, whose configuration names no height.

### 9.8 What was checked in phase 6 (b)

All `[E]`, on the machine at the top of this document, OpenJDK 1.8.0_514.

- **The key id**, against `ErgoTree.fromSigmaBoolean` and against the eight
  words a `SCRIPT` fact yields for a box under that key; and the generator's,
  which the compiler's vectors name, against the literal.
- **The slot layout**, written out byte by byte and not only round-tripped;
  every cut of one and of two refused; every flag but 0 and 1 refused.
- **A stand-in verifier asked about exactly the right statement.** Through
  `statefulValidity` with real signatures: 1 in the column for the named key's
  signature of this transaction and 0 for none; two keys in two slots in all
  four combinations; a key named by a register; one signature serving a key
  asked for twice.
- **Every slot that says signed and is not**, refused with the verifier never
  asked: another key's good signature, the named key's bytes over another
  key's signature, a signature of another transaction, one bit moved at each
  of the 56 positions, bytes that are no point, a register that names no key,
  two signatures each in the other's slot.
- **A wallet's signature is one.** The 56 bytes a wallet writes to spend its
  own input in the same transaction, copied into the slot, are accepted.
- **Version 5**: the digest names slots and proof together, and the proof alone
  does not answer it.
- **Cost**: a signed spend costs the unsigned one plus exactly what the same
  interpreter charges for that signature as a pay-to-public-key spend.
- **The compiler's signed box, with its real proof.** Opens for the key's
  signature as version 4 and as version 5; not unsigned; not for another key;
  not one nanoERG short. And the register form: one proof serves whichever key
  a box's `R4` names, with only that key's signature.
- **Counts.** Every Modulus spec with the library, at Scala 2.12.20, 2.13.18
  and 2.11.12: 294 passed, 0 failed, 5 cancelled. `ergoCore/test` whole, no
  library, at each of the three: 390 passed, 0 failed, 17 cancelled, 2
  ignored. That is 27 more than with row 72: the 26 properties of
  `ContractSignatureSpec`, three of which want the library, and one more in
  `ContextDescriptorSpec`. The node suite whole at 2.12.20: 819 passed, 0
  failed, 2 ignored. The compiler: `mix test` 207 tests, 0 failures, the same
  with `ZKFOL_PROVE=1`, dialyzer clean.
- **Faults.** 21 single-line faults in the slots, the key id, the check, the
  facts and the two kinds (`mutants.py N`). 21 made a property fail.
- **A devnet**, rule 312 on and all three nodes reading contracts
  (`docs/contracts-devnet-run.md` section 14): a box locked to a key made for
  the run; refused unsigned, signed by another key, signed by its key for
  another transaction, and signed but one nanoERG short; spent when signed, in
  block 851; and the same under version 5, slot and proof beside the
  transaction, in block 861, with the chain going on after. 27 checks, 27 as
  expected.

Not checked: a rule with a clause that is signed for and one that is not, with
a real proof at 0. The stand-in verifier is asked about such statements here;
the first real one is the escrow's.

### 9.9 What was checked in phase 7

All `[E]`, on the machine at the top of this document, OpenJDK 1.8.0_514, the
node at `c5ef8fb` and zkFOL `claude/contract-escrow` at `06663fe`.

- **Who may send an escrow where, in full.** The compiler's
  `an_escrow_pays_only_as_its_signers_may`: every set of the three signers,
  three payees (the seller, the buyer, a key the box does not name) and two
  heights (the block before the timeout and the block of it). Forty-eight
  transactions. The twenty-five that have a derivation are exactly the ones
  section 16.1 allows, and the other twenty-three have none: nothing unsigned,
  nothing to the third key whoever signs.
- **What a settlement leaves free.** The same sweep as vesting's: each fact
  moved up by one on its own. What still holds is a signature more, the height
  and the timeout where they are not read, and the key of whichever party is
  not being paid. The amount in, the amount out, the box's id, the payee and
  the id the payment carries are held in all three clauses.
- **One box, built by the node's spec, spent all five ways with the compiler's
  proofs.** The vectors are made at that box's facts, its id and the key ids
  included, so `EscrowSpec` runs each settlement through
  `ErgoTransaction.statefulValidity` with the real verifier: released by the
  buyer, released by the arbiter, refunded by the seller, refunded by the
  arbiter, taken back by the buyer at the timeout. For each, a stand-in
  verifier is handed the statement whose SHA-256 the compiler recorded, which
  needs no library.
- **And not otherwise.** Not unsigned; not by the seller to the seller; not to
  a third key whoever signs; not a nanoERG short; not without the id or with
  another box's; not by the buyer a block before the timeout; not as one of two
  escrows behind one payment. Each was tried with all five real proofs. Each
  is shown to be the contract's refusal by a control: the same transaction
  stands with a verifier that says yes to everything.
- **A slot is its party's signature of this transaction, or the spend is
  refused with no verifier asked.** Another party's good signature in the slot,
  a stranger's in each slot, a good slot beside a bad one, the buyer's key over
  a signature the buyer did not make, the buyer's signature of something else,
  and an arbiter's slot on a box whose `R6` names no key.
- **The clock.** A take-back dated at the timeout is not accepted in a block
  before it whatever the verifier says, and is accepted at it and 500 blocks
  after.
- **A signature asked about and not needed.** Section 9.8 said the escrow
  would be the first rule spent down a clause that needs no signature, and so
  did the phase 6 (b) notes in `DIVERGENCE.md` and section 14 of the devnet
  record. As built it has none: every settlement is signed. The case has a rule of its
  own, `signed-or-late`, a box that moves when its key signs or for anyone once
  its payment is dated at height 100. Its proof was made at "not signed", and
  the node accepts it with an empty slot. The same spend dated a block earlier
  is refused, and so is the same spend with the key's good signature added,
  since the statement then says signed.
- **Counts.** Every Modulus spec with the library, at Scala 2.12.20, 2.13.18
  and 2.11.12: 306 passed, 0 failed, 5 cancelled. `ergoCore/test` whole, no
  library, at each of the three: 397 passed, 0 failed, 22 cancelled, 2
  ignored. That is the 12 properties of `EscrowSpec`, five of which want the
  library. The node suite whole at 2.12.20: 819 passed, 0 failed, 2 ignored.
  The compiler: `mix test` 211 tests, 0 failures, the same with
  `ZKFOL_PROVE=1`, dialyzer clean. The thirteen vectors came out byte for byte
  the same on a second run, the first seven as they were.
- **Faults.** No consensus code changed, so none was added. Forty existing
  ones that bear on an escrow were run against `EscrowSpec` alone, and it
  caught 25; the rest are other specs' to catch
  (`docs/probes/contracts/README.md`). One of them found a hole in the new
  spec, a forged signature under the right key, which is closed. Three phase 4
  faults had gone stale when phase 6 (b) rewrote their lines; they are
  rewritten, and that group of thirteen was run again and all thirteen caught.
- **A devnet**, rule 312 on and all three nodes reading contracts
  (`docs/contracts-devnet-run.md` section 15): five boxes under the one escrow
  address; a settlement of the first refused eleven ways, eight by the proof
  and three before it; then released by the buyer, released by the arbiter,
  refunded by the seller, refunded by the arbiter under version 5, and taken
  back by the buyer after a timeout the chain had to reach. 76 checks, 76 as
  expected.
- **Sizes.** Rule 6441 bytes, descriptor 265, statement 9513, proof 62917 raw
  and 6830 to 6840 deflated. A version 4 settlement was 14005 to 14015 bytes
  on the devnet, and a version 5 one 7109 with 63009 beside it. Charged 28109
  and 403 for each signature checked. Proving took 8 to 17 ms in that run and
  is order of magnitude only.

Not checked: a version 5 escrow with its real proof in a unit test, because the
vectors are made at a version 4 box's id; the devnet run has one. Two escrows
behind one payment on a devnet. A wallet. Tokens in an escrow box. The testnet.

### 9.10 What was checked in phase P

All `[E]` unless marked, on the machine at the top of this document, OpenJDK
1.8.0_514, the node at `85e362b` and zkFOL `claude/public-line` at `38cca7b`.
The verifier library is the one built from that commit: sha256
`68a9d699fadf9aca...`, id `zkfol-statement-v2/zinc-plus-55bf115`.

- **The compiler on the public line.** `mix test`: 234 tests, 0 failures, and
  the same with `ZKFOL_PROVE=1`. Dialyzer: 0 errors. `mix format`: clean. The
  thirteen contract vectors, the three statement vectors and the thirteen real
  statements of `analysis/dump_uairs.exs` came out byte for byte the same on a
  second run, and the same as the spike made them.
- **One rule whatever the spend, on 0.7.0.** The emission there is new code,
  with limb columns and permuted lookups. Read `[S]`: `Zkfol.Uair.emit/4` and
  the pointer lowering take nothing from the witness but its length, which is
  held to the declared one, its row count and its cells. Run: every one of the
  twenty-five settlements the escrow allows, built, gives one rule and one
  descriptor; five more at a timeout of `2^62 - 1` give the same; three vesting
  spends give one. What is not shown is a general argument that a rule's row
  count cannot depend on the spend. A contract is one column and its rule does
  not recurse, and the evidence stops there.
- **The width, section 3.2.** At the commit that introduced the statement
  format: `21!` was written as an i64 statement of 1525 bytes and proved at
  768-bit cells; with the fix `20!` is written and proved at i64, `21!` is
  refused by its value, and the bound is `2^62` to the cell. On both lines an
  escrow whose timeout register holds `2^62 - 1` settles all five ways under
  the one commitment, and at `2^62` all five are refused. The fix changes no
  byte of any spend that was built before: the thirteen vectors of the testnet
  line came out as this tree had them at `4eb0774`.
- **What a prover with a higher bound can do.** In a scratch copy of each line
  with the one constant raised from `2^62` to `2^63`, nothing else touched: the
  arbiter's release with the timeout at `2^62 - 1`, `2^62` and `2^63 - 1`, and
  the buyer's take-back at height and timeout `2^62` and `2^63 - 1`. All five
  were proved at i64, and each line's unmodified library answered 1 to all
  five through the entry point a node calls.
- **Each library refuses the other's statements.** The version 1 library on
  thirteen real version 2 statements with their proofs: thirteen times 0. The
  version 2 library on five real version 1 ones: five times 0, and on the
  thirteen of its own: thirteen times 1. Read `[S]`: the version byte is the
  first thing either parser checks after the magic.
- **The node reads both versions and nothing else.** `ContractStatementSpec`
  holds the header byte for byte at versions 1 and 2 and gives no shape to any
  of the other 254 values. `ContractValidationSpec` keeps one version 1 spend,
  `whole-value` as zkFOL 0.5.0 wrote it, beside the version 2 one of the same
  transaction: the node assembles for it the statement the version 1 compiler
  proved, a verifier that says yes opens the box, and the real library, which
  reads version 2, is asked and says no at the full charge.
- **Before and after, on the old line.** At the commit that changes the code
  and nothing else, `f0061f9`, with the version 1 library and the vectors as
  phase 7 left them: 306 passed, 0 failed, 5 cancelled, which is phase 7's
  count to the test.
- **Counts on the new line.** Every Modulus spec with the library and the real
  statements, at Scala 2.12.20, 2.13.18 and 2.11.12: 314 passed, 0 failed, 0
  cancelled. `ergoCore/test` whole, no library, at each of the three: 399
  passed, 0 failed, 23 cancelled, 2 ignored. The node suite whole at 2.12.20:
  819 passed, 0 failed, 2 ignored. Under the `src/main` trees the difference
  from phase 7 is two files: four lines of `ContractStatement` that execute,
  and comment.
- **Crafted statements.** Sixteen shapes against each library, written in the
  version it reads: the same four end the process on both, and the node's
  check stands in front of all four at both versions
  (`docs/verifier-boundary.md` section 6.1).
- **Faults.** The one fault on the version check became six, since the check
  is now a range: no upper bound, no lower bound, version 3 read, version 0
  read, version 1 not read, version 2 not read. All six are caught. Every
  other fault was run again as well, because the vectors most specs hold the
  code to are new: 133 faults in eleven groups, 126 with the library and the
  seven on the allocation check without it, 133 caught and none skipped
  (`docs/probes/contracts/README.md`).
- **Four devnet runs, on three fresh chains that name the version 2 verifier**
  (`docs/contracts-devnet-run.md` section 16): the scripts of phases 5, 6 (a),
  6 (b) and 7 as they were, with the jar built at `85e362b`. Vesting, 81
  checks; a box under a key with rule 312 on, 34; a box only its key moves,
  27; the escrow, 76. Every check as expected. Each node logged that the
  verifier it registered, `zkfol-native:zkfol-statement-v2/zinc-plus-55bf115`,
  is the one its chain names.
- **The compiler's Rust tests** at `38cca7b`: 9 passed, 0 failed. Thirteen real
  statements each proved, then verified from wire bytes alone, and refused when
  padded, truncated, mangled or with a shift changed; two statements verified
  at once from four threads do not cross; all three cell widths verify at the
  default shape; the encoder stops where it did. The release recipe's
  `cargo build --release --locked` passes on that checkout.
- **Sizes.** Section 11.1 for contracts, and the compiler's
  `analysis/PROOF_SIZE.md` section 2d for the rest. The testnet line's figures
  there were measured again on this machine and match what that file had.

Not checked. A chain moving from one line to the other: nothing here does
that, and decision 16 says what it would take. A version 1 spend put to a
version 2 devnet: held in a unit test with a real proof, not on a chain. The
diffs of the backend between the two pins: read for the projecting prime and
the primality test only. A rule that adds two numbers near `2^62` under a
raised bound. The wallet suite, the container suites, CI, a reorganisation,
and the testnet.

## 10. Serialization and consensus changes this implies

No Ergo serialization format changes.

Written to `DIVERGENCE.md` with phase 2. Neither changed what a node accepts
when it was written, because nothing called the code:

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 62 | new code | `ContextDescriptor` and `ContextFacts` in `org.ergoplatform.modulus`, additive | no |
| 63 | statement format | The context descriptor, `ZKFC` version 1, as section 3.4: entry kinds and their bytes, the canonical encoding, the totality rule (absent yields 0), 32-bit big-endian words for 32-byte values, the script fact over the proposition as the node writes it, registers read strictly by type | from row 64 on |

Written with phase 4, which is where a node's verdicts change:

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 64 | box format | Proposition versions `0x04` and `0x05`: the 32 bytes commit to rule bytes and a context descriptor under the domain tag `ZKFC`, with proof carriage as versions 3 and 2 respectively. Versions 1 to 3 unchanged. Written as not gated by height; row 69 gates it | yes, new spend encodings |
| 65 | reserved var | Context extension variable `1` carries the context descriptor on a version 4 or 5 spend. Variable 0 carries the rule bytes there, a statement elsewhere | yes |
| 66 | spend rule | For versions 4 and 5 the node assembles the statement: it checks the commitment, reads four header fields of the rule at fixed offsets, evaluates the descriptor against the spending transaction, writes each fact into every cell of its public column, and verifies the proof against the result. The spender supplies no public column | yes |
| 67 | spend rule | The assembled statement's bytes are charged at the proof rate, and its length is computed from the header and bounded before anything is allocated | yes |

Written on a branch of its own after phase 4, and not part of this design
(decision 11):

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 68 | hardening | `NativePredicateVerifier` refuses a statement whose header declares more public cells than its bytes could hold, before the library reserves them. No verdict changes | no |

Written after phase 4 at the owner's request (decision 10):

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 69 | chain setting | `contractsFromHeight`: versions 4 and 5 are read as contracts only from the height a chain names, and never where it names none. Supersedes the last part of row 64 | yes, where a chain sets it |

Found in phase 5, and not part of this design (decision 12):

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 70 | latent defect | A block that carries a proofs section stops the chain: its header reaches a script context without its `unparsedBytes`, so with another id. Recorded, not fixed | yes, liveness |
| 71 | consensus fix | `Header.toSigma` passes the header's `unparsedBytes`. Written on a branch of its own, `claude/header-proofs-id`, and closes row 70 there | yes |

Written with phase 6 (a):

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 72 | consensus | Rule 312 admits the 36-byte pay-to-public-key proposition by shape, from the height contracts are read from. Narrows row 61 | yes, where rule 312 is on and the height is named |

Written with phase 6 (b):

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 73 | spend rule | Descriptor kinds `SIGNED` and `SIGNEDBY`, and a signature slot for each in front of the proof a contract spend carries, checked by the stock sigma verifier over `messageToSign`. Extends rows 63, 64 and 66 | yes, for contract boxes |

Phase 7 writes no row. The escrow is a rule and a descriptor made of kinds
rows 63 and 73 already hold, and nothing under `src/main` changed for it.

Written with phase P:

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 74 | spend rule | A contract's rule may be a version 1 or a version 2 statement: the node reads the same eighteen bytes of either, and the verifier a chain names decides which opens. Widens row 66 | not on any chain as configured today; yes where a chain names a version 2 verifier |

Written with the testnet's restart, on the branch after phase P (decision 16):

| # | Area | Divergence | Consensus-affecting |
|---|---|---|---|
| 75 | testnet config | `predicateVerifierId` names the library of the public compiler line, `zkfol-native:zkfol-statement-v2/zinc-plus-55bf115`. A new chain from its first block. Supersedes row 38 | yes: another verifier is another chain |
| 76 | testnet identity | Network magic `MOT2` where it was `MODT`, so that a node of the first chain and a node of the second drop each other at the handshake. Supersedes row 33 | no: nothing a node validates changes |
| 77 | testnet config | `contractsFromHeight = 1`: contracts, a key's own boxes and signatures from the first block of the testnet's second chain. Named on the owner's decision, with the restart | yes |
| 79 | testnet config | `predicateVerifierId` names `zinc-plus-ad21f9e`, the library on the Modulus fork of the backend, which refuses a crafted proof where `55bf115` ended the node. Honest spends are answered as before, so it is the same chain | yes |

Approved and not yet written. Each is written in the phase that builds it. The
numbers moved up by four when rows 68 to 71 were taken, by one when phase P
took 74, and by three more with the rows above:

| # | Area | Proposed divergence | Consensus-affecting |
|---|---|---|---|
| later | spend rule | A declared expiry for rules that need an upper bound on height, checked by the node and evicted by the mempool. Not needed by vesting | yes |

Not changed: the C entry point, the `PredicateVerifier` trait's signature, the proposition
length, block and transaction serialization, the header.

## 11. Which compiler line

The node-facing pieces are small: `statement.rs` (C entry point and wire
reader, 549 lines with tests), `wire.ex` (135) and `spend.ex` (99). The public
line has none of them; it has a JSON statement and a command-line checker
instead `[S]`. The backend moved 83 commits between the two pins `[S]`.

| Option | What it means | For | Against |
|---|---|---|---|
| A. Stay on the testnet line | Build contracts on 0.5.0 and `66776a3` | Everything runs today, end to end, including the node binding | Fixed prime: nothing built on it may hold value. Compiler work lands on a private branch that is already behind |
| B. Port the node-facing verifier to the public line | Carry `statement.rs`, `wire.ex`, `spend.ex` onto 0.7.0; new verifier id; testnet repins | Transcript-drawn prime, the backend's soundness fixes, one compiler line afterwards | Unknown effort until tried: the statement struct, the NIF surface and the lowering have all moved. Testnet needs a coordinated switch |
| C. Move only the backend pin under the testnet line | Keep 0.5.0, bump Zinc+ | Gets the prime without adopting a newer compiler | 83 commits of backend API under an old compiler, and it still leaves two lines |

Recommendation: **design for B, start on A.** The node side of this design
depends on two things only, the position of the public cells at the end of the
wire statement and the C signature, so the node work (phases 2 and 4 below) is
the same on either line. Prototype the compiler side on the testnet line where
it can be run against a node this week, and run the port as its own phase,
which must finish before anything holds value. The first step of that phase is
a one-day spike to find out what B really costs.

That last step was taken in phase P, and so was the port.

### 11.1 What B turned out to be

Built as zkFOL `claude/public-line`: tag `v0.7.0` merged into the testnet line
as it stood after phase 7, the way 0.5.0 was merged before it. Nine files had
changed on both sides. Git merged three, and six were merged by hand: the
emission, the NIF's entry file, the backend configuration, two example files
and the list of examples the tests run. Three commits after the merge, each
naming it, carry the testnet line's own pieces onto 0.7.0's structures: the
statement writer and reader, the entry point, and the examples. What they
carry is what the testnet line had: the declared trace length, the proof
handed back to Elixir, the lock that verifies one statement at a time, the
measurements, and all of the contract work.

What moved under the node-facing pieces:

- **The statement format is version 2.** A lookup is a column and a width,
  where it had a chunk width as well, and a section of permuted groups comes
  after the selected ones. The first eighteen bytes are laid out as they were
  `[S]` (`Zkfol.Uair.Wire` on both lines), and they are all the node reads of a
  rule (section 4.3). That is why the node's change is one check, a version
  of 1 or 2 where it wanted 1 (`DIVERGENCE.md` row 74).
- **The verifier says which version it reads.** The library's id is
  `zkfol-statement-v2/zinc-plus-55bf115`, from the same constant its parser
  checks first `[S]`, so a chain that names
  `zkfol-native:zkfol-statement-v2/zinc-plus-55bf115` has named the format with
  the backend. Each library answers 0 to the other's statements `[E]`.
- **Every rule is another rule.** 0.7.0 spells a bounded value in four 8-bit
  limb columns, so a rule that compares numbers commits more columns and its
  bytes grow. Every commitment moves, and with it every address and, for the
  escrow, the id of the box its vectors are made at.
- **The compiler's surface.** A relation is opened with `rel do` and named by
  its clauses, where 0.5.0 had `rel :name do`; `mod` is a relation of three
  arguments. The contract examples were carried over to it. The rules say what
  they said.

What a spend costs on each line, measured on one machine `[E]`:

| | Rule | Statement | Proof, raw | Proof, deflated | Charge before signatures |
|---|---|---|---|---|---|
| vesting, 0.5.0 | 6345 B | 9865 B | 113225 B | 15729 B | 40774 |
| vesting, 0.7.0 | 10585 B | 14105 B | 96417 B | 20925 B | 37632 |
| escrow, 0.5.0 | 6441 B | 9513 B | 62917 B | 6834 B | 28109 |
| escrow, 0.7.0 | 8569 B | 11641 B | 59816 B | 8942 B | 27865 |
| whole value, 0.5.0 | 249 B | 441 B | 1236 B | 317 B | 10420 |
| whole value, 0.7.0 | 253 B | 445 B | 1232 B | 392 B | 10420 |

A version 4 transaction carries the rule and the deflated proof, so it is
larger on 0.7.0: an escrow settlement went from about 14.0 kB to about 18.2 kB
on the devnet. The charge is taken on raw bytes and is a little lower. The
compiler's own note has the same comparison for statements that are not
contracts (`analysis/PROOF_SIZE.md` section 2d on that branch).

**The backend, which is the reason for the port.** `[S]`, read in
`mariari/zinc-plus` at the two pins: at `66776a3` the prover builds its field
from the fixed secp256k1 prime; at `55bf115` the prime of step 1 is drawn from
the transcript after the witness commitments, 256 bits wide, unless a type
bundle pins one, and zkFOL's does not. The type the configuration still calls
Miller-Rabin runs Baillie-PSW there. Nine commits in the new pin that are about
soundness have no equivalent in the old one `[E]` (`git cherry` between the
pins): two are on branches of `NethermindEth/zinc-plus`, the transcript-drawn
prime among them, and seven are the fork's own, six of those titled as
soundness fixes to the verifier. The spike's report said ten; the tenth is the
old pin's own head commit under another hash. The fork carries 51 commits no
upstream branch has at this pin `[E]` (counted against upstream's branches on
2026-12-13). None of those diffs was reviewed here. The port moves the node
onto a backend without the fixed prime, and that backend is no more audited
than it was.

**Not part of the library.** `mix deps.get` on the public line lists
advisories for five packages of the compiler's web tooling (cowboy, cowlib,
plug, plug_cowboy, plug_crypto) and none on the testnet line `[E]`. They are
Elixir dependencies of the compiler and are not in the shared object a node
loads.

**What the port does not do.** It does not move the testnet. A chain is on
one line or the other by the verifier it names, and at the end of phase P
`testnet.conf` still named the version 1 library. The branch after it changes
that (decision 16, rows 75 and 76).

## 12. What must land first

From `docs/verifier-boundary.md` section 6 and the brief, in the order they
block:

1. **Soundness of the backend** (fixed projecting prime). Blocks: any contract
   holding value. Does not block: building and testing all of this on the
   testnet. Resolved by compiler line option B or C. Option B is built (section
   11.1): the public line's backend draws the prime from the transcript `[S]`.
   A chain has it once it names that verifier. The testnet's configuration
   does from row 75, on the branch after phase P, and a network has it when
   its operators restart on that configuration. The backend at that pin is the
   fork's and is not reviewed here.
2. **The presence column** (section 2). Blocks: nothing in this design, which
   closes it for contract boxes. It is a hazard for version 1 to 3 boxes and
   should be assessed by whoever owns the compiler.
3. **Verifier input hardening and a bound on work** (item 7). `statement.rs`
   does bound `num_vars` to 1..32 `[S]`, which answers the question item 7
   leaves open and is not a comfortable bound: 2^32 rows. For contract boxes
   step 4 of section 4.3 prices the assembled statement before allocation,
   which bounds `num_vars` whenever there is at least one fact. The program
   length, lookup and selection counts remain bounded only by transaction
   size. Blocks: exposing a node to others. A crafted-input measurement is
   still owed. The one that exists, statements whose header asks for more than
   they carry, gives the same result on the public line's library: four of
   sixteen shapes abort the process, and the node's check (row 68) stands in
   front of all four `[E]`.
4. **Pricing by proof bytes** does not track work. This design adds statement
   bytes to the price, which is a step, not a calibration. Blocks: mainnet
   parameters, not testnet work.
5. **Item 6**, the replay gap. Closed by this design for versions 4 and 5.
   Remains open, permanently, for versions 1 to 3.

## 13. Test strategy

- **Descriptor codec** (node, property tests): round trip, every malformed
  shape refused, trailing bytes refused, count mismatch refused.
- **Fact evaluation** (node, property tests over generated transactions): each
  kind against an independent reading of the transaction; totality (no input
  throws); absent yields 0; 32-byte values reassemble from their eight words;
  two spellings of one box yield one set of facts.
- **Cross-language vectors**: the compiler writes rule, descriptor, commitment,
  facts, the digest of the assembled statement and the proof. The node
  reproduces the commitment and the statement byte for byte. Same pattern as
  `ModulusStatementVectorsSpec`. Built in phase 3 as `ContractVectorsSpec`,
  with the two computations written in the test until phase 4 puts them in the
  node; the facts are the compiler's stand-ins, not yet a transaction's.
- **Real proofs through JNA**: a vesting proof is accepted for its facts and
  refused with each fact moved in turn. Built in phase 3 in the same spec, and
  cancelled where the library is absent.
- **Validation path**: cases for versions 4 and 5: wrong commitment,
  descriptor swapped, rule swapped, proof from another transaction, storage
  rent still collectable, cost charged on refusal. Built in phase 4 as
  `ContractValidationSpec`, whole transactions through `statefulValidity`, and
  `ContractStatementSpec` for the bytes. The box is real: the compiler's
  `whole-value` contract, with the stand-in verifier where the library is
  absent and the real one where it is present.
- **Compiler examples** (the compiler's primary verification): rule bytes equal
  across context values and across branches; an unread fact is refused; the
  forgery sweep as an example that asserts which facts each branch leaves free.
  Built in phase 3 as `Examples.EContext` and `Examples.EContract`.
- **Devnet, end to end**: fund, continue twice, close; then each refusal while
  the box is still unspent: early, over the cap, wrong script, short remainder,
  a proof replayed in a second transaction, and two identical vesting boxes in
  one transaction sharing an output. Run in phase 5 as
  `devnet/vesting-e2e.sh`, with the height gate, the close's own refusals and
  one version 5 spend added.
- **A second contract, through validation with its real proofs**: the
  compiler's vectors made at the facts of a box and transactions a node spec
  builds, hashes included, so the spec spends that box each way it can be
  spent and shows each refusal to be the contract's by a control. Built in
  phase 7 as `EscrowSpec`, with the compiler's examples holding the whole of
  who may send the money where, and `devnet/escrow-e2e.sh` for a devnet.
- **Regression**: the existing 138 Modulus tests and the node suite, run whole.
  A partial run is not evidence for the part that did not run.

## 14. Implementation plan

Each phase ends in a report and waits for approval. Sizes are my estimates.

| Phase | Where | Content | Consensus | Size |
|---|---|---|---|---|
| 2 | node | Descriptor codec and fact evaluation as pure functions in `org.ergoplatform.modulus`, with tests. Not wired into validation. **Built** | none | estimated at about 300 lines; came to 707 in two files, a third of them comment, and 1091 of tests |
| 3 | compiler, testnet line | Context bindings on a relation; descriptor and rule bytes out of a new `Spend` variant; commitment under the `ZKFC` tag; unread-fact refusal; vectors for the node; a limb comparison in the library. **Built**, as `Zkfol.Context` and `Zkfol.Contract`. The comparison was already in the library as `mod/4` and none was added (sections 8.2 and 9.3) | none | estimated at about 300 lines and examples; came to 323 of library, 488 of examples and a 58 line vector script, and in this tree a 238 line test and its vectors |
| 4 | node | Proposition versions 4 and 5, the procedure of section 4.3 in `ModulusInterpreter`, cost, `DIVERGENCE.md` rows 64 to 67, validation tests, real-proof tests. **Built**, and gated by height afterwards (decision 10, row 69) | yes | estimated at about 200 lines and tests; came to 184 lines of `ContractStatement` and about 150 added to three existing files, most of both comment, and about 940 of tests in four files |
| 5 | both, devnet | Vesting end to end with the refusals of section 13. `ModulusTx` learns to build the shapes of section 8.3. **Run**: 80 of 81 checks, the one that failed being the chain after a version 5 block (decision 12) | none new | tooling and a run document; came to a 392 line script, a 100 line compiler script, 130 lines added to `ModulusTx` and the document |
| 6 | node | Signatures as decided: (a) the rule 312 shape, then (b) `SIGNED`. **(a) built**, gated by the contract height (decision 13). **(b) built**, in both repositories (section 6.4, decision 14) | yes | (a) estimated at about 50 lines and came to 62 in a new file, most of it comment, and 27 in three existing ones, with a 345 line spec; (b) estimated at about 150 and came to 178 lines in a new file and about 190 added to three existing ones, much of both comment, with a 596 line spec, and in the compiler two clauses and an example |
| 7 | both | Escrow: a buyer, a seller, an arbiter and a timeout, all in a box's registers; uses `SIGNEDBY`. No tokens and no expiry. **Built**, as a rule and its tests (section 16, decision 15) | none: no row, nothing under `src/main` | estimated at 1 to 2 hours; came to about 280 lines of compiler examples, a 470 line spec, six vectors, a 75 line compiler script and a 242 line devnet script, with 20 lines added to `ModulusTx` |
| P | both | Port to the public line (section 11), independent of 2 to 7, must land before value. **Built**: zkFOL `claude/public-line`, and the node reading statement version 2 beside version 1 (row 74, decision 16). The testnet is not moved | row 74; the verifier id is a chain's to name, row 75 unwritten | a spike first, then the port. In the compiler one merge of 0.7.0 with six files merged by hand, three commits carrying the testnet line's pieces onto it, a fix for a defect the port found (section 3.2) and its examples. In the node four lines that execute, 154 lines of tests added and 48 removed in seven files, one kept version 1 vector, and the vectors remade |

Phases 2 and 3 can be reviewed independently and neither changes what any node
accepts. Phase 4 is the first consensus change and is small because 2 did the
work. Commits will reference surgery map sections 1.1 (the evaluation point),
2.5 (the context extension) and 2.6 (what the signed message covers), which are
the three this design leans on.

## 15. Decisions

Put to the project owner with the first draft and answered on 2026-12-11 with
"approved, take your recommendations". What that settles, and what it does not:

1. **Compiler line.** Start on the testnet line (A), and port the node-facing
   verifier to the public line (B) as a separate phase that must finish before
   anything holds value.
2. **Signatures.** Both native forms, (a) first. (a) narrows row 61.
3. **The format changes of section 10.** Approved: the descriptor (row 63,
   written), new proposition versions, variable 1, node-assembled statements
   and statement bytes in the price (rows 64 to 67, each written when built).
4. **Two boxes, one output.** Tags in the rule. No exclusive-claims rule.
5. **Vesting semantics without a signature.** Settled on 2026-12-11 with the
   approval of phase 3: exactly `CAP` per period on the unsigned path. The
   first draft's "at most `CAP`" let anyone slow the schedule with dust
   payments. Paying exactly `CAP` has a cost of its own that the proposal did
   not see, which is decision 8.
6. **`AGENTS.md` in this repository** says to modify only `src/test/` and never
   `src/main/`. It is inherited from Ergo and every Modulus phase has edited
   `src/main/`. Phase 2 as approved adds two files there, so the approval is
   read as confirming the file is stale for Modulus work. The file itself is
   unchanged and still says the opposite.
7. **The presence column.** Earlier reports called this a finding to put in
   front of the auditors. That overstated it. The compiler's own examples
   already treat a presence at 0 as a freedom only an opened claim pins
   (`Examples.EForgery`), so the behaviour is designed and documented there.
   What remains true is narrower: a statement that does not publish its
   presence can be proved with the rule switched off, and a box of versions 1
   to 3 is only as safe as its author's choice of claims. A contract box does
   not have the choice, because the compiler binds the presence to `ONE`
   (section 4.4). Whether to say anything to anyone is the owner's. Nobody has
   been contacted.
8. **Where the vesting box closes.** Settled on 2026-12-11 with the approval
   of phase 4: close below `CAP + FLOOR`. Built in the compiler's example with
   one thing the proposal did not say: continuing requires that at least
   `FLOOR` is left, so the two branches do not overlap and the spender has no
   choice between them (section 8.4). Without that a spender could still leave
   a remainder too small to pay out.
9. **A relation for the wide comparison.** Not added. `mod/4` does it today at
   about a tenth more rule bytes than hand-written limbs (section 9.3). The
   vesting rule now makes two of them (section 9.4), so the saving would be
   about a fifth of its proof. Worth revisiting when a second contract needs
   it.
10. **How versions 4 and 5 activate.** Settled on 2026-12-11 with the approval
    of phase 5: by height. Phase 4 had them active from genesis on any node
    with the code, so a network with nodes on both sides of it would split at
    the first contract spend. `ChainSettings.contractsFromHeight` is optional
    and unset by default; below the height it names, and on a chain that names
    none, a contract box is what it was before the node knew the versions
    (`DIVERGENCE.md` row 69). Merging the code therefore changes no verdict
    anywhere until a chain's operators agree a height. The testnet's
    configuration names none.
11. **The verifier library aborts on a crafted statement. Open, and not part of
    this design.** Found while reading the library to bound `num_vars` for
    phase 4, and measured: a statement of forty-two bytes takes down the
    process that verifies it (`docs/verifier-boundary.md` section 6.1). The
    contract path cannot reach it, because the node writes every cell a
    contract's header declares and refuses a cube it cannot pay for first.
    Versions 1 to 3 reach it on `main` today. Two fixes are described there.
    Neither is made in phase 4. The node-side one is built on a branch of its
    own after phase 4, `claude/verifier-statement-guard`, as `DIVERGENCE.md`
    row 68: one check in `NativePredicateVerifier`, no verdict changed. Whether
    to take it, and whether to fix the library as well, is the owner's.
12. **A block that carries a proofs section stops the chain. Not part of this
    design. Its fix was taken by the owner on 2026-12-11, with the approval of
    phase 6 (a), which is built on it.** Found in phase 5 by the first version 5 spend on a
    devnet: it was mined, a second node accepted the block, and no block was
    built after it (`docs/contracts-devnet-run.md` section 9, `DIVERGENCE.md`
    row 70). The header of such a block reaches a script context without the
    bytes that commit to the section, so with another id than the chain's, and
    the context refuses to be built. The line is upstream's and is on `main`,
    where version 2 reaches it the same way. Versions 1, 3 and 4 do not, so the
    vesting run of phase 5 stands on version 4. Until it is fixed, version 5 is
    usable for exactly one block, and so is version 2. The fix is one line,
    built on a branch of its own after phase 5, `claude/header-proofs-id`, as
    row 71. It changes what a script context holds for such a header, so
    whether to take it is the owner's. On that branch: the stopped devnet,
    restarted on a jar with the fix, went on from the block it had stopped at
    and through a second proofs block, and a node left on the old jar refused
    the first block after the first (`docs/contracts-devnet-run.md` section
    12).
13. **How public key inputs activate. Chosen in phase 6 (a), for the owner to
    confirm.** The approved row said only that rule 312 would admit the shape.
    Admitting it is a fork from a node that does not, as versions 4 and 5 were
    before decision 10, so it is gated the same way, and by the same height:
    `contractsFromHeight`, asked through `ChainSettings.publicKeyInputsAt`. No
    new consensus setting was added, which the brief says to ask about first.
    The cost is that a network cannot take ownership without contracts, or the
    reverse. If that is wanted, a setting of its own is a change to that one
    accessor and a line in the reader, and the tests name the height through
    the accessor already. The same question comes back with `SIGNED` in phase
    6 (b): while no network has named the height, everything the contract work
    changes about a verdict can wait behind it; once one has, each further
    change needs a height of its own. The owner said to go on to phase 6 (b)
    on 2026-12-12 without changing this, and it is taken as confirmed.
14. **Three things about `SIGNED` that the approved sketch did not settle.
    Chosen in phase 6 (b), for the owner to confirm.** Section 6.4 has each in
    full.
    (i) A key is named by the 32 byte digest of its pay-to-public-key
    proposition, where the sketch had the key's own 33 bytes: so that it is
    the value `SCRIPT` and `REGWORD` read, and a rule can relate who signed to
    who is paid. The spender supplies the key itself with the signature.
    (ii) The signature slots are carried with the proof, inside what a version
    4 input deflates and what a version 5 input names by digest, where the
    sketch had them "in the proof field, beside the proof": so that a version
    5 input stays exactly a digest and nothing that finds a proof by that
    shape has to change.
    (iii) A slot that says signed must hold a good signature by the named key,
    or the spend is refused before any proof is checked. The alternative, a
    bad signature reading 0, is equally sound and was not taken.
    Each is a format or a rule that freezes when the first contract box that
    uses it exists. None is frozen yet: no network has named the height. The
    owner said to continue to phase 7 on 2026-12-12 without changing these, and
    they are taken as confirmed.
15. **What the escrow is, where the approved shape left room. Chosen in phase
    7, for the owner to see.** The shape put to the owner with the phase 6 (b)
    report, and answered with "please continue" on 2026-12-12: the three as key
    ids in registers with a timeout; release to the seller on the buyer's or
    the arbiter's signature; refund to the buyer on the seller's or the
    arbiter's, or on the buyer's own after the timeout; the payment tagged; no
    tokens; no expiry. Chosen inside it:
    (i) `R4` the buyer, `R5` the seller, `R6` the arbiter, `R7` the timeout,
    and the slots in that order.
    (ii) Three clauses, with either-of-two as a sum, over five clauses of
    equalities, on the sizes of section 16.2.
    (iii) The timeout adds the buyer's own way back and takes nothing away:
    after it the buyer can still release and the arbiter can still decide.
    That holds for a timeout under `2^62` and is corrected for the rest in
    section 16.4.
    (iv) Nothing checks a box's registers when it is made. The seller reads
    them (section 16.4).
    None of this is in the node and none of it freezes anything. Another
    escrow is another rule under another commitment, and both can be on one
    chain.

16. **How the node reads the two statement versions, and how the testnet
    moves. The first chosen in phase P for the owner to confirm; the second
    not decided, and the owner's.** The owner approved the port on 2026-12-13:
    finish the compiler branch, and on a new node branch read version 2
    statements under the new verifier id, with a row, new vectors and the
    devnet runs repeated. Chosen inside that:
    (i) The node reads a version 1 rule and a version 2 rule alike. The other
    way was to move the one constant from 1 to 2. With the constant moved, a
    node built from this branch refuses every contract spend on a chain whose
    verifier reads version 1, which is the testnet as configured, and nothing
    says so until someone names a contract height there. Reading both, merging
    this branch changes no verdict on any chain, and the version is settled
    where it already was for boxes of versions 1 to 3: by the verifier a chain
    names. What is given up is the node's own narrowing to one version; the
    verifier refuses the other on the first byte it checks `[S]`, and did so
    both ways when run `[E]`.
    (ii) `testnet.conf` is not touched. It names the version 1 library.
    (iii) Not decided: how the testnet moves to the public line. Restarting it
    from genesis with the new verifier id is the smaller change and loses the
    chain. Keeping the chain means carrying both libraries and switching at a
    height, which needs a consensus setting, a rule for which library reads
    which spend, and both libraries on every node for as long as an old box is
    unspent. A box of versions 1 to 3 is locked to the digest of a version 1
    statement, so under a version 2 verifier alone it can never be opened
    `[A]`. Neither way is built or designed here (section 10, row 75).
    (iv) The compiler refuses a cell of `2^62` or more, as approved with the
    port. Raising that bound was not asked and is not done (section 3.2).
    (v) Answered on 2026-12-13 with "whatever you suggest", to a report that
    suggested reading both versions and asked which way the testnet should
    move. Taken as: (i) stands, and (iii) is a restart from genesis. A restart
    was suggested because the first chain holds nothing of value and its
    history is all a restart loses, while keeping it would leave the
    fixed-prime verifier on the consensus path for every old box, for good,
    which is what the port was for removing. Built on
    `claude/testnet-public-line`: `testnet.conf` names the version 2 verifier
    (row 75). One thing was added there that the question did not name, as a
    commit of its own for the owner to keep or drop: other magic bytes (row
    76), because the two chains share a genesis state and a restarted node
    that peered with a node of the first chain would follow its headers and
    apply its opening blocks `[A]`. The same thing from the other side was
    seen in the rehearsal: a node with the first chain's library followed the
    second chain for 726 blocks, up to its first predicate spend `[E]`
    (`docs/testnet-run.md` 9.3). Not done there and still the owner's: naming
    `contractsFromHeight` on the testnet. Until it is named a box under a key
    cannot be spent there, since rule 312 is on from the first block (row 72),
    and the rehearsal's wallet had its second payment refused for exactly
    that `[E]` (9.5 there). The restart is the cheapest moment to name it.

    (vi) Answered on 2026-12-13 with "Happy to go with your recommendations",
    to a report that recommended naming it at height 1 at the restart. Built
    on `claude/testnet-public-line`: `testnet.conf` names
    `contractsFromHeight = 1` (row 77), so the second chain reads contract
    boxes, admits a key's own boxes and evaluates `SIGNED` facts from its first
    block. No code changed, and the genesis state is the one it was `[E]`. The
    configuration was rehearsed from genesis with it: a wallet's second
    payment went through, and the devnet's signed, ownership and escrow runs
    passed on it with the testnet's prefix (`docs/testnet-run.md` 9.7). The
    same answer covered fixing a header race the first rehearsal found, which
    is upstream's code and no part of this design; it was written on a branch
    of its own after this one, and both are merged into `main`
    (`DIVERGENCE.md` row 78).

    (vii) Answered on 2026-12-14 with "yes", to the question whether to fix
    the backend's proof decoder in a fork the project owns, pin zkFOL to it
    and move the testnet's verifier id, after a node had died of a real proof
    with one count changed. Built as `Modulus-zkFOL/zinc-plus`
    `claude/bound-proof-counts`, three commits on `55bf115`, pinned by zkFOL
    `claude/public-line` at `c3df89a`, and named in `testnet.conf` (row 79).
    The work found a second way in that the question did not name: the Merkle
    path walk of the Zip+ opening, which eight bytes of any real proof sent
    into a walk without end. It is one of the three commits, and so is a third
    path argued from the code, the witness length of a lookup group. No
    contract, rule or vector of this design changed: every honest proof is
    answered as before (`docs/verifier-boundary.md` 6.3).

## 16. Escrow

Phase 7. The second contract, and the first whose signatures mean something. It
is a rule and nothing else: no file under `src/main` changed, and there is no
new row in `DIVERGENCE.md`. What it needs of the node was built in phases 4 to
6: `SIGNEDBY` for keys a box names, `REGWORD` to hold where a payment goes
against a register, the height an output is dated at, and the id a payment
carries.

### 16.1 The rule in words

A box holds ERG a buyer has put aside for a seller. Its registers are its
terms, written by whoever creates it:

| Register | Holds | As |
|---|---|---|
| `R4` | the buyer's key | `Coll[Byte]` of 32, a key id (section 6.4) |
| `R5` | the seller's key | the same |
| `R6` | the arbiter's key | the same |
| `R7` | the timeout, a height | `Coll[Long]` of one |

A spend pays the box's whole value through output 0, which carries the box's
id, and is valid in one of three ways:

- **Release.** To the seller's key. Signed by the buyer or by the arbiter.
- **Refund.** To the buyer's key. Signed by the seller or by the arbiter.
- **Take back.** To the buyer's key. Signed by the buyer, in a transaction whose
  payment is dated at the timeout or later.

A signature chooses between the two payees and does nothing else. No set of
signers, all three together included, sends the money to a third key, pays less
than the whole, or pays without the id `[E]` (section 9.9). So the arbiter is
trusted to decide between the parties and cannot take the money, a buyer who
releases has paid the seller and nobody beside, and a seller who never answers
holds the money only until the timeout.

Who the three are is in the registers and not in the rule. Every escrow made
under this rule has the same commitment, so one address is all of them, and
what tells two apart is what their registers say.

### 16.2 The relation

As built in zkFOL's `Examples.EContract.escrow/0`, branch
`claude/contract-escrow`, with a comment added here to each clause:

```elixir
rel :escrow do
  escrow(sb, ss, sa, h, tm, v, av) do    # release
    av = v
    sb + sa > 0
  end

  escrow(sb, ss, sa, h, tm, v, av) do    # refund
    av = v
    ss + sa > 0
  end

  escrow(sb, ss, sa, h, tm, v, av) do    # take back
    av = v
    sb = 1
    h >= tm
  end
end
```

with sixteen equations appended to each clause, since the surface has no word
for two digests agreeing: output 0's script is the seller's key in the first
clause and the buyer's in the other two, and in all three the id output 0
carries is the box's own.

The facts the node fills the parameters with, after the presence:

| Parameter | Fact | What it is |
|---|---|---|
| `sb` | `SIGNEDBY self R4` | 1 if the buyer signed the transaction |
| `ss` | `SIGNEDBY self R5` | 1 if the seller did |
| `sa` | `SIGNEDBY self R6` | 1 if the arbiter did |
| `h` | `CREATION output 0` | the height the payment says it was made at |
| `tm` | `REGLONG self R7 [0]` | the timeout |
| `v` | `VALUE self` | what the box holds |
| `av` | `VALUE output 0` | what the payment holds |
| `b1..b8` | `REGWORD self R4` | the buyer's key id |
| `s1..s8` | `REGWORD self R5` | the seller's key id |
| `i1..i8` | `BOXID self` | the box's id |
| `a1..a8` | `SCRIPT output 0` | where the payment goes |
| `t1..t8` | `REGWORD output 0 R4` | the id the payment carries |

Forty-eight columns with the presence, a descriptor of 265 bytes, and three
signature slots in front of the proof, the buyer's, the seller's and the
arbiter's in that order. The arbiter is never paid, so its register is read
for its signature and not as words.

**Either of two is a sum.** A signature fact is 1 or 0 because the node writes
it and writes nothing else there (section 6.4), so `sb + sa > 0` is "the buyer
or the arbiter signed". The first shape tried had five clauses, one for each
pair of signer and payee, each requiring its fact to equal 1. Both were built
and measured `[E]`:

| | Rule | Proof, raw | Proof, deflated | Statement | Charge before signatures |
|---|---|---|---|---|---|
| five clauses | 10161 B | 42155 B | 6632 to 6640 B | 13233 B | 23848 |
| three clauses, as built | 6441 B | 62917 B | 6764 to 6772 B | 9513 B | 28109 |

Both rows are the same five settlements at made-up digests. At the facts of the
vectors the proofs of the rule as built deflate to 6830 to 6840 bytes.

The rule travels whole in every spend and is not compressed, so three clauses
make a transaction about 3.6 kB smaller. The charge goes the other way, since
it is taken on the proof's raw bytes (row 67), and that rate is not a
calibration of the work. Three clauses were kept: they are the three outcomes
of section 16.1 one for one, and the smaller transaction.

**The clock** is the one vesting uses (section 3.3): `h` is the height output 0
is dated at, and Ergo does not accept an output dated past the block it is in
`[E]`. So `h >= tm` holds only in a block at or past the timeout.

**On the public line** the relation opens with `rel do` and is otherwise the
text above. The rule it compiles to is another one: 8569 bytes and 63 columns
where it had 6441 and 51, a statement of 11641 bytes, a proof of 59816 raw and
about 8940 deflated, charged 27865 before signatures `[E]` (section 11.1). The
commitment is `d576a0ff...` where it was `0d108676...`, so the escrow address
is another address on a chain that names the version 2 verifier.

### 16.3 Transaction shapes

**Fund.** Any transaction. One output: the value, proposition version 4 or 5
with the escrow commitment, and the four registers of section 16.1.

**Settle.**

| | Box | Must hold |
|---|---|---|
| an input | the escrow box | its proof field carries three slots and then the proof |
| other inputs | whatever pays the fee | |
| output 0 | the payment | the payee's pay-to-public-key script, exactly the box's value, `R4` = the id of the escrow box as `Coll[Byte]`; dated at the timeout or later if the buyer is taking it back |
| output 1.. | fee, change | unconstrained |

The rule pays the whole value through output 0, so the fee comes from another
input, as for vesting. Whoever signs can own that input: a wallet's signature
of the transaction for its own input is the signature the slot wants (section
6.4).

### 16.4 What a party checks, and what the rule does not do

- **The seller checks the box before delivering.** No rule sees its own box
  being made, so nothing holds a creator to honest terms. The seller reads the
  script, the value, that `R5` is the seller's own key id, that `R6` is an
  arbiter the seller accepts and is not the buyer's key, and that `R7` leaves
  time. A box whose `R4` and `R6` name one key is a box its buyer can take back
  at any time `[A]`.
- **A register that does not hold 32 bytes names nobody.** Nobody can sign for
  that party `[E]`. Its words read 0, so a payment to it would need a script
  whose hash is all zeros `[A]`. A box with no seller can only be refunded.
- **The payee need not be a key.** `R5` is compared with the hash of output 0's
  script, so 32 bytes that are the hash of any script make that script the
  payee of a release `[A]`. Such a seller cannot sign a refund, since no key has
  that id.
- **The timeout adds a way and removes none, while it is under `2^62`.** After
  it the buyer can still release and the arbiter can still decide. A seller who
  has delivered and is not paid needs the arbiter before the timeout.
- **A timeout of `2^62` or more locks the box for everyone who has only the
  compiler as it is.** Corrected in phase P: this section said the timeout takes
  nothing away, and for such a box that was wrong. The timeout's column is in
  the statement of every settlement, read by the clause or not, and the
  compiler writes no statement with a cell that wide (section 3.2). All five
  settlements are refused by that value, the arbiter's among them `[E]`. Before
  phase P the compiler returned a spend for each, and no node accepts one of
  those `[E]`. The money is not burnt. A prover that takes the trace at i64
  opens the box: shown for a release and for a take-back, with the register at
  `2^62` and at `2^63 - 1` `[E]`. Nobody holding only the released compiler can
  do that. A negative `R7` reads as 0, a timeout already past `[S]`. So the
  seller's check of `R7` has a ceiling as well as a floor: a height the chain
  will reach, and in any case under `2^62`.
- **One escrow to a transaction.** Each reads output 0 as its own payment, and
  a payment carries one id `[E]`.
- **Tokens in the box are not protected**, as for vesting: whoever signs a
  settlement sends them where the transaction says.
- **A signature covers the whole transaction.** A seller who signs a
  transaction somebody else built, to spend a box of the seller's own in it,
  has signed a refund if the escrow is among its inputs and output 0 pays the
  buyer `[A]`. That is section 6.4's warning with a price on it: a party to an
  escrow reads every input and output of what it signs.
- **No wallet builds these.** The node's wallet does not know the shape. On the
  devnet the transactions were built by `devnet/ModulusTx.scala` and signed
  from keys it made.
- No expiry: nothing here needs an upper bound on height.
