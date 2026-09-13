package org.ergoplatform.settings

import org.ergoplatform.validation.RuleStatusSerializer
import org.ergoplatform.serialization.ErgoSerializer
import scorex.util.serialization.{Reader, Writer}
import sigma.serialization.{ConstantStore, SigmaByteReader, SigmaByteWriter}

case class ErgoValidationSettingsUpdate(rulesToDisable: Seq[Short],
                                        statusUpdates: Seq[(Short, sigma.validation.RuleStatus)]) {

  def ++(that: ErgoValidationSettingsUpdate): ErgoValidationSettingsUpdate = {
    val newRules = (rulesToDisable ++ that.rulesToDisable).distinct.sorted
    val nonReplacedStatusUpdates = statusUpdates.filter(s => !that.statusUpdates.exists(_._1 == s._1))
    val newStatusUpdates = (nonReplacedStatusUpdates ++ that.statusUpdates).sortBy(_._1)
    ErgoValidationSettingsUpdate(newRules, newStatusUpdates)
  }
}

object ErgoValidationSettingsUpdate {
  val empty: ErgoValidationSettingsUpdate = ErgoValidationSettingsUpdate(Seq(), Seq())
}

object ErgoValidationSettingsUpdateSerializer extends ErgoSerializer[ErgoValidationSettingsUpdate] {

  private val FirstRule = sigma.validation.ValidationRules.FirstRuleId

  override def serialize(obj: ErgoValidationSettingsUpdate, w: Writer): Unit = {
    val sigmaWriter = new SigmaByteWriter(w, None, None, None)
    w.putUInt(obj.rulesToDisable.length.toLong)
    obj.rulesToDisable.foreach { r =>
      w.putUShort(r.toInt)
    }

    w.putUInt(obj.statusUpdates.length.toLong)
    obj.statusUpdates.foreach { r =>
      w.putUShort(r._1 - FirstRule)
      RuleStatusSerializer.serialize(r._2, sigmaWriter)
    }
  }

  override def parse(r: Reader): ErgoValidationSettingsUpdate = {
    val sigmaReader = new SigmaByteReader(r, new ConstantStore(), resolvePlaceholdersToConstants = false)
    val disabledRulesNum = r.getUInt().toInt
    val disabledRules = (0 until disabledRulesNum).map { _ =>
      r.getUShort().toShort
    }
    disabledRules.foreach { rd =>
      require(ValidationRules.rulesSpec.get(rd).forall(_.mayBeDisabled),
        s"Trying to deactivate rule $rd, that may not be disabled")
    }
    val statusUpdatesNum = r.getUInt().toInt
    val parsed = (0 until statusUpdatesNum).map { _ =>
      val ruleId = (r.getUShort() + FirstRule).toShort
      val status = RuleStatusSerializer.parse(sigmaReader)
      ruleId -> status
    }
    parsed.foreach { case (ruleId, status) =>
      require(status == sigma.validation.EnabledRule,
        s"Trying to set sigma rule $ruleId to $status, which Modulus does not admit. " +
          "A Modulus proposition is an UnparsedErgoTree, and a sigma rule that no longer " +
          "rejects one makes Interpreter.propositionFromErgoTree return TrueSigmaProp: " +
          "every predicate box on the chain becomes spendable by anyone, with no proof. " +
          "Recorded in DIVERGENCE.md.")
    }
    ErgoValidationSettingsUpdate(disabledRules, parsed)
  }

}
