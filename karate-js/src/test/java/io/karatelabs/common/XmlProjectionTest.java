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
package io.karatelabs.common;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class XmlProjectionTest {

    static final String R = "http://example.org/r";
    static final String C = "http://example.org/c";
    static final String T = "urn:x~y/z";
    static final String XS = "http://www.w3.org/2001/XMLSchema";

    // two namespaces sharing the local name "return", a URI holding "/" and "~", attributes, xsi, mixed runs
    static final String FIXTURE = """
            <r:resp xmlns:r="http://example.org/r" xmlns:c="http://example.org/c" xmlns:t="urn:x~y/z"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xs="http://www.w3.org/2001/XMLSchema">
              <c:return id="1">a</c:return>
              <t:return t:id="2">b<!-- dropped --><![CDATA[<c>]]><?pi dropped?>d</t:return>
              <c:return xsi:nil="1" xsi:schemaLocation="urn:ignored x.xsd"/>
              <c:note xsi:type="xs:string" xsi:nil="false">x</c:note>
            </r:resp>""";

    static final String ROOT = "/{http:~1~1example.org~1r}resp[1]";
    static final String C_RETURN = "{http:~1~1example.org~1c}return";
    static final String T_RETURN = "{urn:x~0y~1z}return";

    static Document parse(String xml) {
        return Xml.parseStrict(xml.getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, Object> element(String name, Map<String, Object> attrs, boolean nil, String type, Object... children) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("attrs", attrs);
        map.put("nil", nil);
        map.put("type", type);
        map.put("children", new ArrayList<>(Arrays.asList(children)));
        return map;
    }

    static Map<String, Object> expectedFixture() {
        return element("{" + R + "}resp", Map.of(), false, null,
                element("{" + C + "}return", Map.of("id", "1"), false, null, "a"),
                element("{" + T + "}return", Map.of("{" + T + "}id", "2"), false, null, "b<c>d"),
                element("{" + C + "}return", Map.of(), true, null),
                element("{" + C + "}note", Map.of(), false, "{" + XS + "}string", "x"));
    }

    @Test
    void testProjectionIsOrderedByExpandedName() {
        assertEquals(expectedFixture(), Xml.project(parse(FIXTURE)));
    }

    @Test
    void testPrefixesAndDeclarationPlacementDoNotMatter() {
        String other = """
                <resp xmlns="http://example.org/r"><a:return xmlns:a="http://example.org/c" id="1">a</a:return><return
                xmlns="urn:x~y/z" xmlns:q="urn:x~y/z" q:id="2"><![CDATA[b<c>]]>d</return><return xmlns="http://example.org/c"
                xmlns:i="http://www.w3.org/2001/XMLSchema-instance" i:nil="true"/><note xmlns="http://example.org/c"
                xmlns:i="http://www.w3.org/2001/XMLSchema-instance" xmlns:s="http://www.w3.org/2001/XMLSchema"
                i:type="s:string">x</note></resp>""";
        assertEquals(expectedFixture(), Xml.project(parse(other)));
    }

    @Test
    void testAddressesOfElementsAttributesAndText() {
        Document doc = parse(FIXTURE);
        Element root = doc.getDocumentElement();
        List<Element> children = new ArrayList<>();
        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
                children.add(e);
            }
        }
        assertEquals(ROOT, Xml.address(root));
        assertEquals(ROOT + "/" + C_RETURN + "[1]", Xml.address(children.get(0)));
        assertEquals(ROOT + "/" + T_RETURN + "[1]", Xml.address(children.get(1)));
        assertEquals(ROOT + "/" + C_RETURN + "[2]", Xml.address(children.get(2)));
        assertEquals(ROOT + "/{http:~1~1example.org~1c}note[1]", Xml.address(children.get(3)));
        assertEquals(ROOT + "/" + C_RETURN + "[1]/@id", Xml.address(children.get(0).getAttributeNode("id")));
        assertEquals(ROOT + "/" + T_RETURN + "[1]/@" + T_RETURN.replace("return", "id"),
                Xml.address(children.get(1).getAttributeNodeNS(T, "id")));
        // every node of a merged run addresses its one text child
        Element mixed = children.get(1);
        for (Node n = mixed.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.TEXT_NODE || n.getNodeType() == Node.CDATA_SECTION_NODE) {
                assertEquals(ROOT + "/" + T_RETURN + "[1]/#text[1]", Xml.address(n));
            } else {
                assertNull(Xml.address(n));
            }
        }
        // dropped by the projection, so no address
        assertNull(Xml.address(root.getFirstChild()));
        assertNull(Xml.address(root.getAttributeNode("xmlns:c")));
        assertNull(Xml.address(children.get(2).getAttributeNodeNS("http://www.w3.org/2001/XMLSchema-instance", "nil")));
    }

    @Test
    void testAddressesResolveBackToNodesAndProjection() {
        Document doc = parse(FIXTURE);
        Map<String, Object> projection = Xml.project(doc);
        Element nil = (Element) Xml.nodeAt(doc, ROOT + "/" + C_RETURN + "[2]");
        assertEquals(ROOT + "/" + C_RETURN + "[2]", Xml.address(nil));
        assertEquals(true, ((Map<?, ?>) Xml.projectionAt(projection, ROOT + "/" + C_RETURN + "[2]")).get("nil"));
        Attr attr = (Attr) Xml.nodeAt(doc, ROOT + "/" + T_RETURN + "[1]/@{urn:x~0y~1z}id");
        assertEquals("2", attr.getValue());
        assertEquals("2", Xml.projectionAt(projection, ROOT + "/" + T_RETURN + "[1]/@{urn:x~0y~1z}id"));
        Node text = Xml.nodeAt(doc, ROOT + "/" + T_RETURN + "[1]/#text[1]");
        assertEquals("b", text.getNodeValue());
        assertEquals("b<c>d", Xml.projectionAt(projection, ROOT + "/" + T_RETURN + "[1]/#text[1]"));
        // every address of every node round-trips
        assertRoundTrip(doc.getDocumentElement(), doc, projection);
    }

    private static void assertRoundTrip(Element element, Document doc, Map<String, Object> projection) {
        String address = Xml.address(element);
        assertSame(element, Xml.nodeAt(doc, address));
        assertEquals(Xml.project(element), Xml.projectionAt(projection, address));
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            Attr attr = (Attr) element.getAttributes().item(i);
            String attrAddress = Xml.address(attr);
            if (attrAddress != null) {
                assertSame(attr, Xml.nodeAt(doc, attrAddress));
                assertEquals(attr.getValue(), Xml.projectionAt(projection, attrAddress));
            }
        }
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child) {
                assertRoundTrip(child, doc, projection);
            }
        }
    }

    @Test
    void testBareLocalNameWhereUnambiguous() {
        Document doc = parse(FIXTURE);
        Map<String, Object> projection = Xml.project(doc);
        assertEquals("x", Xml.projectionAt(projection, "/resp[1]/note[1]/#text[1]"));
        assertEquals("1", Xml.projectionAt(projection, "/resp[1]/" + C_RETURN + "[1]/@id"));
        assertEquals("2", Xml.projectionAt(projection, "/resp[1]/" + T_RETURN + "[1]/@id"));
        assertNotNull(Xml.nodeAt(doc, "/resp[1]/note[1]"));
        // two expanded names share the local part "return" at that level
        assertNull(Xml.projectionAt(projection, "/resp[1]/return[1]"));
        assertNull(Xml.nodeAt(doc, "/resp[1]/return[1]"));
        // an unescaped slash splits the segment
        assertNull(Xml.nodeAt(doc, "/{http://example.org/r}resp[1]"));
        // occurrences count from 1; a missing one, the second root, or a step past a leaf selects nothing
        assertNull(Xml.nodeAt(doc, ROOT + "/" + C_RETURN + "[3]"));
        assertNull(Xml.nodeAt(doc, ROOT + "/" + C_RETURN + "[0]"));
        assertNull(Xml.nodeAt(doc, ROOT + "/" + C_RETURN));
        assertNull(Xml.nodeAt(doc, "/resp[2]"));
        assertNull(Xml.nodeAt(doc, ROOT + "/" + C_RETURN + "[1]/@id/x"));
    }

    @Test
    void testNoNamespaceNameIsBareAndExactWins() {
        Document doc = parse("<a xmlns:p=\"urn:p\"><b>1</b><p:b>2</p:b></a>");
        Map<String, Object> projection = Xml.project(doc);
        assertEquals("/a[1]/b[1]", Xml.address(doc.getDocumentElement().getFirstChild()));
        assertEquals("1", Xml.projectionAt(projection, "/a[1]/b[1]/#text[1]"));
        assertEquals("2", Xml.projectionAt(projection, "/a[1]/{urn:p}b[1]/#text[1]"));
    }

    @Test
    void testWhitespaceRules() {
        Document doc = parse("<a>\n  <b>  </b>\n  <c xml:space=\"preserve\">\n  <d/>\n</c>\n  <e>x <f/> y</e>\n</a>");
        Map<String, Object> expected = element("a", Map.of(), false, null,
                element("b", Map.of(), false, null, "  "),
                element("c", Map.of("{http://www.w3.org/XML/1998/namespace}space", "preserve"), false, null,
                        "\n  ", element("d", Map.of(), false, null), "\n"),
                element("e", Map.of(), false, null, "x ", element("f", Map.of(), false, null), " y"));
        assertEquals(expected, Xml.project(doc));
        assertEquals("/a[1]/c[1]/#text[2]", Xml.address(Xml.nodeAt(doc, "/a[1]/c[1]/#text[2]")));
        assertNull(Xml.address(doc.getDocumentElement().getFirstChild()));
    }

    @Test
    void testUnboundTypePrefixStaysLexical() {
        Document doc = parse("<a xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:type=\"q:T\"/>");
        assertEquals("q:T", Xml.project(doc).get("type"));
        doc = parse("<a xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:type=\"T\"/>");
        assertEquals("T", Xml.project(doc).get("type"));
        doc = parse("<a xmlns=\"urn:d\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:type=\"T\"/>");
        assertEquals("{urn:d}T", Xml.project(doc).get("type"));
    }

    @Test
    void testProjectionBackToDocument() {
        Map<String, Object> projection = Xml.project(parse(FIXTURE));
        Document built = Xml.fromProjection(projection);
        assertEquals(projection, Xml.project(built));
        assertEquals(projection, Xml.project(parse(Xml.toString(built))));
        Map<String, Object> lexical = element("a", Map.of(), false, "ns0:T",
                element("{urn:n}b", Map.of(), false, "U", "1"));
        assertEquals(lexical, Xml.project(parse(Xml.toString(Xml.fromProjection(lexical)))));
    }

    @Test
    void testReadersTakeEveryAddressTheWriterEmits() {
        Document doc = parse("<r xmlns:p=\"urn:a&#x2028;b[1]\"><p:b/></r>");
        Node b = doc.getDocumentElement().getFirstChild();
        String address = Xml.address(b);
        assertEquals("/r[1]/{urn:a\u2028b[1]}b[1]", address);
        assertSame(b, Xml.nodeAt(doc, address));
        assertNotNull(Xml.projectionAt(Xml.project(doc), address));
    }

    @Test
    void testOnlyTildeZeroAndOneAreEscapes() {
        Document doc = parse("<r xmlns:p=\"urn:~2\"><p:b/></r>");
        assertEquals("/r[1]/{urn:~02}b[1]", Xml.address(doc.getDocumentElement().getFirstChild()));
        assertNotNull(Xml.nodeAt(doc, "/r[1]/{urn:~02}b[1]"));
        assertNull(Xml.nodeAt(doc, "/r[1]/{urn:~2}b[1]"));
        assertNull(Xml.projectionAt(Xml.project(doc), "/r[1]/{urn:~2}b[1]"));
        assertNull(Xml.nodeAt(doc, "/r[1]/{urn:~02}b[1]~"));
    }

    @Test
    void testEmptyCdataProjectsLikeAnEmptyElement() {
        Document doc = parse("<r><![CDATA[]]></r>");
        assertEquals(Xml.project(parse("<r/>")), Xml.project(doc));
        assertNull(Xml.address(doc.getDocumentElement().getFirstChild()));
        assertNull(Xml.nodeAt(doc, "/r[1]/#text[1]"));
    }

    @Test
    void testNilIsTheLexemeTrueOrOneUntrimmed() {
        String xsi = " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:nil=";
        assertEquals(true, Xml.project(parse("<r" + xsi + "\"1\"/>")).get("nil"));
        assertEquals(true, Xml.project(parse("<r" + xsi + "\"true\"/>")).get("nil"));
        assertEquals(false, Xml.project(parse("<r" + xsi + "\" 1 \"/>")).get("nil"));
        assertEquals(false, Xml.project(parse("<r" + xsi + "\"TRUE\"/>")).get("nil"));
    }

}
