package org.ergoplatform.modulus

import scorex.crypto.hash.Sha256

/**
  * The statement a predicate spend claims, and the digest that binds a box to it.
  *
  * A Modulus box is locked by 32 bytes, and everything else about a spend is supplied
  * by whoever spends it: the proof, and the statement the proof is against. So the 32
  * bytes have to pin the statement whole, or the spender picks what was proved.
  *
  * That is not hypothetical. zkFOL emits a spec that is a function of the predicate and
  * a declared trace length, which is what stops the spender choosing the circuit. It
  * does not stop them choosing the claim: `hop(5)` and `hop(16)` emit byte-identical
  * specs and differ only in a committed cell, so a box pinning the spec alone is opened
  * by either. The claim lifts that cell into a public column, and the statement bytes
  * carry the spec and the public columns together, which is why this hashes all of it
  * rather than the spec.
  *
  * The encoding is zkFOL's `Zkfol.Uair.Wire`, and the node does not parse it. It reads
  * the bytes out of the context extension, checks their digest against the box, and
  * hands them to the verifier. Parsing is the verifier's business; agreeing on what was
  * claimed is the node's, and a digest settles that without a decoder on the consensus
  * path.
  *
  * '''SHA-256, where Ergo would use Blake2b256.''' The digest has to be computable by
  * whatever produced the statement, and zkFOL runs on the BEAM, whose crypto offers
  * Blake2b-512 but not Blake2b256, a distinct parameterisation rather than a truncation
  * of it. A commitment only one side can compute is worse than a consistent one, and
  * nothing of Ergo's own structure is hashed here: the commitment is opaque to
  * everything in the node except this comparison.
  */
object ModulusStatement {

  /** The commitment these statement bytes earn: what a box locking them must carry. */
  def commitmentOf(statement: Array[Byte]): PredicateCommitment =
    PredicateCommitment.fromBytes(Sha256(statement)).get

  /**
    * Whether `commitment` is a commitment to `statement`.
    *
    * Total: `null` and empty statements are answered `false` rather than thrown at,
    * because both are things a spend can offer and neither is a broken node.
    */
  def pins(commitment: PredicateCommitment, statement: Array[Byte]): Boolean =
    commitment != null && statement != null &&
      java.util.Arrays.equals(commitment.bytes, Sha256(statement))
}
