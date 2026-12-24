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
package io.karatelabs.output;

import io.karatelabs.common.FileUtils;
import io.karatelabs.common.Json;
import io.karatelabs.common.Xml;
import io.karatelabs.js.JavaCallable;
import org.slf4j.Logger;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Declarative HTTP log masking. Applied by {@link HttpLogger} when formatting
 * request / response payloads for the report buffer and the console.
 * <p>
 * {@link #DEFAULT_HEADERS} are masked in the report and on the console unless {@code defaults: false};
 * {@code configure logging = { mask: false }} turns masking off (no LogMask at all).
 * Constructed from the map shape stored under {@code configure logging = { mask: {...} }}:
 * <pre>
 * mask: {
 *   defaults:    true,                            // also mask DEFAULT_HEADERS
 *   headers:     ['X-Api-Key'],                   // matched case-insensitively, report and console
 *   jsonPaths:   ['$.password', '$.token'],       // simple "$.x.y" / "$..x" paths
 *   xmlNames:    ['{urn:a}password', 'token', '@key'],  // XML names, see below
 *   patterns:    [{ regex: '\\bBearer ...', replacement: 'Bearer ***' }],
 *   replacement: '***',                           // default for headers / jsonPaths
 *   enableForUri: function(uri) { return !uri.contains('/health') }   // optional gate
 * }
 * </pre>
 * {@code xmlNames} are expanded names ({@code {uri}local}), {@code @name} for an attribute; a bare local name
 * masks every expanded name of that local part, whatever the namespace or the prefix on the wire. A body is XML
 * when its media type is ({@link #isXmlMediaType}) or its first character after any BOM is {@code <}. With
 * {@code xmlNames} set, an XML body is parsed with {@link Xml#parseStrict}, the value of each named attribute and the
 * whole content of each named element become {@code replacement}, the document is serialised and {@code patterns}
 * apply to the text; a body the parse refuses is withheld. With or without, an XML text a pattern changed is
 * withheld when it no longer parses. A withheld body keeps only its size and the line and column of the refusal.
 */
public class LogMask {

    private static final Logger logger = LogContext.RUNTIME_LOGGER;
    private static final Set<String> KNOWN_KEYS = Set.of(
            "defaults", "headers", "jsonPaths", "xmlNames", "patterns", "replacement", "enableForUri");

    private static final String DEFAULT_REPLACEMENT = "***";

    public static final List<String> DEFAULT_HEADERS = List.of(
            "Authorization", "Cookie", "Set-Cookie", "Proxy-Authorization", "X-Amz-Security-Token");

    /** The mask in effect when {@code logging.mask} is unset. */
    public static final LogMask DEFAULT = new LogMask(withDefaults(Set.of()),
            List.of(), XmlNames.NONE, List.of(), DEFAULT_REPLACEMENT, null);

    private final Set<String> maskedHeadersLower;
    private final List<String> jsonPaths;
    private final XmlNames xmlNames;
    private final List<PatternRule> patternRules;
    private final String replacement;
    private final JavaCallable enableForUri;

    private LogMask(Set<String> maskedHeadersLower,
                    List<String> jsonPaths,
                    XmlNames xmlNames,
                    List<PatternRule> patternRules,
                    String replacement,
                    JavaCallable enableForUri) {
        this.maskedHeadersLower = maskedHeadersLower;
        this.jsonPaths = jsonPaths;
        this.xmlNames = xmlNames;
        this.patternRules = patternRules;
        this.replacement = replacement;
        this.enableForUri = enableForUri;
    }

    private static Set<String> withDefaults(Set<String> headersLower) {
        Set<String> all = new LinkedHashSet<>(headersLower);
        DEFAULT_HEADERS.forEach(h -> all.add(h.toLowerCase(Locale.ROOT)));
        return all;
    }

    /** {@link #DEFAULT} for a null or empty map; null when {@code defaults: false} leaves no rule. */
    @SuppressWarnings("unchecked")
    public static LogMask fromMap(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return DEFAULT;
        }
        for (String key : map.keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                logger.warn("configure logging.mask: unknown key '{}' (known: {})", key, KNOWN_KEYS);
            }
        }
        String replacement = map.get("replacement") instanceof String s ? s : DEFAULT_REPLACEMENT;
        Set<String> headers = new LinkedHashSet<>();
        if (map.get("headers") instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    headers.add(item.toString().toLowerCase(Locale.ROOT));
                }
            }
        }
        List<String> jsonPaths = new ArrayList<>();
        if (map.get("jsonPaths") instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    jsonPaths.add(item.toString());
                }
            }
        }
        XmlNames xmlNames = XmlNames.NONE;
        if (map.get("xmlNames") instanceof List<?> list) {
            xmlNames = XmlNames.of(list);
        }
        List<PatternRule> patternRules = new ArrayList<>();
        if (map.get("patterns") instanceof List<?> list) {
            int idx = 0;
            for (Object item : list) {
                if (item instanceof Map<?, ?> pm) {
                    Object regex = pm.get("regex");
                    if (regex == null) {
                        logger.warn("configure logging.mask.patterns[{}] missing 'regex' — skipped", idx);
                        idx++;
                        continue;
                    }
                    Object rep = pm.get("replacement");
                    String repStr = rep == null ? replacement : rep.toString();
                    try {
                        patternRules.add(new PatternRule(Pattern.compile(regex.toString()), repStr));
                    } catch (PatternSyntaxException e) {
                        // Skip rather than fail-fast — a typo in one rule shouldn't blow up
                        // the whole config-js eval. The warn names the entry so the user
                        // can find it. Other rules in the same mask still apply.
                        logger.warn("configure logging.mask.patterns[{}] invalid regex '{}': {} — skipped",
                                idx, regex, e.getDescription());
                    }
                }
                idx++;
            }
        }
        JavaCallable enableForUri = map.get("enableForUri") instanceof JavaCallable c ? c : null;
        boolean defaults = !Boolean.FALSE.equals(map.get("defaults"));
        if (!defaults && headers.isEmpty() && jsonPaths.isEmpty() && xmlNames.isEmpty() && patternRules.isEmpty()) {
            // User provided a mask map but every rule list is empty / invalid. Without this
            // warn the mask silently does nothing, which is hard to debug.
            logger.warn("configure logging.mask: no usable rules — set at least one of "
                    + "headers / jsonPaths / xmlNames / patterns. mask is OFF.");
            return null;
        }
        return new LogMask(defaults ? withDefaults(headers) : headers,
                jsonPaths, xmlNames, patternRules, replacement, enableForUri);
    }

    /**
     * One-line description of mask rule counts, e.g.
     * {@code "5 headers, 2 jsonPaths, 1 pattern"}. Used by the per-scenario
     * "mask active" debug log so users can verify their config compiled.
     */
    public String describe() {
        int h = maskedHeadersLower.size();
        int j = jsonPaths.size();
        int x = xmlNames.size();
        int p = patternRules.size();
        return h + (h == 1 ? " header" : " headers") + ", "
                + j + (j == 1 ? " jsonPath, " : " jsonPaths, ")
                + (x == 0 ? "" : x + (x == 1 ? " xmlName, " : " xmlNames, "))
                + p + (p == 1 ? " pattern" : " patterns");
    }

    public boolean enabledForUri(String uri) {
        if (enableForUri == null) {
            return true;
        }
        try {
            Object result = enableForUri.call(null, uri);
            if (result instanceof Boolean b) return b;
            // Truthy semantics: non-null, non-empty-string, non-zero treated as true.
            if (result == null) return false;
            if (result instanceof String s) return !s.isEmpty();
            if (result instanceof Number n) return n.doubleValue() != 0;
            return true;
        } catch (Exception e) {
            // Swallow JS errors and default to "mask everything" — safer than leaking.
            return true;
        }
    }

    /** Whether the header's value is masked, on the console, in the report and in anything built from HTTP for one. */
    public boolean isHeaderMasked(String headerName) {
        return headerName != null && maskedHeadersLower.contains(headerName.toLowerCase(Locale.ROOT));
    }

    /** A header value as the console, the report, or an embed built from the exchange should carry it. */
    public String maskHeader(String name, String value) {
        if (isHeaderMasked(name)) {
            return replacement;
        }
        return applyPatterns(value);
    }

    /** True when {@code xmlNames} is set, so an XML body is masked by name. */
    public boolean hasXmlNames() {
        return !xmlNames.isEmpty();
    }

    /** {@code text/xml}, {@code application/xml} or any {@code +xml} media type, parameters ignored. */
    public static boolean isXmlMediaType(String contentType) {
        if (contentType == null) {
            return false;
        }
        int semi = contentType.indexOf(';');
        String type = (semi == -1 ? contentType : contentType.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
        return type.equals("text/xml") || type.equals("application/xml") || type.endsWith("+xml");
    }

    /**
     * A body as text, masked. It is XML when {@code xmlType} (see {@link #isXmlMediaType}) or when its first character
     * after any BOM is {@code <}, and is then masked by {@link #maskXml(byte[])}.
     */
    public String maskBody(byte[] body, boolean xmlType) {
        if (body == null || body.length == 0) {
            return body == null ? null : "";
        }
        if (xmlType || isXmlLeading(body)) {
            return maskXml(body).text();
        }
        return maskText(FileUtils.toString(body));
    }

    /** Text whose first character after any BOM is {@code <} is masked by {@link #maskXml(String)}. */
    public String maskBody(String body) {
        if (body == null || body.isEmpty()) {
            return body;
        }
        if (isXmlLeading(body)) {
            return maskXml(body).text();
        }
        return maskText(body);
    }

    private String maskText(String body) {
        return applyPatterns(applyJsonPaths(body));
    }

    private String applyJsonPaths(String body) {
        String result = body;
        if (!jsonPaths.isEmpty() && looksLikeJson(result)) {
            try {
                Object parsed = Json.parseLenient(result);
                boolean changed = false;
                for (String path : jsonPaths) {
                    changed |= applyJsonPath(parsed, path, replacement);
                }
                if (changed) {
                    // Re-serialize. Keep pretty-printing decision to the caller (HttpLogger).
                    result = io.karatelabs.common.StringUtils.formatJson(parsed);
                }
            } catch (Exception e) {
                // body wasn't valid JSON despite the heuristic — fall through to pattern application
            }
        }
        return result;
    }

    /** Why a body was withheld; {@code line} and {@code column} are -1 where unknown. Never the content. */
    public record Withheld(String reason, int bytes, int line, int column) {

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>(4);
            map.put("withheld", reason);
            map.put("bytes", bytes);
            map.put("line", line);
            map.put("column", column);
            return map;
        }

        @Override
        public String toString() {
            return "[body withheld: " + reason + " XML, " + bytes + " bytes, line " + line + ", column " + column + "]";
        }

    }

    /**
     * A masked XML body: {@code text} the masked serialisation (or the {@link Withheld} description), {@code masked}
     * the projection addresses ({@link Xml#address}) of the nodes {@code xmlNames} redacted (an attribute outside
     * the projection by its element's), or {@code ["/"]} when a pattern changed the text, withheld or not;
     * {@code named} those name-masked addresses whatever the patterns did, withheld or not; and {@code withheld}
     * non-null when the body was withheld.
     */
    public record MaskedXml(String text, List<String> masked, List<String> named, Withheld withheld) {

    }

    /**
     * Masks an XML body. With {@code xmlNames} set it is parsed with {@link Xml#parseStrict}, masked by name,
     * serialised and then patterned, and bytes the parse refuses are withheld; without, only the patterns apply to its
     * text, decoded in its XML encoding. Either way a text a pattern changed is withheld if it no longer parses.
     */
    public MaskedXml maskXml(byte[] body) {
        if (!hasXmlNames()) {
            return applyXmlPatterns(body == null ? "" : decodeXml(body));
        }
        Document doc;
        try {
            doc = Xml.parseStrict(body);
        } catch (Xml.StrictParseException e) {
            return withheld(body == null ? 0 : body.length, e, List.of(), List.of());
        }
        return maskDocument(doc);
    }

    /** {@link #maskXml(byte[])} of text already decoded, parsed as characters with {@link Xml#parseStrictText}. */
    public MaskedXml maskXml(String body) {
        if (!hasXmlNames()) {
            return applyXmlPatterns(body == null ? "" : body);
        }
        Document doc;
        try {
            doc = Xml.parseStrictText(body);
        } catch (Xml.StrictParseException e) {
            return withheld(body == null ? 0 : utf8Length(body), e, List.of(), List.of());
        }
        return maskDocument(doc);
    }

    private MaskedXml maskDocument(Document doc) {
        List<String> masked = new ArrayList<>();
        maskElement(doc.getDocumentElement(), masked);
        String text = Xml.toXmlText(doc);
        if (!"1.0".equals(doc.getXmlVersion()) && !resolvesIn(text, masked)) {
            Withheld withheld = new Withheld("malformed", utf8Length(text), -1, -1);
            return new MaskedXml(withheld.toString(), List.copyOf(masked), List.copyOf(masked), withheld);
        }
        return applyXmlPatterns(text, masked);
    }

    // XML 1.1 output can carry characters its reparse normalises, so the addresses are checked against it
    private static boolean resolvesIn(String text, List<String> addresses) {
        Document reparsed;
        try {
            reparsed = Xml.parseStrictText(text);
        } catch (Xml.StrictParseException e) {
            return false;
        }
        for (String address : addresses) {
            if (Xml.nodeAt(reparsed, address) == null) {
                return false;
            }
        }
        return true;
    }

    // a JSON body declared XML keeps its JSON-path masks
    private MaskedXml applyXmlPatterns(String body) {
        String text = applyJsonPaths(body);
        MaskedXml result = applyXmlPatterns(text, List.of());
        return result.withheld() == null && !text.equals(body) ? new MaskedXml(result.text(), List.of("/"), List.of(), null) : result;
    }

    private MaskedXml applyXmlPatterns(String text, List<String> named) {
        String result = applyPatterns(text);
        if (result.equals(text)) {
            return new MaskedXml(text, List.copyOf(named), List.copyOf(named), null);
        }
        try {
            Xml.parseStrictText(result);
        } catch (Xml.StrictParseException e) {
            return withheld(utf8Length(result), e, List.of("/"), named);
        }
        return new MaskedXml(result, List.of("/"), List.copyOf(named), null);
    }

    private static int utf8Length(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private static MaskedXml withheld(int bytes, Xml.StrictParseException e, List<String> masked, List<String> named) {
        Withheld withheld = new Withheld("malformed", bytes, e.line, e.column);
        return new MaskedXml(withheld.toString(), masked, List.copyOf(named), withheld);
    }

    private void maskElement(Element element, List<String> masked) {
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Attr attr = (Attr) attrs.item(i);
            if (xmlNames.matchesAttribute(attr)) {
                attr.setValue(replacement);
                String address = Xml.address(attr);
                if (address == null) {
                    address = Xml.address(element);
                }
                if (!masked.contains(address)) {
                    masked.add(address);
                }
            }
        }
        if (xmlNames.matchesElement(element)) {
            masked.add(Xml.address(element));
            while (element.getFirstChild() != null) {
                element.removeChild(element.getFirstChild());
            }
            element.appendChild(element.getOwnerDocument().createTextNode(replacement));
            return;
        }
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element e) {
                maskElement(e, masked);
            }
        }
    }

    private static boolean isXmlLeading(String text) {
        int i = text.charAt(0) == '\uFEFF' ? 1 : 0;
        return i < text.length() && text.charAt(i) == '<';
    }

    /** The first character after a UTF-32, UTF-8 or UTF-16 BOM, or in BOM-less UTF-32, UTF-16 or UTF-8, is {@code <}. */
    public static boolean isXmlLeading(byte[] b) {
        int n = b.length;
        if (n >= 4 && b[0] == 0 && b[1] == 0 && b[2] == (byte) 0xFE && b[3] == (byte) 0xFF) {
            return n >= 8 && b[4] == 0 && b[5] == 0 && b[6] == 0 && b[7] == '<';
        }
        if (n >= 4 && b[0] == (byte) 0xFF && b[1] == (byte) 0xFE && b[2] == 0 && b[3] == 0) {
            return n >= 8 && b[4] == '<' && b[5] == 0 && b[6] == 0 && b[7] == 0;
        }
        if (n >= 3 && b[0] == (byte) 0xEF && b[1] == (byte) 0xBB && b[2] == (byte) 0xBF) {
            return n >= 4 && b[3] == '<';
        }
        if (n >= 2 && b[0] == (byte) 0xFE && b[1] == (byte) 0xFF) {
            return n >= 4 && b[2] == 0 && b[3] == '<';
        }
        if (n >= 2 && b[0] == (byte) 0xFF && b[1] == (byte) 0xFE) {
            return n >= 4 && b[2] == '<' && b[3] == 0;
        }
        if (n >= 4 && b[0] == 0 && b[1] == 0 && b[2] == 0 && b[3] == '<') {
            return true;
        }
        return n >= 1 && b[0] == '<' || n >= 2 && b[0] == 0 && b[1] == '<';
    }

    private static final Pattern DECLARED_ENCODING = Pattern.compile("^<\\?xml[^>]*?\\sencoding\\s*=\\s*[\"']([A-Za-z][A-Za-z0-9._-]*)[\"']");

    // XML text in its encoding: a UTF-32, UTF-8 or UTF-16 BOM or BOM-less signature, else the declared encoding, else UTF-8
    private static String decodeXml(byte[] b) {
        int n = b.length;
        if (n >= 4 && b[0] == 0 && b[1] == 0 && b[2] == (byte) 0xFE && b[3] == (byte) 0xFF) {
            return new String(b, 4, n - 4, Charset.forName("UTF-32BE"));
        }
        if (n >= 4 && b[0] == (byte) 0xFF && b[1] == (byte) 0xFE && b[2] == 0 && b[3] == 0) {
            return new String(b, 4, n - 4, Charset.forName("UTF-32LE"));
        }
        if (n >= 3 && b[0] == (byte) 0xEF && b[1] == (byte) 0xBB && b[2] == (byte) 0xBF) {
            return new String(b, 3, n - 3, StandardCharsets.UTF_8);
        }
        if (n >= 2 && b[0] == (byte) 0xFE && b[1] == (byte) 0xFF) {
            return new String(b, 2, n - 2, StandardCharsets.UTF_16BE);
        }
        if (n >= 2 && b[0] == (byte) 0xFF && b[1] == (byte) 0xFE) {
            return new String(b, 2, n - 2, StandardCharsets.UTF_16LE);
        }
        if (n >= 4 && b[0] == 0 && b[1] == 0 && b[2] == 0 && b[3] == '<') {
            return new String(b, Charset.forName("UTF-32BE"));
        }
        if (n >= 4 && b[0] == '<' && b[1] == 0 && b[2] == 0 && b[3] == 0) {
            return new String(b, Charset.forName("UTF-32LE"));
        }
        if (n >= 2 && b[0] == 0 && b[1] == '<') {
            return new String(b, StandardCharsets.UTF_16BE);
        }
        if (n >= 2 && b[0] == '<' && b[1] == 0) {
            return new String(b, StandardCharsets.UTF_16LE);
        }
        Matcher m = DECLARED_ENCODING.matcher(new String(b, 0, declarationEnd(b), StandardCharsets.ISO_8859_1));
        if (m.find()) {
            try {
                return new String(b, Charset.forName(m.group(1)));
            } catch (IllegalArgumentException e) {
                // an unknown or unsupported name reads as UTF-8
            }
        }
        return FileUtils.toString(b);
    }

    // through the first "?>" of a leading XML declaration, else 0
    private static int declarationEnd(byte[] b) {
        if (b.length < 5 || b[0] != '<' || b[1] != '?' || b[2] != 'x' || b[3] != 'm' || b[4] != 'l') {
            return 0;
        }
        for (int i = 5; i + 1 < b.length; i++) {
            if (b[i] == '?' && b[i + 1] == '>') {
                return i + 2;
            }
        }
        return 0;
    }

    private record XmlNames(Set<String> elements, Set<String> elementLocals, Set<String> attributes, Set<String> attributeLocals) {

        static final XmlNames NONE = new XmlNames(Set.of(), Set.of(), Set.of(), Set.of());

        static XmlNames of(List<?> list) {
            Set<String> elements = new HashSet<>();
            Set<String> elementLocals = new HashSet<>();
            Set<String> attributes = new HashSet<>();
            Set<String> attributeLocals = new HashSet<>();
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                String entry = item.toString().trim();
                boolean attribute = entry.startsWith("@");
                String name = attribute ? entry.substring(1) : entry;
                boolean expanded = name.startsWith("{") && name.lastIndexOf('}') > 0 && name.lastIndexOf('}') < name.length() - 1;
                if (name.isEmpty() || (name.startsWith("{") && !expanded) || (!expanded && name.indexOf(':') != -1)) {
                    logger.warn("configure logging.mask.xmlNames: '{}' is neither an expanded name nor a local name — skipped", entry);
                    continue;
                }
                (attribute ? (expanded ? attributes : attributeLocals) : (expanded ? elements : elementLocals)).add(name);
            }
            return new XmlNames(elements, elementLocals, attributes, attributeLocals);
        }

        boolean isEmpty() {
            return size() == 0;
        }

        int size() {
            return elements.size() + elementLocals.size() + attributes.size() + attributeLocals.size();
        }

        boolean matchesElement(Element element) {
            return matches(element, elements, elementLocals);
        }

        boolean matchesAttribute(Attr attr) {
            return !XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())
                    && matches(attr, attributes, attributeLocals);
        }

        private static boolean matches(Node node, Set<String> expanded, Set<String> locals) {
            String local = node.getLocalName();
            if (local == null) {
                return false;
            }
            String uri = node.getNamespaceURI();
            return locals.contains(local) || expanded.contains(uri == null ? local : "{" + uri + "}" + local);
        }

    }

    /** The {@code patterns} alone over a text, whatever it is: no header, JSON-path or XML-name rule applies. */
    public String maskPatterns(String text) {
        return applyPatterns(text);
    }

    private String applyPatterns(String text) {
        if (text == null || patternRules.isEmpty()) {
            return text;
        }
        String result = text;
        for (PatternRule rule : patternRules) {
            result = rule.pattern.matcher(result).replaceAll(rule.replacement);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static boolean applyJsonPath(Object root, String path, String replacement) {
        // Minimal subset: "$.a.b.c" (descend) and "$..foo" (recursive search by key).
        if (path == null || path.length() < 2 || path.charAt(0) != '$') {
            return false;
        }
        String rest = path.substring(1);
        if (rest.startsWith("..")) {
            String key = rest.substring(2);
            return replaceKeyRecursive(root, key, replacement);
        }
        if (rest.startsWith(".")) {
            return descendAndReplace(root, rest.substring(1), replacement);
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static boolean descendAndReplace(Object node, String dottedKeys, String replacement) {
        if (dottedKeys.isEmpty() || node == null) {
            return false;
        }
        int dot = dottedKeys.indexOf('.');
        String head = dot == -1 ? dottedKeys : dottedKeys.substring(0, dot);
        String tail = dot == -1 ? "" : dottedKeys.substring(dot + 1);
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> mutable = (Map<String, Object>) map;
            if (!mutable.containsKey(head)) {
                return false;
            }
            if (tail.isEmpty()) {
                mutable.put(head, replacement);
                return true;
            }
            return descendAndReplace(mutable.get(head), tail, replacement);
        }
        if (node instanceof List<?> list) {
            boolean changed = false;
            for (Object item : list) {
                changed |= descendAndReplace(item, dottedKeys, replacement);
            }
            return changed;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static boolean replaceKeyRecursive(Object node, String key, String replacement) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> mutable = (Map<String, Object>) map;
            boolean changed = false;
            for (String k : new HashSet<>(mutable.keySet())) {
                if (k.equals(key)) {
                    mutable.put(k, replacement);
                    changed = true;
                } else {
                    changed |= replaceKeyRecursive(mutable.get(k), key, replacement);
                }
            }
            return changed;
        }
        if (node instanceof List<?> list) {
            boolean changed = false;
            for (Object item : list) {
                changed |= replaceKeyRecursive(item, key, replacement);
            }
            return changed;
        }
        return false;
    }

    private static boolean looksLikeJson(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) continue;
            return c == '{' || c == '[';
        }
        return false;
    }

    private static final class PatternRule {
        final Pattern pattern;
        final String replacement;

        PatternRule(Pattern pattern, String replacement) {
            this.pattern = pattern;
            this.replacement = replacement;
        }
    }

}
