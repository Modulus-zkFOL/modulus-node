# Reconstructing the Modulus fork

The Modulus node is a fork of the Ergo reference client. The fork base is public
and pinned to an exact commit, so the base does not need to be stored privately:
it is reproducible from upstream at any time. What is worth keeping is the diff.

This file, together with `patches/`, is enough to rebuild the fork byte for byte.

## Fork base (pinned)

| Repository | Commit | Tag |
|---|---|---|
| `ergoplatform/ergo` | `5528ef569a41ebccbc8658212e6ee3c97d990b96` | `v6.0.5` |

Reference-only, not part of the build tree (the node consumes it as a published
jar, `org.scorexfoundation:sigma-state_2.12:6.0.6`):

| Repository | Commit | Tag |
|---|---|---|
| `ScorexFoundation/sigmastate-interpreter` | `ab0b15ceb9d34f2ccd6e68e3e2a8aa27cd16a042` | `v6.0.6` |

## Rebuild

```sh
git clone --single-branch --branch master https://github.com/ergoplatform/ergo.git modulus-node
cd modulus-node
git remote rename origin upstream
git checkout 5528ef569a41ebccbc8658212e6ee3c97d990b96

# upstream-master is the pristine mirror; every Modulus change lands on main,
# so the full fork diff is always `git diff upstream-master..main`
git branch -f upstream-master
git checkout -b main
git am /path/to/patches/*.patch
```

Verify the base is untouched:

```sh
git rev-parse upstream-master   # 5528ef569a41ebccbc8658212e6ee3c97d990b96
git diff upstream-master..main  # exactly the Modulus surgery, nothing else
```

## Build environment

See `docs/baseline.md` for the exact JDK, sbt, Scala and sigma-state versions,
the host, and the verified baseline build and test results.
