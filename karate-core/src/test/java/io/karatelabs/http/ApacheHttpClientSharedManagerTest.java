/*
 * The MIT License
 *
 * Copyright 2026 Karate Labs Inc.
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

import io.karatelabs.core.KarateConfig;
import io.karatelabs.core.MockServer;
import io.karatelabs.test.LogSilencer;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionManager;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A client that is handed a shared connection manager does not build the trust-all SSL context
 * that only a private manager would use. A client without one builds it as before, and a client
 * with {@code configure ssl} still loads its key and trust stores, so a store that does not load
 * fails it whether or not the manager is shared.
 */
class ApacheHttpClientSharedManagerTest {

    private static MockServer server;
    private static String url;
    private static PoolingHttpClientConnectionManager pool;

    @BeforeAll
    static void beforeAll() {
        server = MockServer.featureString("""
                Feature: echo

                Scenario: pathMatches('/ping')
                  * def response = { ok: true }
                """).port(0).start();
        url = "http://localhost:" + server.getPort() + "/ping";
        pool = PoolingHttpClientConnectionManagerBuilder.create().build();
    }

    @AfterAll
    static void afterAll() {
        pool.close();
        if (server != null) {
            server.stopAndWait();
        }
    }

    /** Counts the trust-all socket factories it builds, over a shared manager or a private one. */
    static class CountingClient extends ApacheHttpClient {

        final HttpClientConnectionManager shared;
        int trustAll;

        CountingClient(HttpClientConnectionManager shared) {
            this.shared = shared;
        }

        @Override
        protected HttpClientConnectionManager sharedConnectionManager() {
            return shared;
        }

        @Override
        @SuppressWarnings("deprecation")
        SSLConnectionSocketFactory trustAllSocketFactory() {
            trustAll++;
            return super.trustAllSocketFactory();
        }
    }

    private static int get(ApacheHttpClient client) {
        HttpRequest request = new HttpRequest();
        request.setUrl(url);
        request.setMethod("GET");
        return client.invoke(request).getStatus();
    }

    @Test
    void testASharedManagerSkipsTheTrustAllContext() {
        CountingClient client = new CountingClient(pool);
        client.apply(new KarateConfig());
        assertEquals(200, get(client));
        assertEquals(0, client.trustAll);
    }

    @Test
    void testAPrivateManagerStillBuildsTheTrustAllContext() {
        CountingClient client = new CountingClient(null);
        client.apply(new KarateConfig());
        assertEquals(200, get(client));
        assertEquals(1, client.trustAll);
    }

    @Test
    void testABadKeyStoreStillFailsWithASharedManager() {
        KarateConfig config = new KarateConfig();
        config.configure("ssl", Map.of("keyStore", "classpath:ssl/server-keystore.p12",
                "keyStorePassword", "wrong", "keyStoreType", "pkcs12"));
        for (HttpClientConnectionManager shared : new HttpClientConnectionManager[]{pool, null}) {
            CountingClient client = new CountingClient(shared);
            client.apply(config);
            LogSilencer.silenced(ApacheHttpClient.class, () -> {
                assertThrows(RuntimeException.class, () -> get(client));
            });
            assertEquals(0, client.trustAll);
        }
    }

}
