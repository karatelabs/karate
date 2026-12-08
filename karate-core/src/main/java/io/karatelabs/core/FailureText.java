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
package io.karatelabs.core;

/**
 * Renders a failure's text for everything a run writes: the JSONL stream, the HTML report, JUnit XML,
 * Cucumber JSON, the console summary and the run's own log lines about a failed hook or scenario. The
 * error itself is untouched and stays on the in-memory results ({@link StepResult#getError()}).
 *
 * <p>An embedder sets one ({@link Runner.Builder#failureText}) where an error message can quote what the
 * run's evidence must not hold: a value read off a response and then asserted on.
 */
@FunctionalInterface
public interface FailureText {

    /** What a run writes when the renderer itself throws. */
    String WITHHELD = "(failure text withheld)";

    /**
     * @param error   the failure
     * @param runtime the scenario it failed in, called on that scenario's thread while its config is
     *                live; null for a failure outside any scenario
     * @return the text to write in place of {@code error.getMessage()}
     */
    String render(Throwable error, ScenarioRuntime runtime);

}
