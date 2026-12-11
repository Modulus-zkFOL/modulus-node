package org.ergoplatform.modulus

import org.scalacheck.{Arbitrary, Gen}

/**
  * Descriptors for the contract specs: every shape one can take.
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
    for (b <- boxRefGen; s <- slotGen) yield ContextFact.TokenAmount(b, s))

  val descriptorGen: Gen[ContextDescriptor] = for {
    n <- Gen.frequency(4 -> Gen.choose(1, 12), 1 -> Gen.choose(1, ContextDescriptor.MaxFacts))
    facts <- Gen.listOfN(n, factGen)
  } yield ContextDescriptor.of(facts).get

  /** All eight words of a 32 byte quantity, in order. */
  def words(fact: Int => ContextFact): Seq[ContextFact] =
    (0 until ContextDescriptor.WordsPerDigest).map(fact)

  /**
    * The descriptor of the vesting rule in `docs/contracts-design.md` section 8.2,
    * entry for entry in the order the compiler laid the rule's public columns out.
    */
  val vesting: ContextDescriptor = {
    import BoxRef.{Output, Self}
    import ContextFact._
    val r4 = 4
    ContextDescriptor.of(
      Seq(Creation(Output(0)), One, Value(Self), RegLong(Self, r4, 0)) ++
        words(Script(Self, _)) ++
        words(BoxId(Self, _)) ++
        Seq(Value(Output(0)), RegLong(Output(0), r4, 0)) ++
        words(Script(Output(0), _)) ++
        words(RegWord(Output(0), r4, _)) ++
        Seq(Value(Output(1))) ++
        words(Script(Output(1), _)) ++
        words(RegWord(Output(1), r4, _))).get
  }
}
