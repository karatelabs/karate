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
package io.karatelabs.http;

import io.karatelabs.common.Resource;
import io.karatelabs.common.ResourceNotFoundException;
import io.karatelabs.common.ResourceType;
import io.karatelabs.js.Engine;
import io.karatelabs.js.FlowControlSignal;
import io.karatelabs.js.JsLazy;
import io.karatelabs.markup.Markup;
import io.karatelabs.markup.ResourceResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * Per-request lifecycle wrapper that provides isolated Engine instances.
 * Similar to v1 RequestCycle - sets up engine once, then branches for API or HTML.
 * <p>
 * Usage pattern:
 * <pre>
 * ServerRequestCycle cycle = ServerRequestCycle.init(config, context, resolver, markup);
 * return cycle.handle();
 * </pre>
 */
public class ServerRequestCycle {

    private static final Logger logger = LoggerFactory.getLogger(ServerRequestCycle.class);

    private static final ThreadLocal<ServerRequestCycle> THREAD_LOCAL = new ThreadLocal<>();

    private final Engine engine;
    private final HttpRequest request;
    private final HttpResponse response;
    private final ServerMarkupContext context;
    private final ServerConfig config;
    private final ResourceResolver resolver;
    private final Markup markup;

    public static ServerRequestCycle get() {
        return THREAD_LOCAL.get();
    }

    public static ServerRequestCycle init(ServerConfig config, ServerMarkupContext context,
                                          ResourceResolver resolver, Markup markup) {
        ServerRequestCycle rc = new ServerRequestCycle(config, context, resolver, markup);
        THREAD_LOCAL.set(rc);
        return rc;
    }

    private ServerRequestCycle(ServerConfig config, ServerMarkupContext context,
                               ResourceResolver resolver, Markup markup) {
        this.config = config;
        this.request = context.getRequest();
        this.response = context.getResponse();
        this.context = context;
        this.resolver = resolver;
        this.markup = markup;
        this.engine = createEngine();
    }

    private Engine createEngine() {
        // Create engine directly - don't use supplier here as it would be circular
        // (supplier points back to this cycle's engine via ThreadLocal)
        Engine engine = new Engine();
        // Inject global variables (can be overridden by request-specific vars)
        if (config.getGlobalVariables() != null) {
            config.getGlobalVariables().forEach(engine::putRootBinding);
        }
        engine.putRootBinding("request", request);
        engine.putRootBinding("response", response);
        engine.putRootBinding("context", context);
        // JsLazy ensures scripts read the live session even after context.init()
        // creates one mid-request. See docs/JS_ENGINE.md § Lazy Variables.
        engine.putRootBinding("session", (JsLazy) context::getSession);
        // Hand the engine back to the context so context.setGlobal /
        // context.getGlobal can route reads/writes to script-level bindings
        // for the rest of this request.
        context.setEngine(engine);
        return engine;
    }

    /**
     * Main entry point - routes to API or HTML handler.
     */
    public HttpResponse handle() {
        try {
            String path = request.getPath();
            if (config.isApiPath(path)) {
                return handleApi();
            }
            // Registered JS routes (config.jsRoute) — JS handlers outside the
            // apiPrefix, e.g. a download endpoint inside a gated page prefix.
            // The apiPrefix keeps priority; templates are the fallback.
            String routedJs = resolveJsRoute(path);
            if (routedJs != null) {
                return handleJs(routedJs, path);
            }
            return handleTemplate();
        } catch (Exception e) {
            return handleError(e);
        } finally {
            close();
        }
    }

    private HttpResponse handleApi() {
        String path = request.getPath();

        // Path traversal protection
        if (!PathSecurity.isSafe(path)) {
            return forbidden("Invalid path");
        }

        // Resolve API path to JS file
        // For sub-paths like /api/todos/abc, resolve to api/todos.js (first segment after prefix)
        // and set request path to /todos/abc so the JS handler can use pathMatches()
        String apiPrefix = config.getApiPrefix();
        String afterPrefix = path.substring(apiPrefix.length()); // e.g. "todos/abc" or "todos"
        // Strip .js extension if present — callers may use /api/todos.js or /api/todos
        if (afterPrefix.endsWith(".js")) {
            afterPrefix = afterPrefix.substring(0, afterPrefix.length() - 3);
        }
        int slashPos = afterPrefix.indexOf('/');
        String jsPath;
        if (slashPos != -1) {
            // Sub-path: /api/todos/abc -> api/todos.js, path becomes /todos/abc
            jsPath = apiPrefix.substring(1) + afterPrefix.substring(0, slashPos) + ".js";
        } else {
            // Direct: /api/todos -> api/todos.js, path becomes /todos
            jsPath = apiPrefix.substring(1) + afterPrefix + ".js";
        }
        if (PathSecurity.toResourcePath(jsPath) == null) {
            return forbidden("Invalid path");
        }
        // Set request path with prefix stripped so JS can use pathMatches
        request.setPath("/" + afterPrefix);

        return handleJs(jsPath, path);
    }

    /**
     * Resolve and execute a JS handler file. Shared by the apiPrefix path
     * (which rewrites the request path first) and registered jsRoute patterns
     * (which preserve the original path so pathMatches() can extract params).
     */
    private HttpResponse handleJs(String jsPath, String originalPath) {
        if (!PathSecurity.isSafe(originalPath)) {
            return forbidden("Invalid path");
        }
        try {
            Resource resource;
            try {
                resource = resolver.resolve(jsPath, null);
            } catch (RuntimeException e) {
                return notFound(originalPath);
            }
            if (resource == null) {
                return notFound(originalPath);
            }

            String jsCode = resource.getText();

            // Execute the JS with our per-request engine
            engine.eval(jsCode);

            // Set default content type if not set
            if (response.getHeader("Content-Type") == null) {
                Object body = response.getBody();
                if (body instanceof Map || body instanceof java.util.List) {
                    response.setHeader("Content-Type", "application/json");
                }
            }

            return response;

        } catch (Exception e) {
            if (containsFlowControlSignal(e)) {
                // context.redirect / context.switch aborted the handler — response state already set
                return response;
            }
            return handleError(e);
        }
    }

    /**
     * Match the request path against registered jsRoute patterns (insertion
     * order — register more specific patterns first). Mirrors
     * {@link #resolveTemplateRoute(String)}.
     */
    private String resolveJsRoute(String path) {
        java.util.LinkedHashMap<String, String> routes = config.getJsRoutes();
        if (routes == null) {
            return null;
        }
        for (var entry : routes.entrySet()) {
            if (request.pathMatches(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private HttpResponse handleTemplate() {
        String path = request.getPath();

        // Path traversal protection
        if (!PathSecurity.isSafe(path)) {
            return forbidden("Invalid path");
        }

        // 1. Check registered template routes first (e.g., /sessions/{id} → session.html)
        String templatePath = resolveTemplateRoute(path);

        // 2. If no route matched, convert path to template file: /signin → signin.html
        if (templatePath == null) {
            String resourcePath = PathSecurity.toResourcePath(path);
            if (resourcePath == null) {
                return forbidden("Invalid path");
            }
            templatePath = resourcePath.isEmpty() ? "index.html" : resourcePath;
            if (!templatePath.endsWith(".html")) {
                templatePath = templatePath + ".html";
            }
            // 2a. Directory-index fallback: if foo.html doesn't exist but foo/index.html does, use that.
            //     Matches standard web-server convention and lets apps group pages under a common prefix.
            if (!resourceExists(templatePath)) {
                String indexVariant = templatePath.substring(0, templatePath.length() - ".html".length()) + "/index.html";
                if (resourceExists(indexVariant)) {
                    templatePath = indexVariant;
                }
            }
        }

        try {
            Map<String, Object> vars = context.toVars();

            // Render the resolved template (the "content"). Side effects of its
            // ka:scope (flash, session, redirect, switch) commit before any
            // shell template evaluates below.
            String contentHtml = renderContent(templatePath, vars);

            // If content aborted with a redirect, skip shell — response is a 302.
            if (context.hasRedirect()) {
                return response;
            }

            // If switch() was called, the replacement becomes the new content.
            String contentTemplate = context.isSwitched() ? context.getSwitchTemplate() : templatePath;

            // Shell-wrap: applies to full-page navigations only. Skipped for
            // HX-Request (HTMX fragment swaps), rawPaths (pages that ship their
            // own shell), and defensively when the resolved template IS the shell.
            String shellTemplate = config.getShellTemplate();
            boolean wrapWithShell = shellTemplate != null
                    && !request.isAjax()
                    && !config.isRawPath(path)
                    && !contentTemplate.equals(shellTemplate);

            String html;
            if (wrapWithShell) {
                // Devmode shell-trace: wrap the content HTML with begin/end
                // marker comments so the shell↔page boundary is visible in
                // view-source. Same gating as devTrace (requires devMode too).
                String shellWrappedContent = contentHtml;
                if (config.isDevMode() && config.isDevTrace()) {
                    String safe = contentTemplate == null ? "" : contentTemplate.replace("-->", "--&gt;");
                    shellWrappedContent =
                            "<!-- ka:fragment-begin (shell) " + safe + " depth=0 -->\n"
                                    + contentHtml
                                    + "\n<!-- ka:fragment-end (shell) " + safe + " depth=0 -->";
                }
                vars.put("content", shellWrappedContent);
                vars.put("contentTemplate", contentTemplate);
                // Session is bound as a JsLazy in toVars(), so the shell
                // already sees any session created by the content template.
                context.setTemplateName(shellTemplate);
                try {
                    html = markup.processPath(shellTemplate, vars);
                } catch (RuntimeException e) {
                    if (containsFlowControlSignal(e)) {
                        // shell can itself redirect (rare) — response is a 302
                        html = "";
                    } else {
                        throw e;
                    }
                }
            } else {
                html = contentHtml;
            }

            response.setBody(html, ResourceType.HTML);
            return response;

        } catch (ResourceNotFoundException e) {
            return notFound(path);
        } catch (Exception e) {
            return handleError(e);
        }
    }

    /**
     * Render the content template, honoring {@code context.switch()} and
     * {@code context.redirect()} short-circuits.
     */
    private String renderContent(String templatePath, Map<String, Object> vars) {
        context.setTemplateName(templatePath);
        String html;
        try {
            html = markup.processPath(templatePath, vars);
        } catch (RuntimeException e) {
            if (containsFlowControlSignal(e)) {
                // context.redirect or context.switch aborted the original template
                html = "";
            } else {
                throw e;
            }
        }
        if (context.isSwitched()) {
            String newTemplate = context.getSwitchTemplate();
            context.setTemplateName(newTemplate);
            html = markup.processPath(newTemplate, vars);
        }
        return html;
    }

    private boolean resourceExists(String path) {
        try {
            Resource r = resolver.resolve(path, null);
            return r != null && r.exists();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean containsFlowControlSignal(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof FlowControlSignal) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private HttpResponse handleError(Exception e) {
        // ALWAYS log server-side with the failing method + path — before this, a handler/template
        // exception was swallowed silently and the only trace was the (prod-opaque) 500 body, so
        // diagnosing a failing JS API handler required guessing. The response body still honours
        // the devMode gate below; the log is for the operator and leaks nothing to the client.
        logger.error("request handler failed: {} {}", request.getMethod(), request.getPath(), e);
        response.setStatus(500);

        // Try custom error template
        if (config.getErrorTemplate500() != null) {
            try {
                Map<String, Object> vars = context.toVars();
                vars.put("error", e.getMessage());
                String html = markup.processPath(config.getErrorTemplate500(), vars);
                response.setBody(html, ResourceType.HTML);
                return response;
            } catch (Exception ignored) {
            }
        }

        // Fallback. In devMode, surface the formatted template-error block
        // (line/col + source context) that Markup attaches to the wrapper's
        // message — saves devs from having to scroll the server log. In prod
        // the response stays opaque to avoid leaking template paths/source.
        String body;
        if (config.isDevMode()) {
            String detail = e.getMessage();
            body = detail != null ? "Internal Server Error\n" + detail : "Internal Server Error";
        } else {
            body = "Internal Server Error";
        }
        response.setBody(body, ResourceType.TEXT);
        return response;
    }

    /**
     * Check if the request path matches any configured template routes.
     * Uses the same pathMatches() logic as HttpRequest for consistency.
     * Called BEFORE file resolution — routes take priority over file lookup.
     */
    private String resolveTemplateRoute(String path) {
        java.util.LinkedHashMap<String, String> routes = config.getTemplateRoutes();
        if (routes == null) {
            return null;
        }
        for (var entry : routes.entrySet()) {
            if (request.pathMatches(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private HttpResponse notFound(String path) {
        response.setStatus(404);

        // Try custom 404 template
        if (config.getErrorTemplate404() != null) {
            try {
                Map<String, Object> vars = context.toVars();
                vars.put("path", path);
                String html = markup.processPath(config.getErrorTemplate404(), vars);
                response.setBody(html, ResourceType.HTML);
                return response;
            } catch (Exception ignored) {
            }
        }

        // Fallback to simple text
        response.setBody("Not Found: " + path, ResourceType.TEXT);
        return response;
    }

    private HttpResponse forbidden(String message) {
        response.setStatus(403);
        response.setBody("Forbidden: " + message, ResourceType.TEXT);
        return response;
    }

    private void close() {
        THREAD_LOCAL.remove();
    }

    // Getters

    public Engine getEngine() {
        return engine;
    }

    public HttpRequest getRequest() {
        return request;
    }

    public HttpResponse getResponse() {
        return response;
    }

    public ServerMarkupContext getContext() {
        return context;
    }

    public ServerConfig getConfig() {
        return config;
    }

}
