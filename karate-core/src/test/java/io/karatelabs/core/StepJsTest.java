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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for JavaScript integration with Gherkin steps.
 * Based on V1's js-arrays.feature.
 */
class StepJsTest {

    // ========== JS Arrays in Match ==========

    @Test
    void testArraysReturnedFromJsCanBeUsedInMatch() {
        ScenarioRuntime sr = run("""
            * def fun = function(){ return ['foo', 'bar', 'baz'] }
            * def json = ['foo', 'bar', 'baz']
            * match json == fun()
            * def expected = fun()
            * match json == expected
            """);
        assertPassed(sr);
    }

    @Test
    void testArraysReturnedFromJsCanBeModifiedUsingSet() {
        ScenarioRuntime sr = run("""
            * def fun = function(){ return [{a: 1}, {a: 2}, {b: 3}] }
            * def json = fun()
            * set json[1].a = 5
            * match json == [{a: 1}, {a: 5}, {b: 3}]
            """);
        assertPassed(sr);
    }

    @Test
    void testNestedArraysConvertCorrectly() {
        ScenarioRuntime sr = run("""
            * def actual = ({ a: [1, 2, 3] })
            * match actual == { a: [1, 2, 3] }
            """);
        assertPassed(sr);
    }

    // ========== Object Comparison ==========

    @Test
    void testComparingTwoPayloads() {
        ScenarioRuntime sr = run("""
            * def foo = { hello: 'world', baz: 'ban' }
            * def bar = { baz: 'ban', hello: 'world' }
            * match foo == bar
            """);
        assertPassed(sr);
    }

    @Test
    void testContainsDeepNestedJson() {
        ScenarioRuntime sr = run("""
            * def original = { a: 1, b: 2, c: 3, d: { a: 1, b: 2 } }
            * def expected = { a: 1, c: 3, d: { b: 2 } }
            * match original !contains expected
            * match original contains deep expected
            """);
        assertPassed(sr);
    }

    @Test
    void testContainsDeepNestedArray() {
        ScenarioRuntime sr = run("""
            * def original = { a: 1, arr: [ { b: 2, c: 3 }, { b: 3, c: 4 } ] }
            * def expected = { a: 1, arr: [ { b: 2 }, { c: 4 } ] }
            * match original !contains expected
            * match original contains deep expected
            """);
        assertPassed(sr);
    }

    // ========== Optional JSON Values ==========

    @Test
    void testOptionalJsonValues() {
        ScenarioRuntime sr = run("""
            * def response = [{a: 'one', b: 'two'}, { a: 'one' }]
            * match each response contains { a: 'one', b: '##string' }
            """);
        assertPassed(sr);
    }

    // ========== Null / NotPresent Checks ==========

    @Test
    void testNullAndNotPresentChecks() {
        ScenarioRuntime sr = run("""
            * def foo = { }
            * match foo != { a: '#present' }
            * match foo == { a: '#notpresent' }
            * match foo == { a: '#ignore' }
            * match foo == { a: '##null' }
            * match foo != { a: '#null' }
            * match foo != { a: '#notnull' }
            * match foo == { a: '##notnull' }
            * match foo != { a: null }
            """);
        assertPassed(sr);
    }

    @Test
    void testNullValueChecks() {
        ScenarioRuntime sr = run("""
            * def foo = { a: null }
            * match foo == { a: null }
            * match foo == { a: '#null' }
            * match foo == { a: '##null' }
            * match foo != { a: '#notnull' }
            * match foo == { a: '##notnull' }
            * match foo == { a: '#present' }
            * match foo == { a: '#ignore' }
            * match foo != { a: '#notpresent' }
            """);
        assertPassed(sr);
    }

    @Test
    void testPresentValueChecks() {
        ScenarioRuntime sr = run("""
            * def foo = { a: 1 }
            * match foo == { a: 1 }
            * match foo == { a: '#number' }
            * match foo == { a: '#notnull' }
            * match foo == { a: '##notnull' }
            * match foo != { a: '#null' }
            * match foo != { a: '##null' }
            * match foo == { a: '#present' }
            * match foo == { a: '#ignore' }
            * match foo != { a: '#notpresent' }
            """);
        assertPassed(sr);
    }

    // ========== JS Data Type Strictness ==========

    @Test
    void testJsMatchIsStrictForDataTypes() {
        ScenarioRuntime sr = run("""
            * def foo = { a: '5', b: 5, c: true, d: 'true' }
            * match foo !contains { a: 5 }
            * match foo !contains { b: '5' }
            * match foo !contains { c: 'true' }
            * match foo !contains { d: true }
            * match foo == { a: '5', b: 5, c: true, d: 'true' }
            """);
        assertPassed(sr);
    }

    // ========== JSON Keys with Special Characters ==========

    @Test
    void testJsonKeysWithSpecialCharacters() {
        ScenarioRuntime sr = run("""
            * def json = { 'hy-phen': 'bar', 'full.stop': 'baz' }
            * match json['hy-phen'] == 'bar'
            * match json['full.stop'] == 'baz'
            """);
        assertPassed(sr);
    }

    // TODO: testGetKeywordWithSpecialPath - needs 'get' keyword with $['key'] syntax
    // TODO: testStringTypeConversion - needs 'string' keyword for type conversion

    // ========== karate.match() API ==========

    @Test
    void testKarateMatchTwoArgs() {
        ScenarioRuntime sr = run("""
            * def foo = { hello: 'world' }
            * def res = karate.match(foo, { hello: '#string' })
            * match res.pass == true
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMatchStringExpression() {
        ScenarioRuntime sr = run("""
            * def foo = { a: 1, b: 'x' }
            * def res = karate.match("foo contains { a: '#number' }")
            * match res.pass == true
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMatchEachExpression() {
        ScenarioRuntime sr = run("""
            * def foo = [1, 2, 3]
            * def res = karate.match("each foo == '#number'")
            * match res.pass == true
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMatchQuotedOperator() {
        // Edge case: operator inside quoted string
        ScenarioRuntime sr = run("""
            * def foo = 'hello == world'
            * def res = karate.match(foo, 'hello == world')
            * match res.pass == true
            """);
        assertPassed(sr);
    }

    // Markers in the two-arg form's expected value resolve against the scenario's variables,
    // dot paths included, exactly as they do for the `match` keyword.

    private static final String SCHEMAS = """
            * def mySchemas = { MySchema: { id: '#string', name: '#string' }, Name: 'test', Id: 'abc' }
            * def mySchema = mySchemas.MySchema
            * def response = { id: 'abc', name: 'test' }
            * def responses = [{ id: 'abc', name: 'test' }]
            """;

    @Test
    void testKarateMatchTwoArgsSchemaMarkerDotPath() {
        ScenarioRuntime sr = run(SCHEMAS + """
            * match karate.match(response, '##(mySchemas.MySchema)').pass == true
            * match karate.match(response, '#(mySchemas.MySchema)').pass == true
            * match karate.match(response, '##(mySchema)').pass == true
            * match karate.match({ id: 1 }, '##(mySchemas.MySchema)').pass == false
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMatchTwoArgsArraySchemaMarkerDotPath() {
        ScenarioRuntime sr = run(SCHEMAS + """
            * match karate.match(responses, '##[] mySchemas.MySchema').pass == true
            * match karate.match(responses, '#[] mySchemas.MySchema').pass == true
            * match karate.match(responses, '#[] mySchema').pass == true
            * match karate.match([{ id: 1 }], '#[] mySchemas.MySchema').pass == false
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMatchTwoArgsNestedMarkerDotPath() {
        ScenarioRuntime sr = run(SCHEMAS + """
            * match karate.match(response, { id: '#string', name: '##(mySchemas.Name)' }).pass == true
            * match karate.match(response, { id: '#string', name: '#(mySchema.name)' }).pass == true
            * match karate.match(response, '#? _.id == mySchemas.Id').pass == true
            """);
        assertPassed(sr);
    }

    @Test
    void testMatchKeywordSchemaMarkerDotPath() {
        ScenarioRuntime sr = run(SCHEMAS + """
            * match response == '##(mySchemas.MySchema)'
            * match response == '#(mySchemas.MySchema)'
            * match responses == '##[] mySchemas.MySchema'
            * match responses == '#[] mySchemas.MySchema'
            * match response == { id: '#? _ == mySchemas.Id', name: '##(mySchemas.Name)' }
            """);
        assertPassed(sr);
    }

    @Test
    void testMatchMarkerBuiltAtRuntimeSeesNoVariables() {
        // a marker assembled at runtime is in no text the author wrote, and a response can hold
        // one as well: on every match path it runs where it reaches no variable of the scenario
        String marker = "* def marker = '#[] ' + 'mySchemas.MySchema'\n";
        for (String step : List.of(
                "* match responses == marker",
                "* def result = karate.match(responses, marker)",
                "* match responses == '#(marker)'")) {
            assertFailedWith(run(SCHEMAS + marker + step), "not in the test's own text");
        }
        assertFailedWith(run(SCHEMAS + """
            * def nested = ({ id: '#? _ == ' + 'mySchemas.Id' })
            * match response contains nested
            """), "not in the test's own text");
        // what it is given to match is all it needs
        assertPassed(run(SCHEMAS + """
            * def marker = '#? _.length ' + '> 0'
            * match responses == marker
            * match karate.match(responses, marker).pass == true
            """));
    }

    // The one-arg karate.match("...") form delegates to the same evaluator the `match`
    // keyword uses, so a $-prefixed JsonPath (wildcards included) resolves on either side
    // exactly as the keyword does. Previously the JS API used engine.get()/engine.eval()
    // and choked on $-paths and wildcards (issue #2894).

    @Test
    void testKarateMatchStringJsonPathWildcardOnLhs() {
        ScenarioRuntime sr = run("""
            * def json = { orders: [ { category: 'electronics' }, { category: 'books' } ] }
            * def res = karate.match("$json.orders[*].category contains 'electronics'")
            * match res.pass == true
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMatchStringJsonPathWildcardOnRhs() {
        // $-prefixed path on the RHS resolves via the shared expression evaluator,
        // mirroring v1 (where the RHS ran through evalKarateExpression's $-branch).
        ScenarioRuntime sr = run("""
            * def json = { orders: [ { category: 'electronics' }, { category: 'books' } ] }
            * def res = karate.match("['electronics', 'books', 'clothing'] contains $json.orders[*].category")
            * match res.pass == true
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMatchStringMirrorsKeywordForFailure() {
        // A failing JS-API match returns pass=false with a message, not a parse error.
        ScenarioRuntime sr = run("""
            * def json = { orders: [ { category: 'electronics' } ] }
            * def res = karate.match("$json.orders[*].category contains 'toys'")
            * match res.pass == false
            * match res.message != null
            """);
        assertPassed(sr);
    }

    // ========== karate.jsonPath / karate.get ==========

    @Test
    void testKarateJsonPath() {
        ScenarioRuntime sr = run("""
            * def json = [{foo: 1}, {foo: 2}]
            * def fun = function(arg) { return karate.jsonPath(arg, '$[*].foo') }
            * def res = call fun json
            * match res == [1, 2]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateJsonPathWithMissingField() {
        ScenarioRuntime sr = run("""
            * def json = [{bar: 1}, {bar: 2}]
            * def fun = function(arg) { return karate.jsonPath(arg, '$.foo.[*].bar') }
            * def res = call fun json
            * match res == []
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateGetWithJsonPath() {
        ScenarioRuntime sr = run("""
            * def foo = { bar: [{baz: 1}, {baz: 2}, {baz: 3}]}
            * def fun = function(){ return karate.get('$foo.bar[*].baz') }
            * def res = call fun
            * match res == [1, 2, 3]
            """);
        assertPassed(sr);
    }

    // A missing segment makes jayway raise PathNotFoundException (v1 registered its jayway
    // defaults with EnumSet.noneOf, i.e. exceptions NOT suppressed), which the keyword
    // degrades to #notpresent - and the JS API then reports as null.
    @Test
    void testKarateGetMissingFieldWithJsonPath() {
        ScenarioRuntime sr = run("""
            * def foo = { x: [{baz: 1}, {baz: 2}, {baz: 3}]}
            * def fun = function(){ return karate.get('$foo.bar[*].baz') }
            * def res = call fun
            * match res == null
            * match $foo.bar[*].baz == '#notpresent'
            """);
        assertPassed(sr);
    }

    // v1 routed karate.get through the same evalKarateExpression as a Gherkin RHS, so the
    // JS API understood every form the keywords do. v2 hand-rolled a JsonPath split here
    // that knew only $var.path, handed jayway the raw target, and had its own
    // SUPPRESS_EXCEPTIONS config - so the two drifted on targets and on missing paths.
    @Test
    void testKarateGetMatchesKeywordOnJsonStringTarget() {
        ScenarioRuntime sr = run("""
            * def json = '{ "a": { "b": 1 } }'
            * def viaKeyword = $json.a.b
            * def viaApi = karate.get('$json.a.b')
            * match viaApi == 1
            * match viaApi == viaKeyword
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateGetMatchesKeywordOnXmlTarget() {
        ScenarioRuntime sr = run("""
            * def xml = <root><a><b>1</b></a></root>
            * def viaApi = karate.get('$xml.root.a.b')
            * match viaApi == '1'
            * match viaApi == $xml.root.a.b
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateGetSupportsGetIndexSyntax() {
        // `get[N] ...` is a keyword form the old hand-rolled split could not parse at all.
        ScenarioRuntime sr = run("""
            * def foo = [{a: 1, b: 'x'}, {a: 2, b: 'y'}]
            * def viaApi = karate.get('get[1] foo[*].a')
            * match viaApi == 2
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateGetSupportsXPath() {
        ScenarioRuntime sr = run("""
            * def xml = <root><a><b>1</b></a></root>
            * def viaApi = karate.get('xml /root/a/b')
            * match viaApi == '1'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateGetWithDotPath() {
        // v1 parity: karate.get('var.nested.prop') should traverse the object graph
        ScenarioRuntime sr = run("""
            * def myObject = { name: 'John', address: { city: 'NewYork', zip: '111' } }
            * def viaKarateGet = karate.get('myObject.address.city', 'NOT_FOUND')
            * match viaKarateGet == 'NewYork'
            * def headers = { access_token: 'abc123', testInfo: { env: ['DEV'] } }
            * def tokenViaGet = karate.get('headers.access_token', 'NOT_FOUND')
            * match tokenViaGet == 'abc123'
            """);
        assertPassed(sr);
    }

    // The $-prefixed form must honour the default exactly like the dot-path form does - a
    // JsonPath that did not resolve is absent, and that is what the second argument is for.
    // v1 substituted only for null, so the $ form was inconsistent with itself: a missing
    // variable took the default, a missing property surfaced the raw marker instead.
    @Test
    void testKarateGetMissingJsonPathReturnsDefault() {
        ScenarioRuntime sr = run("""
            * def x = { a: 1 }
            * def missingProperty = karate.get('$x.missing', 'DEFAULT')
            * def missingVariable = karate.get('$nope.a', 'DEFAULT')
            * def missingIndefinite = karate.get('$x.missing[*].y', 'DEFAULT')
            * def missingDotPath = karate.get('x.missing', 'DEFAULT')
            * match missingProperty == 'DEFAULT'
            * match missingVariable == 'DEFAULT'
            * match missingIndefinite == 'DEFAULT'
            * match missingDotPath == 'DEFAULT'
            """);
        assertPassed(sr);
    }

    // Deliberately unlike v1 and unlike the keyword: #notpresent is a match-domain marker,
    // and JS spells absence as null. Translating it at the boundary keeps a truthy string
    // out of user code - `if (karate.get('$x.missing'))` must not be true.
    @Test
    void testKarateGetMissingJsonPathWithoutDefaultIsNull() {
        ScenarioRuntime sr = run("""
            * def x = { a: 1 }
            * def viaApi = karate.get('$x.missing')
            * match viaApi == null
            * def truthy = karate.get('$x.missing') ? 'TRUTHY' : 'FALSY'
            * match truthy == 'FALSY'
            * def viaKeyword = $x.missing
            * match viaKeyword == '#notpresent'
            """);
        assertPassed(sr);
    }

    // A bare $varname is a path expression, not a variable literally named "$varname".
    @Test
    void testKarateGetBareDollarVariable() {
        ScenarioRuntime sr = run("""
            * def x = { a: 1 }
            * def viaApi = karate.get('$x')
            * match viaApi == { a: 1 }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateGetMissingDotPathReturnsDefault() {
        ScenarioRuntime sr = run("""
            * def myObject = { name: 'John' }
            * def res = karate.get('myObject.missing.deep', 'FALLBACK')
            * match res == 'FALLBACK'
            * def res2 = karate.get('nonexistent.path', 'FALLBACK')
            * match res2 == 'FALLBACK'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateGetWithBracketPath() {
        ScenarioRuntime sr = run("""
            * def myObject = { 'a-b': { c: 42 } }
            * def res = karate.get("myObject['a-b'].c", 'NOT_FOUND')
            * match res == 42
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSetWithJsonPath() {
        ScenarioRuntime sr = run("""
            * def json = { foo: [] }
            * karate.set('json', '$.foo[]', { bar: 'baz' })
            * match json == { foo: [{ bar: 'baz' }] }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSetMissingFieldsWithJsonPath() {
        ScenarioRuntime sr = run("""
            * karate.set('json', '$.foo.bar', 'baz')
            * match json == { foo: { bar: 'baz' } }
            """);
        assertPassed(sr);
    }

    // Sibling of the `set var['hy-phen']` fix. karate.set() is
    // documented as accepting JSONPath, so bracket-quoted keys must work too.
    @Test
    void testKarateSetWithBracketedSpecialCharKey() {
        ScenarioRuntime sr = run("""
            * def json = { 'some-code': 'DE' }
            * karate.set('json', "$['alt-code']", 'FR')
            * match json == { 'some-code': 'DE', 'alt-code': 'FR' }
            * karate.set('json', "$.nested['hy-phen']", 'x')
            * match json.nested == { 'hy-phen': 'x' }
            """);
        assertPassed(sr);
    }

    // v1 bulk form: a single Map argument sets each top-level
    // key as a variable. Common pattern is `karate.set(read('settings.json'))`.
    @Test
    void testKarateSetBulkFromMap() {
        ScenarioRuntime sr = run("""
            * karate.set({ first: 1, second: 'two', third: { nested: true } })
            * match first == 1
            * match second == 'two'
            * match third == { nested: true }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSetBulkOverwritesExisting() {
        ScenarioRuntime sr = run("""
            * def first = 'old'
            * karate.set({ first: 'new', second: 99 })
            * match first == 'new'
            * match second == 99
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSetSingleArgNonMapFails() {
        ScenarioRuntime sr = run("""
            * karate.set('just-a-string')
            """);
        assertFailed(sr);
    }

    // ========== karate.forEach / map / filter ==========

    @Test
    void testKarateForEachOnList() {
        ScenarioRuntime sr = run("""
            * def res = []
            * def fun = function(x){ karate.appendTo(res, x * x) }
            * def list = [1, 2, 3]
            * karate.forEach(list, fun)
            * match res == [1, 4, 9]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateForEachOnMap() {
        ScenarioRuntime sr = run("""
            * def keys = []
            * def vals = []
            * def idxs = []
            * def fun =
            \"\"\"
            function(x, y, i) {
              karate.appendTo(keys, x);
              karate.appendTo(vals, y);
              karate.appendTo(idxs, i);
            }
            \"\"\"
            * def map = { a: 2, b: 4, c: 6 }
            * karate.forEach(map, fun)
            * match keys == ['a', 'b', 'c']
            * match vals == [2, 4, 6]
            * match idxs == [0, 1, 2]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateForEachWithArguments() {
        ScenarioRuntime sr = run("""
            * def vals = []
            * def fun = function(){ karate.forEach(arguments, function(x){ vals.push(x) }) }
            * fun('a', 'b', 'c')
            * match vals == ['a', 'b', 'c']
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMap() {
        ScenarioRuntime sr = run("""
            * def fun = function(x){ return x * x }
            * def list = [1, 2, 3]
            * def res = karate.map(list, fun)
            * match res == [1, 4, 9]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMapTransformShape() {
        ScenarioRuntime sr = run("""
            * def before = [{ foo: 1 }, { foo: 2 }, { foo: 3 }]
            * def fun = function(x){ return { bar: x.foo } }
            * def after = karate.map(before, fun)
            * match after == [{ bar: 1 }, { bar: 2 }, { bar: 3 }]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateFilter() {
        ScenarioRuntime sr = run("""
            * def fun = function(x){ return x % 2 == 0 }
            * def list = [1, 2, 3, 4]
            * def res = karate.filter(list, fun)
            * match res == [2, 4]
            """);
        assertPassed(sr);
    }

    // Arrow-function lambdas passed to karate.* APIs (Java-side JavaCallable dispatch).
    // Regression guard: karate-js inline lambdas must reach Java as first-class
    // callables, not as stringified source. This is the same mechanism that
    // powers `waitUntil(() => ...)`, Kafka `consumer.filter = x => ...`, etc.
    @Test
    void testInlineArrowLambdaWithKarateFilter() {
        ScenarioRuntime sr = run("""
            * def list = [{ key: 'zero' }, { key: 'one' }, { key: 'two' }]
            * def res = karate.filter(list, x => x.key != 'zero')
            * match res == [{ key: 'one' }, { key: 'two' }]
            """);
        assertPassed(sr);
    }

    @Test
    void testInlineArrowLambdaWithKarateMap() {
        ScenarioRuntime sr = run("""
            * def res = karate.map([1, 2, 3], x => x * 10)
            * match res == [10, 20, 30]
            """);
        assertPassed(sr);
    }

    @Test
    void testJsFunctionJavaToStringIsParseableSource() {
        // Regression for 2.0.4: JsFunction.toString() (from Java — e.g. when a
        // callable is stringified by a driver binding or log formatter) must
        // return parseable JS source. Before the fix, arrow functions returned
        // "[FN_ARROW_EXPR] _ => ..." and wrapped functions returned
        // "io.karatelabs.js.JsFunctionWrapper@<hash>". Both broke V8 parsing
        // when callers like CdpDriver shipped the string to Runtime.evaluate.
        ScenarioRuntime sr = run("""
            * def fn = _ => _.value
            * def src = '' + fn
            * match src == '_ => _.value'
            * def fn2 = function add(a, b) { return a + b }
            * def src2 = '' + fn2
            * match src2 == 'function add(a, b) { return a + b }'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateFilterWithIndex() {
        ScenarioRuntime sr = run("""
            * def fun = function(x, i){ return i % 2 == 0 }
            * def list = [1, 2, 3, 4]
            * def res = karate.filter(list, fun)
            * match res == [1, 3]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMapWithKey() {
        ScenarioRuntime sr = run("""
            * def list = [ 'Bob', 'Wild', 'Nyan' ]
            * def data = karate.mapWithKey(list, 'name')
            * match data == [{ name: 'Bob' }, { name: 'Wild' }, { name: 'Nyan' }]

            * def list = [ 1, 2, 3]
            * def data = karate.mapWithKey(list, 'val')
            * match data == [{ val: 1 }, { val: 2 }, { val: 3 }]

            * def list = [{ a: 1 }, { b: 2 }]
            * def data = karate.mapWithKey(list, 'foo')
            * match data == [{ foo: { a: 1 } }, { foo: { b: 2 } }]

            * def list = null
            * def data = karate.mapWithKey(list, 'foo')
            * match data == []
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateFilterKeys() {
        ScenarioRuntime sr = run("""
            * def schema = { a: '#string', b: '#number', c: '#boolean' }
            * def response = { a: 'x', c: true }
            * match response == karate.filterKeys(schema, response)
            * match karate.filterKeys(response, 'b', 'c') == { c: true }
            * match karate.filterKeys(response, ['a', 'b']) == { a: 'x' }
            """);
        assertPassed(sr);
    }

    // ========== karate.merge / append / sort ==========

    @Test
    void testKarateMerge() {
        ScenarioRuntime sr = run("""
            * def foo = { a: 1 }
            * def bar = karate.merge(foo, { b: 2 })
            * match bar == { a: 1, b: 2 }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateAppend() {
        ScenarioRuntime sr = run("""
            * def foo = [{ a: 1 }]
            * def bar = karate.append(foo, { b: 2 })
            * match bar == [{ a: 1 }, { b: 2 }]
            * def foo = { a: 1 }
            * def bar = karate.append(foo, { b: 2})
            * match bar == [{ a: 1 }, { b: 2 }]
            * def fun = function(){ var x = [1, 2]; return karate.append(x, 3, 4) }
            * match fun() == [1, 2, 3, 4]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSort() {
        ScenarioRuntime sr = run("""
            * def foo = [{a: { b: 3 }}, {a: { b: 1 }}, {a: { b: 2 }}]
            * def fun = function(x){ return x.a.b }
            * def bar = karate.sort(foo, fun)
            * match bar == [{a: { b: 1 }}, {a: { b: 2 }}, {a: { b: 3 }}]
            * match bar.reverse() == [{a: { b: 3 }}, {a: { b: 2 }}, {a: { b: 1 }}]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSortNaturalOrdering() {
        ScenarioRuntime sr = run("""
            * def dates = ['2026-03-15', '2026-01-10', '2026-07-20']
            * match karate.sort(dates) == ['2026-01-10', '2026-03-15', '2026-07-20']
            * match karate.sort([3, 1, 2]) == [1, 2, 3]
            * match karate.sort([3, 1.5, 2]) == [1.5, 2, 3]
            * match karate.sort([]) == []
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSortKeyFunctionGetsIndex() {
        ScenarioRuntime sr = run("""
            * def foo = ['a', 'b', 'c']
            * def bar = karate.sort(foo, (x, i) => 0 - i)
            * match bar == ['c', 'b', 'a']
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateSizeOfKeysOfValuesOf() {
        ScenarioRuntime sr = run("""
            * def foo = [1, 2, 3]
            * match karate.sizeOf(foo) == 3
            * match karate.valuesOf(foo) == [1, 2, 3]
            * def bar = karate.appendTo(foo, 4)
            * match foo == [1, 2, 3, 4]
            * match bar == [1, 2, 3, 4]
            * def bar = karate.appendTo(foo, [5, 6])
            * match foo == [1, 2, 3, 4, 5, 6]

            * def baz = { a: 1, b: 2, c: 3 }
            * match karate.sizeOf(baz) == 3
            * match karate.keysOf(baz) == ['a', 'b', 'c']
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateAppendToByVariableName() {
        ScenarioRuntime sr = run("""
            * def list = [1, 2]
            * karate.appendTo('list', 3, 4)
            * match list == [1, 2, 3, 4]
            * def result = karate.appendTo('list', [5, 6])
            * match list == [1, 2, 3, 4, 5, 6]
            * match result == [1, 2, 3, 4, 5, 6]
            * def fun = function(x){ karate.appendTo('list', x) }
            * fun(7)
            * match list == [1, 2, 3, 4, 5, 6, 7]
            * karate.appendTo('fresh', 'a', 'b')
            * match fresh == ['a', 'b']
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateAppendToNonListStartsNewList() {
        ScenarioRuntime sr = run("""
            * def result = karate.appendTo(null, 1, [2, 3])
            * match result == [1, 2, 3]
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateMapRepeatWithArrays() {
        ScenarioRuntime sr = run("""
            * def foo = [1, 2]
            * def fun = function(x){ return { x: x, bar: [1, 2] } }
            * def res = karate.map(foo, fun)
            * match res == [{ x: 1, bar: [1, 2]}, { x: 2, bar: [1, 2] }]

            * def fun = function(i){ return { foo: [1, 2]} }
            * def bar = karate.repeat(2, fun)
            * match bar == [{ foo: [1, 2] }, { foo: [1, 2] }]
            """);
        assertPassed(sr);
    }

    // ========== karate.eval ==========

    @Test
    void testKarateEval() {
        ScenarioRuntime sr = run("""
            * def temperature = { celsius: 100, fahrenheit: 212 }
            * string expression = 'temperature.celsius'
            * def celsius = karate.eval(expression)
            * assert celsius == 100
            * string expression = 'temperature.celsius * 1.8 + 32'
            * match temperature.fahrenheit == karate.eval(expression)
            """);
        assertPassed(sr);
    }

    // ========== Get Keyword ==========

    @Test
    void testGetWithSpecialJsonPath() {
        ScenarioRuntime sr = run("""
            * def json = { 'sp ace': 'foo', 'hy-phen': 'bar', 'full.stop': 'baz' }
            * def val1 = get json $['sp ace']
            * match val1 == 'foo'
            * match json['hy-phen'] == 'bar'
            * match json['full.stop'] == 'baz'
            """);
        assertPassed(sr);
    }

    @Test
    void testGetWithDottedPath() {
        ScenarioRuntime sr = run("""
            * def response = { data: { items: [1, 2, 3] } }
            * def items = get response.data.items
            * match items == [1, 2, 3]
            """);
        assertPassed(sr);
    }

    @Test
    void testGetWithJsonPathFilterOnDottedPath() {
        ScenarioRuntime sr = run("""
            * def response = { data: { items: [{ title: 'First', id: 1 }, { title: 'Second', id: 2 }, { title: 'Target', id: 3 }] } }
            * def filtered = get response.data.items[?(@.title=='Target')]
            * assert filtered.length == 1
            * match filtered[0].id == 3
            """);
        assertPassed(sr);
    }

    // v1 parity: a `get` with a JsonPath filter whose root property is absent degrades
    // to #notpresent instead of throwing "Missing property in path". Sibling of the
    // bare `$`-path degradation (see StepDataTypesTest.testDefDollarMissing*).
    @Test
    void testGetWithJsonPathFilterOnMissingPropertyReturnsNotPresent() {
        ScenarioRuntime sr = run("""
            * def response = { name: 'test', status: 'active' }
            * def result = get[0] $.items[?(@.type == 'special')].id
            * match result == '#notpresent'
            """);
        assertPassed(sr);
    }

    // v1 parity: the root property exists but the filter matches nothing — get[N] hands back
    // the empty result set instead of collapsing it to null. Distinct from the
    // missing-property case above, which degrades to #notpresent.
    @Test
    void testGetWithJsonPathFilterNoMatchReturnsEmptyList() {
        ScenarioRuntime sr = run("""
            * def response = { items: [{ type: 'normal', id: 'A1' }] }
            * def result = get[0] $.items[?(@.type == 'special')].id
            * match result == []
            """);
        assertPassed(sr);
    }

    // A recursive-descent filter that matches nothing is an empty list, not a missing path,
    // so it stays chainable — `[].id` is undefined in JS whereas `null.id` throws.
    @Test
    void testGetIndexedRecursiveFilterNoMatchStaysChainable() {
        ScenarioRuntime sr = run("""
            * def response = { data: { parent: { child: null } } }
            * def result = get[0] $..items[?(@.status == 'ACTIVE')]
            * match result == []
            * def id = result.id
            * match id == null
            """);
        assertPassed(sr);
    }

    // An index beyond the end of a non-empty result set is still null.
    @Test
    void testGetIndexOutOfRangeReturnsNull() {
        ScenarioRuntime sr = run("""
            * def response = { items: [{ id: 'A1' }] }
            * def result = get[3] $.items[*].id
            * match result == null
            """);
        assertPassed(sr);
    }

    @Test
    void testGetWithJsonPathFilterMatchReturnsValue() {
        // Control: filter matches — get[0] returns the value.
        ScenarioRuntime sr = run("""
            * def response = { items: [{ type: 'special', id: 'B2' }] }
            * def result = get[0] $.items[?(@.type == 'special')].id
            * match result == 'B2'
            """);
        assertPassed(sr);
    }

    @Test
    void testGetLastArrayElement() {
        ScenarioRuntime sr = run("""
            * def list = [1, 2, 3, 4]
            * def last = list[list.length-1]
            * match last == 4
            """);
        assertPassed(sr);
    }

    @Test
    void testGetLastArrayElementJsonPath() {
        ScenarioRuntime sr = run("""
            * def list = [1, 2, 3, 4]
            * def last = get[0] list[-1:]
            * match last == 4
            """);
        assertPassed(sr);
    }

    @Test
    void testGetCombinedWithArrayIndex() {
        ScenarioRuntime sr = run("""
            * def foo = [{a: 1, b: 'x'}, {a: 2, b: 'y'}]
            * def first = get[0] foo[*].a
            * match first == 1
            * match first == get[0] foo[*].a
            """);
        assertPassed(sr);
    }

    @Test
    void testJsonPathInExpressions() {
        ScenarioRuntime sr = run("""
            * table data
                | a | b   |
                | 1 | 'x' |
                | 2 | 'y' |
            * def foo = [{a: 1, b: 'x'}, {a: 2, b: 'y'}]
            * match data == foo
            * match foo == data
            * match foo[*].a == [1, 2]
            * match foo[*].a == $data[*].a
            * match foo[*].b == $data[*].b
            """);
        assertPassed(sr);
    }

    // ========== Remove Keyword ==========

    @Test
    void testRemoveJsonKeyWithJsonPath() {
        ScenarioRuntime sr = run("""
            * def json = { foo: 'bar', hello: 'world' }
            * remove json $.foo
            * match json == { hello: 'world' }
            """);
        assertPassed(sr);
    }

    @Test
    void testRemoveJsonKeyFromJs() {
        ScenarioRuntime sr = run("""
            * def json = { foo: 'bar', hello: 'world' }
            * def fun = function(){ karate.remove('json', 'foo') }
            * call fun
            * match json == { hello: 'world' }
            """);
        assertPassed(sr);
    }

    // karate.remove(name, path) must remove nested fields, not just root keys.
    // v1 delegated to set(name, path, null) which treats the path as JsonPath.
    @Test
    void testKarateRemoveNestedFieldFromJs() {
        ScenarioRuntime sr = run("""
            * def payload = { field1: 'test', field2: 'test', props: { field3: 'test', field4: 'test' } }
            * karate.remove('payload', 'props.field3')
            * match payload == { field1: 'test', field2: 'test', props: { field4: 'test' } }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateRemoveRootFieldFromJs() {
        ScenarioRuntime sr = run("""
            * def payload = { field1: 'test', field2: 'test', props: { field3: 'test', field4: 'test' } }
            * karate.remove('payload', 'field1')
            * match payload == { field2: 'test', props: { field3: 'test', field4: 'test' } }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateRemoveNestedFieldWithJsonPathFromJs() {
        ScenarioRuntime sr = run("""
            * def payload = { props: { field3: 'test', field4: 'test' } }
            * karate.remove('payload', '$.props.field3')
            * match payload == { props: { field4: 'test' } }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateRemoveArrayElementFromJs() {
        ScenarioRuntime sr = run("""
            * def payload = { items: [1, 2, 3] }
            * karate.remove('payload', 'items[1]')
            * match payload == { items: [1, 3] }
            """);
        assertPassed(sr);
    }

    // ========== Embedded Expressions ==========

    @Test
    void testEmbeddedExpressionsOptionalRemove() {
        // ##() removes key if expression evaluates to null
        ScenarioRuntime sr = run("""
            * def data = { a: 'hello', b: null, c: null }
            * def json = { foo: '#(data.a)', bar: '#(data.b)', baz: '##(data.c)' }
            * match json == { foo: 'hello', bar: null }
            """);
        assertPassed(sr);
    }

    @Test
    void testEmbeddedExpressionsOptionalUndefinedVariable() {
        // ##() with undefined variable should remove key (V1 compatibility)
        // This tests the pattern used in search-complex.feature: ##(exists(name))
        // where 'name' may not be defined
        ScenarioRuntime sr = run("""
            * def exists = function(v){ return v ? 'present' : null }
            * def name = 'foo'
            * def json = { name: '##(exists(name))', country: '##(exists(country))' }
            * match json == { name: 'present' }
            """);
        assertPassed(sr);
    }

    // ========== Not Present Check ==========

    @Test
    void testAlternativeNotPresentCheck() {
        ScenarioRuntime sr = run("""
            * def foo = { a: 1 }
            * match foo.a == '#present'
            * match foo.nope == '#notpresent'
            """);
        assertPassed(sr);
    }

    @Test
    void testFuzzyMatchEdgeCase() {
        ScenarioRuntime sr = run("""
            * def answer = { foo: 'foo', bar: 'bar', baz: 'baz' }
            * match answer != { foo: '#string', foobar: '#notpresent', foobaz: '#notpresent' }
            * match answer != { foo: '#string', foobar: '##string', foobaz: '##string' }
            """);
        assertPassed(sr);
    }

    // ========== Contains with Embedded Expression ==========

    @Test
    void testContainsWithEmbeddedExpression() {
        ScenarioRuntime sr = run("""
            * def some = [1, 2]
            * def actual = [1, 2, 3]
            * def none = [4, 5]
            * match actual contains some
            * match actual == '#(^some)'
            * match actual !contains none
            * match actual == '#(!^none)'
            """);
        assertPassed(sr);
    }

    // ========== JS includes API ==========

    @Test
    void testJsIncludesApi() {
        ScenarioRuntime sr = run("""
            * def allowed = ['Music', 'Entertainment', 'Documentaries', 'Family']
            * def actual = ['Entertainment', 'Family']
            * match each actual == '#? allowed.includes(_)'
            """);
        assertPassed(sr);
    }

    @Test
    void testJavaIndexOf() {
        ScenarioRuntime sr = run("""
            * def response = [{ name: 'a' }, { name: 'b' }, { name: 'c' }]
            * def names = $[*].name
            * def index = names.indexOf('b')
            * match index == 1
            """);
        assertPassed(sr);
    }

    // ========== Contains Deep with DocString ==========

    @Test
    void testContainsDeepWithDocString() {
        ScenarioRuntime sr = run("""
            * def message =
              \"\"\"
              {
                  order_id: 5,
                  products: [
                    { product_id: 100, name: "bicycle" },
                    { product_id: 101, name: "car" }
                  ]
              }
              \"\"\"
            * match message contains deep
              \"\"\"
              {
                  order_id: 5,
                  products: [
                    { product_id: 101, name: "car" },
                    { product_id: 100, name: "bicycle" }
                  ]
              }
              \"\"\"
            """);
        assertPassed(sr);
    }

    // ========== Pass JSON to Function ==========

    @Test
    void testPassJsonToFunction() {
        ScenarioRuntime sr = run("""
            * def json = { foo: 'bar', hello: 'world' }
            * def fun = function(o){ return o }
            * def result = call fun json
            * match result == json
            """);
        assertPassed(sr);
    }

    // ========== Find Index Using forEach ==========

    @Test
    void testFindIndexPrimitive() {
        ScenarioRuntime sr = run("""
            * def list = [1, 2, 3, 4]
            * def searchFor = 3
            * def foundAt = []
            * def fun = function(x, i){ if (x == searchFor) karate.appendTo(foundAt, i) }
            * karate.forEach(list, fun)
            * match foundAt == [2]
            """);
        assertPassed(sr);
    }

    @Test
    void testFindIndexComplex() {
        ScenarioRuntime sr = run("""
            * def list = [{ a: 1, b: 'x'}, { a: 2, b: 'y'}, { a: 3, b: 'z'}]
            * def searchFor = { a: 2, b: '#string'}
            * def foundAt = []
            * def fun = function(x, i){ if (karate.match(x, searchFor).pass) karate.appendTo(foundAt, i) }
            * karate.forEach(list, fun)
            * match foundAt == [1]
            """);
        assertPassed(sr);
    }

    // ========== karate.lowerCase() ==========

    @Test
    void testLowerCaseJson() {
        ScenarioRuntime sr = run("""
            * def json = { FOO: 'BAR', Hello: 'World' }
            * def json = karate.lowerCase(json)
            * match json == { foo: 'bar', hello: 'world' }
            """);
        assertPassed(sr);
    }

    @Test
    void testLowerCaseString() {
        ScenarioRuntime sr = run("""
            * def str = 'HELLO World'
            * def result = karate.lowerCase(str)
            * match result == 'hello world'
            """);
        assertPassed(sr);
    }

    @Test
    void testLowerCaseList() {
        ScenarioRuntime sr = run("""
            * def list = ['FOO', 'BAR']
            * def result = karate.lowerCase(list)
            * match result == ['foo', 'bar']
            """);
        assertPassed(sr);
    }

    // ========== karate.pretty() ==========

    @Test
    void testPrettyJson() {
        ScenarioRuntime sr = run("""
            * def json = { foo: 'bar' }
            * def result = karate.pretty(json)
            * assert result.indexOf('foo') >= 0
            * assert result.indexOf('bar') >= 0
            """);
        assertPassed(sr);
    }

    // ========== karate.extract / extractAll ==========

    @Test
    void testExtract() {
        ScenarioRuntime sr = run("""
            * def text = '<input name="token" value="secret123"/>'
            * def token = karate.extract(text, 'value="([^"]+)', 1)
            * match token == 'secret123'
            """);
        assertPassed(sr);
    }

    @Test
    void testExtractAll() {
        ScenarioRuntime sr = run("""
            * def text = '<input name="token1" value="aaa"/><input name="token2" value="bbb"/>'
            * def tokens = karate.extractAll(text, 'value="([^"]+)', 1)
            * match tokens == ['aaa', 'bbb']
            """);
        assertPassed(sr);
    }

    @Test
    void testExtractNoMatch() {
        ScenarioRuntime sr = run("""
            * def text = 'no match here'
            * def result = karate.extract(text, 'xyz([0-9]+)', 1)
            * match result == null
            """);
        assertPassed(sr);
    }

    // ========== karate.distinct() ==========

    @Test
    void testDistinctPrimitives() {
        ScenarioRuntime sr = run("""
            * def list = [1, 2, 2, 3, 1, 4]
            * def result = karate.distinct(list)
            * match result == [1, 2, 3, 4]
            """);
        assertPassed(sr);
    }

    @Test
    void testDistinctStrings() {
        ScenarioRuntime sr = run("""
            * def list = ['a', 'b', 'a', 'c', 'b']
            * def result = karate.distinct(list)
            * match result == ['a', 'b', 'c']
            """);
        assertPassed(sr);
    }

    @Test
    void testDistinctEmpty() {
        ScenarioRuntime sr = run("""
            * def list = []
            * def result = karate.distinct(list)
            * match result == []
            """);
        assertPassed(sr);
    }

    @Test
    void testDistinctNull() {
        ScenarioRuntime sr = run("""
            * def result = karate.distinct(null)
            * match result == []
            """);
        assertPassed(sr);
    }

    // ========== karate.range() ==========

    @Test
    void testRangeIncludesBothEnds() {
        ScenarioRuntime sr = run("""
            * match karate.range(4, 9) == [4, 5, 6, 7, 8, 9]
            * match karate.range(200, 299) contains 299
            * match karate.range(-1, 1) == [-1, 0, 1]
            * match karate.range(5, 5) == [5]
            * match karate.range(2147483646, 2147483647) == [2147483646, 2147483647]
            """);
        assertPassed(sr);
    }

    @Test
    void testRangeWithStep() {
        ScenarioRuntime sr = run("""
            * match karate.range(1, 9, 2) == [1, 3, 5, 7, 9]
            * match karate.range(0, 5, 2) == [0, 2, 4]
            """);
        assertPassed(sr);
    }

    @Test
    void testRangeCountsDownWhenEndIsLower() {
        ScenarioRuntime sr = run("""
            * match karate.range(5, 1) == [5, 4, 3, 2, 1]
            * match karate.range(5, 0, 2) == [5, 3, 1]
            * match karate.range(5, 0, -2) == [5, 3, 1]
            * match karate.range(0, 4, -2) == [0, 2, 4]
            """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(strings = {"karate.range(0, 1, -1e20)", "karate.range(2147483647, 2147483648)", "karate.range(0, 1, 4294967296)"})
    void testRangeTakesIntegersOnly(String expression) {
        ScenarioRuntime sr = run("* def result = " + expression);
        assertFailedWith(sr, "range() takes 32-bit integers");
    }

    @Test
    void testRangeAtTheIntegerLimits() {
        ScenarioRuntime sr = run("""
            * match karate.range(2147483646, 2147483647) == [2147483646, 2147483647]
            * match karate.range(-2147483648, 2147483647, 2147483647) == [-2147483648, -1, 2147483646]
            * match karate.range(-2147483647, -2147483648) == [-2147483647, -2147483648]
            """);
        assertPassed(sr);
    }

    @Test
    void testRangeStepMustNotBeZero() {
        ScenarioRuntime sr = run("* def result = karate.range(0, 5, 0)");
        assertFailed(sr);
        assertFailedWith(sr, "range() step must not be zero");
    }

    // ========== karate.toCsv() ==========

    @Test
    void testToCsv() {
        ScenarioRuntime sr = run("""
            * def list = [{name:'John',age:30},{name:'Jane',age:25}]
            * def csv = karate.toCsv(list)
            * match csv contains 'name,age'
            * match csv contains 'John,30'
            * match csv contains 'Jane,25'
            """);
        assertPassed(sr);
    }

    @Test
    void testToCsvEmpty() {
        ScenarioRuntime sr = run("""
            * def csv = karate.toCsv([])
            * match csv == ''
            """);
        assertPassed(sr);
    }

    // ========== karate.toString() ==========

    @Test
    void testToStringJson() {
        ScenarioRuntime sr = run("""
            * def json = { name: 'John', age: 30 }
            * def str = karate.toString(json)
            * match str == '{"name":"John","age":30}'
            """);
        assertPassed(sr);
    }

    @Test
    void testToStringList() {
        ScenarioRuntime sr = run("""
            * def list = [1, 2, 3]
            * def str = karate.toString(list)
            * match str == '[1,2,3]'
            """);
        assertPassed(sr);
    }

    @Test
    void testToStringPrimitive() {
        ScenarioRuntime sr = run("""
            * def num = 42
            * def str = karate.toString(num)
            * match str == '42'
            """);
        assertPassed(sr);
    }

    @Test
    void testToStringNull() {
        ScenarioRuntime sr = run("""
            * def str = karate.toString(null)
            * match str == null
            """);
        assertPassed(sr);
    }

    // ========== karate.urlEncode() / karate.urlDecode() ==========

    @Test
    void testUrlEncode() {
        ScenarioRuntime sr = run("""
            * def encoded = karate.urlEncode('hello world')
            * match encoded == 'hello+world'
            """);
        assertPassed(sr);
    }

    @Test
    void testUrlEncodeSpecialChars() {
        ScenarioRuntime sr = run("""
            * def encoded = karate.urlEncode('a=1&b=2')
            * match encoded == 'a%3D1%26b%3D2'
            """);
        assertPassed(sr);
    }

    @Test
    void testUrlDecode() {
        ScenarioRuntime sr = run("""
            * def decoded = karate.urlDecode('hello+world')
            * match decoded == 'hello world'
            """);
        assertPassed(sr);
    }

    @Test
    void testUrlDecodeSpecialChars() {
        ScenarioRuntime sr = run("""
            * def decoded = karate.urlDecode('a%3D1%26b%3D2')
            * match decoded == 'a=1&b=2'
            """);
        assertPassed(sr);
    }

    // ========== karate.uuid() ==========

    @Test
    void testUuid() {
        ScenarioRuntime sr = run("""
            * def id = karate.uuid()
            * match id == '#string'
            * match id == '#uuid'
            * match id == '#regex [0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
            """);
        assertPassed(sr);
    }

    @Test
    void testUuidUnique() {
        ScenarioRuntime sr = run("""
            * def id1 = karate.uuid()
            * def id2 = karate.uuid()
            * match id1 != id2
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateEmbed() {
        ScenarioRuntime sr = run("""
            * def data = { foo: 'bar' }
            * karate.embed(data, 'application/json', 'TestEmbed')
            * match data.foo == 'bar'
            """);
        assertPassed(sr);
        // Check that embed was collected
        var stepResults = sr.getResult().getStepResults();
        // The embed should be in the second step (the karate.embed call)
        var embedStep = stepResults.get(1);
        assertNotNull(embedStep.getEmbeds(), "embed step should have embeds");
        assertEquals(1, embedStep.getEmbeds().size());
        var embed = embedStep.getEmbeds().get(0);
        assertEquals("application/json", embed.getMimeType());
        assertEquals("TestEmbed", embed.getName());
    }

    // ========== JS Exceptions ==========

    @Test
    void testJsExceptionFailsScenario() {
        // Verify that JS runtime exceptions properly fail the scenario
        ScenarioRuntime sr = run("""
            * def result = karate.fail('intentional error')
            """);
        assertFailed(sr);
    }

    private static String failureInCatch(String catchBody, boolean withFinally) {
        String fin = withFinally ? " finally { out.v = 'F' }" : "";
        ScenarioRuntime sr = run("* def out = { v: '' }\n"
                + "* eval try { throw 'x' } catch (e) { " + catchBody + " }" + fin + "\n");
        assertFailed(sr);
        if (withFinally) {
            assertEquals("F", ((java.util.Map<?, ?>) get(sr, "out")).get("v"));
        }
        // the echoed source line differs by the finally clause itself
        return sr.getResult().getFailureMessage().replaceAll("(?m)^\\s*Code:.*$", "");
    }

    @Test
    void testHostExceptionFromCatchFailsTheSameWithFinally() {
        String fail = "karate.fail('intentional error')";
        assertEquals(failureInCatch(fail, false), failureInCatch(fail, true));
        String javaThrow = "Java.type('java.lang.Integer').parseInt('not-a-number')";
        assertEquals(failureInCatch(javaThrow, false), failureInCatch(javaThrow, true));
    }

    @Test
    void testJsThrowFailsScenario() {
        // Verify that JS throw statements properly fail the scenario
        ScenarioRuntime sr = run("""
            * eval throw new Error('thrown error')
            """);
        assertFailed(sr);
    }

    @Test
    void testJsExceptionInFunctionFailsScenario() {
        // Verify that exceptions from called functions propagate
        ScenarioRuntime sr = run("""
            * def fn = function() { throw new Error('error in function') }
            * def result = fn()
            """);
        assertFailed(sr);
    }

    @Test
    void testJavaTypeInGherkin() {
        // Tests using Java.type() directly in Gherkin with method calls
        ScenarioRuntime sr = run("""
            * def ArrayList = Java.type('java.util.ArrayList')
            * def list = new ArrayList()
            * list.add('hello')
            * match list.size() == 1
            """);
        assertPassed(sr);
    }

    @Test
    void testBigDecimalInJson() {
        // Tests BigDecimal serialization in JSON (preserves precision for large numbers)
        ScenarioRuntime sr = run("""
            * def big = new java.math.BigDecimal(123123123123)
            * string json = { num: '#(big)' }
            * match json == '{"num":123123123123}'
            """);
        assertPassed(sr);
    }

    // ========== embedded expressions in read() JSON ==========

    @Test
    void testReadJsonEmbeddedExpressions() {
        // Embedded expressions like #(myVar) in JSON files loaded via read() should be resolved
        ScenarioRuntime sr = run("""
            * def myVar = 'hello'
            * def result = read('json/embedded.json')
            * match result.field == 'hello'
            * match result.nested.value == 'hello'
            """);
        assertPassed(sr);
    }

    // ========== lexical scoping across call boundaries ==========

    @Test
    void testCalleeClosureNotShadowedByCallerSameNamedParam() {
        // Factory captures `config` by closure; caller's parameter is also named
        // `config`. Lexical scoping must win - closure must see the factory's
        // captured config, not the caller's `{ db: ... }` argument.
        ScenarioRuntime sr = run("""
            * def dbConfig = { url: 'jdbc:fake', user: 'u' }
            * def factory = function(config) { return { read: function() { return config.url } } }
            * def db = factory(dbConfig)
            * def caller = function(config) { return config.db.read() }
            * def result = caller({ db: db })
            * match result == 'jdbc:fake'
            """);
        assertPassed(sr);
    }

    @Test
    void testReadJsFunctionPreservesLexicalScope() {
        // Same shape but the caller is loaded via read('classpath:*.js') -
        // the original failure path.
        ScenarioRuntime sr = run("""
            * def dbConfig = { url: 'jdbc:fake' }
            * def factory = function(config) { return { read: function() { return config.url } } }
            * def db = factory(dbConfig)
            * def caller = read('classpath:io/karatelabs/core/closure-scope-callee.js')
            * def result = caller({ db: db })
            * match result == 'jdbc:fake'
            """);
        assertPassed(sr);
    }

    // ========== ES6 null/undefined loose equality ==========

    @Test
    void testNullLooseEqualityWithFalsyValues() {
        // Per ES6: null/undefined are only loosely equal to each other, not to other falsy values
        ScenarioRuntime sr = runFeature("""
            Feature:
            Scenario:
            * match (0 == null) == false
            * match (null == 0) == false
            * match ('' == null) == false
            * match (false == null) == false
            * match (0 == undefined) == false
            * match (null == undefined) == true
            * match (undefined == null) == true
            * match (null === undefined) == false
            """);
        assertPassed(sr);
    }

    // ========== an error thrown by a function whose result is read in the same expression ==========

    @Test
    void testErrorThrownByFunctionIsReportedWhenItsResultIsRead() {
        for (String expression : new String[]{"f()", "f().x", "f()['x']", "f().x()", "f()()"}) {
            ScenarioRuntime sr = run("""
                * def f = function(){ throw new Error('boom') }
                * def r = %s
                """.formatted(expression));
            assertFailedWith(sr, "boom");
            assertFalse(sr.getResult().getFailureMessage().contains("TypeError"), expression);
        }
    }

    @Test
    void testKarateFailThroughFinallyIsReportedWhenItsResultIsRead() {
        ScenarioRuntime sr = run("""
            * def f = function(){ try { karate.fail('boom') } finally { karate.log('cleanup') } }
            * def r = f().x
            """);
        assertFailedWith(sr, "boom");
        assertFalse(sr.getResult().getFailureMessage().contains("TypeError"));
    }

}
