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
package io.karatelabs.core;

import io.karatelabs.gherkin.Step;

import io.karatelabs.output.Console;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class StepResult {

    public enum Status {
        PASSED, FAILED, SKIPPED,
        /** The step was in flight when {@link Suite#cancel} arrived: not passed, not a failure of the test. */
        CANCELLED
    }

    private final Step step;
    private final Status status;
    private final long startTime;
    private final long durationNanos;
    private final Throwable error;
    /** The error's text as the run writes it, where a {@link FailureText} rendered it. */
    private String errorText;
    private boolean errorTextRendered;
    private String log;
    private List<Embed> embeds;
    private List<FeatureResult> callResults;  // For call steps - called feature results (V1 style)
    private String hookName;  // "beforeScenario" / "afterScenario" when this represents a lifecycle hook
    private String syntheticText;  // display text for a synthetic step (see synthetic()) — kept separate from log

    private StepResult(Step step, Status status, long startTime, long durationNanos, Throwable error) {
        this.step = step;
        this.status = status;
        this.startTime = startTime;
        this.durationNanos = durationNanos;
        this.error = error;
    }

    public static StepResult passed(Step step, long startTime, long durationNanos) {
        return new StepResult(step, Status.PASSED, startTime, durationNanos, null);
    }

    public static StepResult failed(Step step, long startTime, long durationNanos, Throwable error) {
        return new StepResult(step, Status.FAILED, startTime, durationNanos, error);
    }

    public static StepResult skipped(Step step, long startTime) {
        return new StepResult(step, Status.SKIPPED, startTime, 0, null);
    }

    public static StepResult cancelled(Step step, long startTime, long durationNanos, Throwable error) {
        return new StepResult(step, Status.CANCELLED, startTime, durationNanos, error);
    }

    /**
     * Create a fake success step result (for @fail tag handling).
     */
    public static StepResult fakeSuccess(String message, long startTime) {
        StepResult sr = new StepResult(null, Status.PASSED, startTime, 0, null);
        sr.log = message;
        return sr;
    }

    /**
     * Create a fake failure step result (for @fail tag handling).
     */
    public static StepResult fakeFailure(String message, long startTime, Throwable error) {
        StepResult sr = new StepResult(null, Status.FAILED, startTime, 0, error);
        sr.log = message;
        return sr;
    }

    /**
     * Create a synthetic step result representing a beforeScenario / afterScenario hook.
     * The hook name becomes the step text; nested karate.call() results and logs are set
     * by the caller via the existing setters.
     */
    public static StepResult hook(String hookName, Status status, long startTime,
                                  long durationNanos, Throwable error) {
        StepResult sr = new StepResult(null, status, startTime, durationNanos, error);
        sr.hookName = hookName;
        return sr;
    }

    /**
     * Create a synthetic step result that an out-of-band producer appends to a scenario at runtime
     * (not parsed from a {@code .feature}). Unlike {@link #fakeSuccess}/{@link #fakeFailure} — which
     * reuse the log as the step text — {@code text} is the step's display text and {@code log}/embeds
     * stay separate and optional. A {@code FAILED} synthetic step is reported as a failed step row and,
     * because {@link ScenarioResult#isFailed()} scans the step list, fails its scenario without a throw;
     * a {@code PASSED} one is a green step row that does not affect the verdict. The optional
     * {@code error} surfaces as the failed step's message.
     *
     * @see io.karatelabs.output.LogContext#step(String, boolean, java.util.List)
     */
    public static StepResult synthetic(String text, Status status, long startTime, Throwable error) {
        StepResult sr = new StepResult(null, status, startTime, 0, error);
        sr.syntheticText = text;
        return sr;
    }

    public Step getStep() {
        return step;
    }

    public Status getStatus() {
        return status;
    }

    public long getStartTime() {
        return startTime;
    }

    public long getDurationNanos() {
        return durationNanos;
    }

    public double getDurationMillis() {
        return durationNanos / 1_000_000.0;
    }

    public Throwable getError() {
        return error;
    }

    /**
     * The step's captured output — HTTP request / response blocks, {@code print}.
     *
     * <p><b>Null once the feature has finished</b>, unless the run set
     * {@code Runner.Builder.retainStepLogs(true)}. Every report format is generated while the
     * result is still whole; the text is dropped afterwards because a {@code SuiteResult} holds
     * every feature for the whole run and this is the bulk of what that costs. See
     * {@link FeatureResult#releaseStepLogs()}.
     */
    public String getLog() {
        return log;
    }

    public void setLog(String log) {
        this.log = log;
    }

    /** The display text of a synthetic step ({@link #synthetic}); null for a parsed/hook step. */
    public String getSyntheticText() {
        return syntheticText;
    }

    public void appendLog(String message) {
        if (log == null || log.isEmpty()) {
            log = message + "\n";
        } else {
            log = log + message + "\n";
        }
    }

    /**
     * Assets attached to this step — screenshots, documents, ext payloads.
     *
     * <p><b>Null once the feature has finished</b>, unless the run set
     * {@code Runner.Builder.retainStepLogs(true)} — same release, same reason, and these are the
     * larger half because an embed holds raw bytes. See {@link FeatureResult#releaseStepLogs()}.
     */
    public List<Embed> getEmbeds() {
        return embeds;
    }

    /**
     * Drop the two fields that hold bytes rather than facts — see
     * {@link FeatureResult#releaseStepLogs()} for when this is safe and why it matters.
     *
     * <p>The embed list is nulled rather than cleared: a cleared {@code ArrayList} keeps its
     * backing array, and the point here is to stop referencing the {@code byte[]} payloads.
     */
    void releaseLogAndEmbeds() {
        log = null;
        embeds = null;
    }

    public void addEmbed(Embed embed) {
        if (embeds == null) {
            embeds = new ArrayList<>();
        }
        embeds.add(embed);
    }

    public List<FeatureResult> getCallResults() {
        return callResults;
    }

    public void setCallResults(List<FeatureResult> callResults) {
        this.callResults = callResults;
    }

    public boolean hasCallResults() {
        return callResults != null && !callResults.isEmpty();
    }

    public String getHookName() {
        return hookName;
    }

    public boolean isHook() {
        return hookName != null;
    }

    public boolean isPassed() {
        return status == Status.PASSED;
    }

    public boolean isFailed() {
        return status == Status.FAILED;
    }

    public boolean isSkipped() {
        return status == Status.SKIPPED;
    }

    public boolean isCancelled() {
        return status == Status.CANCELLED;
    }

    /** The error's text as reports and the event stream write it: its rendering where the run has a {@link FailureText}. */
    public String getErrorMessage() {
        return errorTextRendered ? errorText : error != null ? error.getMessage() : null;
    }

    /** Whether {@link #getErrorMessage()} is a {@link FailureText}'s rendering: the error's own message, stack and causes are then not written. */
    public boolean isErrorTextRendered() {
        return errorTextRendered;
    }

    /** Renders the error's text through the suite's {@link FailureText}, where it has one. */
    StepResult rendered(Suite suite, ScenarioRuntime runtime) {
        if (error != null && suite != null && suite.rendersFailureText()) {
            errorText = suite.failureText(error, runtime);
            errorTextRendered = true;
        }
        return this;
    }

    /**
     * Convert to JSON format (V1 nested structure).
     * Uses nested `step` and `result` objects for V1 compatibility.
     */
    public Map<String, Object> toJson() {
        Map<String, Object> map = new LinkedHashMap<>();

        // Step object
        if (step != null) {
            map.put("step", step.toJson());
        } else {
            // Fake step (e.g., for @fail tag, or a lifecycle hook)
            Map<String, Object> fakeStep = new LinkedHashMap<>();
            fakeStep.put("index", -1);
            fakeStep.put("line", 0);
            fakeStep.put("prefix", "*");
            if (hookName != null) {
                fakeStep.put("text", hookName);
                fakeStep.put("hook", hookName);
            } else if (syntheticText != null) {
                fakeStep.put("text", syntheticText);
            } else {
                fakeStep.put("text", log != null ? log : "");
            }
            map.put("step", fakeStep);
        }

        // Result object
        Map<String, Object> resultMap = new LinkedHashMap<>();
        resultMap.put("status", status.name().toLowerCase(Locale.ROOT));
        resultMap.put("millis", durationNanos / 1_000_000);
        resultMap.put("nanos", durationNanos);
        resultMap.put("startTime", startTime);
        long endTime = startTime + (durationNanos / 1_000_000);
        resultMap.put("endTime", endTime);
        if (error != null) {
            resultMap.put("errorMessage", getErrorMessage());
        }
        map.put("result", resultMap);

        // Top-level optional fields
        if (log != null && !log.isEmpty()) {
            map.put("stepLog", Console.stripAnsi(log));
        }
        if (embeds != null && !embeds.isEmpty()) {
            List<Map<String, Object>> embedList = new ArrayList<>();
            for (Embed embed : embeds) {
                embedList.add(embed.toMap());
            }
            map.put("embeds", embedList);
        }
        if (callResults != null && !callResults.isEmpty()) {
            List<Map<String, Object>> callResultsList = new ArrayList<>();
            for (FeatureResult fr : callResults) {
                callResultsList.add(fr.toJson());
            }
            map.put("callResults", callResultsList);
        }

        return map;
    }

    /**
     * A named report embed, generalised to one-or-more {@link Part}s plus optional
     * {@code meta} (see EXT.md § Embeds). A legacy single-asset embed (screenshot,
     * {@code doc} HTML, {@code karate.embed}) is one {@code "primary"} part carrying
     * inline bytes; a multi-asset embed (e.g. image-comparison: baseline / current /
     * diff) carries several parts, typically url-based.
     *
     * <p>Wire shape is uniform: {@code {name, parts:[{role, mime, data|url|file}], meta}}.
     * There is no legacy flat ({@code mime_type}) form — v2 has no released embed
     * consumers, so this is a clean break. The legacy constructor + accessors remain
     * only as ergonomic helpers for core code that deals in single-asset embeds.</p>
     */
    public static class Embed {

        private final String name;
        private final List<Part> parts;
        private final Map<String, Object> meta;

        /** Legacy single inline-bytes embed — wrapped as one {@code "primary"} part. */
        public Embed(byte[] data, String mimeType, String name) {
            this.name = name;
            this.parts = new ArrayList<>();
            this.parts.add(new Part("primary", mimeType, data));
            this.meta = null;
        }

        /** Multi-asset embed (e.g. image-comparison). {@code parts} must be non-empty. */
        public Embed(String name, List<Part> parts, Map<String, Object> meta) {
            this.name = name;
            this.parts = parts != null ? parts : new ArrayList<>();
            this.meta = meta;
        }

        private Part primary() {
            return parts.isEmpty() ? null : parts.get(0);
        }

        // ----- legacy accessors: delegate to the primary part (single-asset embeds) -----

        public byte[] getData() {
            Part p = primary();
            return p == null ? null : p.data;
        }

        public String getMimeType() {
            Part p = primary();
            return p == null ? null : p.mime;
        }

        public String getName() {
            return name;
        }

        /** Set by HtmlReportWriter after writing the primary part's bytes to disk. */
        public void setFileName(String fileName) {
            Part p = primary();
            if (p != null) {
                p.fileName = fileName;
            }
        }

        public String getFileName() {
            Part p = primary();
            return p == null ? null : p.fileName;
        }

        // ----- multi-part accessors -----

        public List<Part> getParts() {
            return parts;
        }

        public Map<String, Object> getMeta() {
            return meta;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            if (name != null) {
                map.put("name", name);
            }
            List<Map<String, Object>> partList = new ArrayList<>();
            for (Part p : parts) {
                partList.add(p.toMap());
            }
            map.put("parts", partList);
            if (meta != null && !meta.isEmpty()) {
                map.put("meta", meta);
            }
            return map;
        }
    }

    /**
     * One asset within an {@link Embed}: either inline {@code data} (core writes the
     * file and sets {@code fileName}) or a report-relative {@code url} (the ext wrote
     * the asset itself, e.g. under {@code ext/image/assets/}).
     */
    public static class Part {
        private final String role;       // "primary" | "baseline" | "current" | "diff" | ...
        private final String mime;
        private final byte[] data;       // inline bytes (legacy / core-written)
        private final String url;        // report-relative URL (ext-written asset)
        private String fileName;         // set by HtmlReportWriter when inline bytes are written to disk

        /** Inline-bytes part — core writes the file and sets {@link #fileName}. */
        public Part(String role, String mime, byte[] data) {
            this.role = role;
            this.mime = mime;
            this.data = data;
            this.url = null;
        }

        /** URL part — the ext has already written the asset to disk. */
        public Part(String role, String mime, String url) {
            this.role = role;
            this.mime = mime;
            this.url = url;
            this.data = null;
        }

        public String getRole() {
            return role;
        }

        public String getMime() {
            return mime;
        }

        public byte[] getData() {
            return data;
        }

        public String getUrl() {
            return url;
        }

        public void setFileName(String fileName) {
            this.fileName = fileName;
        }

        public String getFileName() {
            return fileName;
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("role", role);
            map.put("mime", mime);
            if (fileName != null) {
                map.put("file", fileName);
            } else if (url != null) {
                map.put("url", url);
            } else if (data != null) {
                map.put("data", java.util.Base64.getEncoder().encodeToString(data));
            }
            return map;
        }
    }

}
