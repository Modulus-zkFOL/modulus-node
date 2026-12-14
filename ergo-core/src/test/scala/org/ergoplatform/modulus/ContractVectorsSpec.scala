package org.ergoplatform.modulus

import org.ergoplatform.utils.ErgoCorePropertyTest
import scorex.crypto.hash.Sha256
import scorex.util.encode.Base16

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
  * The vectors are real spends the compiler built ([[ContractVectors]]), and the
  * node's side is the code the validation path runs: [[ContextDescriptor]],
  * [[ContractStatement]], and for the last three properties the native verifier.
  * Those three need the zkFOL shared object and cancel without it:
  *
  * {{{
  *   ZKFOL_LIBRARY=<zkfol>/native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so \
  *   sbt "ergoCore/testOnly *ContractVectorsSpec"
  * }}}
  *
  * What these do not show is a fact being derived from a transaction: the vesting
  * facts are stand-ins for hashes. `ContextFactsSpec` holds the derivation to real
  * boxes, and `ContractValidationSpec` spends a real box under the one vector
  * whose facts a transaction can have.
  */
class ContractVectorsSpec extends ErgoCorePropertyTest {

  import ContractVectors.{Vector, all => vectors, vesting => vestingSpends}

  private def shapeOf(v: Vector): ContractStatement.Shape = ContractStatement.shapeOf(v.rule).get

  private def moved(v: Vector, i: Int): Array[Byte] =
    ContractStatement.assemble(v.rule, shapeOf(v), v.facts.updated(i, v.facts(i) + 1).toArray)

  property("the vectors are there to be checked") {
    vectors.map(_.name) shouldBe
      Seq("vest-continue", "vest-continue-later", "vest-close", "no-facts", "whole-value",
        "signed-whole", "signed-register", "signed-or-late", "escrow-release", "escrow-release-arbiter",
        "escrow-refund", "escrow-refund-arbiter", "escrow-reclaim")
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
    val bare = ContractVectors.named("no-facts")
    ContextDescriptor.parse(bare.descriptor).map(_.facts) shouldBe Some(Seq(ContextFact.One))
    bare.facts shouldBe Seq(1L)
  }

  property("the smallest contract reads the box's value and output 0's") {
    val whole = ContractVectors.named("whole-value")
    ContextDescriptor.parse(whole.descriptor).map(_.facts) shouldBe Some(Seq(
      ContextFact.One,
      ContextFact.Value(BoxRef.Self),
      ContextFact.Value(BoxRef.Output(0))))
    whole.facts shouldBe Seq(1L, 1000000000L, 1000000000L)
  }

  property("the first column is the rule's presence, and the node writes it as one") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        ContextDescriptor.parse(v.descriptor).get.facts.head shouldBe ContextFact.One
        v.facts.head shouldBe 1L
      }
    }
  }

  property("the node reads of each rule the shape the compiler gave it") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        // One row of trace, which the compiler pads to a cube of eight.
        shapeOf(v) shouldBe ContractStatement.Shape(numVars = 3, numPublic = v.facts.length)
        ContextDescriptor.parse(v.descriptor).get.facts.length shouldBe v.facts.length
      }
    }
  }

  property("the commitment the node computes is the one the compiler locked the box with") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        ContractStatement.commitmentOf(v.rule, v.descriptor) shouldBe v.commitment
        ContractStatement.pins(v.commitment, v.rule, v.descriptor) shouldBe true
      }
    }
  }

  property("one box is opened down either path, at any height and value") {
    vestingSpends.map(_.commitment).distinct should have length 1
    vestingSpends.map(v => Base16.encode(v.rule)).distinct should have length 1
    vestingSpends.map(_.facts).distinct should have length 3
  }

  property("the statement the node assembles is the one the compiler proved") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        v.statement.length shouldBe v.rule.length + 8 * v.facts.length * 8
        Sha256(v.statement) shouldBe v.statementDigest
      }
    }
  }

  property("a fact that moves is another statement") {
    vectors.foreach { v =>
      v.facts.indices.foreach { i =>
        withClue(s"${v.name}, fact $i: ") {
          Sha256(moved(v, i)) should not be v.statementDigest
        }
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //                     Real proofs                       //
  ///////////////////////////////////////////////////////////

  /** The verifier, or a cancelled test saying what is missing. */
  private def verifier: NativePredicateVerifier = ContractVectors.nativeVerifier match {
    case Right(loaded) => loaded
    case Left(missing) => cancel(missing)
  }

  /** The verifier asked the way `ModulusInterpreter` asks it for a contract: the
    * statement is the node's own assembly, and the commitment it is checked
    * against is that assembly's digest. */
  private def opens(v: NativePredicateVerifier, statement: Array[Byte], proof: Array[Byte]): Boolean =
    v.verify(ModulusStatement.commitmentOf(statement), statement, proof)

  property("a compiler's proof verifies against the statement the node assembles") {
    val v = verifier
    vectors.foreach { vector =>
      withClue(s"${vector.name}: ") {
        opens(v, vector.statement, vector.proof) shouldBe true
      }
    }
  }

  property("and against no statement where one fact has moved, read by the rule or not") {
    val v = verifier
    vectors.foreach { vector =>
      vector.facts.indices.foreach { i =>
        withClue(s"${vector.name}, fact $i: ") {
          opens(v, moved(vector, i), vector.proof) shouldBe false
        }
      }
    }
  }

  property("and a proof made for one transaction does not open another") {
    val v = verifier
    for (made <- vestingSpends; other <- vestingSpends if made.name != other.name) {
      withClue(s"${made.name} replayed as ${other.name}: ") {
        opens(v, other.statement, made.proof) shouldBe false
      }
    }
  }
}
