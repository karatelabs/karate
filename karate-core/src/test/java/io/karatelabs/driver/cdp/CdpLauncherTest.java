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

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CdpLauncherTest {

    @Test
    void testDefaultPathsMac() {
        assertEquals("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                CdpLauncher.DEFAULT_PATH_MAC);
    }

    @Test
    void testDefaultPathsWindows() {
        assertEquals("C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
                CdpLauncher.DEFAULT_PATH_WIN64);
        assertEquals("C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
                CdpLauncher.DEFAULT_PATH_WIN32);
    }

    @Test
    void windowsTakesChromeWhereInstalledElseTheEdgeEveryWindowsShips() {
        String edge = CdpLauncher.DEFAULT_PATH_WIN_EDGE;
        assertEquals("C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", edge);
        assertEquals(CdpLauncher.DEFAULT_PATH_WIN64, CdpLauncher.windowsPath(p -> true));
        assertEquals(CdpLauncher.DEFAULT_PATH_WIN32, CdpLauncher.windowsPath(p -> p.equals(CdpLauncher.DEFAULT_PATH_WIN32) || p.equals(edge)));
        assertEquals(edge, CdpLauncher.windowsPath(p -> p.equals(edge)));
        assertEquals(CdpLauncher.DEFAULT_PATH_WIN32, CdpLauncher.windowsPath(p -> false), "none installed: the message names Chrome's path");
    }

    @Test
    void testDefaultPathsLinux() {
        assertEquals("/usr/bin/google-chrome",
                CdpLauncher.DEFAULT_PATH_LINUX);
    }

    @Test
    void theLaunchOpensAPageSoAHeadlessShellHasATarget() {
        // chrome-headless-shell opens no tab without a URL argument, so the launch would wait for a target forever
        List<String> args = CdpLauncher.buildArgs("chrome", 9222, CdpDriverOptions.builder().headless(true).build());
        assertEquals("about:blank", args.get(args.size() - 1));
        List<String> own = CdpLauncher.buildArgs("chrome", 9222, CdpDriverOptions.builder().addOptions(List.of("https://example.com")).build());
        assertEquals(List.of("https://example.com"), own.stream().filter(a -> !a.startsWith("-")).skip(1).toList());
    }

}
