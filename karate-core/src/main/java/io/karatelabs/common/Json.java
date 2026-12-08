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

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import com.jayway.jsonpath.spi.json.JsonSmartJsonProvider;
import net.minidev.json.JSONStyle;
import net.minidev.json.JSONValue;
import net.minidev.json.parser.JSONParser;
import net.minidev.json.reader.JsonWriterI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Node;

import java.util.*;
import java.util.regex.Pattern;

import static net.minidev.json.JSONValue.defaultReader;

public class Json {

    private static final Logger logger = LoggerFactory.getLogger(Json.class);

    static {
        // json-smart's reflective bean writer (BeansWriterASM) cannot serialize a xerces DOM node on
        // JDK 21+: java.xml does not export its internal DOM impl to the unnamed module, so it throws
        // IllegalAccessError. A DOM node reaches the writer whenever an XML HTTP response is nested in
        // an eval/MCP/report result Map. Render any org.w3c.dom.Node as its XML text — consistent with
        // toBytes' top-level Node branch — instead of letting the bean writer blow up on it.
        JSONValue.defaultWriter.registerWriterInterfaceFirst(Node.class, new JsonWriterI<Node>() {
            @Override
            public <E extends Node> void writeJSONString(E node, Appendable out, JSONStyle style) throws java.io.IOException {
                JSONValue.writeJSONString(Xml.toString(node), out, style);
            }
        });
        // json-smart has dedicated writers for most primitive arrays (int[], long[], double[], ...)
        // but not byte[] or char[], which fall through to the generic ArrayWriter and its unchecked
        // (Object[]) cast — a ClassCastException whenever either is nested in a Map or List being
        // serialized (print, match failure messages, JSON request bodies). Render them the way their
        // boxed-element List equivalents would serialize: numbers for byte[] (unsigned, as a JS
        // Uint8Array reads them and as StringUtils.formatJson writes them), strings for char[].
        JSONValue.registerWriter(byte[].class, new JsonWriterI<Object>() {
            @Override
            public <E> void writeJSONString(E value, Appendable out, JSONStyle style) throws java.io.IOException {
                byte[] bytes = (byte[]) value;
                out.append('[');
                for (int i = 0; i < bytes.length; i++) {
                    if (i > 0) out.append(',');
                    out.append(Integer.toString(bytes[i] & 0xFF));
                }
                out.append(']');
            }
        });
        // json-smart's bean writer walks dates as beans: a LocalDate fails ASM bytecode verification
        // (VerifyError, so a match or request body holding one crashes), an Instant writes {}, and a
        // java.util.Date its zone-dependent toString. Write them as JSON.stringify does: java.util.Date
        // (and java.sql subclasses) as Date.prototype.toISOString, java.time as its ISO toString.
        JsonWriterI<java.util.Date> dateWriter = new JsonWriterI<>() {
            @Override
            public <E extends java.util.Date> void writeJSONString(E date, Appendable out, JSONStyle style) throws java.io.IOException {
                JSONValue.writeJSONString(StringUtils.formatIsoDate(date), out, style);
            }
        };
        JSONValue.registerWriter(java.util.Date.class, dateWriter);
        JSONValue.defaultWriter.registerWriterInterfaceFirst(java.util.Date.class, dateWriter);
        JSONValue.defaultWriter.registerWriterInterfaceFirst(java.time.temporal.TemporalAccessor.class, new JsonWriterI<java.time.temporal.TemporalAccessor>() {
            @Override
            public <E extends java.time.temporal.TemporalAccessor> void writeJSONString(E value, Appendable out, JSONStyle style) throws java.io.IOException {
                JSONValue.writeJSONString(value.toString(), out, style);
            }
        });
        JSONValue.registerWriter(char[].class, new JsonWriterI<Object>() {
            @Override
            public <E> void writeJSONString(E value, Appendable out, JSONStyle style) throws java.io.IOException {
                List<String> strings = new ArrayList<>();
                for (char c : (char[]) value) {
                    strings.add(String.valueOf(c));
                }
                JSONValue.writeJSONString(strings, out, style);
            }
        });
    }

    /**
     * Jayway's defaults, except that on a map {@link Xml#toObject} built a property step also
     * finds the element or attribute that carries the name behind a prefix, and the child of an
     * element with attributes ({@link Xml.ElementMap#find}).
     */
    public static final Configuration XML_AWARE = Configuration.builder().jsonProvider(new JsonSmartJsonProvider() {
        @Override
        public Object getMapValue(Object obj, String key) {
            if (obj instanceof Xml.ElementMap map && !map.containsKey(key)) {
                return Xml.find(map, key, UNDEFINED);
            }
            return super.getMapValue(obj, key);
        }

        @Override
        public Collection<String> getPropertyKeys(Object obj) {
            Collection<String> keys = super.getPropertyKeys(obj);
            if (!(obj instanceof Xml.ElementMap map) || Xml.isWrapper(map)) {
                return keys;
            }
            // a deep scan asks the keys whether they hold a name, then walks them: the walk
            // reaches the child of an element with attributes by itself, so only the prefix is seen through
            return new AbstractCollection<>() {
                @Override
                public Iterator<String> iterator() {
                    return keys.iterator();
                }

                @Override
                public int size() {
                    return keys.size();
                }

                @Override
                public boolean contains(Object o) {
                    return keys.contains(o) || o instanceof String name && Xml.localKey(keys, name) != null;
                }
            };
        }
    }).build();

    /** Reads a JsonPath off {@code target} with {@link #XML_AWARE}. */
    public static <T> T readPath(Object target, String path) {
        return JsonPath.using(XML_AWARE).parse(target).read(path);
    }

    private final DocumentContext doc;
    private final boolean array;
    private final boolean object;
    private final String prefix;

    private String prefix(String path) {
        return path.charAt(0) == '$' ? path : prefix + path;
    }

    public static Json object() {
        return new Json(JsonPath.parse("{}"));
    }

    public static Json array() {
        return new Json(JsonPath.parse("[]"));
    }

    public static Json of(Object any) {
        if (any == null) {
            throw new IllegalArgumentException("input must not be null");
        }
        if (any instanceof String s) {
            if (s.isBlank()) {
                throw new IllegalArgumentException("input string must not be empty or blank");
            }
            return new Json(JsonPath.parse(parseLenient(s)));
        } else if (any instanceof List || any instanceof Map) {
            return new Json(JsonPath.parse(any));
        } else {
            String json = JSONValue.toJSONString(any);
            return new Json(JsonPath.parse(json));
        }
    }

    public static Object parseLenient(String json) {
        if (json == null || json.isBlank()) {
            throw new RuntimeException("invalid json: input is null or blank");
        }
        try {
            Object result = JSONValue.parseKeepingOrder(json);
            if (!isMapOrList(result)) {
                throw new RuntimeException("invalid json: not a JSON object or array");
            }
            return result;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("invalid json: " + e.getMessage(), e);
        }
    }

    public static boolean isMapOrList(Object o) {
        return o instanceof Map || o instanceof List;
    }

    public static Object parseStrict(String json) {
        return parseStrict(json, false);
    }

    public static Object parseStrict(String json, boolean keepOrder) {
        if (json == null || json.isBlank()) {
            throw new RuntimeException("invalid json: input is null or blank");
        }
        try {
            JSONParser parser = new JSONParser(JSONParser.MODE_RFC4627);
            if (keepOrder) {
                return parser.parse(json, defaultReader.DEFAULT_ORDERED);
            }
            return parser.parse(json);
        } catch (Exception e) {
            throw new RuntimeException("invalid json: " + e.getMessage(), e);
        }
    }

    private Json(DocumentContext doc) {
        this.doc = doc;
        array = (doc.json() instanceof List);
        object = (doc.json() instanceof Map);
        prefix = array ? "$" : "$.";
    }

    public Json getJson(String path) {
        return Json.of(get(path, Object.class));
    }

    public <T> List<T> getAll(String prefix, List<String> paths) {
        List<T> res = new ArrayList<>();
        for (String path : paths) {
            res.add(doc.read(prefix(prefix + path)));
        }
        return res;
    }

    public <T> List<T> getAll(List<String> paths) {
        return Json.this.getAll("", paths);
    }

    public <T> T get(String path) {
        return doc.read(prefix(path));
    }

    @SuppressWarnings("unchecked")
    public <T> T get(String path, T defaultValue) {
        return (T) getOptional(path).orElse(defaultValue);
    }

    public <T> Optional<T> getOptional(String path) {
        try {
            return Optional.<T>of(get(path));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public <T> T getFirst(String path) {
        List<T> list = get(path);
        if (list == null || list.isEmpty()) {
            return null;
        }
        return list.getFirst();
    }

    public <T> T getAs(String path, Class<T> clazz) {
        return doc.read(prefix(path), clazz);
    }

    @Override
    public String toString() {
        if (array || object) {
            return doc.jsonString();
        } else {
            return doc.json();
        }
    }

    public boolean isJson() {
        return array || object;
    }

    public boolean isArray() {
        return array;
    }

    public boolean isObject() {
        return object;
    }

    public <T> T value() {
        return doc.read("$");
    }

    public List<Object> asList() {
        return value();
    }

    public Map<String, Object> asMap() {
        return value();
    }

    public Json set(String path, Object value) {
        setInternal(path, value);
        return this;
    }

    public Json set(String path, String value) {
        if (value == null || value.isEmpty()) {
            setInternal(path, value);
        } else if (StringUtils.looksLikeJson(value)) {
            setInternal(path, Json.of(value).value());
        } else if (value.charAt(0) == '\\') {
            setInternal(path, value.substring(1));
        } else {
            setInternal(path, value);
        }
        return this;
    }

    public Json setAsString(String path, String value) {
        setInternal(path, value);
        return this;
    }

    public Json remove(String path) {
        if (pathExists(path)) {
            doc.delete(prefix(path));
        }
        return this;
    }

    private boolean isArrayPath(String s) {
        return s.endsWith("]") && !s.endsWith("']");
    }

    private String arrayKey(String s) {
        int pos = s.lastIndexOf('[');
        return s.substring(0, pos);
    }

    private int arrayIndex(String s) {
        int leftPos = s.lastIndexOf('[');
        if (leftPos == -1) {
            return -1;
        }
        int rightPos = s.indexOf(']', leftPos);
        String num = s.substring(leftPos + 1, rightPos);
        if (num.isEmpty()) {
            return -1;
        }
        try {
            return Integer.parseInt(num);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void setInternal(String path, Object o) {
        path = prefix(path);
        if ("$".equals(path)) {
            throw new RuntimeException("cannot replace root path $");
        }
        boolean forArray = isArrayPath(path);
        if (!pathExists(path)) {
            createPath(path, forArray);
        }
        Pair<String> pair = toParentAndLeaf(path);
        if (forArray) {
            int index = arrayIndex(pair.right);
            if (index == -1) {
                doc.add(arrayKey(path), o);
            } else {
                doc.set(path, o);
            }
        } else {
            doc.put(pair.left, pair.right, o);
        }
    }

    public boolean pathExists(String path) {
        if (path.endsWith("[]")) {
            path = path.substring(0, path.length() - 2);
        }
        try {
            Object temp = doc.read(path);
            return temp != null;
        } catch (PathNotFoundException pnfe) {
            return false;
        }
    }

    private void createPath(String path, boolean array) {
        if (isArrayPath(path)) {
            String parentPath = arrayKey(path);
            if (!pathExists(parentPath)) {
                createPath(parentPath, true);
            }
            List<Object> list = get(parentPath);
            if (list == null) {
                list = new ArrayList<>();
                set(parentPath, list);
            }
            int index = arrayIndex(path);
            if (list.size() <= index) {
                for (int i = list.size(); i <= index; i++) {
                    list.add(null);
                }
            }
        } else {
            Pair<String> pair = toParentAndLeaf(path);
            if (!pathExists(pair.left)) {
                createPath(pair.left, false);
            }
            if (isArrayPath(pair.left)) {
                if (isArrayPath(pair.right)) {
                    doc.set(pair.left, new ArrayList<>());
                } else {
                    if (!pathExists(pair.left)) { // a necessary repetition
                        doc.set(pair.left, new LinkedHashMap<>());
                    }
                    doc.put(pair.left, pair.right, array ? new ArrayList<>() : new LinkedHashMap<>());
                }
            } else {
                doc.put(pair.left, pair.right, array ? new ArrayList<>() : new LinkedHashMap<>());
            }
        }
    }

    public static Pair<String> toParentAndLeaf(String path) {
        int pos = path.lastIndexOf('.');
        int temp = path.lastIndexOf("['");
        if (temp != -1 && temp > pos) {
            pos = temp - 1;
        }
        String right = path.substring(pos + 1);
        if (right.startsWith("[")) {
            pos = pos + 1;
        }
        String left = path.substring(0, pos == -1 ? 0 : pos);
        // Unwrap a leading bracket-quoted segment so the leaf is a bare key for
        // Jayway's doc.put — its second arg is a literal key, not a path. Without
        // this, `set var['hy-phen'] = v` produces a literal `['hy-phen']` key.
        // Any trailing `[N]` array index is preserved as-is.
        if (right.length() >= 4 && right.charAt(0) == '[') {
            char q = right.charAt(1);
            if (q == '\'' || q == '"') {
                int end = right.indexOf(q, 2);
                if (end > 1 && end + 1 < right.length() && right.charAt(end + 1) == ']') {
                    right = right.substring(2, end) + right.substring(end + 2);
                }
            }
        }
        return Pair.of(left, right);
    }

    static final Pattern JS_IDENTIFIER_PATTERN = Pattern.compile("^[A-Za-z_$][A-Za-z0-9_$]*$");

    public static boolean isValidKey(String key) {
        return JS_IDENTIFIER_PATTERN.matcher(key).matches();
    }

    public static String escape(String raw) {
        return JSONValue.escape(raw, JSONStyle.LT_COMPRESS);
    }

    public static Json merge(Object... objects) {
        if (objects.length == 0) {
            return Json.object();
        }
        Json json = Json.of(objects[0]);
        if (objects.length == 1) {
            return json;
        }
        for (int i = 1; i < objects.length; i++) {
            json.merge(objects[i]);
        }
        return json;
    }

    public Json merge(Object other) {
        Json o = Json.of(other);
        if (isObject() && o.isObject()) {
            Map<String, Object> map = asMap();
            map.putAll(o.asMap());
        } else if (isArray() && o.isArray()) {
            List<Object> list = asList();
            list.addAll(o.asList());
        }
        return this;
    }

    public String toStringPretty() {
        return toString(true, false, false);
    }

    public String toString(boolean pretty, boolean lenient, boolean sort) {
        if (isJson()) {
            return StringUtils.formatJson(value(), pretty, lenient, sort);
        } else {
            Object value = value();
            return value == null ? "" : value().toString();
        }
    }

    public static Object copy(Object o, boolean deep, boolean dropCircularReferences) {
        if (!deep) {
            if (o instanceof List<?> list) {
                return new ArrayList<>(list);
            } else if (o instanceof Map<?, ?> map) {
                return new LinkedHashMap<>(map);
            } else {
                return o;
            }
        }
        // anti recursion / back-references
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        return copyDeep(o, seen, dropCircularReferences);
    }

    @SuppressWarnings("unchecked")
    private static Object copyDeep(Object o, Set<Object> seen, boolean dropCircularReferences) {
        if (o instanceof List) {
            List<Object> list = (List<Object>) o;
            if (seen.add(o)) {
                int count = list.size();
                List<Object> listCopy = new ArrayList<>(count);
                for (Object value : list) {
                    listCopy.add(copyDeep(value, seen, dropCircularReferences));
                }
                return listCopy;
            } else if (dropCircularReferences) {
                return "#" + o.getClass().getName();
            } else {
                return o;
            }
        } else if (o instanceof Map) {
            if (seen.add(o)) {
                Map<String, Object> map = (Map<String, Object>) o;
                Map<String, Object> mapCopy = new LinkedHashMap<>(map.size());
                map.forEach((k, v) -> {
                    mapCopy.put(k, copyDeep(v, seen, dropCircularReferences));
                });
                return mapCopy;
            } else if (dropCircularReferences) {
                return "#" + o.getClass().getName();
            } else {
                return o;
            }
        } else if (o instanceof Object[] arr) {
            if (seen.add(o)) {
                // deliberately untyped: a copied element may be a "#classname" cycle marker
                // (or a LinkedHashMap standing in for another Map type), which a typed
                // component array would reject with ArrayStoreException
                Object[] arrCopy = new Object[arr.length];
                for (int i = 0; i < arr.length; i++) {
                    arrCopy[i] = copyDeep(arr[i], seen, dropCircularReferences);
                }
                return arrCopy;
            } else if (dropCircularReferences) {
                return "#" + o.getClass().getName();
            } else {
                return o;
            }
        } else {
            return o;
        }
    }

    public static byte[] toBytes(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Map || o instanceof List) {
            return FileUtils.toBytes(JSONValue.toJSONString(breakCyclesIfAny(o)));
        } else if (o instanceof Node) {
            return FileUtils.toBytes(Xml.toString((Node) o));
        } else if (o instanceof byte[]) {
            return (byte[]) o;
        } else {
            return FileUtils.toBytes(o.toString());
        }
    }

    private static final JSONStyle JSON_STYLE = new JSONStyle(JSONStyle.FLAG_PROTECT_4WEB);

    public static String stringifyStrict(Object o) {
        if (o instanceof Map || o instanceof List) {
            return JSONValue.toJSONString(breakCyclesIfAny(o), JSON_STYLE);
        } else {
            return o == null ? "" : o.toString();
        }
    }

    /**
     * json-smart's writer has no circular-reference guard and infinite-recurses on
     * cyclic Maps/Lists. We pre-walk with identity tracking; if a cycle exists, we
     * substitute with the existing {@code copy(o, true, true)} which replaces cycle
     * back-edges with {@code "#<classname>"} markers. Non-cyclic inputs pass through
     * untouched — the walk is O(n) and avoids the deep-copy cost in the common case.
     */
    private static Object breakCyclesIfAny(Object o) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (hasCycle(o, seen)) {
            return copy(o, true, true);
        }
        return o;
    }

    private static boolean hasCycle(Object o, Set<Object> seen) {
        if (o instanceof Map<?, ?> map) {
            if (!seen.add(o)) {
                return true;
            }
            for (Object v : map.values()) {
                if (hasCycle(v, seen)) return true;
            }
            seen.remove(o);
        } else if (o instanceof List<?> list) {
            if (!seen.add(o)) {
                return true;
            }
            for (Object v : list) {
                if (hasCycle(v, seen)) return true;
            }
            seen.remove(o);
        } else if (o instanceof Object[] arr) {
            if (!seen.add(o)) {
                return true;
            }
            for (Object v : arr) {
                if (hasCycle(v, seen)) return true;
            }
            seen.remove(o);
        }
        return false;
    }

    /**
     * Deserialize a JSON string into a Java object of the specified class.
     * Uses json-smart's JSONValue.parse for bean mapping.
     */
    public static Object fromJson(String json, String className) {
        try {
            Class<?> clazz = Class.forName(className);
            return JSONValue.parse(json, clazz);
        } catch (Exception e) {
            throw new RuntimeException("Failed to deserialize JSON to " + className + ": " + e.getMessage(), e);
        }
    }

}

