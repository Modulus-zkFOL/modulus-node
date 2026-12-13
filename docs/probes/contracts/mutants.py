#!/usr/bin/env python3
"""Put one fault at a time into the contract code and see whether the tests notice.

Each entry below is a single-line change that makes the code wrong in a way
that matters: a byte order, a bound, a type check, a refusal. For each one this
writes the change, runs the specs that should notice, records which properties
failed, and puts the file back. A fault that no property catches is reported as
SURVIVED and is a hole in the tests.

  F  ContextFacts.scala         phase 2: what a descriptor evaluates to
  D  ContextDescriptor.scala    phase 2: the descriptor's bytes
  S  ContractStatement.scala    phase 4: the commitment, the header, the assembly
  I  ModulusInterpreter.scala   phase 4: the contract path
  P  PredicateProposition.scala phase 4: versions 4 and 5
  M  MempoolProof.scala         phase 4: which versions name a proof by digest
  V  NativePredicateVerifier.scala  the check in front of the library
  G  the height gate: ChainSettings.scala, ErgoTransaction.scala and the two above
  H  Header.scala               the header a script context holds (row 71)
  K  PublicKeyProposition.scala, and where rule 312 asks it (row 72)
  N  the SIGNED fact: ContractSignatures.scala and where it is read and written (row 73)

Run the V faults without ZKFOL_LIBRARY. With it, a fault that lets a crafted
statement through does not fail a test: it aborts the JVM, which is the point of
the check and is reported here as NO RESULT.

The phase 4 faults are run against the stand-in verifier unless ZKFOL_LIBRARY
names the zkFOL shared object, in which case the real-proof properties run too.

Run from anywhere, with sbt and a JDK on the PATH (`. ./env8.sh` at the root):

    python3 docs/probes/contracts/mutants.py          # all of them, about a minute each
    python3 docs/probes/contracts/mutants.py F19 D1   # only those whose name starts so

AGAINST names the specs to run the chosen faults against, in place of the ones
they were written for. That is how to ask what one spec catches by itself:

    AGAINST="EscrowSpec" python3 docs/probes/contracts/mutants.py N "F1 "

It edits source files in place and restores each after its run. Do not
interrupt it between the two, and check `git status` if you do.
"""
import os
import re
import subprocess
import sys

root = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
main = os.path.join(root, "ergo-core", "src", "main", "scala", "org", "ergoplatform", "modulus")
F = os.path.join(main, "ContextFacts.scala")
D = os.path.join(main, "ContextDescriptor.scala")
S = os.path.join(main, "ContractStatement.scala")
I = os.path.join(main, "ModulusInterpreter.scala")
P = os.path.join(main, "PredicateProposition.scala")
M = os.path.join(main, "MempoolProof.scala")
V = os.path.join(main, "NativePredicateVerifier.scala")
core = os.path.abspath(os.path.join(main, ".."))
C = os.path.join(core, "settings", "ChainSettings.scala")
T = os.path.join(core, "modifiers", "mempool", "ErgoTransaction.scala")
H = os.path.join(core, "modifiers", "history", "header", "Header.scala")
K = os.path.join(main, "PublicKeyProposition.scala")
N = os.path.join(main, "ContractSignatures.scala")

def specs(*names):
    return " ".join("org.ergoplatform.modulus." + n for n in names)

PHASE2 = specs("ContextDescriptorSpec", "ContextFactsSpec")
PHASE4 = specs("ContractStatementSpec", "ContractValidationSpec", "ContractVectorsSpec",
               "ModulusPredicateSpec", "ModulusValidationSpec", "MempoolProofSpec",
               "BlockProofsSpec")
SPECS = {F: PHASE2, D: PHASE2, S: PHASE4, I: PHASE4, P: PHASE4, M: PHASE4,
         V: specs("NativePredicateVerifierSpec"), C: PHASE4, T: PHASE4,
         H: specs("ProofsHeaderContextSpec"), K: specs("PublicKeyInputSpec")}
# The K faults sit in three files, two of which other groups share: they all run
# against the one spec that is about public keys.
OWNED = specs("PublicKeyInputSpec")
# The N faults likewise, in four files: against the spec for signatures and the
# one for the descriptor's bytes.
SIGNED = specs("ContractSignatureSpec", "ContextDescriptorSpec")

muts = [
 ("F1 word bytes little-endian", F, "value = (value << 8) | (bytes(4 * w + i) & 0xffL)", "value = (value << 8) | (bytes(4 * w + 3 - i) & 0xffL)"),
 ("F2 word order reversed", F, "value = (value << 8) | (bytes(4 * w + i) & 0xffL)", "value = (value << 8) | (bytes(4 * (7 - w) + i) & 0xffL)"),
 ("F3 register/token word little-endian", F, "coll(4 * w + i) match {", "coll(4 * w + 3 - i) match {"),
 ("F4 negative element passes", F, "case n: Long => unsigned(n)", "case n: Long => n"),
 ("F5 negative value passes", F, "box(spend, ref).fold(0L)(b => unsigned(b.value))", "box(spend, ref).fold(0L)(b => b.value)"),
 ("F6 register type not checked", F, "case Some(constant: Constant[_]) if constant.tpe == tpe =>", "case Some(constant: Constant[_]) =>"),
 ("F7 RegWord accepts longer registers", F, "if (coll.length != DigestLength || w < 0 || w >= ContextDescriptor.WordsPerDigest) {", "if (coll.length < DigestLength || w < 0 || w >= ContextDescriptor.WordsPerDigest) {"),
 ("F8 self is always input 0", F, "case BoxRef.Self => at(spend.inputs, spend.selfIndex)", "case BoxRef.Self => at(spend.inputs, 0)"),
 ("F9 script hash cached across boxes", F, "word(scripts.getOrElseUpdate(ref, scriptDigest(b)), w)", "word(scripts.getOrElseUpdate(BoxRef.Self, scriptDigest(b)), w)"),
 ("F19 script read as it was spelled", F, "Blake2b256.hash(ErgoTreeSerializer.DefaultSerializer.serializeErgoTree(box.ergoTree))", "Blake2b256.hash(box.propositionBytes)"),
 ("F20 script hash not cached per box but per evaluation", F, "word(scripts.getOrElseUpdate(ref, scriptDigest(b)), w)", "word(scripts.getOrElseUpdate(BoxRef.Output(0), scriptDigest(b)), w)"),
 ("F10 output count reads inputs", F, "case ContextFact.Count(Counted.Outputs) => spend.outputs.length.toLong", "case ContextFact.Count(Counted.Outputs) => spend.inputs.length.toLong"),
 ("F11 element bound off by one", F, "if (index < 0 || index >= coll.length) {", "if (index < 0 || index > coll.length) {"),
 ("F12 negative token amount passes", F, "fold(0L)(t => unsigned(t._2))", "fold(0L)(t => t._2)"),
 ("F13 negative creation height passes", F, "box(spend, ref).fold(0L)(b => unsigned(b.creationHeight.toLong))", "box(spend, ref).fold(0L)(b => b.creationHeight.toLong)"),
 ("F14 negative self index passes", F, "case ContextFact.SelfIndex => unsigned(spend.selfIndex.toLong)", "case ContextFact.SelfIndex => spend.selfIndex.toLong"),
 ("F15 data input id reads inputs", F, "case BoxRef.DataInput(index) => at(spend.dataInputs, index)", "case BoxRef.DataInput(index) => at(spend.inputs, index)"),
 ("F16 output reads inputs", F, "case BoxRef.Output(index) => at(spend.outputs, index)", "case BoxRef.Output(index) => at(spend.inputs, index)"),
 ("F17 RegLen counts bytes too", F, "box(spend, ref).flatMap(collection(_, register, SCollection.SLongArray))\n        .fold(0L)(_.length.toLong)", "box(spend, ref).flatMap(collection(_, register, SCollection.SByteArray))\n        .fold(0L)(_.length.toLong)"),
 ("F18 token slot bound off by one", F, "if (slot >= 0 && slot < tokens.length) Some(tokens(slot)) else None", "if (slot >= 0 && slot <= tokens.length) Some(tokens(slot)) else None"),
 ("D1 trailing bytes accepted", D, "if (sound && at == bytes.length) Some(", "if (sound) Some("),
 ("D2 ranges not checked on parse", D, "else decode(bytes, at).filter(valid)", "else decode(bytes, at)"),
 ("D3 self with an index accepted", D, "case Ref.Self => if (index == 0) Some(BoxRef.Self) else None", "case Ref.Self => Some(BoxRef.Self)"),
 ("D4 empty descriptor accepted", D, "var sound = count > 0", "var sound = true"),
 ("D5 box id of an output accepted", D, "validBox(box) && validWord(word) && !isOutput(box)", "validBox(box) && validWord(word)"),
 ("D6 version not checked", D, "(bytes(Magic.length) & MaxU8) != Version) {", "false) {"),
 ("D7 u16 read little-endian", D, "def u16(offset: Int): Int = (u8(offset) << 8) | u8(offset + 1)", "def u16(offset: Int): Int = (u8(offset + 1) << 8) | u8(offset)"),
 ("D8 a kind code moved", D, "val Script: Int = 0x12", "val Script: Int = 0x1a"),
 ("D9 negative constant accepted", D, "case ContextFact.Const(value) => value >= 0", "case ContextFact.Const(value) => true"),
 ("D10 registers below R4 accepted", D, "register >= FirstRegister && register <= LastRegister", "register <= LastRegister"),
 ("D11 magic not checked", D, "bytes.length < HeaderLength || !startsWithMagic(bytes) ||", "bytes.length < HeaderLength ||"),
 ("D12 ninth word accepted", D, "private def validWord(word: Int): Boolean = within(word, WordsPerDigest - 1)", "private def validWord(word: Int): Boolean = within(word, WordsPerDigest)"),
 ("D13 constant written little-endian", D, "var shift = 56\n        while (shift >= 0) {\n          out.write((value >>> shift).toInt)\n          shift -= 8\n        }", "var shift = 0\n        while (shift <= 56) {\n          out.write((value >>> shift).toInt)\n          shift += 8\n        }"),
 ("D14 count byte read signed", D, "val count = bytes(Magic.length + 1) & MaxU8", "val count = bytes(Magic.length + 1).toInt"),
 ("D15 data input written as output", D, "case BoxRef.DataInput(index) =>\n        out.write(Ref.DataInput)", "case BoxRef.DataInput(index) =>\n        out.write(Ref.Output)"),
 ("D16 a 256th fact accepted", D, "facts.length > MaxFacts ||", "facts.length > MaxFacts + 1 ||"),
 ("S1 commitment tag is the statement's", S, 'private val Tag: Array[Byte] = "ZKFC".getBytes(StandardCharsets.US_ASCII)', 'private val Tag: Array[Byte] = "ZKFS".getBytes(StandardCharsets.US_ASCII)'),
 ("S2 commitment tag version moved", S, "private val TagVersion: Byte = 1", "private val TagVersion: Byte = 2"),
 ("S3 rule length not hashed", S, "Sha256(Tag ++ Array(TagVersion) ++ length ++ rule ++ descriptor)", "Sha256(Tag ++ Array(TagVersion) ++ rule ++ descriptor)"),
 ("S4 descriptor hashed before the rule", S, "Sha256(Tag ++ Array(TagVersion) ++ length ++ rule ++ descriptor)", "Sha256(Tag ++ Array(TagVersion) ++ length ++ descriptor ++ rule)"),
 ("S5 rule length little-endian", S, "val length = ByteBuffer.allocate(4).putInt(rule.length).array()", "val length = ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(rule.length).array()"),
 ("S6 commitment not compared", S, "commitment == commitmentOf(rule, descriptor)", "commitmentOf(rule, descriptor) != null"),
 ("S7 num_vars read where num_cols is", S, "private val NumVarsOffset: Int = 5", "private val NumVarsOffset: Int = 9"),
 ("S8 num_public read where num_cols is", S, "private val NumPublicOffset: Int = 13", "private val NumPublicOffset: Int = 9"),
 ("S9 cell width not checked", S, "rule(StatementMagic.length) > LastStatementVersion || rule(WidthOffset) != WidthI64) {", "rule(StatementMagic.length) > LastStatementVersion) {"),
 ("S10 no upper bound on the statement version", S, "rule(StatementMagic.length) > LastStatementVersion || rule(WidthOffset) != WidthI64) {", "rule(WidthOffset) != WidthI64) {"),
 ("S20 no lower bound on the statement version", S, "        rule(StatementMagic.length) < FirstStatementVersion ||\n", ""),
 ("S21 statement version 3 read", S, "private val LastStatementVersion: Byte = 2", "private val LastStatementVersion: Byte = 3"),
 ("S22 statement version 0 read", S, "private val FirstStatementVersion: Byte = 1", "private val FirstStatementVersion: Byte = 0"),
 ("S23 statement version 1 not read", S, "private val FirstStatementVersion: Byte = 1", "private val FirstStatementVersion: Byte = 2"),
 ("S24 statement version 2 not read", S, "private val LastStatementVersion: Byte = 2", "private val LastStatementVersion: Byte = 1"),
 ("S11 statement magic not checked", S, "if (rule == null || rule.length < HeaderLength || !startsWithMagic(rule) ||", "if (rule == null || rule.length < HeaderLength ||"),
 ("S12 a cube of 33 accepted", S, "if (numVars < 1 || numVars > MaxNumVars ||", "if (numVars < 1 || numVars > MaxNumVars + 1 ||"),
 ("S13 a cube of 0 accepted", S, "if (numVars < 1 || numVars > MaxNumVars ||", "if (numVars < 0 || numVars > MaxNumVars ||"),
 ("S14 no public column accepted", S, "numPublic < 1 || numPublic > ContextDescriptor.MaxFacts) {", "numPublic < 0 || numPublic > ContextDescriptor.MaxFacts) {"),
 ("S15 a 256th public column accepted", S, "numPublic < 1 || numPublic > ContextDescriptor.MaxFacts) {", "numPublic < 1 || numPublic > ContextDescriptor.MaxFacts + 1) {"),
 ("S16 a column one cell short", S, "def cellsPerColumn: Long = 1L << numVars", "def cellsPerColumn: Long = (1L << numVars) - 1"),
 ("S17 cells little-endian", S, "val out = ByteBuffer.allocate(Math.toIntExact(lengthOf(rule, shape)))", "val out = ByteBuffer.allocate(Math.toIntExact(lengthOf(rule, shape))).order(java.nio.ByteOrder.LITTLE_ENDIAN)"),
 ("S18 columns written last fact first", S, "out.putLong(facts(column))", "out.putLong(facts(facts.length - 1 - column))"),
 ("S19 header one byte short accepted", S, "private val HeaderLength: Int = 18", "private val HeaderLength: Int = 17"),
 ("I1 a contract box answered as a statement box", I, "case Some(bytes) if PredicateProposition.isContract(version) =>", "case Some(bytes) if false =>"),
 ("I2 commitment not checked", I, "if (!ContractStatement.pins(commitment, rule, descriptorBytes)) {", "if (false) {"),
 ("I3 fact count not held to the rule's columns", I, "if shape.numPublic == descriptor.facts.length", "if shape.numPublic >= 0"),
 ("I4 statement not held to what a block can pay for", I, "if ContractStatement.lengthOf(rule, shape) <= affordableProofBytes", "if ContractStatement.lengthOf(rule, shape) >= 0"),
 ("I5 limit off by one", I, "if ContractStatement.lengthOf(rule, shape) <= affordableProofBytes", "if ContractStatement.lengthOf(rule, shape) < affordableProofBytes"),
 ("I6 statement bytes not charged", I, "ModulusInterpreter.contractVerificationCost(proof.length, statement.length), signatureCost))", "ModulusInterpreter.predicateVerificationCost(proof.length), signatureCost))"),
 ("I7 verifier handed the box's commitment", I, "predicateVerifier.verify(ModulusStatement.commitmentOf(statement), statement, proof)", "predicateVerifier.verify(commitment, statement, proof)"),
 ("I8 descriptor read from variable 0", I, "bytesOf(values, ContextDescriptorVarId)", "bytesOf(values, PublicInputsVarId)"),
 ("I9 descriptor variable moved", I, "val ContextDescriptorVarId: Byte = 1", "val ContextDescriptorVarId: Byte = 2"),
 ("I10 a contract takes a raw proof", I, "case PredicateProposition.VersionInlineDeflated | PredicateProposition.VersionContract =>", "case PredicateProposition.VersionContract => Some(proof)\n      case PredicateProposition.VersionInlineDeflated =>"),
 ("I11 self is always input 0", I, "spend = SpendView.of(context)\n", "spend = SpendView.of(context).copy(selfIndex = 0)\n"),
 ("I12 statement cost rounded down", I, "math.ceil(statementBytes.toDouble / BytesPerCostUnit).toLong", "statementBytes.toLong / BytesPerCostUnit"),
 ("I13 a referenced proof not checked against its digest", I, "java.util.Arrays.equals(BlockProofs.proofDigest(bytes), proof)", "bytes != null"),
 ("P1 version 4 renumbered", P, "val VersionContract: Byte = 0x04.toByte", "val VersionContract: Byte = 0x06.toByte"),
 ("P2 version 5 is not a contract", P, "version == VersionContract || version == VersionContractReferenced", "version == VersionContract"),
 ("P3 version 5 does not name its proof by digest", P, "version == VersionReferenced || version == VersionContractReferenced", "version == VersionReferenced"),
 ("P4 version 3 is a contract", P, "version == VersionContract || version == VersionContractReferenced", "version >= VersionInlineDeflated"),
 ("M1 the mempool asks after version 2 only", M, "if PredicateProposition.isReferenced(version) &&", "if version == PredicateProposition.VersionReferenced &&"),
 ("V1 one cell more than fits is let through", V, "numPublic <= (((statement.length - HeaderLength) / CellBytes).toLong >> numVars)", "numPublic <= (((statement.length - HeaderLength) / CellBytes).toLong >> numVars) + 1"),
 ("V2 a cube of 33 let through", V, "numVars >= 1 && numVars <= MaxNumVars &&", "numVars >= 1 && numVars <= MaxNumVars + 1 &&"),
 ("V3 a cube of 0 let through", V, "numVars >= 1 && numVars <= MaxNumVars &&", "numVars >= 0 && numVars <= MaxNumVars &&"),
 ("V4 the column count read as signed", V, "ByteBuffer.wrap(statement, NumPublicOffset, 4).getInt & 0xffffffffL", "ByteBuffer.wrap(statement, NumPublicOffset, 4).getInt.toLong"),
 ("V5 the cube's height ignored", V, "numPublic <= (((statement.length - HeaderLength) / CellBytes).toLong >> numVars)", "numPublic <= ((statement.length - HeaderLength) / CellBytes).toLong"),
 ("V6 the header taken as part of the cells", V, "numPublic <= (((statement.length - HeaderLength) / CellBytes).toLong >> numVars)", "numPublic <= ((statement.length / CellBytes).toLong >> numVars)"),
 ("V7 the column count read where the row count is", V, "private val NumPublicOffset: Int = 13", "private val NumPublicOffset: Int = 9"),
 ("G1 contracts read at any height", P, "parseVersioned(propositionBytes).filter { case (_, version) => contracts || !isContract(version) }", "parseVersioned(propositionBytes).filter { case (_, version) => true }"),
 ("G2 the chain's height one block late", C, "def contractsAt(height: Int): Boolean = contractsFromHeight.exists(height >= _)", "def contractsAt(height: Int): Boolean = contractsFromHeight.exists(height > _)"),
 ("G3 the interpreter's height one block late", I, "contractsFromHeight.exists(context.preHeader.height >= _)", "contractsFromHeight.exists(context.preHeader.height > _)"),
 ("G4 the interpreter's height one block early", I, "contractsFromHeight.exists(context.preHeader.height >= _)", "contractsFromHeight.exists(context.preHeader.height + 1 >= _)"),
 ("G5 rule 312 not gated", T, "PredicateProposition.parseWhere(contractsAt(stateContext))(box.ergoTree.bytes).isDefined ||", "PredicateProposition.parseVersioned(box.ergoTree.bytes).isDefined ||"),
 ("G6 the interpreter not gated", I, "PredicateProposition.parseWhere(contractsAt(context))(exp.bytes) match {", "PredicateProposition.parseVersioned(exp.bytes) match {"),
 ("G7 the node's interpreter built without the height", I, "new ModulusInterpreter(params, ModulusVerifier.forChain(chain), resolver, chain.contractsFromHeight)", "new ModulusInterpreter(params, ModulusVerifier.forChain(chain), resolver)"),
 ("G8 contracts on unless a chain says otherwise", C, "contractsFromHeight: Option[Int] = None) {", "contractsFromHeight: Option[Int] = Some(0)) {"),
 ("G9 an interpreter reads contracts unless told otherwise", I, "val contractsFromHeight: Option[Int] = None)", "val contractsFromHeight: Option[Int] = Some(0))"),
 ("G10 rule 312 gated on the wrong setting", T, "stateContext.chainSettings.contractsAt(stateContext.currentHeight)", "predicateOnlyAt(stateContext)"),
 ("H1 the header's unparsed bytes dropped on the way to a script context, as upstream has it", H, "unparsedBytes = header.unparsedBytes.toColl", "unparsedBytes = sigma.Colls.emptyColl[Byte]"),
 ("H2 only the tag byte carried over", H, "unparsedBytes = header.unparsedBytes.toColl", "unparsedBytes = header.unparsedBytes.take(1).toColl"),
 ("H3 the commitment carried over without its tag", H, "unparsedBytes = header.unparsedBytes.toColl", "unparsedBytes = header.unparsedBytes.drop(1).toColl"),
 ("K1 a public key of any length", K, "      propositionBytes.length == Length &&\n", "      propositionBytes.length >= 3 &&\n"),
 ("K2 a public key one byte short", K, "val Length: Int = 36", "val Length: Int = 35"),
 ("K3 the header byte not looked at", K, "      propositionBytes(0) == HeaderByte &&\n", ""),
 ("K4 the constant's type not looked at", K, "      propositionBytes(1) == SigmaPropConstantCode &&\n", ""),
 ("K5 the statement's opcode not looked at", K, "      propositionBytes(2) == ProveDlogCode\n", "      true\n"),
 ("K6 a Diffie-Hellman tuple taken for a key", K, "val ProveDlogCode: Byte = 0xcd.toByte", "val ProveDlogCode: Byte = 0xce.toByte"),
 ("K7 a header with a size field taken for the plain one", K, "val HeaderByte: Byte = 0x00", "val HeaderByte: Byte = 0x08"),
 ("K8 public keys admitted at any height", T, "(publicKeyInputsAt(stateContext) && PublicKeyProposition.matches(box.ergoTree.bytes)) ||", "PublicKeyProposition.matches(box.ergoTree.bytes) ||"),
 ("K9 public keys never admitted", T, "(publicKeyInputsAt(stateContext) && PublicKeyProposition.matches(box.ergoTree.bytes)) ||", ""),
 ("K10 every input admitted from the height", T, "(publicKeyInputsAt(stateContext) && PublicKeyProposition.matches(box.ergoTree.bytes)) ||", "publicKeyInputsAt(stateContext) ||"),
 ("K11 public keys gated on the rule's own height", T, "stateContext.chainSettings.publicKeyInputsAt(stateContext.currentHeight)", "predicateOnlyAt(stateContext)"),
 ("K12 public keys on unless a chain says otherwise", C, "def publicKeyInputsAt(height: Int): Boolean = contractsAt(height)", "def publicKeyInputsAt(height: Int): Boolean = true"),
 ("K13 public keys one block late", C, "def publicKeyInputsAt(height: Int): Boolean = contractsAt(height)", "def publicKeyInputsAt(height: Int): Boolean = contractsAt(height - 1)"),
 ("K14 public keys one block early", C, "def publicKeyInputsAt(height: Int): Boolean = contractsAt(height)", "def publicKeyInputsAt(height: Int): Boolean = contractsAt(height + 1)"),
 ("N1 the absent flag another byte", N, "private val Absent: Byte = 0x00", "private val Absent: Byte = 0x02"),
 ("N2 the present flag another byte", N, "private val Present: Byte = 0x01", "private val Present: Byte = 0x02"),
 ("N3 a present slot one byte short is read, padded", N, "carried.length - at > KeyLength + SignatureLength", "carried.length - at >= KeyLength + SignatureLength"),
 ("N4 the signature read from where the key is", N, "carried, at + 1 + KeyLength, at + 1 + KeyLength + SignatureLength)", "carried, at + 1, at + 1 + SignatureLength)"),
 ("N5 a key id that is the digest of something else", N, "      proposition(2) = PublicKeyProposition.ProveDlogCode\n", ""),
 ("N6 a key of another length has an id", N, "if (key != null && key.length == ContractSignatures.KeyLength) {", "if (key != null) {"),
 ("N7 any key's signature will do", I, "            if KeyId.of(slot.key).contains(key)\n", ""),
 ("N8 a signature is not checked", I, "            if answer._1\n", ""),
 ("N9 a slot that is wrong is taken as unsigned", I, "            case None =>\n              sound = false\n", "            case None =>\n              signed(j) = false\n"),
 ("N10 a signature is free", I, "              cost = Math.addExact(cost, units)\n", ""),
 ("N11 the slots are not taken off the proof", I, "parts <- ContractSignatures.split(carried, descriptor.signatures)", "parts <- ContractSignatures.split(carried, 0)"),
 ("N12 the verifier is handed the slots with the proof", I, "            parts.proof,\n", "            carried,\n"),
 ("N13 every signature entry answered by the first slot", F, "          asked += 1\n", ""),
 ("N14 an entry past the answers given is signed", F, "val is = asked < signed.length && signed(asked)", "val is = asked >= signed.length || signed(asked)"),
 ("N15 a register is not asked who signs", F, "      case ContextFact.Signed(key) => Some(key)\n      case ContextFact.SignedBy(ref, register) =>", "      case ContextFact.Signed(key) => Some(key)\n      case ContextFact.SignedBy(ref, register) if false =>"),
 ("N16 a key read from a register of any type", F, "box(spend, ref).flatMap(collection(_, register, SCollection.SByteArray)).flatMap(bytesOf)\n          .flatMap(KeyId.fromBytes)", "box(spend, ref).flatMap(collection(_, register, SCollection.SLongArray)).flatMap(bytesOf)\n          .flatMap(KeyId.fromBytes)"),
 ("N17 the signature kind under another code", D, "val Signed: Int = 0x20", "val Signed: Int = 0x22"),
 ("N18 the register kind one byte short", D, "case Kind.Script | Kind.BoxId | Kind.RegLen | Kind.TokenAmount | Kind.SignedBy => 5", "case Kind.Script | Kind.BoxId | Kind.RegLen | Kind.TokenAmount => 5\n    case Kind.SignedBy => 4"),
 ("N19 a key id one byte short", D, "case Kind.Signed => 1 + KeyId.Length", "case Kind.Signed => KeyId.Length"),
 ("N20 a descriptor counts only the keys it writes out", D, "    case _: ContextFact.Signed | _: ContextFact.SignedBy => true\n    case _ => false\n  }\n", "    case _: ContextFact.Signed => true\n    case _ => false\n  }\n"),
 ("N21 the register entry takes any register", D, "case ContextFact.SignedBy(box, register) => validBox(box) && validRegister(register)", "case ContextFact.SignedBy(box, register) => validBox(box)"),
]

only = sys.argv[1:]
against = os.environ.get("AGAINST")
results = []
for name, path, old, new in muts:
    if only and not any(name.startswith(o) for o in only):
        continue
    with open(path) as f:
        src = f.read()
    if src.count(old) != 1:
        results.append((name, "SKIPPED: the line to change occurs %d times" % src.count(old)))
        print(name, "->", results[-1][1], flush=True)
        continue
    with open(path, "w") as f:
        f.write(src.replace(old, new))
    try:
        run = subprocess.run(
            ["sbt", "-batch", "-Denv=test", "++2.12.20",
             "ergoCore/testOnly " + (specs(*against.split()) if against else
                                     OWNED if name.startswith("K") else
                                     SIGNED if name.startswith("N") else SPECS[path])],
            cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        out = run.stdout
    finally:
        with open(path, "w") as f:
            f.write(src)
    failed = re.findall(r"\[info\] - (.*) \*\*\* FAILED \*\*\*", out)
    tally = re.search(r"Tests: succeeded (\d+), failed (\d+)", out)
    aborted = re.search(r"Suites: completed \d+, aborted (\d+)", out)
    if tally and int(tally.group(2)) > 0:
        verdict = "KILLED by %d: %s" % (len(failed), "; ".join(failed[:4]))
    elif aborted and int(aborted.group(1)) > 0:
        # A spec that could not be built with the fault in: its fixture threw.
        verdict = "KILLED: %s suite(s) aborted before a property ran" % aborted.group(1)
    elif tally:
        verdict = "SURVIVED (%s passed)" % tally.group(1)
    else:
        errors = [line for line in out.splitlines() if "[error]" in line][:3]
        verdict = "NO RESULT, did it compile? " + " | ".join(errors)
    results.append((name, verdict))
    print(name, "->", verdict, flush=True)

killed = sum(1 for _, v in results if v.startswith("KILLED"))
print("\nsummary: %d killed of %d" % (killed, len(results)))
sys.exit(0 if killed == len(results) else 1)
