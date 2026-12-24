# Karate v1 to v2 Migration Guide

Karate v2 is a complete ground-up rewrite. For the feature overview see [What's New in v2](https://docs.karatelabs.io/getting-started/whats-new-v2/). This guide focuses on the migration mechanics for v1 users.

V2 includes backward compatibility shims that allow most v1 code to work with minimal changes — for most users the only change required is updating the Maven dependency.

## Quick Start

### Step 1: Update Maven Dependencies

```xml
<!-- v1 -->
<dependency>
    <groupId>io.karatelabs</groupId>
    <artifactId>karate-junit5</artifactId>
    <version>1.5.2</version>
    <scope>test</scope>
</dependency>

<!-- v2 -->
<dependency>
    <groupId>io.karatelabs</groupId>
    <artifactId>karate-junit6</artifactId>
    <version>2.0.4</version>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.junit.jupiter</groupId>
    <artifactId>junit-jupiter</artifactId>
    <version>5.10.1</version>
    <scope>test</scope>
</dependency>
```

> **Note:** Unlike `karate-junit5` which bundled JUnit, `karate-junit6` declares JUnit as a `provided` dependency, giving you control over the JUnit version. You must add `junit-jupiter` explicitly.

> **Reference:** See the [karate-demo migration commit](https://github.com/karatelabs/karate/commit/c8fca97ce) for a complete example of dependency changes.

### Step 2: Update Java Version

Karate v2 requires **Java 21+** for virtual threads support.

```xml
<properties>
    <maven.compiler.source>21</maven.compiler.source>
    <maven.compiler.target>21</maven.compiler.target>
</properties>
```

That's it for most projects. Run your tests and they should work.

---

## V1 Compatibility Shims

The following v1 APIs work without code changes via deprecated shims:

| v1 Class | Status |
|----------|--------|
| `com.intuit.karate.Runner` | Works - delegates to v2 |
| `com.intuit.karate.Results` | Works - wraps v2 SuiteResult |
| `com.intuit.karate.core.MockServer` | Works - delegates to v2 |
| `com.intuit.karate.junit5.Karate` | Works - delegates to v2 |

### Example: Runner API (no changes needed)

```java
// This v1 code works in v2 without modification
import com.intuit.karate.Results;
import com.intuit.karate.Runner;

Results results = Runner.path("classpath:features")
    .tags("~@ignore")
    .parallel(5);
assertTrue(results.getFailCount() == 0, results.getErrorMessages());
```

### Example: MockServer API (no changes needed)

```java
// This v1 code works in v2 without modification
import com.intuit.karate.core.MockServer;

MockServer server = MockServer
    .feature("classpath:mock.feature")
    .arg("key", "value")
    .http(0).build();
```

---

## Native v2 APIs (Recommended)

While the v1 shims work, we recommend migrating to the native v2 APIs to avoid deprecation warnings and take advantage of new features.

### Runner API

```java
// v1 (deprecated shim)
import com.intuit.karate.Results;
import com.intuit.karate.Runner;

Results results = Runner.path("classpath:features")
    .tags("~@ignore")
    .parallel(5);
assertTrue(results.getFailCount() == 0, results.getErrorMessages());

// v2 (native)
import io.karatelabs.core.Runner;
import io.karatelabs.core.SuiteResult;

SuiteResult result = Runner.path("classpath:features")
    .tags("~@ignore")
    .parallel(5);
assertEquals(0, result.getScenarioFailedCount(), String.join("\n", result.getErrors()));
```

**Key differences:**
- `Results` → `SuiteResult`
- `getFailCount()` → `getScenarioFailedCount()`
- `getErrorMessages()` → `getErrors()` (returns `List<String>`)

### MockServer API

```java
// v1 (deprecated shim)
import com.intuit.karate.core.MockServer;

MockServer server = MockServer
    .feature("classpath:mock.feature")
    .arg("key", "value")
    .http(0).build();
int port = server.getPort();

// v2 (native)
import io.karatelabs.core.MockServer;

MockServer server = MockServer
    .feature("classpath:mock.feature")
    .arg(Map.of("key", "value"))
    .pathPrefix("/api")
    .start();
int port = server.getPort();
server.stopAndWait();  // clean shutdown
```

**Key differences:**
- `.http(0).build()` → `.start()` (port 0 is the default for dynamic port)
- `.arg("key", "value")` → `.arg(Map.of("key", "value"))`
- `.pathPrefix("/api")` strips path prefix from incoming requests before matching
- Use `.stopAndWait()` or `.stopAsync()` for cleanup

### JUnit Runner (Karate)

```java
// v1 (deprecated shim)
import com.intuit.karate.junit5.Karate;

class SampleTest {
    @Karate.Test
    Karate testAll() {
        return Karate.run("sample").relativeTo(getClass());
    }
}

// v2 (native)
import io.karatelabs.junit6.Karate;
import org.junit.jupiter.api.DynamicNode;

class SampleTest {
    @Karate.Test
    Iterable<DynamicNode> testAll() {
        return Karate.run("sample").relativeTo(getClass());
    }
}
```

**Key difference:** Return type changes from `Karate` to `Iterable<DynamicNode>` for JUnit 6 dynamic test support.

### Gatling Performance Testing

```java
// v1
import static com.intuit.karate.gatling.javaapi.KarateDsl.*;

// v2
import static io.karatelabs.gatling.KarateDsl.*;
```

The DSL methods (`karateProtocol`, `karateFeature`, `karateSet`, `uri`) are the same — only the package changes.

**Session variable access is now prefix-only (breaking change).** v1 flattened Gatling session variables and chained Karate results to the top level, so an unprefixed `userId` resolved as well as `__gatling.userId`. v2 namespaces them strictly under the `__gatling` and `__karate` maps — only the prefixed form works. This avoids collisions with Karate built-ins (a Gatling attribute named `request`/`response` would otherwise shadow them) and the circular-reference hazards of placing JS-backed objects directly into the Gatling Session.

```gherkin
# v1 — unprefixed access worked
* def id = userId
* def catId = catId

# v2 — prefix required
* def id = __gatling.userId
* def catId = __karate.catId
```

Gatling variables are injected as call-args, which apply *after* `karate-config.js` runs — so they are not available during config initialization (use `karate.get('__gatling.x', default)` inside a scenario instead).

**Java 17+ `--add-opens` requirement.** Gatling 4.7+ calls `MethodHandles.privateLookupIn` on `java.lang` internals, which the JVM blocks unless `java.base/java.lang` is opened to unnamed modules. Add this to the `gatling-maven-plugin` configuration:

```xml
<plugin>
  <groupId>io.gatling</groupId>
  <artifactId>gatling-maven-plugin</artifactId>
  <version>4.7.0</version>
  <configuration>
    ...
    <jvmArgs>
      <jvmArg>--add-opens=java.base/java.lang=ALL-UNNAMED</jvmArg>
    </jvmArgs>
  </configuration>
</plugin>
```

Without it the simulation crashes on startup with `IllegalAccessException: module java.base does not open java.lang to unnamed module`.

## Reading results programmatically after a run

If you inspect a `SuiteResult` in Java after `parallel()` returns, two fields are no longer there
by default:

| what | since |
|---|---|
| `StepResult.getCallResults()` — the nested `karate.call()` trees | released at feature end; `Runner.Builder.retainCallResults(true)` keeps them |
| `StepResult.getLog()` and `getEmbeds()` — captured output and attached bytes | released at feature end; `Runner.Builder.retainStepLogs(true)` keeps them |

Both are dropped once every report writer has consumed the feature, because a `SuiteResult` holds
every feature for the whole run and this is the bulk of what that costs — on a large suite with
several calls per scenario and sizeable payloads it is the difference between footprint and an
OOM. **Reports are unaffected either way**: HTML, Cucumber JSON, JUnit XML and the JSONL stream
are all generated while the result is whole, so nothing you get on disk changes.

Neither flag is exposed on the CLI or in `karate-pom.json` — they exist only for callers who walk
the result object after the run, which is the one thing the release takes away. Note also that
`SUITE_EXIT` in the JSONL stream now carries its documented `summary` payload only; the
per-feature detail is on `FEATURE_EXIT`, where it always was, and is no longer repeated.

## Logging

V2 unifies the v1 logging knobs (`logPrettyRequest`, `logPrettyResponse`, `printEnabled`, `lowerCaseResponseHeaders`, `logModifier`) under a single `configure logging` bucket. The shape:

```javascript
configure logging = {
  report:  'debug',         // threshold for report-buffer capture (default DEBUG)
  console: 'info',          // threshold for SLF4J/console output (default INFO)
  pretty:  true,            // pretty-print HTTP JSON bodies (default true)
  mask: {                   // HTTP-only redaction (replaces v1 HttpLogModifier)
    headers:    ['X-Api-Key'],  // added to the defaults below
    jsonPaths:  ['$.password', '$..token'],
    xmlNames:   ['{urn:acme}password', 'token', '@apiKey'],  // XML element / @attribute names, any prefix
    patterns:   [{ regex: '\\bBearer [A-Za-z0-9._-]+\\b', replacement: 'Bearer ***' }],
    replacement: '***',
    enableForUri: function(uri) { return uri.indexOf('/health') < 0 }
  }
}
```

See [DESIGN.md § Logging](./DESIGN.md#logging) for the full shape and semantics.

### Credential headers are masked by default

The values of `Authorization`, `Cookie`, `Set-Cookie`, `Proxy-Authorization` and `X-Amz-Security-Token` are replaced with `***` on the console (DEBUG/TRACE) and in the HTML report, the JSONL stream, Cucumber JSON and JUnit XML, with no configuration. A `mask: { headers: [...] }` you already have adds to these five. To see the raw values again:

```javascript
configure logging = { mask: false }                                   // no masking at all
configure logging = { mask: { defaults: false, headers: ['X-Api-Key'] } } // only your own rules
```

### Where do HTTP bodies show up?

Two channels, two thresholds. **The HTML report has full bodies by default — you do not need to set anything to see them.**

| What you want | `report` | `console` | Notes |
|---|---|---|---|
| Bodies in HTML report, quiet console (**default**) | `'debug'` | `'info'` | One-liner per request on stdout, full headers + body in HTML / JSONL / JUnit / Cucumber. |
| Bodies on console too | `'debug'` | `'trace'` | Streams full request + body to stdout. Noisy — use locally for debugging, not CI. |
| Headers on console (no body), bodies in report | `'debug'` | `'debug'` | Useful when you want to see what URL/headers fired without dumping bodies on screen. |
| Quiet report and console | `'warn'` | `'warn'` | HTTP request lines drop out of HTML too. Last resort for sensitive runs — see also `@report=false` below. |

**Why this differs from v1.** v1 wired a single Logback level for everything, and emitted full bodies at DEBUG. v2 splits report-buffer threshold from console threshold, and the console is auto-tiered: `INFO` = one-liner, `DEBUG` = headers, `TRACE` = body. If your v1 muscle memory was "set DEBUG to see bodies in the terminal," in v2 just open `target/karate-reports/karate-summary.html` — the bodies are already there.

### V1 → V2 mapping

| V1                                                      | V2 equivalent                                                                                       |
|---------------------------------------------------------|-----------------------------------------------------------------------------------------------------|
| `configure logPrettyRequest = true/false`               | `configure logging = { pretty: true/false }` — single boolean for both directions                   |
| `configure logPrettyResponse = true/false`              | `configure logging = { pretty: true/false }` — same single boolean                                  |
| `configure printEnabled = false`                        | No direct equivalent. `print`/`karate.log` go to SLF4J category `karate.scenario` at INFO: set that logger to `WARN` in `logback.xml` to keep them off the console (they still land in the HTML report), or `configure logging = { console: 'warn' }` to quiet all Karate console output for the scenario. `report: 'warn'` is **not** it — that drops them from the report and the Gatling replay, not from the console |
| `configure lowerCaseResponseHeaders = true`             | **Dropped.** `match header X-Foo` is already case-insensitive; use `karate.lowerCase(responseHeaders)` for direct map access |
| `configure logModifier = MyImpl`                        | `configure logging = { mask: {...} }` — declarative map, no Java class needed                        |
| Manual `LoggerFactory.getLogger('com.intuit.karate').setLevel(...)` for mid-test silencing | `* configure logging = { console: 'error' }` — auto-restored at scenario end |

The four v1 keys above (`logPrettyRequest`, `logPrettyResponse`, `printEnabled`, `lowerCaseResponseHeaders`) are silent no-ops with deprecation warnings — your tests still run, you just see a one-line WARN per process pointing at the new shape. `logModifier` likewise warns; rewrite the masking declaratively as shown above.

### Capturing only `print` / `karate.log` + HTTP (e.g. for Gatling)

v2 routes each kind of output to its own SLF4J category, so you can assemble a focused log
file with a Logback config — no `configure logging` needed:

| Logger | What it carries |
|---|---|
| `karate.scenario` | `print` and `karate.log(...)` output |
| `karate.http` | HTTP request/response logs (level-tiered: `INFO`=one-liner, `DEBUG`=headers, `TRACE`=full body) |
| `karate.runtime` | engine internals (callSingle, config eval, driver lifecycle, …) |
| `io.karatelabs.gatling.KarateExecutor` | one `ERROR` per failed feature, including the failure detail |

To keep only your prints, the HTTP traffic, and Gatling feature-failure errors in a file:

```xml
<root level="OFF">
    <appender-ref ref="FILE"/>
</root>
<logger name="karate.scenario" level="INFO"  additivity="false"><appender-ref ref="FILE"/></logger>
<logger name="karate.http"     level="TRACE" additivity="false"><appender-ref ref="FILE"/></logger>
<logger name="io.karatelabs.gatling.KarateExecutor" level="ERROR" additivity="false"><appender-ref ref="FILE"/></logger>
```

**Do not set `logging.console` alongside a Logback recipe like this.** Karate never touches Logback
levels unless `logging.console` is set (karate-config.js, `configure`, `--log-console`,
`karate-pom.json`). When it is, that one level is written onto `karate`, every built-in Karate
category (`karate.runtime`, `karate.http`, `karate.scenario`, `karate.mock`, `karate.server`,
`karate.console`) and `io.karatelabs`, replacing whatever your `logback.xml` pinned for those names. From
karate-config.js it is applied every time the config is evaluated — every scenario — and nothing
puts the old levels back, so treat it as run-wide (in a JUnit-embedded run it outlives the Karate
run). A `configure logging = { console: ... }` step *inside* a scenario is the one case that is
restored at scenario exit. It is a runtime override, not a default: the `info` shown for it in the
tables above is only what `karate.get('config')` reports, nothing applies it. If `logback.xml` is
your source of truth for per-category levels, leave `console` out.

**Prints only when something fails (Gatling).** Pin the live log to errors and let the replay carry
the rest:

```xml
<logger name="karate" level="ERROR"/>
<logger name="karate.scenario" level="ERROR"/>
<logger name="karate.http" level="ERROR"/>
<logger name="karate.runtime" level="ERROR"/>
<logger name="io.karatelabs" level="ERROR"/>
```

with `karateProtocol().logReplay(KarateLogReplay.FAILED)`. The children are listed explicitly
because a Logback logger with its own level ignores its parent's — a `karate.http` or
`karate.scenario` line left over from the recipe above would otherwise keep that output live.
`print` / `karate.log()` and the HTTP blocks stay out of the live log and appear, together, in the
single event a failed feature emits on `io.karatelabs.gatling.LogReplayer` at `ERROR`. Leave
`logging.report` at its default (`debug`): raising it above `info` filters out the prints and HTTP
blocks, which enter the capture at INFO, and usually leaves the replay empty.

**No ANSI escape codes in log files.** The SLF4J/console mirror keeps colour only when a
colour-capable console is detected (a TTY, or `FORCE_COLOR`). Under Gatling, CI, or with
`NO_COLOR` set, colour codes are stripped automatically — you no longer need an
ANSI-stripping `%replace(...)` regex in your Logback pattern. The HTML report keeps its own
coloured copy regardless.

**New in v2, beyond v1 parity:** a Gatling failure now names both *where* and *why* — the KO
message and the `KarateExecutor` error log both carry `feature.feature:LINE`, the step, and the
reason. And `karateProtocol().logReplay(...)` can hold the per-step Karate output that a quiet
Logback config would otherwise swallow, logging it only when a feature fails — optionally
including the features that already passed for that virtual user.

---

## Reports

V2 redesigned the report architecture around `FeatureResult.toJson()` as the single source of truth. The text-based v1 dumps (`karate-summary.json`, per-feature `*.json.txt`) are gone; their replacement is the **JSON Lines event stream** (`karate-json/karate-events.jsonl`), which is the supported structured feed for CI/CD scrapers and IDE integrations.

### V1 → V2 mapping

| V1 artifact | V2 equivalent |
|---|---|
| `target/karate-reports/karate-summary.json` | `SUITE_EXIT.data.summary` line in `karate-events.jsonl` (carries pass/fail counters and total duration) |
| `target/karate-reports/<feature>.karate-json.txt` (per feature) | `FEATURE_EXIT.data` line in `karate-events.jsonl` (the full `FeatureResult.toJson()`) |
| `target/karate-reports/karate-summary.html` | `target/karate-reports/karate-summary.html` (unchanged location, redesigned UI) |
| `cucumber-json/*.json` | `target/karate-reports/cucumber-json/*.json` — **now opt-in** |
| JUnit XML | `target/karate-reports/junit-xml/*.xml` — **now opt-in** |

### What's on by default

Only HTML — `karate-summary.html`, `karate-timeline.html`, and `feature-html/`. Everything else is opt-in:

```java
Runner.path("features/")
    .outputJsonLines(true)      // karate-json/karate-events.jsonl
    .outputCucumberJson(true)   // cucumber-json/*.json
    .outputJunitXml(true)       // junit-xml/*.xml
    .parallel(5);
```

CLI: `-f html,karate:jsonl,cucumber:json,junit:xml` (prefix with `~` to disable, e.g. `-f ~html`).

### `karate-events.jsonl` envelope

One record per line, lifecycle events flushed per-write so the file can be tailed live:

```json
{"type":"SUITE_ENTER","timeStamp":1747555200000,"threadId":null,"data":{"version":"2.0.8","env":"dev","threads":4}}
{"type":"FEATURE_ENTER","timeStamp":1747555200010,"threadId":"worker-1","data":{...}}
{"type":"SCENARIO_ENTER","timeStamp":1747555200020,"threadId":"worker-1","data":{...}}
{"type":"SCENARIO_EXIT","timeStamp":1747555200100,"threadId":"worker-1","data":{...}}
{"type":"FEATURE_EXIT","timeStamp":1747555200200,"threadId":"worker-1","data":{...FeatureResult.toJson()}}
{"type":"SUITE_EXIT","timeStamp":1747555210000,"threadId":null,"data":{"summary":{...}}}
```

### Migrating CI/CD scrapers

If you parsed `karate-summary.json` or per-feature `*.json.txt` from v1, switch to `karate-events.jsonl`. The single line for a per-suite IM/Slack summary:

```bash
jq 'select(.type == "SUITE_EXIT") | .data.summary' \
   target/karate-reports/karate-json/karate-events.jsonl
```

For per-feature detail (drop-in for the old `<feature>.json.txt`):

```bash
jq 'select(.type == "FEATURE_EXIT") | .data' \
   target/karate-reports/karate-json/karate-events.jsonl
```

This is a deliberate, breaking change — budget time for the scraper rewrite. The JSON Lines format is the long-term support contract; per-feature `.txt` dumps will not return.

> **Note:** opt-in Cucumber JSON output is still produced when `cucumber:json` is set, with the same per-feature shape v1 emitted. If you have existing Cucumber JSON consumers (e.g., third-party dashboards) you can keep using them — just enable the flag.

See [DESIGN.md § Reports](./DESIGN.md#reports) for the full report architecture.

---

## Feature File Compatibility

Most feature files work unchanged. Known differences:

- **`@parallel=false` is gone — use `@lock` instead.** See [Parallel Execution Control](#parallel-execution-control) below.
- **Cookie domain assertions**: If testing cookie domains, note that RFC 6265 compliance means leading dots are stripped (`.example.com` → `example.com`).
- **`karate.range(start, end, [step])` is as in v1**: both ends are included, it counts down when `end` is lower (`karate.range(5, 1)`), a negative `step` counts as its size, and a zero `step` is an error. Earlier v2 left `end` out and returned `[]` for a lower `end` without a negative `step`: drop the `+ 1` from an `end` written for it.
- **`configure url` is the base URL when no `url` step has set one, as in v1**, in called features and `karate.http()` too; earlier v2 ignored it. A second `configure url` in the same scenario now applies to the next request, where v1 kept the first one used.
- **One cookie per name is sent.** A `cookie` step (or `.cookie()` on `karate.http()`) replaces a stored response cookie of that name even when the stored one has a `Path` or `Domain`; v1 and earlier v2 sent both.
- **Karate-JSON vs JavaScript on the RHS**: as in v1, any `def` / `set` / `configure` / `match` RHS that starts with `{` or `[` is parsed as Karate's relaxed JSON. To force JavaScript / ES6 semantics on the value side, wrap the literal in parens. See below.
- **`configure xmlNamespaceAware = true` reaches more XML than in v1.** v1 applied it to XML literals only; v2 parses every XML text namespace-aware — the `response` body, literals, the `xml` keyword, `read()` of a `.xml` file, the `karate.*` XML helpers and a mock's `request`. On such a document XPath resolves prefixes: the ones you declare with `configure xmlNamespaces = { soap: 'http://schemas.xmlsoap.org/soap/envelope/', c: 'urn:customer' }` first, then the document's own, so `/soap:Envelope/soap:Body/c:getCustomerResponse` works whichever prefixes a backend uses (an element in a default namespace included). The v1 prefix-free style (`/Envelope/Body/Result`) no longer matches a namespaced element. `match` on namespace-aware XML compares namespace URI plus local name, so a prefix difference passes and a different URI fails, for `==` and `contains` alike. The default (`false`) is unchanged.
- **`soap action` sends SOAP 1.2 when the body's Envelope is in `http://www.w3.org/2003/05/soap-envelope`**: `Content-Type: application/soap+xml; charset=UTF-8; action="..."` and no `SOAPAction` header, even one set with `header` or `configure headers`. This changes the wire headers with no configuration: v1 sent such an envelope as `text/xml` with `SOAPAction`. A SOAP 1.1 envelope or any other body is sent as in v1.
- **XML is parsed, serialized and evaluated by the JDK's own implementation**, whatever is on the classpath. With Saxon present (Gatling brings it), v1 and earlier v2 serialized through Saxon, which printed `Supplied DOM uses namespaces, but is not created as namespace-aware`; that warning is gone with no configuration.
- **XML can be asserted the way JSON is.** New in v2; v1 needed the prefixed keys and the `_` step, and failed a match of XML against a JSON object. A path may name an element by its local name and step straight through an element that has attributes or an `xmlns` declaration: `response.Envelope.Body.getCustomersResponse.return[0].name`, `$..return[*].name`, `match each response..return[*] contains { name: '#string' }` — whatever prefixes the server chose, with `xmlNamespaceAware` on or off. XML matches a JSON object (`==`, `contains`, `contains deep`, `match each` over an XPath list): keys may leave out the prefix, `xmlns` declarations may be left out, and so may the root element's name, so `{ name: 'Smith' }` and `{ return: { name: 'Smith' } }` both match a `<return>` item. Attributes and the text beside them keep their v1 spelling, `element['@'].id` and `element._`, and every v1 spelling (`response['soap:Envelope']._['soap:Body']`) reads what it read. Two siblings with the same local name in different namespaces still need their prefixes. An element whose only attributes are `xmlns` declarations is matched as its content, its text or its children, whatever it is matched against, unless that is written as a `{ _: ..., '@': ... }` pair: `<status xmlns:p="urn:p">ready</status>` read as `response.r.status` matches `'ready'`, `contains 'ead'`, `'#string'` and `'#regex re.+'`, and `<n xmlns:p="urn:p">3</n>` matches `3` and `'#number'`, where v1 and earlier v2 matched the pair and failed each; it still matches `'#object'` and the pair written out, and `response.r.status._` still reads its text. An element with an attribute of its own is the pair, as it was: `<status id="1">ready</status>` fails `== 'ready'`, `contains 'ead'` and `== '#string'`, its text is `response.r.status._`, and `==` to it takes the pair (which may leave out a declaration beside the attribute); only `contains` of an object that names children looks through its attributes to its children. An expected object is that pair only when it has no key but `_` and `'@'`: `contains { _: 'a', x: 'b' }` names a child element called `_` and its sibling. The leniency belongs to a path that starts at the XML variable, in a match or in any JS expression (`response.Envelope.Body.item.map(x => x['ns:name'])`), however its steps are written (`item[0]`, `item['0']`, `item[n]`, `item?.name`) and wherever it starts (`karate.get('response').Envelope.missing.more == '#notpresent'`); an error raised while a step is computed, or a promise it rejects, is handled as it is for a path over JSON. A marker's predicate runs once, for one value, with the `_` and `$` it had in v1: `#string? …` and `#number? …` see the text of an element that only declares a namespace, and a predicate with no validator (`#? …`) sees the `{ _: ..., '@': ... }` pair it saw in v1. A part held anywhere else is JSON with the v1 keys and is read by them: `def part = response.Envelope.Body`, `json x = response`, `karate.toJson(response)`, a callback parameter, a JS variable. A part read by a path matches expected XML as the element it was read from does, `contains` included (earlier v2 matched only `==`, and only where the part wrote no prefix or declaration), and by namespace URI with `xmlNamespaceAware` on: `match response.Envelope.Body.order == <total currency="EUR">9</total>`. JSON itself reads and matches exactly as before. What changes for an existing test is the negative. A path that found nothing and now finds the element, by a local name (`response.Envelope`) or through an element with attributes (`element.child`, `element['child']`), no longer matches what a missing value did: `== '#notpresent'`, `== null` by the bracket spelling, a `##` marker the value does not satisfy (`== '##null'`), `contains '#ignore'` on an element with children or attributes, and `!=` or `!contains` of a marker the value satisfies (`!= '#notnull'`, `!= '#string'`), which held because nothing was there. On an element that only declares a namespace, `match response.r.status != 'ready'` and `!= '#string'` (or `!= 3` on one whose text is `3`), which held because a pair is no string and no number, fail. `match xml != { ... }` and `!contains { ... }` that held only because of a prefix, a `_` step, a namespace declaration or because XML never equalled JSON, and `!=` of a part against XML it differs from only by those, now fail; `!=` and `!contains` pass on a value read out of XML exactly when `==` or `contains` fails, whatever is expected, where a few passed both ways (`!contains {}`, `!contains '#string'` on a list of texts); a path that is not there still fails both against a value, as it does for JSON.
- **An `xsi:nil="true"` (or `"1"`) element is null in a match.** It matches `null`, `#null` and `##` markers and fails `#notnull` and `!= null`, by XPath, by JSON path, as the root element of a document (`match doc == '#notnull'`) and inside an XML expected value (`<closed>#notnull</closed>`); v1 passed those. `== ''` on its XPath text and the `xsi:nil` attribute spelling still pass. An empty element that is not nil, and an absent one (`#notpresent`), are as in v1.
- **XML text compares by value against a number or boolean.** `match response /order/total == 12.5` passes for `12.5`, `12.50` and `1.25E1`, `== true` for `true` or `1`, `contains 12.5` exactly when `== 12.5` does (text `35` contains `'3'`, not `3`), and `#number` / `#boolean` pass on text that spells one (`#boolean` on `true` / `false` only); v1 failed these as string against number. It applies where the match reads the value out of XML (XPath, or a path on an XML variable), not to a value first copied into a variable or converted to JSON, and not to JSON. The reverse now fails: `!= 3`, `!contains 3` against text that spells 3. Text against a string is compared as a string, as before: `== '12.50'` passes and `== '12.5'` does not. Which elements are matched as their text is the entry above.
- **An embedded expression resolves only where you wrote the template** (earlier v2 resolved one in any value a step handled, a response included). `#(...)`, `##(...)` and an inline `Hello #(name)` resolve in a JSON / XML literal or doc string of the step, in a string written in the object or array literal of the step's own JS (`({ id: '#(id)' })`), in a quoted string that is all of the step's expression (see the next entry), and in a JSON, YAML, CSV or XML file as `read()` loads it. A string that reaches a step by a variable, a function or call result, or a response is data and stays as it is. What no longer resolves: a placeholder set on a variable after it was defined (`* form.b = '#(who)'`, then `* request form`), one a JS expression builds (`'#(' + name + ')'`) or returns (`karate.readAsString()`, `karate.fromString()`, your own function), one under a computed key or before a spread (`({ id: '#(id)', ...other })`; write the spread first), and one a literal left unresolved because its variable did not exist yet: `* def body = { id: '#(id)' }` before `id` is defined keeps the text `#(id)`, and `* request body` now sends that text. Write the template as a literal in the step that uses it, after its variables are defined, or keep it in a file and load it there with `read()`. In the same way a match marker that runs JavaScript (`#(expr)`, `#? expr`, `#[n] expr`) sees the scenario's variables only when it is a string of the literal the `match` step wrote, or is written as it is in a feature, a `.js` file, `karate-config.js` or a file loaded by `read()`: a schema held in a variable or returned by a called feature works as before. A marker put together at run time (`'#? _ > ' + limit`), or one that arrives in a response, runs with `_` and `$` only and fails with `this match marker is not in the test's own text` if it needs anything else; write it out in the step or in a file loaded by `read()`. A marker in a comment of a `.js` file does not count. A file written by `karate.write()`, and any file under the output directory, is data when read back, a feature included. A JS literal given to `configure headers` or `configure cookies` is resolved when the step runs, as a JSON literal is. A string that holds JSON is parsed, not evaluated as JavaScript, when `get` or a `$` path reads from it, so `'{ a: 1 + 1 }'` is no longer an object to them. `def b = a` is now a reference to the same object (earlier v2 made a copy of it): use `copy` for a clone. Mocks are unchanged.
- **A quoted string that is all of a step's expression is a template** (new: v1 and earlier v2 left `* def a = '#(foo)'` as the text `#(foo)`, and only `string a = '#(foo)'` resolved). `* def a = '#(foo)'`, `"#(foo)"`, a backtick string with no `${}` and any of them in round brackets now resolve as the same string does as a property of a JSON literal: a whole `#(foo)` gives the value of `foo` with its type, `##(foo)` gives null when `foo` is null or not defined, `'x #(foo) y'` gives a string, and a `#(foo)` whose `foo` is not defined yet stays as it is. This holds wherever a step takes a JSON literal: `def`, `set` (not its table form for JSON), `json`, `xml`, `request`, `header`, `headers`, `params`, `cookies`, `form fields`, the `multipart` steps except `multipart field`, `configure`, and the argument of `call` / `callonce`. `param`, `cookie`, `form field`, `multipart field`, `url`, `path`, `copy`, `yaml`, `csv`, `xmlstring`, `print`, `assert` and `eval` take JavaScript only and leave the string as it is, as they leave `{ v: '#(foo)' }`; `text` is raw, `match` has its own markers, and mocks are unchanged. Only a string written as the whole expression counts: `'#(' + 'foo)'`, a ternary, a function result or a variable that holds `#(foo)` stay text, and that is the way to write the text itself.
- **XML with a comment or a processing instruction before its root element is handled as any other.** Its `#(...)` are replaced, and `set` or `#(xml)` put its root element in another XML. v1 and earlier v2 left the expressions as text, and put the comment in place of the element.
- **`karate.toJson(xml)` returns the object `json x = xml` gives.** v1 returned a string naming the document, and earlier v2 the XML text.
- **On XML, a bracket path that finds nothing is `#notpresent`, as a dot path is.** `match response['soap:Envelope']['nope'] == '#notpresent'` passes; v1 read it as null, so `== '#present'` and `== null` passed there and now fail. An empty element is present and null however the last step is written: `match response['soap:Envelope']._['soap:Header'] == '#notpresent'` on an empty `<soap:Header/>` (or a last step that is an index, `['p:i'][2]`) passed in earlier v2 and now fails, and `== null` and `== '#present'` pass, as they did by a dot step. So is the root of an empty document: `<root/>` read as `xml.root` matches `null` and no longer `#notpresent`. A bracket path over JSON is as in v1.
- **An XPath that finds nothing is null and not present, in every spelling.** `$doc/r/missing`, `doc /r/missing`, a bare `/r/missing` on `response` and `get doc /r/missing` read alike, where they differed. v1 read each as not present (and failed any `match get doc /r/missing`); earlier v2 read `doc /r/missing` that way and the other three as null. It now matches what either reading matched, except `#present`:

  | `match <xpath> ==` | v1 | earlier v2, `doc /r/missing` | earlier v2, `$doc/r/missing` | now |
  |---|---|---|---|---|
  | `null` | fail | fail | pass | pass |
  | `'#null'` | fail | fail | pass | pass |
  | `'#notpresent'` | pass | pass | fail | pass |
  | `'#present'` | fail | fail | pass | fail |
  | `'#notnull'` | fail | fail | fail | fail |

  `##` markers and `#ignore` pass as before, and `!=` is the reverse of each row, so `!= '#null'` and `!= '#notpresent'` now fail and `!= 1` passes. An expected value given by an expression follows the row of what it evaluates to: `== '#(expected)'` with `expected` null passes in every spelling. `$var/xpath` of a variable that is null finds nothing and follows the same table: `match $var/a == null` still passes, `== '#notpresent'` now passes and `== '#present'` now fails. Without the `$` nothing changes for a variable that holds no XML: `var /a` is the JavaScript it was (a division, or its error). The space before the XPath is no part of either: `$doc  /r/a` (two spaces, or a tab) reads what `$doc /r/a` reads, where earlier v2 looked up a variable named with the space and read null, so `match $doc  /r/a == null` and `== '#present'` passed whatever the XML held and now follow the XPath; on a variable that holds no XML it is the error below. `doc /r/a` and `get doc /r/a` on XML take a tab too. A JSON path on a null variable is unchanged: `var.a` is `#notpresent` and not null, `$var.a` is null. Outside a match (`def x = $doc/r/missing`) the value is null, as before.
- **Other XML fixes.** The XPath `/`, as in `match / == <a/>` or `def x = get response /`, reads the whole document as in v1, where earlier v2 failed with `NOT_SUPPORTED_ERR`. `response..name` (a deep scan with no `$`) reads an XML variable again, as v1's `get response..name` did, where earlier v2 gave `[]` (so `match response..name == []` no longer passes). A prefix-blind `contains` between two XML values ignores an `xmlns` declaration only one side writes, so an element taken out of a document by XPath, which carries its ancestors' declarations as it always did (`def item = get response /Envelope/Body/item` reads the same by `item.item._.name` and as `xmlstring`), contains the XML it is written as: `match response /Envelope/Body/item contains <item><name>a</name></item>` holds, and a `!contains` that held only for those declarations fails. `$var/xpath` on a variable whose value is not XML (an object, a list, a number, a string that was not parsed) fails with `'var' is not XML (map), so the XPath '/a' cannot be read from it`. A JsonPath written after an XML variable in a match (`match response $.Envelope.Body.id == 1`) reads the XML as `get response $.Envelope.Body.id` does, where earlier v2 failed every such match with a JsonPath error. An XML match failure names the differing element by path with no `/_` step and prints the element at that path. A part read by a path fails against expected XML the same way: the part is named by its path and printed as XML (`$.r`, `actual: <x>one</x>`), and what differs beneath by its element path (`/x`), where earlier v2 printed the JSON map. On XML, `'# notpresent'` and `'# ignore'` written with a space after the `#` hold for what is not there, as the two do without it; over JSON they are taken as written and fail, as before. A list of XML nodes too large for memory (about 100,000 of them) matches as a smaller one does, where earlier v2 failed the step with an access error.

### Karate-JSON vs JavaScript on the right-hand side

Anything on the right-hand side of `def` (or `set`, `configure`, `match`, …) **or in an inline `call` / `callonce` argument** that starts with `{` or `[` goes through Karate's relaxed JSON parser — hyphenated keys work, `#(expr)` is substituted, and a bare identifier on the value side is read as the **string** with that name. To get JavaScript / ES6 evaluation instead, wrap the literal in parens.

```gherkin
* def id = 123
* def name = 'sample'

# Karate JSON — #(...) substitution preserves types
* def a = { "id": #(id), "name": "sample" }
* def b = { id: '#(id)', name: 'sample' }       # equivalent

# Hyphenated keys are fine
* def headers = { Accept: 'application/json', Content-Type: 'application/json', Idempotency-Key: 'abc-123' }

# Paren-wrap forces JavaScript evaluation
* def c = ({ id, name })                        # ES6 shorthand
* def d = ({ id: id, name: name })              # explicit reference

# The same rule applies to inline call arguments
* def r1 = call read('x.feature') { id: id }        # __arg.id == 'id' (the string)
* def r2 = call read('x.feature') { id: '#(id)' }   # __arg.id == 123  (resolved)
* def r3 = call read('x.feature') ({ id: id })      # __arg.id == 123  (resolved, JS)
```

This matches v1 behavior — most v1 feature files work unchanged. The one thing to watch for is feature/test code that relied on JS semantics for an unwrapped literal, whether on a `def` RHS or in an inline `call` argument — e.g. `* def response = { id: pathParams.id }` or `call read('sub.feature') { locationId: locationId }`. Rewrite the value with `#(...)`, or paren-wrap the whole literal: `({ id: pathParams.id })`, `({ locationId: locationId })`.

---

## Parallel Execution Control

V2 **drops the `@parallel=false` tag**. It is silently ignored — no deprecation warning, no error — and any feature still relying on it will run in parallel as if untagged. The replacement is the more expressive `@lock` tag.

| v1 intent | v2 equivalent |
|---|---|
| `@parallel=false` on a `Feature` — run that feature's scenarios sequentially, but let other features still run in parallel | `@lock=<unique-name>` on the `Feature` (any name; pick one not used elsewhere) |
| Single-thread the entire run — keep one feature isolated from every other scenario in the suite | `@lock=*` on the `Feature` or `Scenario` |
| Coordinate two unrelated features that mutate the same shared resource | `@lock=<shared-name>` on both — any scenarios tagged with the same name serialize against each other |

Feature-level tags propagate to every scenario in the feature (`Scenario.getTagsEffective()` merges `Feature` tags in), so `@lock` on the `Feature:` line is the drop-in for v1's feature-level `@parallel=false`.

```gherkin
# v1 — no longer works in v2 (silently ignored)
@parallel=false
Feature: order workflow

# v2 — same effect: every scenario in this feature serializes against every other
# scenario tagged @lock=order-workflow
@lock=order-workflow
Feature: order workflow
```

```gherkin
# v2 — run this feature exclusively (no other scenarios anywhere run concurrently)
@lock=*
Feature: db migration smoke
```

Unlike `@parallel=false`, `@lock=name` lets unrelated features still run concurrently with each other — only scenarios sharing the same lock name serialize. Use `@lock=*` only when full exclusion is genuinely required, since it stalls the whole worker pool.

See [DESIGN.md § Built-in Tags](./DESIGN.md#built-in-tags) and `ScenarioLockManager.java` for implementation detail.

---

## Java Interop

`Java.type()` and existing v1 patterns work unchanged. A few notes:

- **`karate.toJava()` is a deprecated no-op** in v2 (logs a one-line warning per process). It's no longer needed: JS arrays/objects work directly as Java `List`/`Map`, and JS functions auto-coerce to Java `@FunctionalInterface` parameters (`Function`, `Predicate`, `Consumer`, `Supplier`, `Runnable`).
- **`Java.to(array, 'java.lang.String[]')` is no longer needed**: a JS array converts itself where a Java method takes an array, so pass it directly. `Java.to` still works for existing scripts, and a value that does not fit the type is an error.
- **JS function → Java functional interface coercion** works natively. v1 got this from Graal's interop layer; v2 routes through default methods on `JavaCallable`. Pass an inline `function` / arrow directly to a Java method that declares e.g. `Predicate<Map<String, Object>>`. `Predicate.test()` uses JS-truthy semantics on the return value; `Function.apply()` and `Supplier.get()` auto-unwrap (`undefined → null`, `JsDate → java.util.Date`). For multi-arg interfaces (`BiFunction`, `BiConsumer`), receive the JS function as `JavaCallable` and call `.call(null, arg1, arg2)` explicitly.
- **Java `String` methods on JS strings** work exactly as in v1. A name with no JS `String.prototype` counterpart — `hashCode()`, `equalsIgnoreCase()`, `getBytes()`, `isBlank()` — resolves against the underlying `java.lang.String`, whether the value came from Java or from a JS literal. So `function(a, b){ return a.equalsIgnoreCase(b) }` needs no change. A name that *does* exist on the JS prototype resolves to the JS method, which is what v1 did too — watch `split` (JS takes a plain string or a RegExp, not a Java regex string), `replaceAll` (JS replaces literal substrings unless given a `/g/` RegExp), and `trim` (JS trims a wider whitespace set than Java). `matches()` has no JS counterpart, so it is Java's regex match. Constructing via `Java.type('java.lang.String')` does not change any of this: the result is a JS string.
- **`new` on a Java `String` yields an ordinary JS string**, so `new java.lang.String(bytes, 'UTF-8')` (or via `Java.type`) can be compared directly — `match value == 'abc'` works, no `+ ''` or `.toString()` needed. Arguments are converted at the boundary on the way in, so a `Uint8Array` reaches a `byte[]` parameter.
- **Lazy bindings**: register through `JsLazy` (in `io.karatelabs.js`), not `Supplier<T>`. The previous `instanceof Supplier` sentinel collided with the new functional-interface coercion (every JS function would have been treated as a lazy binding). External lazy bindings via `engine.put("key", (Supplier<X>) () -> ...)` need to be migrated to `(JsLazy) () -> ...`. See [JS_ENGINE.md § Lazy Variables with JsLazy](./JS_ENGINE.md#lazy-variables-with-jslazy).

---

## Browser Automation (UI Tests)

V2 uses a rewritten driver with CDP (Chrome DevTools Protocol) as the primary backend and full W3C WebDriver support for cross-browser testing.

### Driver Configuration

```javascript
// karate-config.js - minimal config
function fn() {
  karate.configure('driver', { type: 'chrome', headless: false });
  return { serverUrl: 'http://localhost:8080' };
}
```

**Key differences from v1:**
- `showDriverLog` has no effect (TODO)
- W3C WebDriver types are fully supported: `chromedriver`, `geckodriver`, `safaridriver`, `msedgedriver`
- `submit()` has been ported from v1 and works on all backends
- `driver.inputFile()` works as in v1 — and now on all backends, not just `chrome`

### Driver Types

| Type | Backend | Description |
|------|---------|-------------|
| `chrome` | CDP | Chrome/Chromium/Edge via DevTools Protocol (recommended for development) |
| `chromedriver` | W3C | Chrome via chromedriver |
| `geckodriver` | W3C | Firefox via geckodriver |
| `safaridriver` | W3C | Safari (macOS only) |
| `msedgedriver` | W3C | Microsoft Edge |

Any other `type` fails the scenario with `unsupported driver type` (v1 fell back to `chrome` with a log line). Native app automation from v1 — `android`, `ios` (Appium) and `winappdriver` — is not available in v2: the W3C backend drives web content only (it navigates on start and locates elements through injected JavaScript), so those suites need to stay on v1 for now.

### Gherkin Syntax (unchanged)

All v1 driver keywords work the same way:

```gherkin
* driver serverUrl + '/login'
* input('#username', 'admin')
* click('button[type=submit]')
* waitFor('#dashboard')
* match driver.title == 'Welcome'
```

### Driver in Called Features (V1-Compatible)

V2 preserves V1 behavior for shared-scope calls (`* call read('feature')`): if a called feature creates a driver, it automatically propagates back to the caller. No special configuration is needed.

```gherkin
# login.feature — driver propagates to caller automatically
@ignore
Feature: Login

Background:
  * configure driver = { type: 'chrome' }

Scenario: Login
  * driver serverUrl + '/login'
  * input('#username', 'admin')
  * input('#password', 'secret')
  * click('#submit')
  * waitFor('#dashboard')
```

```gherkin
# main.feature — driver is available after call returns
Scenario: Full regression
  * call read('classpath:pages/login.feature')
  * delay(5000)                                    # ✅ works — driver propagated from login
  * call read('classpath:pages/dashboard.feature') # ✅ works — driver is shared
```

### Driver-Bound Functions

These functions are only available **after** `driver 'url'` has been called (i.e., a browser session is active):

`click()`, `input()`, `inputFile()`, `clear()`, `focus()`, `scroll()`, `select()`, `submit()`, `text()`, `html()`, `value()`, `attribute()`, `exists()`, `enabled()`, `position()`, `locate()`, `locateAll()`, `waitFor()`, `waitForText()`, `waitForUrl()`, `waitUntil()`, `screenshot()`, `highlight()`, `delay()`, `script()`, `scriptAll()`, `mouse()`, `keys()`, `switchFrame()`, `switchPage()`, `refresh()`, `back()`, `forward()`

If you see `<function> is not defined`, check that the driver was initialized before that line.

**For a delay without a driver**, use `karate.pause(millis)` instead of `delay(millis)`.

### Browser Pooling (Default Behavior)

V2 automatically pools browser instances using `PooledDriverProvider`. This is the default — no configuration needed:

```java
Runner.path("features/")
    .parallel(4);  // Pool of 4 drivers auto-created
```

Benefits:
- Browser instances are reused across scenarios
- Pool size auto-scales to match parallelism
- Clean state reset between scenarios

See [DRIVER.md](./DRIVER.md) for detailed DriverProvider documentation.

### Element DOM Navigation

V2 drops v1's tree-walking element accessors — `parent`, `children`, `firstChild`, `lastChild`, `previousSibling`, `nextSibling` — by design. Hop-counting patterns like `e.parent.parent` are fragile: any intervening `<div>` added by a designer silently breaks the test. The v2 surface is selector-based and mirrors the native W3C DOM `Element` API:

| API | Purpose |
|-----|---------|
| `element.closest(selector)` | Nearest ancestor (or self) matching a CSS selector |
| `element.matches(selector)` | Boolean: does this element match the selector |
| `element.locate(childSelector)` / `element.locateAll(childSelector)` | Scoped descendant lookups |
| `element.script(jsExpression)` | Escape hatch for arbitrary DOM walks (`_.nextElementSibling.id`, etc.) |

V1 → V2 translation recipes:

```gherkin
# v1: row.parent.click() — v2: closest + a selector
* locate('//td[text()="John"]').closest('tr').click()

# v1: el.parent.children → v2: closest + scoped locateAll
* def cells = locate('//td[text()="John"]').closest('tr').locateAll('td')

# v1: el.nextSibling — v2: script() drops into the browser
* def nextId = locate('#anchor').script('_.nextElementSibling.id')
```

### Migration Checklist for Driver Tests

- [ ] Replace `delay(millis)` with `karate.pause(millis)` if used before the driver starts
- [ ] `showDriverLog` has no effect (TODO)
- [ ] W3C WebDriver types (`chromedriver`, `geckodriver`, `safaridriver`) are now fully supported
- [ ] Rewrite v1 tree-walking (`element.parent`, `.children`, `.nextSibling`, etc.) in terms of `closest(selector)` + scoped `locateAll`, or `element.script()` for arbitrary DOM walks

---

## Image Comparison

Visual regression moved out of core into the **`karate-image` extension** with a redesigned API — the v1 `compareImage` keyword and `karate.compareImage(...)` method are replaced by an `image` object (`image.compare(...)` / `image.rebase(...)`) activated from `karate-boot.js`. Add `io.karatelabs:karate-image` (or drop its fat JAR into `~/.karate/ext/`). Full guide: [Image Comparison](https://docs.karatelabs.io/extensions/image-comparison/) (once published).

---

## Desktop Automation (karate-robot)

`karate-robot` is **not part of Karate v2**. Teams that depend on native desktop automation can continue to use — or maintain a fork of — the v1 code, which is preserved on the [`v1` branch](https://github.com/karatelabs/karate/tree/v1/karate-robot). For commercial support or to discuss future plans, reach out via [karatelabs.io/contact-us](https://karatelabs.io/contact-us).

---

## Embedded HTTP Server

The v1 embedded HTTP server (`com.intuit.karate.http.HttpServer` with `ServerConfig` and `contextFactory`) has been replaced with a new architecture in v2:

- v2 uses `io.karatelabs.http.ServerRequestHandler` with file-based API routing (`/api/todos` → `api/todos.js`)
- Sub-path routing is supported: `/api/todos/{id}` resolves to `api/todos.js` with `request.pathMatches()` for path parameters
- v1's `contextFactory` pattern for manual path routing does not exist in v2
- v1's `useGlobalSession(true)` is replaced by explicit session init in JS handlers: `session || context.init()`

### Startup pattern: `HttpServer.config(...).build()` → `HttpServer.start(port, handler)`

```java
// v1
ServerConfig config = new ServerConfig("src/main/java/app").useGlobalSession(true);
config.contextFactory(request -> {
    ServerContext context = new ServerContext(config, request);
    if (context.setApiIfPathStartsWith("/api/")) {
        context.setLockNeeded(true);
    }
    return context;
});
HttpServer server = HttpServer.config(config).http(8080).build();

// v2
ServerConfig config = new ServerConfig("src/main/java/app")
        .sessionStore(new InMemorySessionStore())  // required for context.init() to do anything
        .csrfEnabled(false);                       // on by default; turn off for API-only test backends
// /api/* and /pub/* routing is built in — no contextFactory
ServerRequestHandler handler = new ServerRequestHandler(config, new RootResourceResolver(config.getResourceRoot()));
HttpServer server = HttpServer.start(8080, handler);
```

Two easy-to-miss side effects of the change:

- **Sessions are disabled unless a `SessionStore` is configured.** `config.isSessionEnabled()` returns true only when `sessionStore(...)` has been called. Without it, `context.init()` is a silent no-op and every JS handler dereferencing `session.foo` throws `cannot read properties of null`. `InMemorySessionStore` is the drop-in for dev and single-instance apps.
- **CSRF is enabled by default in v2.** A POST from a test client that hasn't first fetched a page and picked up a CSRF token is rejected. For pure API demos, set `csrfEnabled(false)`; for web apps, use `csrfExemptPaths(...)` for webhook/API routes that authenticate differently.

**If your tests used the embedded HTTP server as a test backend**, consider switching to `MockServer` with a feature file — this is the idiomatic v2 approach for test API backends. See [karate-todo](https://github.com/karatelabs/karate-todo) for a complete example.

For serving full web applications with templates, see [TEMPLATING.md](./TEMPLATING.md).

---

## Migration Checklist

- [ ] Update `karate-junit5` → `karate-junit6` dependency
- [ ] Add `junit-jupiter` dependency explicitly (v2 doesn't bundle it)
- [ ] Update Java version to 21+
- [ ] Update `maven-surefire-plugin` to 3.2.5+ (for JUnit 6 support)
- [ ] If using the Gatling plugin, add `--add-opens=java.base/java.lang=ALL-UNNAMED` to its `<jvmArgs>`
- [ ] Replace `JsonUtils` with `Json` class (if used)
- [ ] Remove code using `HttpLogModifier`, `WebSocketClient`, or Driver Java APIs (if used)
- [ ] Replace any `@parallel=false` tags with `@lock=<name>` (or `@lock=*` for full exclusion) — `@parallel=false` is silently ignored in v2
- [ ] Update cookie domain assertions if needed
- [ ] Remove `karate.toJava(...)` calls (deprecated no-op — JS functions auto-coerce to Java functional interfaces; arrays/objects work as `List`/`Map` directly)
- [ ] If you registered lazy bindings via `engine.put("key", (Supplier<X>) () -> ...)`, migrate to `(JsLazy) () -> ...`
- [ ] If using embedded HTTP server: switch to `HttpServer.start(port, ServerRequestHandler)`, add a `SessionStore`, and decide whether to keep CSRF on
- [ ] If migrating to native v2 APIs: update imports, return types, and method names (see above)

---

## Gradual Migration to v2 APIs

Each shim provides a `toV2*()` method if you want to migrate incrementally:

```java
// Get underlying v2 Builder
io.karatelabs.core.Runner.Builder v2Builder = v1Builder.toV2Builder();

// Get underlying v2 MockServer
io.karatelabs.core.MockServer v2Server = v1Server.toV2MockServer();

// Get underlying v2 SuiteResult
io.karatelabs.core.SuiteResult v2Results = v1Results.toSuiteResult();
```

---

## CI/CD with Testcontainers

For a complete reference CI/CD pipeline that runs API tests, UI tests (via a containerized Chrome),
Gatling smoke, secret scanning, and publishes HTML reports to GitHub Pages, see
[karatelabs/karate-todo](https://github.com/karatelabs/karate-todo).

The UI side uses `chromedp/headless-shell` + `Testcontainers.exposeHostPorts(...)` to reach an
in-process Karate-hosted app from inside the browser container. The critical pattern:

```java
// src/test/java/app/ui/UiTest.java
private static final int PORT = 18080;

static {
    // Docker 29.x API negotiation workaround
    System.setProperty("api.version", "1.44");
}

@BeforeAll
static void beforeAll() {
    server = App.start(App.serverConfig("src/main/java/app"), PORT);
    chrome = new ChromeContainer();  // extends GenericContainer
    chrome.start();
}

@Test
void testAll() {
    ContainerDriverProvider provider = new ContainerDriverProvider(chrome);
    SuiteResult result = Runner.path("classpath:app/ui")
            .tags("~@external", "~@todo")
            .systemProperty("serverUrl", chrome.getHostAccessUrl(PORT))
            .systemProperty("apiUrl", "http://localhost:" + PORT)
            .driverProvider(provider)
            .parallel(1);
    assertEquals(0, result.getScenarioFailedCount(), String.join("\n", result.getErrors()));
}
```

`ContainerDriverProvider` is a thin extension of `PooledDriverProvider` that overrides `createDriver(config)`
to call `CdpDriver.connect(container.getCdpUrl(), CdpDriverOptions.fromMap(config))` — each pooled slot gets a
fresh tab in the shared container. Full source:
[`app/ui/support/`](https://github.com/karatelabs/karate-todo/tree/main/src/test/java/app/ui/support).

---

## Getting Help

- GitHub Issues: https://github.com/karatelabs/karate/issues
- Documentation: https://karatelabs.io/docs

---

## Appendix: Migration Reference Commits

We've migrated two projects as reference implementations. These commits show all the changes needed:

### karate-demo Migration

**Commit:** [c8fca97ce](https://github.com/karatelabs/karate/commit/c8fca97ce)

This involved additional infrastructure changes beyond what typical end-users need:

- Spring Boot 2.x → 3.x upgrade (required for Java 21)
- `javax.*` → `jakarta.*` servlet imports
- Spring Security 5 → 6 configuration style
- Cookie domain normalization for RFC 6265 compliance

### karate-e2e-tests Migration

**Commit:** [7ffe47509](https://github.com/karatelabs/karate/commit/7ffe47509)

This shows a simpler migration focused on test dependencies and runner changes.

### karate-todo Migration

**Repository:** [karatelabs/karate-todo](https://github.com/karatelabs/karate-todo)

A complete v1 → v2 migration using native v2 APIs (no shims):

- `karate-junit5` → `karate-junit6` with `Iterable<DynamicNode>` return type
- Embedded HTTP server → `MockServer` for test backend
- `Results` → `SuiteResult` with updated method names
- `com.intuit.karate.gatling` → `io.karatelabs.gatling` imports

**Reference diffs:**

- Bulk v1 → v2 migration: [commit d901b3e](https://github.com/karatelabs/karate-todo/commit/d901b3e2b12a0a7f5dccd6b403117d0d3778eb59)
  — pom (Java 21, karate 2.0.x, karate-junit6, surefire 3.5.2, Gatling `--add-opens`), `App.java`
  (v2 `HttpServer.start` + `ServerRequestHandler` + `SessionStore`), JS handlers (`session || context.init()`),
  templates (absolute `/pub` paths, CDN trinity), JUnit 6 runners, Gatling package rename.
- CI/CD + Testcontainers UI harness on top of v2.0.4: see the `Add Testcontainers UI runner...` and
  `Add GitHub Actions CI...` commits on `main`.
