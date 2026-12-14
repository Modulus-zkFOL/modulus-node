package org.ergoplatform.modulus

import org.ergoplatform.ErgoBox
import org.ergoplatform.modifiers.mempool.ErgoTransaction
import org.ergoplatform.modifiers.{ErgoNodeViewModifier, MempoolProofTypeId, NetworkObjectTypeId}
import org.ergoplatform.serialization.ErgoSerializer
import scorex.util.serialization.{Reader, Writer}
import scorex.util.idToBytes

/**
  * One zkFOL proof travelling on its own, ahead of any block.
  *
  * A version 2 predicate spend puts a 32 byte digest in its input and keeps the
  * proof outside the transaction. In a block that proof rides in
  * [[BlockProofs]]; but a transaction reaches the mempool before any block
  * exists, so between those two moments the proof has to travel by itself. This
  * is that object.
  *
  * '''Its id is the proof's own digest.''' That is not a convenience. The
  * synchronizer checks `id == mod.id` on every received modifier, so a peer
  * cannot answer a request for one proof with a different one: the check that
  * would otherwise have to be written here is already there, and it is the same
  * digest the spend named and the same one [[BlockProofs.proofFor]] looks up by.
  * Content addressing also means a node requests only what it lacks, and two
  * peers offering the same proof offer the same id.
  *
  * '''Not history.''' A mempool proof is deliberately absent from
  * `HistoryModifierSerializer`: nothing stores one. It is held in a bounded,
  * expiring cache until the transaction that needs it is admitted, and after that
  * the block carries it. A node that never sees the transaction drops the proof.
  */
case class MempoolProof(proof: Array[Byte], override val sizeOpt: Option[Int] = None)
  extends ErgoNodeViewModifier {

  override val modifierTypeId: NetworkObjectTypeId.Value = MempoolProof.modifierTypeId

  override def serializedId: Array[Byte] = BlockProofs.proofDigest(proof)

  override type M = MempoolProof

  override def serializer: ErgoSerializer[MempoolProof] = MempoolProofSerializer

  override def toString: String = s"MempoolProof($id, ${proof.length} bytes)"
}

object MempoolProof {

  /** Auxiliary type id 3, beside transactions at 2. See [[MempoolProofTypeId]]. */
  val modifierTypeId: NetworkObjectTypeId.Value = MempoolProofTypeId.value

  /**
    * The proofs these transactions refer to, of those `held` can supply.
    *
    * Matched by digest alone, because the caller has no UTXO access and so cannot
    * tell a version 2 input from any other: the version byte lives in the
    * '''spent box''''s proposition, not in the input. What it can do is match on
    * shape. A version 2 input's proof field '''is''' the 32 byte digest, so every
    * proof needed is found; a false positive picks up a proof no transaction
    * actually references, which costs a map entry or a section entry. Being wrong
    * in that direction is free, and being wrong in the other would strand a
    * transaction. An ordinary signature is not 32 bytes, so the filter is tight.
    *
    * Deduplicated by digest rather than by array identity, and in the order the
    * digests are first named, so the same transactions always give the same
    * sequence. A block's proofs section is built from this and its digest is
    * committed to in the header, so an order that varied by call would be a
    * miner disagreeing with itself.
    */
  def proofsFor(txs: Seq[ErgoTransaction],
                held: Array[Byte] => Option[Array[Byte]]): Seq[Array[Byte]] =
    BlockProofs.digestsNamedBy(txs).flatMap(id => held(idToBytes(id)))

  /**
    * The proof digests this transaction refers to but which `resolver` cannot supply.
    *
    * '''Why this is a query and not a verdict.''' The mempool needs to tell "this
    * proof has not arrived yet" from "this proof is wrong", because the first
    * deserves a retry and the second deserves a blacklisting, and
    * [[ModulusInterpreter.verify]] collapses both into a refusal. It has to: on
    * the block path an unresolvable reference is simply invalid, and softening
    * that would be a consensus change. So the distinction is drawn here, before
    * validation, by asking what this node holds rather than what is true.
    * `verify` is untouched and the block path stays byte-identical.
    *
    * Empty for every ordinary transaction and for the predicate spends that
    * carry their proof in the input, versions 1, 3 and 4. Versions 2 and 5 name
    * theirs by digest and are the ones asked about. An input whose box cannot be
    * found is not reported: that is a missing-input problem, and validation says
    * so far better than this could.
    */
  def unresolved(tx: ErgoTransaction,
                 boxById: ErgoBox.BoxId => Option[ErgoBox],
                 resolver: ProofResolver): Seq[Array[Byte]] =
    tx.inputs.flatMap { input =>
      boxById(input.boxId).flatMap { box =>
        PredicateProposition.parseVersioned(box.ergoTree.bytes) match {
          case Some((_, version))
            if PredicateProposition.isReferenced(version) &&
              input.spendingProof.proof.length == PredicateCommitment.Length &&
              resolver.resolve(input.spendingProof.proof).isEmpty =>
            Some(input.spendingProof.proof)
          case _ => None
        }
      }
    }
}

object MempoolProofSerializer extends ErgoSerializer[MempoolProof] {

  /** Per proof ceiling on parse, matching [[BlockProofsSerializer.MaxProofBytes]].
    *
    * The bytes arriving here were chosen by a peer, so a declared length is a
    * request to allocate and is bounded before anything is read. Matching the
    * block section's ceiling keeps one number: a proof that could not ride in a
    * block is not worth relaying towards one. */
  val MaxProofBytes: Int = BlockProofsSerializer.MaxProofBytes

  override def serialize(obj: MempoolProof, w: Writer): Unit = {
    w.putUInt(obj.proof.length.toLong)
    w.putBytes(obj.proof)
  }

  override def parse(r: Reader): MempoolProof = {
    val startPosition = r.position
    val len = r.getUInt().toInt
    require(len > 0 && len <= MaxProofBytes,
      s"MempoolProof declares a $len byte proof, limit is $MaxProofBytes")
    val proof = r.getBytes(len)
    MempoolProof(proof, Some(r.position - startPosition))
  }
}
