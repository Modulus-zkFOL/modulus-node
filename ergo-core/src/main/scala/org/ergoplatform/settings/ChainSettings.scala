package org.ergoplatform.settings

import cats.syntax.either._  // needed for Scala 2.11
import sigmastate.utils.Helpers._
import org.ergoplatform.ErgoAddressEncoder
import org.ergoplatform.mining.AutolykosPowScheme
import org.ergoplatform.mining.difficulty.DifficultySerializer
import org.ergoplatform.mining.emission.EmissionRules
import scorex.crypto.authds.ADDigest
import scorex.util.ModifierId
import scorex.util.encode.Base16

import scala.concurrent.duration.FiniteDuration

/**
  * Configuration file for Ergo chain
  *
  * @see src/main/resources/application.conf for parameters description
  */
case class ChainSettings(protocolVersion: Byte,
                         addressPrefix: Byte,
                         blockInterval: FiniteDuration,
                         epochLength: Int,
                         eip37EpochLength: Option[Int],
                         useLastEpochs: Int,
                         voting: VotingSettings,
                         powScheme: AutolykosPowScheme,
                         monetary: MonetarySettings,
                         reemission: ReemissionSettings,
                         noPremineProof: Seq[String],
                         foundersPubkeys: Seq[String],
                         genesisStateDigestHex: String,
                         initialDifficultyHex: String,
                         makeSnapshotEvery: Int,
                         genesisId: Option[ModifierId] = None,
                         predicateVerifierId: Option[String] = None,
                         predicateOnlyFromHeight: Option[Int] = None,
                         contractsFromHeight: Option[Int] = None) {

  val isMainnet: Boolean = addressPrefix == ErgoAddressEncoder.MainnetNetworkPrefix

  /**
    * Whether a contract box, Modulus proposition version 4 or 5, is read as one
    * at `height`.
    *
    * Off unless the chain sets `contractsFromHeight`, the activation pattern
    * `predicateOnlyFromHeight` already follows. Below the height, and on a chain
    * that names none, such a proposition is what it was before the node knew
    * the versions: not a predicate at all. So a node that has this code and a
    * node that does not agree about every block until the height the chain
    * names, which is what lets a network take the code first and the rule
    * later. `DIVERGENCE.md` row 69.
    */
  def contractsAt(height: Int): Boolean = contractsFromHeight.exists(height >= _)

  /**
    * Whether rule `txNonPredicateProposition` admits a pay-to-public-key input
    * at `height`, on a chain where that rule is on.
    *
    * The same height as [[contractsAt]], and deliberately not a setting of its
    * own: until a network names `contractsFromHeight`, everything the contract
    * work changes about a verdict waits behind that one height, so a network
    * takes it in one step. Asked through its own name so that the two can be
    * told apart later without touching who asks. `DIVERGENCE.md` row 72.
    */
  def publicKeyInputsAt(height: Int): Boolean = contractsAt(height)

  val genesisStateDigest: ADDigest = Base16.decode(genesisStateDigestHex)
    .fold(_ => throw new Error(s"Failed to parse genesisStateDigestHex = $genesisStateDigestHex"), ADDigest @@ _)

  val emissionRules: EmissionRules = new EmissionRules(monetary)

  /**
    * The chain's address encoder, and the only one the node should build.
    *
    * A [[org.ergoplatform.modulus.ModulusNetworkEncoder]] rather than a bare
    * `ErgoAddressEncoder`, because `ErgoAddressEncoder` writes any network prefix
    * and reads back exactly two, so on a third it encodes an address and then
    * refuses to decode it with a `MatchError` the surrounding `Try` hides.
    *
    * It lives here rather than only on `ErgoSettings` because it was only on
    * `ErgoSettings`, and that was not enough: eight sites in the API, the wallet
    * and the request codecs built their own from `addressPrefix` and so bypassed
    * it. On testnet and mainnet the bypass is invisible, since a stock encoder
    * handles both. On the devnet's prefix 32 the first wallet payment fails with
    * `MatchError: 32`, which is how it was found.
    */
  val addressEncoder: ErgoAddressEncoder =
    new org.ergoplatform.modulus.ModulusNetworkEncoder(addressPrefix)

  val initialDifficulty: BigInt = Base16.decode(initialDifficultyHex)
    .fold(_ => throw new Error(s"Failed to parse initialDifficultyHex = $initialDifficultyHex"), BigInt(_))

  /**
    * Initial (genesis block) difficulty encoded as nbits
    */
  val initialNBits: Long = DifficultySerializer.encodeCompactBits(initialDifficulty)

  val initialDifficultyVersion2: BigInt = Base16.decode(voting.version2ActivationDifficultyHex)
    .fold(_ => throw new Error(s"Failed to parse initialDifficultyVersion2 = $initialDifficultyHex"), BigInt(_))

}
