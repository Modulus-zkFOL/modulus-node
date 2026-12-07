# Phase 0 baseline: unmodified Ergo

Purpose: establish a reproducible, verified build of mainline Ergo before any
surgery, so that every later deviation has a known-good reference point.

Evidence labels: `[E]` executed in this environment, `[S]` read directly from
source at the pinned commits, `[A]` argued or inferred.

## 1. Pinned upstream commits

| Repository | Role | Commit | Tag at commit | Commit date | Default branch |
|---|---|---|---|---|---|
| `ergoplatform/ergo` | fork base, the node | `5528ef569a41ebccbc8658212e6ee3c97d990b96` | `v6.0.5` | 2026-08-31 20:54:31 +0300 | `master` |
| `ScorexFoundation/sigmastate-interpreter` | script engine source of record | `ab0b15ceb9d34f2ccd6e68e3e2a8aa27cd16a042` | `v6.0.6` | 2026-08-21 15:27:11 +0300 | `master` |

Clone commands used (both public, cloned 2026-09-12) `[E]`:

```
git clone --single-branch --branch master https://github.com/ergoplatform/ergo.git
git clone --filter=blob:none https://github.com/ScorexFoundation/sigmastate-interpreter.git
```

### Notes on the chosen base `[S]`

- `git describe --tags` on the Ergo clone returns exactly `v6.0.5`, and
  `git tag --points-at HEAD` returns `v6.0.5`. Master HEAD *is* a release tag,
  not a point between releases.
- Newer tags exist in the Ergo repository (`v6.1.5`, `v6.5.0-RC3`) but they are
  **not** ancestors of `master`. `v6.1.5` is reachable only from `origin/v5.1.0`
  and `v6.5.0-RC3` only from `origin/weak-blocks`. `origin/HEAD` points at
  `origin/master`, and there is no `origin/develop`. Master at `v6.0.5` is
  therefore the correct stable fork base.
- The sigmastate clone's `master` HEAD is identical to its `v6.0.6` tag
  (`git rev-list -n1 v6.0.6` == `HEAD`). Ergo's `build.sbt` sets
  `val sigmaStateVersion = "6.0.6"`, so the cloned sigmastate source corresponds
  exactly to the binary artifact the node resolves. Reading that source is a
  sound proxy for reading what the node actually executes.

### How sigmastate enters the node `[S]`

`ergoplatform/ergo` does **not** vendor any sigmastate source. Confirmed by:

- no directory named `sigmastate` anywhere outside `.git`;
- no file under `src/`, `ergo-core/`, `ergo-wallet/`, `avldb/` declaring
  `package sigmastate` or `package sigma`.

It is consumed purely as a library dependency, declared in `build.sbt` as:

```scala
val sigmaStateVersion = "6.0.6"
val effectiveSigmaStateVersion = Option(System.getenv().get("SIGMASTATE_VERSION")).getOrElse(sigmaStateVersion)
val effectiveSigma = "org.scorexfoundation" %% "sigma-state" % effectiveSigmaStateVersion
```

and resolved at build time to
`/root/.cache/coursier/v1/https/repo1.maven.org/maven2/org/scorexfoundation/sigma-state_2.12/6.0.6/sigma-state_2.12-6.0.6.jar` `[E]`.
The `SIGMASTATE_VERSION` environment variable overrides the pin, which is a
ready-made hook for pointing the fork at a modified engine build later.

Coupling surface: 79 of the 337 Scala/Java files under the four `src/main` trees
import `sigma`, `sigmastate`, or `org.ergoplatform.sigma` `[E]`. Module sizes:

| Tree | Files | Lines |
|---|---|---|
| `src/main` (node) | 180 | 25887 |
| `ergo-core/src/main` | 109 | 8436 |
| `ergo-wallet/src/main` | 33 | 2572 |
| `avldb/src/main` | 15 | 1591 |

## 2. Toolchain

Versions required by the repository `[S]`:

- `project/build.properties`: `sbt.version=1.11.1`
- `build.sbt`: `scalaVersion := scala212` where `scala212 = "2.12.20"`;
  cross versions `2.11.12`, `2.12.20`, `2.13.18`
- `.github/workflows/ci.yml`: every job runs `java: [adopt@1.8]`, i.e. JDK 8.
  Node tests run on Scala `2.12.20` only; wallet and core tests run on all three.
- `build.sbt` compiles with `-release 8` / `--release 8` for non-2.11 builds, so
  the bytecode target is Java 8 regardless of the JDK running sbt.

Versions actually installed and used for this baseline `[E]`:

| Component | Version |
|---|---|
| JDK | OpenJDK 1.8.0_502 (`1.8.0_502-8u502-ga~us1-0ubuntu1~24.04-b07`), 64-Bit Server VM 25.502-b07 |
| `JAVA_HOME` | `/usr/lib/jvm/java-8-openjdk-amd64` |
| sbt | 1.11.1 (launcher tarball `sbt-1.11.1.tgz` from the sbt GitHub release, unpacked at `/opt/tools/sbt`) |
| Scala | 2.12.20 (selected explicitly with `++2.12.20`) |
| `sigma-state` | `org.scorexfoundation:sigma-state_2.12:6.0.6` |
| git | 2.43.0 |

JDK 8 was chosen over the preinstalled JDK 21 to match CI exactly. This removes
a whole class of "works here, fails in CI" ambiguity from the baseline.

Reproducible environment file (`env8.sh`):

```sh
export JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64
export PATH="$JAVA_HOME/bin:/opt/tools/sbt/bin:$PATH"
export SBT_OPTS="-Xmx4G -Xss64m -XX:MaxMetaspaceSize=1G"
```

That is the file as it stood for this baseline, and it has since been changed.
JDK 8 is absent from some later images, and `export` of a path that does not
exist succeeds, so this version left `JAVA_HOME` pointing at nothing and sbt
off `PATH` without saying anything. `env8.sh` now takes the first JDK present
of 8, 11, 17 and 21, prepends an sbt directory only when it exists, and prints
which it picked. The target is unchanged: `build.sbt` sets `-release 8`, so the
class files are Java 8 whichever JDK builds them.

## 3. Host

| Property | Value |
|---|---|
| OS | Ubuntu 24.04.4 LTS (noble) |
| Kernel | 6.18.44-fc-v24 |
| CPU | Intel(R) Xeon(R) Processor @ 2.80GHz, 4 logical cores |
| RAM | 16461028 kB (about 15.7 GiB) |
| Container | ephemeral remote execution container, 30 GiB writable disk free at start |

All timings below are from this host and carry no meaning as performance claims.

## 4. Build result `[E]`

```
cd modulus-node && . env8.sh
sbt -batch -Denv=test "++2.12.20" "ergoCore/compile" "ergoWallet/compile" "avldb/compile" "compile"
```

Result: **success**, exit code 0. Zero errors, 84 warnings. Full log:
`docs/baseline-logs/00-compile.txt`.

The warnings are all pre-existing upstream noise, dominated by
`@nowarn annotation does not suppress any warnings` (a Scala 2.12.20 artefact of
`@nowarn` annotations written for a different compiler version) plus deprecation
notices. None were introduced by anything done here, because nothing was changed.

## 5. Test results `[E]`

```
sbt -batch -Denv=test "++2.12.20" "avldb/test" "ergoWallet/test" "ergoCore/test" "test"
```

Result: **all green**, sbt exit code 0. Full log: `docs/baseline-logs/01-test-summary.txt` (full run gzipped alongside as `01-test-full.log.gz`).

| Module | sbt task | Suites | Tests run | Succeeded | Failed | Ignored | Wall time |
|---|---|---|---|---|---|---|---|
| avldb | `avldb/test` | 6 | 19 | 19 | 0 | 0 | 48 s |
| ergo-wallet | `ergoWallet/test` | 14 | 57 | 57 | 0 | 0 | 8 s |
| ergo-core | `ergoCore/test` | 20 | 108 | 108 | 0 | 2 | 14 s |
| ergo (node) | `test` | 87 | 803 | 803 | 0 | 2 | 667 s (11 m 07 s) |
| **total** | | **127** | **987** | **987** | **0** | **4** | |

Zero `[error]` lines across the whole run. Zero aborted suites.

The node run covers both areas the brief calls out explicitly. Transaction
validation: `ErgoTransactionSpec`, `ErgoNodeTransactionSpec`,
`BlockTransactionsSpec`, `ExpirationSpecification`, `ScriptsSpec`,
`ErgoMemPoolSpec`, `OrderedTxPoolSpec`. State: `UtxoStateSpecification`,
`DigestStateSpecification`, `ErgoStateSpecification`, `ErgoStateContextSpec`,
`SnapshotsDbSpecification`, `UtxoSetSnapshotProcessorSpecification`, plus the
`scorex.testkit` state and mempool property suites.

### The 4 ignored tests

Ignored upstream, not skipped here. Recorded because two of them sit close to
the surgery area and should be re-checked once the verifier lands:

| Test | Suite context |
|---|---|
| `reemission rules test vectors` | ergo-core, reemission |
| `verify should be failed if there are more proof bytes that needed` | ergo-core, proof deserialization |
| `NodeViewSynchronizer: Message: SyncInfoSpec` | node, appears twice (once per state type) |

The second one is directly relevant: it is an upstream-disabled assertion about
trailing bytes in a spending proof. Modulus will be putting zkFOL proof bytes in
that slot, so whatever laxity that ignored test documents is inherited laxity.
Flagged for Phase 1.

## 6. Suites deliberately not run

| Suite | sbt task | Why skipped |
|---|---|---|
| Integration tests (10 specs under `src/it`) | `it:test` | Requires Docker. `/usr/bin/docker` exists in this container but the daemon is not reachable (`docker info` fails) `[E]`. |
| Bootstrapping / mainnet sync tests | `it2:test` | Same Docker requirement, and they sync against Ergo mainnet, which is irrelevant to a fresh-genesis Modulus devnet. |
| Benchmarks | n/a | Excluded by the build itself: `Test / testOptions := Seq(Tests.Filter(s => !s.endsWith("Bench")))` `[S]`. |
| avldb benchmarks | `avldb_benchmarks/test` | ScalaMeter/JMH benchmarks, not correctness tests. |

The integration specs are: `DeepRollBackSpec`, `ForkResolutionSpec`,
`KnownNodesSpec`, `LongChainSyncSpec`, `NodeRecoverySpec`,
`PrunedDigestNodeSync2Spec`, `PrunedDigestNodeSyncSpec`,
`StateRecoveryDigestNodeSpec`, `UtxoStateNodesSyncSpec`, `WalletSpec`.

This matters for Phase 3: the multi-node devnet requirement will need either a
Docker-capable host or a non-Docker harness driving several node processes
directly. Noted now rather than discovered later.

## 7. Anything that failed

Nothing in the build or the test run. Two environment-level failures worth
recording, neither affecting the baseline:

1. `apt-get install openjdk-8-jdk-headless` failed the first time with `404 Not
   Found` on the mirror. `apt-get update` then a retry succeeded (8u502 rather
   than the stale 8u482 the old index listed) `[E]`.
2. Creating the fork repository under the originally requested organisation
   failed: `POST https://api.github.com/orgs/Axion-Industrial/repos: 403
   Resource not accessible by integration` `[E]`. Separately, `add_repo` refused
   `axion-industrial/modulus-node` with `cross-tier adds are not supported in
   v1` because this session is pinned to the `modulus-zkfol` owner `[E]`. The
   fork therefore lives at `Modulus-zkFOL/modulus-node`.

## 8. Licences

Verbatim copies are stored in `docs/licenses/`.

| Repository | Licence | File | sha256 |
|---|---|---|---|
| `ergoplatform/ergo` | CC0 1.0 Universal (public domain dedication) | `docs/licenses/ergo-LICENSE.txt` | `a2010f343487d3f7618affe54f789f5487602331c0a8d03f49e9a7c547cf0499` |
| `ScorexFoundation/sigmastate-interpreter` | MIT, Copyright (c) 2017 ScorexFoundation | `docs/licenses/sigmastate-interpreter-LICENSE.txt` | `2fe0f0978775a0e59a0722c7c68cfbf9fae99cf9178132255ff05f1d92cec82d` |

Ergo's `build.sbt` also declares the licence in metadata, consistent with the
file: `licenses := Seq("CC0" -> url("https://creativecommons.org/publicdomain/zero/1.0/legalcode"))` `[S]`.

Practical consequence for a private fork: CC0 imposes no obligations at all, and
MIT requires only that the copyright notice and permission text be preserved in
copies or substantial portions. Since sigmastate enters the build as an unmodified
published jar rather than as source, the MIT notice obligation is satisfied by
keeping the copy in `docs/licenses/`. Note CC0 clause 4(a): no trademark or patent
rights are waived, so the Ergo name and marks are not licensed by it.

## 9. Reproducing this baseline

```sh
# 1. toolchain
apt-get update && apt-get install -y openjdk-8-jdk-headless
curl -sSL -o sbt.tgz https://github.com/sbt/sbt/releases/download/v1.11.1/sbt-1.11.1.tgz
mkdir -p /opt/tools && tar xzf sbt.tgz -C /opt/tools

# 2. sources at the pinned commits
git clone --single-branch --branch master https://github.com/ergoplatform/ergo.git
git -C ergo checkout 5528ef569a41ebccbc8658212e6ee3c97d990b96

# 3. environment
export JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64
export PATH="$JAVA_HOME/bin:/opt/tools/sbt/bin:$PATH"
export SBT_OPTS="-Xmx4G -Xss64m -XX:MaxMetaspaceSize=1G"

# 4. build and test
cd ergo
sbt -batch -Denv=test "++2.12.20" "ergoCore/compile" "ergoWallet/compile" "avldb/compile" "compile"
sbt -batch -Denv=test "++2.12.20" "avldb/test" "ergoWallet/test" "ergoCore/test" "test"
```

Expected: both commands exit 0; the second reports 987 tests succeeded, 0 failed.
