import org.ergoplatform.{Input, ErgoBox}
import sigma.interpreter.{ProverResult, ContextExtension}
import sigma.serialization.SigmaSerializer
import scorex.crypto.authds.ADKey

object Probe {
  def rt(n: Int): String = {
    val boxId = ADKey @@ Array.fill[Byte](32)(1.toByte)
    val proof = Array.fill[Byte](n)(7.toByte)
    val in = Input(boxId, ProverResult(proof, ContextExtension.empty))
    try {
      val bytes = Input.serializer.toBytes(in)
      val back  = Input.serializer.fromBytes(bytes)
      val ok    = java.util.Arrays.equals(back.spendingProof.proof, proof)
      f"proof=$n%-8d serialized=${bytes.length}%-8d overhead=${bytes.length - n - 32}%-3d roundtrip=$ok"
    } catch { case t: Throwable => f"proof=$n%-8d EXCEPTION ${t.getClass.getSimpleName}: ${t.getMessage}" }
  }
  def main(a: Array[String]): Unit = {
    println("=== Input/ProverResult proof-field capacity ===")
    Seq(0, 1, 64, 127, 128, 1000, 16383, 16384, 65535, 65536, 100000, 1000000).foreach(n => println(rt(n)))
  }
}
