package org.ergoplatform.mining

import akka.actor.{Actor, ActorRef, ActorRefFactory, Props}
import akka.pattern.StatusReply
import org.ergoplatform.mining.CandidateGenerator.{Candidate, GenerateCandidate}
import org.ergoplatform.settings.ErgoSettings
import scorex.util.ScorexLogging

import scala.concurrent.duration._
import scala.util.Random

/** ErgoMiningThread is a scala implementation of a miner using just CPU.
  * It tries to mimic GPU miner's behavior as to polling for new Candidates
  * and submitting solutions. Note that it is useful only for low mining difficulty
  * as its hashrate is just 1000 h/s */
class ErgoMiningThread(
  ergoSettings: ErgoSettings,
  candidateGenerator: ActorRef,
  sk: PrivateKey
) extends Actor
  with ScorexLogging {

  import org.ergoplatform.mining.ErgoMiningThread._

  private val powScheme = ergoSettings.chainSettings.powScheme
  private val NonceStep = 1000

  override def preStart(): Unit = {
    log.info(s"Starting miner thread: ${self.path.name}")
    // poll for new candidate periodically
    context.system.scheduler.scheduleWithFixedDelay(
      1.second,
      ergoSettings.nodeSettings.internalMinerPollingInterval,
      candidateGenerator,
      GenerateCandidate(Seq.empty, reply = true, forced = false)
    )(context.dispatcher, self)
  }

  override def postStop(): Unit =
    log.info(s"Stopping miner thread: ${self.path.name}")

  override def receive: Receive = {
    case StatusReply.Success(Candidate(candidateBlock, _, _)) =>
      log.info(s"Initiating block mining")
      context.become(mining(nonce = 0, candidateBlock, solvedBlocksCount = 0, searching = true))
      self ! MineCmd
    case StatusReply.Error(ex) =>
      log.error(s"Preparing candidate did not succeed", ex)
  }

  /**
    * @param searching - whether a `MineCmd` of this thread is on its way, in the mailbox or being
    *                  worked on. Modulus: the thread keeps one. Each `MineCmd` searches one batch
    *                  of nonces, so a second one adds no hash rate; it stands between the thread
    *                  and the next candidate, and it finds and sends again a solution that the
    *                  first has found.
    */
  def mining(
    nonce: Int,
    candidateBlock: CandidateBlock,
    solvedBlocksCount: Int,
    searching: Boolean
  ): Receive = {
    case StatusReply.Success(Candidate(cb, _, _)) =>
      // if we get new candidate instead of a cached one, mine it
      if (cb.timestamp != candidateBlock.timestamp) {
        context.become(mining(nonce = 0, cb, solvedBlocksCount, searching = true))
        // a search that is running goes on with the new candidate, one that ended is started again
        if (!searching) self ! MineCmd
      }
    case StatusReply.Error(ex) =>
      log.error(s"Accepting solution or preparing candidate did not succeed", ex)
    case StatusReply.Success(()) =>
      log.info(s"Solution accepted")
      context.become(mining(nonce, candidateBlock, solvedBlocksCount + 1, searching))
    case MineCmd =>
      val lastNonceToCheck = nonce + NonceStep
      powScheme.proveCandidate(candidateBlock, sk, nonce, lastNonceToCheck) match {
        case Some(newBlock) =>
          log.info(s"Found solution, sending it for validation")
          candidateGenerator ! newBlock.header.powSolution
          // the search ends with its solution, and the next candidate starts another
          context.become(mining(nonce, candidateBlock, solvedBlocksCount, searching = false))
        case None =>
          log.info(s"Trying nonce $lastNonceToCheck")
          context.become(mining(lastNonceToCheck, candidateBlock, solvedBlocksCount, searching = true))
          self ! MineCmd
      }
    case GetSolvedBlocksCount =>
      sender() ! SolvedBlocksCount(solvedBlocksCount)
  }

}

object ErgoMiningThread {

  case object MineCmd
  case object GetSolvedBlocksCount // metric just for testing purposes for now
  case class SolvedBlocksCount(count: Int)

  private def props(ergoSettings: ErgoSettings, minerRef: ActorRef, sk: BigInt): Props =
    Props(new ErgoMiningThread(ergoSettings, minerRef, sk))

  def apply(ergoSettings: ErgoSettings, minerRef: ActorRef, sk: BigInt)(
    implicit context: ActorRefFactory
  ): ActorRef =
    context.actorOf(props(ergoSettings, minerRef, sk), s"ErgoMiningThread-${Random.alphanumeric.take(5).mkString}")

}
