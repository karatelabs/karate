/*
 * The MIT License
 *
 * Copyright 2026 Karate Labs Inc.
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
package io.karatelabs.profiling.workload;

import io.karatelabs.core.Runner;
import io.karatelabs.core.SuiteResult;
import io.karatelabs.profiling.JvmConfig;
import io.karatelabs.profiling.ReportMode;
import io.karatelabs.profiling.RunShape;
import io.karatelabs.profiling.Workload;
import io.karatelabs.profiling.WorkloadContext;

import java.time.Duration;

/**
 * {@code match} steps with fuzzy {@code #?} markers, the same in every scenario of one suite:
 * a schema-like object match, {@code match each} over a list, single fields and one XML document.
 *
 * <p>A marker's JS and the actual side of a {@code match} are evaluated apart from step text,
 * so their cost does not show in the other suite workloads. Like {@code call-accumulation},
 * this workload owns its suite and {@code --iterations} is the scenario count.
 */
public class MatchMarkersWorkload implements Workload {

    private static final String FEATURE = "classpath:workload/match-markers.feature";

    private WorkloadContext context;

    @Override
    public String name() {
        return "match-markers";
    }

    @Override
    public String describe() {
        return "match steps with #? markers (object, match each, single fields, XML), the same "
                + "in every scenario of one suite. Measures evaluating marker JS and the actual "
                + "side of a match.";
    }

    @Override
    public boolean drivesOwnConcurrency() {
        return true;
    }

    @Override
    public JvmConfig jvm() {
        return new JvmConfig("768m", JvmConfig.Gc.G1);
    }

    @Override
    public RunShape shape() {
        return new RunShape(16, 2000, null, Duration.ZERO, Duration.ofMinutes(10));
    }

    @Override
    public void setup(WorkloadContext context) {
        this.context = context;
    }

    @Override
    public void iterate(int vu, long iteration) {
        long scenarios = context.iterations() > 0 ? context.iterations() : 1000;
        ReportMode reports = ReportMode.current();
        System.out.println("[workload] reports=" + reports);
        SuiteResult result = reports.applyTo(Runner.path(FEATURE))
                .systemProperty("profiling.scenarios", String.valueOf(scenarios))
                .outputConsoleSummary(false)
                .parallel(context.threads());
        System.out.println("[workload] scenarios=" + result.getScenarioCount()
                + " passed=" + result.getScenarioPassedCount()
                + " failed=" + result.getScenarioFailedCount());
    }

}
