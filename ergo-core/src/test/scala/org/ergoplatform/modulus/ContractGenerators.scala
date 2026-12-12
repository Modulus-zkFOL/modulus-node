package org.ergoplatform.modulus

import org.ergoplatform.ErgoBox.{NonMandatoryRegisterId, TokenId}
import org.ergoplatform.settings.Constants.{FalseTree, TrueTree}
import org.ergoplatform.utils.generators.ErgoCoreGenerators.proveDlogTreeGen
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate}
import org.scalacheck.{Arbitrary, Gen}
import scorex.util.ModifierId
import scorex.util.encode.Base16
import sigma.Extensions.ArrayOps
import sigma.VersionContext
import sigma.ast.{BooleanConstant, ByteArrayConstant, ErgoTree, EvaluatedValue}
import sigma.ast.{IntArrayConstant, LongArrayConstant, LongConstant, SType}
import sigma.data.{Digest32Coll, Digest32CollRType}
import sigma.serialization.ErgoTreeSerializer

/**
  * Descriptors and spends for the contract specs: every shape a descriptor can
  * take, and boxes whose registers and tokens are sometimes what a fact asks for
  * and often not, since what a fact reads when the thing is missing or mistyped
  * is as much consensus as what it reads when it is there.
  */
object ContractGenerators {

  def bytesGen(length: Int): Gen[Array[Byte]] =
    Gen.listOfN(length, Arbitrary.arbitrary[Byte]).map(_.toArray)

  ///////////////////////////////////////////////////////////
  //                      Descriptors                      //
  ///////////////////////////////////////////////////////////

  // Small indices mostly, so that a generated reference often lands on a box that
  // exists, with the whole u16 range behind them.
  private val indexGen: Gen[Int] =
    Gen.frequency(4 -> Gen.choose(0, 3), 1 -> Gen.choose(0, 0xffff))

  private val slotGen: Gen[Int] = Gen.frequency(4 -> Gen.choose(0, 3), 1 -> Gen.choose(0, 0xff))

  private val wordGen: Gen[Int] = Gen.choose(0, ContextDescriptor.WordsPerDigest - 1)

  private val registerGen: Gen[Int] =
    Gen.choose(ContextDescriptor.FirstRegister, ContextDescriptor.LastRegister)

  /** A reference to a box that exists before the transaction: anything but an output. */
  val existingRefGen: Gen[BoxRef] = Gen.oneOf[BoxRef](
    Gen.const(BoxRef.Self),
    indexGen.map(BoxRef.Input),
    indexGen.map(BoxRef.DataInput))

  val boxRefGen: Gen[BoxRef] =
    Gen.frequency[BoxRef](3 -> existingRefGen, 2 -> indexGen.map(BoxRef.Output))

  val factGen: Gen[ContextFact] = Gen.oneOf[ContextFact](
    Gen.const(ContextFact.One),
    Gen.choose(0L, Long.MaxValue).map(ContextFact.Const),
    Gen.oneOf(Counted.Inputs, Counted.Outputs, Counted.DataInputs).map(ContextFact.Count),
    Gen.const(ContextFact.SelfIndex),
    boxRefGen.map(ContextFact.Value),
    boxRefGen.map(ContextFact.Creation),
    for (b <- boxRefGen; w <- wordGen) yield ContextFact.Script(b, w),
    for (b <- existingRefGen; w <- wordGen) yield ContextFact.BoxId(b, w),
    for (b <- boxRefGen; r <- registerGen) yield ContextFact.RegLen(b, r),
    for (b <- boxRefGen; r <- registerGen; i <- indexGen) yield ContextFact.RegLong(b, r, i),
    for (b <- boxRefGen; r <- registerGen; w <- wordGen) yield ContextFact.RegWord(b, r, w),
    boxRefGen.map(ContextFact.Tokens),
    for (b <- boxRefGen; s <- slotGen; w <- wordGen) yield ContextFact.TokenId(b, s, w),
    for (b <- boxRefGen; s <- slotGen) yield ContextFact.TokenAmount(b, s),
    bytesGen(KeyId.Length).map(id => ContextFact.Signed(KeyId.fromBytes(id).get)),
    for (b <- boxRefGen; r <- registerGen) yield ContextFact.SignedBy(b, r))

  val descriptorGen: Gen[ContextDescriptor] = for {
    n <- Gen.frequency(4 -> Gen.choose(1, 12), 1 -> Gen.choose(1, ContextDescriptor.MaxFacts))
    facts <- Gen.listOfN(n, factGen)
  } yield ContextDescriptor.of(facts).get

  /** All eight words of a 32 byte quantity, in order. */
  def words(fact: Int => ContextFact): Seq[ContextFact] =
    (0 until ContextDescriptor.WordsPerDigest).map(fact)

  /**
    * The descriptor of the vesting rule in `docs/contracts-design.md` section 8.2,
    * entry for entry in the order the compiler lays the rule's public columns out:
    * the presence first, then the rule's parameters as its head lists them.
    * `ContractVectorsSpec` holds the compiler's own bytes to this.
    */
  val vesting: ContextDescriptor = {
    import BoxRef.{Output, Self}
    import ContextFact._
    val r4 = 4
    ContextDescriptor.of(
      Seq(One, Creation(Output(0)), Value(Self), RegLong(Self, r4, 0)) ++
        words(Script(Self, _)) ++
        words(BoxId(Self, _)) ++
        Seq(Value(Output(0)), RegLong(Output(0), r4, 0)) ++
        words(Script(Output(0), _)) ++
        words(RegWord(Output(0), r4, _)) ++
        Seq(Value(Output(1))) ++
        words(Script(Output(1), _)) ++
        words(RegWord(Output(1), r4, _))).get
  }

  ///////////////////////////////////////////////////////////
  //                         Spends                        //
  ///////////////////////////////////////////////////////////

  type Registers = Map[NonMandatoryRegisterId, EvaluatedValue[_ <: SType]]

  /** The script version context the node runs a version 4 block under. */
  def withVersions[T](f: => T): T = VersionContext.withVersions(3.toByte, 0.toByte)(f)

  /** A Modulus predicate proposition, as the node holds one after parsing a box. */
  def predicateTree(commitment: Array[Byte]): ErgoTree = withVersions {
    ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(
      PredicateProposition.toBytes(PredicateCommitment.fromBytes(commitment).get))
  }

  /** The 36 byte pay-to-public-key proposition of the curve's generator, parsed the
    * same way: bytes an ordinary wallet address stands for. */
  val p2pkTree: ErgoTree = withVersions {
    ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(Base16.decode(
      "0008cd0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798").get)
  }

  val treeGen: Gen[ErgoTree] = Gen.oneOf(
    Gen.const(TrueTree),
    Gen.const(FalseTree),
    Gen.const(p2pkTree),
    proveDlogTreeGen,
    bytesGen(PredicateCommitment.Length).map(predicateTree))

  private val longGen: Gen[Long] = Gen.frequency(
    4 -> Gen.choose(0L, Long.MaxValue),
    1 -> Gen.choose(Long.MinValue, -1L),
    1 -> Gen.oneOf(0L, 1L, Long.MaxValue))

  /** What a register may hold: the two shapes a fact reads, at lengths either side
    * of the ones it wants, and shapes no fact reads at all. */
  val registerValueGen: Gen[EvaluatedValue[_ <: SType]] = Gen.oneOf[EvaluatedValue[_ <: SType]](
    Gen.choose(0, 5).flatMap(Gen.listOfN(_, longGen)).map(ls => LongArrayConstant(ls.toArray)),
    Gen.oneOf(0, 1, 31, 32, 32, 32, 33, 64).flatMap(bytesGen).map(ByteArrayConstant(_)),
    longGen.map(LongConstant(_)),
    Gen.choose(0, 5).flatMap(Gen.listOfN(_, Arbitrary.arbitrary[Int]))
      .map(is => IntArrayConstant(is.toArray)),
    Arbitrary.arbitrary[Boolean].map(BooleanConstant.fromBoolean))

  /** Registers are densely packed from R4, so a box has the first `n` of them. */
  val registersGen: Gen[Registers] = for {
    n <- Gen.choose(0, ErgoBox.nonMandatoryRegisters.length)
    values <- Gen.listOfN(n, registerValueGen)
  } yield ErgoBox.nonMandatoryRegisters.take(n).zip(values).toMap

  val tokenGen: Gen[(TokenId, Long)] = for {
    id <- bytesGen(32)
    amount <- Gen.frequency(4 -> Gen.choose(1L, Long.MaxValue), 1 -> Gen.oneOf(1L, Long.MaxValue))
  } yield (Digest32Coll @@ id.toColl, amount)

  val tokensGen: Gen[Seq[(TokenId, Long)]] = Gen.choose(0, 4).flatMap(Gen.listOfN(_, tokenGen))

  val candidateGen: Gen[ErgoBoxCandidate] = for {
    value <- Gen.choose(1L, Long.MaxValue)
    tree <- treeGen
    height <- Gen.choose(0, Int.MaxValue)
    tokens <- tokensGen
    registers <- registersGen
  } yield new ErgoBoxCandidate(value, tree, height, tokens.toArray.toColl, registers)

  val boxGen: Gen[ErgoBox] = for {
    candidate <- candidateGen
    txId <- bytesGen(32)
    index <- Gen.choose(0, Short.MaxValue.toInt)
  } yield candidate.toBox(ModifierId @@ Base16.encode(txId), index.toShort)

  /** A spend as the node would hold one: at least one input, and the spent box one
    * of them. */
  val spendGen: Gen[SpendView] = for {
    inputs <- Gen.choose(1, 4).flatMap(Gen.listOfN(_, boxGen))
    selfIndex <- Gen.choose(0, inputs.length - 1)
    dataInputs <- Gen.choose(0, 3).flatMap(Gen.listOfN(_, boxGen))
    outputs <- Gen.choose(1, 4).flatMap(Gen.listOfN(_, candidateGen))
  } yield SpendView(selfIndex, inputs.toIndexedSeq, dataInputs.toIndexedSeq, outputs.toIndexedSeq)

  /** A spend no node would build, for the claim that evaluation is total over the
    * type and not only over the spends validation hands it: a spent-box index that
    * points nowhere, and no boxes at all. */
  val strangeSpendGen: Gen[SpendView] = for {
    spend <- spendGen
    selfIndex <- Gen.oneOf(-1, Int.MinValue, Int.MaxValue, spend.inputs.length)
    emptied <- Arbitrary.arbitrary[Boolean]
  } yield {
    if (emptied) SpendView(selfIndex, IndexedSeq.empty, IndexedSeq.empty, IndexedSeq.empty)
    else spend.copy(selfIndex = selfIndex)
  }
}
