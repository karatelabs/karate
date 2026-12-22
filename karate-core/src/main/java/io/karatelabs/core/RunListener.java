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

/**
 * Unified listener interface for runtime events.
 * Replaces the separate RuntimeHook and ResultListener interfaces with a single, consistent API.
 *
 * <p>Usage example:</p>
 * <pre>
 * Runner.path("classpath:features")
 *     .listener(event -> {
 *         if (event instanceof ScenarioRunEvent e &amp;&amp; e.getType() == RunEventType.SCENARIO_ENTER) {
 *             System.out.println("Starting: " + e.source().getScenario().getName());
 *         } else if (event instanceof StepRunEvent e &amp;&amp; e.getType() == RunEventType.STEP_EXIT) {
 *             StepResult sr = e.result();
 *             if (sr != null &amp;&amp; sr.isFailed()) {
 *                 System.out.println("Step failed: " + e.step().getText());
 *             }
 *         }
 *         return true;
 *     })
 *     .parallel(1);
 * </pre>
 *
 * <p>{@link RunEvent} carries only the type and timestamp; the runtime objects are on the concrete
 * event record ({@link ScenarioRunEvent}, {@link StepRunEvent}, {@link FeatureRunEvent}, ...).</p>
 *
 * <p>Thread safety: Events are fired on different threads during parallel execution.
 * Implementations must be thread-safe - avoid shared mutable state or use proper synchronization.</p>
 */
@FunctionalInterface
public interface RunListener {

    /**
     * Called for all runtime events.
     *
     * @param event the event containing type, runtime objects, and results
     * @return true to continue execution, false to skip (only meaningful for *_ENTER events)
     */
    boolean onEvent(RunEvent event);

}
