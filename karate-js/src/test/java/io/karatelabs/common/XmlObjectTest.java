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
package io.karatelabs.common;

import io.karatelabs.js.Engine;
import io.karatelabs.js.ExternalBridge;
import io.karatelabs.js.XmlRead;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link Xml#toObject} as a JSON-style reader meets it: the map is what it always was, and a
 * name without its prefix finds the element through JS property access.
 */
class XmlObjectTest {

    static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";

    // one message as a JAX-WS stack sends it ...
    static final String PREFIXED = """
            <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Body>\
            <ns2:getCustomersResponse xmlns:ns2="urn:customer" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">\
            <return id="c1"><name>Smith</name><closed xsi:nil="true"/></return>\
            <return id="c2"><name>Jones</name><closed>2020</closed></return>\
            </ns2:getCustomersResponse></soap:Body></soap:Envelope>""";

    // ... and as a WCF stack sends it: other prefixes, a default namespace, another prefix for xsi
    static final String DEFAULTED = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>\
            <getCustomersResponse xmlns="urn:customer" xmlns:i="http://www.w3.org/2001/XMLSchema-instance">\
            <return id="c1"><name>Smith</name><closed i:nil="true"/></return>\
            <return id="c2"><name>Jones</name><closed>2020</closed></return>\
            </getCustomersResponse></s:Body></s:Envelope>""";

    private static Object js(Document doc, String expression) {
        Engine engine = new Engine();
        engine.put("x", doc);
        return engine.eval(expression);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void toObjectIsTheMapItWas(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("<a:root xmlns:a=\"urn:a\"><a:item id=\"1\">x</a:item><b>y</b><b/></a:root>", namespaceAware);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("_", "x");
        item.put("@", Map.of("id", "1"));
        Map<String, Object> children = new LinkedHashMap<>();
        children.put("a:item", item);
        children.put("b", java.util.Arrays.asList("y", null));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("_", children);
        root.put("@", Map.of("xmlns:a", "urn:a"));
        Map<String, Object> expected = Map.of("a:root", root);
        Object actual = Xml.toObject(doc);
        assertEquals(expected, actual);
        assertEquals(actual, expected);
        assertEquals(List.of("a:root"), List.copyOf(map(actual).keySet()));
        assertEquals(List.of("a:item", "b"), List.copyOf(map(map(map(actual).get("a:root")).get("_")).keySet()));
        // and it goes back to the same XML
        assertEquals(Xml.toString(doc), Xml.toString(Xml.fromMap(map(actual))));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void jsReadsByLocalName(boolean namespaceAware) {
        for (String xml : List.of(PREFIXED, DEFAULTED)) {
            Document doc = Xml.toXmlDoc(xml, namespaceAware);
            assertEquals("Smith", js(doc, "x.Envelope.Body.getCustomersResponse.return[0].name"));
            assertEquals("Jones", js(doc, "x['Envelope']['Body']['getCustomersResponse']['return'][1]['name']"));
            assertEquals("c2", js(doc, "x.Envelope.Body.getCustomersResponse.return[1]['@'].id"));
            assertEquals("2020", js(doc, "x.Envelope.Body.getCustomersResponse.return[1].closed"));
            assertEquals(2, js(doc, "x.Envelope.Body.getCustomersResponse.return.length"));
            assertEquals("true", js(doc, "x.Envelope.Body.getCustomersResponse.return[0].closed['@'].nil"));
            assertNull(js(doc, "x.Envelope.Body.getCustomersResponse.return[0].closed._"));
            assertNull(js(doc, "x.Envelope.Body.nope"));
            assertNull(js(doc, "x.Body"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void prefixedSpellingsReadWhatTheyDid(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc(PREFIXED, namespaceAware);
        Object envelope = map(Xml.toObject(doc)).get("soap:Envelope");
        assertEquals(envelope, js(doc, "x['soap:Envelope']"));
        assertEquals(List.of("_", "@"), List.copyOf(map(js(doc, "x['soap:Envelope']")).keySet()));
        assertEquals(Map.of("xmlns:soap", "http://schemas.xmlsoap.org/soap/envelope/"), js(doc, "x['soap:Envelope']['@']"));
        assertEquals("Smith", js(doc, "x['soap:Envelope']._['soap:Body']['ns2:getCustomersResponse']._.return[0]._.name"));
        assertEquals("c1", js(doc, "x['soap:Envelope']._['soap:Body']['ns2:getCustomersResponse']._.return[0]['@'].id"));
        // a value read by local name is the one its prefixed spelling reads
        assertEquals(js(doc, "x['soap:Envelope']._['soap:Body']"), js(doc, "x.Envelope.Body"));
    }

    @Test
    void localNameNeverShowsAnElementTwice() {
        Document doc = Xml.toXmlDoc(PREFIXED);
        assertEquals("_,@", js(doc, "Object.keys(x.Envelope).join()"));
        assertEquals("soap:Body", js(doc, "Object.keys(x.Envelope._).join()"));
        String json = (String) js(doc, "JSON.stringify(x.Envelope.Body)");
        assertEquals(1, json.split("getCustomersResponse", -1).length - 1, json);
        assertEquals(js(doc, "JSON.stringify(x['soap:Envelope']._['soap:Body'])"), json);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void localNameSharedAcrossNamespacesIsNotAliased(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("<r xmlns:a=\"urn:a\" xmlns:b=\"urn:b\"><a:id>1</a:id><b:id>2</b:id><b:only>3</b:only><id2>4</id2><a:id2>5</a:id2></r>", namespaceAware);
        assertNull(js(doc, "x.r.id"));
        assertEquals("1", js(doc, "x.r['a:id']"));
        assertEquals("2", js(doc, "x.r['b:id']"));
        assertEquals("3", js(doc, "x.r.only"));
        // a name that is a key as written is that element, as it always was
        assertEquals("4", js(doc, "x.r.id2"));
    }

    @Test
    void xmlnsDeclarationIsNoLocalName() {
        Document doc = Xml.toXmlDoc("<r xmlns:soap=\"urn:s\" soap:kind=\"k\"><soap:a>1</soap:a></r>");
        assertNull(js(doc, "x.r['@'].soap"));
        assertEquals("k", js(doc, "x.r['@'].kind"));
        assertEquals("urn:s", js(doc, "x.r['@']['xmlns:soap']"));
    }

    @Test
    void localKey() {
        List<String> names = List.of("soap:Body", "a:id", "b:id", "plain", "xmlns:x");
        assertEquals("soap:Body", Xml.localKey(names, "Body"));
        assertNull(Xml.localKey(names, "id"));
        assertNull(Xml.localKey(names, "plain"));
        assertNull(Xml.localKey(names, "x"));
        assertNull(Xml.localKey(names, "ody"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nilIsReadOffTheXsiNamespace(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("""
                <r xmlns:xsi="%s" xmlns:i="%s" xmlns:o="urn:other">\
                <a xsi:nil="true"/><b i:nil="1"/><c xsi:nil="false"/><d o:nil="true"/><e nil="true"/><f/><g>text</g>\
                </r>""".formatted(XSI, XSI), namespaceAware);
        NodeList children = doc.getDocumentElement().getChildNodes();
        boolean[] expected = {true, true, false, false, false, false, false};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], Xml.isNil(children.item(i)), children.item(i).getNodeName());
        }
        Map<String, Object> r = map(map(map(Xml.toObject(doc)).get("r")).get("_"));
        assertTrue(Xml.isNilPair(r.get("a")));
        assertTrue(Xml.isNilPair(r.get("b")));
        assertFalse(Xml.isNilPair(r.get("c")));
        assertFalse(Xml.isNilPair(r.get("d")));
        // the fact rides beside the map, not in it
        assertEquals(Map.of("xsi:nil", "true"), map(r.get("a")).get("@"));
        assertNull(map(r.get("a")).get("_"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SuppressWarnings("unchecked")
    void liftedSubtreeCarriesEveryDeclarationInScope(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc("<r xmlns:p=\"urn:p\" xmlns:unused=\"urn:u\"><item><x>1</x></item><p:item id=\"7\"/></r>", namespaceAware);
        // used or not: an element that had no attribute of its own is read as a pair once lifted, as it always was
        Document item = Xml.toNewDocument(Xml.getNodeListByPath(doc, "/r/*").item(0));
        assertEquals("<item xmlns:p=\"urn:p\" xmlns:unused=\"urn:u\"><x>1</x></item>", Xml.toString(item));
        Map<String, Object> pair = (Map<String, Object>) ((Map<String, Object>) Xml.toObject(item)).get("item");
        assertEquals(Map.of("x", "1"), pair.get("_"));
        assertEquals(Map.of("xmlns:p", "urn:p", "xmlns:unused", "urn:u"), pair.get("@"));
        Document prefixed = Xml.toNewDocument(Xml.getNodeListByPath(doc, "/r/*").item(1));
        assertEquals("<p:item xmlns:p=\"urn:p\" xmlns:unused=\"urn:u\" id=\"7\"/>", Xml.toString(prefixed));
    }

    static final String PARTS = "<r xmlns:p=\"urn:p\"><p:n>30</p:n><p:i><p:k>1</p:k></p:i><p:i><p:k>2</p:k></p:i></r>";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void jsLeavesThePrefixOutOnlyInAPathFromTheNode(boolean namespaceAware) {
        Document doc = Xml.toXmlDoc(PARTS, namespaceAware);
        for (String path : List.of("x.r.n", "x['r']['n']", "x.r['n']", "x?.r?.n", "x?.['r']?.['n']", "x.r._.n",
                "(function(node){ return node.r.n })(x)", "[x][0].r.n", "(x).r.n")) {
            assertEquals("30", js(doc, path), path);
        }
        assertEquals("2", js(doc, "x.r.i[1].k"));
        assertEquals("2", js(doc, "x['r'].i['1']['k']"));
        assertEquals("2", js(doc, "x.r.i[x.r.i.length - 1].k"));
        assertEquals("30", js(doc, "x[(x.r, 'r')].n"));
        assertEquals(List.of("1", "2"), js(doc, "x.r.i.map(item => item['p:k'])"));
        // the part a step returns is a map like any other wherever else it is held
        for (String held : List.of("var part = x.r; part.n", "var part = x.r; part._.n", "(x.r).n", "[x.r][0].n",
                "({ part: x.r }).part.n", "(function(part){ return part.n })(x.r)", "(function(){ return x.r })().n",
                "var id = function(v){ return v }; id(x.r).n", "var id = function(v){ return v }; id?.(x.r).n",
                "var data = {}; data.part = x.r; data.part.n", "var list = []; list.push(x.r); list[0].n",
                "var part; (part = x.r).n", "x.r.i.map(item => item.k)[0]", "x.r.i.slice(0)[0].k", "x.r.i.at(0).k",
                "var part = x.r; x.r.n; part.n", "var part = x.r; var twice = [part, x.r.n]; part.n",
                "var { n } = x.r; n", "Object.assign({}, x.r).n", "({ ...x.r }).n",
                "var o = { get g() { return x.r } }; o.g.n", "var part = x.r; var o = { p: part }; o['p'].n",
                "var part = x.r; var o = { p: part }; o?.p.n", "var part = x.r; var o = { p: part }; o?.['p'].n",
                "var part = x.r; ({ p: part })['p'].n", "var part = x.r; var f = () => part; f().n",
                "var o = {}; (o.p = x.r, o).p.n", "var o = {}; o[(o.p = x.r, 'p')].n", "var first = x.r.i[0]; first.k",
                "class A { get p() { return A.held } } class B extends A { read() { return super.p.n } } A.held = x.r; new B().read()",
                "class A { get p() { return A.held } } class B extends A { read() { return super['p'].n } } A.held = x.r; new B().read()",
                "class C { #p = x.r; read() { return this.#p.n } } new C().read()")) {
            assertNull(js(doc, held), held);
        }
        assertEquals("30", js(doc, "var part = x.r; part._['p:n']"));
        // a step that leaves the XML reads as JavaScript reads the value it left with
        assertEquals("3", js(doc, "x.r.n[0]"));
        assertEquals(2, js(doc, "x.r.n.length"));
        assertEquals(2, js(doc, "x.r.i.length"));
        assertEquals("30", js(doc, "x.r.n.toString()"));
        assertNull(js(doc, "x.r.i.n"));
        assertNull(js(doc, "x.r.i[2]"));
        assertNull(js(doc, "x.r.zz"));
    }

    static final String READS = "<r xmlns:p=\"urn:p\"><m><p:k>3</p:k></m><i>1</i><i>2</i><e/><t>5</t></r>";

    private static String xmlRead(Engine engine, String text) {
        XmlRead[] read = new XmlRead[1];
        try {
            engine.eval(text, said -> {
                assertNull(read[0], text + " is told once");
                read[0] = said;
            });
        } catch (RuntimeException e) {
            return read[0] + " thrown";
        }
        return String.valueOf(read[0]);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void engineSaysWhatAPathReadOutOfXml(boolean namespaceAware) {
        Engine engine = new Engine();
        engine.put("x", Xml.toXmlDoc(READS, namespaceAware));
        engine.put("data", new LinkedHashMap<>(Map.of("a", 1)));
        engine.eval("var zero = 0; var em = 'm'; var none = null; var held = x.r; var n = 0;"
                + " function id(v) { return v } function count() { n++; return 0 } function boom() { throw new Error('boom') }");
        // a name or an index of the XML, however the step is written
        for (String path : List.of("x.r", "x.r.t", "x.r['t']", "x.r[\"t\"]", "x.r.i", "x.r.i[0]", "x.r.i['0']", "x.r.i[zero]",
                "x.r.i[zero + 1]", "x.r.i[count()]", "x.r[em]", "x.r[em].k", "x.r[em]['p:k']", "x.r[id('t')]", "x?.r?.i?.[0]",
                "x.r?.t", "x.r.m?.k", "x.r.i[0.0]", "id(x).r.t", "[x][0].r.t", "(x).r.t", "x.r._.m.k", "x.r['@']", "x.r['@']['xmlns:p']")) {
            assertEquals("VALUE", xmlRead(engine, path), path);
        }
        assertEquals("EMPTY", xmlRead(engine, "x.r.e"));
        assertEquals("EMPTY", xmlRead(engine, "x?.r?.e"));
        // what the XML does not have, and any step on from there
        for (String path : List.of("x.r.zz", "x.r['zz']", "x.r[none]", "x.r.i[2]", "x.r.i[zero + 5]", "x.r.zz?.deeper",
                "x.r.e?.deeper", "x.r.zz?.deeper.more", "x.r.zz?.[0]", "x.zz", "x.r.m.zz", "x.r[0]", "x.r['@'].zz")) {
            assertEquals("ABSENT", xmlRead(engine, path), path);
        }
        for (String path : List.of("x.r.zz.deeper", "x.r.e.deeper", "x.r.zz[0]", "x.r.zz.deeper.more", "x.r.i[2].k", "x.r.zz[count()]")) {
            assertEquals("ABSENT thrown", xmlRead(engine, path), path);
        }
        // a step JavaScript answers leaves the XML, as does all that is not one path of member reads from the node
        for (String path : List.of("x", "x.r.t.length", "x.r.i.length", "x.r.t[0]", "x.r.i['01']", "x.r.i['length']",
                "x.r.i[-1]", "x.r.i['x']", "x.r.m.k.zz", "(x.r).t", "(x.r.t)",
                "id(x.r).t", "id(x.r.t)", "[x.r.t][0]", "x.r.t + ''", "x.r.t, x.r.t", "x.r.t; x.r.t", "x.r.t || 1",
                "true ? x.r.t : 1", "x.r.i.map(v => v)", "x.r.t.trim()", "x.r.i.slice(0)[0]", "held._.t", "held['@']", "held.zz",
                "data.a", "data.zz", "data[x.r.t]", "data[x.r.zz]", "data[x.r.e]", "var part = x.r.t; part", "1", "'5'")) {
            assertEquals("NONE", xmlRead(engine, path), path);
        }
        for (String path : List.of("data.zz.deeper", "none.zz", "none[x.r.zz]", "none[x.r.zz.deeper]", "id(x.r.zz).deeper",
                "id(x.r.zz.deeper).more", "x.r[boom()]", "x.r.i[id(x.r.zz.deeper)]", "boom().zz", "x.r.t.zz.deeper", "held.zz.deeper",
                "nowhere.zz")) {
            assertEquals("NONE thrown", xmlRead(engine, path), path);
        }
        assertEquals(2, engine.eval("n"), "a computed step is evaluated once");
        assertEquals("null thrown", xmlRead(engine, "x.r."), "a text that does not parse is not evaluated");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyElementInAListIsToJavaScriptWhatTheListGives(boolean namespaceAware) {
        Engine engine = new Engine();
        engine.put("x", Xml.toXmlDoc("<r><i/><i>ready</i></r>", namespaceAware));
        engine.put("list", new ArrayList<>(Arrays.asList(null, "ready")));
        engine.eval("var zero = '0';");
        // the value is the one a list of the same content gives for that read, and the engine
        // says the element is there and empty whichever read it is
        for (String step : List.of("[0]", "['0']", "[zero]", "?.[0]", "?.['0']", "[0.0]")) {
            assertEquals(engine.eval("typeof list" + step), engine.eval("typeof x.r.i" + step), step);
            assertEquals(engine.eval("list" + step + " === undefined"), engine.eval("x.r.i" + step + " === undefined"), step);
            assertEquals(engine.eval("list" + step + " === null"), engine.eval("x.r.i" + step + " === null"), step);
            assertEquals("EMPTY", xmlRead(engine, "x.r.i" + step), step);
        }
        assertEquals(true, engine.eval("x.r.i['0'] === undefined"));
        assertEquals(true, engine.eval("x.r.i[0] === null"));
        assertEquals("ready", engine.eval("x.r.i['1']"));
        assertEquals("VALUE", xmlRead(engine, "x.r.i['1']"));
        assertEquals("ABSENT", xmlRead(engine, "x.r.i['0']?.deeper"));
        assertEquals("ABSENT thrown", xmlRead(engine, "x.r.i['0'].deeper"));
        assertEquals("ABSENT", xmlRead(engine, "x.r.i['2']"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyRootElementIsToJavaScriptWhatTheNodeGives(boolean namespaceAware) {
        for (boolean bridged : List.of(false, true)) {
            Engine engine = new Engine();
            if (bridged) {
                engine.setExternalBridge(new ExternalBridge() {
                });
            }
            engine.put("x", Xml.toXmlDoc("<r/>", namespaceAware));
            // a member of a node that is null is undefined with no Java bridge to say it is there,
            // and the engine says the element is there and empty either way
            for (String read : List.of("x.r", "x['r']", "x?.r")) {
                assertEquals(!bridged, engine.eval(read + " === undefined"), read);
                assertEquals(bridged, engine.eval(read + " === null"), read);
                assertEquals(bridged ? "object" : "undefined", engine.eval("typeof " + read), read);
                assertEquals("EMPTY", xmlRead(engine, read), read);
            }
            assertEquals("ABSENT", xmlRead(engine, "x.r?.deeper"));
            assertEquals("ABSENT thrown", xmlRead(engine, "x.r.deeper"));
            assertEquals("ABSENT", xmlRead(engine, "x.zz"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void errorThatIsNotThePathsOwnReadsNothing(boolean namespaceAware) {
        Engine engine = new Engine();
        engine.put("x", Xml.toXmlDoc(READS, namespaceAware));
        engine.eval("function boom() { throw new Error('boom') } function reject(key) { Promise.reject('boom'); return key }"
                + " var trigger = { get key() { Promise.reject('boom'); return 'zz' }, get bad() { throw new Error('boom') } };");
        // the path found nothing, and what it started then failed
        for (String path : List.of("x['r'][trigger['key']]", "x.r[trigger.key]", "x.r[reject('zz')]", "x.r.i[reject(5)]",
                "x.r[reject('t')]", "x?.r?.[reject('zz')]")) {
            assertEquals("NONE thrown", xmlRead(engine, path), path);
        }
        // the step from nothing is not the error, or not the only thing that went wrong
        for (String path : List.of("x.r.zz[boom()]", "x.r.zz[trigger.bad]", "x.r[trigger.bad]", "x.r[trigger.bad].deeper",
                "x.r.zz[reject('t')]", "x.r.zz[trigger.key]", "x.r[{ toString() { throw new Error('boom') } }]")) {
            assertEquals("NONE thrown", xmlRead(engine, path), path);
        }
        assertEquals("ABSENT thrown", xmlRead(engine, "x.r.zz.deeper"));
        assertEquals("ABSENT thrown", xmlRead(engine, "x.r.zz.deeper[reject('t')]"), "the step that fails comes first");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void computedStepIsCoercedOnceAndReadAsTheNameItGives(boolean namespaceAware) {
        Engine engine = new Engine();
        engine.put("x", Xml.toXmlDoc(READS, namespaceAware));
        engine.put("data", new LinkedHashMap<>(Map.of("a", 1)));
        engine.eval("var n = 0; function key(name) { return { toString() { n++; return name } } }");
        assertEquals("5", engine.eval("x.r[key('t')]"));
        assertEquals("3", engine.eval("x.r.m[key('k')]"), "a local name");
        assertEquals("3", engine.eval("x.r.m[key('p:k')]"));
        assertEquals("2", engine.eval("x.r.i[key('1')]"), "an index");
        assertEquals("urn:p", engine.eval("x.r[key('@')]['xmlns:p']"));
        assertEquals(1, engine.eval("data[key('a')]"));
        assertEquals(6, engine.eval("n"));
        assertEquals("VALUE", xmlRead(engine, "x.r.m[key('k')]"));
        assertEquals("ABSENT", xmlRead(engine, "x.r[key('zz')]"));
        assertEquals("ABSENT", xmlRead(engine, "x.r.i[key('2')]"));
        assertEquals("NONE", xmlRead(engine, "x.r.i[key('length')]"));
        assertEquals(10, engine.eval("n"), "converted once, whether or not the XML has the name");
        assertEquals("ABSENT thrown", xmlRead(engine, "x.r.zz[key('t')]"));
        assertEquals(10, engine.eval("n"), "nothing to read from, so nothing to convert");
        for (String path : List.of("x.r[true]", "x.r[1.5]", "x.r[undefined]", "x.r[0]")) {
            assertEquals("ABSENT", xmlRead(engine, path), path);
        }
    }

    /** XML whose prefixes are bound, rebound, shared and left out in every way a name can be written. */
    static final List<String> NAMESPACED = List.of(
            "<r xmlns:p=\"urn:a\"><m id=\"1\"><p:x>1</p:x><p:x>2</p:x></m><e p:k=\"v\">t</e></r>",
            "<p:r xmlns:p=\"urn:a\" xmlns:q=\"urn:b\" p:id=\"1\" q:id=\"2\" id=\"3\"><p:x>1</p:x><q:x>2</q:x><x>3</x><p:x>4</p:x><x>5</x></p:r>",
            "<r xmlns=\"urn:d\" xmlns:p=\"urn:a\" xmlns:q=\"urn:a\"><p:x>1</p:x><q:x>2</q:x><p:x>3</p:x><x xmlns=\"\">4</x><x>5</x><q:y/></r>",
            "<r><p:x xmlns:p=\"urn:a\">1</p:x><p:x xmlns:p=\"urn:b\">2</p:x><p:x xmlns:p=\"urn:a\"><p:y p:z=\"1\"/></p:x></r>",
            "<r xmlns:p=\"urn:a\"><m xmlns:p=\"urn:b\"><p:x xml:lang=\"en\">1</p:x></m><p:x>2</p:x><n xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:nil=\"true\"/></r>",
            "<r><a><b>1</b><b>2</b></a><c d=\"1\">t</c><e/></r>");

    private static void eachElement(Node node, java.util.function.Consumer<Node> visitor) {
        visitor.accept(node);
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                eachElement(child, visitor);
            }
        }
    }

    @Test
    void mapKnowsTheNamespaceOfEachNameItWasBuiltWith() {
        for (String xml : NAMESPACED) {
            Document aware = Xml.toXmlDoc(xml, true);
            Document blind = Xml.toXmlDoc(xml, false);
            List<Node> awareNodes = new ArrayList<>();
            List<Node> blindNodes = new ArrayList<>();
            eachElement(aware, awareNodes::add);
            eachElement(blind, blindNodes::add);
            for (int i = 0; i < awareNodes.size(); i++) {
                Object expanded = Xml.toExpandedObject(awareNodes.get(i));
                Object local = Xml.toObject(awareNodes.get(i), true);
                for (Node node : List.of(awareNodes.get(i), blindNodes.get(i))) {
                    Object map = Xml.toObject(node);
                    if (map instanceof Map) {
                        // by the declarations in scope where the parse resolved none, an ancestor's included
                        assertEquals(expanded, Xml.expandedOf(map), xml + " at " + node.getNodeName());
                        assertEquals(local, Xml.localOf(map), xml + " at " + node.getNodeName());
                        assertEquals(node == awareNodes.get(i), Xml.isOfNamespaceAware(map));
                        assertTrue(Xml.isElement(map));
                    }
                }
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void mapIsRekeyedAsItIsNow() {
        String xml = "<r xmlns:p=\"urn:a\"><m id=\"1\"><p:x>1</p:x><p:x>2</p:x></m><e p:k=\"v\">t</e></r>";
        for (boolean namespaceAware : new boolean[]{false, true}) {
            Map<String, Object> root = (Map<String, Object>) Xml.toObject(Xml.toXmlDoc(xml, namespaceAware));
            Map<String, Object> children = (Map<String, Object>) ((Map<String, Object>) root.get("r")).get("_");
            Map<String, Object> m = (Map<String, Object>) children.get("m");
            // an element with its attributes, its children alone where the map is those, and attributes as no element
            assertEquals(Map.of("_", Map.of("{urn:a}x", List.of("1", "2")), "@", Map.of("id", "1")), Xml.expandedOf(m));
            assertEquals(Map.of("{urn:a}x", List.of("1", "2")), Xml.expandedOf(m.get("_")));
            assertEquals(Map.of("_", "t", "@", Map.of("{urn:a}k", "v")), Xml.expandedOf(children.get("e")));
            assertEquals(Xml.expandedOf(children), Xml.expandedOf(root.get("r")), "only declares: its children");
            assertFalse(Xml.isElement(m.get("@")));
            assertTrue(Xml.isElement(m.get("_")));
            // a value written since is the value, under the name it was written to
            Map<String, Object> names = (Map<String, Object>) m.get("_");
            names.put("p:x", "9");
            names.put("y", "new");
            ((Map<String, Object>) m.get("@")).put("id", "2");
            assertEquals(Map.of("_", Map.of("{urn:a}x", "9", "y", "new"), "@", Map.of("id", "2")), Xml.expandedOf(m));
            assertEquals(Map.of("_", Map.of("x", "9", "y", "new"), "@", Map.of("id", "2")), Xml.localOf(m));
            // a copy with other keys keeps what its names were; a name it gains was in no namespace the XML gave
            Xml.ElementMap copy = Xml.renamed((Xml.ElementMap) names, Map.of("p:x", "x"));
            assertEquals(Map.of("{urn:a}x", "9", "y", "new"), Xml.expandedOf(copy));
            names.put("q:z", "added");
            names.put("p:w", "added");
            assertEquals(Map.of("{urn:a}x", "9", "y", "new", "q:z", "added", "p:w", "added"), Xml.expandedOf(names));
            assertEquals(Map.of("x", "9", "y", "new", "z", "added", "w", "added"), Xml.localOf(names));
        }
        // a prefix the XML wrote and never declared: there are no expanded names to compare by
        assertNull(Xml.expandedOf(Xml.toObject(Xml.toXmlDoc("<r><p:x>1</p:x></r>", false))));
        assertNull(Xml.expandedOf(Xml.toObject(Xml.toXmlDoc("<r xmlns:q=\"urn:q\"><x p:a=\"1\">1</x></r>", false))));
        assertNotNull(Xml.expandedOf(Xml.toObject(Xml.toXmlDoc("<r><x xml:lang=\"en\">1</x></r>", false))));
        for (Object other : new Object[]{"t", Map.of("p:x", "1"), Xml.toExpandedObject(Xml.toXmlDoc(xml, true))}) {
            assertFalse(Xml.isElement(other));
            assertEquals(other, Xml.expandedOf(other));
            assertEquals(other, Xml.localOf(other));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void nameWrittenAlikeInAnotherNamespaceIsToldApart() {
        Xml.ElementMap a = (Xml.ElementMap) ((Map<String, Object>) Xml.toObject(Xml.toXmlDoc("<r xmlns:p=\"urn:a\"><m><p:x>1</p:x><y>2</y></m></r>", false))).get("r");
        a = (Xml.ElementMap) ((Map<String, Object>) a.get("_")).get("m");
        Xml.ElementMap same = (Xml.ElementMap) Xml.toObject(Xml.toXmlDoc("<m><p:x xmlns:p=\"urn:a\">1</p:x><y>2</y></m>", false).getDocumentElement());
        Xml.ElementMap other = (Xml.ElementMap) Xml.toObject(Xml.toXmlDoc("<m><p:x xmlns:p=\"urn:b\">1</p:x><y>2</y></m>", false).getDocumentElement());
        Xml.ElementMap undeclared = (Xml.ElementMap) Xml.toObject(Xml.toXmlDoc("<m><p:x>1</p:x><y>2</y></m>", false).getDocumentElement());
        assertSame(a, Xml.apart(a, same));
        assertSame(a, Xml.apart(a, undeclared), "only a name both sides resolve can differ");
        assertEquals(Map.of("{urn:a}p:x", "1", "y", "2"), Xml.apart(a, other));
    }

    @Test
    void mapKeepsNoNodeOfTheXmlItWasReadFrom() throws Exception {
        for (boolean aware : new boolean[]{false, true}) {
            for (String xml : NAMESPACED) {
                assertKnowsOnlyText(Xml.toObject(Xml.toXmlDoc(xml, aware)));
            }
            Document doc = Xml.toXmlDoc(NAMESPACED.get(1), aware);
            Object held = ((Map<?, ?>) Xml.toObject(doc)).values().iterator().next();
            java.lang.ref.WeakReference<Document> xml = new java.lang.ref.WeakReference<>(doc);
            doc = null;
            for (int i = 0; i < 50 && xml.get() != null; i++) {
                System.gc();
                Thread.sleep(20);
            }
            assertNull(xml.get(), "the document is reachable from the part read out of it");
            assertNotNull(Xml.expandedOf(held));
        }
    }

    // every field of every map of a projection is a number, or text and lists and arrays of text
    private static void assertKnowsOnlyText(Object value) throws Exception {
        if (value instanceof List<?> list) {
            for (Object item : list) {
                assertKnowsOnlyText(item);
            }
        } else if (value instanceof Xml.ElementMap map) {
            for (java.lang.reflect.Field field : Xml.ElementMap.class.getDeclaredFields()) {
                field.setAccessible(true);
                assertIsText(field.get(map), field.toString());
            }
            for (Object child : map.values()) {
                assertKnowsOnlyText(child);
            }
        }
    }

    private static void assertIsText(Object known, String field) {
        if (known instanceof Object[] array) {
            known = Arrays.asList(array);
        }
        if (known instanceof List<?> list) {
            list.forEach(item -> assertIsText(item, field));
        } else {
            assertTrue(known == null || known instanceof String || known instanceof Integer, field + " holds " + known);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void pairIsToldByTheXmlItWasReadFromOrByItsKeys() {
        for (boolean expanded : new boolean[]{false, true}) {
            Node doc = Xml.toXmlDoc("<r id=\"1\"><q><_>a</_></q><w id=\"2\"><_>a</_><x>b</x></w><_ id=\"3\">c</_></r>", expanded);
            Map<String, Object> root = (Map<String, Object>) (expanded ? Xml.toExpandedObject(doc) : Xml.toObject(doc));
            Map<String, Object> r = (Map<String, Object>) root.get("r");
            assertFalse(Xml.isWrapper(root));
            assertTrue(Xml.isWrapper(r));
            assertFalse(Xml.isWrapper(r.get("@")));
            Map<String, Object> children = (Map<String, Object>) r.get("_");
            assertFalse(Xml.isWrapper(children));
            assertFalse(Xml.isWrapper(children.get("q")), "an only child called _ is a child");
            assertTrue(Xml.isWrapper(children.get("w")));
            assertFalse(Xml.isWrapper(((Map<String, Object>) children.get("w")).get("_")));
            assertTrue(Xml.isWrapper(children.get("_")));
            Xml.ElementMap renamed = Xml.renamed((Xml.ElementMap) children.get("q"), Map.of("_", "u"));
            assertEquals(Map.of("u", "a"), renamed);
            assertTrue(Xml.isWrapper(Xml.renamed((Xml.ElementMap) r, Map.of())), "a copy is what it was a copy of");
            assertFalse(Xml.isWrapper(Xml.renamed((Xml.ElementMap) children.get("q"), Map.of())));
            assertEquals("<q><_>a</_></q>", Xml.toString(Xml.fromXmlObject("q", children.get("q"))));
        }
        // written by hand: nothing but the two keys, either of which may be left out
        assertTrue(Xml.isWrapper(Map.of("_", "a", "@", Map.of("id", "1"))));
        assertTrue(Xml.isWrapper(Map.of("_", "a")));
        assertTrue(Xml.isWrapper(Map.of("@", Map.of("id", "1"))));
        assertFalse(Xml.isWrapper(Map.of("_", "a", "x", "b")));
        assertFalse(Xml.isWrapper(Map.of("@", Map.of(), "x", "b")));
        assertFalse(Xml.isWrapper(Map.of("_", "a", "@", Map.of(), "x", "b")));
        assertFalse(Xml.isWrapper(Map.of("x", "b")));
        assertFalse(Xml.isWrapper(Map.of()));
        assertFalse(Xml.isWrapper("_"));
        assertFalse(Xml.isWrapper(null));
        assertEquals("<q><_>a</_><x>b</x></q>", Xml.toString(Xml.fromXmlObject("q", new LinkedHashMap<>(Map.of("_", "a", "x", "b"))))
                .replace("<x>b</x><_>a</_>", "<_>a</_><x>b</x>"));
    }

    @Test
    void elementMapHasNoPublicMemberOfItsOwn() {
        // a script that holds one reads a public method as a property: it must show none a map has not
        for (java.lang.reflect.Field field : Xml.ElementMap.class.getDeclaredFields()) {
            assertFalse(java.lang.reflect.Modifier.isPublic(field.getModifiers()), field.toString());
        }
        for (java.lang.reflect.Constructor<?> constructor : Xml.ElementMap.class.getDeclaredConstructors()) {
            assertFalse(java.lang.reflect.Modifier.isPublic(constructor.getModifiers()), constructor.toString());
        }
        java.util.Set<String> ofAMap = new java.util.HashSet<>();
        for (java.lang.reflect.Method method : LinkedHashMap.class.getMethods()) {
            ofAMap.add(method.getName());
        }
        for (java.lang.reflect.Method method : Xml.ElementMap.class.getMethods()) {
            assertTrue(ofAMap.contains(method.getName()), method.toString());
        }
        assertEquals(0, Xml.ElementMap.class.getFields().length);
    }

    /** Each way a map gains an entry, which {@code ElementMap} overrides: the name it adds is one nothing is known of. */
    static final Map<String, java.util.function.BiConsumer<Map<String, Object>, String>> ADDS = new LinkedHashMap<>();

    static {
        ADDS.put("put", (map, name) -> map.put(name, "new"));
        ADDS.put("putAll", (map, name) -> map.putAll(Map.of(name, "new")));
        ADDS.put("putIfAbsent", (map, name) -> map.putIfAbsent(name, "new"));
        ADDS.put("computeIfAbsent", (map, name) -> map.computeIfAbsent(name, key -> "new"));
        ADDS.put("compute", (map, name) -> map.compute(name, (key, value) -> "new"));
        ADDS.put("merge", (map, name) -> map.merge(name, "new", (was, value) -> value));
        ADDS.put("putFirst", (map, name) -> ((LinkedHashMap<String, Object>) map).putFirst(name, "new"));
        ADDS.put("putLast", (map, name) -> ((LinkedHashMap<String, Object>) map).putLast(name, "new"));
    }

    /** Every other public method of a map: none of them adds an entry, the views a map hands out included. */
    static final java.util.Set<String> ADD_NOTHING = java.util.Set.of("get", "getOrDefault", "containsKey", "containsValue", "size", "isEmpty",
            "remove", "clear", "replace", "replaceAll", "computeIfPresent", "forEach", "keySet", "values", "entrySet",
            "sequencedKeySet", "sequencedValues", "sequencedEntrySet", "reversed", "firstEntry", "lastEntry", "pollFirstEntry",
            "pollLastEntry", "newLinkedHashMap", "newHashMap", "clone", "equals", "hashCode", "toString", "getClass", "wait", "notify", "notifyAll");

    @Test
    void everyWayAMapGainsAnEntryIsOverridden() throws Exception {
        for (java.lang.reflect.Method method : LinkedHashMap.class.getMethods()) {
            assertTrue(ADDS.containsKey(method.getName()) || ADD_NOTHING.contains(method.getName()),
                    method + " is not known to add an entry or not");
        }
        for (String adds : ADDS.keySet()) {
            assertTrue(Arrays.stream(Xml.ElementMap.class.getDeclaredMethods()).anyMatch(method -> method.getName().equals(adds)), adds);
        }
        // a view takes entries away and adds none
        Map<String, Object> map = children(true);
        assertThrows(UnsupportedOperationException.class, () -> map.keySet().add("p:n"));
        assertThrows(UnsupportedOperationException.class, () -> map.values().add("1"));
        assertThrows(UnsupportedOperationException.class, () -> map.entrySet().add(Map.entry("p:n", "1")));
        assertThrows(UnsupportedOperationException.class, () -> ((LinkedHashMap<String, Object>) map).sequencedKeySet().addFirst("p:n"));
    }

    @Test
    void overriddenMethodDoesWhatThatOfAMapDoes() {
        Map<String, java.util.function.Function<LinkedHashMap<String, Object>, Object>> calls = new LinkedHashMap<>();
        // a name the XML had, one it had not, and null; a value and null
        for (String key : Arrays.asList("q:x", "p:n", null)) {
            for (Object value : Arrays.asList("v", null)) {
                String with = "(" + key + ", " + value + ")";
                calls.put("put" + with, map -> map.put(key, value));
                calls.put("putAll" + with, map -> {
                    map.putAll(Collections.singletonMap(key, value));
                    return null;
                });
                calls.put("putIfAbsent" + with, map -> map.putIfAbsent(key, value));
                calls.put("computeIfAbsent" + with, map -> map.computeIfAbsent(key, name -> value));
                calls.put("compute" + with, map -> map.compute(key, (name, was) -> value));
                calls.put("merge" + with, map -> map.merge(key, value, (was, given) -> given));
                calls.put("merge to" + with, map -> map.merge(key, "given", (was, given) -> value));
                calls.put("putFirst" + with, map -> map.putFirst(key, value));
                calls.put("putLast" + with, map -> map.putLast(key, value));
            }
            calls.put("compute with nothing (" + key + ")", map -> map.compute(key, null));
            calls.put("computeIfAbsent that throws (" + key + ")", map -> map.computeIfAbsent(key, name -> {
                throw new IllegalStateException();
            }));
        }
        calls.put("putAll of nothing", map -> {
            map.putAll(null);
            return null;
        });
        calls.put("clone", LinkedHashMap::clone);
        for (boolean namespaceAware : new boolean[]{false, true}) {
            calls.forEach((how, call) -> {
                LinkedHashMap<String, Object> map = (LinkedHashMap<String, Object>) children(namespaceAware);
                LinkedHashMap<String, Object> plain = new LinkedHashMap<>(map);
                for (int again = 0; again < 2; again++) { // then with the entry the first call left
                    assertEquals(resultOf(call, plain), resultOf(call, map), how);
                    assertEquals(new ArrayList<>(plain.entrySet()), new ArrayList<>(map.entrySet()), how);
                    assertNotNull(Xml.localOf(map), how);
                    assertNotNull(Xml.expandedOf(map), how);
                }
            });
        }
    }

    private static Object resultOf(java.util.function.Function<LinkedHashMap<String, Object>, Object> call, LinkedHashMap<String, Object> map) {
        try {
            return call.apply(map);
        } catch (RuntimeException e) {
            return e.getClass();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> children(boolean namespaceAware) {
        Map<String, Object> root = (Map<String, Object>) Xml.toObject(Xml.toXmlDoc(
                "<r xmlns:p=\"urn:a\" xmlns:q=\"urn:a\"><p:x>1</p:x><q:x>2</q:x><p:x>3</p:x><y>4</y></r>", namespaceAware));
        return (Map<String, Object>) ((Map<String, Object>) root.get("r")).get("_");
    }

    @Test
    @SuppressWarnings("unchecked")
    void whatIsKnownOfANameLastsAsLongAsItsEntry() {
        Map<String, java.util.function.Consumer<Map<String, Object>>> removals = new LinkedHashMap<>();
        removals.put("remove", map -> map.remove("q:x"));
        removals.put("remove of its value", map -> map.remove("q:x", "2"));
        removals.put("keySet", map -> map.keySet().remove("q:x"));
        removals.put("keySet removeIf", map -> map.keySet().removeIf("q:x"::equals));
        removals.put("keySet retainAll", map -> map.keySet().retainAll(List.of("p:x", "y")));
        removals.put("entrySet", map -> map.entrySet().removeIf(entry -> entry.getKey().equals("q:x")));
        removals.put("values", map -> map.values().remove("2"));
        removals.put("iterator", map -> {
            for (java.util.Iterator<String> names = map.keySet().iterator(); names.hasNext(); ) {
                if (names.next().equals("q:x")) {
                    names.remove();
                }
            }
        });
        removals.put("compute", map -> map.compute("q:x", (key, value) -> null));
        removals.put("computeIfPresent", map -> map.computeIfPresent("q:x", (key, value) -> null));
        removals.put("merge", map -> map.merge("q:x", "0", (was, value) -> null));
        removals.put("reversed", map -> ((LinkedHashMap<String, Object>) map).reversed().remove("q:x"));
        removals.put("sequencedKeySet", map -> ((LinkedHashMap<String, Object>) map).sequencedKeySet().remove("q:x"));
        Map<String, java.util.function.BiConsumer<Map<String, Object>, String>> adds = new LinkedHashMap<>(ADDS);
        adds.put("reversed put", (map, name) -> ((LinkedHashMap<String, Object>) map).reversed().put(name, "new"));
        for (boolean namespaceAware : new boolean[]{false, true}) {
            assertEquals(Map.of("{urn:a}x", List.of("1", "2", "3"), "y", "4"), Xml.expandedOf(children(namespaceAware)), "in document order");
            for (Map.Entry<String, java.util.function.Consumer<Map<String, Object>>> removal : removals.entrySet()) {
                for (Map.Entry<String, java.util.function.BiConsumer<Map<String, Object>, String>> add : adds.entrySet()) {
                    String how = removal.getKey() + ", " + add.getKey() + ", " + namespaceAware;
                    Map<String, Object> map = children(namespaceAware);
                    removal.getValue().accept(map);
                    assertEquals(Map.of("{urn:a}x", List.of("1", "3"), "y", "4"), Xml.expandedOf(map), how);
                    add.getValue().accept(map, "q:x");
                    // the name is one the map has gained: in no namespace the XML gave, and no element among the others
                    assertEquals(Map.of("{urn:a}x", List.of("1", "3"), "y", "4", "q:x", "new"), Xml.expandedOf(map), how);
                    List<String> merged = add.getKey().equals("putFirst") ? List.of("new", "1", "3") : List.of("1", "3", "new");
                    assertEquals(Map.of("x", merged, "y", "4"), Xml.localOf(map), how);
                    add.getValue().accept(map, "p:n");
                    assertEquals("new", ((Map<String, Object>) Xml.expandedOf(map)).get("p:n"), how);
                }
            }
            // a value that is replaced is of the entry that was there
            Map<String, java.util.function.Consumer<Map<String, Object>>> replacements = new LinkedHashMap<>();
            replacements.put("put", map -> map.put("q:x", "new"));
            replacements.put("putAll", map -> map.putAll(Map.of("q:x", "new")));
            replacements.put("replace", map -> map.replace("q:x", "new"));
            replacements.put("replaceAll", map -> map.replaceAll((key, value) -> key.equals("q:x") ? "new" : value));
            replacements.put("compute", map -> map.compute("q:x", (key, value) -> "new"));
            replacements.put("computeIfPresent", map -> map.computeIfPresent("q:x", (key, value) -> "new"));
            replacements.put("merge", map -> map.merge("q:x", "new", (was, value) -> value));
            replacements.put("setValue", map -> map.entrySet().forEach(entry -> entry.setValue(entry.getKey().equals("q:x") ? "new" : entry.getValue())));
            replacements.put("putIfAbsent of null", map -> {
                map.put("q:x", null);
                map.putIfAbsent("q:x", "new");
            });
            replacements.forEach((how, replacement) -> {
                Map<String, Object> map = children(namespaceAware);
                replacement.accept(map);
                assertEquals(Map.of("{urn:a}x", List.of("1", "new", "3"), "y", "4"), Xml.expandedOf(map), how);
            });
            // emptied, it knows nothing of what is put back
            Map<String, Object> emptied = children(namespaceAware);
            Map<String, Object> entries = new LinkedHashMap<>(emptied);
            emptied.clear();
            emptied.putAll(entries);
            assertEquals(entries, Xml.expandedOf(emptied));
            // a copy is of the same entries, and what is done to one is not done to the other
            Xml.ElementMap map = (Xml.ElementMap) children(namespaceAware);
            Map<String, Object> copy = (Map<String, Object>) map.clone();
            map.remove("q:x");
            map.put("q:x", "new");
            assertEquals(Map.of("{urn:a}x", List.of("1", "2", "3"), "y", "4"), Xml.expandedOf(copy));
            assertEquals(Map.of("{urn:a}x", List.of("1", "3"), "y", "4", "q:x", "new"), Xml.expandedOf(map));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void nilIsReadOffTheAttributeAsItIsNow() {
        String xml = "<r xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"><n xsi:nil=\"true\" id=\"a\"/></r>";
        String xsiNil = "{http://www.w3.org/2001/XMLSchema-instance}nil";
        List<java.util.function.Supplier<Object>> built = List.of(
                () -> Xml.toObject(Xml.toXmlDoc(xml, false)), () -> Xml.toObject(Xml.toXmlDoc(xml, true)),
                () -> Xml.toObject(Xml.toXmlDoc(xml, false), true), () -> Xml.toObject(Xml.toXmlDoc(xml, true), true),
                () -> Xml.toExpandedObject(Xml.toXmlDoc(xml, true)),
                () -> Xml.expandedOf(Xml.toObject(Xml.toXmlDoc(xml, false))), () -> Xml.expandedOf(Xml.toObject(Xml.toXmlDoc(xml, true))),
                () -> Xml.localOf(Xml.toObject(Xml.toXmlDoc(xml, false))), () -> Xml.localOf(Xml.toObject(Xml.toXmlDoc(xml, true))));
        for (int i = 0; i < built.size(); i++) {
            Object root = ((Map<String, Object>) built.get(i).get()).get("r");
            Map<String, Object> n = (Map<String, Object>) (Xml.isWrapper(root) ? (Map<String, Object>) ((Map<String, Object>) root).get("_") : (Map<String, Object>) root).get("n");
            Map<String, Object> attributes = (Map<String, Object>) n.get("@");
            String name = attributes.containsKey(xsiNil) ? xsiNil : "xsi:nil";
            String how = i + " " + name;
            assertTrue(Xml.isNilPair(n), how);
            attributes.put(name, "false");
            assertFalse(Xml.isNilPair(n), how);
            attributes.put(name, "1");
            assertTrue(Xml.isNilPair(n), how);
            attributes.put("id", "true");
            attributes.remove(name);
            assertFalse(Xml.isNilPair(n), how);
            // an attribute of that name written since is in no namespace the XML gave
            attributes.put(name, "true");
            assertFalse(Xml.isNilPair(n), how);
            n.put("@", new LinkedHashMap<>(Map.of(name, "true")));
            assertFalse(Xml.isNilPair(n), how);
        }
    }

    @Test
    void stepReadsANameOrAnIndex() {
        Object root = Xml.toObject(Xml.toXmlDoc(PARTS));
        Object none = new Object();
        Object r = Xml.step(root, "r", none);
        assertInstanceOf(Xml.ElementMap.class, r);
        assertEquals("30", Xml.step(r, "n", none));
        assertEquals("30", Xml.step(Xml.step(r, "_", none), "p:n", none));
        Object items = Xml.step(r, "i", none);
        assertEquals(2, ((List<?>) items).size());
        assertSame(((List<?>) items).get(1), Xml.step(items, 1, none));
        assertSame(((List<?>) items).get(1), Xml.step(items, 1.0, none));
        assertSame(((List<?>) items).get(1), Xml.step(items, "1", none));
        assertSame(((List<?>) items).get(0), Xml.step(items, "0", none));
        assertSame(((List<?>) items).get(0), Xml.step(items, -0.0, none));
        // an index is written one way: any other string is a name, which a list has none of
        for (Object key : new Object[]{2, -1, 1.5, "length", "01", "00", "+1", "-0", "1.0", " 1", "1e0", "01234567890",
                "2147483648", "", null}) {
            assertSame(none, Xml.step(items, key, none), String.valueOf(key));
        }
        assertEquals(2147483647, Xml.index("2147483647"));
        assertEquals(-1, Xml.index("2147483648"));
        assertSame(none, Xml.step(r, "zz", none));
        assertSame(none, Xml.step(r, 0, none));
        assertSame(none, Xml.step("30", 0, none));
        assertSame(none, Xml.step(null, "n", none));
        // a map that is not what toObject built has no path into XML
        assertSame(none, Xml.step(new LinkedHashMap<>(Map.of("p:n", "30")), "n", none));
        assertSame(none, Xml.step(new LinkedHashMap<>(Map.of("n", "30")), "n", none));
    }

    @Test
    void localNameIsReadOffTheMapAsItIsNow() {
        Map<String, Object> body = map(map(map(Xml.toObject(Xml.toXmlDoc("<r xmlns:a=\"urn:a\" xmlns:b=\"urn:b\"><a:id>1</a:id><a:x>2</a:x></r>"))).get("r")).get("_"));
        Xml.ElementMap names = (Xml.ElementMap) body;
        assertEquals("1", Xml.find(names, "id", null));
        names.put("b:id", "3");
        assertNull(Xml.find(names, "id", null));
        names.remove("a:id");
        assertEquals("3", Xml.find(names, "id", null));
        names.remove("a:x");
        names.put("c:y", "4");
        assertNull(Xml.find(names, "x", null));
        assertEquals("4", Xml.find(names, "y", null));
        names.clear();
        assertNull(Xml.find(names, "y", null));
        // the same number of keys, changed through a view and in bulk
        names.put("a:x", "5");
        assertEquals("5", Xml.find(names, "x", null));
        names.keySet().remove("a:x");
        names.putAll(Map.of("b:x", "6"));
        assertEquals("6", Xml.find(names, "x", null));
        names.entrySet().removeIf(e -> e.getKey().equals("b:x"));
        names.computeIfAbsent("c:x", k -> "7");
        assertEquals("7", Xml.find(names, "x", null));
        names.values().remove("7");
        names.merge("d:x", "8", (old, value) -> value);
        assertEquals("8", Xml.find(names, "x", null));
        names.replaceAll((k, v) -> "9");
        assertEquals("9", Xml.find(names, "x", null));
    }

    @Test
    void pairIsAPairOnlyWhileItHoldsBothKeys() {
        Xml.ElementMap pair = (Xml.ElementMap) map(Xml.toObject(Xml.toXmlDoc("<r id=\"1\"><x>2</x></r>"))).get("r");
        assertTrue(Xml.isWrapper(pair));
        assertEquals("2", Xml.find(pair, "x", null));
        pair.put("x", "3");
        assertFalse(Xml.isWrapper(pair));
        pair.remove("x");
        assertTrue(Xml.isWrapper(pair));
        pair.remove("@");
        assertFalse(Xml.isWrapper(pair));
        assertNull(Xml.find(pair, "x", null));
    }

    @Test
    void localKeysIndexesEveryNameOnce() {
        Map<String, String> locals = Xml.localKeys(List.of("a:id", "b:id", "a:x", "y", "xmlns:a", "c:y"));
        assertEquals("a:x", locals.get("x"));
        assertEquals("c:y", locals.get("y"));
        assertTrue(locals.containsKey("id"));
        assertNull(locals.get("id"));
        assertFalse(locals.containsKey("a"));
    }

    @Test
    void testDocumentWithACommentAndNoRootIsAnEmptyMap() {
        Document doc = Xml.toXmlDoc("<!-- a cat --><cat>Billie</cat>");
        Xml.removeByPath(doc, "/cat");
        assertEquals(Map.of(), Xml.toObject(doc));
        assertEquals(Map.of(), Xml.toExpandedObject(doc));
    }

}
