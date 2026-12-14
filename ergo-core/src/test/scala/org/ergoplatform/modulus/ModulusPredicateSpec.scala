package org.ergoplatform.modulus

import org.ergoplatform.ErgoBox
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.boxes.ErgoBoxSerializer
import org.scalacheck.Gen
import scorex.util.ModifierId
import sigma.serialization.ErgoTreeSerializer
import sigma.{Colls, VersionContext}

/**
  * Phase 2 verifier boundary: the commitment type, the proposition codec, and the
  * test vector stub.
  *
  * The codec tests deliberately go through sigma's real serializers rather than
  * asserting on byte layout alone. The whole point of the encoding is that stock
  * Ergo accepts it unchanged, and only the real parser can show that.
  */
class ModulusPredicateSpec extends ErgoCorePropertyTest {

  /** Activated protocol version 3 with ErgoTree language version 0, matching the
    * context the node builds in ErgoContext for a v4 block. */
  private def withVersions[T](f: => T): T = VersionContext.withVersions(3.toByte, 0.toByte)(f)

  private val commitmentGen: Gen[PredicateCommitment] =
    Gen.listOfN(PredicateCommitment.Length, Gen.choose(Byte.MinValue, Byte.MaxValue))
      .map(bs => PredicateCommitment.fromBytes(bs.toArray).get)

  private val bytesGen: Gen[Array[Byte]] =
    Gen.choose(0, 64).flatMap(n => Gen.listOfN(n, Gen.choose(Byte.MinValue, Byte.MaxValue)))
      .map(_.toArray)

  ///////////////////////////////////////////////////////////
  //                 PredicateCommitment                   //
  ///////////////////////////////////////////////////////////

  property("PredicateCommitment accepts exactly 32 bytes") {
    forAll(Gen.choose(0, 80)) { n =>
      val r = PredicateCommitment.fromBytes(Array.fill[Byte](n)(1))
      r.isSuccess shouldBe (n == PredicateCommitment.Length)
    }
  }

  property("PredicateCommitment rejects null rather than throwing") {
    PredicateCommitment.fromBytes(null).isFailure shouldBe true
  }

  property("PredicateCommitment compares by value and defends its bytes") {
    forAll(commitmentGen) { c =>
      PredicateCommitment.fromBytes(c.bytes).get shouldBe c
      // mutating the caller's array must not reach an already built commitment
      val raw = c.bytes.clone()
      val built = PredicateCommitment.fromBytes(raw).get
      raw(0) = (raw(0) + 1).toByte
      built shouldBe c
    }
  }

  ///////////////////////////////////////////////////////////
  //                PredicateProposition codec             //
  ///////////////////////////////////////////////////////////

  property("proposition round-trips and is fixed width") {
    forAll(commitmentGen) { c =>
      val bytes = PredicateProposition.toBytes(c)
      bytes.length shouldBe PredicateProposition.Length
      bytes.length shouldBe 36
      PredicateProposition.parse(bytes) shouldBe Some(c)
      PredicateProposition.isPredicateProposition(bytes) shouldBe true
    }
  }

  property("parse returns None for non-Modulus bytes and never throws") {
    forAll(bytesGen) { bs =>
      PredicateProposition.parse(bs) shouldBe None
    }
    PredicateProposition.parse(null) shouldBe None
  }

  property("parse rejects a proposition with a structural byte altered") {
    // bytes 0 to 2 are the ErgoTree header, the VLQ length and the marker; any
    // change to them means this is not a Modulus proposition
    forAll(commitmentGen, Gen.choose(0, 2)) { (c, idx) =>
      val bytes = PredicateProposition.toBytes(c)
      bytes(idx) = (bytes(idx) + 1).toByte
      PredicateProposition.parse(bytes) shouldBe None
    }
  }

  property("parse accepts every known version and rejects the rest") {
    forAll(commitmentGen) { c =>
      PredicateProposition.KnownVersions.foreach { v =>
        PredicateProposition.parseVersioned(PredicateProposition.toBytes(c, v)) shouldBe Some((c, v))
      }
      // byte 3 is the version: an unknown one is not a proposition this node reads
      val bytes = PredicateProposition.toBytes(c)
      (Byte.MinValue to Byte.MaxValue).map(_.toByte)
        .filterNot(PredicateProposition.KnownVersions.contains)
        .foreach { v =>
          bytes(3) = v
          PredicateProposition.parse(bytes) shouldBe None
        }
    }
  }

  property("there are five versions: three lock a statement, two a contract, and two name their proof by digest") {
    import PredicateProposition._
    // The bytes are the box format. A version renumbered is every box of it lost.
    Seq(VersionInline, VersionReferenced, VersionInlineDeflated, VersionContract,
      VersionContractReferenced) shouldBe Seq[Byte](1, 2, 3, 4, 5)
    KnownVersions shouldBe Set[Byte](1, 2, 3, 4, 5)
    KnownVersions.filter(isContract) shouldBe Set[Byte](4, 5)
    KnownVersions.filter(isReferenced) shouldBe Set[Byte](2, 5)
    (Byte.MinValue to Byte.MaxValue).map(_.toByte).filterNot(KnownVersions.contains).foreach { v =>
      isContract(v) shouldBe false
      isReferenced(v) shouldBe false
    }
  }

  ///////////////////////////////////////////////////////////
  //   The encoding needs no change to Ergo serialization  //
  ///////////////////////////////////////////////////////////

  property("every proposition parses as UnparsedErgoTree with bytes preserved") {
    forAll(commitmentGen) { c =>
      val bytes = PredicateProposition.toBytes(c)
      val tree = withVersions(ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(bytes))
      tree.root.isLeft shouldBe true
      tree.bytes shouldBe bytes
    }
  }

  property("a Modulus box survives a stock ErgoBox round-trip with a stable id") {
    forAll(commitmentGen) { c =>
      withVersions {
        val bytes = PredicateProposition.toBytes(c)
        val tree = ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(bytes)
        val box = new ErgoBox(1000000L, tree, Colls.emptyColl, Map.empty,
          ModifierId @@ ("11" * 32), 0.toShort, 0)

        val parsed = ErgoBoxSerializer.parseBytes(ErgoBoxSerializer.toBytes(box))

        parsed.propositionBytes shouldBe bytes
        parsed.id shouldBe box.id
        PredicateProposition.parse(parsed.propositionBytes) shouldBe Some(c)
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //              TestVectorPredicateVerifier              //
  ///////////////////////////////////////////////////////////

  property("stub accepts exactly its vectors") {
    forAll(commitmentGen, bytesGen, bytesGen) { (c, publicInputs, proof) =>
      val v = TestVectorPredicateVerifier((c, publicInputs, proof))
      v.verify(c, publicInputs, proof) shouldBe true
      v.size shouldBe 1
    }
  }

  property("stub rejects a vector with any component changed") {
    forAll(commitmentGen, commitmentGen, bytesGen, bytesGen) { (c, other, publicInputs, proof) =>
      whenever(c != other) {
        val v = TestVectorPredicateVerifier((c, publicInputs, proof))
        v.verify(other, publicInputs, proof) shouldBe false
        v.verify(c, publicInputs :+ 0.toByte, proof) shouldBe false
        v.verify(c, publicInputs, proof :+ 0.toByte) shouldBe false
      }
    }
  }

  property("stub does not let a proof cross between commitments") {
    forAll(commitmentGen, commitmentGen, bytesGen, bytesGen) { (a, b, publicInputs, proof) =>
      whenever(a != b) {
        // both commitments have an accepted vector, but with different proofs
        val v = TestVectorPredicateVerifier((a, publicInputs, proof), (b, publicInputs, proof :+ 1.toByte))
        v.verify(a, publicInputs, proof) shouldBe true
        v.verify(b, publicInputs, proof) shouldBe false
        v.verify(a, publicInputs, proof :+ 1.toByte) shouldBe false
      }
    }
  }

  property("rejectAll rejects everything, including nulls") {
    forAll(commitmentGen, bytesGen, bytesGen) { (c, publicInputs, proof) =>
      TestVectorPredicateVerifier.rejectAll.verify(c, publicInputs, proof) shouldBe false
    }
    TestVectorPredicateVerifier.rejectAll.verify(null, Array.emptyByteArray, Array.emptyByteArray) shouldBe false
  }
}
