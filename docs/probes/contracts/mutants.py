#!/usr/bin/env python3
"""Put one fault at a time into the contract code and see whether the tests notice.

Each entry below is a single-line change to ContextFacts.scala (F) or
ContextDescriptor.scala (D) that makes the code wrong in a way that matters:
a byte order, a bound, a type check, a refusal. For each one this writes the
change, runs ContextDescriptorSpec and ContextFactsSpec, records which
properties failed, and puts the file back. A fault that no property catches is
reported as SURVIVED and is a hole in the tests.

Run from anywhere, with sbt and a JDK on the PATH (`. ./env8.sh` at the root):

    python3 docs/probes/contracts/mutants.py          # all of them, about a minute each
    python3 docs/probes/contracts/mutants.py F19 D1   # only those whose name starts so

It edits two source files in place and restores each after its run. Do not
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
SPECS = "org.ergoplatform.modulus.ContextDescriptorSpec org.ergoplatform.modulus.ContextFactsSpec"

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
]

only = sys.argv[1:]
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
            ["sbt", "-batch", "-Denv=test", "++2.12.20", "ergoCore/testOnly " + SPECS],
            cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        out = run.stdout
    finally:
        with open(path, "w") as f:
            f.write(src)
    failed = re.findall(r"\[info\] - (.*) \*\*\* FAILED \*\*\*", out)
    tally = re.search(r"Tests: succeeded (\d+), failed (\d+)", out)
    if tally and int(tally.group(2)) > 0:
        verdict = "KILLED by %d: %s" % (len(failed), "; ".join(failed[:4]))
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
