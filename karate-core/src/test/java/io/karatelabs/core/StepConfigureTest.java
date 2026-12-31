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

import io.karatelabs.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for KarateConfig (configure keyword and karate.config getter).
 */
class StepConfigureTest {

    @TempDir
    Path tempDir;

    @Test
    void testConfigureSslBoolean() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure ssl = true
            * def cfg = karate.config
            * match cfg.sslEnabled == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureSslAlgorithm() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure ssl = 'TLSv1.2'
            * def cfg = karate.config
            * match cfg.sslEnabled == true
            * match cfg.sslAlgorithm == 'TLSv1.2'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureSslMap() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure ssl = { trustAll: false, algorithm: 'TLSv1.3' }
            * def cfg = karate.config
            * match cfg.sslEnabled == true
            * match cfg.sslTrustAll == false
            * match cfg.sslAlgorithm == 'TLSv1.3'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureProxyString() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure proxy = 'http://proxy.example.com:8080'
            * def cfg = karate.config
            * match cfg.proxyUri == 'http://proxy.example.com:8080'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureProxySsl() {
        KarateConfig config = new KarateConfig();
        config.configure("ssl", Map.of("trustAll", false));
        config.configure("proxy", Map.of("uri", "https://proxy:3129", "ssl", Map.of("trustStore", "a.p12", "trustAll", "false")));
        assertEquals(Map.of("enabled", true, "trustStore", "a.p12", "trustAll", false), config.getProxySsl());
        KarateConfig copy = config.copy();
        @SuppressWarnings("unchecked")
        Map<String, Object> nested = (Map<String, Object>) copy.getProxy().get("ssl");
        nested.put("trustStore", "b.p12");
        assertEquals("b.p12", copy.getProxySsl().get("trustStore"));
        assertEquals("a.p12", config.getProxySsl().get("trustStore"), "a copy shares no nested map");
        config.configure("proxy", Map.of("uri", "https://proxy:3129", "ssl", true));
        assertEquals(Map.of("enabled", true, "trustAll", true), config.getProxySsl());
        config.getProxy().put("ssl", "TLSv1.3"); // a live edit is read as configure would
        assertEquals(Map.of("enabled", true, "algorithm", "TLSv1.3", "trustAll", true), config.getProxySsl());
        config.configure("proxy", "https://proxy:3129");
        assertNull(config.getProxySsl());
        assertFalse(config.isSslTrustAll(), "the target's settings are left alone");
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> config.configure("proxy", Map.of("uri", "https://other:3129", "ssl", 1)));
        assertTrue(e.getMessage().contains("'ssl'"), e.getMessage());
        assertEquals("https://proxy:3129", config.getProxyUri(), "a rejected value changes nothing");
    }

    @Test
    void testConfigureProxyMap() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure proxy = { uri: 'http://proxy:8080', username: 'user', password: 'pass' }
            * def cfg = karate.config
            * match cfg.proxyUri == 'http://proxy:8080'
            * match cfg.proxyUsername == 'user'
            * match cfg.proxyPassword == 'pass'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureTimeout() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure readTimeout = 60000
            * configure connectTimeout = 15000
            * def cfg = karate.config
            * match cfg.readTimeout == 60000
            * match cfg.connectTimeout == 15000
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureFollowRedirects() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure followRedirects = false
            * def cfg = karate.config
            * match cfg.followRedirects == false
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureMaxRedirects() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * match karate.config.maxRedirects == 50
            * configure maxRedirects = 5
            * match karate.config.maxRedirects == 5
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureRetry() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure retry = { interval: 5000, count: 5 }
            * def cfg = karate.config
            * match cfg.retryInterval == 5000
            * match cfg.retryCount == 5
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureReport() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure report = { showLog: false, showAllSteps: false }
            * def cfg = karate.config
            * match cfg.showLog == false
            * match cfg.showAllSteps == false
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureReportBoolean() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure report = false
            * def cfg = karate.config
            * match cfg.showLog == false
            * match cfg.showAllSteps == false
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureUnknownKeyThrows() {
        // Test directly on KarateConfig, not via feature execution
        KarateConfig config = new KarateConfig();
        RuntimeException ex = assertThrows(RuntimeException.class, () -> {
            config.configure("unknownKey", "value");
        });
        assertTrue(ex.getMessage().contains("unexpected 'configure' key"));
    }

    @Test
    void testConfigCopy() {
        // Test that karate.config returns a copy (mutations don't affect original)
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure readTimeout = 30000
            * def cfg1 = karate.config
            * configure readTimeout = 60000
            * def cfg2 = karate.config
            # cfg1 should still have old value (it's a copy)
            * match cfg1.readTimeout == 30000
            * match cfg2.readTimeout == 60000
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureUrl() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure url = 'http://example.com/api'
            * def cfg = karate.config
            * match cfg.url == 'http://example.com/api'
            """);
        assertPassed(sr);
    }

    private static ScenarioRuntime runForUrls(List<String> urls, String steps) {
        return run(new InMemoryHttpClient(req -> {
            urls.add(req.getUrlAndPath());
            return urls.size() == 2 ? InMemoryHttpClient.status(503) : InMemoryHttpClient.json("{}");
        }), steps);
    }

    @Test
    void testConfigureUrlIsTheBaseUntilAUrlStepSetsOne() {
        List<String> urls = new ArrayList<>();
        ScenarioRuntime sr = runForUrls(urls, """
            * configure url = 'http://one/base'
            * path 'a'
            * method get
            * configure retry = { count: 3, interval: 0 }
            * path 'b'
            * retry until responseStatus == 200
            * method get
            * configure url = 'http://two'
            * path 'c'
            * method get
            * url 'http://step'
            * method get
            * configure url = 'http://three'
            * path 'd'
            * method get
            """);
        assertPassed(sr);
        assertEquals(List.of("http://one/base/a", "http://one/base/b", "http://one/base/b", "http://two/c",
                "http://step", "http://step/d"), urls);
    }

    @Test
    void testConfigureUrlIsInheritedByACalledFeatureAndAUrlStepIsNot() {
        List<String> urls = new ArrayList<>();
        ScenarioRuntime sr = runFeature(new InMemoryHttpClient(req -> {
            urls.add(req.getUrlAndPath());
            return InMemoryHttpClient.json("{}");
        }), """
            Feature:

            Scenario:
            * configure url = 'http://one'
            * url 'http://step'
            * def isolated = call read('@reads')
            * def isolated = call read('@configures')
            * path 'caller'
            * method get

            Scenario:
            * call read('@configures')
            * path 'caller'
            * method get

            @ignore @reads
            Scenario:
            * path 'reads'
            * method get

            @ignore @configures
            Scenario:
            * configure url = 'http://two'
            * path 'configures'
            * method get
            """);
        assertPassed(sr);
        assertEquals(List.of("http://one/reads", "http://two/configures", "http://step/caller",
                "http://two/configures", "http://two/caller"), urls.subList(0, 5));
    }

    @Test
    void testConfigureUrlNullLeavesNoUrl() {
        List<String> urls = new ArrayList<>();
        ScenarioRuntime sr = runForUrls(urls, """
            * configure url = 'http://one'
            * method get
            * configure url = null
            * path 'a'
            * method get
            """);
        assertFailedWith(sr, "'url' not set");
        assertEquals(List.of("http://one"), urls);
    }

    @Test
    void testKarateHttpKeptInAVariableFollowsConfigureUrl() {
        List<String> urls = new ArrayList<>();
        ScenarioRuntime sr = runForUrls(urls, """
            * configure url = 'http://one'
            * def client = karate.http()
            * client.get()
            * configure url = 'http://two'
            * client.get()
            * client.get()
            """);
        assertPassed(sr);
        assertEquals(List.of("http://one", "http://two", "http://two"), urls);
    }

    @Test
    void testConfigureCallSingleCache() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure callSingleCache = { minutes: 10, dir: '/tmp/cache' }
            * def cfg = karate.config
            * match cfg.callSingleCacheMinutes == 10
            * match cfg.callSingleCacheDir == '/tmp/cache'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateConfigDefaults() {
        KarateConfig config = new KarateConfig();
        assertEquals(30000, config.getReadTimeout());
        assertEquals(30000, config.getConnectTimeout());
        assertTrue(config.isFollowRedirects());
        assertFalse(config.isSslEnabled());
        assertEquals("TLS", config.getSslAlgorithm());
        assertTrue(config.isSslTrustAll());
        assertEquals(3000, config.getRetryInterval());
        assertEquals(3, config.getRetryCount());
        assertTrue(config.isShowLog());
        assertTrue(config.isShowAllSteps());
    }

    @Test
    void testKarateConfigCopy() {
        KarateConfig original = new KarateConfig();
        original.configure("ssl", true);
        original.configure("readTimeout", 60000);
        original.configure("proxy", "http://proxy:8080");

        KarateConfig copy = original.copy();

        // Verify copy has same values
        assertEquals(original.isSslEnabled(), copy.isSslEnabled());
        assertEquals(original.getReadTimeout(), copy.getReadTimeout());
        assertEquals(original.getProxyUri(), copy.getProxyUri());

        // Modify original, verify copy is unaffected
        original.configure("readTimeout", 90000);
        assertEquals(60000, copy.getReadTimeout());
        assertEquals(90000, original.getReadTimeout());
    }

    @Test
    void testSimpleObjectKeys() {
        KarateConfig config = new KarateConfig();
        assertTrue(config.jsKeys().contains("readTimeout"));
        assertTrue(config.jsKeys().contains("ssl"));  // Map-based grouped settings
        assertTrue(config.jsKeys().contains("proxy"));
        assertTrue(config.jsKeys().contains("auth"));
        assertTrue(config.jsKeys().contains("headers"));
    }

    @Test
    void testSimpleObjectJsGet() {
        KarateConfig config = new KarateConfig();
        config.configure("readTimeout", 45000);
        config.configure("ssl", true);

        assertEquals(45000, config.jsGet("readTimeout"));
        assertEquals(true, config.jsGet("sslEnabled"));
        assertEquals(30000, config.jsGet("connectTimeout")); // default
    }

    // ========== Driver Configuration ==========

    @Test
    void testConfigureDriverMap() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure driver = { headless: true, timeout: 60000 }
            * def cfg = karate.config
            * match cfg.driverConfig.headless == true
            * match cfg.driverConfig.timeout == 60000
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureDriverEmptyMap() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure driver = {}
            * def cfg = karate.config
            * match cfg.driverConfig != null
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureDriverWebSocketUrl() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure driver = { webSocketUrl: 'ws://localhost:9222/devtools/page/1234' }
            * def cfg = karate.config
            * match cfg.driverConfig.webSocketUrl == 'ws://localhost:9222/devtools/page/1234'
            """);
        assertPassed(sr);
    }

    @Test
    void testDriverConfigCopy() {
        KarateConfig original = new KarateConfig();
        original.configure("driver", Map.of("headless", true, "timeout", 30000));

        KarateConfig copy = original.copy();

        // Verify copy has driver config
        assertNotNull(copy.getDriverConfig());
        @SuppressWarnings("unchecked")
        Map<String, Object> driverConfig = (Map<String, Object>) copy.getDriverConfig();
        assertEquals(true, driverConfig.get("headless"));
        assertEquals(30000, driverConfig.get("timeout"));
    }

    @Test
    void testDriverConfigJsGet() {
        KarateConfig config = new KarateConfig();
        config.configure("driver", Map.of("headless", true));

        Object driverConfig = config.jsGet("driverConfig");
        assertNotNull(driverConfig);
        assertTrue(driverConfig instanceof Map);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) driverConfig;
        assertEquals(true, map.get("headless"));
    }

    @Test
    void testConfigureAfterFeature() {
        // Test that configure afterFeature is accepted (no error)
        KarateConfig config = new KarateConfig();
        config.configure("afterFeature", "function() { }");
        assertNotNull(config.getAfterFeature());
    }

    @Test
    void testAfterFeatureInConfig() {
        // Verify afterFeature is accessible via karate.config
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure afterFeature = function() { karate.log('hook called') }
            * def cfg = karate.config
            * match cfg.afterFeature == '#present'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureSslWithEmbeddedExpressions() {
        // Test that embedded expressions like '#(varName)' work with ssl configure
        // (previously only headers, cookies, and auth processed embedded expressions)
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * def myAlgorithm = 'TLSv1.2'
            * configure ssl = { algorithm: '#(myAlgorithm)' }
            * def cfg = karate.config
            * match cfg.sslEnabled == true
            * match cfg.sslAlgorithm == 'TLSv1.2'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureAbortSuiteOnFailure() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * configure abortSuiteOnFailure = true
            * def cfg = karate.config
            * match cfg.abortSuiteOnFailure == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureXmlNamespaceAware() {
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * match karate.config.xmlNamespaceAware == false
            * def plain = <s:a xmlns:s="urn:s"><s:b>1</s:b></s:a>
            * configure xmlNamespaceAware = true
            * match karate.config.xmlNamespaceAware == true
            * def aware = <s:a xmlns:s="urn:s"><s:b>1</s:b></s:a>
            * xml fromString = '<s:a xmlns:s="urn:s"><s:b>1</s:b></s:a>'
            """);
        assertPassed(sr);
        assertNull(((org.w3c.dom.Document) get(sr, "plain")).getDocumentElement().getNamespaceURI());
        org.w3c.dom.Element aware = ((org.w3c.dom.Document) get(sr, "aware")).getDocumentElement();
        assertEquals("urn:s", aware.getNamespaceURI());
        assertEquals("a", aware.getLocalName());
        assertEquals("urn:s", ((org.w3c.dom.Document) get(sr, "fromString")).getDocumentElement().getNamespaceURI());
    }

    @Test
    void testXmlNamespaceAwarePropagatesIntoCalledFeature() throws Exception {
        Files.writeString(tempDir.resolve("called.feature"), """
            Feature: Called
            Scenario: parse
            * def doc = read('doc.xml')
            * match doc /s:a/s:b == '1'
            """);
        Files.writeString(tempDir.resolve("doc.xml"), "<s:a xmlns:s=\"urn:s\"><s:b>1</s:b></s:a>");
        Files.writeString(tempDir.resolve("caller.feature"), """
            Feature: Caller
            Scenario: configure then call
            * configure xmlNamespaceAware = true
            * def res = call read('called.feature')
            * def doc = res.doc
            * match doc /s:a/s:b == '1'
            """);
        SuiteResult result = Runner.builder()
                .path(tempDir.resolve("caller.feature").toString())
                .workingDir(tempDir)
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);
        assertTrue(result.isPassed(), "suite should pass");
    }

    @Test
    void testConfigureProxyWithEmbeddedExpressions() {
        // Test that embedded expressions work with proxy configure
        ScenarioRuntime sr = run("""
            Feature:
            Scenario:
            * def proxyHost = 'proxy.example.com'
            * def proxyPort = '8080'
            * configure proxy = { uri: '#(proxyHost + \":\" + proxyPort)' }
            * def cfg = karate.config
            * match cfg.proxyUri == 'proxy.example.com:8080'
            """);
        assertPassed(sr);
    }

    // ========== Config propagation into called features ==========

    /**
     * A proxy configured globally in karate-config.js reaches the
     * top-level scenario's HTTP client but is silently dropped on the way down
     * into a called feature. The called feature inherits the {@link KarateConfig}
     * fields but the freshly-constructed HTTP client never receives them.
     * <p>
     * Verified by inspecting which config keys each scenario's HTTP client received.
     */
    @Test
    void testProxyFromConfigJsPropagatesIntoCalledFeature() throws Exception {
        Path configFile = tempDir.resolve("karate-config.js");
        Files.writeString(configFile, """
            function fn() {
              karate.configure('proxy', { uri: 'http://test-proxy:9999' });
              return {};
            }
            fn();
            """);
        Path called = tempDir.resolve("called.feature");
        Files.writeString(called, """
            Feature: Called
            Scenario: noop
            * def x = 1
            """);
        Path caller = tempDir.resolve("caller.feature");
        Files.writeString(caller, """
            Feature: Caller
            Scenario: call into another feature
            * def res = call read('called.feature')
            """);

        InMemoryHttpClient.Factory factory = new InMemoryHttpClient.Factory();

        SuiteResult result = Runner.builder()
                .path(caller.toString())
                .workingDir(tempDir)
                .configDir(configFile.toString())
                .httpClientFactory(factory)
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);

        assertTrue(result.isPassed(), "suite should pass");

        List<InMemoryHttpClient> clients = factory.getClients();
        assertEquals(2, clients.size(), "expected one client per scenario (caller + callee)");

        // Caller's client received proxy via karate.configure() in karate-config.js
        KarateConfig callerConfig = clients.get(0).getLatestConfig();
        assertNotNull(callerConfig, "caller scenario's client should have received a config");
        assertEquals("http://test-proxy:9999", callerConfig.getProxyUri(),
                "caller scenario's client should have received the proxy");

        // The bug: called feature inherits KarateConfig but its fresh HTTP client
        // never gets proxy applied. Fixed by re-projecting inherited config onto
        // the new client in ScenarioRuntime.inheritConfigFromCaller.
        KarateConfig calleeConfig = clients.get(1).getLatestConfig();
        assertNotNull(calleeConfig, "called feature's client should have received a config");
        assertEquals("http://test-proxy:9999", calleeConfig.getProxyUri(),
                "called feature's client should inherit proxy from parent context");
    }

    /**
     * Same hole, exercised via step-level {@code * configure proxy = ...} instead
     * of {@code karate.configure(...)} in karate-config.js. Both paths reach the
     * same inheritance code, so both must propagate to the callee's client.
     */
    @Test
    void testProxyFromStepPropagatesIntoCalledFeature() throws Exception {
        Path called = tempDir.resolve("called.feature");
        Files.writeString(called, """
            Feature: Called
            Scenario: noop
            * def x = 1
            """);
        Path caller = tempDir.resolve("caller.feature");
        Files.writeString(caller, """
            Feature: Caller
            Scenario: set proxy then call another feature
            * configure proxy = 'http://test-proxy:9999'
            * def res = call read('called.feature')
            """);

        InMemoryHttpClient.Factory factory = new InMemoryHttpClient.Factory();

        SuiteResult result = Runner.builder()
                .path(caller.toString())
                .workingDir(tempDir)
                .httpClientFactory(factory)
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);

        assertTrue(result.isPassed(), "suite should pass");

        List<InMemoryHttpClient> clients = factory.getClients();
        assertEquals(2, clients.size(), "expected one client per scenario (caller + callee)");

        KarateConfig callerConfig = clients.get(0).getLatestConfig();
        assertNotNull(callerConfig, "caller scenario's client should have received a config");
        assertEquals("http://test-proxy:9999", callerConfig.getProxyUri(),
                "caller scenario's client should have received the proxy");

        KarateConfig calleeConfig = clients.get(1).getLatestConfig();
        assertNotNull(calleeConfig, "called feature's client should have received a config");
        assertEquals("http://test-proxy:9999", calleeConfig.getProxyUri(),
                "called feature's client should inherit proxy from parent context");
    }

    /**
     * {@code * configure headers = ...} must own the request's header set: a
     * scenario that sets {@code = null} or replaces the map should not leak the
     * Background-set headers into the wire request. Multi-scenario + Background
     * is the canonical repro — the bug only surfaces because the configure step
     * fires twice per scenario (once in Background, once in the scenario body)
     * without an intervening request to reset the request builder.
     */
    @Test
    void testConfigureHeadersReplacesOrClearsBackgroundHeaders() throws Exception {
        List<String> seenAuth = new ArrayList<>();
        List<String> seenOther = new ArrayList<>();
        InMemoryHttpClient.Factory factory = new InMemoryHttpClient.Factory(req -> {
            seenAuth.add(req.getHeader("X-Custom-Auth"));
            seenOther.add(req.getHeader("X-Different-Header"));
            return InMemoryHttpClient.json("{ \"ok\": true }");
        });

        Path feature = tempDir.resolve("feature.feature");
        Files.writeString(feature, """
            Feature: configure headers ownership across Background

            Background:
            * configure headers = { 'X-Custom-Auth': 'Bearer token123' }
            * url 'http://test'

            Scenario: keeps Background headers when scenario does not touch them
            * method get
            * status 200

            Scenario: clears Background headers with null
            * configure headers = null
            * method get
            * status 200

            Scenario: replaces Background headers with a new map
            * configure headers = { 'X-Different-Header': 'new-value' }
            * method get
            * status 200
            """);

        SuiteResult result = Runner.builder()
                .path(feature.toString())
                .workingDir(tempDir)
                .httpClientFactory(factory)
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);

        assertTrue(result.isPassed(), "suite should pass");
        assertEquals(3, seenAuth.size());

        // Scenario 1: Background header reaches the wire
        assertEquals("Bearer token123", seenAuth.get(0));
        assertNull(seenOther.get(0));

        // Scenario 2: `configure headers = null` clears the Background header
        assertNull(seenAuth.get(1), "configure headers = null must clear Background-set headers");
        assertNull(seenOther.get(1));

        // Scenario 3: replacement map fully owns the header set — Background header is dropped
        assertNull(seenAuth.get(2), "replacement configure headers must not retain Background headers");
        assertEquals("new-value", seenOther.get(2));
    }

    /**
     * In v1, {@code configure headers = obj} holds a live reference: mutating
     * {@code obj} after the configure step is reflected on the wire. v2 regressed
     * to snapshotting the value at configure time, so post-configure mutations
     * were dropped. All three orderings (mutate-before, mutate-after, re-configure)
     * must send the latest value.
     */
    @Test
    void testConfigureHeadersReflectsLaterMutation() throws Exception {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient.Factory factory = new InMemoryHttpClient.Factory(req -> {
            seen.add(req.getHeader("X-Custom-Header"));
            return InMemoryHttpClient.json("{ \"ok\": true }");
        });

        Path feature = tempDir.resolve("feature.feature");
        Files.writeString(feature, """
            Feature: configure headers reflects later mutation

            Scenario: mutate BEFORE configure headers
            * def myHeaders = { 'X-Custom-Header': 'original' }
            * myHeaders['X-Custom-Header'] = 'updated-before'
            * configure headers = myHeaders
            * url 'http://test'
            * method get
            * status 200

            Scenario: configure headers THEN mutate
            * def myHeaders = { 'X-Custom-Header': 'original' }
            * configure headers = myHeaders
            * myHeaders['X-Custom-Header'] = 'updated-after'
            * url 'http://test'
            * method get
            * status 200

            Scenario: mutate THEN re-configure headers (workaround)
            * def myHeaders = { 'X-Custom-Header': 'original' }
            * configure headers = myHeaders
            * myHeaders['X-Custom-Header'] = 'updated-reconfig'
            * configure headers = myHeaders
            * url 'http://test'
            * method get
            * status 200
            """);

        SuiteResult result = Runner.builder()
                .path(feature.toString())
                .workingDir(tempDir)
                .httpClientFactory(factory)
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);

        assertTrue(result.isPassed(), "suite should pass");
        assertEquals(3, seen.size());
        assertEquals("updated-before", seen.get(0));
        assertEquals("updated-after", seen.get(1), "mutation after configure headers must reach the wire");
        assertEquals("updated-reconfig", seen.get(2));
    }

    @Test
    void testConfigureHeadersFunctionPreservesFormBody() throws Exception {
        InMemoryHttpClient.Factory factory = new InMemoryHttpClient.Factory(req -> {
            HttpResponse response = new HttpResponse();
            if (!Arrays.equals("name=Alex".getBytes(StandardCharsets.UTF_8), req.getBody())) {
                response.setStatus(400);
            } else {
                response.setStatus(200);
            }
            return response;
        });

        Path feature = tempDir.resolve("feature.feature");
        Files.writeString(feature, """
                Feature:
                Scenario:
                * configure headers = () => ({ 'X-Custom': 'abc123' })
                * url 'http://test'
                * form fields { name: "Alex" }
                * method post
                * status 200
                """);

        SuiteResult result = Runner.builder()
                .path(feature.toString())
                .workingDir(tempDir)
                .httpClientFactory(factory)
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);

        assertTrue(result.isPassed(), "suite should pass");
    }
}
