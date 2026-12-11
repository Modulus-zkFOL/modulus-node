import io.circe.parser.parse
import org.ergoplatform.modifiers.history.header.Header
import scorex.util.encode.Base16

/** For each header JSON file given: the header's id, and the id the script context
  * holds for it after Header.toSigma. */
object HeaderId {
  def main(args: Array[String]): Unit = args.foreach { path =>
    val src = scala.io.Source.fromFile(path)
    val json = try src.mkString finally src.close()
    val header = parse(json).flatMap(_.as[Header]).fold(e => sys.error(e.toString), identity)
    val asSigma = Header.toSigma(header)
    println(s"height ${header.height} unparsedBytes ${header.unparsedBytes.length} bytes" +
      s"\n  header id        ${header.id}" +
      s"\n  script context's ${Base16.encode(asSigma.id.toArray)}" +
      s"\n  same: ${header.id == Base16.encode(asSigma.id.toArray)}")
  }
}
