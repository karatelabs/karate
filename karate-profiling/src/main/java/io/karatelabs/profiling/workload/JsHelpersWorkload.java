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
 * JS that lives outside step text: {@code .js} helpers loaded with {@code read()},
 * {@code call read()} and {@code karate.call()}, and JS doc strings, the same in every scenario
 * of one suite.
 *
 * <p>The other suite workloads evaluate JS only as step expressions, so a cost that is specific
 * to these two sources, such as parsing a file on every read, does not show in them. Like
 * {@code call-accumulation}, this workload owns its suite and {@code --iterations} is the
 * scenario count.
 */
public class JsHelpersWorkload implements Workload {

    private static final String FEATURE = "classpath:workload/js-helpers.feature";

    private WorkloadContext context;

    @Override
    public String name() {
        return "js-helpers";
    }

    @Override
    public String describe() {
        return ".js helpers read three ways and JS doc strings, the same in every scenario of one "
                + "suite. Measures evaluating JS that lives in files and doc strings rather than in "
                + "step text.";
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
