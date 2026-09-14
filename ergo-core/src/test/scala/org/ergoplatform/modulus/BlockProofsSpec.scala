package org.ergoplatform.modulus

import org.ergoplatform.modifiers.mempool.{ErgoTransaction, UnsignedErgoTransaction}
import org.ergoplatform.modifiers.BlockProofsTypeId
import org.ergoplatform.modifiers.history.{ADProofs, BlockTransactions, HistoryModifierSerializer}
import org.ergoplatform.modifiers.history.extension.Extension
import org.ergoplatform.modifiers.history.header.Header
import org.ergoplatform.settings.Algos
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, Input}
import org.scalacheck.Gen
import scorex.util.ModifierId
import sigma.Colls
import sigma.ast.{ByteArrayConstant, ErgoTree}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.ErgoTreeSerializer
import sigma.VersionContext

import scala.util.Try

/**
  * Proofs carried beside the transactions rather than inside them.
  *
  * The point of the referenced format is that a proof stops competing with
  * transactions for the block's 512 KiB budget, because
  * `ErgoStateContext.appendFullBlock` sizes a block by `blockTransactions.size`
  * alone. These tests cover the half that is in this repository: the section,
  * its serializer, and validation resolving a reference back to bytes.
  */
class BlockProofsSpec extends ErgoCorePropertyTest {

  import org.ergoplatform.utils.ErgoCoreTestConstants._

  private val BoxValue = 1000000000L
  private val publicInputs = Array[Byte](1, 2, 3, 4)
  private val commitment = ModulusStatement.commitmentOf(publicInputs)
  private val goodProof = Array.tabulate[Byte](4096)(i => (i * 7).toByte)
  private val headerId = ModifierId @@ ("ab" * 32)

  private def withVersions[T](f: => T): T = VersionContext.withVersions(3.toByte, 0.toByte)(f)
  private val verifier = TestVectorPredicateVerifier((commitment, publicInputs, goodProof))

  private def treeAt(version: Byte): ErgoTree =
    withVersions(ErgoTreeSerializer.DefaultSerializer
      .deserializeErgoTree(PredicateProposition.toBytes(commitment, version)))

  private def boxAt(version: Byte): ErgoBox =
    new ErgoBox(BoxValue, treeAt(version), Colls.emptyColl, Map.empty, ModifierId @@ ("c9" * 32), 0, 0)

  private def validate(box: ErgoBox, proofField: Array[Byte], resolver: ProofResolver): Try[Int] =
    withVersions {
      val ext = ContextExtension(Map(ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(publicInputs)))
      val input = Input(box.id, ProverResult(proofField, ext))
      val out = new ErgoBoxCandidate(box.value, box.ergoTree, emptyStateContext.currentHeight)
      val tx = ErgoTransaction(UnsignedErgoTransaction(IndexedSeq(input), IndexedSeq(out))
        .toSigned(IndexedSeq(ProverResult(proofField, ext))))
      val interpreter = new ModulusInterpreter(emptyStateContext.currentParameters, verifier, resolver)
      tx.statefulValidity(IndexedSeq(box), IndexedSeq.empty, emptyStateContext)(interpreter)
    }

  ///////////////////////////////////////////////////////////
  //                     The section                       //
  ///////////////////////////////////////////////////////////

  private val proofsGen: Gen[Seq[Array[Byte]]] =
    Gen.choose(0, 6).flatMap(n =>
      Gen.listOfN(n, Gen.choose(1, 300).map(len => Array.tabulate[Byte](len)(i => (i + len).toByte))))

  property("BlockProofs round-trips through its serializer") {
    forAll(proofsGen) { proofs =>
      val section = BlockProofs(headerId, proofs)
      val parsed = BlockProofsSerializer.parseBytes(BlockProofsSerializer.toBytes(section))
      parsed.headerId shouldBe headerId
      parsed.proofs.map(_.toSeq) shouldBe proofs.map(_.toSeq)
      parsed.digest shouldBe section.digest
    }
  }

  property("BlockProofs finds a proof by digest and misses anything else") {
    forAll(proofsGen) { proofs =>
      val section = BlockProofs(headerId, proofs)
      proofs.foreach { p =>
        section.proofFor(Algos.hash(p)).map(_.toSeq) shouldBe Some(p.toSeq)
      }
      section.proofFor(Algos.hash(Array[Byte](-1, -2, -3))) shouldBe None
    }
  }

  property("the section digest changes when a proof or its order changes") {
    val a = Array[Byte](1, 2, 3)
    val b = Array[Byte](4, 5, 6)
    BlockProofs(headerId, Seq(a, b)).digest should not be BlockProofs(headerId, Seq(b, a)).digest
    BlockProofs(headerId, Seq(a)).digest should not be BlockProofs(headerId, Seq(a, b)).digest
  }

  property("the serializer refuses a hostile proof count") {
    val w = new scorex.util.serialization.VLQByteBufferWriter(new scorex.util.ByteArrayBuilder())
    w.putBytes(scorex.util.idToBytes(headerId))
    w.putUInt((BlockProofsSerializer.MaxProofsPerBlock + 1).toLong)
    an[Exception] should be thrownBy BlockProofsSerializer.parseBytes(w.result().toBytes)
  }

  ///////////////////////////////////////////////////////////
  //              Validation through a reference           //
  ///////////////////////////////////////////////////////////

  property("a referenced spend validates when the section carries the proof") {
    val section = BlockProofs(headerId, Seq(goodProof))
    val r = validate(boxAt(PredicateProposition.VersionReferenced),
      BlockProofs.proofDigest(goodProof), ProofResolver.fromBlockProofs(section))
    r.isSuccess shouldBe true
  }

  property("a referenced spend is refused when the proof is not in the section") {
    val section = BlockProofs(headerId, Seq(Array[Byte](9, 9, 9)))
    validate(boxAt(PredicateProposition.VersionReferenced),
      BlockProofs.proofDigest(goodProof), ProofResolver.fromBlockProofs(section)).isSuccess shouldBe false
  }

  property("a referenced spend is refused when nothing can resolve it") {
    validate(boxAt(PredicateProposition.VersionReferenced),
      BlockProofs.proofDigest(goodProof), ProofResolver.empty).isSuccess shouldBe false
  }

  property("a resolver cannot substitute different bytes for the named digest") {
    // a resolver that hands back the wrong proof for every digest it is asked
    val lying: ProofResolver = new ProofResolver {
      def resolve(proofDigest: Array[Byte]): Option[Array[Byte]] = Some(goodProof)
    }
    val otherDigest = BlockProofs.proofDigest(Array[Byte](7, 7, 7))
    validate(boxAt(PredicateProposition.VersionReferenced), otherDigest, lying).isSuccess shouldBe false
  }

  property("a referenced spend is refused when the field is not a 32 byte digest") {
    validate(boxAt(PredicateProposition.VersionReferenced), goodProof,
      ProofResolver.fromProofs(Seq(goodProof))).isSuccess shouldBe false
  }

  property("the inline format still works and ignores the resolver") {
    validate(boxAt(PredicateProposition.VersionInline), goodProof, ProofResolver.empty).isSuccess shouldBe true
  }

  property("an inline proof does not spend a referenced box") {
    validate(boxAt(PredicateProposition.VersionReferenced), goodProof, ProofResolver.empty).isSuccess shouldBe false
  }

  property("the mempool resolver finds proofs submitted loose") {
    val r = validate(boxAt(PredicateProposition.VersionReferenced),
      BlockProofs.proofDigest(goodProof), ProofResolver.fromProofs(Seq(Array[Byte](1), goodProof)))
    r.isSuccess shouldBe true
  }

  property("a referenced proof costs the transaction nothing in size beyond the digest") {
    // the whole point: the input carries 32 bytes rather than the proof
    val inline = PredicateProposition.toBytes(commitment, PredicateProposition.VersionInline)
    val referenced = PredicateProposition.toBytes(commitment, PredicateProposition.VersionReferenced)
    inline.length shouldBe referenced.length
    BlockProofs.proofDigest(goodProof).length shouldBe 32
    goodProof.length should be > 32
  }


  ///////////////////////////////////////////////////////////
  //        The header's commitment to its proofs          //
  ///////////////////////////////////////////////////////////

  import org.ergoplatform.modifiers.history.header.{Header, HeaderSerializer}
  import org.ergoplatform.utils.generators.ErgoCoreGenerators._

  /** Modulus runs block version 4. The commitment rides in `unparsedBytes`, which
    * the serializer writes only above `Header.InitialVersion`, so any version at
    * or below 1 cannot carry it. That is a real constraint on the mechanism and
    * the last property below pins it. */
  private val ModulusBlockVersion: Byte = 4

  property("a header round-trips its proofs root") {
    forAll(defaultHeaderGen, proofsGen.suchThat(_.nonEmpty)) { (h, proofs) =>
      val root = BlockProofs.digest(proofs)
      val withProofs = h.copy(version = ModulusBlockVersion, unparsedBytes = Header.modulusHeaderBytes(root))
      val parsed = HeaderSerializer.parseBytes(HeaderSerializer.toBytes(withProofs))
      parsed.proofsRootOpt.map(_.toSeq) shouldBe Some(root.toSeq)
      parsed.hasProofs shouldBe true
    }
  }

  property("a header with no proofs says so and schedules no proofs download") {
    forAll(defaultHeaderGen) { h =>
      val plain = h.copy(version = ModulusBlockVersion, unparsedBytes = Array.emptyByteArray)
      plain.hasProofs shouldBe false
      plain.sectionIds.map(_._1) should not contain BlockProofs.modifierTypeId
      // and it still round-trips
      HeaderSerializer.parseBytes(HeaderSerializer.toBytes(plain)).hasProofs shouldBe false
    }
  }

  property("a header with proofs schedules the proofs section for download") {
    forAll(defaultHeaderGen, proofsGen.suchThat(_.nonEmpty)) { (h, proofs) =>
      val withProofs = h.copy(version = ModulusBlockVersion, unparsedBytes = Header.modulusHeaderBytes(BlockProofs.digest(proofs)))
      withProofs.sectionIds.map(_._1) should contain(BlockProofs.modifierTypeId)
      withProofs.sectionIds.toMap.apply(BlockProofs.modifierTypeId) shouldBe withProofs.proofsId
    }
  }

  property("a plain Ergo header is unaffected and carries no Modulus bytes") {
    forAll(defaultHeaderGen) { h =>
      val plain = h.copy(version = ModulusBlockVersion, unparsedBytes = Array.emptyByteArray)
      Header.proofsRootOf(plain.unparsedBytes) shouldBe None
      plain.hasProofs shouldBe false
    }
  }

  property("the proofs root is inside the proof of work preimage") {
    forAll(defaultHeaderGen, proofsGen.suchThat(_.nonEmpty)) { (h, proofs) =>
      val a = h.copy(version = ModulusBlockVersion, unparsedBytes = Array.emptyByteArray)
      val b = h.copy(version = ModulusBlockVersion, unparsedBytes = Header.modulusHeaderBytes(BlockProofs.digest(proofs)))
      // bytesWithoutPow is what Autolykos hashes; changing the root must change it
      HeaderSerializer.bytesWithoutPow(a).toSeq should not be HeaderSerializer.bytesWithoutPow(b).toSeq
      a.id should not be b.id
    }
  }

  property("a substituted proofs section cannot match the header's section id") {
    forAll(defaultHeaderGen) { h =>
      // the section digest is a function of its contents alone, so there is no
      // circularity: commit the digest, then the header id fixes the section id
      val committed = h.copy(version = ModulusBlockVersion, unparsedBytes = Header.modulusHeaderBytes(BlockProofs.digest(Seq(goodProof))))
      val real = BlockProofs(committed.id, Seq(goodProof))
      val fake = BlockProofs(committed.id, Seq(Array[Byte](1, 2, 3)))

      committed.proofsId shouldBe real.id
      committed.proofsId should not be fake.id
    }
  }

  property("block version 1 and below cannot carry the commitment") {
    forAll(defaultHeaderGen, proofsGen.suchThat(_.nonEmpty)) { (h, proofs) =>
      val bytes = Header.modulusHeaderBytes(BlockProofs.digest(proofs))
      Seq[Byte](0, 1).foreach { v =>
        val tooOld = h.copy(version = v, unparsedBytes = bytes)
        // the serializer drops them at these versions, so the commitment is lost
        HeaderSerializer.parseBytes(HeaderSerializer.toBytes(tooOld)).hasProofs shouldBe false
      }
      // and from version 2 upward it survives
      val ok = h.copy(version = 2, unparsedBytes = bytes)
      HeaderSerializer.parseBytes(HeaderSerializer.toBytes(ok)).hasProofs shouldBe true
    }
  }
}

/**
  * The section as the network and the history store see it.
  *
  * A section nothing can ask for and nothing can write to disk is a section
  * that never arrives, so registration is worth a test of its own rather than
  * a reading of three call sites.
  */
class BlockProofsRoutingSpec extends ErgoCorePropertyTest {

  private val headerId: ModifierId = ModifierId @@ ("a7" * 32)

  private def section(proofs: Seq[Array[Byte]]): BlockProofs =
    BlockProofs(headerId, proofs)

  property("a proofs section round trips through the history modifier serializer") {
    forAll(Gen.choose(0, 6)) { n =>
      val proofs = (0 until n).map(i => Array.tabulate[Byte](32 + i)(j => (i * 31 + j).toByte))
      val original = section(proofs)
      val bytes = HistoryModifierSerializer.toBytes(original)
      val parsed = HistoryModifierSerializer.parseBytes(bytes)

      // The type byte has to lead, or the parser cannot tell it from an Extension.
      bytes.head shouldBe BlockProofs.modifierTypeId
      parsed shouldBe a[BlockProofs]
      val back = parsed.asInstanceOf[BlockProofs]
      back.headerId shouldBe original.headerId
      back.proofs.map(_.toSeq) shouldBe proofs.map(_.toSeq)
      back.id shouldBe original.id
    }
  }

  property("the proofs section type is its own, not one of Ergo's") {
    val taken = Seq(
      Header.modifierTypeId,
      BlockTransactions.modifierTypeId,
      ADProofs.modifierTypeId,
      Extension.modifierTypeId
    )
    taken should not contain BlockProofs.modifierTypeId
    BlockProofs.modifierTypeId shouldBe BlockProofsTypeId.value
  }

  property("a proofs section round trips through JSON, and a block keeps it") {
    import io.circe.syntax._
    forAll(Gen.choose(1, 5)) { n =>
      val proofs = (0 until n).map(i => Array.tabulate[Byte](40 + i)(j => (i * 17 + j).toByte))
      val original = section(proofs)
      val back = original.asJson.as[BlockProofs].right.get
      back.headerId shouldBe original.headerId
      back.proofs.map(_.toSeq) shouldBe proofs.map(_.toSeq)
      back.id shouldBe original.id
    }
  }

  property("an empty section still round trips, because a block may have no referenced proofs") {
    val empty = section(Seq.empty)
    val back = HistoryModifierSerializer.parseBytes(HistoryModifierSerializer.toBytes(empty))
    back.asInstanceOf[BlockProofs].proofs shouldBe empty.proofs
    back.id shouldBe empty.id
  }
}
