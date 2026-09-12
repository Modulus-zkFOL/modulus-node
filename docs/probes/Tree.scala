import sigma.serialization.{ErgoTreeSerializer, SigmaSerializer}
import sigma.VersionContext

object Tree {
  val S = ErgoTreeSerializer.DefaultSerializer

  def vlq(n: Int): Array[Byte] = {
    var v = n; val out = new scala.collection.mutable.ArrayBuffer[Byte]()
    do { var b = (v & 0x7F); v = v >>> 7; if (v != 0) b = b | 0x80; out += b.toByte } while (v != 0)
    out.toArray
  }

  def probe(label: String, bytes: Array[Byte]): Unit = {
    val r = try {
      VersionContext.withVersions(3.toByte, 0.toByte) {
        val t = S.deserializeErgoTree(bytes)
        val kind = if (t.root.isLeft) "UnparsedErgoTree" else "parsed(" + t.root.right.get.getClass.getSimpleName + ")"
        s"OK  $kind  propBytes=${t.bytes.length}"
      }
    } catch { case e: Throwable => s"THROW ${e.getClass.getName}: ${String.valueOf(e.getMessage).take(110)}" }
    println(f"$label%-46s in=${bytes.length}%-5d $r")
  }

  def main(a: Array[String]): Unit = {
    println(s"SigmaSerializer.MaxPropositionSize = ${SigmaSerializer.MaxPropositionSize}")
    val junk32 = Array.tabulate[Byte](32)(i => (i + 1).toByte)
    // header 0x08 = version 0, size bit set
    probe("v0 + sizebit, 32 junk body bytes", Array(0x08.toByte) ++ vlq(32) ++ junk32)
    // header 0x00 = version 0, no size bit
    probe("v0 no sizebit, 32 junk body bytes", Array(0x00.toByte) ++ junk32)
    // header 0x1a = version 2 + size bit + const segregation
    probe("v2 + sizebit + segregation, junk", Array(0x1a.toByte) ++ vlq(32) ++ junk32)
    // reserved version 7 with size bit -> 0x0f
    probe("version 7 + sizebit, junk body", Array(0x0f.toByte) ++ vlq(32) ++ junk32)
    // reserved bit 5 set (0x20) + v0 + sizebit
    probe("reserved bit5 set + v0 + sizebit", Array(0x28.toByte) ++ vlq(32) ++ junk32)
    // a real, valid tree for reference: TrueLeaf sigma prop is not trivial; use a known constant
    probe("empty input", Array[Byte]())
  }
}
