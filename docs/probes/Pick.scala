import sigma.serialization.ErgoTreeSerializer
import sigma.VersionContext
import java.security.SecureRandom

object Pick {
  val S = ErgoTreeSerializer.DefaultSerializer
  def vlq(n: Int): Array[Byte] = {
    var v = n; val o = new scala.collection.mutable.ArrayBuffer[Byte]()
    do { var b = v & 0x7F; v = v >>> 7; if (v != 0) b |= 0x80; o += b.toByte } while (v != 0)
    o.toArray
  }
  def cls(body: Array[Byte]): String = {
    val bytes = Array(0x08.toByte) ++ vlq(body.length) ++ body
    try VersionContext.withVersions(3.toByte, 0.toByte) {
      if (S.deserializeErgoTree(bytes).root.isLeft) "unparsed" else "PARSED"
    } catch { case e: Throwable => "THROW" }
  }
  def main(a: Array[String]): Unit = {
    val trials = 2000
    val rnd = new SecureRandom()
    // body = marker byte + 0x01 version + 32 random bytes + 3 random tail bytes of slack
    val clean = scala.collection.mutable.ArrayBuffer[Int]()
    (0 to 255).foreach { b =>
      var allUnparsed = true
      var i = 0
      while (i < trials && allUnparsed) {
        val tail = new Array[Byte](33); rnd.nextBytes(tail)
        if (cls(Array(b.toByte) ++ tail) != "unparsed") allUnparsed = false
        i += 1
      }
      if (allUnparsed) clean += b
    }
    println(s"marker bytes giving 'unparsed' on ALL $trials random 33-byte tails: ${clean.size}")
    println(s"  in opcode region (>112): ${clean.filter(_ > 112).size}")
    println(s"  in constant region (<=112): ${clean.filter(_ <= 112).mkString(",")}")
    println(s"  first 40 clean opcode-region bytes: ${clean.filter(_ > 112).take(40).mkString(",")}")
    println(s"  is 0x4D(77) clean? ${clean.contains(77)}")
    println(s"  is 0xFF(255) clean? ${clean.contains(255)}   0xFE(254)? ${clean.contains(254)}")
  }
}
