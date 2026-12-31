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

import io.karatelabs.output.HttpLogger;
import io.netty.handler.codec.http.cookie.ClientCookieDecoder;
import io.netty.handler.codec.http.cookie.ServerCookieEncoder;
import org.apache.hc.client5.http.RouteInfo;
import org.apache.hc.client5.http.RedirectException;
import org.apache.hc.client5.http.auth.AuthSchemeFactory;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.ChallengeType;
import org.apache.hc.client5.http.auth.Credentials;
import org.apache.hc.client5.http.auth.CredentialsProvider;
import org.apache.hc.client5.http.auth.NTCredentials;
import org.apache.hc.client5.http.auth.StandardAuthScheme;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.cookie.BasicCookieStore;
import org.apache.hc.client5.http.cookie.Cookie;
import org.apache.hc.client5.http.cookie.CookieStore;
import org.apache.hc.client5.http.cookie.StandardCookieSpec;
import org.apache.hc.client5.http.entity.EntityBuilder;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.auth.BasicSchemeFactory;
import org.apache.hc.client5.http.impl.auth.BearerSchemeFactory;
import org.apache.hc.client5.http.impl.auth.DigestSchemeFactory;
import org.apache.hc.client5.http.impl.auth.NTLMSchemeFactory;
import org.apache.hc.client5.http.impl.auth.ScramSchemeFactory;
import org.apache.hc.client5.http.impl.auth.SystemDefaultCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.SystemDefaultRoutePlanner;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.protocol.RedirectLocations;
import org.apache.hc.client5.http.routing.RoutingSupport;
import org.apache.hc.client5.http.ssl.DefaultHostnameVerifier;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactory;
import org.apache.hc.client5.http.ssl.TrustAllStrategy;
import org.apache.hc.client5.http.ssl.TrustSelfSignedStrategy;
import org.apache.hc.core5.http.*;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.config.Lookup;
import org.apache.hc.core5.http.config.RegistryBuilder;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.message.BasicHttpRequest;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.HttpEntityWrapper;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.brotli.dec.BrotliInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.karatelabs.common.Resource;
import io.karatelabs.core.KarateConfig;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class ApacheHttpClient implements HttpClient, HttpRequestInterceptor {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApacheHttpClient.class);

    private HttpRequest request;
    // Volatile because a client can legitimately be reached from a thread other than the one
    // that built it: an afterFeature hook runs on the feature thread after the scenario lanes
    // join, and a closure returned from a called feature can be invoked later. That path happens
    // to be safe already — it goes through FeatureRuntime.lastExecuted, which is volatile — but
    // resting this field's correctness on a different field's volatility is not a property worth
    // keeping. It costs nothing here: the field is read once per request.
    private volatile CloseableHttpClient httpClient;
    private RequestConfig requestConfig;
    private final CookieStore cookieStore;
    // a supplied store is the caller's jar: kept across requests and rebuilds; the client's own is cleared per request
    private final boolean ownsCookieStore;
    private volatile ClassicHttpRequest currentRequest;
    private volatile boolean aborted;
    private volatile boolean cancelled;
    Runnable beforeAssign; // test seam: runs just before the request is published to abort()

    private int readTimeout = 30000;
    private int connectTimeout = 30000;

    private boolean followRedirects = true;
    private int maxRedirects = 50;
    private boolean redirectReferer;
    // conversion-side (stamped onto each response, never part of ClientKey) — see apply()
    private boolean strictResponseParsing;
    private boolean xmlNamespaceAware;
    private long maxResponseSize = -1;
    private int maxHeaderSize = -1;
    // read per request, never part of ClientKey — see apply()
    private boolean cookieJarEnabled = true;

    private String proxyUri;
    private String proxyUsername;
    private String proxyPassword;
    private List<String> nonProxyHosts;

    private Tls ssl; // null: not configured
    private Tls proxySsl; // null: an https proxy uses the settings of the target

    private boolean httpRetryEnabled = false;
    private int retryCount = 3;
    private int retryInterval = 1000;

    private Charset charset = StandardCharsets.UTF_8;
    private InetAddress localAddress;

    private String ntlmUsername;
    private String ntlmPassword;
    private String ntlmDomain;
    private String ntlmWorkstation;

    private String digestUsername;
    private String digestPassword;

    private final HttpLogger logger = new HttpLogger();

    public ApacheHttpClient() {
        this(null);
    }

    /**
     * {@code cookieStore} null keeps no cookies between requests. A supplied store sends its matching cookies with
     * every request and takes every {@code Set-Cookie}; it survives {@link #apply} rebuilds and is never cleared.
     */
    public ApacheHttpClient(CookieStore cookieStore) {
        this.ownsCookieStore = cookieStore == null;
        this.cookieStore = ownsCookieStore ? new BasicCookieStore() : cookieStore;
    }

    @Override
    public CookieStore getCookieStore() {
        return ownsCookieStore ? null : cookieStore;
    }

    /**
     * The config this client was last built from, or null before the first {@link #apply}.
     *
     * <p>Volatile for the same reason {@link #httpClient} is: it is read once per apply and the
     * cost is nothing, and resting its correctness on the caller always being the owning scenario
     * thread is not a property worth keeping.
     */
    private volatile ClientKey currentKey;

    /** The TLS settings of one peer: the target's from {@code configure ssl}, or those of an https proxy. */
    private record Tls(
            String algorithm, String keyStore, String keyStorePassword, String keyStoreType,
            String trustStore, String trustStorePassword, String trustStoreType, boolean trustAll) {

        static Tls of(Map<String, Object> ssl) {
            return new Tls(Objects.requireNonNullElse(text(ssl, "algorithm"), "TLS"),
                    text(ssl, "keyStore"), text(ssl, "keyStorePassword"), text(ssl, "keyStoreType"),
                    text(ssl, "trustStore"), text(ssl, "trustStorePassword"), text(ssl, "trustStoreType"),
                    Boolean.parseBoolean(Objects.requireNonNullElse(text(ssl, "trustAll"), "true")));
        }

        private static String text(Map<String, Object> ssl, String key) {
            Object value = ssl.get(key);
            return value == null ? null : value.toString();
        }
    }

    /**
     * Everything about a {@link KarateConfig} that changes the client this class builds — and
     * nothing else. Equal keys mean an identical client, so {@link #apply} can return without
     * tearing the transport down.
     *
     * <p><b>When in doubt, include the field.</b> An extra component costs one redundant rebuild;
     * a missing one leaves a scenario running against a client that no longer matches its own
     * config, silently. {@code charset} is deliberately coarse on those grounds — compared raw
     * although {@code apply()} ignores a null one — and only NTLM and digest are taken from auth,
     * because the rest of auth never reaches the built client.
     *
     * <p><b>Read off the raw config, never off this class's resolved fields</b>, or deciding
     * whether to resolve {@code localAddress} would first resolve it: {@code apply()} puts that
     * through {@code getByName}, which can hit DNS.
     *
     * <p><b>Config only — the environment is not keyed.</b> The build also reads things no
     * {@code KarateConfig} setting describes: the bytes behind a {@code keyStore}, and the JVM
     * proxy properties {@code useSystemProperties()} picks up. Re-applying an identical config
     * used to re-read those; now it does not, so a certificate rotated on disk mid-run cannot be
     * picked up from a feature. Change a keyed setting, or take a new client.
     */
    private record ClientKey(
            Tls ssl,
            String proxyUri, String proxyUsername, String proxyPassword, List<String> nonProxyHosts, Tls proxySsl,
            int readTimeout, int connectTimeout, boolean followRedirects, int maxRedirects, boolean redirectReferer,
            boolean httpRetryEnabled, int retryCount, int retryInterval,
            Charset charset, String localAddress,
            String ntlmUsername, String ntlmPassword, String ntlmDomain, String ntlmWorkstation,
            String digestUsername, String digestPassword, int maxHeaderSize) {

        static ClientKey of(KarateConfig config) {
            // getNonProxyHosts() hands back the live List inside the proxy map rather than a copy,
            // so retaining the reference would compare that list against itself after an in-place
            // edit and conclude nothing changed.
            //
            // ArrayList rather than List.copyOf: the list comes from a feature file, so
            // `configure proxy = { nonProxyHosts: ['a', null] }` is reachable, and List.copyOf
            // rejects null elements. Failing apply() on a config the client would otherwise have
            // accepted is a worse outcome than carrying a null through a comparison.
            List<String> nonProxy = config.getNonProxyHosts();
            Map<String, Object> proxySsl = config.getProxySsl();
            return new ClientKey(
                    config.isSslEnabled() ? Tls.of(config.getSsl()) : null,
                    config.getProxyUri(), config.getProxyUsername(), config.getProxyPassword(),
                    nonProxy == null ? null : new ArrayList<>(nonProxy),
                    proxySsl == null ? null : Tls.of(proxySsl),
                    config.getReadTimeout(), config.getConnectTimeout(), config.isFollowRedirects(),
                    config.getMaxRedirects(), config.isRedirectReferer(),
                    // The count and interval reach the client only through the retry strategy,
                    // which is only installed when retry is enabled. Keying them unconditionally
                    // would tear down a live client every time a callee set `configure retry` to
                    // tune its own `retry until` polling — a common pattern that has nothing to do
                    // with the transport, and one that now reaches apply() on every key.
                    config.isHttpRetryEnabled(),
                    config.isHttpRetryEnabled() ? config.getRetryCount() : 0,
                    config.isHttpRetryEnabled() ? config.getRetryInterval() : 0,
                    config.getCharset(), config.getLocalAddress(),
                    config.getNtlmUsername(), config.getNtlmPassword(),
                    config.getNtlmDomain(), config.getNtlmWorkstation(),
                    config.getDigestUsername(), config.getDigestPassword(), config.getMaxHeaderSize());
        }
    }

    @Override
    public void apply(KarateConfig config) {
        if (config == null) return;
        // Conversion-side settings, deliberately NOT part of ClientKey: they change how a response
        // body is parsed (stamped per response below), never what reaches the wire, so flipping
        // one must not tear down a live client. Captured before the unchanged-guard early return.
        this.strictResponseParsing = config.isStrictResponseParsing();
        this.xmlNamespaceAware = config.isXmlNamespaceAware();
        this.cookieJarEnabled = config.isCookieJarEnabled();
        // read as the response is, never by the built client
        this.maxResponseSize = config.getMaxResponseSize();
        // Nothing that reaches the wire changed, so the built client is still the right one.
        //
        // This guard is the ONLY thing deciding whether a rebuild is needed. Callers used to make
        // that call themselves, from a hand-maintained per-key verdict in KarateConfig.configure,
        // which could answer only for `configure <key>` steps — the three paths that copy a whole
        // config across a scenario boundary (a shared-scope call returning, a callee inheriting
        // from its caller, a cached callonce replaying) have no key to consult and so rebuilt
        // unconditionally. A scenario doing request -> shared-scope call -> request therefore
        // destroyed a live client, its connection manager and its sockets, having changed nothing.
        // The config is read exactly once, here. Everything below is assigned from the key rather
        // than from a second pass over the config, so the fields and the key that records them
        // cannot describe different things — nothing between the two reads can change underneath.
        // It also means the key IS the applied state, which is what makes comparing it sound.
        ClientKey key = ClientKey.of(config);
        if (key.equals(currentKey)) {
            LOGGER.trace("http client config unchanged, keeping the built client");
            return;
        }
        // SSL
        ssl = key.ssl();
        // Proxy. The key holds a snapshot, so unlike a direct read this cannot alias the live list
        // inside the config's proxy map.
        proxyUri = key.proxyUri();
        proxyUsername = key.proxyUsername();
        proxyPassword = key.proxyPassword();
        nonProxyHosts = key.nonProxyHosts();
        proxySsl = key.proxySsl();
        // Timeouts / redirects
        readTimeout = key.readTimeout();
        connectTimeout = key.connectTimeout();
        followRedirects = key.followRedirects();
        maxRedirects = key.maxRedirects();
        redirectReferer = key.redirectReferer();
        // Retry. The key reports the count and interval as zero while retry is disabled, because
        // the build reads them only through the retry strategy it then does not install. These
        // fields mirror that: when they are zero here, they are not in play.
        httpRetryEnabled = key.httpRetryEnabled();
        retryCount = key.retryCount();
        retryInterval = key.retryInterval();
        // Charset. A null one leaves the previous charset alone rather than clearing it, which is
        // why the key compares it raw and can rebuild once for a change that lands here as a no-op.
        if (key.charset() != null) {
            charset = key.charset();
        }
        // Local address
        boolean unresolved = false;
        if (key.localAddress() != null) {
            try {
                localAddress = InetAddress.getByName(key.localAddress());
            } catch (Exception e) {
                // The field keeps whatever it resolved to last, so this config was NOT fully
                // applied — see where the key is committed.
                unresolved = true;
                LOGGER.warn("invalid local address: {}", key.localAddress());
            }
        } else {
            localAddress = null;
        }
        // NTLM. The key's components are already null unless auth.type is ntlm, so there is no
        // branch left to keep in step with the one in KarateConfig's getters.
        ntlmUsername = key.ntlmUsername();
        ntlmPassword = key.ntlmPassword();
        ntlmDomain = key.ntlmDomain();
        ntlmWorkstation = key.ntlmWorkstation();
        digestUsername = key.digestUsername();
        digestPassword = key.digestPassword();
        maxHeaderSize = key.maxHeaderSize();
        // Committed only now that every field above took, and only if they all did. Since the
        // assignments now come from the key rather than a second read, the only way to reach here
        // without the fields matching it is a name that would not resolve: that exception is
        // caught, so localAddress still holds the previous address. Committing the key anyway
        // would make a transient DNS failure permanent — every later apply() of that config would
        // match and skip, leaving the client bound to the wrong interface for the rest of the
        // scenario with one WARN as the only trace. Clearing it makes the next apply() retry the
        // lookup, which is what happened before this guard existed.
        currentKey = unresolved ? null : key;
        // Close the outgoing one before dropping it. Nulling alone abandons a built
        // CloseableHttpClient, its connection manager and its pooled sockets to the collector,
        // which is the same nondeterministic release that closing at scenario end was meant to
        // remove. Reaching here now means the config genuinely changed, so this teardown is work
        // that had to happen either way.
        closeQuietly();
        LOGGER.debug("http client config applied");
    }

    @SuppressWarnings("deprecation")
    private void initHttpClient() {
        PoolingHttpClientConnectionManagerBuilder connectionManagerBuilder = PoolingHttpClientConnectionManagerBuilder.create();
        HttpClientBuilder clientBuilder = HttpClientBuilder.create();
        clientBuilder.useSystemProperties();
        // system properties that httpclient5 no longer reads as of 5.7
        clientBuilder.setDefaultCredentialsProvider(SYSTEM_CREDENTIALS);
        clientBuilder.setUserAgent(System.getProperty("http.agent")); // null: the httpclient5 default
        if (!"true".equalsIgnoreCase(System.getProperty("http.keepAlive", "true"))) {
            clientBuilder.setConnectionReuseStrategy((req, res, ctx) -> false);
        }
        // Each request has its own context, so the cache would only act across the hops of a redirect. It is
        // keyed by host and port alone: a proxy's account would go to the same host requested as an origin.
        clientBuilder.disableAuthCaching();
        clientBuilder.disableContentCompression(); // handle brotli manually with pure-java library
        if (httpRetryEnabled) {
            clientBuilder.setRetryStrategy(new DefaultHttpRequestRetryStrategy(
                    retryCount,
                    TimeValue.ofMilliseconds(retryInterval)
            ));
        } else {
            clientBuilder.disableAutomaticRetries();
        }
        if (followRedirects) {
            clientBuilder.setRedirectStrategy(maxRedirects == 0 ? RawTargetRedirectStrategy.NONE : RawTargetRedirectStrategy.INSTANCE);
        } else {
            clientBuilder.disableRedirectHandling();
        }
        clientBuilder.setDefaultCookieStore(cookieStore);
        org.apache.hc.client5.http.io.HttpClientConnectionManager shared = sharedConnectionManager();
        // A shared manager brings its own socket factories and never sees this one, so the
        // trust-all context is built only for a private manager. It was most of the cost of
        // building a pooled client.
        SSLConnectionSocketFactory targetTls = ssl != null ? socketFactory(ssl) : shared == null ? trustAllSocketFactory() : null;
        if (targetTls != null) {
            connectionManagerBuilder.setSSLSocketFactory(targetTls);
        }
        if (shared == null && proxySsl != null && proxyUri != null && proxyUri.regionMatches(true, 0, "https:", 0, 6)) {
            SSLConnectionSocketFactory proxyTls = socketFactory(proxySsl);
            // Through an https proxy, the first handshake is the proxy's, over a plain socket. One over the SSLSocket
            // that gave is the target's if it is in a CONNECT tunnel, which only an https target has: without one,
            // it is the proxy that switched a plain request to TLS (101). A bypassed target has a plain socket too.
            connectionManagerBuilder.setTlsSocketStrategy((socket, host, port, attachment, context) -> {
                Object proxiedScheme = context.getAttribute(PROXIED_SCHEME);
                boolean proxyHop = proxiedScheme != null
                        && !(socket instanceof SSLSocket && "https".equalsIgnoreCase(proxiedScheme.toString()));
                return (SSLSocket) (proxyHop ? proxyTls : targetTls).createLayeredSocket(socket, host, port, context);
            });
        }
        if (maxHeaderSize >= 0) {
            // one header line may be as long as the whole section; buildResponse checks the section
            connectionManagerBuilder.setConnectionFactory(ManagedHttpClientConnectionFactory.builder()
                    .http1Config(Http1Config.custom().setMaxLineLength(Math.max(maxHeaderSize, 1)).build()).build());
        }
        connectionManagerBuilder
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setSocketTimeout(readTimeout, TimeUnit.MILLISECONDS)
                        .setConnectTimeout(connectTimeout, TimeUnit.MILLISECONDS)
                        .build())
                // SO_TIMEOUT is how long a blocking read waits, so it takes readTimeout. It was
                // given connectTimeout, which is a different thing entirely.
                //
                // That was inert rather than harmful: ConnectionConfig.socketTimeout above is
                // applied to the leased connection and wins, so reads have always honoured
                // readTimeout — measured, not assumed. It is fixed anyway because the two are now
                // consistent: while they disagreed, any change in which one the library prefers
                // would have silently capped every read at the connect timeout, and a read
                // timeout firing early looks like a flaky server, not like a client bug.
                .setDefaultSocketConfig(SocketConfig.custom()
                        .setSoTimeout(readTimeout, TimeUnit.MILLISECONDS).build());
        // A pooling factory supplies one connection manager for the whole run and hands each
        // scenario its own thin wrapper over it. setConnectionManagerShared(true) is what makes
        // that safe: without it, closing any one wrapper at scenario end would shut the shared
        // manager and every other scenario with it.
        //
        // What a shared manager cannot carry: the SSL socket factory is configured on the manager,
        // so a per-scenario `configure ssl` does not reach a pooled client. The timeouts used to be
        // in this sentence and are not any more — they are also set per request below, which a
        // shared manager cannot override. NTLM is a separate and worse case: it authenticates the
        // connection, so a pooled connection carries whichever scenario's identity authenticated
        // it. These are the trades a pooling factory makes, and why it is opt-in.
        if (shared != null) {
            clientBuilder.setConnectionManager(shared).setConnectionManagerShared(true);
        } else {
            clientBuilder.setConnectionManager(connectionManagerBuilder.build());
        }
        RequestConfig.Builder configBuilder = RequestConfig.custom()
                .setCookieSpec(StandardCookieSpec.STRICT)
                .setMaxRedirects(maxRedirects)
                // Also set per REQUEST, not only on the connection manager above. The manager's
                // copy is the only one an unpooled client needs, but a client sharing a manager it
                // did not build gets whatever that manager was configured with — and a pooled
                // manager built elsewhere may configure no socket timeout at all, in which case a
                // stalled server holds the virtual user forever. Measured before this line: a
                // 1000 ms readTimeout against a server that stalled 4 s returned successfully
                // after 4057 ms, having waited without limit.
                //
                // Request-level values win where both exist, so this is a no-op for the private
                // manager and the fix for a shared one. Both are honoured by httpclient5's exec
                // chain: the connect timeout is passed to manager.connect(), and the response
                // timeout is applied to the leased endpoint's socket before the request runs.
                .setResponseTimeout(Timeout.ofMilliseconds(readTimeout))
                .setConnectTimeout(Timeout.ofMilliseconds(connectTimeout));
        // Digest answers the server's 401 challenge, so it lives in the transport rather than in
        // an AuthHandler header. Only Digest is preferred, so a Basic challenge never gets the
        // password in the clear. The credentials themselves are installed per request, scoped to
        // its target: see credentialsProvider().
        if (digestUsername != null) {
            configBuilder.setTargetPreferredAuthSchemes(List.of(StandardAuthScheme.DIGEST));
        }
        // Only a preference selects a scheme, so the registry holds every one: NTLM is preferred
        // for the target alone, and the proxy keeps httpclient5's default preference.
        clientBuilder.setDefaultAuthSchemeRegistry(AUTH_SCHEMES);
        if (ntlmUsername != null) {
            configBuilder.setTargetPreferredAuthSchemes(List.of(StandardAuthScheme.NTLM));
        }
        // Configure proxy
        proxyScope = null;
        HttpHost configuredProxy = null;
        if (proxyUri != null) {
            try {
                URI proxy = new URI(proxyUri);
                configuredProxy = new HttpHost(proxy.getScheme(), proxy.getHost(), proxy.getPort());
                if (proxyUsername != null && proxyPassword != null) {
                    proxyScope = proxyScope(proxy.getHost(), proxy.getPort());
                    clientBuilder.setDefaultCredentialsProvider(credentialsProvider(null));
                }
            } catch (Exception e) {
                LOGGER.error("proxy config failed: {}", e.getMessage());
                throw new RuntimeException(e);
            }
        }
        // The bypass list is applied here and not by a ProxySelector: a java.net.Proxy has no scheme,
        // so an https proxy would be spoken to in plain http.
        final HttpHost fixedProxy = configuredProxy;
        final List<String> bypassed = nonProxyHosts == null ? List.of() : nonProxyHosts;
        final InetAddress addr = localAddress;
        // the default selector as of now, which is what useSystemProperties() would give the client
        clientBuilder.setRoutePlanner(new SystemDefaultRoutePlanner(DefaultSchemePortResolver.INSTANCE, ProxySelector.getDefault()) {
            @Override
            protected HttpHost determineProxy(HttpHost target, HttpContext context) throws HttpException {
                HttpHost proxy = fixedProxy == null ? super.determineProxy(target, context) : isBypassed(target) ? null : fixedProxy;
                // Redirected off a proxy: its own host may be the origin, on this hop or a later one, and is not
                // given the proxy account. A hop through the same proxy keeps it.
                HttpClientContext clientContext = HttpClientContext.castOrCreate(context);
                RouteInfo previous = clientContext.getHttpRoute();
                HttpHost previousProxy = previous == null ? null : previous.getProxyHost();
                if (previousProxy != null && !previousProxy.equals(proxy)) {
                    clientContext.getAuthExchanges().remove(previousProxy);
                }
                clientContext.setAttribute(PROXIED_SCHEME, proxy == null ? null : target.getSchemeName());
                return proxy;
            }

            private boolean isBypassed(HttpHost target) {
                String host = URI.create(target.toURI()).getHost();
                return bypassed.stream().anyMatch(pattern -> matchNonProxyHost(pattern, host));
            }

            @Override
            protected InetAddress determineLocalAddress(HttpHost firstHop, HttpContext context) {
                return addr;
            }
        });
        requestConfig = configBuilder.build();
        if (redirectReferer) {
            clientBuilder.addRequestInterceptorLast((hr, entity, ctx) -> {
                RedirectLocations hops = HttpClientContext.castOrCreate(ctx).getRedirectLocations();
                if (hops == null || hops.size() == 0) {
                    return;
                }
                String previous = hops.size() > 1 ? hops.get(hops.size() - 2).toString() : (String) ctx.getAttribute(ORIGINAL_URL);
                if (previous != null) {
                    hr.setHeader("Referer", previous);
                }
            });
        }
        clientBuilder
                .setDefaultRequestConfig(requestConfig)
                .addRequestInterceptorLast(this);
        httpClient = clientBuilder.build();
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("http client created");
        }
    }

    private AuthScope proxyScope;

    @SuppressWarnings("deprecation")
    private static final Lookup<AuthSchemeFactory> AUTH_SCHEMES = RegistryBuilder.<AuthSchemeFactory>create()
            .register(StandardAuthScheme.BASIC, BasicSchemeFactory.INSTANCE)
            .register(StandardAuthScheme.DIGEST, DigestSchemeFactory.INSTANCE)
            .register(StandardAuthScheme.BEARER, BearerSchemeFactory.INSTANCE)
            .register(StandardAuthScheme.SCRAM_SHA_256, ScramSchemeFactory.INSTANCE)
            .register(StandardAuthScheme.NTLM, NTLMSchemeFactory.INSTANCE)
            .build();

    /** The scheme of the target of a hop that goes through a proxy, null for a direct one. */
    private static final String PROXIED_SCHEME = "karate.proxiedScheme";
    private static final String ORIGINAL_URL = "karate.originalUrl";
    private static final String NO_USER_AGENT = "karate.noUserAgent";
    private static final String NO_HOST = "karate.noHost";
    private static final String RAW_REDIRECT = "karate.rawRedirect";

    /**
     * Proxy credentials scoped to the proxy and, given a target, the NTLM or Digest account scoped
     * to that origin and that challenge scheme. A wildcard scope would also answer a proxy's 407
     * Basic challenge, or another host's Digest challenge after a redirect, with the same account.
     * With no proxy account configured, any other scope asks what the client would have asked
     * without one: the default Authenticator and the proxy system properties.
     */
    @SuppressWarnings("deprecation")
    private CredentialsProvider credentialsProvider(HttpHost target) {
        BasicCredentialsProvider credsProvider = new BasicCredentialsProvider();
        if (proxyScope != null) {
            credsProvider.setCredentials(proxyScope, new UsernamePasswordCredentials(proxyUsername, proxyPassword.toCharArray()));
        }
        if (target == null) {
            return credsProvider;
        }
        if (ntlmUsername != null) {
            credsProvider.setCredentials(new AuthScope(target, null, StandardAuthScheme.NTLM), new NTCredentials(
                    ntlmUsername, ntlmPassword != null ? ntlmPassword.toCharArray() : null, ntlmWorkstation, ntlmDomain));
        }
        if (digestUsername != null) {
            credsProvider.setCredentials(new AuthScope(target, null, StandardAuthScheme.DIGEST), new UsernamePasswordCredentials(
                    digestUsername, digestPassword != null ? digestPassword.toCharArray() : new char[0]));
        }
        if (proxyScope != null) {
            return credsProvider;
        }
        return (scope, context) -> {
            Credentials found = credsProvider.getCredentials(scope, context);
            return found != null ? found : SYSTEM_CREDENTIALS.getCredentials(scope, context);
        };
    }

    private static final CredentialsProvider SYSTEM_AUTHENTICATOR = new SystemDefaultCredentialsProvider();

    /**
     * The default Authenticator, then the {@code http(s).proxyUser} and {@code http(s).proxyPassword}
     * system properties, which httpclient5 itself no longer reads as of 5.7.
     */
    private static final CredentialsProvider SYSTEM_CREDENTIALS = (scope, context) -> {
        Credentials found = SYSTEM_AUTHENTICATOR.getCredentials(scope, context);
        if (found == null) {
            found = proxyPropertyCredentials("http", scope);
        }
        return found != null ? found : proxyPropertyCredentials("https", scope);
    };

    private static Credentials proxyPropertyCredentials(String protocol, AuthScope scope) {
        String host = System.getProperty(protocol + ".proxyHost");
        String port = System.getProperty(protocol + ".proxyPort");
        String user = System.getProperty(protocol + ".proxyUser");
        if (scope.getChallengeType() != ChallengeType.PROXY || host == null || port == null || user == null) {
            return null;
        }
        try {
            if (scope.match(proxyScope(host, Integer.parseInt(port))) < 0) {
                return null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return new UsernamePasswordCredentials(user, System.getProperty(protocol + ".proxyPassword", "").toCharArray());
    }

    /** Only a proxy's own challenge: the same host and port requested directly, as an origin, is not given the account. */
    private static AuthScope proxyScope(String host, int port) {
        return new AuthScope(null, host, port, null, null, ChallengeType.PROXY);
    }

    /**
     * Match a host against a non-proxy pattern that may contain a leading or trailing wildcard.
     * Supports: "*.example.com", "192.168.*", "localhost" (exact match).
     */
    static boolean matchNonProxyHost(String pattern, String host) {
        if (pattern == null || host == null) {
            return false;
        }
        if (pattern.startsWith("*")) {
            return host.endsWith(pattern.substring(1));
        }
        if (pattern.endsWith("*")) {
            return host.startsWith(pattern.substring(0, pattern.length() - 1));
        }
        return host.equalsIgnoreCase(pattern);
    }

    @Override
    public HttpResponse invoke(HttpRequest request) {
        if (cancelled) {
            throw new RuntimeException("http request refused: the run was cancelled");
        }
        this.request = request;
        try {
            // an HttpUriRequestBase, not ClassicRequestBuilder's BasicClassicHttpRequest: only it can be aborted in flight
            String urlAndPath = request.getUrlAndPath();
            SentUrl sent = SentUrl.of(urlAndPath);
            URI uri = sent.uri();
            String rawTarget = sent.target();
            HttpUriRequestBase requestBuilder = new HttpUriRequestBase(request.getMethod(), uri);
            if (rawTarget != null) {
                requestBuilder.setPath(rawTarget);
            }
            if (request.getBody() != null) {
                EntityBuilder entityBuilder = EntityBuilder.create().setBinary(request.getBody());
                // Apply charset to content type
                String contentTypeHeader = request.getHeader(HttpUtils.Header.CONTENT_TYPE.key);
                if (contentTypeHeader != null) {
                    try {
                        ContentType parsed = ContentType.parse(contentTypeHeader);
                        // Use configured charset if not already specified in content-type
                        if (parsed.getCharset() == null) {
                            entityBuilder.setContentType(ContentType.create(parsed.getMimeType(), charset));
                        } else {
                            entityBuilder.setContentType(parsed);
                        }
                    } catch (Exception e) {
                        LOGGER.debug("could not parse content-type: {}", contentTypeHeader);
                    }
                }
                List<String> transferEncoding = request.getHeaderValues(HttpUtils.Header.TRANSFER_ENCODING.key);
                if (transferEncoding != null) {
                    for (String te : transferEncoding) {
                        if (te == null) {
                            continue;
                        }
                        if (te.contains("chunked")) { // can be comma delimited as per spec
                            entityBuilder.chunked();
                        }
                        if (te.contains("gzip")) {
                            entityBuilder.setContentEncoding("gzip");
                        }
                    }
                    request.removeHeader(HttpUtils.Header.TRANSFER_ENCODING.key);
                }
                HttpEntity entity = entityBuilder.build();
                // a body sent with no Content-Type header carries none, not the builder's application/octet-stream
                requestBuilder.setEntity(contentTypeHeader != null ? entity : new HttpEntityWrapper(entity) {
                    @Override
                    public String getContentType() {
                        return null;
                    }
                });
            }
            if (request.getHeaders() != null) {
                boolean hostFromUri = request.isHostFromUri();
                request.getHeaders().forEach((k, vals) -> {
                    if (!hostFromUri || !HttpHeaders.HOST.equalsIgnoreCase(k)) {
                        vals.forEach(v -> requestBuilder.addHeader(k, v));
                    }
                });
            }
            // A rebuild after release has no owner to hand it back to, so this request owns it
            // and closes it on the way out. That costs a connection setup per post-release
            // request, which is the right trade against leaking one client per occurrence -- and
            // the path is rare by construction: it needs a hook or an escaped closure making a
            // request after its scenario ended.
            boolean orphanRebuild = httpClient == null && released;
            if (httpClient == null) {
                if (released) {
                    LOGGER.debug("http request after the client was released — this request owns "
                            + "its own client and will close it");
                }
                initHttpClient();
            }
            if (beforeAssign != null) {
                beforeAssign.run();
            }
            currentRequest = requestBuilder;
            // abort() writes the flag before reading currentRequest, so one side always sees the other
            if (aborted) {
                requestBuilder.abort();
            }
            HttpClientContext context = HttpClientContext.create();
            Recorder recorder = new Recorder(cookieJarEnabled ? cookieStore : null);
            context.setCookieStore(recorder);
            context.setAttribute(ORIGINAL_URL, request.getUrlAndPath());
            if (!request.isDefaultUserAgent() && request.getHeader(HttpHeaders.USER_AGENT) == null) {
                context.setAttribute(NO_USER_AGENT, true);
            }
            if (!request.isDefaultHost() && !request.isHostFromUri() && request.getHeader(HttpHeaders.HOST) == null) {
                context.setAttribute(NO_HOST, true);
            }
            if (ntlmUsername != null || digestUsername != null) {
                // the port resolved from the scheme, which is how the challenge's scope will name it
                HttpHost target = RoutingSupport.normalize(RoutingSupport.determineHost(currentRequest), DefaultSchemePortResolver.INSTANCE);
                context.setCredentialsProvider(credentialsProvider(target));
            }
            if (!request.isFollowRedirects()) {
                context.setRequestConfig(RequestConfig.copy(requestConfig).setRedirectsEnabled(false).build());
            }
            HttpResponse finalResponse;
            try {
                long maxBody = maxResponseSize;
                int maxHeaders = maxHeaderSize;
                finalResponse = httpClient.execute(currentRequest, context, response -> buildResponse(response, startTime, maxBody, maxHeaders));
            } finally {
                if (orphanRebuild) {
                    closeQuietly();
                }
            }
            currentRequest = null; // clear after completion
            mergeCookies(finalResponse, recorder.added);
            finalResponse.setRequest(request);
            finalResponse.setStrictParsing(strictResponseParsing);
            finalResponse.setXmlNamespaceAware(xmlNamespaceAware);
            logger.logResponse(finalResponse);
            return finalResponse;
        } catch (MessageConstraintException e) {
            throw maxHeaderSize >= 0 ? new ResponseLimitException(headerOverflow(maxHeaderSize)) : new RuntimeException(e);
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            currentRequest = null;
            aborted = false;
            if (ownsCookieStore) {
                cookieStore.clear();
            }
        }
    }

    /** Resolves a relative Location against a request target sent as given, which {@link URI} may reject. */
    static final class RawTargetRedirectStrategy extends DefaultRedirectStrategy {

        static final RawTargetRedirectStrategy INSTANCE = new RawTargetRedirectStrategy(false);
        // httpclient5 reads a maxRedirects of 0 as its default of 50, so a limit of 0 is enforced here
        static final RawTargetRedirectStrategy NONE = new RawTargetRedirectStrategy(true);

        private final boolean refuse;

        private RawTargetRedirectStrategy(boolean refuse) {
            this.refuse = refuse;
        }

        @Override
        public boolean isRedirected(org.apache.hc.core5.http.HttpRequest request, org.apache.hc.core5.http.HttpResponse response,
                                    HttpContext context) throws org.apache.hc.core5.http.ProtocolException {
            boolean redirected = super.isRedirected(request, response, context);
            if (redirected && refuse) {
                throw new RedirectException("Maximum redirects (0) exceeded");
            }
            return redirected;
        }

        @Override
        public URI getLocationURI(org.apache.hc.core5.http.HttpRequest request, org.apache.hc.core5.http.HttpResponse response,
                                  HttpContext context) throws HttpException {
            try {
                request.getUri();
            } catch (URISyntaxException e) {
                request = new BasicHttpRequest(request.getMethod(), request.getScheme(), request.getAuthority(),
                        HttpUtils.escapeForUri(request.getPath(), false));
            }
            URI uri = super.getLocationURI(request, response, context);
            String location = response.getFirstHeader(HttpHeaders.LOCATION).getValue();
            String[] forms = whatwgLocation(location);
            if (!location.equals(forms[0])) {
                String target = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
                String escaped = targetOf(forms[0]);
                if (target.endsWith(escaped)) {
                    context.setAttribute(RAW_REDIRECT, new String[]{target,
                            target.substring(0, target.length() - escaped.length()) + targetOf(forms[1])});
                }
            }
            return uri;
        }

        @Override
        protected URI createLocationURI(String location) throws org.apache.hc.core5.http.ProtocolException {
            return super.createLocationURI(whatwgLocation(location)[0]);
        }

        private static String targetOf(String location) {
            int scheme = location.indexOf("://");
            if (scheme < 0) {
                return location;
            }
            int path = location.indexOf('/', scheme + 3);
            return path < 0 ? "" : location.substring(path);
        }

        /**
         * A Location as java.net.URI accepts it and as a WHATWG URL parser (a browser's, Node's) sends it, fragment
         * dropped: both percent-encode controls, non-ASCII bytes, a space, {@code "}, {@code <} and {@code >}, in the
         * path also {@code `}, {@code {} and {@code }}, in the query also {@code '}; the first encodes whatever else
         * java.net.URI rejects, which the second sends raw. A Location java.net.URI accepts is its own first form.
         */
        static String[] whatwgLocation(String location) {
            int hash = location.indexOf('#');
            String rest = hash < 0 ? location : location.substring(0, hash);
            try {
                new URI(location);
                return new String[]{location, location};
            } catch (URISyntaxException e) {
                // encoded below
            }
            int scheme = rest.indexOf("://");
            int start = scheme < 0 ? 0 : rest.indexOf('/', scheme + 3);
            if (start < 0) {
                return new String[]{rest, rest};
            }
            String head = rest.substring(0, start);
            StringBuilder uri = new StringBuilder(head);
            StringBuilder whatwg = new StringBuilder(head);
            byte[] bytes = rest.substring(start).getBytes(StandardCharsets.UTF_8);
            boolean query = false;
            for (int i = 0; i < bytes.length; i++) {
                int c = bytes[i] & 0xff;
                query |= c == '?';
                boolean encoded = c <= 0x20 || c >= 0x7f || c == '"' || c == '<' || c == '>'
                        || (query ? c == '\'' : c == '`' || c == '{' || c == '}');
                String escape = "%" + HEX.charAt(c >> 4) + HEX.charAt(c & 0x0F);
                boolean legal = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                        || "-_.!~*'();/?:@&=+$,".indexOf(c) != -1
                        || (c == '%' && i + 2 < bytes.length && isHex(bytes[i + 1]) && isHex(bytes[i + 2]));
                uri.append(encoded || !legal ? escape : String.valueOf((char) c));
                whatwg.append(encoded ? escape : String.valueOf((char) c));
            }
            return new String[]{uri.toString(), whatwg.toString()};
        }

        private static final String HEX = "0123456789ABCDEF";

        private static boolean isHex(byte b) {
            return (b >= '0' && b <= '9') || (b >= 'a' && b <= 'f') || (b >= 'A' && b <= 'F');
        }

    }

    /**
     * The store this exchange reads and writes, recording each cookie its responses set, redirect hops included.
     * With no store (the cookie jar disabled) it records but neither keeps nor sends.
     */
    private static final class Recorder implements CookieStore {

        final CookieStore store;
        final List<Cookie> added = new ArrayList<>();

        Recorder(CookieStore store) {
            this.store = store;
        }

        @Override
        public void addCookie(Cookie cookie) {
            added.add(cookie);
            if (store != null) {
                store.addCookie(cookie);
            }
        }

        @Override
        public List<Cookie> getCookies() {
            return store == null ? List.of() : store.getCookies();
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean clearExpired(Date date) {
            return store != null && store.clearExpired(date);
        }

        @Override
        public void clear() {
            if (store != null) {
                store.clear();
            }
        }

    }

    @Override
    public void cancel() {
        cancelled = true;
        abort();
    }

    /** Aborts the call in flight, or the next one if none has been published yet; cleared when that call ends. */
    @Override
    public void abort() {
        aborted = true;
        ClassicHttpRequest req = currentRequest;
        if (req instanceof HttpUriRequestBase) {
            ((HttpUriRequestBase) req).abort();
            LOGGER.warn("http request aborted");
        }
    }

    private long startTime;

    @Override
    public void process(org.apache.hc.core5.http.HttpRequest hr, EntityDetails entity, HttpContext context) {
        // runs after the client's RequestUserAgent has added its default
        if (context.getAttribute(NO_USER_AGENT) != null) {
            hr.removeHeaders(HttpHeaders.USER_AGENT);
        }
        if (context.getAttribute(NO_HOST) != null) {
            hr.removeHeaders(HttpHeaders.HOST);
        }
        if (context.getAttribute(RAW_REDIRECT) instanceof String[] raw && raw[0].equals(hr.getPath())) {
            hr.setPath(raw[1]);
        }
        request.setHeaders(toHeaders(hr));
        logger.logRequest(request);
        startTime = System.currentTimeMillis();
    }

    /** A response over {@code maxResponseSize} or {@code maxHeaderSize}: the request fails, its connection dropped. */
    static final class ResponseLimitException extends RuntimeException {

        ResponseLimitException(String message) {
            super(message);
        }
    }

    static HttpResponse buildResponse(org.apache.hc.core5.http.HttpResponse httpResponse, long startTime) {
        return buildResponse(httpResponse, startTime, -1, -1);
    }

    private static String headerOverflow(int max) {
        return "Header overflow: the response headers are over " + max + " bytes";
    }

    static HttpResponse buildResponse(org.apache.hc.core5.http.HttpResponse httpResponse, long startTime, long maxBody, int maxHeaders) {
        if (maxHeaders >= 0) {
            long size = ("HTTP/1.1 " + httpResponse.getCode() + " " + Objects.toString(httpResponse.getReasonPhrase(), "")).length() + 2;
            for (Header h : httpResponse.getHeaders()) {
                size += h.getName().length() + 2 + Objects.toString(h.getValue(), "").length() + 2;
            }
            if (size > maxHeaders) {
                throw new ResponseLimitException(headerOverflow(maxHeaders));
            }
        }
        int statusCode = httpResponse.getCode();
        Map<String, List<String>> headers = toHeaders(httpResponse);
        HttpResponse response = new HttpResponse();
        response.setStartTime(startTime);
        response.setStatus(statusCode);
        response.setStatusText(httpResponse.getReasonPhrase());
        response.setHeaders(headers);
        if (httpResponse instanceof ClassicHttpResponse classicHttpResponse) {
            HttpEntity entity = classicHttpResponse.getEntity();
            if (entity != null) {
                try {
                    byte[] bytes;
                    Header contentEncoding = httpResponse.getFirstHeader("Content-Encoding");
                    String encoding = contentEncoding != null ? contentEncoding.getValue() : null;
                    if ("br".equalsIgnoreCase(encoding)) {
                        try (InputStream is = entity.getContent();
                             BrotliInputStream brotliIs = new BrotliInputStream(is)) {
                            bytes = readAll(brotliIs, maxBody);
                        }
                    } else if ("gzip".equalsIgnoreCase(encoding)) {
                        try (InputStream is = entity.getContent();
                             java.util.zip.GZIPInputStream gzipIs = new java.util.zip.GZIPInputStream(is)) {
                            bytes = readAll(gzipIs, maxBody);
                        }
                    } else if ("deflate".equalsIgnoreCase(encoding)) {
                        try (InputStream is = entity.getContent();
                             java.util.zip.InflaterInputStream inflaterIs = new java.util.zip.InflaterInputStream(is)) {
                            bytes = readAll(inflaterIs, maxBody);
                        }
                    } else if (maxBody >= 0) {
                        try (InputStream is = entity.getContent()) {
                            bytes = is == null ? new byte[0] : readAll(is, maxBody);
                        }
                    } else {
                        bytes = EntityUtils.toByteArray(entity, Integer.MAX_VALUE);
                    }
                    response.setBody(bytes, null);
                    response.setContentLength(bytes.length);
                    boolean decoded = "br".equalsIgnoreCase(encoding)
                            || "gzip".equalsIgnoreCase(encoding)
                            || "deflate".equalsIgnoreCase(encoding);
                    if (decoded) {
                        // the body bytes above are decompressed, so the wire's encoding / length
                        // headers no longer describe them — anything re-serving this response
                        // (e.g. a karate.proceed() relay) would advertise gzip over plain bytes
                        response.removeHeader("Content-Encoding");
                        if (response.getHeader(HttpUtils.Header.CONTENT_LENGTH.key) != null) {
                            response.removeHeader(HttpUtils.Header.CONTENT_LENGTH.key);
                            response.setHeader(HttpUtils.Header.CONTENT_LENGTH.key, String.valueOf(bytes.length));
                        }
                    }
                } catch (ResponseLimitException e) {
                    throw e;
                } catch (Exception e) {
                    LOGGER.warn("error extracting response body: {}", e.getMessage());
                }
            }
        }
        // after the body is read, so the time includes the download
        response.setResponseTime(System.currentTimeMillis() - startTime);
        return response;
    }

    private static byte[] readAll(InputStream in, long max) throws java.io.IOException {
        if (max < 0) {
            return in.readAllBytes();
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) != -1; ) {
            if (out.size() + (long) n > max) {
                throw new ResponseLimitException("Maximum response size reached");
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /**
     * Adds to the final response's {@code Set-Cookie} the cookies this exchange's redirect hops set, so Karate's
     * cookie management sees them; a cookie already in the store from an earlier request is not among them.
     */
    private static void mergeCookies(HttpResponse response, List<Cookie> storedCookies) {
        Map<String, List<String>> headers = response.getHeaders();
        if (headers == null) {
            headers = new LinkedHashMap<>();
            response.setHeaders(headers);
        }
        String setCookieKey = HttpUtils.Header.SET_COOKIE.key;
        for (String key : headers.keySet()) {
            if (setCookieKey.equalsIgnoreCase(key)) {
                setCookieKey = key; // HTTP/2 names it lowercase
                break;
            }
        }
        List<String> responseCookies = headers.get(setCookieKey);
        if (responseCookies == null) {
            responseCookies = new ArrayList<>();
        }
        // Track cookie names already in response to avoid duplicates
        Set<String> alreadyMerged = new HashSet<>();
        for (String cookieValue : responseCookies) {
            try {
                io.netty.handler.codec.http.cookie.Cookie c = ClientCookieDecoder.LAX.decode(cookieValue);
                if (c != null) {
                    alreadyMerged.add(c.name());
                }
            } catch (Exception e) {
                LOGGER.debug("could not decode cookie: {}", cookieValue);
            }
        }
        // Add cookies from store that aren't already in response
        List<String> mergedCookies = new ArrayList<>(responseCookies);
        for (Cookie c : storedCookies) {
            String name = c.getName();
            if (!alreadyMerged.contains(name)) {
                // Convert Apache Cookie to Set-Cookie header format
                Map<String, Object> map = new LinkedHashMap<>();
                map.put(Cookies.NAME, name);
                map.put(Cookies.VALUE, c.getValue());
                if (c.getDomain() != null) {
                    map.put(Cookies.DOMAIN, c.getDomain());
                }
                if (c.getPath() != null) {
                    map.put(Cookies.PATH, c.getPath());
                }
                if (c.getExpiryInstant() != null) {
                    map.put(Cookies.MAX_AGE, Math.max(0, Duration.between(Instant.now(), c.getExpiryInstant()).getSeconds()));
                }
                map.put(Cookies.SECURE, c.isSecure());
                io.netty.handler.codec.http.cookie.Cookie nettyCookie = Cookies.fromMap(map);
                String cookieValue = ServerCookieEncoder.LAX.encode(nettyCookie);
                mergedCookies.add(cookieValue);
                alreadyMerged.add(name);
            }
        }
        if (!mergedCookies.isEmpty()) {
            headers.put(setCookieKey, mergedCookies);
        }
    }

    private static Map<String, List<String>> toHeaders(HttpMessage msg) {
        Header[] headers = msg.getHeaders();
        Map<String, List<String>> map = new LinkedHashMap<>(headers.length);
        for (Header outer : headers) {
            String name = outer.getName();
            Header[] inner = msg.getHeaders(name);
            List<String> list = new ArrayList<>(inner.length);
            for (Header h : inner) {
                list.add(h.getValue());
            }
            map.put(name, list);
        }
        return map;
    }

    private static KeyStore getKeyStore(String keyStorePath, String password, String type) {
        if (keyStorePath == null) {
            return null;
        }
        char[] passwordChars = password == null ? null : password.toCharArray();
        if (type == null) {
            type = KeyStore.getDefaultType();
        }
        try {
            KeyStore keyStore = KeyStore.getInstance(type);
            Resource resource = Resource.path(keyStorePath);
            byte[] bytes = resource.getStream().readAllBytes();
            try (InputStream is = new ByteArrayInputStream(bytes)) {
                keyStore.load(is, passwordChars);
            }
            LOGGER.debug("key store key count for {}: {}", keyStorePath, keyStore.size());
            return keyStore;
        } catch (Exception e) {
            LOGGER.error("key store init failed: {}", e.getMessage());
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("deprecation")
    static class LenientSslConnectionSocketFactory extends SSLConnectionSocketFactory {

        LenientSslConnectionSocketFactory(SSLContext sslContext, HostnameVerifier hostnameVerifier) {
            super(sslContext, hostnameVerifier);
        }

        @Override
        public Socket createLayeredSocket(Socket socket, String target, int port, HttpContext context) throws IOException {
            // pass target host through so SNI carries the real HTTPS target after a proxy CONNECT
            return super.createLayeredSocket(socket, target, port, context);
        }

    }

    @SuppressWarnings("deprecation")
    private static SSLConnectionSocketFactory socketFactory(Tls tls) {
        KeyStore trustStore = getKeyStore(tls.trustStore(), tls.trustStorePassword(), tls.trustStoreType());
        KeyStore keyStore = getKeyStore(tls.keyStore(), tls.keyStorePassword(), tls.keyStoreType());
        try {
            SSLContext sslContext;
            if (trustStore == null && keyStore == null && !tls.trustAll() && "TLS".equalsIgnoreCase(tls.algorithm())) {
                // The process default, so SSLContext.setDefault() is honoured and not only the
                // javax.net.ssl.trustStore that a fresh TrustManagerFactory would read.
                sslContext = SSLContext.getDefault();
            } else {
                SSLContextBuilder builder = SSLContexts.custom().setProtocol(tls.algorithm());
                if (trustStore == null && tls.trustAll()) {
                    builder = builder.loadTrustMaterial(new TrustAllStrategy());
                } else if (tls.trustAll()) {
                    builder = builder.loadTrustMaterial(trustStore, new TrustSelfSignedStrategy());
                } else {
                    builder = builder.loadTrustMaterial(trustStore, null); // will use system / java default
                }
                if (keyStore != null) {
                    char[] keyPassword = tls.keyStorePassword() == null ? null : tls.keyStorePassword().toCharArray();
                    builder = builder.loadKeyMaterial(keyStore, keyPassword);
                }
                sslContext = builder.build();
            }
            HostnameVerifier hostnameVerifier = tls.trustAll() ? new NoopHostnameVerifier() : new DefaultHostnameVerifier();
            return keyStore != null
                    ? new SSLConnectionSocketFactory(sslContext, hostnameVerifier)
                    : new LenientSslConnectionSocketFactory(sslContext, hostnameVerifier);
        } catch (Exception e) {
            LOGGER.error("ssl context init failed: {}", e.getMessage());
            throw new RuntimeException(e);
        }
    }

    /** The socket factory of a private manager when ssl is not configured: it trusts any certificate. */
    @SuppressWarnings("deprecation")
    SSLConnectionSocketFactory trustAllSocketFactory() {
        try {
            SSLContext sslContext = SSLContextBuilder.create().loadTrustMaterial(null, (chain, authType) -> true).build();
            return new LenientSslConnectionSocketFactory(sslContext, new NoopHostnameVerifier());
        } catch (Exception e) {
            LOGGER.error("ssl context init failed: {}", e.getMessage());
            throw new RuntimeException(e);
        }
    }

    /**
     * The connection manager this client should use, or null to build a private one per instance
     * — which is the default and what every functional test wants.
     *
     * <p>Override to share one across scenarios. See {@code karate-profiling}'s
     * {@code PooledHttpClientFactory} for the shape: one manager per run, one subclass instance
     * per scenario. Do not return a manager from a factory that hands the same
     * {@code ApacheHttpClient} instance to concurrent scenarios — that is unsafe for reasons
     * unrelated to pooling, see {@link HttpClientFactory#release}.
     */
    protected org.apache.hc.client5.http.io.HttpClientConnectionManager sharedConnectionManager() {
        return null;
    }

    @Override
    public void close() throws IOException {
        // Remember that the owner has handed this instance back. Not to forbid later use -- an
        // afterFeature hook, or a closure returned from a called feature, legitimately outlives
        // the scenario that released the client -- but so that a client rebuilt after this point
        // does not become an orphan. See invoke().
        released = true;
        closeQuietly();
    }

    /**
     * Set by {@link #close()}. From then on the owning scenario is gone, so nobody will call
     * {@code release()} again and any client built after this point would be abandoned: its
     * connection manager and pooled sockets released whenever the collector got to them, which is
     * the exact leak the release contract was added to remove.
     */
    private volatile boolean released;

    /**
     * Close the current client, if any, and forget it.
     *
     * <p>Note what {@code invoke()} does afterwards: it sees a null client and lazily builds a new
     * one. That is deliberate — {@code apply()} relies on it to rebuild after a configuration
     * change — and it also means an instance stays usable after {@link #close()}, which a hook or
     * an escaped closure relies on. {@code invoke()} handles the difference: a rebuild that
     * happens after release is owned by that one request and closed when it finishes, so it
     * cannot become an orphan. See the contract note on {@code HttpClientFactory.release}.
     */
    private void closeQuietly() {
        if (httpClient != null) {
            try {
                httpClient.close();
                LOGGER.debug("http client closed");
            } catch (Exception e) {
                LOGGER.warn("error closing http client: {}", e.getMessage());
            } finally {
                httpClient = null;
            }
        }
    }

}
