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

import io.karatelabs.common.ThreadUtils;
import io.karatelabs.core.ScenarioRuntime;
import io.karatelabs.core.SslUtils;
import io.karatelabs.test.LogSilencer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Authenticator;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Proxy / SSL end-to-end tests for {@link ApacheHttpClient}.
 *
 * Each test owns an in-process {@link FakeProxy} via try-with-resources, so the bound
 * loopback ServerSocket and its worker threads are guaranteed to be released. Worker
 * threads are daemons (no JVM-shutdown blocking), every accepted socket has a read
 * timeout, and every response stream is closed in a finally block. Even if a test
 * throws or the JVM is yanked, no listener leaks past the test method.
 *
 * Regression coverage:
 *   - HTTPS-through-proxy must send the target host as SNI, not "" / proxy host.
 */
class ApacheHttpClientProxySslE2eTest {

    /**
     * After a successful proxy CONNECT, the TLS ClientHello must carry the
     * actual HTTPS target host as the SNI server_name. Before the fix,
     * {@code LenientSslConnectionSocketFactory.createLayeredSocket} forced an empty SNI,
     * which broke handshakes against any SNI-routed backend (CDN, k8s ingress, etc.).
     *
     * We don't need a working TLS server: we accept CONNECT, parse the next bytes
     * as a TLS ClientHello, extract SNI, then drop the socket. The client-side
     * handshake will (intentionally) fail — the assertion is on the captured SNI.
     */
    @Test
    void testHttpsThroughProxyUsesTargetSni() throws Exception {
        try (FakeProxy proxy = new FakeProxy()) {
            String target = "example.test";
            int proxyPort = proxy.port();
            ScenarioRuntime sr = LogSilencer.silenced("karate.http", () ->
                    runFeature(new ApacheHttpClient(), """
                Feature: HTTPS through proxy uses target SNI

                Scenario: ClientHello server_name is the target host, not the proxy host
                * configure ssl = true
                * configure proxy = 'http://127.0.0.1:%d'
                * url 'https://%s'
                * path '/anything'
                * method get
                """.formatted(proxyPort, target)));
            // request will fail (we kill the TLS handshake) — that's expected
            assertFailed(sr);
            assertTrue(proxy.awaitConnect(5, TimeUnit.SECONDS), "proxy never saw CONNECT");
            assertTrue(proxy.awaitSni(5, TimeUnit.SECONDS), "proxy never captured a ClientHello");
            assertEquals(List.of(target + ":443"), proxy.connectTargets);
            assertEquals(List.of(target), proxy.sniHosts,
                    "SNI must be the HTTPS target host, not the proxy host");
        }
    }

    /**
     * Plain HTTP through an HTTP proxy: Apache sends the request in absolute-URI form
     * (request-line target is the full {@code http://host/path}), the proxy replies
     * directly, the scenario passes. Verifies the non-CONNECT proxy path end-to-end.
     */
    @Test
    void testPlainHttpThroughProxy() throws Exception {
        try (FakeProxy proxy = new FakeProxy()) {
            int proxyPort = proxy.port();
            ScenarioRuntime sr = runFeature(new ApacheHttpClient(), """
                Feature: Plain HTTP through proxy

                Scenario: request line carries absolute URI, proxy forwards
                * configure proxy = 'http://127.0.0.1:%d'
                * url 'http://example.test'
                * path '/hello'
                * method get
                * status 200
                * match response == { ok: true }
                """.formatted(proxyPort));
            assertPassed(sr);
            assertEquals(1, proxy.requestLines.size(), "proxy should see exactly one request");
            String requestLine = proxy.requestLines.get(0);
            assertTrue(requestLine.startsWith("GET http://example.test/hello "),
                    "expected absolute-URI request-line, got: " + requestLine);
        }
    }

    /**
     * Proxy basic-auth challenge/response: configured credentials must be replayed after
     * a 407. Apache HttpClient handles this through the {@code BasicCredentialsProvider}
     * we install at {@code ApacheHttpClient.java:267-274}.
     */
    @Test
    void testProxyBasicAuthReplayedOn407() throws Exception {
        try (FakeProxy proxy = new FakeProxy()) {
            proxy.requireProxyAuth = true;
            int proxyPort = proxy.port();
            ScenarioRuntime sr = runFeature(new ApacheHttpClient(), """
                Feature: Proxy basic auth replayed on 407

                Scenario: Proxy-Authorization sent after 407 challenge
                * configure proxy = { uri: 'http://127.0.0.1:%d', username: 'alice', password: 's3cret' }
                * url 'http://example.test'
                * path '/hello'
                * method get
                * status 200
                * match response == { ok: true }
                """.formatted(proxyPort));
            assertPassed(sr);
            // base64('alice:s3cret')
            String expected = "Basic YWxpY2U6czNjcmV0";
            assertTrue(proxy.proxyAuthHeaders.contains(expected),
                    "expected Proxy-Authorization '" + expected + "' but got: " + proxy.proxyAuthHeaders);
        }
    }

    @Test
    void testLocalAddressKeepsTheExplicitProxy() throws Exception {
        try (FakeProxy proxy = new FakeProxy()) {
            assertPassed(runFeature(new ApacheHttpClient(), """
                Feature: localAddress with a proxy

                Scenario: bound locally, still through the proxy
                * configure proxy = 'http://127.0.0.1:%d'
                * configure localAddress = '127.0.0.1'
                * url 'http://example.test'
                * path '/hello'
                * method get
                * status 200
                """.formatted(proxy.port())));
            assertEquals(List.of("GET http://example.test/hello HTTP/1.1"), proxy.requestLines);
        }
    }

    @Test
    void testLocalAddressKeepsTheBypassListProxy() throws Exception {
        try (FakeProxy proxy = new FakeProxy()) {
            assertPassed(runFeature(new ApacheHttpClient(), """
                Feature: localAddress with a proxy and a bypass list

                Scenario: bound locally, a host not bypassed still through the proxy
                * configure proxy = { uri: 'http://127.0.0.1:%d', nonProxyHosts: ['other.test'] }
                * configure localAddress = '127.0.0.1'
                * url 'http://example.test'
                * path '/hello'
                * method get
                * status 200
                """.formatted(proxy.port())));
            assertEquals(List.of("GET http://example.test/hello HTTP/1.1"), proxy.requestLines);
        }
    }

    @Test
    void testBypassListKeepsTheTlsConnectionToAnHttpsProxy() throws Exception {
        for (String localAddress : List.of("null", "'127.0.0.1'")) {
            try (FakeProxy proxy = new FakeProxy(SslUtils.generateSelfSigned()); FakeProxy origin = new FakeProxy()) {
                assertPassed(runFeature(new ApacheHttpClient(), """
                    Feature: https proxy with a bypass list

                    Scenario: a host not bypassed goes through the proxy over TLS, a bypassed one goes direct
                    * configure proxy = { uri: 'https://127.0.0.1:%d', nonProxyHosts: ['127.0.0.1'] }
                    * configure localAddress = %s
                    * url 'http://example.test'
                    * path '/hello'
                    * method get
                    * status 200
                    * url 'http://127.0.0.1:%d'
                    * path '/direct'
                    * method get
                    * status 200
                    """.formatted(proxy.port(), localAddress, origin.port())));
                assertEquals(List.of("GET http://example.test/hello HTTP/1.1"), proxy.requestLines, "localAddress: " + localAddress);
                assertEquals(List.of("GET /direct HTTP/1.1"), origin.requestLines, "localAddress: " + localAddress);
            }
        }
    }

    @Test
    void testBypassListTunnelsAnHttpsTargetThroughAnHttpsProxy() throws Exception {
        try (FakeProxy proxy = new FakeProxy(SslUtils.generateSelfSigned())) {
            // the proxy drops the tunnel after the target's ClientHello, so the request fails
            assertFailed(LogSilencer.silenced("karate.http", () -> runFeature(new ApacheHttpClient(), """
                Feature: https target through an https proxy with a bypass list

                Scenario: CONNECT is sent over TLS, and the tunnel starts the target's handshake
                * configure proxy = { uri: 'https://127.0.0.1:%d', nonProxyHosts: ['other.test'] }
                * url 'https://example.test'
                * method get
                """.formatted(proxy.port()))));
            assertTrue(proxy.awaitSni(5, TimeUnit.SECONDS), "proxy never captured a ClientHello");
            assertEquals(List.of("example.test:443"), proxy.connectTargets);
            assertEquals(List.of("example.test"), proxy.sniHosts);
        }
    }

    private static final String TARGET_SSL = "{ trustAll: false, trustStore: 'classpath:ssl/test-ca-truststore.p12', trustStorePassword: 'karate-test',"
            + " keyStore: 'classpath:ssl/test-ca-server.p12', keyStorePassword: 'karate-test' }";
    private static final String PROXY_TRUST = "trustAll: false, trustStore: 'classpath:ssl/test-proxy.p12', trustStorePassword: 'karate-test'";
    private static final String PROXY_KEY = "keyStore: 'classpath:ssl/test-proxy.p12', keyStorePassword: 'karate-test'";
    private static final String TARGET_IDENTITY = "CN=localhost";
    private static final String PROXY_IDENTITY = "CN=test-proxy";

    /** A server with that identity, which asks for a client certificate of either test issuer and accepts any or none. */
    private static FakeProxy tlsServer(String keyStore) throws Exception {
        return new FakeProxy(tlsContext(keyStore));
    }

    private static SSLContext tlsContext(String keyStore) throws Exception {
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore(keyStore), TEST_PASSWORD);
        X509Certificate[] issuers = {issuer("test-ca-truststore.p12"), issuer("test-proxy.p12")};
        X509TrustManager trust = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return issuers; // a client sends a certificate only if it names its issuer
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), new TrustManager[]{trust}, null);
        return context;
    }

    private static X509Certificate issuer(String keyStore) throws Exception {
        KeyStore ks = keyStore(keyStore);
        return (X509Certificate) ks.getCertificate(ks.aliases().nextElement());
    }

    private static final char[] TEST_PASSWORD = "karate-test".toCharArray();

    private static KeyStore keyStore(String name) throws Exception {
        try (InputStream is = ApacheHttpClientProxySslE2eTest.class.getResourceAsStream("/ssl/" + name)) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(is, TEST_PASSWORD);
            return ks;
        }
    }

    private static ScenarioRuntime getThrough(FakeProxy proxy, FakeProxy target, String proxyConfig) {
        proxy.tunnelTo = target.port();
        return runFeature(new ApacheHttpClient(), """
            Feature: https target through an https proxy

            Scenario: one request
            * configure ssl = %s
            * configure proxy = { uri: 'https://127.0.0.1:%d', %s }
            * url 'https://127.0.0.1:%d'
            * path '/hello'
            * method get
            * status 200
            """.formatted(TARGET_SSL, proxy.port(), proxyConfig, target.port()));
    }

    @Test
    void testAProxyWithItsOwnSslSharesNothingWithTheTarget() throws Exception {
        // the client certificate each peer gets, by the proxy's config
        Map<String, List<List<String>>> cases = Map.of(
                "ssl: { " + PROXY_TRUST + " }", List.of(List.of("none"), List.of(TARGET_IDENTITY)),
                "ssl: { " + PROXY_TRUST + ", " + PROXY_KEY + " }", List.of(List.of(PROXY_IDENTITY), List.of(TARGET_IDENTITY)),
                "nonProxyHosts: ['other.test'], ssl: { " + PROXY_TRUST + " }", List.of(List.of("none"), List.of(TARGET_IDENTITY)),
                "ssl: true", List.of(List.of("none"), List.of(TARGET_IDENTITY)));
        for (String config : cases.keySet()) {
            try (FakeProxy proxy = tlsServer("test-proxy.p12"); FakeProxy target = tlsServer("test-ca-server.p12")) {
                assertPassed(getThrough(proxy, target, config));
                assertEquals(List.of("127.0.0.1:" + target.port()), proxy.connectTargets, config);
                assertEquals(List.of("GET /hello HTTP/1.1"), target.requestLines, config);
                assertEquals(cases.get(config), List.of(proxy.clientIdentities, target.clientIdentities), config);
            }
        }
    }

    @Test
    void testATargetIsNotTrustedByTheProxysTrustStoreNorAProxyByTheTargets() throws Exception {
        String config = "ssl: { " + PROXY_TRUST + " }";
        // the proxy tunnels to a target that has a certificate only the proxy's trust store accepts
        try (FakeProxy proxy = tlsServer("test-proxy.p12"); FakeProxy forged = tlsServer("test-proxy.p12")) {
            assertFailedWith(LogSilencer.silenced("karate.http", () -> getThrough(proxy, forged, config)), "PKIX path building failed");
            assertEquals(1, proxy.connectTargets.size());
            assertEquals(List.of(), forged.requestLines);
        }
        // the proxy has a certificate only the target's trust store accepts
        try (FakeProxy proxy = tlsServer("test-ca-server.p12"); FakeProxy target = tlsServer("test-ca-server.p12")) {
            assertFailedWith(LogSilencer.silenced("karate.http", () -> getThrough(proxy, target, config)), "PKIX path building failed");
            assertEquals(List.of(), proxy.connectTargets);
        }
    }

    @Test
    void testAProxyWithoutItsOwnSslUsesTheTargets() throws Exception {
        try (FakeProxy proxy = tlsServer("test-ca-server.p12"); FakeProxy target = tlsServer("test-ca-server.p12")) {
            assertPassed(getThrough(proxy, target, "nonProxyHosts: []"));
            assertPassed(getThrough(proxy, target, "ssl: null"));
            assertEquals(List.of(TARGET_IDENTITY, TARGET_IDENTITY), proxy.clientIdentities);
            assertEquals(List.of(TARGET_IDENTITY, TARGET_IDENTITY), target.clientIdentities);
        }
    }

    @Test
    void testTheProxysSslIsUsedForAPlainTargetAndNotForABypassedOne() throws Exception {
        try (FakeProxy proxy = tlsServer("test-proxy.p12"); FakeProxy direct = tlsServer("test-ca-server.p12")) {
            // redirected, so that both routes are taken with one context
            proxy.redirectProxiedTo = "https://127.0.0.1:" + direct.port() + "/direct";
            assertPassed(runFeature(new ApacheHttpClient(), """
                Feature: an https proxy with its own ssl and a bypass list

                Scenario: a plain target through the proxy, redirected to a bypassed https one
                * configure ssl = %s
                * configure proxy = { uri: 'https://127.0.0.1:%d', nonProxyHosts: ['127.0.0.1'], ssl: { %s, %s } }
                * url 'http://example.test'
                * path '/hello'
                * method get
                * status 200
                """.formatted(TARGET_SSL, proxy.port(), PROXY_TRUST, PROXY_KEY)));
            assertEquals(List.of("GET http://example.test/hello HTTP/1.1"), proxy.requestLines);
            assertEquals(List.of(PROXY_IDENTITY), proxy.clientIdentities);
            assertEquals(List.of("GET /direct HTTP/1.1"), direct.requestLines);
            assertEquals(List.of(TARGET_IDENTITY), direct.clientIdentities);
        }
    }

    /** Without a tunnel the peer is the proxy, also when it switches a plain request to TLS once more. */
    @Test
    void testAProxyThatUpgradesAPlainRequestToTlsGetsNothingOfTheTargets() throws Exception {
        try (FakeProxy proxy = tlsServer("test-ca-server.p12")) {
            proxy.upgradeWith = tlsContext("test-ca-server.p12");
            LogSilencer.silenced("karate.http", () -> runFeature(new ApacheHttpClient(), """
                Feature: an https proxy answers 101 to a plain request

                Scenario: whatever comes of it, the target's certificate is not sent
                * configure ssl = %s
                * configure proxy = { uri: 'https://127.0.0.1:%d', ssl: true }
                * url 'http://example.test'
                * method get
                """.formatted(TARGET_SSL, proxy.port())));
            assertTrue(proxy.upgraded.await(5, TimeUnit.SECONDS), "the client did not start a second handshake");
            assertEquals(List.of("none", "none"), proxy.clientIdentities);
        }
    }

    @Test
    void testAnHttpProxyIgnoresItsSsl() throws Exception {
        try (FakeProxy proxy = new FakeProxy(); FakeProxy target = tlsServer("test-ca-server.p12")) {
            proxy.tunnelTo = target.port();
            assertPassed(runFeature(new ApacheHttpClient(), """
                Feature: https target through an http proxy that has an ssl block

                Scenario: the tunnelled handshake is the target's
                * configure ssl = %s
                * configure proxy = { uri: 'http://127.0.0.1:%d', ssl: { %s } }
                * url 'https://127.0.0.1:%d'
                * method get
                * status 200
                """.formatted(TARGET_SSL, proxy.port(), PROXY_TRUST, target.port())));
            assertEquals(List.of(TARGET_IDENTITY), target.clientIdentities);
        }
    }

    @Test
    void testLocalAddressKeepsTheSystemProxy() throws Exception {
        try (FakeProxy proxy = new FakeProxy(); SystemProxy ignored = new SystemProxy(proxy, null)) {
            assertPassed(runFeature(new ApacheHttpClient(), """
                Feature: localAddress with the system proxy

                Scenario: bound locally, still through the default ProxySelector's proxy
                * configure localAddress = '127.0.0.1'
                * url 'http://example.test'
                * path '/hello'
                * method get
                * status 200
                """));
            assertEquals(List.of("GET http://example.test/hello HTTP/1.1"), proxy.requestLines);
        }
    }

    @Test
    void testTargetNtlmStillAnswersTheProxysBasic() throws Exception {
        try (FakeProxy proxy = new FakeProxy()) {
            proxy.requireProxyAuth = true;
            assertPassed(runFeature(new ApacheHttpClient(), """
                Feature: target NTLM behind a Basic proxy

                Scenario: the proxy's Basic challenge is answered with the proxy account
                * configure proxy = { uri: 'http://127.0.0.1:%d', username: 'alice', password: 's3cret' }
                * configure auth = { type: 'ntlm', username: 'bob', password: 'secret2', domain: 'corp' }
                * url 'http://example.test'
                * path '/hello'
                * method get
                * status 200
                """.formatted(proxy.port())));
            assertEquals(List.of("Basic YWxpY2U6czNjcmV0"), proxy.proxyAuthHeaders);
        }
    }

    @Test
    void testTargetNtlmOrDigestStillAsksTheAuthenticatorForTheProxy() throws Exception {
        for (String auth : List.of("{ type: 'ntlm', username: 'bob', password: 'secret2' }", "{ type: 'digest', username: 'bob', password: 'secret2' }")) {
            try (FakeProxy proxy = new FakeProxy(); SystemProxy ignored = new SystemProxy(proxy, new PasswordAuthentication("alice", "s3cret".toCharArray()))) {
                proxy.requireProxyAuth = true;
                assertPassed(runFeature(new ApacheHttpClient(), """
                    Feature: target auth behind the system proxy

                    Scenario: the proxy's Basic challenge is answered by the default Authenticator
                    * configure auth = %s
                    * url 'http://example.test'
                    * path '/hello'
                    * method get
                    * status 200
                    """.formatted(auth)));
                assertEquals(List.of("Basic YWxpY2U6czNjcmV0"), proxy.proxyAuthHeaders, auth);
            }
        }
    }

    @Test
    void testProxySystemPropertiesAnswerTheProxysBasic() throws Exception {
        for (String auth : List.of("null", "{ type: 'ntlm', username: 'bob', password: 'secret2' }")) {
            try (FakeProxy proxy = new FakeProxy(); SystemProperties ignored = proxyAccount(proxy)) {
                proxy.requireProxyAuth = true;
                assertPassed(runFeature(new ApacheHttpClient(), """
                    Feature: proxy and its account from system properties

                    Scenario: the proxy's Basic challenge is answered with http.proxyUser and http.proxyPassword
                    * configure auth = %s
                    * url 'http://example.test'
                    * path '/hello'
                    * method get
                    * status 200
                    """.formatted(auth)));
                assertEquals(List.of("Basic YWxpY2U6czNjcmV0"), proxy.proxyAuthHeaders, auth);
            }
        }
    }

    @Test
    void testTheProxyAccountIsNotSentToTheSameHostAsAnOrigin() throws Exception {
        for (boolean configured : new boolean[]{true, false}) {
            // 127.0.0.1 is requested directly: by the bypass list, or as the JVM's default selector does
            try (FakeProxy proxy = new FakeProxy(); SystemProperties ignored = configured ? new SystemProperties(Map.of()) : proxyAccount(proxy)) {
                proxy.requireTargetAuth = true;
                String uri = "http://127.0.0.1:" + proxy.port();
                String config = configured
                        ? "{ uri: '" + uri + "', username: 'alice', password: 's3cret', nonProxyHosts: ['127.0.0.1'] }" : "null";
                assertPassed(runFeature(new ApacheHttpClient(), """
                    Feature: an origin on the proxy's host and port

                    Scenario: its Basic challenge is not answered with the proxy account
                    * configure proxy = %s
                    * url '%s'
                    * path '/hello'
                    * method get
                    * status 401
                    """.formatted(config, uri)));
                assertEquals(List.of("GET /hello HTTP/1.1"), proxy.requestLines, "configured: " + configured);
            }
        }
    }

    @Test
    void testARedirectToTheProxysHostAsABypassedOriginCarriesNoProxyAccount() throws Exception {
        for (String challenge : List.of("Basic realm=\"karate\"", "Digest realm=\"karate\", qop=\"auth\", nonce=\"abc\", algorithm=MD5")) {
            for (int i = 0; i < 4; i++) {
                String localAddress = i % 2 == 0 ? "null" : "'127.0.0.1'";
                boolean configured = i < 2; // else the proxy and its account are the system properties
                try (FakeProxy proxy = new FakeProxy(); SystemProperties ignored = configured ? new SystemProperties(Map.of()) : proxyAccount(proxy)) {
                    proxy.requireProxyAuth = true;
                    proxy.proxyChallenge = challenge;
                    String uri = "http://127.0.0.1:" + proxy.port();
                    proxy.redirectProxiedTo = uri + "/direct";
                    String config = configured
                            ? "{ uri: '" + uri + "', username: 'alice', password: 's3cret', nonProxyHosts: ['127.0.0.1'] }" : "null";
                    assertPassed(runFeature(new ApacheHttpClient(), """
                        Feature: a proxied request redirected to the proxy's own host, which is bypassed

                        Scenario: the origin gets neither authentication header
                        * configure proxy = %s
                        * configure localAddress = %s
                        * url 'http://example.test'
                        * path '/hello'
                        * method get
                        * status 200
                        """.formatted(config, localAddress)));
                    String message = challenge + ", localAddress: " + localAddress + ", configured: " + configured;
                    assertEquals(1, proxy.proxyAuthHeaders.size(), message);
                    assertEquals("GET /direct HTTP/1.1", proxy.requestLines.getLast(), message);
                    assertEquals(List.of(), proxy.originAuthHeaders, message);
                }
            }
        }
    }

    @Test
    void testARedirectThroughAnotherProxyDropsTheFirstProxysAccount() throws Exception {
        try (FakeProxy first = new FakeProxy(); FakeProxy second = new FakeProxy(); SystemProperties ignored = proxyAccount(first)) {
            first.requireProxyAuth = true;
            first.redirectProxiedTo = "http://second.test/";
            second.redirectProxiedTo = "http://127.0.0.1:" + first.port() + "/direct";
            ProxySelector before = ProxySelector.getDefault();
            ProxySelector.setDefault(new ProxySelector() {
                @Override
                public List<Proxy> select(URI uri) {
                    FakeProxy proxy = switch (uri.getHost()) {
                        case "first.test" -> first;
                        case "second.test" -> second;
                        default -> null;
                    };
                    // unresolved, as the JDK's own selector gives it
                    return List.of(proxy == null ? Proxy.NO_PROXY
                            : new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", proxy.port())));
                }

                @Override
                public void connectFailed(URI uri, SocketAddress sa, IOException e) {
                }
            });
            try {
                assertPassed(runFeature(new ApacheHttpClient(), """
                    Feature: redirected through a second proxy, then to the first proxy's own host

                    Scenario: the origin gets neither authentication header
                    * url 'http://first.test'
                    * method get
                    * status 200
                    """));
            } finally {
                ProxySelector.setDefault(before);
            }
            assertEquals(1, first.proxyAuthHeaders.size());
            assertEquals(List.of("GET http://second.test/ HTTP/1.1"), second.requestLines);
            assertEquals(List.of(), second.proxyAuthHeaders);
            assertEquals("GET /direct HTTP/1.1", first.requestLines.getLast());
            assertEquals(List.of(), first.originAuthHeaders);
        }
    }

    @Test
    void testAgentAndKeepAliveSystemProperties() throws Exception {
        List<String> agents = Collections.synchronizedList(new ArrayList<>());
        List<Integer> ports = Collections.synchronizedList(new ArrayList<>());
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            ports.add(exchange.getRemoteAddress().getPort());
            exchange.sendResponseHeaders(200, 2);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("ok".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        String feature = """
            Feature: http.agent and http.keepAlive

            Scenario: two requests
            * url 'http://127.0.0.1:%d'
            * method get
            * status 200
            * url 'http://127.0.0.1:%d'
            * method get
            * status 200
            """.formatted(server.getAddress().getPort(), server.getAddress().getPort());
        try {
            assertPassed(runFeature(new ApacheHttpClient(), feature));
            assertEquals(ports.get(0), ports.get(1), "the connection is reused by default");
            assertTrue(agents.get(0).startsWith("Apache-HttpClient"), agents.get(0));
            try (SystemProperties ignored = new SystemProperties(Map.of("http.agent", "karate-ci", "http.keepAlive", "false"))) {
                assertPassed(runFeature(new ApacheHttpClient(), feature));
            }
            assertNotEquals(ports.get(2), ports.get(3), "http.keepAlive=false opens a connection per request");
            assertEquals(List.of("karate-ci", "karate-ci"), agents.subList(2, 4));
        } finally {
            server.stop(0);
        }
    }

    private static SystemProperties proxyAccount(FakeProxy proxy) {
        return new SystemProperties(Map.of("http.proxyHost", "127.0.0.1", "http.proxyPort", proxy.port() + "",
                "http.proxyUser", "alice", "http.proxyPassword", "s3cret"));
    }

    /** Sets system properties; the previous values are restored on close. */
    static final class SystemProperties implements AutoCloseable {

        final Map<String, String> before = new LinkedHashMap<>();

        SystemProperties(Map<String, String> properties) {
            properties.forEach((k, v) -> before.put(k, System.setProperty(k, v)));
        }

        @Override
        public void close() {
            before.forEach((k, v) -> {
                if (v == null) {
                    System.clearProperty(k);
                } else {
                    System.setProperty(k, v);
                }
            });
        }
    }

    /** The default ProxySelector answering {@code proxy}, and a default Authenticator answering only PROXY requests; restored on close. */
    static final class SystemProxy implements AutoCloseable {

        final ProxySelector selector = ProxySelector.getDefault();

        SystemProxy(FakeProxy proxy, PasswordAuthentication account) {
            ProxySelector.setDefault(new ProxySelector() {
                @Override
                public List<Proxy> select(URI uri) {
                    return List.of(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", proxy.port())));
                }

                @Override
                public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                }
            });
            Authenticator.setDefault(account == null ? null : new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    return getRequestorType() == RequestorType.PROXY ? account : null;
                }
            });
        }

        @Override
        public void close() {
            ProxySelector.setDefault(selector);
            Authenticator.setDefault(null);
        }
    }

    // ===== FakeProxy ============================================================

    /**
     * Minimal in-process HTTP/HTTPS-CONNECT proxy for tests.
     *
     * Lifecycle follows the same daemon-thread + explicit-close pattern used by
     * {@code HttpServer} and {@code WsClient}: every test owns its instance via
     * try-with-resources, {@link #close()} releases the {@link ServerSocket} and
     * interrupts workers, and all threads are daemons so JVM exit is never blocked.
     */
    static final class FakeProxy implements AutoCloseable {

        final ServerSocket server;
        final ExecutorService pool;

        final List<String> connectTargets = Collections.synchronizedList(new ArrayList<>());
        final List<String> sniHosts = Collections.synchronizedList(new ArrayList<>());
        final List<String> requestLines = Collections.synchronizedList(new ArrayList<>());
        final List<String> proxyAuthHeaders = Collections.synchronizedList(new ArrayList<>());

        private final CountDownLatch connectSeen = new CountDownLatch(1);
        private final CountDownLatch sniSeen = new CountDownLatch(1);

        /** Of each TLS client, the name in its certificate, or "none". */
        final List<String> clientIdentities = Collections.synchronizedList(new ArrayList<>());
        /** The loopback port every CONNECT is tunnelled to; 0 drops the tunnel after the ClientHello. */
        volatile int tunnelTo;
        /** Answers a plain request with 101 and starts another handshake over the connection. */
        volatile SSLContext upgradeWith;
        final CountDownLatch upgraded = new CountDownLatch(1);
        volatile boolean requireProxyAuth;
        volatile String proxyChallenge = "Basic realm=\"karate\"";
        volatile String redirectProxiedTo;
        final List<String> originAuthHeaders = Collections.synchronizedList(new ArrayList<>());
        volatile boolean requireTargetAuth;
        volatile String plainResponseBody = "{\"ok\":true}";

        FakeProxy() throws IOException {
            this(null);
        }

        /** Speaks TLS to its clients when given a context, as an https proxy does. */
        FakeProxy(SSLContext tls) throws IOException {
            this.server = tls == null ? new ServerSocket() : tls.getServerSocketFactory().createServerSocket();
            if (server instanceof SSLServerSocket sslServer) {
                sslServer.setWantClientAuth(true);
            }
            this.server.setReuseAddress(true);
            this.server.bind(new InetSocketAddress("127.0.0.1", 0));
            this.pool = Executors.newCachedThreadPool(ThreadUtils.daemonFactory("fake-proxy-" + server.getLocalPort() + "-"));
            pool.submit(this::acceptLoop);
        }

        int port() {
            return server.getLocalPort();
        }

        boolean awaitConnect(long timeout, TimeUnit unit) throws InterruptedException {
            return connectSeen.await(timeout, unit);
        }

        boolean awaitSni(long timeout, TimeUnit unit) throws InterruptedException {
            return sniSeen.await(timeout, unit);
        }

        @Override
        public void close() {
            try {
                server.close();
            } catch (IOException ignored) {
            }
            pool.shutdownNow();
        }

        private void acceptLoop() {
            while (!server.isClosed()) {
                final Socket client;
                try {
                    client = server.accept();
                } catch (IOException e) {
                    return; // socket closed
                }
                pool.submit(() -> handle(client));
            }
        }

        private void handle(Socket client) {
            try (client) {
                client.setSoTimeout(5000);
                if (client instanceof SSLSocket sslClient) {
                    recordIdentity(sslClient);
                }
                InputStream in = client.getInputStream();
                OutputStream out = client.getOutputStream();
                String requestLine = readLine(in);
                if (requestLine == null) return;
                Map<String, String> headers = readHeaders(in);
                if (requestLine.startsWith("CONNECT ")) {
                    handleConnect(requestLine, headers, in, out);
                } else if (upgradeWith != null) {
                    sendResponse(out, 101, "Switching Protocols", Map.of("Upgrade", "TLS/1.2", "Connection", "Upgrade"), null);
                    SSLSocket again = (SSLSocket) upgradeWith.getSocketFactory().createSocket(client, null, client.getPort(), false);
                    again.setUseClientMode(false);
                    again.setWantClientAuth(true);
                    recordIdentity(again);
                    upgraded.countDown();
                } else {
                    handlePlain(requestLine, headers, in, out);
                }
            } catch (IOException ignored) {
            }
        }

        private void recordIdentity(SSLSocket client) throws IOException {
            client.startHandshake();
            String identity;
            try {
                identity = client.getSession().getPeerPrincipal().getName();
            } catch (SSLPeerUnverifiedException e) {
                identity = "none";
            }
            clientIdentities.add(identity);
        }

        private void handleConnect(String requestLine, Map<String, String> headers,
                                   InputStream in, OutputStream out) throws IOException {
            // CONNECT host:port HTTP/1.1
            String[] parts = requestLine.split(" ");
            connectTargets.add(parts.length > 1 ? parts[1] : "");
            connectSeen.countDown();
            if (requireProxyAuth && !headers.containsKey("proxy-authorization")) {
                sendResponse(out, 407, "Proxy Authentication Required", Map.of(
                        "Proxy-Authenticate", proxyChallenge,
                        "Content-Length", "0",
                        "Connection", "close"), null);
                return;
            }
            if (headers.containsKey("proxy-authorization")) {
                proxyAuthHeaders.add(headers.get("proxy-authorization"));
            }
            sendResponse(out, 200, "Connection established", Map.of(), null);
            if (tunnelTo > 0) {
                try (Socket target = new Socket("127.0.0.1", tunnelTo)) {
                    OutputStream toTarget = target.getOutputStream();
                    pool.submit(() -> in.transferTo(toTarget));
                    target.getInputStream().transferTo(out);
                }
                return;
            }
            String sni = parseClientHelloSni(in);
            if (sni != null) {
                sniHosts.add(sni);
            }
            sniSeen.countDown();
            // socket closes via try-with-resources — client's handshake will fail; expected
        }

        private void handlePlain(String requestLine, Map<String, String> headers,
                                 InputStream in, OutputStream out) throws IOException {
            boolean direct = requestLine.split(" ")[1].startsWith("/");
            if (direct) {
                for (String name : List.of("authorization", "proxy-authorization")) {
                    if (headers.containsKey(name)) {
                        originAuthHeaders.add(name + ": " + headers.get(name));
                    }
                }
            }
            if (!direct && requireProxyAuth && !headers.containsKey("proxy-authorization")) {
                requestLines.add(requestLine);
                sendResponse(out, 407, "Proxy Authentication Required", Map.of(
                        "Proxy-Authenticate", proxyChallenge,
                        "Content-Length", "0",
                        "Connection", "close"), null);
                return;
            }
            if (requireTargetAuth) {
                requestLines.add(requestLine);
                sendResponse(out, 401, "Unauthorized", Map.of(
                        "WWW-Authenticate", "Basic realm=\"karate\"",
                        "Content-Length", "0",
                        "Connection", "close"), null);
                return;
            }
            // only record the authenticated request to keep assertions clean
            requestLines.add(requestLine);
            if (headers.containsKey("proxy-authorization")) {
                proxyAuthHeaders.add(headers.get("proxy-authorization"));
            }
            if (!direct && redirectProxiedTo != null) {
                sendResponse(out, 302, "Found", Map.of(
                        "Location", redirectProxiedTo,
                        "Content-Length", "0",
                        "Connection", "close"), null);
                return;
            }
            int contentLength = parseInt(headers.get("content-length"));
            if (contentLength > 0) {
                in.readNBytes(contentLength);
            }
            byte[] body = plainResponseBody.getBytes(StandardCharsets.UTF_8);
            sendResponse(out, 200, "OK", new LinkedHashMap<>(Map.of(
                    "Content-Type", "application/json",
                    "Content-Length", String.valueOf(body.length),
                    "Connection", "close")), body);
        }

        // ===== wire helpers =====================================================

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
            int prev = -1, b;
            while ((b = in.read()) != -1) {
                if (prev == '\r' && b == '\n') {
                    byte[] arr = buf.toByteArray();
                    return new String(arr, 0, arr.length - 1, StandardCharsets.ISO_8859_1);
                }
                buf.write(b);
                prev = b;
            }
            return buf.size() == 0 ? null : buf.toString(StandardCharsets.ISO_8859_1);
        }

        private static Map<String, String> readHeaders(InputStream in) throws IOException {
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(),
                            line.substring(colon + 1).trim());
                }
            }
            return headers;
        }

        private static void sendResponse(OutputStream out, int status, String reason,
                                         Map<String, String> headers, byte[] body) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
            for (Map.Entry<String, String> e : headers.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            sb.append("\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (body != null) {
                out.write(body);
            }
            out.flush();
        }

        private static int parseInt(String s) {
            if (s == null) return 0;
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException e) {
                return 0;
            }
        }

        /**
         * Parse a TLS 1.2/1.3 ClientHello record and return the SNI server_name
         * (host_name type), or null if absent / malformed. Used to verify that the
         * Apache client sends the correct SNI after a proxy CONNECT.
         */
        static String parseClientHelloSni(InputStream in) throws IOException {
            byte[] header = in.readNBytes(5);
            if (header.length != 5 || (header[0] & 0xff) != 0x16) {
                return null; // not a TLS handshake record
            }
            int recordLen = ((header[3] & 0xff) << 8) | (header[4] & 0xff);
            byte[] record = in.readNBytes(recordLen);
            if (record.length != recordLen) return null;
            ByteBuffer buf = ByteBuffer.wrap(record);
            if (!buf.hasRemaining() || (buf.get() & 0xff) != 1) return null; // client_hello
            skip(buf, 3); // handshake length
            skip(buf, 2); // legacy_version
            skip(buf, 32); // random
            int sidLen = buf.get() & 0xff;
            skip(buf, sidLen);
            int csLen = buf.getShort() & 0xffff;
            skip(buf, csLen);
            int cmLen = buf.get() & 0xff;
            skip(buf, cmLen);
            if (!buf.hasRemaining()) return null;
            int extTotal = buf.getShort() & 0xffff;
            int extEnd = buf.position() + extTotal;
            while (buf.position() < extEnd) {
                int extType = buf.getShort() & 0xffff;
                int extLen = buf.getShort() & 0xffff;
                int extStart = buf.position();
                if (extType == 0) { // server_name
                    int listLen = buf.getShort() & 0xffff;
                    int listEnd = buf.position() + listLen;
                    while (buf.position() < listEnd) {
                        int nameType = buf.get() & 0xff;
                        int nameLen = buf.getShort() & 0xffff;
                        byte[] name = new byte[nameLen];
                        buf.get(name);
                        if (nameType == 0) {
                            return new String(name, StandardCharsets.US_ASCII);
                        }
                    }
                    return null;
                }
                buf.position(extStart + extLen);
            }
            return null;
        }

        private static void skip(ByteBuffer buf, int n) {
            buf.position(buf.position() + n);
        }
    }
}
