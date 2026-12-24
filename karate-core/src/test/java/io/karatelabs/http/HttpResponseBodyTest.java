package io.karatelabs.http;

import io.karatelabs.common.ResourceType;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The converted body is a live view of the bytes: a change to it reaches them, and without one they stay as received.
 */
class HttpResponseBodyTest {

    // written as a server may, not as Karate would: spaces, a trailing zero, a duplicate key, an XML declaration
    private static final String JSON = "{ \"b\" : 1.50, \"a\" : [ 1, 2 ], \"b\" : 2 }";
    private static final String XML = "<?xml version=\"1.0\"?>\n<a >\n  <b/>\n</a>";

    private static HttpResponse response(String body, ResourceType type) {
        HttpResponse response = new HttpResponse();
        response.setBody(body, type);
        return response;
    }

    @Test
    void anUnchangedBodyKeepsItsBytes() {
        for (String body : List.of(JSON, "{\"a\":1}", "[]", " [ 1 ] ")) {
            HttpResponse response = response(body, ResourceType.JSON);
            assertNotNull(response.getBodyConverted());
            assertEquals(body, response.getBodyString());
            assertSame(response.getBodyConverted(), response.getBodyConverted());
            assertEquals(body, response.getBodyString(), "a second read");
        }
        HttpResponse xml = response(XML, ResourceType.XML);
        assertInstanceOf(Document.class, xml.getBodyConverted());
        assertEquals(XML, xml.getBodyString());
        assertEquals(XML, xml.getBodyString(), "a second read");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aChangeReachesTheBytesOnEveryRead() {
        for (String body : List.of(JSON, "{\"b\":2,\"a\":[1,2]}")) {
            HttpResponse response = response(body, ResourceType.JSON);
            Map<String, Object> converted = (Map<String, Object>) response.getBodyConverted();
            converted.put("b", 3);
            assertEquals("{\"b\":3,\"a\":[1,2]}", response.getBodyString());
            converted.remove("a");
            assertEquals("{\"b\":3}", response.getBodyString());
        }
        HttpResponse xml = response(XML, ResourceType.XML);
        ((Document) xml.getBodyConverted()).getDocumentElement().setAttribute("c", "1");
        assertTrue(xml.getBodyString().contains("c=\"1\""), xml.getBodyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aChangeAfterTheBytesWereReadReachesThem() {
        HttpResponse response = response(JSON, ResourceType.JSON);
        Map<String, Object> converted = (Map<String, Object>) response.getBodyConverted();
        assertEquals(JSON, response.getBodyString());
        converted.put("b", 3);
        assertEquals("{\"b\":3,\"a\":[1,2]}", response.getBodyString());
    }

    @Test
    void aContentTypeSetAfterTheConversionLeavesTheBytesAlone() {
        // parsed as JSON only while no type is declared
        String body = "{ a: 1 }";
        HttpResponse response = response(body, null);
        assertEquals(Map.of("a", 1), response.getBodyConverted());
        response.setContentType("text/plain");
        assertEquals(body, response.getBodyString());
    }

    @Test
    void strictParsingKeepsTheBytesToo() {
        HttpResponse response = response(JSON, ResourceType.JSON);
        response.setStrictParsing(true);
        assertInstanceOf(Map.class, response.getBodyConverted());
        assertEquals(JSON, response.getBodyString());
    }

}
