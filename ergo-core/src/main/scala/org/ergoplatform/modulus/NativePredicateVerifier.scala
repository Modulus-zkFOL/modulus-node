package org.ergoplatform.modulus

import com.sun.jna.{Library, Native}

import java.io.File
import java.nio.ByteBuffer
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}

/** The C ABI the zkFOL shared object exports, as JNA sees it.
  *
  * Lengths are `long` because the library declares them `u64` rather than `size_t`,
  * so the width is the same on every platform and nothing has to be guessed.
  */
private[modulus] trait ZkFolLibrary extends Library {

  /** 1 if the proof establishes the statement, 0 otherwise. Never throws, never
    * blocks on a timer, and answers 0 for anything it cannot read. */
  def zkfol_verify(statement: Array[Byte], statementLen: Long,
                   proof: Array[Byte], proofLen: Long): Int

  /** The identity of the rules the library applies: its statement format and the
    * backend it verifies with. Owned by the library and never freed here. */
  def zkfol_verifier_id(): String
}

/**
  * The real verifier: zkFOL's Zinc+ verification, in this process, over JNA.
  *
  * The library is loaded once at construction and a failure there is a startup
  * failure rather than a verdict, which is the right place for it: a node that
  * cannot load its verifier should say so and not start, not answer every spend
  * with a shrug. Past construction nothing here throws, because
  * [[PredicateVerifier]] treats a throw as a broken verifier rather than an
  * invalid proof, and a spender must not be able to provoke one.
  *
  * '''Why this checks the commitment as well.''' [[ModulusInterpreter]] already
  * refuses a spend whose statement does not hash to the box, ahead of any
  * verifier. This checks it again, for one hash against milliseconds of
  * verification, because the trait promises an answer about a commitment and a
  * verifier that ignored its first argument would be lying about what it
  * verified. Both call [[ModulusStatement.pins]], so there is one rule and not
  * two that can drift.
  *
  * '''What the public inputs are.''' The statement bytes as `Zkfol.Uair.Wire`
  * writes them: the spec and the public columns, no witness. The library parses
  * them, rebuilds the spec, the public trace and the protocol parameters, and
  * verifies. Rebuilding the parameters is what lets a verifier work from the
  * statement alone, since zkFOL's setup derives them from the cube width, the
  * column count and the row length with no randomness in it.
  */
final class NativePredicateVerifier private (library: ZkFolLibrary) extends PredicateVerifier {

  override lazy val id: String = s"zkfol-native:${library.zkfol_verifier_id()}"

  override def verify(commitment: PredicateCommitment,
                      publicInputs: Array[Byte],
                      proof: Array[Byte]): Boolean =
    publicInputs != null && proof != null &&
      publicInputs.nonEmpty && proof.nonEmpty &&
      ModulusStatement.pins(commitment, publicInputs) &&
      NativePredicateVerifier.carriesItsCells(publicInputs) &&
      library.zkfol_verify(publicInputs, publicInputs.length.toLong,
        proof, proof.length.toLong) == 1
}

object NativePredicateVerifier {

  /** Base name of the shared object, without the platform's prefix or suffix. */
  val LibraryName: String = "zkfol_zinc_plus"

  /** Where an operator may name the library outright, when it is not on the
    * usual search path. Read here rather than from `ErgoSettings` because the
    * library is a property of the machine, not of the chain. */
  val PathProperty: String = "zkfol.library"

  /** Where a statement's header ends: magic, version, `num_vars`, `num_cols`,
    * `num_public` and the cell width. */
  private val HeaderLength: Int = 18
  private val NumVarsOffset: Int = 5
  private val NumPublicOffset: Int = 13

  /** Bytes one public cell takes, and the widest cube the library reads. */
  private val CellBytes: Int = 8
  private val MaxNumVars: Int = 32

  /**
    * Whether the bytes after `statement`'s header could hold the public cells
    * that header declares: `num_public` columns of `2^num_vars` cells of eight
    * bytes. A bound and not a parse: the sections that come before the cells
    * take bytes too, and are counted here as if they were room.
    *
    * The library reserves those columns before it reads them, from the two
    * counts in the header and nothing else. A statement of forty-two bytes,
    * forty-six at statement version 2, that declares a cube of `2^32` rows, or
    * four billion columns, asks it for tens of gigabytes, and an allocation that
    * fails in the library is not a refusal: it aborts the process, which here is
    * the node. A box can be locked to the digest of any bytes, so whoever wants
    * to can put such a statement in front of every node that validates their
    * transaction. Measured, with the shapes that do it, in
    * `docs/verifier-boundary.md` section 6.1.
    *
    * So the two counts are read here first, and a statement that does not carry
    * what it declares never reaches the library. '''No verdict changes.''' The
    * library refuses every such statement itself, when it survives asking: it
    * reads the cells after reserving them and answers 0 when they run out, and
    * it refuses `num_vars` outside 1 to 32 before reserving anything. What is
    * left through is bounded by the statement's own length, which the
    * transaction's size bounds.
    *
    * The shift is on the bytes that remain and not on the count, so neither can
    * overflow: `num_public` is unsigned on the wire and may be four billion.
    */
  private[modulus] def carriesItsCells(statement: Array[Byte]): Boolean =
    statement != null && statement.length >= HeaderLength && {
      val numVars = ByteBuffer.wrap(statement, NumVarsOffset, 4).getInt
      val numPublic = ByteBuffer.wrap(statement, NumPublicOffset, 4).getInt & 0xffffffffL
      numVars >= 1 && numVars <= MaxNumVars &&
        numPublic <= (((statement.length - HeaderLength) / CellBytes).toLong >> numVars)
    }

  /** Load by name, from `jna.library.path`, `java.library.path` and the system's
    * own search path, or from [[PathProperty]] when that is set. */
  def load(): Try[NativePredicateVerifier] =
    Option(System.getProperty(PathProperty)).map(p => loadFrom(new File(p))).getOrElse(byName(LibraryName))

  /** Load a named file, so a test or an operator can point at one exactly. */
  def loadFrom(library: File): Try[NativePredicateVerifier] = byName(library.getAbsolutePath)

  /**
    * `LinkageError` is caught by name because `Try` does not catch it.
    *
    * A missing shared object surfaces as `UnsatisfiedLinkError`, which is an
    * `Error` and so not `NonFatal`, so `Try` rethrows it. Wrapping the load in
    * `Try` therefore did the opposite of what it looked like: instead of falling
    * back to the stub, every node without the library died at startup with a
    * stack trace, which is every node today. Caught on the devnet, not in a
    * unit test, because a unit test that had the library would never have seen
    * it. Genuinely fatal errors still propagate.
    */
  private def byName(name: String): Try[NativePredicateVerifier] =
    try {
      Success(new NativePredicateVerifier(Native.load(name, classOf[ZkFolLibrary])))
    } catch {
      case e: LinkageError => Failure(new IllegalStateException(s"cannot load $name", e))
      case NonFatal(e) => Failure(e)
    }
}
