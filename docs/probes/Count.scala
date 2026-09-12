import org.ergoplatform.settings.{ValidationRules, ErgoValidationSettings}
import org.ergoplatform.validation.InvalidModifier
import org.ergoplatform.modifiers.history.header.Header

object Count {
  def main(a: Array[String]): Unit = {
    val ergoRules = ValidationRules.rulesSpec
    val im = InvalidModifier("probe", scorex.util.ModifierId @@ ("00" * 32), Header.modifierTypeId)
    val fatal = ergoRules.count { case (_, rs) => rs.invalidMod(im).isFatal }
    println(s"ergo rulesSpec size          = ${ergoRules.size}")
    println(s"  fatal (consensus-critical) = $fatal")
    println(s"  non-fatal (recoverable)    = ${ergoRules.size - fatal}")
    println(s"  mayBeDisabled=false        = ${ergoRules.count { case (_, rs) => !rs.mayBeDisabled }}")
    println(s"  fatal AND not disableable  = ${ergoRules.count { case (_, rs) => rs.invalidMod(im).isFatal && !rs.mayBeDisabled }}")
    println(s"  ergo rule id range         = ${ergoRules.keys.min}..${ergoRules.keys.max}")
    val init = ErgoValidationSettings.initial
    println(s"ErgoValidationSettings.initial.rules = ${init.rules.size}")
    val sigma = init.sigmaSettings
    println(s"  sigmaSettings size         = ${sigma.size}")
    println(s"  sigma rule ids             = ${sigma.map(_._1).toSeq.sorted.mkString(",")}")
    println(s"TOTAL registered, consensus-visible  = ${init.rules.size + sigma.size}")
  }
}
