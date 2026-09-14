package org.ergoplatform.modulus

import cats.syntax.either._  // needed for Scala 2.11: Either is not right-biased there
import io.circe.syntax._
import io.circe.{Decoder, Encoder, HCursor}
import org.ergoplatform.http.api.ApiCodecs
import org.ergoplatform.modifiers.mempool.ErgoTransaction
import org.ergoplatform.network.message.ModifiersSpec
import org.ergoplatform.modifiers.{BlockProofsTypeId, NetworkObjectTypeId, NonHeaderBlockSection}
import org.ergoplatform.serialization.ErgoSerializer
import org.ergoplatform.settings.Algos
import scorex.crypto.hash.Digest32
import scorex.util.{bytesToId, ModifierId}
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
  * The section is pruned with its height, not on its own: `pruneBlockDataAt`
  * enumerates `header.sectionIds`, which appends this section when the header
  * commits to one. There is no axis on which a node keeps a block's transactions
  * and drops only its proofs, and nothing needs one. See DIVERGENCE row 44.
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

object BlockProofs extends ApiCodecs {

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

  /**
    * Largest proofs section a block may carry, in bytes.
    *
    * A section travels as one modifier, so a section past `maxMessageSize` cannot
    * be sent to anyone: the block committing to it would be unrelayable and the
    * chain would stall on it. The cost model alone does not prevent that. A
    * proof costs `PredicateBaseCost` plus one unit per `BytesPerCostUnit` bytes,
    * which at the stock `maxBlockCost` allows about 3.8 MiB of proofs in a block,
    * comfortably past what a message holds. So the wire is the tighter bound and
    * it is the one stated here, rather than left implied by two numbers that were
    * calibrated for different reasons.
    */
  val MaxSectionSize: Int = ModifiersSpec.maxMessageSize

  /**
    * Every proof digest these transactions could be naming.
    *
    * A version 2 input's proof field '''is''' the 32 byte digest, so this finds every
    * one. It also admits any other 32 byte field, which only ever makes the set
    * larger: a caller uses this to decide what a transaction '''may''' refer to, and
    * being generous there costs a lookup while being strict would strand a spend.
    */
  def digestsNamedBy(txs: Seq[ErgoTransaction]): Seq[ModifierId] =
    txs
      .flatMap(_.inputs.map(_.spendingProof.proof))
      .filter(_.length == PredicateCommitment.Length)
      .map(bytesToId)
      .distinct

  /**
    * The proofs in `section` that no input of `txs` names.
    *
    * A block carrying these is asking every node to download and keep bytes that
    * justify nothing. Nothing else bounds the section: a version 2 spend pays for
    * the proof it names through its own cost, so a section holding only named
    * proofs is bounded by the block's cost limit, and one holding anything else
    * is not bounded at all.
    */
  def unreferenced(section: BlockProofs, txs: Seq[ErgoTransaction]): Seq[Array[Byte]] = {
    val named = digestsNamedBy(txs).toSet
    section.proofs.filterNot(p => named.contains(bytesToId(proofDigest(p))))
  }

  implicit val jsonEncoder: Encoder[BlockProofs] = Encoder.instance { section: BlockProofs =>
    Map(
      "headerId" -> Algos.encode(section.headerId).asJson,
      "proofs" -> section.proofs.map(Algos.encode).asJson,
      "digest" -> Algos.encode(section.digest).asJson,
      "size" -> section.size.asJson
    ).asJson
  }

  implicit val jsonDecoder: Decoder[BlockProofs] = Decoder.instance { c: HCursor =>
    for {
      headerId <- c.downField("headerId").as[ModifierId]
      proofs <- c.downField("proofs").as[Seq[Array[Byte]]]
      size <- c.downField("size").as[Option[Int]]
    } yield BlockProofs(headerId, proofs, size)
  }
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
