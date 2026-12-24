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

import io.karatelabs.common.FileUtils;
import io.karatelabs.common.Json;
import io.karatelabs.common.Pair;
import io.karatelabs.common.ResourceType;
import io.karatelabs.common.StringUtils;
import io.karatelabs.js.JavaCallable;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.SimpleObject;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.FileUpload;
import io.netty.handler.codec.http.multipart.HttpPostMultipartRequestDecoder;
import io.netty.handler.codec.http.multipart.HttpPostStandardRequestDecoder;
import io.netty.handler.codec.http.multipart.InterfaceHttpData;
import io.netty.handler.codec.http.multipart.InterfaceHttpPostRequestDecoder;
import org.apache.hc.core5.net.URIBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.util.*;

public class HttpRequest implements SimpleObject {

    private static final Logger logger = LoggerFactory.getLogger(HttpRequest.class);

    private String method;
    private String urlAndPath;
    private String urlBase;
    private String path;
    private String pathOriginal;
    private Map<String, List<String>> params;
    private Map<String, List<String>> urlParams; // the params urlAndPath was written with
    private Map<String, List<String>> headers;
    private byte[] body;
    private boolean bodyProcessed;
    private String bodyDisplay;
    private ResourceType resourceType;
    private Map<String, String> pathParams;
    private String pathPattern;
    private Map<String, List<Map<String, Object>>> multiParts;
    private Map<String, Object> cacheStore;
    private transient HttpClient httpClient;
    // false pins this request only; true leaves it to the client's configure followRedirects
    private boolean followRedirects = true;
    private boolean defaultUserAgent = true;
    private boolean defaultHost = true;
    private boolean hostFromUri;
    String authHost; // see HttpRequestBuilder.authHost
    private boolean logDetails = true;

    /**
     * Set the {@link HttpClient} used by {@link #proceed(String)} to forward this request.
     * When not set, a default client is lazily created via {@link DefaultHttpClientFactory}.
     */
    public void setHttpClient(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public void setUrl(String url) {
        urlAndPath = url;
        Pair<String> pair = HttpUtils.parseUriIntoUrlBaseAndPath(url);
        urlBase = pair.left;
        QueryStringDecoder qsd = new QueryStringDecoder(pair.right);
        try {
            setPath(qsd.path());
            setParams(qsd.parameters());
        } catch (IllegalArgumentException e) {
            if (urlBase == null) { // a server's request target: malformed is a 400
                throw e;
            }
            // a client URL's bare % the decoder rejects: still sent as given
            QueryStringDecoder raw = new QueryStringDecoder(pair.right.replace("%", "%25"));
            setPath(raw.path());
            setParams(raw.parameters());
        }
        params = copyOf(params);
        paramsInUrl();
    }

    /** Marks the params as the ones the URL carries: only a later change is written by {@link #applyParamsToUrl}. */
    void paramsInUrl() {
        urlParams = copyOf(params);
    }

    /** Writes the params changed since the URL was set into its query, leaving the rest of the URL as given. */
    void applyParamsToUrl() {
        Map<String, List<String>> now = copyOf(params);
        if (urlAndPath == null || now.equals(urlParams)) {
            return;
        }
        Set<String> changed = new LinkedHashSet<>(now.keySet());
        changed.addAll(urlParams.keySet());
        changed.removeIf(name -> Objects.equals(now.get(name), urlParams.get(name)));
        String[] target = urlAndPath.split("(?=#)", 2);
        String[] parts = target[0].split("\\?", 2);
        String[] pairs = (parts.length > 1 ? parts[1] : "").split("(?<=[&;])"); // the decoder ends a param at either
        String[] names = new String[pairs.length];
        // a changed name the URL also carried in its own query keeps those leading values: only the params' are replaced
        Map<String, Integer> kept = new HashMap<>();
        for (int i = 0; i < pairs.length; i++) {
            String name = pairs[i].split("[=&;]", 2)[0].replaceAll("%(?![0-9a-fA-F]{2})", "%25"); // a bare %, as in setUrl
            names[i] = QueryStringDecoder.decodeComponent(name);
            if (changed.contains(names[i])) {
                kept.merge(names[i], 1, Integer::sum);
            }
        }
        kept.replaceAll((name, count) -> count - urlParams.getOrDefault(name, List.of()).size());
        StringBuilder query = new StringBuilder();
        for (int i = 0; i < pairs.length; i++) {
            if (!changed.contains(names[i]) || kept.merge(names[i], -1, Integer::sum) >= 0) {
                query.append(pairs[i]);
            }
        }
        URIBuilder added = new URIBuilder();
        changed.forEach(name -> now.getOrDefault(name, List.of()).forEach(value -> added.addParameter(name, value)));
        String given = query.toString().replaceFirst("[&;]$", "");
        String fresh = added.isQueryEmpty() ? "" : added.toString().substring(1);
        String joined = given.isEmpty() || fresh.isEmpty() ? given + fresh : given + "&" + fresh;
        urlAndPath = parts[0] + (joined.isEmpty() ? "" : "?" + joined) + (target.length > 1 ? target[1] : "");
        paramsInUrl();
    }

    /** Replaces the URL sent, for a signer that rewrote its query: the path and the params stay as they are. */
    void setUrlAsSent(String url) {
        urlAndPath = url;
    }

    private static Map<String, List<String>> copyOf(Map<String, List<String>> params) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        if (params != null) {
            params.forEach((name, values) -> copy.put(name, values == null ? List.of() : new ArrayList<>(values)));
        }
        return copy;
    }

    public String getUrlAndPath() {
        return urlAndPath != null ? urlAndPath : (urlBase != null ? urlBase : "") + path;
    }

    public void setPath(String path) {
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (path.charAt(0) != '/') { // mocks and synthetic situations
            path = "/" + path;
        }
        this.path = path;
        if (pathOriginal == null) {
            pathOriginal = path;
        }
    }

    public String getUrlBase() {
        return urlBase;
    }

    public void setUrlBase(String urlBase) {
        this.urlBase = urlBase;
    }

    public void setParams(Map<String, List<String>> params) {
        this.params = params;
    }

    public Map<String, List<String>> getParams() {
        return params;
    }

    public String getPath() {
        return path;
    }

    public String getPathRaw() {
        if (urlBase != null && urlAndPath != null) {
            if (urlAndPath.charAt(0) == '/') {
                return urlAndPath;
            } else {
                return urlAndPath.substring(urlBase.length());
            }
        } else {
            return path;
        }
    }

    public boolean pathMatches(String pattern) {
        Map<String, String> temp = HttpUtils.parseUriPattern(pattern, path);
        if (temp == null) {
            return false;
        }
        pathParams = temp;
        pathPattern = pattern;
        return true;
    }

    public Map<String, String> getPathParams() {
        return pathParams == null ? Collections.emptyMap() : pathParams;
    }

    public void putHeader(String name, String... values) {
        putHeader(name, Arrays.asList(values));
    }

    public void putHeader(String name, List<String> values) {
        if (HttpRequestBuilder.HOST.equalsIgnoreCase(name)) {
            authHost = null;
        }
        if (headers == null) {
            headers = new HashMap<>();
        }
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) {
                name = key;
                break;
            }
        }
        headers.put(name, values);
    }

    public String getMethod() {
        return method;
    }

    public void setMethod(String method) {
        this.method = method.toUpperCase(Locale.ROOT);
    }

    public Map<String, List<String>> getHeaders() {
        return headers;
    }

    public void setHeaders(Map<String, List<String>> headers) {
        this.headers = headers;
    }

    public byte[] getBody() {
        return body;
    }

    public String getBodyString() {
        return FileUtils.toString(body);
    }

    /**
     * The body coerced to parsed JSON regardless of content-type: an already-parsed {@code Map} /
     * {@code List} (a JSON content-type — {@link #getBodyConverted()} parses those eagerly) is
     * returned as-is; a string body is parsed leniently; anything else (binary, blank, unparsable)
     * is {@code null}. The body-side sibling of {@code paramJson(name)} — JS handlers read
     * {@code request.bodyJson} instead of branching on {@code typeof request.body}.
     */
    public Object getBodyJson() {
        Object converted = getBodyConverted();
        if (converted instanceof Map || converted instanceof List) {
            return converted;
        }
        if (converted instanceof String s && !s.isBlank()) {
            try {
                return Json.parseLenient(s);
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    public void setBody(byte[] body) {
        this.body = body;
        bodyProcessed = false;
    }

    public boolean isFollowRedirects() {
        return followRedirects;
    }

    public void setFollowRedirects(boolean followRedirects) {
        this.followRedirects = followRedirects;
    }

    public boolean isDefaultUserAgent() {
        return defaultUserAgent;
    }

    /** false sends no User-Agent unless this request carries one, where the client would send its own. */
    public void setDefaultUserAgent(boolean defaultUserAgent) {
        this.defaultUserAgent = defaultUserAgent;
    }

    public boolean isDefaultHost() {
        return defaultHost;
    }

    /** false sends no Host unless this request carries one, where the client would send the target's. */
    public void setDefaultHost(boolean defaultHost) {
        this.defaultHost = defaultHost;
    }

    public boolean isHostFromUri() {
        return hostFromUri;
    }

    /** true sends the Host the client writes from the URI, on every hop, dropping any Host this request carries. */
    public void setHostFromUri(boolean hostFromUri) {
        this.hostFromUri = hostFromUri;
    }

    public boolean isLogDetails() {
        return logDetails;
    }

    /** false logs this exchange as its request line and its status line only: no header, no body. */
    public void setLogDetails(boolean logDetails) {
        this.logDetails = logDetails;
    }

    public String getBodyDisplay() {
        return bodyDisplay;
    }

    public void setBodyDisplay(String bodyDisplay) {
        this.bodyDisplay = bodyDisplay;
    }

    public List<String> getHeaderValues(String name) { // TOTO optimize
        return StringUtils.getIgnoreKeyCase(headers, name);
    }

    public List<String> getParamValues(String name) {
        return params == null ? null : params.get(name);
    }

    public String getParam(String name) {
        List<String> values = getParamValues(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.getFirst();
    }

    public void removeHeader(String name) {
        if (HttpRequestBuilder.HOST.equalsIgnoreCase(name)) {
            authHost = null;
        }
        if (headers == null) {
            return;
        }
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) {
                name = key;
                break;
            }
        }
        headers.remove(name);
    }

    public String getHeader(String name) {
        List<String> values = getHeaderValues(name);
        return values == null || values.isEmpty() ? null : values.getLast();
    }

    public String getContentType() {
        return getHeader(HttpUtils.Header.CONTENT_TYPE.key);
    }

    /**
     * Parse cookies from the Cookie header(s).
     * Returns a map where each cookie name maps to a map with 'name' and 'value' keys.
     * This matches V1 behavior where cookies are accessed as: requestCookies['name'].value
     * Handles both single Cookie header with semicolon-separated values, and multiple Cookie headers.
     */
    public Map<String, Map<String, String>> getCookies() {
        List<String> cookieHeaders = getHeaderValues("Cookie");
        if (cookieHeaders == null || cookieHeaders.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Map<String, String>> cookies = new LinkedHashMap<>();
        for (String cookieHeader : cookieHeaders) {
            for (String part : cookieHeader.split(";")) {
                String trimmed = part.trim();
                int eqPos = trimmed.indexOf('=');
                if (eqPos > 0) {
                    String name = trimmed.substring(0, eqPos).trim();
                    String value = trimmed.substring(eqPos + 1).trim();
                    Map<String, String> cookie = new LinkedHashMap<>();
                    cookie.put("name", name);
                    cookie.put("value", value);
                    cookies.put(name, cookie);
                }
            }
        }
        return cookies;
    }

    public void setContentType(String contentType) {
        putHeader(HttpUtils.Header.CONTENT_TYPE.key, contentType);
    }

    public ResourceType getResourceType() {
        if (resourceType == null) {
            String contentType = getContentType();
            if (contentType != null) {
                resourceType = ResourceType.fromContentType(contentType);
            }
        }
        return resourceType;
    }

    /**
     * Returns true if this is an HTMX/AJAX request (has HX-Request header).
     * Used to determine if a partial or full page render is needed.
     */
    public boolean isAjax() {
        return getHeader("HX-Request") != null;
    }

    /**
     * Returns true if this request has multipart form data.
     */
    public boolean isMultiPart() {
        return multiParts != null;
    }

    /**
     * Get all multipart data.
     */
    public Map<String, List<Map<String, Object>>> getMultiParts() {
        return multiParts;
    }

    /**
     * Get a single multipart field by name.
     * Returns the first part with the given name, or null if not found.
     */
    public Map<String, Object> getMultiPart(String name) {
        if (multiParts == null) {
            return null;
        }
        List<Map<String, Object>> parts = multiParts.get(name);
        if (parts == null || parts.isEmpty()) {
            return null;
        }
        return parts.get(0);
    }

    /**
     * Canonical multipart-file accessor for server-side templates and
     * handlers. Returns the first uploaded file with the given form-field
     * name, or null if absent. Each returned map carries
     * {@code {name, filename, contentType, charset?, value (byte[]), bytes
     * (byte[] alias), size}}. Mirrors {@link #getHeader(String)} (first match).
     */
    public Map<String, Object> getFile(String name) {
        return getMultiPart(name);
    }

    /**
     * Multi-value multipart-file accessor. Returns ALL uploaded files
     * with the given form-field name, in upload order. Empty list if none.
     * Mirrors {@link #getHeaderValues(String)} / {@link #getParamValues(String)}.
     * Use this for {@code <input type="file" multiple>} or any form posting
     * repeated file fields under the same name.
     */
    public List<Map<String, Object>> getFiles(String name) {
        if (multiParts == null) {
            return java.util.Collections.emptyList();
        }
        List<Map<String, Object>> parts = multiParts.get(name);
        return parts != null ? parts : java.util.Collections.emptyList();
    }

    /**
     * Process the request body for form-urlencoded or multipart data.
     * For form-urlencoded, fields are merged into params.
     * For multipart, file uploads are stored in multiParts and fields in params.
     * Processing the same body again changes nothing.
     */
    public void processBody() {
        if (body == null || bodyProcessed) {
            return;
        }
        String contentType = getContentType();
        if (contentType == null) {
            return;
        }
        boolean multipart;
        if (contentType.startsWith("multipart")) {
            multipart = true;
            multiParts = new HashMap<>();
        } else if (contentType.contains("form-urlencoded")) {
            multipart = false;
        } else {
            return;
        }
        logger.trace("decoding content-type: {}", contentType);
        bodyProcessed = true;
        // Make params mutable if needed
        params = (params == null || params.isEmpty()) ? new HashMap<>() : new HashMap<>(params);
        DefaultFullHttpRequest nettyRequest = new DefaultFullHttpRequest(
                HttpVersion.HTTP_1_1, HttpMethod.valueOf(method), path, Unpooled.wrappedBuffer(body));
        nettyRequest.headers().add("Content-Type", contentType);
        InterfaceHttpPostRequestDecoder decoder = multipart
                ? new HttpPostMultipartRequestDecoder(nettyRequest)
                : new HttpPostStandardRequestDecoder(nettyRequest);
        try {
            for (InterfaceHttpData part : decoder.getBodyHttpDatas()) {
                String name = part.getName();
                if (multipart && part instanceof FileUpload fup) {
                    String filename = fup.getFilename();
                    // Empty filename means it's a form field, not a file upload
                    if (filename == null || filename.isEmpty()) {
                        List<String> list = params.computeIfAbsent(name, k -> new ArrayList<>());
                        list.add(fup.getString(fup.getCharset()));
                    } else {
                        List<Map<String, Object>> list = multiParts.computeIfAbsent(name, k -> new ArrayList<>());
                        Map<String, Object> map = new HashMap<>();
                        list.add(map);
                        map.put("name", name);
                        map.put("filename", filename);
                        Charset charset = fup.getCharset();
                        if (charset != null) {
                            map.put("charset", charset.name());
                        }
                        map.put("contentType", fup.getContentType());
                        byte[] bytes = fup.get();
                        map.put("value", bytes);
                        // `bytes` alias for `value` (same byte[] reference, no copy)
                        // and `size` for ergonomic length access. Used by the canonical
                        // `request.file(name)` / `request.files(name)` API.
                        map.put("bytes", bytes);
                        map.put("size", bytes != null ? bytes.length : 0);
                        String transferEncoding = fup.getContentTransferEncoding();
                        if (transferEncoding != null) {
                            map.put("transferEncoding", transferEncoding);
                        }
                    }
                } else {
                    // form-field, url-encoded if not multipart
                    Attribute attribute = (Attribute) part;
                    List<String> list = params.computeIfAbsent(name, k -> new ArrayList<>());
                    list.add(attribute.getValue());
                }
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            decoder.destroy();
        }
    }

    public Object getBodyConverted() {
        return getBodyConverted(false);
    }

    public Object getBodyConverted(boolean xmlNamespaceAware) {
        ResourceType rt = getResourceType(); // derive if needed
        if (rt != null && rt.isBinary()) {
            return body;
        }
        return HttpUtils.fromBytes(body, false, rt, xmlNamespaceAware);
    }

    public Map<String, Object> toBlockData() {
        Map<String, Object> request = new HashMap<>();
        request.put("method", method);
        request.put("url", urlBase);
        if (path != null) {
            request.put("path", path);
        }
        List<Map<String, Object>> paramsList = new ArrayList<>();
        request.put("params", paramsList);
        if (params != null) {
            for (String name : params.keySet()) {
                List<String> values = params.get(name);
                if (values == null || values.isEmpty()) {
                    continue;
                }
                Map<String, Object> map = new HashMap<>();
                paramsList.add(map);
                map.put("name", name);
                map.put("value", String.join(",", values));
            }
        }
        List<Map<String, Object>> headersList = new ArrayList<>();
        request.put("headers", headersList);
        if (headers != null) {
            for (String name : headers.keySet()) {
                List<String> values = headers.get(name);
                if (values == null || values.isEmpty()) {
                    continue;
                }
                Map<String, Object> map = new HashMap<>();
                headersList.add(map);
                map.put("name", name);
                map.put("value", String.join(",", values));
            }
        }
        if (body != null) {
            request.put("body", getBodyConverted());
        }
        Map<String, Object> data = new HashMap<>();
        data.put("request", request);
        return data;
    }

    @Override
    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("url", urlAndPath);
        map.put("urlBase", urlBase);
        map.put("path", path);
        map.put("pathRaw", getPathRaw());
        map.put("method", method);
        map.put("headers", headers);
        map.put("params", params);
        map.put("body", getBodyConverted());
        return map;
    }

    @Override
    public String toString() {
        return method + " " + urlAndPath;
    }

    public HttpRequestBuilder toHttpRequestBuilder(HttpClient client) {
        HttpRequestBuilder builder = new HttpRequestBuilder(client);
        builder.method(method);
        if (urlBase != null) {
            builder.url(urlBase);
        }
        if (path != null) {
            builder.path(path);
        }
        if (params != null) {
            builder.params(params);
        }
        if (headers != null) {
            headers.forEach((name, values) -> {
                if (values != null && !values.isEmpty()) {
                    builder.header(name, values);
                }
            });
        }
        if (body != null) {
            builder.body(getBodyConverted());
        }
        return builder;
    }

    private JavaInvokable param() {
        return args -> {
            if (args.length > 0) {
                return getParam(args[0] + "");
            } else {
                throw new RuntimeException("missing argument for param()");
            }
        };
    }

    private JavaInvokable paramValues() {
        return args -> {
            if (args.length > 0) {
                return getParamValues(args[0] + "");
            } else {
                throw new RuntimeException("missing argument for paramValues()");
            }
        };
    }

    private JavaInvokable paramInt() {
        return args -> {
            if (args.length > 0) {
                String val = getParam(args[0] + "");
                return val == null ? null : Integer.parseInt(val);
            } else {
                throw new RuntimeException("missing argument for paramInt()");
            }
        };
    }

    private JavaInvokable paramJson() {
        return args -> {
            if (args.length > 0) {
                String val = getParam(args[0] + "");
                if (val == null) {
                    return null;
                }
                try {
                    return Json.of(val).value();
                } catch (Exception e) {
                    return val; // return raw string if not valid JSON
                }
            } else {
                throw new RuntimeException("missing argument for paramJson()");
            }
        };
    }

    /**
     * 1-arg form: {@code request.header('X')} — returns the last value (String) or null.
     * 2-arg form: {@code request.header('X', 'v')} — sets the header. {@code null}
     * value removes the header. {@code List} value sets all values.
     */
    private JavaInvokable header() {
        return args -> {
            if (args.length == 0) {
                throw new RuntimeException("missing argument for header()");
            }
            String name = args[0] + "";
            if (args.length == 1) {
                return getHeader(name);
            }
            putHeaderValue(name, args[1]);
            return null;
        };
    }

    @SuppressWarnings("unchecked")
    void putHeaderValue(String name, Object value) {
        if (value == null) {
            removeHeader(name);
            return;
        }
        if (value instanceof List<?> list) {
            List<String> strList = new ArrayList<>(list.size());
            for (Object o : list) {
                strList.add(o == null ? null : o.toString());
            }
            putHeader(name, strList);
            return;
        }
        putHeader(name, value.toString());
    }

    private io.karatelabs.js.ObjectLike headersView() {
        return new io.karatelabs.js.ObjectLike() {
            @Override
            public Object getMember(String key) {
                return getHeaderValues(key);
            }

            @Override
            public void putMember(String key, Object value) {
                putHeaderValue(key, value);
            }

            @Override
            public void removeMember(String key) {
                removeHeader(key);
            }

            @Override
            public Map<String, Object> toMap() {
                if (headers == null) {
                    return Collections.emptyMap();
                }
                return new LinkedHashMap<>(headers);
            }
        };
    }

    private JavaInvokable headerValues() {
        return args -> {
            if (args.length > 0) {
                return getHeaderValues(args[0] + "");
            } else {
                throw new RuntimeException("missing argument for headerValues()");
            }
        };
    }

    private JavaInvokable pathMatches() {
        return args -> {
            if (args.length > 0) {
                return pathMatches(args[0] + "");
            } else {
                throw new RuntimeException("missing argument for pathMatches()");
            }
        };
    }

    private JavaInvokable multiPart() {
        return args -> {
            if (args.length > 0) {
                return getMultiPart(args[0] + "");
            } else {
                throw new RuntimeException("missing argument for multiPart()");
            }
        };
    }

    private JavaInvokable file() {
        return args -> {
            if (args.length > 0) {
                return getFile(args[0] + "");
            } else {
                throw new RuntimeException("missing argument for file()");
            }
        };
    }

    private JavaInvokable files() {
        return args -> {
            if (args.length > 0) {
                return getFiles(args[0] + "");
            } else {
                throw new RuntimeException("missing argument for files()");
            }
        };
    }

    /**
     * Forward this request to a target URL and return the response.
     * Mirrors {@code karate.proceed()} so JS-file mocks can implement proxy behavior.
     * If {@code targetUrl} is null, uses the {@code Host} header on this request.
     */
    public HttpResponse proceed(String targetUrl) {
        if (targetUrl == null) {
            String host = getHeader("Host");
            if (host == null) {
                throw new RuntimeException("proceed() needs a target URL or Host header in request");
            }
            targetUrl = "http://" + host;
        }
        HttpClient client = httpClient != null ? httpClient : new DefaultHttpClientFactory().create();
        HttpRequestBuilder builder = new HttpRequestBuilder(client);
        builder.url(targetUrl);
        builder.path(path);
        builder.method(method);
        if (headers != null) {
            headers.forEach((name, values) -> {
                String lowerName = name.toLowerCase(Locale.ROOT);
                if (!lowerName.equals("content-length") && !lowerName.equals("host")
                        && !lowerName.equals("transfer-encoding")) {
                    builder.header(name, values);
                }
            });
        }
        Object converted = getBodyConverted();
        if (converted != null) {
            builder.body(converted);
        }
        return builder.invoke();
    }

    private JavaInvokable proceed() {
        return args -> {
            String targetUrl = args.length > 0 && args[0] != null ? args[0].toString() : null;
            return proceed(targetUrl);
        };
    }

    /**
     * Per-request memoization. {@code request.cache('key', () => compute())}
     * invokes the function on the first call with that key, stores the result
     * on this request, and returns the same value on subsequent calls. The
     * store dies with the request — never crosses request boundaries.
     * <p>
     * The two-argument form is the only supported shape. If the key is
     * missing, the second argument must be a function (otherwise a runtime
     * error is raised). A cached {@code null} or {@code undefined} return
     * value is still a cache hit and does not re-invoke the function.
     */
    private JavaCallable cache() {
        return (context, args) -> {
            if (args.length < 2) {
                throw new RuntimeException("cache() requires (key, fn)");
            }
            String key = args[0] + "";
            if (cacheStore != null && cacheStore.containsKey(key)) {
                return cacheStore.get(key);
            }
            if (!(args[1] instanceof JavaCallable fn)) {
                throw new RuntimeException("cache() second argument must be a function: " + key);
            }
            Object value = fn.call(context);
            if (cacheStore == null) {
                cacheStore = new HashMap<>();
            }
            cacheStore.put(key, value);
            return value;
        };
    }

    @Override
    public Object jsGet(String key) {
        switch (key) {
            case "method":
                return method;
            case "body":
                return getBodyConverted();
            case "bodyString":
                return getBodyString();
            case "bodyJson":
                return getBodyJson();
            case "bodyBytes":
                return body;
            case "url":
                return urlAndPath;
            case "urlBase":
                return urlBase;
            case "path":
                return path;
            case "pathRaw":
                return getPathRaw();
            case "params":
                return StringUtils.simplify(params, true);
            case "param":
                return param();
            case "paramInt":
                return paramInt();
            case "paramJson":
                return paramJson();
            case "paramValues":
                return paramValues();
            case "headers":
                return headersView();
            case "header":
                return header();
            case "headerValues":
                return headerValues();
            case "cookies":
                return getCookies();
            case "pathMatches":
                return pathMatches();
            case "pathParams":
                return getPathParams();
            case "multiPart":
                return multiPart();
            case "multiParts":
                return multiParts;
            case "file":
                return file();
            case "files":
                return files();
            case "proceed":
                return proceed();
            case "cache":
                return cache();
            case "get":
            case "post":
            case "put":
            case "delete":
            case "patch":
            case "head":
            case "options":
            case "trace":
                return method.toLowerCase(Locale.ROOT).equals(key);
            case "ajax":
                return isAjax();
            default:
                logger.warn("get - unexpected key: {}", key);
        }
        return null;
    }

}
