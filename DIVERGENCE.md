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
| 7 | 3 | validation path | The three sites that construct an interpreter (`ErgoState.scala:111`, `UtxoStateReader.scala:53`, `CandidateGenerator.scala:957`) now build a `ModulusInterpreter`, which answers a predicate spend from the `PredicateVerifier` and passes everything else to `ErgoInterpreter` unchanged. ErgoScript is bypassed for predicate boxes, not removed. | yes | [E] |
| 8 | 3 | spend rule | A box whose proposition is a Modulus predicate commitment and whose spending proof is non-empty is admitted by the `PredicateVerifier` alone and never reaches the ErgoTree path. This closes the common case of the soft-fork anyone-can-spend trap recorded under Phase 1. | yes | [E] |
| 9 | 3 | spend rule | A predicate spend is charged `PredicateBaseCost` (10000, `ErgoInterpreter.interpreterInitCost`) plus one unit per 4 proof bytes, read before any verification is attempted and charged on a refusal too. Was a flat 10000. The measurement that motivated the change put verification between about 1.5 ms and about 40 ms across trace shapes and cell widths, a factor of 25, so a flat price underrated the expensive case. That range is retracted: it predates the commitment-shape fix, and the current calibration is 3.2 ms to 7.9 ms on honest proofs, a factor of 2.5. Linear pricing is kept, but its original justification no longer holds at the strength it was argued at, and nothing has been measured on a crafted input. The default `maxBlockCost` of 1000000 admits about 4 MB of proof per block, about 168 ms of verification at the worst current rate of 0.168 microseconds per cost unit. | yes | [E] |
| 10 | 3 | consensus state | Which `PredicateVerifier` answers a spend is named by the chain, not by the node: `ChainSettings.predicateVerifierId` holds a `PredicateVerifier.id` and `ModulusVerifier.forChain` hands out a verifier only on a match, refusing everything otherwise. `ErgoApp` registers what it loaded from `<dataDir>/modulus-test-vectors.txt` and logs whether it matches. Was a mutable process-global installed from that file alone, so two nodes with different files silently disagreed about validity. The literal id `unchecked` restores the old behaviour for a devnet and is logged at warn. | yes | [E] |
| 11 | 3 | network | Devnet magic bytes are `[77, 79, 68, 85]`, ASCII `MODU`, distinct from every Ergo network, so a Modulus node cannot handshake with Ergo. | yes | [E] |
| 12 | 3 | devnet config | `allowLocal = true` and no `declaredAddress`, both required for a loopback multi-node network. Config only, no code change. See `docs/devnet-run.md` section 5. | no | [E] |
| 13 | 4 | block format | New block section `BlockProofs` (type id 110) carrying the block's zkFOL proofs beside its transactions, content addressed by Blake2b256 digest and prunable like `ADProofs`. Outside the `maxBlockSize` budget, which bounds `blockTransactions.size` alone. | yes | [E] |
| 14 | 4 | box format | Modulus proposition version `0x02`: the input's spending proof field holds a 32 byte proof digest and the proof travels in the `BlockProofs` section. Version `0x01`, proof inline, still accepted. Proposition stays 36 bytes; **no Ergo serialization format changed**. | yes | [E] |
| 15 | 4 | spend rule | A version 2 spend resolves its proof through a `ProofResolver` and the resolved bytes are rechecked against the digest that named them, so a resolver cannot substitute a different proof. Unresolvable means refused. | yes | [E] |
| 16 | 4 | block format | A block commits to its `BlockProofs` section by writing `0x01 \|\| sectionDigest` (33 bytes) into the header's `unparsedBytes`. Those bytes are already serialized inside `serializeWithoutPow`, so the commitment is covered by the Autolykos preimage without adding a header field. Needs block version >= 2; Modulus runs 4. A block with no predicate spends carries no Modulus bytes, so plain blocks stay byte for byte what Ergo would produce. Superseded the Extension-key route (row withdrawn), which could not work because section ids must derive from the header alone. | yes | [E] |
| 17 | 4 | header parsing | `HeaderSerializer.parseWithoutPow` retains `unparsedBytes` at every block version, where upstream discards them below version 5. Upstream drops them so an old node stays in consensus across a soft fork it does not understand; Modulus keeps its proofs commitment there, and a fresh chain whose nodes all run one version has nothing to stay compatible with. **This is the only edit to Ergo's header code.** | yes | [E] |
| 18 | 4 | block format | `ErgoFullBlock` carries an optional `BlockProofs`; a header committing to a section is not a full block until that section is in hand, the same rule Ergo applies to AD proofs in digest mode. `CandidateGenerator` derives the commitment and builds the section. | yes | [E] |
| 19 | 5 | consensus rule | No sigma validation rule may be moved off `EnabledRule` by vote. `ErgoValidationSettingsUpdateSerializer.parse` refuses `DisabledRule`, `ReplacedRule` and `ChangedRule`, so a block carrying one does not parse. Upstream allows them so old nodes tolerate a script feature they cannot read, by treating an `UnparsedErgoTree` as `TrueSigmaProp`. A Modulus proposition **is** an `UnparsedErgoTree`, so on this chain that vote hands every predicate box to anyone who asks. `VotingSpecification` pins the new outcome where it used to assert the old one. | yes, Ergo's sigma soft-fork mechanism is gone | [E] |
| 20 | 5 | spend rule | A storage-rent-shaped spend of a predicate box is delegated to upstream only when upstream can reach a verdict on it: context variable 127 must hold a `Short` that indexes an output of the spending transaction. Upstream recovers from a throw there by falling through to the ErgoTree path, which row 19 now makes safe, but a predicate box has no business on that path at all. This closes the residual window stated in `ModulusInterpreter`'s own comment. | yes | [S] |
| 21 | 5 | address format | Modulus predicate boxes get address type `4`, beside Ergo's pay-to-public-key (1), pay-to-script-hash (2) and pay-to-script (3). Encoding is Ergo's unchanged: Base58 over prefix byte, the 36 byte proposition, and 4 checksum bytes from `ErgoAddressEncoder.hash256`. `ModulusAddressEncoder` is additive, in `org.ergoplatform.modulus`; **sigmastate is not patched and stays a stock binary dependency**, so `ErgoAddressEncoder` refuses a Modulus address, which is the right answer from a node with no predicate verifier. | yes, a new address type | [E] |
| 22 | 6 | network | Section type `110` is registered as `BlockProofsTypeId`, a `BlockSectionTypeId` beside Ergo's header (101), transactions (102), AD proofs (104) and extension (108). Registered in three places, matching what every Ergo section does: `NetworkObjectTypeId`, `HistoryModifierSerializer` (the on-disk history store) and `ErgoNodeViewSynchronizer.modifierSerializers` (the P2P table). Until this, a node could commit to a proofs section in its header and no node could ever ask for one. | yes, a new network object type | [E] |
| 23 | 6 | box format | Modulus proposition version `0x03`: the input's spending proof field holds the proof under **raw DEFLATE**. A Zinc+ proof compresses about 2.5x (measured, zkFOL `analysis/PROOF_SIZE.md`), which is the difference between fitting Ergo's 65535 byte field and not: every predicate measured fits compressed, and the larger ones do not fit raw. The proposition stays 36 bytes and **no Ergo serialization format changed**; the field was already an opaque length-prefixed byte string. Versions `0x01` (raw inline) and `0x02` (referenced) are unchanged and still accepted. The box picks the encoding when it is created, not the spender when it is spent, so there is no format-confusion surface on the spend path. | yes, a new spend encoding | [E] |
| 24 | 6 | spend rule | A deflated spend is priced on the **inflated** length, and inflation is bounded at `ProofCompression.MaxInflatedBytes` (256 KiB) with the output counted as it is produced. Pricing the compressed length would sell cheap admission for expensive verification, and an unbounded inflate would let 65535 bytes of input allocate gigabytes. Malformed, truncated, and trailing-padded inputs are all refused rather than partly read, so one proof has one spelling. Refusal still costs `PredicateBaseCost`, so a bomb is not free to submit. | yes | [E] |
| 25 | 6 | address format | Modulus gets a network prefix of its own, `32`, the value upstream Ergo already declares for `NetworkType.DevNet` and then works around. `ErgoAddressEncoder` writes any network and reads back exactly two, so a third encodes and then fails to decode with a `MatchError` the surrounding `Try` hides: measured, `prefix=32 encode=ok decode=false MatchError: 32`. `ModulusNetworkEncoder` extends the encoder and widens the one method that is too narrow, re-framing a decode as testnet and restamping the checksum so every address type's content is still parsed by Ergo's own code. **Sigmastate is not patched**, and `ErgoSettings.addressEncoder` is the single site changed, so the wallet, API and indexer are untouched. Mainnet and testnet answers are unchanged, pinned by test. | yes, a new network | [E] |
| 26 | 6 | naming | The node says Modulus where it speaks for itself: P2P `agentName` `ergoref` to `modulusref`, `nodeName` `ergo-node` to `modulus-node`, the artifact `ergo` to `modulus-node`, the Maven `organization` `org.ergoplatform` to `org.modulus`, `homepage` and `maintainer` off `ergoplatform.org` and onto this repository, the OpenAPI title `Ergo Node API` to `Modulus Node API`, and the README fronted with Modulus, keeping Ergo's below with attribution. The published metadata mattered most: an artifact was claiming a third party's project and website as its own. **Package paths and `Ergo*` type names are untouched**, on the rule that what claims to be the Ergo project gets renamed and what genuinely is an Ergo type does not. `org.ergoplatform` is a package sigmastate ships classes in, so `ErgoBox`, `ErgoTree` and their neighbours are not ours to rename, and renaming the rest would take the diff against `upstream-master` from 1235 lines to six figures and forfeit taking Ergo's security fixes by merge. | no | [E] |
| 27 | 4 | spend rule | A predicate spend is refused unless its public inputs hash to the box's commitment, checked in `ModulusInterpreter.verifyPredicate` ahead of any verifier. The box is 32 bytes and the spender supplies the statement, so without this the spender picks what was proved: upstream, `hop(5)` and `hop(16)` emit byte-identical specs and part only in a committed cell. Digest is SHA-256 rather than Blake2b256, because the statement is produced on the BEAM whose crypto has no Blake2b256, and the commitment is opaque to everything in the node but this comparison. | yes | [E] |
| 28 | 4 | statement format | The public inputs of a predicate spend are a canonical zkFOL statement, `Zkfol.Uair.Wire`: magic `ZKFS`, a version byte, the spec, and the public columns, with trailing bytes and truncations both refused so one statement has one byte string and one digest. Carried in context extension variable 0 as before, so no Ergo serialization changes. Cross-checked against vectors zkFOL writes, in `ModulusStatementVectorsSpec`. | yes | [E] |
| 29 | 4 | dependency | `net.java.dev.jna:jna:5.13.0` on `ergo-core`, binding the `zkfol_verify` C symbol the zkFOL shared object exports. JNA rather than the JNI the boundary doc first chose: the library already exports a plain C ABI so this needs no Rust glue, and both are in-process, which is the property that matters, since a subprocess would force a timeout and a timeout is a consensus bug. | yes, a new runtime dependency | [E] |
| 30 | 4 | startup | `ErgoApp.installPredicateVerifier` registers the real zkFOL verifier when the library is on the machine, and only falls back to the test-vector stub when it is not. Exactly one is ever registered, because `ModulusVerifier.forChain` treats `unchecked` as "whatever this node registered" and two would make that ambiguous. The library is found by name or at `-Dzkfol.library=<path>`; it is a property of the machine, not of the chain. | yes | [E] |
| 31 | 4 | devnet config | The devnet runs on address prefix `32`, Modulus's own network, instead of overriding back to Ergo testnet's `16`. Row 25 made 32 decodable; this stops devnet boxes being textually indistinguishable from Ergo testnet ones. `devnet.conf`, `devnet/node.conf.template` and `devnet/ModulusTx.scala`, which needed `ModulusNetworkEncoder` to read an address back at all. | no, devnet only | [E] |
| 32 | 5 | testnet identity | The Modulus testnet takes address prefix `48`. Ergo's are 0 and 16, the Modulus devnet is 32, and 64 is left for a Modulus mainnet, so an address minted on one cannot be spelled on any other. Row 25 is what makes a third prefix decodable at all. `NetworkType.TestNet.addressPrefix` corrected from 16 to 48 in the same pass: nothing reads it, but documentation that disagrees with the config is worse than none. | yes | [E] |
| 33 | 5 | testnet identity | Network magic `[77, 79, 68, 84]`, ASCII `MODT`, rather than Ergo testnet's `[2, 3, 2, 3]`. Without it Modulus nodes would open handshakes against a chain they can never agree with, and Ergo nodes against ours. | yes | [E] |
| 34 | 5 | testnet parameter | `blockInterval = 10s` rather than Ergo testnet's 45s. With `minerRewardDelay` left at Ergo's 720 that is two hours from a cold genesis to a spendable reward instead of nine, and it leaves ample margin over the 3.2ms to 7.9ms a predicate spend costs to verify on honest proofs. The delay itself is untouched. | yes | [E] |
| 35 | 5 | testnet monetary | `foundersInitialReward = 0`, and `ErgoState.genesisBoxes` omits the treasury box entirely when it is zero rather than building one of non-positive value. There is nobody to pay on a testnet, and the box would be locked by an ErgoScript vesting contract on a chain whose premise is that the validator is not ErgoScript. Per-network: a Modulus mainnet sets whatever it likes without touching this code. The emission curve itself is Ergo's, inherited unchanged. | yes, it moves the genesis digest | [E] |
| 36 | 5 | testnet genesis | `noPremineProof` carries three strings that say they are placeholders. Ergo's are newspaper headlines and block hashes from the day, which prove the chain could not have been mined earlier; these do not, and say so, because a placeholder imitating a real proof is worse than one that admits what it is. A Modulus mainnet genesis must carry real unpredictable public data from its own date. | yes, it moves the genesis digest | [E] |
| 37 | 5 | testnet peers | `knownPeers = []` rather than Ergo's seed nodes. Pointing a Modulus node at Ergo's seeds only wastes handshakes against a chain with different magic bytes. The first operators name each other; `docs/testnet-run.md` section 4. | no | [E] |
| 38 | 5 | testnet config | `chain.predicateVerifierId = "zkfol-native:zkfol-statement-v1/zinc-plus-66776a3"`, the id the shipped library reports of itself, rather than the devnet's `unchecked`. Row 10 is the mechanism; this is the testnet naming a verifier so the check has something to check against. | yes | [E] |
| 39 | 5 | verifier build | The verifier is built by `bin/build-verifier.sh` from the pinned zkFOL crate, with `--locked` and the crate's own pinned compiler, and the image carries the resulting `native/libzkfol_zinc_plus.so` rather than building it, because zkFOL is a separate repository, private when this was written, and cloning it at image build time would put credentials in the build. The script prints the SHA-256 and the id; both belong in the release notes. | no, but it decides which library is the one row 38 names | [E] |
| 40 | 5 | verifier concurrency | zkFOL's `zkfol_verify` takes a process-wide guard for the duration of a verification. The spec a run reads is a global that the caller writes first, an invariant that held while a single prover thread was its only writer and broke when a C entry point callable from any thread became the second. Two verifications in flight would each write the spec and read the other's, so a verdict would depend on thread timing, which is two nodes disagreeing about one block. Verification is 3.2ms to 7.9ms on honest proofs and a block admits about 168ms of it, so serialising costs throughput a node has to spare. That is an argument about honest traffic only: nothing bounds a single verification, so one that is slow for an adversarial reason stalls mempool admission as well as the block path. | yes | [E] |
| 41 | 5 | verifier logging | A panic raised inside `zkfol_verify` no longer prints. It was already caught and answered `false`, which is the design: a node cannot distinguish "invalid" from "broken" on the consensus path. What it did not do was stop the message, and a malformed proof panics inside the backend rather than returning an error, so a spender chose how much a node wrote to disk. Panics from the prover still print; nobody outside chooses those. | no | [E] |
| 42 | 5 | spend rule | Row 24's `ProofCompression.MaxInflatedBytes` constant is removed and `inflate` now takes its cap from the caller, which on the consensus path is `ModulusInterpreter.affordableProofBytes`: `(maxBlockCost - PredicateBaseCost) * BytesPerCostUnit`, 3960000 bytes at the stock `maxBlockCost`. The constant was 256 KiB and refused the doubled `fibonacci` kernel, which deflates to 54546 and is inline-eligible by the only test that matters while inflating to 269790. Inline eligibility is decided by the compressed length and the ratio decays with trace depth, so a fixed bound on the inflated length was never a bound on the same axis. Inflation is still counted as it is produced, so a bomb pays for every byte, and a proof past the new bound could not have been paid for in any block. Deterministic across nodes: `maxBlockCost` is voted and every node at a height sees one value. Supersedes the cap half of row 24; its pricing and canonicality halves stand. | yes | [E] |
| 43 | 5 | address decoding | `ModulusNetworkEncoder.fromBytes` rebuilds the decoded address carrying this encoder instead of the stock testnet one it borrowed to parse with, and refuses an address type it cannot rebuild rather than returning it on the wrong network. An `ErgoAddress` keeps its encoder and renders with it, so row 25's re-framing trick was handing back every Modulus address stamped network 16: a running prefix 48 node reported `changeAddress` at 0x10 while `/wallet/addresses` reported the same key at 0x30, and the node then refused its own change address. Fixes a defect in row 25 rather than changing what row 25 decided. | no, addresses are not consensus: on chain a box is its proposition bytes | [E] |
| 44 | 5 | correction | Row 13 called `BlockProofs` "prunable like `ADProofs`", which describes a per-section prune Ergo does not have. Ergo prunes whole heights: `FullBlockProcessor.pruneBlockDataAt` enumerates `header.sectionIds`, and `Header.sectionIds` already appends the proofs section when `hasProofs`, so the section is pruned with its height for free and needs no work. There is no axis on which a node keeps a block's transactions and drops only its proofs; building one would be new work, not a matching exercise. Row 13's other claims stand. | no | [S] |
| 45 | 5 | latent defect | Three defects on the version 2 path, none reachable today because nothing populates `CandidateBlock.blockProofs` so `Header.hasProofs` is always false, and all three fire the moment it does. (a) The proof of work preimage omits the Modulus commitment: `CandidateUtils.deriveUnprovenHeader` and `AutolykosPowScheme.prove` both hardcode `Array.emptyByteArray` for `unparsedBytes`, while `CandidateGenerator.completeBlock` rebuilds the header with it, so a solution would be found against a different message than the block carries. (b) The miner never applies its own proofs section: `ErgoFullBlock.mandatoryBlockSections` is transactions and extension only, and `sendToNodeView` sends that in UTXO mode, so the miner's own header would commit to a section it never inserts and cannot serve. (c) The section is stored and never read: `ErgoState.execTransactions` builds its interpreter with no resolver, so a version 2 spend in an applied block always resolves to nothing and is refused. Recorded rather than fixed, because version 2 cannot work end to end until mempool proof carriage is designed. | not yet, version 2 is unreachable | [S] |
| 46 | 5 | spend rule | A block applying transactions now resolves version 2 references against its own `BlockProofs` section: `ErgoState.proofsOf` builds the resolver and `execTransactions` hands it to the interpreter, in both `UtxoState` and `DigestState`. Fixes row 45(c), which had the section stored and never read, so every version 2 spend in an applied block was refused whatever the section held. The default is still `ProofResolver.empty`, so a block with no section behaves exactly as before. | yes | [E] |
| 47 | 5 | wire protocol | A mempool proof is its own network object, `MempoolProof`, auxiliary type id 3 (the first free value beside transactions at 2), carried by `MempoolProofSerializer` as a length-prefixed byte string capped at `BlockProofsSerializer.MaxProofBytes`. Its modifier id IS the digest of the proof, which is what a version 2 input names, so the synchronizer's existing `id == mod.id` check is the substitution check and no separate one is written. It is deliberately absent from `HistoryModifierSerializer`: a mempool proof lives between a transaction arriving and a block being built from it, and after that the block section carries it. Relay follows Ergo's inv/request/modifiers path, with one ordering constraint of ours: a node announces a transaction's proofs before the transaction, because a peer that hears the transaction first will ask for proofs that have not been announced. Proofs whose transaction has not arrived are staged in the synchronizer, bounded by `MaxProcessingTransactionsCacheSize` entries and by that many `maxTransactionSize` bytes, newest kept. Both bounds are needed: Ergo bounds its transaction cache by count because it separately refuses an oversized transaction, and there is no comparable per-proof refusal here. | no, this is relay: a block's proofs travel in its own section | [E] |
| 48 | 5 | mempool policy | A transaction whose version 2 reference this node cannot yet resolve is **declined**, not invalidated. `MempoolProof.unresolved` asks what the node holds before validation runs, so `ModulusInterpreter.verify` is untouched and the block path stays byte-identical: an unresolvable reference is still simply invalid there, per row 15. The distinction is that a proof that has not arrived is not a proof that is wrong. Declining leaves the transaction re-requestable; invalidating would blacklist it for good over bytes still in flight. | no, block validity is unchanged | [E] |
| 49 | 5 | API | `POST /transactions/withProofs` takes `{transaction, proofs}` and is the only way to submit a version 2 spend: the input names its proof by digest, the proof is not in the transaction, and `POST /transactions` would decline it as unresolvable and never learn where to look. Only the proofs the transaction names by digest are kept, so a submitter cannot use it to push unrelated bytes into the pool where they would be relayed against every peer's staging budget. Each proof is bounded on decode by `MempoolProofSerializer.MaxProofBytes`. `devnet/ModulusTx spend` reads the version off the input box and prints this body for a version 2 box and a bare transaction otherwise, because the same proof hex means a different input field for each. | no | [E] |
| 50 | 5 | mining | A block candidate's proofs section is populated and committed to. `CandidateGenerator.createCandidate` pairs the transactions `collectTxs` selected with the proofs the pool is holding for them, by digest, and puts only those in `CandidateBlock.blockProofs`: a proof for a transaction that did not make this block belongs in the next one. `collectTxs` also takes a `ProofResolver` built from the pool's proofs, without which every version 2 spend is refused during collection and can never reach a block. Fixes the reachability half of row 45: version 2 now works end to end. | yes, blocks can now carry a proofs section | [E] |
| 51 | 5 | mining | The proofs commitment is inside the proof of work preimage on every path. `CandidateUtils.deriveUnprovenHeader` derives it, and `CandidateGenerator.deriveUnprovenHeader` now delegates there instead of duplicating the derivation, so the work message an external miner receives and the header `completeBlock` assembles cannot disagree. `AutolykosPowScheme.prove` takes `unparsedBytes` and `proveBlock` takes the proofs themselves, both last and both defaulted, so every existing caller is unchanged. A candidate at block version 1 carrying proofs is refused rather than silently stripped: `HeaderSerializer` writes `unparsedBytes` only above `InitialVersion`, so there is no version 1 encoding to fall back to, and dropping it would mean solving one message and shipping another. Fixes row 45(a). | yes | [E] |
| 52 | 5 | mining | `ErgoFullBlock.mandatoryBlockSections` includes the proofs section, and `blockSections` no longer lists it separately. Mandatory means a section a node cannot produce for itself: `adProofs` is excluded because a UTXO node derives them from its own state, and a proofs section is nothing but the spenders' bytes. Without this a miner in UTXO mode sends only transactions and extension to its own node view, so it commits in its own header to a section it never inserts and cannot serve, and stalls on its own block. Fixes row 45(b). | yes | [E] |
| 53 | 5 | history | `ErgoHistoryReader.getFullBlock` loads the proofs section when the header commits to one, and answers `None` when it cannot. Both halves matter. `ErgoState.proofsOf` builds a block's resolver from the section the block carries, so a block replayed without it has every version 2 spend refused, which happens on a reorg and on every startup state restore and is a node disagreeing with itself about a block it already accepted. And reporting a block as complete without a section its header names would hand that refusal to the state layer instead of keeping the block out of reach until the section arrives, which is what `getFullBlockByBlockSection` already did on the arrival path. Closes outstanding-actions gap 9. | yes, on the replay path | [E] |
| 54 | 5 | consensus rule | Two new validation rules bound a block's proofs section, checked in `ErgoStateContext.appendFullBlock` beside Ergo's own size rules. `bpUnreferencedProof` (310): every proof in the section must be named by an input of the block. Nothing else bounds the section, and a version 2 spend pays for the proof it names through its own cost, so a section of named proofs is bounded by the block's cost limit while unreferenced bytes are bytes every node stores forever for nothing. `bpSectionSize` (311): the section must be at most `BlockProofs.MaxSectionSize`, which is `ModifiersSpec.maxMessageSize`. A section travels as one modifier, and cost alone allows about 3.8 MiB of proofs in a block against a 2 MiB message, so a valid block could be unrelayable and stall the chain. `CandidateGenerator.correctLimits` applies the same ceiling while collecting, so this node never builds one. Adding rules changes no encoding: `ErgoValidationSettingsSerializer` writes only the update from initial. Closes outstanding-actions gaps 10 and 13. | yes | [E] |
| 55 | 5 | API | `ErgoFullBlock`'s JSON encoder and decoder carry `blockProofs`, and `BlockProofs` has circe codecs of its own in the shape `ADProofs` uses. Without them a block fetched from the API lost the proofs its header commits to and could not be re-validated from what came back. Absent rather than empty for a block with no version 2 spends, so a plain block's JSON is exactly Ergo's. Closes outstanding-actions gap 11. | no | [E] |
| 56 | 5 | build | `ergo-core` compiles at Scala 2.11.12 again, which CI cross-builds and no local run had. Four Modulus files used constructs that arrived later: SAM conversion of a lambda to `ProofResolver` (2.12), `Try.fold` (2.12), `Source.fromResource` (2.12), and `Either` being right-biased without `cats.syntax.either._` (2.12). All are written the older way now, which compiles identically on every version in the matrix. No behaviour changes. `ProofResolver.of` gives the trait one construction site rather than four lambdas. | no | [E] |
| 57 | 5 | build | The integration suites' Docker image is pinned to `org.modulus/modulus-node:latest` in `docker / imageNames`, and `Docker.ErgoImageLatest` names the same string. It was one place, sbt-docker's default derived from `organization` and `name`, and renaming the project to Modulus on 2026-09-13 moved the image out from under a constant still reading `org.ergoplatform/ergo`. The suite then reported `docker image is missing. Run 'sbt it:test' to generate it.` while `it:test` was exactly what had just run, and it went unnoticed because the run recorded in outstanding-actions item 6 happened before the rename and left a correctly named image in the local store. Verified by execution: `KnownNodesSpec` green against the renamed image. | no | [E] |
| 58 | 5 | test | `CandidateGeneratorSpec`'s "ignore cached candidate when forced = true" had two coupled races, both inherited, and both are closed. It asked for a candidate with `expectMsgPF`, which fails on any other message, while the probe is subscribed to `FullBlockApplied` and `LocalBlockApplied` is one of those; `nextCandidate` fishes past block notifications within the same deadline. And it proceeded as soon as either the mining ack or the block-applied notification arrived, so the other could still be in flight: applying a block '''clears''' the generator's cached candidate, so a late notification landing between the two requests below made the second one freshly generated and the "exact same cached candidate" assertion fail with timestamps milliseconds apart. It now waits for both, on a generous deadline because it waits for two things. Separately the test set `blockCandidateGenerationInterval = 1.millis` and is a minute now, so the cache cannot expire by age either. Both were needed: the long interval alone still failed on a hosted runner, 23 milliseconds apart, because the cache was being cleared rather than expiring. Test-only: no production code, no assertion weakened. |
| 59 | 5 | build | The integration suites run serially: `IntegrationTest / parallelExecution` is false where it was true. Each suite forks a JVM and starts three or four node containers, and two of those at once does not fit a four core machine. `UtxoStateNodesSyncSpec` is the one that loses, its four nodes ending on different headers, which is starvation rather than a sync bug, and it lost twice on two different machines: a devbox on 2026-09-13 and a GitHub runner on 2026-09-14. Serially it is 13 of 13 green, the first clean integration run this fork has had. The node unit suites keep their two way parallelism; they start no containers. | no | [E] |
| 60 | 5 | build | The container integration suites no longer gate a push: `test_it` in `ci.yml` carries `if: github.event_name == 'workflow_dispatch'`. They are bounded by machine speed, not correctness: 28 minutes, and 12 of 13 on hosted runners twice with a different suite timing out each time, against 13 of 13 on a developer box for the same commits. A mark that usually reports how fast the runner was is a mark nobody reads, and this tree has already lost 98 tests for six commits to nobody watching. Coverage is unchanged and the five deterministic jobs still gate every push. Intended as nightly and it cannot be, because GitHub runs `schedule` only from the default branch and this repository's is `upstream-master`: a separate workflow file on `main` is invisible to GitHub, dispatching it answers 404 `[E]`. My judgement rather than a measured necessity, recorded in `docs/review-guide.md` under "Judgement calls worth second-guessing" with what it costs and how to reverse it. | no | [E] |
| 61 | 6 | consensus | **ErgoScript is no longer a spending condition a user can write, on a chain that opts in.** New rule `txNonPredicateProposition` (312), checked per input in `ErgoTransaction.verifyInput` before `txScriptValidation`: an input is locked by a `PredicateCommitment`, or by one of the propositions the protocol spends on its own behalf, and by nothing else. The list is emission, reemission, the fee box, the genesis founders box and the miner's reward. It is not empty because each reduces to "this key signed" and zkFOL has no signature relation yet; the emission box is spent in every block, so refusing it would stop production at height one. The founders box was missing from the first draft of the list and `DigestStateSpecification` caught it. **Gated on a new chain setting `predicateOnlyFromHeight: Option[Int] = None`**, following the activation pattern EIP-27 already uses in this file and the optional-with-default pattern `predicateVerifierId` already uses in `ChainSettings`. Unset is Ergo's behaviour, so no existing config, config reader or upstream test changes; `testnet.conf` sets it to 1. Both test `application.conf`s pin it to `null`, because they set `networkType = "testnet"` and so layer over `testnet.conf`, the same trap `foundersInitialReward` is pinned for a few lines below. Emission, reemission, fee and founders are compared as whole bytes. The reward script carries each miner's own key, so it is matched by shape: `ProtocolPropositions` builds `rewardOutputScript` twice with two different keys, diffs the bytes, and takes the differing run as the key's window, requiring at construction that the two builds are the same length, that they differ, and that the difference is contiguous. A node whose reward script does not have that shape refuses to start rather than guess. No `ErgoTree.template` and no parsing of attacker-supplied bytes on the consensus path; the list is built once and cached. Applies at mempool admission as well as block validation, both reaching `verifyInput`. **Where it activates it is a hard fork: transactions valid below that height are invalid at and above it.** `mayBeDisabled = true`, following rows 46 and 47, so the validation settings encoding stays byte identical. Reverses when a signature relation lands: the five propositions become predicates and `ProtocolPropositions` is deleted. **Inputs only.** `verifyOutput` has no language check, so an ErgoScript-locked output can still be created on a chain where the rule is on, and is then unspendable forever, storage rent included, because rent collection is an input spend reaching the same `verifyInput`. Ergo's guarantee that every box is eventually collectable does not hold for that class, and the value in one is burned rather than recycled. Gating outputs as well would be a far larger change and would not help boxes created before activation, so it is left as is, deliberately. | **yes, where enabled** | [E] |
| 62 | C2 | new code | Adds `ContextDescriptor` (with `BoxRef`, `Counted` and `ContextFact`) and `ContextFacts` (with `SpendView`) to `org.ergoplatform.modulus`: the context descriptor of a contract box, and what one evaluates to against a spend. Purely additive. Nothing on the validation path calls either, so no node accepts or refuses anything it did not before. First code of `docs/contracts-design.md`; `C2` is that document's phase 2, lettered so it is not read as one of the phases above. | no | [E] |
| 63 | C2 | statement format | The context descriptor, `ZKFC` version 1, which says what fills each public column of a contract box's statement: magic, a version byte, a one byte count from 1 to 255, then that many entries, each a kind byte and fields whose number and width the kind fixes, big-endian. Fourteen kinds: `ONE`, `CONST`, `COUNT`, `SELFINDEX`, and of a named box `VALUE`, `CREATION`, `SCRIPT`, `BOXID`, `REGLEN`, `REGLONG`, `REGWORD`, `TOKENS`, `TOKENID`, `TOKENAMT`; kind `0x20` is reserved for a signature fact and refused. **Canonical**: the parser accepts exactly the byte strings the writer produces, so an unknown kind, a field out of range, a self reference with an index, a count that disagrees and a trailing byte are all refused. **Total on evaluation**: every entry yields an integer in `[0, 2^63)` for every spend, and what is not there (a box, a register, an element, a token slot) or is negative as the JVM holds it reads as 0. A 32 byte quantity is eight big-endian 32 bit words. A box's script is `Blake2b256` of its proposition **as the node writes it**, not of `propositionBytes`: sigma keeps whichever spelling a proposition was read in and accepts more than one, a node rewrites a transaction when it puts it in a block, and a fact over the bytes as held would differ between the miner that received a transaction and every node reading its block. A register is read only as a constant `Coll[Long]` or a constant `Coll[Byte]` of exactly 32 bytes; a bare `Long`, and longs written as a collection node in place of a constant, are not read. Nothing about the block is a fact: no height, no header, no state root. Byte layout and a test vector in `docs/contracts-design.md` section 3.4. | not yet: consensus from the moment a proposition version reads a descriptor, and none does | [E] |
| 64 | C4 | box format | Modulus proposition versions `0x04` and `0x05`: a **contract box**. The 32 bytes are `SHA-256("ZKFC" \|\| 0x01 \|\| u32(len(rule)) \|\| rule \|\| descriptor)`, a commitment to a rule (a zkFOL statement with its public cells cut off the end) and to a context descriptor (row 63), where versions 1 to 3 carry the digest of a whole statement. The rule's length is inside the hash so one commitment has one split, and the tag is not a statement's magic so the two kinds of commitment cannot be taken for each other. Version 4 carries its proof as version 3 does, deflated in the input (rows 23, 24, 42). Version 5 carries it as version 2 does, by digest, and every rule written for that carriage applies to it unchanged: resolution and recheck (15, 46), the mempool's decline of a reference it cannot resolve yet (48), submission with proofs (49), mining (50), and the bounds on a block's proofs section (54). The proposition is still 36 bytes and **no Ergo serialization format changed**. Versions 1 to 3 are unchanged and still accepted. **Not gated by height**: a node running this code accepts a version 4 or 5 spend from genesis, and a node running earlier code refuses the same spend, as an unknown proposition under rule 312 or as an unparsable script without it. A chain with both kinds of node splits at the first such spend, and creating a contract box needs nobody's permission, so every node of a network must run this code before any of them mines. A height gate would be a new chain setting and was not added; see the notes. `docs/contracts-design.md` section 4.2. | yes, new spend encodings | [E] |
| 65 | C4 | reserved var | Context extension variable `1` carries the context descriptor on the spend of a contract box, and variable `0` carries the rule there, where on a version 1 to 3 spend it carries the statement (`ModulusInterpreter.ContextDescriptorVarId`, `PublicInputsVarId`). Both are inside `bytesToSign`, so the transaction id covers them and a relayer cannot alter them. Nothing reads variable 1 on any other spend. Upstream reserves 126 and 127 only. | yes | [E] |
| 66 | C4 | spend rule | For versions 4 and 5 **the node assembles the statement** and the spender supplies no public cell (`ModulusInterpreter.verifyContract`, `ContractStatement`). In order, each a refusal at `PredicateBaseCost`: the rule and descriptor in the extension must hash to the box's commitment, before anything is parsed; the descriptor must parse (row 63); the rule must open with a statement header (`ZKFS`, version 1, i64 cells, `num_vars` 1 to 32, `num_public` 1 to 255) and `num_public` must equal the descriptor's count; and the statement that would result must be payable (row 67). Then each descriptor entry is evaluated against the spending transaction (`ContextFacts`), and the statement is the rule followed by each fact as a big-endian i64 at every one of the `2^num_vars` cells of its column, in descriptor order. The proof is verified against those bytes. The node reads four header fields at fixed offsets and parses nothing else of the rule; the verifier parses the rest and refuses a statement whose sections do not end where the cells begin. The `PredicateVerifier` trait and the C entry point are unchanged: the verifier is handed the digest of the assembled statement as the commitment it checks, the box's own commitment having been checked against the rule and descriptor first. Storage rent keeps precedence exactly as for versions 1 to 3 (row 20), so an expired contract box is collectable and none of this runs for it. Closes item 6 of `docs/verifier-boundary.md` for these versions: a proof is bound to every fact the descriptor names, and to nothing it does not name. | yes | [E] |
| 67 | C4 | spend rule | A contract spend is charged for the statement the node assembled as well as for the proof, at the proof's rate: `PredicateBaseCost` plus one unit per `BytesPerCostUnit` bytes of each (`ModulusInterpreter.contractVerificationCost`). The public cells are not in the transaction, so the block's size limit does not bound them and the box's author chooses `num_vars`. The statement's length is computed from the rule's header before any of it is allocated, and one longer than `(maxBlockCost - PredicateBaseCost) * BytesPerCostUnit` is refused unbuilt, the bound row 42 puts on an inflated proof: 3960000 bytes at the stock `maxBlockCost`. A rule can declare a cube of `2^32` rows in eighteen bytes. The rate is not a calibration: evaluating a descriptor is charged nothing of its own beyond the cells it fills. | yes | [E] |
| 68 | C4a | hardening | `NativePredicateVerifier.verify` refuses a statement before the library sees it unless the bytes after its header could hold the public cells that header declares: `num_vars` from 1 to 32, and `num_public * 2^num_vars * 8` no more than what follows the eighteenth byte (`carriesItsCells`). The library reserves a statement's public columns before it reads them, from those two counts alone, so a statement of forty-two bytes that declares a cube of `2^31` rows or `2^32 - 1` columns asked it for 16 to 96 GiB, and the failed allocation aborted the process: with the check switched off, the node's own binding takes down the JVM on such a statement `[E]`. Any box of versions 1 to 3 can be locked to the digest of one, so this was reachable by anyone who could submit a transaction. **No verdict changes** `[A]`, read from `statement.rs` at zkFOL `1f71015`: the library refuses `num_vars` outside 1 to 32 before reserving, and answers 0 when the cells it reserved for run out, so every statement refused here is one it refuses when it survives. What is let through is bounded by the statement's own length, which the transaction's size bounds. The contract path of rows 66 and 67 could not reach the fault and is unaffected. The library is unchanged and so is `chain.predicateVerifierId`; the same fault is still there for any other caller of `zkfol_verify`, and what a crafted proof against a well-formed statement can ask for is still not measured. `docs/verifier-boundary.md` section 6.1. | no: the same statements were refused, by a library that did not always survive refusing them | [E] |
| 69 | C4b | chain setting | `ChainSettings.contractsFromHeight`, optional and unset by default: a box of proposition version 4 or 5 is read as a contract only at or above the height a chain names, and never on a chain that names none. **Supersedes the last part of row 64**, which had the two versions active from genesis on any node with the code. Below the height such a proposition is exactly what it was to a node that did not know the versions, at both places on the consensus path that ask, through the one function `PredicateProposition.parseWhere`: `ModulusInterpreter.verify` leaves the box to the ErgoTree path, where it is an unparsable script that no proof opens and upstream's storage rent rule still collects, and rule 312 (row 61) counts it as locked by something that is not a predicate, so where that rule is on it refuses every spend of the box, a rent collection included. The height is read from the same pre-header at both. So a node with this code and a node without it agree about every block below the height, and a network can take the code first and name the height later. Naming a height is a fork of that network at that height: every node must have the same one. Set nowhere in this tree when the row was written: `testnet.conf` carries a comment and no value. Not gated: the mempool's question about a proof it does not hold (row 48) still asks after a version 5 reference below the height, which declines such a transaction where an older node would invalidate it; block validity is the same either way. | yes, where a chain sets it; no where it is unset, which restores the behaviour before row 64 | [E] |
| 70 | C5 | latent defect | **A block that carries a proofs section stops the chain.** Found on a devnet, not fixed in this phase. Such a block's header commits to the section in `unparsedBytes` (row 16), and `Header.toSigma`, which is upstream's line and which no Modulus change had touched, hands a script context every header with `unparsedBytes` empty. sigma takes a header's id from its bytes, so that header has another id in the context than on the chain, and `ErgoLikeContext` requires the newest header's id to be the parent the next block names, and each older header to be the parent of the one before it. The constructor throws, and it is run for every input of every transaction (`ErgoTransaction.verifyInput`). So nothing validates in the block after one with a proofs section: the miner refuses its own emission transaction, has no transaction left, and builds no block. Reached by the first version 5 spend on the devnet: admitted, relayed with its proof, mined in block 1057 and taken by a second node, after which node 1 mined nothing for as long as it was watched and refused an ordinary wallet payment in the same words `[E]` (`docs/contracts-devnet-run.md` section 9). Not specific to contracts `[S]`: a version 2 spend writes the same header bytes, and `main` at `269376e` has the same conversion. Versions 1, 3 and 4 put no section in a block and do not reach it. The fix is one line and is row 71, on a branch of its own. | yes: liveness. A chain that mines one referenced proof stops at that block | [E] |
| 71 | C5a | consensus fix | `Header.toSigma` hands a script context the header's own `unparsedBytes`, where upstream hands it none. **Closes row 70.** sigma takes a header's id from its bytes, so with them the header a context holds has the id the chain knows it by, `ErgoLikeContext`'s two requirements on the last headers hold again, and the block after one that carries a proofs section can be validated and built. One line. For a header with no unparsed bytes, which is every header of a chain that never mined a referenced proof, the call is byte for byte what it was. For a header that commits to a section, what a script reads from `CONTEXT.headers` changes: the id is the chain's and the unparsed bytes are there, where before the id was of a header nobody mined. No chain could have recorded the old reading, since no block followed such a header `[A]`. `ProofsHeaderContextSpec` holds it; on the line as it was, four of its five properties fail `[E]`. On the devnet that had stopped at block 1057, restarted with this jar: node 1 built 1058 at once; a node left on the old jar refused that block; a node emptied and restarted on this jar synced through 1057 and past it; a second proofs block was mined at 1134 and the chain went on, on both `[E]` (`docs/contracts-devnet-run.md` section 12). | yes: a chain that stopped at its first referenced proof now goes on. An unfixed node refuses the first block after one | [E] |
| 72 | C6a | consensus | **Rule 312 admits a pay-to-public-key input, from the height a chain reads contracts from. Narrows row 61.** An input whose proposition is the 36 bytes a wallet writes for a public key, ErgoTree header `0x00`, then `0x08`, `0xcd` and a compressed group element (`PublicKeyProposition`), passes `txNonPredicateProposition` beside predicates and the protocol's own propositions. It is then spent as on Ergo: the sigma verifier, a Schnorr proof over the transaction, Ergo's cost. Matched by bytes, nothing parsed. sigma's two other spellings of the same proposition, with a size field or with the constant in the tree's table, stay refused, and so does every other script. Read from `ChainSettings.contractsFromHeight` through `publicKeyInputsAt`, **with no new setting**: unset is never, so merging this changes no verdict on any chain, and below the height such an input is refused in the words row 61 gave it. What changes where it is on: a box can be owned on a predicate-only chain. Before, a miner's reward could be spent only into boxes nobody could spend again, a wallet's own change among them, and a contract had nobody to pay. Row 61's "every user box is a predicate" no longer holds from the height; "zkFOL is the only language anything is written in" does, a key being a single sigma proposition with no script around it. It also takes these boxes out of row 61's unspendable class: an expired one is collectable for storage rent from the height. The group's identity is a key whose secret everybody knows, so its box is anyone's, which a predicate anyone can satisfy already was. Where it activates it is a fork from a node that lacks it or was not told the height: the first block that spends such a box splits them `[E]`. | yes, where a chain has rule 312 on and names the height | [E] |
| 73 | C6b | spend rule | **A contract can ask who signed.** Descriptor kinds `0x20 SIGNED`, a key id of 32 bytes, and `0x21 SIGNEDBY`, a box and a register that holds one, evaluate to 1 if that key signed the spending transaction and to 0 if not. **Extends the format of row 63**, where `0x20` was reserved and refused; the other kinds are unchanged, and a descriptor without these two is byte for byte what it was. A key is known by `Blake2b256` of its pay-to-public-key proposition (`KeyId`), which is the value a `SCRIPT` fact yields for a box that key owns, so paying a key and requiring its signature name it alike, and a register can hold it where `REGWORD` reads it. **The signature travels with the proof**, because a context extension is inside the signed message and a signature of that message cannot be. What a version 4 spend deflates into its input, and what a version 5 spend names by digest in the proofs section, is one slot for each such entry, in entry order, and then the proof (`ContractSignatures`): `0x00` for unsigned, or `0x01`, a 33 byte key and a 56 byte signature. **Extends rows 64 and 66**: with n such entries the carried bytes have n slots in front, and with none nothing changes. Nothing that finds a referenced proof by its 32 byte digest changes (rows 44 and 48). In `ModulusInterpreter.verifyContract`, after the four checks of row 66 and before the facts are evaluated: the carried bytes must hold the slots, and every slot that says signed must be for the key its entry names, those bytes a group element, and the signature one `ErgoInterpreter.verify` accepts for that key's pay-to-public-key proposition over the transaction's bytes to sign. If not, the spend is refused at `PredicateBaseCost` and no proof is checked. An unsigned slot is no error and reads 0. Each signature checked adds what that verifier returns as its cost to the charge of row 67. Not gated on its own: the whole contract path is behind `contractsFromHeight` (row 69), which no network has named. | yes, for contract boxes, where a chain reads them | [E] |
| 74 | CP | spend rule | **A contract's rule may be a version 1 or a version 2 statement. Widens row 66.** `ContractStatement.shapeOf` took a rule only if the byte after `ZKFS` was 1. It takes 1 or 2 and refuses every other value. Version 2 is what zkFOL 0.7.0 writes, the public compiler line: between the header and the cells a lookup lost its chunk width and a section of permuted groups was added, and the eighteen bytes of header are laid out as they were `[S]` (`Zkfol.Uair.Wire` on both lines). Those eighteen bytes are all the node reads of a rule, so nothing else of rows 66 and 67 moves: the offsets, the bounds, the assembly, the charge. **Which version a chain's spends are written in is decided by the verifier it names.** A verifier library reads one version, checks it before anything else it parses, and writes it into its id from the same constant `[S]` (`statement.rs` on both lines: `zkfol-statement-v1/zinc-plus-66776a3` and `zkfol-statement-v2/zinc-plus-55bf115`). Rows 10 and 38 hold a node to the id its chain names. Run both ways: the version 1 library answered 0 to thirteen real version 2 statements with their proofs, and the version 2 library answered 0 to five real version 1 ones `[E]`. So on a chain whose verifier reads version 1, a version 2 rule was refused by the node at `PredicateBaseCost` and is now refused by the verifier at the charge of row 67, and the reverse on a chain whose verifier reads version 2. **No transaction changes from valid to invalid or back on any chain** `[A]`: that rests on each library refusing the other version, which was read and run and is the library's to keep. What the row makes possible is a chain that names the library built from zkFOL `claude/public-line`: there a version 2 contract spend opens, which no node could do before. Such a chain is another chain than one that names the version 1 library. Nothing here moves a chain from one to the other, and `testnet.conf` still names version 1. Boxes of versions 1 to 3 are untouched: the node never read their statement (`ModulusStatement`), so its version was always the verifier's alone. The guard of row 68 reads the same two counts at the same offsets in both versions and is unchanged; a crafted statement is forty-six bytes at version 2, and the same four shapes of sixteen abort the version 2 library `[E]`. | no, on any chain as it is configured. A chain that names a version 2 verifier is a different chain from one that names version 1 | [E] |
| 75 | CT | testnet config | **The testnet names the verifier of the public compiler line, and is a new chain from its first block. Supersedes row 38.** `chain.predicateVerifierId = "zkfol-native:zkfol-statement-v2/zinc-plus-55bf115"`, the id the library built from zkFOL `claude/public-line` reports of itself, where it was `zkfol-native:zkfol-statement-v1/zinc-plus-66776a3`. That library reads statement version 2, and its backend draws the projecting prime from the transcript where the old one fixed it `[S]` (`docs/contracts-design.md` section 11.1), which is what the move is for. Each library answers 0 to the other's statements `[E]` (row 74), and a box of versions 1 to 3 is locked to the digest of its statement, so no box made under the old id can be opened under this one. Nothing switches at a height and no node carries two libraries: the owner chose a restart from genesis over that (decision 16 of the design, answered 2026-12-13). Row 10 is the mechanism and is unchanged: a node whose library reports another id says so at startup and refuses every predicate spend. Rehearsed on one machine `[E]`: nodes with the new library carried a chain of 820 blocks with predicate boxes of versions 1, 2 and 3 spent in it, and a node with the old library followed for 726 blocks and refused block 727, the first that spends one (`docs/testnet-run.md` section 9). The genesis state digest is the one it was, because the verifier is not in the genesis state; it no longer tells the two chains apart, and row 76 is about that. `contractsFromHeight` is still unset. Changing the file restarts nothing: a network is restarted by its operators, with this jar, the new library and empty data directories. | yes: another verifier is another chain | [E] |
| 76 | CT | testnet identity | **Other network magic for the testnet's second chain. Supersedes row 33.** `scorex.network.magicBytes = [77, 79, 84, 50]`, ASCII `MOT2`, where it was `[77, 79, 68, 84]`, `MODT`. Chosen with row 75 and not asked for by name, so it is a commit of its own for the owner to keep or drop. The two chains have one genesis state. So the first chain's blocks are valid on the second up to the first that spends a predicate box, and its headers are valid throughout, since a header is checked without a verifier. Two nodes with different verifiers therefore share a chain until the first predicate spend, which was seen with the libraries one way round `[E]` (row 75: 726 blocks). The other way round, a restarted node that peered with a node still on the first chain would be offered more work, follow it, and build on the first chain's opening blocks where it was meant to start from nothing `[A]`; that was not run. With other magic the two drop each other at the handshake: `NetworkController.handleHandshake` closes a connection whose `SessionIdPeerFeature` carries another network's magic `[S]`, and a node of the old release exchanged a handshake with a node of this one and was dropped, 14 times in a minute, at no height and with no peer, while two nodes of the old release peered with each other `[E]`. It does not cover a node of this release started on a first-chain data directory, which speaks the new magic: an empty directory is the operator's step for that. | no: nothing a node validates changes. It decides which nodes talk, which row 33 marked yes | [E] |
| 77 | CT | testnet config | **The testnet reads contracts from its first block.** `chain.contractsFromHeight = 1` in `testnet.conf`, where it was unset. The owner's decision, asked by name after the rehearsal of rows 75 and 76 and answered 2026-12-13. It is the one height row 69 gates on, so three things are on together from block 1 of the testnet's second chain: a box of proposition version 4 or 5 is a contract (rows 64 to 67), rule 312 admits an input under a bare public key, which is what a wallet's change is (row 72), and a descriptor may ask who signed (row 73). The first chain named no height and read none of it; rows 69, 72 and 73 say of their day that no network had named one. No code changed. Both test configurations layer over this file, so both pin `contractsFromHeight = null` beside the pin row 61 put there for rule 312, and `TestnetChainSettingsSpec` now holds what the file itself says. The genesis state digest is the one it was `[E]`. Rehearsed on one machine, from genesis to block 908 `[E]` (`docs/testnet-run.md` 9.7): a wallet's second payment, which spends its own change, was mined where the configuration before this row refused it; predicate boxes of versions 3 and 2 were spent as before; and the devnet's three drivers for contracts under rule 312 ran with the testnet's ports and prefix, twice each, with 27, 29 and 76 checks as expected every time and boxes of versions 4 and 5 among them. A node of the jar built before this row, with the same verifier and magic and no height, followed 724 blocks and refused block 725, the first with an input under a public key. Every operator needs the same file. | yes | [E] |
| 78 | CH | header rule | **Rule `hdrTooOld` reads a parent's height from the parent header, where upstream read it back from the height index.** `HeadersProcessor.validateChildBlockHeader`: `fullBlockHeight - parent.height < keepVersions`, where it was `heightOf(header.parentId).exists(h => fullBlockHeight - h < keepVersions)`. One line, on branch `claude/header-race`, which is separate from the testnet's restart. The index holds a header's own `height` and nothing else (`toInsert`), so the two agree wherever both exist `[S]`, and `HeaderParentHeightSpecification` holds that for headers on the best chain and off it `[E]`. They differ in one state. `HistoryStorage.insert` writes a header to one store and then its indexes to another, and the rule is also asked about a header that has just arrived, on the synchronizer's thread while the view holder writes (`ErgoNodeViewSynchronizer.validateAndSetStatus`). A child judged between the two writes found its parent and no height for it. The rule is fatal, so the child was marked invalid in the delivery tracker, for `invalidModifiersCacheExpiration`, four hours by default, and the peer that sent it was penalized. Seen once, in a rehearsal with three mining nodes: a header its peers held as valid was refused with `... <config.keepVersions>. None`, and that node then mined a fork of its own `[E]` (`docs/testnet-run.md` 9.5). The spec builds that state, a parent stored and its indexes not: against upstream's line the child is refused with that message, `None` included, and with this line it is applicable `[E]`. The boundary is where it was: a header whose parent is exactly `keepVersions` below the best full block is refused and one block nearer is not, before the change and after `[E]`. Rule 209 is fatal and not disableable, which upstream's registry calls consensus-critical, so this is a row and not a note. It reads the node's own best full block and its own `keepVersions`, so it never decided what is valid on a chain, and the mark it left was in memory and not in history: a node with this change and a node without it agree about every header and every block `[A]`. Not changed: why a restart did not bring that node back, `ErgoHistoryReader.commonPoint` (notes). | no: it is what one node will still take onto a fork, from that node's own height and setting `[A]` | [E] |
| 79 | CT | testnet config | **The testnet names the library whose backend refuses a crafted proof instead of ending with it. Amends row 75.** `chain.predicateVerifierId = "zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e"`, where row 75 named `...-55bf115`. The library is built from zkFOL `claude/public-line` at `c3df89a`, which pins the Zinc+ backend to `ad21f9e` of `Modulus-zkFOL/zinc-plus`, a fork of `mariari/zinc-plus`: `55bf115` and three commits. At `55bf115` three paths of the verifier end in an allocation that fails, and a failed allocation aborts the process, so the library ended the JVM that loaded it: the proof decoders reserved counts read off the proof before reading what they count; the Merkle path walk of the Zip+ opening wrapped a leaf count above 2^63 to a split of zero and grew without end; and the lookup verifier sized an eq table by a witness length the proof's meta named unchecked. The first two were run, the second by changing eight bytes of a real proof, since the leaf count is not absorbed into the transcript `[E]`; the third is argued from the code `[A]`. With `ad21f9e` the decoders grow as they read, the walk is at most 64 steps, and a group's witness length must be the trace's rows (`docs/verifier-boundary.md` 6.3). **An honest proof is answered as before** `[A]`: no change touches a value an honest prover writes, every prover writing the witness length as the trace's rows `[S]`; the thirteen real version 2 spends verify and their tampered forms are refused case for case; and a node with the new library synced from genesis a chain mined by the old one, a predicate spend in it `[E]`. So this is not another chain. Rehearsed on two devnet nodes `[E]` (`docs/devnet-evidence/verifier-move-rehearsal.txt`): the new library's node answered HTTP 400 to three spends carrying crafted proofs and stayed up, then accepted the honest spend of the same box; the old library's node, sent one of them, died with `memory allocation of 8589934592 bytes failed`. Row 10 is the mechanism and is unchanged: a node whose library reports another id refuses every predicate spend, so an operator replaces the library and this file together. Not fixed: the first chain's library, which no configuration names now; and the work a crafted proof's bytes can ask for, which is bounded by its size. | yes: the library answers every predicate spend. Honest spends are answered as before; a crafted one is refused where it ended the node | [E] |
| 80 | CR | test | `ErgoNodeViewHolderSpec`'s "txScriptFailure carries failing transaction id" spends a box the genesis block made that anyone can spend, found by its `TrueTree` script, where it spent the first box by id in the state. That first box was the genesis state's treasury box, which the test prover cannot sign for, whenever its fixed id `2347cf01...` sorted below every box the genesis block made: 1 start in 300 when measured `[E]`. The block meant to be valid was then refused with `MalformedModifierError` `(false,545)`, CI attempt 3's failure on main `9e685a9`. The test is upstream's, unchanged at the fork base `[E]`. Test-only: no production code, no assertion weakened. | no | [E] |
| 81 | CR | test | The node tests' generated states, `boxesHolderGen` and `boxesHolderGenOfSize`, give every box at least `BoxUtils.sufficientAmount(extendedParameters)`, 1,351,680 nanoERG under the test parameters, which is what `validUnsignedTransactionFromBoxes` gives each output; they drew from `validValueGen`, whose floor is 800. A generated state holds no emission box, so the first transaction of each block built from it spends one or two of its boxes and nothing else, and when that was a single box below the minimum (about one box in 7,000), building the block threw `IllegalArgumentException: requirement failed` from the generator's unnamed `require(inputSum >= minValue)`. That is CI attempt 2's failure of `ErgoSanityUTXO` "StateTests: application after rollback is possible", and any test building blocks from these states could meet it. With such a box first by id, 11 of 20 builds threw exactly that `[E]`; after the change, 0 of 50,000 sampled boxes are below the minimum `[E]`. The generators are upstream's, unchanged at the fork base `[E]`. Test-only: no production code, no assertion weakened. | no | [E] |
| 82 | CR | test | In `ErgoNodeViewSynchronizerSpecification`, the second fixture waits until the view holder has started before a test runs, and two tests have the view holder apply their chains itself, "receiving out-of-order header should request it again" and "apply continuation header from syncV2 and download its block", where they appended them to a second `ErgoHistory` opened over the holder's directory. The two histories share one LevelDB through `StoreRegistry`, but each `HistoryStorage` caches an index value once it has read one, so whenever the holder read its best header id between two appends, it kept the older id. The out-of-order test's holder then set the header aside in its headers cache instead of trying it, and the header stayed `Received`, CI attempt 1's failure; the continuation test's synchronizer, which looks for the continuation by the holder's best header id, found none and asked for no block sections, which a loaded run here showed. Forced, the holder reports height 1 after both appends while a fresh history reports 2, and the header stays `Received` for 5 seconds `[E]`. Waiting for the holder also means it always starts from the empty directory the fixture leaves, where before it could find the test's files and restore from them. The tests and the fixture are upstream's, unchanged at the fork base `[E]`. Test-only: no production code, no assertion weakened. | no | [E] |
| 83 | CR | test | The same spec's `withFixture` hands the synchronizer its 1000-header history only after the view holder has answered the synchronizer's start-up request, which it makes sure of with an `Identify` to the synchronizer and one `GetNodeViewChanges` of its own to the holder. On start the synchronizer asks the holder for its history and keeps whichever history arrives last, and the holder's answer is its own empty history, so whenever that answer arrived after the fixture's history, a test compared the peer's chain with an empty one. "SyncInfoSpec V2 - forked peer" then sent no `Inv` and timed out, CI attempt 2's other failure. Forced, history first and answer after: 3 of 3 runs time out with CI's message; answer first: 3 of 3 send the `Inv` `[E]`. The fixture is upstream's, unchanged at the fork base `[E]`, and every `withFixture` test in the spec now starts in this order. Test-only: no production code, no assertion weakened. | no | [E] |
| 84 | MI | miner | **The internal miner keeps one search going, where upstream's thread kept one more for every candidate it had been given since its last solution.** `ErgoMiningThread.mining` takes a fourth argument, `searching`: whether a `MineCmd` of the thread is on its way. A candidate that replaces another sends a `MineCmd` only if none is, a search that finds a solution ends, and the next candidate starts one. Upstream sent a `MineCmd` for every new candidate, beside the one already going round. Each one searches a batch of 1000 nonces and the actor takes one message at a time, so more of them add no hash rate. Each stood in the mailbox ahead of the poll's answer that carries the next candidate, and each found and sent again a solution that another had found, since a `MineCmd` that finds one leaves the nonce where it was. `ErgoMiningThreadSpec` plays the generator to a thread: against upstream's file a solution arrives more than once after six candidates, and a seventh candidate waits behind five searches of the sixth; with this change it arrives once and the seventh waits behind one search at most `[E]`. On a chain of three mining nodes, the release's node 1 sent 1113 solutions for 204 blocks in runs of up to 22 (`docs/testnet-run.md` 9.9), and with this change the three miners sent 72, 67 and 73 for 72, 65 and 71 blocks, the other four refused once each as stale `[E]` (9.10). The file is upstream's, and the same on upstream's master `c1a69f6` and its branches `v6.0.9`, `v6.0.10` and `v6.0.11` as fetched on 2026-12-15 `[E]`. | no: the thread chooses which nonces a node tries and how often it sends what it found, and judges nothing | [E] |
| 85 | MI | miner | **A solution that fits no candidate the generator holds is refused with an error, where upstream's handler ended on `cachedPreviousCandidate.get`.** `CandidateGenerator`'s handler for an `AutolykosSolution` completes a block from its current candidate and, if that block's proof of work fails, from the candidate before. There is none once a block has been applied, since `FullBlockApplied` clears both, and upstream took it with `.get`: `NoSuchElementException` in `receive`, the actor restarted without its candidate, the sender unanswered. The reply is now `StatusReply.error("Invalid solution for current candidate and no previous candidate available")` and the state is kept. The wording is upstream's on its unreleased branch `v6.0.10` (`0053467`), which treats this case the same way inside a larger rewrite of the handler; nothing else of that rewrite is taken, and the branch that drops both candidates when a solution fits neither of two is as it was. `CandidateGeneratorSolutionSpec` runs a generator under `CandidateBoundPowScheme`, a proof of work for tests in which a solution fits one candidate only, where the fake scheme of the test settings takes any solution for any candidate: against upstream's handler two of its five tests end on `None.get` at `CandidateGenerator.scala:259` and get no answer, and with this change all five pass `[E]`. On a chain of three mining nodes the release's node 1 ended this way 822 times in 101 minutes (9.9); with this change no generator did, and four stale solutions were refused `[E]` (9.10). `/mining/solution` hands a solution to this handler without the API key, but only on a node with `useExternalMiner = true` `[S]`, which a node that mines with its own thread is not. | no: it is how a node answers its own miner; no header, block or transaction is judged differently | [E] |
| 86 | MI | miner | **`CandidateGenerator.getBlockMiningTimeAvg` gives zero for fewer than two timestamps, where upstream's threw `MatchError` for exactly one.** The generator calls it once, when it starts, for a line in its log. A chain of one block gives one window of one timestamp, upstream's pattern wanted two, and a generator that throws while it starts is restarted to throw again. So a mining node whose chain holds exactly one block could not start its generator until another miner made the second block, and for the first miner of a network nobody does. Not met in a rehearsal: the first blocks of a chain come a fraction of a second apart. Met by row 85's test run against upstream's handler, which restarts the generator on a chain of one block: 177,121 `MatchError`s and about 400 MB of log before the test gave up `[E]`. The change is the one on upstream's unreleased branch `v6.0.10`. `CandidateGeneratorPropSpec`, upstream's file, gains a property for one timestamp and for none, which fails with the `MatchError` against upstream's code, and `CandidateGeneratorStartSpec` stops the generator of a chain of one block, starts another as a restart would, and gets a candidate on that block `[E]`. | no: the value goes into a log line and nowhere else | [E] |
| 87 | AN | network | **A node announces a block it has mined once it has applied it, where upstream announces it the moment it is mined.** `ErgoNodeViewSynchronizer` sends the `Inv` for a mined block's header and sections on `LocalBlockApplied`, and nothing on `NewBlockMined`, which `CandidateGenerator` still publishes. Upstream has sent them on `NewBlockMined` since its `82d7f87` ("immediately announce a new block before validation", in the fork base), which is before the node's own view has written the block. A peer asks for the sections as soon as it has the header, `modifiersReq` answers with what history holds by then and leaves the rest out, and the peer asks again only after `scorex.network.deliveryTimeout`, 10 seconds, on a chain whose blocks are 10 seconds apart. Before `82d7f87` upstream announced every block when it was applied, under `FullBlockApplied` `[S]`, so this is upstream's earlier order for a node's own blocks. Three nodes mining on one machine, heights 531 to 640 at one difficulty: with upstream's order 74 of 110 heights held a second block and a block took a median of 20.05 seconds from its miner to another node; with this one, 1 of 110 and 0.05 seconds, and the same miners made a block every 5.87 seconds where they had made one every 10.24 `[E]` (`docs/testnet-run.md` 9.11). What it costs: the announcement waits for the miner to apply its own block, a median of 13 ms and at most 116 ms in that run, whose blocks held one transaction; a block of many predicate spends will wait longer `[A]`. A block that loses its race at its own miner is not announced by it, as before `82d7f87`. Five of upstream's properties in `ErgoNodeViewSynchronizerSpecification` said the old order and now say this one, and three of them fail against upstream's handler `[E]`. Upstream's unreleased `v6.0.9` keeps the early announcement and answers from a copy of the mined block until history has it; that is more code and not released, and was not taken. | no: it is when a node tells its peers of its own block; no header, block or transaction is judged differently, and nodes of the release ran beside nodes with it on one chain `[E]` | [E] |
| 88 | AN | test | `CandidateGeneratorSpec`'s "ignore cached candidate when forced = true" asks for its first candidate until it is the one built on the block the test mined, where it asked once after its probe had seen that block applied. The generator hears of an applied block on a subscription of its own and can come to it after the probe has seen its copy. A request that arrived in between was answered with the old candidate, which the generator then cleared, so the next request got a new one and "the exact same cached candidate" compared two. CI on `main` at `572275d` failed on that once: `1797348082715 was not equal to 1797348082691 (CandidateGeneratorSpec.scala:983)` `[E]`. Nothing of rows 84 to 87 is on that path `[S]`. An earlier commit of this fork, `5b573fc`, had the test wait for the probe's copy, which narrowed the window and left it open. Test-only, no assertion weakened. The spec is 20 of 20 with it `[E]`; the race was not reproduced here. | no | [E] |
| 89 | PD | network | **A request for a `MempoolProof` ends when the proof is delivered and when it is not, and a node does not ask for a proof it has.** In `ErgoNodeViewSynchronizer`: `proofsFromRemote` closes the request in the delivery tracker; `CheckDelivery` forgets an undelivered mempool proof the way upstream forgets an undelivered transaction, where it took the block section path and asked again; the `Inv` branch asks only for a proof that is neither staged nor already asked for, and `announceProofs` stages the proofs of a transaction the pool takes, so that a proof the node took with its transaction counts as held; and `processSpam` drops a mempool proof nobody asked for without penalizing its sender, as it drops such a transaction. Before, a delivered proof left its request open and every node asked a peer for it again every `deliveryTimeout` without end, because the count of checks only grows while nothing arrives and the proof arrived each time (`docs/outstanding-actions.md` item 14). Upstream has no mempool proof (row 47), and its `CheckDelivery` and `processSpam` gain one case each. No rule of the chain and no change to the wire format. `MempoolProofDeliverySpec`: 6 properties, 5 of which fail without the change. |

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


## Phase 3 notes

The devnet run is documented in `docs/devnet-run.md` with raw captures in
`docs/devnet-evidence/`. Consensus parameters were deliberately left alone:
`minerRewardDelay` stays at Ergo's 720 and the run waits for it rather than
shortening it, because waiting costs less than a divergence.

The Phase 1 pending entries are now resolved as follows.

- **Soft-fork trap: narrowed, not closed.** Row 8 removes it for every predicate
  spend with a non-empty proof. An empty-proof spend is still delegated to
  `ErgoInterpreter` so storage rent survives, and upstream's recovery path from a
  throwing storage rent check can still reach the ErgoTree path. Unreachable on a
  chain that never disables a validation rule. The durable fix, refusing
  rule-disabling votes, is not done.
- **Storage rent: preserved.** `ModulusInterpreter` delegates every empty-proof
  spend to `ErgoInterpreter`, so `checkExpiredBox` and its context variable 127
  discriminator are untouched rather than reimplemented.

## Measured proof size, and what it forces

zkFOL proofs measured through the real Zinc+ prover `[E]`, harness in
`native/zkfol_zinc_plus/src/measure.rs` of the zkFOL repository:

| rows | proof_bytes | fits the 65535 byte input proof field? |
|---|---|---|
| 64 | 40680 | yes |
| 256 | 56624 | yes, barely |
| 1024 | 100216 | **no** |
| 4096 | 260944 | **no** |

Entries 3 and 6 of the table above assume a proof fits `Input.spendingProof.proof`
with no serialization change. **That assumption does not survive measurement** for
anything beyond a few hundred trace rows. The encoding is still correct and still
needs no format change; the field is simply too narrow to hold a real proof.

No change has been made in response. Every available fix (widening the length
prefix from `putUShort` to `putUInt`, moving proofs into their own block section,
raising `MaxBlockSize`) is either a serialization change or a consensus parameter
change, both of which need sign-off. Recorded here so the gap is visible rather
than discovered later.

Verification latency is the good half: 2.6 to 6.0 ms up to 1024 rows, inside the
single digit millisecond budget the `PredicateVerifier` contract assumes.


## Phase 4 notes: proofs beside the transactions

Measurement showed the input proof field is too narrow for real proofs (see the
section above). The response is to carry proofs in their own block section rather
than to widen the field, because that also removes proofs from the block's
transaction budget, which widening does not.

Rows 13 to 15 are the half of that change which lives in validation: the section,
the referenced proposition format, and resolution. They are built and tested.

The delivery half is **not** built: committing the section to the block, relaying
it over P2P, carrying proofs through the mempool, and gathering them during block
assembly. Until that exists a version 2 spend cannot actually travel the network,
so nothing on the devnet uses it yet and the devnet result in
`docs/devnet-run.md` is unaffected. `docs/outstanding-actions.md` item 1 is the
handoff, including the one design decision still open: whether the section is
committed through a reserved `Extension` key, which needs no header change, or
through a new `Header.proofsRoot`, which is structurally correct but changes the
PoW preimage.


## Measured on real predicates

The proof sizes recorded above came from a synthetic trace at the Rust layer,
because the Elixir frontend could not be built. It can now, and real predicates
confirm them `[E]`:

| predicate | proof_bytes | verify_ms |
|---|---|---|
| `power(8)` | 40916 | 0.8 |
| `fibonacci(8)` | 35340 | 0.6 |
| `hop(16)` | 112886 | 1.8 |

The roughly 40 KiB floor is real, and a 231 step predicate already exceeds the
65535 byte input proof field, which is what rows 13 to 18 exist to solve.

Verification latency is the good news: 0.6 to 1.8 ms, inside the single digit
millisecond budget the `PredicateVerifier` contract assumes, so the flat cost of
10000 in row 9 can now be calibrated against a measurement rather than a guess.
That calibration is not done; the number is unchanged.


## The four consensus hazards, closed (2026-09-13)

Rows 9, 10, 19, 20 and 21 land together. Each was a hazard named in
`docs/outstanding-actions.md` and left open because closing it changes consensus
behaviour, a dependency, or an architecture, which the brief says to ask about
first. All four were authorised.

What each was worth:

- **Row 19** was the one that mattered. `VotingSpecification`'s own fixture
  proposed `CheckValidOpCode -> ReplacedRule(...)`, and `CheckValidOpCode` is
  exactly the rule that rejects a predicate proposition's `0xBC` marker. That
  test was, unintentionally, a working description of the attack: pass the vote
  and every predicate box on the chain becomes spendable with no proof.
- **Row 20** closes the last path to the same outcome that did not need a vote.
- **Row 10** turns a silent disagreement about validity into a loud refusal.
  Fail-closed in every direction: no registration, a mismatch, or a chain that
  names no verifier all mean every predicate spend is refused.
- **Row 9** replaces a guess with a measurement, and replaces a flat price with
  one shaped like the cost it is paying for.
- **Row 21** is the mildest: legibility for wallets and explorers, and a stock
  Ergo node refusing an address it could not spend from.

Row 20 is now covered, by moving the context rather than the box:
`UpcomingStateContext` is a case class over a `predictedHeader`, so a
`CPreHeader` at height 1051210 gives an expired-box fixture that `ergo-core`'s
fixed-height constants do not.

The properties pin one admission and three refusals. The admission is the one
that matters and nothing had tested it: **an expired predicate box is still
collectable for storage rent**, against a verifier that rejects everything, so
the admission can only have come from upstream's rent rule. The refusals are a
rent spend naming an output that does not exist, one whose index is not a
`Short`, and an empty proof with no variable 127 at all.

What the refusals do not show, stated in the spec rather than implied: they
refuse whether the guard is present or not, because row 19 makes the soft-fork
path the guard protects against unreachable. No test on this chain can
distinguish the guard from the fall-through. Its value is that row 19 could be
weakened and this would still hold.


## Contracts phase 2 notes (2026-12-11)

Rows 62 and 63 are the first code of `docs/contracts-design.md`, approved the
same day. `C2` in the phase column is that document's phase 2; its phases are
numbered apart from the ones above.

**No serialization format was changed**, no dependency was added, no consensus
parameter was touched and nothing was deleted. Nothing on the validation path
calls the new code. `ModulusInterpreter`, `PredicateProposition` and
`ErgoTransaction` are untouched, so a node built from this tree accepts and
refuses exactly what one built from `269376e` does.

Row 63 is recorded now although it binds nothing yet, for the reason rows 4 and
5 were. Once a proposition version reads a descriptor, every choice in it is
frozen for the boxes that exist, and the choices were made here. The ones a
reviewer might make differently, and what each costs to change later:

- **The count is one byte**, so a rule reads at most 255 facts. A 32 byte
  quantity is eight of them, so that is about thirty digests. Vesting uses 55.
  Widening it is a descriptor version 2.
- **What is not there reads as 0**, and so does a quantity that is negative as
  the JVM holds it. The alternative, refusing the spend, would stop a rule with
  two ways to be spent from listing a fact only one of them has. The price is
  that 0 and absent are one value, and a rule that cares asks for a count too.
- **Registers are read strictly**: a constant `Coll[Long]`, or a constant
  `Coll[Byte]` of exactly 32 bytes. Every leniency is a second box with the same
  facts.
- **Nothing about the block is a fact.** A proof is fixed bytes, so a fact that
  moved with the height would make a transaction valid in one block only. "Not
  before height T" is read off an output's creation height, which Ergo's
  `txFuture` rule already holds at or below the height of the including block.

One thing the design had wrong and this phase found by running it. The script
fact was specified as `Blake2b256(propositionBytes)`. sigma keeps the bytes a
proposition was read from, accepts a length written longer than it need be,
and writes its own spelling back out, so the bytes as held differ between the
node a transaction arrived at and a node that read it from a block. Executed in
`ContextFactsSpec`: one output parsed from two spellings gave two script facts
under the first definition, and gives one now that the fact is taken over what
the node writes. A predicate proposition was never affected, because sigma does
not parse one and returns the bytes it read. The code already on the validation
path was not affected either `[S]`: `ModulusInterpreter` reads those bytes to
recognise a predicate proposition, which no spelling of a script sigma can
parse is, and rule 312 compares them against bytes this node wrote itself,
which a second spelling can fail to match and cannot come to match.

What was run is in the phase report and the commit messages, not here.

The rows the design numbers 64 to 70 are approved and not written. Each is
written with the phase that builds it.

## Contracts phase 3 notes (2026-12-11)

Phase 3 of `docs/contracts-design.md` is the compiler's half and adds no row.
In this tree it changed tests, a test resource and documents only: nothing
under `src/main` moved, so a node built from this tree accepts and refuses
exactly what one built from `269376e` does.

Two things it settled that rows 64 to 67 will have to say when phase 4 writes
them. A contract's trace is one row, because the node fills a column with one
number; a rule that recurses is refused by the compiler and the node need not
know. And the compiler puts the rule's presence in column 0 and binds it to
`ONE` for every rule, which the node does not and cannot check.

## Contracts phase 4 notes (2026-12-11)

Rows 64 to 67 are the first consensus change of `docs/contracts-design.md`:
a node built from this tree accepts spends that one built from `269376e` refuses,
and refuses none that one accepts. `C4` is that document's phase 4. The format
changes were approved with the design (its decision 3) and are the ones its
section 10 listed under these numbers.

**No Ergo serialization format was changed**, no dependency was added, no
consensus parameter was touched and nothing was deleted. The verifier library,
its C entry point and `chain.predicateVerifierId` are as they were: a contract
spend reaches the same `zkfol_verify` with a statement the node wrote.

**Activation is the open point.** Row 64 is not gated by height, which follows
what was done for versions 2 and 3 (rows 15 and 23) and not what was done for
rule 312 (row 61, `predicateOnlyFromHeight`). The difference between the two
precedents is who is affected: 2 and 3 were added before there was a network to
split, and rule 312 would have broken every chain that did not opt in. Versions
4 and 5 break no chain that never sees one, and split any chain that does while
its nodes disagree about the code. For a testnet whose operators upgrade
together that is the same position as before. For anything else it wants a
`contractsFromHeight` beside `predicateOnlyFromHeight`, which is a new consensus
setting and so the project owner's to ask for.

What the node now trusts the compiler for, and cannot check: that column 0 of a
rule is its presence, and that a rule's trace is one row. Both were settled in
phase 3 and neither is a rule of the chain. A box whose author gets either wrong
is that author's box: the node still verifies exactly the statement the
commitment and the transaction determine.

The limits that are frozen for boxes that now can exist: 255 facts to a
descriptor, eight words to a 32 byte value, one row of trace, and the fourteen
kinds of row 63. Kind `0x20` stays reserved and refused.

What was run is in the phase report and the commit messages, not here.

## Row 68 notes (2026-12-11)

Row 68 is not part of the contract design and was not in its plan, which is why
its phase reads `C4a` and not `C4`. The fault it closes was found while reading
the library's parser to bound `num_vars` for row 66, and is in code that
predates the contract work: versions 1 to 3 reach it on `main`. It is on its own branch, after phase 4, so that it can be taken
without the phases or left out of them. It changes one file under `src/main`,
`NativePredicateVerifier.scala`, and adds no setting, format or dependency.

`statement_shapes.py` still exits 1 after this row, correctly: it calls the
library directly, and the library is as it was.

**2026-12-14: the library has its own guard, and a proof can still end it.**
The fix row 68 left wanted in the library is made in zkFOL, on the topic
`claude/guard-public-cells` from the commit that introduced the reservation,
and merged into `claude/public-line` at `05801cf`. The library of that commit
answers 0 to all sixteen shapes of `statement_shapes.py` and reports the same
id, and the node's Modulus specs pass against it `[E]`. Row 68 stays in
front of it: the first chain's library does not have the guard. The same day
showed that the backend's proof decoder reserves memory from counts the proof
declares, and a node sent a spend whose real proof had one count changed died
with `memory allocation of 103079215080 bytes failed` `[E]`. No check of the
statement can see that, and this tree does not fix it. `docs/verifier-boundary.md`
6.2 has both, and three ways to close the second.

## Row 69 notes (2026-12-11)

Asked for by the project owner on reading the phase 4 report, which had left
activation open (decision 10 of `docs/contracts-design.md`). `C4b` is after
contracts phase 4 and before phase 5, on a branch of its own.

The setting is a new consensus setting and the only one the contract work adds.
It follows `predicateOnlyFromHeight` in shape: optional, a height, off when
unset. It differs in what "off" protects. Rule 312 is off by default so that
chains which never wanted it keep Ergo's behaviour. This is off by default so
that merging the code changes no verdict on any chain, the testnet included,
until that chain's operators agree a height.

What "exactly what it was" was checked against: below the height a version 4 box
and a box of a version nobody knows are answered alike, with rule 312 on and
off, and a verifier that would say yes is never asked `[E]`
(`ContractValidationSpec`). That is a comparison inside one build. A node built
from `269376e` was not run beside it.

## Contracts phase 5 notes (2026-12-11)

Phase 5 is a devnet run and its tooling: `devnet/vesting-e2e.sh`,
`devnet/vesting.exs`, the `vest` command of `devnet/ModulusTx.scala`, and three
switches on the devnet's own scripts. It changes no file under any `src/`, so
it adds no deviation of its own. The run is `docs/contracts-devnet-run.md`.

Row 69 said the setting was named nowhere in this tree. It still is not named
by any network's configuration. `devnet/make-configs.sh` now writes
`contractsFromHeight` into the configs of a devnet run when `CONTRACTS_FROM` is
given, for the nodes `CONTRACTS_NODES` lists, and the run used 800 on two nodes
of three. The third, left without it, refused the first block that spent a
contract box `[E]`, which is the fork row 69 says a disagreement about the
height is.

Row 70 records a defect, as row 45 did, and adds no deviation: it is what an
upstream line does once rows 16 and 17 give it something to drop. It was not
found by any test. The specs that cover the proofs section build a block and
stop; none builds the block after it. The devnet found it because a devnet
mines the next block.

What the earlier record shows about it: `docs/testnet-run.md` section 8.7 has a
version 2 spend in block 995 of a testnet, on a jar with the same conversion
and the same sigma `[S]`, and a fresh node syncing "all 996 blocks". It does not
say whether a block followed 995. On the code as it is, none can `[E]`.

## Row 71 notes (2026-12-11)

`C5a` is after contracts phase 5, on a branch of its own
(`claude/header-proofs-id`), as row 68 was after phase 4. It was not asked for.
It is here because row 70 leaves versions 2 and 5 usable for one block, and the
owner should be able to see the repair beside the fault before deciding. It
changes one file under `src/main`, `Header.scala`, and adds one spec.

It is a fork from every node that does not have it, in the only place the two
could differ: the block after one with a proofs section. A node without the fix
cannot validate that block, and was seen not to `[E]`. So on a network that has
never mined a referenced proof, which is every network there is today, taking
the fix changes no verdict, and nodes with and without it agree until the first
such block. After it only nodes with the fix go on.

Why upstream's line was not simply kept: there is no reading of it under which
a Modulus chain with a proofs section works. The alternatives were to keep the
commitment out of the header, which undoes rows 16 and 51 and the proof of
work's hold on the section, or to stop sigma from checking the headers it is
given, which is sigma's code, outside this tree.

Not done: sigma itself was not read for what else it derives from a header's
bytes. A script that calls `checkPow` on a header, or serializes one, now sees
the header that was mined, which is what such a script would want `[A]`. No
script on any Modulus network reads `CONTEXT.headers` today `[A]`.

## Contracts phase 6 (a) notes (2026-12-11)

`C6a` is the first half of the design's phase 6, approved by the owner together
with taking row 71, which this is built on.

**The height.** The approved row said that rule 312 would admit the shape and
said nothing of when. Row 69 came after that approval and for a reason that
applies here unchanged, so the shape is admitted from the same height and
through no new setting. That is a choice made in this phase and recorded as
decision 13 of `docs/contracts-design.md` for the owner to confirm. Until a
network names the height, nothing here has changed a verdict anywhere.

**What was run.** `PublicKeyInputSpec`, whole transactions through
`statefulValidity` with signatures from `ErgoSignature`. Every Modulus spec with
the native verifier at Scala 2.12.20, 2.13.18 and 2.11.12: 267 passed, 0
failed, 5 cancelled each. `ergoCore/test` without the library at the same
three: 366 passed, 0 failed, 14 cancelled, 2 ignored each. The node suite at
2.12.20: 819 passed, 0 failed, 2 ignored `[E]`. Fourteen faults, fourteen
caught. And a devnet with rule 312 on from height 1, which is
the testnet's setting and which no devnet run had used: the wallet's own box
refused below the height in the rule's words and spent from it, a contract
spend with its fee paid and signed for by a key, the payment spent by its
beneficiary, and a node not told the height refusing the first block that spent
an owned box `[E]` (`docs/contracts-devnet-run.md` section 13).

**What the devnet run does and does not add.** It is the first run of anything
under rule 312 with the zkFOL verifier in place, and it shows the two things
phase 5 could not: where a contract spend's fee comes from on such a chain, and
that what a contract pays can be spent again. It does not show a wallet that
knows the rule. The node's wallet was not changed. Below the height it holds
change it cannot spend and its box selection does not know that `[A]`; the run
avoided the question by funding from the miner's reward, whose proposition is
the protocol's own.

**One spelling.** A box written with sigma's other spellings of a public key
stays in row 61's unspendable class. Nothing in this tree writes one: the
wallet, the address encoder and `ErgoTree.fromSigmaBoolean` all write the 36
bytes `[E]`. A sender who built such a box by hand would lose it.

## Contracts phase 6 (b) notes (2026-12-12)

`C6b` is the second half of the design's phase 6. It is built in both
repositories: the node here, and the compiler on zkFOL branch
`claude/contract-signed` at `de5b78a`, which writes the two kinds and builds
the vectors `signed-whole` and `signed-register`.

**Where the build departs from the sketch that was approved.** The design said
a descriptor entry names a key "33 bytes inline, or a register of a box", with
the signature "in the proof field, beside the proof". Three things were settled
in building it, each recorded as decision 14 of `docs/contracts-design.md` for
the owner to confirm.

- *A key is named by 32 bytes, the digest of its pay-to-public-key proposition.*
  No fact can read 33 bytes, so a key held in a register as itself could be
  signed for and never compared. As a digest it is what `SCRIPT` and `REGWORD`
  already read, and the spender supplies the key itself in the slot.
- *The slots are inside what carries the proof.* In the input's field as such,
  a version 5 input would no longer be exactly its proof's digest, and four
  places find a referenced proof by that shape alone (`BlockProofs.digestsNamedBy`
  and its callers, `MempoolProof.unresolved`). Carried with the proof, none of
  them changes.
- *A slot that says signed must be, or the spend is refused.* The other reading,
  that a bad signature is simply 0, would send a statement to the verifier for
  every malformed slot and let one transaction carry many byte strings that all
  mean "unsigned".

**What a signature is.** Exactly what a wallet writes for a pay-to-public-key
input of the same transaction, checked by the same code over the same message
`[E]`. So existing signers work, and so a key holder who signs a transaction for
any reason has signed for every entry of every contract input of it that names
their key: there is no separate message for "I agree to this contract spend".
That is Ergo's own meaning of a signature, which covers the whole transaction.
A wallet that co-signs transactions built by others should show their inputs.

**What a rule makes of it.** Nothing here says a signature is required. The fact
is a 0 or a 1 in a public column and the rule decides: required on one clause
and unread on another, or any two of three by a sum. Only the first of those is
exercised, by the compiler's `a_box_only_its_key_moves`. The escrow of phase 7
is the first rule with a clause that is signed for and one that is not.

**Frozen once a contract box exists**, with the limits of the phase 4 notes: the
slot's layout and the 56 byte signature, which is a discrete log proof and no
other sigma proposition; the two kind codes; and the key id's definition.

**Not read.** sigma's `Interpreter.verify` has a path that accepts a script
without checking it when the activated script version is past what the
interpreter supports and the tree's own version is too. A pay-to-public-key
tree is version 0, so that path should not be reachable for a signature `[A]`:
this is from memory of sigma's source, which was not read in this session, and
it is the same exposure a pay-to-public-key input has under row 72.
Read since, in phase 7: the path cannot be taken for a version 0 tree. See the
phase 7 notes.

**What was run.** `ContractSignatureSpec`, 26 properties, and the descriptor
spec with the two kinds in its pinned vector. Every Modulus spec with the
native verifier at Scala 2.12.20, 2.13.18 and 2.11.12: 294 passed, 0 failed, 5
cancelled each. `ergoCore/test` without the library at the same three: 390
passed, 0 failed, 17 cancelled, 2 ignored each. The node suite at 2.12.20: 819
passed, 0 failed, 2 ignored. Twenty-one faults, twenty-one caught. The
compiler: 207 tests, 0 failures, with and without `ZKFOL_PROVE=1`. And a devnet
with rule 312 on, three nodes all reading contracts: a box under a key refused
four ways and spent when signed, as version 4 and as version 5, 27 checks and
27 as expected `[E]` (`docs/contracts-devnet-run.md` section 14).

**What a signature costs.** 403 units on that devnet: a refused spend that was
signed and one nanoERG short was charged 10865, and the same spend unsigned
10462 `[E]`. That is sigma's figure for a discrete log proof, returned by the
call that checked it, and no constant of this tree.

## Contracts phase 7 notes (2026-12-12)

**No row.** Phase 7 is the escrow of `docs/contracts-design.md` section 16, and
an escrow is a rule: a relation in the compiler's examples (zkFOL branch
`claude/contract-escrow` at `06663fe`), a descriptor made of kinds rows 63 and
73 already hold, six vectors, a spec and devnet tooling. From the phase 6 (b)
code commit `c70d4b7` to this branch, `git diff` over every `src/main` tree is
empty `[E]`. A node built here accepts and refuses what one built from
`claude/contracts-phase-6b` does, and the devnet run of this phase used that
phase's jar.

**What the escrow leans on**, all of it under earlier rows: `SIGNEDBY`, the
key id and the slot layout (row 73); `REGWORD`, `SCRIPT`, `BOXID`, `CREATION`,
`REGLONG` and `VALUE` as row 63 reads them; and Ergo's own rule that an output
is not dated past the block it is in, which is what makes the height output 0
says it was made at a clock a rule can read. The first escrow box on a chain
freezes those as much as the first vesting box would.

**The sigma path the phase 6 (b) notes had not read.** `[S]`, from the
published sources of `sigma-state_2.12` 6.0.6, the version `build.sbt` names:
`sigmastate/interpreter/Interpreter.scala`, `sigma/ast/ErgoTree.scala` and
`sigma/VersionContext.scala`. `Interpreter.verify` calls
`checkSoftForkCondition` before anything else, and that answers "accepted,
unchecked" only when the activated script version is past
`MaxSupportedScriptVersion`, which is 3, and the tree's own version is past it
as well. The tree a contract's signature is checked against is
`ErgoTree.fromSigmaBoolean` of the key, whose header is `ZeroHeader`: version
0. So that answer cannot be given for a signature whatever version is
activated, and the condition's other branch, which throws for a tree newer
than the activated version, cannot be met either. A pay-to-public-key input
under row 72 is the same: `PublicKeyProposition` requires its header byte to
be `0x00`. This replaces the `[A]` in the notes above.

**What was run.** `EscrowSpec`, 12 properties, and the thirteen vectors
through `ContractVectorsSpec`. Every Modulus spec with the native verifier at
Scala 2.12.20, 2.13.18 and 2.11.12: 306 passed, 0 failed, 5 cancelled each.
`ergoCore/test` without the library at the same three: 397 passed, 0 failed,
22 cancelled, 2 ignored each. The node suite at 2.12.20: 819 passed, 0 failed,
2 ignored. The compiler: 211 tests, 0 failures, with and without
`ZKFOL_PROVE=1`. And a devnet with rule 312 on and three nodes reading
contracts: an escrow box refused eleven ways and five boxes settled the five
ways, one of them under version 5 and one after a timeout the chain had to
reach, 76 checks and 76 as expected `[E]` (`docs/contracts-devnet-run.md`
section 15).

**Three fault entries had gone stale, and one spec had a hole.** Phase 6 (b)
rewrote the lines that faults I6, I7 and I11 of `mutants.py` change, and ran
only its own group, so those three would have been skipped and were not seen
to be. They are rewritten for the code as it is and the group of thirteen was
run again: thirteen caught `[E]`. Running the signature faults against
`EscrowSpec` alone showed that it never tried a forged signature under the
right key; it does now (`docs/probes/contracts/README.md`).

**Not run:** the testnet, CI, the wallet suite, the container suites, a
reorganisation, tokens in an escrow box.

## Contracts phase P notes (2026-12-13)

**Row 74, and why it is written the way it is.** The port of
`docs/contracts-design.md` section 11 needed the node to read what the public
compiler line writes. That is a statement whose fifth byte is 2 and whose first
eighteen bytes are otherwise laid out as before. Two changes of one line each
would do it: move the version the contract path accepts from 1 to 2, or let it
accept both. The second is what is built (decision 16 there), because with the
first a node built from this branch refuses every contract spend on a chain
whose verifier reads version 1, which is the testnet as configured, and nothing
says so until a contract height is named there. With both read, which version a
chain uses is decided where it was already decided for boxes of versions 1 to
3: by the verifier the chain names.

**What the row leans on.** That each library refuses the other version. Read
`[S]`: `parse` in `statement.rs` on both lines checks the magic and then the
version, and returns nothing if either is wrong, before it reserves or reads
anything else; the id each library reports is formatted from that same
constant. Run `[E]`: thirteen real version 2 statements with their proofs put
to the version 1 library, thirteen answers of 0; five real version 1 ones put
to the version 2 library, five of 0; and through the node's own validation, a
real version 1 spend refused by the version 2 library at the full charge of
row 67 (`ContractValidationSpec`).

**What did not change.** Under the four `src/main` trees, from `4eb0774`, the
last commit of phase 7, to `85e362b`, the difference is two files: in
`ContractStatement` two constants and a comparison of two lines, four lines
that execute, and comment; in `NativePredicateVerifier` comment only `[E]`. At
the commit that makes that change and no other, `f0061f9`, with the version 1
library and the vectors phase 7 left: 306 passed, 0 failed, 5 cancelled, which
is phase 7's count `[E]`. `testnet.conf` is untouched and names
`zkfol-native:zkfol-statement-v1/zinc-plus-66776a3`.

**What moved with the vectors.** The tests and vectors of this tree are the
public line's from here on: zkFOL `claude/public-line` at `38cca7b`, library id
`zkfol-statement-v2/zinc-plus-55bf115`. Every commitment is another one,
because 0.7.0 compiles a rule to other bytes, so every contract address in the
documents before this phase is an address of the version 1 line. One version 1
vector is kept for the spec above.

**Not a row: the compiler refuses a number of `2^62` or more.** Found by the
port and fixed in the compiler, on both lines (zkFOL
`claude/fix-statement-width`). The node writes any fact up to `2^63 - 1`; the
released compiler proves at the cells a statement declares only under `2^62`,
and until this phase it returned, for anything wider, a spend that no node
accepts. It now refuses by the value. Nothing in the node changed for it, and
no verdict did: the spends it used to return were refused then and would be
refused now. What it means for a box is in the design, sections 3.2 and 16.4:
an escrow whose timeout register holds `2^62` or more cannot be settled by
anyone using the compiler as it is, the arbiter included, and can be by a
prover that takes the trace at the narrow cells, which was shown `[E]`.

**The backend the public line pins.** `[S]`, at `mariari/zinc-plus`
`55bf115`: the projecting prime is drawn from the transcript, where `66776a3`
fixed it. That is the reason the design gave for the port. The pin is the
fork's: 51 commits there are on no branch of `NethermindEth/zinc-plus`, seven of
them about soundness, and none was reviewed here. A chain gets that backend
when it names that verifier, and no chain in this tree does.

**What was run** `[E]`. Every Modulus spec with the public line's library and
its thirteen real statements, at Scala 2.12.20, 2.13.18 and 2.11.12: 314
passed, 0 failed, 0 cancelled each. `ergoCore/test` without a library at the
same three: 399 passed, 0 failed, 23 cancelled, 2 ignored each. The node suite
at 2.12.20: 819 passed, 0 failed, 2 ignored. All 133 faults of `mutants.py`,
the six on the version check among them, five of those new: 133 caught. The compiler on the public
line: 234 examples, 0 failures, with and without `ZKFOL_PROVE=1`; its Rust
tests, 9 passed. And the four devnet runs of phases 5 to 7 again, on chains
that name the version 2 verifier: 81, 34, 27 and 76 checks, every one as
expected (`docs/contracts-devnet-run.md` section 16).

**Not run:** the testnet, CI, the wallet suite, the container suites, a
reorganisation, a chain moving from one verifier to the other. The backend's
changes between the two pins were not reviewed.


## Testnet restart notes (2026-12-13)

**What was decided, and by whom.** Phase P's report asked the owner two
things: how the testnet should move to the version 2 verifier, by a restart
from genesis or by a switch at a height with both libraries on every node, and
whether the node should go on reading both statement versions. The answer was
"whatever you suggest". It is taken as: the node reads both, as row 74 built
it, and the testnet restarts from genesis under the version 2 verifier, which
is what the report had suggested. That reading is written down in
`docs/contracts-design.md` decision 16 so that it can be corrected. One thing
was left with the owner because it is a consensus parameter the answer did not
cover: `contractsFromHeight` on the testnet. It is unset.

**Rows 75 and 76 are two settings and no code.** From `9b4813f`, the last
commit of phase P, the only file under a `src/main` tree that differs is
`src/main/resources/testnet.conf`: `predicateVerifierId`, `magicBytes`, and
the comments beside them `[E]`. No test named the old id or the old magic: at
`3286511`, with both settings changed, the node suite at Scala 2.12.20 is 819
passed, 0 failed, 2 ignored; every Modulus spec with the public line's library
and its thirteen real statements is 314 passed, 0 failed, 0 cancelled at
2.12.20, 2.13.18 and 2.11.12; and `ergoCore/test` without a library is 399
passed, 0 failed, 23 cancelled, 2 ignored at the same three `[E]`. The commit
after it, `8d06c8b`, changes a comment in that file and nothing a node reads.
The file as it is at `624b716`, with that comment and the scripts in, was
parsed again by the Modulus specs, which take their chain settings through it
(`ChainSettingsReader`): 314 passed, 0 failed, 0 cancelled at 2.12.20, and the
node's settings specs 35 passed, 0 failed `[E]`. The full matrix was not run
again after the comment.

**Why a restart, and what it costs.** The first chain holds nothing of value
and, by this tree's documents, was never a public network, so its history is
all a restart loses. Keeping it would leave the fixed-prime verifier on the
consensus path for every old box for good, since a box of versions 1 to 3 can
only be opened by the library that reads its statement. Removing that verifier
is what the port was for.

**Row 76 was not asked for.** It is a separate commit, `3286511`, so it can be
dropped alone. It is there because the genesis did not change: the first
chain's blocks are valid on the second until its first predicate spend. It is
a setting of the network layer, and it stops two releases talking. It does not
stop a node of this release that is started on a first chain's data directory,
and it does not make the two chains different from their first block. A new
genesis state would, and that is a consensus parameter left alone here.

**What the rehearsal showed** `[E]`. One machine, every node on loopback,
14:15:50 to 15:39:05 UTC; the lines are in
`docs/devnet-evidence/testnet-second-chain-rehearsal.txt` and the account in
`docs/testnet-run.md` section 9.

- Three nodes started from the jar of `3286511` with the library built from
  zkFOL `38cca7b`. Each registered the version 2 id, logged that it matches,
  and generated the genesis digest the first chain had.
- A predicate box of each of versions 1, 2 and 3 was funded and spent on that
  chain. Each time a tampered proof was refused at a charge of 21627 and a
  missing one at 10000, both against the unspent box, and the real proof was
  accepted and mined. The version 2 spend's block carries a proofs section of
  one proof, 46506 bytes, and its header commits to it.
- A node of this jar with the first chain's library warned at startup,
  followed 726 blocks, refused block 727, and never moved again.
- A node started with nothing synced past all of it in about a minute,
  fetched the proofs section, and called nothing invalid.
- The same node, restarted on its own directory with the first chain's
  library, did not check again what it had stored. It went on from its tip
  and stopped at the next block with a predicate spend.
- A node of the old release, this tree at `c70d4b7`, was dropped at the
  handshake by a node of this one 14 times in a minute, and peered normally
  with another node of the old release.

**Three things it found that are not divergences.** They are in
`docs/testnet-run.md` 9.5 and `docs/outstanding-actions.md` 1b.

- *A wallet's second payment is refused.* Rule 312 as rows 61 and 72 wrote
  it: with no contract height a box under a public key is not an admissible
  input, a wallet's change is such a box, and a wallet adds its small boxes to
  what it spends `[S]`. The node refuses its own wallet's transaction `[E]`.
  Nothing is wrong and nothing is lost, and a person with a wallet on this
  chain meets it on their second payment. It ends where a chain reads
  contracts from.
- *A header refused by a race.* A mining node refused a header its peers hold
  as valid, reading its parent's height as absent, and marked it invalid for
  good. It mined its own fork and a restart did not bring it back; deleting
  its history and state did `[E]`. Why is read in the source `[S]`: a header
  is stored before its height index, another thread judges its child in
  between, and a peer answers a sync message from fork blocks it has seen.
  Every line involved is upstream's as this fork took it: `git blame` gives
  each to upstream history, older than anything this fork has committed. One
  node's liveness. No node accepted what another refused.
- *The candidate generator's fault of `docs/testnet-run.md` 8.2a* shows with
  several mining nodes at one thread each, as it does with several threads on
  one node `[E]`. Upstream's as well.

**Tooling, not consensus.** `testnet/fund.sh` is new: the spend scripts fund
from one matured reward, named by box, because of the first finding.
`testnet/spend.sh` takes `VERSION=1`. `testnet/hop-spend.exs` is the compiler's
half of a spend. Each ran in the rehearsal as committed `[E]`.

**Not run:** any network; a restart of anything but local processes; a
first-chain data directory under this jar, which is argued from the same thing
with the libraries swapped; a node of this branch peering with a first chain
that holds predicate spends; a contract box on this configuration, which has
no contract height; CI, the wallet suite, the container suites; a fix for
either upstream fault. The backend at the new pin is the fork's and was not
reviewed, as phase P's notes say.


## Contract height notes (2026-12-13)

**What was decided.** The report on rows 75 and 76 recommended naming
`contractsFromHeight` on the testnet at height 1, at the restart, and asked for
it by name. The answer was "Happy to go with your recommendations". Row 77 is
that recommendation, built on `claude/testnet-public-line` and recorded in
`docs/contracts-design.md` decision 16 (vi).

**Row 77 is one setting and no code.** From `d18ca8d`, the record of rows 75
and 76, the only file under a `src/main` tree that differs is
`src/main/resources/testnet.conf`: the `contractsFromHeight = 1` line and the
comment above it `[E]`. Two files of test configuration pin
`contractsFromHeight = null`, beside the pin row 61 put there for rule 312,
because both layer over `testnet.conf` and the specs that use them mean a chain
with no contract height unless they build one. A new spec,
`TestnetChainSettingsSpec`, reads `testnet.conf` as a node started with
`--testnet` does and holds what it says about consensus: the verifier, both
heights, the prefix, the reward delay, the genesis digest and the magic. Rows
75 and 76 had moved without any test noticing. With the contract height taken
out of the file the spec fails at that property, and it passes with the
height back `[E]`.

**What was run** `[E]`, at `b196e41`. Every Modulus spec with the public line's
library and its thirteen real statements: 321 passed, 0 failed, 0 cancelled at
Scala 2.12.20, 2.13.18 and 2.11.12, the seven new properties among them.
`ergoCore/test` without a library: 406 passed, 0 failed, 23 cancelled, 2
ignored at the same three. The node suite at 2.12.20 ran twice. The first run
had 818 passed, 1 failed, 2 ignored; the second had 819 passed, 0 failed, 2
ignored. The failure was upstream's `ErgoNodeViewHolderSpec` case
"txScriptFailure carries failing transaction id", in its digest, PoPoW
configuration. Its block with a valid transaction was refused, the script
answering `(false,545)`. That fixture logs "Running without network config"
and the test configuration pins the height off, so row 77 is not read there
`[S]`. The case builds its transaction from the first box its state holds,
after a genesis block of random transactions, and a box its prover cannot sign
would give exactly this `[A]`; that was not checked. It passed in the second
run and in every earlier matrix of this session.

**What the rehearsal showed** `[E]`. One machine, from genesis to block 908,
16:06:06 to 17:53:34 UTC; the lines are in
`docs/devnet-evidence/testnet-contracts-rehearsal.txt` and the account in
`docs/testnet-run.md` 9.7.

- Three nodes of `b196e41` generated the genesis digest the chain had without
  the height.
- The wallet paid itself twice, the second payment spending two boxes under
  its key that the first had made, its change among them. Mined in block 725.
  The configuration without the height refused that payment.
- A node of the jar of `3286511`, the same verifier and magic and no height,
  followed 724 blocks and refused block 725, `#0 is locked by ErgoScript`.
- Predicate boxes of versions 3 and 2 were spent as before, each after a
  tampered proof and a missing one were refused against the unspent box.
- The devnet's drivers for a signed box, an owned box with a vesting payment,
  and the escrow ran on this chain with its prefix, twice each: 27, 29 and 76
  checks, every one as expected each time, with boxes of versions 4 and 5.
- A node started with nothing reached the tip in 46 seconds, fetched five
  proofs sections and called nothing invalid.
- The verdict of the race in the first rehearsal is in no log of this one.

**Tooling, not consensus.** The devnet's drivers take the node addresses
(`N1` to `N3`), the network's prefix (`MODULUS_PREFIX`), the wait after a block
that carries proofs (`AFTERWARDS`) and `TOLD=all` from the environment, and
`ModulusTx` takes `MODULUS_PREFIX` where a command is given no prefix. Unset,
each is what it was, but for one wait: `signed-e2e.sh` and `escrow-e2e.sh` gave
the chain 20 seconds after a block with a proofs section and now give it 30.

**Not run:** any network; CI, the wallet suite, the container suites; a contract
box before the height on this configuration, which has no before.

## Row 78 notes (2026-12-14)

**Why it is a row.** Rule 209, `hdrTooOld`, is registered as fatal and not one
a vote can switch off, and upstream's registry calls fatal rules
consensus-critical. Row 78 changes where the rule reads one number from, so it
is written down as a divergence, not as a test fix.

**What the change rests on** `[S]`. The height index holds a header's own
`height`: `toInsert` writes `headerHeightKey(h.id) -> h.height`, nothing else
writes that key, and `ErgoHistory` removes it with the header. So where the
parent's index exists it says `parent.height`, which is what the rule reads
now. `HeaderParentHeightSpecification` holds that for every header of a chain
with two forks `[E]`. The rule's boundary is where it was: a header whose
parent is exactly `keepVersions` below the best full block is refused, and one
block nearer is not, before the change and after `[E]`.

**What it fixes.** The first half of what the first rehearsal of the testnet's
restart saw (`docs/testnet-run.md` 9.5). `HistoryStorage.insert` writes a
header to one store and its indexes to another, and
`ErgoNodeViewSynchronizer.validateAndSetStatus` asks the validator about a
header that has just arrived, on another thread than the one that writes. A
child judged in between found its parent and no height. The spec builds that
state by storing a parent without its indexes. Against upstream's line the
child is refused with "A header height should not be older than current height
minus <config.keepVersions>. None", the line node 2 logged; with row 78 it is
applicable `[E]`.

**What it does not fix.** The second half: a node on a fork of its own is
answered, by a peer that has seen its fork's blocks, from those blocks
(`ErgoHistoryReader.commonPoint`), and it is sent headers whose parents it does
not hold. That is how upstream's sync v2 chooses where to continue from, and
changing it changes what one node sends another. In the rehearsal the first
half is what put node 2 on such a fork. A node that mined on past a header it
never received could still end there `[A]`, and deleting its history and state
is the way back `[E]`.

**What was run** `[E]`. The spec's four properties: against upstream's line 3
passed and 1 failed, the one that builds the window, with the message above;
with row 78, 4 passed. The node suite at Scala 2.12.20 at `76fd8c9`, the fix on
`b196e41`: 823 passed, 0 failed, 2 ignored, which is the suite of row 77 and
the four new properties. The branch was then moved onto `3c7d100`, the record of
row 77, and its source trees are identical to those of `76fd8c9` `[E]`. There,
the spec and `NonVerifyADHistorySpecification`, the history's tests of sync
comparison and continuation, ran again: 17 passed, 0 failed `[E]`.

**Not run:** the fix on a chain of several mining nodes. The race came once in
70 minutes of three mining nodes in the first rehearsal, and not at all in the
94 minutes the second ran with three, without the fix; a rehearsal that does
not meet it shows nothing. CI, the wallet suite and the container suites were not run either.

## Verifier move notes (2026-12-14)

Row 79. The owner was asked whether to fix the backend's proof decoder in a fork
the project owns, pin zkFOL to it and move the testnet's verifier id, or to put
a pre-check in zkFOL and keep the id, and answered "yes" to the first. Row 78,
the header race, was written on `claude/header-race`, and both branches are
merged into `main`.

**The fork.** `Modulus-zkFOL/zinc-plus`, with `mariari/zinc-plus`'s history
up to `55bf115`, the commit zkFOL's public line pinned. Branch
`claude/bound-proof-counts`, three commits on it:

- `52ac220` A proof's counts reserve nothing before the bytes they count.
- `616b9b5` A Merkle proof's leaf count cannot stall its path walk.
- `ad21f9e` A lookup group's witness length is the trace's.

Each changed file carries a line saying Modulus-zkFOL modified it on that day,
which the backend's licence, Apache 2.0, asks of a modified file. The commits
are not signed, which the backend's contributing guide asks for and this
environment cannot do.

**zkFOL.** The topic `claude/pin-bounded-zinc-plus` at `2b9494d` changes the
seven `zinc-*` dependencies and the lockfile, and nothing else; it is based on
`d6b8b2d`, the commit that pinned `55bf115`. It merged into
`claude/public-line` as `c3df89a` without a conflict. The lock moves only the
eight packages of the backend. The library names its backend from the lock, so
its id is `zkfol-statement-v2/zinc-plus-ad21f9e` with no source changed.

**Why it is the same chain** `[A]`. None of the three commits changes what an
honest prover writes or what an honest proof is checked against. The decoders
read the same bytes into the same values and only stop reserving ahead; the
path walk computes the same split below the top power of two, and a real path
never reaches it; and every prover writes a group's witness length as the
trace's rows `[S]` (`prover.rs` passes the trace's `num_vars` at each of the
three places it builds a group). What was run against it `[E]`: the thirteen
real version 2 statements verify from their wire form and their tampered forms
are refused case for case as under `55bf115`; the backend's own suite passes
whole; and a node with the new library synced a chain mined under the old one
from genesis, a predicate spend in it, and then took an honest spend on its own
(`docs/testnet-run.md` 9.8).

**Suites with the new library** `[E]`, on this branch with `testnet.conf` and
`TestnetChainSettingsSpec` naming the new id: every Modulus spec, 321 of 321 at
each of Scala 2.12.20, 2.13.18 and 2.11.12; `ergoCore/test` whole, without the
library, 406 passed, 0 failed, 23 cancelled, 2 ignored at each of the three,
the counts it had; and the node suite whole at 2.12.20, 819 passed, 0 failed,
2 ignored. The jar of this tree on the testnet's own configuration prints the
three lines of the runbook with the new id, and with the old library it says
every predicate spend will be refused (`docs/testnet-run.md` 9.8).

**The devnet's four contract drivers with the new library** `[E]`, on three
fresh chains with the branch's jar and the compiler at `c3df89a`: vesting 81,
ownership 34, signed 27 and escrow 76 checks, every one as expected, the counts
they had with the old library (`docs/contracts-devnet-run.md` section 18).

**Not run:** any network, CI, the wallet suite or the container suites.

`docs/verifier-boundary.md` 6.3 has the audit, every check with its numbers,
and what it leaves open.

## CI flake notes (2026-12-14)

**Why these are rows.** Rows 80 to 83 change test code only, as rows 56 to 59
did, and are written down for the same reason: upstream tests and fixtures
now behave differently from upstream's. Phase `CR` is the release of
`v0.2.0-testnet.1`. Nothing under `src/main` changed, no assertion was
weakened, no test was skipped or quarantined, and no existing timeout was
lengthened. The new waits, 10 seconds each and scaled by the test time factor,
for the view holder's answers and for the chains it applies, bound waits for
events that do arrive.

**What happened.** Main at `9e685a9`, after merging `claude/testnet-public-line`
and `claude/header-race`, failed CI run 49353974040 on all three attempts, each
time on different tests: attempt 1 on the out-of-order header test (row 82),
attempt 2 on the rollback sanity test (row 81) and the forked-peer test (row
83), attempt 3 on the script-failure test (row 80). The main before the merges,
`269376e`, passed the node tests in run 49360314164, and the node test job took
as long before the merge as after (12:37 and 12:08, against 13:24, 11:45 and
12:40), so the merge did not slow the suite. The tests, their fixtures and
their generators are byte for byte the fork base's `[E]`, so each race is
inherited; why four surfaced on this commit is not known `[A]`. A fifth test
with row 82's cause failed here under load after the first round of fixes, and
row 82 covers it.

**How each was confirmed** `[E]`, each in a scratch spec run once and deleted:

- Row 80: over 300 genesis starts, the old pick was the treasury box once and a
  box the genesis block made 299 times.
- Row 81: the test parameters give `minValuePerByte` 330, so the minimum is
  4096 times that, 1,351,680. `validValueGen` draws evenly from 800 to
  9,500,000,000, so 1.42 in 10,000 boxes fall below it, and 6 of 50,000 sampled
  did. In a state whose first box by id held 800, 11 of 20 block builds threw at
  `ErgoNodeTransactionGenerators.scala:138` and 9 built a block, as expected
  when the first transaction takes one box or two at random.
- Row 82: with the holder started, the test's history appended the first
  header, the holder read its height (1), and the test's history appended the
  second; the holder still said 1 while the test's history and a fresh one said
  2, and the out-of-order header stayed `Received` for 5 seconds, the CI
  failure's message. Before the fix the test failed here once unforced, in the
  third of three runs, while a compile loaded the CPU. The continuation test
  failed unforced in the first loaded run after the first round of fixes, 25
  passed and 1 failed, timing out on the block section requests.
- Row 83: a view holder that held the synchronizer's request back until the
  fixture's history had gone in made the test time out 3 times of 3 with CI's
  message, `timeout (9 seconds) during fishForMessage`; answered first, the
  `Inv` went out 3 times of 3.

**After the fixes** `[E]`, on an Intel Xeon at 2.30 GHz, 4 cores, 15 GiB,
Linux 6.18.44, OpenJDK 1.8.0_514, sbt 1.11.1:

- `ErgoNodeViewHolderSpec`, `ErgoSanityUTXO`, `ErgoSanityDigest` and the
  synchronizer spec together, with rows 80, 81 and 83 as committed and an
  earlier form of row 82: 219 passed, 0 failed, 2 ignored.
- The synchronizer spec as committed: 4 runs idle and 6 with four busy loops on
  the four cores, 26 of 26 each.
- The node suite whole at Scala 2.12.20, as CI runs it but without `clean`: 823
  passed, 0 failed, 2 ignored.

CI on the merge into main had not run when this was written;
`docs/release.md` records it.

**Left as they are** `[A]`. Thirteen other tests in the spec still append
through a second history. From a read of their checks, none needs the view
holder's best header to be current: they check the delivery tracker or the
messages sent, or hand the synchronizer that same history before it syncs. With
the fixture waiting, the holder's start can no longer land between their
appends.

**Seen, not changed** `[A]`. `HistoryStorage.getIndex` reads the store on a
cache miss and then caches what it read, so a reader on another thread can
cache a value older than the one a writer has just cached. For the best header
id that leaves a stale height until the next header is written. The
synchronizer reads the view holder's history from its own thread, so the
staleness row 82 forced could arise in a running node in principle, though only
while the key is missing from the cache, which after the first header only
eviction allows, and the next header clears it. Not observed, upstream's code,
and outside a test-only change.

## Internal miner notes (2026-12-15)

**Why these are rows.** Rows 84 to 86 change production code, in the two files
of Ergo's internal miner, `ErgoMiningThread` and `CandidateGenerator`. The
owner asked for the miner to be mended after the rehearsal of the release
(`docs/testnet-run.md` 9.9), on branch `claude/internal-miner`. Phase `MI`.
No rule of validity is near any of the three: surgery map 3.2 counts no
validation site in the first file and two in the second, both in block
assembly, and these are the thread's own message loop, the generator's handler
for a solution and a figure for a log line. A node with the changes and a node
without them take the same headers, blocks and transactions `[S]`, and in every
run below the two non-mining nodes ran the published release beside miners
that ran the branch `[E]`.

**What was wrong, in the order it was found.**

1. *The thread held more than one search* (row 84). It sent itself a `MineCmd`
   for every candidate that replaced another, beside the one going round, so it
   held one plus the number of candidates since its last solution. On a chain
   with other miners that number grows with every block a peer makes first.
2. *The generator ended on a stale solution* (row 85). Each extra `MineCmd`
   sent the solution again, and a copy that came after the block was applied
   met `cachedPreviousCandidate.get` on a `None`.
3. *The generator could not start on a chain of one block* (row 86). Found by
   the test for 2: with the handler as it was, the restart it forced happened
   on a chain of one block, and the generator then threw on every start.

**What was run** `[E]`, Scala 2.12.20, OpenJDK 1.8.0_514, the machine of
`docs/testnet-run.md` 9.3.

- The new tests against the code as it was. `ErgoMiningThreadSpec`: 3 of 5
  fail, a second copy of a solution arriving where none should and
  `5 was not less than or equal to 1` searches of a candidate after its
  successor was served. `CandidateGeneratorSolutionSpec`: 2 of 5 fail, the
  first with `NoSuchElementException: None.get` at
  `CandidateGenerator.scala:259` and no reply, the second with that and then
  177,121 `scala.MatchError: Vector(<one timestamp>)` at
  `CandidateGenerator.scala:413` in under 23 seconds. The new property of
  `CandidateGeneratorPropSpec` fails with the same `MatchError`.
  `CandidateGeneratorStartSpec` was not run against the old code, since it
  would only write that loop into the log again.
- With the three changes: the mining specs, 55 of 55, with no `None.get` and no
  `MatchError` in the output. The commit of row 85 on its own, before row 86's:
  the two new specs it can run, 10 of 10.
- The node suite whole, as CI runs it but without `clean`: 835 passed, 0
  failed, 2 ignored. It was 823 before, and the twelve more are the new tests.
- One of the thread's tests was then changed to count searches from the moment
  the new candidate is in the mailbox, so that a test thread that stalls cannot
  fail it. The `5` above is from its first form; the spec was run again as
  committed, 5 of 5.
- CI runs on `main` only, so it has not run on the branch.

**Three miners, four ways** `[E]` (`docs/testnet-run.md` 9.10). One cold start
with the published release, node 1 mining alone to block 514, copied for each
run so that each began at the same block with the same difficulty, 19911 from
513 to 640. Each run: nodes 1, 5 and 6 mining, nodes 2 and 3 on the published
release, measured over heights 531 to 640.

| | the release | rows 84 to 86 | and `deliveryTimeout = 2s` | and the experiment below |
|---|---|---|---|---|
| solutions sent by the three miners | 555, 406, 385 | 72, 67, 73 | 49, 44, 47 | 40, 28, 50 |
| blocks completed from them | 31, 66, 78 | 72, 65, 71 | 45, 42, 47 | 38, 26, 47 |
| answered with an error | 31, 32, 23, as `Block already solved` | 0, 2, 2, as fitting no candidate | 4, 2, 0 | 2, 2, 3 |
| times a generator ended on `None.get` | 493, 308, 284 | 0 | 0 | 0 |
| heights with more than one block, of 110 | 53 | 74 | 23 | 1 |
| blocks off the best chain | 62 | 98 | 24 | 1 |
| deepest reorganisation on any node | 6 | 11 | 2 | 1 |
| seconds per block | 17.93 | 10.24 | 7.50 | 5.35 |
| a peer's block 2 s or more behind its header, nodes 2 and 3 | 71 of 110, 78 of 110 | 75 of 109, 79 of 110 | 72 of 110, 74 of 110 | 0 of 110, 0 of 110 |
| from a miner completing a block to nodes 2 and 3 holding it, median | 20.05 s | 20.05 s | 4.04 s | 0.05 s |

**What the rows do, and what they do not.** They do what they were written
for: each solution is sent once and is either made into a block or refused,
and no generator ends. They do not make a chain of three miners smooth, and
`docs/outstanding-actions.md` item 11 and `docs/testnet-run.md` 9.9 were wrong
to say the miner was the cause of the competing blocks. With the release's
miners the three nodes made a block every 17.93 seconds and with the rows
every 10.24, at the same difficulty, and more heights held a second block, 74
of 110 against 53: blocks that come faster meet the same wait more often.

**The cause of the competing blocks** `[E]` `[S]`, and it is not changed here.
A node announces a block it has mined before it has stored it:
`CandidateGenerator.sendToNodeView` publishes `NewBlockMined`, and
`ErgoNodeViewSynchronizer` sends the `Inv` for the header and every section at
once (upstream's commit `82d7f87`, "immediately announce a new block before
validation", in the fork base). A peer asks for the sections as soon as it has
the header. `modifiersReq` answers from history with what it holds and leaves
the rest out, and the peer's `checkDelivery` asks again after
`scorex.network.deliveryTimeout`, 10 seconds, of a random peer that may not
hold the block either. On this chain that wait is as long as a block.
In the log of 9.9, node 3 got block 611's header from node 1 at 10:29:46.919
and its transactions at .926, and the two other sections after `has not
delivered network object ... on time` at 10:29:56.930. Upstream's branch
`v6.0.9` (`7e5da7e`, not released) keeps a copy of the mined block in the
synchronizer and serves it until history has it, and its code cites `#2414`.

Two things were tried, and neither is on the branch. `deliveryTimeout = 2s` in
each node's own config file, which is no code: the third column. And a jar
with one more change, in which the synchronizer announces a mined block on
`LocalBlockApplied`, which is what it did before `82d7f87`: the fourth
column. That jar was built from a scratch branch that is not pushed (sha256
`8bc4277f...f1f5`).

All of this is one machine, where a peer's request reaches the miner in well
under a millisecond. Between machines the request arrives later and the miner
has had longer to store the block, so the share of requests that come too
early should be smaller `[A]`. It was not measured.

**Upstream.** `ErgoMiningThread.scala` is the same on the fork base, on
upstream's master (`c1a69f6`, the merge of its 6.0.8) and on its branches
`v6.0.9`, `v6.0.10` and `v6.0.11`, fetched on 2026-12-15, so row 84 is ahead of
upstream everywhere. Rows 85 and 86 have counterparts on `v6.0.10` (`0053467`),
inside a rewrite of the solution handler that also changes whose key a
solution without one is given, refuses a nonce that is not 8 bytes, and clears
a solved block in one more case. Only the two cases met here were taken, with
upstream's wording for the reply, so that a later merge of upstream meets the
same behaviour.

**Seen, not changed.**

- The announcement before storage, above.
- A mining node announces the AD proofs of every block it mines, and stores
  them only for a block it applies. For one that loses its race the peers ask
  `maxDeliveryChecks` times, 100, and then log `Exceeded max delivery
  attempts`: three times in the run with the 2 second timeout, where that takes
  200 seconds, and not in the others, where it takes 1000 `[E]`.
- `ErgoSettingsReader.readConfig` copies the network's config out of the jar
  to `java.io.tmpdir/<network>.conf` before it reads it. Two nodes started in
  the same instant on one machine can leave one with an empty file: it logs
  `Running in testnet network mode`, then `predicateVerifierId is unset` and
  another genesis digest, and its peers drop it at the handshake for its magic
  bytes `[E]`, once, in the first attempt at these runs. Upstream's code. The
  three lines of `docs/testnet-run.md` section 5 catch it, and the runbook now
  says to start nodes on one machine one at a time.
- `completeBlock` serializes a solution's nonce under `require(n.length == 8)`
  before proof of work is checked, so a solution with a nonce of another length
  would end the generator as row 85's did `[S]`, not run. The internal miner
  makes none, and `/mining/solution` reaches the handler only with
  `useExternalMiner = true`.
- The handler still drops both candidates when a solution fits neither of two,
  as upstream's does on master. Its `v6.0.10` has gone back and forth on that.
- Every thread of one node's miner starts at nonce 0 with the same candidate
  and the same key, and under Autolykos 2 a nonce's hit does not depend on the
  thread, so `internalMinersCount` above 1 searches the same nonces more than
  once `[S]`. `docs/testnet-run.md` 8.2a measured the crashes that came with
  it; rows 84 and 85 remove those, and the setting still buys nothing.
- `Failed to produce proofs for transactions, but emission box is found`, with
  `Key ... does not exist`, 7 to 24 times on each of the two mining nodes that
  join a running chain, in every run and the release's among them, and at most
  once on node 1. Upstream's generator falls back to a candidate with the
  emission transaction alone. Not looked into.

## Announcement notes (2026-12-15)

**Why row 87 is a row.** It changes production code, the synchronizer's
handling of two events, on the owner's word after the internal miner notes
above, on branch `claude/announce-when-applied`. Phase `AN`. It is when a node
speaks of its own block and nothing about what a block must be: surgery map 3.2
counts no validation site in `ErgoNodeViewSynchronizer.scala`. Three comments
that described the early announcement, in `CandidateGenerator` and on the two
events, were changed with it, and no other line of those two files.

**What was run** `[E]`, on the machine and software of the notes above.

- The properties as rewritten, against the handler as it was: three fail. An
  `Inv` for the header arrives on `NewBlockMined` where none should, twice, and
  none arrives on `LocalBlockApplied` within 15 seconds. With the change the
  six properties of the two events pass, the five and upstream's for
  `RemoteBlockApplied`.
- The node suite whole: 835 passed, 0 failed, 2 ignored, the count of `main`,
  since the five properties took the place of five.
- Three nodes mining from the cold start of the miner notes, with the jar of
  `cf33567` on the miners (sha256 `dfa5d217...da70`) and the published release
  on nodes 2 and 3, heights 531 to 640 at difficulty 19911: 1 height with a
  second block, no reorganisation deeper than 1, no `has not delivered network
  object` on any node, 5.87 seconds a block, and a median of 0.05 seconds from
  a miner completing a block to nodes 2 and 3 holding it, the longest 0.73.
  The miners sent 39, 40 and 36 solutions for 35, 40 and 36 blocks, four
  refused once, and no generator ended.
- CI ran on `main` at `572275d`, the merge of rows 84 to 86: six jobs passed
  and the node tests failed on one test, row 88's. The failed job was run again on the same commit and passed, so all seven jobs are green there. CI does not run
  on a topic branch.

**What it does not settle.** It was one machine. `deliveryTimeout` is still 10
seconds, so a request that goes unanswered for another reason still waits that
long. Three miners were not run on blocks that carry predicate spends, where
the miner's own application of a block, and so its announcement, takes longer.
A block received from a peer is announced on `RemoteBlockApplied`, as it was.

## Mempool proof delivery notes (2026-12-15)

Row 89. Found by the rehearsal of the second release's first build
(`docs/testnet-run.md` 9.12, `docs/outstanding-actions.md` item 14), and
present since row 47 gave a proof beside a transaction a network object of its
own.

What was wrong `[S]`, with the logs of two rehearsals behind it `[E]`:
`proofsFromRemote` kept a delivered proof and left its request open in the
delivery tracker. `CheckDelivery` then treated it as a block section that had
not come: it logged `has not delivered network object 3` and asked again. The
count that ends a block section's retries is only raised when no network
object at all has arrived since the request, and here the proof itself arrived
each time, so the count stayed where it was. One node of the first release's
rehearsal asked for one proof 283 times in 47 minutes. And the first request
of all was often for a proof the node held: the `Inv` branch looked in
`stagedProofs`, and a proof that had come with its transaction was in the pool.

What changed, all in `ErgoNodeViewSynchronizer`:

- `proofsFromRemote` closes the request, whether the proof was usable or not.
- `CheckDelivery` forgets a mempool proof that did not come, as it forgets a
  transaction, and penalizes nobody.
- The `Inv` branch does not ask for a proof that is staged or already asked
  for, and `announceProofs` stages the proofs of a transaction the pool takes.
- `processSpam` drops a mempool proof nobody asked for and penalizes nobody.
  Before the change no delivered proof could be one, since no request ever
  closed. After it, a proof that comes later than `deliveryTimeout` is one, and
  a slow peer is not a spammer.

`[E]` `MempoolProofDeliverySpec`, 6 properties: on the code as it was 1 passes
and 5 fail, and with the change all pass. `ErgoNodeViewSynchronizerSpecification`,
26 of 26. The node suite on the branch: 841 passed, 0 failed, 2 ignored.

`[E]` Rehearsed on the chain of 9.12 with the branch's jar
(`docs/testnet-run.md` 9.13): two version 2 spends with the same proof, then
three minutes of watching. No node asked twice. The four nodes that did not
hold the proof were sent it once, the node that took the spends from its API
was never sent it, and the second spend moved no proof at all.

Seen while reading, and not changed `[S]`:

- A transaction that is parsed before its proof has arrived goes to the pool
  without it and fails there, and its sender is penalized as misbehaving. The
  announcing node sends the proof's `Inv` first to make that unlikely. Not
  exercised.
- A proof that did not come is no longer asked for from another peer. It is
  asked for again when another peer announces it, which every peer that takes
  the transaction does. Before the change it was asked for again without end.
- To answer a request for a proof, `modifiersReq` hashes every proof in the
  pool.
- A staged proof is kept until 50 newer ones, or `evictStagedProofs`'s byte
  ceiling, push it out, also after its transaction is mined. That is what let
  the second spend above find its proof on every node.
