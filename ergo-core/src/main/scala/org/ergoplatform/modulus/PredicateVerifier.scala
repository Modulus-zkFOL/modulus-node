package org.ergoplatform.modulus

import scorex.util.encode.Base16

import scala.util.{Failure, Success, Try}

/**
  * Commitment to a first order logic predicate, as it appears in the proposition
  * slot of a Modulus box. It is an opaque fixed-width byte string as far as the
  * node is concerned: only the zkFOL verifier interprets it.
  *
  * Constructed through [[PredicateCommitment.fromBytes]] so the width invariant
  * holds everywhere, and compared by value rather than by reference because it
  * crosses module boundaries.
  */
final class PredicateCommitment private (val bytes: Array[Byte]) {

  override def equals(other: Any): Boolean = other match {
    case that: PredicateCommitment => java.util.Arrays.equals(bytes, that.bytes)
    case _ => false
  }

  override def hashCode(): Int = java.util.Arrays.hashCode(bytes)

  override def toString: String = s"PredicateCommitment(${Base16.encode(bytes)})"
}

object PredicateCommitment {

  /** Width of a commitment in bytes. Fixed, so a Modulus proposition is fixed width too. */
  val Length: Int = 32

  /** The only way to build a commitment. Total: never throws. */
  def fromBytes(bs: Array[Byte]): Try[PredicateCommitment] =
    if (bs == null) {
      Failure(new IllegalArgumentException("predicate commitment is null"))
    } else if (bs.length != Length) {
      Failure(new IllegalArgumentException(
        s"predicate commitment must be $Length bytes, got ${bs.length}"))
    } else {
      Success(new PredicateCommitment(bs.clone()))
    }
}

/**
  * The seam between Modulus consensus and zkFOL proof verification.
  *
  * A Modulus box is locked by a [[PredicateCommitment]]. To spend it the spender
  * supplies a proof and the public inputs it was produced against, and this
  * answers the single question consensus cares about: does the proof show that
  * the committed predicate holds on those public inputs.
  *
  * Contract, all of which the consensus path depends on:
  *
  *  - '''Total.''' Every call returns `true` or `false` for every input,
  *    including malformed proofs and public inputs. It must not hang. In
  *    particular an implementation must not impose a timeout: two nodes whose
  *    timers disagree would reach different verdicts on the same transaction,
  *    which is a chain split. See `docs/verifier-boundary.md`.
  *  - '''Deterministic.''' The same triple yields the same answer on every node,
  *    every run, every platform. No clocks, no randomness, no ambient state.
  *  - '''Pure.''' No observable side effects, so a verdict may be cached and
  *    calls may be reordered or skipped.
  *  - '''Throwing means broken, not invalid.''' A thrown exception signals that
  *    the verifier itself failed, never that the proof was rejected. Callers
  *    treat it as fail-closed (the transaction is refused) but it is a fault to
  *    be reported, not a normal outcome.
  *
  * Latency budget: single digit milliseconds per call on commodity hardware.
  * The budget is a design constraint, not a measured figure; nothing in this
  * repository has yet measured a real zkFOL proof.
  */
trait PredicateVerifier {

  /**
    * Stable identity of the rules this verifier applies.
    *
    * Which verifier a node runs is consensus: two nodes whose verifiers answer
    * some spend differently have split the chain. So the chain names the id it
    * expects in `ChainSettings.predicateVerifierId` and
    * [[ModulusVerifier.forChain]] hands out a verifier only on a match, which
    * turns a silent disagreement into a loud refusal.
    *
    * The id must cover everything that changes a verdict and nothing else: two
    * verifiers sharing an id must agree on every triple.
    */
  def id: String

  /**
    * @param commitment   the predicate the spent box is locked by
    * @param publicInputs canonical encoding of the statement being proved
    * @param proof        the zkFOL proof bytes, at most 65535 (the ceiling of the
    *                     input proof field, measured in the surgery map)
    * @return true if and only if the proof verifies against this commitment and
    *         these public inputs
    */
  def verify(commitment: PredicateCommitment,
             publicInputs: Array[Byte],
             proof: Array[Byte]): Boolean
}
