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
package io.karatelabs.core;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import io.karatelabs.common.Json;
import io.karatelabs.driver.PageLoadStrategy;
import io.karatelabs.driver.cdp.CdpDriverOptions;
import io.karatelabs.http.BasicAuthHandler;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpRequestBuilder;
import io.karatelabs.http.TemplateFlowSignal;
import io.karatelabs.output.LogContext;
import io.karatelabs.output.LogLevel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static io.karatelabs.core.InMemoryHttpClient.*;
import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Turkish upper-cases i to a dotted İ and lower-cases I to a dotless ı. Names that Karate looks up,
 * such as a log level or an HTTP method, must not depend on that.
 */
class TurkishLocaleTest {

    private Locale savedLocale;
    private LogLevel savedLevel;

    @BeforeEach
    void setTurkish() {
        savedLocale = Locale.getDefault();
        savedLevel = LogContext.getLogLevel();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
    }

    @AfterEach
    void restore() {
        Locale.setDefault(savedLocale);
        LogContext.setLogLevel(savedLevel);
    }

    @Test
    void builderTakesInfoAsLogLevel() {
        assertEquals(LogLevel.INFO, Runner.builder().logLevel("info").getLogLevel());
    }

    @Test
    void karateOptionsTakeInfoAsReportLevel() {
        Runner.Builder builder = Runner.builder().logLevel(LogLevel.DEBUG);
        KarateOptionsHandler.parseAndApplyOptions(builder, "--log-report info", 1);
        assertEquals(LogLevel.INFO, builder.getLogLevel());
    }

    @Test
    void configureLoggingTakesInfoAsReportLevel() {
        assertPassed(run("* configure logging = { report: 'info' }"));
    }

    @Test
    void consoleLevelIsSetAndRestoredByNameInAnyCase() {
        Logger http = (Logger) LoggerFactory.getLogger("karate.http");
        LogContext.Snapshot outer = LogContext.snapshot();
        try {
            for (String name : List.of("info", "INFO", "Info")) {
                LogContext.setRuntimeLogLevel("error");
                assertTrue(LogContext.setRuntimeLogLevel(name));
                assertEquals(Level.INFO, http.getLevel(), name);
                LogContext.Snapshot inner = LogContext.snapshot();
                LogContext.setRuntimeLogLevel("warn");
                assertEquals(Level.WARN, http.getLevel());
                inner.restore();
                assertEquals(Level.INFO, http.getLevel(), name);
            }
        } finally {
            outer.restore();
        }
    }

    @Test
    void methodOptionsIsSentAsOptions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req ->
                json("{ \"method\": \"" + req.getMethod() + "\", \"options\": " + req.jsGet("options") + " }"));
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method options
            * match response == { method: 'OPTIONS', options: true }
            * def verb = 'options'
            * method verb
            * match response == { method: 'OPTIONS', options: true }
            * def http = karate.http('http://test')
            * match http.method('options').body == { method: 'OPTIONS', options: true }
            """);
        assertPassed(sr);
    }

    @Test
    void requestTakesOptionsAsMethod() {
        HttpRequest request = new HttpRequest();
        request.setMethod("options");
        assertEquals("OPTIONS", request.getMethod());
    }

    @Test
    void lowerCaseKeepsTheDot() {
        assertPassed(run("""
            * match karate.lowerCase('TITLE') == 'title'
            * match karate.lowerCase({ ID: 'I' }) == { id: 'i' }
            * match karate.lowerCase(['I']) == ['i']
            * def xml = <ID>I</ID>
            * match karate.lowerCase(xml) == <id>i</id>
            """));
    }

    @Test
    void fakerEmailsAndUserNamesAreAscii() {
        // enough draws to reach the one first name that starts with I
        assertPassed(run("""
            * def emails = karate.repeat(500, () => karate.faker.email())
            * match each emails == '#regex [a-z]+[0-9]+@[a-z.]+'
            * def names = karate.repeat(500, () => karate.faker.userName())
            * match each names == '#regex [a-z]+[.][a-z]+'
            """));
    }

    @Test
    void expectTakesATypeNameInAnyCase() {
        assertPassed(run("""
            * karate.expect(BigInt(5)).to.be.a('BigInt')
            * karate.expect('hello').to.be.a('STRING')
            """));
    }

    @Test
    void curlKeepsTheMethodAndDropsHeadersInAnyCase() {
        HttpRequestBuilder http = new HttpRequestBuilder(null);
        http.url("http://test");
        http.method("options");
        http.header("AUTHORIZATION", "stale");
        http.header("CONNECTION", "close");
        http.header("X-ID", "1");
        http.auth(new BasicAuthHandler("user", "pass"));
        String preview = http.toCurlCommandPreview();
        assertTrue(preview.contains("-X OPTIONS"), preview);
        String curl = http.toCurlCommand();
        assertFalse(curl.contains("AUTHORIZATION"), curl);
        assertFalse(curl.contains("CONNECTION"), curl);
        assertTrue(curl.contains("X-ID: 1"), curl);
    }

    @Test
    void pageLoadStrategyIsFoundByItsLowerCaseName() {
        CdpDriverOptions options = CdpDriverOptions.fromMap(Map.of("pageLoadStrategy", "networkidle"));
        assertEquals(PageLoadStrategy.NETWORKIDLE, options.getPageLoadStrategy());
    }

    @Test
    void reportNamesKeepTheLetterI(@TempDir Path dir) throws Exception {
        Path feature = dir.resolve("Invoice.feature");
        Files.writeString(feature, """
            Feature: Invoice

            Scenario: one
            * def a = 1
            """);
        Runner.path(feature.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("reports"))
                .outputCucumberJson(true)
                .outputConsoleSummary(false)
                .parallel(1);
        try (Stream<Path> files = Files.list(dir.resolve("reports/feature-html"))) {
            assertEquals(List.of("invoice.html"), files.map(p -> p.getFileName().toString()).toList());
        }
        String json = Files.readString(dir.resolve("reports/cucumber-json/Invoice.json"));
        assertEquals("invoice", Json.of(json).get("$[0].id"));
    }

    @Test
    void templateFlowSignalNamesItsKind() {
        assertEquals("redirect", new TemplateFlowSignal(TemplateFlowSignal.Kind.REDIRECT).getMessage());
    }

}
