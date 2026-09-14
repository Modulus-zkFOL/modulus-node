package org.ergoplatform.modifiers

import supertagged.TaggedType
import NetworkObjectTypeId._

/**
  * Hierarchy encoding blockchain objects being sent over wire: block sections, chunks of UTXO set snapshot etc
  */
sealed trait NetworkObjectTypeId {
  /**
    * 1-byte ID of network object type
    */
  def value: NetworkObjectTypeId.Value
}

object NetworkObjectTypeId {
  object Value extends TaggedType[Byte]
  type Value = Value.Type

  @inline
  def fromByte(value: Byte): Value = Value @@ value

  /**
    * Threshold for block section type ids
    * Block section could have ids >= this threshold only
    * Other p2p network objects have type id below the threshold
    */
  val BlockSectionThreshold: Value = Value @@ 50.toByte

  /**
    * Whether network object type corresponding to block sections, returns true if so
    */
  def isBlockSection(typeId: Value): Boolean = {
    typeId >= BlockSectionThreshold
  }

}

/**
  * Block section to be sent over the wire (header, transactions section, extension, UTXO set transformation proofs)
  */
sealed trait BlockSectionTypeId extends NetworkObjectTypeId

/**
  * Non-block network objects: unconfirmed transactions, utxo set snapshot related data, nipopow related data etc
  */
sealed trait AuxiliaryTypeId extends NetworkObjectTypeId


/**
  * Block header, section of a block PoW is done on top of. This section is committing to other sections
  */
object HeaderTypeId extends BlockSectionTypeId {
  override val value: Value = fromByte(101)
}

/**
  * Block transactions sections. Contains all the transactions for a block.
  */
object BlockTransactionsTypeId extends BlockSectionTypeId {
  override val value: Value = fromByte(102)
}

/**
  * Block section which contains proofs of correctness for UTXO set transformations.
  * The section contains proofs for all the transformations (i.e. for all the block transactions)
  */
object ProofsTypeId extends BlockSectionTypeId {
  override val value: Value = fromByte(104)
}


/**
  * Block section which contains key-value pairs with different additional data.
  * Interlinks vector (for nipopow proofs) written there, as well as current network parameters
  * (at the beginning of voting epoch), but miners can also put arbitrary data there.
  */
object ExtensionTypeId extends BlockSectionTypeId {
  override val value: Value = fromByte(108)
}

/**
  * Block section carrying the zkFOL proofs the block's predicate spends are
  * answered by, for spends that reference a proof rather than inlining it.
  * Prunable like [[ProofsTypeId]]: needed once, at validation, never again.
  */
object BlockProofsTypeId extends BlockSectionTypeId {
  override val value: Value = fromByte(110)
}

/**
  * Unconfirmed transactions sent outside blocks
  */
object TransactionTypeId extends AuxiliaryTypeId {
  override val value: Value = fromByte(2)
}

/**
  * A zkFOL proof travelling on its own, for an unconfirmed transaction whose
  * predicate spend references it rather than inlining it.
  *
  * Auxiliary rather than a block section, because it is not history: it exists
  * only between a transaction reaching the mempool and a block being built from
  * it, at which point the proof rides in [[BlockProofsTypeId]] instead. Nothing
  * stores one, so it is deliberately absent from `HistoryModifierSerializer`.
  *
  * 3 is the first free auxiliary value: 2 is a transaction and everything else
  * upstream uses is negative or above `BlockSectionThreshold`.
  */
object MempoolProofTypeId extends AuxiliaryTypeId {
  override val value: Value = fromByte(3)
}

/**
  * Virtual object which is not being sent over the wire rather, constructed locally from different sections
  * got over the wire (header, transactions, extension in the "utxo" mode, those three sections plus proofs in
  * the "digest" mode).
  */
object FullBlockTypeId extends AuxiliaryTypeId {
  override val value: Value = fromByte(-127)
}

/**
  * Not a block section, but a chunk of UTXO set
  */
object UtxoSnapshotChunkTypeId extends AuxiliaryTypeId {
  override val value: Value = fromByte(-126)
}

/**
  * Not a block section, but registry of UTXO set snapshots available
  */
object SnapshotsInfoTypeId extends AuxiliaryTypeId {
  override val value: Value = fromByte(-125)
}

/**
  * Not a block section, but manifest of a UTXO set snapshot
  */
object ManifestTypeId extends AuxiliaryTypeId {
  override val value: Value = fromByte(-124)
}
