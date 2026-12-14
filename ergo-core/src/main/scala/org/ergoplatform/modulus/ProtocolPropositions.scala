package org.ergoplatform.modulus

import org.ergoplatform.ErgoTreePredef
import org.ergoplatform.settings.ChainSettings
import sigma.ast.ErgoTree
import sigma.crypto.CryptoConstants
import sigma.data.ProveDlog

/**
  * The propositions the protocol spends on its own behalf, which are the only
  * ErgoScript a Modulus input may carry.
  *
  * Every other input must be locked by a [[PredicateCommitment]], or from the
  * height a chain reads contracts from by a bare public key
  * ([[PublicKeyProposition]], which is a key and no script). That is the whole
  * of rule `txNonPredicateProposition`: one language for anything a user writes, and
  * a short fixed list for the four boxes the chain cannot yet express as predicates.
  *
  * '''Why the list is not empty.''' Emission, reemission, the fee box and the miner's
  * reward are created by the protocol itself, and each of them reduces to "this key
  * signed". zkFOL has no signature relation, so none of the four can be written as a
  * predicate today. The emission box in particular is spent in every block, so
  * refusing it stops block production at height one. When a signature relation lands,
  * the four are converted and this class is deleted.
  *
  * '''Three are fixed bytes, one is not.''' Emission, reemission and fee propositions
  * are constants of the chain settings and are compared whole. The miner's reward
  * script is `rewardOutputScript(delay, pk)` and carries each miner's own key, so
  * there is no single byte string to compare against.
  *
  * '''How the reward script is matched.''' Not by `ErgoTree.template`, which lives in
  * the optional indexer, throws on trees it cannot parse, and has no business on the
  * consensus path. Instead the shape is learned at construction: the same script is
  * built twice with two different keys, the bytes are diffed, and the positions that
  * differ are the key. A candidate matches when it has the same length and agrees with
  * the reference everywhere outside that window. So the check is byte equality against
  * a function the node already calls, with one hole whose position was measured rather
  * than assumed, and no parsing of attacker-supplied bytes.
  *
  * '''Fail closed.''' Anything that is neither a predicate nor on this list is refused.
  */
final class ProtocolPropositions private(private val exact: Set[Seq[Byte]],
                                         private val rewardReference: Array[Byte],
                                         private val rewardKeyFrom: Int,
                                         private val rewardKeyUntil: Int) {

  /** Whether this proposition is one the protocol spends on its own behalf. */
  def permits(tree: ErgoTree): Boolean = {
    val bytes = tree.bytes
    exact.contains(bytes.toSeq) || matchesRewardScript(bytes)
  }

  /**
    * Whether `bytes` is `rewardOutputScript(delay, pk)` for some key.
    *
    * Total: reads only within `bytes` after the length check, and never parses.
    */
  private def matchesRewardScript(bytes: Array[Byte]): Boolean =
    bytes.length == rewardReference.length && {
      var i = 0
      var same = true
      while (i < bytes.length && same) {
        if (i < rewardKeyFrom || i >= rewardKeyUntil) same = bytes(i) == rewardReference(i)
        i += 1
      }
      same
    }

  /** The window, for the test suite and for anyone checking the shape was measured right. */
  private[modulus] def rewardKeyWindow: (Int, Int) = (rewardKeyFrom, rewardKeyUntil)
}

object ProtocolPropositions {

  /**
    * Build the list for a chain.
    *
    * Throws if the reward script does not have the shape this relies on, which is the
    * behaviour we want: a node that cannot measure the window must not start rather
    * than guess at it and admit the wrong thing.
    */
  /**
    * The list for a chain, built once.
    *
    * `verifyInput` asks for this on every input of every transaction, and building it
    * costs two `ErgoTree` constructions, so it is cached. A node has one `ChainSettings`
    * for its lifetime; the cache holds the last one rather than growing, because a second
    * distinct settings object only ever shows up in tests.
    */
  def apply(chainSettings: ChainSettings): ProtocolPropositions = {
    val cached = last
    if (cached != null && (cached._1 eq chainSettings)) cached._2
    else {
      val built = build(chainSettings)
      last = (chainSettings, built)
      built
    }
  }

  @volatile private var last: (ChainSettings, ProtocolPropositions) = _

  private def build(chainSettings: ChainSettings): ProtocolPropositions = {
    val monetary = chainSettings.monetary

    val exact: Set[Seq[Byte]] = Set(
      monetary.emissionBoxProposition.bytes.toSeq,
      monetary.feePropositionBytes.toSeq,
      chainSettings.reemission.reemissionRules.reemissionBoxProp(monetary).bytes.toSeq,
      // The genesis founders box, created by ErgoState.genesisFoundersBox. Left out of
      // the first draft of this list and caught by DigestStateSpecification: without it
      // the founders box is unspendable from genesis.
      ErgoTreePredef.foundationScript(monetary).bytes.toSeq
    )

    val (reference, from, until) = rewardKeyWindowOf(monetary.minerRewardDelay)
    new ProtocolPropositions(exact, reference, from, until)
  }

  /**
    * Measure where the miner's key sits inside `rewardOutputScript`, by building it
    * twice with two keys and diffing.
    *
    * The two keys are the group generator and the group identity, both of which the
    * node already uses in `AutolykosSolution`. They only have to be distinct.
    */
  private[modulus] def rewardKeyWindowOf(delay: Int): (Array[Byte], Int, Int) = {
    val group = CryptoConstants.dlogGroup
    val first = ErgoTreePredef.rewardOutputScript(delay, ProveDlog(group.generator)).bytes
    val second = ErgoTreePredef.rewardOutputScript(delay, ProveDlog(group.identity)).bytes

    require(first.length == second.length,
      s"reward script length depends on the key: ${first.length} against ${second.length}")

    val differing = first.indices.filter(i => first(i) != second(i))

    require(differing.nonEmpty,
      "reward script does not depend on the key, so the allowlist would admit any key's script")

    val from = differing.head
    val until = differing.last + 1

    require(until - from == differing.length,
      s"the key does not sit in one contiguous run: ${differing.length} bytes spread over ${until - from}")

    (first, from, until)
  }
}
