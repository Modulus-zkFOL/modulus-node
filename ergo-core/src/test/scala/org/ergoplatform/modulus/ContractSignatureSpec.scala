package org.ergoplatform.modulus

import org.ergoplatform.ErgoBox.NonMandatoryRegisterId
import org.ergoplatform.modifiers.history.CPreHeader
import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.nodeView.ErgoContext
import org.ergoplatform.nodeView.state.UpcomingStateContext
import org.ergoplatform.sdk.wallet.protocol.context.TransactionContext
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.crypto.ErgoSignature
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.wallet.protocol.context.InputContext
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input, UnsignedInput}
import org.scalacheck.Gen
import scorex.crypto.hash.Blake2b256
import scorex.util.ModifierId
import scorex.util.encode.Base16
import sigma.Colls
import sigma.ast.{ByteArrayConstant, ErgoTree, EvaluatedValue, LongArrayConstant, SType}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.{ErgoTreeSerializer, GroupElementSerializer}
import sigmastate.crypto.DLogProtocol.DLogProverInput

import java.nio.ByteBuffer
import scala.collection.mutable
import scala.util.Try

/**
  * A contract that asks who signed: `DIVERGENCE.md` row 73.
  *
  * A descriptor entry of kind `SIGNED` or `SIGNEDBY` is 1 if a key signed the
  * spending transaction and 0 if not, and the signatures travel in front of the
  * proof ([[ContractSignatures]]). Held here: what a key is known by; how slots
  * and proof come apart; that the fact is 1 exactly for a slot that is present,
  * and that a present slot which is not a signature of the named key over this
  * transaction refuses the spend before any verifier is asked; and the
  * compiler's own signed box, with its real proof, through the same path.
  *
  * Whole transactions through `ErgoTransaction.statefulValidity`, with
  * signatures from the wallet's signer.
  */
class ContractSignatureSpec extends ErgoCorePropertyTest {

  import ContractGenerators.{bytesGen, withVersions}
  import ContractSignatures.{Carried, Slot}
  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val Here: Int = emptyStateContext.currentHeight
  private val Held: Long = 1000000000L

  /** Contracts read from exactly this height, rule 312 off. */
  private val active: UpcomingStateContext = {
    val ph = emptyStateContext.predictedHeader
    emptyStateContext.copy(predictedHeader = CPreHeader(
      ph.version, ph.parentId, ph.timestamp, ph.nBits, Here, ph.votes, ph.minerPk))(
      chainSettings.copy(contractsFromHeight = Some(Here)))
  }

  private val keyGen: Gen[DLogProverInput] = Gen.delay(Gen.const(DLogProverInput.random()))

  /** The key the compiler's vectors name: the generator, whose secret is 1. */
  private val one = DLogProverInput(java.math.BigInteger.ONE)

  private def keyOf(secret: DLogProverInput): Array[Byte] =
    GroupElementSerializer.toBytes(secret.publicImage.value)

  private def idOf(secret: DLogProverInput): KeyId = KeyId.of(keyOf(secret)).get

  private def signedBy(secret: DLogProverInput, message: Array[Byte]): Option[Slot] =
    Some(Slot(keyOf(secret), ErgoSignature.sign(message, secret.w)))

  ///////////////////////////////////////////////////////////
  //                 What a key is known by                //
  ///////////////////////////////////////////////////////////

  property("a key id is the script fact of a box that key owns") {
    forAll(keyGen) { secret =>
      val tree = ErgoTree.fromSigmaBoolean(secret.publicImage)
      idOf(secret).toBytes shouldBe Blake2b256.hash(tree.bytes)

      val words = ContextDescriptor.of((0 until 8).map(ContextFact.Script(BoxRef.Output(0), _))).get
      val owned = new ErgoBoxCandidate(1L, tree, 0)
      val fact = ContextFacts.of(words, SpendView(0, IndexedSeq.empty, IndexedSeq.empty, IndexedSeq(owned)))
        .flatMap(word => ByteBuffer.allocate(4).putInt(word.toInt).array())
      idOf(secret).is(fact) shouldBe true
    }
  }

  property("the generator's key id is the one the compiler's vectors name") {
    Base16.encode(idOf(one).toBytes) shouldBe
      "0f6b39a5b637a8403f03714361c319298c406d2100ed836f413cd9e4c98a996e"
    ContextDescriptor.parse(ContractVectors.named("signed-whole").descriptor).get.facts.last shouldBe
      ContextFact.Signed(idOf(one))
  }

  property("a key id is thirty-two bytes, of a key of thirty-three, and nothing else") {
    Seq(0, 31, 33, 64).foreach(n => KeyId.fromBytes(new Array[Byte](n)) shouldBe None)
    KeyId.fromBytes(null) shouldBe None
    Seq(0, 32, 34, 65).foreach(n => KeyId.of(new Array[Byte](n)) shouldBe None)
    KeyId.of(null) shouldBe None
    forAll(bytesGen(32)) { id =>
      val key = KeyId.fromBytes(id).get
      key.toBytes shouldBe id
      key shouldBe KeyId.fromBytes(id.clone()).get
      key.is(id) shouldBe true
      // Not the caller's array, and not handed out to be changed.
      key.toBytes(0) = (id(0) + 1).toByte
      key.is(id) shouldBe true
    }
  }

  ///////////////////////////////////////////////////////////
  //                 Slots, and then the proof             //
  ///////////////////////////////////////////////////////////

  private val slotGen: Gen[Option[Slot]] = Gen.frequency(
    1 -> Gen.const(None),
    2 -> (for (key <- bytesGen(33); signature <- bytesGen(56)) yield Some(Slot(key, signature))))

  private def same(a: Option[Slot], b: Option[Slot]): Boolean = (a, b) match {
    case (None, None) => true
    case (Some(x), Some(y)) =>
      java.util.Arrays.equals(x.key, y.key) && java.util.Arrays.equals(x.signature, y.signature)
    case _ => false
  }

  property("a slot is a flag, then a key of 33 bytes and a signature of 56, and the proof follows") {
    // Written out, so that the layout is held by more than agreeing with itself.
    val key = Array.tabulate[Byte](33)(i => (0x40 + i).toByte)
    val signature = Array.tabulate[Byte](56)(i => (0x80 + i).toByte)
    val proof = Array[Byte](9, 8, 7)
    val bytes = Array[Byte](0x00, 0x01) ++ key ++ signature ++ Array[Byte](0x00) ++ proof
    val parts = ContractSignatures.split(bytes, 3).get
    parts.slots.map(_.isDefined) shouldBe Seq(false, true, false)
    parts.slots(1).get.key shouldBe key
    parts.slots(1).get.signature shouldBe signature
    parts.proof shouldBe proof
    ContractSignatures.join(parts) shouldBe bytes
    ContractSignatures.KeyLength shouldBe 33
    ContractSignatures.SignatureLength shouldBe 56
    // What sigma writes for a discrete log proof is that long, whatever the key.
    forAll(keyGen) { secret =>
      ErgoSignature.sign(Array[Byte](1, 2, 3), secret.w).length shouldBe 56
      keyOf(secret).length shouldBe 33
    }
  }

  property("slots and proof come apart as they were put together") {
    forAll(Gen.listOf(slotGen), Gen.choose(0, 200).flatMap(bytesGen)) { (slots, proof) =>
      val carried = ContractSignatures.join(Carried(slots.toIndexedSeq, proof))
      carried.length shouldBe slots.map(_.fold(1)(_ => 90)).sum + proof.length
      val back = ContractSignatures.split(carried, slots.length).get
      back.slots.length shouldBe slots.length
      back.slots.zip(slots).forall { case (a, b) => same(a, b) } shouldBe true
      back.proof shouldBe proof
    }
  }

  property("with no signature asked for, everything carried is the proof") {
    forAll(Gen.choose(0, 200).flatMap(bytesGen)) { bytes =>
      val all = ContractSignatures.split(bytes, 0).get
      all.slots shouldBe empty
      all.proof shouldBe bytes
    }
  }

  property("bytes that do not hold the slots asked for are refused, and no read runs off them") {
    val present = ContractSignatures.join(Carried(IndexedSeq(Some(Slot(new Array[Byte](33), new Array[Byte](56)))),
      Array.emptyByteArray))
    present.length shouldBe 90
    // Every cut of a present slot, and of two.
    (0 until 90).foreach(n => ContractSignatures.split(present.take(n), 1) shouldBe None)
    (0 until 180).foreach(n => ContractSignatures.split((present ++ present).take(n), 2) shouldBe None)
    ContractSignatures.split(present, 1) should not be None
    ContractSignatures.split(present, 2) shouldBe None
    // A flag is 0 or 1.
    (2 to 0xff).foreach { flag =>
      ContractSignatures.split(flag.toByte +: new Array[Byte](200), 1) shouldBe None
    }
    ContractSignatures.split(Array.emptyByteArray, 1) shouldBe None
    ContractSignatures.split(null, 0) shouldBe None
    ContractSignatures.split(Array.emptyByteArray, -1) shouldBe None
    forAll(Gen.choose(0, 300).flatMap(bytesGen), Gen.choose(0, 5)) { (bytes, count) =>
      // Total, and whatever it accepts it accepts as what `join` would write.
      ContractSignatures.split(bytes, count).foreach { parts =>
        ContractSignatures.join(parts) shouldBe bytes
      }
    }
  }

  property("a key that is no point has no proposition, and one that is has the wallet's") {
    ContractSignatures.propositionOf(0x05.toByte +: Array.fill[Byte](32)(1)) shouldBe None
    ContractSignatures.propositionOf(0x02.toByte +: Array.fill[Byte](32)(0xff.toByte)) shouldBe None
    ContractSignatures.propositionOf(new Array[Byte](32)) shouldBe None
    ContractSignatures.propositionOf(null) shouldBe None
    forAll(keyGen) { secret =>
      val tree = ContractSignatures.propositionOf(keyOf(secret)).get
      tree.bytes shouldBe ErgoTree.fromSigmaBoolean(secret.publicImage).bytes
      PublicKeyProposition.matches(tree.bytes) shouldBe true
    }
  }

  ///////////////////////////////////////////////////////////
  //              The facts a signed spend has             //
  ///////////////////////////////////////////////////////////

  property("signature entries are answered in order, among whatever else a descriptor asks") {
    import ContextFact._
    val key = idOf(one)
    val descriptor = ContextDescriptor.of(Seq(
      One, Signed(key), Const(7), SignedBy(BoxRef.Self, 4), Signed(key), Count(Counted.Outputs))).get
    val view = SpendView(0, IndexedSeq.empty, IndexedSeq.empty, IndexedSeq.empty)
    descriptor.signatures shouldBe 3
    ContextFacts.of(descriptor, view).toSeq shouldBe Seq(1, 0, 7, 0, 0, 0)
    ContextFacts.of(descriptor, view, IndexedSeq(true, false, true)).toSeq shouldBe Seq(1, 1, 7, 0, 1, 0)
    ContextFacts.of(descriptor, view, IndexedSeq(false, true, false)).toSeq shouldBe Seq(1, 0, 7, 1, 0, 0)
    // Fewer answers than entries: the rest are not signed. More: ignored.
    ContextFacts.of(descriptor, view, IndexedSeq(true)).toSeq shouldBe Seq(1, 1, 7, 0, 0, 0)
    ContextFacts.of(descriptor, view, IndexedSeq(true, true, true, true)).toSeq shouldBe Seq(1, 1, 7, 1, 1, 0)
    ContextFacts.signers(descriptor, view) shouldBe IndexedSeq(Some(key), None, Some(key))
  }

  ///////////////////////////////////////////////////////////
  //            Through the node, a verifier standing in   //
  ///////////////////////////////////////////////////////////

  /** Says yes to everything, and remembers what it was asked. */
  private final class Asked extends PredicateVerifier {
    val asked: mutable.ArrayBuffer[(Array[Byte], Array[Byte])] = mutable.ArrayBuffer.empty
    override def id: String = "asked"
    override def verify(commitment: PredicateCommitment, publicInputs: Array[Byte],
                        proof: Array[Byte]): Boolean = {
      asked += ((publicInputs, proof))
      true
    }
  }

  /** Eighteen bytes of rule header for `facts` public columns of two cells each:
    * all the node reads of a rule. */
  private def ruleFor(facts: Int): Array[Byte] =
    "ZKFS".getBytes("US-ASCII") ++ Array[Byte](1) ++ ByteBuffer.allocate(12)
      .putInt(1).putInt(facts).putInt(facts).array() ++ Array[Byte](0)

  /** The facts a statement the node assembled for `ruleFor` holds, one per column. */
  private def cellsOf(statement: Array[Byte], facts: Int): Seq[Long] = {
    statement.length shouldBe 18 + 16 * facts
    (0 until facts).map(j => ByteBuffer.wrap(statement, 18 + 16 * j, 8).getLong)
  }

  private type Registers = Map[NonMandatoryRegisterId, EvaluatedValue[_ <: SType]]

  private def lockedTo(rule: Array[Byte], descriptor: ContextDescriptor, registers: Registers = Map.empty,
                       version: Byte = PredicateProposition.VersionContract): ErgoBox = {
    val commitment = ContractStatement.commitmentOf(rule, descriptor.toBytes)
    val tree = withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(
      PredicateProposition.toBytes(commitment, version)))
    new ErgoBox(Held, tree, Colls.emptyColl, registers, ModifierId @@ ("c9" * 32), 0, 0)
  }

  private def carrying(rule: Array[Byte], descriptor: ContextDescriptor): ContextExtension =
    ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(rule),
      ModulusInterpreter.ContextDescriptorVarId -> ByteArrayConstant(descriptor.toBytes)))

  private val AProof: Array[Byte] = Array[Byte](7, 7, 7)

  /** The transaction that moves `spent` whole to output 0, before anything is
    * carried in its proof field: what there is to sign. */
  private def unsigned(spent: ErgoBox, rule: Array[Byte], descriptor: ContextDescriptor,
                       value: Long = Held): UnsignedErgoTransaction =
    UnsignedErgoTransaction(
      IndexedSeq(Input(spent.id, ProverResult(Array.emptyByteArray, carrying(rule, descriptor)))),
      IndexedSeq(new ErgoBoxCandidate(value, TrueTree, Here)))

  /** That transaction carrying `carried` as a version 4 spend does: deflated. */
  private def carryingBytes(tx: UnsignedErgoTransaction, carried: Array[Byte]): ErgoTransaction =
    ErgoTransaction(tx.toSigned(IndexedSeq(
      ProverResult(ProofCompression.deflate(carried), tx.inputs.head.extension))))

  /** A spend of `spent` whose slots are made from what there is to sign. */
  private def spend(spent: ErgoBox, rule: Array[Byte], descriptor: ContextDescriptor,
                    slots: Array[Byte] => Seq[Option[Slot]], proof: Array[Byte] = AProof): ErgoTransaction = {
    val tx = unsigned(spent, rule, descriptor)
    carryingBytes(tx, ContractSignatures.join(Carried(slots(tx.messageToSign).toIndexedSeq, proof)))
  }

  private def validate(tx: ErgoTransaction, boxes: Seq[ErgoBox], verifier: PredicateVerifier,
                       resolver: ProofResolver = ProofResolver.empty): Try[Int] =
    withVersions {
      val interpreter: ErgoInterpreter = new ModulusInterpreter(active.currentParameters, verifier,
        resolver, active.chainSettings.contractsFromHeight)
      tx.statefulValidity(boxes.toIndexedSeq, IndexedSeq.empty, active)(interpreter)
    }

  /** What the node made of a spend: whether it stood, and the facts of every
    * statement a verifier was asked about. */
  private def seen(spent: ErgoBox, tx: ErgoTransaction, facts: Int): (Boolean, Seq[Seq[Long]]) = {
    val verifier = new Asked
    val stood = validate(tx, Seq(spent), verifier).isSuccess
    (stood, verifier.asked.map { case (statement, _) => cellsOf(statement, facts) }.toList)
  }

  private val Refused: (Boolean, Seq[Seq[Long]]) = (false, Nil)

  private def askedOf(key: KeyId): (Array[Byte], ContextDescriptor) =
    (ruleFor(2), ContextDescriptor.of(Seq(ContextFact.One, ContextFact.Signed(key))).get)

  property("the fact is 1 for the named key's signature of this transaction, and 0 for none") {
    forAll(keyGen) { secret =>
      val (rule, descriptor) = askedOf(idOf(secret))
      val box = lockedTo(rule, descriptor)
      seen(box, spend(box, rule, descriptor, m => Seq(signedBy(secret, m))), 2) shouldBe ((true, Seq(Seq(1L, 1L))))
      seen(box, spend(box, rule, descriptor, _ => Seq(None)), 2) shouldBe ((true, Seq(Seq(1L, 0L))))
    }
  }

  property("the verifier is handed the proof and not the slots in front of it") {
    val (rule, descriptor) = askedOf(idOf(one))
    val box = lockedTo(rule, descriptor)
    Seq[Array[Byte] => Seq[Option[Slot]]](m => Seq(signedBy(one, m)), _ => Seq(None)).foreach { slots =>
      val verifier = new Asked
      validate(spend(box, rule, descriptor, slots, proof = Array[Byte](9, 8, 7, 6)), Seq(box), verifier)
        .isSuccess shouldBe true
      verifier.asked.map(_._2.toSeq) shouldBe Seq(Seq[Byte](9, 8, 7, 6))
    }
  }

  property("a slot that says signed and is not refuses the spend, and no verifier is asked") {
    forAll(keyGen, keyGen) { (secret, another) =>
      val (rule, descriptor) = askedOf(idOf(secret))
      val box = lockedTo(rule, descriptor)
      def refused(slot: Array[Byte] => Option[Slot]): Unit =
        seen(box, spend(box, rule, descriptor, m => Seq(slot(m))), 2) shouldBe Refused

      // Another key, with its own good signature.
      refused(m => signedBy(another, m))
      // The named key's bytes, over a signature another key made.
      refused(m => Some(Slot(keyOf(secret), ErgoSignature.sign(m, another.w))))
      // The named key's signature of something else.
      refused(m => signedBy(secret, m.reverse))
      // Its signature of this transaction with one bit moved, anywhere in it.
      (0 until 56).foreach { at =>
        refused { m =>
          val slot = signedBy(secret, m).get
          slot.signature(at) = (slot.signature(at) ^ 1).toByte
          Some(slot)
        }
      }
    }
  }

  property("a signature made for one transaction is not one for another") {
    val (rule, descriptor) = askedOf(idOf(one))
    val box = lockedTo(rule, descriptor)
    val honest = unsigned(box, rule, descriptor)
    val elsewhere = unsigned(box, rule, descriptor, value = Held - 1)
    val slots = ContractSignatures.join(Carried(IndexedSeq(signedBy(one, honest.messageToSign)), AProof))
    seen(box, carryingBytes(honest, slots), 2) shouldBe ((true, Seq(Seq(1L, 1L))))
    seen(box, carryingBytes(elsewhere, slots), 2) shouldBe Refused
  }

  property("an entry that names bytes no key has cannot be signed for") {
    val noPoint = 0x05.toByte +: Array.fill[Byte](32)(1)
    val (rule, descriptor) = askedOf(KeyId.of(noPoint).get)
    val box = lockedTo(rule, descriptor)
    seen(box, spend(box, rule, descriptor, m => Seq(Some(Slot(noPoint, ErgoSignature.sign(m, one.w))))), 2) shouldBe
      Refused
    // Unsigned it is an entry like any other, and 0.
    seen(box, spend(box, rule, descriptor, _ => Seq(None)), 2) shouldBe ((true, Seq(Seq(1L, 0L))))
  }

  property("a key named by a register is whoever the box's creator wrote there") {
    val rule = ruleFor(2)
    val descriptor = ContextDescriptor.of(Seq(ContextFact.One, ContextFact.SignedBy(BoxRef.Self, 4))).get
    def holding(value: EvaluatedValue[_ <: SType]): ErgoBox =
      lockedTo(rule, descriptor, Map(ErgoBox.R4 -> value))

    forAll(keyGen, keyGen) { (secret, another) =>
      val box = holding(ByteArrayConstant(idOf(secret).toBytes))
      seen(box, spend(box, rule, descriptor, m => Seq(signedBy(secret, m))), 2) shouldBe ((true, Seq(Seq(1L, 1L))))
      seen(box, spend(box, rule, descriptor, _ => Seq(None)), 2) shouldBe ((true, Seq(Seq(1L, 0L))))
      seen(box, spend(box, rule, descriptor, m => Seq(signedBy(another, m))), 2) shouldBe Refused
    }

    // A register that names no key: not there, not 32 bytes, not bytes. Nobody
    // can sign for it, and unsigned it reads 0.
    val id = idOf(one).toBytes
    val nameless = Seq(
      lockedTo(rule, descriptor),
      holding(ByteArrayConstant(id.take(31))),
      holding(ByteArrayConstant(id :+ 0.toByte)),
      holding(ByteArrayConstant(keyOf(one))),
      holding(LongArrayConstant(Array(1L, 2L, 3L, 4L))))
    nameless.foreach { box =>
      seen(box, spend(box, rule, descriptor, m => Seq(signedBy(one, m))), 2) shouldBe Refused
      seen(box, spend(box, rule, descriptor, _ => Seq(None)), 2) shouldBe ((true, Seq(Seq(1L, 0L))))
    }
  }

  property("two keys are two slots, each answering its own entry and no other") {
    forAll(keyGen, keyGen) { (first, second) =>
      val rule = ruleFor(3)
      val descriptor = ContextDescriptor.of(Seq(
        ContextFact.Signed(idOf(first)), ContextFact.One, ContextFact.Signed(idOf(second)))).get
      val box = lockedTo(rule, descriptor)
      def facts(slots: Array[Byte] => Seq[Option[Slot]]): (Boolean, Seq[Seq[Long]]) =
        seen(box, spend(box, rule, descriptor, slots), 3)

      facts(m => Seq(signedBy(first, m), signedBy(second, m))) shouldBe ((true, Seq(Seq(1L, 1L, 1L))))
      facts(m => Seq(signedBy(first, m), None)) shouldBe ((true, Seq(Seq(1L, 1L, 0L))))
      facts(m => Seq(None, signedBy(second, m))) shouldBe ((true, Seq(Seq(0L, 1L, 1L))))
      facts(_ => Seq(None, None)) shouldBe ((true, Seq(Seq(0L, 1L, 0L))))
      // Each in the other's slot.
      facts(m => Seq(signedBy(second, m), signedBy(first, m))) shouldBe Refused
      // One good slot does not carry a bad one.
      facts(m => Seq(signedBy(first, m), signedBy(first, m))) shouldBe Refused
    }
  }

  property("a key asked for twice is signed for twice, and one signature will do for both") {
    val rule = ruleFor(2)
    val descriptor = ContextDescriptor.of(Seq(ContextFact.Signed(idOf(one)), ContextFact.Signed(idOf(one)))).get
    val box = lockedTo(rule, descriptor)
    seen(box, spend(box, rule, descriptor, m => { val s = signedBy(one, m); Seq(s, s) }), 2) shouldBe
      ((true, Seq(Seq(1L, 1L))))
    seen(box, spend(box, rule, descriptor, m => Seq(signedBy(one, m), None)), 2) shouldBe ((true, Seq(Seq(1L, 0L))))
  }

  property("a spend that does not carry the slots its descriptor asks for is refused") {
    val (rule, descriptor) = askedOf(idOf(one))
    val box = lockedTo(rule, descriptor)
    val tx = unsigned(box, rule, descriptor)
    val good = ContractSignatures.join(Carried(IndexedSeq(signedBy(one, tx.messageToSign)), AProof))
    seen(box, carryingBytes(tx, good), 2) shouldBe ((true, Seq(Seq(1L, 1L))))
    // Nothing at all, a flag that is neither, and a present slot cut short.
    seen(box, carryingBytes(tx, Array.emptyByteArray), 2) shouldBe Refused
    seen(box, carryingBytes(tx, 2.toByte +: good.tail), 2) shouldBe Refused
    seen(box, carryingBytes(tx, good.take(89)), 2) shouldBe Refused
  }

  property("a wallet's signature of the transaction is the signature a contract asks for") {
    // The contract box beside a box its signer owns, in one transaction. What the
    // wallet writes to spend its own input is copied into the contract's slot.
    forAll(keyGen) { secret =>
      val (rule, descriptor) = askedOf(idOf(secret))
      val contract = lockedTo(rule, descriptor)
      val mine = new ErgoBox(Held, ErgoTree.fromSigmaBoolean(secret.publicImage), Colls.emptyColl, Map.empty,
        ModifierId @@ ("a1" * 32), 0, 0)
      val tx = UnsignedErgoTransaction(
        IndexedSeq(Input(contract.id, ProverResult(Array.emptyByteArray, carrying(rule, descriptor))),
          new UnsignedInput(mine.id)),
        IndexedSeq(new ErgoBoxCandidate(2 * Held, TrueTree, Here)))
      val wallets = ErgoSignature.sign(tx.messageToSign, secret.w)
      val carried = ContractSignatures.join(Carried(IndexedSeq(Some(Slot(keyOf(secret), wallets))), AProof))
      val signed = ErgoTransaction(tx.toSigned(IndexedSeq(
        ProverResult(ProofCompression.deflate(carried), tx.inputs.head.extension),
        ProverResult(wallets, ContextExtension.empty))))
      val verifier = new Asked
      validate(signed, Seq(contract, mine), verifier).isSuccess shouldBe true
      verifier.asked.map { case (statement, _) => cellsOf(statement, 2) } shouldBe Seq(Seq(1L, 1L))
    }
  }

  property("a version 5 spend names its slots and its proof by one digest") {
    val (rule, descriptor) = askedOf(idOf(one))
    val box = lockedTo(rule, descriptor, version = PredicateProposition.VersionContractReferenced)
    val tx = unsigned(box, rule, descriptor)
    val carried = ContractSignatures.join(Carried(IndexedSeq(signedBy(one, tx.messageToSign)), AProof))
    val digest = BlockProofs.proofDigest(carried)
    digest.length shouldBe PredicateCommitment.Length
    val spending = ErgoTransaction(tx.toSigned(IndexedSeq(ProverResult(digest, tx.inputs.head.extension))))

    val verifier = new Asked
    validate(spending, Seq(box), verifier, ProofResolver.fromProofs(Seq(carried))).isSuccess shouldBe true
    verifier.asked.map { case (statement, proof) => (cellsOf(statement, 2), proof.toSeq) } shouldBe
      Seq((Seq(1L, 1L), AProof.toSeq))
    // The proof alone is not what the digest names, and nothing else is offered.
    val other = new Asked
    validate(spending, Seq(box), other, ProofResolver.fromProofs(Seq(AProof))).isSuccess shouldBe false
    other.asked shouldBe empty
  }

  property("a signature costs what sigma charges to check one, and an absent slot costs nothing") {
    val (rule, descriptor) = askedOf(idOf(one))
    val box = lockedTo(rule, descriptor)
    val signedTx = spend(box, rule, descriptor, m => Seq(signedBy(one, m)))
    val unsignedTx = spend(box, rule, descriptor, _ => Seq(None))

    def direct(tx: ErgoTransaction, tree: ErgoTree, proof: Array[Byte]): (Boolean, Long) = withVersions {
      val context = new ErgoContext(active, TransactionContext(IndexedSeq(box), IndexedSeq.empty, tx),
        InputContext(0.toShort, tx.inputs.head.spendingProof.extension), costLimit = 1000000L, initCost = 0L)
      new ModulusInterpreter(active.currentParameters, new Asked, ProofResolver.empty,
        active.chainSettings.contractsFromHeight)
        .verify(tree, context, ProverResult(proof, tx.inputs.head.spendingProof.extension), tx.messageToSign).get
    }

    val statementBytes = 18 + 16 * 2
    val alone = ModulusInterpreter.contractVerificationCost(AProof.length, statementBytes)
    direct(unsignedTx, box.ergoTree, unsignedTx.inputs.head.spendingProof.proof) shouldBe ((true, alone))

    // What the same interpreter charges for the signature as a pay-to-public-key
    // spend of this transaction would carry it.
    val signature = ErgoSignature.sign(signedTx.messageToSign, one.w)
    val (accepted, sigmas) = direct(signedTx, ErgoTree.fromSigmaBoolean(one.publicImage), signature)
    accepted shouldBe true
    sigmas should be > 0L
    direct(signedTx, box.ergoTree, signedTx.inputs.head.spendingProof.proof) shouldBe ((true, alone + sigmas))
  }

  property("a contract that asks for no signature carries its proof alone, as before") {
    val rule = ruleFor(1)
    val descriptor = ContextDescriptor.of(Seq(ContextFact.One)).get
    val box = lockedTo(rule, descriptor)
    val verifier = new Asked
    // A proof that begins like a present slot is still all proof.
    val proof = 1.toByte +: new Array[Byte](120)
    validate(spend(box, rule, descriptor, _ => Seq.empty, proof), Seq(box), verifier).isSuccess shouldBe true
    verifier.asked.map(_._2.toSeq) shouldBe Seq(proof.toSeq)
  }

  ///////////////////////////////////////////////////////////
  //              The compiler's box, its real proof       //
  ///////////////////////////////////////////////////////////

  private def needsLibrary(test: NativePredicateVerifier => Unit): Unit =
    ContractVectors.nativeVerifier match {
      case Right(verifier) => test(verifier)
      case Left(why) => cancel(why)
    }

  private val named = ContractVectors.named("signed-whole")
  private val byRegister = ContractVectors.named("signed-register")

  private def boxOf(vector: ContractVectors.Vector, registers: Registers = Map.empty,
                    version: Byte = PredicateProposition.VersionContract): ErgoBox = {
    val tree = withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(
      PredicateProposition.toBytes(vector.commitment, version)))
    new ErgoBox(vector.facts(1), tree, Colls.emptyColl, registers, ModifierId @@ ("c9" * 32), 0, 0)
  }

  /** The spend the vector's proof was made for: the box's whole value to output 0. */
  private def real(vector: ContractVectors.Vector, box: ErgoBox, slot: Array[Byte] => Option[Slot],
                   value: Long = Held): ErgoTransaction = {
    val descriptor = ContextDescriptor.parse(vector.descriptor).get
    val tx = unsigned(box, vector.rule, descriptor, value)
    carryingBytes(tx, ContractSignatures.join(Carried(IndexedSeq(slot(tx.messageToSign)), vector.proof)))
  }

  property("the vectors' facts are a signed spend's: the value twice and a signature") {
    Seq(named, byRegister).foreach { vector =>
      vector.facts shouldBe Seq(1L, Held, Held, 1L)
      ContextDescriptor.parse(vector.descriptor).get.signatures shouldBe 1
    }
    named.rule shouldBe byRegister.rule
    named.commitment should not be byRegister.commitment
  }

  property("the compiler's signed box opens for its key's signature, with its real proof") {
    needsLibrary { verifier =>
      val box = boxOf(named)
      validate(real(named, box, m => signedBy(one, m)), Seq(box), verifier).isSuccess shouldBe true
      // Unsigned, the statement says 0 where the proof was made at 1.
      validate(real(named, box, _ => None), Seq(box), verifier).isSuccess shouldBe false
      // Another key: refused before the proof is looked at.
      val another = DLogProverInput.random()
      validate(real(named, box, m => signedBy(another, m)), Seq(box), verifier).isSuccess shouldBe false
      // Signed, and one nanoERG short of the whole value: the rule's other clause.
      validate(real(named, box, m => signedBy(one, m), Held - 1), Seq(box), verifier).isSuccess shouldBe false
    }
  }

  property("the same box under version 5, signature and proof beside the transaction") {
    needsLibrary { verifier =>
      val box = boxOf(named, version = PredicateProposition.VersionContractReferenced)
      val descriptor = ContextDescriptor.parse(named.descriptor).get
      val tx = unsigned(box, named.rule, descriptor)
      val carried = ContractSignatures.join(Carried(IndexedSeq(signedBy(one, tx.messageToSign)), named.proof))
      val spending = ErgoTransaction(tx.toSigned(IndexedSeq(
        ProverResult(BlockProofs.proofDigest(carried), tx.inputs.head.extension))))
      validate(spending, Seq(box), verifier, ProofResolver.fromProofs(Seq(carried))).isSuccess shouldBe true
      validate(spending, Seq(box), verifier).isSuccess shouldBe false
    }
  }

  property("one proof serves whichever key a box's register names, and only that key's signature") {
    needsLibrary { verifier =>
      forAll(keyGen, keyGen) { (owner, another) =>
        val box = boxOf(byRegister, Map(ErgoBox.R4 -> ByteArrayConstant(idOf(owner).toBytes)))
        validate(real(byRegister, box, m => signedBy(owner, m)), Seq(box), verifier).isSuccess shouldBe true
        validate(real(byRegister, box, m => signedBy(another, m)), Seq(box), verifier).isSuccess shouldBe false
        validate(real(byRegister, box, _ => None), Seq(box), verifier).isSuccess shouldBe false
      }
    }
  }
}
