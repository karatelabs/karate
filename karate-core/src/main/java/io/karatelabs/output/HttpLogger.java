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

import io.karatelabs.common.FileUtils;
import io.karatelabs.common.ResourceType;
import io.karatelabs.common.StringUtils;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpResponse;
import org.slf4j.Logger;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

public class HttpLogger {

    private final Logger logger;

    private int requestCount;

    public HttpLogger() {
        this(LogContext.HTTP_LOGGER);
    }

    public HttpLogger(Logger logger) {
        this.logger = logger;
    }

    private LogMask activeMask(String uri) {
        LogMask m = LogContext.get().getMask();
        if (m == null) return null;
        return m.enabledForUri(uri) ? m : null;
    }

    private boolean isPretty() {
        return LogContext.get().isPretty();
    }

    public static void logHeaders(StringBuilder sb, int num, String prefix, Map<String, List<String>> headers) {
        logHeaders(sb, num, prefix, headers, null);
    }

    public static void logHeaders(StringBuilder sb, int num, String prefix,
                                  Map<String, List<String>> headers, LogMask mask) {
        if (headers == null || headers.isEmpty()) {
            return;
        }
        headers.forEach((k, v) -> {
            for (String value : v) {
                sb.append(Console.DIM).append(num).append(prefix).append(Console.RESET);
                sb.append(Console.CYAN).append(k).append(Console.RESET);
                sb.append(": ");
                sb.append(mask == null ? value : mask.maskHeader(k, value));
                sb.append('\n');
            }
        });
    }

    public void logBody(StringBuilder sb, byte[] body, ResourceType rt) {
        logBody(sb, body, rt, null);
    }

    public void logBody(StringBuilder sb, byte[] body, ResourceType rt, LogMask mask) {
        logBody(sb, body, rt, mask, rt == ResourceType.XML);
    }

    /** {@code xmlType}: the body's media type is XML ({@link LogMask#isXmlMediaType}). */
    public void logBody(StringBuilder sb, byte[] body, ResourceType rt, LogMask mask, boolean xmlType) {
        if (body == null) {
            return;
        }
        String text = mask == null ? FileUtils.toString(body) : mask.maskBody(body, xmlType);
        if (rt == ResourceType.JSON && StringUtils.looksLikeJson(text)) {
            // Re-parse so we control the format. pretty=true expands to indented multi-line;
            // pretty=false collapses to a single line. Then colorize for ANSI rendering
            // (colorize is a no-op when colors are disabled).
            try {
                Object parsed = io.karatelabs.common.Json.parseLenient(text);
                String formatted = isPretty()
                        ? StringUtils.formatJson(parsed, true, false, false)
                        : io.karatelabs.common.Json.stringifyStrict(parsed);
                // Wrap the body in invisible sentinels (lang = "json") so the HTML report
                // can pull it out and apply client-side syntax highlighting. ANSI colorize
                // stays for the console; both layers are stripped by the non-HTML consumers.
                sb.append(Console.BODY_OPEN).append("json").append(Console.BODY_LANG_END);
                sb.append(AnsiJson.colorize(formatted));
                sb.append(Console.BODY_CLOSE);
            } catch (Exception e) {
                sb.append(text);
            }
        } else {
            sb.append(text);
        }
        sb.append('\n');
    }

    public static String getStatusFailureMessage(int expected, HttpRequest request, HttpResponse response) {
        String url = request.getUrlAndPath();
        String rawResponse = response.getBodyString();
        long responseTime = response.getResponseTime();
        return "status code was: " + response.getStatus() + ", expected: " + expected
                + ", response time in milliseconds: " + responseTime + ", url: " + url
                + ", response: \n" + rawResponse;
    }

    // When the request was sent, in UTC: the same instant wherever the run or the reader is, and
    // the form server logs use, so a pasted exchange lines up with the backend's trace. Fixed
    // millis (ISO_INSTANT drops ".000").
    private static final DateTimeFormatter SENT_AT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    public void logRequest(HttpRequest request) {
        requestCount++;
        // Ask what is actually wanted BEFORE building anything. The report buffer normally
        // gets the full version (headers + text body) so HTML reports stay rich regardless of
        // SLF4J level — but when capture is off (or the report threshold is above INFO) nothing
        // will ever read it, and the body branch below is the most expensive thing on the HTTP
        // path (it re-parses and pretty-prints the payload). Console gets a tier-appropriate
        // line: INFO=one-liner, DEBUG=+headers, TRACE=+body.
        boolean capture = LogContext.get().isCapturing(LogLevel.INFO);
        boolean quiet = LogContext.isQuiet();
        boolean trace = !quiet && logger.isTraceEnabled();
        boolean debug = !quiet && !trace && logger.isDebugEnabled();
        boolean details = request.isLogDetails();
        if (capture || trace || debug) {
            LogMask m = activeMask(request.getUrlAndPath());
            StringBuilder full = new StringBuilder();
            full.append(Console.BOLD).append("request:").append(Console.RESET).append(' ')
                    .append(Console.DIM).append(SENT_AT.format(Instant.now())).append(Console.RESET).append('\n');
            full.append(Console.DIM).append(requestCount).append(" > ").append(Console.RESET);
            full.append(Console.CYAN).append(Console.BOLD).append(request.getMethod()).append(Console.RESET);
            full.append(' ').append(request.getUrlAndPath()).append('\n');
            if (details) {
                logHeaders(full, requestCount, " > ", request.getHeaders(), m);
            }
            int headersEnd = full.length();
            ResourceType rt = ResourceType.fromContentType(request.getContentType());
            // DEBUG stops at the headers, so only capture and TRACE pay for the body
            if (details && (capture || trace) && rt != null && !rt.isBinary()) {
                byte[] body;
                if (rt == ResourceType.MULTIPART) {
                    body = request.getBodyDisplay() == null ? null : request.getBodyDisplay().getBytes();
                } else {
                    body = request.getBody();
                }
                logBody(full, body, rt, m, LogMask.isXmlMediaType(request.getContentType()));
            }
            if (capture) {
                capture(full.toString());
            }
            if (trace || debug) {
                logConsole(full, headersEnd, trace);
            }
        }
        if (!quiet && !trace && !debug && logger.isInfoEnabled()) {
            StringBuilder line = new StringBuilder();
            line.append(Console.DIM).append(requestCount).append(" > ").append(Console.RESET);
            line.append(Console.CYAN).append(Console.BOLD).append(request.getMethod()).append(Console.RESET);
            line.append(' ').append(request.getUrlAndPath());
            logInfo(line.toString());
        }
    }

    public void logResponse(HttpResponse response) {
        HttpRequest request = response.getRequest();
        // see logRequest for why the question comes before the string
        boolean capture = LogContext.get().isCapturing(LogLevel.INFO);
        boolean quiet = LogContext.isQuiet();
        boolean trace = !quiet && logger.isTraceEnabled();
        boolean debug = !quiet && !trace && logger.isDebugEnabled();
        boolean details = request.isLogDetails();
        if (capture || trace || debug) {
            LogMask m = activeMask(request.getUrlAndPath());
            StringBuilder full = new StringBuilder();
            full.append(Console.BOLD).append("response:").append(Console.RESET).append(' ')
                    .append(Console.DIM).append(response.getResponseTime()).append("ms").append(Console.RESET).append('\n');
            full.append(Console.DIM).append(requestCount).append(" < ").append(Console.RESET);
            full.append(colorStatus(response.getStatus())).append(' ');
            full.append(Console.CYAN).append(request.getMethod()).append(Console.RESET);
            full.append(' ').append(request.getUrlAndPath()).append('\n');
            if (details) {
                logHeaders(full, requestCount, " < ", response.getHeaders(), m);
            }
            int headersEnd = full.length();
            ResourceType rt = response.getResourceType();
            if (details && (capture || trace) && rt != null && !rt.isBinary()) {
                logBody(full, response.getBodyBytes(), rt, m, LogMask.isXmlMediaType(response.getContentType()));
            }
            if (capture) {
                capture(full.toString());
            }
            if (trace || debug) {
                logConsole(full, headersEnd, trace);
            }
        }
        if (!quiet && !trace && !debug && logger.isInfoEnabled()) {
            StringBuilder line = new StringBuilder();
            line.append(Console.DIM).append(requestCount).append(" < ").append(Console.RESET);
            line.append(colorStatus(response.getStatus())).append(' ');
            line.append(Console.CYAN).append(request.getMethod()).append(Console.RESET);
            line.append(' ').append(request.getUrlAndPath());
            line.append(Console.DIM).append(" (").append(response.getResponseTime()).append(" ms)").append(Console.RESET);
            logInfo(line.toString());
        }
    }

    private static void capture(String text) {
        LogContext ctx = LogContext.get();
        String filtered = ctx.filterHttpLog(text);
        if (filtered != null) {
            ctx.log(LogLevel.INFO, filtered);
        }
    }

    private void logInfo(String text) {
        String filtered = LogContext.get().filterHttpLog(text);
        if (filtered != null) {
            logger.info(forLog(filtered));
        }
    }

    // The report text: TRACE takes the body too, DEBUG stops at the headers.
    private void logConsole(StringBuilder full, int headersEnd, boolean trace) {
        String text = LogContext.get().filterHttpLog(trace ? full.toString() : full.substring(0, headersEnd));
        if (text == null) {
            return;
        }
        if (trace) {
            logger.trace(forLog(text));
        } else {
            logger.debug(forLog(text));
        }
    }

    /**
     * Prepare HTTP log text for the SLF4J mirror. Always strips the body sentinels
     * (no consumer of the logger wants them). ANSI colour codes are kept only when
     * colours are enabled (interactive console); when disabled — no TTY, {@code NO_COLOR},
     * CI, Gatling — they are stripped so log files don't accumulate escape sequences.
     * The report buffer keeps the fully-coloured copy independently for the HTML report.
     */
    private static String forLog(String text) {
        return Console.isColorsEnabled() ? Console.stripSentinels(text) : Console.stripAnsi(text);
    }

    private static String colorStatus(int status) {
        String statusStr = String.valueOf(status);
        if (status >= 200 && status < 300) {
            return Console.GREEN + statusStr + Console.RESET;
        } else if (status >= 300 && status < 400) {
            return Console.YELLOW + statusStr + Console.RESET;
        } else if (status >= 400) {
            return Console.RED + Console.BOLD + statusStr + Console.RESET;
        }
        return statusStr;
    }

}
