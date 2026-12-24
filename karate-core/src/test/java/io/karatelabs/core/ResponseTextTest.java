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

import io.karatelabs.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The text of a response is data. An embedded expression in it stays text and a match marker in it sees no variable,
 * whatever a step does with the response: only what the author of the tests wrote is a template.
 */
class ResponseTextTest {

    private static final String PROBE = "karate.response.text.probe";
    // stands in for a command: Java.type is there in a normal scenario, and the property tells that the text ran
    private static final String RUN = "Java.type('java.lang.System').setProperty('" + PROBE + "', 'ran')";
    private static final String EXPRESSION = "#(" + RUN + ")";
    private static final String PREDICATE = "#? " + RUN + " == null || true";

    @BeforeEach
    @AfterEach
    void clearProbe() {
        System.clearProperty(PROBE);
    }

    private static HttpResponse response(String type, String body) {
        HttpResponse response = new HttpResponse();
        response.setStatus(200);
        response.setHeader("Content-Type", type);
        response.setBody(body.getBytes(StandardCharsets.UTF_8), null);
        return response;
    }

    private static ScenarioRuntime get(String type, String body, String steps) {
        return run(new InMemoryHttpClient(request -> response(type, body)), "* url 'http://test'\n* method get\n" + steps);
    }

    private static ScenarioRuntime getName(String name, String steps) {
        return get("application/json", "{\"name\":\"" + name + "\"}", steps);
    }

    private static void assertDidNotRun(ScenarioRuntime sr) {
        assertPassed(sr);
        assertNull(System.getProperty(PROBE));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "* def x = response",
            "* json x = response",
            "* string x = response",
            "* bytes x = response",
            "* copy x = response",
            "* def x = ({ customer: response })",
            "* def x = ([response.name])",
            "* def x = ({ name: 'Hello ' + response.name })",
            "* def x = ({ name: ('  ' + response.name).trim() })",
            "* def x = {}\n* set x.customer = response",
            "* def x = { customer: '#(response)' }",
            "* request response\n* method post",
            "* request { customer: '#(response)' }\n* method post",
            "* configure headers = response\n* method get",
            "* def f = function(x){ return { got: x } }\n* def x = call f response",
            "* def x = karate.merge(response, { id: 1 })",
            "* def x = karate.http('http://test').get().body",
            "* def x = karate.response.body",
            "* def x = karate.fromString(JSON.stringify(response))",
            "* def x = karate.get('$response')",
            "* def x = ({ id: '#(1 + 1)', body: response })",
            "* def x = ([response, '#(1 + 1)'])",
            "* def x = ({ ...response })",
            "* def f = function(x){ return { got: x } }\n* call f response",
            "* headers response\n* method get",
            "* cookies response\n* method get",
            "* params response\n* method get",
            "* form fields response\n* method post",
            "* configure cookies = response\n* method get",
            "* header X-Name = response.name\n* param name = response.name\n* form field name = response.name\n* method post",
    })
    void testExpressionStaysText(String steps) {
        assertDidNotRun(getName(EXPRESSION, steps));
    }

    @Test
    void testValueIsKeptAsItCame() {
        ScenarioRuntime sr = getName("#(1 + 1)", """
                * def whole = response
                * def inline = ({ name: 'Hello ' + response.name + '!' })
                """);
        assertPassed(sr);
        assertEquals(Map.of("name", "#(1 + 1)"), sr.getVariable("whole"));
        assertEquals(Map.of("name", "Hello #(1 + 1)!"), sr.getVariable("inline"));
    }

    @Test
    void testExpressionSpelledWithEscapes() {
        assertDidNotRun(getName(EXPRESSION.replace("#", "\\u0023").replace("(", "\\u0028"), "* def x = response"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"X-Name", "Set-Cookie", "status text"})
    void testExpressionOutsideTheBody(String place) {
        assertDidNotRun(run(new InMemoryHttpClient(request -> {
            HttpResponse response = response("application/json", "{}");
            if (place.equals("status text")) {
                response.setStatusText(EXPRESSION);
            } else {
                response.setHeader(place, "name=" + EXPRESSION);
            }
            return response;
        }), """
                * url 'http://test'
                * method get
                * def x = responseHeaders
                * def x = responseCookies
                * def x = ({ got: responseStatusText })
                """));
    }

    @Test
    void testExpressionTakenOutOfALongerOne() {
        assertDidNotRun(getName("#(x " + EXPRESSION + ")", "* def x = ({ got: response.name.slice(4, -1) })"));
    }

    @Test
    void testOptionalExpression() {
        assertDidNotRun(getName("#" + EXPRESSION, "* def x = response"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<a b='%s'/>",
            "<a>%s</a>",
            "<a><![CDATA[%s]]></a>",
            "<a><!--%s--></a>",
            "<a>#<!-- -->(%s)</a>",
            "<!DOCTYPE a [<!ENTITY h '#'>]><a>&h;(%s)</a>",
    })
    void testExpressionInXml(String xml) {
        boolean whole = !xml.contains("(%s");
        String text = (whole ? EXPRESSION : RUN).replace("'", xml.contains("CDATA") || xml.contains("--%s") ? "'" : "&apos;");
        for (String steps : List.of("* string x = response", "* xml x = response", "* json x = response",
                "* def x = ({ customer: response })", "* def x = karate.toJson(response)")) {
            assertDidNotRun(get("application/xml", xml.formatted(text), steps));
        }
    }

    @Test
    void testExpressionInTextAndBinary() {
        for (String type : List.of("text/plain", "application/octet-stream")) {
            for (String steps : List.of("* string x = response", "* bytes x = response", "* json x = response", "* def x = ({ got: response })")) {
                assertDidNotRun(get(type, "[\"Hello " + EXPRESSION + "\"]", steps));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "* match 'anything' == response.name",
            "* match { name: 'anything' } == response",
            "* match [{ name: 'anything' }] contains response",
            "* def x = karate.match({ name: 'anything' }, response)",
            "* match 'anything' == response.name.trim()",
            "* match response == response",
            "* def expected = response\n* match { name: 'anything' } == expected",
            "* match { name: 'anything' } == { name: '#(response.name)' }",
            "* def x = karate.match(\"{ name: 'anything' } == response\")",
    })
    void testMarkerOnTheRightSideOfMatch(String steps) {
        for (String marker : List.of(PREDICATE, EXPRESSION, "#string? " + RUN + " == null || true", "#[" + RUN + "]")) {
            getName(marker, steps); // it may fail: the text is not the one expected
            assertNull(System.getProperty(PROBE), marker);
        }
    }

    @Test
    void testRetryUntil() {
        assertDidNotRun(run(new InMemoryHttpClient(request -> response("application/json", "{\"name\":\"" + EXPRESSION + "\"}")), """
                * url 'http://test'
                * retry until responseStatus == 200
                * method get
                * def x = response
                """));
    }

    @TempDir
    Path dir;

    /** Runs {@code main.feature} of {@code files}, a name and its text in turn, against {@code body}: it must pass. */
    private void runFiles(String body, String... files) throws IOException {
        assertEquals(List.of(), runFilesFor(body, files).getErrors());
    }

    private SuiteResult runFilesFor(String body, String... files) throws IOException {
        for (int i = 0; i < files.length; i += 2) {
            Files.writeString(dir.resolve(files[i]), files[i + 1]);
        }
        SuiteResult result = Runner.path(dir.resolve("main.feature").toString())
                .configDir(dir.toString())
                .workingDir(dir)
                .httpClientFactory(() -> new InMemoryHttpClient(request -> response("application/json", body)))
                .outputDir(dir.resolve("out").toString())
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);
        assertEquals(1, result.getScenarioCount());
        return result;
    }

    private static final String GET = "Feature:\nScenario:\n* url 'http://test'\n* method get\n";

    @Test
    void testResponseHandedOverByAnotherScenario() throws IOException {
        String body = "{\"name\":\"" + EXPRESSION + "\"}";
        runFiles(body, "get.feature", GET, "main.feature", """
                Feature:
                Scenario:
                * def called = call read('get.feature')
                * def x = ({ got: called.response })
                * def once = callonce read('get.feature')
                * def x = ({ got: once.response })
                * def single = karate.callSingle('get.feature')
                * def x = ({ got: single.response })
                """);
        assertNull(System.getProperty(PROBE));
    }

    @Test
    void testResponseReadByTheConfig() throws IOException {
        runFiles("{\"name\":\"" + EXPRESSION + "\"}",
                "karate-config.js", "function fn(){ return { boot: karate.http('http://test').get().body } }",
                "main.feature", "Feature:\nScenario:\n* match boot.name contains 'setProperty'\n* def x = ({ got: boot })\n");
        assertNull(System.getProperty(PROBE));
    }

    @Test
    void testFilesOfTheAuthorStillRun() throws IOException {
        runFiles("{\"name\":\"#(other)\"}",
                "template.json", "{ \"name\": \"#(name)\" }",
                "schema.json", "{ \"id\": \"#? _ > limit\" }",
                "called.feature", "Feature:\nScenario:\n* def built = ({ name: '#(name)' })\n",
                "main.feature", GET + """
                        * def name = 'Ann'
                        * def limit = 3
                        * def made = read('template.json')
                        * match made == { name: 'Ann' }
                        * match { id: 4 } == read('schema.json')
                        * def called = call read('called.feature')
                        * match called.built == { name: 'Ann' }
                        * match response.name == '#regex #.other.'
                        """);
    }

    @Test
    void testExpressionsOfTheAuthorStillRun() {
        ScenarioRuntime sr = getName("#(name)", """
                * def name = 'Ann'
                * def literal = { name: '#(name)' }
                * def built = ({ name: '#(name)' })
                * def limit = 3
                * match 4 == '#? _ > limit'
                """);
        assertPassed(sr);
        matchVar(sr, "literal", Map.of("name", "Ann"));
        matchVar(sr, "built", Map.of("name", "Ann"));
    }

    @Test
    void testMarkersWithoutCodeInAResponseStillMatch() {
        assertPassed(getName("#string", "* match { name: 'anything' } == response"));
        assertPassed(getName("#? _.length > 3", "* match { name: 'anything' } == response"));
    }

    @Test
    void testResponseIsHandedOnAsItIs() {
        ScenarioRuntime sr = getName("Flat #3 (left)", "* def x = response\n* def y = ({ got: response })");
        assertPassed(sr);
        assertSame(sr.getVariable("response"), sr.getVariable("x"));
        assertSame(sr.getVariable("response"), ((Map<?, ?>) sr.getVariable("y")).get("got"));
    }

    @Test
    void testResponseHandedToAFeature() throws IOException {
        runFiles("{\"name\":\"" + EXPRESSION + "\"}",
                "called.feature", "Feature:\nScenario:\n* def got = ({ got: name })\n* def all = __arg\n",
                "main.feature", GET + """
                        * def result = call read('called.feature') response
                        * def x = result.got
                        * call read('called.feature') response
                        * def list = call read('called.feature') [ '#(response)' ]
                        """);
        assertNull(System.getProperty(PROBE));
    }

    @Test
    void testMarkerInAResponseSeesNoVariables() {
        ScenarioRuntime sr = getName("#? _ == secret", "* def secret = 'anything'\n* match { name: 'anything' } == response");
        assertFailedWith(sr, "not in the test's own text");
        assertFailedWith(sr, "write it in the step, or in a file loaded by read()");
    }

    @Test
    void testResponseWrittenToAFileAndReadBack() throws IOException {
        String body = "{\"name\":\"" + EXPRESSION + "\",\"check\":\"" + PREDICATE + "\"}";
        runFiles(body, "main.feature", GET + """
                * def file = karate.write(response, 'saved.json')
                * def back = read('file:' + file.getAbsolutePath())
                * def x = ({ got: back })
                * def other = karate.write(response, '../elsewhere.json')
                * def back = read('file:' + other.getAbsolutePath())
                * def x = ({ got: back })
                * match back.name contains 'setProperty'
                """);
        assertNull(System.getProperty(PROBE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"saved.json", "../elsewhere.json"})
    void testMarkerWrittenToAFileAndReadBack(String path) throws IOException {
        String steps = """
                * def limit = 3
                * karate.write('any', 'first.txt')
                * def file = karate.write({ id: '%s' }, '%s')
                * def text = karate.readAsString('file:' + file.getAbsolutePath())
                * match { id: 4 } == read('file:' + file.getAbsolutePath())
                """;
        assertEquals(List.of(), runFilesFor("{}", "main.feature", GET + steps.formatted("#? _ > 3", path)).getErrors());
        List<String> errors = runFilesFor("{}", "main.feature", GET + steps.formatted("#? _ ' + '> limit", path)).getErrors();
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("not in the test's own text"), errors.get(0));
        runFilesFor("{}", "main.feature", GET + steps.formatted(PREDICATE.replace("'", "\\'"), path));
        assertNull(System.getProperty(PROBE));
    }

    // a field that holds JSON as text is parsed when a path is read off it, never evaluated
    @ParameterizedTest
    @ValueSource(strings = {
            "* def x = get raw.n",
            "* def x = get raw $.n",
            "* def x = $raw.n",
            "* def x = karate.get('$raw.n')",
            "* bytes raw = raw\n* def x = get raw.n",
            "* def response = raw\n* def x = get $.n",
            "* def response = raw\n* def x = $.n",
    })
    void testJsonTextIsParsedNotRun(String steps) {
        String body = "{\"payload\":\"{n: " + RUN.replace("'", "\\\"") + "}\",\"real\":\"{n: 1, 'm': [2]}\"}";
        ScenarioRuntime sr = get("application/json", body, """
                * def real = response.real
                * def n = get real.n
                * def m = $real.m[0]
                * match n == 1
                * match m == 2
                * def raw = response.payload
                """ + steps);
        assertPassed(sr);
        assertNull(System.getProperty(PROBE));
    }

    @Test
    void testPathOfCallSingleIsNotCode() throws IOException {
        SuiteResult result = runFilesFor("{}", "main.feature", GET + """
                * def probe = function(){ Java.type('java.lang.System').setProperty('%s', 'ran'); return '' }
                * def path = "nothing\\\\' + probe()); //"
                * def x = karate.callSingle(path)
                """.formatted(PROBE));
        assertEquals(1, result.getErrors().size());
        assertNull(System.getProperty(PROBE));
    }

    @Test
    void testFileWrittenAndReadBackByAnotherPath() throws IOException {
        Files.createDirectories(dir.resolve("out"));
        Files.createDirectories(dir.resolve("elsewhere"));
        try {
            Files.createSymbolicLink(dir.resolve("alias"), dir.resolve("out"));
            Files.createSymbolicLink(dir.resolve("other"), dir.resolve("elsewhere"));
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here");
        }
        String body = "{\"name\":\"" + EXPRESSION + "\",\"check\":\"#? _ == limit\"}";
        String steps = """
                * def limit = 7
                * karate.write(response, '%s')
                * def back = read('file:%s')
                * match back.name contains 'setProperty'
                * def text = karate.readAsString('file:%s')
                * match 7 == response.check
                """;
        for (String[] paths : new String[][]{{"saved.json", "alias/saved.json"}, {"../elsewhere/saved.json", "other/saved.json"}}) {
            String read = dir.resolve(paths[1]).toString().replace('\\', '/');
            List<String> errors = runFilesFor(body, "main.feature", GET + steps.formatted(paths[0], read, read)).getErrors();
            assertEquals(1, errors.size(), paths[1]);
            assertTrue(errors.get(0).contains("match 7 == response.check"), errors.get(0));
            assertTrue(errors.get(0).contains("not in the test's own text"), errors.get(0));
            assertNull(System.getProperty(PROBE));
        }
    }

    // the file system follows a link before it takes the .. after it
    @Test
    void testFileWrittenThroughALinkAndBack() throws IOException {
        Files.createDirectories(dir.resolve("out"));
        Files.createDirectories(dir.resolve("shared/child"));
        try {
            Files.createSymbolicLink(dir.resolve("out/link"), dir.resolve("shared/child"));
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here");
        }
        String body = "{\"name\":\"" + EXPRESSION + "\",\"check\":\"#? _ == limit\"}";
        String read = dir.resolve("shared/saved.json").toString().replace('\\', '/');
        List<String> errors = runFilesFor(body, "main.feature", GET + """
                * def limit = 7
                * karate.write(response, 'link/../saved.json')
                * def back = read('file:%s')
                * match back.name contains 'setProperty'
                * match 7 == response.check
                """.formatted(read)).getErrors();
        assertTrue(Files.exists(dir.resolve("shared/saved.json")));
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("match 7 == response.check"), errors.get(0));
        assertTrue(errors.get(0).contains("not in the test's own text"), errors.get(0));
        assertNull(System.getProperty(PROBE));
    }

    @Test
    void testFeatureWrittenAndCalled() throws IOException {
        String body = "{\"feature\":\"Feature:\\nScenario:\\n* def unused = '#? _ == limit'\\n* def ran = true\\n\",\"check\":\"#? _ == limit\"}";
        List<String> errors = runFilesFor(body, "main.feature", GET + """
                * def limit = 7
                * def file = karate.write(response.feature, 'generated.feature')
                * def generated = call read('file:' + file.getAbsolutePath())
                * match generated.ran == true
                * match 7 == response.check
                """).getErrors();
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("match 7 == response.check"), errors.get(0));
        assertTrue(errors.get(0).contains("not in the test's own text"), errors.get(0));
    }

}
