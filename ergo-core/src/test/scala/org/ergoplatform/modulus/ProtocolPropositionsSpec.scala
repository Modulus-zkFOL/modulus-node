package org.ergoplatform.modulus

import org.ergoplatform.ErgoTreePredef
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import sigma.ast.ErgoTree
import sigma.crypto.CryptoConstants
import sigma.data.ProveDlog

/**
  * The ErgoScript allowlist.
  *
  * Rule `txNonPredicateProposition` says an input is locked by a zkFOL predicate, or
  * by one of the few propositions the protocol spends on its own behalf, and by nothing
  * else. These tests cover both halves: that the four protocol propositions are still
  * spendable, so the chain keeps producing blocks, and that ordinary ErgoScript is not.
  *
  * The reward script carries each miner's own key, so it is matched by shape rather than
  * by bytes. The shape is measured at construction, and the first group of tests pins
  * that measurement, because everything else rests on it being right.
  */
class ProtocolPropositionsSpec extends ErgoCorePropertyTest {

  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val monetary = chainSettings.monetary
  private val allowlist = ProtocolPropositions(chainSettings)

  private def rewardScriptFor(pk: ProveDlog) =
    ErgoTreePredef.rewardOutputScript(monetary.minerRewardDelay, pk)

  private val generator = CryptoConstants.dlogGroup.generator

  property("the miner key sits in one contiguous window, and it was measured not assumed") {
    val (reference, from, until) = ProtocolPropositions.rewardKeyWindowOf(monetary.minerRewardDelay)

    from should be >= 0
    until should be <= reference.length
    until should be > from

    // Two scripts differing only in their key agree everywhere outside the window.
    val other = rewardScriptFor(ProveDlog(CryptoConstants.dlogGroup.identity)).bytes
    other.length shouldBe reference.length
    reference.indices.filterNot(i => i >= from && i < until).foreach { i =>
      other(i) shouldBe reference(i)
    }
  }

  property("the allowlist admits the emission proposition") {
    allowlist.permits(monetary.emissionBoxProposition) shouldBe true
  }

  property("the allowlist admits the fee proposition") {
    allowlist.permits(monetary.feeProposition) shouldBe true
  }

  property("the allowlist admits the reemission proposition") {
    val reemission = chainSettings.reemission.reemissionRules.reemissionBoxProp(monetary)
    allowlist.permits(reemission) shouldBe true
  }

  property("the allowlist admits a reward script for any miner, not just one") {
    // The generator stands in for an arbitrary miner key; the point is that the
    // allowlist is not pinned to whichever key happened to build the reference.
    allowlist.permits(rewardScriptFor(ProveDlog(generator))) shouldBe true
    allowlist.permits(rewardScriptFor(ProveDlog(CryptoConstants.dlogGroup.identity))) shouldBe true
  }

  property("the allowlist admits the genesis founders proposition") {
    allowlist.permits(ErgoTreePredef.foundationScript(monetary)) shouldBe true
  }

  property("the allowlist refuses ordinary ErgoScript") {
    allowlist.permits(TrueTree) shouldBe false
  }

  property("the allowlist refuses a pay-to-public-key script, which is the common case") {
    allowlist.permits(ErgoTree.fromSigmaBoolean(ProveDlog(generator))) shouldBe false
  }

  property("the allowlist refuses a reward script with the wrong delay") {
    val wrongDelay = ErgoTreePredef.rewardOutputScript(monetary.minerRewardDelay + 1, ProveDlog(generator))
    allowlist.permits(wrongDelay) shouldBe false
  }

  property("a predicate proposition is not on the allowlist, it is admitted by the other branch") {
    // The rule is "predicate OR protocol proposition". The allowlist itself holds only
    // the second, so a predicate must not sneak in through it: that would mean the two
    // branches overlap and a malformed predicate could be admitted as protocol spend.
    val commitment = PredicateCommitment.fromBytes(Array.fill[Byte](PredicateCommitment.Length)(7)).get
    val proposition = PredicateProposition.toBytes(commitment, PredicateProposition.VersionInline)
    val tree = sigma.serialization.ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(proposition)
    allowlist.permits(tree) shouldBe false
    PredicateProposition.parseVersioned(proposition).isDefined shouldBe true
  }

  property("the allowlist is cached, and the cache returns the same list") {
    ProtocolPropositions(chainSettings) should be theSameInstanceAs allowlist
  }
}
