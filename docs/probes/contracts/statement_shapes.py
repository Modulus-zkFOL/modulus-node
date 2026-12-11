"""What the verifier library does with a statement whose header asks for more than it carries.

    python3 statement_shapes.py <libzkfol_zinc_plus.so>

Item 7 of docs/verifier-boundary.md section 6 asked for a crafted input and not
an honest one. These are crafted: a statement is forty-two bytes of header and
empty sections, and its header declares the cube. Each case runs in a child
process, because for some of them the answer is the process dying.

Two families:

  absent   the header declares 2^num_vars cells per public column and the
           statement carries none of them
  present  every declared cell is there, and the column count is extreme

A verdict of 0 is the right answer to all of them. An exit code that is not 0
is the library taking its caller down with it, which for a node is the JVM.
"""
import ctypes, os, struct, subprocess, sys, time

LIB = sys.argv[1]


def statement(num_vars, num_public, num_cols, cells):
    body = b"\x00" * (8 * num_public * (1 << num_vars)) if cells else b""
    return (b"ZKFS" + bytes([1]) + struct.pack(">III", num_vars, num_cols, num_public) + bytes([0])
            + struct.pack(">I", 0) * 6 + body)   # shifts, program, lookups, selected, ties, reads


if len(sys.argv) > 2:
    lib = ctypes.CDLL(LIB, mode=os.RTLD_LAZY)
    lib.zkfol_verify.argtypes = [ctypes.c_char_p, ctypes.c_uint64, ctypes.c_char_p, ctypes.c_uint64]
    lib.zkfol_verify.restype = ctypes.c_int
    num_vars, num_public, num_cols, cells = map(int, sys.argv[2:6])
    s = statement(num_vars, num_public, num_cols, cells == 1)
    proof = b"\x01" * 64
    started = time.time()
    verdict = lib.zkfol_verify(s, len(s), proof, len(proof))
    print(f"verdict {verdict} in {time.time() - started:.3f}s, statement {len(s)} B", flush=True)
    sys.exit(0)

absent = [(3, 1, 1), (20, 1, 1), (28, 1, 1), (30, 1, 1), (31, 1, 1), (32, 1, 1), (32, 255, 255),
          (1, 2**32 - 1, 2**32 - 1)]
present = [(3, 0, 1), (3, 1, 1), (3, 1, 10**6), (3, 1, 2**32 - 1), (3, 0, 2**32 - 1), (20, 1, 1),
           (20, 1, 2**20), (16, 4, 2**32 - 1)]

died = 0
for family, cases, cells in (("absent", absent, 0), ("present", present, 1)):
    for num_vars, num_public, num_cols in cases:
        try:
            r = subprocess.run([sys.executable, __file__, LIB, str(num_vars), str(num_public),
                                str(num_cols), str(cells)], capture_output=True, text=True, timeout=120)
            said = r.stdout.strip() or (r.stderr.strip().splitlines()[-1] if r.stderr.strip() else "")
            died += r.returncode != 0
            print(f"{family:7s} num_vars {num_vars:2d} public {num_public:10d} cols {num_cols:10d}: "
                  f"exit {r.returncode:3d}  {said[:120]}")
        except subprocess.TimeoutExpired:
            died += 1
            print(f"{family:7s} num_vars {num_vars:2d} public {num_public:10d} cols {num_cols:10d}: "
                  f"no verdict in 120 s")
print(f"{died} of {len(absent) + len(present)} cases took the process down or hung")
sys.exit(1 if died else 0)
