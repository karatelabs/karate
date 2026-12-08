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

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link Runner.Builder#failureText}: a failed step's and a failed hook's text reach every report file, the
 * event stream and the run's log as the renderer gives them, while the results in memory keep the error.
 */
class FailureTextTest {

    static final String SECRET = "tok-secret-value-2";

    @TempDir
    Path tempDir;

    ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void capture() {
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        appender = new ListAppender<>();
        appender.setContext(root.getLoggerContext());
        appender.start();
        root.addAppender(appender);
    }

    @AfterEach
    void release() {
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(appender);
    }

    private SuiteResult run(Path reports, FailureText renderer) throws Exception {
        Path feature = tempDir.resolve("failing.feature");
        Files.writeString(feature, """
                Feature: failing

                Scenario: a match that quotes a value
                * def token = karate.properties['secret']
                * match token == 'other'

                Scenario: a hook that throws one
                * configure afterScenario = function(){ throw new Error('hook saw ' + karate.properties['secret']) }
                * def a = 1

                Scenario: a called feature whose step quotes one
                * call read('called.feature')
                """);
        Files.writeString(tempDir.resolve("called.feature"), """
                Feature: called

                Scenario: nested
                * match karate.properties['secret'] == 'another'
                """);
        Runner.Builder builder = Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reports)
                .outputJsonLines(true)
                .outputHtmlReport(true)
                .outputCucumberJson(true)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .systemProperty("secret", SECRET);
        if (renderer != null) {
            builder.failureText(renderer);
        }
        return builder.parallel(1);
    }

    private static String written(Path reports) throws Exception {
        StringBuilder all = new StringBuilder();
        try (Stream<Path> walk = Files.walk(reports)) {
            for (Path f : walk.filter(Files::isRegularFile).toList()) {
                all.append(new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1));
            }
        }
        return all.toString();
    }

    private String logged() {
        StringBuilder all = new StringBuilder();
        for (ILoggingEvent event : new ArrayList<>(appender.list)) {
            all.append(event.getFormattedMessage()).append('\n');
            if (event.getThrowableProxy() != null) {
                all.append(event.getThrowableProxy().getMessage()).append('\n');
            }
        }
        return all.toString();
    }

    @Test
    void aRenderedFailureTextIsWhatEveryOutputCarriesAndTheResultKeepsItsError() throws Exception {
        List<ScenarioRuntime> seen = new ArrayList<>();
        Path reports = tempDir.resolve("rendered");
        SuiteResult result = run(reports, (error, runtime) -> {
            seen.add(runtime);
            return "rendered " + error.getClass().getSimpleName();
        });
        assertEquals(3, result.getScenarioFailedCount());
        String files = written(reports);
        assertFalse(files.contains(SECRET), "the value is in a report file");
        assertTrue(files.contains("rendered "), "the rendering is written");
        assertFalse(logged().contains(SECRET), "the value is in a log line: " + logged());
        assertTrue(logged().contains("afterScenario hook failed: rendered "), logged());
        assertFalse(String.join("\n", result.getErrors()).contains(SECRET), result.getErrors().toString());
        assertTrue(seen.stream().allMatch(r -> r != null && r.getScenario() != null), "each failure names its scenario");

        ScenarioResult match = result.getFeatureResults().getFirst().getScenarioResults().getFirst();
        assertTrue(match.getError().getMessage().contains(SECRET), "the error in memory is the step's own");
        assertEquals("rendered " + match.getError().getClass().getSimpleName(), match.getFailureMessage());
        assertTrue(match.isFailureTextRendered());
    }

    @Test
    void withNoRendererAFailureIsWrittenAsItsOwnMessage() throws Exception {
        Path reports = tempDir.resolve("plain");
        SuiteResult result = run(reports, null);
        assertEquals(3, result.getScenarioFailedCount());
        assertTrue(written(reports).contains(SECRET));
        assertTrue(logged().contains("afterScenario hook failed: "), logged());
        assertTrue(logged().contains(SECRET), logged());
        ScenarioResult match = result.getFeatureResults().getFirst().getScenarioResults().getFirst();
        assertEquals(match.getError().getMessage(), match.getFailureMessage());
        assertFalse(match.isFailureTextRendered());
    }

    @Test
    void aRendererThatGivesNoTextWritesNone() throws Exception {
        Path reports = tempDir.resolve("none");
        SuiteResult result = run(reports, (error, runtime) -> null);
        assertFalse(written(reports).contains(SECRET));
        ScenarioResult match = result.getFeatureResults().getFirst().getScenarioResults().getFirst();
        assertNull(match.getFailureMessage());
        assertTrue(match.isFailureTextRendered());
    }

    @Test
    void aRendererThatThrowsWithholdsTheText() throws Exception {
        Path reports = tempDir.resolve("withheld");
        run(reports, (error, runtime) -> {
            throw new IllegalStateException(SECRET);
        });
        String files = written(reports);
        assertFalse(files.contains(SECRET));
        assertTrue(files.contains(FailureText.WITHHELD));
    }

    private SuiteResult runHooks(Path reports, FailureText renderer) throws Exception {
        Path feature = tempDir.resolve("hooks.feature");
        Files.writeString(feature, """
                Feature: failure hooks

                Scenario: a hook that attaches and logs what it is given
                * configure onStepFailure = function(info){ info.embed(info.error, 'text/plain', 'diagnostic'); karate.log('hook was given', info.error) }
                * configure afterScenario = function(){ karate.log('scenario info', karate.info.errorMessage) }
                * match karate.properties['secret'] == 'other'

                Scenario: a hook that throws
                * configure onStepFailure = function(info){ throw new Error('hook saw ' + karate.properties['secret']) }
                * match 1 == 2
                """);
        Runner.Builder builder = Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reports)
                .outputJsonLines(true)
                .outputHtmlReport(true)
                .outputConsoleSummary(false)
                .systemProperty("secret", SECRET);
        if (renderer != null) {
            builder.failureText(renderer);
        }
        return builder.parallel(1);
    }

    /** {@code karate.log} writes through this logger, which the test configuration keeps at WARN. */
    private static void scenarioLog(ch.qos.logback.classic.Level level) {
        ((Logger) LoggerFactory.getLogger("karate.scenario")).setLevel(level);
    }

    @Test
    void aStepFailureHookAndTheScenariosInfoAreGivenTheRenderedTextAndAThrowingHookIsLoggedRendered() throws Exception {
        Path reports = tempDir.resolve("hooks-rendered");
        scenarioLog(ch.qos.logback.classic.Level.INFO);
        SuiteResult result;
        try {
            result = runHooks(reports, (error, runtime) -> "rendered " + error.getClass().getSimpleName());
        } finally {
            scenarioLog(ch.qos.logback.classic.Level.WARN);
        }
        assertEquals(2, result.getScenarioFailedCount());
        String raw = result.getFeatureResults().getFirst().getScenarioResults().getFirst().getError().getMessage();
        assertTrue(raw.contains(SECRET), raw);
        String files = written(reports);
        assertFalse(files.contains(SECRET), "the value is in a report file");
        assertFalse(files.contains(java.util.Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8))),
                "the step's own message is attached to the report");
        String logged = logged();
        assertFalse(logged.contains(SECRET), "the value is in a log line: " + logged);
        assertTrue(logged.contains("hook was given rendered "), logged);
        assertTrue(logged.contains("scenario info rendered "), logged);
        assertTrue(logged.contains("onStepFailure hook threw, continuing: rendered "), logged);
    }

    @Test
    void withNoRendererAStepFailureHookIsGivenTheStepsOwnMessage() throws Exception {
        Path reports = tempDir.resolve("hooks-plain");
        SuiteResult result = runHooks(reports, null);
        String raw = result.getFeatureResults().getFirst().getScenarioResults().getFirst().getError().getMessage();
        String files = written(reports);
        assertTrue(files.contains(java.util.Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)))
                || files.contains(raw), "the hook attached the message it was given");
        assertTrue(logged().contains("onStepFailure hook threw, continuing: "), logged());
        assertTrue(logged().contains("hook saw " + SECRET), logged());
    }
}
