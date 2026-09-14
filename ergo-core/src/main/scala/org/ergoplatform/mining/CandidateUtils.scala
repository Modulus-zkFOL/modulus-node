package org.ergoplatform.mining

import org.ergoplatform.mining.AutolykosPowScheme.derivedHeaderFields
import org.ergoplatform.modifiers.history.{ADProofs, BlockTransactions}
import org.ergoplatform.modifiers.history.header.{Header, HeaderWithoutPow}
import org.ergoplatform.modulus.BlockProofs
import scorex.crypto.hash.Digest32

/**
  * Functions related to block candidate generation
  */
object CandidateUtils {
  /**
   * Derives header without pow from [[CandidateBlock]].
   */
  def deriveUnprovenHeader(candidate: CandidateBlock): HeaderWithoutPow = {
    val (parentId, height) = derivedHeaderFields(candidate.parentOpt)
    val transactionsRoot =
      BlockTransactions.transactionsRoot(candidate.transactions, candidate.version)
    val adProofsRoot = ADProofs.proofDigest(candidate.adProofBytes)
    val extensionRoot: Digest32 = candidate.extension.digest

    HeaderWithoutPow(
      candidate.version,
      parentId,
      adProofsRoot,
      candidate.stateRoot,
      transactionsRoot,
      candidate.timestamp,
      candidate.nBits,
      height,
      extensionRoot,
      candidate.votes,
      modulusHeaderBytes(candidate)
    )
  }

  /**
    * The Modulus header bytes for this candidate: a commitment to its proofs
    * section, or nothing at all when it carries no version 2 spends.
    *
    * This is the only place the commitment is derived, and every path to a block
    * message goes through here, because the commitment is inside the proof of work
    * preimage. A miner solving a message built without it would find a solution
    * against a different header than the one the block carries.
    */
  private def modulusHeaderBytes(candidate: CandidateBlock): Array[Byte] =
    if (candidate.blockProofs.isEmpty) {
      Array.emptyByteArray
    } else {
      // HeaderSerializer writes unparsedBytes only above InitialVersion, so at
      // version 1 the commitment would be silently dropped between the message a
      // miner solves and the header it ships. Refusing is the only safe answer:
      // there is no version 1 encoding for it to fall back to.
      require(candidate.version > Header.InitialVersion,
        s"a block at version ${candidate.version} cannot carry a proofs commitment")
      Header.modulusHeaderBytes(BlockProofs.digest(candidate.blockProofs))
    }
}
