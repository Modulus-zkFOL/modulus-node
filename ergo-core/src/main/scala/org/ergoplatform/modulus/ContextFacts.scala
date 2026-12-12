package org.ergoplatform.modulus

import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, ErgoLikeContext}
import scorex.crypto.hash.Blake2b256
import sigma.Coll
import sigma.ast.{Constant, SCollection, SType}
import sigma.serialization.ErgoTreeSerializer

import scala.collection.mutable

/**
  * The boxes of one spend, which is everything a [[ContextFact]] can be read from.
  *
  * Deliberately narrower than the context it is taken from. A fact is a function
  * of the spending transaction and of the boxes it spends or reads, and of nothing
  * about the block it lands in, because a proof is fixed bytes: a fact that moved
  * with the height would make a transaction valid in one block only. So the
  * pre-header, the last headers and the state root are not here to be read.
  *
  * @param selfIndex  index of the spent box in `inputs`
  * @param inputs     the boxes the transaction spends, in input order
  * @param dataInputs the boxes it reads without spending, in data input order
  * @param outputs    the boxes it creates, in output order
  */
final case class SpendView(selfIndex: Int,
                           inputs: IndexedSeq[ErgoBox],
                           dataInputs: IndexedSeq[ErgoBox],
                           outputs: IndexedSeq[ErgoBoxCandidate])

object SpendView {

  /** The view of the spend `context` was built for: what `ErgoTransaction.verifyInput`
    * hands the interpreter for one input, less everything that is not a box. */
  def of(context: ErgoLikeContext): SpendView =
    SpendView(
      context.selfIndex,
      context.boxesToSpend,
      context.dataBoxes,
      context.spendingTransaction.outputCandidates)
}

/**
  * What a [[ContextDescriptor]] evaluates to against a spend: one integer per
  * entry, each in `[0, 2^63)`, in entry order.
  *
  * This is the node's half of a contract. The integers become the public columns
  * of the statement a proof is verified against, so two nodes that evaluate one
  * descriptor against one transaction differently disagree about a block. Three
  * properties keep that from happening and each is tested rather than assumed.
  *
  * '''A function of the bytes ids are taken of.''' Every fact is read from a box's
  * value, script, creation height, tokens, registers or id, as the node itself
  * writes them. Nothing is read from the node, the clock or the chain tip, and
  * nothing from how the box happened to be spelled when it arrived: see
  * `scriptDigest`, the one place where sigma would have let that through.
  *
  * '''Total.''' Every entry yields a value for every spend. Where the thing asked
  * for is not there, the value is 0: a box index past the end, an absent register,
  * a register of another type, an element or a token slot out of range. A quantity
  * that is negative as the JVM holds it is 0 as well, since a cell has no negative
  * and sigma reads a box's value and token amounts as unsigned. There is no
  * "undefined" and no refusal, so a rule with two ways to be spent can list facts
  * that only one of them has. A rule that must tell 0 from absent asks for a
  * count beside it: [[ContextFact.Count]], [[ContextFact.Tokens]],
  * [[ContextFact.RegLen]].
  *
  * '''Strict about types.''' A register is read only as the one type the fact
  * names, a constant `Coll[Long]` or a constant `Coll[Byte]`. A `Long` is not read
  * as a one-element collection and a collection is not read as its bytes, because
  * every such courtesy is a second box that yields the same facts.
  *
  * '''One kind is not read from a box.''' Whether a key signed the transaction
  * ([[ContextFact.Signed]], [[ContextFact.SignedBy]]) is in no box: a signature
  * travels with the proof, and checking one is [[ModulusInterpreter]]'s. So that
  * answer is handed to [[of]], one per such entry, and everything above still
  * holds of it: it is a function of the transaction and of what the spend
  * carried, and of nothing about the node. [[signers]] says which key each of
  * those entries names, which for a register is read as strictly as any fact.
  *
  * Not priced here. What an evaluation costs is the caller's to charge, and the
  * script hash a box's eight `Script` words share is computed once per box so that
  * a descriptor cannot buy eight hashes for the price of one.
  */
object ContextFacts {

  /** Length of every quantity read as words: a box id, a token id, a script hash,
    * a register read through [[ContextFact.RegWord]]. */
  val DigestLength: Int = 4 * ContextDescriptor.WordsPerDigest

  /** One integer per entry of `descriptor`, in entry order, for a spend that
    * carries no signature: every [[ContextFact.Signed]] is 0. Total. */
  def of(descriptor: ContextDescriptor, spend: SpendView): Array[Long] =
    of(descriptor, spend, IndexedSeq.empty)

  /**
    * One integer per entry of `descriptor`, in entry order. Total.
    *
    * `signed(j)` says whether the `j`-th signature entry, counting
    * [[ContextFact.Signed]] and [[ContextFact.SignedBy]] together in entry
    * order, is signed for. That is the one thing a fact can be that the boxes of
    * a spend do not say, so it is handed in by whoever checked the signatures
    * ([[ModulusInterpreter]]), and an entry past the end of it is not signed.
    */
  def of(descriptor: ContextDescriptor, spend: SpendView, signed: IndexedSeq[Boolean]): Array[Long] = {
    val facts = descriptor.facts
    val values = new Array[Long](facts.length)
    val scripts = mutable.HashMap.empty[BoxRef, Array[Byte]]
    var asked = 0
    var i = 0
    while (i < facts.length) {
      values(i) = facts(i) match {
        case _: ContextFact.Signed | _: ContextFact.SignedBy =>
          val is = asked < signed.length && signed(asked)
          asked += 1
          if (is) 1L else 0L
        case fact => value(fact, spend, scripts)
      }
      i += 1
    }
    values
  }

  /**
    * The key each signature entry of `descriptor` names, in entry order: the one
    * written in a [[ContextFact.Signed]], or the one a
    * [[ContextFact.SignedBy]]'s register holds in this spend. `None` where the
    * register holds no key id, which is a `Coll[Byte]` of exactly 32 bytes as
    * [[ContextFact.RegWord]] reads one. Total.
    */
  def signers(descriptor: ContextDescriptor, spend: SpendView): IndexedSeq[Option[KeyId]] =
    descriptor.facts.collect {
      case ContextFact.Signed(key) => Some(key)
      case ContextFact.SignedBy(ref, register) =>
        box(spend, ref).flatMap(collection(_, register, SCollection.SByteArray)).flatMap(bytesOf)
          .flatMap(KeyId.fromBytes)
    }

  private def value(fact: ContextFact,
                    spend: SpendView,
                    scripts: mutable.Map[BoxRef, Array[Byte]]): Long = fact match {
    case ContextFact.One => 1L
    case ContextFact.Const(constant) => unsigned(constant)
    case ContextFact.Count(Counted.Inputs) => spend.inputs.length.toLong
    case ContextFact.Count(Counted.Outputs) => spend.outputs.length.toLong
    case ContextFact.Count(Counted.DataInputs) => spend.dataInputs.length.toLong
    case ContextFact.SelfIndex => unsigned(spend.selfIndex.toLong)
    case ContextFact.Value(ref) => box(spend, ref).fold(0L)(b => unsigned(b.value))
    case ContextFact.Creation(ref) =>
      box(spend, ref).fold(0L)(b => unsigned(b.creationHeight.toLong))
    case ContextFact.Script(ref, w) =>
      box(spend, ref).fold(0L)(b => word(scripts.getOrElseUpdate(ref, scriptDigest(b)), w))
    case ContextFact.BoxId(ref, w) => existing(spend, ref).fold(0L)(b => word(b.id, w))
    case ContextFact.RegLen(ref, register) =>
      box(spend, ref).flatMap(collection(_, register, SCollection.SLongArray))
        .fold(0L)(_.length.toLong)
    case ContextFact.RegLong(ref, register, index) =>
      box(spend, ref).flatMap(collection(_, register, SCollection.SLongArray))
        .fold(0L)(element(_, index))
    case ContextFact.RegWord(ref, register, w) =>
      box(spend, ref).flatMap(collection(_, register, SCollection.SByteArray))
        .fold(0L)(wordOf(_, w))
    case ContextFact.Tokens(ref) =>
      box(spend, ref).fold(0L)(_.additionalTokens.length.toLong)
    case ContextFact.TokenId(ref, slot, w) =>
      box(spend, ref).flatMap(token(_, slot)).fold(0L)(t => wordOf(t._1, w))
    case ContextFact.TokenAmount(ref, slot) =>
      box(spend, ref).flatMap(token(_, slot)).fold(0L)(t => unsigned(t._2))
    // Not a fact of the boxes. `of` answers these from what it was handed, and
    // nothing reaches here with one.
    case _: ContextFact.Signed | _: ContextFact.SignedBy => 0L
  }

  /**
    * What a box's script is known by: `Blake2b256` of the proposition as the node
    * writes it into the box, which is the form a box id and a transaction id are
    * hashes over.
    *
    * Not `propositionBytes`, and the difference is consensus. sigma keeps the
    * bytes a proposition was read from and hands those back, and it reads more
    * than one spelling of a proposition it can parse: a size field written in two
    * bytes where one will do is enough. A node writes a transaction out in its own
    * spelling when it puts it in a block. So a miner holds an output's script as
    * it was sent, every node reading the miner's block holds it as the miner wrote
    * it, and a fact taken over the bytes as held would have the miner verify a
    * proof against a statement nobody else can rebuild, and mine a block nobody
    * else accepts. `ContextFactsSpec` holds one box in both spellings and requires
    * one set of facts.
    *
    * A Modulus predicate proposition is never parsed, so sigma writes back exactly
    * the bytes it read and the two forms are one. The care is for every other
    * script a rule might name: a payment's, a co-input's.
    *
    * What this leans on is what box and transaction ids already lean on: that
    * every node writes one proposition the same way.
    */
  private def scriptDigest(box: ErgoBoxCandidate): Array[Byte] =
    Blake2b256.hash(ErgoTreeSerializer.DefaultSerializer.serializeErgoTree(box.ergoTree))

  /** A quantity as a cell holds it: itself, or 0 where the JVM reads it as negative. */
  private def unsigned(n: Long): Long = if (n >= 0) n else 0L

  private def at[B](boxes: IndexedSeq[B], index: Int): Option[B] =
    if (index >= 0 && index < boxes.length) Some(boxes(index)) else None

  /** The box `ref` names, if the spend has one there. */
  private def box(spend: SpendView, ref: BoxRef): Option[ErgoBoxCandidate] = ref match {
    case BoxRef.Output(index) => at(spend.outputs, index)
    case _ => existing(spend, ref)
  }

  /** As [[box]], for the boxes that exist before the transaction does and so have
    * an id that does not depend on it: the inputs and the data inputs. */
  private def existing(spend: SpendView, ref: BoxRef): Option[ErgoBox] = ref match {
    case BoxRef.Self => at(spend.inputs, spend.selfIndex)
    case BoxRef.Input(index) => at(spend.inputs, index)
    case BoxRef.DataInput(index) => at(spend.dataInputs, index)
    case BoxRef.Output(_) => None
  }

  /**
    * The collection in `register`, if it holds a constant of exactly the type
    * `tpe`. Matched on the constant's declared type and then on what the value
    * is at runtime, with no cast between the two, so a register that is not what
    * was asked for is an absent one and never an exception.
    */
  private def collection(box: ErgoBoxCandidate, register: Int, tpe: SType): Option[Coll[_]] =
    if (register < ContextDescriptor.FirstRegister || register > ContextDescriptor.LastRegister) {
      None
    } else {
      val id = ErgoBox.nonMandatoryRegisters(register - ContextDescriptor.FirstRegister)
      box.additionalRegisters.get(id) match {
        case Some(constant: Constant[_]) if constant.tpe == tpe =>
          (constant.value: Any) match {
            case coll: Coll[_] => Some(coll)
            case _ => None
          }
        case _ => None
      }
    }

  /** Element `index` of a `Coll[Long]`, or 0 if there is none or it is negative. */
  private def element(coll: Coll[_], index: Int): Long =
    if (index < 0 || index >= coll.length) {
      0L
    } else {
      coll(index) match {
        case n: Long => unsigned(n)
        case _ => 0L
      }
    }

  private def token(box: ErgoBoxCandidate, slot: Int): Option[(Coll[_], Long)] = {
    val tokens = box.additionalTokens
    if (slot >= 0 && slot < tokens.length) Some(tokens(slot)) else None
  }

  /** Word `w` of 32 bytes, most significant first: an integer in `[0, 2^32)`. 0 if
    * `w` is not one of the eight words or the bytes are not 32 of them. */
  private def word(bytes: Array[Byte], w: Int): Long =
    if (bytes.length != DigestLength || w < 0 || w >= ContextDescriptor.WordsPerDigest) {
      0L
    } else {
      var value = 0L
      var i = 0
      while (i < 4) {
        value = (value << 8) | (bytes(4 * w + i) & 0xffL)
        i += 1
      }
      value
    }

  /** The bytes of a collection expected to hold [[DigestLength]] of them, read
    * element by element as [[wordOf]] does: `None` for any other length or any
    * element that is not a byte. */
  private def bytesOf(coll: Coll[_]): Option[Array[Byte]] =
    if (coll.length != DigestLength) {
      None
    } else {
      val bytes = new Array[Byte](DigestLength)
      var sound = true
      var i = 0
      while (sound && i < DigestLength) {
        coll(i) match {
          case b: Byte => bytes(i) = b
          case _ => sound = false
        }
        i += 1
      }
      if (sound) Some(bytes) else None
    }

  /** As [[word]], over a collection that is expected to hold bytes. Read element
    * by element, so a collection holding anything else yields 0 and no cast. */
  private def wordOf(coll: Coll[_], w: Int): Long =
    if (coll.length != DigestLength || w < 0 || w >= ContextDescriptor.WordsPerDigest) {
      0L
    } else {
      var value = 0L
      var sound = true
      var i = 0
      while (sound && i < 4) {
        coll(4 * w + i) match {
          case b: Byte => value = (value << 8) | (b & 0xffL)
          case _ => sound = false
        }
        i += 1
      }
      if (sound) value else 0L
    }
}
