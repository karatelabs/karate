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

import io.karatelabs.match.Result;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Match steps whose actual value is not XML, each with the outcome on record for it: pass, or
 * fail with its message, or the error evaluating it raised. The record ({@value #RECORD}, one
 * line a case: the step, a tab, the outcome) was taken before XML could be read the JSON way,
 * so a difference here is JSON matching having changed. {@link #main} takes a record of
 * {@link #corpus()}.
 */
class MatchJsonDifferentialTest {

    static final String RECORD = "match-json-outcomes.txt.gz";

    /** Variables by fixture name; every case of a fixture runs against one scenario that defined them. */
    static final Map<String, String> FIXTURES = new LinkedHashMap<>();

    static {
        FIXTURES.put("json", """
                * def data = { a: { 'b-c': null, d: 1, e: [null, 2], f: { g: null }, 'x.y': 3 }, list: [null, 'x', { k: null }, { k: 1 }], n: '3', t: 'true', nul: null, num: 3, flag: false }
                * def arr = [null, 1, [null], { k: null }, '2']
                * def nothing = null
                * def key = 'd'
                * def idx = 1
                * def same = function(x){ return x }
                """);
        FIXTURES.put("strings", """
                * def data = { items: '[1,2]', obj: '{ "k": 1 }', xml: '<r><x>1</x></r>', n: '3', dec: '3.0', t: 'true', one: '1', sp: ' 3 ', empty: '', nul: 'null', hash: '#string', num: 3 }
                * def jsonStr = '{ "a": [1, 2], "b": { "c": "3" } }'
                * def listStr = '[1, 2]'
                * def xmlStr = '<r><x>1</x></r>'
                * def numStr = '3'
                * def response = '{ "a": [1, 2], "b": { "c": "3" } }'
                """);
        // JSON that has the shape XML converts to: none of it is XML
        FIXTURES.put("keys", """
                * def data = { 'p:x': '1', 'q:y': { 'p:z': '2' }, _: 'v', '@': { id: '1' }, pair: { _: '3', '@': { a: '1' } }, nil: { _: null, '@': { 'xsi:nil': 'true' } }, ns: { _: { c: '1' }, '@': { 'xmlns:p': 'urn:p' } }, x: '9', list: [{ 'p:k': '1' }, { k: '2' }] }
                * def response = data
                """);
        // XML made JSON before the match
        FIXTURES.put("converted", """
                * def doc = <r xmlns:p="urn:p" id="7"><p:x>1</p:x><y a="2">t</y><z/><n xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/><i>1</i><i>2</i></r>
                * json data = doc
                * def part = data.r
                * string text = doc
                """);
        FIXTURES.put("response", """
                * def response = { a: { d: 1, e: [null, 2] }, list: [{ k: 1 }, { k: null }, 2], nul: null, n: '3' }
                """);
        FIXTURES.put("list-response", """
                * def response = [{ k: 1 }, { k: null }, 2, null, '3']
                """);
    }

    static final Map<String, List<String>> ACTUALS = new LinkedHashMap<>();

    static {
        ACTUALS.put("json", List.of(
                "data", "arr", "nothing", "key", "undefinedVar",
                "data.a", "data.a.d", "data.a.zz", "data.a.f", "data.a.f.g", "data.a.f.zz", "data.a.f.zz.deeper",
                "data.nul", "data.nul.deeper", "data.zz", "data.zz.deeper", "data.n", "data.t", "data.num", "data.flag",
                "data.list", "data.a.e", "data.a.e[0]", "data.a.e[1]", "data.a.e[5]", "data.list[2]", "data.list[2].k",
                "data.list[3].k", "data.list[2].zz", "data.list[9]", "data.list[9].k", "data.list[0]", "data.list[0].k",
                "arr[0]", "arr[1]", "arr[2]", "arr[2][0]", "arr[3].k", "arr[3].zz", "arr[4]", "arr[9]",
                "data['a']", "data['a']['b-c']", "data['a']['x.y']", "data['a']['zz']", "data['a']['zz']['deeper']",
                "data[\"a\"][\"d\"]", "data[\"a\"][\"zz\"]", "data['zz']", "data['nul']", "data['nul']['deeper']",
                "data.a['b-c']", "data.a['x.y']", "data.a['zz']", "data.a[\"d\"]", "data['a'].d", "data['a'].zz",
                "data['a'].f.g", "data['list'][2].k", "data['list'][0]", "data.list[2]['k']", "data.list[2]['zz']",
                "data[key]", "data.a[key]", "data['a'][key]", "data.a.e[idx]", "data.a.e[idx - 1]", "arr[idx]", "data.list[idx + 1].k",
                "data.list[*]", "data.list[*].k", "data.list[*].zz", "data.a.e[*]", "data.a[*]", "data[*]", "arr[*]", "arr[*].k",
                "data.zz[*]", "data.n[*]", "data.nul[*]", "nothing[*]", "data.list[2:]", "data.list[?(@.k)]", "data.list[?(@.k == 1)]",
                "data..k", "data..g", "data..zz", "data.a..g", "data.list..k", "arr..k", "data..e[1]", "data..*",
                "$data", "$data.a.d", "$data.a.zz", "$data.a.f.g", "$data.nul", "$data.list[*].k", "$data..k", "$data[*]",
                "$data.list[2].k", "$data.list[9]", "$data['a']['b-c']", "$data.a['x.y']", "$arr[0]", "$arr[1]", "$arr[9]",
                "$arr[*]", "$arr..k", "$nothing.a", "$nothing", "$undefinedVar.a", "$key.x", "$data.n.x",
                "data $", "data $.a.d", "data $.a.zz", "data $.a.f.g", "data $..k", "data $.list[*].k", "data $.list[9]",
                "data $['a']['b-c']", "arr $[0]", "arr $[*]", "arr $[9]", "nothing $.a", "key $.x", "undefinedVar $.a",
                "get data.a", "get data.a.d", "get data.a.zz", "get data $.a.d", "get data $.a.zz", "get data $..k",
                "get data.list[*].k", "get[0] data.list", "get[1] data.list[*].k", "get[9] data.list", "get[0] data $..k",
                "get arr $[0]", "get nothing $.a", "get data /a", "get nothing /a",
                "karate.get('data.a.d')", "karate.get('data.a.zz')", "karate.get('$data.a.zz')", "karate.get('$data.a.f.g')",
                "karate.get('$data..k')", "karate.get('data $.a.d')", "karate.get('zz', 5)", "karate.get('data.a.zz', 5)",
                "karate.jsonPath(data, '$.a.d')", "karate.jsonPath(data, '$.a.zz')", "karate.jsonPath(data, '$..k')",
                "karate.jsonPath(data, '$.list[*].k')", "karate.jsonPath(arr, '$[0]')", "karate.jsonPath(data.a, '$.f.g')",
                "karate.get('$data.a.d') && data.n", "karate.jsonPath(data, '$.a.d') && data.n", "data.a.d && data.n",
                "data.a.d + 1", "data.num + 1", "data.n + 1", "data.n * 1", "data.list.length", "data.a.e.length",
                "data.a.e.map(x => x)", "data.list.filter(x => x)", "same(data.a)", "same(data.n)", "same(data.a.zz)",
                "(data.a)", "(data.a.zz)", "(data.n)", "JSON.stringify(data.a.f)", "JSON.parse('{ \"k\": 1 }')",
                "karate.toJson(data.a)", "karate.toJson(data.a.f, true)", "karate.toJson({ a: null, b: 1 }, true)",
                "karate.toJson([data.a.f, data.a.f])", "karate.toJson([data.a.f, data.a.f])[1].g", "karate.toJson(data.n)",
                "karate.toString(data.a.f)", "karate.typeOf(data.a)", "karate.typeOf(karate.toJson(data.a))",
                "karate.sizeOf(data.list)", "karate.keysOf(data.a)", "karate.valuesOf(data.a.f)",
                "karate.match(data.n, 3).pass", "karate.match(\"data.n == 3\").pass", "karate.match(\"data.a.zz == '#notpresent'\").pass",
                "karate.copy(data.a)", "karate.merge(data.a.f, { h: 1 })", "karate.append(data.a.e, 3)",
                "data.num / 3", "data.num /3", "idx / 1", "idx /1",
                "$data/a", "$data /a", "$nothing/a", "$nothing /a", "$key/a", "$arr/a", "$data/a/d",
                "data /a", "nothing /a", "key /a", "/a", "/a/d",
                "nothing /idx", "nothing /2", "nothing / idx", "nothing /", "nothing /a/d", "nothing/a", "nothing //a",
                "$nothing/", "$nothing //a",
                "$", "$.a", "$[0]", "$..k", "response", "response.a"));
        ACTUALS.put("strings", List.of(
                "data", "data.items", "data.obj", "data.xml", "data.n", "data.dec", "data.t", "data.one", "data.sp",
                "data.empty", "data.nul", "data.hash", "data.num",
                "data.items[*]", "data.items[0]", "data.items..k", "data.obj.k", "data.obj[*]", "data.obj..k", "data.obj['k']",
                "data.xml.r", "data.xml.r.x", "data.xml[*]", "data.xml..x", "data.xml['r']", "data.n[*]", "data.n.x", "data.n[0]",
                "jsonStr", "jsonStr.a", "jsonStr.b.c", "jsonStr[*]", "jsonStr..c", "jsonStr['a']", "jsonStr.a[0]", "jsonStr.a[*]",
                "listStr", "listStr[0]", "listStr[*]", "listStr.length", "xmlStr", "xmlStr.r", "xmlStr.r.x", "xmlStr[*]", "xmlStr..x",
                "numStr", "numStr.x", "numStr[*]",
                "$data.items", "$data.items[*]", "$data.items[0]", "$data.obj.k", "$data.obj", "$data.xml.r", "$data.xml..x",
                "$jsonStr", "$jsonStr.a", "$jsonStr.b.c", "$jsonStr..c", "$jsonStr.a[*]", "$jsonStr.zz", "$listStr[0]", "$listStr[*]",
                "$xmlStr.r", "$xmlStr..x", "$numStr.x", "$numStr",
                "data $.items", "data $.items[*]", "data $.items[0]", "data $.obj.k", "data $.xml.r", "jsonStr $.a",
                "jsonStr $.b.c", "jsonStr $..c", "jsonStr $.zz", "listStr $[0]", "listStr $[*]", "xmlStr $.r", "xmlStr $..x", "numStr $.x",
                "get data.items", "get data $.items[*]", "get jsonStr $.a", "get[0] jsonStr $.a", "get[0] listStr", "get[0] data.items",
                "get xmlStr $.r", "get xmlStr /r/x", "get jsonStr.a",
                "karate.jsonPath(data, '$.items[*]')", "karate.jsonPath(data.items, '$[0]')", "karate.jsonPath(jsonStr, '$.a')",
                "karate.jsonPath(xmlStr, '$.r')", "karate.get('$jsonStr.a')", "karate.get('jsonStr $.a')", "karate.get('$data.items[*]')",
                "karate.get('data.items[*]')", "karate.toJson(jsonStr)", "karate.toJson(data.items)", "karate.toJson(xmlStr)",
                "karate.toJson(data.n)", "karate.toJson(data)", "karate.typeOf(data.xml)", "karate.typeOf(karate.toJson(data.obj))",
                "karate.xmlPath(xmlStr, '/r/x')", "karate.toString(data.items)",
                "$xmlStr/r/x", "$xmlStr /r/x", "$jsonStr/a", "$data/items", "xmlStr /r/x", "jsonStr /a", "/a", "/r/x",
                "$", "$.a", "$.a[0]", "$.a[*]", "$.b.c", "$..c", "$.zz", "$[0]", "response", "response.a", "response.b.c", "response[*]"));
        ACTUALS.put("keys", List.of(
                "data", "data.x", "data['p:x']", "data.y", "data['q:y']", "data['q:y'].z", "data['q:y']['p:z']", "data['q:y']['z']",
                "data._", "data['_']", "data['@']", "data['@'].id", "data.id", "data.pair", "data.pair._", "data.pair['@'].a",
                "data.pair.a", "data.nil", "data.nil._", "data.ns", "data.ns.c", "data.ns._.c", "data.ns['c']",
                "data.list", "data.list[0]", "data.list[0].k", "data.list[0]['p:k']", "data.list[1].k", "data.list[*].k", "data.list[*]['p:k']",
                "data..k", "data..z", "data..c", "data..x", "data..id", "data..['p:k']",
                "$data.x", "$data.y", "$data['q:y'].z", "$data['q:y']['p:z']", "$data.pair._", "$data.ns.c", "$data.ns._.c", "$data..k",
                "$data..z", "$data.list[*].k", "$data.nil._", "$data.nil",
                "data $.x", "data $.y", "data $['q:y'].z", "data $.ns.c", "data $..k", "data $..z", "data $.list[*].k", "data $.nil",
                "get data.y", "get data $.y", "get data $..z", "get[0] data.list[*].k", "get data.ns.c",
                "karate.jsonPath(data, '$.y')", "karate.jsonPath(data, '$..z')", "karate.jsonPath(data, '$..k')",
                "karate.jsonPath(data, '$.ns.c')", "karate.jsonPath(data, \"$['q:y'].z\")", "karate.get('$data.y')", "karate.get('data.ns.c')",
                "karate.toJson(data).y", "karate.toJson(data.ns)", "karate.toJson(data.nil)", "karate.toJson([data.ns, data.ns])[1].c",
                "karate.keysOf(data)", "karate.typeOf(data.pair)",
                "$.x", "$.y", "$['q:y'].z", "$.ns.c", "$..z", "$..k", "$.nil", "$.pair", "response.y", "response.ns.c", "response.nil",
                "response.pair", "response"));
        ACTUALS.put("converted", List.of(
                "data", "data.r", "data.r._", "data.r['@']", "data.r['@'].id", "data.r.id", "data.r.x", "data.r._.x", "data.r._['p:x']",
                "data.r._.y", "data.r._.y._", "data.r._.y['@'].a", "data.r._.y.a", "data.r._.z", "data.r._.n", "data.r._.n._",
                "data.r._.i", "data.r._.i[0]", "data.r._.i[*]", "data.r.i", "data.r.y", "data..x", "data..['p:x']", "data..y", "data..i", "data..a",
                "$data.r.x", "$data.r._.x", "$data.r._['p:x']", "$data..x", "$data..i", "$data.r._.n", "$data.r._.y",
                "data $.r.x", "data $.r._['p:x']", "data $..x", "data $..i", "data $.r._.n",
                "part", "part._", "part.x", "part._.x", "part._['p:x']", "part['@'].id", "part.id", "part._.y", "part._.n", "part._.i",
                "part..x", "part..i", "$part.x", "$part._['p:x']", "$part..x", "part $.x", "part $._['p:x']", "part $..i",
                "get data.r.x", "get data $..i", "get[1] data $..i", "get part.x",
                "karate.jsonPath(data, '$.r.x')", "karate.jsonPath(data, '$..x')", "karate.jsonPath(part, '$.x')",
                "karate.jsonPath(part, \"$._['p:x']\")", "karate.get('$data.r.x')", "karate.get('part.x')", "karate.typeOf(data)",
                "karate.typeOf(part)", "karate.keysOf(part._)", "text", "text.r", "text..x", "$text.r", "text $.r", "karate.typeOf(text)"));
        ACTUALS.put("response", List.of(
                "$", "$.a", "$.a.d", "$.a.zz", "$.a.e", "$.a.e[0]", "$.a.e[1]", "$.a.e[9]", "$.a.e[*]", "$.list", "$.list[*].k", "$.list[0].k",
                "$.list[1].k", "$.list[2].k", "$.list[9]", "$..k", "$..d", "$..zz", "$.nul", "$.nul.deeper", "$.zz", "$.n", "$[*]", "$['a']['d']",
                "$['a']['zz']", "$.list[?(@.k == 1)]", "$.list[2:]",
                "response", "response.a", "response.a.d", "response.a.zz", "response.a.e[0]", "response.a.e[1]", "response.list[*].k",
                "response.list[1].k", "response.list[9]", "response..k", "response..zz", "response.nul", "response.nul.deeper", "response.zz",
                "response['a']['d']", "response['a']['zz']", "response.a['zz']", "response.n", "response[*]",
                "$response.a.d", "$response.a.zz", "$response..k", "$response.list[*].k", "$response.nul", "response $.a.d", "response $..k",
                "response $.a.zz", "get response.a", "get response $..k", "get[0] response.list", "get[0] $..k", "get $.a.d", "get $..k",
                "get $.a.zz", "karate.get('$.a.d')", "karate.get('$..k')", "karate.get('$.a.zz')", "karate.jsonPath(response, '$..k')",
                "/a", "/a/d", "$response/a", "response /a", "get response /a"));
        ACTUALS.put("list-response", List.of(
                "$", "$[0]", "$[0].k", "$[1].k", "$[2]", "$[3]", "$[4]", "$[9]", "$[*]", "$[*].k", "$..k", "$[?(@.k)]", "$[1:]", "$.k", "$.zz",
                "response", "response[0]", "response[0].k", "response[1].k", "response[3]", "response[9]", "response[*].k", "response..k",
                "response.length", "$response[0].k", "$response[*].k", "$response[9]", "response $[0].k", "response $[*].k", "response $..k",
                "get[0] response", "get[1] $[*].k", "get $[0]", "get $..k", "get[0] $", "karate.get('$[0].k')", "karate.get('$[*].k')",
                "karate.jsonPath(response, '$[*].k')", "karate.sizeOf(response)"));
    }

    static final List<String> OPERATORS = List.of("==", "!=", "contains", "!contains", "contains only", "contains any",
            "contains deep", "contains only deep", "contains any deep", "within", "!within");

    // the operators a match each takes
    static final List<String> EACH_OPERATORS = OPERATORS.subList(0, 7);

    static final List<String> PRESENCE = List.of("null", "'#null'", "'#notnull'", "'#present'", "'#notpresent'", "'#ignore'", "'##string'");

    static final List<String> EXPECTEDS = List.of(
            "1", "2", "3", "3.0", "0", "'3'", "'1'", "'x'", "'t'", "'true'", "true", "false", "''", "' 3 '", "'[1,2]'",
            "'<r><x>1</x></r>'", "'{ \"k\": 1 }'",
            "{}", "[]", "[1, 2]", "[null, 2]", "[2]", "[null]", "[1, null]", "[null, 1, null]", "['1', '2']", "[{ k: 1 }]", "[{ k: null }]",
            "[{ k: '#notpresent' }]", "{ g: null }", "{ g: '#null' }", "{ g: '#notnull' }", "{ g: '##string' }", "{ g: '#notpresent' }",
            "{ k: 1 }", "{ k: null }", "{ k: '#number' }", "{ k: '##number' }", "{ k: '#present' }", "{ zz: '#notpresent' }",
            "{ d: 1 }", "{ d: '#number', zz: '##string' }", "{ c: '3' }", "{ c: 3 }", "{ a: [1, 2] }", "{ a: '#array', b: '#object' }",
            "{ x: '1' }", "{ 'p:x': '1' }", "{ x: '9' }", "{ z: '2' }", "{ 'p:z': '2' }", "{ c: '1' }", "{ _: { c: '1' } }",
            "{ _: '3', '@': { a: '1' } }", "{ _: '3' }", "{ _: null, '@': { 'xsi:nil': 'true' } }", "{ id: '7' }", "{ r: '#object' }",
            "{ y: 't' }", "{ y: { _: 't', '@': { a: '2' } } }", "{ i: ['1', '2'] }", "{ n: null }", "{ z: null }", "{ z: '' }",
            "<r><x>1</x></r>", "<x>1</x>", "<k>1</k>",
            "'#string'", "'#number'", "'#boolean'", "'#array'", "'#object'", "'#uuid'", "'#regex [0-9]+'", "'#regex .+'",
            "'#? _ > 1'", "'#? _ == 3'", "'#number? _ > 1'", "'#string? _.length == 1'", "'#notnull? _ != 0'", "'##number'", "'##null'",
            "'##array'", "'##object'", "'##boolean'", "'#[]'", "'#[2]'", "'#[5]'", "'#[] #number'", "'#[] ##number'", "'#[] #string'",
            "'#[] #object'", "'#[_ > 1]'", "'##[]'", "'#(idx)'", "'#(key)'", "'##(nothing)'", "'#(data.a.d)'", "'#(data.n)'",
            "data", "data.a", "data.n", "data.zz", "nothing", "key", "response", "karate.toJson(data)");

    record Case(String fixture, String step) {
    }

    /** Every actual of every fixture against the presence markers, and a spread of the other operators and expected values. */
    static List<Case> corpus() {
        List<Case> cases = new ArrayList<>();
        ACTUALS.forEach((fixture, actuals) -> {
            Set<String> steps = new LinkedHashSet<>();
            for (String actual : actuals) {
                for (String expected : PRESENCE) {
                    steps.add(actual + " == " + expected);
                }
                for (String operator : OPERATORS) {
                    boolean equality = operator.length() == 2;
                    for (String expected : PRESENCE) {
                        if (sampled(actual + operator + expected, equality ? 2 : 10)) {
                            steps.add(actual + " " + operator + " " + expected);
                        }
                    }
                    for (String expected : EXPECTEDS) {
                        if (sampled(actual + operator + expected, equality ? 16 : 80)) {
                            steps.add(actual + " " + operator + " " + expected);
                        }
                    }
                }
                if (actual.contains("list") || actual.contains("arr") || actual.contains("[*]") || actual.contains("..") || sampled(actual, 6)) {
                    for (String operator : EACH_OPERATORS) {
                        for (String expected : EXPECTEDS) {
                            if (sampled("each" + actual + operator + expected, 60)) {
                                steps.add("each " + actual + " " + operator + " " + expected);
                            }
                        }
                    }
                }
            }
            steps.forEach(step -> cases.add(new Case(fixture, step)));
        });
        return cases;
    }

    // a fixed one in every {@code of}, chosen by the text alone
    private static boolean sampled(String text, int of) {
        int h = text.hashCode();
        h ^= h >>> 15;
        h *= 0x2c1b3c6d;
        h ^= h >>> 12;
        return Math.floorMod(h, of) == 0;
    }

    static String outcome(ScenarioRuntime runtime, String step) {
        try {
            // the step stands for one a feature wrote, so its markers are the author's
            runtime.getAuthorTexts().add(step);
            Result result = runtime.getExecutor().evalMatchString(step, null);
            return result.pass ? "pass" : "fail " + result.message;
        } catch (Throwable e) {
            return "error " + e.getMessage();
        }
    }

    static Map<String, String> outcomes(String fixture, List<String> steps) {
        ScenarioRuntime runtime = TestUtils.run(FIXTURES.get(fixture));
        assertTrue(runtime.getResult().isPassed(), fixture);
        Map<String, String> outcomes = new LinkedHashMap<>();
        for (String step : steps) {
            outcomes.put(step, outcome(runtime, step));
        }
        return outcomes;
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    /** Writes the record of {@link #corpus()} as this build matches it to the file named. */
    public static void main(String[] args) throws IOException {
        Map<String, List<String>> steps = new LinkedHashMap<>();
        for (Case c : corpus()) {
            steps.computeIfAbsent(c.fixture, k -> new ArrayList<>()).add(c.step);
        }
        StringBuilder sb = new StringBuilder();
        steps.forEach((fixture, list) -> {
            sb.append("@ ").append(fixture).append('\n');
            outcomes(fixture, list).forEach((step, outcome) -> sb.append(step).append('\t').append(escape(outcome)).append('\n'));
        });
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(Path.of(args[0])))) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static List<String> record() throws IOException {
        try (InputStream in = new GZIPInputStream(MatchJsonDifferentialTest.class.getResourceAsStream(RECORD))) {
            return List.of(new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n"));
        }
    }

    // $name/xpath, with or without a space before the path: once read as a JsonPath when the variable was not XML
    private static final Pattern XPATH_OF_VARIABLE = Pattern.compile("(?:each )?\\$(\\w+) ?/.*");
    // $name/xpath of the variable that is null: once null, now an XPath that finds nothing. With no $ it is as on record
    private static final Pattern XPATH_OF_NULL = Pattern.compile("(?:each )?\\$nothing ?/.*");

    @Test
    void jsonMatchesAsOnRecord() throws IOException {
        Map<String, Map<String, String>> record = new LinkedHashMap<>();
        String name = null;
        for (String line : record()) {
            if (line.startsWith("@ ")) {
                name = line.substring(2);
                continue;
            }
            int tab = line.indexOf('\t');
            record.computeIfAbsent(name, k -> new LinkedHashMap<>()).put(line.substring(0, tab), line.substring(tab + 1));
        }
        int count = 0;
        List<String> different = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> fixture : record.entrySet()) {
            Map<String, String> recorded = fixture.getValue();
            Map<String, String> now = outcomes(fixture.getKey(), new ArrayList<>(recorded.keySet()));
            for (Map.Entry<String, String> e : now.entrySet()) {
                count++;
                String step = e.getKey();
                String was = recorded.get(step);
                String is = escape(e.getValue());
                Matcher xpath = XPATH_OF_VARIABLE.matcher(step);
                if (XPATH_OF_NULL.matcher(step).matches()) {
                    // meant: it is null and not present, as XmlMatchPairingTest holds it to. What passed for
                    // the null it was still passes, unless the expected value asks whether it is present
                    if (is.contains("is not XML (") || was.equals("pass") && !is.equals("pass") && !step.contains("present'")) {
                        different.add(fixture.getKey() + ": match " + step + "\n  was: " + was + "\n  is:  " + is);
                    }
                } else if (xpath.matches()) {
                    // the other difference meant: an XPath read from a variable that holds a value that is not XML says so
                    if (!is.startsWith("error '" + xpath.group(1) + "' is not XML (")) {
                        different.add(fixture.getKey() + ": match " + step + "\n  is:  " + is);
                    }
                } else if (!is.equals(was)) {
                    different.add(fixture.getKey() + ": match " + step + "\n  was: " + was + "\n  is:  " + is);
                }
            }
        }
        assertTrue(count > 20000, "the record holds " + count + " cases");
        assertEquals(List.of(), different, different.size() + " of " + count + " differ");
    }

    @Test
    void recordIsOfTheWholeCorpus() throws IOException {
        Set<String> recorded = new LinkedHashSet<>();
        String fixture = null;
        for (String line : record()) {
            if (line.startsWith("@ ")) {
                fixture = line.substring(2);
            } else {
                recorded.add(fixture + ": " + line.substring(0, line.indexOf('\t')));
            }
        }
        Set<String> generated = new LinkedHashSet<>();
        corpus().forEach(c -> generated.add(c.fixture + ": " + c.step));
        assertEquals(generated, recorded);
    }

}
