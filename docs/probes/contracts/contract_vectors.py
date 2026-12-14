"""The node's part of a contract spend, done from the compiler's vectors alone.

    python3 contract_vectors.py <libzkfol_zinc_plus.so> <contract-vectors.txt>

For every vector: recompute the commitment from the rule and the descriptor,
assemble the statement from the rule and the facts, and hand it with the
inflated proof to zkfol_verify, the function the node calls. Then move every
fact by one, one at a time, and replay each proof against every other vector's
facts: none of those may verify.
"""
import ctypes, hashlib, os, sys, zlib

lib = ctypes.CDLL(sys.argv[1], mode=os.RTLD_LAZY)
lib.zkfol_verify.argtypes = [ctypes.c_char_p, ctypes.c_uint64, ctypes.c_char_p, ctypes.c_uint64]
lib.zkfol_verify.restype = ctypes.c_int


def verify(statement, proof):
    return lib.zkfol_verify(statement, len(statement), proof, len(proof)) == 1


def assemble(rule, facts):
    num_vars = int.from_bytes(rule[5:9], "big")
    assert int.from_bytes(rule[13:17], "big") == len(facts), "num_public is not the fact count"
    return rule + b"".join(f.to_bytes(8, "big") * (1 << num_vars) for f in facts)


vectors = []
for line in open(sys.argv[2]).read().split("\n"):
    if not line:
        continue
    name, rule, descriptor, commitment, facts, statement, proof = line.split(" ")
    vectors.append((name, bytes.fromhex(rule), bytes.fromhex(descriptor), commitment,
                    [int(f) for f in facts.split(",")], statement,
                    zlib.decompress(bytes.fromhex(proof), -15)))

failed = 0
for name, rule, descriptor, commitment, facts, statement, proof in vectors:
    assert descriptor[:5] == b"ZKFC\x01" and descriptor[5] == len(facts), name
    committed = hashlib.sha256(b"ZKFC\x01" + len(rule).to_bytes(4, "big") + rule + descriptor).hexdigest()
    assembled = assemble(rule, facts)
    moved = 0
    for i in range(len(facts)):
        there = list(facts)
        there[i] += 1
        moved += verify(assemble(rule, there), proof)
    replayed = sum(verify(assemble(rule, other[4]), proof)
                   for other in vectors if other[0] != name and len(other[4]) == len(facts))
    ok = (committed == commitment and hashlib.sha256(assembled).hexdigest() == statement
          and verify(assembled, proof) and moved == 0 and replayed == 0)
    failed += not ok
    print(f"{name}: rule {len(rule)} B, descriptor {len(descriptor)} B, {len(facts)} facts, "
          f"proof {len(proof)} B inflated; commitment {committed == commitment}, "
          f"statement {hashlib.sha256(assembled).hexdigest() == statement}, "
          f"verifies {verify(assembled, proof)}, {moved} of {len(facts)} moved facts accepted, "
          f"{replayed} replays accepted")
print("FAILED" if failed else "all vectors hold")
sys.exit(1 if failed else 0)
