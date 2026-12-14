package org.ergoplatform.modulus

/**
  * The pay-to-public-key proposition: the one thing rule
  * `txNonPredicateProposition` (312) admits that is neither a predicate nor the
  * protocol's own.
  *
  * A box under it is owned. It is spent by the unmodified sigma path, with a
  * Schnorr proof over the transaction that any Ergo wallet can make, and no
  * zkFOL proof is involved. Without it a chain that switches rule 312 on has no
  * box a person holds: a miner's reward can be spent, but only into boxes
  * nobody can spend again, and a contract has nobody to pay. It narrows
  * `DIVERGENCE.md` row 61 and is row 72: zkFOL is still the only language
  * anything is written in, since a public key is a single sigma proposition
  * with no script around it, but not every user box is a predicate any more.
  *
  * '''Matched by its bytes, and by one spelling of them.''' Thirty-six bytes:
  * the ErgoTree header `0x00` (version 0, no size, constants inline), `0x08`,
  * the type of a sigma proposition constant, `0xcd`, the opcode of a discrete
  * log statement, and a compressed group element of thirty-three. That is what
  * `ErgoTree.fromSigmaBoolean(ProveDlog(key))` writes and what a pay-to-
  * public-key address decodes to, and `PublicKeyInputSpec` holds this to both.
  * sigma reads the same proposition from other bytes as well: with a size
  * field, or with the constant moved out to the tree's table. Those are not
  * admitted. A box's id is over the bytes it was written with, a rule that
  * accepted a second spelling would have to say which others, and nothing a
  * wallet writes is lost by refusing them.
  *
  * '''Nothing is parsed here.''' Whether the thirty-three bytes are a point is
  * not asked. A box whose script has no size field does not deserialize unless
  * its script does, so no such box reaches this check with a key sigma could
  * not read, and what a key admits is the sigma verifier's to say afterwards.
  * This only decides whether that verifier may be asked.
  *
  * '''From a height.''' Admitting these where rule 312 is on is a fork from a
  * node that does not: the first block that spends one splits them. So it
  * follows the contract versions and is read from the same height,
  * `ChainSettings.contractsFromHeight`, and is off where a chain names none.
  */
object PublicKeyProposition {

  /** Length of the proposition: three bytes of shape and a compressed point. */
  val Length: Int = 36

  /** ErgoTree header: version 0, no size field, constants not segregated. */
  val HeaderByte: Byte = 0x00

  /** The type code of a `SigmaProp` constant, which is the tree's whole body. */
  val SigmaPropConstantCode: Byte = 0x08

  /** The opcode of `ProveDlog` in a serialized sigma proposition. */
  val ProveDlogCode: Byte = 0xcd.toByte

  /** Whether these proposition bytes are a pay-to-public-key script as a wallet
    * writes one. Total: reads three bytes after the length check. */
  def matches(propositionBytes: Array[Byte]): Boolean =
    propositionBytes != null &&
      propositionBytes.length == Length &&
      propositionBytes(0) == HeaderByte &&
      propositionBytes(1) == SigmaPropConstantCode &&
      propositionBytes(2) == ProveDlogCode
}
