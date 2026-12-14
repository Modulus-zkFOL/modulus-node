package org.ergoplatform.modulus

import org.ergoplatform.utils.ErgoCorePropertyTest
import scorex.util.encode.Base16

import scala.io.Source

/**
  * The two languages agreeing on what a box is locked to.
  *
  * zkFOL writes a statement and computes the commitment it earns; this node reads that
  * statement and computes the commitment independently. If they ever disagree, a box
  * created by one is unspendable through the other, and no test inside either language
  * can catch it, because each is self-consistent.
  *
  * The vectors are real emissions rather than invented bytes, written by
  * `analysis/statement_vectors.exs` in the zkFOL repository. `hop-5-bare` and the two
  * claimed statements are the same three the zkFOL example
  * `Examples.EUair.statement_pins_the_claim` produces, so a change to the encoding
  * shows up as a failure here rather than as a chain that silently stops accepting
  * spends.
  */
class ModulusStatementVectorsSpec extends ErgoCorePropertyTest {

  private case class Vector(name: String, statement: Array[Byte], digest: Array[Byte])

  // Read with try/finally rather than scala.util.Using, which 2.12's standard
  // library does not have: it compiles here only because something transitive
  // happens to supply it, and this module cross-builds down to 2.11.
  private lazy val vectors: Seq[Vector] = {
    // Not Source.fromResource, which arrived in 2.12 and this module builds to 2.11
    val source = Source.fromInputStream(
      getClass.getResourceAsStream("/modulus/statement-vectors.txt"), "UTF-8")
    try {
      source.getLines().filter(_.trim.nonEmpty).map { line =>
        val Array(name, statement, digest) = line.trim.split(" ")
        Vector(name, Base16.decode(statement).get, Base16.decode(digest).get)
      }.toList
    } finally source.close()
  }

  property("the vectors are there to be checked") {
    vectors.map(_.name) should contain allOf ("hop-5-bare", "hop-5-claimed", "hop-16-claimed")
  }

  property("every statement earns the commitment zkFOL says it does") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        ModulusStatement.commitmentOf(v.statement).bytes shouldBe v.digest
        ModulusStatement.pins(ModulusStatement.commitmentOf(v.statement), v.statement) shouldBe true
      }
    }
  }

  property("every statement is a version 1 zkFOL statement") {
    vectors.foreach { v =>
      withClue(s"${v.name}: ") {
        new String(v.statement.take(4), "US-ASCII") shouldBe "ZKFS"
        v.statement(4) shouldBe 2.toByte
      }
    }
  }

  property("the claim is what parts two statements of one predicate") {
    val bare = vectors.find(_.name == "hop-5-bare").get
    val five = vectors.find(_.name == "hop-5-claimed").get
    val sixteen = vectors.find(_.name == "hop-16-claimed").get

    // Claimed, hop(5) and hop(16) are two statements and two boxes.
    five.statement should not equal sixteen.statement
    ModulusStatement.pins(ModulusStatement.commitmentOf(five.statement), sixteen.statement) shouldBe false

    // Unclaimed they would be one, which is why the claim is not optional. The bare
    // vector is here to be the counterexample rather than a spendable shape.
    bare.statement.length should be < five.statement.length
  }
}
