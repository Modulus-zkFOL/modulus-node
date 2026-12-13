package org.ergoplatform.modulus

import scorex.util.encode.Base16

import java.io.File
import scala.io.Source
import scala.util.{Failure, Success, Try}

/**
  * Contract spends zkFOL built, for the specs that hold the node to them.
  *
  * Written by `analysis/contract_vectors.exs` in the zkFOL repository, one record
  * per line: name, rule, descriptor, commitment, the facts in decimal, the SHA-256
  * of the statement, and the proof under raw DEFLATE.
  *
  *  - `vest-continue`, `vest-continue-later`, `vest-close`: three spends of one
  *    vesting box, `docs/contracts-design.md` section 8. Their facts are numbers
  *    standing in for hashes, so no transaction built here has them.
  *  - `no-facts`: the same relation bound to nothing, the presence alone.
  *  - `whole-value`: a box whose whole value moves to output 0. Its facts are two
  *    values, so a test can build the transaction they are true of.
  *  - `signed-whole`: that rule with a signature asked for as well, of the key
  *    whose secret is 1, named in the descriptor.
  *  - `signed-register`: the same rule bytes, the key being whichever one the
  *    box's `R4` names. The proof in each is the proof alone: a test puts the
  *    signature slot in front of it ([[ContractSignatures]]).
  *  - `signed-or-late`: a rule that asks about that key's signature and is spent
  *    without it, down a clause a height opens. Its proof was made at "not
  *    signed".
  *  - `escrow-release`, `escrow-release-arbiter`, `escrow-refund`,
  *    `escrow-refund-arbiter`, `escrow-reclaim`: one escrow box settled each way
  *    it can be, `docs/contracts-design.md` section 16. Their facts are those of
  *    the box and the transactions `EscrowSpec` builds, hashes included, so that
  *    spec spends the box with these proofs.
  *
  * These are written by zkFOL 0.7.0, so every rule here is a version 2 statement
  * and every proof is one the library that says `zkfol-statement-v2` verifies.
  * [[versionOne]] is the one record kept from before: `whole-value` as zkFOL
  * 0.5.0 wrote it, a version 1 rule and its proof, the `whole-value` line of
  * this file at commit `4eb0774` byte for byte. It is there for the specs that
  * hold what the node does with the version its verifier does not read.
  */
object ContractVectors {

  /** More than twice the largest proof here, inflated. */
  private val Roomy: Int = 1024 * 1024

  final case class Vector(name: String,
                          rule: Array[Byte],
                          descriptor: Array[Byte],
                          commitment: PredicateCommitment,
                          facts: Seq[Long],
                          statementDigest: Array[Byte],
                          deflatedProof: Array[Byte]) {

    /** The proof as the verifier takes it. */
    lazy val proof: Array[Byte] = ProofCompression.inflate(deflatedProof, Roomy).get

    /** The statement a node assembles for this spend, by the node's own code. */
    lazy val statement: Array[Byte] =
      ContractStatement.assemble(rule, ContractStatement.shapeOf(rule).get, facts.toArray)
  }

  private def hex(s: String): Array[Byte] = Base16.decode(s).get

  lazy val all: Seq[Vector] = read("/modulus/contract-vectors.txt")

  /** `whole-value` under a version 1 rule. Same facts, same descriptor, and so
    * the same transactions as [[named]]`("whole-value")`; another rule, another
    * commitment and another proof. */
  lazy val versionOne: Vector = read("/modulus/contract-vector-v1.txt").head

  private def read(resource: String): Seq[Vector] = {
    // Not Source.fromResource, which arrived in 2.12 and this module builds to 2.11
    val source = Source.fromInputStream(getClass.getResourceAsStream(resource), "UTF-8")
    try {
      source.getLines().filter(_.trim.nonEmpty).map { line =>
        val Array(name, rule, descriptor, commitment, facts, statement, proof) = line.trim.split(" ")
        Vector(name, hex(rule), hex(descriptor), PredicateCommitment.fromBytes(hex(commitment)).get,
          facts.split(",").map(_.toLong).toList, hex(statement), hex(proof))
      }.toList
    } finally source.close()
  }

  def named(name: String): Vector = all.find(_.name == name).get

  /** The three spends of the vesting box. */
  lazy val vesting: Seq[Vector] = all.filter(_.name.startsWith("vest-"))

  /** The zkFOL shared object, where a run names one:
    *
    * {{{
    *   ZKFOL_LIBRARY=<zkfol>/native/zkfol_zinc_plus/target/release/libzkfol_zinc_plus.so
    * }}}
    *
    * `None` where it is unset or not a file, and a spec then cancels the cases
    * that need a real verifier and does not pass them.
    */
  lazy val library: Option[Try[NativePredicateVerifier]] =
    sys.env.get("ZKFOL_LIBRARY").map(new File(_)).filter(_.isFile)
      .map(NativePredicateVerifier.loadFrom)

  /** What to say when a case needs the library and has none. */
  val NoLibrary: String = "ZKFOL_LIBRARY is unset or not a file"

  /** The loaded verifier, the reason there is none, or the reason it would not load. */
  def nativeVerifier: Either[String, NativePredicateVerifier] = library match {
    case None => Left(NoLibrary)
    case Some(Success(loaded)) => Right(loaded)
    case Some(Failure(e)) => throw new IllegalStateException("cannot load ZKFOL_LIBRARY", e)
  }
}
