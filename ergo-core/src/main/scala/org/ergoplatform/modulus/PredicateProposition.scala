package org.ergoplatform.modulus

/**
  * Codec for the proposition of a Modulus box: the bytes that sit in the script
  * slot of [[org.ergoplatform.ErgoBoxCandidate]] where an ErgoTree would be.
  *
  * The encoding is chosen so that it needs no change to Ergo's serialization.
  * Stock Ergo parses these bytes as an `UnparsedErgoTree`, preserving them
  * verbatim and leaving the box id stable, which is what lets the chain surgery
  * proceed without touching any wire format. The reasoning, and the measurements
  * behind it, are in `docs/verifier-boundary.md` section 3.
  *
  * {{{
  *   offset  size  value  field
  *   0       1     0x08   ErgoTree header: language version 0, size bit set
  *   1       1     0x22   VLQ length of the body that follows (34)
  *   2       1     0xBC   Modulus marker: an opcode undefined in sigma 6.0.6
  *   3       1     0x01   Modulus proposition format version
  *   4       32    ...    the predicate commitment
  *                        --
  *                        36 bytes total
  * }}}
  *
  * The marker byte is load bearing. It sits above `LastConstantCode` (112), so
  * sigma's `ValueSerializer.deserialize` dispatches it as an opcode rather than
  * as a typed constant, and because it is an opcode with no registered
  * serializer, `CheckValidOpCode` raises a `ValidationException` at the first
  * byte of the body, before any following byte is read. That is what makes the
  * encoding total: every commitment value lands on the unparsed path, rather
  * than only most of them.
  */
object PredicateProposition {

  /** ErgoTree header: language version 0 with the size bit set. The size bit is
    * required; without it sigma turns an unparsable body into a hard
    * `SerializerException` instead of an `UnparsedErgoTree`. */
  val ErgoTreeHeader: Byte = 0x08.toByte

  /** Length of the Modulus body: marker, version, commitment. Under 128, so its
    * VLQ encoding is the single byte below. */
  val BodyLength: Int = 1 + 1 + PredicateCommitment.Length

  /** VLQ encoding of [[BodyLength]]. Single byte only while the body stays under
    * 128, which the guard below keeps honest if the commitment width ever moves. */
  private val BodyLengthVlq: Byte = BodyLength.toByte

  require(BodyLength < 128,
    s"Modulus proposition body is $BodyLength bytes, which no longer fits a one byte VLQ length")

  /** Opcode undefined in sigma 6.0.6, marking a proposition as Modulus's.
    *
    * Chosen as the midpoint of the largest contiguous run of undefined opcodes
    * (184 to 192 inclusive), so it sits as far as possible from any allocated
    * opcode on either side. */
  val Marker: Byte = 0xBC.toByte

  /** Proposition format version, distinct from the ErgoTree language version in
    * the header. It governs where the spender's proof lives, and what the 32
    * bytes commit to.
    *
    *  - [[VersionInline]]: the input's spending proof field holds the proof.
    *    Simple, but capped at 65535 bytes by `ProverResult`'s length prefix, and
    *    the proof counts against the block's transaction budget.
    *  - [[VersionReferenced]]: the field holds the 32 byte digest of the proof,
    *    and the proof itself travels in the block's [[BlockProofs]] section. No
    *    size cap and no competition with transactions for block space.
    *
    *  - [[VersionInlineDeflated]]: as inline, but the field holds the proof
    *    under raw DEFLATE, recovered by [[ProofCompression.inflate]]. A Zinc+
    *    proof compresses about 2.5x, which is the difference between fitting the
    *    65535 byte field and not: every predicate measured so far fits
    *    compressed and none of the larger ones fit raw.
    *
    * All three are accepted, and the box picks one when it is created rather
    * than the spender picking one when it is spent. That is deliberate: a
    * spender who could choose the encoding could choose which decoder runs, and
    * format confusion is not a thing worth having on a spend path.
    *
    * Deflated is the one to reach for while proofs fit it. Referenced is the one
    * that scales past the field entirely, and needs the block's proofs section
    * to be carried, which is not yet wired end to end.
    *
    * Those three lock a box to a statement the spender brings whole. The last
    * two lock it to a contract: the 32 bytes commit to a rule and to a context
    * descriptor, and the node writes the statement's public columns itself from
    * the spending transaction. See [[ContractStatement]].
    *
    *  - [[VersionContract]]: a contract, its proof carried as
    *    [[VersionInlineDeflated]] carries one.
    *  - [[VersionContractReferenced]]: a contract, its proof carried as
    *    [[VersionReferenced]] carries one.
    *
    * There is no contract version with a raw inline proof. Deflating takes
    * nothing from a proof that it needs, and a third carriage would be one more
    * decoder on the spend path. */
  val VersionInline: Byte = 0x01.toByte
  val VersionReferenced: Byte = 0x02.toByte
  val VersionInlineDeflated: Byte = 0x03.toByte
  val VersionContract: Byte = 0x04.toByte
  val VersionContractReferenced: Byte = 0x05.toByte

  /** Versions this node will parse. */
  val KnownVersions: Set[Byte] =
    Set(VersionInline, VersionReferenced, VersionInlineDeflated,
      VersionContract, VersionContractReferenced)

  /** Whether a box of this version is a contract: locked to a rule and a context
    * descriptor, with a statement the node assembles. */
  def isContract(version: Byte): Boolean =
    version == VersionContract || version == VersionContractReferenced

  /** Whether a spend of this version names its proof by digest and leaves the
    * bytes to the block's [[BlockProofs]] section. */
  def isReferenced(version: Byte): Boolean =
    version == VersionReferenced || version == VersionContractReferenced

  /** Default for newly created propositions. */
  val Version: Byte = VersionInline

  /** Total width of a Modulus proposition. Fixed, because the commitment is. */
  val Length: Int = 2 + BodyLength

  /** Encode a commitment as the proposition bytes of a Modulus box. */
  def toBytes(commitment: PredicateCommitment): Array[Byte] =
    toBytes(commitment, Version)

  /** Encode a commitment at a chosen format version. */
  def toBytes(commitment: PredicateCommitment, version: Byte): Array[Byte] = {
    require(KnownVersions.contains(version), s"unknown Modulus proposition version $version")
    val out = new Array[Byte](Length)
    out(0) = ErgoTreeHeader
    out(1) = BodyLengthVlq
    out(2) = Marker
    out(3) = version
    System.arraycopy(commitment.bytes, 0, out, 4, PredicateCommitment.Length)
    out
  }

  /**
    * Recover the commitment from proposition bytes, or `None` if these are not a
    * Modulus proposition. Total: never throws, for any input including null.
    *
    * `None` is the ordinary answer for an ordinary ErgoTree, so callers use this
    * as the discriminator between a predicate spend and a script spend.
    */
  def parse(propositionBytes: Array[Byte]): Option[PredicateCommitment] =
    parseVersioned(propositionBytes).map(_._1)

  /** As [[parse]], but also returning the proposition's format version, which
    * says where to find the spender's proof. Total: never throws. */
  def parseVersioned(propositionBytes: Array[Byte]): Option[(PredicateCommitment, Byte)] =
    if (propositionBytes == null || propositionBytes.length != Length ||
        propositionBytes(0) != ErgoTreeHeader || propositionBytes(1) != BodyLengthVlq ||
        propositionBytes(2) != Marker || !KnownVersions.contains(propositionBytes(3))) {
      None
    } else {
      PredicateCommitment
        .fromBytes(java.util.Arrays.copyOfRange(propositionBytes, 4, Length))
        .toOption
        .map(c => (c, propositionBytes(3)))
    }

  /**
    * As [[parseVersioned]], on a chain where contract boxes may not be active.
    *
    * Where `contracts` is false a proposition of version 4 or 5 is `None`, as it
    * was to a node that had never heard of them. This is the one place that
    * decision is made, and both callers on the consensus path go through it:
    * [[ModulusInterpreter.verify]], which must then leave such a box to the
    * ErgoTree path, and rule 312 in `ErgoTransaction.verifyInput`, which must
    * then refuse it as locked by something that is not a predicate. Were the
    * two to disagree, a box would be a predicate to one and a script to the
    * other.
    */
  def parseWhere(contracts: Boolean)(propositionBytes: Array[Byte]): Option[(PredicateCommitment, Byte)] =
    parseVersioned(propositionBytes).filter { case (_, version) => contracts || !isContract(version) }

  /** Whether these proposition bytes lock a Modulus box. */
  def isPredicateProposition(propositionBytes: Array[Byte]): Boolean =
    parse(propositionBytes).isDefined
}
