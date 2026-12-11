package org.ergoplatform.modulus

import org.ergoplatform.utils.ErgoCorePropertyTest
import scorex.util.encode.Base16

import java.io.File
import java.nio.ByteBuffer
import scala.io.Source
import scala.util.{Failure, Success}

/**
  * The two languages agreeing on a contract spend, one step of the node's part at
  * a time.
  *
  * A contract box is opened by a rule, a descriptor and a proof. The node does the
  * rest: it hashes the rule and the descriptor into the commitment, derives the
  * facts from the transaction, writes them after the rule, and verifies the proof
  * against those bytes. zkFOL's `Zkfol.Contract` builds the spend on the other
  * side. If the two differ anywhere along that path, a box made through one cannot
  * be opened through the other, and no test inside either language can see it.
  *
  * The vectors are real spends, written by `analysis/contract_vectors.exs` in the
  * zkFOL repository: three of one vesting box, two continuing and one closing, and
  * one of a rule bound to no fact at all. One record per line: name, rule,
  * descriptor, commitment, the facts in decimal, the SHA-256 of the statement, and
  * the proof under raw DEFLATE.
  *
  * The node does not yet act on a rule and a descriptor; that is phase 4 of
  * `docs/contracts-design.md`. The two steps it will need, the commitment and the
  * assembly, are written out here as section 4 states them, so the vectors pin
  * both before the code exists and phase 4 has something to meet. What is already
  * in the node, the descriptor codec and the verifier, is called as it stands.
  *
  * The last three properties verify real proofs and need the zkFOL shared object:
  *
  * {{{
  *   ZKFOL_LIBRARY=<zkfol>/native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so \
  *   sbt "ergoCore/testOnly *ContractVectorsSpec"
  * }}}
  *
  * Without it they cancel rather than pass.
  */
class ContractVectorsSpec extends ErgoCorePropertyTest {

  private case class Vector(name: String,
                            rule: Array[Byte],
                            descriptor: Array[Byte],
                            commitment: Array[Byte],
                            facts: Seq[Long],
                            statementDigest: Array[Byte],
                            deflatedProof: Array[Byte])

  private def hex(s: String): Array[Byte] = Base16.decode(s).get

  private lazy val vectors: Seq[Vector] = {
    // Not Source.fromResource, which arrived in 2.12 and this module builds to 2.11
    val source = Source.fromInputStream(
      getClass.getResourceAsStream("/modulus/contract-vectors.txt"), "UTF-8")
    try {
      source.getLines().filter(_.trim.nonEmpty).map { line =>
        val Array(name, rule, descriptor, commitment, facts, statement, proof) = line.trim.split(" ")
        Vector(name, hex(rule), hex(descriptor), hex(commitment),
          facts.split(",").map(_.toLong).toList, hex(statement), hex(proof))
      }.toList
    } finally source.close()
  }

  private lazy val vestingSpends: Seq[Vector] = vectors.filter(_.name.startsWith("vest-"))

  private def sha256(bytes: Array[Byte]): Array[Byte] = ModulusStatement.commitmentOf(bytes).bytes

  private def u32(n: Int): Array[Byte] = ByteBuffer.allocate(4).putInt(n).array()

  // The statement header: magic 4, version 1, then num_vars, num_cols and num_public,
  // four bytes each.
  private def numVars(rule: Array[Byte]): Int = ByteBuffer.wrap(rule, 5, 4).getInt

  private def numPublic(rule: Array[Byte]): Int = ByteBuffer.wrap(rule, 13, 4).getInt

  /** Section 4: what a contract box is locked by. */
  private def commitmentOf(rule: Array[Byte], descriptor: Array[Byte]): Array[Byte] =
    sha256("ZKFC".getBytes("US-ASCII") ++ Array[Byte](1) ++ u32(rule.length) ++ rule ++ descriptor)

  /** Section 4: the statement the node verifies against. Each fact fills its whole
    * public column, `2^num_vars` cells of eight bytes, columns in descriptor order. */
  private def assemble(rule: Array[Byte], facts: Seq[Long]): Array[Byte] = {
    val cells = 1 << numVars(rule)
    rule ++ facts.flatMap { fact =>
      val cell = ByteBuffer.allocate(8).putLong(fact).array()
      Seq.fill(cells)(cell).flatten
    }
  }

  property("the vectors are there to be checked") {
    vectors.map(_.name) shouldBe
      Seq("vest-continue", "vest-continue-later", "vest-close", "no-facts")
  }

  property("every descriptor is one the node reads, and writes back byte for byte") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        val parsed = ContextDescriptor.parse(v.descriptor)
        parsed should not be None
        parsed.get.toBytes shouldBe v.descriptor
      }
    }
  }

  property("the vesting spends carry the descriptor the node's own tests evaluate") {
    vestingSpends should have length 3
    vestingSpends.foreach { v =>
      withClue(s"${v.name}: ") {
        ContextDescriptor.parse(v.descriptor) shouldBe Some(ContractGenerators.vesting)
        v.descriptor shouldBe ContractGenerators.vesting.toBytes
      }
    }
  }

  property("a rule bound to no fact still has its presence, and nothing else") {
    val bare = vectors.find(_.name == "no-facts").get
    ContextDescriptor.parse(bare.descriptor).map(_.facts) shouldBe Some(Seq(ContextFact.One))
    bare.facts shouldBe Seq(1L)
  }

  property("the first column is the rule's presence, and the node writes it as one") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        ContextDescriptor.parse(v.descriptor).get.facts.head shouldBe ContextFact.One
        v.facts.head shouldBe 1L
      }
    }
  }

  property("the descriptor lists one fact for every public column of the rule") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        new String(v.rule.take(4), "US-ASCII") shouldBe "ZKFS"
        v.rule(4) shouldBe 1.toByte
        numPublic(v.rule) shouldBe v.facts.length
        ContextDescriptor.parse(v.descriptor).get.facts.length shouldBe v.facts.length
      }
    }
  }

  property("the commitment is the digest of the rule and the descriptor") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        commitmentOf(v.rule, v.descriptor) shouldBe v.commitment
      }
    }
  }

  property("one box is opened down either path, at any height and value") {
    vestingSpends.map(v => Base16.encode(v.commitment)).distinct should have length 1
    vestingSpends.map(v => Base16.encode(v.rule)).distinct should have length 1
    vestingSpends.map(_.facts).distinct should have length 3
  }

  property("the statement is the rule, then each fact at every cell of its column") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        val statement = assemble(v.rule, v.facts)
        statement.length shouldBe v.rule.length + 8 * v.facts.length * (1 << numVars(v.rule))
        sha256(statement) shouldBe v.statementDigest
      }
    }
  }

  property("a fact that moves is another statement") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        v.facts.indices.foreach { i =>
          sha256(assemble(v.rule, v.facts.updated(i, v.facts(i) + 1))) should not be v.statementDigest
        }
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //                     Real proofs                       //
  ///////////////////////////////////////////////////////////

  // Twice the largest proof here, inflated.
  private val Roomy: Int = 512 * 1024

  private lazy val library: Option[File] =
    sys.env.get("ZKFOL_LIBRARY").map(new File(_)).filter(_.isFile)

  /** The verifier, or a cancelled test saying what is missing. */
  private def verifier: NativePredicateVerifier = library match {
    case None => cancel("ZKFOL_LIBRARY is unset or not a file")
    case Some(file) =>
      NativePredicateVerifier.loadFrom(file) match {
        case Success(loaded) => loaded
        case Failure(e) => fail(s"cannot load $file", e)
      }
  }

  private def proofOf(v: Vector): Array[Byte] = ProofCompression.inflate(v.deflatedProof, Roomy).get

  /** The verifier asked the way phase 4 will ask it: the statement is the node's own
    * assembly, so the commitment it is checked against is that assembly's digest. */
  private def opens(v: NativePredicateVerifier, rule: Array[Byte], facts: Seq[Long],
                    proof: Array[Byte]): Boolean = {
    val statement = assemble(rule, facts)
    v.verify(ModulusStatement.commitmentOf(statement), statement, proof)
  }

  property("a compiler's proof verifies against the statement the node assembles") {
    val v = verifier
    vectors.foreach { vector =>
      withClue(s"${vector.name}: ") {
        opens(v, vector.rule, vector.facts, proofOf(vector)) shouldBe true
      }
    }
  }

  property("and against no statement where one fact has moved, read by the rule or not") {
    val v = verifier
    vectors.foreach { vector =>
      val proof = proofOf(vector)
      vector.facts.indices.foreach { i =>
        withClue(s"${vector.name}, fact $i: ") {
          opens(v, vector.rule, vector.facts.updated(i, vector.facts(i) + 1), proof) shouldBe false
        }
      }
    }
  }

  property("and a proof made for one transaction does not open another") {
    val v = verifier
    for (made <- vestingSpends; other <- vestingSpends if made.name != other.name) {
      withClue(s"${made.name} replayed as ${other.name}: ") {
        opens(v, other.rule, other.facts, proofOf(made)) shouldBe false
      }
    }
  }
}
