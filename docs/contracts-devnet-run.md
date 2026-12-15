# Contracts on a devnet: vesting, end to end

Phase 5 of `docs/contracts-design.md`. A vesting box was funded on a three node
devnet, paid its beneficiary twice by continuing and once by closing, and
refused every transaction its rule must not allow. The run also found a defect
that is not in the contract code and that stops a chain: section 9.

Run on 2026-12-11. Everything in sections 4 to 9 is `[E]`, from one execution of
`devnet/vesting-e2e.sh` whose whole output is
`docs/devnet-evidence/contracts-vesting-run.txt`. Where a line here is read from
source or argued, it says so.

## 1. Result

- **The rule held, both ways.** Box A, 2.3 ERG, paid 1 ERG, then 1 ERG, then its
  last 0.3 ERG, each to the beneficiary's script and tagged with the id of the
  box it came from. The beneficiary's wallet holds the three boxes.
- **Fifteen transactions were refused while their box was unspent.** Twelve
  are ones the rule must never allow, and each was refused twice over: the
  compiler has no proof to give at that transaction's facts, and the node
  refuses the transaction when it carries the proof of the one the rule does
  allow. Early, over the cap, under it, to another script, short remainder,
  closed when it must continue, continued when it must close, two identical
  boxes sharing one payment. Two are the right transaction sent before its
  height, refused by Ergo's rule on creation heights and accepted unchanged
  when the height came. One is the right transaction with another spend's
  proof.
- **The height gate.** With `contractsFromHeight = 800`, nodes 1 and 2 refused
  the first spend below the height, node 1 refused it 38 more times as the
  height came and admitted the same transaction when its best block was 799. It
  is in block 801.
- **A node that did not build the blocks agreed.** Node 2 took every block and
  holds every box the spends made. Two of the spends were sent to node 2, which
  does not mine, and reached the miner from there.
- **A node not told the height split off**, as row 69 of `DIVERGENCE.md` says it
  must: node 3 stopped at block 800 and refused block 801.
- **Version 5 works for one block and then the chain stops.** A spend with its
  113065 byte proof beside the transaction was admitted, relayed, mined in
  block 1057 and accepted by node 2. Node 1 built no block after it. The cause
  is in how any header that commits to a proofs section is handed to a script
  context, it is on `main`, and version 2 reaches it the same way. A one line
  fix is on a branch of its own. Section 9.

81 checks, 80 as expected. The one that was not is the last: the chain going on
after block 1057.

## 2. What ran

| | |
|---|---|
| Machine | Intel Xeon @ 2.30GHz, 4 cores, 15 GiB, Linux 6.18.44, a shared container |
| Node | this branch, `claude/contracts-phase-5`. The jar is `modulus-node-0.0.0-601-ef953074-20261211-1824-SNAPSHOT.jar`, sha256 `60265c2b047a7d61...`, built by `sbt "++2.12.20" assembly` at `ef95307`, the tip of `claude/contracts-from-height`. Phase 5 changes no file under any `src/` |
| JVM | OpenJDK 1.8.0_514, `-Xmx2G` a node |
| Compiler | `Modulus-zkFOL/zkFOL` branch `claude/contract-spend` at `2b77026`, Elixir 1.18.4 on OTP 25 |
| Verifier | `libzkfol_zinc_plus.so` built from that tree with rustc 1.91.0, release, sha256 `a26cc68d668501b7...`. It registers as `zkfol-native:zkfol-statement-v1/zinc-plus-66776a3`, and the chain names that id: this run does not use `unchecked` |
| Network | three nodes on loopback from `devnet/`. Node 1 mines. Nodes 1 and 2 have `contractsFromHeight = 800`. Node 3 has no such line |

Rule 312 is off on the devnet, so a box anyone may spend pays each fee. The
vesting rule gives its own box's whole value to the outputs it names.

## 3. Running it

```sh
. ./env8.sh
sbt -batch "++2.12.20" assembly
JAR=$(ls -t target/scala-2.12/modulus-node-*.jar | head -1)
BASE=/home/user/devnet
ZKFOL=/home/user/zkfol            # a checkout of claude/contract-spend, compiled under MIX_ENV=test
LIB=$ZKFOL/native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so

VERIFIER_ID="zkfol-native:zkfol-statement-v1/zinc-plus-66776a3" CONTRACTS_FROM=800 \
  bash devnet/make-configs.sh $BASE
# one at a time: two nodes started in the same instant can leave one without its network config
for N in 1 2 3; do ZKFOL_LIBRARY=$LIB bash devnet/start-node.sh $N $BASE; sleep 3; done
curl -sS -X POST http://127.0.0.1:9052/wallet/init \
  -H "Content-Type: application/json" -H "api_key: hello" \
  -d '{"pass":"modulus-devnet","mnemonicPass":""}'

# the tool, against the jar (scalac 2.12.20 and its two libraries from the sbt cache)
mkdir -p $BASE/tool
java -cp "$SCALAC:$SCALALIB:$SCALAREFL" scala.tools.nsc.Main -classpath "$JAR" -d $BASE/tool \
  devnet/ModulusTx.scala

# once node 1's wallet holds a matured reward, which is at height 721
ZKFOL=$ZKFOL bash devnet/vesting-e2e.sh $BASE
```

The script must start early enough to try the first spend below the height the
configs name: before about 780 here. Started later it skips the gate and says
so. It prints one `CHECK` line for each expectation and exits with the number
that did not match.

Three pieces do the work, and none of them is in the node:

- `devnet/vesting.exs` is the compiler's half. Given the cap, floor, period and
  the beneficiary's script hash it writes the rule, the descriptor and the
  commitment. Given a transaction's facts as well it writes the proof, or says
  that nothing derives and exits 1.
- `devnet/ModulusTx.scala`, command `vest`, is the transaction's half. It
  builds the transaction of section 8.3 of the design, with overrides for the
  wrong ones, and prints either the transaction or the facts the node will
  derive for it. It gets those facts from the node's own `ContextFacts`, so the
  proof is made at exactly what a node will compute.
- `devnet/vesting-e2e.sh` drives both and asks the nodes.

## 4. The contract and its boxes

Cap 1 ERG a period, floor 0.01 ERG, period 150 blocks. The beneficiary is the
first address of node 1's wallet, by the hash of its script:
`28a6876f...793101c2`.

| | |
|---|---|
| Rule | 6345 bytes |
| Descriptor | 293 bytes, 55 facts |
| Commitment | `85d7908f05b317bbd77134cdc1ece38a7f444bf5e66547905fb373cfcbe018f8` |
| Address, version 4 | `8gc39XQaE4Wz8iRnm3K2CxS65TFqZDWrUmBonJHkP7Ub89rPeWeDGfkr` |
| Address, version 5 | `8gc39XSWyEkSAZrTzB8bus1i5QaSL8dUCQtef5vpVMdH29WQ31HEARmy` |

One wallet payment at height 726 made every box, each vesting box with
`R4 = Coll[Long](726)`:

| Box | Value | Proposition | For |
|---|---|---|---|
| A `d7773a72...` | 2.3 ERG | version 4 | the three payments |
| B1 `b2f4fa93...`, B2 `e070f4fb...` | 1.5 ERG each | version 4 | two identical boxes in one transaction |
| C `597e5aeb...` | 1.2 ERG | version 5 | the proof beside the transaction |
| six boxes | 0.05 ERG each | anyone may spend | fees |

## 5. The height gate

The first spend of A was built at height 729 with a real proof and sent at once.

```
node 1 is at 729, below 800: a contract box is not read as one yet
CHECK ok    below the height, node 2 refuses it: 400
      node said: ... #0 => Failure(sigma.exceptions.InterpreterException: Script has not been recognized due to Validation
CHECK ok    below the height, node 1 refuses it: 400
```

That is the answer a node gives to a proposition it does not know, which is what
row 69 says a contract box is below the height. The same transaction was then
sent again and again from height 792. A transaction is validated for the next
block, so it should be refused while the best block is below 799:

```
  refused 2 times with node 1's best block between 792 and 792
  ...
  refused 1 times with node 1's best block between 797 and 798
  refused 1 times with node 1's best block between 798 and 798
  admitted with node 1's best block between 799 and 799
first: in block 801
```

The height was read before and after each attempt, because a block can arrive
during one. No refusal began at 799 or later, and the admission ended at 799.
The miner had its candidate for block 800 before the transaction arrived, so
the spend is in 801.

## 6. The payments

| Spend | Box, branch | Block | Transaction | Proof, raw | In the input | Proved in | Sent to |
|---|---|---|---|---|---|---|---|
| first | A, continue | 801 | 21655 B | 113033 B | 14681 B deflated | 6.9 ms | node 1 |
| twin | B1, continue | 832 | 21848 B | 113033 B | 14874 B deflated | 12.1 ms | node 2 |
| second | A, continue | 895 | 21047 B | 112873 B | 14073 B deflated | 10.2 ms | node 1 |
| last | A, close | 1038 | 20627 B | 112873 B | 13702 B deflated | 8.1 ms | node 1 |
| fifth | C, continue | 1057 | 7004 B | 113065 B | 32 B, its digest | 9.1 ms | node 2 |

After each: the spent box is gone from node 2 and the box the spend made is
there. The remainder of each continue is under the same proposition, holds
exactly the old value less the cap, and carries the old height plus 150. Each
payment's `R4` is the id of the box it came from.

```
in the beneficiary's wallet, first  payment: 1000000000 nanoERG, from box d7773a72...cdc78d5f
in the beneficiary's wallet, second payment: 1000000000 nanoERG, from box 7a9e819c...b5c5de38
in the beneficiary's wallet, last   payment: 300000000 nanoERG, from box b1a0bdff...345952c1
```

The first of those ids is A, the second is A after its first payment and the
third is A after its second. The three payments are under one script, whose
Blake2b256 is the hash in the rule, and they sum to the 2.3 ERG A was funded
with.

"Proved in" is the compiler's own timer around the prover, single runs. It is
not the time to produce a spend, which is two JVM starts and one BEAM start
around it: about four seconds here. That figure is the sum of its parts, each
timed alone on the development devnet.

## 7. The refusals

Each row is a transaction built by `ModulusTx vest` with one thing wrong. Two
questions were asked of each. The compiler, at the facts a node would derive
for that transaction: is there a proof? And node 1, of the transaction carrying
the proof of the right one: is it valid?

| Box | What is wrong | Compiler | Node 1 |
|---|---|---|---|
| A, second payment | sent 59 blocks early, with the height it becomes valid at | (a proof exists) | 400, Ergo's own rule: `creationHeight not exceeding block height. 876 <= 817 is not true` |
| A, second payment | early, with the current height | no derivation | 400 |
| A, second payment | pays the cap plus one nanoERG | no derivation | 400 |
| A, second payment | pays the cap less one nanoERG | no derivation | 400 |
| A, second payment | pays another script | no derivation | 400 |
| A, second payment | remainder 0.001 ERG short | no derivation | 400 |
| A, second payment | closes a box that must continue | no derivation | 400 |
| A, second payment | the right transaction, with the first payment's proof | (not asked) | 400 |
| A, last payment | sent 121 blocks early, with the height it becomes valid at | (a proof exists) | 400, Ergo's own rule |
| A, last payment | early, with the current height | no derivation | 400 |
| A, last payment | pays another script | no derivation | 400 |
| A, last payment | pays 0.001 ERG less than the box holds | no derivation | 400 |
| A, last payment | continues a box that must close | no derivation | 400 |
| B1 and B2 | one transaction, one payment output between them | none for B2 | 400, on input 1 |
| C, version 5 | pays another script | no derivation | 400 |

Except where Ergo's own rule answered, the node's words were
`Scripts of all transaction inputs should pass verification. <id>: #0 => Success((false,40686))`:
the verifier was asked and said no, and the spend was charged. 40686 is
`10000 + ceil(112873 / 4) + ceil(9865 / 4)`, the base cost, the inflated proof
and the 9865 byte statement the node assembled, which is what
`ModulusInterpreter.contractVerificationCost` says. The other two figures seen,
40726 and 40734, are the same sum for proofs of 113033 and 113065 bytes.

Two rows are the time lock seen from both sides. The rule compares the box's
height with the creation height of output 0, and Ergo refuses an output dated
after its block. So a spender who dates the output honestly has no proof, and
one who dates it late has a proof and a transaction no block accepts until
then. Both transactions that were refused for their date were kept and sent
again, unchanged, when the height came: they are the second and the last
payment of section 6.

The two identical boxes: B1's facts are the same whether B2 is beside it or
not, so one proof serves B1 in both transactions. B2 beside B1 has no proof,
because output 1 is tagged with B1's id. Node 1 refused the
pair on input 1. B1 alone, with that same proof, was then accepted, and B2 was
still unspent at the end.

After each group of refusals the box they were aimed at was still in the UTXO
set, so none of the 400s is a missing input.

## 8. The three nodes

```
node1: full height 1049 headers 1049 best full block 6008d2369cc69ef2
node2: full height 1040 headers 1040 best full block d909477d4593b4b0
node3: full height 800 headers 800 best full block 793e7e043cc51d7b
CHECK ok    node 2 has node 1's block at 801: 82aac633...
CHECK ok    node 2 has node 1's block at 1038: b26ae167...
CHECK ok    node 3, never told the height, stops below the first contract spend: 800
```

Node 2 runs about ten blocks behind node 1 throughout, at a little over one
block a second. Node 3 has the same jar and the same verifier and was not told
the height. Its log for block 801:

```
Error while applying full block with header 82aac633... reason: ... Scripts of all transaction
inputs should pass verification. 96ae16f5...: #0 => Failure(sigma.exceptions.InterpreterException:
Script has not been recognized due to ValidationException, and it cannot be accepted as soft-fork.)
```

That is a fork at the first contract spend, between nodes that disagree about
the height. Every node of a chain has to be given the same one.

## 9. Version 5, and the block after it

What worked. C's spend named its proof by digest and carried the proof beside
the transaction, 113065 bytes to the transaction's 7004. It was sent to node 2
through `POST /transactions/withProofs`. Node 2 passed it to node 1 with its
proof, node 1 mined it in block 1057 with a proofs section, and node 2 took the
block: C is gone there and the remainder is held, under the same version 5
proposition.

What did not. Node 1 never built block 1058:

```
CandidateGenerator$ - Not included transaction ea4b3a86... due to requirement failed:
  preHeader.parentId should be id of the best header
  at org.ergoplatform.ErgoLikeContext.<init>(ErgoLikeContext.scala:89)
  at org.ergoplatform.nodeView.ErgoContext.<init>(ErgoContext.scala:28)
  at org.ergoplatform.modifiers.mempool.ErgoTransaction.verifyInput(ErgoTransaction.scala:137)
CandidateGenerator - Candidate generation failed
  Proofs for 0 txs cannot be generated : emissionTxs: 1, priorityTxs: 0, poolTxs: 0
```

The transaction it could not include is its own emission transaction. Sixty
seconds later all three nodes were where they had been
(`docs/devnet-evidence/contracts-proofs-header-stall.txt`), and an ordinary
payment from node 1's wallet was refused with the same sentence (the last lines
of the run's output).

**Cause.** A block with a proofs section commits to it in its header's
`unparsedBytes`, 33 bytes (`DIVERGENCE.md` row 16). `Header.toSigma`, which
turns a header into the one a script context holds, passes
`unparsedBytes = Colls.emptyColl[Byte]`. sigma computes a header's id from its
bytes, so the header has another id in the context than on the chain:

```
height 1056 unparsedBytes 0 bytes
  header id        1b87e30b...   script context's 1b87e30b...   same: true
height 1057 unparsedBytes 33 bytes
  header id        73bfe53e...   script context's c690567b...   same: false
```

`ErgoLikeContext` requires the newest header's id to be the parent the next
block names. It is not, the constructor throws, and it is constructed for every
input of every transaction (`docs/probes/contracts/HeaderId.scala` prints the
two ids for any header a node serves).

**Scope.** `[S]` unless marked.

- It is not in the contract code. `Header.toSigma` is upstream's line, there
  since before the fork, harmless on Ergo because Ergo never writes unparsed
  bytes. Modulus began writing them with the proofs section.
- It is on `main`, and version 2 reaches it the same way: a version 2 spend
  puts the same 33 bytes in the same header, and the conversion is the same
  line there. Not executed on `main`. `docs/testnet-run.md` section 8.7 records
  a version 2 spend in block 995 of a testnet in September and a fresh node
  syncing "all 996 blocks". Whether a block was mined after 995 that record
  does not say, and this run says none could be on the code as it is now.
- Every node is affected. The constructor that throws is in
  `ErgoTransaction.verifyInput`, which block application runs as the miner
  does. No validating node was seen to refuse a block for it here, because
  there was no next block to offer one.
- The context has a second requirement, that each older header is the parent of
  the one before it. With the conversion as it is that one fails as well, for
  as long as the header is among the last ten `[E]`, in a unit test on the
  branch below.
- Versions 1, 3 and 4 put no proofs section in a block and are untouched: the
  chain here went on for 256 blocks after the first version 4 spend.

**Not fixed in phase 5.** It is recorded as row 70 of `DIVERGENCE.md`. The fix
is to pass the header's own bytes, one line. It changes what a script context
holds, so it is not folded into phase 5: it is on a branch of its own,
`claude/header-proofs-id`, for the owner to take or leave. This copy of the
document is on that branch, and section 12 is what was run there.

## 10. Measured

All on the machine of section 2, single runs, in a container shared with three
JVMs. Order of magnitude only for the times.

| | |
|---|---|
| Rule, descriptor, assembled statement | 6345 B, 293 B, 9865 B |
| Proof as the prover writes it | 112873 to 113065 B over five spends |
| The same under raw DEFLATE, as a version 4 input carries it | 13702 to 14874 B |
| Transaction, version 4 | 20627 to 21848 B |
| Transaction, version 5 | 7004 B, with the proof beside it |
| Prover, by its own timer | 6.9 to 12.1 ms |
| Cost charged for a contract spend | 40686 to 40734, by the formula of row 67 |
| Chain | 1057 blocks in 16 minutes 19 seconds |

Not measured: how long a node takes to verify one of these spends. The compiler
reported 2.0 to 2.3 ms for its own verifier in phase 4. Nothing here timed the
node's.

## 11. What this run does not show

- **A second block with a proofs section, on the tree of phase 5.** One was
  mined and the chain stopped. With the fix a second was mined and the chain
  went on (section 12). Beyond those two blocks version 5 is unseen.
- **A node built from `main` beside these.** Node 3 is this jar without the
  setting. Row 69's claim about a node without the code rests on the unit tests
  and on node 3 behaving as that claim predicts. No such node was run.
- **Fees under rule 312.** The devnet has it off. On the testnet a contract
  spend's fee has to come from a predicate box or, after phase 6 (a), from a
  wallet box. No such spend has been built.
- **Storage rent**, which needs four years of blocks, and **tokens**, which the
  rule does not protect.
- **A wallet.** Nothing in the node's wallet knows a vesting box. The spends
  were built by a tool, and anyone can build them, which is the rule's design:
  nobody signs.
- **Adversarial proofs.** Every refused transaction carried an honest proof of
  another statement. What a crafted proof can do to the verifier is still open
  (`docs/verifier-boundary.md`), and the backend does not claim soundness
  against a malicious prover.
- **The test suites.** Not rerun in this phase: nothing under `src/` changed
  since the run recorded with row 69.

Three devnets were run to get here, and the first two are not evidence. The
first was for building the script, and found the stopped chain. The second ran
the whole script once: its checks came out as they do here, but node 2's
refusal below the height was for an input it had not yet received, since it
runs behind node 1. The script now waits until node 2 holds the box before
asking, and the third run, with that script unchanged from start to end, is the
one recorded.

## 12. The stopped chain, restarted with the fix

On branch `claude/header-proofs-id` only. `[E]` throughout: the output of
`docs/probes/contracts/restart-after-proofs-block.sh` and a step done by hand
after it, both in `docs/devnet-evidence/contracts-header-fix-restart.txt`.

The devnet of this document was left as it stopped, at block 1057, with its
nodes down. Two jars: the one the run used, built at `ef95307`, and one built
by `sbt "++2.12.20" assembly` at `8b817af`, the commit that changes
`Header.toSigma` (`DIVERGENCE.md` row 71). The same machine, JVM, compiler and
verifier library as section 2.

| Step | Seen |
|---|---|
| Node 1 restarted on the fixed jar | builds block 1058 and goes on |
| Node 2 restarted on the unfixed jar, beside it | stays at 1057 and refuses block 1058 |
| Node 2 emptied and restarted on the fixed jar | syncs from nothing through 1057 and past it, and has node 1's blocks at 1057 and 1058 |
| The remainder of C closed, proof beside the transaction, sent to node 2 | mined in block 1134 with a second proofs section; node 2 took it; the payment holds the box's 0.2 ERG and its tag |
| After that block | the chain goes on: node 1 at 1160 and node 2 at 1144 when read |
| The headers of 1057 and 1134 through `Header.toSigma` | their own ids on the fixed jar, other ids on the unfixed one |
| An ordinary payment from node 1's wallet | a transaction id, where the stopped chain gave a refusal |
| By hand: node 3 emptied, told the height, started on the unfixed jar | syncs from nothing to 1057 and stops there while nodes 1 and 2 pass 1250 |

16 checks, 16 as expected.

The two rows on the unfixed jar are what section 9 could only read from source:
a node that validates and does not mine is stopped by the same line. Node 3's
log for block 1058:

```
Error while applying full block with header d988034e..., reason:
org.ergoplatform.validation.MalformedModifierError: Missed data boxes: requirement failed:
preHeader.parentId should be id of the best header
```

The words "Missed data boxes" are the label of the step the exception surfaced
in. The requirement is the one that stopped the miner.

So the fix is also a fork, in one place: the block after one with a proofs
section. A node without it cannot follow a chain past that block. On a network
that has never mined a referenced proof, nodes with and without it agree about
every block.

What this does not show: a chain that carries proofs sections for long, more
than two of them, or two in neighbouring blocks; a reorganisation across one;
and the fix on any network but this devnet. The spec on the branch,
`ProofsHeaderContextSpec`, covers the block after and the block after that.

## 13. A box somebody owns, with rule 312 on

Phase 6 (a), on branch `claude/contracts-phase-6a`. `[E]` throughout: one run of
`devnet/ownership-e2e.sh`, whose output is
`docs/devnet-evidence/contracts-ownership-run.txt`.

Every run above had rule 312 off, as a devnet always had, and paid its fees
from boxes anyone could spend. This one has the testnet's setting: rule 312 on
from height 1 on every node (`PREDICATE_ONLY_FROM=1` to `make-configs.sh`), with
`contractsFromHeight = 800` on nodes 1 and 2 and no such line on node 3. The
jar is `modulus-node-0.0.0-608-8416ab6b-SNAPSHOT.jar`, sha256
`ac6a4cf89d94a4ea...`, built at `8416ab6`, the commit that lets rule 312 admit
a public key (`DIVERGENCE.md` row 72). Machine, JVM, compiler and verifier
library as in section 2.

| Step | Seen |
|---|---|
| One wallet payment at height 726, from the miner's reward | admitted below the height, because the reward's proposition is the protocol's own. It made X, 1 ERG under the wallet's key; a vesting box of 1.3 ERG; and two boxes under a key made for the run |
| The wallet signs a spend of X; sent at height 730 | refused by node 1 and by node 2: `#0 is locked by ErgoScript` |
| The same transaction, sent again and again as the height comes | refused 75 more times, the last with node 1's best block at 798; admitted at 799; in block 801 |
| A vesting payment with its fee input unsigned, then signed by another key | refused both times: `#1 => Success((false,403))`, which is the script check answering after the rule let the input through |
| The same payment with the fee input signed by its key, sent to node 2 | in block 815. Remainder 0.3 ERG. Payment 1 ERG, tagged, under the beneficiary's key. Change back under the fee key |
| The beneficiary's wallet spends that payment | in block 821 |
| Node 2 | has node 1's blocks at 801 and 821 |
| Node 3, rule on, not told the height | stops at 800 and refuses block 801: `#0 is locked by ErgoScript` |

34 checks, 34 as expected.

Three things this adds to the sections above.

- **Where a contract spend's fee comes from on a predicate-only chain.** From a
  box under a key, signed by `ModulusTx vest ... key=`. The signature is over
  the transaction with the vesting rule and descriptor in it, 21911 bytes here,
  so the fee payer signs for that spend and no other.
- **What a contract pays can be spent again.** Before row 72 a payment to a
  key was a box nobody could spend on such a chain. Here its owner spent it.
- **The same height gates both.** Below 800 the wallet's box was ErgoScript to
  nodes that had the code; from 800 it was a key. Node 3 shows what a node
  that disagrees about the height does.

What it does not show. The wallet does not know rule 312: the run funded from
the miner's reward so that the wallet would not reach for change it could not
yet spend. No testnet run. One vesting payment, with the refusals of section 7
not repeated here.

Two devnets were run for this section and the first is not evidence. On it the
script asked the wallet for a transaction with no fee: the rule admitted that
transaction at the height, and the node's mempool then declined it for the
fee, so the height was crossed with nothing to show for it. The rest of the
script was tried on that devnet after the height and worked. The second run,
with the script unchanged from start to end, is the one recorded.

## 14. A box only its key moves

Phase 6 (b), on branch `claude/contracts-phase-6b`. `[E]` throughout: one run of
`devnet/signed-e2e.sh`, whose output is
`docs/devnet-evidence/contracts-signed-run.txt`.

Rule 312 on from height 1 and contracts read from height 1 on all three nodes
(`PREDICATE_ONLY_FROM=1 CONTRACTS_FROM=1 CONTRACTS_NODES="1 2 3"`), so all three
nodes agree about the height and none is left out to fork. The jar is
`modulus-node-0.0.0-611-c70d4b7b-20261212-0043-SNAPSHOT.jar`, sha256
`44556205698a0a9b...`, built at `c70d4b7`, the commit that adds the `SIGNED`
fact (`DIVERGENCE.md` row 73). The compiler is zkFOL `claude/contract-signed` at
`de5b78a`. Machine, JVM and verifier library as in section 2.

The contract is `devnet/owned.exs`: the box's whole value to output 0, and the
signature of one key. Rule 321 bytes, descriptor 48, proof 1268. The key was
made for the run, and the descriptor names it by the 32 bytes
`ModulusTx scripthash` prints for its address. Two boxes of 1 ERG were locked
to it, one of version 4 and one of version 5, and each fee came from a box
under another key.

| The spend of the version 4 box | Compiler | Node 1 |
|---|---|---|
| unsigned, carrying the signed spend's proof | no derivation at its facts | 400, `Success((false,10462))`: the verifier was asked and said no |
| signed by another key | the facts are the signed spend's, since they do not say who | 400, `Success((false,10000))`: refused before the proof was looked at |
| signed by its key, the signature made for another transaction | (the same facts) | 400, `Success((false,10000))` |
| signed by its key, one nanoERG short of the whole value | no derivation | 400, `Success((false,10865))` |
| signed by its key | proved in 1.3 ms | admitted by node 2, in block 851; nodes 2 and 3 hold the box it made |

| The spend of the version 5 box | Node |
|---|---|
| unsigned | 400, `Success((false,10462))` |
| signed by another key | 400 |
| signed by its key: the input is a 32 byte digest, and 1358 bytes travel beside the transaction, a slot of 90 and the proof | admitted by node 2, in block 861; nodes 2 and 3 hold the box it made; node 1 went on building blocks |

27 checks, 27 as expected.

What the costs say. 10462 is the charge for this contract's proof and
statement, `10000 + ceil(1268 / 4) + ceil(577 / 4)`. 10000 alone is a spend
refused before that work: a slot that said signed and was not. 10865 is 10462
and 403, which is what sigma charged to check the one signature.

The signed transaction is 1116 bytes. The spend that was signed and one
nanoERG short is the one that shows both halves at once: the signature was
good, so the node went on to the proof, and the proof was for another
statement.

What it does not show. A rule with a clause that needs no signature, spent
down that clause with a real proof: the escrow of phase 7 is the first. A key
named by a register, which the unit tests cover with the compiler's real proof
and this run does not. A wallet: the signatures were made by the devnet tool
from a secret it generated, and the node's wallet has no way to be asked for
one except by signing an input of its own in the same transaction.

Two runs on this devnet, and the first is not evidence: one check asked node 3
for a box before node 3 had the block. The script was made to wait and run
again from the start, on the same chain, and that run is the one recorded.

## 15. An escrow

Phase 7, on branch `claude/contracts-phase-7`. `[E]` throughout: one run of
`devnet/escrow-e2e.sh`, whose output is
`docs/devnet-evidence/contracts-escrow-run.txt`.

Rule 312 on from height 1 and contracts read from height 1 on all three nodes,
as in section 14. The jar is the one of section 14,
`modulus-node-0.0.0-611-c70d4b7b-20261212-0043-SNAPSHOT.jar`, sha256
`44556205698a0a9b...`, built at `c70d4b7`. Phase 7 changes nothing under
`src/main`: `git diff c70d4b7` over the four `src/main` trees was empty at the
commit this was run on. The compiler is zkFOL `claude/contract-escrow` at
`06663fe`. Machine, JVM and verifier library as in section 2.

The contract is `devnet/escrow.exs`, the rule of section 16 of the design: rule
6441 bytes, descriptor 265, proof 62917. It takes no parameter, so its
commitment, `0d108676...`, is the one the unit tests' vectors carry. A buyer, a
seller, an arbiter and a stranger were made for the run, each a key the tool
generated. One wallet payment locked five boxes of 1.0 to 1.4 ERG, every one
naming the three by key id in `R4` to `R6`: four of version 4 and one of
version 5. One of the four, E4, was given a timeout 240 blocks ahead, at height
1268, and the rest a timeout far off. Each fee came from a box under a fifth
key.

| A settlement of E1, 1 ERG | Compiler | Node 1 |
|---|---|---|
| nobody signs | no derivation at its facts | 400, `Success((false,28109))` |
| the seller signs a release to the seller | no derivation | 400, `(false,28512)` |
| the buyer signs a payment to a key the box does not name | no derivation | 400, `(false,28512)` |
| all three sign a payment to that key | no derivation | 400, `(false,29318)` |
| the buyer signs a release one nanoERG short | no derivation | 400, `(false,28512)` |
| the buyer signs a release that carries no id | no derivation | 400, `(false,28512)` |
| the buyer signs a release that carries another box's id | no derivation | 400, `(false,28512)` |
| the buyer signs a payment to the buyer, long before the timeout | no derivation | 400, `(false,28512)` |
| a stranger's signature in the buyer's slot | the facts are the buyer's release, since they do not say who | 400, `(false,10000)` |
| the buyer's signature in the arbiter's slot | proved: those facts say the arbiter signed | 400 carrying that proof, `(false,10000)` |
| the buyer's signature of another transaction | (the release's facts) | 400, `(false,10000)` |

After all of them E1 was still unspent.

| Settled | Signed by | Paid to | Block | Transaction |
|---|---|---|---|---|
| E1, 1.0 ERG | the buyer | the seller | 1103 | 14011 bytes |
| E2, 1.1 ERG | the arbiter | the seller | 1117 | 14015 bytes |
| E3, 1.2 ERG | the seller | the buyer | 1136 | 14005 bytes |
| E5, 1.4 ERG, version 5 | the arbiter | the buyer | 1152 | 7109 bytes, and 63009 beside it |
| E4, 1.3 ERG, timeout 1268 | the buyer | the buyer | 1278 | 14005 bytes |

Each was sent to node 2, which does not mine, and mined by node 1. Each payment
was then read back from node 1: it holds the box's whole value, its script is
the payee's public key, and its `R4` is the id of the escrow box.

**The timeout.** E4's take-back was built once, at height 1034, dated at 1268.
Node 1 refused it: `Transaction outputs should have creationHeight not
exceeding block height. 1268 <= 1048 is not true`. The same take-back dated
1034 has no derivation, and node 1 refused it for its proof, `(false,28512)`.
When node 2 had reached 1268 the first transaction was sent again, byte for
byte, admitted, and mined in block 1278.

**Version 5.** The input is a 32 byte digest, and 63009 bytes travel beside the
transaction: two empty slots, one of 90 bytes, and the proof. Unsigned it was
refused, `(false,28109)`. Signed by the arbiter it was mined in block 1152,
nodes 2 and 3 hold its payment, and node 1 went on building blocks.

Nodes 2 and 3 have node 1's blocks at all five heights. 76 checks, 76 as
expected.

What the costs say. 28109 is this contract's proof and statement,
`10000 + ceil(62917 / 4) + ceil(9513 / 4)`. 28512 is that and one signature at
403, and 29318 that and three. 10000 alone is a spend refused before any of that
work, for a slot that was not its party's signature of the transaction.

What it adds to section 14. Keys named by a box's registers. Three slots, of
which an accepted spend leaves two empty. A rule with more than one way to be
signed for, and one signer, the arbiter, who settles either way.

What it does not show. Two escrows behind one payment, which the unit tests
refuse with the real proofs and this run does not try. The block of the timeout
itself: the take-back was sent after node 2 was past it, and the unit tests
hold the boundary to the block. A wallet: the keys and the signatures were the
tool's. A reorganisation.

Two runs on this devnet, and the first is not evidence. 68 of its 73 checks
matched, and the five that did not were one event: the script waited for node 1
to reach the timeout and then sent the take-back to node 2, which was six
blocks behind and refused it, correctly, as dated past its next block. The
script was made to wait for the node it sends to and run again from the start,
with new keys and new boxes on the same chain. That run is the one recorded.

## 16. The four runs again, on the public compiler line

Phase P, on branch `claude/contracts-public-line`. `[E]` throughout: one run
each of the four scripts of sections 3, 13, 14 and 15, unchanged but for
`devnet/owned.exs` (below), on three fresh chains. Their outputs are
`docs/devnet-evidence/public-line-vesting-run.txt`,
`public-line-ownership-run.txt`, `public-line-signed-run.txt` and
`public-line-escrow-run.txt`.

| | |
|---|---|
| Machine | as section 2 |
| Node | the jar is `modulus-node-0.0.0-619-85e362bf-SNAPSHOT.jar`, sha256 `39232b2da460d756...`, built by `sbt "++2.12.20" assembly` at `85e362b`, the commit that moves this tree's vectors to the public line. The commit before it, `f0061f9`, is the one that changes what the node reads (`DIVERGENCE.md` row 74). Later commits of the branch change no file under any `src/` |
| JVM | OpenJDK 1.8.0_514, `-Xmx2G` a node |
| Compiler | `Modulus-zkFOL/zkFOL` branch `claude/public-line` at `38cca7b`, which is zkFOL 0.7.0 with the testnet line's node-facing pieces and the contract work carried onto it. Elixir 1.18.4 on OTP 25 |
| Verifier | `libzkfol_zinc_plus.so` built from that commit with rustc 1.91.0, release, sha256 `68a9d699fadf9aca...`. It registers as `zkfol-native:zkfol-statement-v2/zinc-plus-55bf115`, and every chain here names that id. Each node logged that the registered verifier matches `chainSettings.predicateVerifierId`. The compiler that made the proofs ran from a second checkout of the same commit, whose own build of the library has another sha256, as `bin/build-verifier.sh` says two builds do |

What is different from the runs above is the line and nothing else: the rule
bytes, and so every commitment and address, the sizes, and the charges. Every
check is the check it was.

### 16.1 Vesting

Rule 312 off, `contractsFromHeight = 800` on nodes 1 and 2 and no such line on
node 3, as in section 2. The contract is the one of section 4 for a
beneficiary made for the run: rule 10585 bytes where it was 6345, descriptor
293 as before, commitment `01926154...`.

| Step | Seen |
|---|---|
| the first payment below height 800 | refused by nodes 1 and 2, twenty-one times over the last seven blocks before the gate |
| the same transaction once the next block was 800 | admitted, mined in block 801 |
| the second payment before its height | dated at the height it will be valid at, refused by Ergo's rule on creation heights; dated at the height it was built at, no derivation, and 400 with the other's proof, `(false,37568)` |
| two identical boxes behind one payment | refused, `(false,37592)`; then the honest twin mined in block 844 |
| the second payment got wrong five more ways at its height | each refused by the proof, `(false,37568)`; the proof of another transaction replayed, `(false,37592)` |
| the second payment | block 909, the transaction refused before its height, unchanged |
| the close before its height, and got wrong three ways at it | refused the same two ways before it, and by the proof at it, `(false,37568)` |
| the close | block 1047 |
| the version 5 box, to another script | no derivation; 400, `(false,37608)` |
| the version 5 box, paying once | admitted by node 2 with 96321 bytes beside the transaction, mined in block 1075, and the chain went on |

Node 2 has node 1's blocks at 801 and 1047. Node 3, never told the height,
stopped at 800 and logged the refusal of block 801. The beneficiary's wallet
holds the three payments, 2.3 ERG. 81 checks, 81 as expected. The run of
section 1 had 80 of 81 on a tree without the header fix; this tree has it (row
71), and the check that failed there, the chain going on after a block with a
proofs section, is among the 81.

| | Testnet line, section 10 | Public line, this run |
|---|---|---|
| rule | 6345 B | 10585 B |
| proof, raw | 112873 to 113065 B | 96161 to 96321 B |
| proof, deflated | 13702 to 14874 B | 19533 to 21083 B |
| a version 4 transaction | 20627 to 21848 B | 30748 to 31013 B |
| the version 5 transaction | 7004 B | 11244 B |
| charge on a refusal by the proof | 40686 to 40734 | 37568 to 37608 |

The charges are `10000 + ceil(proof / 4) + ceil(14105 / 4)`, the statement the
node assembles being 14105 bytes on this line.

### 16.2 A box somebody owns

Rule 312 on from height 1 on every node, `contractsFromHeight = 800` on nodes 1
and 2 and no such line on node 3, as in section 13. This run uses the compiler
only for the vesting box whose fee a key pays.

| Step | Seen |
|---|---|
| the wallet funds from the miner's reward | admitted: the reward's inputs are the protocol's own |
| the wallet spends its own box below 800 | refused by nodes 1 and 2 as locked by ErgoScript, twenty-three times over the last eight blocks before the gate |
| the same transaction once the next block was 800 | admitted, mined in block 801 |
| a vesting payment whose fee input is unsigned, then signed by another key | each refused for the signature, `(false,403)` on input 1, and not by rule 312 |
| the same with the fee input signed by its key | 31011 bytes, sent to node 2, mined in block 820; the payment is tagged and under the beneficiary's key, and the change is back under the fee key |
| the beneficiary spends the payment | mined in block 833 |

Node 2 has node 1's blocks at 801 and 833. Node 3, never told the height,
stopped at 800 and logged the refusal of block 801. 34 checks, 34 as expected,
the count of section 13.

### 16.3 A box only its key moves

Rule 312 on from height 1 and contracts read from height 1 on all three nodes,
as in section 14. The contract is `devnet/owned.exs`, whose rule is written in
the compiler's surface, and that surface changed between the lines: 0.5.0 opens
a relation with `rel :owned do` and 0.7.0 with `rel do`. The script now puts the
text together for the checkout it runs in. The rule is the same. On each line,
run for the key whose secret is 1, the commitment it writes is the
`signed-whole` vector's of that line `[E]`.

For the owner made in this run: rule 325 bytes where it was 321, descriptor
48, proof 1264, commitment `f5b04287...`.

| A spend of the box | Compiler | Node 1 |
|---|---|---|
| unsigned | no derivation | 400 carrying the signed spend's proof, `(false,10462)` |
| signed by another key | (the facts are the same, since they do not say who) | 400, `(false,10000)` |
| signed by its key, for another transaction | | 400, `(false,10000)` |
| signed, and one nanoERG short | no derivation | 400, `(false,10865)` |
| signed by its key | proved | sent to node 2, mined in block 766: 1198 bytes |
| version 5, unsigned, then signed by another key | | 400, `(false,10462)`; 400 |
| version 5, signed by its key | proved | 32 bytes in the input and 1354 beside the transaction, a slot of 90 and the proof; mined in block 788, and the chain went on |

Nodes 2 and 3 have node 1's blocks at 766 and 788. 27 checks, 27 as expected,
the count of section 14. The charges are that section's: 10462 for this proof
and statement, 403 more for a signature checked, 10000 for a slot that was not
its party's.

### 16.4 An escrow

The same chain as 16.3, straight after it. The contract is
`devnet/escrow.exs`: rule 8569 bytes where it was 6441, descriptor 265, proof
59816 where it was 62917, commitment `d576a0ff...`, which is the one the unit
tests' vectors carry on this line. Five boxes of 1.0 to 1.4 ERG as in section
15, E4 with a timeout 240 blocks ahead, at height 1089.

A settlement of E1 was refused the eleven ways of section 15's table, and by
the same means: the compiler found no derivation for eight of them and node 1
refused each for its proof, `(false,27865)` unsigned, `(false,28268)` with one
good signature and `(false,29074)` with three; the three with a slot that was
not its party's signature of the transaction were refused at `(false,10000)`,
one of them carrying a proof the compiler did make for what its facts said.
After all of them E1 was still unspent.

| Settled | Signed by | Paid to | Block | Transaction |
|---|---|---|---|---|
| E1, 1.0 ERG | the buyer | the seller | 927 | 18230 bytes |
| E2, 1.1 ERG | the arbiter | the seller | 948 | 18234 bytes |
| E3, 1.2 ERG | the seller | the buyer | 962 | 18235 bytes |
| E5, 1.4 ERG, version 5 | the arbiter | the buyer | 984 | 9237 bytes, and 59908 beside it |
| E4, 1.3 ERG, timeout 1089 | the buyer | the buyer | 1096 | 18203 bytes |

E4's take-back was built at height 855, dated at 1089, and node 1 refused it
by Ergo's own rule: `Transaction outputs should have creationHeight not
exceeding block height. 1089 <= 868 is not true`. Dated at the height it was
built at it has no derivation, and node 1 refused it for its proof,
`(false,28268)`. When node 2 had reached 1089 the first transaction was sent
again unchanged, admitted, and mined in block 1096. Nodes 2 and 3 have node
1's blocks at all five heights. 76 checks, 76 as expected, the count of
section 15.

| | Testnet line, section 15 | Public line, this run |
|---|---|---|
| rule | 6441 B | 8569 B |
| proof, raw | 62917 B | 59816 B |
| a version 4 settlement | 14005 to 14015 B | 18203 to 18235 B |
| the version 5 settlement | 7109 B, and 63009 beside | 9237 B, and 59908 beside |
| charge unsigned, and with one and three signatures | 28109, 28512, 29318 | 27865, 28268, 29074 |

27865 is `10000 + ceil(59816 / 4) + ceil(11641 / 4)`.

### 16.5 What these runs show, and what they do not

They show the four scripts, as they were, passing every check they passed
before, on a node that reads version 2 statements, with the library built from
the public line named as each chain's verifier: 81, 34, 27 and 76 checks, and
none that did not match.

They do not show a chain moving from one line to the other, which nothing here
does. They do not show a version 1 spend refused on a version 2 chain: the unit
tests hold that with a real version 1 proof through the node's validation
(`ContractValidationSpec`), and no devnet tried it. They do not show a number
of `2^62` or more in a register, which the compiler refuses to build a spend
for and the unit tests of both repositories cover (the design, sections 3.2
and 16.4). And as before: no wallet built these, no reorganisation was tried,
and the testnet was not touched.

## 17. The four runs again, with the drivers taken to the testnet

Branch `claude/testnet-public-line`, 2026-12-14. `[E]` throughout. The scripts
of sections 3, 13, 14 and 15 were changed so that they can also run against the
testnet's configuration (`docs/testnet-run.md` 9.7): the nodes' addresses, the
network's prefix, `TOLD=all` and the wait after a block with a proofs section
come from the environment. Here they ran in their default mode, with nothing
set, on three fresh devnet chains made as in section 16, with the jar of
`b196e41` (`modulus-node-0.0.0-630-b196e416`, sha256 `dbe12a3b...84bd`) and the
library and compiler of section 16.

| Script | Chain | Checks | Blocks |
|---|---|---|---|
| `vesting-e2e.sh` | contracts from 800 on nodes 1 and 2, rule 312 off | 81, as expected | first payment 801, the twin 842, second 925, last 1052, version 5 1078 |
| `ownership-e2e.sh` | contracts from 800 on nodes 1 and 2, rule 312 from 1 | 34, as expected | the wallet's own box 801, the contract's payment 822, the beneficiary's spend 840 |
| `signed-e2e.sh` | contracts and rule 312 from 1, every node told | 27, as expected | signed 775, version 5 801 |
| `escrow-e2e.sh` | the same chain, after it | 76, as expected | 952, 970, 983, 1002, and 1104 after the timeout at 1091 |

The counts are section 16's, and node 3 stopped where it was untold, as there.
One default moved: `signed-e2e.sh` and `escrow-e2e.sh` waited 20 seconds after
a block with a proofs section before asking whether the chain went on, and now
wait 30, as `vesting-e2e.sh` did. The outputs were kept outside the tree.

## 18. The four runs again, on the library of the Modulus fork

Branch `claude/testnet-public-line` at `609c1e2`, 2026-12-14. `[E]` throughout.
The four scripts in their default mode, as in section 17, on three fresh devnet
chains made the same way, from 16:16 to 17:16 UTC. Three things changed. The
jar is the branch's own, `modulus-node-0.0.0-635-609c1e27`, sha256
`9401a808...`; its node code is section 17's, and only `testnet.conf` moved,
which a devnet does not read. The library is the one of zkFOL `c3df89a`, whose
backend is `Modulus-zkFOL/zinc-plus` at `ad21f9e` (sha256 `75feb683...`), and
every chain names its id, `zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e`,
which all nine nodes registered and matched. The compiler is zkFOL at that
commit, whose NIF reports the same backend (`DIVERGENCE.md` row 79). The
scripts are section 17's.

| Script | Chain | Checks | Blocks |
|---|---|---|---|
| `vesting-e2e.sh` | contracts from 800 on nodes 1 and 2, rule 312 off | 81, as expected | first payment 801, the twin 876, second 936, last 1074, version 5 1116 |
| `ownership-e2e.sh` | contracts from 800 on nodes 1 and 2, rule 312 from 1 | 34, as expected | the wallet's own box 801, the contract's payment 825, the beneficiary's spend 837 |
| `signed-e2e.sh` | contracts and rule 312 from 1, every node told | 27, as expected | signed 778, version 5 803 |
| `escrow-e2e.sh` | the same chain, after it | 76, as expected | 1044, 1063, 1092, 1121, and 1166 after the timeout at 1114 |

The counts are those of sections 16 and 17. Node 3 stopped at 800 where it was
not told the height, and the chain went on after each block that carried a
proofs section. The heights moved, as they do from run to run: they are where
each transaction happened to be mined.

One step of the harness went wrong and was repeated by hand. On the second
chain node 1 was asked to create its wallet before its readers were up,
answered 500, and mined nothing until the request was sent again at 16:45. The
wrapper repeats that request since, and on the third chain it was taken the
first time. The outputs were kept outside the tree, as in section 17, and no
wallet's mnemonic was written to any of them.
