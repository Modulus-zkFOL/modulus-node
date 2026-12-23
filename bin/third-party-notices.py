#!/usr/bin/env python3
"""Write the third-party notices for the verifier library.

    bin/third-party-notices.py /path/to/zkFOL OUTPUT.md

Lists every crate linked into native/zkfol_zinc_plus for x86_64 Linux, with its
declared licence, and appends the licence files each crate ships, so the
copyright lines are the crates' own. A crate whose package has no licence file
is looked up first in its git checkout's parent directories, then in
docs/licenses/extra/<crate>/ of this repository. A crate found in none of them
stops the script, so a release never ships an incomplete notice.
"""
import glob, hashlib, json, os, subprocess, sys

zkfol, out = sys.argv[1], sys.argv[2]
crate = os.path.join(zkfol, "native", "zkfol_zinc_plus")
here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
extra = os.path.join(here, "docs", "licenses", "extra")
env = dict(os.environ, CARGO_NET_GIT_FETCH_WITH_CLI="true")

def run(*cmd):
    return subprocess.run(cmd, cwd=crate, env=env, check=True, capture_output=True, text=True).stdout

commit = subprocess.run(["git", "-C", zkfol, "rev-parse", "HEAD"], check=True, capture_output=True, text=True).stdout.strip()
meta = json.loads(run("cargo", "metadata", "--locked", "--format-version", "1"))
pk = {(p["name"], p["version"]): p for p in meta["packages"]}
tree = run("cargo", "tree", "--locked", "-e", "normal", "--target", "x86_64-unknown-linux-gnu",
           "--prefix", "none", "--format", "{p}|{l}|{r}")
want = {}
for line in sorted(set(l.replace(" (*)", "") for l in tree.splitlines() if l.strip())):
    p, lic, repo = line.split("|")
    name, ver = p.split(" ")[0], p.split(" ")[1].lstrip("v")
    want[(name, ver)] = (lic, repo)

def licence_files(d):
    return sorted(f for f in glob.glob(d + "/*") if os.path.isfile(f)
                  and os.path.basename(f).upper().startswith(("LICENSE", "LICENCE", "COPYING", "NOTICE", "UNLICENSE")))

texts, rows, missing = {}, [], []
for (name, ver), (lic, repo) in sorted(want.items()):
    d = os.path.dirname(pk[(name, ver)]["manifest_path"])
    files = licence_files(d)
    up = d
    for _ in range(6):
        if files:
            break
        up = os.path.dirname(up)
        files = licence_files(up)
    if not files:
        files = licence_files(os.path.join(extra, name.split("_")[0]))
    if name == "zkfol_zinc_plus":
        lic, repo = "MIT", "https://github.com/Modulus-zkFOL/zkFOL-Plus"
    if not files:
        missing.append(name)
    rows.append((name, ver, lic, repo))
    for f in files:
        t = open(f, encoding="utf-8", errors="replace").read().strip()
        texts.setdefault(hashlib.sha1(t.encode()).hexdigest(), [t, set()])[1].add(f"{name} {ver}")

if missing:
    sys.exit("no licence file found for: " + ", ".join(missing) + " (add it under docs/licenses/extra/)")

lines = ["# Third-party notices for libzkfol_zinc_plus.so", "",
         f"Built from zkFOL commit {commit}. The library statically links the Rust crates",
         "below, the normal dependency graph for x86_64-unknown-linux-gnu from",
         "`cargo tree --locked -e normal`. Where a crate is offered under a choice of",
         "licences, it is used here under any one of them. The licence texts, with the",
         "copyright notices each crate ships, follow the table.", "",
         "| Crate | Version | Licence | Source |", "|---|---|---|---|"]
lines += [f"| {n} | {v} | {l} | {r} |" for n, v, l, r in rows]
lines += ["", "## Licence texts", ""]
for t, who in sorted(texts.values(), key=lambda x: sorted(x[1])[0]):
    lines += ["### " + ", ".join(sorted(who)), "", "```", t, "```", ""]
open(out, "w").write("\n".join(lines) + "\n")
print(f"{out}: {len(rows)} crates, {len(texts)} licence texts")
