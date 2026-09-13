package org.ergoplatform.modulus

import org.ergoplatform.{ErgoAddress, ErgoAddressEncoder}

import scala.util.{Failure, Try}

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
      }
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
