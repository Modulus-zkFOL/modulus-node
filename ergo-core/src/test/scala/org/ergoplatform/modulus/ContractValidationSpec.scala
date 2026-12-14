package org.ergoplatform.modulus

import org.ergoplatform.modifiers.history.CPreHeader
import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.nodeView.ErgoContext
import org.ergoplatform.nodeView.state.{ErgoStateContext, UpcomingStateContext}
import org.ergoplatform.sdk.wallet.protocol.context.TransactionContext
import org.ergoplatform.settings.{ChainSettings, ChainSettingsReader}
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.wallet.protocol.context.InputContext
import org.ergoplatform.wallet.protocol.{Constants => WalletConstants}
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input}
import scorex.util.ModifierId
import sigma.Colls
import sigma.ast.{ByteArrayConstant, ErgoTree, EvaluatedValue, IntConstant, SType, ShortConstant}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.ErgoTreeSerializer

import java.nio.ByteBuffer
import java.security.MessageDigest
import scala.collection.mutable
import scala.util.{Success, Try}

/**
  * Contract boxes, versions 4 and 5, as the node runs them: whole transactions
  * through `ErgoTransaction.statefulValidity`, the entry point block application,
  * mempool admission and block assembly all reach.
  *
  * The box and its spend are real: the rule, the descriptor and the proof are the
  * compiler's `whole-value` vector ([[ContractVectors]]), a box that may only be
  * spent by a transaction moving its whole value to output 0. Its facts are two
  * values and no hash, so a transaction built here can have them or not.
  *
  * Most properties run against a stand-in verifier that accepts one triple, the
  * statement the node should assemble for the right transaction, so they hold
  * where the zkFOL library is absent. That shows the node hands the verifier the
  * right bytes and nothing about whether a proof is sound. The last section runs
  * the same spends through the real verifier and cancels without it:
  *
  * {{{
  *   ZKFOL_LIBRARY=<zkfol>/native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so \
  *   sbt "ergoCore/testOnly *ContractValidationSpec"
  * }}}
  */
class ContractValidationSpec extends ErgoCorePropertyTest {

  import ContractGenerators.withVersions
  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val whole = ContractVectors.named("whole-value")

  /** The height every spend here is validated at unless it says otherwise. */
  private val Here: Int = emptyStateContext.currentHeight

  /** The test chain, reading contract boxes from `contractsFrom` and switching rule
    * 312 on from `predicateOnlyFrom`. Unset, each is as the test chain has it: off. */
  private def chainWith(contractsFrom: Option[Int],
                        predicateOnlyFrom: Option[Int] = None): ChainSettings =
    chainSettings.copy(contractsFromHeight = contractsFrom, predicateOnlyFromHeight = predicateOnlyFrom)

  /** The state a block at `height` on `chain` is validated against. */
  private def stateAt(height: Int, chain: ChainSettings): UpcomingStateContext = {
    val ph = emptyStateContext.predictedHeader
    emptyStateContext.copy(predictedHeader = CPreHeader(
      ph.version, ph.parentId, ph.timestamp, ph.nBits, height, ph.votes, ph.minerPk))(chain)
  }

  /** Contracts active from exactly this height, so every admission below is also
    * an admission at the first block that allows one. */
  private val active: UpcomingStateContext = stateAt(Here, chainWith(Some(Here)))

  /** An interpreter as the node builds one for `context`: the chain's setting, not
    * the test's. `ModulusInterpreter.apply` with a verifier of the test's choosing. */
  private def interpreterFor(context: ErgoStateContext, verifier: PredicateVerifier,
                             resolver: ProofResolver = ProofResolver.empty): ModulusInterpreter =
    new ModulusInterpreter(context.currentParameters, verifier, resolver,
      context.chainSettings.contractsFromHeight)

  /** What the box holds, which is what the proof was made at. */
  private val Held: Long = whole.facts(1)

  private val shape = ContractStatement.shapeOf(whole.rule).get

  /** Accepts the statement of the one transaction the proof was made for. */
  private val stub: PredicateVerifier = TestVectorPredicateVerifier(
    (ModulusStatement.commitmentOf(whole.statement), whole.statement, whole.proof))

  /** Says yes or no to everything, and remembers what it was asked. */
  private final class Asked(answer: Boolean) extends PredicateVerifier {
    val asked: mutable.ArrayBuffer[(PredicateCommitment, Array[Byte], Array[Byte])] =
      mutable.ArrayBuffer.empty
    override def id: String = "asked"
    override def verify(commitment: PredicateCommitment, publicInputs: Array[Byte],
                        proof: Array[Byte]): Boolean = {
      asked += ((commitment, publicInputs, proof))
      answer
    }
  }

  private def tree(commitment: PredicateCommitment,
                   version: Byte = PredicateProposition.VersionContract): ErgoTree =
    withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(
      PredicateProposition.toBytes(commitment, version)))

  private def box(tree: ErgoTree, value: Long = Held, id: String = "c9"): ErgoBox =
    new ErgoBox(value, tree, Colls.emptyColl, Map.empty, ModifierId @@ (id * 32), 0, 0)

  private def carrying(rule: Array[Byte], descriptor: Array[Byte]): ContextExtension =
    ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(rule),
      ModulusInterpreter.ContextDescriptorVarId -> ByteArrayConstant(descriptor)))

  private val spendOf: ContextExtension = carrying(whole.rule, whole.descriptor)

  private val nothing = ProverResult(Array.emptyByteArray, ContextExtension.empty)

  /** A transaction spending `boxes`, the first with `proof`, into outputs of `values`. */
  private def transaction(boxes: Seq[ErgoBox], proof: ProverResult, values: Seq[Long],
                          height: Int = Here): ErgoTransaction = {
    val proofs = (proof +: Seq.fill(boxes.length - 1)(nothing)).toIndexedSeq
    val inputs = boxes.zip(proofs).map { case (b, p) => Input(b.id, p) }.toIndexedSeq
    val outputs = values.map(new ErgoBoxCandidate(_, TrueTree, height)).toIndexedSeq
    ErgoTransaction(UnsignedErgoTransaction(inputs, outputs).toSigned(proofs))
  }

  private def validate(boxes: Seq[ErgoBox], proof: ProverResult, values: Seq[Long],
                       verifier: PredicateVerifier = stub,
                       context: ErgoStateContext = active,
                       resolver: ProofResolver = ProofResolver.empty): Try[Int] =
    withVersions {
      val interpreter: ErgoInterpreter = interpreterFor(context, verifier, resolver)
      transaction(boxes, proof, values, context.currentHeight)
        .statefulValidity(boxes.toIndexedSeq, IndexedSeq.empty, context)(interpreter)
    }

  private val locked: ErgoBox = box(tree(whole.commitment))

  private val goodProof = ProverResult(whole.deflatedProof, spendOf)

  ///////////////////////////////////////////////////////////
  //                    The contract path                  //
  ///////////////////////////////////////////////////////////

  property("a contract box is spent by a transaction that has the facts its proof was made at") {
    validate(Seq(locked), goodProof, Seq(Held)).isSuccess shouldBe true
  }

  property("and by no transaction that differs in a fact the descriptor names") {
    // Output 0 gets less, and the rest goes elsewhere: every Ergo rule is kept.
    validate(Seq(locked), goodProof, Seq(Held - 400000000L, 400000000L)).isSuccess shouldBe false
    // The same rule on a box that holds twice as much.
    val richer = box(tree(whole.commitment), value = 2 * Held)
    validate(Seq(richer), goodProof, Seq(2 * Held)).isSuccess shouldBe false
  }

  property("what the descriptor does not name is free to differ") {
    // Another input and an output for it, as a fee payer would add. Neither fact
    // moves, so the same proof opens the box in this transaction too.
    val other = box(TrueTree, value = 700000000L, id = "d1")
    validate(Seq(locked, other), goodProof, Seq(Held, 700000000L)).isSuccess shouldBe true
    validate(Seq(locked, other), goodProof, Seq(Held, 300000000L, 400000000L)).isSuccess shouldBe true
  }

  property("the box is found wherever it stands among the inputs") {
    // Input 1 now, behind a box of another value: `VALUE(SELF)` is still this box's.
    val other = box(TrueTree, value = 700000000L, id = "d1")
    val proofs = IndexedSeq(nothing, goodProof)
    val tx = ErgoTransaction(UnsignedErgoTransaction(
      IndexedSeq(Input(other.id, nothing), Input(locked.id, goodProof)),
      IndexedSeq(Held, 700000000L).map(new ErgoBoxCandidate(_, TrueTree, Here)))
      .toSigned(proofs))
    val interpreter: ErgoInterpreter = interpreterFor(active, stub)
    withVersions {
      tx.statefulValidity(IndexedSeq(other, locked), IndexedSeq.empty, active)(interpreter)
    }.isSuccess shouldBe true
  }

  property("the rule rides in variable 0 and the descriptor in variable 1") {
    // Both numbers are the spend format: a spend built for other ids opens nothing.
    ModulusInterpreter.PublicInputsVarId shouldBe 0.toByte
    ModulusInterpreter.ContextDescriptorVarId shouldBe 1.toByte
  }

  property("the verifier is asked about the statement the node assembled, and nothing the spender wrote") {
    val asked = new Asked(true)
    validate(Seq(locked), goodProof, Seq(Held - 400000000L, 400000000L), asked).isSuccess shouldBe true

    asked.asked should have length 1
    val (commitment, statement, proof) = asked.asked.head
    // Output 0's value as this transaction has it, not as the proof was made at.
    statement shouldBe ContractStatement.assemble(whole.rule, shape, Array(1L, Held, Held - 400000000L))
    commitment shouldBe ModulusStatement.commitmentOf(statement)
    commitment should not be whole.commitment
    proof shouldBe whole.proof
  }

  property("a contract spend is charged for its proof and for the statement the node wrote") {
    val cost = validate(Seq(locked), goodProof, Seq(Held)).get
    cost.toLong should be >=
      ModulusInterpreter.contractVerificationCost(whole.proof.length, whole.statement.length)

    ModulusInterpreter.contractVerificationCost(100, 0) shouldBe
      ModulusInterpreter.predicateVerificationCost(100)
    ModulusInterpreter.contractVerificationCost(100, 1) shouldBe
      ModulusInterpreter.predicateVerificationCost(100) + 1
    ModulusInterpreter.contractVerificationCost(100, 4000) shouldBe
      ModulusInterpreter.predicateVerificationCost(100) + 1000
  }

  ///////////////////////////////////////////////////////////
  //        Refused before any verifier is consulted       //
  ///////////////////////////////////////////////////////////

  /** A spend of `box` carrying `extension`, against a verifier that would say yes. */
  private def refusedUnasked(box: ErgoBox, extension: ContextExtension): Unit = {
    val asked = new Asked(true)
    validate(Seq(box), ProverResult(whole.deflatedProof, extension), Seq(box.value), asked)
      .isSuccess shouldBe false
    asked.asked shouldBe empty
  }

  private def lockedTo(rule: Array[Byte], descriptor: Array[Byte]): ErgoBox =
    box(tree(ContractStatement.commitmentOf(rule, descriptor)))

  private def descriptorOf(facts: ContextFact*): Array[Byte] = ContextDescriptor.of(facts).get.toBytes

  /** Eighteen bytes of header and nothing after: enough for the node, which reads no more. */
  private def header(numVars: Int, numPublic: Int): Array[Byte] =
    "ZKFS".getBytes("US-ASCII") ++ Array[Byte](2) ++ ByteBuffer.allocate(12)
      .putInt(numVars).putInt(numPublic).putInt(numPublic).array() ++ Array[Byte](0)

  property("another rule or another descriptor is not the one the box is locked to") {
    val otherRule = whole.rule.clone()
    otherRule(otherRule.length - 1) = (otherRule.last ^ 1).toByte
    refusedUnasked(locked, carrying(otherRule, whole.descriptor))

    // As many facts, and as well formed: output 1 in place of output 0.
    val otherDescriptor = descriptorOf(
      ContextFact.One, ContextFact.Value(BoxRef.Self), ContextFact.Value(BoxRef.Output(1)))
    refusedUnasked(locked, carrying(whole.rule, otherDescriptor))
  }

  property("a rule or a descriptor missing, mistyped or in the other's place is refused") {
    refusedUnasked(locked, ContextExtension.empty)
    refusedUnasked(locked, ContextExtension(Map(
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(whole.rule))))
    refusedUnasked(locked, ContextExtension(Map(
      ModulusInterpreter.ContextDescriptorVarId -> ByteArrayConstant(whole.descriptor))))
    refusedUnasked(locked, ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(whole.rule),
      ModulusInterpreter.ContextDescriptorVarId -> IntConstant(7))))
    refusedUnasked(locked, carrying(whole.descriptor, whole.rule))
    refusedUnasked(locked, ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(whole.rule),
      2.toByte -> ByteArrayConstant(whole.descriptor))))
  }

  property("a box locked to something that is not a rule and a descriptor cannot be opened") {
    // Each pair is what the box commits to, so the commitment check passes and
    // the refusal is the next step's.
    val notADescriptor = Array[Byte](1, 2, 3)
    refusedUnasked(lockedTo(whole.rule, notADescriptor), carrying(whole.rule, notADescriptor))

    val notARule = Array.fill[Byte](64)(7)
    refusedUnasked(lockedTo(notARule, whole.descriptor), carrying(notARule, whole.descriptor))

    // A rule of three public columns beside a descriptor of two facts, and of four.
    val two = descriptorOf(ContextFact.One, ContextFact.Value(BoxRef.Self))
    val four = descriptorOf(ContextFact.One, ContextFact.Value(BoxRef.Self),
      ContextFact.Value(BoxRef.Output(0)), ContextFact.SelfIndex)
    refusedUnasked(lockedTo(whole.rule, two), carrying(whole.rule, two))
    refusedUnasked(lockedTo(whole.rule, four), carrying(whole.rule, four))
  }

  property("a cube no block could pay for is refused from its header, and never built") {
    // 2^32 cells of eight bytes for one fact: 34 GB, declared in eighteen bytes.
    val one = descriptorOf(ContextFact.One)
    val vast = header(numVars = 32, numPublic = 1)
    ContractStatement.lengthOf(vast, ContractStatement.shapeOf(vast).get) should be > (1L << 35)
    refusedUnasked(lockedTo(vast, one), carrying(vast, one))

    // And one the verifier itself would not read.
    val wider = header(numVars = 33, numPublic = 1)
    refusedUnasked(lockedTo(wider, one), carrying(wider, one))
  }

  property("a contract box is not opened by a statement its spender brings whole") {
    // Locked as a contract, but to the digest a version 3 box would carry: the
    // statement in variable 0 hashes to it, and that is not what is asked.
    val asStatement = box(tree(ModulusStatement.commitmentOf(whole.statement)))
    refusedUnasked(asStatement, ContextExtension(Map(
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(whole.statement))))
    refusedUnasked(asStatement, spendOf)
  }

  property("a statement box is not opened by a rule and a descriptor") {
    // The other way about: version 3, locked to what a contract's commitment is.
    val asContract = box(tree(whole.commitment, PredicateProposition.VersionInlineDeflated))
    refusedUnasked(asContract, spendOf)
  }

  ///////////////////////////////////////////////////////////
  //          What a block could pay for, exactly          //
  ///////////////////////////////////////////////////////////

  // Whole transactions cannot show this edge, because a statement at the limit
  // costs the whole block and the transaction fails on cost either way. So the
  // interpreter is asked directly, with the context `verifyInput` builds.

  private def affordableBytes: Long =
    (emptyStateContext.currentParameters.maxBlockCost.toLong -
      ModulusInterpreter.PredicateBaseCost) * ModulusInterpreter.BytesPerCostUnit

  /** The interpreter's own answer to `spent` moved whole to output 0 with `result`. */
  private def verdict(spent: ErgoBox, result: ProverResult,
                      verifier: PredicateVerifier): Try[(Boolean, Long)] =
    withVersions {
      val tx = transaction(Seq(spent), result, Seq(spent.value))
      val context = new ErgoContext(active,
        TransactionContext(IndexedSeq(spent), IndexedSeq.empty, tx),
        InputContext(0.toShort, result.extension), costLimit = 1000000L, initCost = 0L)
      interpreterFor(active, verifier).verify(spent.ergoTree, context, result, tx.messageToSign)
    }

  private def asked(rule: Array[Byte], descriptor: Array[Byte], verifier: Asked): Try[(Boolean, Long)] =
    verdict(lockedTo(rule, descriptor),
      ProverResult(ProofCompression.deflate(Array[Byte](1, 2, 3)), carrying(rule, descriptor)), verifier)

  property("a statement of exactly what a block could pay for is assembled, and one byte more is not") {
    // 120 columns of 2^12 cells, and a rule padded so the whole comes to the limit.
    val facts = 120
    val cells = 8L * facts * 4096
    val descriptor = descriptorOf(Seq.fill(facts)(ContextFact.One): _*)
    def padded(length: Long): Array[Byte] = {
      val h = header(numVars = 12, numPublic = facts)
      h ++ new Array[Byte]((length - h.length).toInt)
    }

    val atLimit = padded(affordableBytes - cells)
    val yes = new Asked(true)
    asked(atLimit, descriptor, yes) shouldBe Success((true,
      ModulusInterpreter.contractVerificationCost(3, affordableBytes.toInt)))
    yes.asked should have length 1
    yes.asked.head._2.length.toLong shouldBe affordableBytes

    val past = padded(affordableBytes - cells + 1)
    val unasked = new Asked(true)
    asked(past, descriptor, unasked) shouldBe Success((false, ModulusInterpreter.PredicateBaseCost))
    unasked.asked shouldBe empty
  }

  property("each refusal ahead of the verifier is an answer at the base cost, not a failure") {
    val refused = Success((false, ModulusInterpreter.PredicateBaseCost))
    val two = descriptorOf(ContextFact.One, ContextFact.Value(BoxRef.Self))
    val one = descriptorOf(ContextFact.One)
    val unasked = new Asked(true)

    asked(whole.rule, two, unasked) shouldBe refused                      // counts disagree
    asked(whole.rule, Array[Byte](1, 2, 3), unasked) shouldBe refused     // no descriptor
    asked(Array.fill[Byte](64)(7), whole.descriptor, unasked) shouldBe refused // no rule
    asked(header(numVars = 32, numPublic = 1), one, unasked) shouldBe refused  // unaffordable
    unasked.asked shouldBe empty
  }

  property("a refusal by the verifier is charged in full, as an admission is") {
    val no = new Asked(false)
    asked(whole.rule, whole.descriptor, no) shouldBe Success((false,
      ModulusInterpreter.contractVerificationCost(3, whole.statement.length)))
    no.asked should have length 1
  }

  ///////////////////////////////////////////////////////////
  //                The other statement version            //
  ///////////////////////////////////////////////////////////

  // A rule opens as a version 1 statement or as a version 2 statement, and the
  // node reads the same eighteen bytes of either. Which of them a proof exists
  // for is the verifier's business, and a chain names its verifier.
  // DIVERGENCE.md row 74.

  /** `whole-value` as zkFOL 0.5.0 wrote it: the same facts under a version 1 rule. */
  private val older = ContractVectors.versionOne

  private val lockedOlder: ErgoBox = box(tree(older.commitment))

  private val olderProof = ProverResult(older.deflatedProof, carrying(older.rule, older.descriptor))

  property("a version 1 rule is read, assembled and asked about as a version 2 rule is") {
    older.rule(4) shouldBe 1.toByte
    whole.rule(4) shouldBe 2.toByte
    ContractStatement.shapeOf(older.rule) shouldBe Some(shape)
    older.descriptor shouldBe whole.descriptor
    older.facts shouldBe whole.facts
    older.commitment should not be whole.commitment
    // What the node assembles is what the version 1 compiler proved.
    MessageDigest.getInstance("SHA-256").digest(older.statement) shouldBe older.statementDigest

    val yes = new Asked(true)
    verdict(lockedOlder, olderProof, yes) shouldBe Success((true,
      ModulusInterpreter.contractVerificationCost(older.proof.length, older.statement.length)))
    yes.asked should have length 1
    val (commitment, statement, proof) = yes.asked.head
    commitment shouldBe ModulusStatement.commitmentOf(older.statement)
    statement shouldBe older.statement
    proof shouldBe older.proof
    validate(Seq(lockedOlder), olderProof, Seq(Held), new Asked(true)).isSuccess shouldBe true
  }

  property("a version the header was never laid out for is not read at all") {
    Seq[Byte](0, 3, 4, 127, -128, -1).foreach { version =>
      withClue(s"version $version: ") {
        val rule = whole.rule.clone()
        rule(4) = version
        val unasked = new Asked(true)
        asked(rule, whole.descriptor, unasked) shouldBe
          Success((false, ModulusInterpreter.PredicateBaseCost))
        unasked.asked shouldBe empty
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //                  How the proof travels                //
  ///////////////////////////////////////////////////////////

  property("a contract box takes its proof deflated, and not raw") {
    validate(Seq(locked), ProverResult(whole.proof, spendOf), Seq(Held)).isSuccess shouldBe false
    validate(Seq(locked), ProverResult(Array.emptyByteArray, spendOf), Seq(Held)).isSuccess shouldBe false
  }

  private val referenced: ErgoBox =
    box(tree(whole.commitment, PredicateProposition.VersionContractReferenced))

  private val byDigest = ProverResult(BlockProofs.proofDigest(whole.proof), spendOf)

  property("a version 5 box names its proof by digest, and the block's section supplies it") {
    val held = ProofResolver.fromProofs(Seq(whole.proof))
    validate(Seq(referenced), byDigest, Seq(Held), resolver = held).isSuccess shouldBe true
    // The same contract: a transaction that differs in a fact is refused here too.
    validate(Seq(referenced), byDigest, Seq(Held - 400000000L, 400000000L), resolver = held)
      .isSuccess shouldBe false
  }

  property("a version 5 spend whose proof nobody holds, or that carries it inline, is refused") {
    validate(Seq(referenced), byDigest, Seq(Held)).isSuccess shouldBe false
    val elsewhere = ProofResolver.fromProofs(Seq(Array[Byte](1, 2, 3)))
    validate(Seq(referenced), byDigest, Seq(Held), resolver = elsewhere).isSuccess shouldBe false
    validate(Seq(referenced), goodProof, Seq(Held),
      resolver = ProofResolver.fromProofs(Seq(whole.proof))).isSuccess shouldBe false
  }

  property("a version 5 spend is answered by the proof it names, and by no other a resolver offers") {
    // A resolver that hands the right proof to whoever asks, whatever they ask
    // for. The proof would verify; it is not the one this input named.
    val obliging = new ProofResolver {
      def resolve(proofDigest: Array[Byte]): Option[Array[Byte]] = Some(whole.proof)
    }
    val naming = ProverResult(Array.fill[Byte](32)(7), spendOf)
    validate(Seq(referenced), naming, Seq(Held), resolver = obliging).isSuccess shouldBe false
    validate(Seq(referenced), byDigest, Seq(Held), resolver = obliging).isSuccess shouldBe true
  }

  property("the mempool asks after a version 5 proof it does not hold, and no other contract's") {
    val lookup: ErgoBox.BoxId => Option[ErgoBox] = id =>
      Seq(locked, referenced).find(b => java.util.Arrays.equals(b.id, id))
    val byReference = transaction(Seq(referenced), byDigest, Seq(Held))
    val inline = transaction(Seq(locked), goodProof, Seq(Held))

    MempoolProof.unresolved(byReference, lookup, ProofResolver.empty).map(_.toSeq) shouldBe
      Seq(BlockProofs.proofDigest(whole.proof).toSeq)
    MempoolProof.unresolved(byReference, lookup, ProofResolver.fromProofs(Seq(whole.proof))) shouldBe empty
    MempoolProof.unresolved(inline, lookup, ProofResolver.empty) shouldBe empty
  }

  ///////////////////////////////////////////////////////////
  //          What a contract box shares with the rest     //
  ///////////////////////////////////////////////////////////

  property("a contract box is a predicate, so rule 312 lets it be spent") {
    val both = stateAt(Here, chainWith(Some(Here), predicateOnlyFrom = Some(1)))
    validate(Seq(locked), goodProof, Seq(Held), context = both).isSuccess shouldBe true
  }

  property("a node with no verifier refuses every contract spend") {
    validate(Seq(locked), goodProof, Seq(Held), TestVectorPredicateVerifier.rejectAll)
      .isSuccess shouldBe false
  }

  /** A rent collection of `spent`: no proof, the recreated output named in variable 127. */
  private def collected(spent: ErgoBox, context: UpcomingStateContext): Try[Int] = {
    val rent = ProverResult(Array.emptyByteArray,
      ContextExtension(Map(WalletConstants.StorageIndexVarId -> ShortConstant(0))))
    val out = new ErgoBoxCandidate(spent.value, spent.ergoTree, context.currentHeight)
    val tx = ErgoTransaction(
      UnsignedErgoTransaction(IndexedSeq(Input(spent.id, rent)), IndexedSeq(out)).toSigned(IndexedSeq(rent)))
    // The verifier rejects everything, so an admission is upstream's rent rule.
    withVersions {
      tx.statefulValidity(IndexedSeq(spent), IndexedSeq.empty, context)(
        interpreterFor(context, TestVectorPredicateVerifier.rejectAll))
    }
  }

  private val Expired: Int = WalletConstants.StoragePeriod + 10

  property("an expired contract box is still collectable for storage rent") {
    val expired = stateAt(Expired, chainWith(Some(Here)))
    Seq(locked, referenced).foreach { spent =>
      collected(spent, expired).isSuccess shouldBe true
    }
  }

  ///////////////////////////////////////////////////////////
  //        The height a chain reads contracts from        //
  ///////////////////////////////////////////////////////////

  // `contractsFromHeight`, DIVERGENCE row 69. Below it, and on a chain that names
  // none, a node with this code must answer every spend of such a box as a node
  // without it does, or the two disagree about a block before the height.

  /** A spend with a good proof for it, against a verifier that would say yes. */
  private def opened(context: ErgoStateContext, spent: ErgoBox = locked,
                     proof: ProverResult = goodProof): (Boolean, Int) = {
    val yes = new Asked(true)
    val resolver = ProofResolver.fromProofs(Seq(whole.proof))
    (validate(Seq(spent), proof, Seq(Held), yes, context, resolver).isSuccess, yes.asked.length)
  }

  property("contract boxes open from the height the chain names, and not one block sooner") {
    opened(stateAt(Here, chainWith(Some(Here)))) shouldBe ((true, 1))
    opened(stateAt(Here, chainWith(Some(Here + 1)))) shouldBe ((false, 0))
    opened(stateAt(Here + 1, chainWith(Some(Here + 1)))) shouldBe ((true, 1))
    opened(stateAt(Here + 1000, chainWith(Some(Here + 1)))) shouldBe ((true, 1))
    // Version 5 with them.
    opened(stateAt(Here, chainWith(Some(Here))), referenced, byDigest) shouldBe ((true, 1))
    opened(stateAt(Here, chainWith(Some(Here + 1))), referenced, byDigest) shouldBe ((false, 0))
  }

  property("a chain that names no height never reads a contract box") {
    chainSettings.contractsFromHeight shouldBe None
    opened(emptyStateContext) shouldBe ((false, 0))
    opened(stateAt(Here + 1000000, chainWith(None))) shouldBe ((false, 0))
    opened(emptyStateContext, referenced, byDigest) shouldBe ((false, 0))
  }

  property("the height is the chain's to name in its configuration, and unset is never") {
    val file = java.io.File.createTempFile("contracts-from-height", ".conf")
    try {
      java.nio.file.Files.write(file.toPath, "ergo.chain.contractsFromHeight = 7".getBytes("UTF-8"))
      val named = ChainSettingsReader.read(file.getPath).get
      named.contractsFromHeight shouldBe Some(7)
      named.contractsAt(6) shouldBe false
      named.contractsAt(7) shouldBe true
      named.contractsAt(8) shouldBe true
    } finally file.delete()

    chainSettings.contractsFromHeight shouldBe None
    chainSettings.contractsAt(0) shouldBe false
    chainSettings.contractsAt(Int.MaxValue) shouldBe false
    chainSettings.copy(contractsFromHeight = Some(0)).contractsAt(0) shouldBe true
  }

  property("the node's interpreter is built with the chain's height") {
    // `ModulusInterpreter.apply` is what block application, the mempool and the
    // miner all call. An interpreter that forgot the setting would refuse every
    // contract spend on a chain whose rule 312 had already let it through.
    val named = chainWith(Some(123))
    ModulusInterpreter(active.currentParameters, named).contractsFromHeight shouldBe Some(123)
    ModulusInterpreter(active.currentParameters, chainSettings).contractsFromHeight shouldBe None
  }

  property("an interpreter built without the setting does not read one either") {
    // The default of the constructor, which is what every other spec in this
    // package builds: nothing that was written before contracts changes.
    val yes = new Asked(true)
    val unset: ErgoInterpreter = new ModulusInterpreter(active.currentParameters, yes)
    withVersions {
      transaction(Seq(locked), goodProof, Seq(Held))
        .statefulValidity(IndexedSeq(locked), IndexedSeq.empty, active)(unset)
    }.isSuccess shouldBe false
    yes.asked shouldBe empty
  }

  property("below the height a contract box is answered as a version nobody knows is") {
    // Version 6 is no version, so this is what a node without the code does with 4.
    val unknown = {
      val bytes = PredicateProposition.toBytes(whole.commitment)
      bytes(3) = 6.toByte
      box(withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(bytes)))
    }
    val before = stateAt(Here, chainWith(Some(Here + 1)))
    PredicateProposition.parseVersioned(unknown.ergoTree.bytes) shouldBe None
    opened(before, unknown) shouldBe opened(before, locked)
    opened(before, unknown) shouldBe ((false, 0))

    // And under rule 312, where neither is a predicate.
    val before312 = stateAt(Here, chainWith(Some(Here + 1), predicateOnlyFrom = Some(1)))
    opened(before312, unknown) shouldBe opened(before312, locked)
    opened(before312, locked) shouldBe ((false, 0))
  }

  property("below the height rule 312 treats a contract box as it did before, rent included") {
    // Where the rule is on, a node without the code refuses every spend of such a
    // box, a rent collection among them: it is locked by nothing the rule knows.
    // Where the rule is off, upstream's rent rule collects it as any expired box.
    val before = Some(Expired + 1)
    collected(locked, stateAt(Expired, chainWith(before, predicateOnlyFrom = Some(1)))).isSuccess shouldBe false
    collected(locked, stateAt(Expired, chainWith(before))).isSuccess shouldBe true
    // From the height on it is a predicate, and collectable under the rule too.
    collected(locked, stateAt(Expired + 1, chainWith(before, predicateOnlyFrom = Some(1)))).isSuccess shouldBe true
  }

  ///////////////////////////////////////////////////////////
  //                    The real verifier                  //
  ///////////////////////////////////////////////////////////

  private def native: NativePredicateVerifier = ContractVectors.nativeVerifier match {
    case Right(loaded) => loaded
    case Left(missing) => cancel(missing)
  }

  property("a real proof opens the box for the transaction it was made for") {
    val v = native
    validate(Seq(locked), goodProof, Seq(Held), v).isSuccess shouldBe true
    val held = ProofResolver.fromProofs(Seq(whole.proof))
    validate(Seq(referenced), byDigest, Seq(Held), v, resolver = held).isSuccess shouldBe true
  }

  property("and for one that differs only in what the descriptor does not name") {
    val v = native
    val other = box(TrueTree, value = 700000000L, id = "d1")
    validate(Seq(locked, other), goodProof, Seq(Held, 300000000L, 400000000L), v).isSuccess shouldBe true
  }

  property("and for none that moves a nanocoin less to output 0") {
    val v = native
    val other = box(TrueTree, value = 700000000L, id = "d1")
    validate(Seq(locked, other), goodProof, Seq(Held - 1, 700000001L), v).isSuccess shouldBe false
    validate(Seq(locked, other), goodProof, Seq(Held + 1, 699999999L), v).isSuccess shouldBe false
    validate(Seq(locked), goodProof, Seq(Held - 400000000L, 400000000L), v).isSuccess shouldBe false
  }

  property("and a mangled proof opens nothing") {
    val v = native
    val mangled = whole.proof.clone()
    mangled(mangled.length / 2) = (mangled(mangled.length / 2) ^ 1).toByte
    validate(Seq(locked), ProverResult(ProofCompression.deflate(mangled), spendOf), Seq(Held), v)
      .isSuccess shouldBe false
  }

  property("the library reads one statement version, and refuses a spend written in the other") {
    val v = native
    // The identity a chain names says which version: the vectors here are version 2.
    v.id should startWith("zkfol-native:zkfol-statement-v2/")
    verdict(locked, goodProof, v) shouldBe Success((true,
      ModulusInterpreter.contractVerificationCost(whole.proof.length, whole.statement.length)))
    // The version 1 spend of the same transaction is a real one, proved and verified
    // by the version 1 library. This library is asked about it and says no, so the
    // refusal is charged in full like any other the verifier makes.
    verdict(lockedOlder, olderProof, v) shouldBe Success((false,
      ModulusInterpreter.contractVerificationCost(older.proof.length, older.statement.length)))
    validate(Seq(lockedOlder), olderProof, Seq(Held), v).isSuccess shouldBe false
  }
}
