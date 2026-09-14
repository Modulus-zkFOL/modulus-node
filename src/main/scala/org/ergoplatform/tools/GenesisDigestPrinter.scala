package org.ergoplatform.tools

import org.ergoplatform.nodeView.state.ErgoState
import org.ergoplatform.settings.{ChainSettings, ChainSettingsReader}
import scorex.crypto.authds.ADValue
import scorex.crypto.authds.avltree.batch.{BatchAVLProver, Insert}
import scorex.crypto.hash.{Blake2b256, Digest32}
import scorex.util.encode.Base16

/**
  * Prints the genesis state root digest a network's settings imply.
  *
  * `genesisStateDigestHex` is not a free parameter: it is the AVL+ root of the
  * genesis boxes, and those follow from the emission settings, the no-premine
  * strings and whether the chain has a treasury. A node refuses to start if its
  * config disagrees with what it computes, which is the right behaviour and a
  * poor way to find out the number.
  *
  * So an operator can derive it rather than be handed it:
  *
  * {{{
  *   sbt "runMain org.ergoplatform.tools.GenesisDigestPrinter src/main/resources/testnet.conf"
  * }}}
  *
  * It reads the chain settings alone rather than the whole `ErgoSettings`, because
  * the full read resolves a network file on its own and the node's substitutions,
  * `${scorex.network.appVersion}` among them, have nothing to bind to outside a
  * running node. The genesis boxes need only the chain block.
  *
  * Two operators who run this against the same config file get the same string.
  * Two who get different strings have different config files, and would have had
  * different chains.
  *
  * This builds the boxes and hashes them in memory. It does not touch a data
  * directory, so it is safe to run against a network that is live.
  */
object GenesisDigestPrinter extends App {

  private val path = args.headOption.getOrElse("src/main/resources/testnet.conf")

  private val chain: ChainSettings = ChainSettingsReader.read(path).getOrElse {
    sys.error(s"cannot read chain settings from '$path'")
  }

  private val boxes = ErgoState.genesisBoxes(chain)

  // The same construction UtxoState uses, without a store: insert every genesis box
  // into an empty prover and read the root off it.
  private val prover = new BatchAVLProver[Digest32, Blake2b256.type](
    keyLength = 32, valueLengthOpt = None)

  boxes.foreach { box =>
    prover.performOneOperation(Insert(box.id, ADValue @@ box.bytes))
  }

  private val digest = prover.digest

  println()
  println(s"config         : $path")
  println(s"addressPrefix  : ${chain.addressPrefix}")
  println(s"blockInterval  : ${chain.blockInterval}")
  println(s"foundersReward : ${chain.monetary.foundersInitialReward}")
  println(s"genesis boxes  : ${boxes.length}")
  boxes.zipWithIndex.foreach { case (b, i) =>
    println(f"  [$i] ${b.value}%20d nanoErg  ${Base16.encode(b.id).take(16)}...")
  }
  println()
  println("genesisStateDigestHex = \"" + Base16.encode(digest) + "\"")
  println()
}
