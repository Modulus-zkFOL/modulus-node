package org.ergoplatform.modulus

import scorex.crypto.hash.Sha256

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
  * What a contract box is locked to, and the statement the node builds to open it.
  *
  * A box of versions 1 to 3 is locked to a whole statement, and the spender brings
  * that statement: [[ModulusStatement]]. Nothing in it can be about the
  * transaction doing the spending, because it was fixed when the box was made.
  *
  * A contract box is locked to two things instead. The '''rule''' is a zkFOL
  * statement with its public cells cut off the end: the constraint system, and
  * how many public columns it has. The '''descriptor''' says which fact about the
  * spending transaction fills each of those columns ([[ContextDescriptor]]). The
  * spender supplies both, the commitment pins both, and the node does the rest:
  * it evaluates the facts ([[ContextFacts]]), writes them after the rule, and
  * verifies the proof against the bytes that result. No public cell is the
  * spender's to write.
  *
  * {{{
  *   commitment = SHA-256( "ZKFC" || 0x01 || u32(len(rule)) || rule || descriptor )
  *   statement  = rule || cells
  *   cells      = for each fact, in descriptor order: the fact as a big-endian
  *                i64, repeated 2^num_vars times
  * }}}
  *
  * The rule's length is written into what is hashed, so one commitment has one
  * split into rule and descriptor. The tag is not a statement's magic, so the
  * digest of a statement is never the commitment of a contract.
  *
  * '''The node reads four fields of the rule and parses none of it.''' The
  * statement format (zkFOL `Zkfol.Uair.Wire`) opens with a fixed header:
  *
  * {{{
  *   offset  size  field
  *   0       4     "ZKFS"
  *   4       1     the statement version, 0x01 or 0x02
  *   5       4     num_vars: a public column has 2^num_vars cells
  *   9       4     num_cols
  *   13      4     num_public: how many public columns
  *   17      1     cell width, 0 for i64
  * }}}
  *
  * and closes with the public cells, column after column, uncounted because the
  * header already says how many there are. So cutting them off and writing them
  * back needs `num_vars`, `num_public` and the width, and nothing between. What
  * lies between is the verifier's to parse, and it refuses a statement whose
  * sections do not end exactly where the cells begin.
  *
  * '''Two versions open with that header, and the node reads both alike.'''
  * Version 1 is what zkFOL 0.5.0 writes and version 2 what zkFOL 0.7.0 writes.
  * They differ between the header and the cells, where a lookup lost a field and
  * permuted groups were added, and the node reads nothing there. Which of the
  * two a chain's spends are written in is its verifier's to say: a verifier
  * library reads one version, says which in the identity a chain names
  * ([[PredicateVerifier.id]]), and answers no to a statement of the other. So a
  * rule of the version the chain's verifier does not read gets as far as the
  * verifier and is refused there. `DIVERGENCE.md` row 74.
  *
  * A fact fills its whole column because a contract's trace is one row: the
  * compiler declares it so and pads the column with the same value. A rule that
  * wanted different cells in one column has no descriptor that could say so.
  *
  * See `docs/contracts-design.md` section 4.
  */
object ContractStatement {

  private val Tag: Array[Byte] = "ZKFC".getBytes(StandardCharsets.US_ASCII)

  private val TagVersion: Byte = 1

  private val StatementMagic: Array[Byte] = "ZKFS".getBytes(StandardCharsets.US_ASCII)

  /** The statement versions whose header is the one read here. */
  private val FirstStatementVersion: Byte = 1
  private val LastStatementVersion: Byte = 2

  private val WidthI64: Byte = 0

  /** Offsets of the header fields read here, and where the header ends. */
  private val NumVarsOffset: Int = 5
  private val NumPublicOffset: Int = 13
  private val WidthOffset: Int = 17
  private val HeaderLength: Int = 18

  /** Bytes one cell takes at the only width either version writes. */
  val CellBytes: Int = 8

  /** The widest cube the verifier reads. Read off `statement.rs`, which refuses
    * `num_vars` outside 1 to 32; held here so the shift below cannot overflow. */
  val MaxNumVars: Int = 32

  /**
    * What the node needs to know of a rule to write its public cells.
    *
    * @param numVars   a public column holds `2^numVars` cells, 1 to [[MaxNumVars]]
    * @param numPublic how many public columns the rule has, 1 to
    *                  [[ContextDescriptor.MaxFacts]]
    */
  final case class Shape(numVars: Int, numPublic: Int) {

    /** Cells in one public column. */
    def cellsPerColumn: Long = 1L << numVars
  }

  /** The commitment a rule and a descriptor earn together: what a contract box
    * carries in its proposition. */
  def commitmentOf(rule: Array[Byte], descriptor: Array[Byte]): PredicateCommitment = {
    val length = ByteBuffer.allocate(4).putInt(rule.length).array()
    PredicateCommitment.fromBytes(
      Sha256(Tag ++ Array(TagVersion) ++ length ++ rule ++ descriptor)).get
  }

  /**
    * Whether `commitment` is a commitment to this rule and this descriptor.
    *
    * Total: a `null` in any place is answered `false`, because all three are
    * things a spend can fail to offer and none of them is a broken node.
    */
  def pins(commitment: PredicateCommitment, rule: Array[Byte], descriptor: Array[Byte]): Boolean =
    commitment != null && rule != null && descriptor != null &&
      commitment == commitmentOf(rule, descriptor)

  /**
    * The shape of `rule`, or `None` if these bytes do not open as a version 1
    * or version 2 statement of i64 cells, with a cube the verifier would read
    * and as many public columns as some descriptor could fill. Total.
    *
    * Both counts are unsigned on the wire and read here as signed, so one past
    * `Int.MaxValue` comes out negative and is refused with the rest. A rule with
    * no public column is refused too: it has no presence for the node to write,
    * and a descriptor lists at least one fact.
    */
  def shapeOf(rule: Array[Byte]): Option[Shape] =
    if (rule == null || rule.length < HeaderLength || !startsWithMagic(rule) ||
        rule(StatementMagic.length) < FirstStatementVersion ||
        rule(StatementMagic.length) > LastStatementVersion || rule(WidthOffset) != WidthI64) {
      None
    } else {
      val numVars = ByteBuffer.wrap(rule, NumVarsOffset, 4).getInt
      val numPublic = ByteBuffer.wrap(rule, NumPublicOffset, 4).getInt
      if (numVars < 1 || numVars > MaxNumVars ||
          numPublic < 1 || numPublic > ContextDescriptor.MaxFacts) {
        None
      } else {
        Some(Shape(numVars, numPublic))
      }
    }

  private def startsWithMagic(rule: Array[Byte]): Boolean = {
    var i = 0
    while (i < StatementMagic.length && rule(i) == StatementMagic(i)) i += 1
    i == StatementMagic.length
  }

  /**
    * Bytes the assembled statement will take: the rule, and the cells of every
    * public column. Computed from the header alone, so it can be priced and
    * bounded before any of it is allocated.
    *
    * Fits a `Long` with room for every shape [[shapeOf]] returns: 255 columns of
    * `2^32` cells of 8 bytes is under `2^43`.
    */
  def lengthOf(rule: Array[Byte], shape: Shape): Long =
    rule.length.toLong + CellBytes.toLong * shape.numPublic.toLong * shape.cellsPerColumn

  /**
    * The statement the verifier is handed: `rule`, then each fact at every cell
    * of its column, in the order given.
    *
    * The caller has checked that there is one fact per public column and that
    * [[lengthOf]] is something it is willing to allocate. Neither is checked
    * again here, and a length past what an array holds is a thrown error and not
    * a wrong statement.
    */
  def assemble(rule: Array[Byte], shape: Shape, facts: Array[Long]): Array[Byte] = {
    require(facts.length == shape.numPublic,
      s"${facts.length} facts for a rule of ${shape.numPublic} public columns")
    val out = ByteBuffer.allocate(Math.toIntExact(lengthOf(rule, shape)))
    out.put(rule)
    val cells = shape.cellsPerColumn
    var column = 0
    while (column < facts.length) {
      var cell = 0L
      while (cell < cells) {
        out.putLong(facts(column))
        cell += 1
      }
      column += 1
    }
    out.array()
  }
}
