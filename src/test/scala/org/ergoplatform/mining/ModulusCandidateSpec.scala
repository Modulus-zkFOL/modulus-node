package org.ergoplatform.mining

import org.ergoplatform.modifiers.history.extension.ExtensionCandidate
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.modulus.BlockProofs
import org.ergoplatform.utils.ErgoTestHelpers
import org.ergoplatform.utils.generators.ErgoCoreTransactionGenerators.invalidErgoTransactionGen
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scorex.crypto.authds.{ADDigest, SerializedAdProof}

/**
  * What the miner solves and what the miner ships must be the same block.
  *
  * The proofs commitment lives in the header's `unparsedBytes`, which is inside the
  * proof of work preimage. The work message an external miner receives and the
  * header `completeBlock` assembles are built by two different call paths, and a
  * commitment present in one and absent from the other would mean a solution found
  * against a message no node can reproduce.
  */
class ModulusCandidateSpec extends AnyFlatSpec with Matchers with ErgoTestHelpers {

  import org.ergoplatform.utils.ErgoNodeTestConstants._
  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val ModulusBlockVersion: Byte = 4
  private val scheme = new DefaultFakePowScheme(32, 26)
  private val someTx = invalidErgoTransactionGen.sample.get
  private val proofs = Seq(Array[Byte](1, 2, 3), Array.tabulate[Byte](500)(i => i.toByte))

  private def candidate(blockProofs: Seq[Array[Byte]]): CandidateBlock =
    CandidateBlock(
      parentOpt = None,
      version = ModulusBlockVersion,
      nBits = settings.chainSettings.initialNBits,
      stateRoot = ADDigest @@ Array.fill(33)(0: Byte),
      adProofBytes = SerializedAdProof @@ Array.emptyByteArray,
      transactions = Seq(someTx),
      timestamp = 1234567890L,
      extension = ExtensionCandidate(Seq.empty),
      votes = Array(0: Byte, 0: Byte, 0: Byte),
      blockProofs = blockProofs)

  private def solutionFor(c: CandidateBlock) =
    scheme.proveCandidate(c, BigInt(1), 0, 1).get.header.powSolution

  it should "give an external miner the same message the assembled block hashes to" in {
    val c = candidate(proofs)
    val work = scheme.deriveExternalCandidate(c, defaultMinerPk).msg
    val block = CandidateGenerator.completeBlock(c, solutionFor(c))
    work.toSeq shouldBe scheme.msgByHeader(block.header).toSeq
  }

  it should "still agree when the block carries no proofs" in {
    val c = candidate(Seq.empty)
    val work = scheme.deriveExternalCandidate(c, defaultMinerPk).msg
    val block = CandidateGenerator.completeBlock(c, solutionFor(c))
    work.toSeq shouldBe scheme.msgByHeader(block.header).toSeq
    block.header.unparsedBytes.toSeq shouldBe Seq.empty
  }

  it should "assemble a block whose header commits to the section it carries" in {
    val block = CandidateGenerator.completeBlock(candidate(proofs), solutionFor(candidate(proofs)))
    block.header.proofsRootOpt.map(_.toSeq) shouldBe Some(BlockProofs.digest(proofs).toSeq)
    block.blockProofs.map(_.id) shouldBe block.header.sectionIds.toMap.get(BlockProofs.modifierTypeId)
  }

  it should "apply the proofs section rather than only committing to it" in {
    // A UTXO miner sends `mandatoryBlockSections` to its own node view. Leaving the
    // proofs out of that set stalls the miner on its own block.
    val block = CandidateGenerator.completeBlock(candidate(proofs), solutionFor(candidate(proofs)))
    block.mandatoryBlockSections.map(_.id) should contain(block.blockProofs.get.id)
    block.blockSections.count(_.id == block.blockProofs.get.id) shouldBe 1
  }

  it should "refuse to build a work message for a version that cannot carry the commitment" in {
    an[IllegalArgumentException] should be thrownBy
      scheme.deriveExternalCandidate(candidate(proofs).copy(version = Header.InitialVersion), defaultMinerPk)
  }
}
