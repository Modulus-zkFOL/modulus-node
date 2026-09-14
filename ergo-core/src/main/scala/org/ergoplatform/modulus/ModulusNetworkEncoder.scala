package org.ergoplatform.modulus

import org.ergoplatform.{ErgoAddress, ErgoAddressEncoder, P2PKAddress, Pay2SAddress, Pay2SHAddress}

import scala.util.{Failure, Success, Try}

/**
  * An [[ErgoAddressEncoder]] that also works on a network Ergo does not know.
  *
  * An Ergo address prefix packs the network in its high nibble and the address
  * type in its low one, and `ErgoAddressEncoder` writes any network you give it
  * but reads back only two. `fromBytes` matches the prefix against exactly
  * mainnet and testnet and has no other case, so a third network encodes
  * correctly and then fails to decode with a `MatchError` that the surrounding
  * `Try` turns into an opaque failure. Measured, at prefixes 32 and 48:
  * `encode=ok ... decode=false MatchError: 32 (of class java.lang.Byte)`.
  *
  * That is why upstream Ergo's own `NetworkType.DevNet` declares prefix 32 while
  * `devnet.conf` quietly overrides it back to 16, and it is why Modulus boxes
  * were textually indistinguishable from Ergo testnet ones.
  *
  * Rather than fork sigmastate for a case it does not handle, or replace the
  * encoder at the forty-odd places the wallet, the API and the indexer reach for
  * one, this widens the single method that is too narrow. Encoding already works
  * at any network, so it is untouched. Decoding re-frames the address as testnet,
  * restamps the checksum the re-framing invalidates, and hands the result to the
  * stock decoder, so every address type's content is parsed by Ergo's own code
  * and only the network check changes.
  *
  * '''The borrowed encoder must not be kept.''' An `ErgoAddress` renders itself
  * with the encoder it was built with, `toString` being `encoder.toString(this)`,
  * so an address decoded by the borrowed testnet encoder spells itself at network
  * 16 for ever after, whatever network it came from. That was a real bug and it
  * reached a running node: `/wallet/addresses` answered at 0x30 while
  * `/wallet/status` gave the same key as `changeAddress` at 0x10, and the node's
  * own validator then refused its own change address. [[restamped]] rebuilds the
  * decoded address carrying this encoder, which is the only reason decoding here
  * is more than a delegation.
  *
  * The round-trip property that should have caught it did not, because an
  * `ErgoAddress` is a case class whose encoder sits in a second parameter list:
  * equality ignores it, so a decode returning the right content under the wrong
  * encoder compares equal to the original. Assert on the spelling, not the object.
  *
  * Predicate boxes are not handled here. They are address type 4, which is not an
  * `ErgoAddress` at all; [[ModulusAddressEncoder]] reads those.
  */
final class ModulusNetworkEncoder(prefix: Byte) extends ErgoAddressEncoder(prefix) {

  import ModulusNetworkEncoder._

  override def fromBytes(bytes: Array[Byte], addr: String): Try[ErgoAddress] =
    if (isKnownToErgo(prefix)) {
      super.fromBytes(bytes, addr)
    } else if (bytes.length <= ChecksumLength) {
      Failure(new IllegalArgumentException(s"address is too short: ${bytes.length} bytes"))
    } else {
      val (body, carried) = bytes.splitAt(bytes.length - ChecksumLength)
      if (!java.util.Arrays.equals(carried, checksum(body))) {
        Failure(new IllegalArgumentException(s"Checksum check fails for $addr"))
      } else if ((body.head & NetworkMask) != (prefix & NetworkMask)) {
        Failure(new IllegalArgumentException(
          f"address is for network 0x${body.head & NetworkMask}%02x, not 0x${prefix & NetworkMask}%02x"))
      } else {
        // Ergo's decoder knows every address type but only two networks, so
        // borrow testnet's framing and keep the type. The checksum covers the
        // prefix byte, so it has to be restamped after the swap.
        val reframed = body.clone()
        reframed(0) = (ErgoAddressEncoder.TestnetNetworkPrefix | (body.head & TypeMask)).toByte
        ErgoAddressEncoder(ErgoAddressEncoder.TestnetNetworkPrefix)
          .fromBytes(reframed ++ checksum(reframed), addr)
          .flatMap(restamped)
      }
    }

  /**
    * The decoded address, carrying this encoder rather than the borrowed one.
    *
    * Ergo has exactly three address types and each holds its encoder, so each is
    * rebuilt. A fourth would be a type this encoder has never seen, and it is
    * refused rather than returned: handing back an address that spells itself on
    * the wrong network is the bug this method exists to fix, and a quiet one is
    * worse than a loud one. Predicate boxes are address type 4 and never reach
    * here; [[ModulusAddressEncoder]] reads those.
    */
  private def restamped(address: ErgoAddress): Try[ErgoAddress] = address match {
    case p2pk: P2PKAddress   => Success(P2PKAddress(p2pk.pubkey)(this))
    case p2sh: Pay2SHAddress => Success(new Pay2SHAddress(p2sh.scriptHash)(this))
    case p2s: Pay2SAddress   => Success(Pay2SAddress(p2s.script)(this))
    case other =>
      Failure(new IllegalArgumentException(
        s"address type ${other.addressTypePrefix} cannot be re-stamped onto network " +
          f"0x${prefix & NetworkMask}%02x"))
  }
}

object ModulusNetworkEncoder {

  /** Ergo's devnet network prefix, which upstream declares and then works around. */
  val NetworkPrefix: Byte = 32

  private val ChecksumLength = ErgoAddressEncoder.ChecksumLength
  private val NetworkMask = 0xf0
  private val TypeMask = 0x0f

  /** Whether `ErgoAddressEncoder` can read this network back unaided. */
  def isKnownToErgo(prefix: Byte): Boolean =
    (prefix & NetworkMask) == ErgoAddressEncoder.MainnetNetworkPrefix ||
      (prefix & NetworkMask) == ErgoAddressEncoder.TestnetNetworkPrefix

  private def checksum(body: Array[Byte]): Array[Byte] =
    ErgoAddressEncoder.hash256(body).take(ChecksumLength)
}
