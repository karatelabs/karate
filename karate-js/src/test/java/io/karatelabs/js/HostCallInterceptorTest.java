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

    private static Throwable rootCause(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }

}
