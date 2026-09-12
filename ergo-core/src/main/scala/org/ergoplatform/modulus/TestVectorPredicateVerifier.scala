package org.ergoplatform.modulus

/**
  * A [[PredicateVerifier]] that accepts exactly the triples it was given and
  * rejects everything else.
  *
  * It exists so the chain surgery in Phase 3 can be built and tested before the
  * Rust zkFOL verifier is wired in behind the same interface. It is a stand in
  * for a verifier, not a weakened one: it proves nothing and must never run on a
  * network that is meant to hold value.
  *
  * Comparison is over all three components, so a proof valid for one commitment
  * or one set of public inputs is rejected against any other.
  */
final class TestVectorPredicateVerifier(
    private val accepted: Set[(Seq[Byte], Seq[Byte], Seq[Byte])]) extends PredicateVerifier {

  override def verify(commitment: PredicateCommitment,
                      publicInputs: Array[Byte],
                      proof: Array[Byte]): Boolean =
    commitment != null && publicInputs != null && proof != null &&
      accepted.contains((commitment.bytes.toSeq, publicInputs.toSeq, proof.toSeq))

  /** Number of accepted triples, for tests and logging. */
  def size: Int = accepted.size
}

object TestVectorPredicateVerifier {

  /** Build a verifier accepting exactly these (commitment, publicInputs, proof) triples. */
  def apply(vectors: (PredicateCommitment, Array[Byte], Array[Byte])*): TestVectorPredicateVerifier =
    new TestVectorPredicateVerifier(
      vectors.map { case (c, pi, p) => (c.bytes.toSeq, pi.toSeq, p.toSeq) }.toSet)

  /** A verifier that rejects everything. */
  val rejectAll: TestVectorPredicateVerifier = apply()
}
