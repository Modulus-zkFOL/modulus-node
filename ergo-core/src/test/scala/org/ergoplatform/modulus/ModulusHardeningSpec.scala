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

/**
  * The deflated spending proof, driven from the decompressor's point of view.
  *
  * Everything reaching [[ProofCompression.inflate]] was chosen by whoever is
  * spending the box, so these are the cases an attacker picks, not the cases a
  * producer emits.
  *
  * The cap is an argument with no default, so every case here names one. On the
  * consensus path the caller is `ModulusInterpreter.affordableProofBytes`, which
  * `ModulusInterpreterSpec` covers; here the cap is whatever the case is about.
  */
class ProofCompressionSpec extends ErgoCorePropertyTest {

  import org.scalacheck.Gen

  /** Roomy enough that a case testing something other than the cap never hits it. */
  private val Roomy: Int = 8 * 1024 * 1024

  property("a proof survives the round trip") {
    forAll(Gen.choose(1, 4096)) { n =>
      val proof = Array.tabulate[Byte](n)(i => (i * 37 + 11).toByte)
      ProofCompression.inflate(ProofCompression.deflate(proof), Roomy).map(_.toSeq) shouldBe Some(proof.toSeq)
    }
  }

  property("a real-shaped proof actually gets smaller") {
    // Wide integers with mostly-zero high limbs, which is what a Zinc+ proof is.
    val proof = Array.tabulate[Byte](32768)(i => if (i % 8 == 0) (i / 8).toByte else 0)
    val squeezed = ProofCompression.deflate(proof)
    squeezed.length should be < proof.length / 2
    ProofCompression.inflate(squeezed, Roomy).map(_.toSeq) shouldBe Some(proof.toSeq)
  }

  property("a bomb is refused rather than allocated") {
    // 4 MiB of zeros deflates to a few KiB. Inflating it would be 16x this cap.
    val bomb = ProofCompression.deflate(new Array[Byte](4 * 1024 * 1024))
    bomb.length should be < 8 * 1024
    ProofCompression.inflate(bomb, 256 * 1024) shouldBe None
  }

  property("the cap is where the caller put it, wherever that is") {
    forAll(Gen.choose(64, 8192)) { cap =>
      val justOver = ProofCompression.deflate(new Array[Byte](cap + 1))
      val justUnder = ProofCompression.deflate(new Array[Byte](cap))
      ProofCompression.inflate(justOver, cap) shouldBe None
      ProofCompression.inflate(justUnder, cap).map(_.length) shouldBe Some(cap)
    }
  }

  property("a cap of zero admits nothing") {
    ProofCompression.inflate(ProofCompression.deflate(Array[Byte](1, 2, 3)), 0) shouldBe None
  }

  property("garbage is refused") {
    ProofCompression.inflate(Array[Byte](1, 2, 3, 4, 5, 6, 7, 8), Roomy) shouldBe None
    ProofCompression.inflate(Array.emptyByteArray, Roomy) shouldBe None
    ProofCompression.inflate(null, Roomy) shouldBe None
  }

  property("a truncated stream is refused, not returned half read") {
    val whole = ProofCompression.deflate(Array.tabulate[Byte](8192)(i => (i % 251).toByte))
    forAll(Gen.choose(1, whole.length - 1)) { cut =>
      ProofCompression.inflate(java.util.Arrays.copyOf(whole, cut), Roomy) shouldBe None
    }
  }

  property("trailing bytes are refused, so one proof has one spelling") {
    val whole = ProofCompression.deflate(Array.tabulate[Byte](512)(i => i.toByte))
    ProofCompression.inflate(whole ++ Array[Byte](0), Roomy) shouldBe None
    ProofCompression.inflate(whole ++ Array[Byte](9, 9, 9), Roomy) shouldBe None
  }

  property("inflating is deterministic, which is what lets two nodes agree") {
    val squeezed = ProofCompression.deflate(Array.tabulate[Byte](2048)(i => (i * 5).toByte))
    val runs = (1 to 8).map(_ => ProofCompression.inflate(squeezed, Roomy).map(_.toSeq))
    runs.distinct.size shouldBe 1
  }
}

/**
  * Modulus on a network of its own.
  *
  * Ergo writes any network prefix and reads back two, so a third encodes and
  * then fails to decode. These pin the widening, and pin that it is a widening:
  * on mainnet and testnet the answer has to stay exactly Ergo's.
  */
class ModulusNetworkEncoderSpec extends ErgoCorePropertyTest {

  import org.ergoplatform.{ErgoAddressEncoder, Pay2SAddress, Pay2SHAddress}
  import org.ergoplatform.settings.Constants.TrueTree

  private val commitment =
    PredicateCommitment.fromBytes(Array.tabulate[Byte](32)(i => (i * 3 + 5).toByte)).get
  private val modulus = new ModulusNetworkEncoder(ModulusNetworkEncoder.NetworkPrefix)
  private val testnet = new ModulusNetworkEncoder(ErgoAddressEncoder.TestnetNetworkPrefix)
  private val stockTestnet = ErgoAddressEncoder(ErgoAddressEncoder.TestnetNetworkPrefix)

  property("stock Ergo cannot read back a third network, which is why this exists") {
    val stock = ErgoAddressEncoder(ModulusNetworkEncoder.NetworkPrefix)
    val s = stock.toString(Pay2SAddress(TrueTree)(stock))
    stock.fromString(s).isSuccess shouldBe false
  }

  property("a pay-to-script address round trips on the Modulus network") {
    val addr = Pay2SAddress(TrueTree)(modulus)
    modulus.fromString(modulus.toString(addr)).get shouldBe addr
  }

  property("a pay-to-script-hash address round trips, so the type nibble survives") {
    val addr = Pay2SHAddress(TrueTree)(modulus)
    val back = modulus.fromString(modulus.toString(addr)).get
    back shouldBe addr
    back.addressTypePrefix shouldBe addr.addressTypePrefix
  }

  property("mainnet and testnet answers are exactly Ergo's, unwidened") {
    val addr = Pay2SAddress(TrueTree)(stockTestnet)
    val spelling = stockTestnet.toString(addr)
    testnet.toString(Pay2SAddress(TrueTree)(testnet)) shouldBe spelling
    testnet.fromString(spelling).get shouldBe stockTestnet.fromString(spelling).get
  }

  property("a testnet address is refused on the Modulus network, and the reverse") {
    val onTestnet = stockTestnet.toString(Pay2SAddress(TrueTree)(stockTestnet))
    val onModulus = modulus.toString(Pay2SAddress(TrueTree)(modulus))
    modulus.fromString(onTestnet).isSuccess shouldBe false
    stockTestnet.fromString(onModulus).isSuccess shouldBe false
    onTestnet should not be onModulus
  }

  property("a bent character is caught by the checksum, not decoded") {
    val s = modulus.toString(Pay2SAddress(TrueTree)(modulus))
    val bent = s.updated(s.length - 1, if (s.last == 'A') 'B' else 'A')
    modulus.fromString(bent).isSuccess shouldBe false
  }

  property("the chain's own encoder reads back its own network") {
    // The regression this guards is not hypothetical. The widened encoder was
    // installed only on ErgoSettings, while ChainSettings built a stock one and
    // eight sites in the API, the wallet and the request codecs built their own
    // from addressPrefix. On testnet and mainnet a stock encoder handles
    // everything, so nothing showed; on the devnet's prefix 32 the first wallet
    // payment died with `MatchError: 32 (of class java.lang.Byte)` inside the
    // JSON decoder for the payment request. Everything now goes through here.
    import org.ergoplatform.utils.ErgoCoreTestConstants.chainSettings

    val chain = chainSettings.copy(addressPrefix = ModulusNetworkEncoder.NetworkPrefix)

    val addr = Pay2SAddress(TrueTree)(chain.addressEncoder)
    chain.addressEncoder.fromString(chain.addressEncoder.toString(addr)).get shouldBe addr
  }

  property("a decoded address still spells itself on the network it came from") {
    // The property above compares objects and passes even when this is broken,
    // because an ErgoAddress is a case class whose encoder sits in a second
    // parameter list, so equality ignores it. A decode returning the right content
    // under the wrong encoder therefore compares equal to the original.
    //
    // Compare the spelling instead. That is what a wallet, an API response and a
    // payment request all use, and it is what was wrong: decoding borrowed a
    // testnet encoder to reuse Ergo's content parsing and then handed it back
    // attached to the address, so every address decoded here spelled itself at
    // network 16 whatever network it came from. On a running node that showed up
    // as /wallet/status reporting changeAddress at 0x10 while /wallet/addresses
    // reported the same key at 0x30.
    // Note which toString. `encoder.toString(address)` renders with the encoder you
    // called, so it hides this entirely; `address.toString` renders with the encoder
    // the address is carrying, which is what a wallet, an API response and a payment
    // request all reach for. Written the first way these assertions passed with the
    // bug still in place.
    val original = Pay2SAddress(TrueTree)(modulus)
    val spelling = original.toString
    modulus.fromString(spelling).get.toString shouldBe spelling
  }

  property("a decoded address reports the network it came from") {
    Seq[Byte](ModulusNetworkEncoder.NetworkPrefix, 48).foreach { network =>
      val enc = new ModulusNetworkEncoder(network)
      val decoded = enc.fromString(enc.toString(Pay2SAddress(TrueTree)(enc))).get
      decoded.networkPrefix shouldBe network
    }
  }

  property("every address type survives the network round trip by spelling") {
    val enc = new ModulusNetworkEncoder(48)
    val addresses = Seq(
      Pay2SAddress(TrueTree)(enc),
      Pay2SHAddress(TrueTree)(enc)
    )
    addresses.foreach { addr =>
      val spelling = addr.toString
      enc.fromString(spelling).get.toString shouldBe spelling
    }
  }

  property("a predicate address is not an ErgoAddress, so this refuses it") {
    val predicate = ModulusAddressEncoder(ModulusNetworkEncoder.NetworkPrefix)
    val spelling = predicate.toString(
      ModulusAddress(commitment, PredicateProposition.VersionInline))
    modulus.fromString(spelling).isSuccess shouldBe false
    predicate.fromString(spelling).isSuccess shouldBe true
  }
}
