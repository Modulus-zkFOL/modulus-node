package org.ergoplatform.settings

import org.ergoplatform.ErgoAddressEncoder

sealed trait NetworkType {
  def verboseName: String
  def isMainNet: Boolean
  def isTestNet: Boolean
  def addressPrefix: Byte
}

object NetworkType {

  def all: Seq[NetworkType] = Seq(MainNet, TestNet, DevNet)

  def fromString(name: String): Option[NetworkType] = {
    val allIncludingSynthetic: Seq[NetworkType] = all ++ Seq(DevNet60)
    allIncludingSynthetic.find(_.verboseName == name)
  }

  case object MainNet extends NetworkType {
    override val verboseName: String = "mainnet"
    override val isMainNet: Boolean = true
    override val isTestNet: Boolean = false
    override val addressPrefix: Byte = ErgoAddressEncoder.MainnetNetworkPrefix
  }

  /**
    * The Modulus testnet, not Ergo's.
    *
    * Ergo's testnet is network 16 and this fork will never join it, so "testnet"
    * here means the Modulus one and it gets a network of its own. Modulus holds 32
    * for its devnet and 48 for this; 0 and 16 stay Ergo's, and 64 is free for a
    * mainnet. An address minted on one cannot be spelled on another, which is the
    * point: a testnet address that reads as a mainnet address is a way to lose
    * money by copying and pasting.
    *
    * Only `ChainSettings.addressPrefix` is read at runtime, so this constant is
    * documentation. It is corrected rather than left at 16 because documentation
    * that disagrees with the config is worse than none.
    */
  case object TestNet extends NetworkType {
    override val verboseName: String = "testnet"
    override val isMainNet: Boolean = false
    override val isTestNet: Boolean = true
    override val addressPrefix: Byte = 48
  }

  // Synthetic network type
  case object Tests extends NetworkType {
    override val verboseName: String = "tests"
    override val isMainNet: Boolean = false
    override val isTestNet: Boolean = true
    override val addressPrefix: Byte = ErgoAddressEncoder.TestnetNetworkPrefix
  }


  // devnet which is starting from 5.0 activated since genesis block
  case object DevNet extends NetworkType {
    override val verboseName: String = "devnet"
    override val isMainNet: Boolean = false
    override val isTestNet: Boolean = false
    override val addressPrefix: Byte = 32
  }

  // used in tests only curently, devnet which is starting from 6.0 activated since genesis block
  case object DevNet60 extends NetworkType {
    override val verboseName: String = "devnet60"
    override val isMainNet: Boolean = false
    override val isTestNet: Boolean = false
    override val addressPrefix: Byte = 32
  }

}
