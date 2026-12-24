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
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.Step;
import io.karatelabs.js.DebugPointFactory;
import io.karatelabs.js.Engine;
import io.karatelabs.js.RunInterceptor;
import io.karatelabs.parser.Node;
import io.karatelabs.parser.ParserException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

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
        // each source exactly at the per-source cap, so the budget holds a whole number of them
        String comment = "/*" + "x".repeat(Suite.MAX_PROGRAM_SOURCE_CHARS - 6) + "*/ ";
        int fit = (int) (Suite.MAX_PROGRAM_CHARS / Suite.MAX_PROGRAM_SOURCE_CHARS);
        for (int i = 0; i < fit; i++) {
            Node kept = suite.program(engine, Resource.text(comment + i));
            assertSame(kept, suite.program(engine, Resource.text(comment + i)));
        }
        Node over = suite.program(engine, Resource.text(comment + fit));
        assertNotSame(over, suite.program(engine, Resource.text(comment + fit)), "full: parsed, not stored");
    }

    @Test
    void oneSourceOverItsCapIsNotStored() {
        Suite suite = TestUtils.createTestSuite();
        Engine engine = engine(true);
        String big = "/*" + "x".repeat(Suite.MAX_PROGRAM_SOURCE_CHARS) + "*/ 1";
        assertNotSame(suite.program(engine, Resource.text(big)), suite.program(engine, Resource.text(big)));
        Node small = suite.program(engine, Resource.text("1"));
        assertSame(small, suite.program(engine, Resource.text("1")), "an oversized source takes none of the budget");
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

    @SuppressWarnings("unchecked")
    static List<String> cachedTexts(Suite suite) throws Exception {
        Field field = Suite.class.getDeclaredField("programs");
        field.setAccessible(true);
        return ((Map<Suite.ProgramKey, Node>) field.get(suite)).keySet().stream()
                .map(Suite.ProgramKey::text).toList();
    }

    static Suite runSuite(Path dir) {
        Suite suite = TestUtils.testBuilder()
                .path(dir.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .buildSuite();
        SuiteResult result = suite.run();
        assertTrue(result.isPassed(), () -> result.getErrors().toString());
        return suite;
    }

    // The JSON is built at run time, so no step text holds it: only the data path could cache it.
    @Test
    void textBuiltFromDataIsNotCached(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("data.feature"), """
                Feature: data

                Scenario: a JSON string read by a path
                * def s = '{"pro' + 'be":1}'
                * match $s.probe == 1
                * def v = $s.probe
                * match v == 1
                * match karate.get('$s.probe') == 1
                * def obj = { k0: 'a', k1: 'zz9' }
                * def got = karate.repeat(2, function(i){ return karate.get('obj.k' + i) })
                * match got == ['a', 'zz9']
                * def matched = karate.match('obj.k' + 1 + " == 'zz' + 9")
                * match matched.pass == true
                """);
        List<String> texts = cachedTexts(runSuite(dir));
        assertFalse(texts.isEmpty());
        assertTrue(texts.stream().noneMatch(t -> t.contains("{\"probe\":1}")), texts::toString);
        assertTrue(texts.stream().noneMatch(t -> t.equals("obj.k0") || t.equals("obj.k1")), texts::toString);
        assertFalse(texts.contains("'zz' + 9"), texts::toString);
    }

    static final String AUTHORED_FEATURE = """
            Feature: authored

            Background:
            * def helper = read('helper.js')
            * eval
            \"""
            karate.set('fromDoc', helper() + 1)
            \"""
            * karate.set('fromStep', fromDoc * 2)

            Scenario: one
            * match fromStep == 4

            Scenario: two
            * match fromStep == 4
            """;

    // A Background runs its steps in each scenario from the same lines, so the second scenario
    // finds the first one's trees: one entry each, after two executions.
    @Test
    void authoredSourceIsCached(@TempDir Path dir) throws Exception {
        String helper = "function(){ return 1 }";
        Files.writeString(dir.resolve("helper.js"), helper);
        Files.writeString(dir.resolve("authored.feature"), AUTHORED_FEATURE);
        List<String> texts = cachedTexts(runSuite(dir));
        for (String text : new String[]{helper, "read('helper.js')", "karate.set('fromStep', fromDoc * 2)"}) {
            assertEquals(1, texts.stream().filter(text::equals).count(), () -> text + " in " + texts);
        }
        assertEquals(1, texts.stream().filter(t -> t.contains("karate.set('fromDoc', helper() + 1)")).count(),
                texts::toString);
    }

    @Test
    void authoredSourceOverItsCapIsNotCached(@TempDir Path dir) throws Exception {
        String helper = "function(){ return 1 }\n/*" + "x".repeat(Suite.MAX_PROGRAM_SOURCE_CHARS) + "*/\n";
        Files.writeString(dir.resolve("helper.js"), helper);
        Files.writeString(dir.resolve("authored.feature"), AUTHORED_FEATURE);
        List<String> texts = cachedTexts(runSuite(dir));
        assertTrue(texts.stream().noneMatch(helper::equals));
        assertTrue(texts.contains("read('helper.js')"), texts::toString);
    }

    // Both scenarios run the Background's match from the same lines: one entry each.
    @Test
    void authoredMatchSideAndMarkerAreCached(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("match.feature"), """
                Feature: match

                Background:
                * def o = { a: 5, b: 6 }
                * match o.a == '#? _ > 1'
                * def p = { v: '#(o.b + 1)' }
                * match [1, 2, 3] == '#[3]'

                Scenario: one
                * match o.b == 6

                Scenario: two
                * match o.b == 6
                """);
        List<String> texts = cachedTexts(runSuite(dir));
        assertEquals(1, texts.stream().filter("o.a"::equals).count(), texts::toString);
        assertEquals(1, texts.stream().filter("_ > 1"::equals).count(), texts::toString);
        assertEquals(1, texts.stream().filter("o.b + 1"::equals).count(), texts::toString);
        assertEquals(1, texts.stream().filter("3 == _"::equals).count(), texts::toString);
    }

    @Test
    void markerAndMatchBuiltFromDataAreNotCached(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("match.feature"), """
                Feature: match

                Scenario: markers out of data
                * def o = { a: 5, b: 6 }
                * def marker = '#? _ ' + '> 0'
                * match o.a == marker
                * match o == { a: '#(marker)', b: 6 }
                * def matched = karate.match('o.' + 'b' + " == '#? _ > ' + 3")
                * match matched.pass == true
                * def built = ({ y: '#(' + 'o.b * 7' + ')' })
                * match built.y contains 'o.b * 7'
                """);
        List<String> texts = cachedTexts(runSuite(dir));
        assertFalse(texts.contains("_ > 0"), texts::toString);
        assertFalse(texts.contains("o.b * 7"), texts::toString);
        assertFalse(texts.contains("o.b"), texts::toString);
        assertFalse(texts.contains("_ > 3"), texts::toString);
    }

    @Test
    void twoFilesWithOneRelativePathAreTwoTrees(@TempDir Path dir) throws Exception {
        Suite suite = TestUtils.createTestSuite();
        for (String folder : new String[]{"a", "b"}) {
            Files.createDirectories(dir.resolve(folder));
            Files.writeString(dir.resolve(folder + "/helper.js"), "function(){ return 1 }");
        }
        // each relative to its own root, so both are helper.js: an error must still link its own file
        Node a = suite.program(engine(true), Resource.from(dir.resolve("a/helper.js"), dir.resolve("a")));
        Node b = suite.program(engine(true), Resource.from(dir.resolve("b/helper.js"), dir.resolve("b")));
        assertNotSame(a, b);
    }

    // A dynamic outline's rows are computed, so what they put into a step is run-time data; a step
    // they leave alone is the author's.
    @Test
    void dynamicOutlineValuesAreNotCached(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("rows.json"), "[{ \"n\": 17, \"m\": 42 }, { \"n\": 17, \"m\": 42 }]");
        Files.writeString(dir.resolve("dynamic.feature"), """
                Feature: dynamic

                Scenario Outline: row
                * def result = <n> + 25
                * match result == '#? _ == <m>'
                * eval
                \"""
                karate.set('doubled', <n> * 2)
                \"""
                * table rows
                | v |
                | <n> * 3 |
                * def untouched = 1 + 1
                * match rows[0].v == 51

                Examples:
                | read('rows.json') |
                """);
        List<String> texts = cachedTexts(runSuite(dir));
        for (String data : new String[]{"17 + 25", "_ == 42", "17 * 2", "17 * 3"}) {
            assertTrue(texts.stream().noneMatch(t -> t.contains(data)), () -> data + " in " + texts);
        }
        assertTrue(texts.contains("1 + 1"), texts::toString);
    }

    @Test
    void markerInAComputedExpectedValueIsNotCached(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("computed.feature"), """
                Feature: computed

                Scenario: markers out of data
                * def schema = '#? tr' + 'ue'
                * match 1 == (schema || true)
                * def schemas = [0, 0, 0, '#' + '[3]']
                * match [1, 2, 3] == schemas[3]
                """);
        List<String> texts = cachedTexts(runSuite(dir));
        assertFalse(texts.contains("true"), texts::toString);
        assertFalse(texts.contains("3 == _"), texts::toString);
    }

    static Suite suiteOf(ScenarioRuntime sr) {
        return sr.getFeatureRuntime().getSuite();
    }

    @Test
    void retryConditionInstalledByEvalAsStepIsNotCached() throws Exception {
        ScenarioRuntime sr = TestUtils.run("""
                * def expected = 200
                * url 'http://localhost/retry'
                """);
        String status = "" + 200;
        assertTrue(sr.evalAsStep("retry until responseStatus == " + status).isPassed());
        Step method = Feature.read(Resource.text("Feature:\nScenario:\n* method get"))
                .getSection(0).getScenario().getSteps().get(0);
        StepResult result = sr.getExecutor().execute(method);
        assertTrue(result.isPassed(), result::getErrorMessage);
        List<String> texts = cachedTexts(suiteOf(sr));
        assertFalse(texts.contains("responseStatus == 200"), texts::toString);
    }

    @Test
    void matchStringFromAJavaCallerIsNotCached() throws Exception {
        ScenarioRuntime sr = TestUtils.run("* def o = { a: 9 }");
        assertTrue(sr.getExecutor().evalMatchString("o.a == " + "1 + 8", null).pass);
        assertFalse(cachedTexts(suiteOf(sr)).contains("1 + 8"));
    }

    @Test
    void replayedDynamicStepIsNotCached(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("rows.json"), "[{ \"n\": 17 }]");
        Files.writeString(dir.resolve("dynamic.feature"), """
                Feature: dynamic

                Scenario Outline: row
                * def result = <n> + 25

                Examples:
                | read('rows.json') |
                """);
        java.util.concurrent.atomic.AtomicReference<ScenarioRuntime> captured = new java.util.concurrent.atomic.AtomicReference<>();
        Suite suite = TestUtils.testBuilder()
                .path(dir.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out"))
                .listener(event -> {
                    if (event instanceof ScenarioRunEvent sre) {
                        captured.set(sre.source());
                    }
                    return true;
                })
                .buildSuite();
        assertTrue(suite.run().isPassed());
        ScenarioRuntime sr = captured.get();
        Step step = sr.getScenario().getSteps().get(0);
        assertTrue(step.isRuntimeData());
        assertTrue(sr.getExecutor().execute(step).isPassed());
        List<String> texts = cachedTexts(suite);
        assertTrue(texts.stream().noneMatch(t -> t.contains("17 + 25")), texts::toString);
    }

}
