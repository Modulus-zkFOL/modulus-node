package org.ergoplatform.modulus

import org.ergoplatform.sdk.BlockchainParameters
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.wallet.protocol.Constants
import sigma.ast.{ByteArrayConstant, ErgoTree}
import sigmastate.interpreter.Interpreter.{ScriptEnv, VerificationResult}

import scala.util.Try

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
                         val predicateVerifier: PredicateVerifier)
  extends ErgoInterpreter(params) {

  override def verify(env: ScriptEnv,
                      exp: ErgoTree,
                      context: CTX,
                      proof: Array[Byte],
                      message: Array[Byte]): Try[VerificationResult] =
    PredicateProposition.parse(exp.bytes) match {
      case Some(commitment) if !isStorageRentSpend(context, proof) =>
        verifyPredicate(commitment, context, proof)
      case _ =>
        super.verify(env, exp, context, proof, message)
    }

  /**
    * Whether this spend has the shape upstream reserves for storage rent.
    *
    * Mirrors the condition in `ErgoInterpreter.verify` rather than calling it,
    * because the predicate path has to know when to stand aside and upstream does
    * not expose the test. `ModulusInterpreterSpec` pins both halves so the two
    * cannot drift apart unnoticed.
    */
  private def isStorageRentSpend(context: CTX, proof: Array[Byte]): Boolean =
    proof.isEmpty &&
      context.extension.values.contains(Constants.StorageIndexVarId) &&
      context.preHeader.height - context.self.creationHeight >= Constants.StoragePeriod

  /** Answer a predicate spend, charging a flat cost. Never consults the ErgoTree. */
  private def verifyPredicate(commitment: PredicateCommitment,
                              context: CTX,
                              proof: Array[Byte]): Try[VerificationResult] =
    Try {
      val publicInputs = ModulusInterpreter.publicInputs(context.extension.values)
      val ok = predicateVerifier.verify(commitment, publicInputs, proof)
      (ok, ModulusInterpreter.PredicateVerificationCost)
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

  /** Cost charged for one predicate verification.
    *
    * Provisional. Chosen as `ErgoInterpreter.interpreterInitCost`, which caps a
    * block at 100 predicate spends against the default `maxBlockCost` of 1000000.
    * A zkFOL proof verifies in time essentially independent of its predicate, so
    * a flat cost is the right shape; the magnitude needs a measured verification
    * latency and is revisited in Phase 4. */
  val PredicateVerificationCost: Long = ErgoInterpreter.interpreterInitCost.toLong

  /** Build an interpreter using the verifier installed on this node. */
  def apply(params: BlockchainParameters): ModulusInterpreter =
    new ModulusInterpreter(params, ModulusVerifier.active)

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
