package org.ergoplatform.modulus

import org.ergoplatform.ErgoBox.NonMandatoryRegisterId
import org.ergoplatform.modifiers.history.CPreHeader
import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.nodeView.state.UpcomingStateContext
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.crypto.ErgoSignature
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input}
import scorex.crypto.hash.Sha256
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
  * An escrow, settled through the node's validation: `docs/contracts-design.md`
  * section 16.
  *
  * The rule is zkFOL's `Examples.EContract.escrow/0`. A box under it names three
  * keys in its registers, the buyer's in `R4`, the seller's in `R5` and the
  * arbiter's in `R6`, each as a [[KeyId]], and a height in `R7`. Its whole value
  * goes to the seller's key when the buyer or the arbiter signs, back to the
  * buyer's when the seller or the arbiter signs, and back to the buyer's on the
  * buyer's signature alone once the payment is dated at that height. The payment
  * is output 0 and carries the id of the box it answers to.
  *
  * No consensus code is new here. What is held is that the pieces already there
  * make an escrow: one box, built here, is spent each of the five ways with the
  * proof the compiler made for exactly that transaction, and is not spent any
  * other way. A refusal is shown to be the contract's by a control: the same
  * transaction stands with a verifier that says yes to everything, so nothing
  * else is wrong with it.
  *
  * The five proofs need the zkFOL shared object and those cases cancel without
  * it, as in [[ContractVectorsSpec]]. The rest runs everywhere.
  *
  * The vectors were made at this box's facts, and a box's id is a hash over all
  * of it. If the rule, the descriptor or the box built here changes, the first
  * property fails and says what the compiler's constants must become:
  * `docs/probes/contracts/README.md` has the order to redo it in.
  */
class EscrowSpec extends ErgoCorePropertyTest {

  import ContractGenerators.withVersions
  import ContractSignatures.{Carried, Slot}
  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val Held: Long = 1000000000L
  private val Timeout: Int = 1000
  private val Before: Int = Timeout - 10

  private def secret(n: Long): DLogProverInput = DLogProverInput(java.math.BigInteger.valueOf(n))

  /** The three a box names, in the order of its registers and so of its slots,
    * and somebody it does not name. */
  private val buyer = secret(1)
  private val seller = secret(2)
  private val arbiter = secret(3)
  private val stranger = secret(4)
  private val parties: IndexedSeq[DLogProverInput] = IndexedSeq(buyer, seller, arbiter)

  private def keyOf(secret: DLogProverInput): Array[Byte] =
    GroupElementSerializer.toBytes(secret.publicImage.value)

  private def idOf(secret: DLogProverInput): KeyId = KeyId.of(keyOf(secret)).get

  /** One way the escrow settles: who signs, whose key is paid, and the height
    * the payment is dated at. `name` is the vector made for that transaction. */
  private case class Settlement(name: String, signer: DLogProverInput, payee: DLogProverInput, dated: Int) {
    val vector: ContractVectors.Vector = ContractVectors.named(name)
  }

  private val settlements: Seq[Settlement] = Seq(
    Settlement("escrow-release", buyer, seller, Before),
    Settlement("escrow-release-arbiter", arbiter, seller, Before),
    Settlement("escrow-refund", seller, buyer, Before),
    Settlement("escrow-refund-arbiter", arbiter, buyer, Before),
    Settlement("escrow-reclaim", buyer, buyer, Timeout))

  private val release: Settlement = settlements.head
  private val reclaim: Settlement = settlements.last
  private val rule: Array[Byte] = release.vector.rule
  private val descriptor: ContextDescriptor = ContextDescriptor.parse(release.vector.descriptor).get

  private type Registers = Map[NonMandatoryRegisterId, EvaluatedValue[_ <: SType]]

  /** What an escrow box's creator writes: who the three are, and the timeout. */
  private val terms: Registers = Map(
    ErgoBox.R4 -> ByteArrayConstant(idOf(buyer).toBytes),
    ErgoBox.R5 -> ByteArrayConstant(idOf(seller).toBytes),
    ErgoBox.R6 -> ByteArrayConstant(idOf(arbiter).toBytes),
    ErgoBox.R7 -> LongArrayConstant(Array(Timeout.toLong)))

  /** A box of one coin under `commitment`, made by the transaction whose id is
    * the byte `from` thirty-two times. */
  private def lockedBy(commitment: PredicateCommitment, registers: Registers, from: String = "c9"): ErgoBox = {
    val tree = withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(
      PredicateProposition.toBytes(commitment, PredicateProposition.VersionContract)))
    new ErgoBox(Held, tree, Colls.emptyColl, registers, ModifierId @@ (from * 32), 0, 0)
  }

  private val escrow: ErgoBox = lockedBy(release.vector.commitment, terms)

  /** A box anyone spends: what pays for a transaction the escrow does not. */
  private val beside: ErgoBox =
    new ErgoBox(Held, TrueTree, Colls.emptyColl, Map.empty, ModifierId @@ ("a1" * 32), 0, 0)

  private def words(digest: Array[Byte]): Seq[Long] =
    (0 until 8).map(w => ByteBuffer.wrap(digest, 4 * w, 4).getInt & 0xffffffffL)

  ///////////////////////////////////////////////////////////
  //                     Transactions                      //
  ///////////////////////////////////////////////////////////

  private def carrying(vector: ContractVectors.Vector): ContextExtension =
    ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
      ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(vector.rule),
      ModulusInterpreter.ContextDescriptorVarId -> ByteArrayConstant(vector.descriptor)))

  /** A payment to `to`'s key, dated `dated`, with `tag` in its `R4` if there is one. */
  private def payment(to: DLogProverInput, dated: Int, value: Long = Held,
                      tag: Option[Array[Byte]] = Some(escrow.id)): ErgoBoxCandidate = {
    val registers: Registers = tag match {
      case Some(id) => Map(ErgoBox.R4 -> ByteArrayConstant(id))
      case None => Map.empty
    }
    new ErgoBoxCandidate(value, ErgoTree.fromSigmaBoolean(to.publicImage), dated, additionalRegisters = registers)
  }

  /**
    * The transaction that spends `spent` and makes `paid` its output 0, before a
    * proof field is filled: what there is to sign. Its first `contracts` inputs
    * carry `vector`'s rule and descriptor. Whatever `paid` does not hold goes to
    * anyone, so the transaction keeps Ergo's own rules and is refused, when it
    * is, by the contract alone.
    */
  private def spending(spent: Seq[ErgoBox], paid: ErgoBoxCandidate,
                       vector: ContractVectors.Vector = release.vector, contracts: Int = 1): UnsignedErgoTransaction = {
    val left = spent.map(_.value).sum - paid.value
    val rest = if (left > 0) Seq(new ErgoBoxCandidate(left, TrueTree, paid.creationHeight)) else Seq.empty
    UnsignedErgoTransaction(
      spent.zipWithIndex.map { case (box, i) =>
        Input(box.id, ProverResult(Array.emptyByteArray,
          if (i < contracts) carrying(vector) else ContextExtension.empty))
      }.toIndexedSeq,
      (paid +: rest).toIndexedSeq)
  }

  /** `tx` with what each contract input carries in its proof field as a version
    * 4 spend holds it, deflated. The inputs past those carry nothing. */
  private def filled(tx: UnsignedErgoTransaction, carried: Seq[Array[Byte]]): ErgoTransaction =
    ErgoTransaction(tx.toSigned(tx.inputs.indices.map { i =>
      ProverResult(
        if (i < carried.length) ProofCompression.deflate(carried(i)) else Array.emptyByteArray,
        tx.inputs(i).extension)
    }))

  private def by(secret: DLogProverInput, message: Array[Byte]): Option[Slot] =
    Some(Slot(keyOf(secret), ErgoSignature.sign(message, secret.w)))

  /** A slot for each of the three, in register order: a signature of `message`
    * from those of `signers`, and nothing from the rest. */
  private def slots(signers: Set[DLogProverInput], message: Array[Byte]): IndexedSeq[Option[Slot]] =
    parties.map(party => if (signers(party)) by(party, message) else None)

  /** The escrow, first of `spent`, paid out as `paid` with `signers`' signatures
    * and `proof`. */
  private def settling(paid: ErgoBoxCandidate, signers: Set[DLogProverInput], proof: Array[Byte],
                       spent: Seq[ErgoBox] = Seq(escrow)): ErgoTransaction = {
    val tx = spending(spent, paid)
    filled(tx, Seq(ContractSignatures.join(Carried(slots(signers, tx.messageToSign), proof))))
  }

  /** The transaction a settlement's proof was made for. */
  private def honest(s: Settlement): ErgoTransaction =
    settling(payment(s.payee, s.dated), Set(s.signer), s.vector.proof)

  ///////////////////////////////////////////////////////////
  //                      Validation                       //
  ///////////////////////////////////////////////////////////

  /** A block at `height`, on a chain that has read contracts from its first. */
  private def at(height: Int): UpcomingStateContext = {
    val ph = emptyStateContext.predictedHeader
    emptyStateContext.copy(predictedHeader = CPreHeader(
      ph.version, ph.parentId, ph.timestamp, ph.nBits, height, ph.votes, ph.minerPk))(
      chainSettings.copy(contractsFromHeight = Some(1)))
  }

  private def validate(tx: ErgoTransaction, boxes: Seq[ErgoBox], verifier: PredicateVerifier,
                       height: Int = Timeout): Try[Int] =
    withVersions {
      val context = at(height)
      val interpreter: ErgoInterpreter = new ModulusInterpreter(context.currentParameters, verifier,
        ProofResolver.empty, context.chainSettings.contractsFromHeight)
      tx.statefulValidity(boxes.toIndexedSeq, IndexedSeq.empty, context)(interpreter)
    }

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

  /** The facts of a statement the node assembled under the escrow's rule: one
    * from each column of eight cells. */
  private def factsIn(statement: Array[Byte]): Seq[Long] = {
    val columns = descriptor.facts.length
    statement.length shouldBe rule.length + 64 * columns
    (0 until columns).map(j => ByteBuffer.wrap(statement, rule.length + 64 * j, 8).getLong)
  }

  private def needsLibrary(test: NativePredicateVerifier => Unit): Unit =
    ContractVectors.nativeVerifier match {
      case Right(verifier) => test(verifier)
      case Left(why) => cancel(why)
    }

  /**
    * A transaction nothing is wrong with but what the contract says of it: a
    * verifier that says yes lets it stand, and not one of the five real proofs
    * opens it. `made` builds it around a proof.
    */
  private def opensForNoProof(verifier: NativePredicateVerifier, boxes: Seq[ErgoBox] = Seq(escrow))
                             (made: Array[Byte] => ErgoTransaction): Unit = {
    validate(made(release.vector.proof), boxes, new Asked).isSuccess shouldBe true
    settlements.foreach { s =>
      withClue(s"with the proof of ${s.name}: ") {
        validate(made(s.vector.proof), boxes, verifier).isSuccess shouldBe false
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //            The box, and what the node reads           //
  ///////////////////////////////////////////////////////////

  property("the box and the keys in it are the ones the compiler's vectors were made at") {
    // What zkFOL's Examples.EContract holds as @signer, @seller and @escrowed.
    Base16.encode(idOf(buyer).toBytes) shouldBe
      "0f6b39a5b637a8403f03714361c319298c406d2100ed836f413cd9e4c98a996e"
    Base16.encode(idOf(seller).toBytes) shouldBe
      "58ae754290f345ec57867441c69045725a019a75b681ddb91c0126bf5b33f034"
    Base16.encode(escrow.id) shouldBe
      "360a1606c5362b1dd91d8e25c102910e7c55886ece41e8a289cea42b686634ab"
    settlements.foreach { s =>
      withClue(s"${s.name}: ") {
        val view = SpendView(0, IndexedSeq(escrow), IndexedSeq.empty, honest(s).outputCandidates)
        ContextFacts.of(descriptor, view, parties.map(_ == s.signer)).toSeq shouldBe s.vector.facts
      }
    }
  }

  property("five settlements open one box: a rule, a descriptor, a commitment, and three slots") {
    settlements.map(s => Base16.encode(s.vector.rule)).distinct should have length 1
    settlements.map(s => Base16.encode(s.vector.descriptor)).distinct should have length 1
    settlements.map(_.vector.commitment).distinct should have length 1
    settlements.map(_.vector.facts).distinct should have length 5

    import ContextFact._
    val self = BoxRef.Self
    val paid = BoxRef.Output(0)
    descriptor.signatures shouldBe 3
    descriptor.facts shouldBe
      Seq(One, SignedBy(self, 4), SignedBy(self, 5), SignedBy(self, 6), Creation(paid), RegLong(self, 7, 0),
        Value(self), Value(paid)) ++
        ContractGenerators.words(RegWord(self, 4, _)) ++
        ContractGenerators.words(RegWord(self, 5, _)) ++
        ContractGenerators.words(BoxId(self, _)) ++
        ContractGenerators.words(Script(paid, _)) ++
        ContractGenerators.words(RegWord(paid, 4, _))
  }

  property("for each settlement the node hands a verifier the statement the compiler proved, and its proof") {
    settlements.foreach { s =>
      withClue(s"${s.name}: ") {
        val verifier = new Asked
        validate(honest(s), Seq(escrow), verifier).isSuccess shouldBe true
        verifier.asked should have length 1
        Sha256(verifier.asked.head._1) shouldBe s.vector.statementDigest
        verifier.asked.head._2 shouldBe s.vector.proof
      }
    }
  }

  property("the node says which of the three signed, for every set of them") {
    val rest = release.vector.facts.drop(4)
    parties.toSet.subsets().foreach { signers =>
      val verifier = new Asked
      validate(settling(payment(seller, Before), signers, release.vector.proof), Seq(escrow), verifier)
        .isSuccess shouldBe true
      verifier.asked.map(a => factsIn(a._1)).toList shouldBe
        List((1L +: parties.map(party => if (signers(party)) 1L else 0L)) ++ rest)
    }
  }

  property("a slot that is not its party's signature of this transaction refuses the spend, and no verifier is asked") {
    def refused(carried: Array[Byte] => IndexedSeq[Option[Slot]], box: ErgoBox = escrow): Unit = {
      val tx = spending(Seq(box), payment(seller, Before, tag = Some(box.id)))
      val verifier = new Asked
      val spend = filled(tx, Seq(ContractSignatures.join(Carried(carried(tx.messageToSign), release.vector.proof))))
      validate(spend, Seq(box), verifier).isSuccess shouldBe false
      verifier.asked shouldBe empty
    }

    // The buyer's own good signature, where the seller's goes and where the arbiter's goes.
    refused(m => IndexedSeq(None, by(buyer, m), None))
    refused(m => IndexedSeq(None, None, by(buyer, m)))
    // Somebody the box does not name, in each slot.
    (0 until 3).foreach { j =>
      refused(m => IndexedSeq.tabulate(3)(i => if (i == j) by(stranger, m) else None))
    }
    // One good slot does not carry a bad one beside it.
    refused(m => IndexedSeq(by(buyer, m), by(stranger, m), None))
    // The buyer's key over a signature the buyer did not make, and over the
    // buyer's signature of something else.
    refused(m => IndexedSeq(Some(Slot(keyOf(buyer), ErgoSignature.sign(m, stranger.w))), None, None))
    refused(m => IndexedSeq(by(buyer, m.reverse), None, None))

    // A box whose arbiter register names no key: nobody signs as its arbiter,
    // and its buyer still signs as its buyer.
    val nameless = lockedBy(release.vector.commitment,
      terms.updated(ErgoBox.R6, ByteArrayConstant(idOf(arbiter).toBytes.take(31))), from = "d7")
    refused(m => IndexedSeq(None, None, by(arbiter, m)), nameless)
    val tx = spending(Seq(nameless), payment(seller, Before, tag = Some(nameless.id)))
    val verifier = new Asked
    val spend = filled(tx, Seq(ContractSignatures.join(
      Carried(slots(Set(buyer), tx.messageToSign), release.vector.proof))))
    validate(spend, Seq(nameless), verifier).isSuccess shouldBe true
    verifier.asked.map(a => factsIn(a._1).slice(1, 4)).toList shouldBe List(Seq(1L, 0L, 0L))
  }

  property("a payment is not dated past the block it is in, so its date is a height the chain has reached") {
    // Whatever the verifier says: this is Ergo's rule, and it is what makes the
    // height an output says it was made at a clock a rule can read.
    val tx = honest(reclaim)
    validate(tx, Seq(escrow), new Asked, height = Timeout - 1).isSuccess shouldBe false
    validate(tx, Seq(escrow), new Asked, height = Timeout).isSuccess shouldBe true
    validate(tx, Seq(escrow), new Asked, height = Timeout + 500).isSuccess shouldBe true
  }

  property("a second escrow in the transaction reads the payment as carrying another box's id") {
    val other = lockedBy(release.vector.commitment, terms, from = "d7")
    other.id should not be escrow.id
    val verifier = new Asked
    validate(both(other, release.vector.proof), Seq(escrow, other), verifier).isSuccess shouldBe true
    val Seq(first, second) = verifier.asked.map(a => factsIn(a._1)).toList
    first shouldBe release.vector.facts
    // Its own id, and the id the payment carries, which is the first box's.
    second.slice(24, 32) shouldBe words(other.id)
    second.slice(40, 48) shouldBe words(escrow.id)
    second.take(24) shouldBe first.take(24)
  }

  /** The escrow and `other` spent together, the buyer signing, with one
    * payment to the seller that carries the escrow's id. */
  private def both(other: ErgoBox, proof: Array[Byte]): ErgoTransaction = {
    val tx = spending(Seq(escrow, other), payment(seller, Before), contracts = 2)
    val carried = ContractSignatures.join(Carried(slots(Set(buyer), tx.messageToSign), proof))
    filled(tx, Seq(carried, carried))
  }

  ///////////////////////////////////////////////////////////
  //                     Real proofs                       //
  ///////////////////////////////////////////////////////////

  property("the escrow settles the five ways it can, each with the compiler's proof") {
    needsLibrary { verifier =>
      settlements.foreach { s =>
        withClue(s"${s.name}: ") {
          validate(honest(s), Seq(escrow), verifier).isSuccess shouldBe true
        }
      }
    }
  }

  property("and not for another signer, another payee, a nanoERG less, or another box's tag") {
    needsLibrary { verifier =>
      // Nobody signed; and the seller alone, paying the seller.
      opensForNoProof(verifier)(settling(payment(seller, Before), Set.empty, _))
      opensForNoProof(verifier)(settling(payment(seller, Before), Set(seller), _))
      // Whoever signs, all three together included, a key the box does not name is not paid.
      Seq(Set(buyer), Set(arbiter), parties.toSet).foreach { signers =>
        opensForNoProof(verifier)(settling(payment(stranger, Before), signers, _))
      }
      // One nanoERG less than the whole, the rest going elsewhere.
      opensForNoProof(verifier, Seq(escrow, beside))(
        settling(payment(seller, Before, value = Held - 1), Set(buyer), _, spent = Seq(escrow, beside)))
      // A payment that carries no id, and one that carries another box's.
      opensForNoProof(verifier)(settling(payment(seller, Before, tag = None), Set(buyer), _))
      opensForNoProof(verifier)(settling(payment(seller, Before, tag = Some(beside.id)), Set(buyer), _))
    }
  }

  property("the buyer takes it back at the timeout, and not a block before") {
    needsLibrary { verifier =>
      val tx = honest(reclaim)
      validate(tx, Seq(escrow), verifier).isSuccess shouldBe true
      // Later it still does: the payment says the height it was made at.
      validate(tx, Seq(escrow), verifier, height = Timeout + 500).isSuccess shouldBe true
      // Dated a block early, it is a transaction no proof opens.
      opensForNoProof(verifier)(settling(payment(buyer, Timeout - 1), Set(buyer), _))
    }
  }

  property("two escrows are not settled by one payment") {
    needsLibrary { verifier =>
      val other = lockedBy(release.vector.commitment, terms, from = "d7")
      settlements.foreach { s =>
        withClue(s"with the proof of ${s.name}: ") {
          validate(both(other, s.vector.proof), Seq(escrow, other), verifier).isSuccess shouldBe false
        }
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //        A signature asked about, and not needed        //
  ///////////////////////////////////////////////////////////

  private val late: ContractVectors.Vector = ContractVectors.named("signed-or-late")

  /** The box of `signed-or-late` moved whole to output 0, which is dated
    * `dated`, with `slot` made from what there is to sign. */
  private def moved(box: ErgoBox, dated: Int, slot: Array[Byte] => Option[Slot]): ErgoTransaction = {
    val tx = spending(Seq(box), new ErgoBoxCandidate(Held, TrueTree, dated), late)
    filled(tx, Seq(ContractSignatures.join(Carried(IndexedSeq(slot(tx.messageToSign)), late.proof))))
  }

  property("a rule that asks who signed is spent unsigned, down the clause that does not need to know") {
    val asks = ContextDescriptor.parse(late.descriptor).get
    asks.signatures shouldBe 1
    // The key is the generator's, as in `signed-whole`, and the proof was made at "not signed".
    asks.facts(3) shouldBe ContextFact.Signed(idOf(buyer))
    late.facts shouldBe Seq(1L, Held, Held, 0L, 100L)

    needsLibrary { verifier =>
      val box = lockedBy(late.commitment, Map.empty)
      def refusedForItsProof(tx: ErgoTransaction): Unit = {
        validate(tx, Seq(box), new Asked).isSuccess shouldBe true
        validate(tx, Seq(box), verifier).isSuccess shouldBe false
      }
      validate(moved(box, 100, _ => None), Seq(box), verifier).isSuccess shouldBe true
      // A block earlier, the height does not open it.
      refusedForItsProof(moved(box, 99, _ => None))
      // With its key's signature, which nothing needed, the statement says
      // signed, and the proof was made for a spend nobody signed.
      refusedForItsProof(moved(box, 100, m => by(buyer, m)))
      // And a slot that is not its key's signature is refused before any proof.
      val asked = new Asked
      validate(moved(box, 100, m => by(stranger, m)), Seq(box), asked).isSuccess shouldBe false
      asked.asked shouldBe empty
    }
  }
}
