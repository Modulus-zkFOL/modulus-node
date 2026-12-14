import io.circe.parser.parse
import io.circe.syntax._
import org.ergoplatform.http.api.ApiCodecs
import org.ergoplatform.modifiers.mempool.ErgoTransaction
import org.ergoplatform.modulus.{BlockProofs, BoxRef, ContextDescriptor, ContextFact, ContextFacts, ModulusInterpreter, ModulusNetworkEncoder, PredicateCommitment, PredicateProposition, ProofCompression, SpendView}
import org.ergoplatform.modulus.{ContractSignatures, PublicKeyProposition}
import org.ergoplatform.settings.Constants.TrueTree
import org.ergoplatform.wallet.crypto.ErgoSignature
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, ErgoTreePredef, Input, P2PKAddress, Pay2SAddress}
import scorex.util.encode.Base16
import sigma.VersionContext
import sigma.ast.{ByteArrayConstant, ErgoTree, EvaluatedValue, LongArrayConstant, SType}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.{ErgoTreeSerializer, GroupElementSerializer, ValueSerializer}
import sigmastate.crypto.DLogProtocol.DLogProverInput

/**
 * Devnet helper for the Modulus end to end flow. Not part of the node.
 *
 *   address <commitmentHex> [addressPrefix] [propositionVersion]
 *       print the Pay2S address that locks a box with this predicate commitment.
 *       Version 1 carries the proof raw in the input, 3 carries it deflated, which
 *       a real Zinc+ proof needs: they run to hundreds of kilobytes and the field
 *       holds 65535.
 *
 *   deflate <proofHex>
 *       print the proof under raw DEFLATE, as a version 3 spend carries it.
 *
 *   spend <inputBoxJson> <outAddress> <proofHex|-> <publicInputsHex|-> <creationHeight>
 *         [addressPrefix]
 *       print the signed transaction JSON that spends that box with this proof.
 *       The prefix is the network <outAddress> belongs to: 32 devnet, 48 testnet.
 *       Where a command takes a prefix and is given none, it is `MODULUS_PREFIX`
 *       from the environment, and 32 if that is not set either.
 *
 *       The input box decides the shape. A version 2 box names its proof by
 *       digest and the proof travels beside the transaction, so what is printed
 *       is the `POST /transactions/withProofs` body rather than a bare
 *       transaction. Versions 1 and 3 carry the proof in the input and print a
 *       transaction, for `POST /transactions`. Reading the version off the box
 *       is the only way to get this right: the same proof hex means a different
 *       input field for each.
 *
 * Contract boxes, proposition versions 4 and 5 (docs/contracts-design.md):
 *
 *   scripthash <address> [addressPrefix]
 *       print the script fact of a box locked by that address, as 64 hex digits:
 *       what a rule that names a beneficiary carries as eight constants.
 *
 *   longs <n> [n ...]
 *       print the register value `Coll[Long](n, ...)` as the wallet's payment API
 *       takes one, for a vesting box's `R4`.
 *
 *   bytes <hex>
 *       print the register value `Coll[Byte]` of those bytes, the same way. An
 *       escrow box names each of its three keys so, by the 64 hex digits
 *       `scripthash` prints for the key's address.
 *
 *   true-address [addressPrefix]
 *       print the address of the script anyone may spend. A box there pays the fee
 *       of a contract spend, which the vesting rule does not let its own box pay.
 *
 *   vest facts <continue|close> <vestBoxJson> <feeBoxJson> <payeeAddress> <cap>
 *        <period> <height> <descriptorHex> [key=value ...]
 *       print the facts the node will derive for the vesting box in the
 *       transaction of docs/contracts-design.md section 8.3: presence first, comma
 *       separated, which is what `devnet/vesting.exs` proves at.
 *
 *   vest tx <the same arguments> rule=<hex> proof=<proof hex>
 *       print that transaction. For a version 4 box the proof is the deflated one
 *       and what is printed goes to `POST /transactions`. For a version 5 box it
 *       is the raw one, the input names it by digest, and what is printed is the
 *       `POST /transactions/withProofs` body.
 *
 *       Either takes overrides, which exist to build the transactions the rule
 *       must refuse: `pay=` what the payment output holds where the rule says the
 *       cap, `keep=` what goes back under the rule where the rule says the rest,
 *       `to=` another address for the payment, `second=` a second vesting box as
 *       input 1 (its proof then `proof2=`), and `self=` which input's facts to
 *       print. `prefix=` is the network, 32 unless said.
 *
 *       `key=<secret>` signs the fee box's input with that secret, for a fee box
 *       that is somebody's and not anyone's: a pay-to-public-key box, which is
 *       what pays a fee on a chain with rule 312 on (DIVERGENCE row 72). The
 *       signature is over the transaction with the rule and the descriptor in it.
 *
 *   keygen [addressPrefix]
 *       print a fresh secret, as hex, and the pay-to-public-key address of its key.
 *       For a devnet's fee payer. The secret is printed, so it is worth nothing.
 *
 * A contract that asks who signed (DIVERGENCE row 73):
 *
 *   own <facts|tx> <boxJson> <feeBoxJson> <toAddress> <height> <descriptorHex>
 *       [key=value ...]
 *       the spend of a contract box that moves to output 0: the box first, a fee
 *       box after it, then the fee and the change. `facts` prints what the node
 *       will derive, a signature fact being 1 where a slot is signed; `tx` prints
 *       the transaction, or for a version 5 box the withProofs body.
 *
 *       `sign=<secret>[,<secret>|-...]` is one entry for each signature the
 *       descriptor asks about, in its order: a secret that signs the transaction,
 *       or `-` for a slot left unsigned. Without it every slot is unsigned.
 *       `over=@<transaction json>` signs that other transaction's bytes instead,
 *       which is how to offer a signature made for something else. `value=` is
 *       what output 0 holds where the box's whole value would be. `rule=` and
 *       `proof=` are as for `vest`, the proof raw: this puts the slots in front of
 *       it and deflates the whole, or names it by digest. `key=` signs the fee
 *       box's input. `prefix=` is the network.
 *
 *       `tag=self` writes the id of the box being spent in output 0's `R4`, which
 *       is how a payment says which box it answers to, and `tag=<hex>` writes
 *       those bytes there instead. An escrow's rule reads it
 *       (docs/contracts-design.md section 16). Its three slots are the buyer's,
 *       the seller's and the arbiter's, so `sign=-,-,<secret>` is the arbiter
 *       signing alone.
 */
object ModulusTx extends ApiCodecs {

  /** The network of an address where a command is not told one: `MODULUS_PREFIX` if
    * the environment sets it, which is how a run on another network than the devnet
    * says so once for every command, and the devnet's 32 if it does not. */
  private val DefaultPrefix: Byte =
    sys.env.get("MODULUS_PREFIX").map(_.toByte).getOrElse(ModulusNetworkEncoder.NetworkPrefix)

  /** Base16, `-` for empty, or `@path` to read the Base16 from a file. A raw Zinc+
    * proof runs past the 128 KiB a single argv entry holds, so it arrives by file. */
  private def hex(s: String): Array[Byte] =
    if (s == "-") Array.emptyByteArray
    else if (s.startsWith("@")) Base16.decode(read(s.drop(1))).get
    else Base16.decode(s).get

  private def read(path: String): String = {
    val src = scala.io.Source.fromFile(path)
    try src.mkString.trim finally src.close()
  }

  def main(args: Array[String]): Unit = VersionContext.withVersions(3.toByte, 0.toByte) {
    args.toList match {
      case "address" :: c :: rest =>
        val prefix = rest.headOption.map(_.toByte).getOrElse(DefaultPrefix)
        val version = rest.drop(1).headOption.map(_.toByte).getOrElse(PredicateProposition.Version)
        val commitment = PredicateCommitment.fromBytes(hex(c)).get
        val propositionBytes = PredicateProposition.toBytes(commitment, version)
        val tree = ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(propositionBytes)
        // Encoding works at any network; decoding is what needs the widened encoder,
        // and using it on both sides keeps one encoder in the tool.
        val enc = new ModulusNetworkEncoder(prefix)
        println(Pay2SAddress(tree)(enc).toString)

      case "ergotree" :: c :: rest =>
        val version = rest.headOption.map(_.toByte).getOrElse(PredicateProposition.Version)
        println(Base16.encode(
          PredicateProposition.toBytes(PredicateCommitment.fromBytes(hex(c)).get, version)))

      case "deflate" :: proofHex :: Nil =>
        println(Base16.encode(ProofCompression.deflate(hex(proofHex))))

      case "spend" :: boxJson :: outAddr :: proofHex :: piHex :: heightStr :: rest =>
        val box = parse(boxJson).flatMap(_.as[ErgoBox])
          .fold(e => sys.error(s"cannot read input box: $e"), identity)
        // ErgoAddressEncoder writes a Modulus network and then cannot read it back,
        // so any Modulus address needs the widened one to be spent to. The prefix is
        // an argument because the tool serves more than one network: defaulting it
        // meant `spend` decoded every address as devnet and died on a testnet one
        // with "address is for network 0x30, not 0x20".
        val prefix = rest.headOption.map(_.toByte).getOrElse(DefaultPrefix)
        val enc = new ModulusNetworkEncoder(prefix)
        val outTree = enc.fromString(outAddr).get.script

        val extension =
          if (piHex == "-") ContextExtension.empty
          else ContextExtension(Map(ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(hex(piHex))))

        val height = heightStr.toInt
        val fee = 1000000L // 0.001 Erg, the node's minimalFeeAmount
        val proof = hex(proofHex)
        val referenced = PredicateProposition.parseVersioned(box.ergoTree.bytes)
          .exists { case (_, v) => v == PredicateProposition.VersionReferenced }
        val field = if (referenced && proof.nonEmpty) BlockProofs.proofDigest(proof) else proof

        val input = Input(box.id, ProverResult(field, extension))
        val out = new ErgoBoxCandidate(box.value - fee, outTree, height)
        val feeOut = new ErgoBoxCandidate(fee, ErgoTreePredef.feeProposition(720), height)
        val tx = ErgoTransaction(IndexedSeq(input), IndexedSeq(out, feeOut))
        if (referenced) {
          val proofs = if (proof.isEmpty) Nil else List(Base16.encode(proof))
          println(io.circe.Json.obj("transaction" -> tx.asJson, "proofs" -> proofs.asJson).noSpaces)
        } else {
          println(tx.asJson.noSpaces)
        }

      case "scripthash" :: address :: rest =>
        val enc = new ModulusNetworkEncoder(rest.headOption.map(_.toByte).getOrElse(DefaultPrefix))
        println(Base16.encode(scriptHash(enc.fromString(address).get.script)))

      case "longs" :: numbers if numbers.nonEmpty =>
        println(Base16.encode(ValueSerializer.serialize(LongArrayConstant(numbers.map(_.toLong).toArray))))

      case "bytes" :: bytesHex :: Nil =>
        println(Base16.encode(ValueSerializer.serialize(ByteArrayConstant(hex(bytesHex)))))

      case "true-address" :: rest =>
        val enc = new ModulusNetworkEncoder(rest.headOption.map(_.toByte).getOrElse(DefaultPrefix))
        println(Pay2SAddress(TrueTree)(enc).toString)

      case "vest" :: mode :: branch :: vestJson :: feeJson :: payee :: cap :: period :: height ::
        descriptor :: options if Set("facts", "tx")(mode) && Set("continue", "close")(branch) =>
        val option = options.map(_.split("=", 2)).collect { case Array(k, v) => k -> v }.toMap
        val enc = new ModulusNetworkEncoder(option.get("prefix").map(_.toByte).getOrElse(DefaultPrefix))
        val vest = boxOf(vestJson)
        val feeBox = boxOf(feeJson)
        val second = option.get("second").map(boxOf)
        val at = height.toInt
        val fee = 1000000L // 0.001 Erg, the node's minimalFeeAmount

        // Section 8.3. The payment is tagged with the id of the box it answers to,
        // and the remainder carries the next height where this box carried this one.
        val tag: Map[ErgoBox.NonMandatoryRegisterId, EvaluatedValue[_ <: SType]] =
          Map(ErgoBox.R4 -> ByteArrayConstant(vest.id))
        val paidTo = enc.fromString(option.getOrElse("to", payee)).get.script
        val shaped: Seq[ErgoBoxCandidate] = branch match {
          case "continue" =>
            val pay = option.get("pay").map(_.toLong).getOrElse(cap.toLong)
            val keep = option.get("keep").map(_.toLong).getOrElse(vest.value - pay)
            val next = vest.additionalRegisters(ErgoBox.R4) match {
              case LongArrayConstant(heights) => heights(0)
              case other => sys.error(s"the vesting box's R4 is not Coll[Long]: $other")
            }
            Seq(
              new ErgoBoxCandidate(keep, vest.ergoTree, at, additionalRegisters =
                Map(ErgoBox.R4 -> LongArrayConstant(Array(next + period.toLong)))),
              new ErgoBoxCandidate(pay, paidTo, at, additionalRegisters = tag))
          case _ =>
            val pay = option.get("pay").map(_.toLong).getOrElse(vest.value)
            Seq(new ErgoBoxCandidate(pay, paidTo, at, additionalRegisters = tag))
        }
        // Whatever the shaped outputs do not hold goes back to the fee box's script,
        // so every transaction built here keeps Ergo's own rules and is refused, if
        // it is refused, by the vesting rule alone.
        val spent = Seq(vest) ++ second ++ Seq(feeBox)
        val change = spent.map(_.value).sum - shaped.map(_.value).sum - fee
        val outputs = (shaped ++ Seq(
          new ErgoBoxCandidate(fee, ErgoTreePredef.feeProposition(720), at),
          new ErgoBoxCandidate(change, feeBox.ergoTree, at))).toIndexedSeq

        val described = ContextDescriptor.parse(hex(descriptor))
          .getOrElse(sys.error("that is not a context descriptor"))
        mode match {
          case "facts" =>
            val self = option.get("self").map(_.toInt).getOrElse(0)
            println(ContextFacts.of(described, SpendView(self, spent.toIndexedSeq, IndexedSeq.empty, outputs)).mkString(","))
          case _ =>
            val carried = ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
              ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(hex(option("rule"))),
              ModulusInterpreter.ContextDescriptorVarId -> ByteArrayConstant(hex(descriptor))))
            // A version 5 box names its proof by digest and the proof travels beside
            // the transaction, as for version 2 in `spend`. The box decides.
            val referenced = PredicateProposition.parseVersioned(vest.ergoTree.bytes)
              .exists { case (_, v) => PredicateProposition.isReferenced(v) }
            val given = Seq(Some(option("proof")), second.map(_ => option("proof2"))).flatten.map(hex)
            val fields = if (referenced) given.map(p => BlockProofs.proofDigest(p): Array[Byte]) else given
            val proofs = fields.map(ProverResult(_, carried)) :+
              ProverResult(Array.emptyByteArray, ContextExtension.empty)
            val unsigned = spent.zip(proofs).map { case (box, proof) => Input(box.id, proof) }.toIndexedSeq
            // The fee box's input is last. With a key it is signed over the whole
            // transaction less its proofs, which is what sigma verifies against.
            val inputs = option.get("key") match {
              case Some(secret) =>
                require(PublicKeyProposition.matches(feeBox.ergoTree.bytes), "key= is for a pay-to-public-key fee box")
                val message = ErgoTransaction(unsigned, outputs).messageToSign
                val signature = ErgoSignature.sign(message, BigInt(secret, 16))
                unsigned.init :+ Input(feeBox.id, ProverResult(signature, ContextExtension.empty))
              case None => unsigned
            }
            val tx = ErgoTransaction(inputs, outputs)
            if (referenced) {
              println(io.circe.Json.obj("transaction" -> tx.asJson,
                "proofs" -> given.map(Base16.encode).distinct.asJson).noSpaces)
            } else {
              println(tx.asJson.noSpaces)
            }
        }

      case "own" :: mode :: boxJson :: feeJson :: to :: height :: descriptor :: options
        if Set("facts", "tx")(mode) =>
        val option = options.map(_.split("=", 2)).collect { case Array(k, v) => k -> v }.toMap
        val enc = new ModulusNetworkEncoder(option.get("prefix").map(_.toByte).getOrElse(DefaultPrefix))
        val owned = boxOf(boxJson)
        val feeBox = boxOf(feeJson)
        val at = height.toInt
        val fee = 1000000L
        val moved = option.get("value").map(_.toLong).getOrElse(owned.value)
        val tag: Map[ErgoBox.NonMandatoryRegisterId, EvaluatedValue[_ <: SType]] = option.get("tag") match {
          case Some("self") => Map(ErgoBox.R4 -> ByteArrayConstant(owned.id))
          case Some(other) => Map(ErgoBox.R4 -> ByteArrayConstant(hex(other)))
          case None => Map.empty
        }
        val outputs = IndexedSeq(
          new ErgoBoxCandidate(moved, enc.fromString(to).get.script, at, additionalRegisters = tag),
          new ErgoBoxCandidate(fee, ErgoTreePredef.feeProposition(720), at),
          new ErgoBoxCandidate(owned.value + feeBox.value - moved - fee, feeBox.ergoTree, at))
        val described = ContextDescriptor.parse(hex(descriptor))
          .getOrElse(sys.error("that is not a context descriptor"))
        // One entry for each signature the descriptor asks about; `-` is unsigned.
        val signers: IndexedSeq[Option[BigInt]] = option.get("sign").map(_.split(",").toIndexedSeq)
          .getOrElse(IndexedSeq.empty).map(s => if (s == "-") None else Some(BigInt(s, 16)))
          .padTo(described.signatures, None)
        require(signers.length == described.signatures,
          s"the descriptor asks about ${described.signatures} signatures, sign= gives ${signers.length}")
        val spent = IndexedSeq(owned, feeBox)
        mode match {
          case "facts" =>
            println(ContextFacts.of(described, SpendView(0, spent, IndexedSeq.empty, outputs),
              signers.map(_.isDefined)).mkString(","))
          case _ =>
            val carried = ContextExtension(Map[Byte, EvaluatedValue[_ <: SType]](
              ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(hex(option("rule"))),
              ModulusInterpreter.ContextDescriptorVarId -> ByteArrayConstant(hex(descriptor))))
            // Nothing in a proof field is in the bytes to sign, so they are known
            // before any signature is made.
            val unsigned = IndexedSeq(
              Input(owned.id, ProverResult(Array.emptyByteArray, carried)),
              Input(feeBox.id, ProverResult(Array.emptyByteArray, ContextExtension.empty)))
            val message = ErgoTransaction(unsigned, outputs).messageToSign
            val signedBytes = option.get("over")
              .map(other => parse(read(other.stripPrefix("@"))).flatMap(_.as[ErgoTransaction])
                .fold(e => sys.error(s"cannot read the other transaction: $e"), _.messageToSign))
              .getOrElse(message)
            val slots = signers.map(_.map { secret =>
              ContractSignatures.Slot(
                GroupElementSerializer.toBytes(DLogProverInput(secret.bigInteger).publicImage.value),
                ErgoSignature.sign(signedBytes, secret))
            })
            val bytes = ContractSignatures.join(ContractSignatures.Carried(slots, hex(option("proof"))))
            val referenced = PredicateProposition.parseVersioned(owned.ergoTree.bytes)
              .exists { case (_, v) => PredicateProposition.isReferenced(v) }
            val field: Array[Byte] =
              if (referenced) BlockProofs.proofDigest(bytes) else ProofCompression.deflate(bytes)
            val feeProof = option.get("key")
              .map(secret => ErgoSignature.sign(message, BigInt(secret, 16))).getOrElse(Array.emptyByteArray)
            val tx = ErgoTransaction(IndexedSeq(
              Input(owned.id, ProverResult(field, carried)),
              Input(feeBox.id, ProverResult(feeProof, ContextExtension.empty))), outputs)
            if (referenced) {
              println(io.circe.Json.obj("transaction" -> tx.asJson,
                "proofs" -> List(Base16.encode(bytes)).asJson).noSpaces)
            } else {
              println(tx.asJson.noSpaces)
            }
        }

      case "keygen" :: rest =>
        val enc = new ModulusNetworkEncoder(rest.headOption.map(_.toByte).getOrElse(DefaultPrefix))
        val secret = DLogProverInput.random()
        println(s"${secret.w.toString(16)} ${P2PKAddress(secret.publicImage)(enc)}")

      case other =>
        sys.error(s"unrecognised arguments: ${other.mkString(" ")}")
    }
  }

  /** A box as the node's API prints one, or that JSON in a file named `@path`. */
  private def boxOf(json: String): ErgoBox =
    parse(if (json.startsWith("@")) read(json.drop(1)) else json).flatMap(_.as[ErgoBox])
      .fold(e => sys.error(s"cannot read a box: $e"), identity)

  /** The script fact of a box under `tree`, by the node's own definition and not a
    * copy of it: the eight words `ContextFacts` yields for such an output, joined. */
  private def scriptHash(tree: ErgoTree): Array[Byte] = {
    val words = ContextDescriptor.of((0 until 8).map(ContextFact.Script(BoxRef.Output(0), _))).get
    val output = new ErgoBoxCandidate(1L, tree, 0)
    ContextFacts.of(words, SpendView(0, IndexedSeq.empty, IndexedSeq.empty, IndexedSeq(output)))
      .flatMap(word => java.nio.ByteBuffer.allocate(4).putInt(word.toInt).array())
  }
}
