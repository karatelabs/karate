# karate-js performance: what is left

> What to investigate and measure next, how to measure it, and what not to try again.
> Running the harness: [PROFILING.md](./PROFILING.md). Engine architecture:
> [JS_ENGINE.md](./JS_ENGINE.md).

## Where it stands

`rhino-best` is Rhino in interpreted mode with a sealed shared root scope, the strongest
configuration an embedder can use. **karate ÷ rhino-best, above 1 means karate is slower**
(fresh `Engine` per eval, one `c7g.4xlarge`, JDK 24, 4 pairs, engine commit `590539fd8`,
August 2026):

| arithmetic | strings | objects | functions | mixed | five-row geomean | large-1k (guard) |
|---:|---:|---:|---:|---:|---:|---:|
| 0.98 | 1.11 | 0.94 | 1.07 | **1.46** | **1.10** | 1.10 |

The geomean was 1.52 before this work. What closed it: slot frames for functions and for
`let`/`const` confined to top-level blocks and loops, scope exit that touches only its own
level, one argument array per call, and dense-array writes that skip index strings.

**These figures predate many engine changes** (generators, TDZ, `var` hoisting, parser fixes)
and a Rhino bump from 1.9.1 to 1.9.2. Re-measure before quoting them or judging a change
against them.

## To do, in order

### 1. Parsed-JS reuse in karate-core

The largest known lever for real suites: one user's profile put JS parsing at ~13% of CPU samples.
Step expressions, doc strings and `.js` helpers are lexed and parsed again on each execution.

**Known:**

- **Config is already done, and is the pattern to follow.** `Suite.ConfigScript` parses each config
  file once per suite, and every scenario evaluates the shared AST.
- A throwaway process-wide AST cache cut sampled allocation on `call-accumulation
  --iterations 2000` from **8.04 GB to 5.33 GB**. That is the ceiling for that workload, which
  has no HTTP.
- Under Gatling it is not worth building: Karate's whole per-iteration overhead is ~1.4% at
  50 ms server latency.
- The engine seam exists: `Engine.parse(String)` and `Engine.eval(Node)`.
- A `Node` tree is designed to be shared across engines. `slot` and `meta` are derived from
  the source and race benignly (see the comments in `Node`); frames are per eval.
  `ProgramFrameTest` pins sharing across engines and concurrent first analysis, for programs.

**To measure first,** against current main: how often sources repeat (the hit rate), then CPU and
wall-clock, which nobody has. A/B a suite-scoped prototype under `/usr/bin/time` on
`call-accumulation` and `feature-spread`, two sizes each, plus a suite with realistic HTTP. The
`js-*` rows cannot show this gain, because every source in them is unique.

**To settle in a design:**

- *Where the AST lives.* A cache keyed on source text needs a scope and a bound, because
  `karate serve`, MCP and the IDE plugin outlive any suite and generated text would grow it
  forever. Scoping it to the `Suite` avoids that. A field on `Step` needs no key, but pays only
  if `Step` objects are reused, and today a call re-parses the callee, an outline row copies
  its steps, and karate-gatling re-parses per execution.
- *Identity.* The key must include the `leadingFunctionExpression` flag. `Engine.parse(String)`
  takes neither that flag nor a `Resource`. The same text can occur in two files, and an error
  must still name the right one.
- *Eval paths a `Node` bypasses.* `eval(Node)` has no `XmlRead` callback, which `match` on XML
  needs, and `Engine.parse` does not turn a parser stack overflow into a JS error as
  `eval(String)` does. Preserve both, or leave them out of the first version.
- *Placeholders.* `Scenario.replace()` rewrites step text, so a copied step must not inherit
  its template's AST.
- *Sharing tests for functions.* Concurrent calls around the deferred second-call analysis are
  not pinned, and a shared AST makes them ordinary.

### 2. Refresh the Rhino comparison, then profile the mixed row

**Blocked on a version mismatch:** the `rhino` profile in `karate-profiling/pom.xml` is at 1.9.2,
but `RhinoBest.PINNED_VERSION` is 1.9.1, so the Rhino arm refuses to start. Align them first.

Then run the head-to-head on current main ([commands](#measuring-a-change)). Mixed was the only row
well behind. Profile its CPU afresh before choosing a fix: the last profile predates top-level slot
frames.

### 3. Candidates, each needing a fresh profile to justify it

| Candidate | What it would fix | Watch for |
|---|---|---|
| **String ropes**: a lazily flattened `CharSequence` from `Terms.add` | `s += x` in a loop is O(n²); it was half the strings row's allocation | Every `instanceof String` site needs an explicit accept-or-flatten decision, as do `JsArray`'s `List` views and the Java boundary |
| **Call-frame diet**: no `ScopeEntry` object per level, closures capturing per-variable cells | Allocation per call, and closures retaining more than they use | A closure that captures `let`/`const` builds a snapshot map per function object today |
| **Tokens as direct children**, without a wrapper `Node` | Wrappers were ~46% of all Nodes on the mixed row | Touches the whole interpreter, not just the parser |
| **Per-callsite built-in method cache** | Every call looks the method up through the prototype chain | Last seen below the top CPU lines. Receiver class alone is an unsound key: check own property, standard prototype and overlay purity too, and cache only `JsBuiltinMethod` |

### 4. Slot-frame test gaps

Worth closing when next touching the analyzer or the fast paths. `SlotFrameTest` does not cover
concurrent calls around the second-call transition, strict-mode writes, implicit globals and
`delete` against slotted names, `for-in`/`for-of` with destructuring targets, or async functions
touching slotted locals across `await`.

## Constraints and dead ends

- **Do not grow `Node`.** Eight bytes per node showed up on the benchmark rows. `Node.meta` is
  not a free slot either: it holds a `SlotTable` or marker on function and program nodes, and a
  `LexicalScope` on `BLOCK`, `FOR_STMT` and `SWITCH_STMT`.
- **Top-level declarations stay in the name-keyed store.** That store is the `Engine.bindings`
  contract with the host. Only names confined to a nested block or loop get slots.
- **A fast path needs the full guard.** For dense arrays: exact class, standard prototype, no
  own descriptors, no numeric prototype pollution, and for writes a writable length and an
  extensible receiver. Anything else takes the spec path.
- **No second execution engine (linear bytecode with an unboxed stack).** It was to be
  considered only if a large dispatch-and-boxing gap remained. At 1.10 it does not.
- **No allocate-on-commit in `BaseParser.enter`.** Counted: `exit(false)` fired once per parse,
  always on an empty node. There is nothing to save.
- **No tuning of when slot analysis runs.** Analyzing loop-carrying functions eagerly costs
  large-1k ~5% and is accepted. Deferring all of them recovers that but costs mixed +16%;
  raising the second-call threshold to 16 gains nothing and costs functions +4%. The loops that
  should and should not be deferred look the same statically. Only switching mid-call, at the
  K-th iteration, could win both, and that needs a real workload to justify it.
- **The ~4% slot frames cost arithmetic is accepted.** It remains with the flag off, and none
  of three suspected causes recovered it.

## Measuring a change

Profile locally to decide *what* to fix. Use EC2 to decide *whether it worked*: laptop noise
swamps effects of 1–4%.

**1. Attribute, locally with JFR on.** Read *Hot methods*, and only the *total* of
*Allocation by site* ([why](./PROFILING.md#7-caveats)). Confirm afterwards that the hot line
shrank, not just the clock.

```bash
cd karate-profiling
jar=$(etc/js-arm.sh HEAD)
etc/run.sh js-mixed --js-jar "$jar" --run-tag prof:p1:a
etc/run.sh js-mixed --engine rhino-best --run-tag prof:p1:b
```

**2. Screen, locally with `--no-jfr`.** Two pairs on the affected rows, plus `js-large-1k` and a
row the change should not move. Raise `--iterations` (`js-large-1k` 400000, `js-functions`
450000) so each run passes the 20 s minimum `compare` checks for. This never accepts a change.

**3. Check correctness.** karate-js unit tests, zero regressions on the `test/language/**`
slice of test262, the karate-core tests, and `EngineBenchmark profile` within ±10% of the
[reference](./JS_ENGINE.md#performance-benchmarks). Keep refactors and performance changes in
separate commits.

**4. Accept, on EC2**, once per batch of changes
([setup](./PROFILING_EC2.md#46-the-karate-js-ab-matrix-one-host-no-mock)):

```bash
# qualify the host: same jar on both arms, sd should be about 1% or less
etc/ec2/js-matrix.sh --jar-a "$base" --jar-b "$base" --pairs 4 --rows js-arithmetic --label qual
# did it work?
etc/ec2/js-matrix.sh --jar-a "$base" --jar-b "$cand" --pairs 4 --label my-ab
# where does that leave us against Rhino? functions and mixed need longer runs
etc/ec2/js-matrix.sh --jar-a "$cand" --engine-b rhino-best --pairs 4 \
    --rows js-arithmetic,js-strings,js-objects,js-large-1k --label my-h2h
etc/ec2/js-matrix.sh --jar-a "$cand" --engine-b rhino-best --pairs 4 \
    --rows js-functions,js-mixed --iterations 450000 --label my-h2h-long
```

Hosts differ: some could not resolve the arithmetic row better than ±4%. On a noisy host, go
ahead only if the expected effect is many times the noise, and quote the noise beside the result.

**5. Replace the table at the top** when the numbers move. Do not append to it.

### Rules for the Rhino comparison

- **Each timed iteration** enters a `Context`, makes a fresh scope off the sealed root, parses
  and evaluates a unique source, and checks the result. No script cache on either arm.
- **Compare only arms measured together** on the same host and session. Ratios composed from
  separate tables once overstated the functions gap (1.8 against a measured 1.35).
- **Before quoting a ratio,** run a null control for *each* engine (`--engine-a rhino-best
  --engine-b rhino-best` for Rhino), and check that changing `--warmup` moves the ratio by no more
  than that noise.
- **Never mix hardware classes.** These figures are Graviton. The community scoreboard,
  [karate-js-benchmark](https://github.com/ptrthomas/karate-js-benchmark), is x64.
- **Use 8 or more vCPUs.** On 4, JIT compiler threads compete with the measured thread and
  single rows swung 2–4× between runs.
