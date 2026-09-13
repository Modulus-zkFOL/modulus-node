package org.ergoplatform.modulus

import org.ergoplatform.ErgoAddressEncoder
import org.ergoplatform.settings.{ErgoValidationSettingsUpdate, ErgoValidationSettingsUpdateSerializer}
import org.ergoplatform.utils.ErgoCorePropertyTest
import sigma.validation.{DisabledRule, EnabledRule, ReplacedRule}

/**
  * The four consensus hazards closed in this pass, each driven through the thing
  * that would actually have exploited it rather than through a unit call.
  */
class ModulusHardeningSpec extends ErgoCorePropertyTest {

  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val commitment =
    PredicateCommitment.fromBytes(Array.tabulate[Byte](32)(i => (i * 7 + 1).toByte)).get

  ///////////////////////////////////////////////////////////
  //      No vote may open the anyone-can-spend path       //
  ///////////////////////////////////////////////////////////

  private def roundTrip(u: ErgoValidationSettingsUpdate): ErgoValidationSettingsUpdate =
    ErgoValidationSettingsUpdateSerializer.parseBytes(ErgoValidationSettingsUpdateSerializer.toBytes(u))

  private val someSigmaRule: Short = org.ergoplatform.validation.ValidationRules.ruleSpecs.head.id

  property("a vote disabling a sigma rule does not survive the wire") {
    val update = ErgoValidationSettingsUpdate(Seq.empty, Seq(someSigmaRule -> DisabledRule))
    an[Exception] should be thrownBy roundTrip(update)
  }

  property("a vote replacing a sigma rule does not survive the wire") {
    val update = ErgoValidationSettingsUpdate(Seq.empty, Seq(someSigmaRule -> ReplacedRule(someSigmaRule)))
    an[Exception] should be thrownBy roundTrip(update)
  }

  property("a vote leaving sigma rules enabled still round trips") {
    val update = ErgoValidationSettingsUpdate(Seq.empty, Seq(someSigmaRule -> EnabledRule))
    roundTrip(update) shouldBe update
  }

  ///////////////////////////////////////////////////////////
  //        The chain names the verifier, not the node     //
  ///////////////////////////////////////////////////////////

  private val verifier = TestVectorPredicateVerifier((commitment, Array[Byte](1), Array[Byte](2)))

  private def chainExpecting(id: Option[String]) =
    chainSettings.copy(predicateVerifierId = id)

  property("a verifier's id is a function of its accepted set, not its build order") {
    val a = TestVectorPredicateVerifier(
      (commitment, Array[Byte](1), Array[Byte](2)), (commitment, Array[Byte](3), Array[Byte](4)))
    val b = TestVectorPredicateVerifier(
      (commitment, Array[Byte](3), Array[Byte](4)), (commitment, Array[Byte](1), Array[Byte](2)))
    a.id shouldBe b.id
    a.id should not be TestVectorPredicateVerifier.rejectAll.id
  }

  property("a chain naming a verifier this node has gets that verifier") {
    ModulusVerifier.clear()
    ModulusVerifier.register(verifier)
    ModulusVerifier.forChain(chainExpecting(Some(verifier.id))) shouldBe verifier
    ModulusVerifier.clear()
  }

  property("a chain naming a verifier this node lacks gets one that refuses everything") {
    ModulusVerifier.clear()
    ModulusVerifier.register(verifier)
    val other = TestVectorPredicateVerifier((commitment, Array[Byte](8), Array[Byte](9)))
    ModulusVerifier.forChain(chainExpecting(Some(other.id))) shouldBe TestVectorPredicateVerifier.rejectAll
    ModulusVerifier.clear()
  }

  property("a chain naming no verifier gets one that refuses everything") {
    ModulusVerifier.clear()
    ModulusVerifier.register(verifier)
    ModulusVerifier.forChain(chainExpecting(None)) shouldBe TestVectorPredicateVerifier.rejectAll
    ModulusVerifier.clear()
  }

  property("registering the same verifier twice is idempotent") {
    ModulusVerifier.clear()
    ModulusVerifier.register(verifier)
    ModulusVerifier.register(verifier)
    ModulusVerifier.available shouldBe Set(verifier.id)
    ModulusVerifier.clear()
  }

  ///////////////////////////////////////////////////////////
  //             A predicate box has its own address       //
  ///////////////////////////////////////////////////////////

  private val encoder = ModulusAddressEncoder(ErgoAddressEncoder.TestnetNetworkPrefix)
  private val address = ModulusAddress(commitment, PredicateProposition.VersionInline)

  property("a Modulus address round trips") {
    encoder.fromString(encoder.toString(address)).get shouldBe address
  }

  property("a Modulus address does not round trip on the other network") {
    val mainnet = ModulusAddressEncoder(ErgoAddressEncoder.MainnetNetworkPrefix)
    mainnet.fromString(encoder.toString(address)).isSuccess shouldBe false
  }

  property("a Modulus address is refused by stock Ergo tooling") {
    ErgoAddressEncoder(ErgoAddressEncoder.TestnetNetworkPrefix)
      .fromString(encoder.toString(address)).isSuccess shouldBe false
  }

  property("a single altered character is caught by the checksum") {
    val s = encoder.toString(address)
    val bent = s.updated(s.length - 1, if (s.last == 'A') 'B' else 'A')
    encoder.fromString(bent).isSuccess shouldBe false
  }

  property("each proposition version gets its own address") {
    val referenced = ModulusAddress(commitment, PredicateProposition.VersionReferenced)
    encoder.toString(referenced) should not be encoder.toString(address)
    encoder.fromString(encoder.toString(referenced)).get.version shouldBe
      PredicateProposition.VersionReferenced
  }

  property("an address carries the proposition the box is locked by") {
    val parsed = encoder.fromString(encoder.toString(address)).get
    parsed.propositionBytes shouldBe PredicateProposition.toBytes(commitment, PredicateProposition.VersionInline)
  }
}
