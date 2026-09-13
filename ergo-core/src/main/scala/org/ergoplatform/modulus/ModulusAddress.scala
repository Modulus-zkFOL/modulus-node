package org.ergoplatform.modulus

import org.ergoplatform.ErgoAddressEncoder
import scorex.util.encode.Base58

import scala.util.{Failure, Success, Try}

/**
  * The address of a Modulus predicate box.
  *
  * Ergo's own address types say how a box is unlocked: by a key (1), by a hashed
  * script (2), or by a script carried in full (3). A predicate box is unlocked by
  * none of those, so it gets a type of its own rather than borrowing pay-to-script.
  * The distinction is what lets a wallet say "spending this needs a zkFOL proof"
  * instead of showing a generic script address, and it makes stock Ergo tooling
  * refuse a Modulus address outright rather than accept one it cannot spend.
  *
  * The encoding is Ergo's, unchanged: Base58 over a prefix byte, the proposition,
  * and four checksum bytes, with the prefix carrying the network in its high
  * nibble and the address type in its low one. Only the type is new, so every
  * property Ergo's format has (fixed width, typo detection, network separation)
  * holds here for the same reasons.
  */
final case class ModulusAddress(commitment: PredicateCommitment, version: Byte) {

  /** The proposition bytes this address stands for, as they appear in the box. */
  def propositionBytes: Array[Byte] = PredicateProposition.toBytes(commitment, version)
}

object ModulusAddress {

  /**
    * Address type for a predicate box.
    *
    * 1, 2 and 3 are Ergo's pay-to-public-key, pay-to-script-hash and
    * pay-to-script. 4 is the first free value and `ErgoAddressEncoder` rejects
    * it, which is the behaviour we want from a node that has no predicate
    * verifier.
    */
  val AddressTypePrefix: Byte = 4

  /** Checksum width, Ergo's own. */
  val ChecksumLength: Int = ErgoAddressEncoder.ChecksumLength
}

/**
  * Reads and writes [[ModulusAddress]] on one network.
  *
  * Mirrors `ErgoAddressEncoder`, including its hash and checksum length, so the
  * two formats stay one format. Takes the network prefix rather than reading it
  * from settings so that encoding an address needs no node.
  */
final case class ModulusAddressEncoder(networkPrefix: Byte) {

  import ModulusAddress.{AddressTypePrefix, ChecksumLength}

  private val prefixByte: Byte = (networkPrefix + AddressTypePrefix).toByte

  /** The Base58 spelling of `address` on this network. */
  def toString(address: ModulusAddress): String = {
    val body = prefixByte +: address.propositionBytes
    Base58.encode(body ++ checksum(body))
  }

  /**
    * Parse an address, failing rather than throwing on anything malformed: bad
    * Base58, the wrong network, another address type, a bad checksum, or a
    * proposition that is not a predicate.
    */
  def fromString(s: String): Try[ModulusAddress] =
    Base58.decode(s).flatMap { bytes =>
      if (bytes.length <= ChecksumLength + 1) {
        Failure(new IllegalArgumentException(s"address is too short: ${bytes.length} bytes"))
      } else {
        val (body, carried) = bytes.splitAt(bytes.length - ChecksumLength)
        if (!java.util.Arrays.equals(carried, checksum(body))) {
          Failure(new IllegalArgumentException("address checksum does not match"))
        } else if (body.head != prefixByte) {
          Failure(new IllegalArgumentException(
            f"address prefix is 0x${body.head & 0xff}%02x, expected 0x${prefixByte & 0xff}%02x"))
        } else {
          PredicateProposition.parseVersioned(body.tail) match {
            case Some((commitment, version)) => Success(ModulusAddress(commitment, version))
            case None => Failure(new IllegalArgumentException("address does not hold a predicate"))
          }
        }
      }
    }

  /** Whether `s` parses as a Modulus address on this network. */
  def isModulusAddress(s: String): Boolean = fromString(s).isSuccess

  private def checksum(body: Array[Byte]): Array[Byte] =
    ErgoAddressEncoder.hash256(body).take(ChecksumLength)
}
