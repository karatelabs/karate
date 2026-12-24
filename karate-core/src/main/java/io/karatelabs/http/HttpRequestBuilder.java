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
import io.karatelabs.common.ResourceType;
import io.karatelabs.common.StringUtils;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.SimpleObject;
import io.netty.handler.codec.http.cookie.ClientCookieEncoder;
import io.netty.handler.codec.http.cookie.Cookie;
import io.netty.handler.codec.http.cookie.DefaultCookie;
import org.apache.hc.core5.net.URIBuilder;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

public class HttpRequestBuilder implements SimpleObject {

    private String url; // null leaves the configured one, see getUrl()
    private String method;
    private List<String> paths;
    private Map<String, List<String>> params;
    private Map<String, List<String>> headers;
    private MultiPartBuilder multiPart;
    private Object body;
    // applied to the body once, at the first build: see body(Object, UnaryOperator)
    private UnaryOperator<Object> bodyResolver;
    private Map<String, Cookie> cookies; // by name
    private String charset;
    private AuthHandler authHandler;
    private boolean authSet; // auth(...) was called for this request: with no handler, it is sent with no auth
    private Map<String, Object> authConfig; // a script's auth({...}), made a handler when the request is built
    private OAuth2Token signedWith; // the OAuth2 token generation the last build signed with
    private Built built; // what the last build signed, kept for a handler that signs over the request
    private String retryUntil;
    private boolean hostFromUri;
    static final String HOST = "Host";
    String authHost; // the Host a signing handler wrote from the URL, until a caller writes or removes the header

    private final HttpClient client;

    public HttpRequestBuilder(HttpClient client) {
        this.client = client;
    }

    public void reset() {
        // url = null;
        method = null;
        paths = null;
        params = null;
        headers = null;
        multiPart = null;
        body = null;
        bodyResolver = null;
        cookies = null;
        // charset stays: it is the configured default (`configure charset`), not one request's state
        authHandler = null;
        authSet = false;
        authConfig = null;
        signedWith = null;
        built = null;
        retryUntil = null;
        hostFromUri = false;
        authHost = null;
    }

    void signedWith(OAuth2Token token) {
        signedWith = token;
    }

    /**
     * Lazily supplies the owning context's {@link io.karatelabs.core.KarateConfig} so every
     * response this builder produces is stamped with conversion-side settings
     * (strictResponseParsing, xmlNamespaceAware), on the step executor's lane and on the
     * {@code karate.http()} JS lane alike. Null = no stamping (server side / bare builders),
     * which leaves the lenient default. {@code configure url} is read from here too, by
     * {@link #getUrl()}. The rest of request-side configure (cookies, headers, auth) is not: the
     * step executor adds it to its own builder, and {@link #beforeInvoke} adds it to a
     * {@code karate.http()} one.
     */
    private java.util.function.Supplier<io.karatelabs.core.KarateConfig> configSupplier;

    public HttpRequestBuilder configSupplier(java.util.function.Supplier<io.karatelabs.core.KarateConfig> supplier) {
        this.configSupplier = supplier;
        return this;
    }

    private java.util.function.Consumer<HttpRequestBuilder> beforeInvoke;

    /**
     * Run on this builder by {@link #invoke()}, before the build: {@code karate.http()} sets it,
     * so a request a script sends gets at send time what a {@code method} step adds from
     * {@code configure} (cookie jar, cookies, headers, auth). Not run by {@link #build} or
     * {@link #send}, the step executor's path, and kept across {@link #reset}.
     */
    public HttpRequestBuilder beforeInvoke(java.util.function.Consumer<HttpRequestBuilder> beforeInvoke) {
        this.beforeInvoke = beforeInvoke;
        return this;
    }

    public HttpRequestBuilder copy() {
        // a copy is a snapshot (retry restores from it): every attempt sends one resolved body
        resolveBody();
        return detached();
    }

    // this builder's state on a builder of its own, the body left unresolved
    private HttpRequestBuilder detached() {
        HttpRequestBuilder hrb = new HttpRequestBuilder(client);
        hrb.configSupplier = configSupplier;
        hrb.beforeInvoke = beforeInvoke;
        hrb.url = url;
        hrb.method = method;
        hrb.paths = paths;
        if (params != null) {
            hrb.params = new LinkedHashMap<>();
            params.forEach((name, values) -> hrb.params.put(name, new ArrayList<>(values)));
        }
        hrb.headers = headers == null ? null : new LinkedHashMap<>(headers);
        hrb.multiPart = multiPart;
        hrb.body = body;
        hrb.bodyResolver = bodyResolver;
        hrb.cookies = cookies == null ? null : new LinkedHashMap<>(cookies);
        hrb.charset = charset;
        hrb.authHandler = authHandler;
        hrb.authSet = authSet;
        hrb.authConfig = authConfig;
        hrb.retryUntil = retryUntil;
        hrb.hostFromUri = hostFromUri;
        hrb.authHost = authHost;
        return hrb;
    }

    public void restoreFrom(HttpRequestBuilder source) {
        this.url = source.url;
        this.method = source.method;
        this.paths = source.paths;
        this.params = source.params;
        this.headers = source.headers;
        this.multiPart = source.multiPart;
        this.body = source.body;
        this.bodyResolver = null;
        this.cookies = source.cookies;
        this.charset = source.charset;
        this.authHandler = source.authHandler;
        this.authSet = source.authSet;
        this.authConfig = source.authConfig;
        // what the last build signed is not what the restored auth would sign
        this.signedWith = null;
        this.built = null;
        this.retryUntil = source.retryUntil;
        this.hostFromUri = source.hostFromUri;
        this.authHost = source.authHost;
    }

    public HttpRequest build() {
        return build(true);
    }

    /** The request as it stands with no auth applied: what a {@code configure headers} function is shown before a script's own auth signs. */
    public HttpRequest buildWithoutAuth() {
        return build(false);
    }

    private HttpRequest build(boolean auth) {
        String base = url;
        try {
            buildInternal(auth);
            HttpRequest request = new HttpRequest();
            request.setMethod(method);
            request.setUrl(getUri());
            if (multiPart != null) {
                request.setBodyDisplay(multiPart.getBodyForDisplay());
            }
            if (body != null) {
                request.setBody(Json.toBytes(body));
            }
            request.setHeaders(headers);
            if (auth && authHandler != null && !authHandler.followRedirects()) {
                request.setFollowRedirects(false);
            }
            request.setHostFromUri(hostFromUri);
            request.authHost = authHost;
            // Also set params on request so InMemoryHttpClient and others can access them
            if (params != null) {
                request.setParams(params);
                request.paramsInUrl();
            }
            built = auth && authHandler != null && authHandler.signsRequest() ? Built.of(request) : null;
            return request;
        } finally {
            url = base; // what a handler put in the query is this request's alone, and gone when the handler fails
        }
    }

    /** A built request's method, URL, headers, body and whose Host is sent: copies, as a listener can change each of them in place. */
    private record Built(String method, String url, Map<String, List<String>> headers, byte[] body, boolean hostFromUri) {

        static Built of(HttpRequest request) {
            Map<String, List<String>> headers = new HashMap<>();
            if (request.getHeaders() != null) {
                request.getHeaders().forEach((name, values) -> headers.put(name, values == null ? null : new ArrayList<>(values)));
            }
            byte[] body = request.getBody();
            return new Built(request.getMethod(), request.getUrlAndPath(), headers, body == null ? null : body.clone(),
                    request.isHostFromUri());
        }

        /** True when {@code request} is no longer this one, unless its Authorization is what changed: that is sent as set. */
        boolean signatureStale(HttpRequest request) {
            Map<String, List<String>> now = request.getHeaders() == null ? Map.of() : request.getHeaders();
            boolean same = method.equals(request.getMethod()) && url.equals(request.getUrlAndPath())
                    && headers.equals(now) && Arrays.equals(body, request.getBody()) && hostFromUri == request.isHostFromUri();
            return !same && authorization(headers).equals(authorization(now));
        }

    }

    /** Every Authorization value, whatever the spelling of the name: a listener may put a second one. */
    private static List<String> authorization(Map<String, List<String>> headers) {
        List<String> all = new ArrayList<>();
        if (headers != null) {
            headers.forEach((name, values) -> {
                if (values != null && "Authorization".equalsIgnoreCase(name)) {
                    all.addAll(values);
                }
            });
        }
        return all;
    }

    public HttpResponse invoke() {
        HttpRequest request;
        try {
            if (beforeInvoke != null) {
                beforeInvoke.accept(this);
            }
            request = build();
        } catch (RuntimeException e) {
            reset();
            throw e;
        }
        return send(request);
    }

    /** Sends {@code request}, the one {@link #build} returned last, signed again if it has changed since, and resets this builder. */
    public HttpResponse send(HttpRequest request) {
        if (client == null) {
            throw new RuntimeException("http client not set");
        }
        AuthHandler auth = authHandler;
        OAuth2Token signed = signedWith;
        Built was = built;
        reset();
        request.applyParamsToUrl(); // a listener may have changed them since the build
        if (auth != null && was != null && was.signatureStale(request)) {
            // a listener may have set a map that cannot be changed
            Map<String, List<String>> headers = new LinkedHashMap<>();
            if (request.getHeaders() != null) {
                request.getHeaders().forEach((name, values) -> headers.put(name, values == null ? null : new ArrayList<>(values)));
            }
            request.setHeaders(headers);
            auth.resign(request);
        }
        HttpResponse response = client.invoke(request);
        response.setRequest(request);
        // a 401 for a token a listener put in place of the handler's says nothing about the handler's
        if (response.getStatus() == 401 && signed != null && auth instanceof OAuth2AuthHandler oauth2
                && authorization(request.getHeaders()).contains(OAuth2AuthHandler.BEARER + signed.getAccessToken())) {
            oauth2.rejected(signed);
        }
        // conversion-side stamp for ANY client, on every lane that reaches this builder —
        // the step executor re-stamps the gherkin lanes, but karate.http() has only this
        if (configSupplier != null) {
            io.karatelabs.core.KarateConfig config = configSupplier.get();
            if (config != null) {
                response.setStrictParsing(config.isStrictResponseParsing());
                response.setXmlNamespaceAware(config.isXmlNamespaceAware());
            }
        }
        return response;
    }

    public HttpResponse invoke(String method) {
        this.method = method;
        return invoke();
    }

    public HttpResponse invoke(String method, Object body) {
        this.method = method;
        body(body);
        return invoke();
    }

    public String getCharset() {
        return charset;
    }

    public HttpRequestBuilder charset(String charset) {
        this.charset = charset;
        return this;
    }

    public HttpRequestBuilder url(String value) {
        url = value;
        return this;
    }

    public boolean isUrlSet() {
        return url != null;
    }

    /** The URL set on this builder, else the {@code configure url} in force now: it is never kept here, so a later one applies. */
    public String getUrl() {
        if (url == null && configSupplier != null) {
            io.karatelabs.core.KarateConfig config = configSupplier.get();
            return config == null ? null : config.getUrl();
        }
        return url;
    }

    public HttpRequestBuilder method(String method) {
        this.method = method;
        return this;
    }

    public String getMethod() {
        return method;
    }

    public HttpRequestBuilder paths(String... paths) {
        for (String path : paths) {
            path(path);
        }
        return this;
    }

    public HttpRequestBuilder path(String path) {
        if (path == null) {
            return this;
        }
        if (paths == null) {
            paths = new ArrayList<>();
        }
        paths.add(path);
        return this;
    }

    public List<String> getPaths() {
        return paths;
    }

    public Object getBody() {
        return body;
    }

    public HttpRequestBuilder body(Object body) {
        return body(body, null);
    }

    /**
     * A body that is read when the request is first built, not now: {@code resolver} turns it
     * into the body sent, once, at the first build (whichever path builds it), so a change made
     * to the object in between is sent. A {@link #copy} resolves it first, so a retry restoring
     * from the copy sends the same body. Replacing the body or resetting the builder drops the
     * resolver.
     */
    public HttpRequestBuilder body(Object body, UnaryOperator<Object> resolver) {
        this.body = body;
        this.bodyResolver = resolver;
        return this;
    }

    private void resolveBody() {
        if (bodyResolver != null) {
            body = bodyResolver.apply(body);
            bodyResolver = null;
        }
    }

    public HttpRequestBuilder bodyJson(String json) {
        return body(Json.of(json).value());
    }

    public HttpClient getClient() {
        return client;
    }

    public HttpRequestBuilder forkNewBuilder() {
        return new HttpRequestBuilder(client);
    }

    public Map<String, String> getHeaders() {
        if (headers == null) {
            return new LinkedHashMap<>(0);
        }
        Map<String, String> map = new LinkedHashMap<>(headers.size());
        headers.forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                Object value = v.getFirst();
                if (value != null) {
                    map.put(k, value.toString());
                }
            }
        });
        return map;
    }

    public List<String> getHeaderValues(String name) {
        return StringUtils.getIgnoreKeyCase(headers, name);
    }

    public String getHeader(String name) {
        List<String> list = getHeaderValues(name);
        if (list == null || list.isEmpty()) {
            return null;
        } else {
            return list.getFirst();
        }
    }

    public String getContentType() {
        return getHeader(HttpUtils.Header.CONTENT_TYPE.key);
    }

    public HttpRequestBuilder removeHeader(String name) {
        if (HOST.equalsIgnoreCase(name)) {
            authHost = null;
        }
        if (headers != null) {
            StringUtils.removeIgnoreKeyCase(headers, name);
        }
        return this;
    }

    public HttpRequestBuilder header(String name, String... values) {
        return header(name, Arrays.asList(values));
    }

    public HttpRequestBuilder header(String name, List<String> values) {
        if (HOST.equalsIgnoreCase(name)) {
            authHost = null; // set by a caller: a handler marks its own after writing it
        }
        if (headers == null) {
            headers = new LinkedHashMap<>();
        }
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) {
                name = key;
                break;
            }
        }
        headers.put(name, values);
        return this;
    }

    public HttpRequestBuilder header(String name, String value) {
        return header(name, Collections.singletonList(value));
    }

    @SuppressWarnings("unchecked")
    public HttpRequestBuilder headers(Map<String, Object> map) {
        map.forEach((k, v) -> {
            if (v instanceof List) {
                header(k, (List<String>) v);
            } else if (v != null) {
                header(k, v.toString());
            }
        });
        return this;
    }

    public HttpRequestBuilder contentType(String contentType) {
        if (contentType != null) {
            header(HttpUtils.Header.CONTENT_TYPE.key, contentType);
        }
        return this;
    }

    public List<String> getParam(String name) {
        if (params == null || name == null) {
            return null;
        }
        return params.get(name);
    }

    public HttpRequestBuilder param(String name, String... values) {
        return param(name, Arrays.asList(values));
    }

    public HttpRequestBuilder param(String name, List<String> values) {
        if (params == null) {
            params = new LinkedHashMap<>();
        }
        List<String> notNullValues = values.stream().filter(Objects::nonNull).collect(Collectors.toList());
        if (!notNullValues.isEmpty()) {
            // Accumulate values for the same param name (like v1)
            List<String> existing = params.get(name);
            if (existing == null) {
                params.put(name, new ArrayList<>(notNullValues));
            } else {
                existing.addAll(notNullValues);
            }
        }
        return this;
    }

    public HttpRequestBuilder params(Map<String, List<String>> params) {
        this.params = params;
        return this;
    }

    public HttpRequestBuilder cookies(Collection<Map<String, Object>> cookies) {
        for (Map<String, Object> map : cookies) {
            cookie(map);
        }
        return this;
    }

    public HttpRequestBuilder cookie(Map<String, Object> map) {
        return cookie(Cookies.fromMap(map));
    }

    /**
     * A cookie whose name is already set here is ignored, whatever its path or domain: what a step or
     * script set comes before the stored and configured cookies, which are added at send time.
     */
    public HttpRequestBuilder cookie(Cookie cookie) {
        if (cookies == null) {
            cookies = new LinkedHashMap<>();
        }
        cookies.putIfAbsent(cookie.name(), cookie);
        return this;
    }

    public HttpRequestBuilder cookie(String name, String value) {
        return cookie(new DefaultCookie(name, value));
    }

    public HttpRequestBuilder formField(String name, Object value) {
        if (multiPart == null) {
            multiPart = new MultiPartBuilder(false, charset);
        }
        multiPart.part(name, value);
        return this;
    }

    public HttpRequestBuilder multiPartJson(String json) {
        return multiPart(Json.of(json).value());
    }

    public HttpRequestBuilder multiPart(Map<String, Object> map) {
        if (multiPart == null) {
            multiPart = new MultiPartBuilder(true, charset);
        }
        multiPart.part(map);
        return this;
    }

    /** This request's auth, in place of any {@code configure auth}: null sends it with none. */
    public HttpRequestBuilder auth(AuthHandler authHandler) {
        this.authHandler = authHandler;
        authSet = true;
        authConfig = null;
        return this;
    }

    /** True once {@link #auth} was called for this request, with a handler or with null. */
    public boolean isAuthSet() {
        return authSet;
    }

    /** True when {@link #auth} was called with null: this request is sent with no auth. */
    public boolean isAuthNone() {
        return authSet && authHandler == null && authConfig == null;
    }

    /** What a script's {@code auth({...})} gave, as {@code configure auth} keeps it, until a handler is set for it. */
    public Map<String, Object> getAuthConfig() {
        return authConfig;
    }

    /** For the next request only: the client writes its Host from the URI, dropping any Host header set here. */
    public HttpRequestBuilder hostFromUri(boolean hostFromUri) {
        this.hostFromUri = hostFromUri;
        return this;
    }

    boolean isHostFromUri() {
        return hostFromUri;
    }

    public HttpRequestBuilder retryUntil(String condition) {
        this.retryUntil = condition;
        return this;
    }

    public String getRetryUntil() {
        return retryUntil;
    }

    public boolean isRetry() {
        return retryUntil != null;
    }

    public String getUri() {
        String url = getUrl();
        if (url != null && params == null && paths == null) {
            try {
                new URI(url);
            } catch (URISyntaxException e) {
                return url; // a path or query URI rejects is sent as given, see ApacheHttpClient.invoke
            }
        }
        try {
            URIBuilder builder;
            if (url == null) {
                builder = new URIBuilder();
            } else {
                builder = new URIBuilder(url);
            }
            if (params != null) {
                params.forEach((key, values) -> values.forEach(value -> builder.addParameter(key, value)));
            }
            if (paths != null) {
                List<String> segments = new ArrayList<>();
                for (String item : builder.getPathSegments()) {
                    if (!item.isEmpty()) {
                        segments.add(item);
                    }
                }
                Iterator<String> pathIterator = paths.iterator();
                while (pathIterator.hasNext()) {
                    String item = pathIterator.next();
                    if (!pathIterator.hasNext() && "/".equals(item)) { // preserve trailing slash
                        segments.add("");
                    } else {
                        segments.addAll(StringUtils.split(item, '/', true));
                    }
                }
                if (!segments.isEmpty()) {
                    // URIBuilder's default policy over-encodes sub-delims, ':' and '@' in the path,
                    // and its RFC_3986 policy would under-encode the query, so build the path here
                    URI uri = builder.build();
                    StringBuilder sb = new StringBuilder();
                    if (uri.getScheme() != null) {
                        sb.append(uri.getScheme()).append(':');
                    }
                    if (uri.getRawAuthority() != null) {
                        sb.append("//").append(uri.getRawAuthority());
                    }
                    for (String segment : segments) {
                        sb.append('/').append(HttpUtils.encodePathSegment(segment));
                    }
                    if (uri.getRawQuery() != null) {
                        sb.append('?').append(uri.getRawQuery());
                    }
                    if (uri.getRawFragment() != null) {
                        sb.append('#').append(uri.getRawFragment());
                    }
                    return new URI(sb.toString()).toASCIIString();
                }
                builder.setPathSegments(segments);
            }
            URI uri = builder.build();
            return uri.toASCIIString();
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    private static final java.util.regex.Pattern MULTIPART_BOUNDARY =
            java.util.regex.Pattern.compile("(?i)^multipart/[^;]*;.*boundary=(?:\"([^\"]+)\"|([^;\\s]+))");

    static String multipartBoundary(String contentType) {
        if (contentType == null) {
            return null;
        }
        java.util.regex.Matcher m = MULTIPART_BOUNDARY.matcher(contentType);
        if (!m.find()) {
            return null;
        }
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    // Destructive: drains multiPart form fields into URL params when method resolves to GET,
    // and consumes multiPart into body bytes otherwise. Callers must set method() before
    // calling build() on a form/multipart request, or the GET default below will silently
    // rewrite the request.
    private void buildInternal(boolean auth) {
        if (getUrl() == null) {
            throw new RuntimeException("incomplete http request, 'url' not set");
        }
        resolveBody();
        if (method == null) {
            if (multiPart != null && multiPart.isMultipart()) {
                method = "POST";
            } else {
                method = "GET";
            }
        }
        method = method.toUpperCase(Locale.ROOT);
        if ("GET".equals(method) && multiPart != null) {
            Map<String, List<String>> parts = multiPart.getFormFieldValues();
            if (parts != null) {
                parts.forEach((k, v) -> param(k, v));
            }
            multiPart = null;
        }
        if (multiPart != null) {
            if (body == null) { // this is not-null only for a re-try, don't rebuild multi-part
                String userContentType = getHeader(HttpUtils.Header.CONTENT_TYPE.key);
                String userBoundary = multiPart.isMultipart() ? multipartBoundary(userContentType) : null;
                if (userBoundary != null) {
                    multiPart.setBoundary(userBoundary);
                }
                body = multiPart.build();
                if (userContentType != null) {
                    String boundary = multiPart.getBoundary();
                    if (boundary != null && userBoundary == null) {
                        contentType(userContentType + "; boundary=" + boundary);
                    }
                } else {
                    contentType(multiPart.getContentTypeHeader());
                }
            }
        }
        if (cookies != null && !cookies.isEmpty()) {
            List<String> cookieValues = new ArrayList<>(cookies.size());
            for (Cookie c : cookies.values()) {
                String cookieValue = ClientCookieEncoder.LAX.encode(c);
                cookieValues.add(cookieValue);
            }
            header(HttpUtils.Header.COOKIE.key, StringUtils.join(cookieValues, "; "));
        }
        if (body != null) {
            if (multiPart == null) {
                String contentType = getContentType();
                if (contentType == null) {
                    ResourceType rt = ResourceType.fromObject(body);
                    if (rt != null) {
                        contentType = rt.contentType;
                    }
                }
                Charset cs = contentType == null ? null : HttpUtils.parseContentTypeCharset(contentType);
                if (cs == null) {
                    if (charset != null) {
                        // edge case, support setting content type to an empty string
                        contentType = StringUtils.trimToNull(contentType);
                        if (contentType != null) {
                            contentType = contentType + "; charset=" + charset;
                        }
                    }
                }
                contentType(contentType);
            }
        }
        if (!auth) {
            return;
        }
        if (authHandler == null && authConfig != null) {
            authHandler = AuthHandlers.of(authConfig, getUrl(), null);
        }
        if (authHandler != null) {
            authHandler.apply(this);
        }
    }

    private static final List<String> CURL_IGNORED_HEADERS = Arrays.asList(
            "accept-encoding",
            "connection",
            "host",
            "user-agent",
            "content-length"
    );

    /**
     * URL encodes a string for use in form data
     */
    private static String urlEncode(String value) {
        if (value == null) {
            return "";
        }
        try {
            return java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }

    public String toCurlCommand() {
        return toCurlCommand("sh");
    }

    public String toCurlCommand(String platform) {
        String base = url;
        try {
            buildInternal(true);
            return buildCurlCommand(false, platform);
        } finally {
            url = base;
        }
    }

    /**
     * Generate curl command preview without side effects (no network calls).
     * Useful for UI display where OAuth tokens would show placeholders.
     */
    public String toCurlCommandPreview() {
        return toCurlCommandPreview("sh");
    }

    public String toCurlCommandPreview(String platform) {
        // a preview's placeholders go on a builder of its own: a request already built shares this one's headers
        return detached().buildCurlCommand(true, platform);
    }

    private String buildCurlCommand(boolean preview, String platform) {
        if (platform == null) {
            platform = "sh";
        }
        final String effectivePlatform = platform;
        String lineContinuation = StringUtils.getLineContinuation(effectivePlatform);

        StringBuilder sb = new StringBuilder();
        // curl is an alias for Invoke-WebRequest in Windows PowerShell
        sb.append("ps".equals(effectivePlatform) ? "curl.exe" : "curl");

        // Determine method - use provided or default
        String curlMethod = method;
        if (curlMethod == null) {
            if (multiPart != null && multiPart.isMultipart()) {
                curlMethod = "POST";
            } else {
                curlMethod = "GET";
            }
        }
        sb.append(" -X ").append(curlMethod.toUpperCase(Locale.ROOT));

        // a preview applies auth before the URL is written, as a handler may place its credential in the query
        final String previewArgument = preview && authHandler != null ? authHandler.toCurlPreview(effectivePlatform) : null;
        if (preview && authHandler != null && previewArgument == null && !(authHandler instanceof OAuth2AuthHandler)) {
            authHandler.applyPreview(this);
        }

        // Add URL
        String url = getUri();
        if (!StringUtils.isBlank(url)) {
            sb.append(lineContinuation).append("  ").append(StringUtils.shellEscapeForPlatform(url, effectivePlatform));
        }

        // Add auth if present
        final String authArgument;
        if (authHandler != null) {
            if (preview) {
                authArgument = previewArgument;
                if (authArgument != null) {
                    sb.append(lineContinuation).append("  ").append(authArgument);
                }
            } else {
                // Normal mode - use toCurlArgument()
                authArgument = authHandler.toCurlArgument(effectivePlatform);
                if (authArgument != null) {
                    sb.append(lineContinuation).append("  ").append(authArgument);
                }
            }
        } else {
            authArgument = null;
        }

        // a Host the user set is in the AWS signature, so curl has to send it; any other Host is the URL's, which curl sends itself
        final boolean signedHost = !preview && authHandler instanceof AwsSigV4AuthHandler && !hostFromUri
                && !Objects.equals(getHeader(HOST), authHost);

        // Add headers
        if (headers != null && !headers.isEmpty()) {
            headers.forEach((name, values) -> {
                // Skip Authorization header if auth handler provided a curl argument
                boolean skipAuth = authArgument != null && "authorization".equals(name.toLowerCase(Locale.ROOT));
                boolean ignored = CURL_IGNORED_HEADERS.contains(name.toLowerCase(Locale.ROOT)) && !(signedHost && HOST.equalsIgnoreCase(name));
                if (!skipAuth && !ignored) {
                    if (values != null && !values.isEmpty()) {
                        values.forEach(value -> {
                            if (value != null) {
                                sb.append(lineContinuation).append("  ");
                                // curl drops a header given as "Name:" with no value, and sends "Name;" as one
                                String header = value.isBlank() ? name + ";" : name + ": " + value;
                                sb.append("-H ").append(StringUtils.shellEscapeForPlatform(header, effectivePlatform));
                            }
                        });
                    }
                }
            });
        }

        // In preview mode with OAuth that needs network, add placeholder header
        if (preview && authHandler != null && authArgument == null) {
            if (authHandler instanceof OAuth2AuthHandler) {
                sb.append(lineContinuation).append("  ");
                sb.append("-H ").append(StringUtils.shellEscapeForPlatform("Authorization: Bearer <your-oauth2-access-token>", effectivePlatform));
            }
        }

        // the signature covers the exact body bytes, so a form is written as built and not as fields curl encodes itself
        final boolean signed = !preview && authHandler != null && authHandler.signsRequest();
        final boolean signedForm = signed && body != null && (multiPart == null || !multiPart.isMultipart())
                && getContentType() != null
                && getContentType().toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded");

        // Add body/data based on content type
        if (multiPart != null && !signedForm) {
            // Multipart form data - delegate to MultiPartBuilder
            String multiPartCommand = multiPart.toCurlCommand(effectivePlatform);
            if (!multiPartCommand.isEmpty()) {
                sb.append(lineContinuation).append("  ").append(multiPartCommand);
            }
        } else if (body != null) {
            sb.append(lineContinuation).append("  ");

            // Check if body is binary data (byte array)
            if (body instanceof byte[] && !signedForm) {
                // For binary data, we can't easily represent it in curl without a file
                // Best we can do is indicate it's binary
                sb.append("-d ").append(StringUtils.shellEscapeForPlatform("[binary data]", effectivePlatform));
            } else {
                // the bytes build() sends
                String bodyStr = FileUtils.toString(Json.toBytes(body));
                // -d reads a file for a leading @
                sb.append(bodyStr.startsWith("@") ? "--data-raw " : "-d ").append(StringUtils.shellEscapeForPlatform(bodyStr, effectivePlatform));
            }
        } else if (params != null && !params.isEmpty() && !"GET".equals(curlMethod) && !signed) {
            // For non-GET requests with parameters but no body, treat as form data
            String contentType = getContentType();
            boolean isUrlEncoded = contentType != null &&
                contentType.toLowerCase(Locale.ROOT).contains("application/x-www-form-urlencoded");

            sb.append(lineContinuation).append("  ");
            Iterator<Map.Entry<String, List<String>>> paramsIterator = params.entrySet().iterator();
            while (paramsIterator.hasNext()) {
                Map.Entry<String, List<String>> entry = paramsIterator.next();
                String name = entry.getKey();
                List<String> values = entry.getValue();
                if (values != null && !values.isEmpty()) {
                    Iterator<String> valuesIterator = values.iterator();
                    while (valuesIterator.hasNext()) {
                        String value = valuesIterator.next();
                        if (value != null) {
                            if (isUrlEncoded) {
                                sb.append("--data-urlencode ").append(StringUtils.shellEscapeForPlatform(name + "=" + value, effectivePlatform));
                            } else {
                                // Default to form data
                                sb.append("-d ").append(StringUtils.shellEscapeForPlatform(urlEncode(name) + "=" + urlEncode(value), effectivePlatform));
                            }
                            if (valuesIterator.hasNext() || paramsIterator.hasNext()) {
                                sb.append(lineContinuation).append("  ");
                            }
                        }
                    }
                }
            }
        }

        return sb.toString();
    }

    private JavaInvokable method() {
        return args -> {
            if (args.length > 1) {
                body(args[1]);
            }
            if (args.length > 0) {
                method = args[0] + "";
            }
            return invoke();
        };
    }

    private JavaInvokable header() {
        return args -> {
            if (args.length < 2) {
                throw new RuntimeException("header() needs two arguments");
            }
            header(args[0] + "", args[1] + "");
            return this;
        };
    }

    private JavaInvokable param() {
        return args -> {
            if (args.length < 2) {
                throw new RuntimeException("param() needs two arguments");
            }
            param(args[0] + "", args[1] + "");
            return this;
        };
    }

    /**
     * The JS-facing plural forms of {@link #param} and {@link #header}. The Java
     * {@link #params(Map)} takes a {@code Map<String, List<String>>} and replaces what was
     * there, which is awkward to satisfy from JS - these accumulate and accept a scalar or a
     * list per key, matching the {@code params} and {@code headers} keywords.
     */
    private JavaInvokable params() {
        return args -> {
            if (args.length == 0 || !(args[0] instanceof Map<?, ?> map)) {
                throw new RuntimeException("params() needs a map argument");
            }
            map.forEach((k, v) -> {
                if (v instanceof List<?> list) {
                    for (Object item : list) {
                        if (item != null) {
                            param(k + "", item + "");
                        }
                    }
                } else if (v != null) {
                    param(k + "", v + "");
                }
            });
            return this;
        };
    }

    @SuppressWarnings("unchecked")
    private JavaInvokable headers() {
        return args -> {
            if (args.length == 0 || !(args[0] instanceof Map<?, ?> map)) {
                throw new RuntimeException("headers() needs a map argument");
            }
            headers((Map<String, Object>) map);
            return this;
        };
    }

    private JavaInvokable path() {
        return args -> {
            for (Object arg : args) {
                if (arg != null) {
                    path(arg + "");
                }
            }
            return this;
        };
    }

    private JavaInvokable body() {
        return args -> {
            if (args.length == 0) {
                throw new RuntimeException("body() needs at least one argument");
            }
            body(args[0]);
            return this;
        };
    }

    /**
     * The JS-facing {@link #auth}: null for no auth, or a map as {@code configure auth} takes.
     * Digest and NTLM are refused: the client answers their challenge from {@code configure auth}.
     */
    private JavaInvokable auth() {
        return args -> {
            if (args.length > 0 && (args[0] == null || args[0] instanceof AuthHandler)) {
                return auth((AuthHandler) args[0]);
            }
            if (args.length == 0 || !(args[0] instanceof Map<?, ?> map)) {
                throw new RuntimeException("auth() needs a map as configure auth takes, or null for no auth");
            }
            Object type = map.get("type");
            if (!(type instanceof String) || !AuthHandlers.supports((String) type)) {
                throw new RuntimeException("auth() type not supported: " + type);
            }
            if ("digest".equals(type) || "ntlm".equals(type)) {
                throw new RuntimeException("auth() type " + type + " is set with configure auth: the http client answers the challenge");
            }
            io.karatelabs.core.KarateConfig config = new io.karatelabs.core.KarateConfig();
            config.configure("auth", map);
            auth((AuthHandler) null);
            authConfig = config.getAuth();
            return this;
        };
    }

    @Override
    public Object jsGet(String key) {
        switch (key) {
            case "get":
            case "post":
            case "put":
            case "delete":
            case "head":
            case "options":
            case "trace":
            case "connect":
            case "patch":
                return (JavaInvokable) args -> args.length > 0 ? invoke(key, args[0]) : invoke(key);
            case "method":
                return method();
            case "header":
                return header();
            case "param":
                return param();
            case "params":
                return params();
            case "headers":
                return headers();
            case "path":
                return path();
            case "body":
                return body();
            case "auth":
                return auth();
        }
        // the cases above are only a JS-friendly fast path - anything else falls through to
        // the Java bridge, which reaches the rest of the fluent API (url, contentType,
        // cookie, formField ...) and raises a TypeError for a name that really is not there
        return null;
    }

}
