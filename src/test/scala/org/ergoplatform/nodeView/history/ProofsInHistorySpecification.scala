package org.ergoplatform.nodeView.history

import org.ergoplatform.modifiers.history.extension.ExtensionCandidate
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.modulus.BlockProofs
import org.ergoplatform.nodeView.state.StateType
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.scalatest.OptionValues._

/**
  * A block read back out of history still has its proofs.
  *
  * This is not a storage detail. `ErgoState.proofsOf` builds a block's resolver
  * from the section the block carries, so a block replayed without it has every
  * version 2 spend in it refused. That happens on a reorg and on every startup
  * state restore, which is a node disagreeing with itself about a block it has
  * already accepted.
  */
class ProofsInHistorySpecification extends ErgoCorePropertyTest {

  import org.ergoplatform.utils.HistoryTestHelpers._
  import org.ergoplatform.utils.generators.ChainGenerator._

  private val proofs = Seq(Array[Byte](1, 2, 3), Array.tabulate[Byte](700)(i => (i * 5).toByte))

  private def genHistory() =
    generateHistory(verifyTransactions = true, StateType.Utxo, PoPoWBootstrap = false, BlocksToKeep)

  private def blockWithProofs =
    nextBlock(None, Seq(validTx), ExtensionCandidate(Seq.empty),
      blockVersion = Header.HardeningVersion, blockProofs = proofs)

  private def validTx = {
    import org.ergoplatform.utils.generators.ErgoCoreTransactionGenerators._
    invalidErgoTransactionGen.sample.get
  }

  property("a block read back from history carries the proofs its header commits to") {
    val block = blockWithProofs
    block.header.hasProofs shouldBe true

    val history = applyBlock(genHistory(), block)
    val back = history.getFullBlock(block.header).value
    back.blockProofs.map(_.proofs.map(_.toSeq)) shouldBe Some(proofs.map(_.toSeq))
    // and the resolver a block builds for itself finds them
    proofs.foreach { p =>
      org.ergoplatform.nodeView.state.ErgoState.proofsOf(back)
        .resolve(BlockProofs.proofDigest(p)).map(_.toSeq) shouldBe Some(p.toSeq)
    }
  }

  property("a header that commits to a section it has not got is not a full block") {
    val block = blockWithProofs
    // everything but the proofs section
    var history = genHistory()
    history = history.append(block.header).get._1
    history = history.append(block.blockTransactions).get._1
    history = history.append(block.extension).get._1
    block.adProofs.foreach(p => history = history.append(p).get._1)

    history.getFullBlock(block.header) shouldBe None

    // and it becomes one the moment the section arrives
    history = history.append(block.blockProofs.get).get._1
    history.getFullBlock(block.header).value.blockProofs.map(_.id) shouldBe block.blockProofs.map(_.id)
  }

  property("a block with no proofs reads back exactly as before") {
    val block = nextBlock(None, Seq(validTx), ExtensionCandidate(Seq.empty))
    block.header.hasProofs shouldBe false
    val history = applyBlock(genHistory(), block)
    history.getFullBlock(block.header).value.blockProofs shouldBe None
  }
}
