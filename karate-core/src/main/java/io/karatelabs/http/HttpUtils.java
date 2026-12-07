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
package io.karatelabs.http;

import io.karatelabs.common.*;
import net.minidev.json.JSONValue;
import net.minidev.json.parser.JSONParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.QueryStringEncoder;

import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class HttpUtils {

    private static final Logger logger = LoggerFactory.getLogger(HttpUtils.class);

    public static final byte[] ZERO_BYTES = new byte[0];
    public static final int MEGABYTE = 1024 * 1024;

    // the lenient guess (unquoted keys, single quotes, trailing commas) minus the one thing
    // that makes it lie: minidev otherwise stops at the first complete value and discards the
    // rest, so NDJSON arrives as its first line and the caller never learns the body was more
    private static final int LENIENT_WHOLE_DOCUMENT = JSONParser.MODE_PERMISSIVE & ~JSONParser.ACCEPT_TAILLING_DATA;

    public enum Method {

        GET("GET"),
        POST("POST"),
        PUT("PUT"),
        DELETE("DELETE"),
        HEAD("HEAD"),
        OPTIONS("OPTIONS"),
        TRACE("TRACE"),
        CONNECT("CONNECT"),
        PATCH("PATCH");

        public final String key;

        Method(String key) {
            this.key = key;
        }

    }

    public enum Header {

        ACCEPT("Accept"),
        ALLOW("Allow"),
        CACHE_CONTROL("Cache-Control"),
        CONTENT_LENGTH("Content-Length"),
        CONTENT_TYPE("Content-Type"),
        COOKIE("Cookie"),
        LOCATION("Location"),
        SET_COOKIE("Set-Cookie"),
        TRANSFER_ENCODING("Transfer-Encoding");

        public final String key;

        Header(String key) {
            this.key = key;
        }

        public static String[] keys() {
            return Arrays.stream(values()).map(v -> v.key).toArray(String[]::new);
        }

    }

    // splits on ';' outside double quotes, so a quoted parameter value (a SOAP 1.2 action) may hold one
    private static List<String> splitParams(String mimeType) {
        List<String> items = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < mimeType.length(); i++) {
            char c = mimeType.charAt(i);
            if (quoted && c == '\\' && i + 1 < mimeType.length()) {
                sb.append(c).append(mimeType.charAt(++i));
                continue;
            }
            if (c == '"') {
                quoted = !quoted;
            } else if (c == ';' && !quoted) {
                if (!sb.isEmpty()) {
                    items.add(sb.toString());
                }
                sb.setLength(0);
                continue;
            }
            sb.append(c);
        }
        if (!sb.isEmpty()) {
            items.add(sb.toString());
        }
        return items;
    }

    public static Charset parseContentTypeCharset(String mimeType) {
        Map<String, String> map = parseContentTypeParams(mimeType);
        if (map == null) {
            return null;
        }
        String cs = map.get("charset");
        if (cs == null) {
            return null;
        }
        return Charset.forName(cs);
    }

    public static Map<String, String> parseContentTypeParams(String mimeType) {
        List<String> items = splitParams(mimeType);
        int count = items.size();
        if (count <= 1) {
            return null;
        }
        Map<String, String> map = new LinkedHashMap<>(count - 1);
        for (int i = 1; i < count; i++) {
            String item = items.get(i);
            int pos = item.indexOf('=');
            if (pos == -1) {
                continue;
            }
            String key = item.substring(0, pos).trim();
            String val = item.substring(pos + 1).trim();
            map.put(key, val);
        }
        return map;
    }

    public static Map<String, String> parseUriPattern(String pattern, String url) {
        int qpos = url.indexOf('?');
        if (qpos != -1) {
            url = url.substring(0, qpos);
        }
        List<String> leftList = StringUtils.split(pattern, '/', false);
        List<String> rightList = StringUtils.split(url, '/', false);
        int leftSize = leftList.size();
        int rightSize = rightList.size();
        if (rightSize != leftSize) {
            return null;
        }
        Map<String, String> map = new LinkedHashMap<>(leftSize);
        for (int i = 0; i < leftSize; i++) {
            String left = leftList.get(i);
            String right = rightList.get(i);
            if (left.equals(right)) {
                continue;
            }
            if (left.startsWith("{") && left.endsWith("}")) {
                left = left.substring(1, left.length() - 1);
                map.put(left, right);
            } else {
                return null; // match failed
            }
        }
        return map;
    }

    public static String normaliseUriPath(String uri) {
        uri = uri.indexOf('?') == -1 ? uri : uri.substring(0, uri.indexOf('?'));
        if (uri.endsWith("/")) {
            uri = uri.substring(0, uri.length() - 1);
        }
        if (!uri.startsWith("/")) {
            uri = "/" + uri;
        }
        return uri;
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    /**
     * Percent-encode a single path segment, leaving RFC 3986 pchar raw:
     * unreserved, sub-delims, ':' and '@'. Everything else (including '/') is encoded as UTF-8 bytes.
     */
    public static String encodePathSegment(String segment) {
        byte[] bytes = segment.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || "-._~!$&'()*+,;=:@".indexOf(c) != -1) {
                sb.append((char) c);
            } else {
                sb.append('%').append(HEX[c >> 4]).append(HEX[c & 0x0F]);
            }
        }
        return sb.toString();
    }

    /** Index where the path (or query) of an absolute URL starts, i.e. just past its authority. */
    public static int pathStart(String url) {
        int scheme = url.indexOf("://");
        int from = scheme == -1 ? 0 : scheme + 3;
        for (int i = from; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                return i;
            }
        }
        return url.length();
    }

    /**
     * Percent-encodes the bytes in a path and query that {@link URI} rejects, a % not starting an escape
     * included; with {@code requestLine} true only those a request line cannot carry (space, controls, non-ASCII).
     */
    public static String escapeForUri(String pathAndQuery, boolean requestLine) {
        StringBuilder sb = new StringBuilder();
        byte[] bytes = pathAndQuery.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < bytes.length; i++) {
            int c = bytes[i] & 0xff;
            boolean legal;
            if (requestLine) {
                legal = c > 0x20 && c < 0x7f;
            } else {
                legal = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                        || "-_.!~*'();/?:@&=+$,".indexOf(c) != -1
                        || (c == '%' && i + 2 < bytes.length && isHex(bytes[i + 1]) && isHex(bytes[i + 2]));
            }
            if (legal) {
                sb.append((char) c);
            } else {
                sb.append('%').append(HEX[c >> 4]).append(HEX[c & 0x0F]);
            }
        }
        return sb.toString();
    }

    private static boolean isHex(byte b) {
        return (b >= '0' && b <= '9') || (b >= 'a' && b <= 'f') || (b >= 'A' && b <= 'F');
    }

    public static Pair<String> parseUriIntoUrlBaseAndPath(String rawUri) {
        int pos = rawUri.indexOf('/');
        if (pos == -1) {
            return Pair.of(null, "");
        }
        URI uri;
        try {
            uri = new URI(rawUri);
        } catch (Exception e) {
            // an absolute URL's path or query URI rejects (a bare %, raw | ^ { } ...) is kept as given
            if (!rawUri.contains("://")) {
                throw new RuntimeException(e);
            }
            int start = pathStart(rawUri);
            return Pair.of(rawUri.substring(0, start), rawUri.substring(start));
        }
        if (uri.getHost() == null) {
            return Pair.of(null, rawUri);
        }
        String path = uri.getRawPath();
        pos = rawUri.lastIndexOf(path); // edge case that path is just "/"
        String urlBase = rawUri.substring(0, pos);
        return Pair.of(urlBase, rawUri.substring(pos));
    }

    public static Object fromBytes(byte[] bytes, boolean strict, ResourceType resourceType) {
        return fromBytes(bytes, strict, resourceType, false);
    }

    public static Object fromBytes(byte[] bytes, boolean strict, ResourceType resourceType, boolean xmlNamespaceAware) {
        if (bytes == null) {
            return null;
        }
        // For binary content, return raw bytes directly (V1 compatibility)
        if (resourceType != null && resourceType.isBinary()) {
            return bytes;
        }
        String raw = FileUtils.toString(bytes);
        return fromString(raw, strict, resourceType, xmlNamespaceAware);
    }

    public static Object fromString(String raw, boolean strict, ResourceType resourceType) {
        return fromString(raw, strict, resourceType, false);
    }

    public static Object fromString(String raw, boolean strict, ResourceType resourceType, boolean xmlNamespaceAware) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return raw;
        }
        if (resourceType != null && resourceType.isBinary()) {
            return raw;
        }
        switch (trimmed.charAt(0)) {
            case '{':
            case '[':
                if (strict) {
                    return Json.parseStrict(raw);
                }
                if (resourceType != null && !resourceType.isJson()) {
                    // the content-type says this is not JSON, so the leading '{' or '[' is a
                    // coincidence until proven otherwise - a TOML document opening with a table
                    // header would be truncated to a one-element list by the lenient parser below
                    try {
                        return Json.parseStrict(raw);
                    } catch (Exception e) {
                        logger.trace("not json despite the leading brace: {}", e.getMessage());
                        return raw;
                    }
                }
                // only when the content-type is JSON, or absent and we have to guess (V1 compatibility)
                try {
                    Object parsed = new JSONParser(LENIENT_WHOLE_DOCUMENT)
                            .parse(raw, JSONValue.defaultReader.DEFAULT_ORDERED);
                    // the parser returns null for invalid JSON instead of throwing
                    return parsed != null ? parsed : raw;
                } catch (Exception e) {
                    logger.trace("failed to parse json: {}", e.getMessage());
                    return raw;
                }
            case '<':
                // Try XML parsing for null, XML, or TEXT resourceTypes (V1 compatibility)
                // TEXT is included because servers may return XML with text/plain content-type
                if (resourceType == null || resourceType.isXml() || resourceType.isText()) {
                    try {
                        return Xml.toXmlDoc(raw, xmlNamespaceAware);
                    } catch (Exception e) {
                        logger.trace("failed to parse xml"); // the parser's message can quote the body
                        if (strict) {
                            throw e;
                        }
                        return raw;
                    }
                } else {
                    return raw;
                }
            default:
                return raw;
        }
    }

    /**
     * Convert per the <b>declared</b> resource type only — the
     * {@code configure strictResponseParsing = true} lane (see
     * {@link HttpResponse#getBodyConverted()}). No first-character sniffing: a JSON-shaped body
     * declared {@code text/plain} stays a String. Grammar tolerance is unchanged from the lenient
     * lane — only <i>which type drives the conversion</i> differs — so a declared-JSON body that
     * fails to parse falls back to the raw string exactly as before. A {@code null} resource type
     * (no Content-Type declared) falls back to the sniffing conversion: nothing is declared, so
     * there is nothing to be strict about.
     */
    public static Object fromBytesDeclared(byte[] bytes, ResourceType resourceType) {
        return fromBytesDeclared(bytes, resourceType, false);
    }

    public static Object fromBytesDeclared(byte[] bytes, ResourceType resourceType, boolean xmlNamespaceAware) {
        if (bytes == null) {
            return null;
        }
        if (resourceType == null) {
            return fromBytes(bytes, false, null, xmlNamespaceAware);
        }
        if (resourceType.isBinary()) {
            return bytes;
        }
        String raw = FileUtils.toString(bytes);
        if (raw.trim().isEmpty()) {
            return raw;
        }
        if (resourceType.isJson()) {
            // same structural precondition as the lenient lane: only object/array documents
            // parse. A scalar JSON document ("123", "true") stays a raw string there, and
            // responseType classification has no scalar bucket — parsing it here would make
            // the strict lane change MORE than which type drives the conversion.
            char first = raw.trim().charAt(0);
            if (first != '{' && first != '[') {
                return raw;
            }
            try {
                Object parsed = new JSONParser(LENIENT_WHOLE_DOCUMENT)
                        .parse(raw, JSONValue.defaultReader.DEFAULT_ORDERED);
                // the parser returns null for invalid JSON instead of throwing
                return parsed != null ? parsed : raw;
            } catch (Exception e) {
                logger.trace("declared json failed to parse, keeping raw string: {}", e.getMessage());
                return raw;
            }
        }
        if (resourceType.isXml()) {
            try {
                return Xml.toXmlDoc(raw, xmlNamespaceAware);
            } catch (Exception e) {
                logger.trace("declared xml failed to parse, keeping raw string");
                return raw;
            }
        }
        return raw;
    }

    // ========== Query String Utilities ==========

    /**
     * Parse a URI path that may contain query parameters.
     * Returns a Pair where left is the path (without query string) and right is the params map.
     * <p>
     * Examples:
     * - {@code "/test?name=john" -> Pair.of("/test", {name: [john]})}
     * - {@code "/test" -> Pair.of("/test", {})}
     * - {@code "/api/users?id=1&id=2" -> Pair.of("/api/users", {id: [1, 2]})}
     */
    public static Pair<Object> parsePathAndParams(String uri) {
        QueryStringDecoder decoder = new QueryStringDecoder(uri);
        String path = decoder.path();
        Map<String, List<String>> params = decoder.parameters();
        return Pair.of(path, params);
    }

    /**
     * Build a URI with query parameters from a path and params map.
     * <p>
     * Example: buildUri("/test", Map.of("name", List.of("john"))) -> "/test?name=john"
     */
    public static String buildUri(String path, Map<String, List<String>> params) {
        if (params == null || params.isEmpty()) {
            return path;
        }
        QueryStringEncoder encoder = new QueryStringEncoder(path);
        params.forEach((name, values) -> {
            if (values != null) {
                values.forEach(value -> encoder.addParam(name, value));
            }
        });
        return encoder.toString();
    }

    /**
     * Extract just the path portion from a URI (strips query string).
     */
    public static String extractPath(String uri) {
        int qpos = uri.indexOf('?');
        return qpos == -1 ? uri : uri.substring(0, qpos);
    }

    /**
     * Extract just the query string from a URI (without the leading '?').
     * Returns null if no query string present.
     */
    public static String extractQueryString(String uri) {
        int qpos = uri.indexOf('?');
        return qpos == -1 ? null : uri.substring(qpos + 1);
    }

    /**
     * Parse query string parameters from a URI.
     * Returns empty map if no query string present.
     */
    public static Map<String, List<String>> parseQueryParams(String uri) {
        QueryStringDecoder decoder = new QueryStringDecoder(uri);
        return decoder.parameters();
    }

}
