package org.ergoplatform.modifiers

import cats.syntax.either._
import sigmastate.utils.Helpers._
import io.circe.syntax._
import io.circe.{Decoder, Encoder, HCursor, Json}
import org.ergoplatform.http.api.ApiCodecs
import org.ergoplatform.modifiers.history.extension.Extension
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.modifiers.history.{ADProofs, BlockTransactions}
import org.ergoplatform.modifiers.mempool.ErgoTransaction
import org.ergoplatform.serialization.ErgoSerializer
import scorex.util.ModifierId

case class ErgoFullBlock(header: Header,
                         blockTransactions: BlockTransactions,
                         extension: Extension,
                         adProofs: Option[ADProofs],
                         blockProofs: Option[org.ergoplatform.modulus.BlockProofs] = None)
  extends TransactionsCarryingBlockSection {

  override type M = ErgoFullBlock

  override val modifierTypeId: NetworkObjectTypeId.Value = ErgoFullBlock.modifierTypeId

  override def serializedId: Array[Byte] = header.serializedId

  override lazy val id: ModifierId = header.id

  override def parentId: ModifierId = header.parentId

  /**
    * The sections a node cannot produce for itself, so must be given.
    *
    * `adProofs` is not among them because a UTXO node derives them from its own
    * state, which is why a miner in UTXO mode applies only these. A proofs
    * section is nothing but the spenders' bytes and cannot be derived from
    * anything, so it belongs here: without it a miner would commit in its own
    * header to a section it never inserts, and then wait for itself to send it.
    */
  lazy val mandatoryBlockSections: Seq[NonHeaderBlockSection] =
    blockProofs.toSeq ++ Seq(blockTransactions, extension)

  lazy val blockSections: Seq[NonHeaderBlockSection] =
    adProofs.toSeq ++ mandatoryBlockSections

  lazy val toSeq: Seq[BlockSection] = header +: blockSections

  override lazy val transactions: Seq[ErgoTransaction] = blockTransactions.txs

  override val sizeOpt: Option[Int] = None

  override lazy val size: Int = header.size + blockTransactions.size + adProofs.map(_.size).getOrElse(0)

  override def serializer: ErgoSerializer[ErgoFullBlock] =
    throw new Error("Serialization for ErgoFullBlock is not (and will be not) implemented")

  def height: Int = header.height

}

object ErgoFullBlock extends ApiCodecs {

  val modifierTypeId: NetworkObjectTypeId.Value = FullBlockTypeId.value

  implicit val jsonEncoder: Encoder[ErgoFullBlock] = Encoder.instance { b: ErgoFullBlock =>
    Json.obj(
      "header" -> b.header.asJson,
      "blockTransactions" -> b.blockTransactions.asJson,
      "extension" -> b.extension.asJson,
      "adProofs" -> b.adProofs.asJson,
      // Absent from a block with no version 2 spends, so a plain block's JSON is
      // exactly Ergo's. Present and round-tripping when there is one: without it a
      // block fetched from the API loses the proofs its header commits to, and
      // cannot be resubmitted or re-validated from what came back.
      "blockProofs" -> b.blockProofs.asJson,
      "size" -> b.size.asJson
    )
  }

  implicit val jsonDecoder: Decoder[ErgoFullBlock] = Decoder.instance { c: HCursor =>
    for {
      header <- c.downField("header").as[Header]
      transactions <- c.downField("blockTransactions").as[BlockTransactions]
      extension <- c.downField("extension").as[Extension]
      adProofs <- c.downField("adProofs").as[Option[ADProofs]]
      blockProofs <- c.downField("blockProofs").as[Option[org.ergoplatform.modulus.BlockProofs]]
    } yield ErgoFullBlock(header, transactions, extension, adProofs, blockProofs)
  }

  val blockSizeEncoder: Encoder[ErgoFullBlock] = Encoder.instance { b: ErgoFullBlock =>
    Json.obj(
      "id" -> b.header.id.asJson,
      "size" -> b.size.asJson
    )
  }
}
