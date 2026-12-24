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

import io.karatelabs.common.Xml;
import io.karatelabs.js.Engine;
import io.karatelabs.match.Match;
import io.karatelabs.match.MemoryThreshold;
import io.karatelabs.match.Result;
import io.karatelabs.match.XmlActual;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every way of reading a value out of XML, against every kind of expected value, under each
 * operator and its negation: of the two exactly one holds.
 */
class XmlMatchPairingTest {

    static final String FIXTURE = """
            * def doc = <r xmlns:p="urn:p" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" id="7"><p:x>1</p:x><y a="2">t</y><z/><n xsi:nil="true"/><i>1</i><i>2</i><m><k>3</k><b>true</b></m><d>3.50</d><_><u>1</u></_></r>
            * def plain = <a><b>1</b><c>x</c></a>
            * def response = doc
            * def nil = <v xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/>
            * def nothing = null
            * def element = $doc/r/m
            * def held = doc.r.m
            * def heldJson = { k: '3', b: 'true' }
            * def json = { three: '3', decimal: '3.50', one: '1', yes: 'true', both: ['1', '2'], first: ['1'] }
            * def four = 4
            * def two = 2
            * def one = 1
            * def zero = 0
            * def em = 'm'
            * def zz = 'zz'
            * def probed = <r><t xmlns:p="urn:p">hello</t><a xmlns:p="urn:p"><k>1</k></a><b id="1" xmlns:p="urn:p">x</b><c>5</c><n xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/><e/><m><q xmlns:p="urn:p">7</q></m></r>
            * def state = { n: 0, says: true }
            * def probe = function(v){ state.n = state.n + 1; return state.says == 'second' ? state.n == 2 : state.says }
            """;

    static final List<String> ACTUALS = List.of(
            "doc", "plain", "response",
            "doc.r", "doc.r.x", "doc.r['p:x']", "doc.r._['p:x']", "doc.r.y", "doc.r.y._", "doc.r.y['@']", "doc.r.y['@'].a",
            "doc.r.z", "doc.r.n", "doc.r.i", "doc.r.i[0]", "doc.r.m", "doc.r.m.k", "doc.r.m.b", "doc.r.d", "doc.r['@'].id",
            "doc.r['@']", "doc.r._", "doc.r._.m", "doc.r._._", "doc['r']['m']['k']", "doc['r']['m']", "plain.a", "plain.a.b", "plain.a.c",
            "response.r.m.k", "response.r.m",
            "doc.r.i[*]", "doc..k", "doc..i", "doc..x", "doc..m", "$doc.r.m.k", "$doc.r.m", "$doc..k", "doc $.r.m.k", "doc $.r.m",
            "doc $..i", "$.r.m.k", "$.r.m", "$..k", "$..i", "get doc.r.m", "get doc $..k", "get[0] doc $..i", "get doc.r.m.k",
            "$doc/r/m/k", "doc /r/m/k", "/r/m/k", "/r/i", "$doc/r/i", "doc /r/i", "$doc/r/m", "doc /r/m", "/r/m", "$doc/r/n",
            "doc /r/n", "$doc/r/z", "doc /r/z", "$doc/r/@id", "doc /r/@id", "$doc/r/y", "doc /r/y", "$doc/r/y/@a", "$doc/r/d",
            "doc /r/d", "$doc/r/m/b", "get doc /r/m/k", "get doc /r/m", "get[0] doc /r/i", "doc count(/r/i)", "plain /a/b",
            "$plain/a", "plain /a", "$plain/a/c",
            "$doc/r/missing", "doc /r/missing", "$doc /r/missing", "/r/missing", "get doc /r/missing", "$doc/r/m/missing",
            "nil", "nil.v", "$nil/v", "nil /v", "nil $.v", "element", "element.m", "element.m.k", "element /m/k", "$element/m",
            "$doc/r", "doc /r/_", "$doc/r/i[1]", "doc.r.i[1]", "doc $.r.i", "$doc.r.i[0]", "doc..b", "$doc/r/y/@a", "doc //k",
            "doc.r.i['0']", "doc.r.i[\"1\"]", "doc.r.i[zero]", "doc.r.i[one - 1]", "doc.r[em]", "doc.r[em]['k']", "doc.r[em].b",
            "doc?.r", "doc?.r?.m?.k", "doc.r?.i?.[0]", "doc.r.m?.['k']", "doc.r?.z", "doc.r?.n", "doc?.['r'].d", "doc.r.y?.['@'][\"a\"]",
            "karate.get('doc').r.m.k");

    /**
     * Values that are not XML: a path that starts in XML and leaves it for a character, a length
     * or what a function returns, and a part of XML held in a variable. Each with the JSON it shows.
     */
    static final String[][] NOT_XML = {
            {"doc.r.d[0]", "json.three"}, {"doc.r.d.length", "four"}, {"doc.r.i.length", "two"}, {"doc.r.m.k[0]", "json.three"},
            {"doc.r.d.toString()", "json.decimal"}, {"doc.r.d.trim()", "json.decimal"}, {"doc.r.m.k.concat('')", "json.three"},
            {"doc.r.i.map(x => x)", "json.both"}, {"doc.r.i.slice(0, 1)", "json.first"}, {"doc.r.i[0].length", "one"},
            {"doc.r.i[0][0]", "json.one"}, {"karate.get('doc.r.m.k')", "json.three"}, {"karate.get('$doc.r.m')", "heldJson"},
            {"karate.jsonPath(doc, '$.r.m.k')", "json.three"}, {"karate.jsonPath(doc, '$.r.m')", "heldJson"},
            {"karate.toJson(doc).r._.m.k", "json.three"}, {"karate.toJson(doc).r._.m", "heldJson"}, {"(doc.r.m).k", "json.three"},
            {"([doc.r.m][0]).k", "json.three"}, {"({ m: doc.r.m }).m", "heldJson"}, {"held", "heldJson"}, {"held.k", "json.three"},
            {"held.b", "json.yes"}, {"karate.xmlPath(doc, '/r/m/k')", "json.three"}, {"karate.get('$doc/r/m/k')", "json.three"}};

    /** Paths that are not there: against a value both operators fail, as they do for JSON; a marker is still told apart. */
    static final List<String> NOT_PRESENT = List.of(
            "doc.r.zz", "doc.r.m.zz", "doc.r.zz.deeper", "doc['r']['zz']", "doc['r']['zz']['deeper']", "doc.r.i[5]",
            "plain.a.zz", "response.r.zz", "$.r.zz", "$doc.r.zz", "doc.r.z.deeper", "nil.v.deeper", "element.m.zz",
            "doc.r[zz]", "doc.r[zz].deeper", "doc.r?.zz", "doc.r.zz?.deeper", "doc.r.z?.deeper", "doc.r.i[four]", "doc.r.i['5']",
            "doc.r[em].zz", "doc.r[em]?.[zz]", "doc?.r?.zz?.deeper.more", "doc.r.i['01']");

    static final List<String> EXPECTEDS = List.of(
            "null", "1", "'1'", "2", "3", "'3'", "3.5", "'3.50'", "true", "'true'", "'t'", "''", "7", "'7'", "'x'",
            "{}", "[]", "[1, 2]", "['1', '2']", "[4]", "['1']", "[1]", "[3]", "[null]",
            "{ k: 3 }", "{ k: '3' }", "{ k: 4 }", "{ k: 3, b: true }", "{ k: '3', b: 'true' }", "{ k: '#number' }", "{ k: '#string' }",
            "{ b: true }", "{ x: 1 }", "{ 'p:x': '1' }", "{ 'p:x': 1 }", "{ u: 1 }", "{ _: { u: 1 } }", "{ _: 't', '@': { a: '2' } }",
            "{ _: 't' }", "{ a: '2' }", "{ r: '#object' }", "{ m: { k: 3 } }", "{ m: { k: 3, b: true } }", "{ b: 1 }", "{ b: 1, c: 'x' }",
            "{ a: { b: 1, c: 'x' } }", "{ zz: '#notpresent' }", "{ k: '#notpresent' }", "{ n: null }", "{ z: '' }", "{ z: null }",
            "{ i: [1, 2] }", "{ id: '7' }", "{ id: 7 }",
            "<k>3</k>", "<m><k>3</k><b>true</b></m>", "<m><k>3</k></m>", "<a><b>1</b><c>x</c></a>", "<y a=\"2\">t</y>", "<y>t</y>",
            "'#null'", "'#notnull'", "'#present'", "'#notpresent'", "'#ignore'", "'#string'", "'#number'", "'#boolean'", "'#array'",
            "'#object'", "'#[2]'", "'#[1]'", "'#[] #number'", "'#[] #string'", "'#? _ > 2'", "'#? _ == 3'", "'#number? _ > 2'",
            "'#string? _.length == 1'", "'##string'", "'##number'", "'##null'", "'#regex [0-9]+'", "'#(1)'", "'#(doc.r.m.k)'",
            "(1 / 0)", "(-1 / 0)", "(0 / 0)", "0", "false", "'false'", "' '", "(function(){ return 1 })", "(x => x)",
            "'#literal'", "'#'", "'##'", "'#xml'", "'#not a marker'", "'#regex .+'", "'#regex .*'", "'##regex [a-z]+'", "'#[]'",
            "'#[0]'", "'#[_ > 0]'", "'##[]'", "'#uuid'", "'#(null)'", "'#(^{ k: 3 })'", "'#(!^{ k: 4 })'", "'#? true'", "'#? false'",
            "'#notnull? true'", "'#null? true'", "'#present? true'", "'#string? true'", "'#number? true'", "'#boolean? true'",
            "'#array? true'", "'#object? true'", "'#ignore? true'", "'#notpresent? true'", "'##notnull'", "'##object'", "'##array'",
            "'##boolean'", "[[]]", "[{}]", "{ '@': {} }", "{ _: null }", "{ _: null, '@': {} }", "{ v: null }", "{ v: '#null' }",
            "<v xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:nil=\"true\"/>", "<v/>", "<r/>", "nil", "element",
            "held", "doc", "doc.r.m", "doc.r.i", "doc.r.m.k");

    /** Every operator there is, for what must hold of them all. */
    static final List<String> OPERATORS = List.of("==", "!=", "contains", "!contains", "contains only", "contains any",
            "contains deep", "contains only deep", "contains any deep", "within", "!within");
    static final List<String> EACH = OPERATORS.subList(0, 7);

    /** A positive operator and the operator that negates it. */
    static final String[][] PAIRS = {{"==", "!="}, {"contains", "!contains"}};

    private static ScenarioRuntime runtime(boolean namespaceAware) {
        ScenarioRuntime runtime = TestUtils.run((namespaceAware ? "* configure xmlNamespaceAware = true\n" : "") + FIXTURE);
        assertTrue(runtime.getResult().isPassed());
        return runtime;
    }

    static String outcome(ScenarioRuntime runtime, String step) {
        try {
            // the step stands for one a feature wrote, so its markers are the author's
            runtime.getAuthorTexts().add(step);
            Result result = runtime.getExecutor().evalMatchString(step, null);
            return result.pass ? "pass" : "fail " + result.message;
        } catch (Throwable e) {
            return error(e);
        }
    }

    // an error by its text, or by its class when the JVM itself throws it: once the code that
    // throws one is compiled the JVM leaves its text out, so the text is not the same from one
    // throw to the next
    static String error(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof NullPointerException || cause instanceof ClassCastException || cause instanceof ArithmeticException
                    || cause instanceof IndexOutOfBoundsException || cause instanceof ArrayStoreException) {
                return "error " + cause.getClass().getName();
            }
        }
        return "error " + e.getMessage();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void exactlyOneOfAnOperatorAndItsNegationHolds(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> broken = new ArrayList<>();
        for (String actual : ACTUALS) {
            for (String expected : EXPECTEDS) {
                for (String[] pair : PAIRS) {
                    count++;
                    String positive = outcome(runtime, actual + " " + pair[0] + " " + expected);
                    String negative = outcome(runtime, actual + " " + pair[1] + " " + expected);
                    // contains is not defined between two nulls, numbers or booleans, for JSON either: both say so
                    boolean undefined = positive.startsWith("error unexpected type (match contains)") && negative.equals(positive);
                    if (!undefined && positive.equals("pass") == negative.equals("pass")) {
                        broken.add(actual + " " + pair[0] + " | " + pair[1] + " " + expected + "\n  " + first(positive) + "\n  " + first(negative));
                    }
                }
            }
        }
        assertTrue(count > 10000, count + " pairs");
        assertEquals(List.of(), broken, broken.size() + " of " + count + " pairs");
    }

    static final List<String> SCALARS = List.of("0", "1", "1.0", "2", "3", "3.5", "3.50", "7", "35", "true", "false",
            "'1'", "'3'", "'3.5'", "'3.50'", "'true'", "'t'", "'ru'", "''", "'x'");
    static final List<String> CONTAINS = OPERATORS.subList(2, 9);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void textContainsANumberOrBooleanExactlyWhenItEqualsIt(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> broken = new ArrayList<>();
        for (String actual : ACTUALS) {
            if (!outcome(runtime, actual + " == '#string'").equals("pass")) {
                continue;
            }
            boolean path = actual.startsWith("doc.");
            for (String expected : SCALARS) {
                boolean string = expected.startsWith("'");
                boolean equal = outcome(runtime, actual + " == " + expected).equals("pass");
                for (String operator : CONTAINS) {
                    count++;
                    String outcome = outcome(runtime, actual + " " + operator + " " + expected);
                    if (!string) {
                        // by value, as == is: the text is the number or boolean or it is not
                        if (outcome.equals("pass") == (operator.equals("!contains") == equal)) {
                            broken.add(actual + " " + operator + " " + expected + ": " + first(outcome) + ", == " + equal);
                        }
                    } else if (path) {
                        // a string is contained in the text as in any string: the same value, no longer read by a path
                        String json = outcome(runtime, "(" + actual + ") " + operator + " " + expected);
                        if (outcome.equals("pass") != json.equals("pass")) {
                            broken.add(actual + " " + operator + " " + expected + ": " + first(outcome) + ", as JSON " + first(json));
                        }
                    }
                }
            }
        }
        assertTrue(count > 1500, count + " matches");
        assertEquals(List.of(), broken, broken.size() + " of " + count);
    }

    static final List<String> MISSING_XPATHS = List.of("doc /r/zz", "doc/r/zz", "$doc/r/zz", "$doc /r/zz", "get doc /r/zz", "/r/zz");

    /** An expected value as it is written and as the {@code #(…)} that evaluates to it. */
    static final String[][] EMBEDDED = {{"null", "'#(null)'"}, {"1", "'#(1)'"}, {"'1'", "'#(\"1\")'"}, {"''", "'#(\"\")'"},
            {"true", "'#(true)'"}, {"{}", "'#(({}))'"}, {"[]", "'#([])'"}, {"[null]", "'#([null])'"}, {"{ k: 3 }", "'#(({ k: 3 }))'"},
            {"[1, 2]", "'#([1, 2])'"}, {"'#notpresent'", "'#(\"#notpresent\")'"}, {"'#present'", "'#(\"#present\")'"},
            {"'#null'", "'#(\"#null\")'"}, {"'#notnull'", "'#(\"#notnull\")'"}, {"'#string'", "'#(\"#string\")'"},
            {"'##string'", "'#(\"##string\")'"}, {"'#ignore'", "'#(\"#ignore\")'"}, {"'#[]'", "'#(\"#[]\")'"},
            {"'#? _ == null'", "'#(\"#? _ == null\")'"}, {"'#? true'", "'#(\"#? true\")'"}, {"null", "'#(zero == 0 ? null : 1)'"}};

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resultOfAnEmbeddedExpressionMatchesAMissingXPathAsWhenWritten(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> broken = new ArrayList<>();
        for (String[] expected : EMBEDDED) {
            for (String operator : OPERATORS) {
                String first = null;
                for (String xpath : MISSING_XPATHS) {
                    count++;
                    String embedded = outcome(runtime, xpath + " " + operator + " " + expected[1]);
                    if (operator.equals("==") || operator.equals("!=")) {
                        String written = outcome(runtime, xpath + " " + operator + " " + expected[0]);
                        if (embedded.equals("pass") != written.equals("pass")) {
                            broken.add(xpath + " " + operator + " " + expected[1] + ": " + first(embedded) + ", written " + first(written));
                        }
                    }
                    // however the XPath is spelled, unless what the expression gives runs a script of its
                    // own, which sees what that spelling hands it. within keeps the engine's own definition
                    if (!expected[0].contains("?") && !operator.contains("within")) {
                        String verdict = embedded.equals("pass") ? "pass" : "fail";
                        if (first == null) {
                            first = verdict;
                        } else if (!first.equals(verdict)) {
                            broken.add(xpath + " " + operator + " " + expected[1] + ": " + first(embedded) + ", " + MISSING_XPATHS.getFirst() + " " + first);
                        }
                    }
                }
            }
        }
        assertTrue(count > 1300, count + " matches");
        assertEquals(List.of(), broken, broken.size() + " of " + count);
    }

    /** An XPath of a variable that is null, and the same spelling of one that finds nothing in XML. */
    static final String[][] OF_NULL = {{"$nothing/a", "$doc/r/zz"}, {"$nothing /a", "$doc /r/zz"}, {"$nothing//a", "$doc//zz"},
            {"$nothing /a/@id", "$doc /r/zz/@id"}, {"$nothing/a/b", "$doc/r/zz/b"}};

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xpathOfANullVariableMatchesAsOneThatFindsNothing(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> broken = new ArrayList<>();
        for (String[] pair : OF_NULL) {
            for (String expected : EXPECTEDS) {
                List<String> ofNull = steps(pair[0], expected);
                List<String> ofXml = steps(pair[1], expected);
                for (int i = 0; i < ofNull.size(); i++) {
                    count++;
                    String outcome = outcome(runtime, ofNull.get(i));
                    String missing = outcome(runtime, ofXml.get(i));
                    if (!outcome.equals(missing)) {
                        broken.add(ofNull.get(i) + ": " + first(outcome) + "\n  " + ofXml.get(i) + ": " + first(missing));
                    }
                }
            }
        }
        assertTrue(count > 5000, count + " matches");
        assertEquals(List.of(), broken, broken.size() + " of " + count);
    }

    // an element in a namespace, written with that prefix and that URI; declared where it stands or not at all
    private static String element(boolean nested, String prefix, String uri, boolean declared) {
        String p = prefix.isEmpty() ? "" : prefix + ":";
        String xmlns = !declared || uri.isEmpty() ? "" : " xmlns" + (prefix.isEmpty() ? "" : ":" + prefix) + "=\"" + uri + "\"";
        return nested ? "<" + p + "x" + xmlns + " " + p + "id=\"7\"><" + p + "y>1</" + p + "y><z>2</z></" + p + "x>"
                : "<" + p + "x" + xmlns + ">1</" + p + "x>";
    }

    /** Prefix and URI of the expected element, against an actual one that is {@code p} bound to {@code urn:a}. */
    static final String[][] NAMESPACES = {{"p", "urn:a"}, {"p", "urn:b"}, {"q", "urn:a"}, {"q", "urn:b"}, {"", "urn:a"}, {"", ""}};

    /** A part a path reads, {@code onElement} where its prefix is declared on the element and {@code onRoot} where an ancestor declares it. */
    static final List<String> PARTS = List.of("onElement.r.m", "$onElement.r.m", "onElement $.r.m", "onElement['r']['m']",
            "onRoot.r.m", "onRoot.r._.m", "$onRoot.r.m", "onRoot $.r._.m", "onRoot?.r?.m");

    // the XML parsed in one mode and matched in the other too, where the expected XML is of the other mode
    @ParameterizedTest
    @CsvSource({"false, false", "true, true", "false, true", "true, false"})
    void partMatchesExpectedXmlAsTheElementItWasReadFromDoes(boolean parsedAware, boolean matchedAware) {
        int count = 0;
        List<String> broken = new ArrayList<>();
        for (boolean nested : new boolean[]{false, true}) {
            ScenarioRuntime runtime = TestUtils.run("* configure xmlNamespaceAware = " + parsedAware + "\n"
                    + "* def onElement = <r><m>" + element(nested, "p", "urn:a", true) + "</m></r>\n"
                    + "* def onRoot = <r xmlns:p=\"urn:a\"><m>" + element(nested, "p", "urn:a", false) + "</m></r>\n"
                    + "* def alone = " + element(nested, "p", "urn:a", true) + "\n"
                    + "* configure xmlNamespaceAware = " + matchedAware + "\n");
            assertTrue(runtime.getResult().isPassed());
            for (String[] namespace : NAMESPACES) {
                String expected = element(nested, namespace[0], namespace[1], true);
                for (String part : PARTS) {
                    for (String operator : OPERATORS) {
                        count++;
                        String outcome = outcome(runtime, part + " " + operator + " " + expected);
                        String element = outcome(runtime, "alone " + operator + " " + expected);
                        if (outcome.startsWith("error") || outcome.equals("pass") != element.equals("pass")) {
                            broken.add(part + " " + operator + " " + expected + ": " + first(outcome) + "\n  alone: " + first(element));
                        }
                    }
                }
            }
        }
        assertTrue(count > 1000, count + " matches");
        assertEquals(List.of(), broken, broken.size() + " of " + count);
    }

    /** The children a part starts with, in document order: {@code p} and {@code q} are one namespace, so three of them are one name. */
    static final String[][] CHILDREN = {{"p:x", "1"}, {"q:x", "2"}, {"p:x", "3"}, {"p:y", "4"}, {"z", "5"}, {"q:w", "6"}};

    /** Names a change may write: those of the XML, others it never had, and the null a map takes for a key. */
    static final List<String> NAMES = Arrays.asList("p:x", "q:x", "p:y", "z", "q:w", "n", "p:n", "x", null);

    private static String box(String namespaces, List<String[]> children) {
        StringBuilder xml = new StringBuilder("<o " + namespaces + "><r><box>");
        children.forEach(child -> xml.append('<').append(child[0]).append('>').append(child[1] == null ? "" : child[1])
                .append("</").append(child[0]).append('>'));
        return xml.append("</box></r></o>").toString();
    }

    private static String expected(String namespaces, List<String[]> children) {
        String xml = box(namespaces, children);
        return "<box " + namespaces + ">" + xml.substring(xml.indexOf("<box>") + 5, xml.indexOf("</r>"));
    }

    // the part a path reads at o.r, and the children of the box in it
    @SuppressWarnings("unchecked")
    private static Map<String, Object>[] part(String xml, boolean namespaceAware) {
        Map<String, Object> root = (Map<String, Object>) Xml.toObject(Xml.toXmlDoc(xml, namespaceAware));
        Map<String, Object> r = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) root.get("o")).get("_")).get("r");
        return new Map[]{r, (Map<String, Object>) r.get("box")};
    }

    // one change to a map, which a plain map takes as the map of the XML does
    private static Consumer<Map<String, Object>> change(Random random) {
        String name = NAMES.get(random.nextInt(NAMES.size()));
        String text = random.nextInt(8) == 0 ? null : "t" + random.nextInt(4);
        int at = random.nextInt(6);
        boolean keep = random.nextBoolean();
        return switch (random.nextInt(22)) {
            case 0, 1, 2 -> map -> map.put(name, text);
            case 3, 4 -> map -> map.remove(name);
            case 5 -> map -> map.keySet().remove(name);
            case 6 -> map -> map.entrySet().removeIf(entry -> Objects.equals(entry.getKey(), name));
            case 7 -> map -> map.values().remove(text);
            case 8 -> map -> {
                Iterator<Map.Entry<String, Object>> entries = map.entrySet().iterator();
                for (int i = 0; entries.hasNext(); i++) {
                    entries.next();
                    if (i == at) {
                        entries.remove();
                    }
                }
            };
            case 9 -> Map::clear;
            case 10 -> map -> ((LinkedHashMap<String, Object>) map).pollFirstEntry();
            case 11 -> map -> ((LinkedHashMap<String, Object>) map).pollLastEntry();
            case 12 -> map -> map.keySet().retainAll(NAMES.subList(at, NAMES.size()));
            case 13 -> map -> map.compute(name, (key, value) -> keep ? text : null);
            case 14 -> map -> map.merge(name, text, (was, value) -> keep ? value : null);
            case 15 -> map -> map.putIfAbsent(name, text);
            case 16 -> map -> map.computeIfAbsent(name, key -> text);
            case 17 -> map -> map.replace(name, text);
            case 18 -> map -> {
                Map<String, Object> entries = new LinkedHashMap<>();
                entries.put(name, text);
                entries.put(NAMES.get(at), text + "b");
                map.putAll(entries);
            };
            case 19 -> map -> map.entrySet().forEach(entry -> {
                if (Objects.equals(entry.getKey(), name)) {
                    entry.setValue(text);
                }
            });
            case 20 -> map -> ((LinkedHashMap<String, Object>) map).reversed().remove(name);
            default -> map -> ((LinkedHashMap<String, Object>) map).reversed().put(name, text);
        };
    }

    /**
     * A part of XML after any changes to its map matches as a map of the entries it has left
     * would: one read from XML that has only the elements whose entries were never removed,
     * with the values they have now, to which the others are then put. So a name that was
     * removed and put again is as one the XML never had, and a value that was replaced is of
     * the element it replaced.
     */
    @ParameterizedTest
    @CsvSource({"false, false", "true, true", "false, true", "true, false"})
    @SuppressWarnings("unchecked")
    void partChangedInAnyWayMatchesAsOneBuiltOfWhatItHasLeft(boolean parsedAware, boolean expectedAware) {
        String namespaces = "xmlns:p=\"urn:a\" xmlns:q=\"urn:a\"";
        Engine engine = new Engine();
        int passed = 0;
        int putAgain = 0;
        List<String> broken = new ArrayList<>();
        for (int seed = 0; seed < 1500; seed++) {
            Random random = new Random(seed);
            Map<String, Object>[] changed = part(box(namespaces, List.of(CHILDREN)), parsedAware);
            Map<String, Object> model = new LinkedHashMap<>(changed[1]);
            Set<String> survivors = new LinkedHashSet<>(model.keySet());
            for (int i = random.nextInt(7); i > 0; i--) {
                Consumer<Map<String, Object>> change = change(random);
                assertEquals(thrownBy(change, model), thrownBy(change, changed[1]), "seed " + seed);
                survivors.retainAll(model.keySet());
            }
            assertEquals(new ArrayList<>(model.entrySet()), new ArrayList<>(changed[1].entrySet()), "seed " + seed);
            // the XML of the entries that were never removed: in document order while each has the values it had
            List<String[]> left = new ArrayList<>();
            if (!survivors.contains("p:x") || model.get("p:x") instanceof List) {
                Map<String, Integer> seen = new HashMap<>();
                for (String[] child : CHILDREN) {
                    if (survivors.contains(child[0])) {
                        int at = seen.merge(child[0], 1, Integer::sum) - 1;
                        left.add(new String[]{child[0], (String) (model.get(child[0]) instanceof List<?> list ? list.get(at) : model.get(child[0]))});
                    }
                }
            } else {
                survivors.forEach(name -> left.add(new String[]{name, (String) model.get(name)}));
            }
            left.add(new String[]{"gone", "0"}); // so that there is a map when nothing is left
            Map<String, Object>[] built = part(box(namespaces, left), parsedAware);
            built[1].remove("gone");
            model.forEach((name, value) -> {
                if (!survivors.contains(name)) {
                    built[1].put(name, value);
                }
            });
            assertEquals(new ArrayList<>(model.entrySet()), new ArrayList<>(built[1].entrySet()), "seed " + seed);
            if (!Objects.equals(Xml.expandedOf(built[0]), Xml.expandedOf(changed[0])) || !Objects.equals(Xml.localOf(built[0]), Xml.localOf(changed[0]))) {
                broken.add("seed " + seed + ": " + Xml.expandedOf(changed[0]) + "\n  built: " + Xml.expandedOf(built[0]));
            }
            putAgain += model.keySet().stream().anyMatch(name -> name != null && name.contains(":") && !survivors.contains(name)) ? 1 : 0;
            // expected: what the part has, each prefix bound as the XML bound it; the same in another namespace; what the XML had
            List<String[]> has = new ArrayList<>();
            model.forEach((name, value) -> {
                if (name != null) {
                    (value instanceof List<?> list ? (List<Object>) list : Collections.singletonList(value)).forEach(text -> has.add(new String[]{name, (String) text}));
                }
            });
            String other = "xmlns:p=\"urn:b\" xmlns:q=\"urn:a\"";
            for (String xml : List.of(expected(namespaces, has), expected(other, has), expected(namespaces, List.of(CHILDREN)))) {
                Node expected = Xml.toXmlDoc(xml, expectedAware);
                for (Match.Type type : List.of(Match.Type.EQUALS, Match.Type.NOT_EQUALS, Match.Type.CONTAINS, Match.Type.NOT_CONTAINS)) {
                    String ofChanged = match(engine, type, changed[0], expected);
                    String ofBuilt = match(engine, type, built[0], expected);
                    passed += ofChanged.equals("pass") ? 1 : 0;
                    if (!ofChanged.equals(ofBuilt)) {
                        broken.add("seed " + seed + " " + type + " " + xml + ": " + first(ofChanged) + "\n  built: " + first(ofBuilt));
                    }
                }
            }
        }
        assertEquals(List.of(), broken, broken.size() + " broken");
        assertTrue(passed > 500 && putAgain > 100, passed + " passed, " + putAgain + " with a name put again");
    }

    private static String match(Engine engine, Match.Type type, Object actual, Object expected) {
        XmlActual xml = new XmlActual();
        xml.read();
        try {
            Result result = Match.execute(engine, null, "$", type, actual, expected, false, xml);
            return result.pass ? "pass" : "fail " + result.message;
        } catch (RuntimeException e) {
            return error(e);
        }
    }

    private static Object plain(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, child) -> copy.put(key, plain(child)));
            return copy;
        }
        return value instanceof List<?> list ? list.stream().map(XmlMatchPairingTest::plain).collect(Collectors.toCollection(ArrayList::new)) : value;
    }

    private static Map<String, Object> entries(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    /**
     * A null key, which only Java can put, is to a match what it is in any map: a part that
     * has one, at its top or below, gives what a plain map of the same entries gives, the
     * error of a map that cannot be written as JSON included. Nothing that reads the names of
     * a part stops at it first.
     */
    @ParameterizedTest
    @CsvSource({"false", "true"})
    @SuppressWarnings("unchecked")
    void partWithANullKeyMatchesAsAPlainMapWithOneDoes(boolean namespaceAware) {
        Engine engine = new Engine();
        List<Object> expecteds = List.of(entries("x", "1", "y", "2"), entries("x", "1", "y", "2", null, "3"), entries(null, "3"),
                entries("x", "1"), entries("x", "9"), entries("x", "1", "k", entries("y", "2")), entries("x", "1", "k", entries("y", "2", null, "3")),
                entries("k", entries(null, "3")), entries("x", "1", "k", "#object"), entries("x", "#string", "y", "#notnull"), "#object",
                "#notnull", "#[1]", List.of(entries(null, "3")), Xml.toXmlDoc("<r><x>1</x><y>2</y></r>", namespaceAware),
                Xml.toXmlDoc("<r><x>1</x><k><y>2</y></k></r>", namespaceAware));
        int errors = 0;
        int passed = 0;
        List<String> different = new ArrayList<>();
        for (String xml : List.of("<r><x>1</x><y>2</y></r>", "<r><x>1</x><k><y>2</y></k></r>", "<p:r xmlns:p=\"urn:p\"><p:x>1</p:x><p:y>2</p:y></p:r>")) {
            for (boolean below : List.of(false, true)) {
                Map<String, Object> root = (Map<String, Object>) Xml.toObject(Xml.toXmlDoc(xml, namespaceAware));
                Object content = root.values().iterator().next();
                Map<String, Object> part = (Map<String, Object>) (content instanceof Map<?, ?> pair && pair.containsKey("@") ? pair.get("_") : content);
                (below && part.get("k") instanceof Map<?, ?> child ? (Map<String, Object>) child : part).put(null, "3");
                for (Object actual : List.of(part, root)) {
                    for (Object expected : expecteds) {
                        for (Match.Type type : Match.Type.values()) {
                            String ofPlain;
                            try {
                                Result result = Match.execute(engine, type, plain(actual), expected, false);
                                ofPlain = result.pass ? "pass" : "fail";
                            } catch (RuntimeException e) {
                                ofPlain = error(e);
                            }
                            String held;
                            try {
                                Result result = Match.execute(engine, type, actual, expected, false);
                                held = result.pass ? "pass" : "fail";
                            } catch (RuntimeException e) {
                                held = error(e);
                            }
                            errors += ofPlain.startsWith("error") ? 1 : 0;
                            passed += ofPlain.equals("pass") ? 1 : 0;
                            if (!held.equals(ofPlain)) {
                                different.add(xml + " " + type + " " + (expected instanceof Node node ? Xml.toString(node) : expected) + ": " + held + ", a plain map: " + ofPlain);
                            }
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), different, different.size() + " differ");
        assertTrue(errors > 100 && passed > 100, errors + " errors, " + passed + " passed");
    }

    private static Class<?> thrownBy(Consumer<Map<String, Object>> change, Map<String, Object> map) {
        try {
            change.accept(map);
            return null;
        } catch (RuntimeException e) {
            return e.getClass();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pathThatIsNotThereFailsBothAgainstAValue(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        List<String> broken = new ArrayList<>();
        for (String actual : NOT_PRESENT) {
            for (String expected : EXPECTEDS) {
                for (String[] pair : PAIRS) {
                    boolean positive = outcome(runtime, actual + " " + pair[0] + " " + expected).equals("pass");
                    boolean negative = outcome(runtime, actual + " " + pair[1] + " " + expected).equals("pass");
                    boolean marker = expected.startsWith("'#");
                    if (marker ? positive == negative : positive || negative) {
                        broken.add(actual + " " + pair[0] + " | " + pair[1] + " " + expected + ": " + positive + ", " + negative);
                    }
                }
            }
        }
        assertEquals(List.of(), broken);
    }

    private static List<String> steps(String actual, String expected) {
        List<String> steps = new ArrayList<>();
        OPERATORS.forEach(operator -> steps.add(actual + " " + operator + " " + expected));
        EACH.forEach(operator -> steps.add("each " + actual + " " + operator + " " + expected));
        return steps;
    }

    // a list too large for memory is kept on disk as JSON, which holds nothing of what XML said of
    // a value: what was read out of XML, and the XML expected of it, are never kept there
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void matchIsTheSameWhenItsListsAreKeptOnDisk(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        // contains wraps what is expected in a list: one of JSON goes to disk as it always did, which
        // is slow and tells nothing here, so contains is run against what is expected out of XML only
        List<String> ofXml = List.of("nil", "element", "held", "doc", "doc.r.m", "doc.r.i", "doc.r.m.k");
        List<String> steps = new ArrayList<>();
        for (String actual : ACTUALS) {
            for (String expected : EXPECTEDS) {
                boolean xml = expected.startsWith("<") || ofXml.contains(expected);
                for (String operator : OPERATORS) {
                    if (xml || !operator.contains("contains")) {
                        steps.add(actual + " " + operator + " " + expected);
                    }
                }
            }
        }
        List<String> inMemory = new ArrayList<>(steps.size());
        for (String step : steps) {
            inMemory.add(verdict(outcome(runtime, step)));
        }
        List<String> differs = new ArrayList<>();
        try (MemoryThreshold everyList = new MemoryThreshold(1)) {
            for (int i = 0; i < steps.size(); i++) {
                String onDisk = verdict(outcome(runtime, steps.get(i)));
                if (!onDisk.equals(inMemory.get(i))) {
                    differs.add(steps.get(i) + "\n  " + inMemory.get(i) + "\n  " + onDisk);
                }
            }
        }
        assertTrue(steps.size() > 75000, steps.size() + " matches");
        assertEquals(List.of(), differs, differs.size() + " of " + steps.size() + " matches");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void noMatchOverXmlThrows(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> thrown = new ArrayList<>();
        List<String> actuals = new ArrayList<>(ACTUALS);
        actuals.addAll(NOT_PRESENT);
        for (String actual : actuals) {
            for (String expected : EXPECTEDS) {
                for (String step : steps(actual, expected)) {
                    count++;
                    String outcome = outcome(runtime, step);
                    if (outcome.startsWith("error")) {
                        thrown.add(step + "\n  " + first(outcome));
                    }
                }
            }
        }
        assertTrue(count > 250000, count + " matches");
        assertEquals(List.of(), thrown, thrown.size() + " of " + count + " matches");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void valueThatIsNotXmlMatchesAsTheJsonItShows(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> differs = new ArrayList<>();
        for (String[] pair : NOT_XML) {
            for (String expected : EXPECTEDS) {
                List<String> read = steps(pair[0], expected);
                List<String> json = steps(pair[1], expected);
                for (int i = 0; i < read.size(); i++) {
                    count++;
                    String outcome = verdict(outcome(runtime, read.get(i)));
                    String asJson = verdict(outcome(runtime, json.get(i)));
                    if (!outcome.equals(asJson)) {
                        differs.add(read.get(i) + ": " + outcome + "\n  " + json.get(i) + ": " + asJson);
                    }
                }
            }
        }
        assertTrue(count > 60000, count + " matches");
        assertEquals(List.of(), differs, differs.size() + " of " + count + " matches");
    }

    /** One step written each way JavaScript has for it: by name, quoted, computed, and in an optional chain. */
    static final String[][] SPELLINGS = {
            {"doc.r.i[0]", "doc.r.i['0']", "doc.r.i[\"0\"]", "doc.r.i[zero]", "doc.r.i[one - 1]", "doc.r?.i?.[0]", "doc?.r.i[zero]",
                    "doc['r']['i'][0]", "karate.get('doc').r.i[0]"},
            {"doc.r.m.k", "doc.r['m'].k", "doc.r[em].k", "doc.r[em]['k']", "doc.r.m?.k", "doc?.r?.m?.['k']", "doc.r[em][\"k\"]"},
            {"doc.r.m", "doc.r['m']", "doc.r[em]", "doc.r?.m", "doc?.['r'][em]"},
            {"doc.r.i", "doc.r['i']", "doc.r?.i", "doc?.r?.['i']"},
            {"doc.r.x", "doc.r['x']", "doc.r?.x", "doc.r['p:x']", "doc.r?.['p:x']"},
            {"doc.r.y", "doc.r['y']", "doc.r?.y"}, {"doc.r.y['@'].a", "doc.r.y['@']['a']", "doc.r.y?.['@']?.a"},
            {"doc.r.z", "doc.r['z']", "doc.r?.z"}, {"doc.r.n", "doc.r['n']", "doc.r?.n"}, {"doc.r.d", "doc.r['d']", "doc?.r?.d"},
            {"doc.r.zz", "doc.r['zz']", "doc.r[zz]", "doc.r?.zz", "doc?.r?.[zz]"},
            {"doc.r.zz.deeper", "doc.r[zz].deeper", "doc.r.zz?.deeper", "doc.r[zz]?.['deeper']", "doc.r.zz['deeper']"},
            {"doc.r.z.deeper", "doc.r.z?.deeper", "doc.r['z']['deeper']", "doc.r?.z?.deeper"},
            {"doc.r.i[5]", "doc.r.i['5']", "doc.r.i[four + 1]", "doc.r.i?.[5]"},
            {"doc.r.d.length", "doc.r.d['length']", "doc.r.d?.length", "doc.r['d'].length"},
            {"doc.r.d[0]", "doc.r.d[zero]", "doc.r.d['0']", "doc.r.d?.[0]"}};

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stepMatchesTheSameHoweverItIsWritten(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> differs = new ArrayList<>();
        for (String[] spellings : SPELLINGS) {
            for (String expected : EXPECTEDS) {
                List<String> first = steps(spellings[0], expected);
                for (int s = 1; s < spellings.length; s++) {
                    List<String> other = steps(spellings[s], expected);
                    for (int i = 0; i < first.size(); i++) {
                        count++;
                        String outcome = verdict(outcome(runtime, first.get(i)));
                        String same = verdict(outcome(runtime, other.get(i)));
                        if (!outcome.equals(same)) {
                            differs.add(first.get(i) + ": " + outcome + "\n  " + other.get(i) + ": " + same);
                        }
                    }
                }
            }
        }
        assertTrue(count > 100000, count + " matches");
        assertEquals(List.of(), differs, differs.size() + " of " + count + " matches");
    }

    /** One value each, most of them with two readings: a pair and what it reduces to, nil and its element, null and not present. */
    static final List<String> SINGLE = List.of(
            "probed.r.t", "probed.r.a", "probed.r.b", "probed.r.c", "probed.r.n", "probed.r.e", "probed.r.zz", "probed.r.m",
            "probed.r.m.q", "probed.r.zz.deeper", "probed /r/t", "$probed/r/c", "$probed/r/n", "probed /r/m", "$probed/r/b",
            "probed /r/zz", "probed/r/zz", "$probed/r/zz", "$probed /r/zz", "get probed /r/zz", "probed", "$probed.r.t", "probed $.r.m.q");

    /** Markers that evaluate script, each calling {@code probe} once for a value. */
    static final List<String> SCRIPTED = List.of(
            "'#? probe(_)'", "'#string? probe(_)'", "'#number? probe(_)'", "'#object? probe(_)'", "'#notnull? probe(_)'",
            "'#null? probe(_)'", "'#present? probe(_)'", "'#notpresent? probe(_)'", "'#ignore? probe(_)'", "'##string? probe(_)'",
            "'##object? probe(_)'", "'#(probe(_))'", "'#(probe(_) ? _ : 1)'", "'#[] #? probe(_)'", "'#[probe(_)]'",
            "{ q: '#? probe(_)' }", "{ q: '#number? probe(_)' }", "{ k: '#string? probe(_)' }", "{ r: '#? probe(_)' }");

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scriptOfAMarkerRunsOnceForAValue(boolean namespaceAware) {
        ScenarioRuntime runtime = runtime(namespaceAware);
        int count = 0;
        List<String> broken = new ArrayList<>();
        for (String actual : SINGLE) {
            for (String expected : SCRIPTED) {
                for (String operator : OPERATORS) {
                    // what the script says the first time decides which reading would be tried next, were there one
                    for (String says : List.of("true", "false", "'second'")) {
                        count++;
                        runtime.eval("state.n = 0; state.says = " + says);
                        String step = actual + " " + operator + " " + expected;
                        String outcome = outcome(runtime, step);
                        int calls = ((Number) runtime.eval("state.n")).intValue();
                        if (calls > 1 || outcome.startsWith("error")) {
                            broken.add(step + " (" + says + "): " + calls + " calls, " + first(outcome));
                        }
                    }
                }
            }
        }
        assertTrue(count > 14000, count + " matches");
        assertEquals(List.of(), broken, broken.size() + " of " + count + " matches");
    }

    // pass, fail or error: the message names the path, which the two spell differently
    private static String verdict(String outcome) {
        return outcome.substring(0, Math.min(outcome.length(), outcome.startsWith("error") ? 5 : 4));
    }

    private static String first(String outcome) {
        String line = outcome.lines().limit(2).reduce((a, b) -> a + b).orElse("");
        return line.length() > 160 ? line.substring(0, 160) : line;
    }

}
