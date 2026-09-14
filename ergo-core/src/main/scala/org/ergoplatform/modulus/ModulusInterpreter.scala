package org.ergoplatform.modulus

import org.ergoplatform.sdk.BlockchainParameters
import org.ergoplatform.settings.ChainSettings
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.wallet.protocol.Constants
import sigma.ast.{ByteArrayConstant, ErgoTree}
import sigmastate.interpreter.Interpreter.{ScriptEnv, VerificationResult}

import scala.util.{Success, Try}

/**
  * The Ergo interpreter with the Modulus predicate path in front of it.
  *
  * Nothing is removed. A box whose proposition is not a Modulus predicate
  * commitment is handed to [[ErgoInterpreter]] exactly as before, so ErgoScript is
  * bypassed rather than deleted and the diff against mainline stays small.
  *
  * Two orderings in `verify` are consensus-critical and are the reason this class
  * exists rather than a branch inside `ErgoTransaction.verifyInput`.
  *
  * '''Storage rent keeps precedence.''' Upstream implements storage rent inside
  * `ErgoInterpreter.verify`, admitting an expired box with an empty spending proof
  * and the recreated output's index in context variable 127. A Modulus box must
  * still be collectable that way, so an empty-proof spend is delegated to `super`
  * untouched and the rule is preserved verbatim rather than reimplemented.
  *
  * '''The predicate path outranks the soft-fork path.''' A Modulus proposition is
  * an `UnparsedErgoTree`, and `Interpreter.propositionFromErgoTree` turns one of
  * those into `TrueSigmaProp`, spendable by anyone, whenever the validation rule
  * that rejected it has been disabled by vote. So a predicate spend must never
  * reach the ErgoTree path at all. It does not: a non-empty proof is answered by
  * the [[PredicateVerifier]] and `super.verify` is not consulted.
  *
  * Residual window, stated rather than papered over: an empty-proof spend of a
  * Modulus box is delegated, and if upstream's storage rent check throws, upstream
  * recovers by falling through to the ErgoTree path, where a disabled rule could
  * still admit it. A fresh-genesis chain that never disables a rule cannot reach
  * this, and the durable fix is to refuse rule-disabling votes outright. See
  * `docs/devnet-run.md`.
  */
class ModulusInterpreter(params: BlockchainParameters,
                         val predicateVerifier: PredicateVerifier,
                         val proofResolver: ProofResolver = ProofResolver.empty)
  extends ErgoInterpreter(params) {

  override def verify(env: ScriptEnv,
                      exp: ErgoTree,
                      context: CTX,
                      proof: Array[Byte],
                      message: Array[Byte]): Try[VerificationResult] =
    PredicateProposition.parseVersioned(exp.bytes) match {
      case Some(_) if isStorageRentSpend(context, proof) =>
        if (rentSpendIsAnswerable(context)) super.verify(env, exp, context, proof, message)
        else Success((false, ModulusInterpreter.PredicateBaseCost))
      case Some((commitment, version)) =>
        spendingProof(version, proof) match {
          case Some(bytes) => verifyPredicate(commitment, context, bytes)
          case None        => Success((false, ModulusInterpreter.PredicateBaseCost))
        }
      case None =>
        super.verify(env, exp, context, proof, message)
    }

  /**
    * Whether upstream's storage rent check can reach a verdict on this spend.
    *
    * `ErgoInterpreter.verify` reads the recreated output's index from context
    * variable 127 and looks it up in the spending transaction. If either step
    * throws, upstream recovers by falling through to the ErgoTree path, where a
    * soft-fork-disabled rule would admit the spend with no proof at all. A
    * predicate box must never reach that path, so a rent spend upstream cannot
    * answer is refused here rather than delegated. The two steps that can throw
    * are mirrored rather than called, because upstream does not expose them.
    *
    * Not covered by a test: reaching this needs a state context
    * `Constants.StoragePeriod` above the box's creation height, and ergo-core's
    * test constants offer only a fixed-height one. Recorded in `DIVERGENCE.md`.
    */
  private def rentSpendIsAnswerable(context: CTX): Boolean =
    context.extension.values.get(Constants.StorageIndexVarId).exists { v =>
      v.value match {
        case idx: Short => idx >= 0 && idx < context.spendingTransaction.outputCandidates.length
        case _          => false
      }
    }

  /**
    * The proof this spend is actually offering.
    *
    * At [[PredicateProposition.VersionInline]] the input carries the proof, and
    * at [[PredicateProposition.VersionInlineDeflated]] it carries the proof
    * deflated, which is refused rather than trusted if it is malformed or
    * inflates past [[affordableProofBytes]]. Either way what is
    * returned is what gets verified and what gets priced, so a compressible
    * proof buys no discount. At
    * [[PredicateProposition.VersionReferenced]] it carries the proof's digest and
    * the bytes live in the block's [[BlockProofs]] section, so they are fetched
    * through the resolver and checked against the digest that named them. A
    * reference that cannot be resolved, or that resolves to bytes hashing to
    * something else, yields `None` and the spend is refused.
    */
  private def spendingProof(version: Byte, proof: Array[Byte]): Option[Array[Byte]] =
    version match {
      case PredicateProposition.VersionInline =>
        Some(proof)
      case PredicateProposition.VersionInlineDeflated =>
        ProofCompression.inflate(proof, affordableProofBytes)
      case PredicateProposition.VersionReferenced if proof.length == PredicateCommitment.Length =>
        proofResolver.resolve(proof).filter { bytes =>
          java.util.Arrays.equals(BlockProofs.proofDigest(bytes), proof)
        }
      case _ =>
        None
    }

  /**
    * The largest inflated proof this chain could ever pay for, in bytes.
    *
    * There used to be a constant here, 256 KiB, and it was the wrong shape of
    * answer. Inline eligibility is decided by the '''compressed''' length against the
    * input field's 65535 bytes, and compression ratio decays with trace depth, so
    * a fixed bound on the inflated length is not a bound on the same axis: it
    * refused the doubled `fibonacci` kernel, which deflates to 54546 and is
    * inline-eligible by the only test that matters, because it inflates to
    * 269790. Raising the constant would only move where that happens.
    *
    * The cost model already bounds this and does it exactly.
    * [[predicateVerificationCost]] charges [[PredicateBaseCost]] plus one unit
    * per [[BytesPerCostUnit]] bytes of the inflated proof, so a proof larger than
    * this cannot fit under `maxBlockCost` in any block and could never have been
    * admitted. Refusing to inflate past it therefore loses nothing legitimate,
    * while a zip bomb still pays for every byte it makes us hold.
    *
    * Deterministic across nodes: `maxBlockCost` is a voted parameter, and every
    * node validating at a height sees the same value for it.
    */
  private lazy val affordableProofBytes: Int = {
    val affordable =
      (params.maxBlockCost.toLong - ModulusInterpreter.PredicateBaseCost) *
        ModulusInterpreter.BytesPerCostUnit
    affordable.max(0L).min(Int.MaxValue.toLong).toInt
  }

  /**
    * Whether this spend has the shape upstream reserves for storage rent.
    *
    * Mirrors the condition in `ErgoInterpreter.verify` rather than calling it,
    * because the predicate path has to know when to stand aside and upstream does
    * not expose the test. Kept verbatim against
    * `ErgoInterpreter.verify` so the two cannot drift apart unnoticed.
    */
  private def isStorageRentSpend(context: CTX, proof: Array[Byte]): Boolean =
    proof.isEmpty &&
      context.extension.values.contains(Constants.StorageIndexVarId) &&
      context.preHeader.height - context.self.creationHeight >= Constants.StoragePeriod

  /**
    * Answer a predicate spend, priced by proof length. Never consults the ErgoTree.
    *
    * The statement is checked against the box before the verifier is consulted, and
    * that ordering is the rule rather than an optimisation. A verifier answers
    * "does this proof establish this statement", which is a different question from
    * "is this the statement the box was locked to". Only [[ModulusStatement.pins]]
    * answers the second, and without it a spender proves whatever they like and
    * spends a box that meant something else. So it is here, ahead of every verifier
    * and outside the reach of which one a chain names.
    *
    * A statement that does not match is refused at [[ModulusInterpreter.PredicateBaseCost]],
    * the same as a malformed proof: the work of reading the extension and hashing it
    * was still done, and a spender who submits mismatched statements should not do so
    * for free.
    */
  private def verifyPredicate(commitment: PredicateCommitment,
                              context: CTX,
                              proof: Array[Byte]): Try[VerificationResult] =
    Try {
      val statement = ModulusInterpreter.publicInputs(context.extension.values)
      if (!ModulusStatement.pins(commitment, statement)) {
        (false, ModulusInterpreter.PredicateBaseCost)
      } else {
        val ok = predicateVerifier.verify(commitment, statement, proof)
        (ok, ModulusInterpreter.predicateVerificationCost(proof.length))
      }
    }
}

object ModulusInterpreter {

  /** Context extension variable carrying the public inputs of a predicate spend.
    *
    * 0 is free: upstream reserves 126 for pay-to-script-hash and 127 for storage
    * rent, and nothing else. Public inputs live here rather than in the proof
    * because `ErgoLikeTransaction.bytesToSign` strips proofs but retains context
    * extensions, so anything here is covered by the signed message and the
    * transaction id, and a relaying node cannot alter it. */
  val PublicInputsVarId: Byte = 0

  /** Cost charged before a predicate verification is attempted at all.
    *
    * Covers the fixed part: building the context, reading the public inputs, and
    * the verifier's own setup. Charged on a refusal too, so an unresolvable
    * reference or a malformed proof is not free to submit. */
  val PredicateBaseCost: Long = ErgoInterpreter.interpreterInitCost.toLong

  /** Proof bytes bought by one cost unit, on top of [[PredicateBaseCost]]. */
  val BytesPerCostUnit: Int = 4

  /**
    * Cost of verifying a proof of `proofBytes` bytes.
    *
    * Verification time is not flat, so the price is linear in the one quantity a
    * node can read before doing any work and which cannot be lied about, the
    * proof bytes themselves. A single flat price would be wrong in both
    * directions: at the cheap case a block of large proofs stalls every
    * validator, at the expensive case honest throughput is throttled for nothing.
    *
    * Calibrated against every predicate this project has, by `devnet/Calibrate.scala`
    * on 2026-09-14: verification runs 3.2 ms to 7.9 ms, and cost efficiency runs
    * 0.053 to 0.168 microseconds per cost unit. At the worst of those a block
    * filled to the default `maxBlockCost` of 1000000 costs about '''168 ms''' of
    * verification, against a 10s block interval. Sixty times the margin it needs,
    * and conservative rather than generous, because every predicate measured is
    * cheaper per cost unit than the worst one.
    *
    * That bound is a plain sum and not an average, because block validation is
    * sequential: `ErgoState.execTransactions` walks transactions in a `cfor` with
    * early exit and `ErgoTransaction.validateStateful` folds inputs with
    * `validateSeq`, so no two verifications in a block overlap.
    *
    * An earlier note here said 1.5 ms to 40 ms and about 400 ms a block, from
    * `analysis/PROOF_SIZE.md` on 2026-09-13. That predates the commitment-shape
    * fix which took proof size from linear in trace length to square root of
    * trace cells, and no predicate measures anywhere near 40 ms now.
    */
  def predicateVerificationCost(proofBytes: Int): Long =
    PredicateBaseCost + math.ceil(proofBytes.toDouble / BytesPerCostUnit).toLong

  /**
    * Build an interpreter running the verifier `chain` asks for.
    *
    * The verifier is named rather than ambient: see [[ModulusVerifier.forChain]]
    * for why a node that cannot supply the named one refuses every predicate
    * spend instead of substituting its own.
    *
    * `resolver` defaults to resolving nothing, which refuses a referenced spend
    * rather than guessing at it. Pass one where the block's proofs section is in
    * hand.
    */
  def apply(params: BlockchainParameters,
            chain: ChainSettings,
            resolver: ProofResolver = ProofResolver.empty): ModulusInterpreter =
    new ModulusInterpreter(params, ModulusVerifier.forChain(chain), resolver)

  /** Public inputs from a context extension, or empty if the spend declares none.
    *
    * Total: a missing variable and a variable of the wrong type both yield an
    * empty statement, which the verifier is then free to reject. */
  def publicInputs(values: scala.collection.Map[Byte, sigma.ast.EvaluatedValue[_ <: sigma.ast.SType]]): Array[Byte] =
    values.get(PublicInputsVarId) match {
      case Some(ByteArrayConstant(coll)) => coll.toArray
      case _ => Array.emptyByteArray
    }
}
