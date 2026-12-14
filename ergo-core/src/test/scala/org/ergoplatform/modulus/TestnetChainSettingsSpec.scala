package org.ergoplatform.modulus

import com.typesafe.config.ConfigFactory
import org.ergoplatform.settings.{ChainSettings, ChainSettingsReader}
import org.ergoplatform.utils.ErgoCorePropertyTest

import java.io.File
import java.util

/**
  * What the testnet's own file says about consensus.
  *
  * Read as a node started with `--testnet` reads it: `src/main/resources/testnet.conf`
  * over the defaults, with nothing of the test configuration on top. Every other spec
  * takes its chain settings through the test configuration, which pins two of these
  * off, so none of them notices when one moves.
  *
  * Each value here is a row of `DIVERGENCE.md`, and two operators whose files differ in
  * one of them are two networks. A change to any of them is meant to fail here first
  * and then be made on purpose, with its row.
  */
class TestnetChainSettingsSpec extends ErgoCorePropertyTest {

  private val TestnetFile = "src/main/resources/testnet.conf"

  /** The chain of a node that layers an empty file of its own over the network's. */
  private lazy val testnet: ChainSettings = {
    val own = File.createTempFile("testnet-as-shipped", ".conf")
    try ChainSettingsReader.read(own.getPath).get finally own.delete()
  }

  property("the file every node reads is where this spec looks for it") {
    new File(TestnetFile).isFile shouldBe true
  }

  property("the testnet names a verifier, and it is the public compiler line's") {
    // Rows 10, 75 and 79. Not `unchecked`, not the first chain's version 1 library,
    // and not 55bf115, whose decoder a crafted proof could stop.
    testnet.predicateVerifierId shouldBe
      Some("zkfol-native:zkfol-statement-v2/zinc-plus-ad21f9e")
  }

  property("rule 312 is on from the first block") {
    // Row 61.
    testnet.predicateOnlyFromHeight shouldBe Some(1)
  }

  property("contracts are read from the first block, and a public key input with them") {
    // Rows 69, 72 and 77. One height, asked under two names.
    testnet.contractsFromHeight shouldBe Some(1)
    testnet.contractsAt(1) shouldBe true
    testnet.publicKeyInputsAt(1) shouldBe true
    testnet.contractsAt(0) shouldBe false
  }

  property("the address prefix, the reward delay and the genesis state are the testnet's") {
    testnet.addressPrefix shouldBe 48.toByte
    testnet.monetary.minerRewardDelay shouldBe 720
    testnet.genesisStateDigestHex shouldBe
      "396c9b7fadbc4e2f96ab3a86bdef133f82617bca22481e3231d4d8f40e53d8b402"
  }

  property("the network magic is the second chain's") {
    // Row 76. Not a chain setting, so it is read from the file itself.
    val magic = ConfigFactory.parseFile(new File(TestnetFile)).getIntList("scorex.network.magicBytes")
    magic shouldBe util.Arrays.asList[Integer](77, 79, 84, 50)
  }

  property("the suites do not inherit the two heights, which is why this spec exists") {
    import org.ergoplatform.utils.ErgoCoreTestConstants.chainSettings
    chainSettings.predicateOnlyFromHeight shouldBe None
    chainSettings.contractsFromHeight shouldBe None
  }
}
