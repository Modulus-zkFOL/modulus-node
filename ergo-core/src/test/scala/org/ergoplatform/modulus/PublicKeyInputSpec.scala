package org.ergoplatform.modulus

import org.ergoplatform.modifiers.history.CPreHeader
import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.nodeView.state.UpcomingStateContext
import org.ergoplatform.settings.ChainSettings
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.crypto.ErgoSignature
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.wallet.protocol.{Constants => WalletConstants}
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input, P2PKAddress, UnsignedInput}
import org.scalacheck.Gen
import scorex.util.ModifierId
import sigma.Colls
import sigma.ast.{ByteArrayConstant, ErgoTree, EvaluatedValue, SType, ShortConstant}
import sigma.crypto.CryptoConstants
import sigma.data.{ProveDHTuple, ProveDlog}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.{ErgoTreeSerializer, GroupElementSerializer}
import sigmastate.crypto.DLogProtocol.DLogProverInput

import scala.util.Try

/**
  * A box somebody owns, on a chain where zkFOL is the only language.
  *
  * Rule `txNonPredicateProposition` (312) refused every input that was neither a
  * predicate nor the protocol's own, a wallet's among them. From the height a
  * chain reads contracts from it admits one more shape, the pay-to-public-key
  * proposition, and leaves what such a box needs to the sigma verifier
  * (`DIVERGENCE.md` row 72, `PublicKeyProposition`).
  *
  * Three things are held here. The shape is exactly what a wallet writes, and
  * nothing near it. The rule admits it from the height, not before, and not on a
  * chain that names none. And admitting it gives nothing away: the signature
  * still decides, and every other script is as refused as it was.
  *
  * Whole transactions through `ErgoTransaction.statefulValidity`, with real
  * Schnorr signatures from the wallet's own signer.
  */
class PublicKeyInputSpec extends ErgoCorePropertyTest {

  import ContractGenerators.withVersions
  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val Here: Int = emptyStateContext.currentHeight
  private val Held: Long = 1000000000L

  private val keyGen: Gen[DLogProverInput] = Gen.delay(Gen.const(DLogProverInput.random()))

  private def treeOf(key: ProveDlog): ErgoTree = ErgoTree.fromSigmaBoolean(key)

  private def parsed(bytes: Array[Byte]): ErgoTree =
    withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(bytes))

  private def box(tree: ErgoTree, value: Long = Held, id: String = "c9"): ErgoBox =
    new ErgoBox(value, tree, Colls.emptyColl, Map.empty, ModifierId @@ (id * 32), 0, 0)

  ///////////////////////////////////////////////////////////
  //                        The shape                      //
  ///////////////////////////////////////////////////////////

  property("what a wallet writes for a key is the thirty-six bytes the rule knows") {
    forAll(keyGen) { secret =>
      val key = secret.publicImage
      val bytes = treeOf(key).bytes
      bytes.length shouldBe 36
      bytes.take(3) shouldBe Array[Byte](0x00, 0x08, 0xcd.toByte)
      bytes.drop(3) shouldBe GroupElementSerializer.toBytes(key.value)
      PublicKeyProposition.matches(bytes) shouldBe true

      // And what an address of that key decodes to, on a Modulus network.
      val encoder = new ModulusNetworkEncoder(ModulusNetworkEncoder.NetworkPrefix)
      val address = P2PKAddress(key)(encoder).toString
      PublicKeyProposition.matches(encoder.fromString(address).get.script.bytes) shouldBe true
    }
  }

  property("nothing near that shape is a public key") {
    val bytes = treeOf(DLogProverInput.random().publicImage).bytes
    PublicKeyProposition.matches(null) shouldBe false
    PublicKeyProposition.matches(Array.emptyByteArray) shouldBe false
    PublicKeyProposition.matches(bytes.take(35)) shouldBe false
    PublicKeyProposition.matches(bytes :+ 0.toByte) shouldBe false
    for (position <- 0 until 3; other <- Byte.MinValue to Byte.MaxValue if other.toByte != bytes(position)) {
      val changed = bytes.clone()
      changed(position) = other.toByte
      withClue(s"byte $position as $other: ") { PublicKeyProposition.matches(changed) shouldBe false }
    }
    // The key is not looked at: any thirty-three bytes after the shape match.
    PublicKeyProposition.matches(bytes.take(3) ++ Array.fill[Byte](33)(0x55)) shouldBe true
  }

  property("a predicate proposition is as long and is not one, and a public key is no predicate") {
    forAll(keyGen) { secret =>
      val predicate = PredicateProposition.toBytes(PredicateCommitment.fromBytes(Array.fill[Byte](32)(7)).get)
      predicate.length shouldBe PublicKeyProposition.Length
      PublicKeyProposition.matches(predicate) shouldBe false
      PredicateProposition.parseVersioned(treeOf(secret.publicImage).bytes) shouldBe None
    }
  }

  /** The same key's proposition as sigma also reads it: under a header with a
    * size field, and with the constant moved to the tree's table. */
  private def withSize(key: ProveDlog): Array[Byte] =
    Array[Byte](0x08, 35) ++ treeOf(key).bytes.drop(1)

  private def segregated(key: ProveDlog): Array[Byte] =
    Array[Byte](0x10, 0x01) ++ treeOf(key).bytes.drop(1) ++ Array[Byte](0x73, 0x00)

  property("the other spellings sigma reads for the same key are not the shape") {
    forAll(keyGen) { secret =>
      val key = secret.publicImage
      Seq(withSize(key), segregated(key)).foreach { spelling =>
        // sigma does read each as this key's proposition, which is the point.
        parsed(spelling).toSigmaBooleanOpt shouldBe Some(key)
        PublicKeyProposition.matches(spelling) shouldBe false
      }
    }
  }

  property("a script of this shape whose key is no point does not deserialize, so no box holds one") {
    val shape = Array[Byte](0x00, 0x08, 0xcd.toByte)
    // Not a compressed point's first byte; and a first byte that is, before an x
    // past the field's prime.
    val noPoints = Seq(0x05.toByte +: Array.fill[Byte](32)(1), 0x02.toByte +: Array.fill[Byte](32)(0xff.toByte))
    noPoints.foreach { key =>
      PublicKeyProposition.matches(shape ++ key) shouldBe true
      Try(parsed(shape ++ key)).isFailure shouldBe true
    }
  }

  ///////////////////////////////////////////////////////////
  //                         The rule                      //
  ///////////////////////////////////////////////////////////

  /** The test chain with rule 312 on from `predicateOnlyFrom` and public keys
    * admitted under it from `ownedFrom`, which is `contractsFromHeight`. */
  private def chainWith(ownedFrom: Option[Int], predicateOnlyFrom: Option[Int] = Some(1)): ChainSettings =
    chainSettings.copy(contractsFromHeight = ownedFrom, predicateOnlyFromHeight = predicateOnlyFrom)

  /** The state a block at `height` on `chain` is validated against. */
  private def stateAt(height: Int, chain: ChainSettings): UpcomingStateContext = {
    val ph = emptyStateContext.predictedHeader
    emptyStateContext.copy(predictedHeader = CPreHeader(
      ph.version, ph.parentId, ph.timestamp, ph.nBits, height, ph.votes, ph.minerPk))(chain)
  }

  /** Rule 312 on, public keys admitted from exactly this height. */
  private val owned: UpcomingStateContext = stateAt(Here, chainWith(Some(Here)))

  private val nothing = ProverResult(Array.emptyByteArray, ContextExtension.empty)

  /** `boxes` spent into anyone's outputs of `values`. Each input is signed by the
    * secret beside it, or carries the proof beside it as it stands. */
  private def spending(boxes: Seq[(ErgoBox, Either[ProverResult, DLogProverInput])], values: Seq[Long],
                       height: Int): ErgoTransaction = {
    val inputs = boxes.map {
      case (b, Left(proof)) => Input(b.id, proof)
      case (b, Right(_)) => new UnsignedInput(b.id)
    }.toIndexedSeq
    val unsigned = UnsignedErgoTransaction(inputs, values.map(new ErgoBoxCandidate(_, TrueTree, height)).toIndexedSeq)
    val message = unsigned.messageToSign
    val proofs = boxes.map {
      case (_, Left(proof)) => proof
      case (_, Right(secret)) => ProverResult(ErgoSignature.sign(message, secret.w), ContextExtension.empty)
    }.toIndexedSeq
    ErgoTransaction(unsigned.toSigned(proofs))
  }

  private def validate(tx: ErgoTransaction, boxes: Seq[ErgoBox], context: UpcomingStateContext,
                       verifier: PredicateVerifier = TestVectorPredicateVerifier.rejectAll): Try[Int] =
    withVersions {
      val interpreter: ErgoInterpreter = new ModulusInterpreter(context.currentParameters, verifier,
        ProofResolver.empty, context.chainSettings.contractsFromHeight)
      tx.statefulValidity(boxes.toIndexedSeq, IndexedSeq.empty, context)(interpreter)
    }

  /** One box under `tree`, spent whole with `secret`'s signature. */
  private def spent(tree: ErgoTree, secret: DLogProverInput, context: UpcomingStateContext): Try[Int] = {
    val b = box(tree)
    validate(spending(Seq(b -> Right(secret)), Seq(Held), context.currentHeight), Seq(b), context)
  }

  /** Why a transaction was refused: by rule 312, or by something after it. */
  private def refusal(result: Try[Int]): String = result.failed.get.getMessage
  private val ByTheRule = "is locked by ErgoScript"

  property("an owned box is spent by its key from the height the chain names, and not one block sooner") {
    forAll(keyGen) { secret =>
      val tree = treeOf(secret.publicImage)
      spent(tree, secret, stateAt(Here, chainWith(Some(Here)))).isSuccess shouldBe true
      refusal(spent(tree, secret, stateAt(Here, chainWith(Some(Here + 1))))) should include(ByTheRule)
      spent(tree, secret, stateAt(Here + 1, chainWith(Some(Here + 1)))).isSuccess shouldBe true
      spent(tree, secret, stateAt(Here + 1000, chainWith(Some(Here + 1)))).isSuccess shouldBe true
    }
  }

  property("on a chain that names no height an owned box is locked by ErgoScript, as it was") {
    val secret = DLogProverInput.random()
    val tree = treeOf(secret.publicImage)
    chainSettings.contractsFromHeight shouldBe None
    refusal(spent(tree, secret, stateAt(Here, chainWith(None)))) should include(ByTheRule)
    refusal(spent(tree, secret, stateAt(Here + 1000000, chainWith(None)))) should include(ByTheRule)
  }

  property("where rule 312 is off an owned box is spent as on Ergo, whatever the height says") {
    val secret = DLogProverInput.random()
    val tree = treeOf(secret.publicImage)
    spent(tree, secret, emptyStateContext).isSuccess shouldBe true
    spent(tree, secret, stateAt(Here, chainWith(None, predicateOnlyFrom = None))).isSuccess shouldBe true
    spent(tree, secret, stateAt(Here, chainWith(Some(Here + 1), predicateOnlyFrom = None))).isSuccess shouldBe true
    spent(tree, secret, stateAt(Here, chainWith(Some(Here), predicateOnlyFrom = None))).isSuccess shouldBe true
  }

  property("the setting is the one contracts are read from, asked under its own name") {
    val named = chainSettings.copy(contractsFromHeight = Some(7))
    named.publicKeyInputsAt(6) shouldBe false
    named.publicKeyInputsAt(7) shouldBe true
    chainSettings.publicKeyInputsAt(Int.MaxValue) shouldBe false
  }

  ///////////////////////////////////////////////////////////
  //             Admitted is not the same as spent         //
  ///////////////////////////////////////////////////////////

  property("the signature still decides: another key's, none, or one made for another transaction") {
    forAll(keyGen, keyGen) { (secret, another) =>
      val b = box(treeOf(secret.publicImage))
      val right = spending(Seq(b -> Right(secret)), Seq(Held), Here)
      validate(right, Seq(b), owned).isSuccess shouldBe true

      val wrongKey = validate(spending(Seq(b -> Right(another)), Seq(Held), Here), Seq(b), owned)
      wrongKey.isSuccess shouldBe false
      refusal(wrongKey) should not include ByTheRule

      val unsigned = validate(spending(Seq(b -> Left(nothing)), Seq(Held), Here), Seq(b), owned)
      unsigned.isSuccess shouldBe false
      refusal(unsigned) should not include ByTheRule

      // The same signature on a transaction that pays two outputs instead of one.
      val elsewhere = spending(Seq(b -> Left(right.inputs.head.spendingProof)), Seq(Held - 1, 1), Here)
      val moved = validate(elsewhere, Seq(b), owned)
      moved.isSuccess shouldBe false
      refusal(moved) should not include ByTheRule
    }
  }

  property("the group's identity is a key like any other, and its box is anyone's") {
    // Its secret is zero, which everybody knows. A shape check cannot tell, and a
    // predicate anyone can satisfy was always possible, so nothing is given away:
    // this is here so that nobody learns it later.
    val nobody = DLogProverInput(java.math.BigInteger.ZERO)
    val tree = treeOf(nobody.publicImage)
    tree.bytes.drop(3) shouldBe Array.fill[Byte](33)(0)
    PublicKeyProposition.matches(tree.bytes) shouldBe true
    spent(tree, nobody, owned).isSuccess shouldBe true
  }

  property("no other script comes in with it") {
    val secret = DLogProverInput.random()
    val key = secret.publicImage
    val group = CryptoConstants.dlogGroup
    val dhTuple = ErgoTree.fromSigmaBoolean(
      ProveDHTuple(group.generator, group.generator, key.value, key.value))
    val anyone = Seq(TrueTree, dhTuple)
    anyone.foreach { tree =>
      val b = box(tree)
      refusal(validate(spending(Seq(b -> Left(nothing)), Seq(Held), Here), Seq(b), owned)) should include(ByTheRule)
    }
    // The key's own proposition in sigma's other spellings: spent by the same
    // signature where the rule is off, and locked by ErgoScript where it is on.
    Seq(withSize(key), segregated(key)).map(parsed).foreach { tree =>
      spent(tree, secret, emptyStateContext).isSuccess shouldBe true
      refusal(spent(tree, secret, owned)) should include(ByTheRule)
    }
  }

  property("an owned box beside an input the rule refuses does not carry it") {
    val secret = DLogProverInput.random()
    val mine = box(treeOf(secret.publicImage), id = "a1")
    val script = box(TrueTree, id = "b2")
    Seq(Seq(mine -> Right(secret), script -> Left(nothing)), Seq(script -> Left(nothing), mine -> Right(secret)))
      .foreach { inputs =>
        val tx = spending(inputs, Seq(2 * Held), Here)
        refusal(validate(tx, inputs.map(_._1), owned)) should include(ByTheRule)
        // The same transaction where the rule is off, to show it was otherwise good.
        validate(tx, inputs.map(_._1), emptyStateContext).isSuccess shouldBe true
      }
  }

  ///////////////////////////////////////////////////////////
  //              What an owned box is good for            //
  ///////////////////////////////////////////////////////////

  private val whole = ContractVectors.named("whole-value")

  property("an owned box pays beside a contract box, which is where a contract spend's fee comes from") {
    // The contract moves its whole value to output 0 and names no other box, so
    // the owned input and the second output are the transaction's own business.
    val secret = DLogProverInput.random()
    val contract = box(parsed(PredicateProposition.toBytes(whole.commitment, PredicateProposition.VersionContract)),
      value = whole.facts(1), id = "c9")
    val fee = box(treeOf(secret.publicImage), id = "f1")
    val carried = ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(whole.rule),
      ModulusInterpreter.ContextDescriptorVarId -> ByteArrayConstant(whole.descriptor)))
    val proof = ProverResult(whole.deflatedProof, carried)
    val says = TestVectorPredicateVerifier(
      (ModulusStatement.commitmentOf(whole.statement), whole.statement, whole.proof))

    val tx = spending(Seq(contract -> Left(proof), fee -> Right(secret)), Seq(contract.value, Held), Here)
    validate(tx, Seq(contract, fee), owned, says).isSuccess shouldBe true

    // The signature is over the transaction with the contract's rule and
    // descriptor in it, and the owned input still needs it.
    val unsigned = spending(Seq(contract -> Left(proof), fee -> Left(nothing)), Seq(contract.value, Held), Here)
    val refused = validate(unsigned, Seq(contract, fee), owned, says)
    refused.isSuccess shouldBe false
    refusal(refused) should not include ByTheRule

    // One block sooner neither input is anything the rule knows.
    refusal(validate(tx, Seq(contract, fee), stateAt(Here, chainWith(Some(Here + 1))), says)) should include(ByTheRule)
  }

  property("an expired owned box is collectable for storage rent from the height, and was not before") {
    val Expired = WalletConstants.StoragePeriod + 10
    val b = box(treeOf(DLogProverInput.random().publicImage))
    def collected(context: UpcomingStateContext): Try[Int] = {
      val rent = ProverResult(Array.emptyByteArray,
        ContextExtension(Map(WalletConstants.StorageIndexVarId -> ShortConstant(0))))
      val out = new ErgoBoxCandidate(b.value, b.ergoTree, context.currentHeight)
      val tx = ErgoTransaction(
        UnsignedErgoTransaction(IndexedSeq(Input(b.id, rent)), IndexedSeq(out)).toSigned(IndexedSeq(rent)))
      validate(tx, Seq(b), context)
    }
    collected(stateAt(Expired, chainWith(Some(Here)))).isSuccess shouldBe true
    // Row 61 as it stood: under the rule such a box could not be an input at all.
    refusal(collected(stateAt(Expired, chainWith(Some(Expired + 1))))) should include(ByTheRule)
    refusal(collected(stateAt(Expired, chainWith(None)))) should include(ByTheRule)
    // And before it expires a rent spend is no signature.
    collected(owned).isSuccess shouldBe false
  }
}
