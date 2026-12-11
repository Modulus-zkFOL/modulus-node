package org.ergoplatform.modulus

import org.ergoplatform.ErgoBox.{R4, R5}
import org.ergoplatform.modifiers.mempool.ErgoTransaction
import org.ergoplatform.nodeView.ErgoContext
import org.ergoplatform.sdk.wallet.protocol.context.TransactionContext
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.utils.ErgoCorePropertyTest
import org.ergoplatform.wallet.protocol.context.InputContext
import org.ergoplatform.{DataInput, ErgoBox, ErgoBoxCandidate, Input}
import org.scalacheck.Gen
import scorex.crypto.hash.Blake2b256
import scorex.util.ModifierId
import scorex.util.encode.Base16
import sigma.Extensions.ArrayOps
import sigma.ast.{BooleanConstant, ByteArrayConstant, ConcreteCollection, ErgoTree, EvaluatedValue}
import sigma.ast.{IntArrayConstant, LongArrayConstant, LongConstant, SLong, SType}
import sigma.data.{Digest32Coll, Digest32CollRType}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.ErgoTreeSerializer.DefaultSerializer

/**
  * What a context descriptor evaluates to, which is consensus the moment a box
  * commits to one: these integers are the public columns a proof is verified
  * against.
  *
  * Each expectation here is worked out from the box by a route the implementation
  * does not take. A 32 byte quantity is compared as one big integer against the
  * bytes it came from, so the word order and the shifts are checked together and
  * a reader that got both wrong the same way does not pass. The cases that matter
  * most are the ones where the thing asked for is missing or is something else,
  * because that is where two readers are likeliest to part.
  */
class ContextFactsSpec extends ErgoCorePropertyTest {

  import ContextFact._
  import ContractGenerators._
  import org.ergoplatform.utils.ErgoCoreTestConstants._

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = 1000)

  private def evaluated(spend: SpendView, facts: ContextFact*): Seq[Long] =
    ContextFacts.of(ContextDescriptor.of(facts).get, spend).toSeq

  private def fact(spend: SpendView, f: ContextFact): Long = evaluated(spend, f).head

  /** The integer that words spell, most significant first. */
  private def joined(ws: Seq[Long]): BigInt = ws.foldLeft(BigInt(0))((acc, w) => (acc << 32) + w)

  private def digest(spend: SpendView, f: Int => ContextFact): BigInt =
    joined(evaluated(spend, words(f): _*))

  private def unsigned(bytes: Array[Byte]): BigInt = BigInt(1, bytes)

  /** The eight words of 32 bytes, taken off the big integer and not off the bytes. */
  private def wordsOf(bytes: Array[Byte]): Seq[Long] = {
    bytes.length shouldBe 32
    (0 until 8).map(w => ((unsigned(bytes) >> (32 * (7 - w))) & BigInt(0xffffffffL)).toLong)
  }

  /** Bytes an unsigned VLQ takes, which is how a box's value is written in front of its script. */
  private def vlqLength(n: Long): Int = {
    var length = 1
    var rest = n >>> 7
    while (rest != 0) {
      length += 1
      rest >>>= 7
    }
    length
  }

  /**
    * The script as it lies in the bytes a box is written as, found without asking
    * the tree for it: what is left between the value in front and everything a
    * twin box with a script of known length has behind.
    */
  private def scriptAsWritten(box: ErgoBoxCandidate): Array[Byte] = {
    val bytes = box.bytesWithNoRef
    val twin = new ErgoBoxCandidate(
      box.value, TrueTree, box.creationHeight, box.additionalTokens, box.additionalRegisters)
    val behind = twin.bytesWithNoRef.length - vlqLength(box.value) - TrueTree.bytes.length
    bytes.slice(vlqLength(box.value), bytes.length - behind)
  }

  private def scriptHash(box: ErgoBoxCandidate): Array[Byte] = Blake2b256.hash(scriptAsWritten(box))

  ///////////////////////////////////////////////////////////
  //                   A spend, by hand                    //
  ///////////////////////////////////////////////////////////

  private val txId = ModifierId @@ ("c9" * 32)
  private val otherTxId = ModifierId @@ ("5e" * 32)

  private val ruleTree = predicateTree(Array.tabulate[Byte](32)(i => (i * 7 + 1).toByte))

  private def token(seed: Int): ErgoBox.TokenId =
    Digest32Coll @@ Array.tabulate[Byte](32)(i => (seed + i * 3).toByte).toColl

  private val tokenA = token(0xa0)
  private val tokenB = token(0x0b)
  private val marker = Array.tabulate[Byte](32)(i => (i * 5 + 3).toByte)

  private def box(value: Long,
                  tree: ErgoTree,
                  height: Int,
                  tokens: Seq[(ErgoBox.TokenId, Long)] = Seq.empty,
                  registers: Registers = Map.empty,
                  from: ModifierId = txId,
                  index: Short = 0): ErgoBox =
    new ErgoBox(value, tree, tokens.toArray.toColl, registers, from, index, height)

  private def candidate(value: Long,
                        tree: ErgoTree,
                        height: Int,
                        tokens: Seq[(ErgoBox.TokenId, Long)] = Seq.empty,
                        registers: Registers = Map.empty): ErgoBoxCandidate =
    new ErgoBoxCandidate(value, tree, height, tokens.toArray.toColl, registers)

  private val self = box(
    5000000000000L, ruleTree, 100,
    tokens = Seq(tokenA -> 7L, tokenB -> Long.MaxValue),
    registers = Map(
      R4 -> LongArrayConstant(Array(900L, 0L, Long.MaxValue)),
      R5 -> ByteArrayConstant(marker)))

  private val feeBox = box(1000000L, TrueTree, 150, index = 1)

  private val read = box(
    42L, p2pkTree, 7,
    tokens = Seq(tokenB -> 3L),
    registers = Map(R4 -> LongConstant(5L)),
    from = otherTxId)

  private val continued = candidate(
    4750000000000L, ruleTree, 1000,
    tokens = Seq(tokenA -> 7L),
    registers = Map(R4 -> LongArrayConstant(Array(1620L))))

  private val paid = candidate(
    250000000000L, p2pkTree, 1000,
    registers = Map(R4 -> ByteArrayConstant(self.id)))

  private val fee = candidate(1000000L, TrueTree, 1000)

  private val spend =
    SpendView(0, IndexedSeq(self, feeBox), IndexedSeq(read), IndexedSeq(continued, paid, fee))

  property("each kind reads what the box holds") {
    val expected: Seq[(ContextFact, Long)] = Seq(
      One -> 1L,
      Const(0L) -> 0L,
      Const(123L) -> 123L,
      Const(Long.MaxValue) -> Long.MaxValue,
      Count(Counted.Inputs) -> 2L,
      Count(Counted.Outputs) -> 3L,
      Count(Counted.DataInputs) -> 1L,
      SelfIndex -> 0L,
      Value(BoxRef.Self) -> 5000000000000L,
      Value(BoxRef.Input(0)) -> 5000000000000L,
      Value(BoxRef.Input(1)) -> 1000000L,
      Value(BoxRef.Output(0)) -> 4750000000000L,
      Value(BoxRef.Output(1)) -> 250000000000L,
      Value(BoxRef.Output(2)) -> 1000000L,
      Value(BoxRef.DataInput(0)) -> 42L,
      Creation(BoxRef.Self) -> 100L,
      Creation(BoxRef.Input(1)) -> 150L,
      Creation(BoxRef.Output(0)) -> 1000L,
      Creation(BoxRef.DataInput(0)) -> 7L,
      RegLen(BoxRef.Self, 4) -> 3L,
      RegLong(BoxRef.Self, 4, 0) -> 900L,
      RegLong(BoxRef.Self, 4, 1) -> 0L,
      RegLong(BoxRef.Self, 4, 2) -> Long.MaxValue,
      RegLen(BoxRef.Output(0), 4) -> 1L,
      RegLong(BoxRef.Output(0), 4, 0) -> 1620L,
      Tokens(BoxRef.Self) -> 2L,
      Tokens(BoxRef.Input(1)) -> 0L,
      Tokens(BoxRef.Output(0)) -> 1L,
      Tokens(BoxRef.DataInput(0)) -> 1L,
      TokenAmount(BoxRef.Self, 0) -> 7L,
      TokenAmount(BoxRef.Self, 1) -> Long.MaxValue,
      TokenAmount(BoxRef.Output(0), 0) -> 7L,
      TokenAmount(BoxRef.DataInput(0), 0) -> 3L)

    evaluated(spend, expected.map(_._1): _*) shouldBe expected.map(_._2)
    // And one at a time, so that no entry leans on the one before it.
    expected.foreach { case (f, value) => fact(spend, f) shouldBe value }
  }

  property("a 32 byte quantity is its eight words, most significant first") {
    digest(spend, Script(BoxRef.Self, _)) shouldBe unsigned(scriptHash(self))
    digest(spend, Script(BoxRef.Input(1), _)) shouldBe unsigned(scriptHash(feeBox))
    digest(spend, Script(BoxRef.Output(1), _)) shouldBe unsigned(scriptHash(paid))
    digest(spend, Script(BoxRef.DataInput(0), _)) shouldBe unsigned(scriptHash(read))

    digest(spend, BoxId(BoxRef.Self, _)) shouldBe unsigned(self.id)
    digest(spend, BoxId(BoxRef.Input(1), _)) shouldBe unsigned(feeBox.id)
    digest(spend, BoxId(BoxRef.DataInput(0), _)) shouldBe unsigned(read.id)

    digest(spend, RegWord(BoxRef.Self, 5, _)) shouldBe unsigned(marker)
    digest(spend, RegWord(BoxRef.Output(1), 4, _)) shouldBe unsigned(self.id)

    digest(spend, TokenId(BoxRef.Self, 0, _)) shouldBe unsigned(tokenA.toArray)
    digest(spend, TokenId(BoxRef.Self, 1, _)) shouldBe unsigned(tokenB.toArray)
    digest(spend, TokenId(BoxRef.DataInput(0), 0, _)) shouldBe unsigned(tokenB.toArray)

    // The word order, pinned on bytes whose words are all different and known.
    val counting = Array.tabulate[Byte](32)(i => i.toByte)
    val counted = SpendView(0, IndexedSeq(box(1L, TrueTree, 0,
      registers = Map(R4 -> ByteArrayConstant(counting)))), IndexedSeq.empty, IndexedSeq.empty)
    evaluated(counted, words(RegWord(BoxRef.Self, 4, _)): _*) shouldBe Seq(
      0x00010203L, 0x04050607L, 0x08090a0bL, 0x0c0d0e0fL,
      0x10111213L, 0x14151617L, 0x18191a1bL, 0x1c1d1e1fL)

    // A word is unsigned: bytes with the top bit set do not come out negative.
    val high = Array.fill[Byte](32)(0xff.toByte)
    val highest = SpendView(0, IndexedSeq(box(1L, TrueTree, 0,
      registers = Map(R4 -> ByteArrayConstant(high)))), IndexedSeq.empty, IndexedSeq.empty)
    evaluated(highest, words(RegWord(BoxRef.Self, 4, _)): _*) shouldBe Seq.fill(8)(0xffffffffL)
  }

  property("what a rule compares is equal exactly when the bytes are") {
    // Same script on the spent box and the box that continues it, another on the payment.
    evaluated(spend, words(Script(BoxRef.Output(0), _)): _*) shouldBe
      evaluated(spend, words(Script(BoxRef.Self, _)): _*)
    evaluated(spend, words(Script(BoxRef.Output(1), _)): _*) should not be
      evaluated(spend, words(Script(BoxRef.Self, _)): _*)
    // The payment carries the spent box's id, and nobody else's.
    evaluated(spend, words(RegWord(BoxRef.Output(1), 4, _)): _*) shouldBe
      evaluated(spend, words(BoxId(BoxRef.Self, _)): _*)
    evaluated(spend, words(RegWord(BoxRef.Output(1), 4, _)): _*) should not be
      evaluated(spend, words(BoxId(BoxRef.Input(1), _)): _*)
  }

  property("self is the input at the spent index, whichever that is") {
    forAll(spendGen, descriptorGen) { (generated, descriptor) =>
      val viaSelf = ContextFacts.of(descriptor, generated)
      val viaIndex = ContextFacts.of(ContextDescriptor.of(descriptor.facts.map(named(generated))).get, generated)
      viaIndex shouldBe viaSelf
    }
    fact(spend.copy(selfIndex = 1), SelfIndex) shouldBe 1L
    fact(spend.copy(selfIndex = 1), Value(BoxRef.Self)) shouldBe 1000000L
  }

  /** `fact` with every reference to self spelled as the input it is. */
  private def named(spend: SpendView)(fact: ContextFact): ContextFact = {
    def of(ref: BoxRef): BoxRef = if (ref == BoxRef.Self) BoxRef.Input(spend.selfIndex) else ref
    fact match {
      case Value(b) => Value(of(b))
      case Creation(b) => Creation(of(b))
      case Script(b, w) => Script(of(b), w)
      case BoxId(b, w) => BoxId(of(b), w)
      case RegLen(b, r) => RegLen(of(b), r)
      case RegLong(b, r, i) => RegLong(of(b), r, i)
      case RegWord(b, r, w) => RegWord(of(b), r, w)
      case Tokens(b) => Tokens(of(b))
      case TokenId(b, s, w) => TokenId(of(b), s, w)
      case TokenAmount(b, s) => TokenAmount(of(b), s)
      case other => other
    }
  }

  ///////////////////////////////////////////////////////////
  //                 What is not there is 0                //
  ///////////////////////////////////////////////////////////

  property("a box, register, element or token that is not there reads as 0") {
    val absent: Seq[ContextFact] = Seq(
      // boxes past the end of each list
      Value(BoxRef.Input(2)),
      Value(BoxRef.Output(3)),
      Value(BoxRef.DataInput(1)),
      Value(BoxRef.Input(0xffff)),
      Creation(BoxRef.Output(3)),
      Tokens(BoxRef.Output(3)),
      RegLen(BoxRef.DataInput(1), 4),
      RegLong(BoxRef.Input(2), 4, 0),
      TokenAmount(BoxRef.Output(3), 0),
      // registers the box does not have
      RegLen(BoxRef.Self, 6),
      RegLong(BoxRef.Self, 6, 0),
      RegLen(BoxRef.Input(1), 4),
      RegLong(BoxRef.Output(2), 4, 0),
      // elements past the end of the one it has
      RegLong(BoxRef.Self, 4, 3),
      RegLong(BoxRef.Self, 4, 0xffff),
      // token slots past the last
      TokenAmount(BoxRef.Self, 2),
      TokenAmount(BoxRef.Self, 0xff),
      TokenAmount(BoxRef.Input(1), 0))

    absent.foreach(f => fact(spend, f) shouldBe 0L)

    val absentDigests: Seq[Int => ContextFact] = Seq(
      Script(BoxRef.Output(3), _),
      Script(BoxRef.Input(2), _),
      BoxId(BoxRef.Input(2), _),
      BoxId(BoxRef.DataInput(1), _),
      RegWord(BoxRef.Self, 6, _),
      RegWord(BoxRef.Output(3), 4, _),
      TokenId(BoxRef.Self, 2, _),
      TokenId(BoxRef.Input(1), 0, _))

    absentDigests.foreach(f => evaluated(spend, words(f): _*) shouldBe Seq.fill(8)(0L))
  }

  private def holding(r4: EvaluatedValue[_ <: SType]): SpendView =
    SpendView(0, IndexedSeq(box(1L, TrueTree, 0, registers = Map(R4 -> r4))),
      IndexedSeq.empty, IndexedSeq.empty)

  /** Everything the three register facts say of R4, in one row. */
  private def register(spend: SpendView): (Long, Seq[Long], Seq[Long]) = (
    fact(spend, RegLen(BoxRef.Self, 4)),
    evaluated(spend, (0 until 4).map(RegLong(BoxRef.Self, 4, _)): _*),
    evaluated(spend, words(RegWord(BoxRef.Self, 4, _)): _*))

  private val nothing = (0L, Seq.fill(4)(0L), Seq.fill(8)(0L))

  property("a register is read as the one type the fact names") {
    register(holding(LongArrayConstant(Array(5L, 6L, 7L)))) shouldBe
      ((3L, Seq(5L, 6L, 7L, 0L), Seq.fill(8)(0L)))

    register(holding(LongArrayConstant(Array.empty[Long]))) shouldBe nothing

    register(holding(ByteArrayConstant(marker))) shouldBe
      ((0L, Seq.fill(4)(0L), wordsOf(marker)))

    // 32 bytes exactly: a byte short, a byte over, none, and two digests are not one.
    Seq(0, 1, 31, 33, 64).foreach { length =>
      register(holding(ByteArrayConstant(Array.fill[Byte](length)(7)))) shouldBe nothing
    }

    // A bare long is not a collection of one, and neither is a collection of ints.
    register(holding(LongConstant(5L))) shouldBe nothing
    register(holding(IntArrayConstant(Array(5, 6, 7)))) shouldBe nothing
    register(holding(BooleanConstant.fromBoolean(true))) shouldBe nothing

    // Longs written as a collection node and not as a constant: sigma will hold one
    // in a register, and it is a second spelling of the same values, so it is not read.
    val spelled = ConcreteCollection(Array[sigma.ast.Value[SLong.type]](LongConstant(5L), LongConstant(6L)), SLong)
    register(holding(spelled)) shouldBe nothing
  }

  property("a quantity the JVM holds as negative reads as 0") {
    register(holding(LongArrayConstant(Array(-1L, Long.MinValue, 1L)))) shouldBe
      ((3L, Seq(0L, 0L, 1L, 0L), Seq.fill(8)(0L)))

    // sigma reads a box's value and its token amounts as unsigned, so one written
    // past 2^63 arrives as a negative long. A cell has no negative.
    val overdrawn = candidate(-5L, TrueTree, -3, tokens = Seq(tokenA -> -1L, tokenB -> 2L))
    val strange = SpendView(-1, IndexedSeq.empty, IndexedSeq.empty, IndexedSeq(overdrawn))
    evaluated(strange,
      Value(BoxRef.Output(0)), Creation(BoxRef.Output(0)), Tokens(BoxRef.Output(0)),
      TokenAmount(BoxRef.Output(0), 0), TokenAmount(BoxRef.Output(0), 1), SelfIndex,
      Value(BoxRef.Self), Count(Counted.Inputs)) shouldBe Seq(0L, 0L, 2L, 0L, 2L, 0L, 0L, 0L)
    // The token is still there to be identified, whatever its amount reads as.
    digest(strange, TokenId(BoxRef.Output(0), 0, _)) shouldBe unsigned(tokenA.toArray)
  }

  ///////////////////////////////////////////////////////////
  //            Total, and a function of bytes             //
  ///////////////////////////////////////////////////////////

  property("every entry yields a cell value for every spend") {
    forAll(Gen.oneOf(spendGen, strangeSpendGen), descriptorGen) { (generated, descriptor) =>
      val values = ContextFacts.of(descriptor, generated)
      values.length shouldBe descriptor.facts.length
      values.foreach(v => v should be >= 0L)
      // Nothing is kept between evaluations, and nothing about the spend is disturbed.
      ContextFacts.of(descriptor, generated) shouldBe values
    }
  }

  property("generated words are words, and reassemble") {
    forAll(spendGen) { generated =>
      generated.inputs.indices.foreach { i =>
        val b = generated.inputs(i)
        digest(generated, Script(BoxRef.Input(i), _)) shouldBe unsigned(scriptHash(b))
        digest(generated, BoxId(BoxRef.Input(i), _)) shouldBe unsigned(b.id)
        evaluated(generated, words(BoxId(BoxRef.Input(i), _)): _*) shouldBe wordsOf(b.id)
        (0 until b.additionalTokens.length).foreach { slot =>
          digest(generated, TokenId(BoxRef.Input(i), slot, _)) shouldBe
            unsigned(b.additionalTokens(slot)._1.toArray)
          fact(generated, TokenAmount(BoxRef.Input(i), slot)) shouldBe b.additionalTokens(slot)._2
        }
        fact(generated, Tokens(BoxRef.Input(i))) shouldBe b.additionalTokens.length
      }
      generated.outputs.indices.foreach { i =>
        val b = generated.outputs(i)
        digest(generated, Script(BoxRef.Output(i), _)) shouldBe unsigned(scriptHash(b))
        fact(generated, Value(BoxRef.Output(i))) shouldBe b.value
        fact(generated, Creation(BoxRef.Output(i))) shouldBe b.creationHeight
      }
    }
  }

  /** The same spend as a node meets it: every box written out and read back. */
  private def reparsed(spend: SpendView): SpendView = withVersions {
    SpendView(
      spend.selfIndex,
      spend.inputs.map(b => ErgoBox.sigmaSerializer.fromBytes(b.bytes)),
      spend.dataInputs.map(b => ErgoBox.sigmaSerializer.fromBytes(b.bytes)),
      spend.outputs.map(b => ErgoBoxCandidate.serializer.fromBytes(b.bytesWithNoRef)))
  }

  property("the facts of a spend are the facts of its bytes") {
    forAll(spendGen, descriptorGen) { (generated, descriptor) =>
      val read = reparsed(generated)
      read.inputs.map(b => unsigned(b.id)) shouldBe generated.inputs.map(b => unsigned(b.id))
      ContextFacts.of(descriptor, read) shouldBe ContextFacts.of(descriptor, generated)
    }
    // And for the spend above, whose registers are the shapes a contract uses.
    ContextFacts.of(vesting, reparsed(spend)) shouldBe ContextFacts.of(vesting, spend)
  }

  // A pay-to-public-key proposition with a size field: once as sigma writes it, and
  // once with the size in two bytes where one will do. sigma reads both.
  private val keyed = Base16.decode("08cd0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798").get
  private val plainScript = Array[Byte](0x08, 0x23) ++ keyed
  private val paddedScript = Array[Byte](0x08, 0xa3.toByte, 0x00) ++ keyed

  property("sigma keeps the spelling a script was read in, and writes its own") {
    val received = withVersions(DefaultSerializer.deserializeErgoTree(paddedScript))
    received.bytes shouldBe paddedScript
    withVersions(DefaultSerializer.serializeErgoTree(received)) shouldBe plainScript

    // So the node a transaction arrives at holds one spelling of this output, and
    // every node that meets the transaction in a block holds another.
    val asReceived = candidate(1000000L, received, 10)
    val asRelayed = withVersions(ErgoBoxCandidate.serializer.fromBytes(asReceived.bytesWithNoRef))
    asReceived.propositionBytes shouldBe paddedScript
    asRelayed.propositionBytes shouldBe plainScript
    scriptAsWritten(asReceived) shouldBe plainScript
  }

  /** Everything a descriptor can ask of output 0, in one list. */
  private val ofOutput: Seq[ContextFact] =
    Seq(Value(BoxRef.Output(0)), Creation(BoxRef.Output(0)), Tokens(BoxRef.Output(0)),
      RegLen(BoxRef.Output(0), 4), RegLong(BoxRef.Output(0), 4, 0), RegLong(BoxRef.Output(0), 4, 1)) ++
      words(Script(BoxRef.Output(0), _)) ++ words(RegWord(BoxRef.Output(0), 5, _))

  private def creating(output: ErgoBoxCandidate): SpendView =
    SpendView(0, IndexedSeq(self), IndexedSeq.empty, IndexedSeq(output))

  property("a box spelled two ways is one box to every node") {
    // The same output written twice: as sigma writes it, and with every length and
    // every number it allows a longer spelling of written the longer way.
    //         value 1000000   script        height 10   tokens  registers
    val plain = Base16.decode("c0843d").get ++ plainScript ++ Base16.decode("0a" + "00" + "02").get ++
      Base16.decode("11" + "02" + "0a" + "0e").get ++          // R4: Coll[Long](5, 7)
      Base16.decode("0e" + "20").get ++ marker                 // R5: Coll[Byte], 32 of them
    val padded = Base16.decode("c084bd00").get ++ paddedScript ++ Base16.decode("8a00" + "00" + "02").get ++
      Base16.decode("11" + "8200" + "8a00" + "8e00").get ++
      Base16.decode("0e" + "a000").get ++ marker

    val written = candidate(1000000L, withVersions(DefaultSerializer.deserializeErgoTree(plainScript)), 10,
      registers = Map(R4 -> LongArrayConstant(Array(5L, 7L)), R5 -> ByteArrayConstant(marker)))
    // The layout above is the one sigma writes, or the rest of this proves nothing.
    written.bytesWithNoRef shouldBe plain

    val asReceived = withVersions(ErgoBoxCandidate.serializer.fromBytes(padded))
    // It reads the longer spelling, and would write the shorter.
    asReceived.bytesWithNoRef shouldBe plain
    val asRelayed = withVersions(ErgoBoxCandidate.serializer.fromBytes(asReceived.bytesWithNoRef))

    val expected = Seq(1000000L, 10L, 0L, 2L, 5L, 7L) ++ wordsOf(Blake2b256.hash(plainScript)) ++ wordsOf(marker)
    // They must read the same facts, or they verify one proof against two statements.
    evaluated(creating(asReceived), ofOutput: _*) shouldBe expected
    evaluated(creating(asRelayed), ofOutput: _*) shouldBe expected
    evaluated(creating(written), ofOutput: _*) shouldBe expected
  }

  property("the script fact does not move with the version context around it") {
    forAll(spendGen) { generated =>
      val scripts = generated.inputs.indices.flatMap(i => words(Script(BoxRef.Input(i), _))) ++
        generated.outputs.indices.flatMap(i => words(Script(BoxRef.Output(i), _)))
      val bare = evaluated(generated, scripts: _*)
      Seq((1, 0), (1, 1), (2, 0), (2, 2), (3, 0), (3, 3)).foreach { case (activated, tree) =>
        sigma.VersionContext.withVersions(activated.toByte, tree.toByte) {
          evaluated(generated, scripts: _*)
        } shouldBe bare
      }
    }
  }

  ///////////////////////////////////////////////////////////
  //         The context the node actually builds          //
  ///////////////////////////////////////////////////////////

  property("the view is taken from the context verifyInput builds") {
    val noProof = ProverResult(Array.emptyByteArray, ContextExtension.empty)
    val tx = ErgoTransaction(
      IndexedSeq(Input(feeBox.id, noProof), Input(self.id, noProof)),
      IndexedSeq(DataInput(read.id)),
      IndexedSeq(continued, paid, fee))

    // The four lines above `verifier.verify` in ErgoTransaction.verifyInput, for input 1.
    val transactionContext = TransactionContext(IndexedSeq(feeBox, self), IndexedSeq(read), tx)
    val inputContext = InputContext(1.toShort, ContextExtension.empty)
    val context = new ErgoContext(
      emptyStateContext, transactionContext, inputContext, costLimit = 1000000L, initCost = 0L)

    val view = SpendView.of(context)
    view.selfIndex shouldBe 1
    view.inputs shouldBe IndexedSeq(feeBox, self)
    view.dataInputs shouldBe IndexedSeq(read)
    view.outputs shouldBe IndexedSeq(continued, paid, fee)

    // The spent box is input 1 here and input 0 in `spend`; nothing else differs,
    // so every fact that does not name an input by index reads the same.
    ContextFacts.of(vesting, view) shouldBe ContextFacts.of(vesting, spend)
    fact(view, SelfIndex) shouldBe 1L
    digest(view, BoxId(BoxRef.Self, _)) shouldBe unsigned(self.id)
    digest(view, BoxId(BoxRef.Input(0), _)) shouldBe unsigned(feeBox.id)
  }

  ///////////////////////////////////////////////////////////
  //                  The vesting contract                 //
  ///////////////////////////////////////////////////////////

  // docs/contracts-design.md section 8: the public columns of the rule, in order.
  private def vestingFacts(h: Long, v: Long, nx: Long, s: Seq[Long], i: Seq[Long],
                           av: Long, anx: Long, a: Seq[Long], t: Seq[Long],
                           bv: Long, b: Seq[Long], u: Seq[Long]): Seq[Long] =
    Seq(h, 1L, v, nx) ++ s ++ i ++ Seq(av, anx) ++ a ++ t ++ Seq(bv) ++ b ++ u

  private val none = Seq.fill(8)(0L)

  property("the vesting descriptor reads a continuing spend as the rule's columns") {
    ContextFacts.of(vesting, spend).toSeq shouldBe vestingFacts(
      h = 1000L, v = 5000000000000L, nx = 900L,
      s = wordsOf(scriptHash(self)), i = wordsOf(self.id),
      av = 4750000000000L, anx = 1620L,
      a = wordsOf(scriptHash(self)), // the remainder is under the same script
      t = none,                      // and its R4 is state, not a tag
      bv = 250000000000L,
      b = wordsOf(scriptHash(paid)),
      u = wordsOf(self.id))          // the payment names the box it answers to
  }

  property("the vesting descriptor reads a closing spend as the rule's columns") {
    val everything = candidate(5000000000000L, p2pkTree, 2000,
      registers = Map(R4 -> ByteArrayConstant(self.id)))
    val closing = SpendView(0, IndexedSeq(self, feeBox), IndexedSeq.empty, IndexedSeq(everything, fee))

    ContextFacts.of(vesting, closing).toSeq shouldBe vestingFacts(
      h = 2000L, v = 5000000000000L, nx = 900L,
      s = wordsOf(scriptHash(self)), i = wordsOf(self.id),
      av = 5000000000000L,
      anx = 0L,                      // output 0 is the payment now: its R4 is a tag
      a = wordsOf(scriptHash(everything)),
      t = wordsOf(self.id),
      bv = 1000000L,                 // output 1 is whatever comes next, here the fee
      b = wordsOf(scriptHash(fee)),
      u = none)
  }

  property("a tagged payment answers to one of two identical boxes, not both") {
    // Same value, same script, same state: only where they were created differs.
    val twin = box(self.value, ruleTree, 100,
      tokens = Seq(tokenA -> 7L, tokenB -> Long.MaxValue),
      registers = Map(
        R4 -> LongArrayConstant(Array(900L, 0L, Long.MaxValue)),
        R5 -> ByteArrayConstant(marker)),
      index = 7)
    twin.id should not be self.id

    val both = SpendView(0, IndexedSeq(self, twin), IndexedSeq.empty, IndexedSeq(continued, paid, fee))
    val first = ContextFacts.of(vesting, both).toSeq
    val second = ContextFacts.of(vesting, both.copy(selfIndex = 1)).toSeq

    // Columns 12 to 19 are the spent box's id, 47 to 54 the payment's tag.
    first.slice(47, 55) shouldBe first.slice(12, 20)
    second.slice(47, 55) should not be second.slice(12, 20)
    // Everything else the rule reads is the same for both, which is the hazard:
    // without the tag one continuation and one payment would satisfy the pair.
    (first.take(12) ++ first.drop(20)) shouldBe (second.take(12) ++ second.drop(20))
  }
}
