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

import io.karatelabs.driver.PooledDriverProvider;
import io.karatelabs.driver.w3c.W3cBrowserType;
import io.karatelabs.js.Engine;
import io.karatelabs.markup.Markup;
import io.karatelabs.markup.RootResourceResolver;
import io.karatelabs.output.Console;
import io.karatelabs.test.LogSilencer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Saudi Arabic formats %d with Arabic-Indic digits. Numbers that Karate writes for a program or a
 * report must not depend on that.
 */
class ArabicLocaleTest {

    private Locale savedLocale;

    @BeforeEach
    void setArabic() {
        savedLocale = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("ar-SA"));
    }

    @AfterEach
    void restore() {
        Locale.setDefault(savedLocale);
    }

    @Test
    void fakerZipCodesAndPhoneNumbersAreAscii() {
        assertPassed(run("""
            * match karate.faker.zipCode() == '#regex [0-9]{5}'
            * match karate.faker.phoneNumber() == '#regex [+]1-555-[0-9]{3}-[0-9]{4}'
            """));
    }

    @Test
    void webDriverPortArgumentIsAscii() {
        assertEquals("--port=4444", W3cBrowserType.GECKODRIVER.formatPortArg(4444));
    }

    @Test
    void driverPoolStatsAreAscii() {
        assertEquals("PooledDriverProvider[size=2, created=0, available=0, assigned=0]",
                new PooledDriverProvider(2).getStats());
    }

    @Test
    void templateErrorLineNumbersAreAscii() {
        Markup markup = Markup.init(new Engine(), new RootResourceResolver("classpath:markup"));
        String template = "<div>\n<span th:text=\"missing.foo\">test</span>\n</div>";
        RuntimeException e = LogSilencer.silenced(Markup.class, () ->
                assertThrows(RuntimeException.class, () -> markup.processString(template, null)));
        assertTrue(e.getMessage().contains("> 2 | <span"), e.getMessage());
    }

    @Test
    void embedFileNamesAreAscii(@TempDir Path dir) throws Exception {
        Path feature = dir.resolve("embed.feature");
        Files.writeString(feature, """
            Feature: embed

            Scenario: one
            * karate.embed('hello', 'text/plain', 'note')
            """);
        Runner.path(feature.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("reports"))
                .outputConsoleSummary(false)
                .parallel(1);
        try (Stream<Path> files = Files.list(dir.resolve("reports/embeds"))) {
            assertEquals(List.of("001_note.txt"), files.map(p -> p.getFileName().toString()).toList());
        }
    }

    @Test
    void summaryCountsAreAscii(@TempDir Path dir) throws Exception {
        Path feature = dir.resolve("one.feature");
        Files.writeString(feature, """
            Feature: one

            Scenario: one
            * def a = 1
            """);
        SuiteResult result = Runner.path(feature.toString())
                .workingDir(dir)
                .outputDir(dir.resolve("reports"))
                .outputConsoleSummary(false)
                .parallel(1);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        Console.setOutput(new PrintStream(captured, true, "UTF-8"));
        try {
            result.printSummary("test", 1);
        } finally {
            Console.setOutput(System.out);
        }
        String output = captured.toString("UTF-8");
        assertTrue(output.contains("features:    1 | passed:    1 |"), output);
        assertTrue(output.contains("scenarios:   1 | passed:    1 |"), output);
    }

}
