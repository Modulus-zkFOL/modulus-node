package org.ergoplatform.modulus

import org.ergoplatform.utils.ErgoCorePropertyTest
import org.scalacheck.Gen

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
  * What a contract box is locked to and what the node assembles to open it, held
  * to the bytes `docs/contracts-design.md` section 4 states and not to the code
  * that writes them.
  *
  * Both are consensus the moment a box of version 4 or 5 exists. Two nodes that
  * hash a rule and a descriptor differently disagree about which box a spend
  * opens, and two that lay the cells out differently verify one proof against two
  * statements.
  */
class ContractStatementSpec extends ErgoCorePropertyTest {

  import ContractStatement.Shape

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 500)

  private def sha256(bytes: Array[Byte]): Array[Byte] =
    MessageDigest.getInstance("SHA-256").digest(bytes)

  private def u32(n: Int): Array[Byte] = ByteBuffer.allocate(4).putInt(n).array()

  /** The eighteen bytes a statement opens with, and `body` after them. */
  private def rule(numVars: Int, numPublic: Int, numCols: Int = 7, body: Array[Byte] = Array.emptyByteArray,
                   magic: String = "ZKFS", version: Int = 2, width: Int = 0): Array[Byte] =
    magic.getBytes("US-ASCII") ++ Array(version.toByte) ++ u32(numVars) ++ u32(numCols) ++
      u32(numPublic) ++ Array(width.toByte) ++ body

  private val bytesGen: Gen[Array[Byte]] =
    Gen.choose(0, 200).flatMap(n => Gen.listOfN(n, Gen.choose(Byte.MinValue, Byte.MaxValue))).map(_.toArray)

  private val factGen: Gen[Long] =
    Gen.frequency(4 -> Gen.choose(0L, Long.MaxValue), 1 -> Gen.oneOf(0L, 1L, Long.MaxValue))

  ///////////////////////////////////////////////////////////
  //                     The commitment                    //
  ///////////////////////////////////////////////////////////

  property("the commitment is SHA-256 over the tag, the rule's length, the rule and the descriptor") {
    forAll(bytesGen, bytesGen) { (r, d) =>
      val expected = sha256("ZKFC".getBytes("US-ASCII") ++ Array[Byte](1) ++ u32(r.length) ++ r ++ d)
      ContractStatement.commitmentOf(r, d).bytes shouldBe expected
      ContractStatement.pins(ContractStatement.commitmentOf(r, d), r, d) shouldBe true
    }
  }

  property("one commitment has one split into rule and descriptor") {
    // The same bytes end to end, cut in another place: without the length inside
    // the hash these two would be one box.
    forAll(bytesGen, bytesGen) { (r, d) =>
      whenever(d.nonEmpty) {
        val longer = r :+ d.head
        ContractStatement.commitmentOf(longer, d.tail) should not be ContractStatement.commitmentOf(r, d)
        ContractStatement.pins(ContractStatement.commitmentOf(r, d), longer, d.tail) shouldBe false
      }
    }
  }

  property("a byte changed in either part unpins it") {
    forAll(bytesGen, bytesGen) { (r, d) =>
      val commitment = ContractStatement.commitmentOf(r, d)
      r.indices.foreach { i =>
        val other = r.clone(); other(i) = (other(i) ^ 1).toByte
        ContractStatement.pins(commitment, other, d) shouldBe false
      }
      d.indices.foreach { i =>
        val other = d.clone(); other(i) = (other(i) ^ 1).toByte
        ContractStatement.pins(commitment, r, other) shouldBe false
      }
      ContractStatement.pins(commitment, d, r) shouldBe (java.util.Arrays.equals(r, d))
    }
  }

  property("a contract's commitment is not the digest of its statement, nor of its parts joined") {
    // The domain tag: what locks a box of versions 1 to 3 never locks a contract.
    forAll(bytesGen, bytesGen) { (r, d) =>
      val commitment = ContractStatement.commitmentOf(r, d)
      commitment should not be ModulusStatement.commitmentOf(r ++ d)
      commitment should not be ModulusStatement.commitmentOf(r)
      ModulusStatement.pins(commitment, r) shouldBe false
    }
  }

  property("pinning is total: a null in any place is answered, not thrown at") {
    val r = rule(3, 1)
    val d = Array[Byte](1, 2, 3)
    val commitment = ContractStatement.commitmentOf(r, d)
    ContractStatement.pins(null, r, d) shouldBe false
    ContractStatement.pins(commitment, null, d) shouldBe false
    ContractStatement.pins(commitment, r, null) shouldBe false
  }

  ///////////////////////////////////////////////////////////
  //                   The rule's header                   //
  ///////////////////////////////////////////////////////////

  property("the shape is read at the header's fixed offsets, whatever follows") {
    forAll(Gen.choose(1, 32), Gen.choose(1, 255), Gen.choose(Int.MinValue, Int.MaxValue), bytesGen,
      Gen.oneOf(1, 2)) { (numVars, numPublic, numCols, body, version) =>
      ContractStatement.shapeOf(rule(numVars, numPublic, numCols, body, version = version)) shouldBe
        Some(Shape(numVars, numPublic))
    }
  }

  property("the header is exactly these eighteen bytes, at either version") {
    Seq[Byte](1, 2).foreach { version =>
      val bytes = Array[Byte]('Z', 'K', 'F', 'S', version, 0, 0, 0, 3, 0, 0, 0, 61, 0, 0, 0, 55, 0)
      ContractStatement.shapeOf(bytes) shouldBe Some(Shape(numVars = 3, numPublic = 55))
      (0 until bytes.length).foreach { length =>
        ContractStatement.shapeOf(bytes.take(length)) shouldBe None
      }
    }
    ContractStatement.shapeOf(null) shouldBe None
  }

  property("a rule that is not a version 1 or version 2 statement of i64 cells has no shape") {
    ContractStatement.shapeOf(rule(3, 1, version = 1)) shouldBe Some(Shape(3, 1))
    ContractStatement.shapeOf(rule(3, 1, version = 2)) shouldBe Some(Shape(3, 1))
    ContractStatement.shapeOf(rule(3, 1, magic = "ZKFC")) shouldBe None // the descriptor's
    ContractStatement.shapeOf(rule(3, 1, magic = "zKFS")) shouldBe None
    ContractStatement.shapeOf(rule(3, 1, magic = "ZKFT")) shouldBe None
    // Every other value of the version byte, the ones a signed read makes negative included.
    (0 to 255).filterNot(v => v == 1 || v == 2).foreach { version =>
      withClue(s"version $version: ") {
        ContractStatement.shapeOf(rule(3, 1, version = version)) shouldBe None
      }
    }
    Seq(1, 2).foreach { version =>
      (1 to 255).foreach { width =>
        ContractStatement.shapeOf(rule(3, 1, version = version, width = width)) shouldBe None
      }
    }
  }

  property("a cube the verifier would not read has no shape") {
    ContractStatement.shapeOf(rule(1, 1)) shouldBe Some(Shape(1, 1))
    ContractStatement.shapeOf(rule(32, 1)) shouldBe Some(Shape(32, 1))
    Seq(0, 33, 34, 63, 64, 1000, Int.MaxValue, -1, Int.MinValue).foreach { numVars =>
      withClue(s"num_vars $numVars: ") {
        ContractStatement.shapeOf(rule(numVars, 1)) shouldBe None
      }
    }
  }

  property("a rule with no public column, or more than a descriptor can list, has no shape") {
    ContractStatement.shapeOf(rule(3, 1)) shouldBe Some(Shape(3, 1))
    ContractStatement.shapeOf(rule(3, 255)) shouldBe Some(Shape(3, 255))
    Seq(0, 256, 257, 65536, Int.MaxValue, -1, Int.MinValue).foreach { numPublic =>
      withClue(s"num_public $numPublic: ") {
        ContractStatement.shapeOf(rule(3, numPublic)) shouldBe None
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //                      The assembly                     //
  ///////////////////////////////////////////////////////////

  property("the length is known from the header alone, and fits at the widest shape") {
    ContractStatement.lengthOf(rule(3, 55), Shape(3, 55)) shouldBe 18L + 8L * 55L * 8L
    ContractStatement.lengthOf(rule(1, 1), Shape(1, 1)) shouldBe 18L + 16L
    // 255 columns of 2^32 cells: two terabytes and a half, which nothing allocates.
    ContractStatement.lengthOf(rule(32, 255), Shape(32, 255)) shouldBe 18L + 8L * 255L * 4294967296L
    ContractStatement.lengthOf(rule(32, 255), Shape(32, 255)) should be > Int.MaxValue.toLong
  }

  property("the statement is the rule, then each fact at every cell of its column") {
    val shapes = for {
      numVars <- Gen.choose(1, 6)
      numPublic <- Gen.choose(1, 12)
      body <- bytesGen
      facts <- Gen.listOfN(numPublic, factGen)
    } yield (rule(numVars, numPublic, body = body), Shape(numVars, numPublic), facts.toArray)

    forAll(shapes) { case (r, shape, facts) =>
      val statement = ContractStatement.assemble(r, shape, facts)
      val cells = 1 << shape.numVars

      statement.length.toLong shouldBe ContractStatement.lengthOf(r, shape)
      statement.take(r.length) shouldBe r
      // Column major: all of column 0, then all of column 1.
      val written = ByteBuffer.wrap(statement, r.length, statement.length - r.length)
      facts.foreach { fact =>
        (0 until cells).foreach(_ => written.getLong shouldBe fact)
      }
      written.remaining shouldBe 0
    }
  }

  property("a cell is eight bytes, most significant first") {
    val r = rule(1, 2)
    val statement = ContractStatement.assemble(r, Shape(1, 2), Array(1L, 0x0102030405060708L))
    statement.drop(r.length).toSeq shouldBe Seq[Byte](
      0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 1,
      1, 2, 3, 4, 5, 6, 7, 8, 1, 2, 3, 4, 5, 6, 7, 8)
  }

  property("one fact too few or too many is an error, not a shorter statement") {
    val r = rule(3, 2)
    an[IllegalArgumentException] should be thrownBy ContractStatement.assemble(r, Shape(3, 2), Array(1L))
    an[IllegalArgumentException] should be thrownBy ContractStatement.assemble(r, Shape(3, 2), Array(1L, 2L, 3L))
  }
}
