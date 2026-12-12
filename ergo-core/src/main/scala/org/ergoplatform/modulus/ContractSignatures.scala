package org.ergoplatform.modulus

import scorex.crypto.hash.Blake2b256
import scorex.util.encode.Base16
import sigma.ast.ErgoTree
import sigma.data.ProveDlog
import sigma.serialization.{GroupElementSerializer, SigmaSerializer}

import scala.util.Try

/**
  * What a key is known by wherever a contract names one: `Blake2b256` of the
  * pay-to-public-key proposition of that key, thirty-two bytes.
  *
  * Not the key's own thirty-three. This is the number a [[ContextFact.Script]]
  * fact already yields for a box that key owns, so "this key signed" and "this
  * key is paid" are said with one value, and a register can hold it as the
  * `Coll[Byte]` of thirty-two that [[ContextFact.RegWord]] reads. A rule could
  * not read a key of thirty-three bytes at all.
  *
  * Built only through [[KeyId.fromBytes]] and [[KeyId.of]], so an instance is
  * always thirty-two bytes, and compared by them.
  */
final class KeyId private (private val bytes: Array[Byte]) {

  /** A fresh array each call. */
  def toBytes: Array[Byte] = bytes.clone()

  /** Whether these are this id's bytes. */
  def is(other: Array[Byte]): Boolean = java.util.Arrays.equals(bytes, other)

  override def equals(other: Any): Boolean = other match {
    case that: KeyId => java.util.Arrays.equals(bytes, that.bytes)
    case _ => false
  }

  override def hashCode(): Int = java.util.Arrays.hashCode(bytes)

  override def toString: String = s"KeyId(${Base16.encode(bytes)})"
}

object KeyId {

  val Length: Int = 32

  /** These bytes as a key id, if there are thirty-two of them. Total. */
  def fromBytes(bytes: Array[Byte]): Option[KeyId] =
    if (bytes != null && bytes.length == Length) Some(new KeyId(bytes.clone())) else None

  /**
    * The id of the key these thirty-three bytes are: the digest of its
    * pay-to-public-key proposition as [[PublicKeyProposition]] spells it.
    *
    * Total over any thirty-three bytes and `None` for any other length. Whether
    * they are a point is not asked here: bytes that are not have an id nobody
    * can sign for.
    */
  def of(key: Array[Byte]): Option[KeyId] =
    if (key != null && key.length == ContractSignatures.KeyLength) {
      val proposition = new Array[Byte](PublicKeyProposition.Length)
      proposition(0) = PublicKeyProposition.HeaderByte
      proposition(1) = PublicKeyProposition.SigmaPropConstantCode
      proposition(2) = PublicKeyProposition.ProveDlogCode
      System.arraycopy(key, 0, proposition, 3, key.length)
      Some(new KeyId(Blake2b256.hash(proposition)))
    } else {
      None
    }
}

/**
  * The signatures a contract spend carries, and how they sit beside its proof.
  *
  * A descriptor entry of kind `SIGNED` or `SIGNEDBY` asks whether a key signed
  * the spending transaction ([[ContextFact.Signed]]). A signature of a
  * transaction cannot be inside what it signs, and a context extension is, so
  * the signatures go where the proof goes: in front of it, in the bytes
  * [[ModulusInterpreter]] takes out of the input or the block's proofs section.
  * So a version 4 spend deflates them with its proof, a version 5 spend names
  * them and its proof by one digest, and nothing that carries a proof has to
  * know they are there.
  *
  * {{{
  *   carried   slot x n, then the proof
  *             n is the number of SIGNED and SIGNEDBY entries in the descriptor,
  *             and slot j answers the j-th of them
  *
  *   slot      0x00                          not signed
  *             0x01, key 33, signature 56    signed: a compressed public key,
  *                                           and a proof of its discrete log
  *                                           over the transaction's bytes to sign
  * }}}
  *
  * A descriptor with no such entry has no slots, and what its spend carries is
  * the proof alone, as it was before there were signatures.
  *
  * '''A slot that says signed must be.''' The fact is 1 for a slot that is
  * present and 0 for one that is not, and [[ModulusInterpreter]] refuses a spend
  * with a present slot whose key is not the one its entry names or whose
  * signature does not verify. So no proof is checked against a statement that
  * claims a signature nobody made, and the bytes a spend carries are fixed by
  * which entries it is signed for.
  *
  * The signature is what a wallet writes for a pay-to-public-key input of the
  * same transaction, and is checked by the same code: the sigma verifier, over
  * the same message.
  */
object ContractSignatures {

  /** A compressed group element. */
  val KeyLength: Int = 33

  /** A discrete log proof as sigma writes one: a challenge of 24 bytes and a
    * response of 32. */
  val SignatureLength: Int = 56

  private val Absent: Byte = 0x00
  private val Present: Byte = 0x01

  /** One present slot: who says they signed, and their signature. */
  final case class Slot(key: Array[Byte], signature: Array[Byte])

  /** What a contract spend carries: one slot for each signature entry of its
    * descriptor, `None` where it is not signed, and the proof after them. */
  final case class Carried(slots: IndexedSeq[Option[Slot]], proof: Array[Byte])

  /**
    * Take `count` slots off the front of what a spend carried. `None` if the
    * bytes do not hold them: a flag that is neither value, or too few bytes.
    * Total. With `count` 0 everything is the proof.
    */
  def split(carried: Array[Byte], count: Int): Option[Carried] =
    if (carried == null || count < 0) {
      None
    } else {
      val slots = Vector.newBuilder[Option[Slot]]
      var at = 0
      var read = 0
      var sound = true
      while (sound && read < count) {
        if (at >= carried.length) {
          sound = false
        } else if (carried(at) == Absent) {
          slots += None
          at += 1
          read += 1
        } else if (carried(at) == Present && carried.length - at > KeyLength + SignatureLength) {
          val key = java.util.Arrays.copyOfRange(carried, at + 1, at + 1 + KeyLength)
          val signature = java.util.Arrays.copyOfRange(
            carried, at + 1 + KeyLength, at + 1 + KeyLength + SignatureLength)
          slots += Some(Slot(key, signature))
          at += 1 + KeyLength + SignatureLength
          read += 1
        } else {
          sound = false
        }
      }
      if (sound) Some(Carried(slots.result(), java.util.Arrays.copyOfRange(carried, at, carried.length)))
      else None
    }

  /** The bytes [[split]] reads back: for whoever builds a spend. */
  def join(carried: Carried): Array[Byte] =
    carried.slots.foldLeft(Array.emptyByteArray) {
      case (bytes, None) => bytes :+ Absent
      case (bytes, Some(slot)) => (bytes :+ Present) ++ slot.key ++ slot.signature
    } ++ carried.proof

  /**
    * The proposition a signature under `key` is a proof of: the key's discrete
    * log, as the tree a pay-to-public-key box carries. `None` if the bytes are
    * not a point of the group.
    */
  def propositionOf(key: Array[Byte]): Option[ErgoTree] =
    if (key == null || key.length != KeyLength) None
    else Try(GroupElementSerializer.parse(SigmaSerializer.startReader(key))).toOption
      .map(point => ErgoTree.fromSigmaBoolean(ProveDlog(point)))
}
