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

import io.karatelabs.match.MemoryThreshold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * JSON-style steps over an XML variable: dot, bracket and JsonPath access by local name, a JSON
 * expected value, and XML text compared by value. Each case runs prefix-blind and namespace-aware.
 */
class StepXmlJsonStyleTest {

    static final String SOAP = """
            * def response =
              \"\"\"
              <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">
                <soap:Body>
                  <ns2:getCustomersResponse xmlns:ns2="urn:customer" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                    <return><name>Smith</name><numOrders>3</numOrders><active>true</active><closed xsi:nil="true"/><note/></return>
                    <return><name>Jones</name><numOrders>12.50</numOrders><active>false</active><closed>2020</closed><note>vip</note></return>
                  </ns2:getCustomersResponse>
                </soap:Body>
              </soap:Envelope>
              \"\"\"
            """;

    static final String PLAIN = """
            * def order = <order id="7"><total>12.50</total><paid>true</paid><shipped xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/><memo/><line>1</line><line>2</line></order>
            """;

    private static ScenarioRuntime run(boolean namespaceAware, String... steps) {
        return TestUtils.run((namespaceAware ? "* configure xmlNamespaceAware = true\n" : "") + String.join("", steps));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void dotAndBracketAccessByLocalName(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, SOAP, """
                * match response.Envelope.Body.getCustomersResponse.return[0].name == 'Smith'
                * match response['Envelope']['Body']['getCustomersResponse']['return'][1]['name'] == 'Jones'
                * match response.Envelope.Body.getCustomersResponse.return == '#[2]'
                * def names = response.Envelope.Body.getCustomersResponse.return.map(x => x.name)
                * match names == ['Smith', 'Jones']
                * match response.Envelope.Body.nope == '#notpresent'
                * match response.Envelope.Body.getCustomersResponse.return[0].nope == '#notpresent'
                * match response.Envelope.Body.getCustomersResponse.return[0].note == '#present'
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void prefixedSpellingsStillRead(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, SOAP, """
                * match response['soap:Envelope']._['soap:Body']['ns2:getCustomersResponse']._.return[0].name == 'Smith'
                * def envelope = response['soap:Envelope']
                * match karate.keysOf(envelope) == ['_', '@']
                * match envelope['@'] == { 'xmlns:soap': 'http://schemas.xmlsoap.org/soap/envelope/' }
                * match response['soap:Envelope'] == { _: '#object', '@': { 'xmlns:soap': '#string' } }
                * match response['soap:Envelope']._ == { 'soap:Body': '#object' }
                * json converted = response
                * match converted['soap:Envelope']._['soap:Body']['ns2:getCustomersResponse']['@'] == { 'xmlns:ns2': 'urn:customer', 'xmlns:xsi': '#string' }
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void jsonPathByLocalName(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, SOAP, """
                * match $.Envelope.Body.getCustomersResponse.return[1].name == 'Jones'
                * match $..return[*].name == ['Smith', 'Jones']
                * match $..getCustomersResponse.return[*].note == [null, 'vip']
                * match response..name == ['Smith', 'Jones']
                * match each response..return[*] contains { name: '#string', numOrders: '#number' }
                * def names = get response $..return[*].name
                * match names == ['Smith', 'Jones']
                * def first = get[0] response..name
                * match first == 'Smith'
                * def viaFunction = karate.jsonPath(response, '$..Body..name')
                * match viaFunction == ['Smith', 'Jones']
                * def filtered = karate.jsonPath(response, "$..return[?(@.name == 'Jones')].note")
                * match filtered == ['vip']
                * match $response.Envelope.Body.getCustomersResponse.return[0].name == 'Smith'
                # the spelling it has always taken
                * match $['soap:Envelope']._['soap:Body']['ns2:getCustomersResponse']._.return[0].name == 'Smith'
                * match $..['ns2:getCustomersResponse']._.return[*].name == ['Smith', 'Jones']
                # each element is found once
                * match $..getCustomersResponse == '#[1]'
                * match $..Body == '#[1]'
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deepScanOnXmlVariableReadsTheDocument(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, PLAIN, """
                * match order..line == [['1', '2']]
                * match order..line[*] == [1, 2]
                * match order..total == [12.5]
                * def lines = get order..line[*]
                * match lines == ['1', '2']
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xmlAgainstJsonExpected(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, SOAP, PLAIN, """
                * match order == { order: { _: { total: 12.5, paid: true, shipped: null, memo: null, line: [1, 2] }, '@': { id: 7 } } }
                * match order contains deep { order: { _: { line: [2] } } }
                * match response == { Envelope: { Body: { getCustomersResponse: { return: '#[2]' } } } }
                * match response contains deep { Body: { getCustomersResponse: { return: [{ name: 'Jones', closed: 2020 }] } } }
                * match response.Envelope.Body == { getCustomersResponse: { return: '#[2] #object' } }
                * match response.Envelope.Body.getCustomersResponse.return[1] == { name: 'Jones', numOrders: 12.5, active: false, closed: 2020, note: 'vip' }
                * match response.Envelope.Body.getCustomersResponse.return contains { name: 'Smith', numOrders: 3, active: true, closed: null, note: null }
                * match response != { Envelope: { Body: null } }
                * match karate.match(order, { order: { _: '#object', '@': { id: 7 } } }).pass == true
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void eachOverXpathItemsAgainstJson(boolean namespaceAware) {
        // local-name() keeps one XPath for both modes: the prefix-free step of the default mode
        // matches no namespaced element once the document is namespace-aware
        ScenarioRuntime sr = run(namespaceAware, SOAP, """
                * def all = get response //*[local-name()='getCustomersResponse']/return
                * match all == '#[2]'
                * match each all contains { name: '#string' }
                * match each all == { name: '#string', numOrders: '#number', active: '#boolean', closed: '##number', note: '##string' }
                * match all contains { return: { name: 'Jones', numOrders: 12.5, active: false, closed: 2020, note: 'vip' } }
                * match each all contains deep <return><name>#string</name></return>
                * match all[1] == <return><name>Jones</name><numOrders>12.50</numOrders><active>false</active><closed>2020</closed><note>vip</note></return>
                # the item carries the declarations that were in scope where it stood, as it always did
                * xmlstring second = all[1]
                * match second == '<return xmlns:ns2="urn:customer" xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><name>Jones</name><numOrders>12.50</numOrders><active>false</active><closed>2020</closed><note>vip</note></return>'
                * match all[1].return._.name == 'Jones'
                * match all[1].return.name == 'Jones'
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xmlTextComparesByValue(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, PLAIN, """
                * match order /order/total == 12.5
                * match order /order/total == '12.50'
                * match order /order/total == '#number'
                * match order /order/total == '#string'
                * match order /order/paid == true
                * match order /order/paid == '#boolean'
                * match order /order/@id == 7
                * match order //line == [1, 2]
                * match order //line contains 2
                * match order.order._.total == 12.5
                * match order.order.total == 12.50
                * match order.order['@'].id == 7
                * match $order.order.paid == true
                * match order count(//line) == 2
                """);
        assertPassed(sr);
        assertFailedWith(run(namespaceAware, PLAIN, "* match order /order/total == 12.51"), "not equal (STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, PLAIN, "* match order /order/memo == 0"), "data types don't match");
        assertFailedWith(run(namespaceAware, PLAIN, "* match order.order.total != 12.5"), "is equal");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partTakenOutOfXmlIsPlainJson(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, SOAP, PLAIN, """
                * def total = order.order.total
                * match total == '12.50'
                * match karate.match(total, 12.5).pass == false
                * def converted = karate.toJson(order)
                * match converted.order._.total == '12.50'
                * match karate.match("converted.order._.total == 12.5").pass == false
                * match karate.match("converted.order._.shipped == '#null'").pass == false
                * match converted.order._.shipped == { _: null, '@': { 'xmlns:xsi': '#string', 'xsi:nil': 'true' } }
                # its keys are the ones the conversion gives, and only those
                * def body = response.Envelope.Body
                * match body == { 'ns2:getCustomersResponse': '#object' }
                * match body.getCustomersResponse == '#notpresent'
                * match body['ns2:getCustomersResponse']._.return[1].note == 'vip'
                * json viaKeyword = response
                * match viaKeyword.Envelope == '#notpresent'
                * def customers = get response $..return[*]
                * match customers[0].numOrders == '3'
                * match karate.match("customers[0].numOrders == 3").pass == false
                # an XPath takes out XML, which stays XML
                * def first = get[0] response //*[local-name()='getCustomersResponse']/return
                * match first.return.numOrders == 3
                * match first contains { numOrders: 3, closed: '#null' }
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nilElementIsNull(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, PLAIN, """
                * match order /order/shipped == '#null'
                * match order /order/shipped == null
                * match order /order/shipped == '##number'
                * match order /order/shipped == ''
                * match order /order/shipped == '#string'
                * match order /order/shipped == '#present'
                * match order.order.shipped == '#null'
                * match order.order.shipped == null
                * match order.order.shipped == { _: null, '@': { 'xmlns:xsi': '#string', 'xsi:nil': 'true' } }
                * match order.order.shipped == '#object'
                * match order.order._ contains { shipped: '#null' }
                * match $order..shipped == [null]
                # an empty element that is not nil, and an absent one, are as they were
                * match order /order/memo == ''
                * match order /order/memo == '#notnull'
                * match order /order/memo != null
                * match order.order.memo == null
                * match order.order.memo == '#null'
                * match order /order/gone == '#notpresent'
                * match order.order.gone == '#notpresent'
                """);
        assertPassed(sr);
        assertFailedWith(run(namespaceAware, PLAIN, "* match order /order/shipped == '#notnull'"), "actual is xsi:nil");
        assertFailedWith(run(namespaceAware, PLAIN, "* match order.order.shipped == '#notnull'"), "actual is xsi:nil");
        assertFailedWith(run(namespaceAware, PLAIN, "* match order /order/shipped != null"), "actual is xsi:nil");
        assertFailedWith(run(namespaceAware, PLAIN, "* match order /order/shipped == '#notpresent'"), "present");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingBracketChainIsNotPresent(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, SOAP, """
                * match response['soap:Envelope']['nope'] == '#notpresent'
                * match response['soap:Envelope']['nope']['deeper'] == '#notpresent'
                * match response['soap:Envelope']['soap:Body'] == '#present'
                * match response['soap:Envelope']['soap:Body'] == '#object'
                * match response["soap:Envelope"]["nope"] == '#notpresent'
                * match response.Envelope['nope'] == '#notpresent'
                * match response.Envelope['Body'] == '#present'
                * match response.Envelope.Body.getCustomersResponse.return['0'] == '#present'
                * match response.Envelope.Body.getCustomersResponse.return['0'].note == null
                * match response.Envelope.Body.getCustomersResponse.return['2'] == '#notpresent'
                # an empty root element is there, and null
                * def bare = <root/>
                * match bare.root == null
                * match bare.root == '#present'
                * match bare.nope == '#notpresent'
                """);
        assertPassed(sr);
        assertFailedWith(run(namespaceAware, "* def bare = <root/>\n* match bare.root == '#notpresent'"), "present");
        assertFailedWith(run(namespaceAware, SOAP, "* match response['soap:Envelope']['nope'] == '#present'"), "actual path does not exist");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xpathOnANonXmlVariableSaysSo(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, """
                * def data = { a: 1 }
                * match $data/a == 1
                """);
        assertFailedWith(sr, "'data' is not XML (map), so the XPath '/a' cannot be read from it");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void toJsonConvertsAsTheJsonKeywordDoes(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, SOAP, PLAIN, """
                * json viaKeyword = order
                * def viaFunction = karate.toJson(order)
                * match viaFunction == viaKeyword
                * match karate.typeOf(viaFunction) == 'map'
                * match viaFunction == { order: { _: { total: '12.50', paid: 'true', shipped: '#object', memo: null, line: ['1', '2'] }, '@': { id: '7' } } }
                * def withoutNulls = karate.toJson(order, true)
                * match withoutNulls.order._ == { total: '12.50', paid: 'true', shipped: '#object', line: ['1', '2'] }
                * json soap = response
                * match karate.toJson(response) == soap
                * def text = karate.toString(karate.toJson(response))
                * match text contains '"soap:Body"'
                * match text !contains '"Body"'
                * xml back = karate.toJson(order)
                * match back == order
                """);
        assertPassed(sr);
        Object converted = get(sr, "viaFunction");
        assertInstanceOf(Map.class, converted);
        assertEquals(List.of("order"), List.copyOf(((Map<?, ?>) converted).keySet()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void localNameSharedAcrossNamespacesNeedsItsPrefix(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, """
                * def doc = <r xmlns:a="urn:a" xmlns:b="urn:b"><a:id>1</a:id><b:id>2</b:id><b:only>3</b:only></r>
                * match doc.r.id == '#notpresent'
                * match doc.r['a:id'] == 1
                * match doc.r['b:id'] == 2
                * match doc.r.only == 3
                * match $doc..id == []
                * match $doc..['b:id'] == [2]
                * match doc == { r: { 'a:id': 1, 'b:id': 2, only: 3 } }
                """);
        assertPassed(sr);
        assertFailedWith(run(namespaceAware, """
                * def doc = <r xmlns:a="urn:a" xmlns:b="urn:b"><a:id>1</a:id><b:id>2</b:id></r>
                * match doc contains deep { r: { id: 1 } }
                """), "actual does not contain key - 'id'");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyAPathIntoXmlIsReadAsXml(boolean namespaceAware) {
        String vars = """
                * def doc = <r><x>yes</x><n>3</n><n>4</n></r>
                * def data = { n: '3', list: ['3', '4'] }
                """;
        ScenarioRuntime sr = run(namespaceAware, vars, """
                * match doc.r.n[*] == [3, 4]
                * match doc.r.n[0] == 3
                * match doc.r['n'][1] == 4
                * match doc.r.n[?(@ == '4')] == [4]
                * match each doc.r.n[*] == '#number'
                * match (doc.r.x && data.n) == '3'
                * match doc.r.x && data.n == '3'
                * match doc.r.n[0] + '' == '3'
                * match data.list[*] == ['3', '4']
                """);
        assertPassed(sr);
        // what an expression computes is not XML text, whichever variable it starts with
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.x && data.n == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.x && data.n == '#number'"), "not a number");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n[0] + '' == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match data.list[*] == [3, 4]"), "(STRING:NUMBER)");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyElementAtAnIndexWrittenAsAStringIsToJavaScriptWhatItWas(boolean namespaceAware) {
        String vars = """
                * def doc = <r><i/><i>ready</i><e/></r>
                * def zero = '0'
                """;
        // a list has always given undefined for an empty slot asked by a string, and null by a number
        assertPassed(run(namespaceAware, vars, """
                * assert doc.r.i['0'] === undefined
                * assert typeof doc.r.i['0'] == 'undefined'
                * assert doc.r.i?.['0'] === undefined
                * assert doc.r.i[zero] === undefined
                * assert (doc.r.i['0'] || 'none') == 'none'
                * assert doc.r.i[0] === null
                * assert doc.r.i['1'] === 'ready'
                * assert doc.r.i['2'] === undefined
                * assert doc.r.e === null
                * def held = doc.r.i['0']
                * match held == null
                # to a match the element is there, and empty
                * match doc.r.i['0'] == null
                * match doc.r.i['0'] == '#null'
                * match doc.r.i['0'] == '#present'
                * match doc.r.i['0'] != '#notpresent'
                * match doc.r.i[zero] == '#present'
                * match doc.r.i['2'] == '#notpresent'
                * match doc.r.i['0'].x == '#notpresent'
                """));
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.i['0'] == '#notpresent'\n"), "match failed");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.i['0'] == '#notnull'\n"), "match failed");
        assertFailedWith(run(namespaceAware, vars, "* def x = doc.r.i['0'].x\n"), "undefined");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyElementReadWithNoJavaBridgeIsToJavaScriptWhatItWas(boolean namespaceAware) {
        String vars = """
                * configure javaBridgeEnabled = false
                * def doc = <r/>
                * def more = <d><e/><i/><i>x</i></d>
                """;
        // a member of the node that is null has always been undefined with the bridge off
        assertPassed(run(namespaceAware, vars, """
                * assert doc.r === undefined
                * assert doc['r'] === undefined
                * assert typeof doc.r == 'undefined'
                * assert (doc.r || 'none') == 'none'
                * assert more.d.e === null
                * assert more.d.i[0] === null
                * assert more.d.i['0'] === undefined
                * assert more.d.zz === undefined
                # to a match the element is there, and empty
                * match doc.r == null
                * match doc.r == '#present'
                * match doc['r'] == '#null'
                * match doc.r.deeper == '#notpresent'
                """));
        assertFailedWith(run(namespaceAware, vars, "* match doc.r == '#notpresent'\n"), "match failed");
        assertFailedWith(run(namespaceAware, vars, "* def x = doc.r.deeper\n"), "undefined");
        // and null with it on
        assertPassed(run(namespaceAware, """
                * def doc = <r/>
                * assert doc.r === null
                * match doc.r == '#present'
                """));
    }

    // which actual item an expected one takes is decided in the order expected, over XML as over JSON
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void containsOnlyPairsItemsInTheOrderExpectedAsOverJson(boolean namespaceAware) {
        String vars = """
                * def doc = <r><i>1</i><i>1.0</i></r>
                * def data = [1, 'a']
                """;
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.i contains only ['1', 1]
                * match data contains only [1, '#notnull']
                """));
        // the number takes the text only the string could, as the marker takes the item only the number could
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.i contains only [1, '1']\n"), "match failed");
        assertFailedWith(run(namespaceAware, vars, "* match data contains only ['#notnull', 1]\n"), "match failed");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partAgainstExpectedXmlFailsAsXmlDoes(boolean namespaceAware) {
        String vars = """
                * def doc = <r><x>one</x></r>
                * def more = <r><x>one</x><k id="1"><y>a</y><y>b</y></k></r>
                * def list = <r><i><n>1</n></i><i><n>2</n></i></r>
                """;
        // the part by its path and as XML, and what differs beneath by the path of its element
        ScenarioRuntime sr = run(namespaceAware, vars, "* match doc.r == <x>two</x>\n");
        assertFailedWith(sr, """
                match failed: EQUALS
                  $.r | not equal | match failed for name: 'x' (MAP:XML)
                  actual: <x>one</x>
                  expected: <x>two</x>

                    /x | not equal (STRING:STRING)
                    actual: one
                    expected: two
                """);
        assertFalse(sr.getResult().getFailureMessage().contains("{\"x\""), sr.getResult().getFailureMessage());
        assertFailedWith(run(namespaceAware, vars, "* match more.r contains <x>two</x>\n"), """
                  $.r | actual does not contain expected | all key-values did not match, expected has un-matched keys - [x] (MAP:XML)
                  actual: <x>one</x><k id="1"><y>a</y><y>b</y></k>
                  expected: <x>two</x>

                    /x | not equal (STRING:STRING)
                """);
        assertFailedWith(run(namespaceAware, vars, "* match doc.r != <x>one</x>\n"), """
                  $.r | is equal (MAP:XML)
                  actual: <x>one</x>
                  expected: <x>one</x>
                """);
        assertFailedWith(run(namespaceAware, vars, "* match more.r.k._ == <y>a</y>\n"), """
                  $.r.k._ | not equal | match failed for name: 'y' (MAP:XML)
                  actual: <y>a</y><y>b</y>
                  expected: <y>a</y>
                """);
        assertFailedWith(run(namespaceAware, vars, "* match each list.r.i == <n>1</n>\n"), """
                    $.r.i[1] | not equal | match failed for name: 'n' (MAP:XML)
                    actual: <n>2</n>
                    expected: <n>1</n>

                      $.r.i[1]/n | not equal (STRING:STRING)
                """);
        // a document against expected XML is told as it was
        assertFailedWith(run(namespaceAware, vars, "* match doc == <r><x>two</x></r>\n"), """
                  / | not equal | match failed for name: 'r' (XML:XML)
                  actual: <r><x>one</x></r>
                  expected: <r><x>two</x></r>
                """);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partThatOnlyDeclaresANamespaceFailsAgainstExpectedXmlAsXmlDoes(boolean namespaceAware) {
        String vars = """
                * def doc = <r xmlns:p="urn:p"><x>one</x></r>
                * def more = <r xmlns:p="urn:p"><x>one</x><p:k id="1">a</p:k></r>
                """;
        ScenarioRuntime sr = run(namespaceAware, vars, "* match doc.r contains <x>two</x>\n");
        assertFailedWith(sr, """
                match failed: CONTAINS
                  $.r | actual does not contain expected | all key-values did not match, expected has un-matched keys - [x] (MAP:XML)
                  actual: <x>one</x>
                  expected: <x>two</x>

                    /x | not equal (STRING:STRING)
                    actual: one
                    expected: two
                """);
        assertFalse(sr.getResult().getFailureMessage().contains("$.r.x"), sr.getResult().getFailureMessage());
        assertFailedWith(run(namespaceAware, vars, "* match doc.r == <x>two</x>\n"), """
                match failed: EQUALS
                  $.r | not equal | match failed for name: 'x' (MAP:XML)
                  actual: <x>one</x>
                  expected: <x>two</x>

                    /x | not equal (STRING:STRING)
                    actual: one
                    expected: two
                """);
        assertFailedWith(run(namespaceAware, vars, "* match doc.r != <x>one</x>\n"), """
                  $.r | is equal (MAP:XML)
                  actual: <x>one</x>
                  expected: <x>one</x>
                """);
        // a name the declaration is for is written with its prefix
        assertFailedWith(run(namespaceAware, vars, "* match more.r contains <x>two</x>\n"), """
                  $.r | actual does not contain expected | all key-values did not match, expected has un-matched keys - [x] (MAP:XML)
                  actual: <x>one</x><p:k id="1">a</p:k>
                  expected: <x>two</x>

                    /x | not equal (STRING:STRING)
                """);
    }

    // a list too large for memory is kept on disk as JSON, which holds nothing of what XML said of a value
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partTooLargeForMemoryMatchesAsASmallOneDoes(boolean namespaceAware) {
        String vars = """
                * def doc = <r xmlns:p="urn:p" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><box><p:payload>abc</p:payload></box><n xsi:nil="true"/><m><k>3</k></m><m><k>4</k></m></r>
                * def nodes = $doc/r/m
                """;
        Map<String, Boolean> steps = new LinkedHashMap<>();
        steps.put("doc.r.box == { payload: 'abc' }", true);
        steps.put("doc.r.box != { payload: 'abc' }", false);
        steps.put("doc.r.box contains { payload: '#string' }", true);
        steps.put("doc.r.box !contains { payload: '#string' }", false);
        steps.put("doc.r.box within [{ payload: '#string' }]", true);
        steps.put("doc.r.box !within [{ payload: '#string' }]", false);
        steps.put("doc.r.box within [{ payload: 'xyz' }]", false);
        steps.put("doc.r.box !within [{ payload: 'xyz' }]", true);
        // nil is told of the element, which the value read does not say
        steps.put("doc.r.n within [null]", true);
        steps.put("doc.r.n !within [null]", false);
        steps.put("doc /r/n within [null]", true);
        steps.put("doc /r/n !within [null]", false);
        // a document is no string, and the XML expected of a list is no string either
        steps.put("doc within '#[] #string'", false);
        steps.put("doc.r.m contains <k>3</k>", true);
        steps.put("doc.r.m !contains <k>3</k>", false);
        steps.put("doc.r.m contains deep <k>4</k>", true);
        steps.put("doc.r.m contains any <k>5</k>", false);
        steps.put("doc.r.m == [{ k: 3 }, { k: 4 }]", true);
        steps.put("doc.r.m != [{ k: 3 }, { k: 4 }]", false);
        // nodes a variable holds are still nodes
        steps.put("nodes contains <m><k>3</k></m>", true);
        steps.put("nodes !contains <m><k>3</k></m>", false);
        steps.put("nodes contains '<m><k>3</k></m>'", false);
        steps.put("each nodes == { k: '#notnull' }", true);
        steps.put("{ all: '#(nodes)' } == { all: '#[2]' }", true);
        steps.forEach((step, holds) -> {
            assertEquals(holds, run(namespaceAware, vars, "* match " + step + "\n").getResult().isPassed(), step);
            try (MemoryThreshold everyList = new MemoryThreshold(1)) {
                assertEquals(holds, run(namespaceAware, vars, "* match " + step + "\n").getResult().isPassed(), "on disk: " + step);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "  ", "\t", " \t"})
    void spaceBeforeAnXPathIsNoPartOfTheVariableName(String gap) {
        String vars = """
                * def doc = <r id="1"><i/><i>ready</i></r>
                * def data = { r: 1 }
                * def nothing = null
                """;
        for (boolean namespaceAware : List.of(false, true)) {
            assertPassed(run(namespaceAware, vars, """
                    * match $doc_/r/i[2] == 'ready'
                    * match doc_/r/i[2] == 'ready'
                    * match get doc_/r/i[2] == 'ready'
                    * match $doc_/r/@id == '1'
                    * match $doc_/r/i[1] == '#present'
                    * match $doc_/r/missing == '#notpresent'
                    * match doc_/r/missing == '#notpresent'
                    * match get doc_/r/missing == '#notpresent'
                    * match $doc_/r/missing == null
                    * match $nothing_/r == '#notpresent'
                    * match doc_count(//i) == 2
                    * match doc_/ == doc
                    * def a = $doc_/r/i[2]
                    * def b = doc_/r/i[2]
                    * def c = get doc_/r/i[2]
                    * match a == 'ready'
                    * match b == 'ready'
                    * match c == 'ready'
                    """.replace("_", gap)));
            for (String wrong : List.of("$doc_/r/missing == '#present'", "doc_/r/missing == '#present'", "get doc_/r/missing == '#present'",
                    "$doc_/r/i[2] == null", "$doc_/r/i[2] == '#null'", "doc_/r/i[2] != 'ready'", "$nothing_/r == '#present'")) {
                assertFailedWith(run(namespaceAware, vars, "* match " + wrong.replace("_", gap) + "\n"), "match failed");
            }
            assertFailedWith(run(namespaceAware, vars, "* match $data_/r == null\n".replace("_", gap)), "is not XML");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void markerIsTheOneItsNameSaysHoweverItIsSpaced(boolean namespaceAware) {
        String vars = """
                * def doc = <r xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><n xsi:nil="true"/><t>x</t><e/></r>
                """;
        assertPassed(run(namespaceAware, vars, """
                * match doc /r/t == '# present'
                * match doc.r.t == '# notnull'
                * match doc.r.t == '#  string ? _.length == 1'
                * match doc.r.n == '# null'
                * match doc /r/n == '# null'
                * match doc.r.n != '# notnull'
                * match doc /r/missing != '# present'
                * match doc /r/missing == '## string'
                * match doc /r/missing == '# notpresent'
                * match $doc/r/missing == '# notpresent'
                * match doc.r.zz == '# notpresent'
                * match doc.r.zz == '# ignore'
                * match doc.r contains { t: 'x', zz: '# notpresent' }
                * match doc.r contains { t: 'x', zz: '# ignore' }
                * match doc /r contains deep <r><t>x</t><zz>#notpresent</zz></r>
                * match doc /r contains deep <r><t>x</t><zz># notpresent</zz></r>
                """));
        for (String wrong : List.of("doc /r/t == '# notpresent'", "doc.r.t == '# notpresent'", "doc.r contains { t: '# notpresent' }",
                "doc.r.zz == '# notpresent ? false'")) {
            assertFailedWith(run(namespaceAware, vars, "* match " + wrong + "\n"), "match failed");
        }
        // over JSON the marker is taken as written, as it was
        for (String json : List.of("data.zz == '# notpresent'", "data.zz == '# ignore'", "data == { a: 1, zz: '# notpresent' }")) {
            assertFailedWith(run(namespaceAware, "* def data = { a: 1 }\n* match " + json + "\n"), "match failed");
        }
        assertPassed(run(namespaceAware, "* def data = { a: 1 }\n* match data.zz == '#notpresent'\n* match data == { a: 1, zz: '#notpresent' }\n"));
        for (String wrong : List.of("doc /r/missing == '# present'", "$doc/r/missing == '# present'", "doc /r/missing == '#\tpresent'",
                "doc /r/missing == '# present ? true'", "doc.r.n == '# notnull'", "doc /r/n == '# notnull'", "$doc/r/n == '#  notnull'",
                "doc.r.n == '# notnull ? true'", "doc.r.n != '# null'", "doc.r.t == '# null'")) {
            assertFailedWith(run(namespaceAware, vars, "* match " + wrong + "\n"), "match failed");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void elementThatOnlyDeclaresNamespacesIsMatchedAsItsContent(boolean namespaceAware) {
        String vars = """
                * def doc = <r><status xmlns:p="urn:p">ready</status><n xmlns:p="urn:p">3</n><b xmlns:p="urn:p">true</b><e xmlns:p="urn:p"/><box xmlns:p="urn:p"><k>v</k></box><attr id="1">ready</attr><num id="1" xmlns:p="urn:p">3</num></r>
                """;
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.status == 'ready'
                * match doc.r.status != 'other'
                * match doc.r.status contains 'ead'
                * match doc.r.status !contains 'zzz'
                * match doc.r.status == '#string'
                * match doc.r.status == '#regex re.+'
                * match doc.r.status == '#string? _.length == 5'
                * match doc['r']['status'] == 'ready'
                * match $doc.r.status == 'ready'
                * match doc.r.n == 3
                * match doc.r.n == '#number'
                * match doc.r.n contains 3
                * match doc.r.b == true
                * match doc.r.b == '#boolean'
                * match doc.r.e == null
                * match doc.r.box == { k: 'v' }
                * match doc.r contains { status: 'ready', n: 3, b: true, e: null }
                * match doc.r..status == ['ready']
                # it is still the pair to what is written as one or asks for an object, and the _ step still reads its text
                * match doc.r.status == { _: 'ready', '@': { 'xmlns:p': 'urn:p' } }
                * match doc.r.status == '#object'
                * match doc.r.status._ == 'ready'
                * match doc.r.status['@'] == { 'xmlns:p': 'urn:p' }
                """));
        for (String negation : List.of("doc.r.status != 'ready'", "doc.r.status !contains 'ead'", "doc.r.status != '#string'",
                "doc.r.status != '#regex re.+'", "doc.r.n != 3", "doc.r.n != '#number'", "doc.r.b != true", "doc.r.e != null",
                "doc.r.status != '#object'", "doc.r.status == 'other'", "doc.r.status == 3", "doc.r.status == '#number'")) {
            assertFailedWith(run(namespaceAware, vars, "* match " + negation), "match failed");
        }
        // a part held in a variable is JSON, the pair; and an element with an attribute of its own is the pair in a match too
        assertPassed(run(namespaceAware, vars, """
                * def held = doc.r.status
                * match held == { _: 'ready', '@': { 'xmlns:p': 'urn:p' } }
                * match held != 'ready'
                * match doc.r.attr == { _: 'ready', '@': { id: '1' } }
                * match doc.r.attr._ == 'ready'
                * match doc.r.attr != 'ready'
                * match doc.r.attr != '#string'
                * match doc.r.attr == '#object'
                * match doc.r.num == { _: '3', '@': { id: '1' } }
                * match doc.r.num == { _: 3, '@': { id: 1, 'xmlns:p': 'urn:p' } }
                * match doc.r.num != 3
                * match doc.r.num._ == 3
                """));
        for (String ofAPair : List.of("doc.r.attr == 'ready'", "doc.r.attr contains 'ead'", "doc.r.attr == '#string'",
                "doc.r.attr == '#regex re.+'", "doc.r.num == 3", "doc.r.num == '#number'", "held == 'ready'", "held == '#string'")) {
            assertFailedWith(run(namespaceAware, vars + "* def held = doc.r.status\n", "* match " + ofAPair), "match failed");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void negationIsOfTheMatchThatHolds(boolean namespaceAware) {
        String vars = """
                * def doc = <r xmlns:p="urn:p">value</r>
                * def plain = <r><x>1</x></r>
                """;
        ScenarioRuntime sr = run(namespaceAware, vars, """
                * match doc.r == '#string'
                * match doc.r == '#object'
                * match doc.r == 'value'
                * match doc.r != '#number'
                * match doc.r != 'other'
                * match plain contains {}
                * match plain contains { x: 1 }
                * match plain !contains { x: 2 }
                """);
        assertPassed(sr);
        assertFailedWith(run(namespaceAware, vars, "* match doc.r != '#string'"), "is equal");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r !contains '#string'"), "actual contains expected");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r != '#object'"), "is equal");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r != 'value'"), "is equal");
        assertFailedWith(run(namespaceAware, vars, "* match plain !contains {}"), "actual contains expected");
        assertFailedWith(run(namespaceAware, vars, "* match plain !contains { x: 1 }"), "actual contains expected");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void convertedToJsonHasOnlyTheKeysItShows(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, """
                * def doc = <r xmlns:p="urn:p"><p:n>3</p:n><p:item><p:id>1</p:id></p:item><p:item><p:id>2</p:id></p:item></r>
                * match doc.r.n == 3
                * json copy = $doc.r
                * match copy == { _: { 'p:n': '3', 'p:item': '#[2]' }, '@': { 'xmlns:p': 'urn:p' } }
                * match copy.n == '#notpresent'
                * match copy._.n == '#notpresent'
                * match copy._['p:n'] == '3'
                * json items = $doc..item
                * match items[0][0].id == '#notpresent'
                * json wrapped = ({ part: doc.r, list: [doc.r] })
                * match wrapped.part.n == '#notpresent'
                * match wrapped.list[0].n == '#notpresent'
                * match karate.toJson(doc.r).n == null
                * match karate.toJson(doc.r)._.n == null
                * match karate.toJson(doc.r)._['p:n'] == '3'
                * match karate.toJson([doc.r])[0].n == null
                * match karate.toJson({ part: doc.r }).part.n == null
                * match karate.toJson(doc.r, true)._.n == null
                * def viaDef = doc.r
                * match viaDef.n == '#notpresent'
                * def viaGet = get doc $.r
                * match viaGet.n == '#notpresent'
                * def viaFunction = karate.jsonPath(doc, '$.r')
                * match viaFunction.n == '#notpresent'
                """);
        assertPassed(sr);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xpathThatFindsNothingIsNullAndNotPresentInEverySpelling(boolean namespaceAware) {
        String vars = """
                * def doc = <r><x>1</x></r>
                * def response = doc
                """;
        for (String miss : List.of("$doc/r/missing", "doc /r/missing", "$doc /r/missing", "/r/missing", "get doc /r/missing")) {
            ScenarioRuntime sr = run(namespaceAware, vars, String.join("\n",
                    "* match " + miss + " == null",
                    "* match " + miss + " == '#null'",
                    "* match " + miss + " == '#notpresent'",
                    "* match " + miss + " == '##string'",
                    "* match " + miss + " == '#ignore'",
                    "* match " + miss + " != '#present'",
                    "* match " + miss + " != '#notnull'",
                    "* match " + miss + " != 1",
                    "* match " + miss + " != ''",
                    ""));
            assertPassed(sr);
            assertFailedWith(run(namespaceAware, vars, "* match " + miss + " == '#present'"), "actual path does not exist");
            assertFailedWith(run(namespaceAware, vars, "* match " + miss + " == '#notnull'"), "null");
            assertFailedWith(run(namespaceAware, vars, "* match " + miss + " != null"), "is equal");
            assertFailedWith(run(namespaceAware, vars, "* match " + miss + " != '#null'"), "is equal");
            assertFailedWith(run(namespaceAware, vars, "* match " + miss + " != '#notpresent'"), "is equal");
            assertFailedWith(run(namespaceAware, vars, "* match " + miss + " == 1"), "(NULL:NUMBER)");
            assertFailedWith(run(namespaceAware, vars, "* match " + miss + " == ''"), "(NULL:STRING)");
        }
        // outside a match it is null, as it was
        assertPassed(run(namespaceAware, vars, """
                * def viaDollar = $doc/r/missing
                * def viaGet = get doc /r/missing
                * match viaDollar == null
                * match viaDollar == '#present'
                * match viaGet == null
                * match karate.get('$doc/r/missing') == null
                * match karate.get('$doc/r/missing') == '#present'
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xpathOnAValueThatIsNotXmlSaysSo(boolean namespaceAware) {
        assertFailedWith(run(namespaceAware, "* def data = '<a/>'\n* match $data/a == null"),
                "'data' is not XML (string), so the XPath '/a' cannot be read from it");
        assertFailedWith(run(namespaceAware, "* def data = { a: 1 }\n* def x = $data/a"),
                "'data' is not XML (map), so the XPath '/a' cannot be read from it");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void jsonStringIsNotParsedByAWildcardPath(boolean namespaceAware) {
        String vars = "* def data = { items: '[1,2]' }\n";
        assertFailedWith(run(namespaceAware, vars, "* match data.items[*] == [1, 2]"), "0:2 (LIST:LIST)");
        assertFailedWith(run(namespaceAware, vars, "* match data $.items[*] == [1, 2]"), "0:2 (LIST:LIST)");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xpathReadInsideAnExpressionDoesNotMakeItsResultXml(boolean namespaceAware) {
        String vars = """
                * def doc = <r><x>yes</x><n>3</n></r>
                * def data = { n: '3' }
                * def fetch = function(){ return karate.get('$doc/r/n') }
                """;
        assertPassed(run(namespaceAware, vars, """
                * match $doc/r/n == 3
                * match karate.get('$doc/r/x') && data.n == '3'
                * match fetch() == '3'
                """));
        assertFailedWith(run(namespaceAware, vars, "* match karate.get('$doc/r/x') && data.n == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match karate.get('$doc/r/n') == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match fetch() == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match karate.xmlPath(doc, '/r/n') == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match karate.get('$doc/r/missing') == '#notpresent'"), "present");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void convertedToJsonIsPlainHoweverOftenAPartIsReferredTo(boolean namespaceAware) {
        ScenarioRuntime sr = run(namespaceAware, """
                * def doc = <r xmlns:p="urn:p"><p:n>3</p:n></r>
                * def parts = function(){ var part = doc.r; return [part, part, { again: part }] }
                * def converted = karate.toJson(parts())
                * match converted[0]._['p:n'] == '3'
                * match converted[1]._['p:n'] == '3'
                * match converted[1].n == '#notpresent'
                * match converted[1]._.n == '#notpresent'
                * match converted[2].again.n == '#notpresent'
                * match karate.toJson(parts())[1].n == null
                * def kept = parts()
                * match kept[1].n == '#notpresent'
                * json viaKeyword = parts()
                * match viaKeyword[1].n == '#notpresent'
                """);
        assertPassed(sr);
        assertFailedWith(run(namespaceAware, """
                * def doc = <r xmlns:p="urn:p"><p:n>3</p:n></r>
                * def parts = function(){ var part = doc.r; return [part, part] }
                * match karate.toJson(parts())[1].n == '3'
                """), "(NULL:STRING)");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void containsAndItsNegationAgainstAListExpected(boolean namespaceAware) {
        String vars = "* def doc = <r><n>3</n><i>1</i><i>2</i></r>\n";
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.n !contains [4]
                * match doc.r.n != [3]
                * match doc.r.i contains [1]
                * match doc.r.i !contains [3]
                """));
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n contains [4]"), "data types don't match");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.i !contains [1]"), "actual contains expected");
        // JSON keeps its own rule: a string neither contains a list nor does not
        String json = "* def data = { n: '3' }\n";
        assertFailedWith(run(namespaceAware, json, "* match data.n contains [4]"), "data types don't match");
        assertFailedWith(run(namespaceAware, json, "* match data.n !contains [4]"), "data types don't match");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void childNamedUnderscoreIsAChild(boolean namespaceAware) {
        String vars = "* def doc = <r xmlns:p=\"urn:p\"><_><x>1</x></_></r>\n";
        assertPassed(run(namespaceAware, vars, """
                * match doc.r._._.x == 1
                * match doc contains { _: { _: { x: 1 } } }
                * match doc !contains { x: 1 }
                """));
        for (String operator : List.of("contains", "contains any", "contains deep", "contains only", "==")) {
            ScenarioRuntime sr = run(namespaceAware, vars, "* match doc " + operator + " { x: 1 }");
            assertFalse(sr.getResult().isPassed(), operator);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partOfXmlHeldAnywhereReadsByTheKeysItHas(boolean namespaceAware) {
        // a name leaves its prefix out only in a path that starts at the XML variable
        String vars = """
                * def doc = <r xmlns:p="urn:p"><p:n>3</p:n></r>
                * def data = {}
                * def list = []
                * def identity = function(x){ return x }
                * def fromFunction = function(){ return doc.r }
                * def viaDef = doc.r
                * def viaGet = get doc $.r
                * json viaJson = doc.r
                * set data.viaSet = $doc.r
                * set viaSetName = doc.r
                * eval data.viaEval = doc.r
                * eval viaGlobal = doc.r
                * eval list.push(doc.r)
                * eval karate.set('viaKarateSet', doc.r)
                * eval karate.set('data', '$.viaKarateSetPath', doc.r)
                * def viaCall = call identity doc.r
                * def viaCallResult = call fromFunction
                * def viaLiteral = ({ part: doc.r, list: [doc.r] })
                * table viaTable
                  | part  |
                  | doc.r |
                * copy viaCopy = data
                * def viaAppend = karate.append([], doc.r)
                * def viaMerge = karate.merge({}, { part: doc.r })
                * def viaMap = karate.map([1], function(x){ return doc.r })
                """;
        List<String> held = List.of("viaDef", "viaGet", "viaJson", "data.viaSet", "viaSetName", "data.viaEval", "viaGlobal",
                "list[0]", "viaKarateSet", "data.viaKarateSetPath", "viaCall", "viaCallResult", "viaLiteral.part",
                "viaLiteral.list[0]", "viaTable[0].part", "viaCopy.viaEval", "viaAppend[0]", "viaMerge.part", "viaMap[0]",
                "karate.get('doc.r')", "karate.get('$doc.r')", "karate.jsonPath(doc, '$.r')", "karate.toJson(doc).r",
                "karate.toJson(doc.r)", "identity(doc.r)", "fromFunction()", "(doc.r)", "({ part: doc.r }).part",
                "(function(){ var part = doc.r; return part })()", "karate.map([1], function(x){ return doc.r })[0]");
        StringBuilder steps = new StringBuilder(vars);
        for (String part : held) {
            steps.append("* def got = (function(part){ return [part.n, part._.n, part._['p:n'], part['@']['xmlns:p']] })(")
                    .append(part).append(")\n* match got == [null, null, '3', 'urn:p']\n");
        }
        // the path itself reads it, however the path is written, and so does a JsonPath from the variable
        steps.append("""
                * match doc.r.n == 3
                * match doc['r']['n'] == 3
                * def got = ([doc.r.n, doc['r'].n, doc.r['n'], doc?.r?.n, doc?.['r']?.['n'], karate.get('doc').r.n, identity(doc).r.n])
                * match got == ['3', '3', '3', '3', '3', '3', '3']
                * match karate.jsonPath(doc, '$.r.n') == '3'
                """);
        assertPassed(run(namespaceAware, steps.toString()));
        for (String part : held) {
            if (!part.contains("(")) { // a call is no path a match degrades to #notpresent
                ScenarioRuntime sr = run(namespaceAware, vars, "* match " + part + ".n == '#notpresent'\n* match " + part + "._.n == '#notpresent'\n");
                assertTrue(sr.getResult().isPassed(), part);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pathThatLeavesTheXmlIsNotXml(boolean namespaceAware) {
        String vars = "* def doc = <r><n>30</n><i>1</i><i>2</i><e/></r>\n";
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.n == 30
                * match doc.r.i[1] == 2
                * match doc.r['i'][1] == 2
                * match doc.r.n[0] == '3'
                * match doc.r.n.length == 2
                * match doc.r.i.length == 2
                * match doc.r.i[0].length == 1
                * match doc.r.n.toString() == '30'
                * match doc.r.n.trim() == '30'
                * match doc.r.i.map(x => x) == ['1', '2']
                * match doc.r.n[0] != 3
                * match doc.r.n[5] == '#notpresent'
                * match doc.r.e.zz == '#notpresent'
                * match doc.r.i[2] == '#notpresent'
                """));
        // the character of a text, a length and what a function returns are JavaScript's values
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n[0] == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r['n'][0] == 3"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n.length == '2'"), "(NUMBER:STRING)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n.toString() == 30"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n.trim() == 30"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.i[0][0] == 1"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.i.map(x => x) == [1, 2]"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n[0] == '#number'"), "not a number");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void expectedXmlMatchesAPartOfXmlAsItMatchesTheElement(boolean namespaceAware) {
        String vars = """
                * def doc = <r xmlns:p="urn:p"><p:m><x>1</x></p:m><q><p:x>1</p:x></q></r>
                * def data = { x: '1' }
                """;
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.m == <x>1</x>
                * match doc.r.q == <p:x xmlns:p="urn:p">1</p:x>
                * match doc.r.q contains <p:x xmlns:p="urn:p">1</p:x>
                * match doc.r.m !contains <p:x xmlns:p="urn:p">1</p:x>
                * match doc.r.q !contains <x>1</x>
                """));
        if (namespaceAware) { // a name is its namespace and local name
            assertPassed(run(true, vars, """
                    * match doc.r.m != <p:x xmlns:p="urn:p">1</p:x>
                    * match doc.r.q != <x>1</x>
                    * match doc.r.q == <other:x xmlns:other="urn:p">1</other:x>
                    * match doc.r.q contains <x xmlns="urn:p">1</x>
                    * match doc.r.q != <p:x xmlns:p="urn:other">1</p:x>
                    * match doc.r.q !contains <p:x xmlns:p="urn:other">1</p:x>
                    """));
            assertFailedWith(run(true, vars, "* match doc.r.m == <p:x xmlns:p=\"urn:p\">1</p:x>"), "{urn:p}x");
            assertFailedWith(run(true, vars, "* match doc.r.q == <x>1</x>"), "match failed");
            assertFailedWith(run(true, vars, "* match doc.r.q == <p:x xmlns:p=\"urn:other\">1</p:x>"), "{urn:other}x");
            assertFailedWith(run(true, vars, "* match doc.r._.q == <p:x xmlns:p=\"urn:other\">1</p:x>"), "{urn:other}x");
            assertFailedWith(run(true, vars, "* match doc.r.q contains <p:x xmlns:p=\"urn:other\">1</p:x>"), "match failed");
            assertFailedWith(run(true, vars, "* match doc.r.q != <other:x xmlns:other=\"urn:p\">1</other:x>"), "is equal");
        } else { // prefix-blind == sets prefixes aside, as it does between two documents
            assertPassed(run(false, vars, """
                    * match doc.r.m == <p:x xmlns:p="urn:p">1</p:x>
                    * match doc.r.q == <x>1</x>
                    * match doc.r.q == <other:x xmlns:other="urn:p">1</other:x>
                    * match doc.r.q !contains <other:x xmlns:other="urn:p">1</other:x>
                    """));
            assertFailedWith(run(false, vars, "* match doc.r.m != <p:x xmlns:p=\"urn:p\">1</p:x>"), "is equal");
            assertFailedWith(run(false, vars, "* match doc.r.q contains <x>1</x>"), "match failed");
        }
        // plain JSON against XML keeps the conversion it had, which drops the prefix
        assertPassed(run(namespaceAware, vars, """
                * match data == <x>1</x>
                * match data == <p:x xmlns:p="urn:p">1</p:x>
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partIsMatchedAsItWasReadWhateverTheExpectedSideDoesToTheDocument(boolean namespaceAware) {
        String vars = """
                * def doc = <r xmlns:p="urn:p"><p:x>1</p:x></r>
                * def want = <p:x xmlns:p="urn:p">5</p:x>
                * def was = <p:x xmlns:p="urn:p">1</p:x>
                * def edited = function(){ karate.set('doc', '/r/*', '5'); return want }
                * def asItWas = function(){ karate.set('doc', '/r/*', '5'); return was }
                * def written = function(part){ part._['p:x'] = '5'; return want }
                * def added = function(part){ part._['p:y'] = '2'; return was }
                """;
        assertFailedWith(run(namespaceAware, vars, "* match doc.r == edited()"), "actual: 1\n");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r contains edited()"), "match failed");
        assertPassed(run(namespaceAware, vars, """
                * match doc.r == asItWas()
                * match doc.r == want
                """));
        // a marker's script is handed the part, and what it writes there is what is matched
        assertPassed(run(namespaceAware, vars, """
                * match doc.r == '#(written(_))'
                * match doc.r == was
                """));
        assertFailedWith(run(namespaceAware, vars, "* match doc.r == '#(added(_))'"), "p:y");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whatAMarkerScriptWritesToThePartIsMatchedAsWritten(boolean namespaceAware) {
        String vars = """
                * def doc = <r xmlns:p="urn:p" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><box><p:x>1</p:x></box><n xsi:nil="true" id="a"/></r>
                * def want = <p:x xmlns:p="urn:p">2</p:x>
                * def written = function(m){ m['p:x'] = '2'; return want }
                * def putAgain = function(m){ delete m['p:x']; m['p:x'] = '2'; return want }
                * def nil = function(m){ m['@'].id = 'b'; return null }
                * def noLongerNil = function(m){ m['@']['xsi:nil'] = 'false'; return null }
                * def nilAgain = function(m){ delete m['@']['xsi:nil']; m['@']['xsi:nil'] = 'true'; return null }
                """;
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.box == '#(written(_))'
                * match doc.r.n == '#(nil(_))'
                * match doc.r.n == null
                """));
        // a name put again is a name the script wrote: in no namespace, where namespaces are compared
        if (namespaceAware) {
            assertFailedWith(run(true, vars, "* match doc.r.box == '#(putAgain(_))'"), "{urn:p}x");
        } else {
            assertPassed(run(false, vars, "* match doc.r.box == '#(putAgain(_))'"));
        }
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n == '#(noLongerNil(_))'"), "match failed");
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.n == '#(nilAgain(_))'"), "match failed");
    }

    @Test
    void partOfXmlParsedInOneModeMatchesExpectedXmlOfTheOther() {
        // either side namespace-aware compares by namespace, as it does between two documents;
        // the part's prefixes are bound by the declarations that were in scope, an ancestor's included
        String doc = "* def doc = <r xmlns:p=\"urn:a\"><m><p:x>1</p:x><y a=\"b\">2</y></m></r>\n";
        for (String[] modes : new String[][]{{"false", "true"}, {"true", "false"}}) {
            String vars = "* configure xmlNamespaceAware = " + modes[0] + "\n" + doc + "* configure xmlNamespaceAware = " + modes[1] + "\n";
            assertPassed(TestUtils.run(vars + """
                    * match doc.r.m.x == '1'
                    * match doc.r.m contains <p:x xmlns:p="urn:a">1</p:x>
                    * match doc.r.m contains <q:x xmlns:q="urn:a">1</q:x>
                    * match doc.r == <m><q:x xmlns:q="urn:a">1</q:x><y a="b">2</y></m>
                    * match doc.r != <m><p:x xmlns:p="urn:b">1</p:x><y a="b">2</y></m>
                    * match doc.r.m !contains <p:x xmlns:p="urn:b">1</p:x>
                    * match doc.r.m !contains <x>1</x>
                    """));
            assertFailedWith(TestUtils.run(vars + "* match doc.r.m contains <p:x xmlns:p=\"urn:b\">1</p:x>"), "{urn:b}x");
            assertFailedWith(TestUtils.run(vars + "* match doc.r == <m><p:x xmlns:p=\"urn:b\">1</p:x><y a=\"b\">2</y></m>"), "match failed");
            assertFailedWith(TestUtils.run(vars + "* match doc.r.m contains <x>1</x>"), "match failed");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void elementTakenOutByXPathIsReadByThePathsItAlwaysHad(boolean namespaceAware) {
        // it carries the declarations in scope where it stood, so it is the pair its `_` step reads
        assertPassed(run(namespaceAware, """
                * def doc = <r xmlns:p="urn:p"><item><x>1</x></item></r>
                * def part = get doc /r/item
                * match part.item._.x == '1'
                * match part.item['@'] == { 'xmlns:p': 'urn:p' }
                * match part.item.x == '1'
                * match part == <item><x>1</x></item>
                * match part contains <item><x>1</x></item>
                * xmlstring text = part
                * match text == '<item xmlns:p="urn:p"><x>1</x></item>'
                * json converted = part
                * match converted == { item: { _: { x: '1' }, '@': { 'xmlns:p': 'urn:p' } } }
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void siblingsWrittenWithOnePrefixAreOneGroupWhateverItIsBoundTo(boolean namespaceAware) {
        assertPassed(run(namespaceAware, "* def doc = <r><p:x xmlns:p=\"urn:a\">1</p:x><p:x xmlns:p=\"urn:b\">2</p:x></r>\n", """
                * match doc.r['p:x'] == '#[2]'
                * match doc.r.x == '#[2]'
                * match doc.r.x[0]._ == '1'
                * match doc.r['p:x'][0]._ == '1'
                * match doc.r.x[1] == { _: '2', '@': { 'xmlns:p': 'urn:b' } }
                * match doc.r['p:x'][1] == { _: '2', '@': { 'xmlns:p': 'urn:b' } }
                * match doc.r.x[*]._ == ['1', '2']
                * match $doc.r.x[*]._ == ['1', '2']
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rootElementThatIsNilIsNull(boolean namespaceAware) {
        String vars = """
                * def doc = <n xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/>
                * def element = <r xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><n xsi:nil="true" id="1"><a/></n></r>
                """;
        assertPassed(run(namespaceAware, vars, """
                * match doc == '#null'
                * match doc == null
                * match doc == '##string'
                * match doc != '#notnull'
                * match doc == '#present'
                * match doc.n == '#null'
                * match doc == <n xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/>
                * match element /r/n == '#null'
                * match element /r/n != '#notnull'
                * match element.r.n == null
                """));
        assertFailedWith(run(namespaceAware, vars, "* match doc == '#notnull'"), "actual is xsi:nil");
        assertFailedWith(run(namespaceAware, vars, "* match doc != '#null'"), "actual is xsi:nil");
        assertFailedWith(run(namespaceAware, vars, "* match doc != null"), "actual is xsi:nil");
        assertFailedWith(run(namespaceAware, vars, "* match element /r/n == '#notnull'"), "actual is xsi:nil");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unknownMarkerIsATextNoElementEquals(boolean namespaceAware) {
        String vars = "* def doc = <r><m><k>3</k></m><i>1</i><i>2</i><e/><t>#literal</t></r>\n";
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.t == '#literal'
                * match doc /r/missing != '#literal'
                * match doc.r.m != '#literal'
                * match doc.r.i != '#literal'
                * match doc.r.e != '#literal'
                * match doc != '#literal'
                * match doc /r/m != '#literal'
                * match doc.r.m !contains '#literal'
                """));
        for (String actual : List.of("doc /r/missing", "$doc/r/missing", "doc.r.m", "doc.r.i", "doc.r.e", "doc /r/m")) {
            assertFailedWith(run(namespaceAware, vars, "* match " + actual + " == '#literal'"), "not equal");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xmlTextIsNoNumberThatIsNotFinite(boolean namespaceAware) {
        String vars = "* def doc = <r><n>3</n><t>Infinity</t><u>NaN</u></r>\n";
        assertPassed(run(namespaceAware, vars, """
                * match doc.r.n != (1 / 0)
                * match doc.r.n != (-1 / 0)
                * match doc.r.n != (0 / 0)
                * match doc.r.t != (1 / 0)
                * match doc.r.u != (0 / 0)
                * match doc.r !contains { n: '#(1 / 0)' }
                * match doc count(/r/n) != (1 / 0)
                """));
        for (String expected : List.of("(1 / 0)", "(-1 / 0)", "(0 / 0)")) {
            assertFailedWith(run(namespaceAware, vars, "* match doc.r.n == " + expected), "(STRING:NUMBER)");
        }
        assertFailedWith(run(namespaceAware, vars, "* match doc.r.t == (1 / 0)"), "(STRING:NUMBER)");
        assertFailedWith(run(namespaceAware, vars, "* match doc count(/r/n) == (1 / 0)"), "not equal");
    }

    static final String STEPS = "* def doc = <r><m><k>3</k></m><i>1</i><i>2</i><e/><t>5</t></r>\n* def zero = 0\n* def em = 'm'\n";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stepIsXmlHoweverItIsWritten(boolean namespaceAware) {
        // one reader says what a path read: the text is a number to every spelling of the step, or to none
        for (String first : List.of("doc.r.i[0]", "doc.r.i['0']", "doc.r.i[\"0\"]", "doc.r.i[zero]", "doc.r.i[zero * 2]",
                "doc?.r?.i?.[0]", "doc.r?.i[0]", "doc['r']['i'][zero]", "karate.get('doc').r.i[0]")) {
            assertPassed(run(namespaceAware, STEPS, "* match " + first + " == 1\n* match " + first + " == '1'"));
            assertFailedWith(run(namespaceAware, STEPS, "* match " + first + " != 1"), "is equal");
        }
        for (String three : List.of("doc.r.m.k", "doc.r[em].k", "doc.r[em]['k']", "doc.r.m?.k", "doc?.r.m?.['k']")) {
            assertPassed(run(namespaceAware, STEPS, "* match " + three + " == 3\n* match " + three + " == '#number'"));
            assertFailedWith(run(namespaceAware, STEPS, "* match " + three + " != 3"), "is equal");
        }
        assertPassed(run(namespaceAware, STEPS, """
                * match doc.r[em] == { k: 3 }
                * match doc.r?.e == null
                * match doc.r.e?.deeper == '#notpresent'
                * match doc.r.zz?.deeper == '#notpresent'
                * match doc.r.i[zero + 2] == '#notpresent'
                * match doc.r[em].zz == '#notpresent'
                """));
        // a step JavaScript answers is not XML, computed or not
        assertPassed(run(namespaceAware, STEPS, """
                * match doc.r.t['length'] == 1
                * match doc.r.t[zero] == '5'
                * match doc.r.t[zero] != 5
                * match doc.r.i[zero].length == 1
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stringThatIsNoIndexIsAName(boolean namespaceAware) {
        assertPassed(run(namespaceAware, STEPS, """
                * match doc.r.i['01'] == '#notpresent'
                * match doc.r.i['1.0'] == '#notpresent'
                * match doc.r.i['+1'] == '#notpresent'
                * def got = doc.r.i['01']
                * match got == null
                * def one = doc.r.i['1']
                * match one == '2'
                """));
        assertFailedWith(run(namespaceAware, STEPS, "* match doc.r.i['01'] == '2'"), "actual path does not exist");
    }

    static final String FAILING = """
            * def doc = <r><x>1</x></r>
            * def data = { r: { x: 1 } }
            * def boom = function(){ throw new Error('boom') }
            * def reject = function(key){ Promise.reject('boom'); return key }
            * def make = function(){ return { get bad() { throw new Error('boom') }, get late() { Promise.reject('boom'); return 'missing' } } }
            * eval trigger = make()
            """;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void errorThatIsNotAStepFromNothingFailsTheMatch(boolean namespaceAware) {
        String[][] failing = {
                {"doc['r'][trigger['late']]", "unhandled promise rejection: boom"},
                {"doc['r'][trigger['bad']]", "boom"},
                {"doc['r']['missing'][trigger['bad']]", "Error: boom"},
                {"doc['r']['missing'][trigger['late']]", "js failed"},
                {"doc['r'][reject('missing')]", "unhandled promise rejection: boom"},
                {"doc.r[reject('missing')]", "unhandled promise rejection: boom"},
                {"doc['r'][make()['late']]", "unhandled promise rejection: boom"},
                {"karate.get('doc').r[reject('missing')]", "unhandled promise rejection: boom"},
                {"doc['r'][make()['bad']]", "boom"},
                {"doc['r'][boom()]", "boom"},
                {"doc['r']['missing'][boom()]", "Error: boom"},
                {"doc['r']['missing'][make()['bad']]", "Error: boom"},
                {"doc['r']['missing'][reject('x')]", "js failed"},
                {"karate.get('doc').r.missing[boom()]", "Error: boom"},
                {"karate.get('doc').r.missing[reject('x')]", "js failed"},
                {"boom().r.missing", "Error: boom"},
                {"karate.get('data').r.missing.more", "js failed"}};
        for (String[] step : failing) {
            ScenarioRuntime run = run(namespaceAware, FAILING, "* match " + step[0] + " == '#notpresent'");
            assertTrue(run.getResult().isFailed(), step[0]);
            assertTrue(run.getResult().getFailureMessage().contains(step[1]), step[0] + ": " + run.getResult().getFailureMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stepFromNothingIsNotPresentWhereverThePathStarts(boolean namespaceAware) {
        assertPassed(run(namespaceAware, FAILING, """
                * match karate.get('doc').r.missing.more == '#notpresent'
                * match karate.get('doc')['r']['missing']['more'] == '#notpresent'
                * match karate.get('doc').r.missing == '#notpresent'
                * match karate.get('doc').r.x == 1
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void computedStepNeedingConversionReadsByLocalName(boolean namespaceAware) {
        assertPassed(run(namespaceAware, """
                * def doc = <r xmlns:p="urn:p" id="7"><p:t>1</p:t><i>1</i><i>2</i></r>
                * def state = { n: 0 }
                * def key = function(name){ return { toString() { state.n = state.n + 1; return name } } }
                * match doc.r[key('t')] == 1
                * match doc.r[key('p:t')] == 1
                * match doc.r.i[key('1')] == 2
                * match doc.r[key('@')].id == 7
                * match doc.r[key('nope')] == '#notpresent'
                * match state.n == 5
                * match doc.r.nope[key('t')] == '#notpresent'
                * match state.n == 5
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scriptOfAMarkerSeesTheValueAndTheRootItAlwaysDid(boolean namespaceAware) {
        assertPassed(run(namespaceAware, """
                * def doc = <r xmlns:p="urn:p"><t xmlns:q="urn:q">hello</t><b id="1">x</b></r>
                * def only = <r xmlns:p="urn:p">hello</r>
                * match only.r == '#? _ === $'
                * match only.r == "#? _['@']['xmlns:p'] == 'urn:p' && $._ == 'hello'"
                * match only.r == '#object? _ === $'
                * match doc.r.b == '#? _ === $'
                * match doc.r.t == '#? _ === $ && _._ == "hello"'
                * match doc.r.t == '#string? _ == "hello" && $ != _'
                * match doc /r/missing == '#? _ === $'
                * match doc /r/missing == "#? _ == '#notpresent' && $ == '#notpresent'"
                * match doc/r/missing == '#? _ === $'
                * match $doc/r/missing == '#? _ === null && $ === null'
                * match doc /r/t == '#? _ === $ && _ == "hello"'
                * match doc == '#? _ === $'
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void childCalledUnderscoreIsAChildBesideOthers(boolean namespaceAware) {
        String doc = "* def doc = <r id=\"1\"><_>a</_><x>b</x></r>\n* def lone = <r id=\"1\"><_>a</_></r>\n";
        assertPassed(run(namespaceAware, doc, """
                * match doc.r contains { _: 'a', x: 'b' }
                * match doc.r contains { x: 'b' }
                * match doc.r contains deep { _: 'a', x: 'b' }
                * match doc.r !contains { _: 'a', x: 'c' }
                * match doc.r == { _: { _: 'a', x: 'b' }, '@': { id: '1' } }
                * match doc.r contains { '@': { id: '1' } }
                * match doc.r._ == { _: 'a', x: 'b' }
                * match doc.r._._ == 'a'
                * match lone.r == { _: { _: 'a' }, '@': { id: '1' } }
                * match lone.r._ == { _: 'a' }
                * match lone.r !contains { _: 'a' }
                """));
        assertFailedWith(run(namespaceAware, doc, "* match doc.r contains { _: 'a', x: 'c' }"), "$.r.x | not equal");
        assertFailedWith(run(namespaceAware, doc, "* match doc.r == { _: 'a', x: 'b' }"), "not equal");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void textContainsTheNumberOrBooleanItSpells(boolean namespaceAware) {
        String doc = "* def doc = <r><n>3</n><d>3.0</d><b>true</b><s>35</s><i>1</i><i>2</i></r>\n* def data = { n: '3' }\n";
        assertPassed(run(namespaceAware, doc, """
                * match doc.r.n contains 3
                * match doc.r.d contains 3
                * match doc /r/d contains 3
                * match doc.r.b contains true
                * match doc.r.n contains only 3
                * match doc.r.n contains any 3
                * match doc.r.n contains deep 3
                * match doc.r.n !contains 4
                * match doc.r.b !contains false
                * match doc.r.s !contains 3
                * match doc.r.s contains '3'
                * match doc.r.s !contains '4'
                * match doc.r.i contains 2
                * match doc.r.i !contains 3
                """));
        for (String step : List.of("doc.r.n !contains 3", "doc /r/d !contains 3", "doc.r.b !contains true", "doc.r.i !contains 2")) {
            assertFailedWith(run(namespaceAware, doc, "* match " + step), "actual contains expected");
        }
        assertFailedWith(run(namespaceAware, doc, "* match doc.r.s contains 3"), "actual does not contain expected");
        // JSON is as it was: a string and a number are different types to both
        assertFailedWith(run(namespaceAware, doc, "* match data.n contains 3"), "data types don't match");
        assertFailedWith(run(namespaceAware, doc, "* match data.n !contains 3"), "data types don't match");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void undefinedVariableInAComputedStepIsAsItIsForJson(boolean namespaceAware) {
        // a dotted path whose root is defined degrades to not present on any error, for XML as for JSON
        assertPassed(run(namespaceAware, FAILING, """
                * match doc.r[missingKey] == '#notpresent'
                * match data.r[missingKey] == '#notpresent'
                """));
        assertFailedWith(run(namespaceAware, FAILING, "* match doc.r[missingKey] == 1"), "actual path does not exist");
        assertFailedWith(run(namespaceAware, FAILING, "* match data.r[missingKey] == 1"), "actual path does not exist");
        assertFailedWith(run(namespaceAware, FAILING, "* match doc['r'][missingKey] == '#notpresent'"), "missingKey is not defined");
        assertFailedWith(run(namespaceAware, FAILING, "* match data['r'][missingKey] == '#notpresent'"), "missingKey is not defined");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partHeldByAScriptShowsNothingButItsKeys(boolean namespaceAware) {
        assertPassed(run(namespaceAware, """
                * def doc = <r id="1" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><x>1</x><n xsi:nil="true"/></r>
                * def part = doc.r
                * match part.nil == '#notpresent'
                * match part.wrapper == '#notpresent'
                * match part.isNil == '#notpresent'
                * match part.isWrapper == '#notpresent'
                * match part.find == '#notpresent'
                * match part.renamed == '#notpresent'
                * match part.pair == '#notpresent'
                * match part._.nil == '#notpresent'
                * match part._.n.nil == '#notpresent'
                * def names = ['nil', 'wrapper', 'isNil', 'isWrapper', 'find', 'renamed', 'pair']
                * def held = (function(){ var p = doc.r; var n = p._.n; return [p.nil, p.wrapper, p.isNil, p.isWrapper, p.find, p.renamed, p.pair, n.nil, n.wrapper, p._.nil, p._.wrapper].map(v => v === undefined) })()
                * match each held == true
                * def byKey = (function(){ var p = doc.r; return names.map(k => p[k] === undefined && p._[k] === undefined) })()
                * match each byKey == true
                * def json = karate.toJson(doc)
                * match json.r.nil == '#notpresent'
                * match json.r.wrapper == '#notpresent'
                """));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void embeddedExpressionOnAMissingXPathIsMatchedAsItsResult(boolean namespaceAware) {
        assertPassed(run(namespaceAware, """
                * def doc = <r/>
                * def nothing = null
                * match doc /r/missing == '#(null)'
                * match doc/r/missing == '#(nothing)'
                * match $doc/r/missing == '#(null)'
                * match doc /r/missing == '#("#notpresent")'
                * match $doc/r/missing == '#("#notpresent")'
                * match doc /r/missing == '#("##string")'
                * match doc /r/missing != '#("x")'
                * match $doc/r/missing != '#("x")'
                * match doc /r/missing == "#(_ == '#notpresent' && $ == '#notpresent' ? null : 'x')"
                * match $doc/r/missing == "#(_ === null && $ === null ? null : 'x')"
                """));
        for (String spelling : List.of("doc /r/missing", "doc/r/missing", "$doc/r/missing", "get doc /r/missing")) {
            assertFailedWith(run(namespaceAware, "* def doc = <r/>\n", "* match " + spelling + " != '#(null)'"), "is equal");
            assertFailedWith(run(namespaceAware, "* def doc = <r/>\n", "* match " + spelling + " == '#(1)'"), "match failed");
            assertFailedWith(run(namespaceAware, "* def doc = <r/>\n", "* match " + spelling + " == '#(\"#present\")'"), "match failed");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xpathOfANullVariableFindsNothing(boolean namespaceAware) {
        String vars = "* def data = null\n* def obj = { a: 1 }\n* def list = [1]\n* def text = 'a'\n* def count = 4\n";
        assertPassed(run(namespaceAware, vars, """
                * match $data/a == null
                * match $data/a == '#null'
                * match $data/a == '#notpresent'
                * match $data /a == null
                * match $data /a == '#notpresent'
                * match $data/ == '#notpresent'
                * match $data//a == null
                * match $data/a != 1
                * match $data/a == '##string'
                * def got = $data/a
                * match got == null
                # a path over JSON on the same variable: not present by a dot, null by $
                * match data.a == '#notpresent'
                * match $data.a == null
                # a variable that is not defined is read as it was
                * match $nope/a == null
                """));
        for (String step : List.of("$data/a == '#present'", "$data/a == '#notnull'", "$data/a == 1", "$data/a != null",
                "$data /a == '#present'", "$data/ == '#present'", "data.a == null")) {
            assertFailedWith(run(namespaceAware, vars, "* match " + step), "match failed");
        }
        // a value that is not XML has no XPath to read, and says so
        for (String name : List.of("obj", "list", "text", "count")) {
            assertFailedWith(run(namespaceAware, vars, "* match $" + name + "/a == null"), "'" + name + "' is not XML (");
        }
        assertFailedWith(run(namespaceAware, vars, "* match nope /a == null"), "nope");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void slashAfterANullVariableWithNoDollarIsReadAsItWas(boolean namespaceAware) {
        String vars = "* def data = null\n* def count = 4\n* def divisor = 2\n";
        // a division whatever follows the slash, and two slashes start a comment
        assertPassed(run(namespaceAware, vars, """
                * match count /2 == 2
                * match count /divisor == 2
                * match data /2 == 0
                * match data /divisor == 0
                * match data / divisor == 0
                * match data /divisor != null
                * match data //a == null
                """));
        for (String step : List.of("data /divisor == null", "data /divisor == '#notpresent'", "data /2 == null",
                "data //a == '#notpresent'")) {
            assertFailedWith(run(namespaceAware, vars, "* match " + step), "match failed");
        }
        // and what is no division is the error it was, not an XPath that finds nothing
        for (String step : List.of("data /a == null", "data /a == '#notpresent'", "data/a == null",
                "data /r/x == null", "data / == '#notpresent'", "data / == null")) {
            ScenarioRuntime runtime = run(namespaceAware, vars, "* match " + step);
            assertTrue(runtime.getResult().isFailed(), step);
            assertFalse(runtime.getResult().getFailureMessage().contains("match failed"), step + ": " + runtime.getResult().getFailureMessage());
        }
    }

    static final String PROBED = """
            * def doc = <r><t xmlns:p="urn:p">hello</t><a xmlns:p="urn:p"><k>1</k></a><b id="1" xmlns:p="urn:p">x</b><c>5</c><n xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/><i xmlns:p="urn:p">1</i><i xmlns:p="urn:p">2</i><m><q xmlns:p="urn:p">7</q></m></r>
            * def state = { n: 0, seen: [] }
            * def next = function(v){ state.n = state.n + 1; state.seen.push(v); return state.n == 2 }
            * def yes = function(v){ state.n = state.n + 1; state.seen.push(v); return true }
            """;

    // the match as karate.match runs it, then how often the marker's script ran and for what
    private static ScenarioRuntime probed(boolean namespaceAware, String match, boolean pass, String seen) {
        return run(namespaceAware, PROBED, "* def result = karate.match(\"" + match + "\")\n"
                + "* match result.pass == " + pass + "\n* match state.seen == " + seen);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scriptOfAMarkerRunsOnceOnOneReading(boolean namespaceAware) {
        String text = "{ _: 'hello', '@': { 'xmlns:p': 'urn:p' } }";
        // an element that only declares a namespace is its text and its pair: a predicate sees the pair, once
        assertPassed(probed(namespaceAware, "doc.r.t == '#? next(_)'", false, "[" + text + "]"));
        assertPassed(probed(namespaceAware, "doc.r.t != '#? next(_)'", true, "[" + text + "]"));
        assertPassed(probed(namespaceAware, "doc.r.t == '#(next(_))'", false, "[" + text + "]"));
        assertPassed(probed(namespaceAware, "doc.r.t == '#notnull? next(_)'", false, "[" + text + "]"));
        assertPassed(probed(namespaceAware, "doc.r.m == { q: '#? next(_)' }", false, "[{ _: '7', '@': { 'xmlns:p': 'urn:p' } }]"));
        assertPassed(probed(namespaceAware, "doc.r.m contains { q: '#? next(_)' }", false, "[{ _: '7', '@': { 'xmlns:p': 'urn:p' } }]"));
        assertPassed(probed(namespaceAware, "doc.r.b == '#? next(_)'", false, "[{ _: 'x', '@': { id: '1', 'xmlns:p': 'urn:p' } }]"));
        assertPassed(probed(namespaceAware, "doc.r.n == '#? next(_)'", false, "'#[1]'"));
        // the marker's own validator says which reading its predicate is for
        assertPassed(probed(namespaceAware, "doc.r.t == '#string? yes(_)'", true, "['hello']"));
        assertPassed(probed(namespaceAware, "doc.r.t == '#string? next(_)'", false, "['hello']"));
        assertPassed(probed(namespaceAware, "doc.r.t != '#string? next(_)'", true, "['hello']"));
        assertPassed(probed(namespaceAware, "doc.r.t == '#object? yes(_)'", true, "[" + text + "]"));
        assertPassed(probed(namespaceAware, "doc.r.a == '#object? next(_)'", false, "[{ _: { k: '1' }, '@': { 'xmlns:p': 'urn:p' } }]"));
        assertPassed(probed(namespaceAware, "doc.r.m.q == '#number? yes(_)'", true, "['7']"));
        assertPassed(probed(namespaceAware, "doc.r.m == { q: '#number? next(_)' }", false, "['7']"));
        assertPassed(probed(namespaceAware, "doc.r.t == '#number? yes(_)'", false, "[]"));
        // an XPath that found nothing is not present and null: script runs for the one its spelling hands it
        assertPassed(probed(namespaceAware, "doc /r/zz == '#? next(_)'", false, "['#notpresent']"));
        assertPassed(probed(namespaceAware, "doc /r/zz != '#? next(_)'", true, "['#notpresent']"));
        assertPassed(probed(namespaceAware, "doc /r/zz == '#(next(_))'", false, "['#notpresent']"));
        assertPassed(probed(namespaceAware, "doc /r/zz == '##string? next(_)'", false, "['#notpresent']"));
        for (String missing : List.of("$doc/r/zz", "$doc /r/zz", "get doc /r/zz", "$doc/r/m/zz")) {
            assertPassed(probed(namespaceAware, missing + " == '#? next(_)'", false, "[null]"));
            assertPassed(probed(namespaceAware, missing + " != '#? next(_)'", true, "[null]"));
            assertPassed(probed(namespaceAware, missing + " == '#(next(_))'", false, "[null]"));
            assertPassed(probed(namespaceAware, missing + " == '#? yes(_) && _ == null'", true, "[null]"));
            assertPassed(probed(namespaceAware, missing + " == '##string? next(_)'", true, "[]"));
        }
        // each element once for each marker it is tried against, which is as often as for JSON
        String one = "{ _: '1', '@': { 'xmlns:p': 'urn:p' } }";
        String two = "{ _: '2', '@': { 'xmlns:p': 'urn:p' } }";
        assertPassed(probed(namespaceAware, "each doc.r.i == '#? next(_)'", false, "[" + one + ", " + two + "]"));
        assertPassed(probed(namespaceAware, "each doc.r.i == '#string? yes(_)'", true, "['1', '2']"));
        assertPassed(probed(namespaceAware, "each doc.r.i != '#string? next(_)'", false, "['1', '2']"));
        assertPassed(probed(namespaceAware, "doc.r.i == '#[] #string? yes(_)'", true, "['1', '2']"));
        assertPassed(probed(namespaceAware, "doc.r.i == ['#string? yes(_)', '#string? yes(_)']", true, "['1', '2']"));
        assertPassed(probed(namespaceAware, "doc.r.i contains '#string? yes(_)'", true, "['1']"));
        assertPassed(probed(namespaceAware, "doc.r.i contains any ['#number? next(_)', '#number? next(_)']", true, "['1', '2']"));
        assertPassed(probed(namespaceAware, "doc.r.i contains only ['#number? yes(_)', '#number? yes(_)']", true, "['1', '1', '2']"));
        // XML that is no pair has one reading, as has what is not XML
        assertPassed(probed(namespaceAware, "doc.r.c == '#? next(_)'", false, "['5']"));
        assertPassed(probed(namespaceAware, "doc.r.c != '#? next(_)'", true, "['5']"));
        assertPassed(probed(namespaceAware, "doc.r.zz == '#? next(_)'", false, "['#notpresent']"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failureShowsJsonWrittenAsAPairAsTheText(boolean namespaceAware) {
        assertFailedWith(run(namespaceAware, """
                * def doc = <r><m>a</m></r>
                * def expected = { r: { m: { _: 'b' } } }
                * match doc == '#(expected)'
                """), "expected: <m>b</m>");
    }

}
