package io.karatelabs.common;

import io.karatelabs.match.Match;
import io.karatelabs.match.Result;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class JsonTest {

    static final Logger logger = LoggerFactory.getLogger(JsonTest.class);

    private void match(Json json, String expected) {
        Result mr = Match.evaluate(json.value(), null, null)._equals(expected);
        assertTrue(mr.pass, mr.message);
    }

    @Test
    void testParsingParentAndLeafName() {
        assertEquals(Pair.of("", "$"), Json.toParentAndLeaf("$"));
        assertEquals(Pair.of("$", "foo"), Json.toParentAndLeaf("$.foo"));
        // leading bracket-quoted segment is unwrapped to a bare key — required by
        // Jayway's doc.put contract. Also normalises `.foo` and
        // `['foo']` to the same leaf shape.
        assertEquals(Pair.of("$", "foo"), Json.toParentAndLeaf("$['foo']"));
        assertEquals(Pair.of("$.foo", "bar"), Json.toParentAndLeaf("$.foo.bar"));
        assertEquals(Pair.of("$.foo", "bar"), Json.toParentAndLeaf("$.foo['bar']"));
        assertEquals(Pair.of("$.foo", "bar[0]"), Json.toParentAndLeaf("$.foo.bar[0]"));
        assertEquals(Pair.of("$.foo", "bar[0]"), Json.toParentAndLeaf("$.foo['bar'][0]"));
        assertEquals(Pair.of("$.foo[2]", "bar[0]"), Json.toParentAndLeaf("$.foo[2].bar[0]"));
        assertEquals(Pair.of("$.foo[2]", "bar[0]"), Json.toParentAndLeaf("$.foo[2]['bar'][0]"));
        assertEquals(Pair.of("$.foo[2]", "bar"), Json.toParentAndLeaf("$.foo[2].bar"));
        assertEquals(Pair.of("$.foo[2]", "bar"), Json.toParentAndLeaf("$.foo[2]['bar']"));
    }

    @Test
    void testSetAndRemove() {
        Json json = Json.object();
        match(json, "{}");
        assertTrue(json.pathExists("$"));
        assertFalse(json.pathExists("$.foo"));
        json.set("foo", "bar");
        match(json, "{ foo: 'bar' }");
        assertTrue(json.pathExists("$.foo"));
        assertFalse(json.pathExists("bar.baz"));
        assertFalse(json.pathExists("bar"));
        json.set("bar.baz", "ban");
        match(json, "{ foo: 'bar', bar: { baz: 'ban' } }");
        json.remove("foo");
        match(json, "{ bar: { baz: 'ban' } }");
        json.remove("bar.baz");
        match(json, "{ bar: { } }");
        json.remove("bar");
        match(json, "{}");
        json.set("foo.bar", "[1, 2]");
        match(json, "{ foo: { bar: [1, 2] } }");
        json.set("foo.bar[0]", 9);
        match(json, "{ foo: { bar: [9, 2] } }");
        json.set("foo.bar[]", 8);
        match(json, "{ foo: { bar: [9, 2, 8] } }");
        json.remove("foo.bar[0]");
        match(json, "{ foo: { bar: [2, 8] } }");
        json.remove("foo.bar[1]");
        match(json, "{ foo: { bar: [2] } }");
        json.remove("foo.bar");
        match(json, "{ foo: {} }");
        json.remove("foo");
        match(json, "{}");
        json = Json.of("[]");
        match(json, "[]");
        json.set("$[0].foo", "[1, 2]");
        match(json, "[{ foo: [1, 2] }]");
        json.set("$[1].foo", "[3, 4]");
        match(json, "[{ foo: [1, 2] }, { foo: [3, 4] }]");
        json.remove("$[0]");
        match(json, "[{ foo: [3, 4] }]");
        json = Json.object().set("$.foo[]", "a");
        match(json, "{ foo: ['a'] }");
    }

    @Test
    void testSetNestedObject() {
        Json json = Json.of("{ name: 'Wild', kitten: null }");
        json.set("$.kitten.name", "Bob");
        match(json, "{ name: 'Wild', kitten: { name: 'Bob' } }");
    }

    @Test
    void testSetNestedArray() {
        Json json = Json.of("[]");
        json.set("$[0].name.first", "Bob");
        match(json, "[{ name: { first: 'Bob' } }]");
    }

    @Test
    void testSetMultipleNestedArray() {
        Json json = Json.object();
        json.set("first.second[0].third[0].fourth[0]", "hello");
        match(json, "{ first :{ second :[{ third :[{ fourth :[ hello ]}]}]}}");
        json.set("first.fifth[0].sixth[1].seventh[2]", "hello");
        match(json, "{ first :{ second :[{ third :[{ fourth :[ 'hello' ]}]}], fifth :[{ sixth :[null,{ seventh :[null,null, hello ]}]}]}}");
    }

    @Test
    void testJsonApi() {
        Json json = Json.of("{ a: 1, b: { c: 2 } }");
        assertEquals(2, (int) json.get("b.c"));
        assertEquals(2, (int) json.getOptional("b.c").get());
        assertNull(json.get("b.d", null));
        assertEquals(3, (int) json.get("b.d", 3));
        try {
            json.getOptional("b.d").get();
            fail("expected exception");
        } catch (Exception e) {
            assertInstanceOf(NoSuchElementException.class, e);
        }
    }

    @Test
    void testGetAsJson() {
        Json json = Json.of("{ a: { b: [1, 2], c: { d: 1, e: 2 } } }");
        Json child1 = json.getJson("a.b");
        assertTrue(child1.isArray());
        assertEquals(Arrays.asList(1, 2), child1.asList());
        Json child2 = json.getJson("a.c");
        assertFalse(child2.isArray());
        Map expected = Json.of("{ d: 1, e: 2 }").asMap();
        assertEquals(expected, child2.asMap());
    }

    @Test
    void testGetAsJava() {
        Map<String, Object> map = Json.of("{ a: 1 }").value();
        assertEquals(map, Collections.singletonMap("a", 1));
        List<Object> list = Json.of("[ 1, 2 ]").value();
        assertEquals(list, Arrays.asList(1, 2));
    }

    @Test
    void testJsonParseStrict() {
        Exception e = assertThrows(RuntimeException.class, () -> {
            Json.parseStrict("{ hello: 'world' }");
        });
        assertTrue(e.getMessage().startsWith("invalid json"));
        Object o = Json.parseStrict("""
                    { "hello": "world" }
                """);
        assertEquals(Map.of("hello", "world"), o);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testJsonParseStrictKeepOrder() {
        String json = """
                { "z": 1, "a": 2, "m": 3 }
                """;
        Map<String, Object> ordered = (Map<String, Object>) Json.parseStrict(json, true);
        // Verify order is preserved (z, a, m - not alphabetically sorted)
        List<String> keys = new ArrayList<>(ordered.keySet());
        assertEquals(Arrays.asList("z", "a", "m"), keys);
    }

    @Test
    void testJsonParseLenient() {
        // Lenient accepts unquoted keys and single quotes
        Object o = Json.parseLenient("{ hello: 'world' }");
        assertEquals(Map.of("hello", "world"), o);
        // Still throws on truly invalid JSON
        Exception e = assertThrows(RuntimeException.class, () -> {
            Json.parseLenient("not json at all");
        });
        assertTrue(e.getMessage().startsWith("invalid json"));
    }

    @Test
    void testJsonStringifyStrict() {
        Object o = Json.of("{redirect:{url:'/index'}}").value();
        String s = Json.stringifyStrict(o);
        assertEquals("{\"redirect\":{\"url\":\"/index\"}}", s);
    }

    @Test
    void testJsonFormat() {
        Object o = Json.of("{redirect:{url:'/index'}}").value();
        String s = StringUtils.formatJson(o, false, false, false);
        // ES6-compliant compact JSON (no spaces)
        assertEquals("{\"redirect\":{\"url\":\"/index\"}}", s);
    }

    @Test
    void testJsonCircularReferences() {
        Map<String, Object> map1 = new HashMap<>();
        Map<String, Object> map2 = new HashMap<>();
        map2.put("b", map1);
        map1.put("a", map2);
        Object o = Json.copy(map1, true, true);
        String s = Json.stringifyStrict(o);
        assertEquals("{\"a\":{\"b\":\"#java.util.HashMap\"}}", s);
    }

    @Test
    void testStringifyStrictByteAndCharArrays() {
        // json-smart lacks writers for byte[] and char[] - its generic ArrayWriter
        // crashed on both with a ClassCastException to Object[]
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("bytes", "hi".getBytes());
        map.put("chars", new char[]{'h', 'i'});
        assertEquals("{\"bytes\":[104,105],\"chars\":[\"h\",\"i\"]}", Json.stringifyStrict(map));
        assertEquals("[[104,105]]", Json.stringifyStrict(List.of("hi".getBytes())));
    }

    @Test
    void testBothSerializersAgreeOnArrays() {
        // there are two JSON writers in play — this json-smart one (match messages, request
        // bodies) and StringUtils.formatJson (print, karate.pretty, the callSingle disk cache).
        // An array rendered as its JVM identity by one and as a JSON array by the other is how
        // a byte[] came to be written into the disk cache as "[B@1a2b3c"
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("bytes", new byte[]{1, -2});
        map.put("chars", new char[]{'h', 'i'});
        map.put("shorts", new short[]{3, 4});
        map.put("ints", new int[]{5, 6});
        map.put("longs", new long[]{7L, 8L});
        map.put("floats", new float[]{1.5f});
        map.put("doubles", new double[]{2.5});
        map.put("bools", new boolean[]{true, false});
        map.put("strings", new String[]{"a", null});
        map.put("objects", new Object[]{null, 1, "two", List.of(3), new byte[]{9}});
        map.put("empty", new int[0]);
        map.put("nested", new byte[][]{{1}, {2, 3}});
        assertEquals(Json.stringifyStrict(map), StringUtils.formatJson(map, false, false, false));
    }

    @Test
    void testBothSerializersAgreeOnDates() {
        // json-smart walked dates as beans: a LocalDate failed bytecode verification (a match or
        // request body holding one crashed), an Instant wrote {}, a java.util.Date its toString
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("localDate", java.time.LocalDate.of(2026, 10, 26));
        map.put("localDateTime", java.time.LocalDateTime.of(2026, 10, 26, 9, 30));
        map.put("instant", java.time.Instant.parse("2026-10-26T21:19:40.123Z"));
        map.put("zoned", java.time.ZonedDateTime.parse("2026-10-26T09:30:00+05:30[Asia/Kolkata]"));
        map.put("offset", java.time.OffsetDateTime.parse("2026-10-26T09:30:00+05:30"));
        map.put("localTime", java.time.LocalTime.of(9, 30));
        map.put("date", new Date(0));
        map.put("timestamp", new java.sql.Timestamp(0));
        map.put("sqlDate", new java.sql.Date(0));
        String json = Json.stringifyStrict(map);
        assertEquals(json, StringUtils.formatJson(map, false, false, false));
        assertTrue(json.contains("\"localDate\":\"2026-10-26\""), json);
        assertTrue(json.contains("\"instant\":\"2026-10-26T21:19:40.123Z\""), json);
        assertTrue(json.contains("\"date\":\"1970-01-01T00:00:00.000Z\""), json);
        assertTrue(json.contains("\"timestamp\":\"1970-01-01T00:00:00.000Z\""), json);
    }

    @Test
    void testMatchOnMapHoldingJavaDates() {
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("day", java.time.LocalDate.of(2026, 10, 26));
        actual.put("at", java.time.Instant.parse("2026-10-26T21:19:40.123Z"));
        Map<String, Object> expected = new LinkedHashMap<>(actual);
        Result result = Match.evaluate(actual, null, null)._equals(expected);
        assertTrue(result.pass, result.message);
        // a failing match renders the dates in its message instead of crashing on them
        expected.put("day", java.time.LocalDate.of(2026, 10, 27));
        result = Match.evaluate(actual, null, null)._equals(expected);
        assertFalse(result.pass);
        assertTrue(result.message.contains("\"day\":\"2026-10-26\""), result.message);
    }

    @Test
    void testStringifyStrictBreaksCyclesThroughArrays() {
        // a cycle whose back-edge sits inside an Object[] was invisible to the
        // Map/List-only cycle walk, so json-smart recursed to StackOverflowError
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("name", "test");
        obj.put("arr", new Object[]{obj});
        String s = Json.stringifyStrict(obj);
        assertEquals("{\"name\":\"test\",\"arr\":[\"#java.util.LinkedHashMap\"]}", s);
    }

    @Test
    void testStringifyStrictBreaksCyclesAutomatically() {
        // regression: json-smart's writer has no cycle guard,
        // a self-referencing Map crashed stringifyStrict with StackOverflowError.
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("name", "test");
        obj.put("self", obj);
        String s = Json.stringifyStrict(obj);
        assertEquals("{\"name\":\"test\",\"self\":\"#java.util.LinkedHashMap\"}", s);
    }

    @Test
    void testStringifyStrictBreaksListCycles() {
        List<Object> list = new ArrayList<>();
        list.add(1);
        list.add(list);
        String s = Json.stringifyStrict(list);
        assertEquals("[1,\"#java.util.ArrayList\"]", s);
    }

    @Test
    void testToBytesBreaksCycles() {
        // same hole as stringifyStrict — toBytes also fed JSONValue.toJSONString directly.
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("k", "v");
        obj.put("self", obj);
        byte[] bytes = Json.toBytes(obj);
        assertEquals("{\"k\":\"v\",\"self\":\"#java.util.LinkedHashMap\"}", new String(bytes));
    }

    @Test
    void testStringifyMapWithNestedXmlNode() {
        // a Map whose value is a DOM node — the shape an XML HTTP response takes when it lands in
        // an eval/MCP result. json-smart's reflective bean writer blows up on a xerces DOM node
        // (JPMS: java.xml does not export the internal DOM impl) — Json must render it as XML text.
        org.w3c.dom.Node node = Xml.toXmlDoc("<teError><errorMessage>401 Not Authorized</errorMessage></teError>");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("status", 401);
        map.put("response", node);
        String json = Json.stringifyStrict(map);
        assertTrue(json.contains("\"status\":401"), json);
        assertTrue(json.contains("401 Not Authorized"), json);
        // round-trips as valid JSON (the node became a JSON string value, not a crash)
        Object reparsed = Json.of(json).value();
        assertTrue(reparsed instanceof Map);
    }

    @Test
    void testToBytesMapWithNestedXmlNode() {
        org.w3c.dom.Node node = Xml.toXmlDoc("<a><b>hi</b></a>");
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("body", node);
        String json = new String(Json.toBytes(map));
        assertTrue(json.contains("hi"), json);
        assertTrue(Json.of(json).value() instanceof Map);
    }

    @Test
    void testJsonOfNullThrows() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> {
            Json.of(null);
        });
        assertTrue(e.getMessage().contains("must not be null"));
    }

    @Test
    void testJsonOfEmptyStringThrows() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> {
            Json.of("");
        });
        assertTrue(e.getMessage().contains("must not be empty or blank"));
    }

    @Test
    void testJsonOfBlankStringThrows() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> {
            Json.of("   ");
        });
        assertTrue(e.getMessage().contains("must not be empty or blank"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void pathReadsAnXmlMapByTheKeysItHasNow() {
        Map<String, Object> root = (Map<String, Object>) ((Map<String, Object>) Xml.toObject(Xml.toXmlDoc(
                "<r xmlns:p=\"urn:p\"><p:x>3</p:x></r>"))).get("r");
        Map<String, Object> part = (Map<String, Object>) root.get("_");
        assertEquals("3", Json.readPath(part, "$.x"));
        assertEquals("3", Json.readPath(root, "$.x"));
        part.keySet().remove("p:x");
        part.putAll(Map.of("q:x", "4"));
        assertEquals("4", Json.readPath(part, "$.x"));
        assertEquals(List.of("4"), Json.readPath(root, "$..x"));
        // a map that only looks like one XML converts to is read by its own keys
        Map<String, Object> json = new LinkedHashMap<>(Map.of("p:x", "3"));
        assertThrows(com.jayway.jsonpath.PathNotFoundException.class, () -> Json.readPath(json, "$.x"));
    }

}
