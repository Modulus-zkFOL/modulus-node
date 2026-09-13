package org.ergoplatform.modulus

import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input}
import scorex.util.ModifierId
import sigma.Colls
import sigma.ast.{ByteArrayConstant, ErgoTree, IntConstant}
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
  private val commitment = PredicateCommitment.fromBytes(Array.tabulate[Byte](32)(i => (i + 1).toByte)).get
  private val otherCommitment = PredicateCommitment.fromBytes(Array.fill[Byte](32)(9)).get
  private val publicInputs = Array[Byte](1, 2, 3, 4)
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

  property("an ordinary script-locked box still validates through the sigma path") {
    validate(boxLockedBy(TrueTree), Array.emptyByteArray, ContextExtension.empty).isSuccess shouldBe true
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

  property("a bomb in the proof field is refused") {
    val bomb = ProofCompression.deflate(new Array[Byte](4 * 1024 * 1024))
    validateDeflated(boxLockedBy(deflatedTree(commitment)), bomb,
      inputsExtension(publicInputs)).isSuccess shouldBe false
  }

  property("a raw proof offered to a deflated box is refused") {
    validateDeflated(boxLockedBy(deflatedTree(commitment)), bulkyProof,
      inputsExtension(publicInputs)).isSuccess shouldBe false
  }

  property("an inline box still takes a raw proof, so the older form is untouched") {
    validate(boxLockedBy(modulusTree(commitment)), goodProof,
      inputsExtension(publicInputs)).isSuccess shouldBe true
  }
}
