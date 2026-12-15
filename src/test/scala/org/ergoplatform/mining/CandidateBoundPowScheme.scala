package org.ergoplatform.mining

import java.util.concurrent.ConcurrentLinkedQueue

import org.ergoplatform.mining.CandidateBoundPowScheme.Search
import org.ergoplatform.modifiers.ErgoFullBlock
import org.ergoplatform.modifiers.history.header.{Header, HeaderWithoutPow}
import scorex.crypto.authds.ADDigest
import scorex.crypto.hash.Digest32

import scala.collection.JavaConverters.collectionAsScalaIterableConverter
import scala.util.Try

/**
  * Proof of work for tests of the miner.
  *
  * The fake scheme that the test settings name accepts any solution for any block, so it
  * cannot show what the miner does with a solution that has gone stale. Here a solution
  * fits only the candidate it was found for, as with the real scheme, and a test decides
  * whether a search finds one and how long a search takes.
  */
class CandidateBoundPowScheme(k: Int, n: Int) extends DefaultFakePowScheme(k, n) {

  /** Whether a search returns a solution. A test turns it off to keep a miner searching. */
  @volatile var finds: Boolean = true

  /** How long one search takes, so that a miner which finds nothing does not spin a core. */
  @volatile var searchMillis: Long = 0L

  private val searchLog = new ConcurrentLinkedQueue[Search]()

  /** Every search made so far, oldest first. */
  def searches: Vector[Search] = searchLog.asScala.toVector

  /** The only nonce that solves the block with this header. */
  private def nonceFor(header: HeaderWithoutPow): Array[Byte] = msgByHeader(header).take(8)

  override def validate(header: Header): Try[Unit] = Try {
    require(
      java.util.Arrays.equals(header.powSolution.n, nonceFor(header)),
      "Solution was found for another block"
    )
  }

  override def prove(parentOpt: Option[Header],
                     version: Header.Version,
                     nBits: Long,
                     stateRoot: ADDigest,
                     adProofsRoot: Digest32,
                     transactionsRoot: Digest32,
                     timestamp: Header.Timestamp,
                     extensionHash: Digest32,
                     votes: Array[Byte],
                     sk: PrivateKey,
                     minNonce: Long,
                     maxNonce: Long,
                     unparsedBytes: Array[Byte]): Option[Header] = {
    val (parentId, height) = AutolykosPowScheme.derivedHeaderFields(parentOpt)
    val header = HeaderWithoutPow(version, parentId, adProofsRoot, stateRoot, transactionsRoot,
      timestamp, nBits, height, extensionHash, votes, unparsedBytes)
    // `w` and `d` as a version 1 header needs them: a distance of zero is not one a
    // header's two ids, the node's and the script context's, agree on
    val solution = AutolykosSolution(
      genPk(sk),
      AutolykosSolution.wForV2,
      nonceFor(header),
      q / (height + 10)
    )
    Some(header.toHeader(solution))
  }

  override def proveCandidate(candidateBlock: CandidateBlock,
                              sk: PrivateKey,
                              minNonce: Long,
                              maxNonce: Long): Option[ErgoFullBlock] = {
    searchLog.add(Search(candidateBlock.timestamp, minNonce, maxNonce))
    if (searchMillis > 0) Thread.sleep(searchMillis)
    if (finds) super.proveCandidate(candidateBlock, sk, minNonce, maxNonce) else None
  }

}

object CandidateBoundPowScheme {

  /** One call of `proveCandidate`: which candidate it searched, and which nonces. */
  case class Search(timestamp: Header.Timestamp, minNonce: Long, maxNonce: Long)

}
