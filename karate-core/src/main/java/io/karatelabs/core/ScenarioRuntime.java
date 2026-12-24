/*
 * The MIT License
 *
 * Copyright 2025 Karate Labs Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package io.karatelabs.core;

import io.karatelabs.common.Json;
import io.karatelabs.common.Resource;
import io.karatelabs.common.StringUtils;
import io.karatelabs.match.MarkerPolicy;
import io.karatelabs.driver.Driver;
import io.karatelabs.driver.cdp.CdpDriver;
import io.karatelabs.driver.cdp.CdpDriverOptions;
import io.karatelabs.driver.DriverApi;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.Scenario;
import io.karatelabs.gherkin.Step;
import io.karatelabs.gherkin.Tag;
import io.karatelabs.http.HttpRequestBuilder;
import io.karatelabs.js.JavaCallable;
import io.karatelabs.output.LogContext;
import io.karatelabs.output.LogMask;
import io.karatelabs.parser.Node;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;

public class ScenarioRuntime implements Callable<ScenarioResult>, KarateJsContext {

    private static final Logger logger = LogContext.RUNTIME_LOGGER;

    // The scenario actually executing on this thread, set for the duration of call().
    // Report collection (logs and embeds via LogContext, and feature-call results via
    // StepExecutor) follows this live scenario rather than the runtime captured by a
    // karate bridge — so a JS function defined in one scenario and reused in another
    // (e.g. a helper loaded once via callSingle and shared through config) still attaches
    // its karate.call results to the scenario that actually invoked it. Deliberately NOT
    // consulted by getRuntime(): execution and variable scope keep honoring the bridge's
    // captured context, leaving room to honor the closure for future async JS calls.
    private static final ThreadLocal<ScenarioRuntime> CURRENT = new ThreadLocal<>();

    /** The scenario executing on the current thread, or null outside a scenario's call(). */
    public static ScenarioRuntime currentOrNull() {
        return CURRENT.get();
    }

    /** Runs a hook that fires after this scenario's call() returned (afterFeature) with this scenario current
     *  again, so Java glue reaching for {@link #currentOrNull()} sees the same runtime the hook's JS runs in. */
    void runAsCurrent(Runnable task) {
        ScenarioRuntime outerRuntime = CURRENT.get();
        CURRENT.set(this);
        try {
            task.run();
        } finally {
            if (outerRuntime != null) {
                CURRENT.set(outerRuntime);
            } else {
                CURRENT.remove();
            }
        }
    }

    private final FeatureRuntime featureRuntime;
    private final Scenario scenario;
    private final KarateJs karate;
    private final StepExecutor executor;
    private final ScenarioResult result;
    private final KarateConfig config;

    private Step currentStep;
    // Above zero while text built at run time goes down the step paths: karate.get,
    // karate.match(String) and evalAsStep. See evalAuthored.
    private int runtimeText;
    private boolean stopped;
    private boolean aborted;
    private boolean skipBackground;
    private Throwable error;
    private boolean hasIgnoredFailure;
    private Throwable firstIgnoredError;
    // True when the scenario is tagged @report=false. Step detail is suppressed in
    // HTML / Cucumber-JSON / JUnit-XML / JSONL outputs. Failures still count and
    // surface a generic redacted error so sensitive content doesn't leak into
    // CI artifacts. Full failure detail goes only to runtime logs.
    private final boolean reportDisabled;

    // Signal/listen mechanism for async process integration
    private volatile Object listenResult;
    private CountDownLatch listenLatch = new CountDownLatch(1);

    // Browser driver (lazily initialized)
    private Driver driver;
    private String driverScope = "scenario"; // "scenario" (default) or "caller"

    // Channels (kafka, grpc, etc.) registered during this scenario
    private List<Channel> channels;

    // Mock servers karate.start() opened for this scenario
    private List<MockServer> servers;

    // The scenario whose karate.setup() / setupOnce() runs this @setup scenario: its variables go back there, and so
    // does what it started
    private final ScenarioRuntime setupCaller;

    ScenarioRuntime getSetupCaller() {
        return setupCaller;
    }

    // Performance testing - tracks the previous perf event (HTTP or custom)
    // Events are held until the next perf event or scenario end, so that
    // assertion failures can be attributed to the preceding request
    private PerfEvent prevPerfEvent;
    private boolean prevPerfEventCustom;
    private boolean driverFromProvider;  // true if driver came from provider (use release, not quit)
    private boolean driverInherited;     // true if driver was inherited from caller (don't close)

    // Cookie jar for auto-sending responseCookies on subsequent requests (V1 compatibility)
    private final Map<String, Map<String, Object>> cookieJar = new LinkedHashMap<>();

    // Identity set of values that originated from an untrusted HTTP request (Mock Server only).
    // Such values must not have their `#(...)` strings evaluated as embedded expressions — that
    // would let a client inject Karate/Java code. Only MockHandler populates this; it stays empty
    // (and the guard below is free) for ordinary execution. See markRequestDerived / isRequestDerived.
    private final java.util.Set<Object> requestDerived =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    // Identity alone is not enough: a step that *extracts* a scalar out of the request
    // (`request.foo`, `bodyPath('$.foo')`, `headerValue('x')`) yields a String that was never
    // in the set above. So untrusted strings are additionally tracked by value. Only strings
    // that could actually be evaluated (they contain `#(`) are kept, which is why this set is
    // empty for every ordinary request and the lookup below costs nothing.
    private final java.util.Set<String> requestDerivedStrings = new java.util.HashSet<>();
    // Placeholder text -> the error its expression threw with. See recordFailedEmbedded: this is what
    // lets a consumer that EMITS a value (rather than matching it) tell a failed expression apart from
    // text that merely looks like one. Empty for every run where nothing threw.
    private final java.util.Map<String, Exception> failedEmbedded = new java.util.HashMap<>();
    // When true a mock evaluates request-derived embedded expressions (the pre-fix behavior) -
    // opt-in only, since it re-opens the injection surface. Defaults to off (request data is data).
    private boolean requestExpressionsEnabled;
    private ScenarioRuntime mockCaller; // the mock runtime a called feature serves, see inheritMockPosture
    private StringBuilder authorText; // of a mock, see markerPolicy
    private final AuthorText authorTexts; // the Suite's, or the caller's or its own when there is no Suite
    private final Set<String> authorTextsAdded = new LinkedHashSet<>();

    // Debug support - step navigation
    private List<Step> steps;
    private int stepIndex;
    private io.karatelabs.js.RunInterceptor<?> interceptor;
    private io.karatelabs.js.DebugPointFactory<?> pointFactory;

    /** The factory that produced {@link #karate}'s client, or null when the client was handed in. */
    private final io.karatelabs.http.HttpClientFactory httpClientFactory;
    /** False when this runtime borrowed its KarateJs and must not release the client inside it. */
    private final boolean ownsHttpClient;
    private boolean httpClientReleased;

    public ScenarioRuntime(FeatureRuntime featureRuntime, Scenario scenario) {
        this(featureRuntime, scenario, null);
    }

    // setupCaller is in place before config runs, so a mock config starts here already belongs to that scenario
    private ScenarioRuntime(FeatureRuntime featureRuntime, Scenario scenario, ScenarioRuntime setupCaller) {
        this.featureRuntime = featureRuntime;
        this.scenario = scenario;
        this.setupCaller = setupCaller;
        // Propagate from the caller chain so a @report=false scenario hides any
        // features it calls (matches v1's `reportDisabled` inheritance).
        ScenarioRuntime callerScenario = featureRuntime != null ? featureRuntime.getCallerScenario() : null;
        this.reportDisabled = isReportDisabledTag(scenario)
                || (callerScenario != null && callerScenario.reportDisabled);

        // KarateJs owns the Engine and HTTP infrastructure
        Resource featureResource = scenario.getFeature().getResource();
        // Use custom HTTP client factory from Suite if configured
        Suite suite = featureRuntime != null ? featureRuntime.getSuite() : null;
        this.authorTexts = suite != null ? suite.getAuthorText()
                : callerScenario != null ? callerScenario.authorTexts : new AuthorText(null);
        authorTexts.addFeature(featureResource);
        io.karatelabs.http.HttpClientFactory factory = suite != null ? suite.getHttpClientFactory() : null;
        // Kept, because whoever created the client is the only thing that knows how to release it:
        // the default factory closes, a pooling factory returns it to the pool.
        this.httpClientFactory = factory != null ? factory : new io.karatelabs.http.DefaultHttpClientFactory();
        this.karate = new KarateJs(featureResource, this.httpClientFactory);
        this.ownsHttpClient = true;
        if (callerScenario != null && callerScenario.isMock()) {
            inheritMockPosture(callerScenario);
        }

        this.executor = new StepExecutor(this);
        this.result = new ScenarioResult(scenario);
        this.result.setReportDisabled(reportDisabled);
        this.config = new KarateConfig();

        // Initialize HTTP builder with default charset from config (V1 compatibility)
        if (config.getCharset() != null) {
            karate.http.charset(config.getCharset().name());
        }

        // Before config evaluates: its output and calls carry this scenario's index, and a cancel that lands
        // during karate-config.js must find this runtime
        if (suite != null) {
            result.setExecutionIndex(suite.nextExecutionIndex());
            if (suite.register(this)) {
                cancel();
            }
        }

        // Set up debug support from Suite if configured (needed for config evaluation)
        if (suite != null && suite.debugInterceptor != null && suite.debugPointFactory != null) {
            @SuppressWarnings("unchecked")
            io.karatelabs.js.RunInterceptor<Object> debugIntcptr = (io.karatelabs.js.RunInterceptor<Object>) suite.debugInterceptor;
            @SuppressWarnings("unchecked")
            io.karatelabs.js.DebugPointFactory<Object> debugFactory = (io.karatelabs.js.DebugPointFactory<Object>) suite.debugPointFactory;
            setDebugSupport(debugIntcptr, debugFactory);
        }

        initEngine();
    }

    /**
     * Constructor for standalone execution without FeatureRuntime.
     */
    public ScenarioRuntime(KarateJs karate, Scenario scenario) {
        this.featureRuntime = null;
        this.scenario = scenario;
        this.setupCaller = null;
        this.authorTexts = new AuthorText(null);
        authorTexts.addFeature(scenario.getFeature().getResource());
        this.reportDisabled = isReportDisabledTag(scenario);
        this.karate = karate;
        // Handed in, so not ours to close — the same rule closeDriver() applies to an inherited
        // driver. Closing a caller's client here would break the next scenario to use it.
        this.httpClientFactory = null;
        this.ownsHttpClient = false;
        this.executor = new StepExecutor(this);
        this.result = new ScenarioResult(scenario);
        this.result.setReportDisabled(reportDisabled);
        this.config = new KarateConfig();

        // Initialize HTTP builder with default charset from config (V1 compatibility)
        if (config.getCharset() != null) {
            karate.http.charset(config.getCharset().name());
        }

        // Wire up KarateJsContext - all karate.* API methods use this
        karate.setContext(this);
    }

    private void initEngine() {
        // Wire up KarateJsContext - all karate.* API methods use this
        karate.setContext(this);

        // Set karate.env before config evaluation
        if (featureRuntime != null && featureRuntime.getSuite() != null) {
            karate.setEnv(featureRuntime.getSuite().env);
        }

        // Seed ext globals (registered by exts in onBoot) into JS scope as hidden
        // root bindings — same mechanism as the karate/read/match globals — so they
        // survive across steps and are visible to karate-config.js. Done before
        // evalConfig() below; applies to called features too (suite-level singletons).
        if (featureRuntime != null && featureRuntime.getSuite() != null) {
            for (var entry : featureRuntime.getSuite().getGlobals().entrySet()) {
                Object value = entry.getValue();
                // A per-scenario ext global registers an ExtGlobalFactory (vs a shared
                // singleton instance) — mint a fresh instance here with this runtime as
                // its KarateJsContext, so its state is scenario-scoped and it can resolve
                // this:/classpath:/file: paths + reach the runtime. See ExtGlobalFactory.
                Object binding = value instanceof ExtGlobalFactory factory ? factory.create(this) : value;
                karate.engine.putRootBinding(entry.getKey(), binding);
            }
        }

        // Evaluate config (only for top-level scenarios, not called features).
        // In dry-run mode, skip config JS for non-@setup scenarios - @setup scenarios
        // still run fully so scenario outlines can resolve their example data (V1 parity).
        if (featureRuntime != null && featureRuntime.getSuite() != null && featureRuntime.isTopLevel()) {
            if (!isDryRunSkip() && !isSuiteCancelled()) {
                // Config runs before call() makes this runtime current, so what it does on the thread (a
                // mock it starts) would count for whatever scenario is current — a nesting Suite's.
                ScenarioRuntime outerRuntime = CURRENT.get();
                CURRENT.set(this);
                if (featureRuntime.getSuite().ideEvents) {
                    LogContext.get().setSink(text -> fireStepLog(null, text));
                }
                try {
                    evalConfig();
                } catch (Exception e) {
                    // Do NOT let this escape the constructor — see configError. call() reports it.
                    configError = e;
                    return;
                } finally {
                    if (outerRuntime != null) {
                        CURRENT.set(outerRuntime);
                    } else {
                        CURRENT.remove();
                    }
                }
            }
        }

        // Inherit parent variables if called from another feature
        if (featureRuntime != null && featureRuntime.isCalled()) {
            inheritVariables();
        }

        // Expose the call magic variables (V1 parity).
        // __arg is bound whenever an argument map is supplied — which includes the
        // top-level runFeature(path, arg) / karate entry points that have no caller —
        // and ALSO for every called scenario, where it is null when called without an
        // argument so reading `__arg` yields null instead of a "__arg is not defined"
        // ReferenceError. __loop is the iteration index for called scenarios (-1 when
        // not a loop call).
        Map<String, Object> callArg = featureRuntime != null ? featureRuntime.getCallArg() : null;
        boolean isCalled = featureRuntime != null && featureRuntime.isCalled();
        if (callArg != null || isCalled) {
            karate.engine.putRootBinding("__arg", callArg);
        }
        if (isCalled) {
            karate.engine.putRootBinding("__loop", featureRuntime.getLoopIndex());
        }
        // Spread the individual argument keys as variables. Counted as this scenario's own
        // bindings (not inherited scope) so they stay in the call result even when the caller
        // happens to hold the same value under the same name - see assignedVariables.
        if (callArg != null) {
            for (var entry : callArg.entrySet()) {
                assignedVariables.add(entry.getKey());
                karate.engine.put(entry.getKey(), entry.getValue());
            }
        }

        // Set example data for outline scenarios
        if (scenario.getExampleData() != null) {
            Map<String, Object> exampleData = scenario.getExampleData();
            for (var entry : exampleData.entrySet()) {
                karate.engine.put(entry.getKey(), entry.getValue());
            }
            // Set __row to the full example data map
            karate.engine.putRootBinding("__row", exampleData);
            // Set __num to the example index (0-based)
            karate.engine.putRootBinding("__num", scenario.getExampleIndex());
        }
    }

    /**
     * Detect the {@code @report=false} tag at scenario construction time.
     * The tag scopes to the scenario AND any features it calls (suppression
     * propagates downward). Failures still surface a redacted message.
     */
    private static boolean isReportDisabledTag(Scenario scenario) {
        List<Tag> tags = scenario.getTagsEffective();
        if (tags == null || tags.isEmpty()) return false;
        for (Tag tag : tags) {
            if ("report".equals(tag.getName())) {
                List<String> values = tag.getValues();
                if (values != null && values.contains("false")) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean isReportDisabled() {
        return reportDisabled;
    }

    /**
     * True when this scenario's steps, hooks and config JS should be bypassed for dry-run.
     * {@code @setup} scenarios are exempt so dynamic scenario-outline example data
     * (e.g. {@code Examples: | karate.setup().data |}) still resolves in the report.
     * Feature authors can observe dry-run state from inside {@code @setup} via {@code karate.suite.dryRun}.
     */
    boolean isDryRunSkip() {
        Suite suite = featureRuntime != null ? featureRuntime.getSuite() : null;
        return suite != null && suite.dryRun && !scenario.isSetup();
    }

    boolean isSuiteCancelled() {
        Suite suite = featureRuntime != null ? featureRuntime.getSuite() : null;
        return suite != null && suite.isCancelled();
    }

    /** {@link Suite#cancel} reaching this scenario: the HTTP call in flight is aborted and every later one refused. */
    void cancel() {
        if (karate != null && karate.client != null) {
            karate.client.cancel();
        }
    }

    private void fireStepLog(Step step, String text) {
        featureRuntime.getSuite().fireEvent(StepLogRunEvent.of(this, step, text));
    }

    /** The merged config map (karate-base.js + karate-config.js + env config) produced by
     *  {@link #evalConfig()} — exposed via {@link #getConfigVars()} so a caller can evaluate config
     *  STANDALONE and harvest it (the config sibling of {@code BootLoader.bootOnly}). */
    private final Map<String, Object> configVars = new java.util.LinkedHashMap<>();

    /** Set when karate-base.js / karate-config.js / env-config evaluation threw during {@link #initEngine()},
     *  instead of letting the exception escape the constructor. A constructor throw left {@link FeatureRuntime}
     *  with no runtime reference, so everything the config phase had already buffered on this runtime — a
     *  karate.call / karate.callSingle {@link FeatureResult} and its steps, HTTP traffic and log output — was
     *  unreachable and the report collapsed to a single error line. {@link #call()} turns this into a failed
     *  step that carries those buffers. */
    private Throwable configError;

    /** The config-phase failure captured during init, or null. For callers that evaluate config STANDALONE
     *  and never reach {@link #call()} (see {@code ConfigLoader.configOnly}) — they must rethrow this
     *  themselves to keep failing loud, since the constructor no longer throws. */
    Throwable getConfigError() {
        return configError;
    }

    /** The merged config-phase variables (base + config + env), populated during init when config is
     *  evaluated (a top-level scenario); empty otherwise. Used by {@code ConfigLoader.configOnly}. */
    public Map<String, Object> getConfigVars() {
        return configVars;
    }

    /** Snapshot of the caller-scope variables seeded into this called scenario by
     *  {@link #inheritVariables()} — key to the seeded value (a shallow copy in isolated scope, the
     *  caller's own reference in shared scope). A called feature runs
     *  with the caller's visible variables in scope so it can read them, but those inherited entries
     *  must not echo back in the {@code call}/{@code callonce} result. The result is the callee's delta
     *  (see {@link StepUtils#calleeDelta}); an untouched inherited binding still holds this exact value
     *  (identity), while a callee {@code def}/assign replaces it, so the delta keeps only what the
     *  called feature actually contributed. Empty for top-level scenarios. */
    private final Map<String, Object> inheritedVariables = new java.util.LinkedHashMap<>();

    public Map<String, Object> getInheritedVariables() {
        return inheritedVariables;
    }

    /** Names this scenario bound for itself — every step-level write routed through
     *  {@link #setVariable} ({@code def}, {@code set}, {@code text}, the HTTP response vars, ...)
     *  plus the spread {@code call} argument keys. Identity alone cannot see such a write when the
     *  value assigned IS the object the caller already had under that name — {@code def x = seed}
     *  where the caller passed its own {@code x} in as {@code seed} — so the callee's own
     *  {@code def} silently vanished from the call result. Tracking the names makes that
     *  contribution explicit; see {@link StepUtils#calleeDelta}. Writes that bypass setVariable
     *  (JS assignment, {@code karate.set}) still rely on the identity comparison. */
    private final Set<String> assignedVariables = new LinkedHashSet<>();

    public Set<String> getAssignedVariables() {
        return assignedVariables;
    }

    /**
     * Evaluate karate-base.js, karate-config.js (and env-specific config) in this scenario's context.
     * This allows callSingle and other karate.* functions to work during config. The applied variables
     * are also harvested into {@link #configVars} (see {@link #getConfigVars()}).
     */
    private void evalConfig() {
        Suite suite = featureRuntime.getSuite();

        // Evaluate karate-base.js first (shared functions available to configs)
        if (suite.baseResource != null) {
            mergeConfig(evalConfigJs(suite.baseResource));
        }

        // Evaluate main config
        if (suite.configResource != null) {
            mergeConfig(evalConfigJs(suite.configResource));
        }

        // Evaluate env-specific config
        if (suite.configEnvResource != null) {
            mergeConfig(evalConfigJs(suite.configEnvResource));
        }
    }

    private void mergeConfig(Map<String, Object> vars) {
        if (vars != null) {
            configVars.putAll(vars);
        }
    }

    /**
     * Evaluate a config JS, apply its result to the engine, and RETURN the applied variable map (or
     * null when the script returned no object) so {@link #evalConfig} can harvest the merged config.
     * Supports multiple patterns:
     * 1. Function definition only: function fn() { return {...}; } - will call it
     * 2. Self-executing: function fn() { return {...}; } fn(); - returns result directly
     * 3. Object literal: ({ key: value }) - already an object
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> evalConfigJs(io.karatelabs.common.Resource resource) {
        String displayName = resource.getRelativePath();
        if (displayName == null) {
            displayName = resource.getPrefixedPath();
        }
        // Parsed once per Suite, evaluated per scenario — see Suite.ConfigScript. Config semantics
        // are per-scenario, but the source does not change between them, and lexing plus parsing it
        // for every scenario was the single largest fixed cost of starting one.
        Suite.ConfigScript script = featureRuntime.getSuite().configScript(resource);
        try {
            Object result;

            // Try wrapping in parentheses first (handles function definitions)
            // The wrapped AST carries the original resource, so errors still name the real file.
            Object fn = null;
            boolean parseFailed = script.wrapped == null;
            if (!parseFailed) {
                try {
                    fn = karate.engine.eval(script.wrapped);
                } catch (Exception e) {
                    // The wrapped form did not survive evaluation - fall back to direct eval
                    parseFailed = true;
                }
            }

            if (parseFailed) {
                // base / config / env-config all evaluate on ONE engine, so an fn bound here may belong
                // to an earlier file. Snapshot it to tell "this file declared fn" from "an earlier one
                // did". Must read the RAW binding: engine.get() mints a fresh callable wrapper per call,
                // so its identity says nothing, while the raw JsFunctionNode is stable and is replaced
                // exactly when a file redeclares fn.
                Object fnBefore = karate.engine.getRawBindings().get("fn");
                // Self-invoking pattern: function fn() { ... } fn(). A null AST means the source
                // itself will not parse — eval the resource so the parse error is raised, and
                // reported against the file, exactly as before.
                io.karatelabs.parser.Node direct = script.direct();
                result = direct == null ? karate.engine.eval(resource) : karate.engine.eval(direct);
                // A helper declared alongside fn() is not a single parenthesizable expression, so the
                // wrap above cannot parse it and this direct eval merely DECLARES both functions —
                // nothing invokes fn(). Left alone, config silently contributes no variables and any
                // failure inside fn() (a karate.callSingle that threw) vanishes without a trace.
                // A trailing function declaration is what distinguishes this from the self-invoking
                // pattern, whose eval yields the call's return value. Note the callable test must come
                // first: a JS function IS an object, so it also satisfies `instanceof Map`. Look fn up
                // by name rather than trusting the eval result, which is whichever declaration came last.
                if (result instanceof JavaCallable) {
                    // Only invoke an fn THIS file contributed. A declarations-only env config leaves an
                    // earlier file's fn bound; re-invoking it would repeat that config's side effects.
                    // No fn of our own means the file declared only helpers and returned nothing — yield
                    // null rather than spreading the function object's own properties as variables.
                    boolean declaredHere = karate.engine.getRawBindings().get("fn") != fnBefore;
                    Object declared = declaredHere ? karate.engine.get("fn") : null;
                    result = declared instanceof JavaCallable callable ? callable.call(null) : null;
                }
            } else if (fn instanceof JavaCallable callable) {
                // It's a function definition - invoke it
                result = callable.call(null);
            } else {
                // Already evaluated to a value (e.g., object literal)
                result = fn;
            }

            // Apply config variables to engine
            if (result instanceof Map) {
                Map<String, Object> vars = (Map<String, Object>) result;
                for (var entry : vars.entrySet()) {
                    karate.engine.put(entry.getKey(), entry.getValue());
                }
                logger.debug("Evaluated {}: {} variables", displayName, vars.size());
                return vars;
            } else if (result != null) {
                logger.warn("{} did not return an object, got: {}", displayName, result.getClass().getSimpleName());
            }
            return null;
        } catch (Exception e) {
            logger.warn("Failed to evaluate {}: {}", displayName, e.getMessage());
            throw new ConfigException(displayName, e);
        }
    }

    /**
     * Execute the @setup scenario and return all its variables.
     */
    public Map<String, Object> executeSetup(String name) {
        if (featureRuntime == null) {
            throw new RuntimeException("karate.setup() requires a feature context");
        }
        Scenario setupScenario = scenario.getFeature().getSetup(name);
        if (setupScenario == null) {
            String message = "no scenario found with @setup tag";
            if (name != null) {
                message = message + " and name '" + name + "'";
            }
            throw new RuntimeException(message);
        }
        // Run the setup scenario without background
        ScenarioRuntime sr = new ScenarioRuntime(featureRuntime, setupScenario, this);
        sr.setSkipBackground(true);
        sr.call();
        if (sr.getResult().isCancelled()) {
            // its variables are whatever the cancel left: not a setup result
            throw new RuntimeException("setup cancelled: " + featureRuntime.getSuite().getCancelReason());
        }
        // The setup runtime re-evaluates config, and a failure there is now captured rather than
        // thrown from the constructor. call()'s failed result is discarded here, so without this the
        // caller gets an empty variable map and the config error resurfaces as a baffling
        // "x is not defined" wherever a setup variable was expected. Fail where the cause is.
        Throwable setupConfigError = sr.getConfigError();
        if (setupConfigError != null) {
            throw setupConfigError instanceof RuntimeException re ? re : new RuntimeException(setupConfigError);
        }
        return sr.getAllVariables();
    }

    /**
     * Execute the @setup scenario with caching (only runs once per feature).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> executeSetupOnce(String name) {
        if (featureRuntime == null) {
            throw new RuntimeException("karate.setupOnce() requires a feature context");
        }
        String cacheKey = name == null ? "__default__" : name;
        Map<String, Object> result = OnceCache.getSynchronized(featureRuntime.getSetupOnceCache(), cacheKey, this,
                () -> executeSetup(name)).value();
        // Return a shallow copy to prevent modifications affecting other scenarios
        return new HashMap<>(result);
    }

    /**
     * Execute a feature via karate.call() and return its result variables.
     * This is used for JavaScript calls like: karate.call('other.feature', { arg: 'value' })
     *
     * Supports call-by-tag syntax:
     * - call('file.feature@name=tagvalue') - call feature, run only scenario with matching tag
     * - call('@tagname') - call scenario in same file by tag
     *
     * When arg is a List, loops over elements (same as `call read('path') array`) and
     * returns a List of result maps.
     */
    @SuppressWarnings("unchecked")
    public Object executeJsCall(String path, Object arg) {
        if (featureRuntime == null) {
            throw new RuntimeException("karate.call() requires a feature context");
        }

        // Parse path, tag selector and line filter — shared parser keeps JS
        // (karate.call) and keyword (`call read(...)`) syntax in lockstep.
        StepUtils.ParsedFeaturePath parsed = StepUtils.parseFeaturePath(path);
        String tagSelector = parsed.tagSelector();
        Set<Integer> lineFilters = parsed.lineFilters();
        Feature calledFeature;
        if (parsed.sameFile()) {
            // call('@tagname') — scenario in the same file
            calledFeature = featureRuntime.getFeature();
        } else {
            Resource calledResource = featureRuntime.resolve(parsed.path());
            // A .js target is a callable helper, not a feature — evaluate and invoke it,
            // mirroring read()/callSingle and the `call` keyword (and v1, which dispatched
            // on the resolved type). Blindly parsing it as a feature silently returned an
            // empty result, dropping the helper's functions.
            if ("js".equals(calledResource.getExtension())) {
                addScriptText(calledResource);
                Object jsTarget = evalProgram(calledResource);
                if (jsTarget instanceof JavaCallable fn) {
                    return arg == null ? fn.call(null) : fn.call(null, arg);
                }
                // Non-callable JS (e.g. an object/JSON literal file) — return as-is.
                return jsTarget;
            }
            calledFeature = Feature.read(calledResource);
        }

        // Array-loop call - delegate to shared helper used by the `call` keyword
        if (arg instanceof List) {
            return executor.callFeatureLoop(calledFeature, (List<?>) arg, tagSelector, lineFilters);
        }

        // Single call - arg must be a map (or null)
        Map<String, Object> callArg = null;
        if (arg != null) {
            if (arg instanceof Map) {
                callArg = (Map<String, Object>) arg;
            } else {
                throw new RuntimeException("karate.call() arg must be a map or list, got: " + arg.getClass());
            }
        }

        Map<String, Object> resultVars = executor.callFeatureSingle(calledFeature, callArg, tagSelector, lineFilters);
        return resultVars != null ? resultVars : new HashMap<>();
    }

    /**
     * Execute karate.callonce() - runs a feature once per FeatureRuntime and caches the result.
     * Uses the same cache as the callonce keyword.
     * Uses double-check locking to ensure thread-safe execution in parallel scenarios.
     */
    public Object executeJsCallOnce(String path, Object arg) {
        if (featureRuntime == null) {
            throw new RuntimeException("karate.callonce() requires a feature context");
        }

        // Use the same cache key format as the keyword: "callonce:call read('path')"
        String cacheKey = "callonce:call read('" + path + "')";

        // Use feature-level cache (not suite-level) - callOnce is scoped per feature. A deep copy
        // is cached and each caller gets its own copy, so no caller can mutate the cache.
        Object cached = OnceCache.get(featureRuntime.getCallOnceCache(), featureRuntime.getCallOnceLock(), cacheKey, this,
                () -> StepUtils.deepCopy(executeJsCall(path, arg))).value();
        return StepUtils.deepCopy(cached);
    }

    /**
     * Execute karate.callSingle() - runs a file once per Suite and caches the result.
     * Uses Suite-level locking to ensure thread-safe execution in parallel scenarios.
     *
     * Flow:
     * 1. Check in-memory cache (lock-free for fast path)
     * 2. If callSingleCache is configured, check disk cache
     * 3. If not cached, acquire Suite lock
     * 4. Double-check cache (another thread may have cached while waiting)
     * 5. Execute and cache result (in-memory and optionally to disk)
     * 6. Return deep copy to prevent cross-thread mutation
     *
     * Disk caching (configure callSingleCache):
     * - { minutes: 15 } - cache to disk for 15 minutes (default dir: karate-temp/cache)
     * - { minutes: 15, dir: 'some/folder' } - custom cache directory
     * - Only JSON-like results (Map/List) are persisted to disk
     *
     * A failure is cached too and re-thrown on subsequent calls, naming the scenario that ran
     * it (see OnceCache).
     */
    public Object executeCallSingle(String path, Object arg) {
        if (featureRuntime == null || featureRuntime.getSuite() == null) {
            throw new RuntimeException("karate.callSingle() requires a Suite context");
        }
        Suite suite = featureRuntime.getSuite();
        OnceCache.Result<Object> result = OnceCache.get(suite.getCallSingleCache(), suite.getCallSingleLock(), path, this,
                () -> loadCallSingle(path, arg));
        if (result.cached()) {
            logger.trace("[callSingle] memory cache hit: {}", path);
        }
        return StepUtils.deepCopy(result.value());
    }

    /** One callSingle under the Suite lock: from the disk cache when configured and fresh, else executed. */
    private Object loadCallSingle(String path, Object arg) {
        // Get disk cache settings from config
        int cacheMinutes = config.getCallSingleCacheMinutes();
        String cacheDir = config.getCallSingleCacheDir();
        if (cacheDir == null || cacheDir.isEmpty()) {
            // Default to <buildDir>/karate-temp/cache (cleaned by 'karate clean')
            cacheDir = io.karatelabs.common.FileUtils.getBuildDir() + "/karate-temp/cache";
        }

        Object result = null;
        File cacheFile = null;

        // Check disk cache if configured
        if (cacheMinutes > 0) {
            String cleanedName = StringUtils.toIdString(path);
            cacheFile = new File(cacheDir, cleanedName + ".txt");
            long staleThreshold = System.currentTimeMillis() - (cacheMinutes * 60L * 1000L);

            if (cacheFile.exists()) {
                long lastModified = cacheFile.lastModified();
                if (lastModified > staleThreshold) {
                    try {
                        String json = Files.readString(cacheFile.toPath());
                        result = Json.parseLenient(json);
                        logger.info("[callSingle] disk cache hit: {}", cacheFile);
                    } catch (Exception e) {
                        // a truncated or hand-edited file fails to parse, which is a
                        // RuntimeException, not an IOException — falling back to executing
                        // the feature beats failing every scenario until it is deleted
                        result = null;
                        logger.warn("[callSingle] disk cache read failed: {} - {}", cacheFile, e.getMessage());
                    }
                } else {
                    logger.info("[callSingle] disk cache stale: {} (modified {}ms ago, threshold {}min)",
                            cacheFile, System.currentTimeMillis() - lastModified, cacheMinutes);
                }
            } else {
                logger.debug("[callSingle] disk cache miss, will create: {}", cacheFile);
            }
        }

        // Execute if not found in disk cache
        if (result == null) {
            logger.info("[callSingle] >> executing: {}", path);
            long startExec = System.currentTimeMillis();

            try {
                result = executeCallSingleInternal(path, arg);
            } catch (Exception e) {
                logger.warn("[callSingle] failed: {} - {}", path, e.getMessage());
                throw e;
            }

            long execTime = System.currentTimeMillis() - startExec;
            logger.info("[callSingle] << executed in {}ms: {}", execTime, path);

            // Write to disk cache if configured and result is JSON-like
            if (cacheMinutes > 0 && cacheFile != null) {
                String notJsonLike = Json.isMapOrList(result) ? findNonJsonValue(result, "$") : "the result itself";
                if (notJsonLike == null) {
                    try {
                        cacheFile.getParentFile().mkdirs();
                        String json = StringUtils.formatJson(result, false, false, false);
                        Files.writeString(cacheFile.toPath(), json);
                        logger.info("[callSingle] disk cache write: {}", cacheFile);
                    } catch (IOException e) {
                        logger.warn("[callSingle] disk cache write failed: {} - {}", cacheFile, e.getMessage());
                    }
                } else {
                    logger.warn("[callSingle] disk cache skipped (not JSON-like at {}): {}", notJsonLike, path);
                }
            }
        }
        return result;
    }

    /**
     * Internal execution of callSingle - reads and evaluates the file.
     * Supports:
     * - ?suffix syntax for cache key differentiation (suffix is stripped for file read)
     * - @tag syntax for scenario selection (e.g., file.feature@tagname)
     */
    private Object executeCallSingleInternal(String path, Object arg) {
        // Strip ?suffix from path for file reading (suffix is only for cache key differentiation)
        // e.g., "get-token.feature?admin" -> read "get-token.feature", cache as "get-token.feature?admin"
        String filePath = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;

        // Parse @tag selector from path using shared utility
        StepUtils.ParsedFeaturePath parsed = StepUtils.parseFeaturePath(filePath);
        filePath = parsed.path() != null ? parsed.path() : filePath;
        String tagSelector = parsed.tagSelector();

        // Read the file using the engine (which has access to the read function)
        // the path is a value, a backslash in it as much as a quote
        Object content = karate.engine.eval("read('" + filePath.replace("\\", "\\\\").replace("'", "\\'") + "')");

        if (content instanceof Feature) {
            // Feature file - execute it
            Feature calledFeature = (Feature) content;
            @SuppressWarnings("unchecked")
            Map<String, Object> callArg = arg != null ? (Map<String, Object>) arg : null;

            FeatureRuntime nestedFr = new FeatureRuntime(
                    featureRuntime.getSuite(),
                    calledFeature,
                    featureRuntime,
                    this,
                    false,  // Isolated scope
                    callArg,
                    tagSelector
            );
            FeatureResult fr = nestedFr.call();

            // Attach the called feature's result so its steps (and HTTP traffic) surface
            // in the calling scenario's HTML / Cucumber JSON / JUnit report. callSingle
            // executes exactly once per Suite under a lock — only the "winning" scenario
            // (cache miss) reaches this code, so the call results appear under whichever
            // scenario's thread actually ran the feature. Done before the failure throw
            // so a failed callSingle still surfaces its steps in the report.
            executor.addCallResult(fr);

            StepExecutor.failIfCalledFeatureFailed(fr, "callSingle failed: " + path);

            if (nestedFr.getLastExecuted() != null) {
                // Cache only the delta — the variables the called feature actually added or
                // replaced — not its full binding set. A called feature inherits the caller's
                // visible variables, so the full set echoes back caller state: Scenario Outline
                // example-row columns (frozen to row 1 and replayed onto later rows via a
                // karate.set(...) spread — #2934) and config-level refs like Java.type(...)
                // (serialized into the disk cache, then deserialized as broken values that
                // clobber the live ref on a warm run — #2933). Diffed against what the callee
                // was actually seeded with (isolated scope shallow-copies maps and lists, so
                // comparing against the caller's own live vars read every inherited map as
                // "replaced" and leaked it back) — the same helper the call keyword uses.
                return StepExecutor.calleeResult(nestedFr.getLastExecuted());
            }
            return new HashMap<>();
        } else if (content instanceof JavaCallable) {
            // JavaScript function - invoke it with the arg
            JavaCallable fn = (JavaCallable) content;
            return fn.call(null, arg == null ? new Object[0] : new Object[]{arg});
        } else {
            // Return as-is (JSON, text, etc.)
            return content;
        }
    }

    /**
     * The path of the first value in the result that a JSON round-trip would not return
     * intact, or null when the whole graph survives one. Only JSON's own types make it
     * back from disk unchanged: a {@code byte[]} read from a file writes out as a number
     * array and reads back as a List, an XML variable and any other Java object write out
     * as their {@code toString()}, and a reference back into the graph writes out as the
     * string "[Circular]" — so a warm run would quietly hand the scenario a different value
     * than the cold run that produced the cache. Skipping the write costs a re-execution on
     * the next JVM; writing it costs correctness. Functions are the one deliberate omission —
     * JSON has none, and dropping them is long-standing behavior.
     */
    private static String findNonJsonValue(Object value, String path) {
        return findNonJsonValue(value, path, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static String findNonJsonValue(Object value, String path, Set<Object> visited) {
        if (value instanceof Double d) {
            // NaN and the infinities have no JSON form — the writer emits them bare, which is
            // not valid JSON, so the warm run reads back a string or fails to parse at all
            return d.isNaN() || d.isInfinite() ? path : null;
        }
        if (value instanceof Float f) {
            return f.isNaN() || f.isInfinite() ? path : null;
        }
        if (value == null || value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
            return null;
        }
        if (value instanceof JavaCallable) {
            return null;
        }
        if (!visited.add(value)) {
            // a back-edge: the writer replaces it with the string "[Circular]", which reads
            // back as an ordinary string value rather than as the loop it stands for
            return path;
        }
        try {
            if (value instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String)) {
                        // the writer stringifies every key, so a Java map keyed by anything
                        // else comes back from disk with different keys than it went in with
                        return path + "." + entry.getKey();
                    }
                    String found = findNonJsonValue(entry.getValue(), path + "." + entry.getKey(), visited);
                    if (found != null) {
                        return found;
                    }
                }
                return null;
            }
            if (value instanceof List<?> list) {
                for (int i = 0; i < list.size(); i++) {
                    String found = findNonJsonValue(list.get(i), path + "[" + i + "]", visited);
                    if (found != null) {
                        return found;
                    }
                }
                return null;
            }
            return path;
        } finally {
            visited.remove(value);
        }
    }

    /** A karate-base.js / karate-config.js / env config that failed to evaluate, named for the report. */
    static final class ConfigException extends RuntimeException {

        final String configName;

        ConfigException(String configName, Exception cause) {
            super("Config evaluation failed: " + configName + " - " + cause.getMessage(), cause);
            this.configName = configName;
        }

    }

    private void inheritVariables() {
        boolean sharedScope = featureRuntime.isSharedScope();
        // First check for callerScenario (the currently executing scenario that made the call)
        ScenarioRuntime callerScenario = featureRuntime.getCallerScenario();
        if (callerScenario != null) {
            // V1 behavior: inherit config from caller (copy or share based on scope)
            inheritConfigFromCaller(callerScenario, sharedScope);

            // The bindings' entry set is already a snapshot, so it is iterated without a copy
            for (var entry : callerScenario.karate.engine.getBindings().entrySet()) {
                Object value = entry.getValue();
                if (!sharedScope) {
                    // Isolated scope - shallow copy maps and lists so mutations don't affect parent
                    value = shallowCopy(value);
                }
                // Remember what we seeded so the call result can exclude inherited scope
                inheritedVariables.put(entry.getKey(), value);
                karate.engine.put(entry.getKey(), value);
            }
            // Inherit cookie jar from caller so called feature shares session cookies
            inheritCookieJarFromCaller(callerScenario);
            // Inherit driver and driver helper root bindings from caller
            inheritDriverFromCaller(callerScenario);
            return;
        }
        // Fallback to lastExecuted for other cases (e.g., sequential scenarios in same feature)
        FeatureRuntime caller = featureRuntime.getCaller();
        if (caller != null && caller.getLastExecuted() != null) {
            ScenarioRuntime lastExecuted = caller.getLastExecuted();
            // V1 behavior: inherit config from caller
            inheritConfigFromCaller(lastExecuted, sharedScope);

            for (var entry : lastExecuted.karate.engine.getBindings().entrySet()) {
                Object value = entry.getValue();
                if (!sharedScope) {
                    value = shallowCopy(value);
                }
                inheritedVariables.put(entry.getKey(), value);
                karate.engine.put(entry.getKey(), value);
            }
            inheritCookieJarFromCaller(lastExecuted);
            // Inherit driver from lastExecuted
            inheritDriverFromCaller(lastExecuted);
        }
    }

    /**
     * Inherit config from caller scenario (V1 behavior).
     * <p>
     * Both shared and isolated scope copy the typed {@link KarateConfig} fields
     * from the caller — variables differ in scope semantics, but configuration
     * (proxy, ssl, timeouts, etc.) always propagates downward into a called
     * feature.
     * <p>
     * Re-projects the inherited config onto this scenario's HTTP client. Without
     * this push, the fresh {@code HttpClient} created in the constructor would
     * never see settings like {@code proxy} set in {@code karate-config.js} or
     * via {@code * configure proxy = ...} in the caller.
     */
    private void inheritConfigFromCaller(ScenarioRuntime callerScenario, boolean sharedScope) {
        this.config.copyFrom(callerScenario.config);
        karate.client.apply(this.config);
        logger.debug("Inherited config from caller");
    }

    private void inheritCookieJarFromCaller(ScenarioRuntime callerScenario) {
        Map<String, Map<String, Object>> parentCookies = callerScenario.getCookieJar();
        if (!parentCookies.isEmpty()) {
            cookieJar.putAll(parentCookies);
        }
    }

    /**
     * Inherit driver and driver helper root bindings from caller scenario.
     * This enables browser reuse across called features (V1 behavior).
     * Note: driverConfig is inherited via inheritConfigFromCaller().
     */
    private void inheritDriverFromCaller(ScenarioRuntime callerScenario) {
        // Inherit existing driver instance if available
        if (callerScenario.driver != null && !callerScenario.driver.isTerminated()) {
            this.driver = callerScenario.driver;
            this.driverInherited = true;
            logger.debug("Inherited driver from caller: {}", driver);
            // Copy driver-related root bindings from parent
            Map<String, Object> parentRootBindings = callerScenario.karate.engine.getRootBindings();
            for (var entry : parentRootBindings.entrySet()) {
                String key = entry.getKey();
                // Skip karate/read/match - they were re-initialized for this context
                if (!"karate".equals(key) && !"read".equals(key) && !"match".equals(key)) {
                    karate.engine.putRootBinding(key, entry.getValue());
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Object shallowCopy(Object value) {
        // JsCallable functions implement Map but must be shared, not wrapped.
        // Without this guard, functions from karate-config.js get
        // turned into plain LinkedHashMaps when inherited into an isolated-scope
        // called feature, losing their callable behavior.
        if (value instanceof JavaCallable) {
            return value;
        }
        if (value instanceof Map) {
            return new LinkedHashMap<>((Map<String, Object>) value);
        } else if (value instanceof List) {
            return new ArrayList<>((List<Object>) value);
        }
        return value;
    }

    @Override
    public ScenarioResult call() {
        // karate-base.js / karate-config.js / env-config eval (in the constructor's
        // initEngine()) may have produced log lines and embeds — capture them so the
        // upcoming LogContext.set(...) doesn't drop them on the floor. They'll be
        // replayed into the fresh context below so the first step's StepResult.log
        // (or the beforeScenario hook step, if one fires) surfaces config-time output
        // alongside config-time karate.call / karate.callSingle results.
        // LogContext.get() lazy-creates an empty one if no thread-local is set, so this
        // is safe even on a cold thread — collect() / collectEmbeds() return ""/null.
        // Hold onto the outer context: a nested call() (call/callonce in a Background or
        // step) runs on the caller's thread, so on exit we must hand the caller back its
        // own LogContext — mask, pretty and all — rather than clearing the thread-local
        // and leaving the caller's later HTTP steps to lazy-create a mask-less one.
        LogContext outerLogContext = LogContext.get();
        String configTimeLog = outerLogContext.collect();
        java.util.List<StepResult.Embed> configTimeEmbeds = outerLogContext.collectEmbeds();
        boolean nestedCall = featureRuntime != null && featureRuntime.isCalled();
        // Mark this scenario as the live one on this thread so report collection (call
        // results, logs, embeds) attaches here. A nested call/callonce runs on the
        // caller's thread, so save the caller's runtime and hand it back on exit.
        ScenarioRuntime outerRuntime = CURRENT.get();
        CURRENT.set(this);
        LogContext.set(new LogContext());
        // Does anything read the per-step log for this run? Under Gatling nothing does — no HTML
        // report, and log replay (which does read it) turns capture back on for itself. Decided
        // here, ahead of the steps, so the expensive text is never built at all rather than built
        // and dropped at the threshold check. Config JS ran earlier, in the constructor, so an
        // HTTP call made directly there is still built — and then dropped by appendCaptured
        // below, which is gated too. See Runner.Builder.captureStepLogs.
        Suite suite = featureRuntime != null ? featureRuntime.getSuite() : null;
        if (suite != null) {
            LogContext.get().setCapture(suite.isCaptureStepLogs());
            if (suite.ideEvents) {
                LogContext.get().setSink(text -> fireStepLog(currentStep, text));
            }
        }
        // Repopulate the fresh LogContext from this scenario's KarateConfig — which is
        // the source of truth for mask + pretty. Without this, anything that
        // karate-config.js (evaluated during the constructor's initEngine()) configured
        // via `karate.configure('logging', {...})` would be silently dropped here, since
        // the new LogContext starts with mask=null.
        config.applyLoggingToContext(LogContext.get());
        // Replay the captured config-time output into the fresh, properly-configured
        // context. Order matters: this happens AFTER applyLoggingToContext so the new
        // context already has the right threshold / mask / pretty before content lands.
        if (configTimeLog != null && !configTimeLog.isEmpty()) {
            LogContext.get().appendCaptured(configTimeLog);
        }
        if (configTimeEmbeds != null) {
            for (StepResult.Embed e : configTimeEmbeds) {
                LogContext.get().embed(e.getData(), e.getMimeType(), e.getName());
            }
        }
        if (config.getCompiledMask() != null && config.getCompiledMask() != LogMask.DEFAULT && logger.isDebugEnabled()) {
            // One-line confirmation per scenario so users can verify the mask compiled
            // and is actually active. Visible only when karate.runtime is at DEBUG, so
            // it stays out of the way for normal runs.
            logger.debug("http log mask active: {}", config.getCompiledMask().describe());
        }
        // Snapshot logging state BEFORE any mid-test `configure logging` mutations so we
        // can restore in finally. The static report-buffer threshold and the Logback
        // "karate" level are global, so without this the next scenario on this thread
        // would inherit whatever this scenario's last `configure logging` left behind.
        LogContext.Snapshot loggingSnapshot = LogContext.snapshot();
        result.setStartTime(System.currentTimeMillis());
        // Use lane name for timeline if available (parallel mode), otherwise use thread info
        String laneName = suite != null ? suite.getCurrentLaneName() : null;
        String threadName;
        if (laneName != null) {
            // Parallel mode: use lane number for consistent timeline
            threadName = laneName;
        } else {
            // Sequential mode or no lane: use thread name/ID
            Thread currentThread = Thread.currentThread();
            threadName = currentThread.getName();
            if (threadName == null || threadName.isEmpty() || "main".equals(threadName) || threadName.isBlank()) {
                threadName = "thread-" + currentThread.threadId();
            }
        }
        result.setThreadName(threadName);

        // the run-unique execution index every event of this scenario carries — an aborted result (next)
        // and a config-error result (below, no ENTER) included
        if (suite != null && result.getExecutionIndex() == 0) {
            result.setExecutionIndex(suite.nextExecutionIndex());
        }
        // Cancelled, or the suite aborted (abortSuiteOnFailure): this scenario does not start
        if (suite != null && (suite.isCancelled() || (suite.isAborted() && featureRuntime.isTopLevel()))) {
            stopped = true;
            result.setEndTime(System.currentTimeMillis());
            if (suite.isCancelled()) {
                // the verdict a never-started scenario still gets: its ENTER and EXIT fire back to back
                result.setCancelled(true);
                result.setStableId(resolveStableId());
                suite.fireEvent(ScenarioRunEvent.enter(this));
                suite.fireEvent(ScenarioRunEvent.exit(this, result));
            } else {
                result.setAborted(true);
            }
            restoreLogContext(loggingSnapshot, outerLogContext, nestedCall, outerRuntime);
            // Returns before the try/finally below, so the client (and a mock config started) has to go back here.
            stopServers();
            releaseHttpClient();
            return result;
        }

        // Config JS failed during init. Report it as a failed step on THIS scenario so everything
        // the config phase produced survives into the report — above all the FeatureResult of a
        // karate.call / karate.callSingle that failed, whose own steps and HTTP traffic are the
        // only way to see WHICH call in a shared-setup chain broke. The config-time log and embeds
        // were already replayed into the fresh LogContext above, so collecting here picks them up.
        if (configError != null) {
            long now = System.currentTimeMillis();
            // The step's text is a label, the error carries the detail: the HTML report, JUnit XML and
            // Cucumber JSON all render the error beside the step, so a full message here reads twice.
            String label = configError instanceof ConfigException ce ? ce.configName + " failed" : "config failed";
            StepResult failure = StepResult.synthetic(label, StepResult.Status.FAILED, now, configError)
                    .rendered(suite, this);
            LogContext ctx = LogContext.get();
            failure.setLog(ctx.collect());
            List<StepResult.Embed> configEmbeds = ctx.collectEmbeds();
            if (configEmbeds != null) {
                for (StepResult.Embed e : configEmbeds) {
                    failure.addEmbed(e);
                }
            }
            List<FeatureResult> configCallResults = executor.drainCallResults();
            if (configCallResults != null && !configCallResults.isEmpty()) {
                failure.setCallResults(configCallResults);
            }
            result.addStepResult(failure);
            result.setEndTime(now);
            stopped = true;
            restoreLogContext(loggingSnapshot, outerLogContext, nestedCall, outerRuntime);
            // Also before the try/finally. A broken karate-config.js sends EVERY scenario in the
            // suite down this path, so missing it leaks one client per scenario in exactly the
            // situation a user re-runs over and over.
            stopServers();
            releaseHttpClient();
            return result;
        }

        boolean scenarioStarted = false;
        // Scenario-lifecycle hooks (beforeScenario/afterScenario) only fire for top-level
        // scenarios so a hook that uses karate.call() does not recurse into the called feature.
        boolean topLevel = featureRuntime == null || featureRuntime.isTopLevel();
        boolean exitFired = false;
        try {
            // Fire SCENARIO_ENTER event
            if (suite != null) {
                boolean proceed = suite.fireEvent(ScenarioRunEvent.enter(this));
                if (!proceed) {
                    // Listener returned false - skip this scenario
                    stopped = true;
                }
            }

            // Invoke beforeScenario hook (if set and listener didn't veto).
            // Note: Since this fires BEFORE Background, a beforeScenario defined inside
            // a Background has no effect on the current scenario - define it in karate-config.js.
            // A hook exception fails the scenario (same convention as a step failure); wrap
            // the hook body in try/catch to suppress. Honors continueOnStepFailure so users in
            // soft-assertion mode can still run scenario steps after a hook failure.
            if (!stopped) {
                scenarioStarted = true;
                // Skip hook in dry-run mode for non-@setup scenarios (V1 parity)
                if (topLevel && !isDryRunSkip()) {
                    Throwable hookError = invokeAndRecordHook(config.getBeforeScenario(), "beforeScenario");
                    if (hookError != null && !config.isContinueOnStepFailure()) {
                        stopped = true;
                    }
                }
            }

            // Use index-based iteration for debug step navigation support
            steps = skipBackground ? scenario.getSteps() : scenario.getStepsIncludingBackground();
            int count = steps.size();
            stepIndex = 0;
            while (stepIndex < count) {
                boolean cancelledNow = suite != null && suite.isCancelled();
                if (stopped || aborted || cancelledNow
                        || (suite != null && suite.isAborted() && featureRuntime.isTopLevel())) {
                    if (cancelledNow && !stopped && !aborted) {
                        result.setCancelled(true);
                    }
                    // Mark remaining steps as skipped
                    while (stepIndex < count) {
                        StepResult sr = StepResult.skipped(steps.get(stepIndex), System.currentTimeMillis());
                        result.addStepResult(sr);
                        stepIndex++;
                    }
                    break;
                }

                currentStep = steps.get(stepIndex);
                stepIndex++;
                // In dry-run mode (parse-only), mark steps SKIPPED — not passed — without executing
                // them, so a dry-run scenario reports as not-executed (ScenarioResult.isSkipped()) rather
                // than a misleading green. A dry-run that shows green is wrong: downstream consumers (the
                // karate-ext trace graph) then derive a mapped-but-unrun requirement as NOTRUN, never a
                // false COVERED. @setup scenarios still execute normally via isDryRunSkip() returning
                // false, so dynamic outlines resolve.
                StepResult sr = isDryRunSkip()
                        ? StepResult.skipped(currentStep, System.currentTimeMillis())
                        : executor.execute(currentStep);
                result.addStepResult(sr);

                // Flush any synthetic steps an out-of-band producer appended while this step ran
                // (LogContext.step) so they land as sibling step rows right after their producing
                // step, in the report and JSONL. A failed appended step makes isFailed() true below.
                List<StepResult> appended = LogContext.get().collectPendingSteps();
                if (appended != null) {
                    for (StepResult ap : appended) {
                        result.addStepResult(ap.rendered(suite, this));
                    }
                }

                if (sr.isCancelled()) {
                    stopped = true;
                    result.setCancelled(true);
                } else if (sr.isFailed()) {
                    boolean softAssert = runStepFailurePipeline(sr);
                    if (softAssert) {
                        // Log the failure but continue execution
                        if (!hasIgnoredFailure) {
                            hasIgnoredFailure = true;
                            firstIgnoredError = sr.getError();
                        }
                    } else {
                        stopped = true;
                        error = sr.getError();
                    }
                }
            }

            // If we have ignored failures and reached the end, fail the scenario
            if (hasIgnoredFailure && error == null) {
                error = firstIgnoredError;
            }
            // the verdict: a scenario whose run was cancelled is cancelled unless it had already failed
            if (suite != null && suite.isCancelled() && !result.isFailed()) {
                result.setCancelled(true);
            }
            // hook and teardown output belongs to the scenario, not to the step that already exited
            currentStep = null;

            // Evaluate backtick scenario name for reports (e.g., `result is ${1+1}`)
            // Must happen BEFORE SCENARIO_EXIT so the event contains the evaluated name
            evaluateScenarioName();

            // Propagate scenario-level abort to the result so reporting can tag it @skipped
            if (aborted) {
                result.setAborted(true);
            }

            // Set end time BEFORE firing SCENARIO_EXIT so the event contains correct duration
            result.setEndTime(System.currentTimeMillis());

            // Capture the author-set __id (a sibling of __row/__num) as the scenario's
            // stable identity while the engine is still live — it overrides the derived
            // slug verbatim on both the SCENARIO_EXIT event and the FEATURE_EXIT payload.
            result.setStableId(resolveStableId());

            // Fire SCENARIO_EXIT event
            exitFired = true;
            if (suite != null) {
                suite.fireEvent(ScenarioRunEvent.exit(this, result));
            }

        } catch (Throwable t) {
            // StepExecutor catches only AssertionError | Exception, so an Error (StackOverflowError,
            // a custom Error) lands here — record it as a failed step or the scenario reads passed.
            error = t;
            stopped = true;
            if (!exitFired) {
                Suite running = featureRuntime != null ? featureRuntime.getSuite() : null;
                StepResult failure = StepResult.synthetic("Scenario execution failed: "
                                + (running != null && running.rendersFailureText() ? running.failureText(t, this) : t),
                        StepResult.Status.FAILED, System.currentTimeMillis(), t).rendered(running, this);
                failure.setLog(LogContext.get().collect());
                result.addStepResult(failure);
                if (aborted) {
                    result.setAborted(true);
                }
                result.setEndTime(System.currentTimeMillis());
                result.setStableId(resolveStableId());
                if (suite != null) {
                    try {
                        suite.fireEvent(ScenarioRunEvent.exit(this, result));
                    } catch (Throwable exitError) {
                        logger.error("SCENARIO_EXIT listener failed: {}", exitError.getMessage());
                    }
                }
            }
        } finally {
            // Note: SCENARIO_EXIT event was already fired above (in the try, or the catch on an escaped Throwable)

            // Report (and drain) the last held perf event before teardown so Gatling receives
            // all HTTP metrics. The deferred model attaches a scenario failure to the last HTTP
            // request; logLastPerfEvent reports whether it actually did. A failure that a called
            // feature already reported is not that of a request sent before the call, but a custom
            // event may have timed the call itself.
            boolean reportedByCallee = !prevPerfEventCustom && result.isPerfFailureReported();
            reportPerfFailure(reportedByCallee ? null : perfFailureMessage());

            // Invoke afterScenario hook - runs on both pass and fail paths so teardown always executes.
            // Must run BEFORE closeChannels/closeDriver: the hook still owns the scenario's
            // resources, so a teardown body can take an error screenshot or drain a channel.
            // Running it after closeDriver() released the driver to the pool meant the hook
            // raced whichever scenario acquired that driver next under parallel execution.
            // Skipped when the scenario never actually started (SCENARIO_ENTER vetoed or suite aborted).
            // A hook exception fails the scenario (same convention as a step failure); wrap the hook
            // body in try/catch to suppress. The primary step error, if any, is preserved as the root
            // cause because the hook's fakeFailure step is appended after existing step results.
            // Skipped for called features (karate.call) so a hook that itself calls a feature
            // does not recurse - matches afterFeature / afterScenarioOutline which also gate on isTopLevel().
            if (scenarioStarted && topLevel && !isDryRunSkip()) {
                Throwable hookError = invokeAndRecordHook(config.getAfterScenario(), "afterScenario");
                if (hookError != null) {
                    // Bump end time since we added a post-scenario step
                    result.setEndTime(System.currentTimeMillis());
                }
                // the drain above already ran, so a perf event the hook captured would stay held
                reportPerfFailure(hookError != null ? perfFailureMessage() : null);
            }

            // Close channels (kafka, grpc, etc.)
            closeChannels();

            // Close driver if it was initialized
            closeDriver();

            // Stop the mock servers this scenario started, after afterScenario so a teardown can still reach them
            stopServers();

            // Release the HTTP client. Every ScenarioRuntime builds its own — including one per
            // karate.call(), so a scenario with 60 calls creates 61 — and until now not one of
            // them was ever closed.
            releaseHttpClient();

            // Handle @fail tag - invert pass/fail result; a cancelled scenario has no verdict to invert
            if (scenario.isFail() && !result.isCancelled()) {
                result.applyFailTag();
            }
            // endTime is set before SCENARIO_EXIT event above; set here only if not yet set (exception path)
            if (result.getEndTime() == 0) {
                result.setEndTime(System.currentTimeMillis());
            }
            // If scenario failed and abortSuiteOnFailure is set, signal suite to abort
            if (result.isFailed() && config.isAbortSuiteOnFailure()
                    && suite != null && featureRuntime.isTopLevel()) {
                suite.abort();
            }
            // Restore the global logging state we snapshotted at scenario entry so any
            // mid-test `configure logging` change does not leak into the next scenario.
            restoreLogContext(loggingSnapshot, outerLogContext, nestedCall, outerRuntime);
        }

        return result;
    }

    /**
     * Tear down this scenario's LogContext on exit. Always restores the global logging
     * snapshot (report threshold, Logback level) taken at entry. Then, for a nested
     * call/callonce, hands the caller back its original thread-local LogContext — keeping
     * the caller's mask and pretty settings alive for its remaining HTTP steps — instead
     * of clearing the thread-local and forcing a mask-less lazy-created one. Top-level
     * scenarios clear, so a pooled thread does not leak this scenario's context.
     */
    private void restoreLogContext(LogContext.Snapshot loggingSnapshot, LogContext outerLogContext,
                                   boolean nestedCall, ScenarioRuntime outerRuntime) {
        loggingSnapshot.restore();
        if (nestedCall) {
            LogContext.set(outerLogContext);
        } else {
            LogContext.clear();
        }
        // Hand the thread back to the caller's scenario (a nested call) or clear it
        // (top-level) so a pooled thread does not leak this scenario as "current".
        if (outerRuntime != null) {
            CURRENT.set(outerRuntime);
        } else {
            CURRENT.remove();
        }
    }

    /**
     * Evaluate a dynamic scenario name as a JS template literal. v1 parity — fires when
     * the name is either:
     * <ul>
     *   <li>wrapped in backticks (already a template literal), e.g. {@code `result is ${1+1}`}, or</li>
     *   <li>contains a {@code ${...}} placeholder anywhere in the name (the typical case —
     *       Gherkin authors don't naturally write backticks). The name is wrapped in
     *       backticks before eval so the placeholder resolves against the JS bindings.</li>
     * </ul>
     * If evaluation fails the original name is kept and a warning is logged to console
     * and appended to the last step's log for report visibility.
     */
    private void evaluateScenarioName() {
        String name = scenario.getName();
        if (name == null) {
            return;
        }
        String trimmed = name.trim();
        boolean wrappedByBackTick = trimmed.length() > 1
                && trimmed.charAt(0) == '`'
                && trimmed.charAt(trimmed.length() - 1) == '`';
        boolean hasPlaceholder = JS_NAME_PLACEHOLDER.matcher(trimmed).find();
        if (!wrappedByBackTick && !hasPlaceholder) {
            return;
        }
        String eval = wrappedByBackTick ? trimmed : "`" + trimmed + "`";
        try {
            Object evaluated = karate.engine.eval(eval);
            if (evaluated != null) {
                scenario.setName(evaluated.toString());
            }
        } catch (Exception e) {
            String warning = "[WARN] Failed to evaluate scenario name '" + trimmed + "': " + e.getMessage();
            logger.warn(warning);
            // Append to last step's log for report visibility
            List<StepResult> steps = result.getStepResults();
            if (!steps.isEmpty()) {
                StepResult lastStep = steps.get(steps.size() - 1);
                lastStep.appendLog(warning);
            }
        }
    }

    private static final java.util.regex.Pattern JS_NAME_PLACEHOLDER =
            java.util.regex.Pattern.compile("\\$\\{.*?}");

    // ========== Execution Context ==========

    /** Text that may be built from run-time data, such as a response body, is parsed on every eval. */
    public Object eval(String expression) {
        return karate.engine.eval(expression);
    }

    /**
     * {@link #eval(String)} for text the test author wrote in a feature: a step, or a part of one
     * such as a table cell. The Suite parses it once.
     */
    Object evalAuthored(String expression) {
        return evalAuthored(Resource.text(expression));
    }

    private Object evalAuthored(Resource resource) {
        return karate.engine.eval(parseAuthored(resource));
    }

    private Node parseAuthored(Resource resource) {
        Suite suite = authoredCache();
        return suite == null ? karate.engine.parseProgram(resource) : suite.program(karate.engine, resource);
    }

    /**
     * What {@link #evalAuthored(String)}, or {@link #evalDocString} when {@code docStringStep} is
     * not null, would evaluate: for a caller that reads the parsed form as well. See {@link #eval(Node)}.
     */
    Node parseAuthored(String expression, io.karatelabs.gherkin.Step docStringStep) {
        return parseAuthored(docStringStep == null ? Resource.text(expression) : docStringResource(expression, docStringStep));
    }

    Object eval(Node program) {
        return karate.engine.eval(program);
    }

    /** The Suite whose parse cache takes author text now, or null: no Suite, or the text is built at run time. */
    private Suite authoredCache() {
        return runtimeText > 0 || featureRuntime == null ? null : featureRuntime.getSuite();
    }

    /** Runs {@code body} with the text it evaluates as a step kept out of the Suite's parse cache. */
    <T> T withRuntimeText(java.util.function.Supplier<T> body) {
        runtimeText++;
        try {
            return body.get();
        } finally {
            runtimeText--;
        }
    }

    /** Evaluates {@code resource} on this scenario's engine, through the Suite's parse cache when there is a Suite. */
    private Object evalProgram(Resource resource) {
        Suite suite = featureRuntime != null ? featureRuntime.getSuite() : null;
        if (suite == null) {
            return karate.engine.eval(resource);
        }
        return karate.engine.eval(suite.program(karate.engine, resource));
    }

    /** {@link #eval(String)}, telling {@code read} what the expression read out of XML. */
    public Object eval(String expression, java.util.function.Consumer<io.karatelabs.js.XmlRead> read) {
        return karate.engine.eval(expression, read);
    }

    /** {@link #evalAuthored(String)}, telling {@code read} what the expression read out of XML. */
    Object evalAuthored(String expression, java.util.function.Consumer<io.karatelabs.js.XmlRead> read) {
        Suite suite = authoredCache();
        if (suite == null) {
            return karate.engine.eval(expression, read);
        }
        return karate.engine.eval(suite.program(karate.engine, Resource.text(expression)), read);
    }

    /**
     * The parsed form of a marker's JS for this scenario's engine, given the marker and its JS; null
     * without a Suite. An expected value can carry markers out of run-time data, such as a response,
     * so only a marker that is one of {@code literal}, the strings of the literal a step wrote as its
     * expected side, comes from the Suite's cache.
     */
    BiFunction<String, String, Node> markerPrograms(Set<String> literal) {
        Suite suite = authoredCache();
        if (suite == null || literal.isEmpty()) {
            return null;
        }
        return (marker, js) -> literal.contains(marker)
                ? suite.program(karate.engine, Resource.text(js))
                : karate.engine.parseProgram(Resource.text(js));
    }

    /** True when text the author wrote, evaluated now, would go to the Suite's parse cache. */
    boolean admitsAuthored() {
        Suite suite = authoredCache();
        return suite != null && suite.debugInterceptor == null;
    }

    /** True while the text being evaluated as a step was built at run time: see withRuntimeText. */
    boolean isRuntimeText() {
        return runtimeText > 0;
    }

    /**
     * Evaluate a JS expression with debug source information from a Gherkin step.
     * Creates an embedded Resource so the JS engine's debug points carry the
     * feature file path and correct line numbers.
     *
     * @param expression the JS expression text
     * @param step       the Gherkin step that contains this expression
     */
    public Object eval(String expression, io.karatelabs.gherkin.Step step) {
        io.karatelabs.common.Resource featureResource = step.getFeature().getResource();
        // step.getLine() is 1-indexed, convert to 0-indexed for the Resource lineOffset
        int lineOffset = step.getLine() - 1;
        io.karatelabs.common.Resource embedded = io.karatelabs.common.Resource.embedded(expression, featureResource, lineOffset);
        return evalAuthored(embedded);
    }

    /**
     * Evaluate text as a Gherkin step against this runtime's variable / HTTP state.
     * Accepts any Karate step prefix ({@code *}, {@code Given}, {@code When}, {@code Then},
     * {@code And}, {@code But}) and prepends {@code "* "} when no prefix is present, so a
     * plain expression like {@code "myFunc('input')"} works too. The synthesized step is
     * marked fake ({@link Step#isFake()}) so listener and interceptor callbacks are
     * skipped.
     */
    public StepResult evalAsStep(String text) {
        long startTime = System.currentTimeMillis();
        String trimmed = text == null ? "" : text.trim();
        boolean hasPrefix = false;
        for (String prefix : Step.PREFIXES) {
            if (trimmed.startsWith(prefix)) {
                hasPrefix = true;
                break;
            }
        }
        if (!hasPrefix) {
            trimmed = "* " + trimmed;
        }
        Step parsed;
        Scenario synthScenario;
        try {
            Resource resource = Resource.text("Feature:\nScenario:\n" + trimmed);
            Feature feature = Feature.read(resource);
            if (feature.getSections().isEmpty()) {
                throw new RuntimeException("no step parsed");
            }
            synthScenario = feature.getSection(0).getScenario();
            if (synthScenario == null || synthScenario.getSteps() == null || synthScenario.getSteps().isEmpty()) {
                throw new RuntimeException("no step parsed");
            }
            parsed = synthScenario.getSteps().get(0);
        } catch (Exception e) {
            Step fakeStep = new Step(scenario, -1);
            return StepResult.failed(fakeStep, startTime, 0, e)
                    .rendered(featureRuntime != null ? featureRuntime.getSuite() : null, this);
        }
        Step fakeStep = new Step(synthScenario, -1);
        fakeStep.setLine(parsed.getLine());
        fakeStep.setEndLine(parsed.getEndLine());
        fakeStep.setPrefix(parsed.getPrefix());
        fakeStep.setKeyword(parsed.getKeyword());
        fakeStep.setText(parsed.getText());
        fakeStep.setDocString(parsed.getDocString());
        fakeStep.setDocStringLine(parsed.getDocStringLine());
        fakeStep.setTable(parsed.getTable());
        fakeStep.setComments(parsed.getComments());
        return withRuntimeText(() -> executor.execute(fakeStep));
    }

    /**
     * Evaluate a JS docstring expression with debug source information.
     * Uses the docstring's actual content start line for precise line mapping.
     */
    public Object evalDocString(String expression, io.karatelabs.gherkin.Step step) {
        return evalAuthored(docStringResource(expression, step));
    }

    private static Resource docStringResource(String expression, io.karatelabs.gherkin.Step step) {
        io.karatelabs.common.Resource featureResource = step.getFeature().getResource();
        int lineOffset = step.getDocStringLine();
        if (lineOffset < 0) {
            // fallback: estimate as 2 lines after the step keyword (step line + """)
            lineOffset = step.getLine(); // 1-indexed, but +1 for """ line makes it 0-indexed equivalent
        }
        String text = alignToSourceLines(expression, featureResource, step.getDocStringLine());
        return io.karatelabs.common.Resource.embedded(text, featureResource, lineOffset);
    }

    /**
     * The parser drops empty lines from a docstring, so every JS line after one would be reported
     * a line too high. Put them back, as empty lines, where the feature file has them. Each
     * non-empty line of the source matches one line of {@code text}, which must therefore have as
     * many lines as the docstring (it may carry a prefix or suffix, like the JSON-like wrapping
     * parens); otherwise {@code text} is returned as is.
     */
    static String alignToSourceLines(String text, io.karatelabs.common.Resource featureResource, int firstLine) {
        if (firstLine < 0 || text.indexOf('\n') < 0) {
            return text;
        }
        String source;
        try {
            source = featureResource.getText();
        } catch (Exception e) {
            return text;
        }
        if (source == null) {
            return text;
        }
        String[] sourceLines = source.replace("\r", "").split("\n", -1);
        String[] lines = text.split("\n", -1);
        if (firstLine >= sourceLines.length) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        int next = 0;
        boolean blankAdded = false;
        for (int i = firstLine; i < sourceLines.length && next < lines.length; i++) {
            if (sourceLines[i].isEmpty()) {
                sb.append('\n');
                blankAdded = true;
            } else {
                sb.append(lines[next++]);
                if (next < lines.length) {
                    sb.append('\n');
                }
            }
        }
        if (next < lines.length) {
            return text; // the source ran out first: not the text this docstring was parsed into
        }
        return blankAdded ? sb.toString() : text;
    }

    /**
     * Built-ins a variable may not take the name of. They have to stay usable everywhere: a
     * {@code def read} would shadow {@code read()} for the rest of the scenario and, were it
     * returned from a call, overwrite the caller's {@code read} too. {@code driver} is left out
     * on purpose: it is only bound for UI tests, and an API test may well name data "driver".
     */
    static final Set<String> RESERVED_VARIABLE_NAMES = Set.of("karate", "read");

    static void checkNotReserved(String name) {
        if (RESERVED_VARIABLE_NAMES.contains(name)) {
            throw new RuntimeException("'" + name + "' is a reserved name: it is a built-in, use another variable name");
        }
    }

    public void setVariable(String name, Object value) {
        checkNotReserved(name);
        assignedVariables.add(name);
        karate.engine.put(name, value);
    }

    /** Bind without recording the name in {@link #assignedVariables} - for re-binding scope a
     *  shared-scope callee merely inherited. */
    public void putUnclaimedVariable(String name, Object value) {
        karate.engine.put(name, value);
    }

    /**
     * Set a "hidden" variable that is accessible in JS but excluded from getAllVariables().
     * Used for internal implementation details like responseBytes, responseType, etc.
     */
    public void setHiddenVariable(String name, Object value) {
        karate.engine.putRootBinding(name, value);
    }

    public Object getVariable(String name) {
        return karate.engine.get(name);
    }

    /**
     * The author-set {@code __id} variable as this scenario's stable identity, or
     * null when unset/blank (the slug then derives from feature path + name). Read
     * once at scenario end while the engine is still live; an opt-in, rename-proof
     * identity an author binds via a {@code * def __id} step or an {@code Examples:}
     * column (so each row pins its own id). Fail-safe: any lookup error falls back
     * to the derived slug rather than breaking event emission. Package-private so
     * {@code karate.scenario.slug} (KarateJsBase) reports the same identity.
     */
    String resolveStableId() {
        Object value;
        try {
            value = karate.engine.get("__id");
        } catch (RuntimeException e) {
            return null;
        }
        if (value == null) {
            return null;
        }
        String id = value.toString();
        return id.isBlank() ? null : id;
    }

    public Map<String, Object> getAllVariables() {
        return new LinkedHashMap<>(karate.engine.getBindings());
    }

    public io.karatelabs.js.Engine getEngine() {
        return karate.engine;
    }

    public HttpRequestBuilder getHttp() {
        return karate.http;
    }

    public KarateJs getKarate() {
        return karate;
    }

    /**
     * Whether a mock should evaluate embedded expressions found in request-derived data.
     * Off by default (request data is treated as inert data); a mock can opt in via the
     * {@code MockServer.Builder} flag or {@code configure requestExpressionsEnabled = true}.
     */
    public boolean isRequestExpressionsEnabled() {
        return requestExpressionsEnabled;
    }

    public void setRequestExpressionsEnabled(boolean requestExpressionsEnabled) {
        this.requestExpressionsEnabled = requestExpressionsEnabled;
    }

    /** Forget all request-derived values; called by the Mock Server at the start of each request. */
    public void clearRequestDerived() {
        if (!requestDerived.isEmpty()) {
            requestDerived.clear();
        }
        if (!requestDerivedStrings.isEmpty()) {
            requestDerivedStrings.clear();
        }
        if (!failedEmbedded.isEmpty()) {
            failedEmbedded.clear();
        }
    }

    /**
     * An embedded expression that was <b>evaluated and threw</b>, keyed by the placeholder text it was
     * left as. {@code StepExecutor} preserves such a placeholder deliberately (the schema-as-template
     * pattern lets the match engine retry it later with the right context) — but a consumer that emits
     * the value instead of matching it never gets that second chance, and the placeholder becomes data.
     *
     * <p>The record is kept <b>here, at the failure</b>, rather than re-derived by inspecting a value
     * later, because the two are not the same question. A {@code #(...)} string in a finished value may
     * be a failed expression, or it may be text that was never an expression at all — echoed request
     * data, or the output of some other expression. Only this side knows which.</p>
     */
    public void recordFailedEmbedded(String placeholder, Exception error) {
        // ...but only for an expression that was the AUTHOR's. With `requestExpressionsEnabled` a mock
        // opts into evaluating request-derived text too, and that text failing is the security guarantee
        // working (the documented RCE payload throws because the Java bridge is off) — not a defect to
        // report. Here the value is still the untransformed original, so provenance is exact; downstream,
        // after a step has extracted or reshaped it, it no longer is.
        if (isRequestDerived(placeholder)) {
            return;
        }
        failedEmbedded.put(placeholder, error);
    }

    /** The error a surviving placeholder failed with, or null if it was never evaluated at all. */
    public Exception failedEmbedded(String placeholder) {
        return failedEmbedded.get(placeholder);
    }

    /** True if any embedded expression was evaluated and threw since the last clear. */
    public boolean hasFailedEmbedded() {
        return !failedEmbedded.isEmpty();
    }

    /** The placeholders recorded as failed — for a consumer whose value is text rather than a tree. */
    public java.util.Set<String> failedEmbeddedKeys() {
        return failedEmbedded.keySet();
    }

    /**
     * Deep-mark a value (and every nested Map/List) as having originated from an untrusted HTTP
     * request, so {@code processEmbeddedExpressions} will leave its {@code #(...)} strings inert.
     * Containers are marked by identity; strings that carry an embedded expression are also
     * remembered by value, so they stay inert after a step extracts them out of the container.
     */
    public void markRequestDerived(Object value) {
        if (value instanceof Map<?, ?> map) {
            if (requestDerived.add(value)) { // add returns false if already present - stops cycles
                for (Object v : map.values()) {
                    markRequestDerived(v);
                }
            }
        } else if (value instanceof List<?> list) {
            if (requestDerived.add(value)) {
                for (Object v : list) {
                    markRequestDerived(v);
                }
            }
        } else if (value instanceof String str) {
            if (str.contains("#(")) { // the only strings processEmbeddedString would ever evaluate
                requestDerivedStrings.add(str);
            }
        } else if (value instanceof org.w3c.dom.Node node) {
            if (requestDerived.add(node)) { // its text too, for a step that turns it into JSON
                markRequestDerived(io.karatelabs.common.Xml.toObject(node));
            }
        }
    }

    /** True if the value was marked by {@link #markRequestDerived}. Free when nothing is marked. */
    public boolean isRequestDerived(Object value) {
        if (!requestDerived.isEmpty() && requestDerived.contains(value)) {
            return true;
        }
        if (!requestDerivedStrings.isEmpty() && value instanceof String str && requestDerivedStrings.contains(str)) {
            return true;
        }
        return mockCaller != null && mockCaller.isRequestDerived(value);
    }

    /** True for a runtime the Mock Server drives, where request data flows in off the wire. */
    public boolean isMock() {
        return karate != null && karate.mockHandler != null;
    }

    // A feature a mock calls is still serving the request: it keeps the mock's switches, sees the
    // mock's request-derived marks (the call arg and inherited variables carry them), and applies
    // the marker policy to its own source. Nested calls chain through here.
    private void inheritMockPosture(ScenarioRuntime mock) {
        mockCaller = mock;
        karate.setMockHandler(mock.karate.mockHandler);
        karate.setJavaBridgeEnabled(mock.karate.javaBridgeEnabled);
        requestExpressionsEnabled = mock.requestExpressionsEnabled;
    }

    /**
     * The policy the match engine applies to expected-side markers ({@code #(..)}, {@code ##(..)},
     * {@code #[] ..}, {@code #? ..}), or null when every marker may see this scenario's variables.
     * A mock that has not opted in via {@code requestExpressionsEnabled} lets a marker run in its
     * engine only when the marker appears verbatim in the feature's text outside comments; any
     * other marker - one off the wire, one built at runtime, one that evaluating a trusted marker
     * produced - runs in a fresh engine where it reaches neither the mock's variables nor
     * {@code karate}. The request-derived marks above cannot carry this decision: a transformation
     * of request text ({@code request.x.trim()}) is a new string with no provenance.
     *
     * <p>Any other scenario applies the same rule to the text of the whole run, since its expected
     * value may be a response or hold a part of one: see {@link #markerPolicy(Object)}.</p>
     */
    public MarkerPolicy markerPolicy() {
        return markerPolicy(null);
    }

    /**
     * {@link #markerPolicy()} for a match step. Outside a mock a marker runs in this scenario's
     * engine when it is a string of {@code written}, the literal the step wrote as its expected
     * side (as parsed: a quoted string loses its escapes), or is verbatim in the {@link AuthorText}
     * of the run. A literal in text built at run time is not one a step wrote.
     *
     * @param written a parsed JSON or XML literal, the set of strings a JS literal wrote, or null
     */
    MarkerPolicy markerPolicy(Object written) {
        if (isMock()) {
            return requestExpressionsEnabled ? null : markerPolicy;
        }
        return written == null || runtimeText > 0 ? authoredMarkers : new AuthoredMarkers(written);
    }

    /**
     * Whether an embedded expression found in a value a mock's JS produced may run: the same
     * rule as the mock's {@link #markerPolicy}, since request text reshaped by JS
     * ({@code 'Hi ' + request.name}) carries no request-derived mark.
     */
    public boolean embeddedTrusted(String token) {
        return !isMock() || requestExpressionsEnabled || markerPolicy.trusted(token);
    }

    /** Text {@code read()} from {@code resource} is the author's, as the feature's own text is: unless the run wrote the file. */
    void addAuthorText(Resource resource, String text) {
        if (authorTexts.isWritten(resource)) {
            return;
        }
        if (!isMock()) {
            authorTexts.add(text);
        } else if (authorTextsAdded.add(text)) {
            // a mock's runtime outlives requests that re-read the same file - append each text once
            authorText().append('\n').append(text);
        }
    }

    /** A JS file that is evaluated is the author's text too. Not for a mock, whose own text is its feature and what it reads as data. */
    void addScriptText(Resource resource) {
        if (!isMock() && !authorTexts.isWritten(resource)) {
            authorTexts.addScript(resource.getText());
        }
    }

    AuthorText getAuthorTexts() {
        return authorTexts;
    }

    private StringBuilder authorText() {
        if (authorText == null) {
            authorText = new StringBuilder(withoutComments(scenario.getFeature().getResource().getText()));
        }
        return authorText;
    }

    private final MarkerPolicy markerPolicy = new MarkerPolicy() {
        @Override
        public boolean trusted(String marker) {
            return authorText().indexOf(marker) != -1;
        }

        @Override
        public RuntimeException untrustedFailure(RuntimeException e) {
            return new RuntimeException(e.getMessage() + " - in a mock, a match marker sees the mock's variables"
                    + " only when written in the feature itself; 'configure requestExpressionsEnabled = true' opts in", e);
        }
    };

    private final class AuthoredMarkers implements MarkerPolicy {

        private final Object written;
        private Set<String> strings;

        AuthoredMarkers(Object written) {
            this.written = written;
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean trusted(String marker) {
            if (authorTexts.holds(marker)) {
                return true;
            }
            if (written == null) {
                return false;
            }
            if (strings == null) {
                strings = written instanceof Set<?> set ? (Set<String>) set
                        : written instanceof org.w3c.dom.Node node ? StepExecutor.xmlLiteralStrings(node)
                        : StepExecutor.literalStrings(written, new java.util.HashSet<>());
            }
            return strings.contains(marker);
        }

        @Override
        public boolean trustedAs(String marker, String writtenAs) {
            return trusted(marker) || trusted(writtenAs);
        }

        @Override
        public RuntimeException untrustedFailure(RuntimeException e) {
            return new RuntimeException(e.getMessage() + " - this match marker is not in the test's own text, so it sees"
                    + " no variables: write it in the step, or in a file loaded by read()", e);
        }

    }

    private final MarkerPolicy authoredMarkers = new AuthoredMarkers(null);

    // a line whose first character is '#' is a comment unless inside a doc string, as the lexer reads it
    static String withoutComments(String text) {
        StringBuilder sb = new StringBuilder();
        boolean docString = false;
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("\"\"\"")) {
                docString = !docString;
            }
            if (docString || !trimmed.startsWith("#")) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * Get the cookie jar for auto-sending cookies on subsequent requests.
     * Returns a map of cookie name to cookie details (value, path, domain, etc.).
     */
    public Map<String, Map<String, Object>> getCookieJar() {
        return cookieJar;
    }

    /**
     * Add cookies from responseCookies to the cookie jar for auto-send.
     * Called after each HTTP response to persist cookies.
     */
    @SuppressWarnings("unchecked")
    public void updateCookieJar(Object responseCookies) {
        if (responseCookies instanceof Map<?, ?> cookies) {
            for (Map.Entry<?, ?> entry : cookies.entrySet()) {
                String name = entry.getKey().toString();
                Object cookieData = entry.getValue();
                if (cookieData instanceof Map<?, ?> data) {
                    // Max-Age=0 is the server deleting the cookie; an absent one is Netty's Long.MIN_VALUE
                    if (data.get(io.karatelabs.http.Cookies.MAX_AGE) instanceof Number age && age.longValue() == 0) {
                        cookieJar.remove(name);
                    } else {
                        cookieJar.put(name, (Map<String, Object>) cookieData);
                    }
                }
            }
        }
    }

    /**
     * Clear the cookie jar (for clearCookies functionality).
     */
    public void clearCookieJar() {
        cookieJar.clear();
    }

    public void configure(String key, Object value) {
        // Delegate to KarateConfig for type-safe storage
        config.configure(key, value);

        // Hand the config over and let the client decide whether any of it matters. Deciding here
        // is what this used to do, from a per-key verdict, and the verdict could be wrong in the
        // direction that does not announce itself: `configure retry` changes the retry count baked
        // into the client at build time but was classified as needing no rebuild, so the new count
        // reached the config and never reached the client. apply() is idempotent by contract (see
        // HttpClient.apply) and returns immediately when nothing it reads changed, so calling it
        // for every key costs a comparison and removes a whole class of that bug.
        karate.client.apply(config);

        // Additional side effects for specific keys
        if ("cookies".equals(key) && value == null) {
            // V1 compatibility: configure cookies = null should also clear the cookie jar
            clearCookieJar();
        }
        if ("charset".equals(key)) {
            // Handle both String charset and null (to disable auto-charset)
            karate.http.charset(value == null ? null : value.toString());
        }

        // When continueOnStepFailure is set to false, check for deferred failures
        if ("continueOnStepFailure".equals(key) && !toBoolean(value) && hasIgnoredFailure) {
            stopped = true;
            error = firstIgnoredError;
        }
    }

    private static boolean toBoolean(Object value) {
        if (value == null) return false;
        if (value instanceof Boolean b) return b;
        return Boolean.parseBoolean(value.toString());
    }

    // ========== KarateJsContext Interface ==========

    @Override
    public ScenarioRuntime getRuntime() {
        return this;
    }

    @Override
    public KarateConfig getConfig() {
        return config;
    }

    public StepExecutor getExecutor() {
        return executor;
    }

    @Override
    public Resource getWorkingDir() {
        return scenario.getFeature().getResource();
    }

    // ========== State Access ==========

    public Scenario getScenario() {
        return scenario;
    }

    public FeatureRuntime getFeatureRuntime() {
        return featureRuntime;
    }

    public ScenarioResult getResult() {
        return result;
    }

    public Step getCurrentStep() {
        return currentStep;
    }

    public boolean isStopped() {
        return stopped;
    }

    public boolean isAborted() {
        return aborted;
    }

    public Throwable getError() {
        return error;
    }

    public void abort() {
        this.aborted = true;
    }

    public void stop() {
        this.stopped = true;
    }

    /**
     * Re-reads the feature from disk and updates step text in place
     * for any steps whose text changed. Returns true if at least one
     * step was updated.
     */
    public boolean hotReload() {
        if (steps == null) {
            return false;
        }
        boolean success = false;
        Feature feature = scenario.getFeature();
        Resource resource = feature.getResource();
        if (resource.getPath() == null) {
            return false; // in-memory resource: nothing to reload from disk
        }
        Feature reloaded = Feature.read(Resource.from(resource.getPath()));
        authorTexts.addFeature(reloaded.getResource());
        for (Step oldStep : steps) {
            Step newStep = reloaded.findStepByLine(oldStep.getLine());
            if (newStep == null) {
                continue;
            }
            String oldText = canonicalStepText(oldStep);
            String newText = canonicalStepText(newStep);
            if (!oldText.equals(newText)) {
                try {
                    oldStep.parseAndUpdateFrom(newText);
                    logger.info("hot reloaded line: {} - {}", newStep.getLine(), newText);
                    success = true;
                } catch (Exception e) {
                    logger.warn("failed to hot reload step: {}", e.getMessage());
                }
            }
        }
        return success;
    }

    private static String canonicalStepText(Step step) {
        String keyword = step.getKeyword();
        String text = step.getText() == null ? "" : step.getText();
        return keyword == null ? text : keyword + " " + text;
    }

    // ========== Debug Step Navigation ==========

    /**
     * Move execution back one step (for debugging).
     * After calling this, the previous step will be re-executed.
     */
    public void stepBack() {
        stopped = false;
        stepIndex -= 2;
        if (stepIndex < 0) {
            stepIndex = 0;
        }
    }

    /**
     * Reset to re-execute the current step (for debugging after hot reload).
     */
    public void stepReset() {
        stopped = false;
        stepIndex--;
        if (stepIndex < 0) {
            stepIndex = 0;
        }
    }

    /**
     * Continue execution from current position (after a pause).
     */
    public void stepProceed() {
        stopped = false;
    }

    /**
     * Get current step index for debugging.
     */
    public int getStepIndex() {
        return stepIndex;
    }

    /**
     * Get total number of steps.
     */
    public int getStepCount() {
        return steps != null ? steps.size() : 0;
    }

    public <T> void setDebugSupport(io.karatelabs.js.RunInterceptor<T> interceptor, io.karatelabs.js.DebugPointFactory<T> factory) {
        this.interceptor = interceptor;
        this.pointFactory = factory;
        karate.engine.setDebugSupport(interceptor, factory);
    }

    public io.karatelabs.js.RunInterceptor<?> getInterceptor() {
        return interceptor;
    }

    public io.karatelabs.js.DebugPointFactory<?> getPointFactory() {
        return pointFactory;
    }

    public void setSkipBackground(boolean skipBackground) {
        this.skipBackground = skipBackground;
    }

    public boolean isSkipBackground() {
        return skipBackground;
    }

    // ========== Failure Pipeline ==========

    /**
     * Centralised failure handler. Runs in order:
     * <ol>
     *   <li>Built-in defaults (driver {@code screenshotOnFailure}).</li>
     *   <li>User {@code configure onStepFailure} hook with an info map exposing
     *       {@code embed} / {@code proceed} / {@code stop} callbacks.</li>
     *   <li>{@link ErrorRunEvent} on the {@link Suite} bus.</li>
     * </ol>
     * Returns the resolved soft-assert decision: {@code true} → soft-assert this
     * failure, {@code false} → hard-stop. If the hook called neither
     * {@code info.proceed()} nor {@code info.stop()}, falls back to the static
     * {@code configure continueOnStepFailure} flag.
     *
     * <p>Only fires at the innermost failure: when the failed step is a
     * {@code call} whose callee already ran this pipeline (signalled by
     * {@link StepResult#hasCallResults()}), the built-in screenshot and user
     * hook are skipped to avoid duplicate work. {@link ErrorRunEvent} still
     * fires so observers always see the failure.
     *
     * <p>Built-in defaults and the user hook each catch their own exceptions
     * and warn-log; a buggy hook or a dead browser must never escalate into a
     * second scenario failure.
     */
    private boolean runStepFailurePipeline(StepResult sr) {
        boolean innermost = !sr.hasCallResults();
        if (innermost) {
            captureScreenshotOnFailure(sr);
        }
        FailureDecision decision = new FailureDecision();
        if (innermost) {
            invokeOnStepFailureHook(sr, decision);
        }
        fireErrorEvent(sr);
        return decision.resolve(config.isContinueOnStepFailure());
    }

    /**
     * Built-in {@code screenshotOnFailure}: when a driver is active and the
     * option is enabled (default true), capture a PNG and attach it directly
     * to the failed step. Any failure during capture is swallowed.
     *
     * <p>The enabled flag is resolved from the live {@code configure driver}
     * map first, falling back to the driver instance's frozen options. This
     * lets per-scenario overrides take effect under pooled-driver reuse, where
     * the driver instance's options reflect creation-time config not the
     * current scenario's.
     */
    private void captureScreenshotOnFailure(StepResult sr) {
        if (driver == null || driver.isTerminated()) {
            return;
        }
        try {
            if (!isScreenshotOnFailureEnabled()) {
                return;
            }
            byte[] bytes = driver.failureScreenshot();
            if (bytes != null && bytes.length > 0) {
                sr.addEmbed(new StepResult.Embed(bytes, "image/png", "screenshot.png"));
            }
        } catch (Throwable t) {
            logger.warn("screenshotOnFailure: capture failed, continuing: {}", logText(t));
        }
    }

    @SuppressWarnings("rawtypes")
    private boolean isScreenshotOnFailureEnabled() {
        Object cfg = config.getDriverConfig();
        if (cfg instanceof Map map && map.containsKey("screenshotOnFailure")) {
            Object v = map.get("screenshotOnFailure");
            return v == null || Boolean.parseBoolean(String.valueOf(v));
        }
        try {
            return driver.getOptions().isScreenshotOnFailure();
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * Invoke the {@code configure onStepFailure} hook with a single info-map
     * argument. The map exposes failure metadata plus three JS-callable
     * methods (embed / proceed / stop) bound to {@code sr} and {@code decision}.
     */
    private void invokeOnStepFailureHook(StepResult sr, FailureDecision decision) {
        Object hookRef = config.getOnStepFailure();
        if (!(hookRef instanceof JavaCallable callable)) {
            return;
        }
        try {
            Map<String, Object> info = buildStepFailureInfo(sr, decision);
            callable.call(null, new Object[]{info});
        } catch (Throwable t) {
            logger.warn("onStepFailure hook threw, continuing: {}", logText(t));
        }
    }

    /** What a log line says of a failure raised while one is handled: as the run renders failure text, if it does. */
    private String logText(Throwable t) {
        Suite suite = featureRuntime == null ? null : featureRuntime.getSuite();
        return suite != null && suite.rendersFailureText() ? suite.failureText(t, this) : t.toString();
    }

    private Map<String, Object> buildStepFailureInfo(StepResult sr, FailureDecision decision) {
        Map<String, Object> info = new LinkedHashMap<>();
        // the step's text as the run writes it: the hook can attach or log what it is given
        info.put("error", sr.getErrorMessage());
        Step step = sr.getStep();
        if (step != null) {
            Map<String, Object> stepInfo = new LinkedHashMap<>();
            stepInfo.put("line", step.getLine());
            stepInfo.put("text", step.getText());
            stepInfo.put("prefix", step.getPrefix());
            info.put("step", stepInfo);
        }
        info.put("scenarioName", scenario == null ? null : scenario.getName());
        if (scenario != null && scenario.getFeature() != null) {
            info.put("featureName", scenario.getFeature().getName());
        }
        info.put("embed", (io.karatelabs.js.JavaInvokable) args -> {
            if (args.length < 1 || args[0] == null) {
                return null;
            }
            byte[] bytes = io.karatelabs.core.KarateJsUtils.convertToBytes(args[0]);
            String mime = args.length > 1 && args[1] != null
                    ? args[1].toString()
                    : io.karatelabs.core.KarateJsUtils.detectMimeType(args[0]);
            String name = args.length > 2 && args[2] != null ? args[2].toString() : null;
            sr.addEmbed(new StepResult.Embed(bytes, mime, name));
            return null;
        });
        info.put("proceed", (io.karatelabs.js.JavaInvokable) args -> {
            decision.proceed();
            return null;
        });
        info.put("stop", (io.karatelabs.js.JavaInvokable) args -> {
            decision.stop();
            return null;
        });
        return info;
    }

    private void fireErrorEvent(StepResult sr) {
        Suite suite = featureRuntime == null ? null : featureRuntime.getSuite();
        if (suite == null) {
            return;
        }
        // @report=false scenarios are designed to keep sensitive content out of
        // every reporting surface (HTML, JSONL). Skipping the bus fire here is
        // the cheapest way to honor that contract — the failure still counts,
        // it just doesn't surface raw error text to listeners.
        if (reportDisabled) {
            return;
        }
        try {
            suite.fireEvent(ErrorRunEvent.of(sr, this));
        } catch (Throwable t) {
            logger.warn("ErrorRunEvent dispatch failed, continuing: {}", logText(t));
        }
    }

    /**
     * Tracks whether the {@code onStepFailure} hook explicitly chose a
     * soft-assert / hard-stop outcome. Last call wins; if neither is called,
     * {@link #resolve(boolean)} returns the supplied static-config default.
     */
    private static final class FailureDecision {

        private Boolean override;

        void proceed() {
            override = Boolean.TRUE;
        }

        void stop() {
            override = Boolean.FALSE;
        }

        boolean resolve(boolean configDefault) {
            return override == null ? configDefault : override;
        }
    }

    // ========== Driver Support ==========

    /**
     * Get the browser driver, initializing it lazily if needed.
     * Requires driver to be configured via `configure driver = { ... }`.
     *
     * @return the Driver instance
     * @throws RuntimeException if driver is not configured
     */
    public Driver getDriver() {
        // user-triggered driver.quit() leaves the instance terminated but still bound to this
        // runtime; release it back to the pool before re-init or the slot leaks and subsequent
        // grid-style runs (multiple browsers per scenario) deadlock once the pool fills
        if (driver != null && driver.isTerminated()) {
            closeDriver();
        }
        if (driver == null) {
            driver = initDriver();
        }
        return driver;
    }

    /**
     * Initialize the browser driver from configuration.
     */
    @SuppressWarnings("unchecked")
    private Driver initDriver() {
        Object driverConfig = config.getDriverConfig();
        if (driverConfig == null) {
            throw new RuntimeException("driver not configured - use: * configure driver = { type: 'chrome' }");
        }

        Map<String, Object> configMap = null;
        if (driverConfig instanceof Map) {
            configMap = new java.util.HashMap<>((Map<String, Object>) driverConfig);
        } else {
            configMap = new java.util.HashMap<>();
        }

        // Check if a driver provider is configured at Suite level
        io.karatelabs.driver.DriverProvider provider = null;
        if (featureRuntime != null && featureRuntime.getSuite() != null) {
            provider = featureRuntime.getSuite().getDriverProvider();
            // Default userDataDir to <buildDir>/karate-temp/chrome-<uuid> if not explicitly set
            // Uses buildDir (target or build) as sibling to karate-reports, not inside it
            if (!configMap.containsKey("userDataDir")) {
                java.nio.file.Path tempDir = java.nio.file.Path.of(
                        io.karatelabs.common.FileUtils.getBuildDir(),
                        "karate-temp",
                        "chrome-" + java.util.UUID.randomUUID().toString().substring(0, 8));
                configMap.put("userDataDir", tempDir.toAbsolutePath().toString());
            }
        }

        // stop:false is a debug-only flag — bypass the driver pool so the instance
        // we hand out isn't recycled or auto-closed by the pool's lifecycle.
        boolean stopFlag = !Boolean.FALSE.equals(configMap.get("stop"));
        if (!stopFlag && provider != null) {
            logger.warn("configure driver = {{ stop: false }} — bypassing driver pool;"
                    + " browser will be left running on scenario exit (debug use only)");
            provider = null;
        }

        // Determine driver type and parse scope
        String driverType = (String) configMap.getOrDefault("type", "chrome");
        boolean isW3c = io.karatelabs.driver.w3c.W3cBrowserType.isW3cType(driverType);
        // a custom provider (including a PooledDriverProvider subclass) owns its type vocabulary
        boolean builtInDispatch = provider == null
                || provider.getClass() == io.karatelabs.driver.PooledDriverProvider.class;
        if (builtInDispatch && !isW3c && !"chrome".equals(driverType)) {
            throw new RuntimeException(unsupportedDriverTypeMessage(driverType));
        }

        if (isW3c) {
            io.karatelabs.driver.w3c.W3cDriverOptions w3cOptions = io.karatelabs.driver.w3c.W3cDriverOptions.fromMap(configMap);
            this.driverScope = w3cOptions.getScope();
        } else {
            CdpDriverOptions cdpOptions = CdpDriverOptions.fromMap(configMap);
            this.driverScope = cdpOptions.getScope();
        }

        Driver driver;
        if (provider != null) {
            // Use provider to acquire driver (provider is now backend-generic)
            driver = provider.acquire(this, configMap);
            driverFromProvider = true;
            logger.info("Acquired driver from provider for scenario: {} (scope: {})", scenario.getName(), driverScope);
        } else {
            // Create driver directly (fallback, shouldn't happen with default pool)
            if (isW3c) {
                logger.info("Starting W3C WebDriver: type={}", driverType);
                driver = io.karatelabs.driver.w3c.W3cDriver.start(configMap);
            } else {
                CdpDriverOptions cdpOptions = CdpDriverOptions.fromMap(configMap);
                String wsUrl = cdpOptions.getWebSocketUrl();
                if (wsUrl != null && !wsUrl.isEmpty()) {
                    logger.info("Connecting to existing browser: {}", wsUrl);
                    driver = CdpDriver.connect(wsUrl, cdpOptions);
                } else {
                    logger.info("Starting browser with options: headless={}", cdpOptions.isHeadless());
                    driver = CdpDriver.start(cdpOptions);
                }
            }
            driverFromProvider = false;
        }

        karate.engine.putRootBinding("driver", driver);

        DriverApi.bindJsHelpers(karate.engine, driver);

        return driver;
    }

    static String unsupportedDriverTypeMessage(String type) {
        StringBuilder sb = new StringBuilder("unsupported driver type: '").append(type).append("'");
        if ("android".equals(type) || "ios".equals(type) || "winappdriver".equals(type)) {
            sb.append(" - native app automation (Appium / WinAppDriver) is not supported in Karate v2");
        }
        sb.append(", supported types: chrome");
        for (io.karatelabs.driver.w3c.W3cBrowserType bt : io.karatelabs.driver.w3c.W3cBrowserType.values()) {
            sb.append(", ").append(bt.getKarateType());
        }
        return sb.toString();
    }

    /**
     * Register a channel for lifecycle management. Called by karate.channel().
     * The channel's afterScenario() will be called when the scenario ends.
     */
    public void registerChannel(Channel channel) {
        if (channels == null) {
            channels = new ArrayList<>();
        }
        channels.add(channel);
    }

    /**
     * Invoke a lifecycle hook (beforeScenario / afterScenario) if it is a callable.
     * Returns null on success or no-op; returns the Throwable on failure.
     * Exceptions are always logged WARN (callers decide whether to surface as a scenario failure).
     */
    private Throwable invokeHook(Object hookRef, String hookName) {
        if (!(hookRef instanceof JavaCallable callable)) {
            return null;
        }
        try {
            callable.call(null);
            return null;
        } catch (Exception e) {
            logger.warn("{} hook failed: {}", hookName,
                    Suite.failureText(featureRuntime != null ? featureRuntime.getSuite() : null, e, this));
            return e;
        }
    }

    /**
     * Run a lifecycle hook and append a synthetic StepResult describing the invocation
     * to the scenario's step list so it renders in the HTML report alongside regular
     * Gherkin steps. The synthetic step carries any karate.call() results produced inside
     * the hook (via the same buffer real steps use) plus the hook's log / embed output.
     * Returns null when there is no callable hook configured or the hook passed; returns
     * the Throwable so callers can apply the existing stop/continue semantics.
     */
    private Throwable invokeAndRecordHook(Object hookRef, String hookName) {
        if (!(hookRef instanceof JavaCallable)) {
            return null;
        }
        long startTime = System.currentTimeMillis();
        long startNanos = System.nanoTime();
        // No explicit reset of call-results / log / embed buffers here. Each step's
        // collectLogsAndEmbeds already drains those buffers as part of its normal lifecycle,
        // so by afterScenario the buffers are naturally empty. For beforeScenario specifically,
        // anything karate-config.js produced (karate.log, karate.embed, karate.call /
        // karate.callSingle) sits in those buffers — preserving them means the hook's
        // synthetic step absorbs that config-time output instead of dropping it.
        LogContext ctx = LogContext.get();

        Throwable err = invokeHook(hookRef, hookName);

        long durationNanos = System.nanoTime() - startNanos;
        StepResult.Status status = err == null ? StepResult.Status.PASSED : StepResult.Status.FAILED;
        StepResult sr = StepResult.hook(hookName, status, startTime, durationNanos, err)
                .rendered(featureRuntime != null ? featureRuntime.getSuite() : null, this);
        List<FeatureResult> calls = executor.drainCallResults();
        if (calls != null && !calls.isEmpty()) {
            sr.setCallResults(calls);
        }
        String log = ctx.collect();
        if (log != null && !log.isEmpty()) {
            sr.setLog(log);
        }
        List<StepResult.Embed> embeds = ctx.collectEmbeds();
        if (embeds != null) {
            for (StepResult.Embed e : embeds) {
                sr.addEmbed(e);
            }
        }
        result.addStepResult(sr);
        return err;
    }

    /**
     * Hand this scenario's HTTP client back to whoever made it.
     *
     * <p>Routed through the factory rather than calling {@code close()} directly: the factory is
     * the only thing that knows whether the client is per-scenario or shared, and this interface
     * exists so a caller can supply a pooled one. Skipped entirely when the KarateJs was handed
     * in — that client belongs to the caller, exactly as an inherited driver does.
     *
     * <p>Teardown, so it never fails the scenario: a release error is logged and swallowed. It is
     * idempotent, because the paths that reach it are not mutually exclusive: {@code call()}'s
     * finally is the main one, but a runtime that never reaches that try — an early return here,
     * or a construction site that evaluates without calling — has to release too, or it mints a
     * client that nothing ever hands back.
     */
    void releaseHttpClient() {
        if (featureRuntime != null && featureRuntime.getSuite() != null) {
            featureRuntime.getSuite().unregister(this);
        }
        if (!ownsHttpClient || httpClientReleased || karate == null || karate.client == null) {
            return;
        }
        httpClientReleased = true;
        try {
            httpClientFactory.release(karate.client);
        } catch (Exception e) {
            logger.warn("error releasing http client: {}", e.getMessage());
        }
    }

    /** A mock server {@code karate.start()} opened for this top-level scenario (its Background, steps, config, or a
     *  feature it called): stopped when the scenario ends, see {@code KarateJs.ServerOwner}. */
    void ownServer(MockServer server) {
        if (servers == null) {
            servers = new ArrayList<>();
        }
        servers.add(server);
    }

    /** Teardown like {@link #releaseHttpClient()}, and reached from the same places: never fails the scenario,
     *  idempotent. */
    void stopServers() {
        if (servers == null) {
            return;
        }
        Suite suite = featureRuntime != null ? featureRuntime.getSuite() : null;
        for (MockServer server : servers) {
            if (suite != null && !suite.releaseServer(server)) {
                continue;
            }
            try {
                server.stopAndWait();
            } catch (RuntimeException e) {
                logger.warn("mock server on port {} did not stop: {}", server.getPort(), e.getMessage());
            }
        }
        servers = null;
    }

    private void closeChannels() {
        if (channels == null) {
            return;
        }
        for (Channel channel : channels) {
            try {
                channel.afterScenario();
            } catch (Exception e) {
                logger.warn("error closing channel: {}", e.getMessage());
            }
        }
        channels = null;
    }

    /**
     * Close or release the driver if it was initialized.
     * If driver came from a provider, release it back to the provider.
     * Otherwise, close it directly.
     */
    private void closeDriver() {
        if (driver == null) {
            return;
        }

        // Don't close inherited driver - the owner (caller scenario) will close it
        if (driverInherited) {
            driver = null;
            return;
        }

        // configure driver = { stop: false } — leave the browser running for DOM
        // inspection. Skips both direct quit() and the pool's release(). Note that
        // a leaked driver here loses one slot from the pool's accounting; that's
        // accepted because stop:false is a single-scenario debug flag.
        try {
            if (!driver.getOptions().isStop()) {
                logger.warn("driver.stop=false — leaving browser running, scenario will not close it: {}",
                        scenario.getName());
                driver = null;
                return;
            }
        } catch (Exception e) {
            logger.debug("could not read driver options for stop check: {}", e.getMessage());
        }

        // Shared-scope called feature: propagate the driver up to the caller scenario
        // immediately so sibling scenarios in this same called feature can inherit it
        // via the normal inheritDriverFromCaller path. Without this, scenario N+1 in a
        // multi-scenario called feature can't see scenario N's driver — it falls
        // through to PooledDriverProvider.acquire() and deadlocks if the pool is full.
        // A driver quit here is not propagated, so it falls through to release.
        if (featureRuntime != null && featureRuntime.isSharedScope()
                && featureRuntime.getCallerScenario() != null && !driver.isTerminated()) {
            featureRuntime.getCallerScenario().setDriverFromCallee(this);
            driver = null;
            return;
        }

        if (driverFromProvider) {
            // Release back to provider
            io.karatelabs.driver.DriverProvider provider = null;
            if (featureRuntime != null && featureRuntime.getSuite() != null) {
                provider = featureRuntime.getSuite().getDriverProvider();
            }
            if (provider != null) {
                try {
                    provider.release(this, driver);
                    logger.debug("Released driver to provider for scenario: {}", scenario.getName());
                } catch (Exception e) {
                    logger.warn("Error releasing driver to provider: {}", e.getMessage());
                }
            }
        } else {
            // Close directly
            try {
                driver.quit();
            } catch (Exception e) {
                logger.warn("Error closing driver: {}", e.getMessage());
            }
        }
        driver = null;
    }

    /**
     * Get the driver without initializing it.
     * Returns null if driver has not been initialized.
     * Used for checking if driver exists without side effects.
     */
    public Driver getDriverIfPresent() {
        return driver;
    }

    /** Whether a {@code karate.channel()} was registered on this scenario (closed at scenario end). */
    public boolean hasChannels() {
        return channels != null && !channels.isEmpty();
    }

    /**
     * Get the driver scope ("scenario" or "caller").
     */
    public String getDriverScope() {
        return driverScope;
    }

    /**
     * Check if driver scope is "caller" (V1-style propagation).
     */
    public boolean isCallerScope() {
        return "caller".equals(driverScope);
    }

    /**
     * Set driver from a callee feature (upward propagation).
     * When callee has scope: "caller", driver propagates to the caller
     * so it can be used after the call returns.
     */
    public void setDriverFromCallee(ScenarioRuntime callee) {
        if (callee.driver != null && !callee.driver.isTerminated()) {
            if (driver != null && driver != callee.driver && driver.isTerminated()) {
                closeDriver();
            }
            this.driver = callee.driver;
            this.driverFromProvider = callee.driverFromProvider;
            this.driverInherited = false; // This scenario now owns the driver
            // Mark callee's driver as inherited so it doesn't close
            callee.driverInherited = true;
            logger.debug("Driver propagated from callee to caller");
            // Copy driver-related root bindings from callee
            Map<String, Object> calleeRootBindings = callee.karate.engine.getRootBindings();
            for (var entry : calleeRootBindings.entrySet()) {
                String key = entry.getKey();
                // Skip karate/read/match - they belong to this context
                if (!"karate".equals(key) && !"read".equals(key) && !"match".equals(key)) {
                    karate.engine.putRootBinding(key, entry.getValue());
                }
            }
        }
    }

    // ========== Signal/Listen Mechanism ==========

    /**
     * Set the listen result (called by karate.signal()).
     * Triggers any waiting listen() call to complete.
     */
    public void setListenResult(Object result) {
        this.listenResult = result;
        this.listenLatch.countDown();
    }

    /**
     * Wait for a signal with timeout.
     * Returns the signaled result or throws on timeout.
     */
    public Object waitForListenResult(long timeoutMs) {
        try {
            if (listenLatch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                Object result = listenResult;
                // Reset for potential reuse
                listenResult = null;
                listenLatch = new CountDownLatch(1);
                return result;
            }
            throw new RuntimeException("listen timed out after " + timeoutMs + "ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("listen interrupted", e);
        }
    }

    /**
     * Get the current listen result without waiting.
     */
    public Object getListenResult() {
        return listenResult;
    }

    // ========== Performance Testing (Gatling Integration) ==========

    /**
     * Check if performance mode is enabled.
     * When true, HTTP request timing is reported via PerfHook.
     */
    public boolean isPerfMode() {
        return featureRuntime != null
                && featureRuntime.getSuite() != null
                && featureRuntime.getSuite().isPerfMode();
    }

    /**
     * Get the PerfHook for reporting performance events.
     *
     * @return the PerfHook or null if not in perf mode
     */
    public PerfHook getPerfHook() {
        if (featureRuntime != null && featureRuntime.getSuite() != null) {
            return featureRuntime.getSuite().getPerfHook();
        }
        return null;
    }

    /**
     * Capture a performance event for the HTTP request (or custom operation) just completed.
     * <p>
     * This implements the "deferred reporting" pattern from v1:
     * - The previous event is reported first (if any)
     * - The new event is held until the next perf event or scenario end
     * - This allows assertion failures to be attributed to the preceding HTTP request
     *
     * @param event the performance event to capture
     */
    public void capturePerfEvent(PerfEvent event) {
        // Report the previous event (if any) without failure
        logLastPerfEvent(null);
        // Hold this event for later
        prevPerfEvent = event;
        prevPerfEventCustom = false;
    }

    /**
     * Log (report) the last captured performance event.
     * <p>
     * Called:
     * 1. Before each new HTTP request (to report the previous one)
     * 2. At scenario end (to report the final request, with any failure message)
     * <p>
     * If failureMessage is non-null, the event is marked as failed.
     *
     * @param failureMessage the failure message (null if successful)
     * @return true if a <em>failed</em> event was reported — i.e. the failure was carried by a
     *         real (HTTP or custom) perf event. False if there was no held event or it was reported as OK.
     *         The caller uses this to decide whether a scenario failure still needs a synthetic
     *         perf event (a failure before the first HTTP request would otherwise vanish).
     */
    public boolean logLastPerfEvent(String failureMessage) {
        if (prevPerfEvent == null) {
            return false;
        }
        if (!isPerfMode()) {
            prevPerfEvent = null;
            return false;
        }
        // Mark as failed if there's a failure message
        boolean failed = failureMessage != null;
        if (failed) {
            prevPerfEvent.setFailed(true);
            prevPerfEvent.setMessage(failureMessage);
        }
        // Report to PerfHook
        PerfHook hook = getPerfHook();
        if (hook != null) {
            hook.reportPerfEvent(prevPerfEvent);
        }
        prevPerfEvent = null;
        return failed;
    }

    /**
     * The KO message for this scenario's failure, or null if it has not failed: file:line + step
     * text + the reason's first line, so it names both <em>where</em> and <em>why</em>, matching
     * the failure log. Deliberately not the full match diff: Gatling groups its errors table by
     * this string.
     */
    private String perfFailureMessage() {
        if (!result.isFailed()) {
            return null;
        }
        String display = result.getPerfFailureMessage();
        return display != null ? display : "scenario failed";
    }

    /**
     * Drain the held perf event, marking it KO with {@code failureMessage} if non-null. If the
     * scenario failed but no perf event carried the failure — it failed before its first
     * request, or via a non-HTTP step — synthesize one so the failure still surfaces as a
     * Gatling KO instead of vanishing. Top-level only: a called feature's failure propagates to
     * its caller, which reports it — unless an event in the called feature already carried it
     * (avoids double KOs).
     */
    private void reportPerfFailure(String failureMessage) {
        if (logLastPerfEvent(failureMessage)) {
            result.setPerfFailureReported(true);
        }
        if (failureMessage != null && !result.isPerfFailureReported()
                && isPerfMode() && featureRuntime != null && featureRuntime.isTopLevel()) {
            reportSyntheticFailurePerfEvent(failureMessage);
            result.setPerfFailureReported(true);
        }
    }

    /**
     * Report a synthetic failed perf event for a scenario that failed without an HTTP request to
     * attach the failure to — e.g. a bad {@code path}/{@code def}/{@code match} before the first
     * call. Without this, such failures never reach Gatling's StatsEngine (no HTTP request → no
     * deferred event to flag), so they vanish from the load report's KO count even though the
     * scenario clearly failed. The event is named after the feature so these aggregate per
     * feature, distinct from the URI-pattern names used for real requests.
     */
    private void reportSyntheticFailurePerfEvent(String failureMessage) {
        PerfHook hook = getPerfHook();
        if (hook == null) {
            return;
        }
        long start = result.getStartTime();
        long end = result.getEndTime();
        if (end < start) {
            end = start;
        }
        String name = scenario.getFeature().getResource().getRelativePath();
        PerfEvent event = new PerfEvent(start, end, name, 0);
        event.setFailed(true);
        event.setMessage(failureMessage);
        hook.reportPerfEvent(event);
    }

    /**
     * Capture a custom performance event (for non-HTTP operations like DB, gRPC).
     * <p>
     * Held exactly like an HTTP event (see {@link #capturePerfEvent(PerfEvent)}), so a failure
     * after it — e.g. in the operation it timed — marks it KO.
     *
     * @param name      the event name
     * @param startTime start time in epoch milliseconds
     * @param endTime   end time in epoch milliseconds
     */
    public void captureCustomPerfEvent(String name, long startTime, long endTime) {
        if (!isPerfMode()) {
            return;
        }
        capturePerfEvent(new PerfEvent(startTime, endTime, name, 200));
        prevPerfEventCustom = true;
    }

}
