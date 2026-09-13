package org.ergoplatform.modulus

import java.io.ByteArrayOutputStream
import java.util.zip.{DataFormatException, Deflater, Inflater}

/**
  * DEFLATE, applied to a spending proof.
  *
  * A Zinc+ proof is mostly wide integers whose high limbs are zero at the cell
  * widths we use, so it compresses well: 8.5x on an 8 row trace down to 1.86x on
  * a 2048 row one, measured on real predicates in zkFOL `analysis/PROOF_SIZE.md`
  * section 2c. That is the difference between a proof riding in the input's
  * spending proof field, which Ergo caps at 65535 bytes, and having to travel in
  * the block's [[BlockProofs]] section. It is enough up to a 512 row trace at
  * eight columns and not enough at 1024, so the ratio moves the boundary rather
  * than removing it.
  *
  * Raw DEFLATE rather than gzip: the container's header and CRC buy nothing
  * here, because the spend is already answered by a proof that either verifies
  * against the commitment or does not.
  *
  * '''The decompressor is the attack surface, not the compressor.''' A spending
  * proof is chosen by whoever spends the box, so the bytes reaching [[inflate]]
  * are hostile by default. Three properties are load bearing:
  *
  *  - '''Bounded.''' Output is counted as it is produced and abandoned the
  *    moment it passes the cap, so a small input cannot make a node allocate a
  *    large output. Without this, 65535 bytes of input can inflate to gigabytes.
  *  - '''Total.''' Malformed, truncated and padded inputs all return `None`.
  *    Nothing here throws, because a spend that cannot be read is an invalid
  *    spend, not a broken node.
  *  - '''Deterministic.''' Inflation of a given byte string yields the same
  *    bytes on every node and every platform, which is what lets two nodes agree
  *    on the verdict. Compression is not on that path: only what comes out
  *    matters, so a producer may use any encoder it likes.
  *
  * Cost is charged on the '''inflated''' length, in
  * [[ModulusInterpreter.predicateVerificationCost]]. Pricing the compressed
  * length instead would sell cheap admission for expensive verification.
  */
object ProofCompression {

  /**
    * Largest proof this node will inflate to, in bytes.
    *
    * Above this a proof belongs in the block's proofs section rather than in an
    * input, so the cap is where inline stops being the right answer, not a guess
    * at what is safe. 256 KiB was picked as comfortably past the largest proof
    * then measured (140880 bytes, a 4096 row trace) and far below the roughly
    * 4 MB of proof a block admits under the cost ceiling, so one input cannot
    * dominate a block by inflating alone.
    *
    * '''It is now known to be too low for its own rationale.''' The doubled
    * `fibonacci` kernel proves at 269790 bytes raw and deflates to 54546, so it
    * is inline-eligible by the only test that matters and this node would refuse
    * to inflate it, 7646 bytes over. Compression ratio decays with trace depth,
    * which means inline eligibility and inflated size are not the same axis and
    * a cap on the second cannot stand in for a bound on the first. Raising the
    * cap widens the zip bomb window; pricing by inflated length under a
    * streaming cap does not. Unchanged here because it is a consensus
    * parameter.
    */
  val MaxInflatedBytes: Int = 256 * 1024

  /** Output buffer per inflate step. Small enough that the cap is enforced
    * promptly, large enough that the loop is not the cost. */
  private val ChunkBytes: Int = 8 * 1024

  /** Compress a proof for carriage in an input's spending proof field. */
  def deflate(proof: Array[Byte]): Array[Byte] = {
    val deflater = new Deflater(Deflater.BEST_COMPRESSION, true)
    try {
      deflater.setInput(proof)
      deflater.finish()
      val out = new ByteArrayOutputStream(proof.length / 2 + 64)
      val chunk = new Array[Byte](ChunkBytes)
      while (!deflater.finished()) {
        out.write(chunk, 0, deflater.deflate(chunk))
      }
      out.toByteArray
    } finally deflater.end()
  }

  /**
    * Recover a proof, or `None` if these bytes are not one: malformed, truncated,
    * padded with anything after the stream, or inflating past `cap`.
    */
  def inflate(compressed: Array[Byte], cap: Int = MaxInflatedBytes): Option[Array[Byte]] =
    if (compressed == null || compressed.isEmpty) {
      None
    } else {
      val inflater = new Inflater(true)
      try {
        inflater.setInput(compressed)
        val out = new ByteArrayOutputStream(math.min(cap, compressed.length * 4))
        val chunk = new Array[Byte](ChunkBytes)
        var total = 0
        var overflowed = false

        while (!inflater.finished() && !overflowed) {
          val written = inflater.inflate(chunk)
          if (written == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
            // Input exhausted mid-stream, or a preset dictionary we do not have.
            return None
          }
          total += written
          if (total > cap) overflowed = true else out.write(chunk, 0, written)
        }

        // Trailing bytes would let one proof be spelled many ways. Refuse them.
        if (overflowed || inflater.getRemaining != 0) None else Some(out.toByteArray)
      } catch {
        case _: DataFormatException => None
      } finally inflater.end()
    }
}
