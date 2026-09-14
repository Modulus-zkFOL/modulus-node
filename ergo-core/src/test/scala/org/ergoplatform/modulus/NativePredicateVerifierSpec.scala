package org.ergoplatform.modulus

import org.ergoplatform.utils.ErgoCorePropertyTest

import java.io.File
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

  property("the library names the rules it applies") {
    val id = verifier.id
    id should startWith("zkfol-native:zkfol-statement-v1/")
    id should include("zinc-plus")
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
