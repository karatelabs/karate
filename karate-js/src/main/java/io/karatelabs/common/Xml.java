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

import org.w3c.dom.*;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Pattern;

public class Xml {

    // the JDK's own implementations: a JAXP provider on the classpath (Saxon, Xalan, Xerces)
    // would otherwise be picked up and change how documents parse, serialize and evaluate

    static TransformerFactory transformerFactory() {
        return TransformerFactory.newDefaultInstance();
    }

    static DocumentBuilderFactory documentBuilderFactory() {
        return DocumentBuilderFactory.newDefaultInstance();
    }

    static XPathFactory xpathFactory() {
        return XPathFactory.newDefaultInstance();
    }

    public static String toString(Node node) {
        return toString(node, false);
    }

    public static String toString(Node node, boolean pretty) {
        // when serializing a subtree that's still attached to a
        // bigger document, any prefix declared on an ancestor (e.g. xsi on
        // soap:Envelope, used deep in the tree) is out of scope from the
        // serializer's view and it throws "Namespace for prefix X has not
        // been declared". Clone the subtree and copy the ancestor xmlns:*
        // decls onto the clone's root before handing it off.
        Node source = resolvePrefixes(node);
        DOMSource domSource = new DOMSource(source);
        StringWriter writer = new StringWriter();
        StreamResult result = new StreamResult(writer);
        TransformerFactory tf = transformerFactory();
        try {
            Transformer transformer = tf.newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            if (pretty) {
                transformer.setOutputProperty(OutputKeys.INDENT, "yes");
                transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
            } else {
                transformer.setOutputProperty(OutputKeys.INDENT, "no");
            }
            transformer.transform(domSource, result);
            return writer.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * A document as XML text whatever its root (never the HTML output method), with an XML declaration only where its
     * version is not 1.0, so {@link #parseStrict} reads it back.
     */
    public static String toXmlText(Document doc) {
        StringWriter writer = new StringWriter();
        try {
            Transformer transformer = transformerFactory().newTransformer();
            transformer.setOutputProperty(OutputKeys.METHOD, "xml");
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            String version = doc.getXmlVersion();
            if (version == null || "1.0".equals(version)) {
                transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            } else {
                transformer.setOutputProperty(OutputKeys.VERSION, version);
            }
            transformer.transform(new DOMSource(doc), new StreamResult(writer));
            return writer.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static Node resolvePrefixes(Node node) {
        if (node == null || node.getNodeType() != Node.ELEMENT_NODE) {
            return node;
        }
        Element target = (Element) node;
        Node parent = target.getParentNode();
        if (parent == null || parent.getNodeType() == Node.DOCUMENT_NODE) {
            return node;
        }
        Map<String, String> inherited = collectAncestorNamespaces(target);
        inherited.keySet().removeIf(k -> target.getAttributeNode(k) != null);
        if (inherited.isEmpty()) {
            return node;
        }
        Document newDoc = newDocument();
        Element imported = (Element) newDoc.importNode(target, true);
        newDoc.appendChild(imported);
        for (Map.Entry<String, String> e : inherited.entrySet()) {
            declareNamespace(imported, e.getKey(), e.getValue());
        }
        return imported;
    }

    public static Document toXmlDoc(String xml) {
        return toXmlDoc(xml, false);
    }

    public static Document toXmlDoc(String xml, boolean namespaceAware) {
        DocumentBuilderFactory factory = documentBuilderFactory();
        factory.setNamespaceAware(namespaceAware);
        factory.setIgnoringElementContentWhitespace(false);
        try {
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(QUIET);
            DtdEntityResolver dtdEntityResolver = new DtdEntityResolver();
            builder.setEntityResolver(dtdEntityResolver);
            InputStream is = FileUtils.toInputStream(xml);
            Document doc = builder.parse(is);
            if (dtdEntityResolver.dtdPresent) { // DOCTYPE present
                // the XML was not parsed, but I think it hangs at the root as a text node
                // so conversion to string and back has the effect of discarding the DOCTYPE !
                return toXmlDoc(toString(doc, false), namespaceAware);
            } else {
                return doc;
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // the JDK's default handler prints each diagnostic, which can quote the document, to stderr
    private static final ErrorHandler QUIET = new ErrorHandler() {
        @Override
        public void warning(SAXParseException e) {
        }

        @Override
        public void error(SAXParseException e) {
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            throw e;
        }
    };

    private static class DtdEntityResolver implements EntityResolver {

        protected boolean dtdPresent;

        @Override
        public InputSource resolveEntity(String publicId, String systemId) {
            dtdPresent = true;
            return new InputSource(new StringReader(""));
        }

    }

    public static final int STRICT_MAX_BYTES = 16 * 1024 * 1024;
    public static final int STRICT_MAX_DEPTH = 256;

    /** Why {@link #parseStrict} refused a document; {@code line} and {@code column} are -1 where unknown. */
    public static class StrictParseException extends RuntimeException {

        public final int line;
        public final int column;

        StrictParseException(String message, int line, int column, Throwable cause) {
            super(message, cause);
            this.line = line;
            this.column = column;
        }

    }

    public static Document parseStrict(byte[] bytes) {
        return parseStrict(bytes, STRICT_MAX_BYTES, STRICT_MAX_DEPTH);
    }

    /**
     * A namespace-aware parse of bytes, the encoding read from the BOM and the XML declaration only. A DOCTYPE is
     * refused, external entities and XInclude are off and external access is empty, so no document is fetched.
     */
    public static Document parseStrict(byte[] bytes, int maxBytes, int maxDepth) {
        if (bytes == null || bytes.length == 0) {
            throw new StrictParseException("no content", -1, -1, null);
        }
        if (bytes.length > maxBytes) {
            throw new StrictParseException("exceeds " + maxBytes + " bytes", -1, -1, null);
        }
        return parseStrict(new InputSource(new ByteArrayInputStream(bytes)), maxDepth);
    }

    /**
     * {@link #parseStrict(byte[])} of text already decoded: read as characters after a leading BOM, any declared
     * encoding ignored, and bounded by its UTF-8 size.
     */
    public static Document parseStrictText(String xml) {
        if (xml != null && xml.startsWith("\uFEFF")) {
            xml = xml.substring(1);
        }
        if (xml == null || xml.isEmpty()) {
            throw new StrictParseException("no content", -1, -1, null);
        }
        if (utf8Length(xml) > STRICT_MAX_BYTES) {
            throw new StrictParseException("exceeds " + STRICT_MAX_BYTES + " bytes", -1, -1, null);
        }
        return parseStrict(new InputSource(new StringReader(xml)), STRICT_MAX_DEPTH);
    }

    private static long utf8Length(String text) {
        long length = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                length++;
            } else if (c < 0x800) {
                length += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                length += 4;
                i++;
            } else {
                length += 3;
            }
        }
        return length;
    }

    private static Document parseStrict(InputSource source, int maxDepth) {
        DocumentBuilderFactory factory = documentBuilderFactory();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder;
        try {
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("jdk.xml.maxElementDepth", String.valueOf(maxDepth));
            builder = factory.newDocumentBuilder();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        builder.setErrorHandler(new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {
            }

            @Override
            public void error(SAXParseException e) throws SAXException {
                throw e;
            }

            @Override
            public void fatalError(SAXParseException e) throws SAXException {
                throw e;
            }
        });
        builder.setEntityResolver((publicId, systemId) -> {
            throw new SAXException("external entity refused");
        });
        try {
            return builder.parse(source);
        } catch (SAXParseException e) {
            throw new StrictParseException("not accepted", e.getLineNumber(), e.getColumnNumber(), e);
        } catch (Exception e) {
            throw new StrictParseException("not accepted", -1, -1, e);
        }
    }

    public static Document fromMap(Map<String, Object> map) {
        Map.Entry<String, Object> first = map.entrySet().iterator().next();
        return fromObject(first.getKey(), first.getValue());
    }

    public static Document newDocument() {
        DocumentBuilderFactory factory = documentBuilderFactory();
        DocumentBuilder builder;
        try {
            builder = factory.newDocumentBuilder();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return builder.newDocument();
    }

    public static Document fromObject(String name, Object o) {
        return fromObject(name, o, false);
    }

    /**
     * {@link #fromObject(String, Object)} where a map is the pair of an element with attributes
     * exactly when {@link #isWrapper} says so, so a child named {@code _} beside others is a
     * child and not the text: what {@link #toObject} or {@link #toExpandedObject} built of XML,
     * or what is written to be matched against it.
     */
    public static Document fromXmlObject(String name, Object o) {
        return fromObject(name, o, true);
    }

    private static Document fromObject(String name, Object o, boolean ofXml) {
        Document doc = newDocument();
        List<Element> list = fromObject(doc, name, o, ofXml);
        Element root = list.getFirst();
        doc.appendChild(root);
        return doc;
    }

    public static List<Element> fromObject(Document doc, String name, Object o) {
        return fromObject(doc, name, o, false);
    }

    @SuppressWarnings("unchecked")
    private static List<Element> fromObject(Document doc, String name, Object o, boolean ofXml) {
        if (o instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) o;
            Map<String, Object> attribs = (Map<String, Object>) map.get("@");
            Object value = map.get("_");
            if (ofXml ? isWrapper(map) : value != null || attribs != null) {
                List<Element> elements = fromObject(doc, name, value, ofXml);
                addAttributes(elements.getFirst(), attribs);
                return elements;
            } else {
                Element element = createElement(doc, name, null, null);
                for (Map.Entry<String, Object> entry : map.entrySet()) {
                    String childName = entry.getKey();
                    Object childValue = entry.getValue();
                    List<Element> childNodes = fromObject(doc, childName, childValue, ofXml);
                    for (Element e : childNodes) {
                        element.appendChild(e);
                    }
                }
                return Collections.singletonList(element);
            }
        } else if (o instanceof List) {
            List<Object> list = (List<Object>) o;
            List<Element> elements = new ArrayList<>(list.size());
            for (Object child : list) {
                List<Element> childNodes = fromObject(doc, name, child, ofXml);
                elements.addAll(childNodes);
            }
            return elements;
        } else {
            String value = o == null ? null : o.toString();
            Element element = createElement(doc, name, value, null);
            return Collections.singletonList(element);
        }
    }

    /**
     * Names in the {@link #toExpandedObject} form ({@code {uri}local}) are created in their
     * namespace; a namespaced attribute gets a generated prefix, since it has none of its own.
     */
    public static void addAttributes(Element element, Map<String, Object> map) {
        if (map != null) {
            Map<String, String> prefixes = new HashMap<>();
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                Object attrValue = entry.getValue();
                String value = attrValue == null ? null : attrValue.toString();
                String name = entry.getKey();
                int close = expandedNameEnd(name);
                if (close == -1) {
                    element.setAttribute(name, value);
                } else {
                    String uri = name.substring(1, close);
                    String prefix = prefixes.computeIfAbsent(uri, u -> "ns" + prefixes.size());
                    element.setAttributeNS(uri, prefix + ":" + name.substring(close + 1), value);
                }
            }
        }
    }

    private static int expandedNameEnd(String name) {
        return name.startsWith("{") ? name.indexOf('}') : -1;
    }

    public static Element createElement(Node node, String name, String value, Map<String, Object> attributes) {
        Document doc = node.getNodeType() == Node.DOCUMENT_NODE ? (Document) node : node.getOwnerDocument();
        int close = expandedNameEnd(name);
        Element element = close == -1 ? doc.createElement(name)
                : doc.createElementNS(name.substring(1, close), name.substring(close + 1));
        element.setTextContent(value);
        addAttributes(element, attributes);
        return element;
    }

    /**
     * Whether {@code o} is the pair an element with attributes is read as: its value under
     * {@code "_"} beside its attributes under {@code "@"}. A map read out of XML says so itself.
     * Any other map is one written by hand, a pair when it has no key but those two: either may
     * be left out, and beside any other name {@code "_"} is a child called that.
     */
    public static boolean isWrapper(Object o) {
        if (o instanceof ElementMap map) {
            return map.isWrapper();
        }
        return o instanceof Map<?, ?> map && !map.isEmpty()
                && map.size() == (map.containsKey("_") ? 1 : 0) + (map.containsKey("@") ? 1 : 0);
    }

    /** True for the pair {@link #toObject} built of an element, while its {@code xsi:nil} attribute is {@code true} or {@code 1}. */
    public static boolean isNilPair(Object o) {
        return o instanceof ElementMap map && map.isNil();
    }

    /**
     * The value in {@code map} for a name that is not a key of it: that of its {@link #localKey},
     * and for the pair of an element with attributes, the child of that name. {@code notFound}
     * when there is none.
     */
    public static Object find(ElementMap map, String name, Object notFound) {
        return map.find(name, notFound);
    }

    /** A copy of {@code map} that is the same kind of map, each key that {@code names} has changed to its value there. */
    public static ElementMap renamed(ElementMap map, Map<String, String> names) {
        return map.renamed(names);
    }

    /**
     * The maps {@link #toObject} and {@link #toExpandedObject} build. One holds, compares and
     * serializes as any map, keyed by node name, and has no public member a map has not: what
     * it knows of the XML is asked through {@link Xml} ({@link Xml#isWrapper}, {@link Xml#find}),
     * so nothing of it shows as a property to a script that holds one. It keeps no node. Of the
     * XML it was read from it knows the namespace each of its names was in, for as long as the
     * entry of that name lasts: the value may be replaced, and a name that is removed and put
     * again is one the XML never had. All else it says is read off what it holds when asked.
     */
    public static final class ElementMap extends LinkedHashMap<String, Object> {

        private static final int PAIR = 1; // the _ and @ of an element with attributes
        private static final int NAMES = 4; // keyed by names as the XML writes them
        private static final int ATTRIBUTES = 8; // the attributes of an element
        private static final int AWARE = 16; // read from XML that is namespace-aware

        private final int kind;
        // a name, then its namespace URI or a list of one for each element of that name where they
        // differ, for each name the XML gave a namespace. An array, as every read of XML builds
        // these and few ask a name of them, and then name by name in this order
        private Object[] uris;
        private int urisLength;
        private int urisAt; // where the last name asked for was found
        private List<String> order; // the name of each child in document order, kept where two names share a local name

        private ElementMap(int kind) {
            this.kind = kind;
        }

        private boolean is(int flag) {
            return (kind & flag) != 0;
        }

        /** True for the {@code _} and {@code @} pair of an element that has attributes, while it is still that pair. */
        private boolean isWrapper() {
            return is(PAIR) && size() == 2 && containsKey("_") && containsKey("@");
        }

        /** True for the pair of an element whose {@code xsi:nil} is {@code true} or {@code 1} as its attributes are now. */
        private boolean isNil() {
            return isWrapper() && get("@") instanceof ElementMap attributes && attributes.saysNil();
        }

        // of attributes: one the XML had in the XML Schema instance namespace is nil, and true now
        private boolean saysNil() {
            if (uris != null) {
                for (Map.Entry<String, Object> attribute : entrySet()) {
                    Object value = attribute.getValue();
                    String name = attribute.getKey();
                    if (("true".equals(value) || "1".equals(value)) && name != null && (name.endsWith(":nil") || name.endsWith("}nil"))
                            && XSI_NS.equals(uriOf(name))) {
                        return true;
                    }
                }
            }
            return false;
        }

        // An entry comes to be by these and by nothing else, the views of a map adding nothing. What
        // is known of a name is of the entry the XML gave it: it is forgotten where the name is about
        // to be added, so an entry that was removed and one of its name added later share nothing.

        @Override
        public Object put(String key, Object value) {
            adding(key);
            return super.put(key, value);
        }

        @Override
        public void putAll(Map<? extends String, ?> entries) {
            if (uris != null || order != null) {
                entries.keySet().forEach(this::adding);
            }
            super.putAll(entries);
        }

        @Override
        public Object putIfAbsent(String key, Object value) {
            adding(key);
            return super.putIfAbsent(key, value);
        }

        @Override
        public Object computeIfAbsent(String key, Function<? super String, ?> mapping) {
            adding(key);
            return super.computeIfAbsent(key, mapping);
        }

        @Override
        public Object compute(String key, BiFunction<? super String, ? super Object, ?> remapping) {
            adding(key);
            return super.compute(key, remapping);
        }

        @Override
        public Object merge(String key, Object value, BiFunction<? super Object, ? super Object, ?> remapping) {
            adding(key);
            return super.merge(key, value, remapping);
        }

        @Override
        public Object putFirst(String key, Object value) {
            adding(key);
            order = null; // an entry that is moved is no longer where the document had its element
            return super.putFirst(key, value);
        }

        @Override
        public Object putLast(String key, Object value) {
            adding(key);
            order = null;
            return super.putLast(key, value);
        }

        @Override
        public Object clone() {
            ElementMap copy = (ElementMap) super.clone();
            if (uris != null) {
                copy.uris = uris.clone();
            }
            if (order != null) {
                copy.order = new ArrayList<>(order);
            }
            return copy;
        }

        private void adding(String key) {
            if ((uris != null || order != null) && key != null && !containsKey(key)) { // nothing is known of a null key
                int at = uriIndex(key);
                if (at != -1) {
                    System.arraycopy(uris, at + 2, uris, at, urisLength - at - 2);
                    urisLength -= 2;
                    uris[urisLength] = null;
                    uris[urisLength + 1] = null;
                }
                if (order != null) {
                    order.removeIf(key::equals);
                }
            }
        }

        // of attributes that know no namespaces: the one of that name is the xsi:nil of their element
        private void nilIs(String name) {
            if (name != null && containsKey(name)) {
                setUri(-1, name, XSI_NS);
            }
        }

        // puts what the XML has, of which nothing was known before
        private void add(String name, Object value) {
            super.put(name, value);
        }

        /** A copy that is the same kind of map, each key that {@code names} has changed to its value there. */
        private ElementMap renamed(Map<String, String> names) {
            ElementMap copy = new ElementMap(kind);
            forEach((key, value) -> copy.add(key == null ? null : names.getOrDefault(key, key), value));
            for (int i = 0; i < urisLength; i += 2) {
                if (containsKey(uris[i])) {
                    copy.setUri(-1, names.getOrDefault((String) uris[i], (String) uris[i]), uris[i + 1]);
                }
            }
            if (order != null) {
                copy.order = new ArrayList<>(order.size());
                order.forEach(key -> copy.order.add(names.getOrDefault(key, key)));
            }
            return copy;
        }

        // what the XML says of the element or attribute a name was just put for: its namespace, and
        // where it stands among siblings once two names differ only in their prefix
        private void named(String name, String uri, boolean repeated) {
            if (order != null) {
                order.add(name);
            }
            if (!repeated) {
                if (uri != null) {
                    setUri(-1, name, uri);
                }
                return;
            }
            int at = uriIndex(name);
            Object known = at == -1 ? null : uris[at + 1];
            if (known instanceof List<?>) {
                each(known).add(uri);
            } else if (!Objects.equals(known, uri)) {
                int before = ((List<?>) get(name)).size() - 1;
                List<String> each = new ArrayList<>(before + 1);
                for (int i = 0; i < before; i++) {
                    each.add((String) known);
                }
                each.add(uri);
                setUri(at, name, each);
            }
        }

        // where a name is among those with a namespace, -1 when it is not
        private int uriIndex(String name) {
            for (int i = urisAt, tried = 0; name != null && tried < urisLength; tried += 2, i += 2) {
                if (i >= urisLength) {
                    i = 0;
                }
                if (name.equals(uris[i])) {
                    urisAt = i;
                    return i;
                }
            }
            return -1;
        }

        private void setUri(int at, String name, Object uri) {
            if (at == -1) {
                if (uris == null) {
                    uris = new Object[8];
                } else if (urisLength == uris.length) {
                    uris = Arrays.copyOf(uris, urisLength * 2);
                }
                at = urisLength;
                urisLength += 2;
                uris[at] = name;
            }
            uris[at + 1] = uri;
        }

        // null where the XML gave the name no namespace or the name is not its
        private Object uriOf(String name) {
            int at = uriIndex(name);
            return at == -1 ? null : uris[at + 1];
        }

        @SuppressWarnings("unchecked")
        private static List<String> each(Object uris) {
            return (List<String>) uris;
        }

        // starts keeping the order of children if the name just put shares its local name with another
        private void orderIfShared(String name) {
            int local = name.lastIndexOf(':') + 1;
            int length = name.length() - local;
            for (String other : keySet()) {
                int from = other.lastIndexOf(':') + 1;
                if (other.length() - from == length && other.regionMatches(from, name, local, length) && !other.equals(name)) {
                    order = new ArrayList<>();
                    forEach((key, value) -> {
                        for (int i = occurrences(value); i > 0; i--) {
                            order.add(key);
                        }
                    });
                    return;
                }
            }
        }

        private static int occurrences(Object value) {
            return value instanceof List<?> list ? list.size() : 1;
        }

        /** The namespace URI the XML gave the {@code at}-th element or the attribute of that name, null when it gave none or the name is not its. */
        private String uri(String name, int at) {
            Object known = uriOf(name);
            if (known instanceof List<?> each) {
                return each.size() == occurrences(get(name)) ? (String) each.get(at) : null;
            }
            return (String) known;
        }

        /**
         * Each child element, the name, its place among those of that name and the value: those
         * the XML had in document order, where that is known and each still has as many values
         * as it had elements, then those added since; else name by name.
         */
        private void eachChild(ChildVisitor visitor) {
            if (order != null) {
                Map<String, Integer> seen = new HashMap<>();
                order.forEach(name -> seen.merge(name, 1, Integer::sum));
                boolean holds = true;
                for (Map.Entry<String, Object> entry : entrySet()) {
                    Integer had = seen.get(entry.getKey());
                    holds = holds && (had == null || had == occurrences(entry.getValue()));
                }
                if (holds) {
                    Map<String, Integer> visited = new HashMap<>();
                    for (String name : order) {
                        if (containsKey(name)) {
                            int at = visited.merge(name, 1, Integer::sum) - 1;
                            visitor.visit(name, at, get(name) instanceof List<?> list ? list.get(at) : get(name));
                        }
                    }
                    forEach((name, value) -> {
                        if (!seen.containsKey(name)) {
                            visitEach(name, value, visitor);
                        }
                    });
                    return;
                }
            }
            forEach((name, value) -> visitEach(name, value, visitor));
        }

        private static void visitEach(String name, Object value, ChildVisitor visitor) {
            if (value instanceof List<?> list) {
                for (int i = 0; i < list.size(); i++) {
                    visitor.visit(name, i, list.get(i));
                }
            } else {
                visitor.visit(name, 0, value);
            }
        }

        /**
         * The value for a name that is not a key: that of its {@link Xml#localKey}, and for the
         * pair of an element with attributes, the child of that name. It is read off the keys
         * as they are at the call: the map keeps nothing derived from them.
         */
        private Object find(String name, Object notFound) {
            if (isWrapper()) {
                if (get("_") instanceof ElementMap children) {
                    return children.containsKey(name) ? children.get(name) : children.find(name, notFound);
                }
                return notFound;
            }
            String key = localKey(keySet(), name);
            return key == null ? notFound : get(key);
        }

    }

    private interface ChildVisitor {
        void visit(String name, int at, Object value);
    }

    /**
     * One step of a path into what {@link #toObject} built: a name read off an element's map,
     * its key or else what {@link ElementMap#find} finds, or an index into the list repeated
     * elements make. {@code notFound} when {@code at} has no such step.
     */
    public static Object step(Object at, Object key, Object notFound) {
        if (at instanceof ElementMap map) {
            if (key instanceof String name) {
                return map.containsKey(name) ? map.get(name) : map.find(name, notFound);
            }
        } else if (at instanceof List<?> list) {
            int index = index(key);
            if (index >= 0 && index < list.size()) {
                return list.get(index);
            }
        }
        return notFound;
    }

    /**
     * {@code key} as the index of a list, by the rule JavaScript has for an array's: a whole
     * number that is not negative, or the string that number is written as ({@code "0"},
     * {@code "12"}; not {@code "01"}, which is a name). -1 for any other key.
     */
    public static int index(Object key) {
        if (key instanceof Number n) {
            int index = n.intValue();
            return index >= 0 && n.doubleValue() == index ? index : -1;
        }
        if (!(key instanceof String s) || s.isEmpty() || s.length() > 10 || s.length() > 1 && s.charAt(0) == '0') {
            return -1;
        }
        long index = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            index = index * 10 + (c - '0');
        }
        return index > Integer.MAX_VALUE ? -1 : (int) index;
    }

    /**
     * The one of {@code names} that is {@code local} behind a prefix; null when none is, or
     * several are, since a local name shared across namespaces names no one element. An xmlns
     * declaration is no such name.
     */
    public static String localKey(Collection<String> names, String local) {
        String found = null;
        for (String name : names) {
            int colon = name == null ? -1 : name.length() - local.length() - 1;
            if (colon > 0 && name.indexOf(':') == colon && name.endsWith(local) && !name.startsWith("xmlns:")) {
                if (found != null) {
                    return null;
                }
                found = name;
            }
        }
        return found;
    }

    /** {@link #localKey} for every local name among {@code names} at once: one a few share maps to null. */
    public static Map<String, String> localKeys(Collection<String> names) {
        Map<String, String> locals = new HashMap<>();
        for (String name : names) {
            int colon = name == null ? -1 : name.indexOf(':');
            if (colon > 0 && !name.startsWith("xmlns:")) {
                String local = name.substring(colon + 1);
                locals.put(local, locals.containsKey(local) ? null : name);
            }
        }
        return locals;
    }

    /**
     * True when the element carries {@code xsi:nil} of {@code true} or {@code 1}, whether or not
     * its document is namespace-aware and whatever prefix is bound to the XSI namespace.
     */
    public static boolean isNil(Node node) {
        return nilAttribute(node) != null;
    }

    // the attribute that says so
    private static Node nilAttribute(Node node) {
        NamedNodeMap attribs = node.getAttributes();
        for (int i = 0; attribs != null && i < attribs.getLength(); i++) {
            Node attr = attribs.item(i);
            String value = attr.getNodeValue();
            if (!"true".equals(value) && !"1".equals(value)) {
                continue;
            }
            if (attr.getLocalName() != null) {
                if ("nil".equals(attr.getLocalName()) && XSI_NS.equals(attr.getNamespaceURI())) {
                    return attr;
                }
            } else {
                String name = attr.getNodeName();
                if (name.endsWith(":nil") && XSI_NS.equals(declaredUri(node, "xmlns:" + name.substring(0, name.length() - 4)))) {
                    return attr;
                }
            }
        }
        return null;
    }

    // the value of the nearest xmlns declaration of that name in scope, null when there is none
    private static String declaredUri(Node element, String declaration) {
        for (Node node = element; node != null && node.getNodeType() == Node.ELEMENT_NODE; node = node.getParentNode()) {
            Attr attr = ((Element) node).getAttributeNode(declaration);
            if (attr != null) {
                return attr.getValue().isEmpty() ? null : attr.getValue();
            }
        }
        return null;
    }

    public static Object toObject(Node node) {
        return toObject(node, false);
    }

    public static Object toObject(Node node, boolean removeNamespace) {
        if (removeNamespace) {
            return toObject(node, 0, null);
        }
        if (isNamespaceAware(node)) {
            return toObject(node, ElementMap.NAMES | ElementMap.AWARE, null);
        }
        return toObject(node, ElementMap.NAMES, node.getNodeType() == Node.ELEMENT_NODE ? declared(node, declaredAbove(node)) : Declared.NONE);
    }

    private static final Pattern PREFIX = Pattern.compile("(^.*:)");

    // names is 0 where prefixes are removed, as nothing is known of a name then. scope is the prefixes
    // declared for the node, by which a name is resolved when its XML is not namespace-aware
    private static Object toObject(Node node, int names, Declared scope) {
        boolean removeNamespace = names == 0;
        if (node.getNodeType() == Node.DOCUMENT_NODE) {
            ElementMap map = new ElementMap(names);
            node = node.getFirstChild();
            if (node == null) {
                return map;
            }
            while (node.getNodeType() != Node.ELEMENT_NODE) { // ignore comments etc
                node = node.getNextSibling();
            }
            String name = removeNamespace
                    ? PREFIX.matcher(node.getNodeName()).replaceFirst("") : node.getNodeName();
            Declared own = scope == null ? null : declared(node, scope);
            map.add(name, toObject(node, names, own));
            if (!removeNamespace) {
                map.named(name, namespaceOf(node, name, false, own), false);
            }
            return map;
        }
        Object value = getElementAsObject(node, names, scope);
        if (node.hasAttributes()) {
            ElementMap attribs = getAttributes(node, names, scope);
            if (removeNamespace) {
                attribs.keySet().removeIf(key -> "xmlns".equals(key) || key.startsWith("xmlns:"));
            }
            if (!attribs.isEmpty()) {
                if (removeNamespace) {
                    Node nil = nilAttribute(node);
                    attribs.nilIs(nil == null ? null : nil.getNodeName());
                }
                Map<String, Object> wrapper = new ElementMap(names | ElementMap.PAIR);
                wrapper.put("_", value);
                wrapper.put("@", attribs);
                return wrapper;
            } else {
                //namespaces were the only attributes
                return value;
            }
        } else {
            return value;
        }
    }

    // a prefix an xmlns declaration binds for an element whose XML is not namespace-aware, the
    // empty prefix for the default namespace, and those in scope outside it
    private record Declared(String prefix, String uri, Declared outer) {

        static final Declared NONE = new Declared(null, null, null);

    }

    private static final String UNDECLARED = ""; // for the namespace of a name whose prefix the XML never declared

    private static boolean isDeclaration(String attributeName) {
        return attributeName.startsWith("xmlns") && (attributeName.length() == 5 || attributeName.charAt(5) == ':');
    }

    // scope, with what the element itself declares
    private static Declared declared(Node element, Declared scope) {
        if (!element.hasAttributes()) {
            return scope;
        }
        NamedNodeMap attribs = element.getAttributes();
        for (int i = 0; i < attribs.getLength(); i++) {
            String name = attribs.item(i).getNodeName();
            if (isDeclaration(name)) {
                scope = new Declared(name.length() == 5 ? "" : name.substring(6), attribs.item(i).getNodeValue(), scope);
            }
        }
        return scope;
    }

    private static Declared declaredAbove(Node element) {
        Deque<Node> ancestors = new ArrayDeque<>();
        for (Node node = element.getParentNode(); node != null && node.getNodeType() == Node.ELEMENT_NODE; node = node.getParentNode()) {
            ancestors.push(node);
        }
        Declared scope = Declared.NONE;
        for (Node ancestor : ancestors) {
            scope = declared(ancestor, scope);
        }
        return scope;
    }

    // the namespace of an element or attribute of that name: the DOM's, or by the prefixes in scope where the DOM has none to give
    private static String namespaceOf(Node node, String name, boolean attribute, Declared scope) {
        if (scope == null) {
            return node.getNamespaceURI();
        }
        int colon = name.indexOf(':');
        if (attribute) {
            if (colon == -1) {
                return "xmlns".equals(name) ? XMLConstants.XMLNS_ATTRIBUTE_NS_URI : null; // the default namespace is not that of an attribute
            }
            if (colon == 5 && name.startsWith("xmlns")) {
                return XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
            }
        }
        int length = Math.max(colon, 0);
        for (Declared declared = scope; declared != Declared.NONE; declared = declared.outer) {
            if (declared.prefix.length() == length && name.startsWith(declared.prefix)) {
                return declared.uri.isEmpty() ? null : declared.uri;
            }
        }
        return colon == 3 && name.startsWith("xml") ? XMLConstants.XML_NS_URI : colon == -1 ? null : UNDECLARED;
    }

    /**
     * The {@link #toObject(Node)} shape keyed by expanded name: {@code {uri}local} for a name in a
     * namespace, the bare local name otherwise, so prefixes and the placement of xmlns declarations
     * (which are dropped) never matter. Attributes sit under {@code "@"} beside the value under
     * {@code "_"}, repeated elements become a list, and {@code xsi:nil} stays an ordinary attribute
     * ({@code {http://www.w3.org/2001/XMLSchema-instance}nil}). Meant for namespace-aware nodes.
     */
    public static Object toExpandedObject(Node node) {
        if (node.getNodeType() == Node.DOCUMENT_NODE) {
            Map<String, Object> map = new ElementMap(0);
            node = node.getFirstChild();
            if (node == null) {
                return map;
            }
            while (node.getNodeType() != Node.ELEMENT_NODE) {
                node = node.getNextSibling();
            }
            map.put(expandedName(node), toExpandedObject(node));
            return map;
        }
        Object value;
        if (getChildElementCount(node) == 0) {
            String textContent = node.getTextContent();
            value = StringUtils.isBlank(textContent) ? null : textContent;
        } else {
            value = childrenAsObject(node, Xml::expandedName, Xml::toExpandedObject);
        }
        ElementMap attribs = new ElementMap(0);
        NamedNodeMap nodeAttribs = node.getAttributes();
        for (int i = 0; nodeAttribs != null && i < nodeAttribs.getLength(); i++) {
            Node attr = nodeAttribs.item(i);
            String name = attr.getNodeName();
            if (!"xmlns".equals(name) && !name.startsWith("xmlns:")) {
                attribs.put(expandedName(attr), attr.getNodeValue());
            }
        }
        if (attribs.isEmpty()) {
            return value;
        }
        Node nil = nilAttribute(node);
        attribs.nilIs(nil == null ? null : expandedName(nil));
        Map<String, Object> wrapper = new ElementMap(ElementMap.PAIR);
        wrapper.put("_", value);
        wrapper.put("@", attribs);
        return wrapper;
    }

    /**
     * True for a map {@link #toObject(Node)} built of a document or of an element (its children,
     * or its pair): one that names what the XML names, as the XML writes it.
     */
    public static boolean isElement(Object o) {
        return o instanceof ElementMap map && map.is(ElementMap.NAMES) && !map.is(ElementMap.ATTRIBUTES);
    }

    /** True for a map {@link #toObject(Node)} built of XML that is namespace-aware. */
    public static boolean isOfNamespaceAware(Object o) {
        return o instanceof ElementMap map && map.is(ElementMap.AWARE);
    }

    /**
     * What a map {@link #toObject(Node)} built holds now, keyed as {@link #toExpandedObject}
     * keys the XML it was read from: each name by the namespace it was in then, resolved from the
     * declarations in scope where the XML was not namespace-aware, and the declarations left out.
     * A name the map has gained since keeps its spelling. Null when the XML wrote a prefix it never
     * declared, so there is no such reading.
     */
    public static Object expandedOf(Object o) {
        boolean[] undeclared = new boolean[1];
        Object expanded = rekeyed(o, true, undeclared);
        return undeclared[0] ? null : expanded;
    }

    /**
     * What a map {@link #toObject(Node)} built holds now, keyed as {@code toObject(node, true)}
     * keys the XML it was read from: element names without their prefixes, the declarations left out.
     */
    public static Object localOf(Object o) {
        return rekeyed(o, false, null);
    }

    /**
     * {@code actual} with each name both maps have, but in different namespaces, spelled with its
     * namespace so that it is no longer the name {@code expected} has. {@code actual} itself when
     * there is none: only a name both sides know the namespace of can differ by it.
     */
    public static ElementMap apart(ElementMap actual, ElementMap expected) {
        Map<String, String> names = null;
        if (actual.uris != null && expected.uris != null) {
            for (int i = 0; i < actual.urisLength; i += 2) {
                String name = (String) actual.uris[i];
                if (actual.uris[i + 1] instanceof String uri && actual.containsKey(name) && expected.containsKey(name)
                        && expected.uriOf(name) instanceof String other && !uri.equals(other)
                        && !uri.equals(UNDECLARED) && !other.equals(UNDECLARED)) {
                    if (names == null) {
                        names = new HashMap<>();
                    }
                    names.put(name, "{" + uri + "}" + name);
                }
            }
        }
        return names == null ? actual : actual.renamed(names);
    }

    @SuppressWarnings("unchecked")
    private static Object rekeyed(Object o, boolean expanded, boolean[] undeclared) {
        if (o instanceof List<?> list) {
            List<Object> each = new ArrayList<>(list.size());
            list.forEach(item -> each.add(rekeyed(item, expanded, undeclared)));
            return each;
        }
        if (!(o instanceof ElementMap map) || !map.is(ElementMap.NAMES)) {
            return o;
        }
        if (map.is(ElementMap.ATTRIBUTES)) {
            ElementMap attribs = new ElementMap(0);
            map.forEach((name, value) -> {
                String uri = map.uri(name, 0);
                if (!XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(uri)) {
                    String key = expanded ? expandedName(name, uri, undeclared) : name;
                    attribs.add(key, value);
                    if (XSI_NS.equals(uri)) {
                        attribs.setUri(-1, key, uri); // by which the attribute still says nil
                    }
                }
            });
            return attribs;
        }
        if (map.isWrapper()) {
            Object attribs = rekeyed(map.get("@"), expanded, undeclared);
            Object value = rekeyed(map.get("_"), expanded, undeclared);
            if (attribs instanceof Map<?, ?> none && none.isEmpty()) {
                return value;
            }
            ElementMap wrapper = new ElementMap(ElementMap.PAIR);
            wrapper.put("_", value);
            wrapper.put("@", attribs);
            return wrapper;
        }
        ElementMap children = new ElementMap(0);
        map.eachChild((name, at, value) -> {
            String key = expanded ? expandedName(name, map.uri(name, at), undeclared)
                    : name == null ? null : name.substring(name.lastIndexOf(':') + 1);
            Object child = rekeyed(value, expanded, undeclared);
            Object known = children.get(key);
            if (known instanceof List<?>) {
                ((List<Object>) known).add(child);
            } else if (children.containsKey(key)) {
                List<Object> list = new ArrayList<>();
                list.add(known);
                list.add(child);
                children.put(key, list);
            } else {
                children.put(key, child);
            }
        });
        return children;
    }

    private static String expandedName(String name, String uri, boolean[] undeclared) {
        if (uri == null) {
            return name; // in no namespace, or written to the map since
        }
        if (uri.equals(UNDECLARED)) {
            undeclared[0] = true;
            return name;
        }
        return "{" + uri + "}" + name.substring(name.indexOf(':') + 1);
    }

    private static String expandedName(Node node) {
        String local = node.getLocalName();
        if (local == null) {
            return node.getNodeName();
        }
        String uri = node.getNamespaceURI();
        return uri == null ? local : "{" + uri + "}" + local;
    }

    /**
     * The namespace URI of an element whether or not its document is namespace-aware: on a
     * prefix-blind DOM the prefix is resolved against the xmlns declarations in scope.
     */
    public static String getNamespaceUri(Element element) {
        if (element.getLocalName() != null) {
            return element.getNamespaceURI();
        }
        String name = element.getNodeName();
        int pos = name.indexOf(':');
        return declaredUri(element, pos == -1 ? "xmlns" : "xmlns:" + name.substring(0, pos));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> childrenAsObject(Node node, java.util.function.Function<Node, String> naming,
                                                        java.util.function.Function<Node, Object> converter) {
        NodeList nodes = node.getChildNodes();
        int childCount = nodes.getLength();
        Map<String, Object> map = new ElementMap(0);
        for (int i = 0; i < childCount; i++) {
            Node child = nodes.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            String childName = naming.apply(child);
            Object childValue = converter.apply(child);
            if (map.containsKey(childName)) {
                Object temp = map.get(childName);
                if (temp instanceof List) {
                    ((List<Object>) temp).add(childValue);
                } else {
                    List<Object> list = new ArrayList<>(childCount);
                    map.put(childName, list);
                    list.add(temp);
                    list.add(childValue);
                }
            } else {
                map.put(childName, childValue);
            }
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    private static Object getElementAsObject(Node node, int names, Declared scope) {
        boolean removeNamespace = names == 0;
        int childElementCount = getChildElementCount(node);
        if (childElementCount == 0) {
            String textContent = node.getTextContent();
            return StringUtils.isBlank(textContent) ? null:
                    textContent;
        }
        ElementMap map = new ElementMap(names);
        NodeList nodes = node.getChildNodes();
        int childCount = nodes.getLength();
        String first = null;
        boolean prefixesVary = false;
        long locals = 0; // a bit for the local name of each child, once their prefixes are not all one
        for (int i = 0; i < childCount; i++) {
            Node child = nodes.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            String childName = removeNamespace
                    ? PREFIX.matcher(child.getNodeName()).replaceFirst("") : child.getNodeName();
            Declared own = scope == null ? null : declared(child, scope);
            Object childValue = toObject(child, names, own);
            boolean repeated = map.containsKey(childName);
            // auto detect repeating elements
            if (repeated) {
                Object temp = map.get(childName);
                if (temp instanceof List) {
                    List<Object> list = (List<Object>) temp;
                    list.add(childValue);
                } else {
                    List<Object> list = new ArrayList<>(childCount);
                    map.add(childName, list);
                    list.add(temp);
                    list.add(childValue);
                }
            } else {
                map.add(childName, childValue);
            }
            if (removeNamespace) {
                continue;
            }
            map.named(childName, namespaceOf(child, childName, false, own), repeated);
            if (!repeated && map.order == null) {
                // two names can share a local name only once the prefixes are not all one
                if (first == null) {
                    first = childName;
                } else if (prefixesVary) {
                    if (locals == 0) {
                        for (String name : map.keySet()) {
                            if (name != childName) { // the key just put is this very string
                                locals |= localBit(name);
                            }
                        }
                    }
                    long local = localBit(childName);
                    if ((locals & local) != 0) {
                        map.orderIfShared(childName);
                    }
                    locals |= local;
                } else if (!samePrefix(first, childName)) {
                    prefixesVary = true;
                    map.orderIfShared(childName);
                }
            }
        }
        return map;
    }

    // one of 64 bits by the local name, so that two names of one local name have one bit
    private static long localBit(String name) {
        int colon = name.indexOf(':');
        int hash = 0;
        if (colon == -1) {
            hash = name.hashCode();
        } else {
            for (int i = colon + 1; i < name.length(); i++) {
                hash = 31 * hash + name.charAt(i);
            }
        }
        return 1L << (hash & 63);
    }

    private static boolean samePrefix(String name, String other) {
        int colon = name.indexOf(':');
        return other.indexOf(':') == colon && (colon == -1 || other.regionMatches(0, name, 0, colon));
    }

    public static int getChildElementCount(Node node) {
        NodeList nodes = node.getChildNodes();
        int childCount = nodes.getLength();
        int childElementCount = 0;
        for (int i = 0; i < childCount; i++) {
            Node child = nodes.item(i);
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                childElementCount++;
            }
        }
        return childElementCount;
    }

    private static ElementMap getAttributes(Node node, int names, Declared scope) {
        NamedNodeMap attribs = node.getAttributes();
        int attribCount = attribs.getLength();
        ElementMap map = new ElementMap(names == 0 ? 0 : names | ElementMap.ATTRIBUTES);
        for (int j = 0; j < attribCount; j++) {
            Node attrib = attribs.item(j);
            String name = attrib.getNodeName();
            map.add(name, attrib.getNodeValue());
            if (names != 0) {
                map.named(name, namespaceOf(attrib, name, true, scope), false);
            }
        }
        return map;
    }

    // ========== Ordered projection ==========

    private static final String XSI_NS = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;

    private record Step(String name, int occurrence) {

    }

    // a written segment's name and trailing [n]; the name may hold any character, '[' included
    private static Step step(String segment) {
        int open = segment.lastIndexOf('[');
        if (open < 1 || !segment.endsWith("]")) {
            return null;
        }
        String digits = segment.substring(open + 1, segment.length() - 1);
        if (digits.isEmpty() || digits.length() > 9 || digits.charAt(0) == '0') {
            return null;
        }
        for (int i = 0; i < digits.length(); i++) {
            if (digits.charAt(i) < '0' || digits.charAt(i) > '9') {
                return null;
            }
        }
        return new Step(segment.substring(0, open), Integer.parseInt(digits));
    }

    /**
     * The ordered projection of an element, or of a document's root: {@code {name, attrs, nil, type, children}}.
     * {@code name} and the keys of {@code attrs} are expanded names ({@code {uri}local}, a no-namespace name bare);
     * {@code attrs} holds neither xmlns declarations nor xsi attributes; {@code nil} is true iff {@code xsi:nil} is
     * {@code true} or {@code 1}; {@code type} is the {@code xsi:type} QName as an expanded name (lexical where its
     * prefix is unbound), else null; {@code children} lists element children (maps) and text children (strings) in
     * document order. Adjacent text and CDATA is one text child, a dropped comment or processing instruction
     * included; a whitespace-only text child beside an element child is dropped unless {@code xml:space="preserve"}
     * is in scope. Meant for a namespace-aware document such as {@link #parseStrict} returns.
     * <p>
     * Its addresses ({@link #address}) are JSON Pointers whose segments are {@code name[occurrence]}, counted from 1
     * among same-name sibling elements, {@code @name} for an attribute and {@code #text[occurrence]} for a text
     * child, each segment escaped as JSON Pointer escapes it ({@code ~0}, {@code ~1}).
     */
    public static Map<String, Object> project(Node node) {
        Element element = node.getNodeType() == Node.DOCUMENT_NODE ? ((Document) node).getDocumentElement() : (Element) node;
        Node parent = element.getParentNode();
        boolean preserve = parent != null && parent.getNodeType() == Node.ELEMENT_NODE && isSpacePreserved((Element) parent);
        return projectElement(element, preserve);
    }

    private static Map<String, Object> projectElement(Element element, boolean preserve) {
        Map<String, Object> attrs = new TreeMap<>();
        boolean nil = false;
        String type = null;
        NamedNodeMap nodeAttrs = element.getAttributes();
        for (int i = 0; i < nodeAttrs.getLength(); i++) {
            Attr attr = (Attr) nodeAttrs.item(i);
            if (isNamespaceDeclaration(attr)) {
                continue;
            }
            if (XSI_NS.equals(attr.getNamespaceURI())) {
                if ("nil".equals(attr.getLocalName())) {
                    nil = "true".equals(attr.getValue()) || "1".equals(attr.getValue());
                } else if ("type".equals(attr.getLocalName())) {
                    type = expandQName(element, attr.getValue().trim());
                }
                continue;
            }
            attrs.put(expandedName(attr), attr.getValue());
        }
        Attr space = element.getAttributeNodeNS(XMLConstants.XML_NS_URI, "space");
        if (space != null) {
            preserve = "preserve".equals(space.getValue());
        }
        List<Object> children = new ArrayList<>();
        for (Object part : childParts(element, preserve)) {
            if (part instanceof TextRun run) {
                children.add(run.text());
            } else {
                children.add(projectElement((Element) part, preserve));
            }
        }
        Map<String, Object> map = new LinkedHashMap<>(5);
        map.put("name", expandedName(element));
        map.put("attrs", new LinkedHashMap<>(attrs));
        map.put("nil", nil);
        map.put("type", type);
        map.put("children", children);
        return map;
    }

    private record TextRun(List<Node> nodes) {

        String text() {
            StringBuilder sb = new StringBuilder();
            nodes.forEach(n -> sb.append(n.getNodeValue()));
            return sb.toString();
        }

    }

    // child elements and the text runs between them, in document order
    private static List<Object> childParts(Element element, boolean preserve) {
        List<Object> parts = new ArrayList<>();
        TextRun run = null;
        boolean hasElement = false;
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            switch (child.getNodeType()) {
                case Node.ELEMENT_NODE -> {
                    hasElement = true;
                    parts.add(child);
                    run = null;
                }
                case Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    if (run == null) {
                        run = new TextRun(new ArrayList<>());
                        parts.add(run);
                    }
                    run.nodes().add(child);
                }
                default -> {
                }
            }
        }
        boolean dropWhitespace = hasElement && !preserve;
        parts.removeIf(part -> part instanceof TextRun r && (r.text().isEmpty() || dropWhitespace && isXmlWhitespace(r.text())));
        return parts;
    }

    private static boolean isXmlWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return false;
            }
        }
        return true;
    }

    private static boolean isSpacePreserved(Element element) {
        for (Node node = element; node != null && node.getNodeType() == Node.ELEMENT_NODE; node = node.getParentNode()) {
            Attr space = ((Element) node).getAttributeNodeNS(XMLConstants.XML_NS_URI, "space");
            if (space != null) {
                return "preserve".equals(space.getValue());
            }
        }
        return false;
    }

    private static boolean isNamespaceDeclaration(Attr attr) {
        String name = attr.getName();
        return XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())
                || "xmlns".equals(name) || name.startsWith("xmlns:");
    }

    private static String expandQName(Element context, String qname) {
        int colon = qname.indexOf(':');
        String prefix = colon == -1 ? null : qname.substring(0, colon);
        String local = qname.substring(colon + 1);
        String uri = "xml".equals(prefix) ? XMLConstants.XML_NS_URI : context.lookupNamespaceURI(prefix);
        if (uri == null || uri.isEmpty()) {
            return prefix == null ? local : qname;
        }
        return "{" + uri + "}" + local;
    }

    private static String localPart(String expandedName) {
        return expandedName.startsWith("{") ? expandedName.substring(expandedName.lastIndexOf('}') + 1) : expandedName;
    }

    private static int elementOccurrence(Element element) {
        String name = expandedName(element);
        int occurrence = 1;
        for (Node n = element.getPreviousSibling(); n != null; n = n.getPreviousSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && name.equals(expandedName(n))) {
                occurrence++;
            }
        }
        return occurrence;
    }

    private static String escapeSegment(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }

    // null for a '~' that is neither ~0 nor ~1
    private static String unescapeSegment(String segment) {
        StringBuilder sb = new StringBuilder(segment.length());
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c != '~') {
                sb.append(c);
            } else if (i + 1 < segment.length() && (segment.charAt(i + 1) == '0' || segment.charAt(i + 1) == '1')) {
                sb.append(segment.charAt(++i) == '0' ? '~' : '/');
            } else {
                return null;
            }
        }
        return sb.toString();
    }

    /**
     * The {@link #project projection} address of an element, an attribute or a text node (the text child its run
     * forms); null for a node the projection drops: an xmlns declaration, an xsi attribute, a comment, a processing
     * instruction or a dropped whitespace run.
     */
    public static String address(Node node) {
        Deque<String> segments = new ArrayDeque<>();
        Element element;
        switch (node.getNodeType()) {
            case Node.ELEMENT_NODE -> element = (Element) node;
            case Node.ATTRIBUTE_NODE -> {
                Attr attr = (Attr) node;
                if (isNamespaceDeclaration(attr) || XSI_NS.equals(attr.getNamespaceURI())) {
                    return null;
                }
                segments.push("@" + expandedName(attr));
                element = attr.getOwnerElement();
            }
            case Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                if (!(node.getParentNode() instanceof Element parent)) {
                    return null;
                }
                int occurrence = 0;
                String segment = null;
                for (Object part : childParts(parent, isSpacePreserved(parent))) {
                    if (part instanceof TextRun run) {
                        occurrence++;
                        if (run.nodes().contains(node)) {
                            segment = "#text[" + occurrence + "]";
                            break;
                        }
                    }
                }
                if (segment == null) {
                    return null;
                }
                segments.push(segment);
                element = parent;
            }
            default -> {
                return null;
            }
        }
        for (Node n = element; n != null && n.getNodeType() == Node.ELEMENT_NODE; n = n.getParentNode()) {
            segments.push(expandedName(n) + "[" + elementOccurrence((Element) n) + "]");
        }
        StringBuilder sb = new StringBuilder();
        for (String segment : segments) {
            sb.append('/').append(escapeSegment(segment));
        }
        return sb.toString();
    }

    private static List<String> decodeAddress(String address) {
        if (address == null || !address.startsWith("/") || address.length() == 1) {
            return null;
        }
        List<String> segments = new ArrayList<>();
        for (String segment : address.substring(1).split("/", -1)) {
            String decoded = unescapeSegment(segment);
            if (decoded == null) {
                return null;
            }
            segments.add(decoded);
        }
        return segments;
    }

    // the expanded name a written segment name selects among those present: itself, else the one with that local part
    private static String selectName(String written, Collection<String> present) {
        if (present.contains(written)) {
            return written;
        }
        if (written.startsWith("{")) {
            return null;
        }
        String found = null;
        for (String name : present) {
            if (localPart(name).equals(written)) {
                if (found != null && !found.equals(name)) {
                    return null;
                }
                found = name;
            }
        }
        return found;
    }

    /**
     * The node at a {@link #project projection} address under a document or its root element: an element, an
     * attribute, or the first node of a text child's run; null where the address selects nothing. A segment may name
     * an element or attribute by its bare local name where one expanded name at that level has that local part.
     */
    public static Node nodeAt(Node node, String address) {
        List<String> segments = decodeAddress(address);
        if (segments == null) {
            return null;
        }
        Element root = node.getNodeType() == Node.DOCUMENT_NODE ? ((Document) node).getDocumentElement() : (Element) node;
        Element current = null;
        for (int i = 0; i < segments.size(); i++) {
            String segment = segments.get(i);
            boolean last = i == segments.size() - 1;
            if (current == null) {
                Step step = step(segment);
                if (step == null || step.occurrence() != 1
                        || !expandedName(root).equals(selectName(step.name(), List.of(expandedName(root))))) {
                    return null;
                }
                current = root;
                continue;
            }
            if (segment.startsWith("@")) {
                if (!last) {
                    return null;
                }
                Map<String, Attr> attrs = new LinkedHashMap<>();
                NamedNodeMap nodeAttrs = current.getAttributes();
                for (int j = 0; j < nodeAttrs.getLength(); j++) {
                    Attr attr = (Attr) nodeAttrs.item(j);
                    if (!isNamespaceDeclaration(attr) && !XSI_NS.equals(attr.getNamespaceURI())) {
                        attrs.put(expandedName(attr), attr);
                    }
                }
                String name = selectName(segment.substring(1), attrs.keySet());
                return name == null ? null : attrs.get(name);
            }
            Step step = step(segment);
            if (step == null) {
                return null;
            }
            int occurrence = step.occurrence();
            List<Object> parts = childParts(current, isSpacePreserved(current));
            if ("#text".equals(step.name())) {
                if (!last) {
                    return null;
                }
                for (Object part : parts) {
                    if (part instanceof TextRun run && --occurrence == 0) {
                        return run.nodes().getFirst();
                    }
                }
                return null;
            }
            List<String> names = new ArrayList<>();
            for (Object part : parts) {
                if (part instanceof Element e) {
                    names.add(expandedName(e));
                }
            }
            String name = selectName(step.name(), names);
            Element next = null;
            for (Object part : parts) {
                if (part instanceof Element e && expandedName(e).equals(name) && --occurrence == 0) {
                    next = e;
                    break;
                }
            }
            if (next == null) {
                return null;
            }
            current = next;
        }
        return current;
    }

    /**
     * The value at a {@link #project projection} address within a projection: an element's map, an attribute's
     * value or a text child's string; null where the address selects nothing. Names resolve as {@link #nodeAt}.
     */
    @SuppressWarnings("unchecked")
    public static Object projectionAt(Map<String, Object> projection, String address) {
        List<String> segments = decodeAddress(address);
        if (segments == null) {
            return null;
        }
        Map<String, Object> current = null;
        for (int i = 0; i < segments.size(); i++) {
            String segment = segments.get(i);
            boolean last = i == segments.size() - 1;
            if (current == null) {
                String rootName = (String) projection.get("name");
                Step step = step(segment);
                if (step == null || step.occurrence() != 1 || !rootName.equals(selectName(step.name(), List.of(rootName)))) {
                    return null;
                }
                current = projection;
                continue;
            }
            if (segment.startsWith("@")) {
                if (!last) {
                    return null;
                }
                Map<String, Object> attrs = (Map<String, Object>) current.get("attrs");
                String name = selectName(segment.substring(1), attrs.keySet());
                return name == null ? null : attrs.get(name);
            }
            Step step = step(segment);
            if (step == null) {
                return null;
            }
            int occurrence = step.occurrence();
            List<Object> children = (List<Object>) current.get("children");
            if ("#text".equals(step.name())) {
                if (!last) {
                    return null;
                }
                for (Object child : children) {
                    if (child instanceof String text && --occurrence == 0) {
                        return text;
                    }
                }
                return null;
            }
            List<String> names = new ArrayList<>();
            for (Object child : children) {
                if (child instanceof Map<?, ?> map) {
                    names.add((String) map.get("name"));
                }
            }
            String name = selectName(step.name(), names);
            Map<String, Object> next = null;
            for (Object child : children) {
                if (child instanceof Map<?, ?> map && map.get("name").equals(name) && --occurrence == 0) {
                    next = (Map<String, Object>) map;
                    break;
                }
            }
            if (next == null) {
                return null;
            }
            current = next;
        }
        return current;
    }

    /**
     * A namespace-aware document whose {@link #project projection} is the one given. Every namespace is bound to a
     * prefix declared on the root ({@code xsi} for the schema-instance namespace, {@code nsN} for the others), so an
     * unprefixed {@code type} keeps naming no namespace.
     */
    public static Document fromProjection(Map<String, Object> projection) {
        Map<String, String> prefixes = new LinkedHashMap<>();
        Set<String> lexicalPrefixes = new HashSet<>();
        collectNamespaces(projection, prefixes, lexicalPrefixes);
        int n = 0;
        for (Map.Entry<String, String> entry : prefixes.entrySet()) {
            if (XMLConstants.XML_NS_URI.equals(entry.getKey())) {
                entry.setValue("xml");
            } else if (XSI_NS.equals(entry.getKey()) && !lexicalPrefixes.contains("xsi")) {
                entry.setValue("xsi");
            } else {
                String prefix;
                do {
                    prefix = "ns" + n++;
                } while (lexicalPrefixes.contains(prefix));
                entry.setValue(prefix);
            }
        }
        Document doc = newDocument();
        Element root = buildElement(doc, projection, prefixes);
        prefixes.forEach((uri, prefix) -> {
            if (!"xml".equals(prefix)) {
                root.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:" + prefix, uri);
            }
        });
        doc.appendChild(root);
        return doc;
    }

    @SuppressWarnings("unchecked")
    private static void collectNamespaces(Map<String, Object> projection, Map<String, String> uris, Set<String> lexicalPrefixes) {
        addNamespace((String) projection.get("name"), uris);
        Map<String, Object> attrs = (Map<String, Object>) projection.get("attrs");
        if (attrs != null) {
            attrs.keySet().forEach(name -> addNamespace(name, uris));
        }
        String type = (String) projection.get("type");
        if (Boolean.TRUE.equals(projection.get("nil")) || type != null) {
            uris.putIfAbsent(XSI_NS, null);
        }
        if (type != null) {
            if (type.startsWith("{")) {
                addNamespace(type, uris);
            } else if (type.indexOf(':') != -1) {
                lexicalPrefixes.add(type.substring(0, type.indexOf(':')));
            }
        }
        List<Object> children = (List<Object>) projection.get("children");
        if (children != null) {
            for (Object child : children) {
                if (child instanceof Map<?, ?> map) {
                    collectNamespaces((Map<String, Object>) map, uris, lexicalPrefixes);
                }
            }
        }
    }

    private static void addNamespace(String expandedName, Map<String, String> uris) {
        if (expandedName.startsWith("{")) {
            uris.putIfAbsent(expandedName.substring(1, expandedName.lastIndexOf('}')), null);
        }
    }

    private static String qualifiedName(String expandedName, Map<String, String> prefixes) {
        if (!expandedName.startsWith("{")) {
            return expandedName;
        }
        String uri = expandedName.substring(1, expandedName.lastIndexOf('}'));
        return prefixes.get(uri) + ":" + localPart(expandedName);
    }

    private static String namespaceOf(String expandedName) {
        return expandedName.startsWith("{") ? expandedName.substring(1, expandedName.lastIndexOf('}')) : null;
    }

    @SuppressWarnings("unchecked")
    private static Element buildElement(Document doc, Map<String, Object> projection, Map<String, String> prefixes) {
        String name = (String) projection.get("name");
        Element element = doc.createElementNS(namespaceOf(name), qualifiedName(name, prefixes));
        Map<String, Object> attrs = (Map<String, Object>) projection.get("attrs");
        if (attrs != null) {
            attrs.forEach((attrName, value) ->
                    element.setAttributeNS(namespaceOf(attrName), qualifiedName(attrName, prefixes), value == null ? "" : value.toString()));
        }
        if (Boolean.TRUE.equals(projection.get("nil"))) {
            element.setAttributeNS(XSI_NS, prefixes.get(XSI_NS) + ":nil", "true");
        }
        String type = (String) projection.get("type");
        if (type != null) {
            element.setAttributeNS(XSI_NS, prefixes.get(XSI_NS) + ":type", qualifiedName(type, prefixes));
        }
        List<Object> children = (List<Object>) projection.get("children");
        if (children != null) {
            for (Object child : children) {
                if (child instanceof Map<?, ?> map) {
                    element.appendChild(buildElement(doc, (Map<String, Object>) map, prefixes));
                } else if (child != null) {
                    element.appendChild(doc.createTextNode(child.toString()));
                }
            }
        }
        return element;
    }

    // ========== XPath utilities ==========

    /**
     * True when the node's document was parsed (or built) namespace-aware, so element and
     * attribute names carry a namespace URI and XPath steps must use prefixes the document binds.
     */
    public static boolean isNamespaceAware(Node node) {
        Document doc = documentOf(node);
        Element root = doc == null ? null : doc.getDocumentElement();
        return root != null && root.getLocalName() != null;
    }

    // every prefix bound anywhere in the document, the first binding in document order winning
    private static Map<String, String> collectPrefixes(Document doc) {
        Map<String, String> prefixes = new HashMap<>();
        NodeList elements = doc.getElementsByTagName("*");
        for (int i = 0; i < elements.getLength(); i++) {
            Element element = (Element) elements.item(i);
            if (element.getPrefix() != null && element.getNamespaceURI() != null) {
                prefixes.putIfAbsent(element.getPrefix(), element.getNamespaceURI());
            }
            NamedNodeMap attribs = element.getAttributes();
            for (int j = 0; j < attribs.getLength(); j++) {
                Node attr = attribs.item(j);
                String name = attr.getNodeName();
                if (name.startsWith("xmlns:")) {
                    prefixes.putIfAbsent(name.substring(6), attr.getNodeValue());
                } else if (attr.getPrefix() != null && attr.getNamespaceURI() != null) {
                    prefixes.putIfAbsent(attr.getPrefix(), attr.getNamespaceURI());
                }
            }
        }
        return prefixes;
    }

    private static Document documentOf(Node node) {
        return node.getNodeType() == Node.DOCUMENT_NODE ? (Document) node : node.getOwnerDocument();
    }

    private static String namespaceOf(Document doc, String qualifiedName, Map<String, String> namespaces) {
        int pos = qualifiedName.indexOf(':');
        if (pos == -1) {
            return null;
        }
        String prefix = qualifiedName.substring(0, pos);
        if (XMLConstants.XML_NS_PREFIX.equals(prefix)) {
            return XMLConstants.XML_NS_URI;
        }
        String uri = namespaces == null ? null : namespaces.get(prefix);
        if (uri == null) {
            uri = collectPrefixes(doc).get(prefix);
        }
        if (uri == null) {
            throw new RuntimeException("namespace prefix '" + prefix + "' is neither configured nor declared in the document: " + qualifiedName);
        }
        return uri;
    }

    private static void declareNamespace(Element element, String name, String uri) {
        if (isNamespaceAware(element)) {
            element.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, name, uri);
        } else {
            element.setAttribute(name, uri);
        }
    }

    private static NamespaceContext namespaceContext(Map<String, String> prefixes) {
        return new NamespaceContext() {
            @Override
            public String getNamespaceURI(String prefix) {
                if (XMLConstants.XML_NS_PREFIX.equals(prefix)) {
                    return XMLConstants.XML_NS_URI;
                }
                return prefixes.getOrDefault(prefix, XMLConstants.NULL_NS_URI);
            }

            @Override
            public String getPrefix(String uri) {
                Iterator<String> it = getPrefixes(uri);
                return it.hasNext() ? it.next() : null;
            }

            @Override
            public Iterator<String> getPrefixes(String uri) {
                return prefixes.entrySet().stream()
                        .filter(e -> e.getValue().equals(uri)).map(Map.Entry::getKey).iterator();
            }
        };
    }

    // on a namespace-aware document a step's prefix resolves through the given bindings
    // first, then through the prefixes the document itself declares
    private static XPathExpression compile(Node node, String path, Map<String, String> namespaces) {
        XPathFactory xPathfactory = xpathFactory();
        XPath xpath = xPathfactory.newXPath();
        if (isNamespaceAware(node)) {
            Map<String, String> prefixes = collectPrefixes(documentOf(node));
            if (namespaces != null) {
                prefixes.putAll(namespaces);
            }
            xpath.setNamespaceContext(namespaceContext(prefixes));
        }
        try {
            return xpath.compile(path);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static NodeList getNodeListByPath(Node node, String path) {
        return getNodeListByPath(node, path, null);
    }

    public static NodeList getNodeListByPath(Node node, String path, Map<String, String> namespaces) {
        XPathExpression expr = compile(node, path, namespaces);
        try {
            return (NodeList) expr.evaluate(node, XPathConstants.NODESET);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static String getTextValueByPath(Node node, String path) {
        return getTextValueByPath(node, path, null);
    }

    public static String getTextValueByPath(Node node, String path, Map<String, String> namespaces) {
        XPathExpression expr = compile(node, path, namespaces);
        try {
            return expr.evaluate(node);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static Node getNodeByPath(Node node, String path, boolean create) {
        return getNodeByPath(node, path, create, null);
    }

    public static Node getNodeByPath(Node node, String path, boolean create, Map<String, String> namespaces) {
        String searchPath = create && !isNamespaceAware(node) ? stripNameSpacePrefixes(path) : path;
        XPathExpression expr = compile(node, searchPath, namespaces);
        Node result;
        try {
            result = (Node) expr.evaluate(node, XPathConstants.NODE);
        } catch (XPathExpressionException e) {
            throw new RuntimeException(e);
        }
        if (result == null && create) {
            Document doc = node.getNodeType() == Node.DOCUMENT_NODE ? (Document) node : node.getOwnerDocument();
            return createNodeByPath(doc, path, namespaces);
        } else {
            return result;
        }
    }

    public static String stripNameSpacePrefixes(String path) {
        if (path.indexOf(':') == -1) {
            return path;
        }
        StringBuilder sb = new StringBuilder();
        for (String s : path.split("/")) {
            if (!sb.isEmpty() || path.startsWith("/")) {
                sb.append('/');
            }
            int pos = s.lastIndexOf(':');
            if (pos == -1) {
                sb.append(s);
            } else {
                sb.append(s.substring(pos + 1));
            }
        }
        return sb.toString();
    }

    public static Node createNodeByPath(Document doc, String path) {
        return createNodeByPath(doc, path, null);
    }

    public static Node createNodeByPath(Document doc, String path, Map<String, String> namespaces) {
        int pos = path.lastIndexOf('/');
        if (pos == 0) { // root
            Node root = doc.getDocumentElement();
            if (root == null) {
                root = createElement(doc, path.substring(1), null, null);
                doc.appendChild(root);
            } else if (isNamespaceAware(doc)) {
                String step = path.substring(1);
                int bracketPos = step.indexOf('[');
                if (bracketPos != -1) {
                    step = step.substring(0, bracketPos);
                }
                String uri = namespaceOf(doc, step, namespaces);
                String local = step.substring(step.indexOf(':') + 1);
                if (!local.equals(root.getLocalName()) || !Objects.equals(uri, root.getNamespaceURI())) {
                    throw new RuntimeException("xpath root step '" + step + "' does not match the document root '"
                            + expandedName(root) + "'");
                }
            }
            return root;
        }
        String left = path.substring(0, pos);
        Node parent = getNodeByPath(doc, left, true, namespaces);
        String right = path.substring(pos + 1);
        if (right.startsWith("@")) { // attribute
            Element parentElement = (Element) parent;
            right = right.substring(1);
            if (isNamespaceAware(doc)) {
                String uri = namespaceOf(doc, right, namespaces);
                if (uri == null) {
                    parentElement.setAttributeNS(null, right, "");
                    return parentElement.getAttributeNodeNS(null, right);
                }
                String local = right.substring(right.indexOf(':') + 1);
                String prefix = bindPrefix(parentElement, parentElement, right.substring(0, right.indexOf(':')), uri, namespaces);
                parentElement.setAttributeNS(uri, prefix + ":" + local, "");
                return parentElement.getAttributeNodeNS(uri, local);
            } else {
                parentElement.setAttribute(right, "");
            }
            return parentElement.getAttributeNode(right);
        } else {
            int bracketPos = right.indexOf('[');
            if (bracketPos != -1) { // index, we assume it is 1 and still append
                right = right.substring(0, bracketPos);
            }
            Element element = isNamespaceAware(doc)
                    ? createElementNS(parent, right, namespaces) : createElement(parent, right, null, null);
            parent.appendChild(element);
            return element;
        }
    }

    private static Element createElementNS(Node parent, String name, Map<String, String> namespaces) {
        Document doc = documentOf(parent);
        String uri = namespaceOf(doc, name, namespaces);
        if (uri == null) {
            return doc.createElementNS(null, name);
        }
        String requested = name.substring(0, name.indexOf(':'));
        String local = name.substring(requested.length() + 1);
        Element element = doc.createElementNS(uri, requested + ":" + local);
        String prefix = bindPrefix(parent, element, requested, uri, namespaces);
        element.setPrefix(prefix);
        return element;
    }

    /**
     * The prefix a new name in {@code uri} takes under {@code scope}: one already bound there to
     * {@code uri}, else {@code requested} declared on {@code target} when that rebinds nothing in
     * scope, else a generated one used nowhere in the document nor in {@code namespaces}, since
     * XPath resolves a document prefix by its first declaration anywhere. A prefix is never
     * rebound, so names already using it keep their namespace.
     */
    private static String bindPrefix(Node scope, Element target, String requested, String uri, Map<String, String> namespaces) {
        if (XMLConstants.XML_NS_URI.equals(uri)) {
            return XMLConstants.XML_NS_PREFIX;
        }
        String inScope = scope.lookupPrefix(uri);
        if (inScope != null && uri.equals(scope.lookupNamespaceURI(inScope))) {
            return inScope;
        }
        String prefix = requested;
        if (isPrefixTaken(scope, prefix)) {
            Map<String, String> used = collectPrefixes(documentOf(scope));
            int i = 0;
            do {
                prefix = "ns" + i++;
            } while (used.containsKey(prefix) || (namespaces != null && namespaces.containsKey(prefix)) || isPrefixTaken(scope, prefix));
        }
        declareNamespace(target, "xmlns:" + prefix, uri);
        return prefix;
    }

    private static boolean isPrefixTaken(Node scope, String prefix) {
        if (scope.lookupNamespaceURI(prefix) != null) {
            return true;
        }
        NamedNodeMap attribs = scope.getAttributes();
        for (int i = 0; attribs != null && i < attribs.getLength(); i++) {
            if (prefix.equals(attribs.item(i).getPrefix())) {
                return true;
            }
        }
        return false;
    }

    public static void setByPath(Node doc, String path, String value) {
        setByPath(doc, path, value, null);
    }

    public static void setByPath(Node doc, String path, String value, Map<String, String> namespaces) {
        Node node = getNodeByPath(doc, path, true, namespaces);
        if (node.getNodeType() == Node.ATTRIBUTE_NODE) {
            node.setNodeValue(value);
        } else if (node.hasChildNodes() && node.getFirstChild().getNodeType() == Node.TEXT_NODE) {
            node.getFirstChild().setTextContent(value);
        } else if (node.getNodeType() == Node.ELEMENT_NODE) {
            node.setTextContent(value);
        }
    }

    public static void setByPath(Document doc, String path, Node in) {
        setByPath(doc, path, in, null);
    }

    public static void setByPath(Document doc, String path, Node in, Map<String, String> namespaces) {
        if (in instanceof Document root) {
            in = root.getDocumentElement(); // not the first child, which can be a comment
        }
        Node node = getNodeByPath(doc, path, true, namespaces);
        if (node == null) {
            throw new RuntimeException("no results for xpath: " + path);
        }
        if (isNamespaceAware(doc) && !isNamespaceAware(in) && in.getNodeType() == Node.ELEMENT_NODE) {
            try {
                in = toXmlDoc(toString(in), true).getDocumentElement();
            } catch (RuntimeException undeclaredPrefix) {
                // imported as it is, by prefixed name
            }
        }
        Node newNode = doc.importNode(in, true);
        if (node.hasChildNodes() && node.getFirstChild().getNodeType() == Node.TEXT_NODE) {
            node.replaceChild(newNode, node.getFirstChild());
        } else {
            node.appendChild(newNode);
        }
    }

    public static void removeByPath(Document doc, String path) {
        removeByPath(doc, path, null);
    }

    public static void removeByPath(Document doc, String path, Map<String, String> namespaces) {
        Node node = getNodeByPath(doc, path, false, namespaces);
        if (node == null) {
            return;
        }
        if (node.getNodeType() == Node.ATTRIBUTE_NODE) {
            Element parent = ((Attr) node).getOwnerElement();
            parent.removeAttribute(node.getNodeName());
        } else {
            Node parent = node.getParentNode();
            if (parent != null) {
                parent.removeChild(node);
            }
        }
    }

    public static Document toNewDocument(Node in) {
        Document doc = newDocument();
        Node node = doc.importNode(in, true);
        // inherit in-scope xmlns:* declarations from the source node's
        // ancestors so a subtree lifted out of a bigger document stays
        // self-contained — otherwise prefixed names referencing an ancestor
        // namespace (e.g. xsi:nil) fail to serialize.
        if (in.getNodeType() == Node.ELEMENT_NODE && node.getNodeType() == Node.ELEMENT_NODE) {
            Element target = (Element) node;
            Map<String, String> inherited = collectAncestorNamespaces(in);
            for (Map.Entry<String, String> e : inherited.entrySet()) {
                if (target.getAttributeNode(e.getKey()) == null) {
                    declareNamespace(target, e.getKey(), e.getValue());
                }
            }
        }
        doc.appendChild(node);
        return doc;
    }

    private static Map<String, String> collectAncestorNamespaces(Node node) {
        Map<String, String> inherited = new LinkedHashMap<>();
        Node parent = node.getParentNode();
        while (parent != null && parent.getNodeType() == Node.ELEMENT_NODE) {
            NamedNodeMap attribs = parent.getAttributes();
            if (attribs != null) {
                for (int i = 0; i < attribs.getLength(); i++) {
                    Node attr = attribs.item(i);
                    String name = attr.getNodeName();
                    if (("xmlns".equals(name) || name.startsWith("xmlns:"))
                            && !inherited.containsKey(name)) {
                        inherited.put(name, attr.getNodeValue());
                    }
                }
            }
            parent = parent.getParentNode();
        }
        return inherited;
    }

}
