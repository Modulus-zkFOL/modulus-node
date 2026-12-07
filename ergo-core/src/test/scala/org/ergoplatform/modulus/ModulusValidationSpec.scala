package org.ergoplatform.modulus

import org.ergoplatform.modifiers.history.CPreHeader
import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.nodeView.state.{ErgoStateContext, UpcomingStateContext}
import org.ergoplatform.wallet.protocol.{Constants => WalletConstants}
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input}
import scorex.util.ModifierId
import sigma.Colls
import sigma.ast.{ByteArrayConstant, ErgoTree, IntConstant, ShortConstant}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.ErgoTreeSerializer
import sigma.VersionContext

import scala.util.Try

/**
  * The Modulus predicate path as the node actually runs it: whole transactions
  * through `ErgoTransaction.statefulValidity`, the same entry point block
  * application, mempool admission and block assembly all reach.
  *
  * These deliberately do not call `ModulusInterpreter.verify` directly. The claim
  * being tested is that a predicate spend is admitted or refused by the real
  * stateful validation path, and only driving that path can show it.
  */
class ModulusValidationSpec extends ErgoCorePropertyTest {

  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val BoxValue = 1000000000L
  private val publicInputs = Array[Byte](1, 2, 3, 4)

  // The box is locked to the statement, so the commitment is that statement's digest
  // rather than an arbitrary 32 bytes: ModulusInterpreter refuses a spend whose
  // extension does not hash to what the box carries, before any verifier is consulted.
  private val commitment = ModulusStatement.commitmentOf(publicInputs)
  private val otherCommitment = PredicateCommitment.fromBytes(Array.fill[Byte](32)(9)).get
  private val goodProof = Array.tabulate[Byte](64)(i => (i * 3).toByte)

  private def withVersions[T](f: => T): T = VersionContext.withVersions(3.toByte, 0.toByte)(f)

  /** A verifier accepting exactly the one triple these tests treat as valid. */
  private val verifier = TestVectorPredicateVerifier((commitment, publicInputs, goodProof))

  private def interpreter: ErgoInterpreter =
    new ModulusInterpreter(emptyStateContext.currentParameters, verifier)

  private def modulusTree(c: PredicateCommitment): ErgoTree =
    withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(PredicateProposition.toBytes(c)))

  private def boxLockedBy(tree: ErgoTree): ErgoBox =
    new ErgoBox(BoxValue, tree, Colls.emptyColl, Map.empty,
      ModifierId @@ ("c9" * 32), 0, 0)

  /** Spend `box`, paying the whole value back to the same proposition. */
  private def spend(box: ErgoBox, proof: Array[Byte], extension: ContextExtension): ErgoTransaction = {
    val input = Input(box.id, ProverResult(proof, extension))
    val out = new ErgoBoxCandidate(box.value, box.ergoTree, emptyStateContext.currentHeight)
    ErgoTransaction(UnsignedErgoTransaction(IndexedSeq(input), IndexedSeq(out))
      .toSigned(IndexedSeq(ProverResult(proof, extension))))
  }

  private def validate(box: ErgoBox, proof: Array[Byte], extension: ContextExtension): Try[Int] =
    withVersions {
      spend(box, proof, extension)
        .statefulValidity(IndexedSeq(box), IndexedSeq.empty, emptyStateContext)(interpreter)
    }

  private def inputsExtension(pi: Array[Byte]): ContextExtension =
    ContextExtension(Map(ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(pi)))

  ///////////////////////////////////////////////////////////
  //                   The predicate path                  //
  ///////////////////////////////////////////////////////////

  property("a predicate spend with a valid proof is admitted") {
    val r = validate(boxLockedBy(modulusTree(commitment)), goodProof, inputsExtension(publicInputs))
    r.isSuccess shouldBe true
  }

  property("the predicate spend is charged for the length of the proof it checked") {
    val cost = validate(boxLockedBy(modulusTree(commitment)), goodProof, inputsExtension(publicInputs)).get
    // initialisation plus one input plus one output plus the predicate verification
    cost.toLong should be >= ModulusInterpreter.predicateVerificationCost(goodProof.length)
  }

  property("a longer proof costs strictly more than a shorter one") {
    val short = ModulusInterpreter.predicateVerificationCost(1)
    val long = ModulusInterpreter.predicateVerificationCost(1 + ModulusInterpreter.BytesPerCostUnit)
    long should be > short
  }

  property("an empty proof still costs the base") {
    ModulusInterpreter.predicateVerificationCost(0) shouldBe ModulusInterpreter.PredicateBaseCost
  }

  property("a block cannot hold more proof bytes than the cost ceiling admits") {
    // The point of pricing by length: the ceiling bounds total proof bytes, so a
    // block of large proofs cannot outrun a validator the way a flat price let it.
    val ceiling = 1000000L // maxBlockCost default
    val perProof = ModulusInterpreter.predicateVerificationCost(4 * 1024 * 1024)
    perProof should be > ceiling
  }

  property("a predicate spend with a wrong proof is refused") {
    val wrong = goodProof.clone(); wrong(0) = (wrong(0) + 1).toByte
    validate(boxLockedBy(modulusTree(commitment)), wrong, inputsExtension(publicInputs)).isSuccess shouldBe false
  }

  property("a predicate spend with wrong public inputs is refused") {
    validate(boxLockedBy(modulusTree(commitment)), goodProof, inputsExtension(Array[Byte](9, 9))).isSuccess shouldBe false
  }

  property("a proof valid for one commitment does not spend another") {
    validate(boxLockedBy(modulusTree(otherCommitment)), goodProof, inputsExtension(publicInputs)).isSuccess shouldBe false
  }

  property("a predicate spend with no public inputs declared is refused") {
    validate(boxLockedBy(modulusTree(commitment)), goodProof, ContextExtension.empty).isSuccess shouldBe false
  }

  property("public inputs in the wrong context variable are not found") {
    val wrongVar = ContextExtension(Map(5.toByte -> ByteArrayConstant(publicInputs)))
    validate(boxLockedBy(modulusTree(commitment)), goodProof, wrongVar).isSuccess shouldBe false
  }

  property("public inputs of the wrong type are treated as absent, not as a crash") {
    val wrongType = ContextExtension(Map(ModulusInterpreter.PublicInputsVarId -> IntConstant(7)))
    validate(boxLockedBy(modulusTree(commitment)), goodProof, wrongType).isSuccess shouldBe false
  }

  ///////////////////////////////////////////////////////////
  //          ErgoScript is bypassed, not deleted          //
  ///////////////////////////////////////////////////////////

  property("an ordinary script-locked box still validates where the predicate rule is off") {
    // Rule `txNonPredicateProposition` (312) is opt-in per chain: unset
    // `predicateOnlyFromHeight` leaves Ergo's behaviour, which is what this context has.
    validate(boxLockedBy(TrueTree), Array.emptyByteArray, ContextExtension.empty).isSuccess shouldBe true
  }

  property("the same box is refused once the predicate rule has activated") {
    // DIVERGENCE row 61. Same box, same proof, same interpreter: the only difference is
    // that this chain switches the rule on, so the sigma path is no longer open to a user.
    val r = withVersions {
      spend(boxLockedBy(TrueTree), Array.emptyByteArray, ContextExtension.empty)
        .statefulValidity(IndexedSeq(boxLockedBy(TrueTree)), IndexedSeq.empty, predicateOnlyContext)(interpreter)
    }
    r.isSuccess shouldBe false
  }

  property("the sigma path is still reachable after activation, for what the protocol spends") {
    // What changed is who may reach ErgoScript, not that the dispatch went away.
    ProtocolPropositions(chainSettings).permits(chainSettings.monetary.feeProposition) shouldBe true
  }

  /** The same context, on a chain that has switched rule 312 on from height one. */
  private lazy val predicateOnlyContext = {
    val on = chainSettings.copy(predicateOnlyFromHeight = Some(1))
    ErgoStateContext.empty(genesisStateDigest, on, parameters)
  }

  property("a node with no verifier installed refuses every predicate spend") {
    val rejecting = new ModulusInterpreter(emptyStateContext.currentParameters,
      TestVectorPredicateVerifier.rejectAll)
    val box = boxLockedBy(modulusTree(commitment))
    val r = withVersions {
      spend(box, goodProof, inputsExtension(publicInputs))
        .statefulValidity(IndexedSeq(box), IndexedSeq.empty, emptyStateContext)(rejecting)
    }
    r.isSuccess shouldBe false
  }

  ///////////////////////////////////////////////////////////
  //      Empty proof: storage rent, not anyone-can-spend  //
  ///////////////////////////////////////////////////////////

  property("an empty proof does not spend a Modulus box that is not storage rent") {
    // no context variable 127 and the box is far from expiry, so upstream's storage
    // rent branch does not apply and the ErgoTree path must refuse an unparsed tree
    validate(boxLockedBy(modulusTree(commitment)), Array.emptyByteArray, ContextExtension.empty)
      .isSuccess shouldBe false
  }

  property("an empty proof with only the storage rent variable set is still refused before expiry") {
    val rentShaped = ContextExtension(Map(127.toByte -> sigma.ast.ShortConstant(0)))
    validate(boxLockedBy(modulusTree(commitment)), Array.emptyByteArray, rentShaped)
      .isSuccess shouldBe false
  }

  ///////////////////////////////////////////////////////////
  //          The statement pinned to the box              //
  ///////////////////////////////////////////////////////////

  // A verifier that says yes to a triple whose statement does not hash to its
  // commitment. Nothing stops someone registering one: a verifier answers "does this
  // proof establish this statement", and whether that is the statement the box was
  // locked to is not its question. These check that it is asked anyway, ahead of the
  // verifier, where no registration can reach it.
  private val permissiveVerifier =
    TestVectorPredicateVerifier((otherCommitment, publicInputs, goodProof))

  private def validateWith(v: PredicateVerifier, box: ErgoBox, proof: Array[Byte],
                           ext: ContextExtension): Try[Int] =
    withVersions {
      spend(box, proof, ext).statefulValidity(IndexedSeq(box), IndexedSeq.empty, emptyStateContext)(
        new ModulusInterpreter(emptyStateContext.currentParameters, v))
    }

  property("a statement that does not hash to the box is refused, verifier notwithstanding") {
    // The verifier would admit this exact triple.
    permissiveVerifier.verify(otherCommitment, publicInputs, goodProof) shouldBe true
    // The box is not locked to that statement, so the spend dies before it is asked.
    validateWith(permissiveVerifier, boxLockedBy(modulusTree(otherCommitment)), goodProof,
      inputsExtension(publicInputs)).isSuccess shouldBe false
  }

  property("altering one byte of the statement unpins it from the box") {
    val altered = publicInputs.clone(); altered(0) = (altered(0) + 1).toByte
    ModulusStatement.pins(commitment, publicInputs) shouldBe true
    ModulusStatement.pins(commitment, altered) shouldBe false
    validate(boxLockedBy(modulusTree(commitment)), goodProof,
      inputsExtension(altered)).isSuccess shouldBe false
  }

  property("the commitment of a statement pins that statement and no other") {
    ModulusStatement.pins(ModulusStatement.commitmentOf(publicInputs), publicInputs) shouldBe true
    ModulusStatement.pins(ModulusStatement.commitmentOf(Array.emptyByteArray), publicInputs) shouldBe false
  }

  property("pinning is total: a null statement is answered, not thrown at") {
    ModulusStatement.pins(commitment, null) shouldBe false
    ModulusStatement.pins(null, publicInputs) shouldBe false
  }

  ///////////////////////////////////////////////////////////
  //               The deflated proof carriage             //
  ///////////////////////////////////////////////////////////

  // Bulky and compressible, the shape a real proof has, so that what arrives
  // and what gets verified differ enough for a cost assertion to tell them
  // apart.
  private val bulkyProof =
    Array.tabulate[Byte](8192)(i => if (i % 16 == 0) (i / 16).toByte else 0)
  private val deflatedProof = ProofCompression.deflate(bulkyProof)
  private val bulkyVerifier = TestVectorPredicateVerifier((commitment, publicInputs, bulkyProof))

  private def deflatedTree(c: PredicateCommitment): ErgoTree =
    withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(
      PredicateProposition.toBytes(c, PredicateProposition.VersionInlineDeflated)))

  private def validateDeflated(box: ErgoBox, proof: Array[Byte], ext: ContextExtension): Try[Int] =
    withVersions {
      spend(box, proof, ext).statefulValidity(IndexedSeq(box), IndexedSeq.empty, emptyStateContext)(
        new ModulusInterpreter(emptyStateContext.currentParameters, bulkyVerifier))
    }

  property("the deflated form is what makes a bulky proof fit the input field") {
    deflatedProof.length should be < bulkyProof.length / 4
    deflatedProof.length should be < 65535
  }

  property("a deflated spend is admitted") {
    validateDeflated(boxLockedBy(deflatedTree(commitment)), deflatedProof,
      inputsExtension(publicInputs)).isSuccess shouldBe true
  }

  property("a deflated spend is priced on what it inflates to, not what it arrived as") {
    val cost = validateDeflated(boxLockedBy(deflatedTree(commitment)), deflatedProof,
      inputsExtension(publicInputs)).get
    // The whole point: a compressible proof must not buy a discount on the
    // verification it causes.
    cost.toLong should be >= ModulusInterpreter.predicateVerificationCost(bulkyProof.length)
    ModulusInterpreter.predicateVerificationCost(bulkyProof.length) should be >
      ModulusInterpreter.predicateVerificationCost(deflatedProof.length)
  }

  ///////////////////////////////////////////////////////////
  //     What bounds inflation, now that no constant does  //
  ///////////////////////////////////////////////////////////

  // The cost model, and nothing else. A proof of n bytes costs PredicateBaseCost
  // plus one unit per BytesPerCostUnit, so anything past this cannot fit under
  // maxBlockCost in any block and could never have been admitted.
  private def affordableBytes: Long =
    (emptyStateContext.currentParameters.maxBlockCost.toLong -
      ModulusInterpreter.PredicateBaseCost) * ModulusInterpreter.BytesPerCostUnit

  private def verifierFor(proof: Array[Byte]): PredicateVerifier =
    TestVectorPredicateVerifier((commitment, publicInputs, proof))

  private def validateDeflatedWith(v: PredicateVerifier, proof: Array[Byte]): Try[Int] = {
    val box = boxLockedBy(deflatedTree(commitment))
    withVersions {
      spend(box, proof, inputsExtension(publicInputs))
        .statefulValidity(IndexedSeq(box), IndexedSeq.empty, emptyStateContext)(
          new ModulusInterpreter(emptyStateContext.currentParameters, v))
    }
  }

  property("a proof past the old 256 KiB constant is admitted, because it can be paid for") {
    // 269790 was the doubled `fibonacci` kernel, which the constant refused while
    // it was inline-eligible by the only test that matters: its deflated length.
    val big = Array.tabulate[Byte](269790)(i => if (i % 16 == 0) (i / 16).toByte else 0)
    val squeezed = ProofCompression.deflate(big)
    squeezed.length should be < 65535
    ModulusInterpreter.predicateVerificationCost(big.length) should be <
      emptyStateContext.currentParameters.maxBlockCost.toLong
    validateDeflatedWith(verifierFor(big), squeezed).isSuccess shouldBe true
  }

  property("a bomb no block could pay for is refused rather than allocated") {
    val over = (affordableBytes + 1).toInt
    over should be > 256 * 1024 // the bound moved with the parameters, it is not the old constant
    val bomb = ProofCompression.deflate(new Array[Byte](over))
    bomb.length should be < 8 * 1024
    validateDeflatedWith(verifierFor(new Array[Byte](over)), bomb).isSuccess shouldBe false
  }

  property("a raw proof offered to a deflated box is refused") {
    validateDeflated(boxLockedBy(deflatedTree(commitment)), bulkyProof,
      inputsExtension(publicInputs)).isSuccess shouldBe false
  }

  property("an inline box still takes a raw proof, so the older form is untouched") {
    validate(boxLockedBy(modulusTree(commitment)), goodProof,
      inputsExtension(publicInputs)).isSuccess shouldBe true
  }

  ///////////////////////////////////////////////////////////
  //          Storage rent against a predicate box         //
  ///////////////////////////////////////////////////////////

  // Upstream lets anyone collect an expired box by spending it with no proof
  // and the recreated output's index in context variable 127. A Modulus box
  // must stay collectable that way, so `ModulusInterpreter` stands aside for a
  // rent-shaped spend rather than answering it. Standing aside has an edge:
  // upstream recovers from a throwing rent check by falling through to the
  // ErgoTree path, and a predicate box has no business there. Hence the guard.

  private implicit val chain: org.ergoplatform.settings.ChainSettings = chainSettings

  /** The same context, moved far enough forward that boxes have expired. */
  private def atHeight(h: Int): UpcomingStateContext = {
    val ph = emptyStateContext.predictedHeader
    emptyStateContext.copy(predictedHeader =
      CPreHeader(ph.version, ph.parentId, ph.timestamp, ph.nBits, h, ph.votes, ph.minerPk))
  }

  private val expired = atHeight(WalletConstants.StoragePeriod + 10)

  /** Spend `box` with no proof, offering `ext`, against an expired-height context. */
  private def collectRent(box: ErgoBox, ext: ContextExtension): Try[Int] = {
    val input = Input(box.id, ProverResult(Array.emptyByteArray, ext))
    val out = new ErgoBoxCandidate(box.value, box.ergoTree, expired.currentHeight)
    val tx = ErgoTransaction(UnsignedErgoTransaction(IndexedSeq(input), IndexedSeq(out))
      .toSigned(IndexedSeq(ProverResult(Array.emptyByteArray, ext))))
    withVersions {
      tx.statefulValidity(IndexedSeq(box), IndexedSeq.empty, expired)(
        new ModulusInterpreter(expired.currentParameters, TestVectorPredicateVerifier.rejectAll))
    }
  }

  private def rentIndex(v: sigma.ast.EvaluatedValue[_ <: sigma.ast.SType]): ContextExtension =
    ContextExtension(Map(WalletConstants.StorageIndexVarId -> v))

  property("an expired predicate box is still collectable for storage rent") {
    // The point of standing aside. Note the verifier here rejects everything,
    // so an admission can only have come from upstream's rent rule.
    collectRent(boxLockedBy(modulusTree(commitment)), rentIndex(ShortConstant(0)))
      .isSuccess shouldBe true
  }

  property("a rent spend naming an output that does not exist is refused") {
    collectRent(boxLockedBy(modulusTree(commitment)), rentIndex(ShortConstant(5)))
      .isSuccess shouldBe false
  }

  property("a rent spend whose index is not a Short is refused") {
    collectRent(boxLockedBy(modulusTree(commitment)), rentIndex(IntConstant(0)))
      .isSuccess shouldBe false
  }

  property("an empty proof without variable 127 is a predicate spend, and refused") {
    // Not rent-shaped, so it never reaches upstream: the verifier answers it.
    collectRent(boxLockedBy(modulusTree(commitment)), ContextExtension(Map.empty))
      .isSuccess shouldBe false
  }

  // What these do not show, stated rather than implied: the last three refuse
  // whether the guard is present or not, because DIVERGENCE.md row 19 makes the
  // soft-fork path they protect against unreachable. Their value is that the
  // refusals are pinned, and that the first property pins the admission the
  // guard must not break. The guard itself is defence in depth against row 19
  // being weakened, and no test on this chain can distinguish it.
}
