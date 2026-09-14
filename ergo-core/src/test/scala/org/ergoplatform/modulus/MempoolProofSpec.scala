package org.ergoplatform.modulus

import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.modifiers.MempoolProofTypeId
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.{ErgoBoxCandidate, Input}
import org.scalacheck.Gen
import scorex.crypto.authds.ADKey
import scorex.util.bytesToId
import sigma.ast.ErgoTree
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.ErgoTreeSerializer
import sigma.VersionContext

/**
  * A proof travelling on its own, ahead of or behind its transaction.
  *
  * The referenced format splits a spend in two: the transaction names a proof by
  * digest, and the proof is a separate network object. These tests cover the
  * object itself, and the shape test the synchronizer uses to pair the halves
  * back up without any view of the UTXO set.
  */
class MempoolProofSpec extends ErgoCorePropertyTest {

  private val commitment = ModulusStatement.commitmentOf(Array[Byte](1, 2, 3, 4))

  private def withVersions[T](f: => T): T = VersionContext.withVersions(3.toByte, 0.toByte)(f)

  private val tree: ErgoTree = withVersions(ErgoTreeSerializer.DefaultSerializer
    .deserializeErgoTree(PredicateProposition.toBytes(commitment, PredicateProposition.VersionReferenced)))

  private val proofGen: Gen[Array[Byte]] =
    Gen.choose(1, 4000).map(len => Array.tabulate[Byte](len)(i => (i * 31 + len).toByte))

  private def spending(proofFields: Seq[Array[Byte]]): ErgoTransaction = {
    val results = proofFields.map(p => ProverResult(p, ContextExtension.empty)).toIndexedSeq
    val inputs = proofFields.zipWithIndex.map { case (_, i) =>
      Input(ADKey @@ Array.tabulate[Byte](32)(b => (b + i).toByte),
        ProverResult(Array.emptyByteArray, ContextExtension.empty))
    }.toIndexedSeq
    val out = new ErgoBoxCandidate(1000000000L, tree, 0)
    ErgoTransaction(UnsignedErgoTransaction(inputs, IndexedSeq(out)).toSigned(results))
  }

  ///////////////////////////////////////////////////////////
  //                     The object                        //
  ///////////////////////////////////////////////////////////

  property("a mempool proof round-trips and is named by the digest of its bytes") {
    forAll(proofGen) { proof =>
      val obj = MempoolProof(proof)
      obj.id shouldBe bytesToId(BlockProofs.proofDigest(proof))
      obj.modifierTypeId shouldBe MempoolProofTypeId.value
      val parsed = MempoolProofSerializer.parseBytes(MempoolProofSerializer.toBytes(obj))
      parsed.proof.toSeq shouldBe proof.toSeq
      parsed.id shouldBe obj.id
    }
  }

  property("the id is exactly what a referenced input names, so the two halves meet") {
    forAll(proofGen) { proof =>
      // the input carries proofDigest(proof); the object's id is derived the same way
      bytesToId(BlockProofs.proofDigest(proof)) shouldBe MempoolProof(proof).id
    }
  }

  property("the serializer refuses a hostile declared length") {
    val w = new scorex.util.serialization.VLQByteBufferWriter(new scorex.util.ByteArrayBuilder())
    w.putUInt(MempoolProofSerializer.MaxProofBytes.toLong + 1)
    an[Exception] should be thrownBy MempoolProofSerializer.parseBytes(w.result().toBytes)
  }

  property("the serializer refuses an empty proof") {
    val w = new scorex.util.serialization.VLQByteBufferWriter(new scorex.util.ByteArrayBuilder())
    w.putUInt(0L)
    an[Exception] should be thrownBy MempoolProofSerializer.parseBytes(w.result().toBytes)
  }

  ///////////////////////////////////////////////////////////
  //          Pairing a proof with its transaction         //
  ///////////////////////////////////////////////////////////

  property("proofsFor asks about every 32 byte input field and finds what is held") {
    forAll(proofGen, proofGen) { (a, b) =>
      val held = Seq(a, b).map(p => bytesToId(BlockProofs.proofDigest(p)) -> p).toMap
      val tx = spending(Seq(BlockProofs.proofDigest(a), BlockProofs.proofDigest(b)))
      val found = MempoolProof.proofsFor(Seq(tx), d => held.get(bytesToId(d)))
      found.map(_.toSeq).toSet shouldBe Set(a.toSeq, b.toSeq)
    }
  }

  property("proofsFor returns nothing for a transaction with no 32 byte field") {
    forAll(proofGen.suchThat(_.length != 32)) { inline =>
      val tx = spending(Seq(inline))
      MempoolProof.proofsFor(Seq(tx), _ => Some(Array[Byte](1))) shouldBe empty
    }
  }

  property("proofsFor holds one copy when two inputs name the same proof") {
    forAll(proofGen) { proof =>
      val digest = BlockProofs.proofDigest(proof)
      val tx = spending(Seq(digest, digest))
      MempoolProof.proofsFor(Seq(tx), _ => Some(proof)).size shouldBe 1
    }
  }

  property("proofsFor reports only what the node actually holds") {
    forAll(proofGen) { proof =>
      val tx = spending(Seq(BlockProofs.proofDigest(proof)))
      MempoolProof.proofsFor(Seq(tx), _ => None) shouldBe empty
    }
  }
}
