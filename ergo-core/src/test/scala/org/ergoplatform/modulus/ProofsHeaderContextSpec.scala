package org.ergoplatform.modulus

import org.ergoplatform.modifiers.history.PreHeader
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.nodeView.state.UpcomingStateContext
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.utils.generators.ErgoCoreGenerators.defaultHeaderGen
import org.ergoplatform.wallet.interpreter.ErgoInterpreter
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input}
import org.scalacheck.Gen
import scorex.crypto.hash.Digest32
import scorex.util.{idToBytes, ModifierId}
import sigma.Colls
import sigma.interpreter.{ContextExtension, ProverResult}

import scala.util.Try

/**
  * A block that carries a proofs section, seen from the block after it.
  *
  * Such a block's header commits to the section in `unparsedBytes`, the one place
  * in a header Ergo never wrote to. A script context holds the last headers, and
  * sigma requires the newest of them to be the parent the next block names. It
  * takes each header's id from the header's bytes. So a header handed to a context
  * without its unparsed bytes is another header there, the requirement fails, and
  * nothing can be validated for the next block: not a spend, not the emission
  * transaction, so not a block. On a devnet the miner stopped at the first block
  * that carried a version 5 proof and never built another (`DIVERGENCE.md` row 70).
  *
  * These properties hold the conversion to what the chain needs of it: the header
  * a context holds is the header the chain has, by id and by bytes, and the block
  * after one with a proofs section validates like the block after any other.
  */
class ProofsHeaderContextSpec extends ErgoCorePropertyTest {

  import ContractGenerators.withVersions
  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val rootGen: Gen[Digest32] =
    Gen.listOfN(32, Gen.choose(Byte.MinValue, Byte.MaxValue)).map(bytes => Digest32 @@ bytes.toArray)

  /** A header of a version that writes its unparsed bytes, which every version after
    * the first does, at a height a block can follow. */
  private val plainGen: Gen[Header] = for {
    header <- defaultHeaderGen
    version <- Gen.choose(2, 4)
    height <- Gen.choose(1, 1000000)
  } yield header.copy(version = version.toByte, height = height, unparsedBytes = Array.emptyByteArray)

  /** The same header as a block with a proofs section writes it. */
  private def committing(header: Header, root: Digest32): Header =
    header.copy(unparsedBytes = Header.modulusHeaderBytes(root))

  property("a header that commits to a proofs section keeps its id in a script context") {
    forAll(plainGen, rootGen) { (plain, root) =>
      val committed = committing(plain, root)
      committed.hasProofs shouldBe true
      committed.id should not be plain.id
      Header.toSigma(committed).id.toArray shouldBe idToBytes(committed.id)
      Header.toSigma(committed).unparsedBytes.toArray shouldBe committed.unparsedBytes
    }
  }

  property("a header that commits to none is what it was there") {
    forAll(plainGen) { plain =>
      Header.toSigma(plain).id.toArray shouldBe idToBytes(plain.id)
      Header.toSigma(plain).unparsedBytes.toArray shouldBe Array.emptyByteArray
    }
  }

  property("whatever a header's unparsed bytes are, a script context holds the same header") {
    // Not only the thirty-three bytes Modulus writes: the id is the hash of all of them.
    forAll(plainGen, Gen.choose(1, 255).flatMap(Gen.listOfN(_, Gen.choose(Byte.MinValue, Byte.MaxValue)))) {
      (plain, extra) =>
        val header = plain.copy(unparsedBytes = extra.toArray)
        Header.toSigma(header).id.toArray shouldBe idToBytes(header.id)
    }
  }

  ///////////////////////////////////////////////////////////
  //                  The block after it                   //
  ///////////////////////////////////////////////////////////

  /** The state a block is validated against when `last` is the chain's best header. */
  private def after(last: Header): UpcomingStateContext =
    emptyStateContext.copy(
      lastHeaders = Seq(last),
      predictedHeader = PreHeader(Some(last), last.version, defaultMinerPkPoint,
        last.timestamp + 1, last.nBits, Array.fill(3)(0: Byte)))(chainSettings)

  /** Anyone's box moved whole, which is as little as a transaction can ask of a
    * script context: that there is one. */
  private def moved(context: UpcomingStateContext): Try[Int] = {
    val spent = new ErgoBox(1000000000L, TrueTree, Colls.emptyColl, Map.empty, ModifierId @@ ("c9" * 32), 0, 0)
    val nothing = ProverResult(Array.emptyByteArray, ContextExtension.empty)
    val output = new ErgoBoxCandidate(spent.value, TrueTree, context.currentHeight)
    val tx = ErgoTransaction(
      UnsignedErgoTransaction(IndexedSeq(Input(spent.id, nothing)), IndexedSeq(output)).toSigned(IndexedSeq(nothing)))
    val interpreter: ErgoInterpreter = ModulusInterpreter(context.currentParameters, chainSettings)
    withVersions {
      tx.statefulValidity(IndexedSeq(spent), IndexedSeq.empty, context)(interpreter)
    }
  }

  property("a transaction validates in the block after one that carries a proofs section") {
    forAll(plainGen, rootGen) { (plain, root) =>
      val committed = committing(plain, root)
      val next = after(committed)
      next.currentHeight shouldBe committed.height + 1
      next.sigmaLastHeaders(0).id shouldBe next.sigmaPreHeader.parentId
      moved(next).isSuccess shouldBe true
      // And as it does after a block that carries none.
      moved(after(plain)).isSuccess shouldBe true
    }
  }

  property("and in the blocks after that, while the header is still among the last ten") {
    // The context also requires each of its headers to be the parent of the one
    // before it, so a header with a wrong id breaks every block that still holds it.
    forAll(plainGen, rootGen) { (plain, root) =>
      val committed = committing(plain, root)
      val child = plain.copy(parentId = committed.id, height = committed.height + 1,
        timestamp = committed.timestamp + 1)
      val context = emptyStateContext.copy(
        lastHeaders = Seq(child, committed),
        predictedHeader = PreHeader(Some(child), child.version, defaultMinerPkPoint,
          child.timestamp + 1, child.nBits, Array.fill(3)(0: Byte)))(chainSettings)
      moved(context).isSuccess shouldBe true
    }
  }
}
