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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A browser's CDP endpoints, answering as Chrome does. A connection to
 * {@code /devtools/page/<id>}, or to a path given to {@link #pageEndpoint}, is that page's;
 * any other is browser-level, with only the Target and Browser domains on its root session.
 * A session answers only on the connection that attached it, while its target lives.
 */
public class FakeCdpBrowser implements AutoCloseable {

    public static final String DEFAULT_CONTEXT = "D";

    private static final String PAGE_PATH = "/devtools/page/";

    public volatile boolean refuseContexts;
    public volatile boolean refuseDisposeOnDetach;
    public volatile boolean refuseAttach;
    public volatile boolean refuseCloseTarget;
    // Target.closeTarget is never answered
    public volatile boolean stallCloseTarget;
    // a page endpoint's answer to Page.getFrameTree on its root session, in place of the
    // frame tree, once it has answered this many with one
    public volatile Map<String, Object> frameTreeError;
    public volatile int frameTreesBeforeError;

    private final Map<String, String> targets = new LinkedHashMap<>();
    private final Set<String> contexts = new LinkedHashSet<>();
    private final Map<String, String> pageEndpoints = new HashMap<>();
    private final Map<String, Session> sessions = new HashMap<>();
    private final List<Connection> connections = new ArrayList<>();
    private final List<Map<String, Object>> received = new ArrayList<>();
    private final List<String> answered = new ArrayList<>();
    private final List<String> cookiesCleared = new ArrayList<>();
    private int counter;
    private int rootFrameTrees;
    private HttpServer server;

    private static class Connection {
        final WsConnection ws;
        final String url;
        final String page;
        final Set<String> disposeOnDetach = new LinkedHashSet<>();
        boolean discover;
        boolean open = true;

        Connection(WsConnection ws, String url, String page) {
            this.ws = ws;
            this.url = url;
            this.page = page;
        }
    }

    private record Session(Connection connection, String target) {
    }

    /** A page that is open in the default context before any driver connects. */
    public synchronized FakeCdpBrowser page(String targetId) {
        targets.put(targetId, DEFAULT_CONTEXT);
        return this;
    }

    /** Serve a page's own endpoint at a path that does not name it. */
    public synchronized FakeCdpBrowser pageEndpoint(String path, String targetId) {
        pageEndpoints.put(path, targetId);
        return this;
    }

    /** @return the {@code ws://host:port} every endpoint path hangs off */
    public String start() {
        server = HttpServer.builder()
                .port(0)
                .handler(request -> HttpResponse.text(404, ""))
                .wsHandler((request, ws) -> {
                    String path = request.getPath();
                    String page = path.startsWith(PAGE_PATH) ? path.substring(PAGE_PATH.length()) : pageEndpoints.get(path);
                    Connection connection = new Connection(ws, request.getPathRaw(), page);
                    synchronized (this) {
                        connections.add(connection);
                    }
                    ws.onMessage(text -> reply(connection, text));
                    ws.onClose(() -> closed(connection));
                })
                .start();
        return "ws://127.0.0.1:" + server.getPort();
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop();
        }
    }

    /** The path and query of every socket opened, in order. */
    public synchronized List<String> sockets() {
        List<String> urls = new ArrayList<>();
        for (Connection connection : connections) {
            urls.add(connection.url);
        }
        return urls;
    }

    public synchronized int openSockets() {
        int open = 0;
        for (Connection connection : connections) {
            if (connection.open) {
                open++;
            }
        }
        return open;
    }

    /** Every open page, by target id, with the browser context it is in. */
    public synchronized Map<String, String> targets() {
        return new LinkedHashMap<>(targets);
    }

    /** The browser contexts created and not yet disposed. */
    public synchronized Set<String> contexts() {
        return new LinkedHashSet<>(contexts);
    }

    /** The context of each {@code Network.clearBrowserCookies} answered. */
    public synchronized List<String> cookiesCleared() {
        return new ArrayList<>(cookiesCleared);
    }

    /** The page-domain commands a page answered without error. */
    public synchronized List<String> answered(String targetId) {
        List<String> methods = new ArrayList<>();
        for (String entry : answered) {
            if (entry.startsWith(targetId + " ")) {
                methods.add(entry.substring(targetId.length() + 1));
            }
        }
        return methods;
    }

    public synchronized List<Map<String, Object>> received(String method) {
        List<Map<String, Object>> messages = new ArrayList<>();
        for (Map<String, Object> message : received) {
            if (method.equals(message.get("method"))) {
                messages.add(message);
            }
        }
        return messages;
    }

    @SuppressWarnings("unchecked")
    public List<Object> paramsOf(String method, String param) {
        List<Object> values = new ArrayList<>();
        for (Map<String, Object> message : received(method)) {
            values.add(((Map<String, Object>) message.getOrDefault("params", Map.of())).get(param));
        }
        return values;
    }

    public List<Object> sessionsOf(String method) {
        List<Object> ids = new ArrayList<>();
        for (Map<String, Object> message : received(method)) {
            ids.add(message.get("sessionId"));
        }
        return ids;
    }

    private synchronized void closed(Connection connection) {
        connection.open = false;
        for (String contextId : connection.disposeOnDetach) {
            dispose(contextId);
        }
    }

    private void dispose(String contextId) {
        contexts.remove(contextId);
        for (String targetId : new ArrayList<>(targets.keySet())) {
            if (contextId.equals(targets.get(targetId))) {
                destroy(targetId);
            }
        }
    }

    private void destroy(String targetId) {
        targets.remove(targetId);
        Map<String, Object> event = Map.of("method", "Target.targetDestroyed", "params", Map.of("targetId", targetId));
        for (Connection connection : connections) {
            if (connection.discover && connection.open) {
                connection.ws.send(JSONValue.toJSONString(event));
            }
        }
    }

    private static Map<String, Object> error(int code, String message) {
        return Map.of("code", code, "message", message);
    }

    @SuppressWarnings("unchecked")
    private synchronized void reply(Connection connection, String text) {
        Map<String, Object> message = (Map<String, Object>) JSONValue.parse(text);
        received.add(message);
        String method = (String) message.get("method");
        Map<String, Object> params = (Map<String, Object>) message.getOrDefault("params", Map.of());
        String sessionId = (String) message.get("sessionId");
        Map<String, Object> response = new HashMap<>();
        response.put("id", message.get("id"));
        if (sessionId != null) {
            response.put("sessionId", sessionId);
        }
        List<Map<String, Object>> events = new ArrayList<>();
        Session session = sessions.get(sessionId);
        String page = sessionId == null ? connection.page : session == null ? null : session.target;
        if (sessionId != null && (session == null || session.connection != connection || !targets.containsKey(page))) {
            response.put("error", error(-32001, "Session with given id not found."));
        } else if (stallCloseTarget && method.equals("Target.closeTarget")) {
            return;
        } else if (method.startsWith("Target.") || method.startsWith("Browser.")) {
            browserCommand(connection, method, params, response);
        } else if (page == null) {
            response.put("error", error(-32601, "'" + method + "' wasn't found"));
        } else {
            pageCommand(page, method, sessionId, params, response, events);
            if (!response.containsKey("error")) {
                answered.add(page + " " + method);
            }
        }
        connection.ws.send(JSONValue.toJSONString(response));
        for (Map<String, Object> event : events) {
            if (sessionId != null) {
                event.put("sessionId", sessionId);
            }
            connection.ws.send(JSONValue.toJSONString(event));
        }
    }

    private void browserCommand(Connection connection, String method, Map<String, Object> params, Map<String, Object> response) {
        String targetId = (String) params.get("targetId");
        String contextId = (String) params.get("browserContextId");
        boolean unknownTarget = params.containsKey("targetId") && !targets.containsKey(targetId);
        Object result = Map.of();
        Map<String, Object> error = null;
        switch (method) {
            case "Target.getTargets" -> {
                List<Map<String, Object>> infos = new ArrayList<>();
                targets.forEach((id, context) -> infos.add(Map.of("targetId", id, "type", "page",
                        "url", "about:blank", "browserContextId", context)));
                result = Map.of("targetInfos", infos);
            }
            case "Target.createBrowserContext" -> {
                if (refuseContexts) {
                    error = error(-32000, "Not allowed");
                } else if (refuseDisposeOnDetach && params.containsKey("disposeOnDetach")) {
                    error = error(-32602, "Invalid parameters");
                } else {
                    String created = "C" + (++counter);
                    contexts.add(created);
                    if (Boolean.TRUE.equals(params.get("disposeOnDetach"))) {
                        connection.disposeOnDetach.add(created);
                    }
                    result = Map.of("browserContextId", created);
                }
            }
            case "Target.disposeBrowserContext" -> {
                if (contexts.contains(contextId)) {
                    dispose(contextId);
                } else {
                    error = error(-32000, "Failed to find context with id " + contextId);
                }
            }
            case "Target.createTarget" -> {
                if (contextId != null && !contexts.contains(contextId)) {
                    error = error(-32602, "Failed to find browser context with id " + contextId);
                } else {
                    String created = "T" + (++counter);
                    targets.put(created, contextId == null ? DEFAULT_CONTEXT : contextId);
                    result = Map.of("targetId", created);
                }
            }
            case "Target.attachToTarget" -> {
                if (refuseAttach) {
                    error = error(-32000, "Not allowed");
                } else if (!unknownTarget) {
                    String created = "S" + (++counter);
                    sessions.put(created, new Session(connection, targetId));
                    result = Map.of("sessionId", created);
                }
            }
            case "Target.closeTarget" -> {
                if (refuseCloseTarget) {
                    error = error(-32000, "Not allowed");
                } else if (!unknownTarget) {
                    destroy(targetId);
                    result = Map.of("success", true);
                }
            }
            case "Target.setDiscoverTargets" -> connection.discover = Boolean.TRUE.equals(params.get("discover"));
            default -> {
            }
        }
        if (error == null && unknownTarget) {
            error = error(-32602, "No target with given id found");
        }
        if (error != null) {
            response.put("error", error);
        } else {
            response.put("result", result);
        }
    }

    private void pageCommand(String page, String method, String sessionId, Map<String, Object> params,
                             Map<String, Object> response, List<Map<String, Object>> events) {
        String frameId = "F-" + page;
        Object result = Map.of();
        switch (method) {
            case "Page.getFrameTree" -> {
                if (sessionId == null && frameTreeError != null && rootFrameTrees++ >= frameTreesBeforeError) {
                    response.put("error", frameTreeError);
                    return;
                }
                result = Map.of("frameTree", Map.of("frame", Map.of("id", frameId, "loaderId", "L-" + page)));
            }
            case "Page.navigate" -> {
                String loaderId = "L" + (++counter);
                result = Map.of("frameId", frameId, "loaderId", loaderId);
                events.add(event("Page.frameNavigated", Map.of("frame",
                        Map.of("id", frameId, "loaderId", loaderId, "url", params.get("url")))));
            }
            case "Runtime.enable" -> events.add(event("Runtime.executionContextCreated", Map.of("context",
                    Map.of("id", ++counter, "auxData", Map.of("frameId", frameId, "isDefault", true)))));
            case "Runtime.evaluate" -> {
                boolean timer = String.valueOf(params.get("expression")).contains("setTimeout");
                result = Map.of("result", timer ? Map.of("type", "boolean", "value", true)
                        : Map.of("type", "string", "value", "complete"));
            }
            case "Network.clearBrowserCookies" -> cookiesCleared.add(targets.get(page));
            default -> {
            }
        }
        response.put("result", result);
    }

    private static Map<String, Object> event(String method, Map<String, Object> params) {
        Map<String, Object> event = new HashMap<>();
        event.put("method", method);
        event.put("params", params);
        return event;
    }

}
