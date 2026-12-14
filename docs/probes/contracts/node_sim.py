import ctypes, sys, os, hashlib
lib = ctypes.CDLL(sys.argv[1], mode=os.RTLD_LAZY)
lib.zkfol_verify.argtypes = [ctypes.c_char_p, ctypes.c_uint64, ctypes.c_char_p, ctypes.c_uint64]
lib.zkfol_verify.restype = ctypes.c_int
d = sys.argv[2]
def load(n):
    s = open(f"{d}/{n}.stmt","rb").read(); p = open(f"{d}/{n}.proof","rb").read()
    ctx = [int(x) for x in open(f"{d}/{n}.ctx").read().split()]
    nv = int.from_bytes(s[5:9],"big"); npub = int.from_bytes(s[13:17],"big")
    rule = s[:len(s) - 8*npub*(1<<nv)]
    return rule, p, ctx, nv, npub, s
def assemble(rule, ctx, nv):
    # What the node would do: one public column per fact, the fact in every cell.
    return rule + b"".join(v.to_bytes(8,"big") * (1<<nv) for v in ctx)
def v(s,p): return lib.zkfol_verify(s,len(s),p,len(p))
r1,p1,c1,nv,npub,s1 = load("vest1"); r2,p2,c2,_,_,s2 = load("vest2")
print("rule bytes equal:", r1==r2, "sha256(rule):", hashlib.sha256(r1).hexdigest()[:16], "num_vars", nv, "num_public", npub)
print("node-assembled statement == prover's statement:", assemble(r1,c1,nv)==s1, assemble(r2,c2,nv)==s2)
print("spend 1, its own context:", v(assemble(r1,c1,nv),p1))
print("spend 2, its own context:", v(assemble(r1,c2,nv),p2))
print("proof 1 replayed against transaction 2's context:", v(assemble(r1,c2,nv),p1))
print("proof 2 replayed against transaction 1's context:", v(assemble(r1,c1,nv),p2))
names = ["h","in","next","v","v2","next2","pv"]+[f"s{i}" for i in range(1,9)]+[f"c{i}" for i in range(1,9)]+[f"b{i}" for i in range(1,9)]
bad = 0
for i,nm in enumerate(names):
    for delta in (1, -1, 1<<32):
        t = list(c1); t[i] += delta
        if t[i] < 0: continue
        if v(assemble(r1,t,nv),p1): bad += 1; print("  ACCEPTED with", nm, "changed by", delta)
print(f"proof 1 against 31 facts each moved by +1, -1, +2^32: {bad} accepted")
