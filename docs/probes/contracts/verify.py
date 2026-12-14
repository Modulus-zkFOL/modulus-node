import ctypes, sys, os
lib = ctypes.CDLL(sys.argv[1], mode=os.RTLD_LAZY)
lib.zkfol_verify.argtypes = [ctypes.c_char_p, ctypes.c_uint64, ctypes.c_char_p, ctypes.c_uint64]
lib.zkfol_verify.restype = ctypes.c_int
lib.zkfol_verifier_id.restype = ctypes.c_char_p
print("verifier id:", lib.zkfol_verifier_id().decode())
def v(s, p): return lib.zkfol_verify(s, len(s), p, len(p))
d = sys.argv[2]
for name in ["unread", "read"]:
    s = open(f"{d}/{name}.stmt","rb").read(); p = open(f"{d}/{name}.proof","rb").read()
    nv = int.from_bytes(s[5:9],"big"); npub = int.from_bytes(s[13:17],"big")
    cells = npub * (1<<nv)
    base = len(s) - 8*cells
    col = [int.from_bytes(s[base+8*i:base+8*i+8],"big",signed=True) for i in range(cells)]
    print(name, "num_vars", nv, "num_public", npub, "public cells", col, "honest verify:", v(s,p))
    for i in range(cells):
        t = bytearray(s); t[base+8*i+7] ^= 1
        print(f"  {name}: flip public cell {i} ({col[i]}) ->", v(bytes(t), p))
