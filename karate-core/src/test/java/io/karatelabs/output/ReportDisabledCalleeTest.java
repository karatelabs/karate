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
package io.karatelabs.output;

import io.karatelabs.core.Runner;
import io.karatelabs.core.ScenarioResult;
import io.karatelabs.core.SuiteResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A called feature under {@code @report=false}, from a caller that is not: the callee's steps,
 * logs and failure text reach no report artifact, by any way of calling it. The caller's own
 * error is where the callee's failure message used to escape into every format at once.
 */
class ReportDisabledCalleeTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setup() {
        Console.setColorsEnabled(false);
    }

    @Test
    void aHiddenCalleesStepsLogsAndFailureReachNoArtifact() throws Exception {
        Files.writeString(tempDir.resolve("hidden.feature"), """
            @ignore
            Feature: hidden callee

              @report=false
              Scenario: hidden
                * print 'SECRET-' + 'PRINT'
                * karate.log('SECRET-' + 'LOG')
                * def token = 'SECRET-' + 'VALUE'
                * match token == 'other'
            """);
        Files.writeString(tempDir.resolve("middle.feature"), """
            @ignore
            Feature: visible middle
              Scenario: middle
                * def inner = call read('hidden.feature')
            """);
        Path feature = tempDir.resolve("caller.feature");
        Files.writeString(feature, """
            Feature: visible caller

              Scenario: step call
                * def result = call read('hidden.feature')

              Scenario: js call
                * eval karate.call('hidden.feature')

              Scenario: callonce
                * callonce read('hidden.feature')

              Scenario: call single
                * eval karate.callSingle('hidden.feature')

              Scenario: two levels down
                * def result = call read('middle.feature')

              @fail
              Scenario: expected failure
                * def result = call read('hidden.feature')

              Scenario: caught then logged
                * eval try { karate.call('hidden.feature') } catch (e) { karate.log('CAUGHT:' + e) }
            """);

        Path reportDir = tempDir.resolve("reports");
        SuiteResult result = Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputHtmlReport(true)
                .outputJsonLines(true)
                .outputJunitXml(true)
                .outputCucumberJson(true)
                .outputConsoleSummary(false)
                .parallel(1);

        assertEquals(5, result.getScenarioFailedCount(), "every uncaught hidden failure still fails its caller");
        for (String error : result.getErrors()) {
            assertFalse(error.contains("SECRET-"), error);
            assertTrue(error.contains(ScenarioResult.SUPPRESSED_FAILURE_MESSAGE), error);
        }

        List<Path> artifacts;
        try (Stream<Path> files = Files.walk(reportDir)) {
            artifacts = files.filter(Files::isRegularFile)
                    .filter(p -> p.toString().matches(".*\\.(html|json|jsonl|xml)$"))
                    .toList();
        }
        for (String expected : List.of("junit-xml/caller.xml", "cucumber-json/caller.json",
                "karate-json/karate-events.jsonl", "feature-html/caller.html")) {
            assertTrue(artifacts.contains(reportDir.resolve(expected)), expected + " written: " + artifacts);
        }
        for (Path artifact : artifacts) {
            String content = Files.readString(artifact);
            assertFalse(content.contains("SECRET-"), "hidden callee content leaked into " + reportDir.relativize(artifact));
        }
        String junit = Files.readString(reportDir.resolve("junit-xml/caller.xml"));
        assertTrue(junit.contains("CAUGHT:"), "the caught error is logged, without the hidden detail:\n" + junit);
        assertTrue(junit.contains(ScenarioResult.SUPPRESSED_FAILURE_MESSAGE), junit);
    }

}
