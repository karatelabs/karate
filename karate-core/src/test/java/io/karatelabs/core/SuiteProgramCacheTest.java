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
    void storesNoMoreThanTheSourceSizeBound() {
        Suite suite = TestUtils.createTestSuite();
        Engine engine = engine(true);
        String comment = "/*" + "x".repeat((int) (Suite.MAX_PROGRAM_CHARS * 2 / 5)) + "*/ ";
        Node first = suite.program(engine, Resource.text(comment + 1));
        Node second = suite.program(engine, Resource.text(comment + 2));
        assertSame(first, suite.program(engine, Resource.text(comment + 1)));
        assertSame(second, suite.program(engine, Resource.text(comment + 2)));
        Node over = suite.program(engine, Resource.text(comment + 3));
        assertNotSame(over, suite.program(engine, Resource.text(comment + 3)), "full: parsed, not stored");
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

    @Test
    void jsFileSharesOneTreeUntilItChanges(@TempDir Path dir) throws Exception {
        Suite suite = TestUtils.createTestSuite();
        Path js = dir.resolve("helper.js");
        Files.writeString(js, "function(){ return 1 }");
        Node first = suite.program(engine(true), Resource.from(js, dir));
        assertSame(first, suite.program(engine(true), Resource.from(js, dir)));
        Files.writeString(js, "function(){ return 2 }");
        assertNotSame(first, suite.program(engine(true), Resource.from(js, dir)));
    }

    @Test
    void fileIsPartOfTheKey(@TempDir Path dir) throws Exception {
        Suite suite = TestUtils.createTestSuite();
        Path js = dir.resolve("helper.js");
        Files.writeString(js, "function(){ return 1 }");
        Resource file = Resource.from(js, dir);
        // same text, path and line, but not a file: its errors print <eval> instead of the path
        Resource notAFile = Resource.embedded(file.getText(), file, 0);
        assertNotSame(suite.program(engine(true), file), suite.program(engine(true), notAFile));
    }

    // The same JS doc string in two files, on other lines in the second one.
    static final String DOC_STRING_FEATURE = """
            Feature: %s
            %s
            Scenario Outline: outline <n>
            * eval
            \"""
            try { nope.y } catch (e) { karate.set('stack', e.stack) }
            \"""
            * match stack contains '<eval>:%d:'
            Examples:
            | n |
            | 1 |
            | 2 |

            Scenario: plain
            * eval
            \"""
            try { nope.y } catch (e) { karate.set('stack', e.stack) }
            \"""
            * match stack contains '<eval>:%d:'
            """;

    @Test
    void sameDocStringReportsItsOwnFileAndLine(@TempDir Path dir) throws Exception {
        for (String name : new String[]{"a", "b"}) {
            int padding = name.equals("a") ? 0 : 3;
            Files.writeString(dir.resolve(name + ".feature"), DOC_STRING_FEATURE.formatted(
                    name, "# padding\n".repeat(padding), 6 + padding, 17 + padding));
        }
        SuiteResult result = TestUtils.testBuilder()
                .path(dir.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .parallel(1);
        assertEquals(6, result.getScenarioCount());
        assertTrue(result.isPassed(), () -> result.getErrors().toString());
    }

    // The same text in a/helper.js and b/helper.js, and a/helper.js read from two features.
    // A stack frame names the line the function starts on.
    static final String HELPER = """
            // a helper
            // that throws
            function() {
              try { nope.y } catch (e) { return e.stack }
            }
            """;

    static final String HELPER_FEATURE = """
            Feature: %s

            Scenario: read
            * def stack = call read('helper.js')
            * match stack contains '%s/helper.js:3:'

            Scenario: karate.call
            * def stack = karate.call('helper.js')
            * match stack contains '%s/helper.js:3:'
            """;

    @Test
    void sameJsFileReportsItsOwnFileAndLine(@TempDir Path dir) throws Exception {
        for (String folder : new String[]{"a", "b"}) {
            Files.createDirectories(dir.resolve(folder));
            Files.writeString(dir.resolve(folder + "/helper.js"), HELPER);
        }
        Files.writeString(dir.resolve("a/one.feature"), HELPER_FEATURE.formatted("one", "a", "a"));
        Files.writeString(dir.resolve("a/two.feature"), HELPER_FEATURE.formatted("two", "a", "a"));
        Files.writeString(dir.resolve("b/three.feature"), HELPER_FEATURE.formatted("three", "b", "b"));
        SuiteResult result = TestUtils.testBuilder()
                .path(dir.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .parallel(1);
        assertEquals(6, result.getScenarioCount());
        assertTrue(result.isPassed(), () -> result.getErrors().toString());
    }

    @Test
    void rewrittenJsFileIsReadAgain(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("rewrite.feature"), """
                Feature: rewrite

                Scenario: a feature rewrites a helper and reads it again
                * karate.write('function(){ return 1 }', 'value.js')
                * def first = call read('value.js')
                * karate.write('function(){ return 2 }', 'value.js')
                * def second = call read('value.js')
                * match first == 1
                * match second == 2
                """);
        SuiteResult result = TestUtils.testBuilder()
                .path(dir.resolve("rewrite.feature").toString())
                .workingDir(dir)
                .outputDir(dir)
                .parallel(1);
        assertTrue(result.isPassed(), () -> result.getErrors().toString());
    }

    @Test
    void eachReadOfAJsFileGetsItsOwnClosure(@TempDir Path dir) throws Exception {
        // the state is created when the file is evaluated, so only a fresh evaluation resets it
        Files.writeString(dir.resolve("counter.js"), """
                (function() {
                  var n = 0;
                  return function() { n = n + 1; return n };
                })()
                """);
        String scenario = """

                Scenario: %s
                * def next = read('counter.js')
                * def other = read('counter.js')
                * match next() == 1
                * match next() == 2
                * match other() == 1
                """;
        Files.writeString(dir.resolve("counter.feature"),
                "Feature: counter\n" + scenario.formatted("first") + scenario.formatted("second"));
        SuiteResult result = TestUtils.testBuilder()
                .path(dir.resolve("counter.feature").toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .parallel(1);
        assertEquals(2, result.getScenarioCount());
        assertTrue(result.isPassed(), () -> result.getErrors().toString());
    }

    @Test
    void sameMatchStepReadsEachXmlDocument(@TempDir Path dir) throws Exception {
        // one actual side and marker text for every row: what the path read must be that row's
        Files.writeString(dir.resolve("xml.feature"), """
                Feature: xml

                Scenario Outline: row <n>
                * def min = <min>
                * def doc = <doc>
                * match doc.order.item.id == '<expected>'
                * match doc.order.total == '#? _ > min'
                Examples:
                | n | min | doc                                                     | expected    |
                | 1 | 1   | <order><item><id>1</id></item><total>2</total></order> | #present    |
                | 2 | 5   | <order><total>6</total></order>                         | #notpresent |
                | 3 | 3   | <order><item><id>3</id></item><total>4</total></order> | #? _ == "3" |
                | 4 | 1   | <order><item/><total>2</total></order>                  | #notpresent |
                """);
        SuiteResult result = TestUtils.testBuilder()
                .path(dir.resolve("xml.feature").toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .parallel(1);
        assertEquals(4, result.getScenarioCount());
        assertTrue(result.isPassed(), () -> result.getErrors().toString());
    }

    @Test
    void sameMarkerFailsWithEachScenariosValue(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("marker.feature"), """
                Feature: marker

                Scenario Outline: row <n>
                * def min = <min>
                * match <actual> == '#? _ > min'
                Examples:
                | n | min | actual |
                | 1 | 1   | 2      |
                | 2 | 5   | 3      |
                | 3 | 7   | 4      |
                """);
        SuiteResult result = TestUtils.testBuilder()
                .path(dir.resolve("marker.feature").toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .parallel(1);
        assertEquals(3, result.getScenarioCount());
        assertEquals(2, result.getScenarioFailedCount());
        String errors = result.getErrors().toString();
        assertTrue(errors.contains("actual: 3"), errors);
        assertTrue(errors.contains("actual: 4"), errors);
    }

}
