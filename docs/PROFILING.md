# Profiling Karate

> How to profile karate-core, the mock server, karate-gatling and the JS engine with the
> `karate-profiling` module, what has been established, and what is still open.
>
> **The harness reports; it never asserts.** There is no CI job, baseline file or pass/fail gate.
> An OOM is a legitimate outcome, and for some workloads the expected one.

| To | Go to |
|---|---|
| Run something | [§1](#1-quick-start), [§2](#2-workload-catalogue) |
| Read the result | [§3](#3-reading-digestmd), [§4](#4-symptom--recipe), [§7](#7-caveats) |
| See what is established about karate-gatling | [§0](#0-what-is-established) |
| Pick up open work | [§9](#9-open-work-and-settled-questions) |
| Work on JS engine performance | [JS_PERF.md](./JS_PERF.md) |
| Use the EC2 bench | [PROFILING_EC2.md](./PROFILING_EC2.md) |

Source comments cite these sections by number, so keep the numbering.

---

## 0. What is established

**karate-gatling is sufficient for enterprise continuous performance testing.** A team reusing
functional features as load tests, against an API at realistic latency, measures what a
hand-written Gatling simulation would measure. The price is injector CPU.

Measured on two `c7g.4xlarge` hosts (Graviton3), build `745a408`, JDK 24, August 2026. Unless a
row says otherwise: 50 ms injected latency, 8 virtual users, `pooledConnections()` on, no failed
requests.

| # | Claim | Figure | Qualifier that must travel with it |
|---|---|---|---|
| C1 | Throughput parity at realistic latency | **+1.46 ms per two-request iteration, a 1.4% deficit** (TLS, 10 pairs, sd 0.09) | 34-byte body, closed loop, injector far below saturation |
| C2 | TLS costs nothing extra once pooled | TLS − plaintext = −0.016 ms, SE 0.038 | Pooled only. A TLS *connection* costs ~2.7 ms |
| C3 | The comparison is fair | Raising Gatling's checks: +1.49 ms. Lowering Karate's: +1.43 ms. Both 1.4% | The cost is per execution, not per assertion |
| C4 | Payload scaling is sub-linear | 1 KB: 1.5%. 64 KB: 2.3%. ~9 µs/KB like for like | Plaintext. Both arms parse the body, so never describe this as "reads the bytes vs skips them" |
| C5 | No leak in karate-gatling | Live set −2.3 MB, descriptors flat, over 1 h and 1.36 M iterations | Pooled, 10 ms tier |
| C6 | Reported latencies are the server's | Percentiles match the injected latency | Karate's own work falls between `PerfEvent` brackets, so it can never reach a percentile |
| C7 | Capacity costs ~2× CPU | 1.57× CPU per iteration at 8 users, 1.94× at 32 | Invisible below saturation. At an injector's ceiling it means about half the virtual users per host |
| C8 | A Runner suite parses each authored JS source once | CPU **−20.8%** `call-accumulation`, **−14.1%** `feature-spread` (10,000 scenarios, 4 pairs, sd 2.6 and 2.5); sampled allocation −54% and −28% | One host, no HTTP, December 2026, build `27545288f` against `6d3727a67`. Runner only: Gatling builds a Suite per execution and gains nothing. At 2000 scenarios `feature-spread` does not resolve |

**To quote it:** *within ~1.5% of vanilla Gatling's throughput at 50 ms server latency and payloads
up to ~1 KB (2.3% at 64 KB); latencies reported are the server's; no leak under sustained load;
budget ~2× injector CPU.*

The Runner was soaked too: 350,000 scenarios in four consecutive suites, with reports on, TLS and a
client per scenario, left no retained memory or descriptors ([§9](#settled-do-not-re-run)).

**Not established:**

- Anything against a real public endpoint at a real round-trip time.
- Overload or open-loop behaviour. In a closed loop, clients stop offering load when the server
  stalls, so the measured ceiling is optimistic.
- Parity for a *realistic* suite, whose config does work and which calls JS helpers and shared
  features.
- Whether deficit varies with user count. The 8- and 32-user cells also differ in run length.
- Any lane with `logReplay` on, which turns per-step log capture back on.

---

## 1. Quick start

```bash
cd karate-profiling

etc/run.sh --list                            # what can I run?
etc/run.sh harness-smoke --iterations 50000  # is the harness alive?
etc/run.sh call-accumulation                 # a memory workload

# the Gatling lane: always in pairs, always with injected latency
etc/run.sh gatling-http-plain  --iterations 4000 --threads 8 --mock-latency 10ms
etc/run.sh gatling-http-karate --iterations 4000 --threads 8 --mock-latency 10ms
etc/run.sh compare target/profiling/gatling-http-*
```

`run.sh` runs Maven offline so that no download lands inside a measurement. Build the project
once online first.

Each run writes its own directory, never overwritten:

```
karate-profiling/target/profiling/<workload>-<yyyy-MM-dd-HHmmss>/
    digest.md          ← READ THIS FIRST
    run.jfr            ← drill in with the recipes in §5
    jfr-repo/          ← live recording chunks, for recovery if run.jfr is unusable
    stdout.log         ← the child JVM's output
    run-meta.txt       ← command line, build commit, child JDK, OS, workload config
    heapdump.hprof     ← only if the child ran out of memory
```

The process you start measures nothing. It forks a workload JVM (with JFR) and, when needed, a
separate mock JVM, so client and server costs never blend in one recording.

### Disk hygiene

**Nothing is pruned automatically, and a sweep will fill a disk.** Memory workloads write about
1 GB of reports per run, recordings reach 512 MB, and a heap dump is about the size of `--xmx`. Keep the
digest and delete the rest:

```bash
# after recording a result
find karate-profiling/target/profiling \( -name run.jfr -o -name heapdump.hprof \) -delete
rm -rf karate-profiling/target/profiling/*/jfr-repo

# before a sweep (a 3x3 sweep wants ~10 GB free)
rm -rf karate-profiling/target/profiling karate-profiling/target/karate-reports*

# scratch features left behind by runs that were killed
rm -rf "${TMPDIR:-/tmp}"/karate-feature-spread-* "${TMPDIR:-/tmp}"/karate-report-cost-* \
  "${TMPDIR:-/tmp}"/karate-suite-soak-*
```

A new workload that builds its own `Runner` must turn off `backupOutputDir` (see
`ReportMode.applyTo`), or every run's reports are kept.

### Flags

| Flag | Default | Notes |
|---|---|---|
| `--threads N` | per workload | Concurrency. Virtual users for `gatling-*` |
| `--iterations N` | per workload | Total, split across users for `gatling-*`. Excludes `--duration` |
| `--duration 10m` | per workload | Run for a time window instead |
| `--xmx 768m` | per workload | Child heap. **The most important knob**: a leak that fails at 768m may never show at 4g |
| `--gc g1\|zgc` | `g1` | On JDK 21 and 22 this must expand to `-XX:+UseZGC -XX:+ZGenerational` to be generational; from 23 it is by default |
| `--warmup Ns` | per workload | Excluded from the recording. Workloads that drive their own concurrency have none |
| `--timeout` | duration + warmup + 5m, or **1 hour** if iteration-bounded | On expiry the recording and threads are dumped and the child killed. **Set it for any long iteration-bounded run** |
| `--record workload\|mock` | `workload` | Which JVM gets the recording |
| `--mock feature\|latency` | `feature` | `feature` is a Karate mock, something to profile. `latency` is `LatencyMock`, a measuring instrument (§10) |
| `--mock-latency 10ms` | none | Injected server latency; implies `--mock latency`. **Without it a parity comparison means nothing** |
| `--mock-url URL` | none | Use a `LatencyMock` running elsewhere, started with `--bind 0.0.0.0 --standalone --latency 10ms`. Excludes `--record mock` |
| `--body-size N` | none | JSON body size for `gatling-body-*` |
| `--soak` | off | **Required for multi-hour runs** ([soak mode](#soak-mode)). Drops *Allocation by site* and *Hot methods* |
| `--gc-roots` | off | *Retained objects* shows what holds an object, not only what allocated it. Costs a full reference walk per sample |
| `--js-jar PATH` | none | Swap the karate-js jar in the child, for a `js-*` A/B. Build it with `etc/js-arm.sh <git-ref>` |
| `--engine NAME` | `karate` | `rhino-best` runs the `js-*` rows on tuned Rhino. Excludes `--js-jar` |
| `--run-tag TEXT` | none | `<matrix>:p<N>:<a\|b>`. How `compare` pairs `js-*` runs |
| `--no-jfr` | off | For elapsed-time A/B. Recording cost follows allocation rate, so it does not cancel between two builds. Excludes `--soak`, `--gc-roots`, `--record mock` |

A bare `-Dkey=value` passes through to the child and is recorded in the digest.

---

## 2. Workload catalogue

`etc/run.sh --list` prints this from the code. (`describe()` strings must describe behaviour, not
cite issue numbers; see [CLAUDE.md](../CLAUDE.md).)

### Memory

| Workload | Shape | Healthy result |
|---|---|---|
| `call-accumulation` | One feature, an N-row outline, 60 `karate.call()`s per scenario | Reports off: peak heap flat as N rises |
| `feature-spread` | The same work over many features | Flat or gently rising, reports on or off |
| `scope-capture-bound` / `-unbound` | 13 calls whose results are kept / set to null | The two match. If they diverge, a call is returning its caller's scope again |
| `suite-soak` | Many small features with config work, a shared call, a JS helper and TLS HTTP | Floor after each suite is flat |

**Run `call-accumulation` and `feature-spread` as a pair, at several sizes.** They are the two
extremes of the same work: the first is the worst case for anything released per feature, and says
nothing about an ordinary suite. Both own their suite, so `--iterations` is the scenario count.

Options:

- `-Dkarate.profiling.reports=off|html|all`, or a subset of `html,jsonl,junit,cucumber`. `html` is
  what users get by default.
- `-Dkarate.profiling.reportCost=true` times each report operation.
- `-Dprofiling.spread.scenarios=N` and `-Dprofiling.spread.calls=N` shape `feature-spread`.

**`suite-soak`** takes total scenarios, refuses `--duration`, and needs an explicit `--timeout`.
Rehearse to size it:

```bash
etc/run.sh suite-soak --iterations 2000 --threads 4 --soak --xmx 4g --timeout 30m \
    --mock-url https://<mock>:8443 -Dkarate.profiling.reports=all \
    -Dkarate.profiling.liveSetSeconds=20
```

- `-Dprofiling.soak.suites=N` runs consecutive suites in one JVM, the shape of `karate serve` and
  the IDE plugin. Nothing should survive a suite, so a leak shows as a floor that steps up.
- `--iterations` must divide exactly by suites × scenarios per feature
  (`-Dprofiling.soak.scenarios`, default 10).
- `-Dprofiling.soak.allowedFailures=N` (default 0) is how many failed scenarios it tolerates.
- Read `distinctPeerPorts` as an order of magnitude here. Ports are recycled over a long run, so
  thousands means a client per scenario, and a number near the thread count means unexpected
  pooling.

### Gatling parity

Each workload exists to be compared with its pair, on the same machine, back to back.

| Family | Workloads | Question |
|---|---|---|
| null | `gatling-null-{plain,karate}` | What does one `karateFeature()` cost with no HTTP? |
| http | `gatling-http-{plain,karate}`, plus `-fat` and `-lean` controls | Karate user against a native Gatling user, POST + GET |
| body | `gatling-body-{plain,karate,plain-fat}` | Does the deficit grow with payload? |

`--iterations` is rounded up to a multiple of the user count. `run.sh` enables `-Pgatling` for
these.

**What "acceptable overhead" means here:** not a ratio against plain Gatling, but whether the
client distorts the measurement of the system under test. Compare throughput and response times
against the same target *while the injector has headroom*, because two saturated clients also
report identical numbers. At 0 ms latency the same fixed cost looks like a 2.1–2.4× gap, which
describes a system nobody load-tests. Against the feature mock, only allocation is usable.

**Do not "fix" the harness `karate-config.js`.** It reads an absent property on purpose: a missed
read is the expensive shape, and this is its only regression guard.

### karate-js

`js-arithmetic`, `js-strings`, `js-objects`, `js-functions`, `js-mixed` and the `js-large-1k`
guard are the karate-js-benchmark scripts, verbatim. Each iteration is a fresh `Engine`, a unique
source string so that no cache can skip the work, and a check against a value computed in Java, so
an engine cannot win by doing less.

```bash
jar_a=$(etc/js-arm.sh <base-ref>)
jar_b=$(etc/js-arm.sh <candidate-ref>)
etc/run.sh js-functions --no-jfr --js-jar "$jar_a" --run-tag try1:p1:a
etc/run.sh js-functions --no-jfr --js-jar "$jar_b" --run-tag try1:p1:b
etc/run.sh compare target/profiling/js-*
```

- `compare` gives per-row deltas and the geomean of the five small rows. The guard is never in the
  geomean.
- The same jar on both arms is a **null control**: its deltas are the machine's noise.
- To test a feature flag, use one jar on both arms and add `-Dkarate.js.slotFrames=false` (or
  similar) to one.

The measurement protocol, results and open work are in [JS_PERF.md](./JS_PERF.md).

`js-helpers` is a suite workload, not an engine one: an N-row outline whose scenarios read the same
`.js` helpers (`read`, `call read` and `karate.call`) and run the same JS doc strings. Like
`call-accumulation` it owns its suite, so `--iterations` is the scenario count. Run the two together
for a change to how a suite parses or evaluates JS: step text in one, files and doc strings in the
other.

`match-markers` is the same kind of workload for `match`: each scenario checks one order with `#?`
markers in an object, in `match each`, on single fields and on one XML document. Marker JS and the
actual side of a `match` are evaluated apart from step text, so add it to the two above when a change
touches how a match evaluates JS.

### `Probe`: what does a call return?

A one-shot diagnostic that prints the shape of the variables a feature leaves in scope. Use it when
a memory theory depends on how much a call hands back.

```bash
mvn -o -q compile
mvn -o -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:$(cat target/cp.txt)" io.karatelabs.profiling.Probe \
     classpath:workload/probe-forms.feature
```

---

## 3. Reading `digest.md`

Sections are stable, so two digests can be diffed.

| Panel | What it tells you |
|---|---|
| **Suite outcome** | `suite-soak` only. **Read it first**: a failed scenario does not throw, so everything else looks healthy in a run where nothing worked |
| **Run summary** | Exit status, build commit, JDK, JVM flags. Check these match before comparing two runs |
| **CPU headroom** | Cores used by injector and mock. Near the machine's count means you measured the machine. Each has its own window, so compare each with `cpus`, not with each other |
| **Allocation by site** | What is *churning*, not what is retained. Top 25 only, by topmost Karate frame; for callers use `jfr print --stack-depth` |
| **Hot methods** | CPU time. Nearly blind for parallel Runner suites (§7) |
| **Heap-after-GC series** | The floor over time (§4) |
| **GC pauses** | More frequent pauses usually mean allocation pressure, not retention |
| **Live set** | `--soak` only. **The leak panel**: heap after forced full GCs, and open descriptors |
| **Retained objects** | A sparse sample naming the *allocator*, not the holder. It detects a leak but does not locate one |

**Reading the live set:**

- A rising live set is retention. Rising descriptors are leaked sockets, even if the live set is
  flat. A flat, non-zero descriptor count is a healthy pool.
- `closed by the probe's GC` counts sockets that were abandoned and only closed by collection. It
  should be 0.
- With repeated suites, read **floor drift**. Retention climbs within a suite by design and
  collapses at its end, so comparing the first and last probe is meaningless.
- Size a heap from `peak within each suite`. The `suite-N-peak` probe is taken after the suite
  returns, is smaller, and shows only what the `SuiteResult` holds.

**To name what grew,** diff `histogram-suite-N-peak.txt` against `-floor.txt` (written by `--soak`
at each suite boundary), or take two histograms of a live child some minutes apart:

```bash
jcmd -l | grep profiling.Child
jcmd <child-pid> GC.run && jcmd <child-pid> GC.class_histogram > histo-1.txt
```

---

## 4. Symptom → recipe

### Did the run finish?

`digest.md` is written after the child exits.

| `digest.md` | `stdout.log` | Meaning |
|---|---|---|
| present | | Finished |
| absent | growing | Still running |
| absent | idle | Hung, often on an `OutOfMemoryError` swallowed by a worker. `--timeout` handles it; by hand, use `jcmd <pid> Thread.print` and `jcmd <pid> JFR.dump filename=rescue.jfr` |

If `run.jfr` is empty, recover it with `jfr assemble jfr-repo/ rescue.jfr`.

### Did it run out of memory?

Not from the exit code: Karate can swallow a worker's `OutOfMemoryError` and exit 0. Look for
`heapdump.hprof`, then `grep OutOfMemoryError stdout.log`. The digest reports both.

### Churn, leak, or one huge structure?

```
churn                leak                  live mid-copy
 /|/|/|/|/|/|          /|  /|  /|/|          ▁▁▁▁▁▁▁▁█  ← OOM, no warning
▁▁▁▁▁▁▁▁▁▁▁▁         ▁▁▁▂▂▂▃▃▃▄▄▄
constant floor       rising floor          flat floor, then a cliff
```

- **Constant floor: churn.** Nothing leaks. Read *Allocation by site*.
- **Rising floor: maybe retention.** On a soak with a roomy heap the floor rises with nothing
  leaked, because G1 never collects the old generation. Trust the live set from a `--soak` run.
- **Flat, then a cliff: live mid-copy.** One structure being built exceeds the heap. In the heap
  dump, most of the live set hangs off one thread's stack, in a deep recursion. For a virtual
  thread that root appears as a `StackChunk`. Check where objects are *rooted*, not just the class
  histogram.

**Design rule: footprint is fine, a rising floor is not.** A cache bounded by a `Suite`, `Feature`
or `Step` is footprint and needs no eviction. A cache keyed on generated text in a long-lived
process (`karate serve`, MCP, the IDE plugin) is a rising floor.

### "A long scenario runs out of memory"

Run `scope-capture-bound` and `-unbound`. If unbinding fixes it, the driver is the number of bound
collections, not calls. If it is live mid-copy, sizes that halve at each level of the recursion mean
each level contains the next.

### "Reports cost far more memory than the tests"

Suspect a producer/consumer race before retention. **Retention reproduces; a queue does not**, so
two identical runs hundreds of MB apart are measuring a queue.

1. Run with `-Dkarate.profiling.reportCost=true`. Writer-thread load above 1.0 means one thread
   cannot keep up.
2. In *Retained objects*, a race shows rendered strings; retention shows result objects.
3. Enable more formats. If peak heap *falls*, the producer was slowed enough for the writer to
   catch up.

Fix it by doing the work on the producing thread, not by bounding the queue.

### "Karate got slower"

1. Run `call-accumulation` and `feature-spread` (`--iterations 2000`) on the commit and its parent.
   On EC2 use `--iterations 10000` for CPU: 2000 finishes in about 2 s there, which is JIT-bound
   and does not resolve `feature-spread` (sd 5% against a 4% difference).
   Use the `gatling-null` pair for per-execution CPU, and `--duration` with `--soak` for slowing
   over time.
2. Diff the digests: *Allocation by site* first, *Hot methods* second.
3. Ignore wall-clock differences under ~10% on a laptop.

### "Is the mock server fast enough?"

`etc/run.sh gatling-http-plain --record mock` profiles the mock with the cheapest driver. *Hot
methods* is fully trustworthy there.

### "Something is retained but I can't see what"

Diff class histograms (§3), or lower `--xmx` until it fails and open the heap dump in Eclipse MAT.
Provoking the failure is usually faster than reasoning about slow growth.

---

## 5. Raw `jfr` recipes

Output is large, so always reduce it.

```bash
cd target/profiling/<workload>-<timestamp>
jfr summary run.jfr

# allocation by type (--json prints JVM-internal names such as java/util/LinkedHashMap, [B)
jfr print --events jdk.ObjectAllocationSample --json run.jfr \
  | jq -r '.recording.events[].values | "\(.weight) \(.objectClass.name)"' \
  | awk '{a[$2]+=$1} END {for (k in a) printf "%15d  %s\n", a[k], k}' \
  | sort -rn | head -25

# hot Karate frames (see the §7 virtual-thread caveat)
jfr print --events jdk.ExecutionSample run.jfr \
  | grep -o 'io\.karatelabs\.[A-Za-z0-9_.$]*\.[a-zA-Z0-9_]*' \
  | sort | uniq -c | sort -rn | head -25

# heap floor over time
jfr print --events jdk.GCHeapSummary run.jfr \
  | grep -A6 'when = "After GC"' | grep -E 'startTime|heapUsed'

# what survived, and who allocated it
jfr print --events jdk.OldObjectSample run.jfr | head -200

# what threads were waiting on
jfr print --events jdk.ThreadPark,jdk.JavaMonitorEnter run.jfr | head -100
```

No JDK command reads an `.hprof` file; use Eclipse MAT or VisualVM. The harness always sets
`stackdepth=128`, because the default of 64 truncates Karate-through-JS stacks and merges distinct
sites.

---

## 6. Current baseline

Replace these when you take a run you trust, and record machine, build commit and JDK. **Shapes and
ratios travel between machines; absolute numbers do not.** Taken in August 2026 on an Apple Silicon
laptop (10 cores, JDK 24, G1). Parity figures are in §0.

**Peak heap**, `-Xmx3g`, 16 threads, 60 calls per scenario:

| scenarios | `feature-spread` off / html / all | `call-accumulation` off / html / all |
|---:|---|---|
| 500 | 222 / 349 / 372 MB | 230 / 502 / 1121 MB |
| 1000 | 331 / 415 / 242 MB | 253 / 1108 / 1984 MB |
| 2000 | 482 / 618 / 400 MB | 355 / 2079 / 3017 MB |

- Spread over many features, HTML reports cost ~1.3× running the tests. The parsed suite itself still
  takes heap in proportion to its size.
- With reports off, 5000 `call-accumulation` scenarios peak at 233 MB with `-Xmx768m`.
- One feature with thousands of scenarios and reports on is linear. This is a known, accepted limit
  ([§9](#memory-designs-not-built)).
- Peaks with reports on vary between runs. Read the trend, not cell-to-cell differences.

**Gatling cost per execution:**

- One `karateFeature()` with no HTTP costs ~0.45 ms of CPU, against ~0.02 ms for a no-op Gatling
  exec. This predates allocation fixes that cut the workload's sampled allocation by ~30%, so
  re-take it before quoting.
- The `http` pair allocates 190–215 MB plain against 460–560 MB Karate for 4000 requests (sampled).
  Most of it is the HTTP client. What leads the no-HTTP profile is parsing, and that is mostly JS
  rather than Gherkin; the Suite's parsed-JS cache has since cut it from 60% to 32% of
  `call-accumulation` allocation, so re-take the profile before choosing the next target.

---

## 7. Caveats

- **CPU sampling barely sees virtual threads**, and a parallel Runner suite runs every scenario on
  one. *Hot methods* is near useless there, and absence proves nothing. It is trustworthy for the
  mock JVM, the Gatling lane and the `js-*` rows, which run on platform threads.
- **Allocation *attribution* is unreliable on the `js-*` rows.** On a single-threaded tight loop,
  one arbitrary site absorbs 40–55% of the weight, a different one each run. The *total* is stable
  within ~3%. Parallel Runner workloads are fine.
- **Sampling has a cutoff.** A site missing from a top-25 table is below ~1%, not zero.
- **Laptop throughput is shape-only.** Heat, other processes and a mock on the same cores move it.
- **Never compare a G1 digest with a ZGC one**, or two digests with different child JDKs. ZGC
  returning memory to the OS is normal, not a finding.
- **JFR costs a few percent**, more for code that allocates more. Fine for finding a 10× problem;
  use `--no-jfr` for timing.
- **A digest full of class loading and JIT** means the warmup was too short.

---

## 8. Lessons from the memory investigation

An out-of-memory report under parallel execution had three plausible causes. Measurement reversed
the confident reading of the code: the suspected one (nested scope capture) was already fixed, and
the real ones were call results held for the whole suite and an unbounded report-writing queue.
Both are fixed.

- **An unstable number is a race.** Two identical runs 400 MB apart is a diagnosis, not noise.
- **Allocation sites name the allocator, never the holder.** Use `--gc-roots` to find the holder.
- **One workload shape will mislead you.** `call-accumulation` alone scores every per-feature
  strategy at zero.
- **Measure a cost before designing around it.** The queue existed because writing HTML inline
  "would block execution". Writing inline turned out faster.
- **Fixes surface the next cost.** Expect a new top entry after each one, not a shrinking profile.

---

## 9. Open work and settled questions

JS engine work, including reusing parsed JS across steps and the R1 comparison with Rhino, is in
[JS_PERF.md](./JS_PERF.md).

### To measure

Nothing is in progress. Bench costs assume two hosts at ~$1.16/hour.

| | Question | Experiment | How to read it | Bench |
|---|---|---|---|---|
| **E2** | Does parity hold for a realistic suite? | 50 ms, TLS, pooled, 8 users, 10 pairs, ~1 KB body. Karate arm: config functions, auth through `karate.callSingle`, a JS helper per iteration, POST + GET with a closed match. Plain arm: the same requests as a Gatling user would write them | ≤1.5%: §0 holds as worded. 1.5–2.5%: add a qualifier naming the cost. >2.5%: profile before claiming | 35 min, plus two features, a config, two workload classes and a `matrix.sh` flag |
| **E3** | Does the deficit depend on user count or run length? | 8 users × 6400 iterations, TLS, pooled, 5 pairs | ~1.0%: run length. ~1.4%: user count | 19 min |
| **E4** | Where is the injector's ceiling? | TLS at 64 users, then open-loop arrival (`constantUsersPerSec`), re-calibrated open-loop | Turns "budget 2× CPU" into sizing guidance. Also shows whether blocking Gatling's threads matters (below) | 50 min |
| | CPU inside a parallel Runner suite | Custom JFR events (`karate.Step`, `karate.Call`, `karate.HttpRequest`) | `ExecutionSample` is blind there (§7) | none |

**Does Karate block Gatling's async model?** `KarateScalaAction.execute` runs the whole feature on
Gatling's thread, so a waiting feature holds a slot that a native user would yield. The symptom
would be throughput levelling off below the requested users *with clean latencies*. Measure with E4
before designing. If it is real, the cheapest fix is running the feature on a virtual thread through
`PerfHook.submit()`, after checking that httpclient5 parks rather than pins. An async HTTP client
gains nothing while steps are synchronous, and Gatling's own client would make features behave
differently under load than in tests.

### To build

| Item | Note |
|---|---|
| `configure ssl` with pooled connections | A pooled client **silently ignores** a scenario's `configure ssl`, because neither `HttpClientFactory.create()` nor `sharedConnectionManager()` receives the config. Widening that seam is the prerequisite for pooling by default. NTLM can never be pooled: it authenticates the connection |
| Explicit pairing for Gatling runs | `compare` pairs them by timestamp, so two unlabelled matrices can silently merge into one plausible table. Record label, pair and arm in `run-meta.txt`, as `js-*` runs do with `--run-tag` |
| Copy-on-first-change in `processEmbeddedExpressions` | Rebuilds every container even when nothing contains `#(...)`. Watch for: `processInlineEmbedded` must return the original string when nothing changed, the XML branch mutates in place, and `resolveConfigMap` promises a defensive copy |
| Per-iteration residue | `action elapsed − Σ PerfEvent` would measure Karate's overhead directly. For reporting, never for gating; see [GATLING.md §14.12](./GATLING.md) |
| Mock throughput table | Raw Java handler against JS handler against feature mock |
| Mine [#845](https://github.com/karatelabs/karate/issues/845) | A 0.9.x thread on Gatling overhead: which costs still exist in v2, and which ideas were dead ends |

### Memory designs, not built

What still grows is one feature with thousands of scenarios, with reports on. During a run, two
things hold memory: `Suite.features`, parsed up front and kept for the suite's life, and the results,
whose `final` fields point back into that parsed model. **A design that releases only results lowers
what is held after the run, and leaves the parsed model in the peak.**

- **Spill each scenario to disk as it completes.** The only idea that changes the slope for the
  mega-outline. Stopped after review, because:
  - v2 has no code to read results back, and writing it is the largest cost;
  - `toJson()` strips the markers HTML log rendering needs, and it has no
    failure stack traces for JUnit, so the record must carry both;
  - every feature is submitted at once, so "one temp file per running feature" means one per
    feature.

  If revived: bound feature dispatch first, and spill every scenario exactly once, when it becomes
  final (an `afterFeature` hook can still change the last one).
- **JSONL as the source of truth.** Spill per feature, drop the `FeatureResult`, and read back at
  suite end. The write side largely exists (`FEATURE_EXIT` and `JsonLinesEventWriter`). Needs the
  same read-back code and raw-log record, and does nothing for the mega-outline.
- **Immutable `Feature`.** Move the state written during execution (evaluated scenario name,
  selected flag, example data, outline expansion) into a per-execution overlay. This buys safe
  sharing of a parsed feature across runs, not memory: each feature is already parsed only once per
  suite. It is also a correctness fix, since two concurrent runs sharing a `Feature` would overwrite
  each other's selected flag.

### Settled: do not re-run

| Question | Answer | Reopen if |
|---|---|---|
| Parity at 50 ms (C1–C4, C7) | §0 | The client stack, JS engine or parser changes materially. Re-run only the 50 ms TLS cell |
| Do assertions explain the deficit? (C3) | No, the cost is per execution. At 64 KB, ~0.28 ms is Karate comparing bytes that plain Gatling never compares | The match engine is rewritten, or a body ≥256 KB becomes a public claim |
| Is pooling worth it? | Yes, ~24% of Karate's overhead on plaintext, and ~2.7 ms per avoided TLS connection | |
| The 10 ms tier | Retired, because its baseline moved between sessions. Do not quote a 10 ms parity figure | |
| Does a long Runner suite leak? (E1) | **No.** 350,000 scenarios, 4 suites, reports on, TLS, ~700,000 client lifecycles, 0 failures. Floor 12.9 MB after every suite (drift +28.6 KB), descriptors flat, peak ~618 MB in every suite | Report writers, step-log release, or the client or suite lifecycle change. Command: [PROFILING_EC2.md §4.5](./PROFILING_EC2.md#45-soaks) |

The JS engine has changed since these parity cells ran (see
[JS_PERF.md](./JS_PERF.md#where-it-stands)), so the 50 ms TLS cell is due a re-run before
§0 is quoted for a new release.

The soak does not check that reports are intact after step logs are released; `StepLogReleaseTest`
does.

---

## 10. Method: the latency mock and the parity protocol

Against a localhost-speed mock, both clients queue behind the server and report identical numbers
that prove nothing. So `LatencyMock` injects latency and measures itself, and every cell must prove
its own preconditions.

| Class | Role |
|---|---|
| `LatencyMock` | JDK HTTP server on virtual threads, with latency and TLS options. Shares no parser, client or allocator with what it measures |
| `MockStats` | What it served, its own service time, peak in-flight, distinct peer ports |
| `MockCalibrator` | Finds the load at which the mock stops being free |
| `Compare` | Derives the pair table from digests. Never build one by hand |
| `LoadProfile` | Puts the client-side distribution in the digest |

Publishable numbers come from two hosts, through `matrix.sh` ([PROFILING_EC2.md](./PROFILING_EC2.md)):

```bash
etc/ec2/matrix.sh --tier 50ms --pairs 10 --iterations 1600 --users 8 --tls --pooled --label 50ms-tls-8u
```

### Checks a cell must pass

The harness has produced confident, well-formed, wrong output before, so zero failures is not by
itself evidence.

- **Alternate which arm leads**, so drift loads both equally, and **discard a warmup run**: a cold
  mock makes the first arm ~0.5 ms per iteration slower. `matrix.sh` does both.
- **Take throughput from the mock** (`servedPerSecond`). Gatling rounds its duration to whole
  seconds, which hides effects this small.
- **No failed requests.** They drop the slow samples, so percentiles look clean while throughput
  collapses.
- **Connection shape matches the claim.** `distinctPeerPorts` equals users when pooled, and
  iterations for an unpooled Karate arm.
- **Counts reconcile.** Gatling's ok + ko equals the mock's `served`.
- **Headroom.** Injector well under 80% of cores, mock `peakInFlight` equal to users, and service
  p99 far under the injected latency. For small CPU effects use `cpuNanos`; `compare` rounds cores
  to 0.1.
- **Sleep parity.** `Thread.sleep` overshoots by varying amounts. `compare` prints a corrected column
  beside the raw one; quote the raw one, which has been the conservative figure.
- **A gap between runs** of at least 35 s. Leftover TIME_WAIT connections read as "Karate is slower".

Accept a cell on parity (throughput *and* percentiles) and headroom together, never throughput
alone. Do not read a leak into a short cell: warmup drifts +11–19 MB in both arms.

### Calibrate first

Run `calibrate.sh` on any new machine or transport, and choose cells at half the measured knee.

1. `ko` is 0.
2. The repeated baseline matches the first row. The gap is the noise floor.
3. The knee is where `unowned mean` (client wait minus the mock's own time) leaves the baseline. It
   is *not* where throughput stops rising, which a closed loop does anyway.

On the EC2 bench at 50 ms the knee is at 64 users over TLS, and plaintext is still flat there. A
connection costs ~0.2 ms plaintext and ~2.7 ms over TLS. A closed-loop knee does not apply to an
open-loop cell.

### Limits that look like a slow client

| Limit | Default | Why it matters |
|---|---|---|
| `sun.net.httpserver.maxIdleConnections` | 200 | Beyond it the JDK server closes keep-alive connections. `LatencyMock` sets 8192 |
| `somaxconn` | 128 on macOS | The kernel silently clamps the backlog to it |
| Ephemeral ports | ~28k on Linux, held 60 s each | An unpooled arm opens a connection per iteration. The digest compares the run's connection rate with what the host can sustain, and stops deriving a rate once ports are being recycled |

### Soak mode

A normal recording is capped in size and *rolls*: an eight-hour run would describe only its last
~25 minutes. `--soak` records far fewer events, so it covers the whole run, and adds a live-set probe
every 300 s (`-Dkarate.profiling.liveSetSeconds`). Each probe counts open descriptors, forces two
full GCs, and records what survived. It flags JVM options that would make those GCs ineffective.

### Noise: fix the machine, not the pair count

On a laptop, six pairs at 50 ms gave sd 4.83 ms against a ~1.5 ms effect, and would have needed
hundreds more. A quiet dedicated host resolved it with 10 pairs at sd 0.09. **When a sweep is not
converging, suspect the machine before adding pairs.** `compare` prints the pairs needed.

A mock sharing the injector's cores is the one confound a single host cannot argue away, which is
why the bench has two. Measured, it accounts for at most ~0.15 ms per iteration.
