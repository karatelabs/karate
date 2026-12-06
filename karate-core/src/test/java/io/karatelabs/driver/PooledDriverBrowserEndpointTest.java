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

import io.karatelabs.http.HttpResponse;
import io.karatelabs.http.HttpServer;
import io.karatelabs.http.WsConnection;
import net.minidev.json.JSONValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

    private static final String DEFAULT_CONTEXT = "D";

    private final List<String> connections = Collections.synchronizedList(new ArrayList<>());
    private final List<Map<String, Object>> received = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, String> targets = Collections.synchronizedMap(new LinkedHashMap<>());
    private volatile boolean refuseContexts;
    private int counter;
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void browserUrlKeepsItsQueryString() {
        String url = start() + "/devtools/browser/fake?token=abc";
        Driver driver = new PooledDriverProvider(1).createDriver(config(url));
        driver.quit();
        assertFalse(connections.isEmpty());
        for (String connection : connections) {
            assertTrue(connection.endsWith("?token=abc"), "connected without the token: " + connection);
        }
    }

    @Test
    void pooledDriversOnOneBrowserEndpointGetTheirOwnPageAndContext() {
        String url = start() + "/some/path?token=abc";
        PooledDriverProvider pool = new PooledDriverProvider(2);
        Driver first = pool.createDriver(config(url));
        Driver second = pool.createDriver(config(url));
        List<Object> attached = paramsOf("Target.attachToTarget", "targetId");
        assertEquals(2, new HashSet<>(attached).size(), "attached: " + attached);
        assertFalse(attached.contains("T0"), "drove the pre-existing page: " + attached);
        Set<String> contexts = new HashSet<>();
        for (Object targetId : attached) {
            contexts.add(targets.get(targetId));
        }
        assertEquals(2, contexts.size(), "contexts: " + contexts);
        assertFalse(contexts.contains(DEFAULT_CONTEXT));
        first.quit();
        second.quit();
        assertEquals(contexts, new HashSet<>(paramsOf("Target.disposeBrowserContext", "browserContextId")));
        assertEquals(List.of("T0"), new ArrayList<>(targets.keySet()));
    }

    @Test
    void browserRefusingNewContextsStillGivesEachDriverItsOwnPage() {
        refuseContexts = true;
        String url = start() + "/some/path?token=abc";
        PooledDriverProvider pool = new PooledDriverProvider(2);
        Driver first = pool.createDriver(config(url));
        Driver second = pool.createDriver(config(url));
        List<Object> attached = paramsOf("Target.attachToTarget", "targetId");
        assertEquals(2, new HashSet<>(attached).size(), "attached: " + attached);
        assertFalse(attached.contains("T0"), "drove the pre-existing page: " + attached);
        first.quit();
        second.quit();
        assertEquals(new HashSet<>(attached), new HashSet<>(paramsOf("Target.closeTarget", "targetId")));
        assertEquals(List.of("T0"), new ArrayList<>(targets.keySet()));
    }

    private String start() {
        targets.put("T0", DEFAULT_CONTEXT);
        server = HttpServer.builder()
                .port(0)
                .handler(request -> HttpResponse.text(404, ""))
                .wsHandler((request, connection) -> {
                    String path = request.getPath();
                    Map<String, List<String>> params = request.getParams();
                    connections.add(path + (params == null || params.isEmpty() ? ""
                            : "?token=" + String.join(",", params.getOrDefault("token", List.of()))));
                    boolean pageEndpoint = path.startsWith("/devtools/page/");
                    connection.onMessage(text -> reply(connection, pageEndpoint, text));
                })
                .start();
        return "ws://127.0.0.1:" + server.getPort();
    }

    private static Map<String, Object> config(String url) {
        return Map.of("webSocketUrl", url, "timeout", 2000);
    }

    @SuppressWarnings("unchecked")
    private List<Object> paramsOf(String method, String param) {
        List<Object> values = new ArrayList<>();
        synchronized (received) {
            for (Map<String, Object> message : received) {
                if (method.equals(message.get("method"))) {
                    values.add(((Map<String, Object>) message.get("params")).get(param));
                }
            }
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    private synchronized void reply(WsConnection connection, boolean pageEndpoint, String text) {
        Map<String, Object> message = (Map<String, Object>) JSONValue.parse(text);
        received.add(message);
        String method = (String) message.get("method");
        Map<String, Object> params = (Map<String, Object>) message.getOrDefault("params", Map.of());
        Object sessionId = message.get("sessionId");
        Map<String, Object> response = new HashMap<>();
        response.put("id", message.get("id"));
        if (sessionId != null) {
            response.put("sessionId", sessionId);
        }
        Map<String, Object> event = null;
        if (sessionId == null && !pageEndpoint && !method.startsWith("Target.") && !method.startsWith("Browser.")) {
            response.put("error", Map.of("code", -32601, "message", "'" + method + "' wasn't found"));
        } else {
            switch (method) {
                case "Target.getTargets" -> {
                    List<Map<String, Object>> infos = new ArrayList<>();
                    targets.forEach((id, context) -> infos.add(Map.of("targetId", id, "type", "page",
                            "url", "about:blank", "browserContextId", context)));
                    response.put("result", Map.of("targetInfos", infos));
                }
                case "Target.createBrowserContext" -> {
                    if (refuseContexts) {
                        response.put("error", Map.of("code", -32000, "message", "Not allowed"));
                    } else {
                        response.put("result", Map.of("browserContextId", "C" + (++counter)));
                    }
                }
                case "Target.createTarget" -> {
                    String targetId = "T" + (++counter);
                    targets.put(targetId, (String) params.getOrDefault("browserContextId", DEFAULT_CONTEXT));
                    response.put("result", Map.of("targetId", targetId));
                }
                case "Target.attachToTarget" -> response.put("result", Map.of("sessionId", "S-" + params.get("targetId")));
                case "Target.closeTarget" -> {
                    targets.remove(params.get("targetId"));
                    response.put("result", Map.of("success", true));
                }
                case "Target.disposeBrowserContext" -> {
                    targets.values().removeIf(context -> context.equals(params.get("browserContextId")));
                    response.put("result", Map.of());
                }
                case "Page.getFrameTree" -> response.put("result",
                        Map.of("frameTree", Map.of("frame", Map.of("id", "F1", "loaderId", "L1"))));
                case "Runtime.evaluate" -> response.put("result",
                        Map.of("result", Map.of("type", "string", "value", "complete")));
                case "Runtime.enable" -> {
                    response.put("result", Map.of());
                    Map<String, Object> created = new HashMap<>();
                    created.put("method", "Runtime.executionContextCreated");
                    created.put("params", Map.of("context", Map.of("id", 7,
                            "auxData", Map.of("frameId", "F1", "isDefault", true))));
                    if (sessionId != null) {
                        created.put("sessionId", sessionId);
                    }
                    event = created;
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
