package org.ergoplatform.mining

import akka.actor.{ActorRef, ActorSystem}
import akka.pattern.StatusReply
import akka.testkit.{TestKit, TestProbe}
import org.ergoplatform.mining.CandidateGenerator.{Candidate, GenerateCandidate}
import org.ergoplatform.modifiers.ErgoFullBlock
import org.ergoplatform.network.ErgoNodeViewSynchronizerMessages.{FullBlockApplied, NewBlockMined}
import org.ergoplatform.nodeView.state.StateType
import org.ergoplatform.nodeView.{ErgoNodeViewRef, ErgoReadersHolderRef, LocallyGeneratedModifier}
import org.ergoplatform.settings.{ErgoSettings, ErgoSettingsReader}
import org.ergoplatform.utils.ErgoTestHelpers
import org.ergoplatform.wallet.utils.FileUtils
import org.scalatest.concurrent.Eventually
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.{Millis, Seconds, Span}
import scorex.util.ModifierId

import scala.concurrent.duration._

/**
  * What the candidate generator does with a solution that fits no candidate it holds.
  *
  * The generator holds its current candidate and, after it made a new one for the same
  * parent, the one before. A solution that fits neither is an everyday message on a
  * network with more than one miner: it is what a miner sends when another block came
  * first. `/mining/solution` takes one from anybody, without the API key.
  *
  * These tests need a proof of work under which a solution fits one candidate only. The
  * fake scheme of the test settings takes any solution for any candidate.
  */
class CandidateGeneratorSolutionSpec
  extends AnyFlatSpec
    with Matchers
    with ErgoTestHelpers
    with FileUtils
    with Eventually {

  import org.ergoplatform.utils.ErgoCoreTestConstants._

  implicit override val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = Span(30, Seconds), interval = Span(50, Millis))

  private val candidateGenDelay: FiniteDuration    = 5.seconds
  private val blockValidationDelay: FiniteDuration = 5.seconds
  private val newBlockDelay: FiniteDuration        = 30.seconds
  private val quiet: FiniteDuration                = 300.millis

  /**
    * A generator on a chain of its own.
    *
    * @param applyBlocks - whether the blocks it completes reach a node view holder that
    *                    applies them. If not, they stop at a probe, so the generator keeps
    *                    the candidates it has.
    */
  private class Fixture(system: ActorSystem, applyBlocks: Boolean) {
    private val read: ErgoSettings = ErgoSettingsReader.read()

    val pow = new CandidateBoundPowScheme(read.chainSettings.powScheme.k, read.chainSettings.powScheme.n)

    val settings: ErgoSettings = read.copy(
      // a chain written under the fake scheme would not pass this one
      directory = createTempDir.getAbsolutePath,
      nodeSettings = read.nodeSettings.copy(
        mining             = true,
        stateType          = StateType.Utxo,
        offlineGeneration  = true,
        verifyTransactions = true
      ),
      chainSettings = read.chainSettings.copy(blockInterval = 1.second, powScheme = pow)
    )

    val replies         = new TestProbe(system)
    val viewHolderProbe = new TestProbe(system)
    val mined           = new TestProbe(system)
    val applied         = new TestProbe(system)
    system.eventStream.subscribe(mined.ref, classOf[NewBlockMined])
    system.eventStream.subscribe(applied.ref, classOf[FullBlockApplied])

    private val viewHolder: ActorRef = ErgoNodeViewRef(settings)(system)
    private val readers: ActorRef    = ErgoReadersHolderRef(viewHolder)(system)

    val generator: ActorRef = CandidateGenerator(
      defaultMinerSecret.publicImage,
      readers,
      if (applyBlocks) viewHolder else viewHolderProbe.ref,
      settings
    )(system)

    def request(forced: Boolean = false): Candidate = {
      generator.tell(GenerateCandidate(Seq.empty, reply = true, forced = forced), replies.ref)
      replies.expectMsgPF(candidateGenDelay) { case StatusReply.Success(c: Candidate) => c }
    }

    /** The candidate the generator makes once it has turned to building on `parentId`. */
    def candidateOn(parentId: ModifierId): Candidate = eventually {
      val candidate = request()
      candidate.candidateBlock.parentOpt.map(_.id) shouldBe Some(parentId)
      candidate
    }

    def solve(candidate: CandidateBlock): ErgoFullBlock =
      pow.proveCandidate(candidate, defaultMinerSecret.w, 0, 1000).get

    def send(solution: AutolykosSolution): Unit = generator.tell(solution, replies.ref)

    def expectAccepted(): Unit = replies.expectMsg(blockValidationDelay, StatusReply.success(()))

    def expectRefused(because: String): Unit =
      replies.expectMsgPF(blockValidationDelay) {
        case StatusReply.Error(error) => error.getMessage should include(because)
      }

    def expectSentToViewHolder(block: ErgoFullBlock): Unit = {
      mined.expectMsg(NewBlockMined(block.header))
      viewHolderProbe.expectMsg(LocallyGeneratedModifier(block.header))
      block.mandatoryBlockSections.foreach { section =>
        viewHolderProbe.expectMsg(LocallyGeneratedModifier(section))
      }
    }

    def expectNothingSent(): Unit = {
      viewHolderProbe.expectNoMessage(quiet)
      mined.expectNoMessage(quiet)
    }

    def expectApplied(block: ErgoFullBlock): Unit =
      applied.fishForMessage(newBlockDelay) {
        case FullBlockApplied(header) => header.id == block.id
      }
  }

  private def withGenerator(applyBlocks: Boolean)(test: Fixture => Any): Unit = {
    val system = ActorSystem()
    try test(new Fixture(system, applyBlocks))
    finally TestKit.shutdownActorSystem(system)
  }

  it should "refuse a solution that fits no candidate it holds, and keep its candidate" in
    withGenerator(applyBlocks = false) { f =>
      import f._
      val candidate = request()
      val other     = candidate.candidateBlock.copy(timestamp = candidate.candidateBlock.timestamp + 1)

      send(solve(other).header.powSolution)
      expectRefused("no previous candidate")
      expectNothingSent()
      // it is the generator that was asked before, and it holds what it held
      request() should be theSameInstanceAs candidate

      val block = solve(candidate.candidateBlock)
      send(block.header.powSolution)
      expectAccepted()
      expectSentToViewHolder(block)
    }

  it should "refuse a solution that comes again after its block was applied" in
    withGenerator(applyBlocks = true) { f =>
      import f._
      val block = solve(request().candidateBlock)
      send(block.header.powSolution)
      expectAccepted()
      expectApplied(block)
      val next = candidateOn(block.id)

      // what a mining thread with more than one MineCmd sends
      (1 to 3).foreach { _ =>
        send(block.header.powSolution)
        expectRefused("no previous candidate")
        request() should be theSameInstanceAs next
      }

      // and the next block is mined as if nothing had come
      val nextBlock = solve(next.candidateBlock)
      send(nextBlock.header.powSolution)
      expectAccepted()
      expectApplied(nextBlock)
      nextBlock.header.parentId shouldBe block.id
    }

  it should "take a solution for the candidate before the current one" in
    withGenerator(applyBlocks = false) { f =>
      import f._
      val previous = request()
      Thread.sleep(5) // a candidate is told from another by its timestamp
      val current = request(forced = true)
      current.candidateBlock.timestamp should not be previous.candidateBlock.timestamp

      val block = solve(previous.candidateBlock)
      pow.validate(CandidateGenerator.completeBlock(current.candidateBlock, block.header.powSolution).header)
        .isFailure shouldBe true

      send(block.header.powSolution)
      expectAccepted()
      expectSentToViewHolder(block)
    }

  it should "refuse a solution that fits neither of its two candidates, and make a new one" in
    withGenerator(applyBlocks = false) { f =>
      import f._
      val previous = request()
      Thread.sleep(5)
      val current = request(forced = true)
      val other   = current.candidateBlock.copy(timestamp = current.candidateBlock.timestamp + 1)

      send(solve(other).header.powSolution)
      expectRefused("Invalid block mined")
      expectNothingSent()

      // as before this change: both candidates are dropped, and the next request makes one
      val fresh = request()
      (fresh eq current) shouldBe false
      (fresh eq previous) shouldBe false
      val block = solve(fresh.candidateBlock)
      send(block.header.powSolution)
      expectAccepted()
      expectSentToViewHolder(block)
    }

  it should "say that the block is solved to a solution that comes before the block is applied" in
    withGenerator(applyBlocks = false) { f =>
      import f._
      val block = solve(request().candidateBlock)
      send(block.header.powSolution)
      expectAccepted()
      expectSentToViewHolder(block)

      send(block.header.powSolution)
      expectRefused("Block already solved")
      expectNothingSent()
    }

}
