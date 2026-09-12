import sigma.serialization.{ValueSerializer, ErgoTreeSerializer}
import sigma.VersionContext
import java.security.SecureRandom

object Op {
  val S = ErgoTreeSerializer.DefaultSerializer
  def vlq(n: Int): Array[Byte] = {
    var v = n; val o = new scala.collection.mutable.ArrayBuffer[Byte]()
    do { var b = v & 0x7F; v = v >>> 7; if (v != 0) b |= 0x80; o += b.toByte } while (v != 0)
    o.toArray
  }
  def defined(b: Int): Boolean =
    try VersionContext.withVersions(3.toByte, 0.toByte) {
      ValueSerializer.getSerializer(sigma.serialization.ValueCodes.OpCode @@ b.toByte); true
    } catch { case _: Throwable => false }

  def main(a: Array[String]): Unit = {
    val undef = (113 to 255).filter(b => !defined(b))
    println(s"opcode-region bytes (113..255): ${255 - 113 + 1}")
    println(s"  UNDEFINED opcodes: ${undef.size}")
    println(s"  -> ${undef.mkString(",")}")
    // heavy fuzz on the chosen markers: 50k fully-random 33-byte tails each
    val rnd = new SecureRandom()
    undef.take(6).foreach { b =>
      var bad = 0
      var i = 0
      while (i < 50000) {
        val tail = new Array[Byte](33); rnd.nextBytes(tail)
        val body = Array(b.toByte) ++ tail
        val bytes = Array(0x08.toByte) ++ vlq(body.length) ++ body
        val ok = try VersionContext.withVersions(3.toByte, 0.toByte) {
          S.deserializeErgoTree(bytes).root.isLeft
        } catch { case _: Throwable => false }
        if (!ok) bad += 1
        i += 1
      }
      println(f"  marker 0x$b%02X ($b%3d): 50000 random tails, non-unparsed = $bad")
    }
  }
}
