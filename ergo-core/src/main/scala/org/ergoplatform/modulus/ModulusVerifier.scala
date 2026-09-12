package org.ergoplatform.modulus

/**
  * The [[PredicateVerifier]] this node runs.
  *
  * One verifier per process, chosen at startup, because every node on a network
  * must answer predicate spends identically: two nodes running different verifiers
  * disagree about which transactions are valid, which is a chain split.
  *
  * This is a deliberate shim for the devnet. The verifier is a live object rather
  * than a configuration value, so it cannot simply live in `ChainSettings`, and
  * threading it through the three interpreter construction sites would change
  * public signatures across `ergo-core` for no benefit while the only verifier is
  * a stub. When the Rust verifier lands in Phase 4 this should become ordinary
  * settings plumbing. Recorded in `DIVERGENCE.md`.
  *
  * Defaults to rejecting everything. A node that never installs a verifier refuses
  * every predicate spend rather than admitting one it cannot check.
  */
object ModulusVerifier {

  @volatile private var installed: PredicateVerifier = TestVectorPredicateVerifier.rejectAll

  /** Install the verifier for this process. Called once, during node startup. */
  def install(verifier: PredicateVerifier): Unit = synchronized {
    require(verifier != null, "predicate verifier must not be null")
    installed = verifier
  }

  /** The verifier in force. Rejects everything until [[install]] is called. */
  def active: PredicateVerifier = installed

  /** Restore the reject-everything default. For tests. */
  def reset(): Unit = synchronized {
    installed = TestVectorPredicateVerifier.rejectAll
  }
}
