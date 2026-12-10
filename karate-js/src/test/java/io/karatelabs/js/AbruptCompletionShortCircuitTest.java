package io.karatelabs.js;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Once a sub-expression has thrown, nothing after it in the same expression may run.
 *
 * <p>This was wrong in six places and was invisible in all of them, because the throw still
 * surfaced: the exception a caller saw was correct, and only the side effects along the way gave
 * it away. Three of the six went further and <b>invoked the function anyway</b> — an argument
 * expression failed, and the callee ran regardless, which for anything with real side effects (an
 * HTTP call in a Karate step, say) is not a cosmetic difference.</p>
 *
 * <p>Each case appends a letter as it evaluates, so the assertion is the trace and not the value:
 * {@code b()} records its letter and throws, {@code ok()} records its letter and returns.</p>
 */
class AbruptCompletionShortCircuitTest extends EvalBase {

    /** {@code b} throws after recording, {@code ok} records and returns, {@code s} is the trace. */
    private static final String SETUP =
            "var s = ''; function b(t) { s += t; throw 'x' } function ok(t) { s += t; return 1 } ";

    private void trace(String expected, String expression) {
        assertEquals(expected, eval(SETUP + "try { " + expression + " } catch (e) { } s"));
    }

    @Test
    void aThrownLeftOperandStopsTheRightOne() {
        trace("L", "b('L') + ok('R')");
        trace("L", "b('L') * ok('R')");
        trace("L", "b('L') instanceof ok('R')");
    }

    @Test
    void aThrownElementStopsTheRestOfAnArrayLiteral() {
        trace("L", "[b('L'), ok('R')]");
    }

    @Test
    void aThrownValueStopsTheRestOfAnObjectLiteral() {
        trace("L", "({ a: b('L'), c: ok('R') })");
    }

    @Test
    void aThrownArgumentStopsTheRestOfTheArgumentsAndTheCallItself() {
        trace("L", "(function f(x, y) { s += 'F' })(b('L'), ok('R'))");
    }

    @Test
    void aThrownArgumentStopsAConstructorCall() {
        trace("L", "new (function C(x) { s += 'C' })(b('L'))");
    }

    @Test
    void aThrownSpreadArgumentStopsTheCall() {
        trace("L", "(function f() { s += 'F' })(...[b('L')])");
    }

    @Test
    void aThrownLeftOperandStopsACommaExpression() {
        trace("L", "(b('L'), ok('R'))");
    }

    /**
     * The cases that were already right, kept so a future change to the guards above cannot
     * quietly make one of them evaluate too much — or too little.
     */
    @Test
    void theShortCircuitingFormsAreUnchanged() {
        trace("L", "b('L') ? ok('T') : ok('F')");
        trace("L", "b('L') && ok('R')");
        trace("L", "`${b('L')}${ok('R')}`");
        trace("L", "if (b('L')) { s += 'T' } else { s += 'F' }");
        trace("L", "while (b('L')) { s += 'B' }");
        trace("L", "for (var i = b('L'); i < 2; i++) { s += 'B' }");
        trace("L", "switch (b('L')) { case 1: s += 'C' }");
        trace("L", "b('L').foo");
        trace("L", "({})[b('L')]");
    }

    /** And an expression that does not throw still evaluates all of itself. */
    @Test
    void aCleanExpressionStillEvaluatesEverything() {
        trace("LR", "ok('L') + ok('R')");
        trace("LR", "[ok('L'), ok('R')]");
        trace("LRF", "(function f(x, y) { s += 'F' })(ok('L'), ok('R'))");
    }

    // ------------------------------------------------------------------ the error itself

    /** Everything above is about side effects; from here on the error that surfaces is asserted too. */
    private static final String ERROR_SETUP = SETUP
            + "var v = 'kept'; function f() { throw new Error('boom') } function h() { return f } "
            + "var bad = { toString() { throw new Error('boom') } }; "
            + "var o = { a: 1, get g() { throw new Error('boom') } }; "
            + "class T { constructor() { throw new Error('boom') } } ";

    /** The statement ends in the error {@code f} threw, with nothing recorded and {@code v} as it was. */
    private void boom(String... statements) {
        for (String statement : statements) {
            assertEquals("Error: boom||kept", eval(ERROR_SETUP + "var r = 'no error'; try { " + statement
                    + "\n } catch (e) { r = e.name + ': ' + e.message } r + '|' + s + '|' + v"), statement);
        }
    }

    @Test
    void aMemberReadKeepsTheErrorItsBaseThrew() {
        boom("f().x", "f()['x']", "f()[ok('K')]", "f()?.x", "f()?.[ok('K')]", "f().x.y.z", "h()().x",
                "(ok, f()).x", "typeof f().x", "f().x.y = ok('R')", "(() => f().x)()",
                "(function() { return f().x })()");
        // a getter or a constructor that threw, and an operator's result
        boom("o.g.x", "o.g['x']", "new T().x", "(bad + '').length");
    }

    @Test
    void aMemberReadKeepsTheErrorItsKeyThrew() {
        boom("o[f()]", "o[f()].y", "o?.[f()].y", "null[f()]", "o[bad].x");
        boom("(class extends T { static r() { return super[f()].x } }).r()",
                "(class extends T { static r() { return super[f()](ok('A')) } }).r()");
    }

    @Test
    void aPrivateMemberReadKeepsTheErrorItsBaseThrew() {
        boom("(class { #p = 1; static r() { return f().#p } }).r()",
                "(class { #p = 1; static r() { return #p in f() } }).r()");
    }

    @Test
    void aCallKeepsTheErrorItsCalleeThrew() {
        boom("f()()", "f()(ok('A'))", "(f())()", "f().x()", "f()['x'](ok('A'))", "o[f()](ok('A'))",
                "o.g(ok('A'))", "new (f())(ok('A'))", "new (f())", "new o.g()", "f()?.(ok('A'))");
        boom("f()`t`", "f()`${ok('A')}`", "f().x`${ok('A')}`", "o.g`${ok('A')}`");
    }

    /** A finally block turns a thrown Java exception into a pending error too: same rule. */
    @Test
    void anErrorThatPassedThroughFinallyIsKept() {
        boom("(function() { try { f() } finally { v = 'kept' } })().x",
                "(function() { try { f() } finally { v = 'kept' } })()()");
    }

    @Test
    void aPatternKeepsTheErrorItsSourceThrew() {
        boom("var {x} = f()", "let [x] = f()", "const {x} = f(), y = ok('D')", "var {x} = o.g",
                "var {x: {y} = f()} = {}", "var [[y] = f()] = []", "({x: {y} = f()} = {})",
                "(function({x} = f()) { ok('B') })()", "for (let {z: {y} = f()} of [{}]) ok('B')");
    }

    @Test
    void iterationKeepsTheErrorItsSourceThrew() {
        boom("for (var z of f()) ok('B')", "for (const z of f().x) ok('B')", "for (var z in f().x) ok('B')",
                "[...f()]", "[...f(), ok('E')]", "ok(...f())", "new T(...f())");
    }

    @Test
    void anOperatorKeepsTheErrorItsRightOperandThrew() {
        boom("1n + f()", "1n * f()", "o instanceof f()");
        // and converts neither operand
        trace("L", "({ toString() { s += 'C' } }) + b('L')");
        trace("L", "({ valueOf() { s += 'C' } }) - b('L')");
        trace("L", "({ valueOf() { s += 'C' } }) ** b('L')");
        trace("L", "({ valueOf() { s += 'C' } }) & b('L')");
    }

    @Test
    void nothingIsBoundWhenTheInitializerThrew() {
        boom("var v = f()", "var {v = f()} = {}", "var [v = f()] = []", "[v = f()] = []", "({x: v = f()} = {})",
                "var {[bad]: v} = {}");
        assertEquals("undefined", eval(ERROR_SETUP + "try { var w = f() } catch (e) { } typeof w"));
        assertEquals("c5", eval(ERROR_SETUP + "for (let i = 0; i < 2; i++) { "
                + "try { let k = i ? 5 : f(); s += k } catch (e) { s += 'c' } } s"));
    }

    @Test
    void aFunctionBodyDoesNotRunWhenAParameterThrew() {
        boom("(function(a = f(), c = ok('D')) { v = 'body' })()", "(function({g}, c = ok('D')) { v = 'body' })(o)",
                "(function(a = f()) { return 5 })()");
    }

    @Test
    void fieldsAreNotInitializedWhenSuperThrew() {
        boom("new (class extends T { a = ok('F') })()",
                "new (class extends T { a = ok('F'); constructor() { super(); ok('B') } })()",
                "new (class { a = f(); constructor() { v = 'body' } })()");
    }

    @Test
    void aThrownComputedKeyStopsTheRestOfAnObjectLiteral() {
        boom("({ get [f()]() { }, c: v = 'next' })", "({ [f()]: ok('V') })");
    }

    @Test
    void theTagOfATemplateEvaluatesBeforeItsSubstitutions() {
        trace("TS", "(ok('T'), function() { })`${ok('S')}`");
    }

    /** {@code return()} on a generator suspended inside an expression is an abrupt completion as well. */
    @Test
    void aGeneratorReturnEndsTheExpressionItIsSuspendedIn() {
        for (String expression : new String[]{"(yield).x", "(yield)[ok('K')]", "(yield)(ok('A'))", "ok(yield)",
                "ok(...yield)", "[yield, ok('E')]", "[...yield]", "({ a: yield, c: ok('P') })", "(yield) + ok('R')",
                "1n - (yield)", "o instanceof (yield)", "var {x} = yield", "var x = yield, y = ok('D')",
                "[v = yield] = []", "for (var z of yield) ok('B')", "throw yield"}) {
            assertEquals("3|true||kept", eval(ERROR_SETUP + "var it = (function*() { " + expression + " })(); it.next(); "
                    + "var r = it.return(3); r.value + '|' + r.done + '|' + s + '|' + v"), expression);
        }
    }

    /** An unresolvable name raises a ReferenceError of its own, so it shows evaluation that a call would not. */
    @Test
    void nothingIsResolvedPastAThrow() {
        boom("f(), missing", "var {x = f()} = {}, y = missing", "try { throw {} } catch ({x = f()}) { missing }",
                "do { } while (f(), missing)", "throw (f(), missing)", "v += (f(), missing)", "[f(), missing]",
                "ok(f(), missing)", "({ a: f(), b: missing })", "`${f()}${missing}`");
    }

    @Test
    void anIteratorStepThatThrewBindsNothing() {
        String failing = "var it = { [Symbol.iterator]() { return this }, next() { throw new Error('boom') } }; ";
        boom(failing + "var [v] = it", failing + "[v] = it", failing + "[...v] = it", failing + "[, v] = it",
                "[v] = { [Symbol.iterator]() { return this }, get next() { throw new Error('boom') } }");
    }

    @Test
    void anErrorRaisedWhileClosingAnIteratorDoesNotReplaceTheOneThatClosedIt() {
        for (String body : new String[]{"null.x", "throw 5", "return 5"}) {
            String it = "var it = { [Symbol.iterator]() { return this }, next() { return { done: false } }, "
                    + "return() { " + body + " } }; ";
            boom(it + "var [x = f()] = it", it + "for (var z of it) f()");
        }
    }

    @Test
    void aReturnStatementKeepsTheValueAGeneratorWasReturnedWith() {
        for (String expression : new String[]{"yield", "(yield).x", "[yield]"}) {
            assertEquals(3, eval("var it = (function*() { return " + expression + " })(); it.next(); it.return(3).value"), expression);
        }
    }

    @Test
    void aLoopWhoseInitializerThrewStillExitsItsContext() {
        for (String loop : new String[]{"for (let i = f(); ;) { }", "for (let i = null.x; ;) { }", "for (var z of f()) { }"}) {
            Engine e = new Engine();
            int[] depth = {0};
            e.setListener(new ContextListener() {
                @Override
                public void onEvent(Event event) {
                    if (event.type == EventType.CONTEXT_ENTER) depth[0]++;
                    if (event.type == EventType.CONTEXT_EXIT) depth[0]--;
                }
            });
            e.eval("try { null.x } catch (e) { }");
            int balance = depth[0];
            depth[0] = 0;
            // no function call here: what a call leaves is not this test's business
            e.eval("var o = { get g() { throw 1 } }; try { " + loop.replace("f()", "o.g") + " } catch (e) { }");
            assertEquals(balance, depth[0], loop);
        }
    }

    @Test
    void aFailedLexicalInitializerLeavesTheEngineUsable() {
        Engine e = new Engine();
        e.eval("function f() { throw new Error('boom') } let kept = 1");
        for (String script : new String[]{"let q = f()", "let kept = f()"}) {
            EngineException thrown = org.junit.jupiter.api.Assertions.assertThrows(EngineException.class, () -> e.eval(script));
            org.junit.jupiter.api.Assertions.assertTrue(thrown.getMessage().contains("boom"), thrown.getMessage());
        }
        assertEquals(1, e.eval("kept"));
        assertEquals(2, e.eval("let q = 2; q"));
        // the slot-frame path, from a function's second call on
        assertEquals("c,c,c,5", e.eval("function g(n) { try { let k = n ? 5 : f(); return k } catch (e) { return 'c' } } "
                + "[g(0), g(0), g(0), g(1)].join()"));
    }

    @Test
    void aCatchParameterThatFailsToBindStillRunsTheFinally() {
        assertEquals(1, eval("var n = 0; try { try { throw null } catch ({x}) { } finally { n++ } } catch (e) { } n"));
    }

    @Test
    void anIteratorThatFailedToStepIsNotClosed() {
        for (String step : new String[]{"return 0", "null.x", "throw 5"}) {
            String it = "var closed = 0, it = { [Symbol.iterator]() { return this }, next() { " + step + " }, "
                    + "return() { closed++; return { } } }; ";
            assertEquals(0, eval(it + "try { var [x] = it } catch (e) { } closed"), step);
            assertEquals(0, eval(it + "try { for (var x of it) { } } catch (e) { } closed"), step);
        }
    }

    @Test
    void aLoopTestDoesNotRunAgainAfterAThrowingIncrement() {
        assertEquals(1, eval("function f() { throw 7 } var n = 0; "
                + "try { for (let i = 0; (++n, i < 1); f()) { let c = () => i } } catch (e) { } n"));
    }

}
