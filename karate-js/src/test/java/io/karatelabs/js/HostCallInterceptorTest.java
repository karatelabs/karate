package io.karatelabs.js;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Each call JS places to a host function goes through the engine's {@link HostCallInterceptor}. */
@Timeout(20)
class HostCallInterceptorTest {

    private Engine engine;
    private final List<String> calls = new ArrayList<>();
    private final List<String> thrown = new ArrayList<>();
    private boolean refuse;

    @BeforeEach
    void setUp() {
        engine = new Engine();
        engine.put("host", (JavaInvokable) args -> {
            if ("boom".equals(args[0])) {
                throw new IllegalStateException("boom");
            }
            return "ran:" + args[0];
        });
        engine.put("ns", (SimpleObject) name -> (JavaInvokable) args -> name + ":" + args[0]);
        engine.setHostCallInterceptor((fn, context, args) -> {
            if (refuse) {
                throw new IllegalStateException("refused");
            }
            calls.add(String.valueOf(args[0]));
            try {
                return fn.call(context, args);
            } catch (RuntimeException e) {
                thrown.add(e.getMessage());
                throw e;
            }
        });
    }

    @Test
    void testACallWrittenInTheScriptIsIntercepted() {
        assertEquals("ran:a", engine.eval("host('a')"));
        assertEquals("verb:b", engine.eval("ns.verb('b')"));
        assertEquals("verb:c", engine.eval("var f = ns.verb; f('c')"));
        assertEquals(List.of("a", "b", "c"), calls);
    }

    @Test
    void testAThrowIsSeenBeforeTheScriptCatchesIt() {
        assertEquals("caught", engine.eval("try { host('boom') } catch (e) { 'caught' }"));
        assertEquals("caught", engine.eval("await Promise.resolve().then(() => host('boom')).catch(() => 'caught')"));
        assertEquals("caught", engine.eval("async function f() { await null; host('boom') }\nawait f().catch(() => 'caught')"));
        assertEquals(List.of("boom", "boom", "boom"), thrown);
    }

    @Test
    void testCallbackAndForwardedCallsAreIntercepted() {
        assertEquals("ran:then", engine.eval("await Promise.resolve('then').then(host)"));
        assertEquals("ran:call", engine.eval("host.call(null, 'call')"));
        assertEquals("ran:apply", engine.eval("host.apply(null, ['apply'])"));
        assertEquals("ran:bound", engine.eval("host.bind(null, 'bound')()"));
        assertEquals("ran:reflect", engine.eval("Reflect.apply(host, null, ['reflect'])"));
        engine.eval("setTimeout(host, 1, 'timer')");
        assertEquals(List.of("then", "call", "apply", "bound", "reflect", "timer"), calls);
    }

    @Test
    void testARefusalIsTheCallsError() {
        refuse = true;
        EngineException e = assertThrows(EngineException.class, () -> engine.eval("host('a')"));
        assertEquals("refused", rootCause(e).getMessage());
        assertEquals("refused", engine.eval("try { ns.verb('b') } catch (e) { e.message }"));
        assertEquals(List.of(), calls);
    }

    @Test
    void testScriptFunctionsAndBuiltInsAreNotHostCalls() {
        assertEquals(3, engine.eval("function add(a, b) { return a + b }\nadd(1, 2)"));
        assertEquals("[1]", engine.eval("JSON.stringify([1])"));
        assertEquals(List.of(), calls);
    }

    @Test
    void testNoInterceptorCallsDirectly() {
        engine.setHostCallInterceptor(null);
        assertEquals("ran:a", engine.eval("host('a')"));
        assertEquals(List.of(), calls);
    }

    /** Each way a script reaches a host function: every one runs {@code host} at least once. */
    private static final String[] ROUTES = {
            // written calls
            "host('x')", "host?.('x')", "ns.verb('x')", "ns.verb?.('x')", "ns['verb']('x')", "host`x`", "(0, host)('x')",
            "[host][0]('x')", "({f: host}).f('x')", "host(...['x'])",
            // forwarded calls
            "host.call(null, 'x')", "host.apply(null, ['x'])", "host.bind(null, 'x')()", "host.bind(null).bind(null)('x')",
            "Reflect.apply(host, null, ['x'])", "Function.prototype.call.call(host, null, 'x')",
            "Function.prototype.apply.call(host, null, ['x'])",
            // accessors
            "var o = {}; Object.defineProperty(o, 'p', {get: host}); o.p",
            "var o = {}; Object.defineProperty(o, 'p', {set: host}); o.p = 1",
            "var o = Object.create({}, {p: {get: host}}); o.p",
            "var o = {}; Object.defineProperties(o, {p: {get: host}}); o.p",
            // array built-ins
            "[1].forEach(host)", "[1].map(host)", "[1].filter(host)", "[1].find(host)", "[1].findIndex(host)",
            "[1].findLast(host)", "[1].findLastIndex(host)", "[1].some(host)", "[1].every(host)", "[1, 2].reduce(host)",
            "[1, 2].reduceRight(host)", "[1].flatMap(host)", "[2, 1].sort(host)", "[2, 1].toSorted(host)",
            "Array.from([1], host)", "Array.from({length: 1}, host)", "[1].forEach(host.bind(null))",
            "Array.prototype.forEach.call([1], host)", "new Uint8Array([1]).forEach(host)", "new Uint8Array([1]).map(host)",
            "new Uint8Array([2, 1]).sort(host)", "Uint8Array.from([1], host)",
            "Object.groupBy([1], host)", "Map.groupBy([1], host)",
            // collections
            "new Map([[1, 2]]).forEach(host)", "new Set([1]).forEach(host)", "new Map().getOrInsertComputed(1, host)",
            "new URLSearchParams('a=1').forEach(host)", "new Set([1]).union({size: 1, has: () => true, keys: host})",
            "new Set([1]).isSubsetOf({size: 1, has: host, keys: () => [1].values()})",
            "Map.prototype.set = host; new Map([[1, 2]])", "Set.prototype.add = host; new Set([1])",
            "WeakMap.prototype.set = host; new WeakMap([[{}, 2]])", "WeakSet.prototype.add = host; new WeakSet([{}])",
            // strings and JSON
            "'a'.replace('a', host)", "'aa'.replaceAll('a', host)", "'a'.replace(/a/, host)", "'aa'.replace(/a/g, host)",
            "JSON.stringify({a: 1}, host)", "JSON.stringify({toJSON: host})", "JSON.stringify({a: {toJSON: host}})",
            "JSON.parse('{\"a\": 1}', host)",
            // conversions
            "'' + {toString: host}", "`${{toString: host}}`", "String({toString: host})", "1 + {valueOf: host}",
            "+{valueOf: host}", "({[Symbol.toPrimitive]: host}) + ''", "[{toString: host}].join()",
            "({toString: host}).toLocaleString()", "new Date(0).toJSON.call({toISOString: host})", "'' + ns",
            // iteration
            "[...{[Symbol.iterator]: host}]", "for (var v of {[Symbol.iterator]: host}) { }",
            "var [a] = {[Symbol.iterator]: host}", "Array.from({[Symbol.iterator]: host})",
            "new Set({[Symbol.iterator]: host})", "for (var v of {[Symbol.iterator]: () => ({next: host})}) { break }",
            "var [a] = {[Symbol.iterator]: () => ({next: () => ({value: 1, done: false}), return: host})}",
            "function* g() { yield* {[Symbol.iterator]: () => ({next: host})} } g().next()",
            // promises and timers
            "new Promise(host)", "Promise.resolve('x').then(host)", "Promise.reject('x').catch(host)",
            "Promise.reject('x').then(null, host)", "Promise.resolve('x').finally(host)", "Promise.try(host)",
            "Promise.resolve({then: host})", "await {then: host}", "(async () => { await {then: host} })()",
            "new Promise(r => r({then: host}))", "Promise.all([{then: host}])", "Promise.race([{then: host}])",
            "Promise.allSettled([{then: host}])", "Promise.any([{then: host}])",
            "(async () => { await null; host('x') })()", "setTimeout(host, 1)", "setImmediate(host)",
            "queueMicrotask(host)", "var t = setInterval(() => { clearInterval(t); host('x') }, 1)",
            // the function handed to Java and back
            "relay(host)('x')", "[1].forEach(relay(host))"};

    @Test
    void testEveryRouteToAHostFunctionIsIntercepted() {
        int[] inside = {0};
        int[] ran = {0};
        List<String> direct = new ArrayList<>();
        List<String> unreached = new ArrayList<>();
        String[] route = {null};
        JavaInvokable host = args -> {
            ran[0]++;
            if (inside[0] == 0) {
                direct.add(route[0]);
            }
            return 1;
        };
        for (String js : ROUTES) {
            engine = new Engine();
            engine.setAsyncWaitTimeout(java.time.Duration.ofMillis(200));
            engine.put("host", JsFunction.named("host", host));
            engine.put("ns", (SimpleObject) name -> host);
            engine.put("relay", (JavaInvokable) args -> Engine.toJava(args[0]));
            engine.setHostCallInterceptor((fn, context, args) -> {
                inside[0]++;
                try {
                    return fn.call(context, args);
                } finally {
                    inside[0]--;
                }
            });
            route[0] = js;
            ran[0] = 0;
            try {
                engine.eval(js);
            } catch (RuntimeException e) {
                // what the route does with the host function's answer is its own business
            }
            if (ran[0] == 0) {
                unreached.add(js);
            }
        }
        assertEquals(List.of(), unreached, "a route that never reached the host function proves nothing");
        assertEquals(List.of(), direct, "reached the host function past the interceptor");
    }

    @Test
    void testAnActivationLeftInACallWhenItsEvalEndedStartsNoFurtherCall() throws Exception {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch returned = new java.util.concurrent.CountDownLatch(1);
        List<Object> ran = new java.util.concurrent.CopyOnWriteArrayList<>();
        engine = new Engine();
        engine.setAsyncTeardownTimeout(java.time.Duration.ofMillis(50));
        engine.put("stuck", (JavaInvokable) args -> {
            ran.add(args[0]);
            entered.countDown();
            boolean interrupted = false;
            while (true) {
                try {
                    release.await();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            returned.countDown();
            return interrupted;
        });
        Thread eval = Thread.ofVirtual().start(() -> {
            try {
                engine.eval("(async () => { await null; [1, 2, 3].forEach(stuck) })(); 0");
            } catch (RuntimeException e) {
                // the interrupt below ends it
            }
        });
        entered.await();
        eval.interrupt();
        eval.join();
        assertEquals(true, engine.isPoisoned());
        release.countDown();
        returned.await();
        assertEquals(List.of(1), ran);
    }

    /** The only places engine code invokes a callable directly: the intercepted call itself, and two wrappers
     *  that are reached through it. */
    private static final List<String> DIRECT_CALLS = List.of(
            "Interpreter.java: ? hostCalls.call(fn, context, args) : callable.call(context, args);",
            "Interpreter.java: return callable.call(context, args);",
            "JsBuiltinMethod.java: return delegate.call(context, args);",
            "JsFunction.java: return fn.call(context, args);");

    @Test
    void testEngineCodeCallsACallableOnlyThroughTheInterceptedCall() throws Exception {
        java.util.regex.Pattern call = java.util.regex.Pattern.compile("(?<!Interpreter)\\.call\\(");
        List<String> found = new ArrayList<>();
        try (java.util.stream.Stream<java.nio.file.Path> files =
                     java.nio.file.Files.list(java.nio.file.Path.of("src/main/java/io/karatelabs/js"))) {
            for (java.nio.file.Path file : files.sorted().toList()) {
                for (String line : java.nio.file.Files.readAllLines(file)) {
                    String code = line.strip();
                    if (!code.startsWith("*") && !code.startsWith("/") && call.matcher(code.split(" // ")[0]).find()) {
                        found.add(file.getFileName() + ": " + code);
                    }
                }
            }
        }
        assertEquals(DIRECT_CALLS, found, "place the call with Interpreter.call, which the host-call interceptor sees");
    }

    private static Throwable rootCause(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }

}
