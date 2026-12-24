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
import io.karatelabs.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * An embedded expression resolves where the author wrote the template: in the literal of a step, or in a file that
 * {@code read()} loads. A match marker sees the variables when it is in the author's text. The other half, what a
 * value that only passes through must not do, is {@link ResponseTextTest}.
 */
class AuthorTemplateTest {

    @TempDir
    Path dir;

    /** Runs {@code main.feature} of {@code files}, a name and its text in turn. */
    private List<String> runFiles(String... files) throws IOException {
        for (int i = 0; i < files.length; i += 2) {
            Files.writeString(dir.resolve(files[i]), files[i + 1]);
        }
        SuiteResult result = Runner.path(dir.resolve("main.feature").toString())
                .configDir(dir.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("out").toString())
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);
        assertEquals(1, result.getScenarioCount());
        return result.getErrors();
    }

    private static final String FEATURE = "Feature:\nScenario:\n";

    @Test
    void testLiteralResolvesItsOwnStringsAndNotWhatItRefersTo() {
        ScenarioRuntime sr = run("""
                * def id = 7
                * def data = { text: '#(id)' }
                * data.late = '#(id)'
                * def x = ({ id: '#(id)', body: data })
                """);
        assertPassed(sr);
        Map<?, ?> x = (Map<?, ?>) sr.getVariable("x");
        assertEquals(7, x.get("id"));
        assertSame(sr.getVariable("data"), x.get("body"));
        assertEquals("#(id)", ((Map<?, ?>) x.get("body")).get("late"));
    }

    @Test
    void testStringsWrittenAnywhereInTheLiteral() {
        ScenarioRuntime sr = run("""
                * def a = 1
                * def data = '#(' + 'a)'
                * def nothing = null
                * def x =
                \"\"\"
                ({
                  list: ['#(a)', data, ['#(a)'], { deep: "#(a)" }],
                  'quoted': `#(a)`,
                  inline: 'n #(a)',
                  gone: '##(nothing)',
                  5: ('#(a)'),
                  joined: '#(' + 'a)',
                  picked: true ? '#(a)' : null,
                  made: [data].map(x => x)
                })
                \"\"\"
                """);
        assertPassed(sr);
        assertEquals("{\"list\":[1,\"#(a)\",[1],{\"deep\":1}],\"quoted\":1,\"inline\":\"n 1\",\"5\":1,"
                + "\"joined\":\"#(a)\",\"picked\":\"#(a)\",\"made\":[\"#(a)\"]}", json(sr, "x"));
    }

    // not a match: the strings compared here would be markers to one
    private static String json(ScenarioRuntime sr, String name) {
        return Json.stringifyStrict(sr.getVariable(name));
    }

    @Test
    void testPlaceOfAStringIsKnownOnlyWhenNothingCouldWriteItLater() {
        ScenarioRuntime sr = run("""
                * def a = 1
                * def data = { a: '#(a)', b: '#(a)' }
                * data.c = '#(a)'
                * def key = 'd'
                * def list = ['#(a)']
                * list.push('#(a)')
                * def after = ({ ...data, d: '#(a)' })
                * def before = ({ d: '#(a)', ...data })
                * def computed = ({ d: '#(a)', [key]: '#(a)', e: '#(a)' })
                * def twice = ({ d: '#(a)', d: data.c })
                * def short = ({ a, d: '#(a)' })
                * def ends = (['#(a)', ...list, '#(a)'])
                * def middle = ([...list, '#(a)', ...list])
                """);
        assertPassed(sr);
        assertEquals("{\"a\":1,\"b\":1,\"c\":\"#(a)\",\"d\":1}", json(sr, "after"));
        assertEquals("{\"d\":\"#(a)\",\"a\":1,\"b\":1,\"c\":\"#(a)\"}", json(sr, "before"));
        assertEquals("{\"d\":\"#(a)\",\"e\":1}", json(sr, "computed"));
        assertEquals("{\"d\":\"#(a)\"}", json(sr, "twice"));
        assertEquals("{\"a\":1,\"d\":1}", json(sr, "short"));
        assertEquals("[1,1,\"#(a)\",1]", json(sr, "ends"));
        assertEquals("[1,\"#(a)\",\"#(a)\",1,\"#(a)\"]", json(sr, "middle"));
    }

    @Test
    void testLiteralOfEveryStepThatTakesOne() {
        ScenarioRuntime sr = run(new InMemoryHttpClient(request -> {
            HttpResponse response = new HttpResponse();
            response.setStatus(200);
            response.setHeader("Content-Type", "application/json");
            response.setHeader("X-Name", request.getHeader("X-Name"));
            response.setBody(request.getBodyString().getBytes(StandardCharsets.UTF_8), null);
            return response;
        }), """
                * def name = 'Ann'
                * def data = { name: '#(name)', greeting: 'Hello #(name)!' }
                * string text = 'Hello #(name)!'
                * string object = { name: '#(name)' }
                * bytes raw = { name: '#(name)' }
                * def held = {}
                * set held.name = { is: '#(name)' }
                * def f = function(x){ return x.name }
                * def called = call f { name: '#(name)' }
                * url 'http://test'
                * headers { 'X-Name': '#(name)' }
                * request ({ name: '#(name)' })
                * method post
                * match header X-Name == 'Ann'
                """);
        assertPassed(sr);
        matchVar(sr, "data", Map.of("name", "Ann", "greeting", "Hello Ann!"));
        assertEquals("Hello Ann!", sr.getVariable("text"));
        assertEquals("{\"name\":\"Ann\"}", sr.getVariable("object"));
        assertEquals("{\"name\":\"Ann\"}", new String((byte[]) sr.getVariable("raw"), StandardCharsets.UTF_8));
        matchVar(sr, "held", Map.of("name", Map.of("is", "Ann")));
        assertEquals("Ann", sr.getVariable("called"));
        matchVar(sr, "response", Map.of("name", "Ann"));
    }

    @Test
    void testQuotedStringThatIsAllOfTheExpression() {
        ScenarioRuntime sr = run("""
                * def foo = { n: 1 }
                * def num = 7
                * def nothing = null
                * def whole = '#(foo)'
                * def doubled = "#(num)"
                * def ticked = `#(num)`
                * def bracketed = (('#(num)'))
                * def inline = 'x #(num) y'
                * def isNull = '#(nothing)'
                * def optional = '##(nothing)'
                * def optionalSet = ("##(num)")
                * def missing = '#(notDefined)'
                * def optionalMissing = '##(notDefined)'
                * def plain = 'no # template'
                """);
        assertPassed(sr);
        assertSame(sr.getVariable("foo"), sr.getVariable("whole"));
        assertEquals(7, sr.getVariable("doubled"));
        assertEquals(7, sr.getVariable("ticked"));
        assertEquals(7, sr.getVariable("bracketed"));
        assertEquals("x 7 y", sr.getVariable("inline"));
        assertNull(sr.getVariable("isNull"));
        assertNull(sr.getVariable("optional"));
        assertEquals(7, sr.getVariable("optionalSet"));
        // as in a JSON literal, what does not evaluate yet stays for a match to try
        assertEquals("#(notDefined)", sr.getVariable("missing"));
        assertNull(sr.getVariable("optionalMissing"));
        assertEquals("no # template", sr.getVariable("plain"));
    }

    @Test
    void testStringThatIsNotWrittenAsAllOfTheExpressionIsData() {
        ScenarioRuntime sr = run("""
                * def num = 7
                * def joined = '#(' + 'num)'
                * def picked = true ? '#(num)' : null
                * def make = function(){ return '#(num)' }
                * def made = make()
                * def held = joined
                * def substituted = `#(${'num'})`
                * def listed = (['#(' + 'num)'][0])
                * text raw = #(num)
                * copy copied = joined
                """);
        assertPassed(sr);
        for (String name : List.of("joined", "picked", "made", "held", "substituted", "listed", "raw", "copied")) {
            assertEquals("#(num)", sr.getVariable(name), name);
        }
    }

    @Test
    void testQuotedStringOfEveryStepThatTakesALiteral() {
        ScenarioRuntime sr = run(echo(), """
                * def token = 'abc'
                * def heads = { 'X-Token': 'abc' }
                * def queries = { p: 'abc' }
                * def jar = { sid: 'abc' }
                * def fields = { f: 'abc' }
                * def body = { v: 1 }
                * url 'http://test'
                * header X-Token = '#(token)'
                * header X-Late = 'late #(token)'
                * params '#(queries)'
                * cookies '#(jar)'
                * request '#(body)'
                * method post
                * def first = response
                * headers '#(heads)'
                * configure cookies = '#(jar)'
                * form fields '#(fields)'
                * method post
                * def second = response
                * configure cookies = null
                * configure headers = '#(heads)'
                * method get
                * def third = response
                * def data = {}
                * set data.v = '#(body)'
                * def same = function(x){ return x }
                * def called = call same '#(body)'
                * json converted = '#(body)'
                """);
        assertPassed(sr);
        assertEquals("{\"token\":\"abc\",\"late\":\"late abc\",\"cookie\":\"sid=abc\",\"param\":\"abc\",\"body\":\"{\\\"v\\\":1}\"}", json(sr, "first"));
        assertEquals("{\"token\":\"abc\",\"late\":null,\"cookie\":\"sid=abc\",\"param\":null,\"body\":\"f=abc\"}", json(sr, "second"));
        assertEquals("{\"token\":\"abc\",\"late\":null,\"cookie\":null,\"param\":null,\"body\":null}", json(sr, "third"));
        assertEquals("{\"v\":{\"v\":1}}", json(sr, "data"));
        assertEquals("{\"v\":1}", json(sr, "called"));
        assertEquals("{\"v\":1}", json(sr, "converted"));
    }

    // a step that takes JS and no JSON literal takes its string as it is
    @Test
    void testQuotedStringOfAStepThatTakesNoLiteral() {
        ScenarioRuntime sr = run(echo(), """
                * def token = 'abc'
                * url 'http://test'
                * param p = '#(token)'
                * method get
                """);
        assertPassed(sr);
        assertEquals("#(token)", ((Map<?, ?>) sr.getVariable("response")).get("param"));
    }

    @Test
    void testQuotedStringGivenToACalledFeature() throws IOException {
        assertEquals(List.of(), runFiles(
                "called.feature", FEATURE + "* def got = v\n",
                "main.feature", FEATURE + """
                        * def body = { v: 1 }
                        * def result = call read('called.feature') '#(body)'
                        * match result.got == 1
                        """));
    }

    @Test
    void testQuotedStringInAMockStaysAsItIs() {
        MockServer server = MockServer.featureString("""
                Feature:
                Scenario: pathMatches('/len')
                * def name = 'x'
                * def held = '#(name)'
                * def response = ({ length: held.length })
                """).port(0).start();
        try {
            io.karatelabs.http.HttpResponse res = new io.karatelabs.http.HttpRequestBuilder(new io.karatelabs.http.ApacheHttpClient())
                    .url(server.getUrl()).path("/len").method("GET").invoke();
            assertEquals(Map.of("length", "#(name)".length()), res.getBodyConverted());
        } finally {
            server.stopAsync();
        }
    }

    private static InMemoryHttpClient echo() {
        return new InMemoryHttpClient(request -> {
            Map<String, Object> seen = new java.util.LinkedHashMap<>();
            seen.put("token", request.getHeader("X-Token"));
            seen.put("late", request.getHeader("X-Late"));
            seen.put("cookie", request.getHeader("Cookie"));
            seen.put("param", request.getParam("p"));
            seen.put("body", request.getBodyString());
            HttpResponse response = new HttpResponse();
            response.setStatus(200);
            response.setHeader("Content-Type", "application/json");
            response.setBody(Json.stringifyStrict(seen).getBytes(StandardCharsets.UTF_8), null);
            return response;
        });
    }

    @Test
    void testJsLiteralOfAStepThatSendsIt() {
        ScenarioRuntime sr = run(echo(), """
                * def token = 'abc'
                * url 'http://test'
                * configure headers = ({ 'X-Token': '#(token)' })
                * configure cookies = ({ sid: '#(token)' })
                * params ({ p: '#(token)' })
                * form fields ({ f: '#(token)' })
                * method post
                * def configured = response
                * configure headers = null
                * configure cookies = null
                * headers (({ 'X-Token': '#(token)' }))
                * cookies ({ sid: '#(token)' })
                * method get
                * def stepped = response
                * def nested = (({ value: '#(token)', list: (['#(token)']) }))
                """);
        assertPassed(sr);
        assertEquals("{\"token\":\"abc\",\"late\":null,\"cookie\":\"sid=abc\",\"param\":\"abc\",\"body\":\"f=abc\"}",
                json(sr, "configured"));
        assertEquals("{\"token\":\"abc\",\"late\":null,\"cookie\":\"sid=abc\",\"param\":null,\"body\":null}", json(sr, "stepped"));
        assertEquals("{\"value\":\"abc\",\"list\":[\"abc\"]}", json(sr, "nested"));
    }

    @Test
    void testConfiguredVariableStaysLiveAndIsNotATemplate() {
        ScenarioRuntime sr = run(echo(), """
                * def token = 'abc'
                * def held = { 'X-Token': 'one' }
                * url 'http://test'
                * configure headers = held
                * held['X-Late'] = '#(token)'
                * method get
                """);
        assertPassed(sr);
        assertEquals("{\"token\":\"one\",\"late\":\"#(token)\",\"cookie\":null,\"param\":null,\"body\":null}", json(sr, "response"));
    }

    @Test
    void testCommentOfAScriptIsNotTheTextOfTheTest() {
        AuthorText text = new AuthorText(null);
        String script = "// '#? _ > a'\nvar x = '#? _ != \"//b\"'; /* '#? _ > c' */ var y = /\\/\\/#? d/;";
        text.addScript(script);
        assertFalse(text.holds("#? _ > a"));
        assertFalse(text.holds("#? _ > c"));
        assertTrue(text.holds("#? _ != \"//b\""));
        assertTrue(text.holds("#? d"));
        // the same text read as text is all the author's
        text.add(script);
        assertTrue(text.holds("#? _ > a"));
        assertTrue(text.holds("#? _ > c"));
    }

    @Test
    void testHashbangLineOfAScriptIsAComment() {
        AuthorText text = new AuthorText(null);
        text.addScript("#!/usr/bin/env node #? _ == a\n({ note: '#? _ == b' })");
        assertFalse(text.holds("#? _ == a"));
        assertTrue(text.holds("#? _ == b"));
    }

    @Test
    void testScriptThatDoesNotLexIsNoTextOfTheTest() {
        AuthorText text = new AuthorText(null);
        text.addScript("// '#? _ == a'\nvar x = 0b2;\nvar y = '#? _ == b';");
        assertFalse(text.holds("#? _ == a"));
        assertFalse(text.holds("#? _ == b"));
    }

    @Test
    void testMarkerInACommentOfAScriptSeesNoVariables() throws IOException {
        String steps = """
                * def limit = 7
                * def helper = read('helper.js')
                * match { id: 8, note: '%s' } == helper
                * def check = karate.get('note')
                """;
        String helper = "({ id: '#? _ > limit', note: '#? _ != \"//\" + limit' }) // '#? _ == limit'\n/* '#? _ <= limit' */";
        String config = "function fn() {\n  // '#? _ >= limit'\n  return { note: 'none' };\n}";
        assertEquals(List.of(), runFiles("karate-config.js", config, "helper.js", helper, "main.feature", FEATURE + steps.formatted("x")));
        for (String marker : List.of("#? _ == limit", "#? _ <= limit", "#? _ >= limit")) {
            String built = "'" + marker.replace("limit", "' + 'limit") + "'";
            List<String> errors = runFiles("main.feature", FEATURE + steps.formatted("x") + "* match 7 == " + built + "\n");
            assertEquals(1, errors.size(), marker);
            assertTrue(errors.get(0).contains("not in the test's own text"), errors.get(0));
        }
    }

    @Test
    void testFileSpellsItsPlaceholderWithAnEscape() throws IOException {
        assertEquals(List.of(), runFiles(
                "t.json", "{ \"name\": \"\\u0023(name)\", \"other\": \"#\\u0028name)\" }",
                "t.yaml", "name: \"\\x23(name)\"\n",
                "main.feature", FEATURE + """
                        * def name = 'Bob'
                        * def data = read('t.json')
                        * match data == { name: 'Bob', other: 'Bob' }
                        * def data = read('t.yaml')
                        * match data == { name: 'Bob' }
                        """));
    }

    @Test
    void testFilesAreResolvedAsTheyAreRead() throws IOException {
        assertEquals(List.of(), runFiles(
                "t.json", "{ \"name\": \"#(name)\", \"greeting\": \"Hello #(name)!\", \"gone\": \"##(nothing)\" }",
                "t.yaml", "name: '#(name)'\nlist:\n  - '#(name)'\n",
                "t.csv", "name,greeting\n#(name),Hello #(name)!\n",
                "t.xml", "<root><name>#(name)</name></root>",
                "called.feature", FEATURE + "* def got = ({ a: a, b: __arg.b })\n",
                "main.feature", FEATURE + """
                        * def name = 'Ann'
                        * def nothing = null
                        * def json = read('t.json')
                        * match json == { name: 'Ann', greeting: 'Hello Ann!' }
                        * def yaml = read('t.yaml')
                        * match yaml == { name: 'Ann', list: ['Ann'] }
                        * def csv = read('t.csv')
                        * match csv == [{ name: 'Ann', greeting: 'Hello Ann!' }]
                        * def xml = read('t.xml')
                        * match xml == <root><name>Ann</name></root>
                        * def load = function(){ return karate.read('t.json') }
                        * def name = 'Bob'
                        * match load().name == 'Bob'
                        * match json.name == 'Ann'
                        * def both = ({ now: read('t.json'), then: json })
                        * match both == { now: { name: 'Bob', greeting: 'Hello Bob!' }, then: { name: 'Ann', greeting: 'Hello Ann!' } }
                        * def b = 2
                        * def result = call read('called.feature') { a: '#(b)', b: '#(name)' }
                        * match result.got == { a: 2, b: 'Bob' }
                        """));
    }

    @Test
    void testSchemaHeldInAVariable() {
        ScenarioRuntime sr = run("""
                * def limit = 3
                * def isId = function(x){ return x > limit }
                * def sub = { ok: '#boolean' }
                * def schema = ({ id: '#? _ > limit', other: '#? isId(_)', tags: '#[] #string? _.length < limit', sizes: '#[]? _ >= limit', sub: '##(sub)' })
                * def held = schema
                * match { id: 4, other: 5, tags: ['a'], sizes: [4, 5], sub: { ok: true } } == held
                * match { id: 4, other: 5, tags: ['a'], sizes: [4, 5] } == held
                * def result = karate.match({ id: 2, other: 5, tags: ['a'], sizes: [4] }, held)
                * match result.pass == false
                * match [{ id: 4, other: 5, tags: ['a'], sizes: [3] }] == '#[] held'
                * match [4, 5] == '#[]? _ != limit'
                * match { a: 'x' } == { a: '#? _ == \\'x\\' && limit == 3' }
                * match 'x' == '#? _ == \\'x\\' && limit == 3'
                """);
        assertPassed(sr);
    }

    @Test
    void testSchemaOfAnotherFile() throws IOException {
        assertEquals(List.of(), runFiles(
                "karate-config.js", "function fn(){ return { limit: 3, fromConfig: { id: '#? _ > limit' } } }",
                "schemas.js", "function fn(){ return { id: '#? _ > limit + 1' } }",
                "schema.json", "{ \"id\": \"#? _ > limit + 2\", \"sub\": \"##(sub)\" }",
                "schema.txt", "#? _ > limit + 3",
                "called.feature", FEATURE + "* def fromFeature = { id: '#? _ > limit + 4' }\n",
                "main.feature", FEATURE + """
                        * def sub = { ok: '#boolean' }
                        * match { id: 4 } == fromConfig
                        * def fromJs = call read('schemas.js')
                        * match { id: 5 } == fromJs
                        * match { id: 6 } == read('schema.json')
                        * def fromJson = read('schema.json')
                        * match { id: 6, sub: { ok: true } } == fromJson
                        * def fromText = karate.readAsString('schema.txt')
                        * match 7 == fromText.trim()
                        * def called = call read('called.feature')
                        * match { id: 8 } == called.fromFeature
                        * def single = karate.callSingle('called.feature')
                        * match { id: 8 } == single.fromFeature
                        """));
    }

    @Test
    void testMarkerThatNoTextHoldsSeesNoVariables() {
        String steps = """
                * def limit = 3
                * def marker = '#? _ > ' + '%s'
                * match 4 == marker
                """;
        assertPassed(run(steps.formatted("3")));
        ScenarioRuntime sr = run(steps.formatted("limit"));
        assertFailedWith(sr, "limit is not defined");
        assertFailedWith(sr, "this match marker is not in the test's own text, so it sees no variables:"
                + " write it in the step, or in a file loaded by read()");
        // a comment is not the text of the test
        assertFailed(run("# '#? _ > limit'\n" + steps.formatted("limit")));
    }

    @Test
    void testVariableIsTheObjectItWasGiven() {
        ScenarioRuntime sr = run("""
                * def a = { list: [1] }
                * def b = a
                * def c = ({ a: a })
                * def f = function(){ return a }
                * def d = f()
                * def e = a.list
                * copy g = a
                * set b.added = true
                * e.push(2)
                """);
        assertPassed(sr);
        Object a = sr.getVariable("a");
        assertSame(a, sr.getVariable("b"));
        assertSame(a, ((Map<?, ?>) sr.getVariable("c")).get("a"));
        assertSame(a, sr.getVariable("d"));
        matchVar(sr, "a", Map.of("list", List.of(1, 2), "added", true));
        matchVar(sr, "g", Map.of("list", List.of(1)));
    }

}
