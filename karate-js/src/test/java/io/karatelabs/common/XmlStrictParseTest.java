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
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class XmlStrictParseTest {

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void testNamespaceAwareParse() {
        Document doc = Xml.parseStrict(utf8("<s:a xmlns:s=\"urn:s\"><s:b>1</s:b></s:a>"));
        Element root = doc.getDocumentElement();
        assertEquals("urn:s", root.getNamespaceURI());
        assertEquals("a", root.getLocalName());
    }

    @Test
    void testDoctypeRefused() {
        Xml.StrictParseException e = assertThrows(Xml.StrictParseException.class,
                () -> Xml.parseStrict(utf8("<!DOCTYPE a><a/>")));
        assertEquals(1, e.line);
        assertTrue(e.column > 0);
    }

    @Test
    void testExternalEntityRefused(@TempDir Path dir) throws Exception {
        Path secret = dir.resolve("secret.txt");
        Files.writeString(secret, "LEAKED");
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE a [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]><a>&x;</a>";
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(utf8(xml)));
        // the lenient parse blanks the DOCTYPE; the strict one never reads past it
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(utf8("<a>&x;</a>")));
    }

    @Test
    void testXIncludeNotProcessed(@TempDir Path dir) throws Exception {
        Path part = dir.resolve("part.xml");
        Files.writeString(part, "<b>INCLUDED</b>");
        String xml = "<a xmlns:xi=\"http://www.w3.org/2001/XInclude\"><xi:include href=\"" + part.toUri() + "\"/></a>";
        Document doc = Xml.parseStrict(utf8(xml));
        Element include = (Element) doc.getDocumentElement().getFirstChild();
        assertEquals("include", include.getLocalName());
        assertFalse(doc.getDocumentElement().getTextContent().contains("INCLUDED"));
    }

    @Test
    void testDepthBound() {
        assertNotNull(Xml.parseStrict(utf8(nested(Xml.STRICT_MAX_DEPTH))));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(utf8(nested(Xml.STRICT_MAX_DEPTH + 1))));
    }

    @Test
    void testSizeBound() {
        byte[] bytes = utf8("<a>0123456789</a>");
        assertNotNull(Xml.parseStrict(bytes, bytes.length, 10));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(bytes, bytes.length - 1, 10));
    }

    @Test
    void testEmptyAndMalformedRefused() {
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(new byte[0]));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(null));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(utf8("<a><b></a>")));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrict(utf8("{\"a\":1}")));
    }

    @Test
    void testBomUtf16() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0xFE, (byte) 0xFF});
        out.write("<a>é€</a>".getBytes(StandardCharsets.UTF_16BE));
        assertEquals("é€", Xml.parseStrict(out.toByteArray()).getDocumentElement().getTextContent());
        out.reset();
        out.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
        out.write(utf8("<a>é€</a>"));
        assertEquals("é€", Xml.parseStrict(out.toByteArray()).getDocumentElement().getTextContent());
    }

    @Test
    void testDeclaredEncoding() {
        byte[] bytes = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a>é</a>".getBytes(Charset.forName("ISO-8859-1"));
        assertEquals("é", Xml.parseStrict(bytes).getDocumentElement().getTextContent());
    }

    @Test
    void testCharacterParseIgnoresTheDeclaredEncoding() {
        Document doc = Xml.parseStrictText("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><p:a xmlns:p=\"urn:café\">é€</p:a>");
        assertEquals("urn:café", doc.getDocumentElement().getNamespaceURI());
        assertEquals("é€", doc.getDocumentElement().getTextContent());
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrictText("<!DOCTYPE a><a/>"));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrictText("<a>&x;</a>"));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrictText(nested(Xml.STRICT_MAX_DEPTH + 1)));
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrictText(""));
    }

    @Test
    void testXmlTextIsAlwaysXmlOutput() {
        Document html = Xml.parseStrict(utf8("<html><head/><body><br/>x</body></html>"));
        String text = Xml.toXmlText(html);
        assertTrue(text.contains("<br/>"), text);
        assertFalse(text.toLowerCase().contains("<meta"), text);
        assertNotNull(Xml.parseStrict(utf8(text)));
        Document xml11 = Xml.parseStrict(utf8("<?xml version=\"1.1\"?><a>&#x1;</a>"));
        assertEquals("\u0001", Xml.parseStrict(utf8(Xml.toXmlText(xml11))).getDocumentElement().getTextContent());
        assertFalse(Xml.toXmlText(Xml.parseStrict(utf8("<a/>"))).startsWith("<?xml"));
    }

    @Test
    void testLenientParseKeepsTheParserMessageOffStderr() {
        java.io.PrintStream err = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(captured, true));
        try {
            assertThrows(RuntimeException.class, () -> Xml.toXmlDoc("<r><p>&SECRET;</p></r>"));
        } finally {
            System.setErr(err);
        }
        assertFalse(captured.toString().contains("SECRET"), captured.toString());
    }

    @Test
    void testCharacterParseConsumesABomAndBoundsTheUtf8Size() {
        assertEquals("a", Xml.parseStrictText("\uFEFF<a/>").getDocumentElement().getLocalName());
        String wide = "<a>" + "é".repeat(Xml.STRICT_MAX_BYTES / 2) + "</a>";
        assertTrue(wide.length() < Xml.STRICT_MAX_BYTES);
        assertThrows(Xml.StrictParseException.class, () -> Xml.parseStrictText(wide));
    }

    static String nested(int depth) {
        return "<a>".repeat(depth) + "</a>".repeat(depth);
    }

}
