package org.ergoplatform.modulus

import org.ergoplatform.settings.ChainSettings

import scala.collection.concurrent.TrieMap

/**
  * The [[PredicateVerifier]]s this process can run, and which one a chain asks for.
  *
  * Which verifier answers a predicate spend is consensus, not configuration: two
  * nodes running verifiers that disagree on one triple disagree about which
  * transactions are valid, which is a chain split. So the chain names the verifier
  * it expects, by [[PredicateVerifier.id]], in `ChainSettings.predicateVerifierId`,
  * and a node hands out a verifier only when its own registration matches.
  *
  * Every other outcome is [[TestVectorPredicateVerifier.rejectAll]]: a node that
  * registered nothing, registered something else, or joins a chain that names no
  * verifier at all refuses every predicate spend. Refusing is visible and
  * recoverable; admitting a spend the rest of the network refuses is neither.
  */
object ModulusVerifier {

  /**
    * The id a chain may name to accept whatever this node registered.
    *
    * For a devnet, where the verifier is a stub whose id is a digest of a vectors
    * file that the operator generates per run. It gives up the guarantee this
    * object exists to provide and must never appear in the settings of a network
    * meant to hold value.
    */
  val Unchecked: String = "unchecked"

  private val registered = TrieMap.empty[String, PredicateVerifier]

  /**
    * Offer a verifier this node is able to run. Idempotent by id; registering a
    * second, different verifier under one id is a programming error.
    */
  def register(verifier: PredicateVerifier): Unit = {
    require(verifier != null, "predicate verifier must not be null")
    registered.putIfAbsent(verifier.id, verifier).foreach { existing =>
      require(existing eq verifier, s"a different verifier is already registered as ${verifier.id}")
    }
  }

  /** The verifier `chain` asks for, or one that refuses everything. */
  def forChain(chain: ChainSettings): PredicateVerifier =
    chain.predicateVerifierId match {
      case Some(Unchecked) if registered.size == 1 => registered.values.head
      case Some(id)                                => registered.getOrElse(id, TestVectorPredicateVerifier.rejectAll)
      case _                                       => TestVectorPredicateVerifier.rejectAll
    }

  /** Ids this node has registered, for startup logging and the node info API. */
  def available: Set[String] = registered.keySet.toSet

  /** Forget every registration. For tests. */
  def clear(): Unit = registered.clear()
}
