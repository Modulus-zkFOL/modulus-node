package org.ergoplatform.modifiers.mempool

import scorex.core.network.ConnectedPeer
import scorex.util.{ModifierId, ScorexLogging}

/**
  * Wrapper for unconfirmed transaction and corresponding data
  *
  * @param transaction - unconfirmed transaction
  * @param lastCost - validation cost during last check
  * @param createdTime - when transaction entered the pool
  * @param lastCheckedTime - when last validity check was done
  * @param transactionBytes - transaction bytes, to avoid serializations when we send it over the wire
  * @param source - peer which delivered the transaction (None if transaction submitted via API)
  * @param proofs - zkFOL proofs this transaction's version 2 predicate spends refer
  *                 to by digest. Empty for every ordinary transaction, and for a
  *                 version 1 or 3 predicate spend, which carry their proof inside
  *                 the input. Held here because the proof arrives separately from
  *                 the transaction and must survive in the pool until a block is
  *                 built from it; see `org.ergoplatform.modulus.MempoolProof`.
  */
class UnconfirmedTransaction(val transaction: ErgoTransaction,
                             val lastCost: Option[Int],
                             val createdTime: Long,
                             val lastCheckedTime: Long,
                             val transactionBytes: Option[Array[Byte]],
                             val source: Option[ConnectedPeer],
                             val proofs: Seq[Array[Byte]] = Seq.empty)
  extends ScorexLogging {

  def id: ModifierId = transaction.id

  /**
    * Updates cost and last checked time of unconfirmed transaction
    */
  def withCost(cost: Int): UnconfirmedTransaction = {
    new UnconfirmedTransaction(
      transaction,
      lastCost = Some(cost),
      createdTime,
      lastCheckedTime = System.currentTimeMillis(),
      transactionBytes,
      source,
      proofs)
  }

  /** The same transaction, now holding the proofs its spends refer to. */
  def withProofs(newProofs: Seq[Array[Byte]]): UnconfirmedTransaction =
    new UnconfirmedTransaction(transaction, lastCost, createdTime, lastCheckedTime,
      transactionBytes, source, newProofs)

  override def equals(obj: Any): Boolean = obj match {
    case that: UnconfirmedTransaction => that.id == id
    case _ => false
  }

  override def hashCode(): Int = id.hashCode()
}

object UnconfirmedTransaction {

  def apply(tx: ErgoTransaction,
            source: Option[ConnectedPeer],
            proofs: Seq[Array[Byte]] = Seq.empty): UnconfirmedTransaction = {
    val now = System.currentTimeMillis()
    new UnconfirmedTransaction(tx, None, now, now, Some(tx.bytes), source, proofs)
  }

  def apply(tx: ErgoTransaction,
            txBytes: Array[Byte],
            source: Option[ConnectedPeer]): UnconfirmedTransaction = {
    val now = System.currentTimeMillis()
    new UnconfirmedTransaction(tx, None, now, now, Some(txBytes), source)
  }

}

