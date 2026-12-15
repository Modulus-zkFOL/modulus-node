package org.ergoplatform.network

import akka.actor.{ActorIdentity, ActorRef, Cancellable, Identify, Props}
import akka.testkit.TestProbe
import org.ergoplatform.modifiers.mempool.UnconfirmedTransaction
import org.ergoplatform.modulus.{BlockProofs, MempoolProof}
import org.ergoplatform.network.ErgoNodeViewSynchronizerMessages.{ChangedHistory, CheckDelivery, SuccessfulTransaction}
import org.ergoplatform.network.message.{InvData, InvSpec, Message, ModifiersData, ModifiersSpec, RequestModifierSpec}
import org.ergoplatform.network.peer.PeerInfo
import org.ergoplatform.nodeView.ErgoNodeViewHolder
import org.ergoplatform.nodeView.ErgoNodeViewHolder.ReceivableMessages.GetNodeViewChanges
import org.ergoplatform.nodeView.history.{ErgoHistory, ErgoSyncInfoMessageSpec}
import org.ergoplatform.nodeView.state.UtxoState
import org.ergoplatform.settings.ErgoSettings
import org.ergoplatform.wallet.utils.FileUtils
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers
import org.scalatest.propspec.AnyPropSpec
import scorex.core.network.ModifiersStatus.{Requested, Unknown}
import scorex.core.network.NetworkController.ReceivableMessages.{PenalizePeer, SendToNetwork}
import scorex.core.network.{ConnectedPeer, DeliveryTracker}
import scorex.testkit.utils.AkkaFixture
import scorex.util.{ModifierId, bytesToId}

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext, ExecutionContextExecutor}

/**
  * A proof that travels beside its transaction is a network object of its own,
  * `MempoolProof`, asked for by digest. These tests are about the request for
  * one: that it ends when the proof arrives, that it ends when the proof does
  * not, and that a node does not ask for a proof it has.
  *
  * Before `DIVERGENCE.md` row 89 none of that held. A delivered proof left its
  * request open, the delivery check asked again every `deliveryTimeout`, and the
  * count that stops a block section's retries never moved, because the proof
  * arrived each time. Every node of a testnet rehearsal asked a peer for the
  * same proof every 10 seconds until it was stopped.
  */
class MempoolProofDeliverySpec extends AnyPropSpec
  with Matchers
  with FileUtils
  with Eventually {
  import org.ergoplatform.utils.ErgoNodeTestConstants._
  import org.ergoplatform.utils.generators.ConnectedPeerGenerators._
  import org.ergoplatform.utils.generators.ErgoNodeTransactionGenerators._

  override implicit val patienceConfig: PatienceConfig = PatienceConfig(3.seconds, 50.millis)

  private val proofType = MempoolProof.modifierTypeId

  class NodeViewHolderMock extends ErgoNodeViewHolder[UtxoState](settings)

  class SynchronizerMock(networkControllerRef: ActorRef,
                         viewHolderRef: ActorRef,
                         settings: ErgoSettings,
                         syncTracker: ErgoSyncTracker,
                         deliveryTracker: DeliveryTracker)
                        (implicit ec: ExecutionContext) extends ErgoNodeViewSynchronizer(
    networkControllerRef,
    viewHolderRef,
    ErgoSyncInfoMessageSpec,
    settings,
    syncTracker,
    deliveryTracker)(ec)

  class Fixture extends AkkaFixture {
    implicit val ec: ExecutionContextExecutor = system.dispatcher
    val ncProbe: TestProbe = TestProbe("NetworkControllerProbe")
    val deliveryTracker: DeliveryTracker = DeliveryTracker.empty(settings)

    // each test starts on an empty history, where a node takes transactions and their proofs
    deleteRecursive(ErgoHistory.historyDir(settings))
    val viewHolder: ActorRef = system.actorOf(Props(new NodeViewHolderMock))
    val synchronizer: ActorRef = system.actorOf(Props(
      new SynchronizerMock(
        ncProbe.ref,
        viewHolder,
        settings,
        ErgoSyncTracker(settings.scorexSettings.network),
        deliveryTracker)))

    // The synchronizer asks the view holder for its history and pool as it starts. Once it
    // has started and the view holder has answered a later question, it has both.
    private val startProbe = TestProbe("StartProbe")
    startProbe.send(synchronizer, Identify(None))
    startProbe.expectMsgType[ActorIdentity](10.seconds)
    startProbe.send(viewHolder, GetNodeViewChanges(history = true, state = false, vault = false, mempool = false))
    startProbe.expectMsgType[ChangedHistory](10.seconds)

    @SuppressWarnings(Array("org.wartremover.warts.OptionPartial"))
    def newPeer(handler: ActorRef): ConnectedPeer = ConnectedPeer(
      connectionIdGen.sample.get,
      handler,
      Some(PeerInfo(defaultPeerSpec, System.currentTimeMillis())))

    // what the node sends a peer in answer to a request goes to the peer's handler directly
    val peerBHandler: TestProbe = TestProbe("PeerBHandler")
    val peerA: ConnectedPeer = newPeer(TestProbe("PeerAHandler").ref)
    val peerB: ConnectedPeer = newPeer(peerBHandler.ref)

    val proof: Array[Byte] = Array.tabulate[Byte](300)(i => (i * 7 + 3).toByte)
    val proofId: ModifierId = bytesToId(BlockProofs.proofDigest(proof))

    def status: scorex.core.network.ModifiersStatus = deliveryTracker.status(proofId, proofType, Seq.empty)

    def announce(peer: ConnectedPeer): Unit =
      synchronizer ! Message(InvSpec, Left(InvSpec.toBytes(InvData(proofType, Seq(proofId)))), Some(peer))

    def deliver(peer: ConnectedPeer): Unit = {
      val data = ModifiersData(proofType, Map(proofId -> MempoolProof(proof).bytes))
      synchronizer ! Message(ModifiersSpec, Left(ModifiersSpec.toBytes(data)), Some(peer))
    }

    /** The requests for mempool proofs that reach the network within `window`, as lists of ids. */
    def proofRequests(window: FiniteDuration): Seq[Seq[ModifierId]] =
      ncProbe.receiveWhile(window, window) {
        case stn: SendToNetwork if stn.message.spec.messageCode == RequestModifierSpec.messageCode =>
          stn.message.data.toOption.collect { case d: InvData if d.typeId == proofType => d.ids }
        case _ => None
      }.flatten
  }

  private def withFixture(testCode: Fixture => Any): Unit = {
    val fixture = new Fixture
    try {
      testCode(fixture)
    } finally {
      Await.result(fixture.system.terminate(), Duration.Inf)
    }
  }

  property("an announced proof the node does not have is asked for, once") {
    withFixture { ctx =>
      import ctx._
      status shouldBe Unknown
      announce(peerA)
      proofRequests(1.second) shouldBe Seq(Seq(proofId))
      status shouldBe Requested
    }
  }

  property("a delivered proof ends its request, and the delivery check asks nobody again") {
    withFixture { ctx =>
      import ctx._
      announce(peerA)
      proofRequests(1.second) shouldBe Seq(Seq(proofId))

      deliver(peerA)
      eventually {
        status shouldBe Unknown
      }

      // the check that was scheduled when the proof was asked for
      synchronizer ! CheckDelivery(peerA, proofType, proofId)
      proofRequests(1.second) shouldBe empty
      status shouldBe Unknown

      // the proof is held: another peer's announcement is not answered with a request ...
      announce(peerB)
      proofRequests(1.second) shouldBe empty

      // ... and a peer that asks for it is sent it
      synchronizer ! Message(RequestModifierSpec,
        Left(RequestModifierSpec.toBytes(InvData(proofType, Seq(proofId)))), Some(peerB))
      peerBHandler.fishForMessage(3.seconds) {
        case m: Message[_] if m.spec.messageCode == ModifiersSpec.messageCode =>
          m.data.toOption.exists {
            case d: ModifiersData => d.typeId == proofType && d.modifiers.keySet == Set(proofId)
            case _ => false
          }
        case _ => false
      }
    }
  }

  property("a proof that is not delivered is forgotten, as a transaction is, and not asked for again") {
    withFixture { ctx =>
      import ctx._
      deliveryTracker.setRequested(proofType, proofId, peerA)(_ => Cancellable.alreadyCancelled)
      status shouldBe Requested

      synchronizer ! CheckDelivery(peerA, proofType, proofId)
      eventually {
        status shouldBe Unknown
      }
      proofRequests(1.second) shouldBe empty

      // forgotten, not refused: the next announcement is taken up
      announce(peerB)
      proofRequests(1.second) shouldBe Seq(Seq(proofId))
    }
  }

  property("a proof already asked for is not asked for again while the first request is open") {
    withFixture { ctx =>
      import ctx._
      announce(peerA)
      announce(peerB)
      proofRequests(1.second) shouldBe Seq(Seq(proofId))
      status shouldBe Requested
    }
  }

  property("a proof nobody asked for is dropped, and its sender is not penalized") {
    withFixture { ctx =>
      import ctx._
      // late, after its request was forgotten, or a second copy: the same thing to the node
      deliver(peerA)
      val penalties = ncProbe.receiveWhile(1.second, 1.second) {
        case p: PenalizePeer => Some(p)
        case _ => None
      }.flatten
      penalties shouldBe empty
      status shouldBe Unknown

      // dropped, not kept: the node still asks for it when it is announced
      announce(peerB)
      proofRequests(1.second) shouldBe Seq(Seq(proofId))
    }
  }

  property("a node that took a transaction with its proof does not ask a peer for that proof") {
    withFixture { ctx =>
      import ctx._
      @SuppressWarnings(Array("org.wartremover.warts.OptionPartial"))
      val tx = validErgoTransactionGenTemplate(0, 0).sample.get._2
      val now = System.currentTimeMillis()
      val utx = new UnconfirmedTransaction(tx, Some(1000), now, now, None, None, Seq(proof))

      // the pool took the transaction: the node tells its peers about the proof and the transaction
      synchronizer ! SuccessfulTransaction(utx)
      ncProbe.fishForMessage(3.seconds) {
        case stn: SendToNetwork if stn.message.spec.messageCode == InvSpec.messageCode =>
          stn.message.data.toOption.exists {
            case d: InvData => d.typeId == proofType && d.ids == Seq(proofId)
            case _ => false
          }
        case _ => false
      }

      // a peer that took the same transaction announces the proof back
      announce(peerA)
      proofRequests(1.second) shouldBe empty
      status shouldBe Unknown

      // the node holds the proof for whoever asks, and for another transaction that names it
      synchronizer ! Message(RequestModifierSpec,
        Left(RequestModifierSpec.toBytes(InvData(proofType, Seq(proofId)))), Some(peerB))
      peerBHandler.fishForMessage(3.seconds) {
        case m: Message[_] if m.spec.messageCode == ModifiersSpec.messageCode =>
          m.data.toOption.exists {
            case d: ModifiersData => d.typeId == proofType && d.modifiers.keySet == Set(proofId)
            case _ => false
          }
        case _ => false
      }
    }
  }
}
