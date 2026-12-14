package org.ergoplatform.modulus

import org.ergoplatform.utils.ErgoCorePropertyTest

import org.scalacheck.Gen

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import scala.util.{Failure, Success}

/**
  * The zkFOL verifier answering a real proof, through JNA, in this process.
  *
  * Everything else about the predicate path is tested against a stub that accepts
  * a fixed set of triples. This is the only place a real Zinc+ proof is verified,
  * and the only place the two languages meet at runtime rather than through a
  * digest, so it is where a mismatch in the statement encoding would surface as
  * something other than a hash that does not line up.
  *
  * It needs two things the node repository does not carry: the shared object, and
  * a statement with a proof of it. Both come from the zkFOL repository, the
  * library from `cargo build --release` and the pairs from the Rust test
  * `a_real_statement_verifies_from_its_wire_form`, which writes a `.stmt` and a
  * `.proof` per emission. A proof is a hundred kilobytes and more, so they are
  * pointed at rather than checked in:
  *
  * {{{
  *   ZKFOL_LIBRARY=<zkfol>/native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so \
  *   ZKFOL_VECTOR_DIR=<dir of .stmt and .proof pairs> \
  *   sbt "ergoCore/testOnly *NativePredicateVerifierSpec"
  * }}}
  *
  * Without them every case cancels rather than passes, so a run that cannot reach
  * the library says so instead of reporting green on nothing.
  */
class NativePredicateVerifierSpec extends ErgoCorePropertyTest {

  private lazy val library: Option[File] =
    sys.env.get("ZKFOL_LIBRARY").map(new File(_)).filter(_.isFile)

  private lazy val pairs: Seq[(String, Array[Byte], Array[Byte])] =
    sys.env.get("ZKFOL_VECTOR_DIR").map(new File(_)).filter(_.isDirectory).toSeq.flatMap { dir =>
      val stmtFiles = new java.io.FilenameFilter {
        def accept(unused: File, name: String): Boolean = name.endsWith(".stmt")
      }
      Option(dir.listFiles(stmtFiles)).toSeq.flatten.sorted.flatMap { stmt =>
        val proof = new File(stmt.getPath.stripSuffix(".stmt") + ".proof")
        if (proof.isFile) {
          Some((stmt.getName.stripSuffix(".stmt"),
            Files.readAllBytes(stmt.toPath), Files.readAllBytes(proof.toPath)))
        } else None
      }
    }

  /** The verifier, or a cancelled test saying which half is missing. */
  private def verifier: NativePredicateVerifier = library match {
    case None => cancel("ZKFOL_LIBRARY is unset or not a file")
    case Some(file) =>
      NativePredicateVerifier.loadFrom(file) match {
        case Success(loaded) => loaded
        case Failure(e) => fail(s"cannot load $file", e)
      }
  }

  private def vectors: Seq[(String, Array[Byte], Array[Byte])] =
    if (pairs.isEmpty) cancel("ZKFOL_VECTOR_DIR holds no .stmt and .proof pairs") else pairs

  property("a missing library is a Failure, not a thrown Error") {
    // UnsatisfiedLinkError is an Error and so not NonFatal, which means Try does not
    // catch it. Before this was caught by name, every node without the library died
    // at startup instead of falling back to the stub, which is every node today.
    // Needs no library, so it runs everywhere.
    val absent = NativePredicateVerifier.loadFrom(new File("/nonexistent/libzkfol_zinc_plus.so"))
    absent.isFailure shouldBe true
    absent.failed.get shouldBe a[IllegalStateException]
  }

  ///////////////////////////////////////////////////////////
  //     A statement held to what its own header declares  //
  ///////////////////////////////////////////////////////////

  // The library reserves a statement's public columns before it reads them, so a
  // header that declares more than the statement carries is a request to
  // allocate, and one the process does not survive being refused. These hold the
  // check that stands in front of it. docs/verifier-boundary.md section 6.1.

  /** Sections between the header and the cells: six at statement version 1, and
    * seven at version 2, which added the permuted groups. */
  private def sections(version: Int): Int = if (version == 1) 6 else 7

  /** A statement of empty sections: the header, a zero count for each section the
    * version has, and `cells`. The check reads the header alone, so both versions
    * are held to it. */
  private def shaped(numVars: Long, numPublic: Long, numCols: Long, cells: Int,
                     version: Int = 2): Array[Byte] =
    "ZKFS".getBytes("US-ASCII") ++ Array[Byte](version.toByte) ++
      ByteBuffer.allocate(12).putInt(numVars.toInt).putInt(numCols.toInt).putInt(numPublic.toInt).array() ++
      Array[Byte](0) ++ new Array[Byte](4 * sections(version)) ++ new Array[Byte](8 * cells)

  /** The four shapes that took the process down: forty-two bytes each at version
    * 1 and forty-six at version 2. */
  private def asksForMoreThanItCarries(version: Int): Seq[Array[Byte]] = Seq(
    shaped(numVars = 31, numPublic = 1, numCols = 1, cells = 0, version = version),
    shaped(numVars = 32, numPublic = 1, numCols = 1, cells = 0, version = version),
    shaped(numVars = 32, numPublic = 255, numCols = 255, cells = 0, version = version),
    shaped(numVars = 1, numPublic = 0xffffffffL, numCols = 0xffffffffL, cells = 0, version = version))

  property("a statement that declares more cells than it carries does not reach the library") {
    Seq(1 -> 42, 2 -> 46).foreach { case (version, length) =>
      asksForMoreThanItCarries(version).foreach { statement =>
        statement.length shouldBe length
        NativePredicateVerifier.carriesItsCells(statement) shouldBe false
      }
      // A column of eight cells is sixty-four bytes. The check counts every byte
      // after the header, the section counts among them: at version 1 fifty-six and
      // then sixty-four, at version 2 sixty and then sixty-eight.
      NativePredicateVerifier.carriesItsCells(shaped(3, 1, 1, cells = 4, version = version)) shouldBe false
      NativePredicateVerifier.carriesItsCells(shaped(3, 1, 1, cells = 5, version = version)) shouldBe true
    }
    // A cube the library would not read at all, and bytes too short to say.
    NativePredicateVerifier.carriesItsCells(shaped(0, 0, 1, cells = 0)) shouldBe false
    NativePredicateVerifier.carriesItsCells(shaped(33, 0, 1, cells = 0)) shouldBe false
    NativePredicateVerifier.carriesItsCells(shaped(-1, 0, 1, cells = 0)) shouldBe false
    NativePredicateVerifier.carriesItsCells(shaped(3, 1, 1, cells = 8).take(17)) shouldBe false
    NativePredicateVerifier.carriesItsCells(Array.emptyByteArray) shouldBe false
    NativePredicateVerifier.carriesItsCells(null) shouldBe false
  }

  property("the check is the arithmetic it claims, at every width") {
    // Against the same sum done where nothing can overflow.
    // Small enough that the bound is crossed in most cases, with the ends of both
    // counts mixed in.
    val shapes = for {
      numVars <- Gen.oneOf(Gen.choose(1L, 6L), Gen.oneOf(-1L, 0L, 31L, 32L, 33L, 34L))
      numPublic <- Gen.oneOf(Gen.choose(0L, 6L), Gen.oneOf(0x7fffffffL, 0x80000000L, 0xffffffffL))
      cells <- Gen.choose(0, 80)
    } yield (numVars, numPublic, cells)

    forAll(shapes, Gen.oneOf(1, 2), minSuccessful(2000)) { case ((numVars, numPublic, cells), version) =>
      val statement = shaped(numVars, numPublic, numPublic, cells, version)
      val declared = BigInt(numPublic) * (BigInt(1) << numVars.max(0).toInt) * 8
      val expected = numVars >= 1 && numVars <= 32 && declared <= BigInt(statement.length - 18)
      NativePredicateVerifier.carriesItsCells(statement) shouldBe expected
    }
  }

  property("a statement that carries every cell it declares still reaches it") {
    // A statement with no public column declares nothing, so nothing is asked of it.
    NativePredicateVerifier.carriesItsCells(shaped(3, 0, 7, cells = 0)) shouldBe true
    NativePredicateVerifier.carriesItsCells(shaped(3, 2, 7, cells = 16)) shouldBe true
    NativePredicateVerifier.carriesItsCells(shaped(1, 255, 255, cells = 510)) shouldBe true
    // And the compiler's own statements, which the proofs in ContractVectorsSpec are against.
    ContractVectors.all.foreach { vector =>
      NativePredicateVerifier.carriesItsCells(vector.statement) shouldBe true
    }
  }

  property("the library is not asked, so the node is still here to answer") {
    // Without the check each of these aborts the process, and with it this suite.
    val v = verifier
    (asksForMoreThanItCarries(1) ++ asksForMoreThanItCarries(2)).foreach { statement =>
      v.verify(ModulusStatement.commitmentOf(statement), statement, Array.fill[Byte](64)(1)) shouldBe false
    }
  }

  property("the library names the rules it applies, and the statement version it reads") {
    // The vectors in this tree are version 2 statements, so this is the library for them.
    val id = verifier.id
    id should startWith("zkfol-native:zkfol-statement-v2/")
    id should include("zinc-plus")
    ContractVectors.all.foreach { vector =>
      withClue(s"${vector.name}: ")(vector.rule(4) shouldBe 2.toByte)
    }
  }

  property("a real proof verifies against its statement") {
    val v = verifier
    vectors.foreach { case (name, statement, proof) =>
      withClue(s"$name: ") {
        v.verify(ModulusStatement.commitmentOf(statement), statement, proof) shouldBe true
      }
    }
  }

  property("a mangled proof does not") {
    val v = verifier
    vectors.foreach { case (name, statement, proof) =>
      withClue(s"$name: ") {
        val mangled = proof.clone()
        mangled(0) = (mangled(0) ^ 1).toByte
        v.verify(ModulusStatement.commitmentOf(statement), statement, mangled) shouldBe false
      }
    }
  }

  property("a statement with a byte appended does not") {
    val v = verifier
    vectors.foreach { case (name, statement, proof) =>
      withClue(s"$name: ") {
        // Refused by the encoding rather than by the algebra: a statement has one
        // byte string, so trailing bytes are not the statement they claim to be.
        val padded = statement :+ 0.toByte
        v.verify(ModulusStatement.commitmentOf(padded), padded, proof) shouldBe false
      }
    }
  }

  property("a commitment to something else does not, whatever the proof says") {
    val v = verifier
    vectors.foreach { case (name, statement, proof) =>
      withClue(s"$name: ") {
        val elsewhere = PredicateCommitment.fromBytes(Array.fill[Byte](32)(7)).get
        v.verify(elsewhere, statement, proof) shouldBe false
      }
    }
  }

  property("empty and null inputs are answered, not thrown at") {
    val v = verifier
    val (_, statement, proof) = vectors.head
    val commitment = ModulusStatement.commitmentOf(statement)

    v.verify(commitment, Array.emptyByteArray, proof) shouldBe false
    v.verify(commitment, statement, Array.emptyByteArray) shouldBe false
    v.verify(commitment, null, proof) shouldBe false
    v.verify(commitment, statement, null) shouldBe false
    v.verify(null, statement, proof) shouldBe false
  }
}
