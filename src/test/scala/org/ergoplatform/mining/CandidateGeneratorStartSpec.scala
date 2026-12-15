package org.ergoplatform.mining

import akka.actor.{ActorRef, ActorSystem}
import akka.pattern.StatusReply
import akka.testkit.{TestKit, TestProbe}
import org.ergoplatform.mining.CandidateGenerator.{Candidate, GenerateCandidate}
import org.ergoplatform.network.ErgoNodeViewSynchronizerMessages.FullBlockApplied
import org.ergoplatform.nodeView.state.StateType
import org.ergoplatform.nodeView.{ErgoNodeViewRef, ErgoReadersHolderRef}
import org.ergoplatform.settings.{ErgoSettings, ErgoSettingsReader}
import org.ergoplatform.utils.ErgoTestHelpers
import org.ergoplatform.wallet.utils.FileUtils
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration._

/**
  * A candidate generator starts on a chain of any length.
  *
  * A network begins with one miner, and for a moment its chain holds one block. A miner
  * stopped at that height, or one whose generator is restarted at it, has to mine the
  * second block: nobody else will.
  */
class CandidateGeneratorStartSpec extends AnyFlatSpec with Matchers with ErgoTestHelpers with FileUtils {

  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val candidateGenDelay: FiniteDuration = 5.seconds
  private val newBlockDelay: FiniteDuration     = 30.seconds

  private val settings: ErgoSettings = {
    val read = ErgoSettingsReader.read()
    read.copy(
      directory = createTempDir.getAbsolutePath,
      nodeSettings = read.nodeSettings.copy(
        mining             = true,
        stateType          = StateType.Utxo,
        offlineGeneration  = true,
        verifyTransactions = true
      ),
      chainSettings = read.chainSettings.copy(blockInterval = 1.second)
    )
  }

  it should "start, and make a candidate, on a chain of one block" in {
    val system = ActorSystem()
    try {
      val probe = new TestProbe(system)
      system.eventStream.subscribe(probe.ref, classOf[FullBlockApplied])
      val viewHolder: ActorRef = ErgoNodeViewRef(settings)(system)
      val readers: ActorRef    = ErgoReadersHolderRef(viewHolder)(system)

      def newGenerator(): ActorRef =
        CandidateGenerator(defaultMinerSecret.publicImage, readers, viewHolder, settings)(system)

      def candidateFrom(generator: ActorRef): Candidate = {
        generator.tell(GenerateCandidate(Seq.empty, reply = true, forced = false), probe.ref)
        probe.fishForSpecificMessage(candidateGenDelay) { case StatusReply.Success(c: Candidate) => c }
      }

      // the first block of the chain
      val first = newGenerator()
      val block = settings.chainSettings.powScheme
        .proveCandidate(candidateFrom(first).candidateBlock, defaultMinerSecret.w, 0, 1000)
        .get
      first.tell(block.header.powSolution, probe.ref)
      probe.fishForMessage(newBlockDelay) {
        case FullBlockApplied(header) => header.id == block.id
        case _                        => false
      }
      // one generator at a time reads the node view
      val watcher = new TestProbe(system)
      watcher.watch(first)
      system.stop(first)
      watcher.expectTerminated(first, newBlockDelay)

      // what a restart of the node, or of the generator, starts from
      candidateFrom(newGenerator()).candidateBlock.parentOpt.map(_.id) shouldBe Some(block.id)
    } finally TestKit.shutdownActorSystem(system)
  }

}
