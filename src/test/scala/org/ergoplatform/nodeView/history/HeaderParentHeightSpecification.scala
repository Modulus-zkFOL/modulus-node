package org.ergoplatform.nodeView.history

import org.ergoplatform.modifiers.BlockSection
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.nodeView.state.StateType
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.validation.MalformedModifierError
import scorex.db.ByteArrayWrapper

/**
  * Rule `hdrTooOld`, and where it reads a parent's height from. `DIVERGENCE.md` row 78.
  *
  * The rule refuses a header whose parent is `keepVersions` or more below the best full
  * block: a fork the state can no longer roll back to. Upstream read the parent's
  * height from the height index. That index is written after the header itself, and
  * the rule is also asked about a header that has just arrived, from another thread
  * than the one that writes. A child judged between the two writes found its parent
  * and no height for it, failed the rule, and was marked invalid for as long as the
  * node keeps such marks. On a testnet rehearsal that took a mining node off the chain.
  *
  * The rule now reads the height from the parent header, which the validator holds.
  * These properties pin the three things that rests on: that a child is not refused in
  * that window, that the index and the header say the same height whenever both are
  * there, and that the rule still refuses what it is for, at the same boundary.
  */
class HeaderParentHeightSpecification extends ErgoCorePropertyTest {

  import org.ergoplatform.utils.HistoryTestHelpers._
  import org.ergoplatform.utils.generators.ChainGenerator._

  /** What `generateHistory` gives every history it builds. */
  private val KeepVersions = 200

  private def headersOnly(): ErgoHistory =
    generateHistory(verifyTransactions = false, StateType.Digest, PoPoWBootstrap = false, blocksToKeep = 0, epochLength = 1000)

  private def withBlocks(): ErgoHistory =
    generateHistory(verifyTransactions = true, StateType.Utxo, PoPoWBootstrap = false, blocksToKeep = -1)

  /** A header on top of `parent` that the history has not seen. */
  private def childOf(parent: Header, history: ErgoHistory): Header =
    genHeaderChain(1, Some(parent), history.difficultyCalculator, diffBitsOpt = None, useRealTs = false).headers.last

  property("a child is not refused while its parent is stored and the parent's height is not yet") {
    var history = headersOnly()
    history = applyHeaderChain(history, genHeaderChain(BlocksInChain, history, diffBitsOpt = None, useRealTs = false))
    val parent = childOf(history.bestHeaderOpt.get, history)
    val child = childOf(parent, history)

    // `HistoryStorage.insert` between its two writes: the header, and none of its indexes.
    history.historyStorage.insert(Array.empty[(ByteArrayWrapper, Array[Byte])], Array[BlockSection](parent)).get
    history.typedModifierById[Header](parent.id) shouldBe Some(parent)
    history.heightOf(parent.id) shouldBe None

    history.applicableTry(child) shouldBe 'success
  }

  property("a child of a header that was applied whole is not refused either") {
    var history = headersOnly()
    history = applyHeaderChain(history, genHeaderChain(BlocksInChain, history, diffBitsOpt = None, useRealTs = false))
    val parent = childOf(history.bestHeaderOpt.get, history)
    history = history.append(parent).get._1
    history.heightOf(parent.id) shouldBe Some(parent.height)

    history.applicableTry(childOf(parent, history)) shouldBe 'success
  }

  property("the height index of a stored header holds that header's own height") {
    var history = headersOnly()
    val common = genHeaderChain(BlocksInChain, history, diffBitsOpt = None, useRealTs = false)
    history = applyHeaderChain(history, common)
    // Two forks, so that headers on the best chain and off it are both asked about.
    val longer = genHeaderChain(BlocksInChain, history, diffBitsOpt = None, useRealTs = false).tail
    val shorter = genHeaderChain(BlocksInChain / 2, history, diffBitsOpt = None, useRealTs = false).tail
    history = applyHeaderChain(history, longer)
    history = applyHeaderChain(history, shorter)
    history.bestHeaderOpt.get shouldBe longer.headers.last

    (common.headers ++ longer.headers ++ shorter.headers).foreach { header =>
      history.heightOf(header.id) shouldBe Some(header.height)
    }
  }

  property("a header whose parent is keepVersions below the best full block is refused, and one block nearer is not") {
    var history = withBlocks()
    val chain = genChain(KeepVersions + 2, history)
    history = applyChain(history, chain)
    val top = history.fullBlockHeight
    top shouldBe KeepVersions + 2

    // The boundary is `top - parent.height < keepVersions`.
    val tooDeep = chain.find(_.header.height == top - KeepVersions).get.header
    val deepest = chain.find(_.header.height == top - KeepVersions + 1).get.header
    history.heightOf(tooDeep.id) shouldBe Some(tooDeep.height)

    val refused = history.applicableTry(childOf(tooDeep, history))
    refused shouldBe 'failure
    refused.failed.get shouldBe a[MalformedModifierError]
    refused.failed.get.getMessage should include("should not be older than current height minus")
    refused.failed.get.getMessage should include(tooDeep.height.toString)

    history.applicableTry(childOf(deepest, history)) shouldBe 'success
  }
}
