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
package io.karatelabs.driver.cdp;

import io.karatelabs.driver.DriverException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A browser-level endpoint ({@code /devtools/browser/<id>}, also what hosted CDP providers
 * hand out) answers only browser-scoped domains on its root session, like Chrome does.
 */
class CdpDriverBrowserEndpointTest {

    private static final String SESSION = "S1";
    private static final String BROWSER = "/devtools/browser/fake";

    private final FakeCdpBrowser browser = new FakeCdpBrowser();
    private CdpDriver driver;

    @AfterEach
    void stop() {
        if (driver != null) {
            driver.quit();
        }
        browser.close();
    }

    private static CdpDriverOptions options(int timeout) {
        return CdpDriverOptions.builder().timeout(timeout).build();
    }

    @Test
    void browserLevelEndpointDrivesAnAttachedPageSession() {
        String url = browser.page("T1").start() + BROWSER;
        driver = CdpDriver.connect(url, options(2000));
        assertEquals(List.of(SESSION), browser.sessionsOf("Page.enable"));
        assertEquals(List.of(SESSION), browser.sessionsOf("Runtime.enable"));
        assertEquals(List.of("T1"), driver.getPages());
        assertTrue(browser.answered("T1").contains("Page.enable"), "answered: " + browser.answered("T1"));
        driver.quit();
        assertEquals(List.of(BROWSER), browser.sockets());
        assertEquals(Map.of("T1", FakeCdpBrowser.DEFAULT_CONTEXT), browser.targets());
    }

    @Test
    void blankTabOpenedOnABrowserWithNoPageIsClosedOnQuit() {
        driver = CdpDriver.connect(browser.start() + BROWSER, options(2000));
        Set<String> opened = browser.targets().keySet();
        assertEquals(1, opened.size(), "opened: " + opened);
        String tab = opened.iterator().next();
        assertTrue(browser.answered(tab).contains("Page.enable"), "answered: " + browser.answered(tab));
        driver.quit();
        assertEquals(Map.of(), browser.targets());
        assertEquals(List.of(BROWSER), browser.sockets());
    }

    @Test
    void tabThatReplacesAClosedOwnTabIsClosedOnQuit() {
        driver = CdpDriver.connect(browser.start() + BROWSER, options(2000));
        String first = browser.targets().keySet().iterator().next();
        driver.close();
        Set<String> open = browser.targets().keySet();
        assertEquals(1, open.size(), "open: " + open);
        String replacement = open.iterator().next();
        assertNotEquals(first, replacement);
        assertTrue(browser.answered(replacement).contains("Page.enable"), "answered: " + browser.answered(replacement));
        driver.quit();
        assertEquals(Map.of(), browser.targets());
    }

    @Test
    void pageEndpointThatFailsItsFrameTreeIsNotSwappedForAnotherPage() {
        browser.frameTreeError = Map.of("code", -32000, "message", "Internal error");
        String url = browser.page("T1").page("T2").start() + "/devtools/page/T2";
        driver = CdpDriver.connect(url, options(1000));
        assertEquals(List.of(), browser.received("Target.attachToTarget"));
        assertEquals(List.of(), browser.answered("T1"));
        assertTrue(browser.answered("T2").contains("Page.enable"), "answered: " + browser.answered("T2"));
    }

    @Test
    void pageEndpointNamedByItsUrlIsNotSwappedWhenItHasNoPageDomain() {
        browser.frameTreeError = Map.of("code", -32601, "message", "'Page.getFrameTree' wasn't found");
        String url = browser.page("T1").page("T2").start() + "/devtools/page/T2";
        driver = CdpDriver.connect(url, options(1000));
        assertEquals(List.of(), browser.received("Target.attachToTarget"));
        assertEquals(List.of(), browser.answered("T1"));
        assertTrue(browser.answered("T2").contains("Page.enable"), "answered: " + browser.answered("T2"));
    }

    @Test
    void pageEndpointWithAQueryStringStillNamesItsPage() {
        String url = browser.page("T1").page("T2").start() + "/devtools/page/T2?token=abc";
        driver = CdpDriver.connect(url, options(2000));
        assertEquals(List.of("T1", "T2"), driver.getPages());
        driver.close();
        assertEquals(Set.of("T1"), browser.targets().keySet());
    }

    @Test
    void driverThatFailsToInitializeClosesItsTabAndItsSocket() throws Exception {
        browser.refuseAttach = true;
        String url = browser.start() + BROWSER;
        int active = activeDrivers();
        assertThrows(DriverException.class, () -> CdpDriver.connect(url, options(2000)));
        for (int i = 0; i < 200 && browser.openSockets() > 0; i++) {
            Thread.sleep(10);
        }
        assertAll(
                () -> assertEquals(1, browser.received("Target.createTarget").size()),
                () -> assertEquals(Map.of(), browser.targets(), "tabs left open"),
                () -> assertEquals(0, browser.openSockets(), "sockets left open"),
                () -> assertEquals(active, activeDrivers(), "drivers registered"));
    }

    private static int activeDrivers() throws Exception {
        Field active = CdpDriver.class.getDeclaredField("ACTIVE");
        active.setAccessible(true);
        return ((Set<?>) active.get(null)).size();
    }

}
