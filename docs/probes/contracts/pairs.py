"""What a verifier library says to every statement and proof in a directory.

    python3 pairs.py <libzkfol_zinc_plus.so> <dir of name.stmt and name.proof>

Prints the library's id, which carries the statement version it reads, and for
each pair the answer of `zkfol_verify`, the entry point a node calls. Used in
phase P of docs/contracts-design.md three ways: each compiler line's library on
the other line's statements, which is thirteen and five answers of 0; the public
line's library on its own, thirteen of 1; and each library on the spends
`wide_escrow.exs` writes.
"""
import ctypes, glob, os, sys

lib = ctypes.CDLL(sys.argv[1], mode=os.RTLD_LAZY)
lib.zkfol_verify.argtypes = [ctypes.c_char_p, ctypes.c_uint64, ctypes.c_char_p, ctypes.c_uint64]
lib.zkfol_verify.restype = ctypes.c_int
lib.zkfol_verifier_id.restype = ctypes.c_char_p
print("library id:", lib.zkfol_verifier_id().decode())
for path in sorted(glob.glob(os.path.join(sys.argv[2], "*.stmt"))):
    name = os.path.basename(path)[:-5]
    statement = open(path, "rb").read()
    proof = open(path[:-5] + ".proof", "rb").read()
    print(f"{name}: statement {len(statement)} B, version {statement[4]}, proof {len(proof)} B, "
          f"zkfol_verify -> {lib.zkfol_verify(statement, len(statement), proof, len(proof))}")
