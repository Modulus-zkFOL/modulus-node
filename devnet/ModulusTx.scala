import io.circe.parser.parse
import io.circe.syntax._
import org.ergoplatform.http.api.ApiCodecs
import org.ergoplatform.modifiers.mempool.ErgoTransaction
import org.ergoplatform.modulus.{ModulusInterpreter, ModulusNetworkEncoder, PredicateCommitment, PredicateProposition, ProofCompression}
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, ErgoTreePredef, Input, Pay2SAddress}
import scorex.util.encode.Base16
import sigma.VersionContext
import sigma.ast.ByteArrayConstant
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.ErgoTreeSerializer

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
 */
object ModulusTx extends ApiCodecs {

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
        val prefix = rest.headOption.map(_.toByte).getOrElse(ModulusNetworkEncoder.NetworkPrefix)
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
        val prefix = rest.headOption.map(_.toByte).getOrElse(ModulusNetworkEncoder.NetworkPrefix)
        val enc = new ModulusNetworkEncoder(prefix)
        val outTree = enc.fromString(outAddr).get.script

        val extension =
          if (piHex == "-") ContextExtension.empty
          else ContextExtension(Map(ModulusInterpreter.PublicInputsVarId -> ByteArrayConstant(hex(piHex))))

        val height = heightStr.toInt
        val fee = 1000000L // 0.001 Erg, the node's minimalFeeAmount
        val input = Input(box.id, ProverResult(hex(proofHex), extension))
        val out = new ErgoBoxCandidate(box.value - fee, outTree, height)
        val feeOut = new ErgoBoxCandidate(fee, ErgoTreePredef.feeProposition(720), height)
        println(ErgoTransaction(IndexedSeq(input), IndexedSeq(out, feeOut)).asJson.noSpaces)

      case other =>
        sys.error(s"unrecognised arguments: ${other.mkString(" ")}")
    }
  }
}
