package org.ergoplatform.modulus

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** Which box of a spend a [[ContextFact]] is read from. */
sealed trait BoxRef

object BoxRef {

  /** The box being spent. */
  case object Self extends BoxRef

  /** Input `index` of the spending transaction. The spent box is one of these too. */
  final case class Input(index: Int) extends BoxRef

  /** Output `index` of the spending transaction. */
  final case class Output(index: Int) extends BoxRef

  /** Data input `index` of the spending transaction. */
  final case class DataInput(index: Int) extends BoxRef
}

/** What a [[ContextFact.Count]] counts. */
sealed trait Counted

object Counted {
  case object Inputs extends Counted
  case object Outputs extends Counted
  case object DataInputs extends Counted
}

/**
  * One fact about a spend: a single integer in `[0, 2^63)` that fills one public
  * column of the statement a contract box's proof is verified against.
  *
  * What each one evaluates to is [[ContextFacts]]' business; this is only what can
  * be asked. The vocabulary is deliberately a list of lookups. It has no arithmetic,
  * no branching, and no entry refers to another, so everything a contract decides
  * is decided in its relation and nothing is decided here.
  *
  * A 32 byte quantity is eight facts, one per big-endian 32 bit word, because a
  * cell holds less than 64 bits and 32 is the width the compiler's range lookup
  * already works at. `word` runs 0 to 7, most significant first.
  *
  * See `docs/contracts-design.md` section 3.4.
  */
sealed trait ContextFact

object ContextFact {

  /** The constant 1. Fills the compiler's presence column, which the prover must
    * never be the one to write: at 0 it switches every constraint of the rule off. */
  case object One extends ContextFact

  /** A non-negative constant: a public parameter of the rule. */
  final case class Const(value: Long) extends ContextFact

  /** How many inputs, outputs or data inputs the spending transaction has. */
  final case class Count(of: Counted) extends ContextFact

  /** Index of the spent box among the inputs. */
  case object SelfIndex extends ContextFact

  /** NanoERG held by the box. */
  final case class Value(box: BoxRef) extends ContextFact

  /** Creation height the box declares. On an output this is a lower bound on the
    * height the transaction can be included at, which Ergo's `txFuture` rule
    * already enforces, and so it is how a rule says "not before". */
  final case class Creation(box: BoxRef) extends ContextFact

  /** One word of the box's script: `Blake2b256` of its proposition as the node
    * writes it, which is not always as it was read. See `ContextFacts`. */
  final case class Script(box: BoxRef, word: Int) extends ContextFact

  /** One word of the box id. Not defined for an output. */
  final case class BoxId(box: BoxRef, word: Int) extends ContextFact

  /** Element count of register `register` (4 to 9) if it holds a `Coll[Long]`. */
  final case class RegLen(box: BoxRef, register: Int) extends ContextFact

  /** Element `index` of register `register` if it holds a `Coll[Long]`. */
  final case class RegLong(box: BoxRef, register: Int, index: Int) extends ContextFact

  /** One word of register `register` if it holds a `Coll[Byte]` of exactly 32 bytes. */
  final case class RegWord(box: BoxRef, register: Int, word: Int) extends ContextFact

  /** How many token entries the box carries. */
  final case class Tokens(box: BoxRef) extends ContextFact

  /** One word of the token id in `slot`. */
  final case class TokenId(box: BoxRef, slot: Int, word: Int) extends ContextFact

  /** The token amount in `slot`. */
  final case class TokenAmount(box: BoxRef, slot: Int) extends ContextFact

  /** 1 if the key `key` names signed the spending transaction, else 0. The one
    * fact that is not read from the transaction: the signature travels with the
    * proof, since nothing inside the signed message can be a signature of it.
    * See [[ContractSignatures]]. */
  final case class Signed(key: KeyId) extends ContextFact

  /** As [[Signed]], for the key that register `register` of `box` names: its
    * [[KeyId]] as a `Coll[Byte]` of exactly 32 bytes, which is what
    * [[RegWord]] reads, so a rule can compare the key that signed with the key
    * anything else is paid to or held for. A register that holds no such thing
    * names no key, and the fact is 0. */
  final case class SignedBy(box: BoxRef, register: Int) extends ContextFact
}

/**
  * The context descriptor of a contract box: entry `j` says which fact about the
  * spending transaction fills public column `j` of the statement.
  *
  * A contract box commits to its rule and to this list. At spend time the node
  * evaluates the list against the transaction and writes the public columns
  * itself, so the spender never supplies one. That makes these bytes consensus:
  * two nodes that read one descriptor differently verify one proof against two
  * statements.
  *
  * '''Canonical.''' [[ContextDescriptor.parse]] accepts exactly the byte strings
  * [[toBytes]] writes. An unknown kind, a field out of range, a count that
  * disagrees with the entries present, and a trailing byte are all refused, so one
  * descriptor has one spelling and one digest.
  *
  * '''Total.''' Parsing never throws, for any input including `null`. It reads
  * spender-supplied bytes on the validation path, where a throw would be a refusal
  * for the wrong reason.
  *
  * {{{
  *   magic     4   "ZKFC"
  *   version   1   0x01
  *   count     1   k, 1 to 255
  *   entries   k x entry
  *
  *   entry     kind u8, then the fields that kind takes
  *   box       ref u8 (0 self, 1 input, 2 output, 3 data input), index u16
  *             index is 0 for self
  *
  *   0x00 ONE
  *   0x01 CONST      value i64, not negative
  *   0x02 COUNT      of u8 (0 inputs, 1 outputs, 2 data inputs)
  *   0x03 SELFINDEX
  *   0x10 VALUE      box
  *   0x11 CREATION   box
  *   0x12 SCRIPT     box, word u8 (0 to 7)
  *   0x13 BOXID      box (not an output), word u8
  *   0x14 REGLEN     box, register u8 (4 to 9)
  *   0x15 REGLONG    box, register u8, index u16
  *   0x16 REGWORD    box, register u8, word u8
  *   0x17 TOKENS     box
  *   0x18 TOKENID    box, slot u8, word u8
  *   0x19 TOKENAMT   box, slot u8
  *   0x20 SIGNED     key id, 32 bytes
  *   0x21 SIGNEDBY   box, register u8
  * }}}
  *
  * Integers are big-endian, as in the statement this sits beside.
  *
  * Built only through [[ContextDescriptor.of]] and [[ContextDescriptor.parse]], so
  * an instance is always one that has an encoding.
  */
final class ContextDescriptor private (val facts: IndexedSeq[ContextFact]) {

  /** How many entries ask whether a key signed. A spend carries one signature
    * slot for each, in entry order, in front of its proof. */
  val signatures: Int = facts.count {
    case _: ContextFact.Signed | _: ContextFact.SignedBy => true
    case _ => false
  }

  /** The canonical encoding. A fresh array each call, so no caller can disturb it
    * for another. */
  def toBytes: Array[Byte] = {
    val out = new ByteArrayOutputStream(ContextDescriptor.HeaderLength + 9 * facts.length)
    out.write(ContextDescriptor.Magic, 0, ContextDescriptor.Magic.length)
    out.write(ContextDescriptor.Version)
    out.write(facts.length)
    facts.foreach(ContextDescriptor.write(out, _))
    out.toByteArray
  }

  override def equals(other: Any): Boolean = other match {
    case that: ContextDescriptor => facts == that.facts
    case _ => false
  }

  override def hashCode(): Int = facts.hashCode()

  override def toString: String = s"ContextDescriptor(${facts.mkString(", ")})"
}

object ContextDescriptor {

  private val Magic: Array[Byte] = "ZKFC".getBytes(StandardCharsets.US_ASCII)

  /** The only descriptor version this reads or writes. */
  val Version: Int = 1

  /** Magic, version and count. */
  val HeaderLength: Int = 6

  /** Most facts a descriptor can list: the count is one byte. */
  val MaxFacts: Int = 255

  /** Words a 32 byte quantity is split into. */
  val WordsPerDigest: Int = 8

  /** Registers a fact may read: R4 to R9, the ones a box's creator chooses. */
  val FirstRegister: Int = 4
  val LastRegister: Int = 9

  private val MaxU8: Int = 0xff
  private val MaxU16: Int = 0xffff

  private object Kind {
    val One: Int = 0x00
    val Const: Int = 0x01
    val Count: Int = 0x02
    val SelfIndex: Int = 0x03
    val Value: Int = 0x10
    val Creation: Int = 0x11
    val Script: Int = 0x12
    val BoxId: Int = 0x13
    val RegLen: Int = 0x14
    val RegLong: Int = 0x15
    val RegWord: Int = 0x16
    val Tokens: Int = 0x17
    val TokenId: Int = 0x18
    val TokenAmount: Int = 0x19
    val Signed: Int = 0x20
    val SignedBy: Int = 0x21
  }

  private object Ref {
    val Self: Int = 0
    val Input: Int = 1
    val Output: Int = 2
    val DataInput: Int = 3
  }

  /**
    * A descriptor listing `facts`, or `None` if they have no encoding: none or
    * more than [[MaxFacts]] of them, or one that [[valid]] refuses.
    */
  def of(facts: Seq[ContextFact]): Option[ContextDescriptor] =
    if (facts == null || facts.isEmpty || facts.length > MaxFacts || !facts.forall(valid)) {
      None
    } else {
      Some(new ContextDescriptor(facts.toVector))
    }

  /**
    * Whether `fact` can appear in a descriptor.
    *
    * The one rule both directions go through: [[of]] checks it before writing and
    * [[parse]] checks it on what it read, so the two cannot come to disagree about
    * what a descriptor may say.
    */
  def valid(fact: ContextFact): Boolean = fact match {
    case null => false
    case ContextFact.One | ContextFact.SelfIndex => true
    case ContextFact.Const(value) => value >= 0
    case ContextFact.Count(of) => of != null
    case ContextFact.Value(box) => validBox(box)
    case ContextFact.Creation(box) => validBox(box)
    case ContextFact.Script(box, word) => validBox(box) && validWord(word)
    case ContextFact.BoxId(box, word) => validBox(box) && validWord(word) && !isOutput(box)
    case ContextFact.RegLen(box, register) => validBox(box) && validRegister(register)
    case ContextFact.RegLong(box, register, index) =>
      validBox(box) && validRegister(register) && within(index, MaxU16)
    case ContextFact.RegWord(box, register, word) =>
      validBox(box) && validRegister(register) && validWord(word)
    case ContextFact.Tokens(box) => validBox(box)
    case ContextFact.TokenId(box, slot, word) =>
      validBox(box) && within(slot, MaxU8) && validWord(word)
    case ContextFact.TokenAmount(box, slot) => validBox(box) && within(slot, MaxU8)
    case ContextFact.Signed(key) => key != null
    case ContextFact.SignedBy(box, register) => validBox(box) && validRegister(register)
  }

  private def within(n: Int, max: Int): Boolean = n >= 0 && n <= max

  private def validWord(word: Int): Boolean = within(word, WordsPerDigest - 1)

  private def validRegister(register: Int): Boolean =
    register >= FirstRegister && register <= LastRegister

  private def validBox(box: BoxRef): Boolean = box match {
    case null => false
    case BoxRef.Self => true
    case BoxRef.Input(index) => within(index, MaxU16)
    case BoxRef.Output(index) => within(index, MaxU16)
    case BoxRef.DataInput(index) => within(index, MaxU16)
  }

  private def isOutput(box: BoxRef): Boolean = box match {
    case BoxRef.Output(_) => true
    case _ => false
  }

  /**
    * Read a descriptor, or `None` if these bytes are not one. Total.
    *
    * Every entry has a length fixed by its kind, so the length is checked against
    * the bytes that remain before any field is read, and no read can run off the
    * end. Nothing is allocated from a declared size except the fact list itself,
    * which the one-byte count holds to [[MaxFacts]].
    */
  def parse(bytes: Array[Byte]): Option[ContextDescriptor] =
    if (bytes == null || bytes.length < HeaderLength || !startsWithMagic(bytes) ||
        (bytes(Magic.length) & MaxU8) != Version) {
      None
    } else {
      val count = bytes(Magic.length + 1) & MaxU8
      val facts = Vector.newBuilder[ContextFact]
      var at = HeaderLength
      var read = 0
      var sound = count > 0
      while (sound && read < count) {
        val length = if (at < bytes.length) entryLength(bytes(at) & MaxU8) else 0
        val fact =
          if (length == 0 || length > bytes.length - at) None
          else decode(bytes, at).filter(valid)
        fact match {
          case Some(f) =>
            facts += f
            at += length
            read += 1
          case None =>
            sound = false
        }
      }
      // Bytes past the last entry mean this is not the descriptor it claims to be.
      if (sound && at == bytes.length) Some(new ContextDescriptor(facts.result())) else None
    }

  private def startsWithMagic(bytes: Array[Byte]): Boolean = {
    var i = 0
    while (i < Magic.length && bytes(i) == Magic(i)) i += 1
    i == Magic.length
  }

  /** Bytes an entry of this kind takes, its kind byte included; 0 for no such kind. */
  private def entryLength(kind: Int): Int = kind match {
    case Kind.One | Kind.SelfIndex => 1
    case Kind.Count => 2
    case Kind.Value | Kind.Creation | Kind.Tokens => 4
    case Kind.Script | Kind.BoxId | Kind.RegLen | Kind.TokenAmount | Kind.SignedBy => 5
    case Kind.RegWord | Kind.TokenId => 6
    case Kind.RegLong => 7
    case Kind.Const => 9
    case Kind.Signed => 1 + KeyId.Length
    case _ => 0
  }

  /**
    * The entry at `at`, whose [[entryLength]] the caller has already checked fits.
    * `None` where a field names something that does not exist: a box reference or
    * a counted thing outside the ones there are. Ranges are [[valid]]'s to judge.
    */
  private def decode(bytes: Array[Byte], at: Int): Option[ContextFact] = {
    def u8(offset: Int): Int = bytes(at + offset) & MaxU8
    def u16(offset: Int): Int = (u8(offset) << 8) | u8(offset + 1)
    def i64(offset: Int): Long = {
      var value = 0L
      var i = 0
      while (i < 8) {
        value = (value << 8) | u8(offset + i).toLong
        i += 1
      }
      value
    }
    // Every kind that takes a box takes it first, straight after the kind byte.
    def box: Option[BoxRef] = boxRef(u8(1), u16(2))

    bytes(at) & MaxU8 match {
      case Kind.One => Some(ContextFact.One)
      case Kind.Const => Some(ContextFact.Const(i64(1)))
      case Kind.Count => counted(u8(1)).map(ContextFact.Count)
      case Kind.SelfIndex => Some(ContextFact.SelfIndex)
      case Kind.Value => box.map(ContextFact.Value)
      case Kind.Creation => box.map(ContextFact.Creation)
      case Kind.Script => box.map(ContextFact.Script(_, u8(4)))
      case Kind.BoxId => box.map(ContextFact.BoxId(_, u8(4)))
      case Kind.RegLen => box.map(ContextFact.RegLen(_, u8(4)))
      case Kind.RegLong => box.map(ContextFact.RegLong(_, u8(4), u16(5)))
      case Kind.RegWord => box.map(ContextFact.RegWord(_, u8(4), u8(5)))
      case Kind.Tokens => box.map(ContextFact.Tokens)
      case Kind.TokenId => box.map(ContextFact.TokenId(_, u8(4), u8(5)))
      case Kind.TokenAmount => box.map(ContextFact.TokenAmount(_, u8(4)))
      case Kind.Signed =>
        KeyId.fromBytes(java.util.Arrays.copyOfRange(bytes, at + 1, at + 1 + KeyId.Length))
          .map(ContextFact.Signed)
      case Kind.SignedBy => box.map(ContextFact.SignedBy(_, u8(4)))
      case _ => None
    }
  }

  /** A box reference as written. Self takes no index, so any index but 0 beside it
    * would be a second spelling of the same reference and is refused. */
  private def boxRef(ref: Int, index: Int): Option[BoxRef] = ref match {
    case Ref.Self => if (index == 0) Some(BoxRef.Self) else None
    case Ref.Input => Some(BoxRef.Input(index))
    case Ref.Output => Some(BoxRef.Output(index))
    case Ref.DataInput => Some(BoxRef.DataInput(index))
    case _ => None
  }

  private def counted(of: Int): Option[Counted] = of match {
    case 0 => Some(Counted.Inputs)
    case 1 => Some(Counted.Outputs)
    case 2 => Some(Counted.DataInputs)
    case _ => None
  }

  private def write(out: ByteArrayOutputStream, fact: ContextFact): Unit = {
    def u16(n: Int): Unit = {
      out.write(n >>> 8)
      out.write(n)
    }
    def box(ref: BoxRef): Unit = ref match {
      case BoxRef.Self =>
        out.write(Ref.Self)
        u16(0)
      case BoxRef.Input(index) =>
        out.write(Ref.Input)
        u16(index)
      case BoxRef.Output(index) =>
        out.write(Ref.Output)
        u16(index)
      case BoxRef.DataInput(index) =>
        out.write(Ref.DataInput)
        u16(index)
    }
    def boxed(kind: Int, ref: BoxRef): Unit = {
      out.write(kind)
      box(ref)
    }

    fact match {
      case ContextFact.One =>
        out.write(Kind.One)
      case ContextFact.Const(value) =>
        out.write(Kind.Const)
        var shift = 56
        while (shift >= 0) {
          out.write((value >>> shift).toInt)
          shift -= 8
        }
      case ContextFact.Count(of) =>
        out.write(Kind.Count)
        out.write(of match {
          case Counted.Inputs => 0
          case Counted.Outputs => 1
          case Counted.DataInputs => 2
        })
      case ContextFact.SelfIndex =>
        out.write(Kind.SelfIndex)
      case ContextFact.Value(ref) =>
        boxed(Kind.Value, ref)
      case ContextFact.Creation(ref) =>
        boxed(Kind.Creation, ref)
      case ContextFact.Script(ref, word) =>
        boxed(Kind.Script, ref)
        out.write(word)
      case ContextFact.BoxId(ref, word) =>
        boxed(Kind.BoxId, ref)
        out.write(word)
      case ContextFact.RegLen(ref, register) =>
        boxed(Kind.RegLen, ref)
        out.write(register)
      case ContextFact.RegLong(ref, register, index) =>
        boxed(Kind.RegLong, ref)
        out.write(register)
        u16(index)
      case ContextFact.RegWord(ref, register, word) =>
        boxed(Kind.RegWord, ref)
        out.write(register)
        out.write(word)
      case ContextFact.Tokens(ref) =>
        boxed(Kind.Tokens, ref)
      case ContextFact.TokenId(ref, slot, word) =>
        boxed(Kind.TokenId, ref)
        out.write(slot)
        out.write(word)
      case ContextFact.TokenAmount(ref, slot) =>
        boxed(Kind.TokenAmount, ref)
        out.write(slot)
      case ContextFact.Signed(key) =>
        out.write(Kind.Signed)
        out.write(key.toBytes, 0, KeyId.Length)
      case ContextFact.SignedBy(ref, register) =>
        boxed(Kind.SignedBy, ref)
        out.write(register)
    }
  }
}
