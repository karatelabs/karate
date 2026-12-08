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

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class JunitXmlWriterTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setup() {
        Console.setColorsEnabled(false);
    }

    @Test
    void testJunitXmlGeneration() throws Exception {
        Path feature = tempDir.resolve("test.feature");
        Files.writeString(feature, """
            Feature: JUnit XML Test

            Scenario: Passing scenario
            * def a = 1
            * match a == 1

            Scenario: Another passing
            * def b = 2
            * match b == 2
            """);

        Path reportDir = tempDir.resolve("reports");

        SuiteResult result = Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        assertTrue(result.isPassed());

        // Verify per-feature XML file was created (named after packageQualifiedName)
        Path xmlPath = reportDir.resolve("junit-xml/test.xml");
        assertTrue(Files.exists(xmlPath), "JUnit XML file should exist");

        String xml = Files.readString(xmlPath);

        // Verify XML structure (per-feature, single <testsuite> root)
        assertTrue(xml.contains("<testsuite"));
        assertTrue(xml.contains("name=\"JUnit XML Test\""));
        assertTrue(xml.contains("tests=\"2\""));
        assertTrue(xml.contains("failures=\"0\""));
        assertTrue(xml.contains("<testcase"));
        assertTrue(xml.contains("name=\"Passing scenario\""));
        assertTrue(xml.contains("name=\"Another passing\""));
        assertTrue(xml.contains("</testsuite>"));
    }

    @Test
    void testJunitXmlWithFailures() throws Exception {
        Path feature = tempDir.resolve("failing.feature");
        Files.writeString(feature, """
            Feature: Failing Test

            Scenario: Passing scenario
            * def a = 1
            * match a == 1

            Scenario: Failing scenario
            * def b = 2
            * match b == 999
            """);

        Path reportDir = tempDir.resolve("reports");

        SuiteResult result = Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        assertTrue(result.isFailed());

        Path xmlPath = reportDir.resolve("junit-xml/failing.xml");
        assertTrue(Files.exists(xmlPath));

        String xml = Files.readString(xmlPath);

        // Verify failure counts
        assertTrue(xml.contains("tests=\"2\""));
        assertTrue(xml.contains("failures=\"1\""));

        // Verify failure element
        assertTrue(xml.contains("<failure"));
        assertTrue(xml.contains("message="));
        assertTrue(xml.contains("</failure>"));
    }

    @Test
    void eachStepIsListedAsWrittenWithItsStatusAndTheFailedStepsError() throws Exception {
        Path feature = tempDir.resolve("keywords.feature");
        Files.writeString(feature, """
            Feature: step keywords

              Scenario: given when then
                Given def first = 1
                When def second = first + 1
                Then match second == 2
                And match second != 3
                But match first == 1
                * match first == 2
                * def never = 3
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        String xml = Files.readString(reportDir.resolve("junit-xml/keywords.xml"));
        String body = xml.substring(xml.indexOf("<failure"), xml.indexOf("</failure>"));
        String[] lines = body.substring(body.indexOf('>') + 1).split("\n");
        assertEquals("Given def first = 1 " + ".".repeat(75 - 20) + " passed", lines[0], xml);
        assertTrue(lines[1].startsWith("When def second = first + 1 ..."), xml);
        assertTrue(lines[2].startsWith("Then match second == 2 ...") && lines[2].endsWith(" passed"), xml);
        assertTrue(lines[3].startsWith("And match second != 3 ..."), xml);
        assertTrue(lines[4].startsWith("But match first == 1 ..."), xml);
        assertTrue(lines[5].startsWith("* match first == 2 ...") && lines[5].endsWith(" failed"), xml);
        assertEquals(75 + " failed".length(), lines[5].length(), "dot leader pads to column 75:\n" + xml);
        // the error follows the failed step, then the steps it kept from running
        int failedAt = body.indexOf("* match first == 2");
        int traceAt = body.indexOf("Stack Trace:");
        int skippedAt = body.indexOf("* def never = 3");
        assertTrue(failedAt < traceAt && traceAt < skippedAt, xml);
        assertTrue(body.substring(skippedAt).split("\n")[0].endsWith(" skipped"), xml);
    }

    @Test
    void aCalledFeaturesFailureIsReportedOnceUnderTheCallingStep() throws Exception {
        Files.writeString(tempDir.resolve("called.feature"), """
            Feature: called
              Scenario: inner
                * def inner = 1
                * match inner == 2
            """);
        Path feature = tempDir.resolve("caller.feature");
        Files.writeString(feature, """
            Feature: caller
              Scenario: outer
                * def result = call read('called.feature')
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        String xml = Files.readString(reportDir.resolve("junit-xml/caller.xml"));
        String body = xml.substring(xml.indexOf("<failure"), xml.indexOf("</failure>"));
        int callAt = body.indexOf(">* def result = call read("); // the body's first line, unmarked
        int innerAt = body.indexOf("\n&gt; * match inner == 2 ");
        int traceAt = body.indexOf("Stack Trace:");
        assertTrue(callAt >= 0 && callAt < innerAt && innerAt < traceAt, xml);
        assertTrue(body.substring(innerAt + 1).split("\n")[0].endsWith(" failed"), xml);
        assertTrue(body.substring(traceAt).contains("expected: 2"), "the reason is in the body:\n" + xml);
        assertEquals(traceAt, body.lastIndexOf("Stack Trace:"), "one error block, not one per call level:\n" + xml);
    }

    @Test
    void aCaughtCallsFailureIsReportedUnderTheCalledStep() throws Exception {
        Files.writeString(tempDir.resolve("called.feature"), """
            Feature: called
              Scenario: inner
                * match 1 == 2
            """);
        Path feature = tempDir.resolve("catcher.feature");
        Files.writeString(feature, """
            Feature: catcher
              Scenario: outer
                * eval try { karate.call('called.feature') } catch (e) { karate.log('caught') }
            """);

        Path reportDir = tempDir.resolve("reports");
        SuiteResult result = Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);
        assertTrue(result.isPassed());

        String xml = Files.readString(reportDir.resolve("junit-xml/catcher.xml"));
        String body = xml.substring(xml.indexOf("<system-out>"), xml.indexOf("</system-out>"));
        assertTrue(body.contains("&gt; * match 1 == 2 "), xml);
        assertTrue(body.indexOf("&gt; * match 1 == 2 ") < body.indexOf("Stack Trace:"),
                "the calling step passed, so the called step's own error is the only account of it:\n" + xml);
    }

    @Test
    void aReportDisabledCalleesFailureStaysOutOfTheCallersBody() throws Exception {
        Files.writeString(tempDir.resolve("secret.feature"), """
            Feature: secret
              @report=false
              Scenario: hidden
                * def token = 'top-' + 'secret'
                * match token == 'other'
            """);
        Path feature = tempDir.resolve("expectsfail.feature");
        Files.writeString(feature, """
            Feature: expects fail
              @fail
              Scenario: outer
                * def result = call read('secret.feature')
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        String xml = Files.readString(reportDir.resolve("junit-xml/expectsfail.xml"));
        assertTrue(xml.contains("* def result = call read("), xml);
        assertFalse(xml.contains("top-secret"), xml);
        assertFalse(xml.contains("def token"), "the hidden scenario contributes no steps:\n" + xml);
        assertTrue(xml.contains(ScenarioResult.SUPPRESSED_FAILURE_MESSAGE), xml);
    }

    @Test
    void aStepsOwnErrorIsKeptAfterItCatchesAHiddenFailure() throws Exception {
        Files.writeString(tempDir.resolve("secret.feature"), """
            Feature: secret
              @report=false
              Scenario: hidden
                * match 'top-' + 'secret' == 'other'
            """);
        Path feature = tempDir.resolve("catchesthenfails.feature");
        Files.writeString(feature, """
            Feature: catches then fails
              Scenario: outer
                * eval try { karate.call('secret.feature') } catch (e) { } throw 'visible-' + 'reason'
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        String xml = Files.readString(reportDir.resolve("junit-xml/catchesthenfails.xml"));
        String body = xml.substring(xml.indexOf("<failure"), xml.indexOf("</failure>"));
        assertFalse(xml.contains("top-secret"), xml);
        assertTrue(body.substring(body.indexOf('>')).contains("visible-reason"),
                "the step's own error is not the hidden one, so it is not redacted:\n" + xml);
    }

    @Test
    void aCallerCombiningHiddenAndVisibleFailuresShowsOnlyTheVisibleOne() throws Exception {
        Files.writeString(tempDir.resolve("secret.feature"), """
            Feature: secret
              @report=false
              Scenario: hidden
                * match 'top-' + 'secret' == 'other'
            """);
        Files.writeString(tempDir.resolve("visible.feature"), """
            Feature: visible
              Scenario: shown
                * match 'visible' == 'visible-' + 'reason'
            """);
        Path feature = tempDir.resolve("combines.feature");
        Files.writeString(feature, """
            Feature: combines
              @fail
              Scenario: outer
                * eval var m = ''; try { karate.call('secret.feature') } catch (e) { m += e } try { karate.call('visible.feature') } catch (e) { m += e } throw m
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        String xml = Files.readString(reportDir.resolve("junit-xml/combines.xml"));
        assertFalse(xml.contains("top-secret"), xml);
        assertTrue(xml.contains(ScenarioResult.SUPPRESSED_FAILURE_MESSAGE), xml);
        assertTrue(xml.contains("visible-reason"),
                "the hidden callee's part of the caller's error is redacted, the visible one's is not:\n" + xml);
    }

    @Test
    void aSoftFailureTheCallersErrorDoesNotQuoteIsKept() throws Exception {
        Files.writeString(tempDir.resolve("soft.feature"), """
            Feature: soft
              Scenario: two soft failures
                * configure continueOnStepFailure = true
                * match 'first' == 'first-' + 'reason'
                * match 'second' == 'second-' + 'reason'
            """);
        Path feature = tempDir.resolve("softcaller.feature");
        Files.writeString(feature, """
            Feature: soft caller
              Scenario: outer
                * def result = call read('soft.feature')
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        String xml = Files.readString(reportDir.resolve("junit-xml/softcaller.xml"));
        String body = xml.substring(xml.indexOf("<failure"), xml.indexOf("</failure>"));
        body = body.substring(body.indexOf('>'));
        assertTrue(body.contains("second-reason"), "the second failure has an account of its own:\n" + xml);
        assertEquals(body.indexOf("first-reason"), body.lastIndexOf("first-reason"),
                "the first, which the caller's error quotes, is written once:\n" + xml);
    }

    @Test
    void theOutputMaskSeesAValueWholeBeforeCharactersXmlCannotCarryAreDropped() throws Exception {
        // the mask matches a value as the format escapes it; dropping its control character
        // first would leave a form the mask does not know, and the value in the file
        String secret = "Kx7" + (char) 1 + "Zv9";
        Path feature = tempDir.resolve("masked.feature");
        Files.writeString(feature, """
            Feature: masked
              Scenario: a value with a control character
                * def pw = 'Kx7' + String.fromCharCode(1) + 'Zv9'
                * print 'sent', pw
                * match pw == 'not it'
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.builder()
                .path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputMask(s -> s.replace(secret, "MASKED"))
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        Path xmlPath = reportDir.resolve("junit-xml/masked.xml");
        String xml = Files.readString(xmlPath);
        assertFalse(xml.contains("Kx7Zv9"), xml);
        assertFalse(xml.contains(secret), xml);
        assertTrue(xml.contains("actual: &apos;MASKED&apos;"), "the failure's value:\n" + xml);
        assertTrue(xml.contains("sent MASKED"), "the step log's value:\n" + xml);
        assertDoesNotThrow(() -> DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlPath.toFile()), xml);
    }

    @Test
    void charactersXmlCannotCarryAreDropped() throws Exception {
        Path feature = tempDir.resolve("control.feature");
        Files.writeString(feature, """
            Feature: control characters
              Scenario: vertical tab
                * def vt = String.fromCharCode(11)
                * karate.log('before' + vt + 'after')
                * match 'x' + vt == 'y'
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        Path xmlPath = reportDir.resolve("junit-xml/control.xml");
        assertDoesNotThrow(() -> DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlPath.toFile()),
                Files.readString(xmlPath));
        assertTrue(Files.readString(xmlPath).contains("beforeafter"));
    }

    @Test
    void testJunitXmlEscapesSpecialCharacters() throws Exception {
        Path feature = tempDir.resolve("special.feature");
        Files.writeString(feature, """
            Feature: Test with <special> & "characters"

            Scenario: Test with 'quotes'
            * def a = 1
            * match a == 1
            """);

        Path reportDir = tempDir.resolve("reports");

        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        Path xmlPath = reportDir.resolve("junit-xml/special.xml");
        String xml = Files.readString(xmlPath);

        // Verify special characters are escaped
        assertTrue(xml.contains("&lt;special&gt;"));
        assertTrue(xml.contains("&amp;"));
        assertTrue(xml.contains("&quot;characters&quot;"));
        assertTrue(xml.contains("&apos;quotes&apos;"));
    }

    @Test
    void testJunitXmlNotGeneratedByDefault() throws Exception {
        Path feature = tempDir.resolve("nojunit.feature");
        Files.writeString(feature, """
            Feature: No JUnit
            Scenario: Test
            * def a = 1
            """);

        Path reportDir = tempDir.resolve("reports");

        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputConsoleSummary(false)
                .parallel(1);

        // JUnit XML should NOT exist by default (per-feature file)
        assertFalse(Files.exists(reportDir.resolve("junit-xml/nojunit.xml")),
                "JUnit XML file should not exist when outputJunitXml is false");
    }

    @Test
    void testJunitXmlWithTags() throws Exception {
        Path feature = tempDir.resolve("tagged.feature");
        Files.writeString(feature, """
            @feature-tag
            Feature: Tagged Feature

            @smoke @api
            Scenario: Tagged scenario
            * def a = 1
            * match a == 1
            """);

        Path reportDir = tempDir.resolve("reports");

        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        Path xmlPath = reportDir.resolve("junit-xml/tagged.xml");
        String xml = Files.readString(xmlPath);

        // Plain tags are aggregated into a single <property name="tags" value="@a,@b"/>
        // (Xray-style convention). Feature-level tags are inherited.
        assertTrue(xml.contains("<properties>"));
        assertTrue(xml.contains("<property name=\"tags\" value=\"@feature-tag,@smoke,@api\"/>"));
        assertTrue(xml.contains("</properties>"));
    }

    @Test
    void testJunitXmlKeyValueTagsAsNamedProperties() throws Exception {
        // Xray (and other CI tools) key on the property *name*, so `@key=v1,v2` must map to
        // <property name="key" value="v1,v2"/> instead of the generic `name="tag"` form.
        Path feature = tempDir.resolve("xray.feature");
        Files.writeString(feature, """
            Feature: Xray Compatible

            @smoke
            @requirements=REQ-1,REQ-2
            @owner=alice
            Scenario: Tagged scenario
            * def a = 1
            * match a == 1
            """);

        Path reportDir = tempDir.resolve("reports");

        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        Path xmlPath = reportDir.resolve("junit-xml/xray.xml");
        String xml = Files.readString(xmlPath);

        assertTrue(xml.contains("<property name=\"requirements\" value=\"REQ-1,REQ-2\"/>"),
                "key=value tag should map to a named property (v1 parity for Xray)");
        assertTrue(xml.contains("<property name=\"owner\" value=\"alice\"/>"),
                "single-value key=value tag should also map to a named property");
        assertTrue(xml.contains("<property name=\"tags\" value=\"@smoke\"/>"),
                "plain tags should aggregate under name=\"tags\" (Xray convention)");
    }

    @Test
    void testJunitXmlStripsAnsiEscapeCodes() throws Exception {
        // step logs can contain raw ANSI codes (from HttpLogger) which break CI parsers
        // build ANSI at runtime via String.fromCharCode so the feature source has no ESC bytes
        // (if ESC were in the step text itself it'd leak into the XML regardless of log stripping)
        Path feature = tempDir.resolve("ansi.feature");
        Files.writeString(feature, """
            Feature: ANSI Test

            Scenario: With ANSI
            * def esc = String.fromCharCode(27)
            * karate.log(esc + '[31mRED-LOG' + esc + '[0m ok')
            """);

        Path reportDir = tempDir.resolve("reports");

        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        Path xmlPath = reportDir.resolve("junit-xml/ansi.xml");
        String xml = Files.readString(xmlPath);

        String esc = String.valueOf((char) 27);
        assertTrue(xml.contains("RED-LOG"), "log content should be retained");
        assertFalse(xml.contains(esc), "XML should not contain ANSI escape codes");
    }

    @Test
    void testJunitXmlWithStepLogs() throws Exception {
        Path feature = tempDir.resolve("logs.feature");
        Files.writeString(feature, """
            Feature: Step Logs

            Scenario: With print
            * def a = 1
            * print 'hello world'
            * match a == 1
            """);

        Path reportDir = tempDir.resolve("reports");

        Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        Path xmlPath = reportDir.resolve("junit-xml/logs.xml");
        String xml = Files.readString(xmlPath);

        // Verify step logs in system-out
        assertTrue(xml.contains("<system-out>"));
        assertTrue(xml.contains("a = 1"), "Should contain step text");
        // print step logs appear as actual content, not keyword
        assertTrue(xml.contains("hello world"), "Should contain print output");
        assertTrue(xml.contains("</system-out>"), "XML should contain </system-out>");
    }

    @Test
    void testJunitXmlWithSyntheticStep() throws Exception {
        // synthetic step results (null Step) — produced by @fail tag, lifecycle hooks,
        // and scenario init failures — used to NPE in appendStepLogs and silently drop
        // the entire feature's XML file.
        Path feature = tempDir.resolve("synthetic.feature");
        Files.writeString(feature, """
            Feature: Synthetic Step

            @fail
            Scenario: failing scenario expected to fail
            * def a = 1
            * match a == 999
            """);

        Path reportDir = tempDir.resolve("reports");

        SuiteResult result = Runner.path(feature.toString())
                .workingDir(tempDir)
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        // @fail flips: original FAIL becomes PASS at scenario level
        assertTrue(result.isPassed());

        Path xmlPath = reportDir.resolve("junit-xml/synthetic.xml");
        assertTrue(Files.exists(xmlPath), "JUnit XML must still be written when synthetic steps are present");

        String xml = Files.readString(xmlPath);
        assertTrue(xml.contains("<testsuite"));
        assertTrue(xml.contains("name=\"failing scenario expected to fail\""));
        // synthetic step renders as "* <description>" — no NPE, no orphan empty-prefix lines
        assertTrue(xml.toLowerCase().contains("expect test to fail"),
                "synthetic step description should appear in system-out");
    }

    @Test
    void aSyntheticStepRendersItsTextAndKeepsItsLog() throws Exception {
        // A synthetic step keeps display text and log separate, so both belong in system-out —
        // the text as the "* ..." step line, the log as its output underneath.
        Path configJs = tempDir.resolve("karate-config.js");
        Files.writeString(configJs, """
            function fn() {
                karate.log('some config-time chatter');
                throw 'config is broken';
            }
            """);

        Path feature = tempDir.resolve("synthname.feature");
        Files.writeString(feature, """
            Feature: Synthetic step naming
            Scenario: never runs
            * def a = 1
            """);

        Path reportDir = tempDir.resolve("reports");
        Runner.builder()
                .path(feature.toString())
                .workingDir(tempDir)
                .configDir(configJs.toString())
                .outputDir(reportDir)
                .outputJunitXml(true)
                .outputConsoleSummary(false)
                .parallel(1);

        String xml = Files.readString(reportDir.resolve("junit-xml/synthname.xml"));
        assertTrue(xml.contains("* karate-config.js failed"),
                "synthetic step should render its display text as the step line:\n" + xml);
        assertTrue(xml.contains("config is broken"), "the error itself is still reported:\n" + xml);
        assertTrue(xml.contains("some config-time chatter"),
                "the step's log is separate content and must still be emitted:\n" + xml);
    }

}
