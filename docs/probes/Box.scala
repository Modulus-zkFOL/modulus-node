import org.ergoplatform.{ErgoBox, ErgoBoxCandidate}
import org.ergoplatform.wallet.boxes.ErgoBoxSerializer
import sigma.serialization.ErgoTreeSerializer
import sigma.{Colls, VersionContext}
import scorex.util.ModifierId

object Box {
  val S = ErgoTreeSerializer.DefaultSerializer
  def vlq(n: Int): Array[Byte] = {
    var v = n; val o = new scala.collection.mutable.ArrayBuffer[Byte]()
    do { var b = v & 0x7F; v = v >>> 7; if (v != 0) b |= 0x80; o += b.toByte } while (v != 0)
    o.toArray
  }
  def main(a: Array[String]): Unit = VersionContext.withVersions(3.toByte, 0.toByte) {
    // 32-byte predicate commitment carried in the script slot, size bit set
    val commitment = Array.tabulate[Byte](32)(i => (0xA0 + i).toByte)
    val treeBytes  = Array(0x08.toByte) ++ vlq(32) ++ commitment
    val tree       = S.deserializeErgoTree(treeBytes)
    println(s"tree.root.isLeft (UnparsedErgoTree) = ${tree.root.isLeft}")
    println(s"tree.bytes = ${tree.bytes.length} bytes, equal to input = ${java.util.Arrays.equals(tree.bytes, treeBytes)}")

    val txId = ModifierId @@ ("11" * 32)
    val box = new ErgoBox(1000000L, tree, Colls.emptyColl, Map.empty, txId, 0.toShort, 0)
    val ser = ErgoBoxSerializer.toBytes(box)
    val back = ErgoBoxSerializer.parseBytes(ser)
    println(s"box serialized = ${ser.length} bytes")
    println(s"box round-trip propositionBytes preserved = ${java.util.Arrays.equals(back.propositionBytes, treeBytes)}")
    println(s"parsed back root.isLeft = ${back.ergoTree.root.isLeft}")
    println(s"box id stable = ${java.util.Arrays.equals(box.id, back.id)}")
    println(s"propositionBytes len = ${back.propositionBytes.length} (MaxPropositionBytes=4096)")
  }
}
