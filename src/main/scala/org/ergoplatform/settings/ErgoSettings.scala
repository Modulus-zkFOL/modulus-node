package org.ergoplatform.settings

import org.ergoplatform.mining.groupElemFromBytes
import org.ergoplatform.{ErgoAddressEncoder, P2PKAddress}
import scorex.util.encode.Base16
import sigma.data.ProveDlog

import scala.util.Try

import org.ergoplatform.modulus.ModulusNetworkEncoder

case class ErgoSettings(directory: String,
                        networkType: NetworkType,
                        chainSettings: ChainSettings,
                        nodeSettings: NodeConfigurationSettings,
                        scorexSettings: ScorexSettings,
                        walletSettings: WalletSettings,
                        cacheSettings: CacheSettings,
                        votingTargets: VotingTargets = VotingTargets.empty) {

  /** Reads and writes addresses on this node's network.
    *
    * A [[org.ergoplatform.modulus.ModulusNetworkEncoder]] rather than a bare
    * `ErgoAddressEncoder`, because Ergo's decoder knows only two networks and
    * Modulus wants a third. It behaves identically on mainnet and testnet
    * prefixes, so this is the one place the widening has to appear: everything
    * downstream, the wallet, the API and the indexer, takes the encoder from
    * here. */
  val addressEncoder: ErgoAddressEncoder = new ModulusNetworkEncoder(chainSettings.addressPrefix)

  val miningRewardDelay: Int = chainSettings.monetary.minerRewardDelay

  val miningPubKey: Option[ProveDlog] = nodeSettings.miningPubKeyHex
    .flatMap { str =>
      val keyBytes = Base16.decode(str)
        .getOrElse(throw new Error(s"Failed to parse `miningPubKeyHex = ${nodeSettings.miningPubKeyHex}`"))
      Try(ProveDlog(groupElemFromBytes(keyBytes)))
        .orElse(addressEncoder.fromString(str).collect { case p2pk: P2PKAddress => p2pk.pubkey })
        .toOption
    }

  /**
    * @return blockchain parameters at the genesis block
    */
  def launchParameters: Parameters = {
    if (networkType == NetworkType.DevNet) {
      DevnetLaunchParameters
    } else if (networkType == NetworkType.DevNet60) {
      Devnet60LaunchParameters
    } else if (networkType == NetworkType.TestNet) {
      TestnetLaunchParameters
    } else if (networkType == NetworkType.Tests) {
      // synthetic network type for tests. Currently parameters here match testnet but could be different in future
      MainnetLaunchParameters
    } else {
      MainnetLaunchParameters
    }
  }

}

object ErgoSettings {
  val configPath: String = "ergo"
  val scorexConfigPath: String = "scorex"
}
