import io.circe.parser.parse
import io.circe.syntax._
import org.ergoplatform.http.api.ApiCodecs
import org.ergoplatform.modifiers.mempool.ErgoTransaction
import org.ergoplatform.modulus.{ModulusInterpreter, ModulusNetworkEncoder, PredicateCommitment, PredicateProposition}
import org.ergoplatform.{ErgoBox, ErgoBoxCandidate, ErgoTreePredef, Input, Pay2SAddress}
import scorex.util.encode.Base16
import sigma.VersionContext
import sigma.ast.ByteArrayConstant
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.ErgoTreeSerializer

/**
 * Devnet helper for the Modulus end to end flow. Not part of the node.
 *
 *   address <commitmentHex> [addressPrefix]
 *       print the Pay2S address that locks a box with this predicate commitment.
 *
 *   spend <inputBoxJson> <outAddress> <proofHex|-> <publicInputsHex|-> <creationHeight>
 *       print the signed transaction JSON that spends that box with this proof.
 */
object ModulusTx extends ApiCodecs {

  private def hex(s: String): Array[Byte] =
    if (s == "-") Array.emptyByteArray else Base16.decode(s).get

  def main(args: Array[String]): Unit = VersionContext.withVersions(3.toByte, 0.toByte) {
    args.toList match {
      case "address" :: c :: rest =>
        val prefix = rest.headOption.map(_.toByte).getOrElse(ModulusNetworkEncoder.NetworkPrefix)
        val commitment = PredicateCommitment.fromBytes(hex(c)).get
        val propositionBytes = PredicateProposition.toBytes(commitment)
        val tree = ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(propositionBytes)
        // Encoding works at any network; decoding is what needs the widened encoder,
        // and using it on both sides keeps one encoder in the tool.
        val enc = new ModulusNetworkEncoder(prefix)
        println(Pay2SAddress(tree)(enc).toString)

      case "ergotree" :: c :: Nil =>
        println(Base16.encode(PredicateProposition.toBytes(PredicateCommitment.fromBytes(hex(c)).get)))

      case "spend" :: boxJson :: outAddr :: proofHex :: piHex :: heightStr :: Nil =>
        val box = parse(boxJson).flatMap(_.as[ErgoBox])
          .fold(e => sys.error(s"cannot read input box: $e"), identity)
        // ErgoAddressEncoder writes network 32 and then cannot read it back, so the
        // devnet's own addresses need the widened one to be spent to.
        val enc = new ModulusNetworkEncoder(ModulusNetworkEncoder.NetworkPrefix)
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
