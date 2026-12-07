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
package io.karatelabs.output;

import io.karatelabs.common.ResourceType;
import io.karatelabs.common.Xml;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class LogMaskXmlNamesTest {

    static final String SECRET_A = "secret-a-5f1e";
    static final String SECRET_B = "secret-b-77c2";
    static final String KEY = "key-secret-90ad";

    static LogMask mask(Object... xmlNames) {
        return LogMask.fromMap(Map.of("xmlNames", List.of(xmlNames)));
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String body(String prefixA, String prefixB) {
        return "<" + prefixA + ":login xmlns:" + prefixA + "=\"urn:a\" xmlns:" + prefixB + "=\"urn:b\">"
                + "<" + prefixA + ":password>" + SECRET_A + "</" + prefixA + ":password>"
                + "<" + prefixB + ":password><x>" + SECRET_B + "</x></" + prefixB + ":password>"
                + "<user " + prefixA + ":key=\"" + KEY + "\" id=\"7\">bob</user>"
                + "</" + prefixA + ":login>";
    }

    @AfterEach
    void tearDown() {
        LogContext.clear();
    }

    @Test
    void testExpandedNameMasksWhateverPrefixTheWireChose() {
        LogMask mask = mask("{urn:a}password");
        for (String[] prefixes : new String[][]{{"a", "b"}, {"soap", "x1"}, {"b", "a"}}) {
            LogMask.MaskedXml result = mask.maskXml(utf8(body(prefixes[0], prefixes[1])));
            assertFalse(result.text().contains(SECRET_A), result.text());
            assertTrue(result.text().contains(SECRET_B), result.text());
            assertEquals(List.of("/{urn:a}login[1]/{urn:a}password[1]"), result.masked());
            assertNull(result.withheld());
        }
        // a default namespace on the wire is the same expanded name
        String unprefixed = "<login xmlns=\"urn:a\"><password>" + SECRET_A + "</password></login>";
        assertFalse(mask.maskBody(unprefixed).contains(SECRET_A));
    }

    @Test
    void testBareNameMasksEveryNamespace() {
        LogMask.MaskedXml result = mask("password").maskXml(utf8(body("a", "b")));
        assertFalse(result.text().contains(SECRET_A), result.text());
        assertFalse(result.text().contains(SECRET_B), result.text());
        assertTrue(result.text().contains("bob"), result.text());
        assertEquals(List.of("/{urn:a}login[1]/{urn:a}password[1]", "/{urn:a}login[1]/{urn:b}password[1]"), result.masked());
        Map<String, Object> projection = Xml.project(Xml.parseStrict(utf8(result.text())));
        for (String address : result.masked()) {
            assertEquals(List.of("***"), ((Map<?, ?>) Xml.projectionAt(projection, address)).get("children"));
        }
        assertTrue(mask("password").maskBody("<r><password>" + SECRET_A + "</password></r>").contains("<password>***</password>"));
    }

    @Test
    void testAttributeByExpandedAndBareName() {
        LogMask.MaskedXml expanded = mask("@{urn:a}key").maskXml(utf8(body("p", "q")));
        assertFalse(expanded.text().contains(KEY), expanded.text());
        assertEquals(List.of("/{urn:a}login[1]/user[1]/@{urn:a}key"), expanded.masked());
        LogMask.MaskedXml bare = mask("@key", "@id").maskXml(utf8(body("p", "q")));
        assertFalse(bare.text().contains(KEY), bare.text());
        assertFalse(bare.text().contains("\"7\""), bare.text());
        assertTrue(bare.text().contains("bob"), bare.text());
        assertEquals(List.of("/{urn:a}login[1]/user[1]/@id", "/{urn:a}login[1]/user[1]/@{urn:a}key"), bare.masked());
        // an element name does not mask an attribute of that name, nor the reverse
        assertTrue(mask("key").maskXml(utf8(body("p", "q"))).text().contains(KEY));
        assertTrue(mask("@password").maskXml(utf8(body("p", "q"))).text().contains(SECRET_A));
    }

    @Test
    void testPatternsApplyAfterNamesAndMarkTheWholeDocument() {
        LogMask mask = LogMask.fromMap(Map.of("xmlNames", List.of("password"),
                "patterns", List.of(Map.of("regex", "bob", "replacement", "B"))));
        LogMask.MaskedXml result = mask.maskXml(utf8(body("a", "b")));
        assertFalse(result.text().contains(SECRET_A));
        assertTrue(result.text().contains(">B</user>"), result.text());
        assertEquals(List.of("/"), result.masked());
    }

    @Test
    void testMalformedXmlHoldingTheValueIsWithheld() {
        LogMask mask = mask("password");
        String malformed = "<login><password>" + SECRET_A + "</password><" + SECRET_B + ">";
        LogMask.MaskedXml result = mask.maskXml(utf8(malformed));
        assertNotNull(result.withheld());
        assertEquals("malformed", result.withheld().reason());
        assertEquals(utf8(malformed).length, result.withheld().bytes());
        assertEquals(1, result.withheld().line());
        assertTrue(result.withheld().column() > 0);
        assertEquals(Map.of("withheld", "malformed", "bytes", utf8(malformed).length, "line", 1,
                "column", result.withheld().column()), result.withheld().toMap());
        assertEquals(List.of(), result.masked());
        for (String text : new String[]{result.text(), result.withheld().toString(), result.withheld().toMap().toString(),
                mask.maskBody(malformed), mask.maskBody(utf8(malformed), false)}) {
            assertFalse(text.contains(SECRET_A), text);
            assertFalse(text.contains(SECRET_B), text);
            assertFalse(text.contains("password"), text);
        }
        // a body declared XML fails closed though it does not lead with '<'
        String notXml = "password=" + SECRET_A;
        assertFalse(mask.maskBody(utf8(notXml), true).contains(SECRET_A));
        assertEquals(notXml, mask.maskBody(utf8(notXml), false));
        // a DOCTYPE is refused by the strict parse, so it is withheld too
        assertFalse(mask.maskBody("<!DOCTYPE login><login><password>" + SECRET_A + "</password></login>").contains(SECRET_A));
    }

    @Test
    void testPatternLeavingXmlUnparsableIsWithheld() {
        LogMask mask = LogMask.fromMap(Map.of("xmlNames", List.of("password"),
                "patterns", List.of(Map.of("regex", "</user>", "replacement", ""))));
        LogMask.MaskedXml result = mask.maskXml(utf8(body("a", "b")));
        assertNotNull(result.withheld());
        assertFalse(result.text().contains("bob"), result.text());
        assertFalse(result.text().contains(KEY), result.text());
    }

    @Test
    void testEncodingReadFromTheBytes() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0xFE, (byte) 0xFF});
        out.write("<a xmlns=\"urn:a\"><password>é".concat(SECRET_A).concat("</password><n>é€</n></a>")
                .getBytes(StandardCharsets.UTF_16BE));
        String text = mask("{urn:a}password").maskBody(out.toByteArray(), false);
        assertFalse(text.contains(SECRET_A), text);
        assertTrue(text.contains("é€"), text);
    }

    @Test
    void testHttpLoggerTextAndMaskXmlRedactAlike() {
        LogMask mask = LogMask.fromMap(Map.of("xmlNames", List.of("password", "@key")));
        LogContext.get().setMask(mask);
        byte[] bytes = utf8(body("s", "t"));
        HttpRequest request = new HttpRequest();
        request.setMethod("POST");
        request.setUrl("http://example.com/svc");
        request.setHeaders(Map.of("Content-Type", List.of("text/xml")));
        request.setBody(bytes);
        HttpResponse response = new HttpResponse();
        response.setRequest(request);
        response.setStatus(200);
        response.setHeaders(Map.of("Content-Type", List.of("application/xml")));
        response.setBody(bytes, ResourceType.XML);
        HttpLogger logger = new HttpLogger(LoggerFactory.getLogger("karate.test.xmlnames"));
        logger.logRequest(request);
        logger.logResponse(response);
        String log = LogContext.get().peek();
        for (String secret : new String[]{SECRET_A, SECRET_B, KEY}) {
            assertFalse(log.contains(secret), log);
        }
        String expected = mask.maskXml(bytes).text();
        assertEquals(2, log.split(Pattern.quote(expected), -1).length - 1, log);
    }

    @Test
    void testWithoutXmlNamesAnXmlBodyIsUnchanged() {
        LogMask mask = LogMask.fromMap(Map.of("patterns", List.of(Map.of("regex", "bob", "replacement", "B"))));
        assertFalse(mask.hasXmlNames());
        String xml = body("a", "b");
        assertEquals(xml.replace("bob", "B"), mask.maskBody(xml));
        assertEquals(xml.replace("bob", "B"), mask.maskBody(utf8(xml), true));
        assertEquals("<a><b>", LogMask.DEFAULT.maskBody(utf8("<a><b>"), true));
    }

    @Test
    void testConfigShape() {
        LogMask mask = LogMask.fromMap(Map.of("defaults", false, "xmlNames", List.of("p:password", "{urn:a", "@{urn:a}key", "token")));
        assertNotNull(mask);
        assertTrue(mask.hasXmlNames());
        assertEquals("0 headers, 0 jsonPaths, 2 xmlNames, 0 patterns", mask.describe());
        assertEquals("4 headers, 0 jsonPaths, 0 patterns", LogMask.DEFAULT.describe());
        assertEquals("", mask.maskBody(new byte[0], true));
    }

    static byte[] withBom(byte[] bom, String text, java.nio.charset.Charset charset) {
        byte[] body = text.getBytes(charset);
        byte[] out = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, out, 0, bom.length);
        System.arraycopy(body, 0, out, bom.length, body.length);
        return out;
    }

    @Test
    void testAttributeOutsideTheProjectionIsMaskedUnderItsElement() {
        String xml = "<r xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:schemaLocation=\"urn:a " + SECRET_A + "\"/>";
        LogMask.MaskedXml result = mask("@schemaLocation").maskXml(utf8(xml));
        assertFalse(result.text().contains(SECRET_A), result.text());
        assertEquals(List.of("/r[1]"), result.masked());
        assertFalse(mask("@{http://www.w3.org/2001/XMLSchema-instance}schemaLocation").maskBody(xml).contains(SECRET_A));
    }

    @Test
    void testDecodedTextIsParsedAsCharacters() {
        String xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><p:a xmlns:p=\"urn:café\"><p:password>" + SECRET_A + "</p:password></p:a>";
        String text = mask("{urn:café}password").maskBody(xml);
        assertFalse(text.contains(SECRET_A), text);
        LogMask.MaskedXml result = mask("{urn:café}password").maskXml(xml);
        assertEquals(List.of("/{urn:café}a[1]/{urn:café}password[1]"), result.masked());
    }

    @Test
    void testXmlIsAnXmlMediaTypeOrALeadingAngleBracketAfterTheBom() {
        assertTrue(LogMask.isXmlMediaType("text/xml"));
        assertTrue(LogMask.isXmlMediaType("application/xml; charset=UTF-8"));
        assertTrue(LogMask.isXmlMediaType("application/soap+xml; action=\"urn:x\""));
        assertTrue(LogMask.isXmlMediaType("image/svg+XML"));
        assertFalse(LogMask.isXmlMediaType("text/plain"));
        assertFalse(LogMask.isXmlMediaType("application/xml-dtd"));
        assertFalse(LogMask.isXmlMediaType(null));
        LogMask mask = mask("password");
        String plain = "password " + SECRET_A;
        assertFalse(mask.maskBody(utf8(plain), LogMask.isXmlMediaType("image/svg+xml")).contains(SECRET_A));
        String xml = "<r><password>" + SECRET_A + "</password></r>";
        assertFalse(mask.maskBody(withBom(new byte[]{0, 0, (byte) 0xFE, (byte) 0xFF}, xml, java.nio.charset.Charset.forName("UTF-32BE")), false).contains(SECRET_A));
        assertFalse(mask.maskBody(withBom(new byte[]{(byte) 0xFF, (byte) 0xFE, 0, 0}, xml, java.nio.charset.Charset.forName("UTF-32LE")), false).contains(SECRET_A));
        assertFalse(mask.maskBody(withBom(new byte[]{(byte) 0xFF, (byte) 0xFE}, xml, StandardCharsets.UTF_16LE), false).contains(SECRET_A));
        // whitespace before the '<' is not skipped, and a BOM alone is not XML
        assertEquals(" <html><br>", mask.maskBody(utf8(" <html><br>"), false));
        assertEquals(" <html><br>", mask.maskBody(" <html><br>"));
        byte[] utf16Plain = withBom(new byte[]{(byte) 0xFE, (byte) 0xFF}, "plain", StandardCharsets.UTF_16BE);
        assertFalse(mask.maskBody(utf16Plain, false).contains("withheld"));
    }

    @Test
    void testHttpLoggerClassifiesByTheMediaType() {
        LogContext.get().setMask(mask("password"));
        HttpRequest request = new HttpRequest();
        request.setMethod("GET");
        request.setUrl("http://example.com/img");
        HttpResponse response = new HttpResponse();
        response.setRequest(request);
        response.setStatus(200);
        response.setHeaders(Map.of("Content-Type", List.of("image/svg+xml")));
        response.setBody(utf8("password=" + SECRET_A), ResourceType.SVG);
        new HttpLogger(LoggerFactory.getLogger("karate.test.xmlnames")).logResponse(response);
        String log = LogContext.get().peek();
        assertFalse(log.contains(SECRET_A), log);
        assertTrue(log.contains("withheld"), log);
    }

    @Test
    void testSerialisationIsXmlWhateverTheRoot() {
        String html = "<html><head/><body><br/><password>" + SECRET_A + "</password></body></html>";
        LogMask.MaskedXml result = mask("password").maskXml(utf8(html));
        assertNull(result.withheld(), result.text());
        assertTrue(result.text().contains("<br/>"), result.text());
        assertNotNull(Xml.parseStrict(utf8(result.text())));
        LogMask.MaskedXml xml11 = mask("password").maskXml(utf8("<?xml version=\"1.1\"?><r>&#x1;<password>" + SECRET_A + "</password></r>"));
        assertNull(xml11.withheld(), xml11.text());
        assertFalse(xml11.text().contains(SECRET_A));
    }

    @Test
    void testPatternBreakingXmlIsWithheldWithoutXmlNames() {
        LogMask mask = LogMask.fromMap(Map.of("patterns", List.of(Map.of("regex", SECRET_A, "replacement", "<"))));
        String xml = "<r>" + SECRET_A + "</r>";
        LogMask.MaskedXml result = mask.maskXml(utf8(xml));
        assertNotNull(result.withheld());
        assertEquals(List.of("/"), result.masked());
        for (String text : new String[]{mask.maskBody(xml), mask.maskBody(utf8(xml), false), mask.maskBody(utf8(xml), true)}) {
            assertFalse(text.contains(SECRET_A), text);
            assertTrue(text.contains("withheld"), text);
        }
        // unchanged text is never reparsed, so malformed XML a pattern does not touch passes as before
        assertEquals("<r><b></r>", mask.maskBody("<r><b></r>"));
        assertEquals(List.of(), mask.maskXml(utf8("<r><b></r>")).masked());
        // a pattern that keeps the XML well-formed marks the whole document
        LogMask safe = LogMask.fromMap(Map.of("patterns", List.of(Map.of("regex", SECRET_A, "replacement", "x"))));
        assertEquals("<r>x</r>", safe.maskBody(xml));
        assertEquals(List.of("/"), safe.maskXml(utf8(xml)).masked());
    }

    @Test
    void testPatternBreakingMaskedXmlCarriesTheWholeDocumentMarker() {
        LogMask mask = LogMask.fromMap(Map.of("xmlNames", List.of("password"),
                "patterns", List.of(Map.of("regex", "</user>", "replacement", ""))));
        LogMask.MaskedXml result = mask.maskXml(utf8(body("a", "b")));
        assertNotNull(result.withheld());
        assertEquals(List.of("/"), result.masked());
    }

    @Test
    void testResponseConversionKeepsTheParserMessageOut() {
        ch.qos.logback.classic.Logger utils = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(io.karatelabs.http.HttpUtils.class);
        ch.qos.logback.classic.Level level = utils.getLevel();
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        utils.addAppender(appender);
        utils.setLevel(ch.qos.logback.classic.Level.TRACE);
        java.io.PrintStream err = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(captured, true));
        String raw = "<r><password>&" + SECRET_A.replace("-", "") + ";</password></r>";
        Object converted;
        try {
            converted = io.karatelabs.http.HttpUtils.fromBytes(utf8(raw), false, ResourceType.XML);
        } finally {
            System.setErr(err);
            utils.setLevel(level);
            utils.detachAppender(appender);
        }
        assertEquals(raw, converted);
        String secret = SECRET_A.replace("-", "");
        assertFalse(captured.toString().contains(secret), captured.toString());
        for (ch.qos.logback.classic.spi.ILoggingEvent event : appender.list) {
            assertFalse(event.getFormattedMessage().contains(secret), event.getFormattedMessage());
        }
    }

    @Test
    void testErrorStatusWarningIsMasked() {
        io.karatelabs.http.HttpServer server = io.karatelabs.http.HttpServer.start(0, request -> {
            HttpResponse response = HttpResponse.xml("<r><password>" + SECRET_A + "</password></r>");
            response.setStatus(400);
            return response;
        });
        List<String> lines = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        LogContext.get().setMask(mask("password"));
        LogContext.get().setHttpLogFilter(line -> {
            lines.add(line);
            return line;
        });
        try (io.karatelabs.http.Http http = io.karatelabs.http.Http.to("http://localhost:" + server.getPort())) {
            http.get();
        } finally {
            server.stop();
            LogContext.get().setHttpLogFilter(null);
        }
        List<String> warnings = lines.stream().filter(l -> l.startsWith("http response code: 400")).toList();
        assertEquals(1, warnings.size(), lines::toString);
        assertFalse(warnings.getFirst().contains(SECRET_A), warnings.getFirst());
        assertTrue(warnings.getFirst().contains("<password>***</password>"), warnings.getFirst());
    }

    @Test
    void testXmlTypedJsonKeepsItsJsonPaths() {
        LogMask mask = LogMask.fromMap(Map.of("jsonPaths", List.of("$..password")));
        String json = "{\"password\":\"" + SECRET_A + "\"}";
        String text = mask.maskBody(utf8(json), true);
        assertFalse(text.contains(SECRET_A), text);
        assertEquals(mask.maskBody(json), text);
        assertNull(mask.maskXml(utf8(json)).withheld());
    }

    @Test
    void testErrorStatusWarningIsScopedByTheRequestUrl() {
        io.karatelabs.http.HttpServer server = io.karatelabs.http.HttpServer.start(0, request -> {
            HttpResponse response = HttpResponse.xml("<r><password>" + SECRET_A + "</password></r>");
            response.setStatus(400);
            return response;
        });
        io.karatelabs.js.JavaCallable privateOnly = (ctx, args) -> String.valueOf(args[0]).contains("/private");
        LogContext.get().setMask(LogMask.fromMap(Map.of("xmlNames", List.of("password"), "enableForUri", privateOnly)));
        List<String> lines = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        LogContext.get().setHttpLogFilter(line -> {
            lines.add(line);
            return line;
        });
        try (io.karatelabs.http.Http http = io.karatelabs.http.Http.to("http://localhost:" + server.getPort())) {
            http.path("private").get();
        } finally {
            server.stop();
            LogContext.get().setHttpLogFilter(null);
        }
        List<String> warnings = lines.stream().filter(l -> l.startsWith("http response code: 400")).toList();
        assertEquals(1, warnings.size(), lines::toString);
        assertFalse(warnings.getFirst().contains(SECRET_A), warnings.getFirst());
    }

    @Test
    void testBomLessUtf16And32AreXmlLeading() {
        LogMask mask = mask("password");
        String xml = "<r><password>" + SECRET_A + "</password></r>";
        for (java.nio.charset.Charset charset : new java.nio.charset.Charset[]{StandardCharsets.UTF_16BE, StandardCharsets.UTF_16LE,
                java.nio.charset.Charset.forName("UTF-32BE"), java.nio.charset.Charset.forName("UTF-32LE")}) {
            String text = mask.maskBody(xml.getBytes(charset), false);
            assertTrue(text.equals("<r><password>***</password></r>") || text.contains("withheld"), charset + ": " + text);
        }
        byte[] declared = ("<?xml version=\"1.0\" encoding=\"UTF-16BE\"?>" + xml).getBytes(StandardCharsets.UTF_16BE);
        assertEquals("<r><password>***</password></r>", mask.maskBody(declared, false));
    }

    @Test
    void testFourArgumentLogBodyTakesXmlFromTheResourceType() {
        StringBuilder sb = new StringBuilder();
        new HttpLogger(LoggerFactory.getLogger("karate.test.xmlnames")).logBody(sb, utf8("password=" + SECRET_A), ResourceType.XML, mask("password"));
        assertFalse(sb.toString().contains(SECRET_A), sb.toString());
        assertTrue(sb.toString().contains("withheld"), sb.toString());
    }

    @Test
    void testBomPrefixedTextReparsesAfterASafePattern() {
        LogMask mask = LogMask.fromMap(Map.of("patterns", List.of(Map.of("regex", SECRET_A, "replacement", "REDACTED"))));
        String xml = "\uFEFF<r>" + SECRET_A + "</r>";
        LogMask.MaskedXml result = mask.maskXml(xml);
        assertNull(result.withheld(), result.text());
        assertEquals(List.of("/"), result.masked());
        String fromBytes = mask.maskBody(withBom(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, "<r>" + SECRET_A + "</r>", StandardCharsets.UTF_8), false);
        assertFalse(fromBytes.contains("withheld"), fromBytes);
        assertTrue(fromBytes.contains("REDACTED"), fromBytes);
    }

    @Test
    void testXml11AddressesResolveInTheMaskedText() {
        String xml = "<?xml version=\"1.1\"?><r xmlns:p=\"urn:a&#x2028;b\"><p:password>" + SECRET_A + "</p:password></r>";
        LogMask.MaskedXml result = mask("password").maskXml(utf8(xml));
        assertFalse(result.text().contains(SECRET_A), result.text());
        assertEquals(List.of("/r[1]/{urn:a\u2028b}password[1]"), result.masked());
        if (result.withheld() == null) {
            assertNotNull(Xml.nodeAt(Xml.parseStrictText(result.text()), result.masked().getFirst()), result.text());
        }
        LogMask.MaskedXml plain = mask("password").maskXml(utf8("<?xml version=\"1.1\"?><r><password>" + SECRET_A + "</password></r>"));
        assertNull(plain.withheld(), plain.text());
        assertNotNull(Xml.nodeAt(Xml.parseStrictText(plain.text()), plain.masked().getFirst()));
    }

    @Test
    void testNameMaskedAddressesSurviveAPattern() {
        LogMask mask = LogMask.fromMap(Map.of("xmlNames", List.of("Action"),
                "patterns", List.of(Map.of("regex", "bob", "replacement", "B"))));
        String xml = "<e xmlns:w=\"urn:w\"><w:Action>" + SECRET_A + "</w:Action><user>bob</user></e>";
        LogMask.MaskedXml result = mask.maskXml(utf8(xml));
        assertEquals(List.of("/"), result.masked());
        assertEquals(List.of("/e[1]/{urn:w}Action[1]"), result.named());
        LogMask breaking = LogMask.fromMap(Map.of("xmlNames", List.of("Action"),
                "patterns", List.of(Map.of("regex", "</user>", "replacement", ""))));
        LogMask.MaskedXml withheld = breaking.maskXml(utf8(xml));
        assertNotNull(withheld.withheld());
        assertEquals(List.of("/"), withheld.masked());
        assertEquals(List.of("/e[1]/{urn:w}Action[1]"), withheld.named());
        LogMask.MaskedXml noPattern = mask("Action").maskXml(utf8(xml));
        assertEquals(noPattern.masked(), noPattern.named());
        assertEquals(List.of(), LogMask.fromMap(Map.of("patterns", List.of(Map.of("regex", "bob", "replacement", "B"))))
                .maskXml(utf8(xml)).named());
    }

    @Test
    void testPatternsReadXmlInItsOwnEncoding() {
        LogMask mask = LogMask.fromMap(Map.of("patterns", List.of(Map.of("regex", "secret-7781|café", "replacement", "***"))));
        String xml = "<r>secret-7781</r>";
        List<byte[]> bodies = List.of(
                withBom(new byte[]{(byte) 0xFF, (byte) 0xFE}, xml, StandardCharsets.UTF_16LE),
                withBom(new byte[]{(byte) 0xFE, (byte) 0xFF}, xml, StandardCharsets.UTF_16BE),
                xml.getBytes(StandardCharsets.UTF_16BE),
                xml.getBytes(StandardCharsets.UTF_16LE),
                xml.getBytes(java.nio.charset.Charset.forName("UTF-32BE")),
                withBom(new byte[]{(byte) 0xFF, (byte) 0xFE, 0, 0}, xml, java.nio.charset.Charset.forName("UTF-32LE")),
                withBom(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, xml, StandardCharsets.UTF_8));
        for (byte[] body : bodies) {
            LogMask.MaskedXml result = mask.maskXml(body);
            assertEquals("<r>***</r>", result.text());
            assertEquals(List.of("/"), result.masked());
            assertEquals("<r>***</r>", mask.maskBody(body, false));
        }
        byte[] latin1 = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><r>café</r>".getBytes(StandardCharsets.ISO_8859_1);
        assertEquals("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><r>***</r>", mask.maskBody(latin1, true));
        byte[] untouched = withBom(new byte[]{(byte) 0xFF, (byte) 0xFE}, "<r>plain</r>", StandardCharsets.UTF_16LE);
        assertEquals("<r>plain</r>", mask.maskXml(untouched).text());
        LogContext.get().setMask(mask);
        StringBuilder sb = new StringBuilder();
        new HttpLogger(LoggerFactory.getLogger("karate.test.xmlnames")).logBody(sb, bodies.getFirst(), ResourceType.XML, mask);
        assertEquals("<r>***</r>\n", sb.toString());
    }

    @Test
    void testDeclaredEncodingIsReadThroughTheWholeDeclaration() {
        LogMask mask = LogMask.fromMap(Map.of("patterns", List.of(Map.of("regex", "café-7781", "replacement", "***"))));
        String declaration = "<?xml version=\"1.0\"" + " ".repeat(256) + "encoding=\"ISO-8859-1\"?>";
        byte[] body = (declaration + "<r>café-7781</r>").getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(declaration + "<r>***</r>", mask.maskBody(body, true));
    }

}
