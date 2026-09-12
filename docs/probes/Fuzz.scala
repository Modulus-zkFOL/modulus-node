import sigma.serialization.ErgoTreeSerializer
import sigma.VersionContext
import java.security.SecureRandom

object Fuzz {
  val S = ErgoTreeSerializer.DefaultSerializer
  def vlq(n: Int): Array[Byte] = {
    var v = n; val o = new scala.collection.mutable.ArrayBuffer[Byte]()
    do { var b = v & 0x7F; v = v >>> 7; if (v != 0) b |= 0x80; o += b.toByte } while (v != 0)
    o.toArray
  }
  def classify(body: Array[Byte]): String = {
    val bytes = Array(0x08.toByte) ++ vlq(body.length) ++ body
    try VersionContext.withVersions(3.toByte, 0.toByte) {
      if (S.deserializeErgoTree(bytes).root.isLeft) "unparsed" else "PARSED"
    } catch { case e: Throwable => "THROW:" + e.getClass.getSimpleName }
  }
  def run(label: String, prefix: Array[Byte], n: Int): Unit = {
    val rnd = new SecureRandom(); val c = new Array[Byte](32)
    val counts = scala.collection.mutable.Map[String, Int]().withDefaultValue(0)
    var i = 0
    while (i < n) { rnd.nextBytes(c); counts(classify(prefix ++ c)) += 1; i += 1 }
    println(f"$label%-38s n=$n%-7d " + counts.toSeq.sortBy(-_._2).map { case (k, v) => s"$k=$v" }.mkString("  "))
  }
  def main(a: Array[String]): Unit = {
    val n = if (a.nonEmpty) a(0).toInt else 100000
    run("'MDLS' + 0x01 + random commit32", "MDLS".getBytes("US-ASCII") ++ Array(0x01.toByte), n)
    run("bare random commit32 (no prefix)", Array.emptyByteArray, n)
    run("'MDLS' only + random commit32",    "MDLS".getBytes("US-ASCII"), n)
  }
}
