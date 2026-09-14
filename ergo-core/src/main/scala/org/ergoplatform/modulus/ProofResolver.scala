package org.ergoplatform.modulus

import org.ergoplatform.settings.Algos

/**
  * Turns the proof reference carried by an input into the proof bytes.
  *
  * A version 2 Modulus proposition puts only a 32 byte digest in the input's
  * spending proof field and keeps the proof itself in the block's
  * [[BlockProofs]] section, so validation needs a way back from the one to the
  * other. Which resolver is in force depends on where validation is happening:
  * a block supplies its own section, while the mempool has not seen a block yet
  * and resolves from what the submitter provided.
  *
  * Resolution is a lookup, not a verification. A resolver returning bytes claims
  * only that they hash to the digest asked for; whether they prove anything is
  * the [[PredicateVerifier]]'s question.
  */
trait ProofResolver {

  /** The proof with this digest, or `None` if this resolver does not hold it. */
  def resolve(proofDigest: Array[Byte]): Option[Array[Byte]]
}

object ProofResolver {

  /** Builds a resolver from a function. Written out rather than relying on a
    * lambda converting to the trait, because ergo-core cross-builds to Scala
    * 2.11, which has no SAM conversion. One place to say that instead of four. */
  private def of(lookup: Array[Byte] => Option[Array[Byte]]): ProofResolver =
    new ProofResolver {
      def resolve(proofDigest: Array[Byte]): Option[Array[Byte]] = lookup(proofDigest)
    }

  /** Resolves nothing. The safe default: an unresolvable proof is refused. */
  val empty: ProofResolver = of(_ => None)

  /** Resolves from one block's proofs section. */
  def fromBlockProofs(section: BlockProofs): ProofResolver =
    of(section.proofFor)

  /** Resolves from a set of loose proofs, indexing them by digest.
    *
    * Used by the mempool, which holds proofs submitted with transactions before
    * any block has been built from them. */
  def fromProofs(proofs: Iterable[Array[Byte]]): ProofResolver = {
    val byDigest: Map[Seq[Byte], Array[Byte]] =
      proofs.map(p => (Algos.hash(p).toSeq, p)).toMap
    of(proofDigest => byDigest.get(proofDigest.toSeq))
  }

  /** Tries each resolver in turn. */
  def firstOf(resolvers: ProofResolver*): ProofResolver =
    of { proofDigest =>
      resolvers.foldLeft(Option.empty[Array[Byte]]) { (found, r) =>
        found.orElse(r.resolve(proofDigest))
      }
    }
}
