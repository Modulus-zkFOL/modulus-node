package org.ergoplatform.modulus

import org.ergoplatform.modifiers.history.extension.{Extension, ExtensionCandidate}
import scorex.crypto.hash.Digest32

/**
  * How a block commits to its [[BlockProofs]] section.
  *
  * The section's digest is written into the block `Extension` under a reserved
  * key. The Extension is already committed by `Header.extensionRoot` and is
  * already mandatory in every block, so this binds the proofs to the header
  * without touching header serialization and therefore without disturbing the
  * proof of work preimage.
  *
  * The alternative is a `proofsRoot` field in the header beside `ADProofsRoot`
  * and `transactionsRoot`, which is where the other sections are committed and is
  * structurally the better home. It is not used here because it changes what
  * Autolykos hashes, which is a consensus change with a much wider blast radius
  * than this one. See `docs/outstanding-actions.md` item 1: that decision is
  * still open, and this is the reversible half of it.
  *
  * Extension values may be at most 64 bytes `[S]`, which a 32 byte digest fits
  * comfortably.
  */
object ModulusExtension {

  /** Modulus key space in the Extension. Ergo reserves 0x00 for system
    * parameters, 0x01 for interlinks and 0x02 for validation rules; 0x03 is
    * free and is Modulus's. */
  val KeySpace: Byte = 0x03

  /** The key holding the digest of this block's proofs section. */
  val ProofsDigestKey: Array[Byte] = Array(KeySpace, 0x00.toByte)

  /** The proofs section digest this block commits to, if it commits to one.
    *
    * `None` means the block declares no predicate spends, which is the ordinary
    * case for a block of plain transactions. Total: never throws. */
  def proofsDigest(fields: Seq[(Array[Byte], Array[Byte])]): Option[Array[Byte]] =
    fields
      .find { case (k, _) => java.util.Arrays.equals(k, ProofsDigestKey) }
      .map(_._2)
      .filter(_.length == Digest32Length)

  /** As above, reading from a parsed Extension. */
  def proofsDigest(extension: Extension): Option[Array[Byte]] =
    proofsDigest(extension.fields)

  /** Add this block's proofs commitment to an extension under construction.
    *
    * An empty section is not committed: a block with no predicate spends carries
    * no Modulus field at all, so plain blocks are byte for byte what Ergo would
    * have produced. */
  def commitProofs(candidate: ExtensionCandidate, proofs: BlockProofs): ExtensionCandidate =
    if (proofs.proofs.isEmpty) {
      candidate
    } else {
      ExtensionCandidate(candidate.fields :+ ((ProofsDigestKey, proofs.digest: Array[Byte])))
    }

  /**
    * Whether a block's proofs section is the one its extension commits to.
    *
    * Four cases, and all four are decided here rather than left to a caller:
    * committed and matching is valid; committed and mismatched is not; committed
    * with no section supplied is not; and neither committed nor supplied is valid,
    * being an ordinary block with no predicate spends.
    */
  def proofsMatchCommitment(extension: Extension, proofs: Option[BlockProofs]): Boolean =
    (proofsDigest(extension), proofs) match {
      case (Some(committed), Some(section)) => java.util.Arrays.equals(committed, section.digest)
      case (Some(_), None)                  => false
      case (None, Some(section))            => section.proofs.isEmpty
      case (None, None)                     => true
    }

  private val Digest32Length: Int = 32

  /** Convenience for callers holding a raw digest. */
  def commitmentField(digest: Digest32): (Array[Byte], Array[Byte]) =
    (ProofsDigestKey, digest)
}
