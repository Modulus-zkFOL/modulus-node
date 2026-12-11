package org.ergoplatform.modulus

import org.ergoplatform.modifiers.history.CPreHeader
import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.nodeView.ErgoContext
import org.ergoplatform.nodeView.state.{ErgoStateContext, UpcomingStateContext}
import org.ergoplatform.sdk.wallet.protocol.context.TransactionContext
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
                          height: Int = emptyStateContext.currentHeight): ErgoTransaction = {
    val proofs = (proof +: Seq.fill(boxes.length - 1)(nothing)).toIndexedSeq
    val inputs = boxes.zip(proofs).map { case (b, p) => Input(b.id, p) }.toIndexedSeq
    val outputs = values.map(new ErgoBoxCandidate(_, TrueTree, height)).toIndexedSeq
    ErgoTransaction(UnsignedErgoTransaction(inputs, outputs).toSigned(proofs))
  }

  private def validate(boxes: Seq[ErgoBox], proof: ProverResult, values: Seq[Long],
                       verifier: PredicateVerifier = stub,
                       context: ErgoStateContext = emptyStateContext,
                       resolver: ProofResolver = ProofResolver.empty): Try[Int] =
    withVersions {
      val interpreter: ErgoInterpreter =
        new ModulusInterpreter(context.currentParameters, verifier, resolver)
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
      IndexedSeq(Held, 700000000L).map(new ErgoBoxCandidate(_, TrueTree, emptyStateContext.currentHeight)))
      .toSigned(proofs))
    val interpreter: ErgoInterpreter = new ModulusInterpreter(emptyStateContext.currentParameters, stub)
    withVersions {
      tx.statefulValidity(IndexedSeq(other, locked), IndexedSeq.empty, emptyStateContext)(interpreter)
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
    "ZKFS".getBytes("US-ASCII") ++ Array[Byte](1) ++ ByteBuffer.allocate(12)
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

  private def asked(rule: Array[Byte], descriptor: Array[Byte], verifier: Asked): Try[(Boolean, Long)] =
    withVersions {
      val spent = lockedTo(rule, descriptor)
      val result = ProverResult(ProofCompression.deflate(Array[Byte](1, 2, 3)), carrying(rule, descriptor))
      val tx = transaction(Seq(spent), result, Seq(spent.value))
      val context = new ErgoContext(emptyStateContext,
        TransactionContext(IndexedSeq(spent), IndexedSeq.empty, tx),
        InputContext(0.toShort, result.extension), costLimit = 1000000L, initCost = 0L)
      new ModulusInterpreter(emptyStateContext.currentParameters, verifier)
        .verify(spent.ergoTree, context, result, tx.messageToSign)
    }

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
    val on = ErgoStateContext.empty(genesisStateDigest,
      chainSettings.copy(predicateOnlyFromHeight = Some(1)), parameters)
    validate(Seq(locked), goodProof, Seq(Held), context = on).isSuccess shouldBe true
  }

  property("a node with no verifier refuses every contract spend") {
    validate(Seq(locked), goodProof, Seq(Held), TestVectorPredicateVerifier.rejectAll)
      .isSuccess shouldBe false
  }

  private implicit val chain: org.ergoplatform.settings.ChainSettings = chainSettings

  property("an expired contract box is still collectable for storage rent") {
    val ph = emptyStateContext.predictedHeader
    val expired: UpcomingStateContext = emptyStateContext.copy(predictedHeader = CPreHeader(
      ph.version, ph.parentId, ph.timestamp, ph.nBits, WalletConstants.StoragePeriod + 10, ph.votes, ph.minerPk))
    val rent = ProverResult(Array.emptyByteArray,
      ContextExtension(Map(WalletConstants.StorageIndexVarId -> ShortConstant(0))))

    Seq(locked, referenced).foreach { spent =>
      val input = Input(spent.id, rent)
      val out = new ErgoBoxCandidate(spent.value, spent.ergoTree, expired.currentHeight)
      val tx = ErgoTransaction(
        UnsignedErgoTransaction(IndexedSeq(input), IndexedSeq(out)).toSigned(IndexedSeq(rent)))
      // The verifier rejects everything, so an admission is upstream's rent rule.
      val collected = withVersions {
        tx.statefulValidity(IndexedSeq(spent), IndexedSeq.empty, expired)(
          new ModulusInterpreter(expired.currentParameters, TestVectorPredicateVerifier.rejectAll))
      }
      collected.isSuccess shouldBe true
    }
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
}
