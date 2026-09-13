package org.ergoplatform.modulus

import org.ergoplatform.modifiers.{BlockProofsTypeId, NetworkObjectTypeId, NonHeaderBlockSection}
import org.ergoplatform.serialization.ErgoSerializer
import org.ergoplatform.settings.Algos
import scorex.crypto.hash.Digest32
import scorex.util.ModifierId
import scorex.util.serialization.{Reader, Writer}

/**
  * The zkFOL proofs of one block, carried beside its transactions rather than
  * inside them.
  *
  * Ergo sizes a block by its transactions section alone:
  * `ErgoStateContext.appendFullBlock` checks
  * `fb.blockTransactions.size <= maxBlockSize` and nothing wider. `ADProofs` and
  * `Extension` are separate sections with their own bounds. So a proof placed
  * here does not compete with transactions for the 512 KiB budget, which is the
  * entire reason this section exists: measured zkFOL proofs run from 40 KiB for a
  * 64 row trace to 100 KiB at 1024 rows, and a handful of them would otherwise
  * fill a block on their own.
  *
  * A transaction refers to its proof by `Blake2b256` digest, so this section is
  * content addressed and order independent: a spend names the proof it needs and
  * does not care where in the section it sits.
  *
  * Like `ADProofs`, this section is prunable. A node that has already validated a
  * block does not need to keep the proofs that justified it.
  */
case class BlockProofs(headerId: ModifierId,
                       proofs: Seq[Array[Byte]],
                       override val sizeOpt: Option[Int] = None) extends NonHeaderBlockSection {

  override val modifierTypeId: NetworkObjectTypeId.Value = BlockProofs.modifierTypeId

  override def digest: Digest32 = BlockProofs.digest(proofs)

  override type M = BlockProofs

  override def serializer: ErgoSerializer[BlockProofs] = BlockProofsSerializer

  /** The proof with this digest, if this section carries it. */
  def proofFor(proofDigest: Array[Byte]): Option[Array[Byte]] =
    proofs.find(p => java.util.Arrays.equals(Algos.hash(p), proofDigest))

  override def toString: String =
    s"BlockProofs(headerId: $headerId, ${proofs.size} proofs, ${proofs.map(_.length).sum} bytes)"
}

object BlockProofs {

  /** Section type id for the wire. Ergo uses 101 header, 102 transactions,
    * 104 AD proofs, 108 extension; 110 is free and is Modulus's. */
  val modifierTypeId: NetworkObjectTypeId.Value = BlockProofsTypeId.value

  /** Digest of a single proof, which is how a transaction names it. */
  def proofDigest(proof: Array[Byte]): Digest32 = Algos.hash(proof)

  /** Digest of the whole section, committing to every proof and their order.
    *
    * Order is committed even though lookup is by digest, so that two nodes
    * holding the same proofs in different orders produce different section ids
    * and the disagreement surfaces rather than hiding. */
  def digest(proofs: Seq[Array[Byte]]): Digest32 =
    Algos.hash(proofs.map(proofDigest).foldLeft(Array.emptyByteArray)(_ ++ _))

  /** An empty section, for a block with no predicate spends. */
  def empty(headerId: ModifierId): BlockProofs = BlockProofs(headerId, Seq.empty)
}

object BlockProofsSerializer extends ErgoSerializer[BlockProofs] {

  /** Guards a hostile length prefix on parse. A block may not carry more proofs
    * than it could have spends. */
  val MaxProofsPerBlock: Int = 4096

  /** Per proof ceiling. Generous against measured sizes (40 KiB to 260 KiB) while
    * still bounding a single allocation. */
  val MaxProofBytes: Int = 4 * 1024 * 1024

  override def serialize(obj: BlockProofs, w: Writer): Unit = {
    w.putBytes(scorex.util.idToBytes(obj.headerId))
    w.putUInt(obj.proofs.size.toLong)
    obj.proofs.foreach { p =>
      w.putUInt(p.length.toLong)
      w.putBytes(p)
    }
  }

  override def parse(r: Reader): BlockProofs = {
    val startPosition = r.position
    val headerId = scorex.util.bytesToId(r.getBytes(32))

    val count = r.getUInt().toInt
    require(count >= 0 && count <= MaxProofsPerBlock,
      s"BlockProofs declares $count proofs, limit is $MaxProofsPerBlock")

    val proofs = (0 until count).map { _ =>
      val len = r.getUInt().toInt
      require(len >= 0 && len <= MaxProofBytes,
        s"BlockProofs declares a $len byte proof, limit is $MaxProofBytes")
      r.getBytes(len)
    }

    BlockProofs(headerId, proofs, Some(r.position - startPosition))
  }
}
