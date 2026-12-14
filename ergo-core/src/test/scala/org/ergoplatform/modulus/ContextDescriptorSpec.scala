package org.ergoplatform.modulus

import org.ergoplatform.utils.ErgoCorePropertyTest
import org.scalacheck.{Arbitrary, Gen}
import scorex.util.encode.Base16

/**
  * The context descriptor's encoding, which is consensus the moment a box commits
  * to one: the node evaluates the list it parsed, so two nodes that parse one byte
  * string differently verify one proof against two statements.
  *
  * Three claims are made of [[ContextDescriptor.parse]] and each is tested from
  * the direction that would break it. It accepts exactly what
  * [[ContextDescriptor.toBytes]] writes, which is tested by mutating encodings and
  * asking whatever still parses to write itself back. It refuses everything else,
  * which is tested shape by shape. And it is total, which is tested by handing it
  * bytes nobody wrote.
  */
class ContextDescriptorSpec extends ErgoCorePropertyTest {

  import ContextFact._
  import ContractGenerators._

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 2000)

  private val header = "5a4b4643" + "01"

  private def hex(s: String): Array[Byte] = Base16.decode(s).get

  private def parsed(s: String): Option[ContextDescriptor] = ContextDescriptor.parse(hex(s))

  /** A descriptor of one entry, the entry given as hex. */
  private def one(entry: String): Option[ContextDescriptor] = parsed(header + "01" + entry)

  private def byte(n: Int): String = Base16.encode(Array(n.toByte))

  ///////////////////////////////////////////////////////////
  //                      The format                       //
  ///////////////////////////////////////////////////////////

  /** Thirty-two bytes that count up, as a key id. */
  private lazy val aKeyHex: String = (0 until 32).map(byte).mkString
  private lazy val aKey: KeyId = KeyId.fromBytes(hex(aKeyHex)).get

  /** One entry of every kind, with the bytes the format says each is. Written out
    * by hand from the table in [[ContextDescriptor]], so a change to the writer
    * that the table does not describe fails here. */
  private lazy val everyKind: Seq[(ContextFact, String)] = Seq(
    One -> "00",
    Const(1000000000000L) -> "01000000e8d4a51000",
    Count(Counted.Outputs) -> "0201",
    SelfIndex -> "03",
    Value(BoxRef.Self) -> "10000000",
    Creation(BoxRef.Output(0)) -> "11020000",
    Script(BoxRef.Output(1), 7) -> "1202000107",
    BoxId(BoxRef.Self, 0) -> "1300000000",
    RegLen(BoxRef.Input(2), 4) -> "1401000204",
    RegLong(BoxRef.Self, 4, 0) -> "15000000040000",
    RegWord(BoxRef.Output(1), 5, 3) -> "160200010503",
    Tokens(BoxRef.DataInput(0)) -> "17030000",
    TokenId(BoxRef.Self, 0, 0) -> "180000000000",
    TokenAmount(BoxRef.Output(300), 254) -> "1902012cfe",
    Signed(aKey) -> ("20" + aKeyHex),
    SignedBy(BoxRef.Self, 5) -> "2100000005")

  property("every kind is written as the format says") {
    val descriptor = ContextDescriptor.of(everyKind.map(_._1)).get
    val expected = header + "10" + everyKind.map(_._2).mkString

    Base16.encode(descriptor.toBytes) shouldBe expected
    parsed(expected) shouldBe Some(descriptor)

    everyKind.foreach { case (fact, entry) =>
      one(entry).map(_.facts) shouldBe Some(Seq(fact))
    }
  }

  property("the widest fields are written whole") {
    val widest = Seq(
      Const(Long.MaxValue) -> "017fffffffffffffff",
      Const(0L) -> "010000000000000000",
      Count(Counted.Inputs) -> "0200",
      Count(Counted.DataInputs) -> "0202",
      Value(BoxRef.Input(0xffff)) -> "1001ffff",
      Value(BoxRef.Output(0x0100)) -> "10020100",
      Value(BoxRef.DataInput(0x00ff)) -> "100300ff",
      RegLong(BoxRef.Output(0xffff), 9, 0xffff) -> "1502ffff09ffff",
      RegLong(BoxRef.Self, 4, 0x0102) -> "15000000040102",
      TokenId(BoxRef.Input(1), 0xff, 7) -> "18010001ff07")

    widest.foreach { case (fact, entry) =>
      Base16.encode(ContextDescriptor.of(Seq(fact)).get.toBytes) shouldBe header + "01" + entry
      one(entry).map(_.facts) shouldBe Some(Seq(fact))
    }
  }

  property("the vesting descriptor is 55 entries in 293 bytes") {
    vesting.facts.length shouldBe 55
    vesting.toBytes.length shouldBe 293
    ContextDescriptor.parse(vesting.toBytes) shouldBe Some(vesting)
  }

  property("a descriptor round trips") {
    forAll(descriptorGen) { descriptor =>
      ContextDescriptor.parse(descriptor.toBytes) shouldBe Some(descriptor)
    }
  }

  property("the encoding is not shared between calls") {
    val first = vesting.toBytes
    java.util.Arrays.fill(first, 0.toByte)
    ContextDescriptor.parse(vesting.toBytes) shouldBe Some(vesting)
  }

  ///////////////////////////////////////////////////////////
  //           One descriptor, one byte string             //
  ///////////////////////////////////////////////////////////

  /** An encoding with one thing done to it that a relay, a bug or an attacker might. */
  private val mutatedGen: Gen[Array[Byte]] = for {
    bytes <- descriptorGen.map(_.toBytes)
    at <- Gen.choose(0, bytes.length - 1)
    b <- Arbitrary.arbitrary[Byte]
    how <- Gen.choose(0, 3)
  } yield how match {
    case 0 => bytes.updated(at, b)
    case 1 => bytes.take(at) ++ bytes.drop(at + 1)
    case 2 => (bytes.take(at) :+ b) ++ bytes.drop(at)
    case _ => bytes.updated(at, (bytes(at) ^ (1 << (b & 7))).toByte)
  }

  property("whatever parses is spelled exactly as it would be written") {
    forAll(mutatedGen) { bytes =>
      ContextDescriptor.parse(bytes).foreach { descriptor =>
        descriptor.toBytes shouldBe bytes
      }
    }
  }

  /** A sound header and then bytes nobody chose, so that the reader meets entries
    * it has to judge and is not turned away at the magic every time. */
  private val arbitraryBodyGen: Gen[Array[Byte]] = for {
    count <- Arbitrary.arbitrary[Byte]
    body <- Gen.choose(0, 64).flatMap(bytesGen)
  } yield (hex(header) :+ count) ++ body

  property("parsing is total, and canonical on what it accepts") {
    forAll(Gen.oneOf(arbitraryBodyGen, Gen.choose(0, 64).flatMap(bytesGen))) { bytes =>
      ContextDescriptor.parse(bytes).foreach { descriptor =>
        descriptor.toBytes shouldBe bytes
      }
    }
    ContextDescriptor.parse(null) shouldBe None
    ContextDescriptor.parse(Array.emptyByteArray) shouldBe None
  }

  ///////////////////////////////////////////////////////////
  //                       Refusals                        //
  ///////////////////////////////////////////////////////////

  property("a truncated descriptor is refused at every length") {
    Seq(vesting.toBytes, ContextDescriptor.of(everyKind.map(_._1)).get.toBytes).foreach { bytes =>
      (0 until bytes.length).foreach { length =>
        ContextDescriptor.parse(bytes.take(length)) shouldBe None
      }
    }
  }

  property("a trailing byte is refused, whatever it is") {
    val bytes = vesting.toBytes
    (0 to 0xff).foreach { extra =>
      ContextDescriptor.parse(bytes :+ extra.toByte) shouldBe None
    }
  }

  property("a count that disagrees with the entries is refused") {
    val entries = everyKind.map(_._2).mkString
    parsed(header + "10" + entries) should not be None
    // One fewer than are there leaves a trailing entry, one more runs out of bytes.
    parsed(header + "0f" + entries) shouldBe None
    parsed(header + "11" + entries) shouldBe None
    // No entries is not a descriptor, with or without a body.
    parsed(header + "00") shouldBe None
    parsed(header + "00" + "00") shouldBe None
  }

  property("the full count is accepted and is the most there can be") {
    val full = ContextDescriptor.of(Seq.fill(ContextDescriptor.MaxFacts)(One)).get
    full.toBytes.length shouldBe ContextDescriptor.HeaderLength + ContextDescriptor.MaxFacts
    ContextDescriptor.parse(full.toBytes) shouldBe Some(full)
    ContextDescriptor.of(Seq.fill(ContextDescriptor.MaxFacts + 1)(One)) shouldBe None
  }

  property("another magic or version is refused") {
    val entries = "00"
    parsed("5a4b4643" + "01" + "01" + entries) should not be None
    parsed("5a4b4653" + "01" + "01" + entries) shouldBe None // ZKFS, the statement's
    parsed("7a4b4643" + "01" + "01" + entries) shouldBe None
    parsed("5a4b4643" + "00" + "01" + entries) shouldBe None
    parsed("5a4b4643" + "02" + "01" + entries) shouldBe None
    parsed("5a4b4643" + "ff" + "01" + entries) shouldBe None
  }

  private lazy val kinds: Set[Int] = everyKind.map { case (_, entry) => hex(entry).head & 0xff }.toSet

  property("there are sixteen kinds and no other byte is one") {
    kinds.size shouldBe 16
    (0 to 0xff).filterNot(kinds).foreach { kind =>
      // Whatever follows it, and however much: an unknown kind has no length to be right.
      (0 to 40).foreach { padding =>
        one(byte(kind) + "00" * padding) shouldBe None
      }
    }
  }

  property("a signature entry is its kind and a key id of thirty-two bytes, no more and no fewer") {
    (0 to 40).foreach { length =>
      one("20" + "5a" * length).isDefined shouldBe (length == 32)
    }
    // Any thirty-two bytes are a key id here. Whether anyone can sign for them
    // is not a descriptor's to say.
    forAll(bytesGen(32)) { id =>
      one("20" + Base16.encode(id)).map(_.facts) shouldBe Some(Seq(Signed(KeyId.fromBytes(id).get)))
    }
  }

  property("a descriptor knows how many of its entries ask for a signature") {
    ContextDescriptor.of(Seq(One)).get.signatures shouldBe 0
    ContextDescriptor.of(everyKind.map(_._1)).get.signatures shouldBe 2
    ContextDescriptor.of(Seq(Signed(aKey), One, SignedBy(BoxRef.Output(1), 9), Signed(aKey))).get
      .signatures shouldBe 3
    forAll(descriptorGen) { descriptor =>
      descriptor.signatures shouldBe descriptor.facts.count {
        case _: Signed | _: SignedBy => true
        case _ => false
      }
      ContextDescriptor.parse(descriptor.toBytes).map(_.signatures) shouldBe Some(descriptor.signatures)
    }
  }

  property("a word past the eighth is refused") {
    (0 to 0xff).foreach { word =>
      val expected = word < 8
      one("12000000" + byte(word)).isDefined shouldBe expected
      one("13000000" + byte(word)).isDefined shouldBe expected
      one("1600000004" + byte(word)).isDefined shouldBe expected
      one("1800000000" + byte(word)).isDefined shouldBe expected
    }
  }

  property("a register outside R4 to R9 is refused") {
    (0 to 0xff).foreach { register =>
      val expected = register >= 4 && register <= 9
      one("14000000" + byte(register)).isDefined shouldBe expected
      one("15000000" + byte(register) + "0000").isDefined shouldBe expected
      one("16000000" + byte(register) + "00").isDefined shouldBe expected
      one("21000000" + byte(register)).isDefined shouldBe expected
    }
  }

  property("a box reference that names no kind of box is refused") {
    (0 to 0xff).foreach { ref =>
      one("10" + byte(ref) + "0000").isDefined shouldBe (ref <= 3)
    }
  }

  property("self has one spelling") {
    one("10" + "00" + "0000") shouldBe ContextDescriptor.of(Seq(Value(BoxRef.Self)))
    (1 to 0xffff).foreach { index =>
      val entry = "10" + "00" + byte(index >>> 8) + byte(index)
      one(entry) shouldBe None
    }
  }

  property("a box id is not asked of an output") {
    one("13" + "00" + "0000" + "00") should not be None
    one("13" + "01" + "0000" + "00") should not be None
    one("13" + "03" + "0000" + "00") should not be None
    one("13" + "02" + "0000" + "00") shouldBe None
  }

  property("a count of something else is refused") {
    (0 to 0xff).foreach { of =>
      one("02" + byte(of)).isDefined shouldBe (of <= 2)
    }
  }

  property("a negative constant is refused") {
    one("01" + "7fffffffffffffff") should not be None
    one("01" + "8000000000000000") shouldBe None
    one("01" + "ffffffffffffffff") shouldBe None
    forAll(Gen.choose(Long.MinValue, -1L)) { negative =>
      ContextDescriptor.of(Seq(Const(negative))) shouldBe None
    }
  }

  ///////////////////////////////////////////////////////////
  //                   Building one by hand                //
  ///////////////////////////////////////////////////////////

  property("a list with no encoding does not become a descriptor") {
    val refused: Seq[ContextFact] = Seq(
      Const(-1L),
      Count(null),
      Value(null),
      Value(BoxRef.Input(-1)),
      Value(BoxRef.Output(0x10000)),
      Creation(BoxRef.DataInput(Int.MaxValue)),
      Script(BoxRef.Self, 8),
      Script(BoxRef.Self, -1),
      BoxId(BoxRef.Output(0), 0),
      BoxId(BoxRef.Self, 8),
      RegLen(BoxRef.Self, 3),
      RegLen(BoxRef.Self, 10),
      RegLong(BoxRef.Self, 4, -1),
      RegLong(BoxRef.Self, 4, 0x10000),
      RegWord(BoxRef.Self, 4, 8),
      RegWord(BoxRef.Self, 0, 0),
      Tokens(BoxRef.Input(0x10000)),
      TokenId(BoxRef.Self, 0x100, 0),
      TokenId(BoxRef.Self, 0, 8),
      TokenAmount(BoxRef.Self, -1),
      TokenAmount(BoxRef.Self, 0x100),
      Signed(null),
      SignedBy(null, 4),
      SignedBy(BoxRef.Self, 3),
      SignedBy(BoxRef.Self, 10),
      SignedBy(BoxRef.Input(0x10000), 4))

    refused.foreach { fact =>
      ContextDescriptor.valid(fact) shouldBe false
      ContextDescriptor.of(Seq(fact)) shouldBe None
      // One bad entry anywhere refuses the list.
      ContextDescriptor.of(Seq(One, fact, SelfIndex)) shouldBe None
    }

    ContextDescriptor.valid(null) shouldBe false
    ContextDescriptor.of(Seq(One, null)) shouldBe None
    ContextDescriptor.of(null) shouldBe None
    ContextDescriptor.of(Seq.empty) shouldBe None
  }

  property("every generated fact has an encoding, and equal lists are equal descriptors") {
    forAll(Gen.nonEmptyListOf(factGen).map(_.take(ContextDescriptor.MaxFacts))) { facts =>
      facts.foreach(fact => ContextDescriptor.valid(fact) shouldBe true)
      val a = ContextDescriptor.of(facts).get
      val b = ContextDescriptor.of(facts.toVector).get
      a shouldBe b
      a.hashCode() shouldBe b.hashCode()
      a.facts shouldBe facts
    }
  }
}
