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
package io.karatelabs.driver;

import io.karatelabs.core.ScenarioRuntime;
import io.karatelabs.core.TestUtils;
import io.karatelabs.driver.cdp.CdpDriver;
import io.karatelabs.driver.cdp.FakeCdpBrowser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pooled drivers on one browser-level endpoint — a local {@code /devtools/browser/<id>} or a
 * hosted {@code wss://host/any/path?token=...} with no per-page endpoints — each get their own
 * page in their own browser context, driven over the endpoint exactly as given.
 */
class PooledDriverBrowserEndpointTest {

    private static final String DEFAULT_CONTEXT = FakeCdpBrowser.DEFAULT_CONTEXT;
    private static final Map<String, String> ONLY_T0 = Map.of("T0", DEFAULT_CONTEXT);

    private final FakeCdpBrowser browser = new FakeCdpBrowser().page("T0");

    @AfterEach
    void stop() {
        browser.close();
    }

    @Test
    void browserUrlKeepsItsQueryString() {
        String url = browser.start() + "/devtools/browser/fake?token=abc";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        driver.quit();
        assertEquals(List.of("/devtools/browser/fake?token=abc"), browser.sockets());
    }

    @Test
    void pooledDriversOnOneBrowserEndpointGetTheirOwnPageAndContext() {
        String url = browser.start() + "/some/path?token=abc";
        PooledDriverProvider pool = new PooledDriverProvider(2);
        Driver first = pool.createDriver(config(url));
        Driver second = pool.createDriver(config(url));
        Set<String> contexts = assertOwnPages(2, true);
        first.quit();
        second.quit();
        assertEquals(contexts, new HashSet<>(browser.paramsOf("Target.disposeBrowserContext", "browserContextId")));
        assertEquals(List.of("T0"), new ArrayList<>(browser.targets().keySet()));
        assertEquals(Set.of(), browser.contexts());
        assertEquals(List.of("/some/path?token=abc", "/some/path?token=abc"), browser.sockets());
    }

    @Test
    void browserUrlWithAPagePathInItsQueryStillGetsEachDriverItsOwnContext() {
        String url = browser.start() + "/some/path?token=abc&from=/devtools/page/T0";
        PooledDriverProvider pool = new PooledDriverProvider(2);
        Driver first = pool.createDriver(config(url));
        Driver second = pool.createDriver(config(url));
        assertOwnPages(2, true);
        first.quit();
        second.quit();
        assertEquals(ONLY_T0, browser.targets());
        assertEquals(Set.of(), browser.contexts());
    }

    @Test
    void browserUrlWithAPagePathInsideItsPathStillGetsEachDriverItsOwnContext() {
        String url = browser.start() + "/relay/devtools/page/account/cdp?token=abc";
        PooledDriverProvider pool = new PooledDriverProvider(2);
        Driver first = pool.createDriver(config(url));
        Driver second = pool.createDriver(config(url));
        assertOwnPages(2, true);
        first.quit();
        second.quit();
        assertEquals(ONLY_T0, browser.targets());
        assertEquals(Set.of(), browser.contexts());
    }

    @Test
    void browserRefusingNewContextsStillGivesEachDriverItsOwnPage() {
        browser.refuseContexts = true;
        String url = browser.start() + "/some/path?token=abc";
        PooledDriverProvider pool = new PooledDriverProvider(2);
        Driver first = pool.createDriver(config(url));
        Driver second = pool.createDriver(config(url));
        assertOwnPages(2, false);
        List<Object> attached = browser.paramsOf("Target.attachToTarget", "targetId");
        first.quit();
        second.quit();
        assertEquals(new HashSet<>(attached), new HashSet<>(browser.paramsOf("Target.closeTarget", "targetId")));
        assertEquals(List.of("T0"), new ArrayList<>(browser.targets().keySet()));
        assertEquals(2, browser.sockets().size());
    }

    @Test
    void pageEndpointAtACustomPathIsDrivenAsGiven() {
        String url = browser.pageEndpoint("/session", "T0").start() + "/session?token=abc";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        assertEquals(List.of(), browser.received("Target.createBrowserContext"));
        assertEquals(List.of(), browser.received("Target.createTarget"));
        assertEquals(List.of(), browser.received("Target.attachToTarget"));
        assertEquals(Collections.singletonList(null), browser.sessionsOf("Page.enable"));
        assertTrue(browser.answered("T0").contains("Page.enable"), "answered: " + browser.answered("T0"));
        driver.quit();
        assertEquals(ONLY_T0, browser.targets());
        assertEquals(List.of("/session?token=abc"), browser.sockets());
    }

    @Test
    void pageEndpointWithABrowserPathInsideItsPathIsDrivenAsGiven() {
        String url = browser.pageEndpoint("/relay/devtools/browser/main", "T0").start() + "/relay/devtools/browser/main";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        assertEquals(List.of(), browser.received("Target.createBrowserContext"));
        assertEquals(List.of(), browser.received("Target.createTarget"));
        assertTrue(browser.answered("T0").contains("Page.enable"), "answered: " + browser.answered("T0"));
        driver.quit();
        assertEquals(ONLY_T0, browser.targets());
    }

    @Test
    void pageEndpointAtACustomPathIsAskedOnlyOnceWhatItIs() {
        browser.frameTreeError = Map.of("code", -32601, "message", "'Page.getFrameTree' wasn't found");
        browser.frameTreesBeforeError = 1;
        String url = browser.page("T1").pageEndpoint("/session", "T1").start() + "/session?token=abc";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        assertEquals(Collections.singletonList(null), browser.sessionsOf("Page.getFrameTree"));
        assertEquals(List.of(), browser.received("Target.attachToTarget"));
        assertEquals(List.of(), browser.received("Target.createBrowserContext"));
        assertEquals(List.of(), browser.answered("T0"));
        assertTrue(browser.answered("T1").contains("Page.enable"), "answered: " + browser.answered("T1"));
        driver.quit();
    }

    @Test
    void quitSpendsOneDisposalBoundOnAllTheTabsItOwns() {
        browser.refuseContexts = true;
        browser.refuseCloseTarget = true;
        String url = browser.start() + "/some/path?token=abc";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        driver.close();
        assertEquals(3, browser.targets().size(), "open: " + browser.targets());
        browser.stallCloseTarget = true;
        long start = System.nanoTime();
        driver.quit();
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis < 8000, "quit took " + millis + "ms");
    }

    @Test
    void lastTabCloseKeepsAPooledDriverInItsOwnContext() {
        String url = browser.start() + "/some/path?token=abc";
        ScenarioRuntime runtime = TestUtils.run("* def a = 1");
        PooledDriverProvider pool = new PooledDriverProvider(1);
        Driver driver = pool.acquire(runtime, config(url));
        String context = browser.contexts().iterator().next();
        driver.close();
        Map<String, String> afterClose = browser.targets();
        pool.release(runtime, driver);
        Driver reacquired = pool.acquire(runtime, config(url));
        pool.release(runtime, reacquired);
        pool.shutdown();
        assertAll(
                () -> assertSame(driver, reacquired),
                () -> assertEquals(Set.of(DEFAULT_CONTEXT, context), new HashSet<>(afterClose.values()), "after close: " + afterClose),
                () -> assertEquals(2, afterClose.size(), "after close: " + afterClose),
                () -> assertEquals(List.of(context), browser.cookiesCleared()),
                () -> assertEquals(ONLY_T0, browser.targets()),
                () -> assertEquals(Set.of(), browser.contexts()),
                () -> assertEquals(1, browser.sockets().size()));
    }

    @Test
    void lastTabCloseInASharedContextNeverTakesAnotherDriversTab() {
        browser.refuseContexts = true;
        String url = browser.start() + "/some/path?token=abc";
        PooledDriverProvider pool = new PooledDriverProvider(2);
        Driver first = pool.createDriver(config(url));
        Driver second = pool.createDriver(config(url));
        List<Object> own = browser.paramsOf("Target.attachToTarget", "targetId");
        first.close();
        List<Object> attached = browser.paramsOf("Target.attachToTarget", "targetId");
        Map<String, String> afterClose = browser.targets();
        first.quit();
        second.quit();
        assertAll(
                () -> assertEquals(3, attached.size(), "attached: " + attached),
                () -> assertFalse(attached.subList(2, attached.size()).contains("T0"), "took the pre-existing page: " + attached),
                () -> assertFalse(attached.subList(2, attached.size()).contains(own.get(1)), "took a sibling's page: " + attached),
                () -> assertEquals(3, afterClose.size(), "after close: " + afterClose),
                () -> assertEquals(ONLY_T0, browser.targets()));
    }

    @Test
    void ownContextIsDisposedByTheBrowserWhenTheConnectionDrops() throws Exception {
        String url = browser.start() + "/some/path?token=abc";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        assertEquals(List.of(true), browser.paramsOf("Target.createBrowserContext", "disposeOnDetach"));
        ((CdpDriver) driver).getCdpClient().close();
        for (int i = 0; i < 200 && !browser.contexts().isEmpty(); i++) {
            Thread.sleep(10);
        }
        assertEquals(Set.of(), browser.contexts());
        assertEquals(ONLY_T0, browser.targets());
        driver.quit();
    }

    @Test
    void browserRejectingDisposeOnDetachStillGivesTheDriverItsOwnContext() {
        browser.refuseDisposeOnDetach = true;
        String url = browser.start() + "/some/path?token=abc";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        assertEquals(Arrays.asList(true, null), browser.paramsOf("Target.createBrowserContext", "disposeOnDetach"));
        assertOwnPages(1, true);
        driver.quit();
        assertEquals(ONLY_T0, browser.targets());
        assertEquals(Set.of(), browser.contexts());
    }

    /**
     * Each driver attached once, to a page no other driver has and that was not there before,
     * and that page has answered a page-domain command.
     *
     * @return the browser contexts of those pages
     */
    private Set<String> assertOwnPages(int drivers, boolean ownContexts) {
        List<Object> attached = browser.paramsOf("Target.attachToTarget", "targetId");
        assertEquals(drivers, attached.size(), "attached: " + attached);
        assertEquals(drivers, new HashSet<>(attached).size(), "attached: " + attached);
        assertFalse(attached.contains("T0"), "drove the pre-existing page: " + attached);
        Map<String, String> targets = browser.targets();
        Set<String> contexts = new HashSet<>();
        for (Object targetId : attached) {
            contexts.add(targets.get(targetId));
            List<String> answered = browser.answered((String) targetId);
            assertTrue(answered.contains("Page.enable"), targetId + " answered: " + answered);
        }
        if (ownContexts) {
            assertEquals(drivers, contexts.size(), "contexts: " + contexts);
            assertFalse(contexts.contains(DEFAULT_CONTEXT));
        } else {
            assertEquals(Set.of(DEFAULT_CONTEXT), contexts);
        }
        return contexts;
    }

    private static Map<String, Object> config(String url) {
        return Map.of("webSocketUrl", url, "timeout", 2000);
    }

}
