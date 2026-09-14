package org.ergoplatform

import akka.Done
import akka.actor.{ActorRef, ActorSystem, CoordinatedShutdown}
import akka.http.scaladsl.Http
import akka.http.scaladsl.Http.ServerBinding
import org.ergoplatform.http._
import org.ergoplatform.http.api._
import org.ergoplatform.local._
import org.ergoplatform.mining.ErgoMiner
import org.ergoplatform.mining.ErgoMiner.StartMining
import org.ergoplatform.network.{ErgoNodeViewSynchronizer, ErgoSyncTracker}
import org.ergoplatform.nodeView.history.ErgoSyncInfoMessageSpec
import org.ergoplatform.nodeView.history.extra.ExtraIndexer
import org.ergoplatform.nodeView.{ErgoNodeViewRef, ErgoReadersHolderRef}
import org.ergoplatform.settings.{Args, ErgoSettings, ErgoSettingsReader, NetworkType, ScorexSettings}
import scorex.core.api.http._
import scorex.core.app.ScorexContext
import scorex.core.network.NetworkController.ReceivableMessages.ShutdownNetwork
import scorex.core.network._
import org.ergoplatform.network.message.MessageConstants.MessageCode
import org.ergoplatform.network.message._
import org.ergoplatform.network.peer.PeerManagerRef
import scorex.util.ScorexLogging

import java.net.InetSocketAddress
import scala.concurrent.{ExecutionContext, Future}
import scala.io.{Codec, Source}
import org.ergoplatform.modulus.{ModulusVerifier, NativePredicateVerifier, TestVectorPredicateVerifier}
import scala.util.{Failure, Success}

/**
  * Ergo reference protocol client application runnable from command line
  * @param args parsed command line arguments
  */
class ErgoApp(args: Args) extends ScorexLogging {

  log.info(s"Running with args: $args")

  private val ergoSettings: ErgoSettings = ErgoSettingsReader.read(args)

  require(
    ergoSettings.scorexSettings.restApi.apiKeyHash.isDefined,
    "API key hash must be set"
  )
  log.info(s"Working directory: ${ergoSettings.directory}")
  ErgoApp.installPredicateVerifier(ergoSettings)
  log.info(s"Secret directory: ${ergoSettings.walletSettings.secretStorage.secretDir}")

  implicit private def scorexSettings: ScorexSettings = ergoSettings.scorexSettings

  implicit private val actorSystem: ActorSystem = ActorSystem(
    scorexSettings.network.agentName
  )

  implicit private val executionContext: ExecutionContext = actorSystem.dispatcher

  private val upnpGateway: Option[UPnPGateway] =
    if (scorexSettings.network.upnpEnabled) UPnP.getValidGateway(scorexSettings.network)
    else None
  upnpGateway.foreach(_.addPort(scorexSettings.network.bindAddress.getPort))

  // own address to send to peers
  private val externalSocketAddress: Option[InetSocketAddress] = {
    scorexSettings.network.declaredAddress orElse {
      upnpGateway.map(u =>
        new InetSocketAddress(u.externalAddress, scorexSettings.network.bindAddress.getPort)
      )
    }
  }

  // descriptors of p2p networking protocol messages
  private val p2pMessageSpecifications = {
    Seq(
      GetPeersSpec,
      new PeersSpec(scorexSettings.network.maxPeerSpecObjects),
      ErgoSyncInfoMessageSpec,
      InvSpec,
      RequestModifierSpec,
      ModifiersSpec,
      GetSnapshotsInfoSpec,
      SnapshotsInfoSpec,
      GetManifestSpec,
      ManifestSpec,
      GetUtxoSnapshotChunkSpec,
      UtxoSnapshotChunkSpec,
      GetNipopowProofSpec,
      NipopowProofSpec
    )
  }

  private val scorexContext = ScorexContext(
    messageSpecs        = p2pMessageSpecifications,
    upnpGateway         = upnpGateway,
    externalNodeAddress = externalSocketAddress
  )

  private val peerManagerRef = PeerManagerRef(ergoSettings, scorexContext)

  private val nodeViewHolderRef: ActorRef = ErgoNodeViewRef(ergoSettings)

  private val readersHolderRef: ActorRef = ErgoReadersHolderRef(nodeViewHolderRef)

  // Create an instance of ErgoMiner actor if "mining = true" in config
  private val minerRefOpt: Option[ActorRef] =
    if (ergoSettings.nodeSettings.mining) {
      Some(ErgoMiner(ergoSettings, nodeViewHolderRef, readersHolderRef))
    } else {
      None
    }

  private val syncTracker = ErgoSyncTracker(scorexSettings.network)

  private val deliveryTracker: DeliveryTracker = DeliveryTracker.empty(ergoSettings)

  // touch it to run preStart method of the actor which is in turn running schedulers
  private val ergoNodeViewSynchronizerRefPartial = ErgoNodeViewSynchronizer.make(
    nodeViewHolderRef,
    ErgoSyncInfoMessageSpec,
    ergoSettings,
    syncTracker,
    deliveryTracker
  )

  private val messageHandlers: ActorRef => Map[MessageCode, ActorRef] =
    networkControllerRef => {
      val ergoNodeViewSynchronizerRef = ergoNodeViewSynchronizerRefPartial(
        networkControllerRef
      )
      var map: Map[MessageCode, ActorRef] = Map(
        InvSpec.messageCode                 -> ergoNodeViewSynchronizerRef,
        RequestModifierSpec.messageCode     -> ergoNodeViewSynchronizerRef,
        ModifiersSpec.messageCode           -> ergoNodeViewSynchronizerRef,
        ErgoSyncInfoMessageSpec.messageCode -> ergoNodeViewSynchronizerRef,
        // utxo set snapshot exchange related messages
        GetSnapshotsInfoSpec.messageCode    -> ergoNodeViewSynchronizerRef,
        SnapshotsInfoSpec.messageCode       -> ergoNodeViewSynchronizerRef,
        GetManifestSpec.messageCode         -> ergoNodeViewSynchronizerRef,
        ManifestSpec.messageCode            -> ergoNodeViewSynchronizerRef,
        GetUtxoSnapshotChunkSpec.messageCode-> ergoNodeViewSynchronizerRef,
        UtxoSnapshotChunkSpec.messageCode   -> ergoNodeViewSynchronizerRef,
        // nipopows exchange related messages
        GetNipopowProofSpec.messageCode     -> ergoNodeViewSynchronizerRef,
        NipopowProofSpec.messageCode        -> ergoNodeViewSynchronizerRef
      )
      // Launching PeerSynchronizer actor which is then registering itself at network controller
      if (ergoSettings.scorexSettings.network.peerDiscovery) {
        val psr = PeerSynchronizerRef(
          "PeerSynchronizer",
          networkControllerRef,
          peerManagerRef,
          scorexSettings.network
        )
        map ++= Map(
          PeersSpec.messageCode    -> psr,
          GetPeersSpec.messageCode -> psr
        )
      }
      map
    }

  private val networkControllerRef: ActorRef =
    NetworkControllerRef(
      "networkController",
      ergoSettings,
      peerManagerRef,
      scorexContext,
      messageHandlers
    )

  private val statsCollectorRef: ActorRef = ErgoStatsCollectorRef(
    readersHolderRef,
    networkControllerRef,
    syncTracker,
    ergoSettings
  )

  // Create an instance of ExtraIndexer actor (will start if "extraIndex = true" in config)
  private val indexerOpt: Option[ActorRef] =
    if (ergoSettings.nodeSettings.extraIndex) {
      Some(ExtraIndexer(ergoSettings.chainSettings, ergoSettings.cacheSettings))
    } else {
      None
    }

  private val apiRoutes: Seq[ApiRoute] = Seq(
    EmissionApiRoute(ergoSettings),
    ErgoUtilsApiRoute(ergoSettings),
    BlockchainApiRoute(readersHolderRef, ergoSettings, indexerOpt),
    ErgoPeersApiRoute(
      peerManagerRef,
      networkControllerRef,
      syncTracker,
      deliveryTracker,
      scorexSettings.restApi
    ),
    InfoApiRoute(statsCollectorRef, scorexSettings.restApi),
    BlocksApiRoute(nodeViewHolderRef, readersHolderRef, ergoSettings)(actorSystem),
    NipopowApiRoute(nodeViewHolderRef, readersHolderRef, ergoSettings),
    TransactionsApiRoute(readersHolderRef, nodeViewHolderRef, ergoSettings),
    WalletApiRoute(readersHolderRef, nodeViewHolderRef, ergoSettings),
    UtxoApiRoute(readersHolderRef, scorexSettings.restApi),
    ScriptApiRoute(readersHolderRef, ergoSettings),
    ScanApiRoute(readersHolderRef, ergoSettings),
    NodeApiRoute(ergoSettings)
  ) ++ minerRefOpt.map(minerRef => MiningApiRoute(minerRef, ergoSettings)).toSeq

  private val swaggerRoute = SwaggerRoute(scorexSettings.restApi, swaggerConfig)
  private val panelRoute   = NodePanelRoute()

  private val httpService = ErgoHttpService(apiRoutes, swaggerRoute, panelRoute)

  // Run mining immediately, i.e. without syncing if mining = true and offlineGeneration = true
  // Useful for local blockchains (devnet)
  if (ergoSettings.nodeSettings.mining && ergoSettings.nodeSettings.offlineGeneration) {
    require(minerRefOpt.isDefined, "Miner does not exist but mining = true in config")
    log.info(s"Starting mining with offlineGeneration")
    minerRefOpt.get ! StartMining
  }

  private val coordinatedShutdown = CoordinatedShutdown(actorSystem)
  coordinatedShutdown.addActorTerminationTask(
    CoordinatedShutdown.PhaseBeforeServiceUnbind,
    s"closing-network",
    networkControllerRef,
    Some(ShutdownNetwork)
  )

  coordinatedShutdown.addTask(
    CoordinatedShutdown.PhaseBeforeServiceUnbind,
    "stop-upnpGateway"
  ) { () =>
    Future(upnpGateway.foreach(_.deletePort(scorexSettings.network.bindAddress.getPort)))
      .map(_ => Done)
  }

  if (!ergoSettings.nodeSettings.stateType.requireProofs) {
    MempoolAuditorRef(nodeViewHolderRef, networkControllerRef, ergoSettings)
  }

  private def swaggerConfig: String =
    Source.fromResource("api/openapi.yaml")(Codec.UTF8).getLines.mkString("\n")

  private def run(): Future[ServerBinding] = {
    require(scorexSettings.network.agentName.length <= ErgoApp.ApplicationNameLimit)

    log.info(s"Available processors: ${Runtime.getRuntime.availableProcessors}")
    log.info(s"Max memory available: ${Runtime.getRuntime.maxMemory}")
    log.info(s"RPC is allowed at ${scorexSettings.restApi.bindAddress.toString}")

    if (ergoSettings.chainSettings.reemission.checkReemissionRules) {
      log.info("Checking re-emission rules enabled")
      log.info(
        s"EIP27 activation height: " + ergoSettings.chainSettings.reemission.activationHeight
      )
    }

    val bindAddress = scorexSettings.restApi.bindAddress

    Http()
      .newServerAt(bindAddress.getAddress.getHostAddress, bindAddress.getPort)
      .bindFlow(httpService.compositeRoute)
  }
}

object ErgoApp extends ScorexLogging {
  val ApplicationNameLimit: Int = 50

  val argParser = new scopt.OptionParser[Args]("ergo") {
    opt[String]("config")
      .abbr("c")
      .action((x, c) => c.copy(userConfigPathOpt = Some(x)))
      .text("location of ergo node configuration")
      .optional()
    opt[Unit]("devnet")
      .action((_, c) => c.copy(networkTypeOpt = Some(NetworkType.DevNet)))
      .text("set network to devnet")
      .optional()
    opt[Unit]("testnet")
      .action((_, c) => c.copy(networkTypeOpt = Some(NetworkType.TestNet)))
      .text("set network to testnet")
      .optional()
    opt[Unit]("mainnet")
      .action((_, c) => c.copy(networkTypeOpt = Some(NetworkType.MainNet)))
      .text("set network to mainnet")
      .optional()
    help("help").text("prints this usage text")
  }

  /** Internal failure causing shutdown */
  case object InternalShutdown extends CoordinatedShutdown.Reason

  /** Intentional user invoked remote shutdown */
  case object RemoteShutdown extends CoordinatedShutdown.Reason



  /** hard application exit in case actor system is not started yet*/
  def forceStopApplication(code: Int = 1): Nothing = sys.exit(code)

  /** The only proper way of application shutdown after actor system initialization */
  def shutdownSystem(
    reason: CoordinatedShutdown.Reason = InternalShutdown
  )(implicit system: ActorSystem): Future[Done] =
    CoordinatedShutdown(system).run(reason)

  /**
    * Install this node's predicate verifier: the real one if the zkFOL library is
    * on this machine, otherwise the stub in `<dataDir>/modulus-test-vectors.txt`.
    *
    * Exactly one is registered, never both. `ModulusVerifier.forChain` accepts the
    * devnet-only id `unchecked` only when a node registered a single verifier, and
    * more to the point a node with two would leave which one answers a spend to
    * whichever id the chain happens to name. One verifier, named in the log at
    * startup, is the shape that keeps that legible.
    *
    * The library is looked for by name on the usual search path, or at
    * `-Dzkfol.library=<path>`. It is a property of the machine rather than of the
    * chain, which is why it is not in `ErgoSettings`: what the chain gets a say in
    * is `predicateVerifierId`, and a node whose library disagrees with that is
    * refused below rather than quietly tolerated.
    *
    * The stub's file has to be identical on every node of a network, since every
    * node must answer predicate spends the same way. Its path is derived from the
    * data directory so there is one obvious place to look.
    *
    * When neither is available the reject-everything default stands: a node that
    * cannot check predicates refuses them rather than admitting them. That is the
    * right outcome, and it is logged at warn so it is never a silent one.
    */
  def installPredicateVerifier(settings: ErgoSettings): Unit = {
    val file = new java.io.File(settings.directory, TestVectorPredicateVerifier.FileName)

    NativePredicateVerifier.load() match {
      case Success(verifier) =>
        ModulusVerifier.register(verifier)
        log.info(s"Modulus predicate verifier registered from the zkFOL library, as " +
          s"${verifier.id}.")
        if (file.exists()) {
          log.warn(s"Ignoring $file: the zkFOL library answers predicate spends on this " +
            s"node, and a stub alongside it would only confuse which one does.")
        }

      case Failure(e) if file.exists() =>
        log.info(s"No zkFOL library on this node (${e.getMessage}), falling back to $file.")
        TestVectorPredicateVerifier.fromFile(file) match {
          case Success(verifier) =>
            ModulusVerifier.register(verifier)
            log.warn(s"Modulus STUB verifier registered from $file with ${verifier.size} test " +
              s"vectors, as ${verifier.id}. This proves nothing and must never run on a " +
              s"network holding value.")
          case Failure(unreadable) =>
            throw new IllegalArgumentException(s"Cannot read $file: ${unreadable.getMessage}",
              unreadable)
        }

      case Failure(e) =>
        log.warn(s"No zkFOL library (${e.getMessage}) and no $file, so this node has " +
          s"registered no Modulus predicate verifier.")
    }

    // Say now, once, whether this node can answer predicate spends on this chain,
    // rather than leaving an operator to infer it from every spend being refused.
    val chain = settings.chainSettings
    val active = ModulusVerifier.forChain(chain)
    chain.predicateVerifierId match {
      case Some(ModulusVerifier.Unchecked) =>
        log.warn(s"chainSettings.predicateVerifierId is '${ModulusVerifier.Unchecked}', so this " +
          s"node runs whatever it registered (${active.id}) without checking it against the " +
          s"chain. Devnet only: nothing stops two nodes disagreeing about validity.")
      case Some(id) if id == active.id =>
        log.info(s"Modulus predicate verifier $id matches chainSettings.predicateVerifierId.")
      case Some(id) =>
        log.warn(s"chainSettings.predicateVerifierId is $id but this node registered " +
          s"${ModulusVerifier.available.mkString("{", ", ", "}")}, so every Modulus predicate " +
          s"spend will be rejected.")
      case None =>
        log.warn("chainSettings.predicateVerifierId is unset, so every Modulus predicate " +
          "spend will be rejected.")
    }
  }

  def main(args: Array[String]): Unit = {
    argParser.parse(args, Args()).foreach { argsParsed =>
      new ErgoApp(argsParsed).run()
    }
  }

}
