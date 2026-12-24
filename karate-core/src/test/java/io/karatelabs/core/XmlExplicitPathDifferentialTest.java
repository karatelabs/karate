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

import io.karatelabs.common.Json;
import io.karatelabs.common.Xml;
import io.karatelabs.match.Result;
import org.junit.jupiter.api.Test;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * XML read the way it was before it could be read as JSON is: an element taken out by XPath,
 * then every path its map has, spelled with the prefixes, the {@code _} and the {@code @} the
 * map shows; the XPath in each of its spellings; the element as a string and as JSON; and
 * matches of each against the value it had; what JavaScript says each read gave, null or
 * undefined; and an XPath on what is not XML: with and without namespaces, with and without the
 * Java bridge. Each case with what is on record for it
 * ({@value #RECORD}, one line a case: the case, a tab, the value read or whether the match
 * passed), taken before the change, so a difference here is an existing test reading or
 * matching something else. The paths are those of the maps as they are now: a map that changed
 * shape no longer has the paths on record. {@link #main} takes a record of {@link #corpus()}.
 */
class XmlExplicitPathDifferentialTest {

    static final String RECORD = "xml-explicit-paths.txt.gz";

    static final Map<String, String> DOCUMENTS = new LinkedHashMap<>();

    static {
        DOCUMENTS.put("soap", """
                <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Header/><soap:Body>\
                <ns2:getCustomersResponse xmlns:ns2="urn:customer" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">\
                <return id="c1"><name>Smith</name><numOrders>3</numOrders><active>true</active><closed xsi:nil="true"/><note/></return>\
                <return id="c2"><name>Jones</name><numOrders>12.50</numOrders><active>false</active><closed>2020</closed><note>vip</note></return>\
                </ns2:getCustomersResponse></soap:Body></soap:Envelope>""");
        DOCUMENTS.put("prefixed", """
                <r xmlns:p="urn:p" xmlns:q="urn:q"><item><x>1</x><p:y p:a="b" c="d">2</p:y></item>\
                <p:item id="7"><x>3</x><q:x>4</q:x></p:item><p:list><p:i>1</p:i><p:i>2</p:i><p:i/></p:list><plain>t</plain><empty/>\
                <status xmlns:u="urn:u">ready</status><count xmlns:u="urn:u">3</count></r>""");
        DOCUMENTS.put("default", """
                <order xmlns="urn:orders" xmlns:t="urn:types" id="o1"><total currency="EUR">9.50</total>\
                <line><sku>a</sku><qty>1</qty></line><line><sku>b</sku><qty>2</qty></line><t:kind t:code="k">retail</t:kind></order>""");
        DOCUMENTS.put("empty", "<root/>");
        DOCUMENTS.put("bare", "<root id=\"1\"/>");
        DOCUMENTS.put("plain", """
                <root><cat id="7"><name>Billie</name><n>3</n><flag>1</flag></cat><empty/><list><i>1</i><i>2</i></list>\
                <mixed a="1"><k>v</k></mixed><_>u</_></root>""");
    }

    /** Markers matched against every path that was there. */
    static final List<String> MARKERS = List.of("'#present'", "'#notpresent'", "'#notnull'", "'#null'", "'#string'", "'#object'",
            "'#array'", "'##string'", "'#ignore'", "'# present'", "'# notpresent'", "'# notnull'", "'# null'", "'# string'");

    /** What may stand between a variable and the XPath read from it. */
    static final List<String> GAPS = List.of(" ", "  ", "\t", " \t");

    static final String AWARE = "+aware";
    static final String NO_BRIDGE = "+nobridge";

    record Case(String fixture, String text) {
    }

    private static String document(String fixture) {
        return fixture.replace(AWARE, "").replace(NO_BRIDGE, "");
    }

    private static String localName(Node node) {
        String name = node.getNodeName();
        return name.substring(name.indexOf(':') + 1);
    }

    // one step of an XPath as a script of this mode writes it: the name with no prefix where the
    // document was not parsed with namespaces, the prefixed name where it was, and local-name()
    // for an element of a default namespace, which no name in an XPath reaches
    private static String step(Node node, boolean written) {
        boolean byLocalName = !written && node.getNamespaceURI() != null && node.getPrefix() == null;
        boolean local = !written && node.getNamespaceURI() == null;
        String name = local || byLocalName ? localName(node) : node.getNodeName();
        int position = 0;
        int same = 0;
        for (Node sibling = node.getParentNode().getFirstChild(); sibling != null; sibling = sibling.getNextSibling()) {
            if (sibling.getNodeType() == Node.ELEMENT_NODE && (local || byLocalName ? localName(sibling) : sibling.getNodeName()).equals(name)) {
                same++;
                if (sibling == node) {
                    position = same;
                }
            }
        }
        return "/" + (byLocalName ? "*[local-name()='" + name + "']" : name) + (same > 1 ? "[" + position + "]" : "");
    }

    private static String xpathOf(Node element, boolean written) {
        StringBuilder sb = new StringBuilder();
        for (Node node = element; node != null && node.getNodeType() == Node.ELEMENT_NODE; node = node.getParentNode()) {
            sb.insert(0, step(node, written));
        }
        return sb.toString();
    }

    private static List<Node> elementsOf(String fixture) {
        boolean aware = fixture.contains(AWARE);
        List<Node> elements = new ArrayList<>();
        elements(Xml.toXmlDoc(DOCUMENTS.get(document(fixture)), aware), elements);
        return elements;
    }

    private static void elements(Node node, List<Node> out) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                out.add(child);
                elements(child, out);
            }
        }
    }

    // every path of a value as a script spells it: a name that is no identifier in brackets
    private static void paths(Object value, String path, List<String> out) {
        out.add(path);
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, child) -> paths(child, ((String) key).matches("[A-Za-z_][A-Za-z0-9_]*") ? path + "." + key : path + "['" + key + "']", out));
        } else if (value instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                paths(list.get(i), path + "[" + i + "]", out);
                paths(list.get(i), path + "['" + i + "']", out); // the index as a string, which JavaScript reads too
            }
        }
    }

    private static String render(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Node node) {
            return "xml " + Xml.toString(node);
        }
        if (value instanceof String text) {
            return "string " + text;
        }
        if (value instanceof Map || value instanceof List) {
            return "json " + Json.stringifyStrict(value);
        }
        return value.getClass().getSimpleName() + " " + value;
    }

    // a value as the expected side of a match writes it
    private static String literal(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Node node) {
            return Xml.toString(node);
        }
        if (value instanceof String text) {
            return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
        }
        if (value instanceof Map || value instanceof List) {
            return Json.stringifyStrict(value);
        }
        return String.valueOf(value);
    }

    private static Object value(ScenarioRuntime runtime, String expression) {
        return runtime.getExecutor().evalKarateExpression(expression);
    }

    static String outcome(ScenarioRuntime runtime, String text) {
        try {
            if (text.startsWith("match ")) {
                Result result = runtime.getExecutor().evalMatchString(text.substring(6), null);
                return result.pass ? "pass" : "fail";
            }
            return render(value(runtime, text));
        } catch (Throwable e) {
            return text.startsWith("match ") ? "fail" : "error " + String.valueOf(e.getMessage()).lines().findFirst().orElse("");
        }
    }

    /** The scenario a fixture's cases run against: the document, each element taken out of it by XPath, and each of those as text and as JSON. */
    static ScenarioRuntime fixture(String name) {
        String xml = DOCUMENTS.get(document(name));
        StringBuilder steps = new StringBuilder(name.contains(AWARE) ? "* configure xmlNamespaceAware = true\n" : "");
        steps.append(name.contains(NO_BRIDGE) ? "* configure javaBridgeEnabled = false\n" : "");
        steps.append("* def doc = ").append(xml).append('\n');
        steps.append("* def data = { r: { i: [null, 'ready'], e: null } }\n* def text = 'abc'\n* def num = 6\n* def nothing = null\n");
        List<Node> elements = elementsOf(name);
        for (int i = 0; i < elements.size(); i++) {
            steps.append("* def e").append(i).append(" = get doc ").append(xpathOf(elements.get(i), false)).append('\n');
        }
        ScenarioRuntime parts = TestUtils.run(steps.toString());
        assertTrue(parts.getResult().isPassed(), name);
        for (int i = 0; i < elements.size(); i++) {
            if (parts.getVariable("e" + i) instanceof Node) {
                steps.append("* xmlstring xs").append(i).append(" = e").append(i).append('\n');
                steps.append("* string st").append(i).append(" = e").append(i).append('\n');
                steps.append("* json js").append(i).append(" = e").append(i).append('\n');
                steps.append("* def held").append(i).append(" = e").append(i).append('\n');
            }
        }
        ScenarioRuntime runtime = TestUtils.run(steps.toString());
        assertTrue(runtime.getResult().isPassed(), name);
        return runtime;
    }

    // null and undefined are one value to everything else here: what JavaScript itself says a read gave
    private static void identity(String read, List<String> out) {
        out.add(read + " === undefined");
        out.add(read + " === null");
        out.add("typeof " + read);
    }

    // the path with its last step optional
    private static String optional(String path) {
        int dot = path.lastIndexOf('.');
        int bracket = path.lastIndexOf('[');
        return dot > bracket ? path.substring(0, dot) + "?." + path.substring(dot + 1) : path.substring(0, bracket) + "?." + path.substring(bracket);
    }

    private static void matches(ScenarioRuntime runtime, String actual, List<String> out) {
        Object value;
        try {
            value = value(runtime, actual);
        } catch (Throwable e) {
            return;
        }
        String written = literal(value);
        out.add("match " + actual + " == " + written);
        out.add("match " + actual + " != " + written);
        if (value instanceof Map || value instanceof List || value instanceof Node) {
            out.add("match " + actual + " contains " + written);
            out.add("match " + actual + " !contains " + written);
        }
        MARKERS.forEach(marker -> out.add("match " + actual + " == " + marker));
        if (declaresOnly(value) && ((Map<?, ?>) value).get("_") instanceof String text) {
            // an element that only declares namespaces, against its text
            for (String operator : List.of("==", "!=", "contains", "!contains")) {
                out.add("match " + actual + " " + operator + " " + literal(text));
            }
            out.add("match " + actual + " == 3");
            out.add("match " + actual + " == '#number'");
            out.add("match " + actual + " == '#regex .+'");
            out.add("match " + actual + " != '#string'");
        }
    }

    private static boolean declaresOnly(Object value) {
        return value instanceof Map<?, ?> pair && pair.size() == 2 && pair.containsKey("_") && pair.get("@") instanceof Map<?, ?> attributes
                && attributes.keySet().stream().allMatch(name -> String.valueOf(name).startsWith("xmlns"));
    }

    static List<String> cases(String name, ScenarioRuntime runtime) {
        List<Node> elements = elementsOf(name);
        List<String> cases = new ArrayList<>();
        Map<String, String> roots = new LinkedHashMap<>(); // a variable that holds XML, and the script that reads the same out of the document
        roots.put("doc", null);
        for (int i = 0; i < elements.size(); i++) {
            String xpath = xpathOf(elements.get(i), false);
            String written = xpathOf(elements.get(i), true);
            if (!written.equals(xpath)) {
                // the names as the document writes them, which find nothing where the XPath of this mode does not write them so
                cases.add("get doc " + written);
                cases.add("$doc" + written);
                matches(runtime, "$doc" + written, cases);
                matches(runtime, "doc " + written, cases);
            }
            // the XPath in each spelling, and what it gave held in a variable, as text and as JSON
            for (String read : List.of("get doc " + xpath, "$doc" + xpath, "karate.xmlPath(doc, \"" + xpath + "\")", "e" + i)) {
                cases.add(read);
            }
            identity("karate.xmlPath(doc, \"" + xpath + "\")", cases);
            identity("e" + i, cases);
            matches(runtime, "e" + i, cases);
            matches(runtime, "$doc" + xpath, cases);
            matches(runtime, "doc " + xpath, cases);
            NamedNodeMap attributes = elements.get(i).getAttributes();
            for (int j = 0; j < attributes.getLength(); j++) {
                String attribute = xpath + "/@" + attributes.item(j).getNodeName();
                if (!attributes.item(j).getNodeName().startsWith("xmlns")) {
                    cases.add("get doc " + attribute);
                    cases.add("$doc" + attribute);
                    matches(runtime, "$doc" + attribute, cases);
                }
            }
            if (runtime.getVariable("e" + i) instanceof Node) {
                roots.put("e" + i, "karate.xmlPath(doc, \"" + xpath + "\")");
                for (String text : List.of("xs" + i, "st" + i, "js" + i)) {
                    cases.add(text);
                    matches(runtime, text, cases);
                }
                cases.add("match e" + i + " == js" + i);
                cases.add("match js" + i + " == e" + i);
                cases.add("match xs" + i + " == st" + i);
                cases.add("match held" + i + " == e" + i);
            }
        }
        for (String root : roots.keySet()) {
            Object value = runtime.getVariable(root);
            List<String> paths = new ArrayList<>();
            paths(Xml.toObject((Node) value), "", paths);
            for (String path : paths) {
                if (path.isEmpty()) {
                    continue;
                }
                // by a script, by a JsonPath, by get, and from a call's result
                for (String read : List.of(root + path, "$" + root + path, "get " + root + " $" + path, root + " $" + path, "karate.get('" + root + "')" + path,
                        "karate.jsonPath(" + root + ", \"$" + path + "\")")) {
                    cases.add(read);
                }
                if (roots.get(root) != null) {
                    cases.add(roots.get(root) + path);
                    identity(roots.get(root) + path, cases);
                }
                cases.add(root + optional(path));
                for (String read : List.of(root + path, root + optional(path), "karate.get('" + root + "')" + path,
                        "karate.jsonPath(" + root + ", \"$" + path + "\")", root + path + ".zz", root + path + "['zz']", root + path + "?.zz")) {
                    identity(read, cases);
                }
                matches(runtime, root + path, cases);
                matches(runtime, "$" + root + path, cases);
                cases.add("match " + root + " $" + path + " == '#present'");
                cases.add("match " + root + " $" + path + ".zz == '#notpresent'");
                // a name that is not there, beside one that is
                cases.add("match " + root + path + ".zz == '#notpresent'");
                cases.add("match " + root + path + "['zz'] == '#notpresent'");
                cases.add("match " + root + path + ".zz == '#present'");
                cases.add("match $" + root + path + ".zz == '#notpresent'");
            }
        }
        // an XPath written after what is not XML, which without the $ is whatever the text is to JavaScript
        for (String variable : List.of("data", "text", "num", "nothing", "js0")) {
            for (String gap : GAPS) {
                for (String xpath : List.of("/r/missing", "/r/e", "/2", "/")) {
                    cases.add(variable + gap + xpath);
                    cases.add("$" + variable + gap + xpath);
                    for (String expected : List.of("'#present'", "'#notpresent'", "null", "3")) {
                        cases.add("match " + variable + gap + xpath + " == " + expected);
                        cases.add("match $" + variable + gap + xpath + " == " + expected);
                    }
                }
            }
        }
        for (String whole : List.of("doc", "karate.toJson(doc)", "karate.typeOf(doc)", "karate.prettyXml(doc)", "karate.pretty(doc)",
                "karate.toString(doc)", "doc..x", "$doc..x", "doc..name", "$doc..name", "get doc //x", "get doc //name", "get doc count(//*)", "doc count(//*)", "doc /",
                "get doc /nope", "$doc/nope", "karate.xmlPath(doc, '/nope')", "karate.keysOf(karate.toJson(doc))")) {
            cases.add(whole);
        }
        return new ArrayList<>(new LinkedHashSet<>(cases));
    }

    static List<String> fixtures() {
        List<String> names = new ArrayList<>();
        DOCUMENTS.keySet().forEach(name -> {
            // each configuration that changes how a path is read
            for (String bridge : List.of("", NO_BRIDGE)) {
                names.add(name + bridge);
                names.add(name + AWARE + bridge);
            }
        });
        return names;
    }

    static List<Case> corpus() {
        List<Case> cases = new ArrayList<>();
        for (String name : fixtures()) {
            cases(name, fixture(name)).forEach(text -> cases.add(new Case(name, text)));
        }
        return cases;
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    private static String unescape(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(++i);
                sb.append(next == 'n' ? '\n' : next == 'r' ? '\r' : next == 't' ? '\t' : next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Writes the record of {@link #corpus()} as this build reads it to the file named. */
    public static void main(String[] args) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (String name : fixtures()) {
            ScenarioRuntime runtime = fixture(name);
            sb.append("@ ").append(name).append('\n');
            for (String text : cases(name, runtime)) {
                sb.append(escape(text)).append('\t').append(escape(outcome(runtime, text))).append('\n');
            }
        }
        try (OutputStream out = args[0].endsWith(".gz") ? new GZIPOutputStream(Files.newOutputStream(Path.of(args[0]))) : Files.newOutputStream(Path.of(args[0]))) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static Map<String, Map<String, String>> record() throws IOException {
        Map<String, Map<String, String>> record = new LinkedHashMap<>();
        try (InputStream in = new GZIPInputStream(XmlExplicitPathDifferentialTest.class.getResourceAsStream(RECORD))) {
            String name = null;
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (line.startsWith("@ ")) {
                    name = line.substring(2);
                } else {
                    int tab = line.indexOf('\t');
                    record.computeIfAbsent(name, k -> new LinkedHashMap<>()).put(unescape(line.substring(0, tab)), line.substring(tab + 1));
                }
            }
        }
        return record;
    }

    private static final Pattern MATCH = Pattern.compile("match (.+?) (==|!=|contains|!contains) (.+)");
    private static final Pattern XPATH = Pattern.compile("\\$?(\\w+)\\s*(/.*)");
    private static final String NOT_XML = "an XPath after $ is read from XML only";
    private static final String JSON_PATH = "a JSON path after an XML variable reads it";
    private static final String SPACED = "a marker written with a space holds for what is not there";
    private static final String WHOLE = "the XPath / reads the whole document";
    private static final Pattern JSON_PATH_AFTER = Pattern.compile("(\\w+)\\s+\\$.*", Pattern.DOTALL);

    private static boolean holdsNoXml(ScenarioRuntime runtime, String text, Matcher xpath) {
        return xpath.matches() && text.startsWith("$") && runtime.getVariable(xpath.group(1)) != null && !(runtime.getVariable(xpath.group(1)) instanceof Node);
    }

    private static final Pattern ROOT = Pattern.compile("(\\w+)\\.(\\w+)");

    // the root element of a document that has nothing in it, read by its name
    private static boolean isEmptyRoot(ScenarioRuntime runtime, String actual) {
        Matcher root = ROOT.matcher(actual);
        return root.matches() && runtime.getVariable(root.group(1)) instanceof Node node && Xml.toObject(node) instanceof Map<?, ?> map
                && map.containsKey(root.group(2)) && map.get(root.group(2)) == null;
    }

    private static boolean isNil(ScenarioRuntime runtime, Matcher xpath, Object value) {
        if (xpath.matches()) {
            try {
                return "true".equals(value(runtime, "$" + xpath.group(1) + xpath.group(2) + "/@*[local-name()='nil']"));
            } catch (Throwable e) {
                return false;
            }
        }
        if (value instanceof Node node) {
            value = Xml.toObject(node);
            if (node.getNodeType() == Node.DOCUMENT_NODE && value instanceof Map<?, ?> root && root.size() == 1) {
                value = root.values().iterator().next();
            }
        }
        return value instanceof Map<?, ?> pair && pair.get("@") instanceof Map<?, ?> attributes
                && attributes.entrySet().stream().anyMatch(e -> String.valueOf(e.getKey()).endsWith(":nil") && "true".equals(e.getValue()));
    }

    /**
     * The change a difference from the record is, by the heading it has in the migration guide;
     * null for one the guide does not list. A match is on record as passing or not.
     */
    static String meant(ScenarioRuntime runtime, String text, String was, String is) {
        if (text.contains("karate.toJson(")) {
            return "karate.toJson(xml) returns the object";
        }
        if (text.equals("doc /")) {
            return is.equals(escape(outcome(runtime, "doc"))) ? WHOLE : null; // it was an error
        }
        Matcher match = MATCH.matcher(text);
        if (!match.matches()) {
            return holdsNoXml(runtime, text, XPATH.matcher(text)) && is.startsWith("error ") && is.contains("is not XML") ? NOT_XML : null;
        }
        String actual = match.group(1);
        String expected = match.group(3).replace("'# ", "'#"); // the marker, however it is spaced
        boolean passes = is.equals("pass");
        boolean equals = match.group(2).equals("==");
        if (equals && match.group(3).equals("'# notpresent'") && passes) {
            return outcome(runtime, "match " + actual + " == '#notpresent'").equals("pass") ? SPACED : null;
        }
        if (equals && (actual.endsWith(".zz") || actual.endsWith("['zz']"))) {
            return passes == expected.equals("'#notpresent'") ? "a bracket path that finds nothing is not present" : null;
        }
        Matcher xpath = XPATH.matcher(actual);
        if (holdsNoXml(runtime, actual, xpath)) {
            return passes ? null : NOT_XML;
        }
        Matcher after = JSON_PATH_AFTER.matcher(actual);
        if (after.matches() && runtime.getVariable(after.group(1)) instanceof Node) {
            return passes ? JSON_PATH : null; // it was an error, whatever was expected
        }
        Object value;
        try {
            value = value(runtime, xpath.matches() ? "$" + xpath.group(1) + xpath.group(2) : actual);
        } catch (Throwable e) {
            return null;
        }
        if (declaresOnly(value) && !expected.startsWith("{")) {
            return is.equals(outcome(runtime, "match " + actual + "._ " + match.group(2) + " " + match.group(3)))
                    ? "an element that only declares namespaces is matched as its content" : null;
        }
        if (!equals) {
            return null;
        }
        if (isNil(runtime, xpath, value)) {
            return passes == List.of("'#null'", "'##string'", "null").contains(expected) ? "an xsi:nil element is null" : null;
        }
        if (xpath.matches() && value == null) {
            return passes == List.of("null", "'#null'", "'#notpresent'").contains(expected) ? "an XPath that finds nothing is null and not present" : null;
        }
        if (value == null && !actual.startsWith("$") && (actual.endsWith("]") || isEmptyRoot(runtime, actual))) {
            return passes == List.of("null", "'#null'", "'#present'").contains(expected) ? "an empty element is present and null" : null;
        }
        if (value instanceof Node && passes && expected.startsWith("js")) {
            return "XML matches a JSON object";
        }
        return null;
    }

    @Test
    void explicitReadsAreAsOnRecord() throws IOException {
        int count = 0;
        List<String> different = new ArrayList<>();
        Map<String, Integer> meant = new TreeMap<>();
        for (Map.Entry<String, Map<String, String>> fixture : record().entrySet()) {
            ScenarioRuntime runtime = fixture(fixture.getKey());
            for (Map.Entry<String, String> e : fixture.getValue().entrySet()) {
                count++;
                String outcome = outcome(runtime, e.getKey());
                if (e.getKey().startsWith("karate.pretty")) {
                    outcome = outcome.replace(System.lineSeparator(), "\n"); // the JDK indents with the platform's line ending
                }
                String is = escape(outcome);
                if (!is.equals(e.getValue())) {
                    String change = meant(runtime, e.getKey(), e.getValue(), is);
                    if (change == null) {
                        different.add(fixture.getKey() + ": " + e.getKey() + "\n  was: " + e.getValue() + "\n  is:  " + is);
                    } else {
                        meant.merge(change, 1, Integer::sum);
                    }
                }
            }
        }
        assertTrue(count > 100000, "the record holds " + count + " cases");
        assertEquals(List.of(), different, different.size() + " of " + count + " differ");
        // every change the guide lists is one the corpus meets, so none is allowed for nothing
        assertEquals(Set.of("karate.toJson(xml) returns the object", "an xsi:nil element is null", "an XPath that finds nothing is null and not present",
                "a bracket path that finds nothing is not present", "an empty element is present and null", "XML matches a JSON object",
                "an element that only declares namespaces is matched as its content", NOT_XML, JSON_PATH, SPACED, WHOLE), meant.keySet());
    }

    private static final Pattern SPELLING = Pattern.compile("(match )?(get |\\$)?(\\w+)\\s+((?:/|count\\(|\\$).*)|(match )?(\\$)(\\w+)(/.*)", Pattern.DOTALL);

    /**
     * An XPath after {@code $name}, and an XPath or a JsonPath after a name that holds XML, is
     * the same read whatever space stands between the two. After a name that holds no XML and
     * has no {@code $} the text is JavaScript's, and is as on record.
     */
    @Test
    void spaceBeforeAnXPathIsNoPartOfTheNameOrThePath() throws IOException {
        int count = 0;
        List<String> different = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> fixture : record().entrySet()) {
            ScenarioRuntime runtime = fixture(fixture.getKey());
            Set<String> spellings = new LinkedHashSet<>();
            for (String text : fixture.getValue().keySet()) {
                Matcher spelling = SPELLING.matcher(text);
                if (!spelling.matches()) {
                    continue;
                }
                int at = spelling.group(3) == null ? 4 : 0; // the $ spelling written with no space
                String before = spelling.group(at + 2) == null ? "" : spelling.group(at + 2);
                if (before.equals("$") || runtime.getVariable(spelling.group(at + 3)) instanceof Node) {
                    spellings.add((spelling.group(at + 1) == null ? "" : spelling.group(at + 1)) + before + spelling.group(at + 3) + "\n" + spelling.group(at + 4));
                }
            }
            for (String spelling : spellings) {
                String one = outcome(runtime, spelling.replace("\n", " "));
                for (String gap : GAPS) {
                    count++;
                    String is = outcome(runtime, spelling.replace("\n", gap));
                    if (!is.equals(one)) {
                        different.add(fixture.getKey() + ": " + escape(spelling.replace("\n", gap)) + "\n  with one space: " + one + "\n  is: " + is);
                    }
                }
            }
        }
        assertTrue(count > 5000, count + " spellings");
        assertEquals(List.of(), different, different.size() + " of " + count + " differ");
    }

    @Test
    void recordIsOfTheWholeCorpus() throws IOException {
        Set<String> recorded = new LinkedHashSet<>();
        record().forEach((fixture, cases) -> cases.keySet().forEach(text -> recorded.add(fixture + ": " + text)));
        Set<String> generated = new LinkedHashSet<>();
        corpus().forEach(c -> generated.add(c.fixture + ": " + c.text));
        assertEquals(recorded, generated);
    }

}
