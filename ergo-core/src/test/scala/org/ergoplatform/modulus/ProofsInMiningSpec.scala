package org.ergoplatform.modulus

import org.ergoplatform.mining.{CandidateBlock, CandidateUtils, DefaultFakePowScheme}
import org.ergoplatform.modifiers.ErgoFullBlock
import org.ergoplatform.modifiers.history.extension.ExtensionCandidate
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.utils.generators.ErgoCoreTransactionGenerators.invalidErgoTransactionGen
import org.scalacheck.Gen
import scorex.crypto.authds.{ADDigest, SerializedAdProof}

/**
  * The miner's half of the referenced format.
  *
  * A block's proofs section is committed to inside the proof of work preimage, so
  * every path that builds a message a miner solves has to agree on it with the
  * path that assembles the block. These properties pin that agreement, and the
  * two ways it used to be broken: a preimage built without the commitment, and a
  * section a miner commits to but never applies.
  */
class ProofsInMiningSpec extends ErgoCorePropertyTest {

  private val ModulusBlockVersion: Byte = 4
  private val scheme = new DefaultFakePowScheme(32, 26)

  private val proofsGen: Gen[Seq[Array[Byte]]] =
    Gen.choose(1, 4).flatMap(n =>
      Gen.listOfN(n, Gen.choose(1, 300).map(len => Array.tabulate[Byte](len)(i => (i + len).toByte))))

  // A block section refuses to hold no transactions at all, so every candidate
  // carries one. Its content is irrelevant here: nothing below validates it.
  private val someTx = invalidErgoTransactionGen.sample.get

  private def candidate(proofs: Seq[Array[Byte]], version: Byte = ModulusBlockVersion): CandidateBlock =
    CandidateBlock(
      parentOpt = None,
      version = version,
      nBits = 16842752L,
      stateRoot = ADDigest @@ Array.fill(33)(0: Byte),
      adProofBytes = SerializedAdProof @@ Array.emptyByteArray,
      transactions = Seq(someTx),
      timestamp = 1234567890L,
      extension = ExtensionCandidate(Seq.empty),
      votes = Array(0: Byte, 0: Byte, 0: Byte),
      blockProofs = proofs)

  ///////////////////////////////////////////////////////////
  //          The commitment is inside the preimage        //
  ///////////////////////////////////////////////////////////

  property("an unproven header commits to the candidate's proofs") {
    forAll(proofsGen) { proofs =>
      val h = CandidateUtils.deriveUnprovenHeader(candidate(proofs))
      Header.proofsRootOf(h.unparsedBytes).map(_.toSeq) shouldBe Some(BlockProofs.digest(proofs).toSeq)
    }
  }

  property("a candidate with no proofs derives exactly what Ergo would") {
    CandidateUtils.deriveUnprovenHeader(candidate(Seq.empty)).unparsedBytes.toSeq shouldBe Seq.empty
  }

  property("changing a proof changes the message a miner has to solve") {
    forAll(proofsGen) { proofs =>
      val other = proofs.map(p => p.map(b => (b + 1).toByte))
      scheme.msgByHeader(CandidateUtils.deriveUnprovenHeader(candidate(proofs))).toSeq should
        not be scheme.msgByHeader(CandidateUtils.deriveUnprovenHeader(candidate(other))).toSeq
    }
  }

  property("a block version that cannot carry the commitment is refused, not silently stripped") {
    // HeaderSerializer writes unparsedBytes only above InitialVersion. Dropping the
    // commitment here would mean solving one message and shipping another.
    forAll(proofsGen) { proofs =>
      an[IllegalArgumentException] should be thrownBy
        CandidateUtils.deriveUnprovenHeader(candidate(proofs, Header.InitialVersion))
    }
  }

  property("version 1 with no proofs is unaffected") {
    CandidateUtils.deriveUnprovenHeader(candidate(Seq.empty, Header.InitialVersion))
      .unparsedBytes.toSeq shouldBe Seq.empty
  }

  ///////////////////////////////////////////////////////////
  //     A solved block carries what its header names      //
  ///////////////////////////////////////////////////////////

  property("proving a candidate attaches the section its header commits to") {
    forAll(proofsGen) { proofs =>
      val block = scheme.proveCandidate(candidate(proofs), BigInt(1), 0, 1).get
      block.header.proofsRootOpt.map(_.toSeq) shouldBe Some(BlockProofs.digest(proofs).toSeq)
      block.blockProofs.map(_.proofs.map(_.toSeq)) shouldBe Some(proofs.map(_.toSeq))
      // the section is the one the header schedules for download, by id
      block.header.sectionIds.toMap.get(BlockProofs.modifierTypeId) shouldBe
        block.blockProofs.map(_.id)
    }
  }

  property("proving a candidate with no proofs attaches no section") {
    val block = scheme.proveCandidate(candidate(Seq.empty), BigInt(1), 0, 1).get
    block.blockProofs shouldBe None
    block.header.hasProofs shouldBe false
  }

  ///////////////////////////////////////////////////////////
  //        A miner applies the section it commits to      //
  ///////////////////////////////////////////////////////////

  property("the proofs section is mandatory, and listed once") {
    forAll(proofsGen) { proofs =>
      val block = scheme.proveCandidate(candidate(proofs), BigInt(1), 0, 1).get
      // A UTXO miner applies only the mandatory sections. Leaving the proofs out
      // would have it commit to a section it never inserts and cannot serve.
      block.mandatoryBlockSections.map(_.id) should contain(block.blockProofs.get.id)
      block.blockSections.count(_.id == block.blockProofs.get.id) shouldBe 1
    }
  }

  property("a block's JSON keeps the proofs its header commits to") {
    import io.circe.syntax._
    forAll(proofsGen) { proofs =>
      val block = scheme.proveCandidate(candidate(proofs), BigInt(1), 0, 1).get
      val back = block.asJson.as[ErgoFullBlock].toOption.get
      back.blockProofs.map(_.proofs.map(_.toSeq)) shouldBe Some(proofs.map(_.toSeq))
      back.blockProofs.map(_.id) shouldBe block.blockProofs.map(_.id)
    }
  }

  property("a block with no proofs carries no proofs field, as Ergo's does not") {
    import io.circe.syntax._
    val block = scheme.proveCandidate(candidate(Seq.empty), BigInt(1), 0, 1).get
    block.asJson.hcursor.downField("blockProofs").focus.exists(_.isNull) shouldBe true
    block.asJson.as[ErgoFullBlock].toOption.get.blockProofs shouldBe None
  }

  property("a block with no proofs has the sections Ergo's would") {
    val block: ErgoFullBlock = scheme.proveCandidate(candidate(Seq.empty), BigInt(1), 0, 1).get
    block.mandatoryBlockSections.map(_.modifierTypeId).toSet shouldBe
      Set(block.blockTransactions.modifierTypeId, block.extension.modifierTypeId)
  }
}
