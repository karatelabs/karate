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
package io.karatelabs.match;

import io.karatelabs.common.Xml;
import io.karatelabs.js.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.karatelabs.match.Match.Type.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * An XML actual value against a JSON-shaped expected one, and what a match knows about XML text:
 * it compares by value against a number or boolean, and an {@code xsi:nil} element is null.
 */
class XmlMatchTest {

    // one message as a JAX-WS stack sends it ...
    static final String PREFIXED = """
            <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Body>\
            <ns2:getCustomersResponse xmlns:ns2="urn:customer" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">\
            <return><name>Smith</name><numOrders>3</numOrders><active>true</active><closed xsi:nil="true"/><note/></return>\
            <return><name>Smith</name><numOrders>12.50</numOrders><active>false</active><closed>2020</closed><note>vip</note></return>\
            </ns2:getCustomersResponse></soap:Body></soap:Envelope>""";

    // ... and as a WCF stack sends it: other prefixes, a default namespace, another prefix for xsi
    static final String DEFAULTED = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>\
            <getCustomersResponse xmlns="urn:customer" xmlns:i="http://www.w3.org/2001/XMLSchema-instance">\
            <return><name>Smith</name><numOrders>3</numOrders><active>true</active><closed i:nil="true"/><note/></return>\
            <return><name>Smith</name><numOrders>12.50</numOrders><active>false</active><closed>2020</closed><note>vip</note></return>\
            </getCustomersResponse></s:Body></s:Envelope>""";

    private String message;

    private void passes(Object actual, Match.Type type, Object expected) {
        Result result = Match.evaluate(actual, null, null).is(type, expected);
        assertTrue(result.pass, result.message);
    }

    private void fails(Object actual, Match.Type type, Object expected) {
        Result result = Match.evaluate(actual, null, null).is(type, expected);
        assertFalse(result.pass, "expected a failure: " + expected);
        message = result.message;
    }

    private static List<Object> items(Document doc, String path) {
        NodeList nodes = Xml.getNodeListByPath(doc, path);
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            list.add(Xml.toNewDocument(nodes.item(i)));
        }
        return list;
    }

    private static List<Document> bothMessages(boolean namespaceAware) {
        return List.of(Xml.toXmlDoc(PREFIXED, namespaceAware), Xml.toXmlDoc(DEFAULTED, namespaceAware));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void xmlEqualsJsonByLocalName(boolean namespaceAware) {
        for (Document doc : bothMessages(namespaceAware)) {
            passes(doc, EQUALS, """
                    { Envelope: { Body: { getCustomersResponse: { return: [
                      { name: 'Smith', numOrders: 3, active: true, closed: null, note: null },
                      { name: 'Smith', numOrders: 12.5, active: false, closed: 2020, note: 'vip' }
                    ] } } } }""");
            passes(doc, EQUALS, "{ Envelope: { Body: { getCustomersResponse: { return: '#[2]' } } } }");
            passes(doc, CONTAINS, "{ Envelope: '#object' }");
            passes(doc, CONTAINS_DEEP, "{ Envelope: { Body: { getCustomersResponse: { return: [{ note: 'vip' }] } } } }");
            fails(doc, EQUALS, "{ Envelope: { Body: { getCustomersResponse: { return: '#[3]' } } } }");
            fails(doc, CONTAINS_DEEP, "{ Envelope: { Body: { getCustomersResponse: { return: [{ note: 'gold' }] } } } }");
            passes(doc, NOT_EQUALS, "{ Envelope: { Body: 'x' } }");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rootElementNameIsOptional(boolean namespaceAware) {
        for (Document doc : bothMessages(namespaceAware)) {
            passes(doc, EQUALS, "{ Body: { getCustomersResponse: { return: '#[2]' } } }");
            passes(doc, CONTAINS, "{ Body: '#object' }");
            List<Object> items = items(doc, "//*[local-name()='return']");
            assertEquals(2, items.size());
            passes(items, EACH_CONTAINS, "{ name: 'Smith' }");
            passes(items, EACH_CONTAINS, "{ return: '#object' }");
            passes(items, EACH_EQUALS, "{ name: 'Smith', numOrders: '#number', active: '#boolean', closed: '##number', note: '##string' }");
            passes(items, EACH_CONTAINS_DEEP, "{ name: '#string' }");
            passes(items.get(1), EQUALS, "{ return: { name: 'Smith', numOrders: 12.5, active: false, closed: 2020, note: 'vip' } }");
            passes(items, CONTAINS, "{ name: 'Smith', numOrders: 3, active: true, closed: '#null', note: '#null' }");
            fails(items, EACH_CONTAINS, "{ name: 'Jones' }");
            assertTrue(message.contains("$[0].name | not equal (STRING:STRING)"), message);
        }
    }

    @Test
    void rootElementNameAsAKeyIsTheRootElement() {
        // a child named as the root does not make the wrapped spelling ambiguous: it wins
        String xml = "<item><item>inner</item><b>1</b></item>";
        passes(xml, EQUALS, "{ item: { item: 'inner', b: 1 } }");
        fails(xml, EQUALS, "{ item: 'inner', b: 1 }");
        passes(xml, CONTAINS, "{ b: 1 }");
    }

    @ParameterizedTest
    @CsvSource({"3,3", "3.0,3", "3.00,3", "1.25E7,12500000", "-0.5,-0.5", "+7,7", "' 3 ',3", "12.50,12.5", "9007199254740993,9007199254740993"})
    void textComparesByValueAgainstANumber(String text, String number) {
        String xml = "<a><n>" + text + "</n></a>";
        passes(xml, EQUALS, "{ a: { n: " + number + " } }");
        passes(xml, EQUALS, "{ a: { n: '#number' } }");
        passes(xml, EQUALS, "{ a: { n: '#string' } }");
        fails(xml, NOT_EQUALS, "{ a: { n: " + number + " } }");
        fails(xml, EQUALS, "{ a: { n: 99 } }");
        passes(Xml.toXmlDoc(xml, true), EQUALS, "{ a: { n: " + number + " } }");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "", "NaN", "INF", "0x10", "1,000", "3 4", "1d", "true"})
    void textThatSpellsNoNumberIsNotOne(String text) {
        String xml = "<a><n>" + text + "</n><m>1</m></a>";
        fails(xml, EQUALS, "{ a: { n: 3, m: 1 } }");
        fails(xml, EQUALS, "{ a: { n: '#number', m: 1 } }");
        passes(xml, NOT_EQUALS, "{ a: { n: 3, m: 1 } }");
    }

    @Test
    void textComparesByValueAgainstABoolean() {
        passes("<a><b>true</b><c>false</c></a>", EQUALS, "{ a: { b: true, c: false } }");
        passes("<a><b>true</b><c>false</c></a>", EQUALS, "{ a: { b: '#boolean', c: '#boolean' } }");
        fails("<a><b>true</b></a>", EQUALS, "{ a: { b: false } }");
        // xs:boolean also spells true and false as 1 and 0: a boolean expected says which it is ...
        passes("<a><b>1</b><c>0</c></a>", EQUALS, "{ a: { b: true, c: false } }");
        fails("<a><b>1</b></a>", EQUALS, "{ a: { b: false } }");
        // ... where #boolean alone cannot tell them from numbers
        fails("<a><b>1</b></a>", EQUALS, "{ a: { b: '#boolean' } }");
        passes("<a><b>1</b></a>", EQUALS, "{ a: { b: '#number' } }");
        for (String text : List.of("TRUE", "True", "yes", "2", "")) {
            fails("<a><b>" + text + "</b><m>1</m></a>", EQUALS, "{ a: { b: true, m: 1 } }");
        }
    }

    @Test
    void textAgainstAStringIsStillTheText() {
        passes("<a><n>0</n></a>", EQUALS, "{ a: { n: '0' } }");
        fails("<a><n>0</n></a>", EQUALS, "{ a: { n: '0.0' } }");
        fails("<a><n>3.0</n></a>", EQUALS, "<a><n>3</n></a>");
        passes("<a><n>3.0</n></a>", EQUALS, "<a><n>#number</n></a>");
        passes("<a><b>true</b></a>", EQUALS, "<a><b>#boolean</b></a>");
        fails("<a><b>true</b></a>", EQUALS, "<a><b>#number</b></a>");
    }

    @Test
    void jsonIsStillComparedByType() {
        fails("{ a: '3' }", EQUALS, "{ a: 3 }");
        fails("{ a: 'true' }", EQUALS, "{ a: true }");
        fails("{ a: '3' }", EQUALS, "{ a: '#number' }");
        fails("{ a: '' }", EQUALS, "{ a: '#null' }");
        // and so is what Xml.toObject hands to any other caller
        Object converted = Xml.toObject(Xml.toXmlDoc("<a><n>3</n></a>"));
        assertEquals(Map.of("a", Map.of("n", "3")), converted);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nilElementIsNull(boolean namespaceAware) {
        for (Document doc : bothMessages(namespaceAware)) {
            Object first = items(doc, "//*[local-name()='return']").get(0);
            passes(first, CONTAINS, "{ closed: '#null' }");
            passes(first, CONTAINS, "{ closed: null }");
            passes(first, CONTAINS, "{ closed: '##number' }");
            passes(first, CONTAINS, "{ closed: '#present' }");
            passes(first, CONTAINS, "{ closed: '#ignore' }");
            fails(first, CONTAINS, "{ closed: '#notnull' }");
            assertTrue(message.contains("actual is xsi:nil"), message);
            fails(first, CONTAINS, "{ closed: '#notpresent' }");
            fails(first, CONTAINS, "{ closed: 2020 }");
            fails(first, CONTAINS, "{ closed: '#number' }");
            // an absent element is not present, which is not null
            passes(first, CONTAINS, "{ gone: '#notpresent' }");
            fails(first, CONTAINS, "{ gone: '#null' }");
            // an empty element that is not nil reads null as it always has
            passes(first, CONTAINS, "{ note: '#null' }");
            passes(first, CONTAINS, "{ note: null }");
            fails(first, CONTAINS, "{ note: '#notnull' }");
        }
    }

    @Test
    void nilElementInAnXmlMatch() {
        String xsi = "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"";
        String actual = "<a " + xsi + "><b xsi:nil=\"true\"/><c xsi:nil=\"1\"/><d xsi:nil=\"false\">x</d></a>";
        passes(actual, EQUALS, "<a " + xsi + "><b>#null</b><c>#null</c><d>#notnull</d></a>");
        passes(actual, EQUALS, "<a " + xsi + "><b>##string</b><c>#present</c><d>#ignore</d></a>");
        fails(actual, EQUALS, "<a " + xsi + "><b>#notnull</b><c>#null</c><d>#ignore</d></a>");
        // the attribute spelling it has always matched
        passes(actual, EQUALS, "<a " + xsi + "><b xsi:nil=\"true\"/><c xsi:nil=\"1\"/><d xsi:nil=\"false\">x</d></a>");
        passes(Xml.toXmlDoc(actual, true), EQUALS, "<a " + xsi + "><b>#null</b><c>#null</c><d>#notnull</d></a>");
        fails(Xml.toXmlDoc(actual, true), EQUALS, "<a " + xsi + "><b>#notnull</b><c>#null</c><d>#ignore</d></a>");
        // another namespace's nil is an ordinary attribute
        fails("<a xmlns:o=\"urn:o\"><b o:nil=\"true\"/></a>", EQUALS, "<a xmlns:o=\"urn:o\"><b>#null</b></a>");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void attributesAndTextHaveOneSpelling(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("<order id=\"7\" xml:lang=\"en\"><total currency=\"EUR\">12.50</total><line n=\"1\"/><plain>p</plain></order>", namespaceAware);
        passes(doc, EQUALS, """
                { order: { _: { total: { _: 12.5, '@': { currency: 'EUR' } }, line: { _: null, '@': { n: 1 } }, plain: 'p' },
                  '@': { id: 7, 'xml:lang': 'en' } } }""");
        passes(doc, CONTAINS_DEEP, "{ order: { '@': { id: '#number', lang: 'en' } } }");
        passes(doc, CONTAINS_DEEP, "{ order: { _: { total: { _: '#number' } } } }");
        // an attribute is part of the element: its children alone do not equal it
        fails(doc, EQUALS, "{ order: { total: 12.5, line: null, plain: 'p' } }");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void namespaceDeclarationIsNoAttribute(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("<a:order xmlns:a=\"urn:a\" id=\"7\"><a:total xmlns:c=\"urn:c\">5</a:total></a:order>", namespaceAware);
        passes(doc, EQUALS, "{ order: { _: { total: 5 }, '@': { id: 7 } } }");
        // the spelling the converted map has, declarations and prefixes included
        passes(doc, EQUALS, "{ 'a:order': { _: { 'a:total': { _: '5', '@': { 'xmlns:c': 'urn:c' } } }, '@': { 'xmlns:a': 'urn:a', id: '7' } } }");
        assertEquals(Xml.toObject(doc), Value.parseIfJsonOrXmlString(
                "{ 'a:order': { _: { 'a:total': { _: '5', '@': { 'xmlns:c': 'urn:c' } } }, '@': { 'xmlns:a': 'urn:a', id: '7' } } }"));
        fails(doc, EQUALS, "{ order: { _: { total: 5 }, '@': { id: 7, 'xmlns:a': 'urn:other' } } }");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void localNameSharedAcrossNamespacesNeedsItsPrefix(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("<r xmlns:a=\"urn:a\" xmlns:b=\"urn:b\"><a:id>1</a:id><b:id>2</b:id></r>", namespaceAware);
        passes(doc, EQUALS, "{ r: { 'a:id': 1, 'b:id': 2 } }");
        fails(doc, CONTAINS_DEEP, "{ r: { id: 1 } }");
        assertTrue(message.contains("actual does not contain key - 'id'"), message);
        fails(doc, CONTAINS_DEEP, "{ r: { id: '#present' } }");
    }

    @Test
    void mixedTextIsNotPartOfTheObject() {
        passes("<a>before<b>1</b>after</a>", EQUALS, "{ a: { b: 1 } }");
        passes("<a><![CDATA[3]]></a>", EQUALS, "{ a: 3 }");
        passes("<a>  <b>1</b>\n</a>", EQUALS, "{ b: 1 }");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liftedItemContainsAFragment(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc(PREFIXED, namespaceAware);
        List<Object> items = items(doc, "//return");
        passes(items, EACH_CONTAINS_DEEP, "<return><name>Smith</name></return>");
        passes(items.get(1), CONTAINS_DEEP, "<return><note>vip</note></return>");
        passes(items.get(1), EQUALS, "<return><name>Smith</name><numOrders>12.50</numOrders><active>false</active><closed>2020</closed><note>vip</note></return>");
    }

    @Test
    void prefixBlindContainsIgnoresADeclarationTheOtherSideLacks() {
        String actual = "<a:r xmlns:a=\"urn:a\" xmlns:b=\"urn:b\"><a:x>1</a:x></a:r>";
        passes(actual, CONTAINS, "<a:r xmlns:a=\"urn:a\" xmlns:b=\"urn:b\"><a:x>1</a:x></a:r>");
        passes(actual, CONTAINS, "<a:r xmlns:a=\"urn:a\"><a:x>1</a:x></a:r>");
        passes(actual, CONTAINS, "<a:r><a:x>1</a:x></a:r>");
        passes(actual, CONTAINS, "<a:r xmlns:a=\"urn:a\" xmlns:c=\"urn:c\"><a:x>1</a:x></a:r>");
        // a prefix is part of the name: leaving one out is for a JSON expected value
        fails(actual, CONTAINS, "<r><x>1</x></r>");
        fails(actual, CONTAINS_DEEP, "<r><x>1</x></r>");
        fails("<p:r xmlns:p=\"urn:a\"><p:x>1</p:x></p:r>", CONTAINS, "<r xmlns=\"urn:b\"><x>1</x></r>");
        fails("<p:r xmlns:p=\"urn:a\"><p:x>1</p:x></p:r>", CONTAINS_DEEP, "<r xmlns=\"urn:b\"><x>1</x></r>");
        passes("<p:r xmlns:p=\"urn:a\"><p:x>1</p:x></p:r>", NOT_CONTAINS, "<r xmlns=\"urn:b\"><x>1</x></r>");
        // one both sides declare still has to agree
        fails(actual, CONTAINS, "<a:r xmlns:a=\"urn:other\"><a:x>1</a:x></a:r>");
        // an expected value stays XML once the declaration only it writes is set aside
        String attribute = "<r xmlns:p=\"urn:p\" p:id=\"7\"/>";
        passes(attribute, CONTAINS, "<r xmlns:p=\"urn:p\" xmlns:q=\"urn:q\" p:id=\"7\"/>");
        fails(attribute, CONTAINS, "<r xmlns:p=\"urn:p\" xmlns:q=\"urn:q\" id=\"7\"/>");
        fails(attribute, EQUALS, "<r xmlns:q=\"urn:q\" id=\"7\"/>");
        passes(attribute, NOT_CONTAINS, "<r xmlns:p=\"urn:p\" xmlns:q=\"urn:q\" id=\"7\"/>");
        String child = "<r xmlns:p=\"urn:p\"><m><p:x>1</p:x></m></r>";
        passes(child, CONTAINS_DEEP, "<r xmlns:q=\"urn:q\"><m xmlns:z=\"urn:z\"><p:x>1</p:x></m></r>");
        fails(child, CONTAINS_DEEP, "<r xmlns:q=\"urn:q\"><m xmlns:z=\"urn:z\"><x>1</x></m></r>");
        fails(child, CONTAINS, "<r xmlns:q=\"urn:q\"><m><x>1</x></m></r>");
        // the same names in JSON may leave the prefix out
        passes(attribute, CONTAINS, "{ '@': { id: 7 } }");
        passes(child, CONTAINS_DEEP, "{ m: { x: 1 } }");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingXPathIsNullAndNotPresent(boolean asNotPresent) {
        Engine engine = new Engine();
        XmlActual xml = new XmlActual();
        xml.missing(asNotPresent);
        assertTrue(xml.isRead());
        // a marker's script is handed the one reading that was asked for, once
        engine.eval("var seen = []; function see(v) { seen.push(v); return seen.length == 2 }");
        assertFalse(Match.execute(engine, null, "$", EQUALS, "#notpresent", "#? see(_)", false, xml).pass);
        assertTrue(Match.execute(engine, null, "$", NOT_EQUALS, "#notpresent", "#? !see(_)", false, xml).pass);
        assertEquals(asNotPresent ? "#notpresent,#notpresent" : "null,null", engine.eval("seen.map(v => '' + v).join()"));
        for (Object expected : List.of("#null", "#notpresent", "##string", "#ignore")) {
            assertTrue(Match.execute(engine, null, "$", EQUALS, "#notpresent", expected, false, xml).pass, expected.toString());
            assertFalse(Match.execute(engine, null, "$", NOT_EQUALS, "#notpresent", expected, false, xml).pass, expected.toString());
        }
        assertTrue(Match.execute(engine, null, "$", EQUALS, "#notpresent", null, false, xml).pass);
        assertFalse(Match.execute(engine, null, "$", NOT_EQUALS, "#notpresent", null, false, xml).pass);
        for (Object expected : List.of("#present", "#notnull", "#string", 1, "")) {
            assertFalse(Match.execute(engine, null, "$", EQUALS, "#notpresent", expected, false, xml).pass, expected.toString());
            assertTrue(Match.execute(engine, null, "$", NOT_EQUALS, "#notpresent", expected, false, xml).pass, expected.toString());
        }
        assertEquals("""
                match failed: EQUALS
                  $ | data types don't match (NULL:NUMBER)
                  actual: null
                  expected: 1
                """, Match.execute(engine, null, "$", EQUALS, "#notpresent", 1, false, xml).message);
        // a path that is not there, where no XPath was read, is as it is for JSON
        XmlActual read = new XmlActual();
        read.read();
        assertFalse(Match.execute(engine, null, "$", EQUALS, "#notpresent", null, false, read).pass);
        assertFalse(Match.execute(engine, null, "$", NOT_EQUALS, "#notpresent", 1, false, read).pass);
    }

    @Test
    void wideElementAlignsItsNamesOnce() {
        int width = 40_000;
        StringBuilder xml = new StringBuilder("<r xmlns:p=\"urn:p\">");
        Map<String, Object> expected = new java.util.LinkedHashMap<>();
        for (int i = 0; i < width; i++) {
            xml.append("<p:k").append(i).append(">v</p:k").append(i).append('>');
            expected.put("k" + i, "v");
        }
        Document doc = Xml.toXmlDoc(xml.append("</r>").toString());
        long start = System.nanoTime();
        passes(doc, EQUALS, expected);
        expected.put("k0", "other");
        fails(doc, EQUALS, expected);
        assertTrue(System.nanoTime() - start < 5_000_000_000L, "every name scanned the element");
    }

    @Test
    void xmlFailureShowsTheElementAtThePath() {
        fails("<root><cat id=\"7\"><name>Billie</name><n>3</n></cat><customerId>3</customerId></root>", CONTAINS_DEEP,
                "<root><customerId>3</customerId><cat id=\"7\"><n>4</n></cat></root>");
        assertEquals("""
                match failed: CONTAINS_DEEP
                  / | actual does not contain expected | all key-values did not match, expected has un-matched keys - [root] (XML:XML)
                  actual: <root><cat id="7"><name>Billie</name><n>3</n></cat><customerId>3</customerId></root>
                  expected: <root><customerId>3</customerId><cat id="7"><n>4</n></cat></root>

                    /root | actual does not contain expected | all key-values did not match, expected has un-matched keys - [cat] (MAP:MAP)
                    actual: <root><cat id="7"><name>Billie</name><n>3</n></cat><customerId>3</customerId></root>
                    expected: <root><customerId>3</customerId><cat id="7"><n>4</n></cat></root>

                      /root/cat | actual does not contain expected | all key-values did not match, expected has un-matched keys - [n] (MAP:MAP)
                      actual: <cat><name>Billie</name><n>3</n></cat>
                      expected: <cat><n>4</n></cat>

                        /root/cat/n | not equal (STRING:STRING)
                        actual: 3
                        expected: 4
                """, message);
    }

    @Test
    void jsonFailureIsWrittenAsTheExpectedSideIs() {
        fails(PREFIXED, EQUALS, "{ Envelope: { Body: { getCustomersResponse: { return: '#[3]' } } } }");
        assertTrue(message.startsWith("match failed: EQUALS\n  $ | not equal | match failed for name: 'Envelope' (XML:MAP)\n  actual: <soap:Envelope"), message);
        assertTrue(message.contains("$.Envelope.Body.getCustomersResponse.return | actual array length is 2 (LIST:STRING)"), message);
    }

    @Test
    void pathResultIsXmlOnlyWhenTheMatchIsToldSo() {
        Engine engine = new Engine();
        XmlActual xml = new XmlActual();
        xml.read();
        String nil = xml.nil("");
        List<Object> texts = List.of("3", nil, "");
        assertFalse(Match.execute(engine, EQUALS, texts, List.of(3, "#null", "#notnull")).pass);
        Result told = Match.execute(engine, null, "$", EQUALS, texts, List.of(3, "#null", "#notnull"), false, xml);
        assertTrue(told.pass, told.message);
        // the text of a nil element is still the text it was
        told = Match.execute(engine, null, "$", EQUALS, texts, List.of("3", "", ""), false, xml);
        assertTrue(told.pass, told.message);
        told = Match.execute(engine, null, "$", EQUALS, nil, "#notnull", false, xml);
        assertEquals("""
                match failed: EQUALS
                  $ | actual is xsi:nil (STRING:STRING)
                  actual: ''
                  expected: '#notnull'
                """, told.message);
        assertFalse(Match.execute(engine, null, "$", EQUALS, "", null, false, xml).pass);
        assertTrue(Match.execute(engine, null, "$", EQUALS, nil, null, false, xml).pass);
        assertFalse(Match.execute(engine, null, "$", NOT_EQUALS, nil, null, false, xml).pass);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void containsReadsThroughToTheChildrenOfAnElementWithAttributes(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("<r id=\"7\"><x>1</x><y>2</y></r>", namespaceAware);
        passes(doc, CONTAINS, "{ x: 1 }");
        fails(doc, NOT_CONTAINS, "{ x: 1 }");
        passes(doc, CONTAINS_ANY, "{ x: 1, z: 9 }");
        passes(doc, CONTAINS_DEEP, "{ r: { x: 1 } }");
        fails(doc, CONTAINS, "{ x: 2 }");
        passes(doc, NOT_CONTAINS, "{ x: 2 }");
        passes(doc, CONTAINS, "{ '@': { id: 7 } }");
        passes(doc, CONTAINS, "{ r: { _: { x: 1, y: 2 }, '@': { id: 7 } } }");
        // equal it is only as the pair
        fails(doc, EQUALS, "{ x: 1, y: 2 }");
        fails(doc, CONTAINS_ONLY, "{ x: 1, y: 2 }");
        fails(doc, CONTAINS, "{ r: { x: 1, y: 2 } }");
        passes(doc, EQUALS, "{ _: { x: 1, y: 2 }, '@': { id: 7 } }");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void negationIsOfTheMatchThatHolds(boolean namespaceAware) {
        // an element that only declares a namespace is its text, and the pair it converts to
        Document doc = Xml.toXmlDoc("<a><r xmlns:p=\"urn:p\">value</r><n xmlns:p=\"urn:p\">3</n></a>", namespaceAware);
        for (String marker : List.of("#string", "#object", "#present", "#notnull")) {
            passes(doc, CONTAINS, "{ r: '" + marker + "' }");
            fails(doc, NOT_CONTAINS, "{ r: '" + marker + "' }");
            fails(doc, NOT_EQUALS, "{ r: '" + marker + "', n: '#number' }");
        }
        passes(doc, NOT_CONTAINS, "{ r: '#number' }");
        passes(doc, NOT_EQUALS, "{ r: '#string', n: '#boolean' }");
        Document plain = Xml.toXmlDoc("<r><x>1</x></r>", namespaceAware);
        passes(plain, CONTAINS, "{}");
        fails(plain, NOT_CONTAINS, "{}");
        passes(plain, NOT_EQUALS, "{}");
        // JSON keeps the reading it had
        passes("{ x: 1 }", CONTAINS, "{}");
        passes("{ x: 1 }", NOT_CONTAINS, "{}");
    }

    @Test
    void nilSurvivesAListTooLargeForMemory() {
        Engine engine = new Engine();
        XmlActual xml = new XmlActual();
        xml.read();
        List<Object> texts = new ArrayList<>();
        for (int i = 0; i < 300_000; i++) {
            texts.add(xml.nil(""));
        }
        assertTrue(DiskBackedList.estimateCollectionSize(texts) > Value.MEMORY_THRESHOLD);
        assertFalse(Match.execute(engine, null, "$", EACH_EQUALS, texts, "#notnull", false, xml).pass);
        assertTrue(Match.execute(engine, null, "$", EACH_EQUALS, texts, "#null", false, xml).pass);
    }

    @Test
    void nilSurvivesARepeatedElementTooLargeForMemory() {
        StringBuilder sb = new StringBuilder("<r xmlns:i=\"http://www.w3.org/2001/XMLSchema-instance\">");
        for (int i = 0; i < 60_000; i++) {
            sb.append("<n i:nil=\"true\"/>");
        }
        Document doc = Xml.toXmlDoc(sb.append("</r>").toString());
        Object list = ((Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) Xml.toObject(doc)).get("r")).get("_")).get("n");
        assertTrue(DiskBackedList.estimateCollectionSize((List<?>) list) > Value.MEMORY_THRESHOLD);
        passes(doc, EQUALS, "{ n: '#[60000] #null' }");
        fails(doc, EQUALS, "{ n: '#[60000] #notnull' }");
    }

    @Test
    void failurePathNamesAnElementCalledUnderscore() {
        fails("<r><_>a</_></r>", CONTAINS, "<r><_>b</_></r>");
        assertTrue(message.contains("/r/_ | not equal (STRING:STRING)"), message);
        fails(Xml.toXmlDoc("<r><_>a</_></r>", true), CONTAINS, "<r><_>b</_></r>");
        assertTrue(message.contains("/r/_ | not equal (STRING:STRING)"), message);
    }

    @Test
    void failureShowsAnElementCalledUnderscore() {
        fails("<r><m><a>1</a></m></r>", EQUALS, "<r><m><_>2</_></m></r>");
        assertTrue(message.contains("expected: <r><m><_>2</_></m></r>\n"), message);
        assertTrue(message.contains("actual: <m><a>1</a></m>\n"), message);
        assertTrue(message.contains("expected: <m><_>2</_></m>\n"), message);
        fails("<r><m id=\"1\"><_>1</_><b>3</b></m></r>", EQUALS, "<r><m id=\"1\"><_>2</_><b>3</b></m></r>");
        assertTrue(message.contains("actual: <r><m id=\"1\"><_>1</_><b>3</b></m></r>\n"), message);
        assertTrue(message.contains("expected: <r><m id=\"1\"><_>2</_><b>3</b></m></r>\n"), message);
        fails(Xml.toXmlDoc("<r xmlns=\"urn:a\"><m><_>1</_></m></r>", true), EQUALS, "<r xmlns=\"urn:a\"><m><_>2</_></m></r>");
        assertTrue(message.contains("<m><_>1</_></m>") && message.contains("<m><_>2</_></m>"), message);
    }

    @Test
    void failureIsShownAtAnElementWithAChildCalledUnderscore() {
        fails("<r><q><_>a</_><x>b</x></q></r>", EQUALS, "<r><q><_>a</_><x>c</x></q></r>");
        assertTrue(message.contains("/r/q | not equal | match failed for name: 'x'"), message);
        assertTrue(message.contains("actual: <q><_>a</_><x>b</x></q>\n"), message);
        assertTrue(message.contains("expected: <q><_>a</_><x>c</x></q>\n"), message);
        fails("<r><q><_>a</_></q></r>", EQUALS, "<r><q><_>b</_></q></r>");
        assertTrue(message.contains("/r/q | not equal | match failed for name: '_'"), message);
        assertTrue(message.contains("/r/q/_ | not equal"), message);
        fails(Xml.toXmlDoc("<r xmlns=\"urn:a\"><q><_>a</_></q></r>", true), EQUALS, "<r xmlns=\"urn:a\"><q><_>b</_></q></r>");
        assertTrue(message.contains("/{urn:a}r/{urn:a}q | not equal | match failed for name: '{urn:a}_'"), message);
        // the pair of an element with attributes is still passed over for what is beneath it
        fails("<r><q id=\"1\">a</q></r>", EQUALS, "<r><q id=\"1\">b</q></r>");
        assertFalse(message.contains("match failed for name: '_'"), message);
        assertTrue(message.contains("/r/q | not equal (STRING:STRING)"), message);
    }

}
