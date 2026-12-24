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

import io.karatelabs.output.Console;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class SuiteResult {

    private final List<FeatureResult> featureResults = Collections.synchronizedList(new ArrayList<>());
    private long startTime;
    private long endTime;
    private Path reportDir;
    private boolean htmlReportEnabled;
    /** Parse-only run ({@code -D} / {@code Runner.Builder.dryRun}): no step executed. Every scenario is
     *  skipped, and a skip counts toward {@code passed} (nothing failed) — so the summary MUST say so
     *  rather than print "all passed" for a run that never touched the system under test. */
    private boolean dryRun;
    /** Set by {@link Suite#cancel}: the run was cut short, so a scenario count here is not the suite's. */
    private volatile String cancelReason;
    private volatile boolean cancelled;

    public SuiteResult() {
    }

    public void setCancelled(String reason) {
        this.cancelled = true;
        this.cancelReason = reason;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /** The reason given to {@link Suite#cancel}, or null when the run was not cancelled. */
    public String getCancelReason() {
        return cancelReason;
    }

    public void setStartTime(long startTime) {
        this.startTime = startTime;
    }

    public void setEndTime(long endTime) {
        this.endTime = endTime;
    }

    public long getStartTime() {
        return startTime;
    }

    public long getEndTime() {
        return endTime;
    }

    public void setReportDir(Path reportDir) {
        this.reportDir = reportDir;
    }

    public Path getReportDir() {
        return reportDir;
    }

    public void setHtmlReportEnabled(boolean htmlReportEnabled) {
        this.htmlReportEnabled = htmlReportEnabled;
    }

    public void setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
    }

    /** True when this suite ran parse-only — nothing was executed, so no result here is evidence. */
    public boolean isDryRun() {
        return dryRun;
    }

    public boolean isHtmlReportEnabled() {
        return htmlReportEnabled;
    }

    public synchronized void addFeatureResult(FeatureResult fr) {
        featureResults.add(fr);
    }

    public List<FeatureResult> getFeatureResults() {
        return featureResults;
    }

    // ========== Aggregation ==========

    public int getFeatureCount() {
        return featureResults.size();
    }

    public int getFeaturePassedCount() {
        return (int) featureResults.stream().filter(FeatureResult::isPassed).count();
    }

    public int getFeatureFailedCount() {
        return (int) featureResults.stream().filter(FeatureResult::isFailed).count();
    }

    public int getScenarioCount() {
        return featureResults.stream().mapToInt(FeatureResult::getScenarioCount).sum();
    }

    public int getScenarioPassedCount() {
        return featureResults.stream().mapToInt(FeatureResult::getPassedCount).sum();
    }

    public int getScenarioFailedCount() {
        return featureResults.stream().mapToInt(FeatureResult::getFailedCount).sum();
    }

    public int getScenarioSkippedCount() {
        return featureResults.stream().mapToInt(FeatureResult::getSkippedCount).sum();
    }

    public int getScenarioCancelledCount() {
        return featureResults.stream().mapToInt(FeatureResult::getCancelledCount).sum();
    }

    /**
     * Pass rate as an integer percentage 0–100, or null when no scenarios executed.
     * Denominator is {@code scenariosPassed + scenariosFailed} — matches
     * {@link FeatureResult#getPassedRate()} and the HTML report's totals row.
     */
    public Integer getScenarioPassedRate() {
        return FeatureResult.passedRate(getScenarioPassedCount(), getScenarioFailedCount());
    }

    /** No feature failed and the run was not cancelled. */
    public boolean isPassed() {
        return !cancelled && featureResults.stream().allMatch(FeatureResult::isPassed);
    }

    public boolean isFailed() {
        return featureResults.stream().anyMatch(FeatureResult::isFailed);
    }

    public long getDurationMillis() {
        return endTime - startTime;
    }

    // ========== Serialization ==========

    public Map<String, Object> toJson() {
        Map<String, Object> map = new LinkedHashMap<>();

        // Features
        List<Map<String, Object>> features = new ArrayList<>();
        for (FeatureResult fr : featureResults) {
            features.add(fr.toJson());
        }
        map.put("features", features);
        map.put("summary", summaryJson());

        return map;
    }

    /**
     * The counters alone — no per-feature payload.
     *
     * <p>Split out because the {@code SUITE_EXIT} event carries <em>this</em>, not
     * {@link #toJson()}. The heavy payload lands exactly once, on {@code FEATURE_EXIT}, which
     * docs/DESIGN.md calls a load-bearing rule rather than an accident: duplicating every
     * scenario and step onto the closing event doubles the bytes on the wire and forces every
     * receiver to de-duplicate. A 350,000-scenario run makes the point — the duplicate was a
     * second copy of the whole suite, on one line.
     */
    public Map<String, Object> summaryJson() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("featureCount", getFeatureCount());
        summary.put("featuresPassed", getFeaturePassedCount());
        summary.put("featuresFailed", getFeatureFailedCount());
        summary.put("scenarioCount", getScenarioCount());
        summary.put("scenariosPassed", getScenarioPassedCount());
        summary.put("scenariosFailed", getScenarioFailedCount());
        summary.put("scenariosSkipped", getScenarioSkippedCount());
        summary.put("scenariosCancelled", getScenarioCancelledCount());
        summary.put("passedRate", getScenarioPassedRate());
        summary.put("startTime", startTime);
        summary.put("endTime", endTime);
        summary.put("durationMillis", getDurationMillis());
        summary.put("passed", isPassed());
        if (cancelled) {
            summary.put("cancelled", true);
            summary.put("cancelReason", cancelReason);
        }
        return summary;
    }

    public String toJsonString() {
        return io.karatelabs.common.Json.stringifyStrict(toJson());
    }

    public String toJsonPretty() {
        return io.karatelabs.common.Json.of(toJson()).toStringPretty();
    }

    // ========== Console Output ==========

    /**
     * Print a summary of the test results to the console.
     */
    public void printSummary() {
        printSummary(null, 1);
    }

    /**
     * Print a summary of the test results to the console.
     *
     * @param env         the karate environment (may be null)
     * @param threadCount number of threads used
     */
    public void printSummary(String env, int threadCount) {
        // Determine URL for final line length
        String reportUrl = null;
        if (htmlReportEnabled && reportDir != null) {
            Path reportFile = reportDir.resolve("karate-summary.html");
            reportUrl = reportFile.toUri().toString();
        }
        int finalLineLength = Math.max(60, reportUrl != null ? reportUrl.length() : 0);

        // List failed features first (before the summary block)
        List<FeatureResult> failedFeatures = getFailedFeatures();
        if (!failedFeatures.isEmpty()) {
            Console.println();
            Console.println(Console.fail("failed features:"));
            for (FeatureResult fr : failedFeatures) {
                String path;
                if (fr.getFeature().getResource() != null && fr.getFeature().getResource().getPath() != null) {
                    path = fr.getFeature().getResource().getPath().toString();
                } else {
                    path = fr.getFeature().getName();
                }
                Console.println("  " + Console.red(path));

                // Show failed scenarios with line numbers for easy navigation
                for (ScenarioResult sr : fr.getScenarioResults()) {
                    if (sr.isFailed()) {
                        String scenarioName = sr.getScenario().getName();
                        if (scenarioName == null || scenarioName.isEmpty()) {
                            scenarioName = "line " + sr.getScenario().getLine();
                        }
                        Console.println("    - " + scenarioName);
                        // Show feature:line for failed step (enables IDE click-to-navigate)
                        String stepLocation = sr.getFailedStepLocation();
                        if (stepLocation != null) {
                            Console.println("      " + stepLocation);
                        }
                        // Show the Gherkin comment (assertion label) above the step line, where it
                        // sits in the feature — more intuitive than buried in the error message
                        String comment = sr.getFailedStepComment();
                        if (comment != null) {
                            Console.println("      " + Console.grey(comment));
                        }
                        // Show the Gherkin source line so the reader sees the offending step
                        // without opening the feature file (v1 parity)
                        String stepText = sr.getFailedStepText();
                        if (stepText != null) {
                            Console.println("      " + Console.cyan(stepText));
                        }
                        // Show the step's docstring (the triple-quoted RHS of a match/assert) so a
                        // step like "* match actual ==" isn't shown truncated — every line indented
                        // to sit under the step, as it reads in the feature
                        String docString = sr.getFailedStepDocString();
                        if (docString != null) {
                            Console.println("      " + Console.cyan(docString.replace("\n", "\n      ")));
                        }
                        // Show full error message — match diffs and JS errors routinely
                        // exceed any short cap, and truncating hides the actual diff. The comment
                        // label is prepended to match/assert messages; getFailureReason() drops it
                        // since it is already rendered above the step line.
                        String failureMessage = sr.getFailureReason();
                        if (failureMessage != null) {
                            Console.println("      " + Console.yellow(failureMessage.replace("\n", "\n      ")));
                        }
                    }
                }
            }
        }

        // Summary block
        Console.println();
        Console.println(Console.cyan(Console.line()));

        // Timing info
        double elapsedSecs = getDurationMillis() / 1000.0;
        double threadTimeSecs = getThreadTimeMillis() / 1000.0;
        double efficiency = threadCount > 0 && elapsedSecs > 0
                ? threadTimeSecs / (elapsedSecs * threadCount)
                : 1.0;

        Console.println(String.format(Locale.ROOT, "elapsed: %6.2fs | threads: %3d | efficiency: %.2f",
                elapsedSecs, threadCount, efficiency));

        // Feature stats
        int featureTotal = getFeatureCount();
        int featurePassed = getFeaturePassedCount();
        int featureFailed = getFeatureFailedCount();
        // a dry run cannot fail (nothing runs) and its skips count as passed — printing "all passed" for it
        // would report a green for a suite that never touched the system under test
        String featureStatus = featureFailed > 0
                ? Console.fail(featureFailed + " failed")
                : dryRun ? Console.warn("parsed only")
                : cancelled ? Console.warn("CANCELLED")
                : getScenarioCount() == 0 ? Console.warn("no scenarios were run") : Console.pass("all passed");

        Console.println(String.format(Locale.ROOT, "features: %4d | passed: %4d | %s",
                featureTotal, featurePassed, featureStatus));

        // Scenario stats
        int scenarioTotal = getScenarioCount();
        int scenarioPassed = getScenarioPassedCount();
        int scenarioFailed = getScenarioFailedCount();
        int scenarioSkipped = getScenarioSkippedCount();
        int scenarioCancelled = getScenarioCancelledCount();
        String scenarioStatus = scenarioFailed > 0
                ? Console.fail(scenarioFailed + " failed")
                : dryRun ? Console.warn("DRY RUN — nothing was executed")
                : cancelled ? Console.warn("CANCELLED" + (cancelReason == null ? "" : " — " + cancelReason))
                : scenarioTotal == 0 ? Console.warn("no scenarios were run")
                : Console.pass("all passed");

        if (scenarioCancelled > 0) {
            Console.println(String.format(Locale.ROOT, "scenarios: %3d | passed: %4d | cancelled: %2d | %s",
                    scenarioTotal, scenarioPassed, scenarioCancelled, scenarioStatus));
        } else if (scenarioSkipped > 0) {
            Console.println(String.format(Locale.ROOT, "scenarios: %3d | passed: %4d | skipped: %4d | %s",
                    scenarioTotal, scenarioPassed, scenarioSkipped, scenarioStatus));
        } else {
            Console.println(String.format(Locale.ROOT, "scenarios: %3d | passed: %4d | %s",
                    scenarioTotal, scenarioPassed, scenarioStatus));
        }

        // Footer with version, env, and HTML report (URL last for easy clicking)
        Console.println(Console.cyan("-".repeat(60)));
        StringBuilder footer = new StringBuilder("Karate " + Globals.KARATE_VERSION);
        if (env != null && !env.isEmpty()) {
            footer.append(" | env: ").append(Console.cyan(env));
        }
        if (reportUrl != null) {
            footer.append(" | HTML report:");
            Console.println(footer.toString());
            Console.println(reportUrl);
        } else {
            Console.println(footer.toString());
        }

        // Final line - colored based on result, matches URL length
        String endLine = isFailed() ? Console.fail("=".repeat(finalLineLength)) : Console.pass("=".repeat(finalLineLength));
        Console.println(endLine);
    }

    /**
     * Get sum of all scenario execution times (thread time).
     */
    public long getThreadTimeMillis() {
        return featureResults.stream()
                .mapToLong(FeatureResult::getDurationMillis)
                .sum();
    }

    /**
     * Get list of failed features.
     */
    public List<FeatureResult> getFailedFeatures() {
        List<FeatureResult> failed = new ArrayList<>();
        for (FeatureResult fr : featureResults) {
            if (fr.isFailed()) {
                failed.add(fr);
            }
        }
        return failed;
    }

    /**
     * Get all error messages from failed scenarios. Each entry leads with the feature-file
     * location ({@code path.feature:line}) and the offending step — callers routinely join this
     * list into a JUnit assertion message, and without the header that surface (and the surefire
     * {@code [ERROR]} echo of it) shows only the match diff with no hint which step failed.
     *
     * @see ScenarioResult#getFailureMessageWithLocation()
     */
    public List<String> getErrors() {
        List<String> errors = new ArrayList<>();
        for (FeatureResult fr : featureResults) {
            for (ScenarioResult sr : fr.getScenarioResults()) {
                if (sr.isFailed()) {
                    String message = sr.getFailureMessageWithLocation();
                    if (message != null) {
                        errors.add(message);
                    }
                }
            }
        }
        return errors;
    }

}
