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
                         val proofResolver: ProofResolver = ProofResolver.empty,
                         val contractsFromHeight: Option[Int] = None)
  extends ErgoInterpreter(params) {

  /**
    * Whether a contract box is read as one at the height this spend is validated
    * at: the chain's `contractsFromHeight`, as `ChainSettings.contractsAt` says it.
    *
    * `None` is never, and is the default, so an interpreter built without the
    * setting knows contract boxes no better than a node before them did.
    */
  private def contractsAt(context: CTX): Boolean =
    contractsFromHeight.exists(context.preHeader.height >= _)

  override def verify(env: ScriptEnv,
                      exp: ErgoTree,
                      context: CTX,
                      proof: Array[Byte],
                      message: Array[Byte]): Try[VerificationResult] =
    PredicateProposition.parseWhere(contractsAt(context))(exp.bytes) match {
      case Some(_) if isStorageRentSpend(context, proof) =>
        if (rentSpendIsAnswerable(context)) super.verify(env, exp, context, proof, message)
        else Success((false, ModulusInterpreter.PredicateBaseCost))
      case Some((commitment, version)) =>
        spendingProof(version, proof) match {
          case Some(bytes) if PredicateProposition.isContract(version) =>
            verifyContract(env, commitment, context, bytes, message)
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
    *
    * A contract box carries its proof one of the same two ways:
    * [[PredicateProposition.VersionContract]] deflated in the input, and
    * [[PredicateProposition.VersionContractReferenced]] by digest. What differs
    * for a contract is the statement, not where the proof is found. A contract
    * that asks for signatures carries them in front of its proof in these same
    * bytes ([[ContractSignatures]]), so they are deflated or named by digest
    * with it, and this method does not know they are there.
    */
  private def spendingProof(version: Byte, proof: Array[Byte]): Option[Array[Byte]] =
    version match {
      case PredicateProposition.VersionInline =>
        Some(proof)
      case PredicateProposition.VersionInlineDeflated | PredicateProposition.VersionContract =>
        ProofCompression.inflate(proof, affordableProofBytes)
      case v if PredicateProposition.isReferenced(v) && proof.length == PredicateCommitment.Length =>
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
    *
    * The statement of a contract spend is held to the same number, for the same
    * reason: it is priced at the same rate, so one longer than this could not be
    * paid for either, and the node is the one who would allocate it.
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

  /**
    * Answer a contract spend: the statement is the node's to write, from the rule
    * and descriptor the box committed to and the transaction spending it. Never
    * consults the ErgoTree. `docs/contracts-design.md` section 4.3.
    *
    * In order, and each a refusal at [[ModulusInterpreter.PredicateBaseCost]] if it
    * fails:
    *
    *  1. The rule and the descriptor the spend carries are the ones the box is
    *     locked to ([[ContractStatement.pins]]). As for an ordinary statement this
    *     comes before anything is parsed, so nothing a spender wrote is read
    *     except to hash it.
    *  1. The descriptor is one ([[ContextDescriptor.parse]]).
    *  1. The rule opens as a statement, and has one public column for each fact
    *     the descriptor lists ([[ContractStatement.shapeOf]]).
    *  1. The statement that would result is one a block could pay for. This is
    *     decided from the header alone and before a byte of it is allocated: a
    *     rule can declare a cube of `2^32` rows in the eighteen bytes it takes to
    *     say so.
    *
    *  1. What the spend carried holds a slot for each signature the descriptor
    *     asks about, and every slot that says signed is: [[signedFor]].
    *
    * Then the facts are evaluated against this spend ([[ContextFacts]]), written
    * after the rule ([[ContractStatement.assemble]]), and the proof is verified
    * against the result. The spender has supplied no public cell, so a proof made
    * for one transaction does not open the box for another that differs in any
    * fact the descriptor names.
    *
    * '''What the verifier is told the commitment is.''' [[PredicateVerifier.verify]]
    * takes a commitment and a statement, and the native one checks that the first
    * is the digest of the second. For a contract the box's 32 bytes are not that:
    * they commit to the rule and the descriptor, and were checked against them in
    * step 1. So the verifier is handed the digest of the statement assembled
    * here, which is a true answer to the question it asks and leaves the trait
    * and the library as they are.
    *
    * Priced by the proof and by the statement. The cells are not in the
    * transaction, so nothing else charges for them, and a rule's author chooses
    * how many there are. Each signature checked is charged what the sigma
    * verifier says it cost, which is what it charges a pay-to-public-key input.
    *
    * @param carried what the input or the block's proofs section held for this
    *                spend: its signature slots, if its descriptor asks for any,
    *                and then its proof
    */
  private def verifyContract(env: ScriptEnv,
                             commitment: PredicateCommitment,
                             context: CTX,
                             carried: Array[Byte],
                             message: Array[Byte]): Try[VerificationResult] =
    Try {
      val rule = ModulusInterpreter.publicInputs(context.extension.values)
      val descriptorBytes = ModulusInterpreter.contextDescriptor(context.extension.values)
      val answerable =
        if (!ContractStatement.pins(commitment, rule, descriptorBytes)) {
          None
        } else {
          for {
            descriptor <- ContextDescriptor.parse(descriptorBytes)
            shape <- ContractStatement.shapeOf(rule)
            if shape.numPublic == descriptor.facts.length
            if ContractStatement.lengthOf(rule, shape) <= affordableProofBytes
            parts <- ContractSignatures.split(carried, descriptor.signatures)
            spend = SpendView.of(context)
            checked <- signedFor(env, context, message, ContextFacts.signers(descriptor, spend), parts.slots)
          } yield (
            ContractStatement.assemble(rule, shape, ContextFacts.of(descriptor, spend, checked._1)),
            parts.proof,
            checked._2)
        }
      answerable match {
        case Some((statement, proof, signatureCost)) =>
          val ok = predicateVerifier.verify(ModulusStatement.commitmentOf(statement), statement, proof)
          (ok, Math.addExact(
            ModulusInterpreter.contractVerificationCost(proof.length, statement.length), signatureCost))
        case None =>
          (false, ModulusInterpreter.PredicateBaseCost)
      }
    }

  /**
    * Which signature entries of a descriptor this spend is signed for, and what
    * checking that cost. `named(j)` is the key entry `j` names and `slots(j)`
    * what the spend carried for it.
    *
    * A slot that is absent is not signed, and costs nothing. A slot that is
    * present has to be right, or the answer is `None` and the spend is refused:
    * its entry names a key, the slot's key is that one ([[KeyId.of]]), the
    * bytes are a point, and the signature is one the sigma verifier accepts for
    * that key over `message`, the transaction's bytes to sign.
    *
    * The verifier is the one a pay-to-public-key input of this transaction
    * would get, `ErgoInterpreter.verify` over the proposition such a box
    * carries, and it is asked with this input's context. So a signature is
    * good here exactly when it would be good there, costs what it would cost
    * there, and a wallet that signs the transaction has made one. It is never
    * the storage rent path: that is for an empty proof, and a signature is 56
    * bytes.
    */
  private def signedFor(env: ScriptEnv,
                        context: CTX,
                        message: Array[Byte],
                        named: IndexedSeq[Option[KeyId]],
                        slots: IndexedSeq[Option[ContractSignatures.Slot]]): Option[(IndexedSeq[Boolean], Long)] = {
    val signed = new Array[Boolean](slots.length)
    var cost = 0L
    var sound = true
    var j = 0
    while (sound && j < slots.length) {
      slots(j) match {
        case None =>
          signed(j) = false
        case Some(slot) =>
          val spent = for {
            key <- named(j)
            if KeyId.of(slot.key).contains(key)
            proposition <- ContractSignatures.propositionOf(slot.key)
            answer <- super.verify(env, proposition, context, slot.signature, message).toOption
            if answer._1
          } yield answer._2
          spent match {
            case Some(units) =>
              signed(j) = true
              cost = Math.addExact(cost, units)
            case None =>
              sound = false
          }
      }
      j += 1
    }
    if (sound) Some((signed.toIndexedSeq, cost)) else None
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

  /** Context extension variable carrying the context descriptor of a contract
    * spend. On such a spend variable 0 carries the rule, the statement without
    * its public cells, since the node writes those.
    *
    * 1 is free for the reason 0 was, and is covered by the signed message and
    * the transaction id in the same way. Nothing reads it on the spend of a box
    * that is not a contract. */
  val ContextDescriptorVarId: Byte = 1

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
    * Cost of verifying a contract spend: the proof as any other, and the
    * statement the node assembled at the same rate.
    *
    * An ordinary statement rides in the transaction, where the block's size
    * limit bounds it. A contract's public cells do not: the node writes
    * `2^num_vars` of them for every fact, from a header the box's author chose,
    * and the verifier reads every one. So they are charged here, and the rule's
    * own bytes with them, because what is hashed and handed over is the whole
    * statement.
    *
    * The rate is the proof's for want of a measurement that says otherwise. It
    * bounds what a block can make a node assemble, at about 4 MB for the stock
    * `maxBlockCost`, and is not a calibration of the work.
    */
  def contractVerificationCost(proofBytes: Int, statementBytes: Int): Long =
    predicateVerificationCost(proofBytes) +
      math.ceil(statementBytes.toDouble / BytesPerCostUnit).toLong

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
    new ModulusInterpreter(params, ModulusVerifier.forChain(chain), resolver, chain.contractsFromHeight)

  /** Public inputs from a context extension, or empty if the spend declares none.
    *
    * Total: a missing variable and a variable of the wrong type both yield an
    * empty statement, which the verifier is then free to reject. */
  def publicInputs(values: scala.collection.Map[Byte, sigma.ast.EvaluatedValue[_ <: sigma.ast.SType]]): Array[Byte] =
    bytesOf(values, PublicInputsVarId)

  /** The context descriptor from a context extension, or empty if the spend
    * carries none. Total, as [[publicInputs]] is. */
  def contextDescriptor(values: scala.collection.Map[Byte, sigma.ast.EvaluatedValue[_ <: sigma.ast.SType]]): Array[Byte] =
    bytesOf(values, ContextDescriptorVarId)

  private def bytesOf(values: scala.collection.Map[Byte, sigma.ast.EvaluatedValue[_ <: sigma.ast.SType]],
                      id: Byte): Array[Byte] =
    values.get(id) match {
      case Some(ByteArrayConstant(coll)) => coll.toArray
      case _ => Array.emptyByteArray
    }
}
