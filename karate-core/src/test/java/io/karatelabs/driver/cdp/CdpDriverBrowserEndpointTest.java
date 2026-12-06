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

import io.karatelabs.http.HttpResponse;
import io.karatelabs.http.HttpServer;
import io.karatelabs.http.WsConnection;
import net.minidev.json.JSONValue;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A browser-level endpoint ({@code /devtools/browser/<id>}, also what hosted CDP providers
 * hand out) answers only browser-scoped domains on its root session, like Chrome does.
 */
class CdpDriverBrowserEndpointTest {

    private static final String SESSION = "S1";

    private final List<Map<String, Object>> received = Collections.synchronizedList(new ArrayList<>());

    @Test
    void browserLevelEndpointDrivesAnAttachedPageSession() {
        HttpServer server = HttpServer.builder()
                .port(0)
                .handler(request -> HttpResponse.text(404, ""))
                .wsHandler((request, connection) -> connection.onMessage(text -> reply(connection, text)))
                .start();
        CdpDriver driver = null;
        try {
            String url = "ws://127.0.0.1:" + server.getPort() + "/devtools/browser/fake";
            driver = CdpDriver.connect(url, CdpDriverOptions.builder().timeout(2000).build());
            assertEquals(List.of(SESSION), sessionsOf("Page.enable"));
            assertEquals(List.of(SESSION), sessionsOf("Runtime.enable"));
            assertEquals(List.of("T1"), driver.getPages());
        } finally {
            if (driver != null) {
                driver.quit();
            }
            server.stop();
        }
    }

    private List<Object> sessionsOf(String method) {
        List<Object> sessions = new ArrayList<>();
        synchronized (received) {
            for (Map<String, Object> message : received) {
                if (method.equals(message.get("method"))) {
                    sessions.add(message.get("sessionId"));
                }
            }
        }
        return sessions;
    }

    @SuppressWarnings("unchecked")
    private void reply(WsConnection connection, String text) {
        Map<String, Object> message = (Map<String, Object>) JSONValue.parse(text);
        received.add(message);
        String method = (String) message.get("method");
        Object sessionId = message.get("sessionId");
        Map<String, Object> response = new HashMap<>();
        response.put("id", message.get("id"));
        if (sessionId != null) {
            response.put("sessionId", sessionId);
        }
        Map<String, Object> event = null;
        if (sessionId == null) {
            switch (method) {
                case "Target.getTargets" -> response.put("result", Map.of("targetInfos", List.of(
                        Map.of("targetId", "T1", "type", "page", "url", "about:blank", "browserContextId", "C1"))));
                case "Target.attachToTarget" -> response.put("result", Map.of("sessionId", SESSION));
                default -> {
                    if (method.startsWith("Target.") || method.startsWith("Browser.")) {
                        response.put("result", Map.of());
                    } else {
                        response.put("error", Map.of("code", -32601, "message", "'" + method + "' wasn't found"));
                    }
                }
            }
        } else {
            switch (method) {
                case "Page.getFrameTree" -> response.put("result",
                        Map.of("frameTree", Map.of("frame", Map.of("id", "F1", "loaderId", "L1"))));
                case "Runtime.evaluate" -> response.put("result",
                        Map.of("result", Map.of("type", "string", "value", "complete")));
                case "Runtime.enable" -> {
                    response.put("result", Map.of());
                    event = Map.of("method", "Runtime.executionContextCreated", "sessionId", sessionId,
                            "params", Map.of("context", Map.of("id", 7,
                                    "auxData", Map.of("frameId", "F1", "isDefault", true))));
                }
                default -> response.put("result", Map.of());
            }
        }
        connection.send(JSONValue.toJSONString(response));
        if (event != null) {
            connection.send(JSONValue.toJSONString(event));
        }
    }

}
