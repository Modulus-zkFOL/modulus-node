package org.ergoplatform.modulus

import scorex.crypto.hash.Blake2b256
import scorex.util.encode.Base16

import java.io.File
import scala.io.Source
import scala.util.{Failure, Success, Try}

/**
  * A [[PredicateVerifier]] that accepts exactly the triples it was given and
  * rejects everything else.
  *
  * It exists so the chain surgery in Phase 3 can be built and tested before the
  * Rust zkFOL verifier is wired in behind the same interface. It is a stand in
  * for a verifier, not a weakened one: it proves nothing and must never run on a
  * network that is meant to hold value.
  *
  * Comparison is over all three components, so a proof valid for one commitment
  * or one set of public inputs is rejected against any other.
  */
final class TestVectorPredicateVerifier(
    private val accepted: Set[(Seq[Byte], Seq[Byte], Seq[Byte])]) extends PredicateVerifier {

  override def verify(commitment: PredicateCommitment,
                      publicInputs: Array[Byte],
                      proof: Array[Byte]): Boolean =
    commitment != null && publicInputs != null && proof != null &&
      accepted.contains((commitment.bytes.toSeq, publicInputs.toSeq, proof.toSeq))

  /** Number of accepted triples, for tests and logging. */
  def size: Int = accepted.size

  /**
    * `test-vectors:` and a digest of every accepted triple.
    *
    * The triples are sorted and length prefixed before hashing, so the id is a
    * function of the accepted set alone: two nodes that loaded the same vectors
    * in a different order agree, and one extra or missing vector does not.
    */
  override lazy val id: String = {
    val sorted = accepted.toSeq
      .map { case (c, pi, pr) => Seq(c, pi, pr) }
      .sortBy(fields => fields.map(f => Base16.encode(f.toArray)).mkString(" "))
    val payload = sorted.flatten.flatMap { field =>
      java.nio.ByteBuffer.allocate(4).putInt(field.length).array().toSeq ++ field
    }
    s"test-vectors:${Base16.encode(Blake2b256(payload.toArray))}"
  }
}

object TestVectorPredicateVerifier {

  /** Build a verifier accepting exactly these (commitment, publicInputs, proof) triples. */
  def apply(vectors: (PredicateCommitment, Array[Byte], Array[Byte])*): TestVectorPredicateVerifier =
    new TestVectorPredicateVerifier(
      vectors.map { case (c, pi, p) => (c.bytes.toSeq, pi.toSeq, p.toSeq) }.toSet)

  /** A verifier that rejects everything. */
  val rejectAll: TestVectorPredicateVerifier = apply()

  /** Name of the vectors file a node loads from its data directory at startup. */
  val FileName: String = "modulus-test-vectors.txt"

  /**
    * Load vectors from a file: one per line, three Base16 fields separated by
    * whitespace, being commitment, public inputs and proof. Blank lines and lines
    * starting with `#` are ignored. Public inputs and proof may be empty, written
    * as `-`.
    *
    * Deliberately not JSON: the format has to be read identically by every node on
    * the network, and three hex fields per line leaves nothing to interpret.
    */
  def fromFile(file: File): Try[TestVectorPredicateVerifier] = Try {
    val source = Source.fromFile(file, "UTF-8")
    val lines = try source.getLines().toList finally source.close()

    val vectors = lines.zipWithIndex.flatMap { case (raw, i) =>
      val line = raw.trim
      if (line.isEmpty || line.startsWith("#")) {
        None
      } else {
        line.split("\\s+").toList match {
          case c :: pi :: pr :: Nil =>
            // Matched rather than folded: `Try.fold` arrived in Scala 2.12 and
            // ergo-core cross-builds to 2.11.
            val commitment = PredicateCommitment.fromBytes(hex(c, i, "commitment")) match {
              case Success(parsed) => parsed
              case Failure(e) =>
                throw new IllegalArgumentException(s"line ${i + 1}: ${e.getMessage}")
            }
            Some((commitment.bytes.toSeq, hex(pi, i, "public inputs").toSeq, hex(pr, i, "proof").toSeq))
          case other =>
            throw new IllegalArgumentException(
              s"line ${i + 1}: expected 3 whitespace separated fields, got ${other.size}")
        }
      }
    }.toSet

    new TestVectorPredicateVerifier(vectors)
  }

  private def hex(field: String, line: Int, name: String): Array[Byte] =
    if (field == "-") {
      Array.emptyByteArray
    } else {
      Base16.decode(field) match {
        case Success(bytes) => bytes
        case Failure(_) =>
          throw new IllegalArgumentException(s"line ${line + 1}: $name is not Base16: $field")
      }
    }
}
