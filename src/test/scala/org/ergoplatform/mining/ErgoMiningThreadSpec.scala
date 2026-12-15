package org.ergoplatform.mining

import akka.actor.{ActorRef, ActorSystem}
import akka.pattern.StatusReply
import akka.testkit.{TestKit, TestProbe}
import org.ergoplatform.mining.CandidateGenerator.{Candidate, GenerateCandidate}
import org.ergoplatform.mining.ErgoMiningThread.{GetSolvedBlocksCount, SolvedBlocksCount}
import org.ergoplatform.modifiers.history.extension.ExtensionCandidate
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.settings.{ErgoSettings, ErgoSettingsReader}
import org.ergoplatform.utils.ErgoTestHelpers
import org.ergoplatform.utils.generators.ErgoCoreTransactionGenerators.invalidErgoTransactionGen
import org.scalatest.concurrent.Eventually
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.{Millis, Seconds, Span}
import scorex.crypto.authds.{ADDigest, SerializedAdProof}

import scala.concurrent.duration._

/**
  * The internal miner keeps one search going.
  *
  * The thread searches a batch of nonces for each `MineCmd` it sends itself. A second
  * `MineCmd` in its mailbox adds no hash rate, since the actor works through one message
  * at a time. It only puts more searches between the thread and the next candidate, and
  * when a search finds a solution every other `MineCmd` finds the same one again and
  * sends it again.
  */
class ErgoMiningThreadSpec extends AnyFlatSpec with Matchers with ErgoTestHelpers with Eventually {

  import org.ergoplatform.utils.ErgoCoreTestConstants._

  implicit override val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = Span(10, Seconds), interval = Span(10, Millis))

  private val solutionDelay: FiniteDuration = 5.seconds
  private val quiet: FiniteDuration         = 1.second

  /** A mining thread whose candidate generator is the test. */
  private class Fixture(system: ActorSystem) {
    private val read: ErgoSettings = ErgoSettingsReader.read()

    val pow = new CandidateBoundPowScheme(read.chainSettings.powScheme.k, read.chainSettings.powScheme.n)
    pow.searchMillis = 10

    private val settings: ErgoSettings = read.copy(
      // the thread's own poll would only add requests the test does not answer
      nodeSettings  = read.nodeSettings.copy(internalMinerPollingInterval = 1.hour),
      chainSettings = read.chainSettings.copy(powScheme = pow)
    )

    val generator = new TestProbe(system)
    generator.ignoreMsg { case _: GenerateCandidate => true }

    // a block is not built without a transaction, and nothing here looks into this one
    private val someTx = invalidErgoTransactionGen.sample.get

    val thread: ActorRef = ErgoMiningThread(settings, generator.ref, defaultMinerSecret.w)(system)

    def timestampOf(i: Int): Header.Timestamp = 1700000000000L + i

    /** The i-th candidate. Two candidates differ in their timestamps, as the thread expects. */
    def candidate(i: Int): Candidate = {
      val block = CandidateBlock(
        parentOpt    = None,
        version      = Header.InitialVersion,
        nBits        = settings.chainSettings.initialNBits,
        stateRoot    = ADDigest @@ Array.fill(33)(0: Byte),
        adProofBytes = SerializedAdProof @@ Array.emptyByteArray,
        transactions = Seq(someTx),
        timestamp    = timestampOf(i),
        extension    = ExtensionCandidate(Seq.empty),
        votes        = Array(0: Byte, 0: Byte, 0: Byte)
      )
      Candidate(block, pow.deriveExternalCandidate(block, defaultMinerPk), Seq.empty)
    }

    /** What the generator answers a poll with. */
    def serve(i: Int): Unit = thread.tell(StatusReply.success(candidate(i)), generator.ref)

    /** Serve a candidate and wait until the thread searches it. */
    def serveAndWait(i: Int): Unit = {
      serve(i)
      eventually(pow.searches.lastOption.map(_.timestamp) shouldBe Some(timestampOf(i)))
    }

    def expectSolution(): AutolykosSolution =
      generator.expectMsgType[AutolykosSolution](solutionDelay)
  }

  private def withThread(test: Fixture => Any): Unit = {
    val system = ActorSystem()
    try test(new Fixture(system))
    finally TestKit.shutdownActorSystem(system)
  }

  it should "send a solution once, however many candidates came before it" in withThread { f =>
    import f._
    pow.finds = false
    (1 to 6).foreach(serveAndWait)
    // a poll is answered with the cached candidate most of the time
    (1 to 20).foreach(_ => serve(6))

    pow.finds = true
    val solution = expectSolution()
    val block    = pow.proveCandidate(candidate(6).candidateBlock, defaultMinerSecret.w, 0, 1000).get
    solution.n.toSeq shouldBe block.header.powSolution.n.toSeq
    // each further copy of it would be another message here
    generator.expectNoMessage(quiet)
  }

  it should "turn to a new candidate after one search at most, however many came before it" in withThread { f =>
    import f._
    pow.finds        = false
    pow.searchMillis = 40
    (1 to 6).foreach(serveAndWait)

    serve(7)
    // Counted once the candidate is in the mailbox. A search that starts after this is one
    // whose MineCmd was in the mailbox ahead of the candidate, and the thread holds one.
    val startedBefore = pow.searches.size
    eventually(pow.searches.lastOption.map(_.timestamp) shouldBe Some(timestampOf(7)))
    val onTheOldCandidate =
      pow.searches.drop(startedBefore).takeWhile(_.timestamp == timestampOf(6))
    onTheOldCandidate.size should be <= 1
  }

  it should "search each nonce of a candidate once" in withThread { f =>
    import f._
    pow.finds = false
    (1 to 4).foreach(serveAndWait)
    eventually(pow.searches.count(_.timestamp == timestampOf(4)) should be >= 20)

    val ranges = pow.searches.filter(_.timestamp == timestampOf(4)).map(s => s.minNonce -> s.maxNonce)
    ranges.head._1 shouldBe 0L
    ranges.distinct.size shouldBe ranges.size
    ranges.zip(ranges.tail).foreach { case ((_, end), (nextStart, _)) => nextStart shouldBe end }
  }

  it should "stop at a solution and search again when a new candidate comes" in withThread { f =>
    import f._
    serve(1)
    val first = expectSolution()
    generator.expectNoMessage(quiet)
    // it does not go over the solved candidate again, also when it is served again
    pow.searches.size shouldBe 1
    (1 to 5).foreach(_ => serve(1))
    generator.expectNoMessage(quiet)
    pow.searches.size shouldBe 1

    // the generator took the solution
    thread.tell(StatusReply.success(()), generator.ref)
    serve(2)
    val second = expectSolution()
    second.n.toSeq should not be first.n.toSeq
    generator.expectNoMessage(quiet)

    // the generator refused the solution
    thread.tell(StatusReply.error("Block already solved"), generator.ref)
    serve(3)
    val third = expectSolution()
    third.n.toSeq should not be second.n.toSeq
    generator.expectNoMessage(quiet)

    pow.searches.map(_.timestamp) shouldBe Vector(timestampOf(1), timestampOf(2), timestampOf(3))
    thread.tell(GetSolvedBlocksCount, generator.ref)
    generator.expectMsg(SolvedBlocksCount(1))
  }

  it should "send one solution for a candidate that replaced others while it searched" in withThread { f =>
    import f._
    // three rounds of: candidates replace one another, then one of them is solved
    (0 until 3).foreach { round =>
      pow.finds = false
      val firstOfRound = round * 10 + 1
      (firstOfRound until firstOfRound + 5).foreach(serveAndWait)
      pow.finds = true
      expectSolution()
      generator.expectNoMessage(quiet)
    }
  }

}
