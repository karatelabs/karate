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

import io.karatelabs.gherkin.Scenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link Runner.Builder#scenarioFilter}: a top-level scenario runs only if the filter accepts it, an Outline's
 * example being offered before it runs — a dynamic table's too, whose rows share the table's line.
 */
class ScenarioFilterTest {

    @TempDir
    Path tempDir;

    static final String SETUP_RAN = "scenario.filter.test.setup.ran";

    /** The example at {@code index} of any table, a dynamic table being accepted so that its rows are offered. */
    private static Predicate<Scenario> example(int index) {
        return s -> s.getExampleIndex() == index || s.isDynamic() && s.getExampleIndex() < 0;
    }

    private List<String> ran(Predicate<Scenario> filter) throws Exception {
        Path feature = tempDir.resolve("outlines.feature");
        Files.writeString(feature, """
                Feature: outlines

                @setup
                Scenario: rows
                * eval java.lang.System.setProperty('scenario.filter.test.setup.ran', 'true')
                * def data = [{ n: 1 }, { n: 2 }, { n: 3 }]

                Scenario Outline: generated <n>
                * call read('called.feature')

                Examples:
                | karate.setup().data |

                Scenario Outline: written <n>
                * def a = <n>

                Examples:
                | n |
                | 1 |
                | 2 |
                """);
        Files.writeString(tempDir.resolve("called.feature"), """
                Feature: called

                Scenario: one
                * def b = 1

                Scenario: two
                * def c = 2
                """);
        System.clearProperty(SETUP_RAN);
        Runner.Builder builder = Runner.path(feature.toString()).workingDir(tempDir).outputDir(tempDir.resolve("out"))
                .outputHtmlReport(false).outputConsoleSummary(false);
        if (filter != null) {
            builder.scenarioFilter(filter);
        }
        SuiteResult result = builder.parallel(1);
        assertEquals(0, result.getScenarioFailedCount(), result.getErrors().toString());
        return result.getFeatureResults().getFirst().getScenarioResults().stream().map(r -> r.getScenario().getName()).toList();
    }

    @Test
    void withNoFilterEveryExampleRuns() throws Exception {
        assertEquals(List.of("generated 1", "generated 2", "generated 3", "written 1", "written 2"), ran(null));
    }

    @Test
    void aFilterOnTheExampleIndexRunsThatRowAloneOfAGeneratedTableAndAWrittenOne() throws Exception {
        assertEquals(List.of("generated 2", "written 2"), ran(example(1)));
        assertEquals(List.of("generated 3"), ran(example(2)));
    }

    @Test
    void aGeneratedTableTheFilterRefusesIsNeverEvaluated() throws Exception {
        assertEquals(List.of("written 2"), ran(s -> s.getExampleIndex() == 1));
        assertNull(System.getProperty(SETUP_RAN), "the table's expression calls the setup scenario");
        assertEquals(List.of("generated 2", "written 2"), ran(example(1)));
        assertEquals("true", System.getProperty(SETUP_RAN));
    }

    @Test
    void aCalledFeaturesScenariosAreNotOffered() throws Exception {
        // the called feature's two scenarios have no example index: were they offered, the call would select none
        assertEquals(List.of("generated 1", "written 1"), ran(example(0)));
        assertEquals(List.of(), ran(s -> false));
    }
}
