/*
 * The MIT License
 *
 * Copyright 2026 Karate Labs Inc.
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

import io.karatelabs.common.Resource;
import io.karatelabs.js.DebugPointFactory;
import io.karatelabs.js.Engine;
import io.karatelabs.js.RunInterceptor;
import io.karatelabs.parser.Node;
import io.karatelabs.parser.ParserException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SuiteProgramCacheTest {

    static Engine engine(boolean leadingFunctionExpression) {
        Engine engine = new Engine();
        engine.setLeadingFunctionExpression(leadingFunctionExpression);
        return engine;
    }

    @Test
    void sameSourceSharesOneTree() {
        Suite suite = TestUtils.createTestSuite();
        Node first = suite.program(engine(true), Resource.text("a + 1"));
        assertSame(first, suite.program(engine(true), Resource.text("a + 1")));
        assertNotSame(first, suite.program(engine(true), Resource.text("a + 2")));
    }

    @Test
    void parserSettingIsPartOfTheKey() {
        Suite suite = TestUtils.createTestSuite();
        String src = "function(x){ return x }";
        Node leading = suite.program(engine(true), Resource.text(src));
        assertNotNull(leading);
        assertThrows(ParserException.class, () -> suite.program(engine(false), Resource.text(src)));
        Node plain = suite.program(engine(false), Resource.text("x + 1"));
        assertNotSame(plain, suite.program(engine(true), Resource.text("x + 1")));
    }

    @Test
    void fileAndLineArePartOfTheKey(@TempDir Path dir) {
        Suite suite = TestUtils.createTestSuite();
        Resource a = Resource.from(dir.resolve("a.feature"), dir);
        Resource b = Resource.from(dir.resolve("b.feature"), dir);
        String src = "karate.log('x')";
        Node a3 = suite.program(engine(true), Resource.embedded(src, a, 3));
        assertSame(a3, suite.program(engine(true), Resource.embedded(src, a, 3)));
        assertNotSame(a3, suite.program(engine(true), Resource.embedded(src, b, 3)));
        assertNotSame(a3, suite.program(engine(true), Resource.embedded(src, a, 7)));
        assertNotSame(a3, suite.program(engine(true), Resource.text(src)));
    }

    @Test
    void parseErrorsAreNotCached() {
        Suite suite = TestUtils.createTestSuite();
        assertThrows(ParserException.class, () -> suite.program(engine(true), Resource.text("a +")));
        assertThrows(ParserException.class, () -> suite.program(engine(true), Resource.text("a +")));
    }

    @Test
    void storesNoMoreThanTheBound() {
        Suite suite = TestUtils.createTestSuite();
        Engine engine = engine(true);
        for (int i = 0; i < Suite.MAX_PROGRAMS; i++) {
            suite.program(engine, Resource.text("v" + i));
        }
        Node kept = suite.program(engine, Resource.text("v0"));
        assertSame(kept, suite.program(engine, Resource.text("v0")));
        Node over = suite.program(engine, Resource.text("over"));
        assertNotNull(over);
        assertNotSame(over, suite.program(engine, Resource.text("over")), "full: parsed, not stored");
    }

    @Test
    void notSharedUnderADebugger() {
        RunInterceptor<Object> interceptor = point -> RunInterceptor.Action.PROCEED;
        DebugPointFactory<Object> factory = (type, line, sourcePath, source, jsContext) -> new Object();
        Suite suite = TestUtils.testBuilder().debugSupport(interceptor, factory).buildSuite();
        Node first = suite.program(engine(true), Resource.text("a + 1"));
        assertNotSame(first, suite.program(engine(true), Resource.text("a + 1")));
    }

    // The same JS step twice in each file, and on other lines in the second file. Each run must
    // report its own line: one file's tree, or another scenario's, would name the wrong one.
    static final String FEATURE = """
            Feature: %s
            %s
            Scenario Outline: outline <n>
            * (function(){ try { nope.y } catch (e) { karate.set('stack', e.stack) } })()
            * match stack contains '<eval>:%d:'
            Examples:
            | n |
            | 1 |
            | 2 |

            Scenario: plain
            * (function(){ try { nope.y } catch (e) { karate.set('stack', e.stack) } })()
            * match stack contains '<eval>:%d:'
            """;

    static String feature(String name, int padding) {
        return FEATURE.formatted(name, "# padding\n".repeat(padding), 4 + padding, 12 + padding);
    }

    @Test
    void sameStepReportsItsOwnFileAndLine(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.feature"), feature("a", 0));
        Files.writeString(dir.resolve("b.feature"), feature("b", 3));
        SuiteResult result = TestUtils.testBuilder()
                .path(dir.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .parallel(1);
        assertEquals(6, result.getScenarioCount());
        assertTrue(result.isPassed(), () -> result.getErrors().toString());
    }

}
