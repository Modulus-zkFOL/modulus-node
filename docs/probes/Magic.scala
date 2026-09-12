import sigma.serialization.ErgoTreeSerializer
import sigma.VersionContext

object Magic {
  val S = ErgoTreeSerializer.DefaultSerializer
  def vlq(n: Int): Array[Byte] = {
    var v = n; val o = new scala.collection.mutable.ArrayBuffer[Byte]()
    do { var b = v & 0x7F; v = v >>> 7; if (v != 0) b |= 0x80; o += b.toByte } while (v != 0)
    o.toArray
  }
  def probe(tag: String, body: Array[Byte]): Unit = {
    val bytes = Array(0x08.toByte) ++ vlq(body.length) ++ body
    val r = try VersionContext.withVersions(3.toByte, 0.toByte) {
      val t = S.deserializeErgoTree(bytes)
      if (t.root.isLeft) s"UnparsedErgoTree  (bytes preserved=${java.util.Arrays.equals(t.bytes, bytes)})"
      else s"!! PARSED as ${t.root.right.get.getClass.getSimpleName} !!"
    } catch { case e: Throwable => s"THROW ${e.getClass.getSimpleName}: ${String.valueOf(e.getMessage).take(80)}" }
    println(f"$tag%-34s total=${bytes.length}%-4d $r")
  }
  def main(a: Array[String]): Unit = {
    val commit = Array.tabulate[Byte](32)(i => (i * 7 + 3).toByte)
    // candidate magics, each followed by version byte 0x01 and the 32-byte commitment
    Seq("MDLS", "ZKFL", "MODU").foreach { m =>
      probe(s"magic '$m' + v1 + commit32", m.getBytes("US-ASCII") ++ Array(0x01.toByte) ++ commit)
    }
    // sensitivity: every possible first byte, does any parse successfully?
    val parsed = (0 to 255).filter { b =>
      val body = Array(b.toByte) ++ Array(0x01.toByte) ++ commit
      val bytes = Array(0x08.toByte) ++ vlq(body.length) ++ body
      try VersionContext.withVersions(3.toByte, 0.toByte) { S.deserializeErgoTree(bytes).root.isRight }
      catch { case _: Throwable => false }
    }
    println(s"first-body-bytes that PARSE as a real tree: ${parsed.size} -> ${parsed.take(20).mkString(",")}")
    val threw = (0 to 255).filter { b =>
      val body = Array(b.toByte) ++ Array(0x01.toByte) ++ commit
      val bytes = Array(0x08.toByte) ++ vlq(body.length) ++ body
      try { VersionContext.withVersions(3.toByte, 0.toByte) { S.deserializeErgoTree(bytes) }; false }
      catch { case _: Throwable => true }
    }
    println(s"first-body-bytes that THROW (hard):          ${threw.size} -> ${threw.take(20).mkString(",")}")
    println(s"'M'=${'M'.toInt} 'Z'=${'Z'.toInt}")
  }
}
