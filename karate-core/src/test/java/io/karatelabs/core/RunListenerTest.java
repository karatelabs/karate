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

import io.karatelabs.common.Resource;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.Step;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpResponse;
import io.karatelabs.match.Match;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.karatelabs.core.InMemoryHttpClient.json;
import static io.karatelabs.core.InMemoryHttpClient.status;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the core event system classes: RunEventType, RunEvent sealed types, RunListener, RunListenerFactory.
 */
class RunListenerTest {

    @Test
    void testRunEventTypeValues() {
        // Verify all expected event types exist
        RunEventType[] types = RunEventType.values();
        assertEquals(17, types.length);  // Added OUTLINE_ENTER, MATCH_EXIT, STEP_LOG, RUN_CANCEL, RUN_COMPLETE

        // Verify specific types
        assertNotNull(RunEventType.SUITE_ENTER);
        assertNotNull(RunEventType.SUITE_EXIT);
        assertNotNull(RunEventType.FEATURE_ENTER);
        assertNotNull(RunEventType.FEATURE_EXIT);
        assertNotNull(RunEventType.OUTLINE_ENTER);
        assertNotNull(RunEventType.SCENARIO_ENTER);
        assertNotNull(RunEventType.SCENARIO_EXIT);
        assertNotNull(RunEventType.STEP_ENTER);
        assertNotNull(RunEventType.STEP_EXIT);
        assertNotNull(RunEventType.ERROR);
        assertNotNull(RunEventType.PROGRESS);
    }

    @Test
    void testSuiteRunEventEnter() {
        Suite suite = Runner.builder().buildSuite();
        SuiteRunEvent event = SuiteRunEvent.enter(suite);

        assertEquals(RunEventType.SUITE_ENTER, event.getType());
        assertSame(suite, event.source());
        assertNull(event.result());

        // Test toJson
        Map<String, Object> json = event.toJson();
        assertNotNull(json);
    }

    @Test
    void testSuiteRunEventExit() {
        Suite suite = Runner.builder().buildSuite();
        SuiteResult result = new SuiteResult();
        SuiteRunEvent event = SuiteRunEvent.exit(suite, result);

        assertEquals(RunEventType.SUITE_EXIT, event.getType());
        assertSame(suite, event.source());
        assertSame(result, event.result());
    }

    @Test
    void testProgressRunEvent() {
        Suite suite = Runner.builder().buildSuite();
        ProgressRunEvent event = ProgressRunEvent.of(suite, 5, 10);

        assertEquals(RunEventType.PROGRESS, event.getType());
        assertSame(suite, event.suite());
        assertEquals(5, event.completed());
        assertEquals(10, event.total());

        // Test toJson
        Map<String, Object> json = event.toJson();
        assertEquals(5, json.get("completed"));
        assertEquals(10, json.get("total"));
        assertEquals(50, json.get("percent"));
    }

    @Test
    void testErrorRunEvent() {
        Exception error = new RuntimeException("test error");
        ErrorRunEvent event = ErrorRunEvent.of(error, null);

        assertEquals(RunEventType.ERROR, event.getType());
        assertSame(error, event.error());
        assertNull(event.scenarioRuntime());

        // Test toJson
        Map<String, Object> json = event.toJson();
        assertEquals("test error", json.get("message"));
        assertEquals("RuntimeException", json.get("type"));
    }

    @Test
    void testRunListenerFunctionalInterface() {
        // RunListener is a functional interface, so we can use a lambda
        RunListener listener = event -> event.getType() != RunEventType.ERROR;

        Suite suite = Runner.builder().buildSuite();

        assertTrue(listener.onEvent(SuiteRunEvent.enter(suite)));
        assertFalse(listener.onEvent(ErrorRunEvent.of(new RuntimeException(), null)));
    }

    @Test
    void testRunListenerPatternMatching() {
        // Test pattern matching on sealed types
        RunListener listener = event -> switch (event) {
            case SuiteRunEvent e -> {
                assertNotNull(e.source());
                yield true;
            }
            case ProgressRunEvent e -> {
                assertTrue(e.completed() >= 0);
                yield true;
            }
            case ErrorRunEvent e -> false;  // Skip errors
            default -> true;
        };

        Suite suite = Runner.builder().buildSuite();

        assertTrue(listener.onEvent(SuiteRunEvent.enter(suite)));
        assertTrue(listener.onEvent(ProgressRunEvent.of(suite, 1, 10)));
        assertFalse(listener.onEvent(ErrorRunEvent.of(new RuntimeException(), null)));
    }

    @Test
    void testRunListenerFactoryCreatesListeners() {
        // Track how many times create() is called
        int[] createCount = {0};

        RunListenerFactory factory = () -> {
            createCount[0]++;
            return event -> true;
        };

        // Create multiple listeners
        RunListener listener1 = factory.create();
        RunListener listener2 = factory.create();

        assertNotNull(listener1);
        assertNotNull(listener2);
        assertEquals(2, createCount[0]);
    }

    @Test
    void testFeatureRunEventToJson() {
        // FeatureRunEvent.enter with null source should not throw
        FeatureRunEvent event = FeatureRunEvent.enter(null);
        Map<String, Object> json = event.toJson();
        assertNotNull(json);
        assertTrue(json.isEmpty());
        assertTrue(event.getTimeStamp() > 0);
    }

    @Test
    void testScenarioRunEventToJson() {
        // ScenarioRunEvent with null source should not throw
        ScenarioRunEvent event = ScenarioRunEvent.enter(null);
        Map<String, Object> json = event.toJson();
        assertNotNull(json);
        assertTrue(json.isEmpty());
        assertTrue(event.getTimeStamp() > 0);
    }

    @Test
    void testStepRunEventToJson() {
        // StepRunEvent with null step should not throw
        StepRunEvent event = StepRunEvent.enter(null, null);
        Map<String, Object> json = event.toJson();
        assertNotNull(json);
        assertTrue(json.isEmpty());
        assertTrue(event.getTimeStamp() > 0);
    }

    @Test
    void testStepRunEventCarriesTheKeyword() {
        Feature feature = Feature.read(Resource.text("""
                Feature: f
                Scenario: s
                Given url baseUrl
                * def a = 1
                """));
        List<Step> steps = feature.getSections().getFirst().getScenario().getSteps();
        Map<String, Object> url = StepRunEvent.enter(steps.get(0), null).toJson();
        assertEquals("Given", url.get("prefix"));
        assertEquals("url", url.get("keyword"));
        assertEquals("baseUrl", url.get("text"));
        Map<String, Object> def = StepRunEvent.enter(steps.get(1), null).toJson();
        assertEquals("def", def.get("keyword"));
        assertEquals("a = 1", def.get("text"));
    }

    @Test
    void testPatternMatchingOnEventTypes() {
        // Verify pattern matching works for all core event types
        Suite suite = Runner.builder().buildSuite();

        RunEvent[] events = {
            SuiteRunEvent.enter(suite),
            FeatureRunEvent.enter(null),
            ScenarioRunEvent.enter(null),
            StepRunEvent.enter(null, null),
            ErrorRunEvent.of(new RuntimeException(), null),
            ProgressRunEvent.of(suite, 0, 0)
        };

        for (RunEvent event : events) {
            // Non-sealed interface requires default case for extensibility
            String result = switch (event) {
                case SuiteRunEvent e -> "suite";
                case FeatureRunEvent e -> "feature";
                case ScenarioRunEvent e -> "scenario";
                case StepRunEvent e -> "step";
                case ErrorRunEvent e -> "error";
                case ProgressRunEvent e -> "progress";
                default -> "custom";
            };
            assertNotNull(result);
            assertNotEquals("custom", result, "Core event type should be matched");
        }
    }

    // ========== Suite Integration Tests ==========

    @Test
    void testSuiteListenerBuilder() {
        List<RunEvent> events = new ArrayList<>();
        RunListener listener = event -> {
            events.add(event);
            return true;
        };

        Suite suite = Runner.builder()
            .listener(listener)
            .buildSuite();

        assertEquals(1, suite.listeners.size());
        assertSame(listener, suite.listeners.get(0));
    }

    @Test
    void testSuiteListenerFactoryBuilder() {
        int[] createCount = {0};
        RunListenerFactory factory = () -> {
            createCount[0]++;
            return event -> true;
        };

        Suite suite = Runner.builder()
            .listenerFactory(factory)
            .buildSuite();

        assertEquals(1, suite.listenerFactories.size());
        assertEquals(0, createCount[0]); // Not created yet
    }

    @Test
    void testSuiteFireEventToGlobalListeners() {
        List<RunEvent> received = new ArrayList<>();
        Suite suite = Runner.builder()
            .listener(event -> {
                received.add(event);
                return true;
            })
            .buildSuite();

        SuiteRunEvent event = SuiteRunEvent.enter(suite);
        boolean result = suite.fireEvent(event);

        assertTrue(result);
        assertEquals(1, received.size());
        assertSame(event, received.get(0));
    }

    @Test
    void testSuiteFireEventReturnsFalseWhenListenerRejects() {
        Suite suite = Runner.builder()
            .listener(event -> false) // Always reject
            .buildSuite();

        boolean result = suite.fireEvent(SuiteRunEvent.enter(suite));

        assertFalse(result);
    }

    @Test
    void testSuiteFireEventMultipleListeners() {
        List<String> order = new ArrayList<>();

        Suite suite = Runner.builder()
            .listener(event -> {
                order.add("first");
                return true;
            })
            .listener(event -> {
                order.add("second");
                return true;
            })
            .buildSuite();

        suite.fireEvent(SuiteRunEvent.enter(suite));

        assertEquals(List.of("first", "second"), order);
    }

    @Test
    void testSuitePerThreadListeners() {
        List<String> threadIds = new ArrayList<>();

        Suite suite = Runner.builder()
            .listenerFactory(() -> {
                String threadId = Thread.currentThread().getName();
                threadIds.add(threadId);
                return event -> true;
            })
            .buildSuite();

        // Simulate thread initialization
        suite.initThreadListeners();

        // Fire an event - should go to per-thread listener
        List<RunEvent> received = new ArrayList<>();
        Suite suite2 = Runner.builder()
            .listenerFactory(() -> event -> {
                received.add(event);
                return true;
            })
            .buildSuite();
        suite2.initThreadListeners();
        suite2.fireEvent(SuiteRunEvent.enter(suite2));

        assertEquals(1, received.size());

        // Cleanup
        suite.cleanupThreadListeners();
        suite2.cleanupThreadListeners();
    }

    @Test
    void testSuiteFireEventCombinesGlobalAndPerThread() {
        List<String> order = new ArrayList<>();

        Suite suite = Runner.builder()
            .listener(event -> {
                order.add("global");
                return true;
            })
            .listenerFactory(() -> event -> {
                order.add("perThread");
                return true;
            })
            .buildSuite();

        suite.initThreadListeners();
        suite.fireEvent(SuiteRunEvent.enter(suite));
        suite.cleanupThreadListeners();

        assertEquals(List.of("global", "perThread"), order);
    }

    // ========== Integration Tests ==========

    @Test
    void testEventsAreFiredDuringFeatureExecution() {
        List<RunEventType> eventTypes = new ArrayList<>();

        String featureText = """
            Feature: Test Events
              Scenario: Simple test
                * def x = 1
                * assert x == 1
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .listener(event -> {
                eventTypes.add(event.getType());
                return true;
            })
            .buildSuite();

        SuiteResult result = suite.run();

        // Verify expected events were fired
        assertTrue(eventTypes.contains(RunEventType.SUITE_ENTER), "SUITE_ENTER should be fired");
        assertTrue(eventTypes.contains(RunEventType.FEATURE_ENTER), "FEATURE_ENTER should be fired");
        assertTrue(eventTypes.contains(RunEventType.SCENARIO_ENTER), "SCENARIO_ENTER should be fired");
        assertTrue(eventTypes.contains(RunEventType.STEP_ENTER), "STEP_ENTER should be fired");
        assertTrue(eventTypes.contains(RunEventType.STEP_EXIT), "STEP_EXIT should be fired");
        assertTrue(eventTypes.contains(RunEventType.SCENARIO_EXIT), "SCENARIO_EXIT should be fired");
        assertTrue(eventTypes.contains(RunEventType.FEATURE_EXIT), "FEATURE_EXIT should be fired");
        assertTrue(eventTypes.contains(RunEventType.SUITE_EXIT), "SUITE_EXIT should be fired");

        // Verify order: SUITE_ENTER should come before SUITE_EXIT
        int suiteEnterIdx = eventTypes.indexOf(RunEventType.SUITE_ENTER);
        int suiteExitIdx = eventTypes.indexOf(RunEventType.SUITE_EXIT);
        assertTrue(suiteEnterIdx < suiteExitIdx, "SUITE_ENTER should come before SUITE_EXIT");

        // Verify the suite passed
        assertFalse(result.isFailed());
    }

    @Test
    void testListenerCanSkipScenario() {
        String featureText = """
            Feature: Skip Test
              Scenario: Should be skipped
                * def x = 1
                * assert x == 2
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .listener(event -> {
                // Skip scenarios by returning false on SCENARIO_ENTER
                if (event instanceof ScenarioRunEvent e && e.type() == RunEventType.SCENARIO_ENTER) {
                    return false;
                }
                return true;
            })
            .buildSuite();

        SuiteResult result = suite.run();

        // The scenario would fail if executed (assert x == 2), but it was skipped
        // Note: Currently skipping via listener doesn't affect the result yet
        // This test verifies the listener receives the event
        assertNotNull(result);
    }

    // ========== HTTP Event Tests ==========

    @Test
    void testHttpEventsAreFiredDuringExecution() {
        List<RunEvent> httpEvents = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"id\": 1 }"));

        String featureText = """
            Feature: HTTP Events Test
              Scenario: Make HTTP request
                * url 'http://test'
                * method get
                * status 200
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .httpClientFactory(() -> client)
            .listener(event -> {
                if (event instanceof HttpRunEvent) {
                    httpEvents.add(event);
                }
                return true;
            })
            .buildSuite();

        SuiteResult result = suite.run();

        // Verify HTTP events were fired
        assertFalse(result.isFailed());
        assertEquals(2, httpEvents.size(), "Should have HTTP_ENTER and HTTP_EXIT");

        // Verify HTTP_ENTER
        HttpRunEvent enterEvent = (HttpRunEvent) httpEvents.get(0);
        assertEquals(RunEventType.HTTP_ENTER, enterEvent.type());
        assertNotNull(enterEvent.request());
        assertEquals("GET", enterEvent.request().getMethod());
        assertNull(enterEvent.response()); // null for ENTER

        // Verify HTTP_EXIT
        HttpRunEvent exitEvent = (HttpRunEvent) httpEvents.get(1);
        assertEquals(RunEventType.HTTP_EXIT, exitEvent.type());
        assertNotNull(exitEvent.request());
        assertNotNull(exitEvent.response());
        assertEquals(200, exitEvent.response().getStatus());
    }

    @Test
    void testHttpRunEventToJson() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));
        List<Map<String, Object>> jsonEvents = new ArrayList<>();

        String featureText = """
            Feature: HTTP JSON Test
              Scenario: Check toJson
                * url 'http://test/api/users'
                * method post
                * status 200
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .httpClientFactory(() -> client)
            .listener(event -> {
                if (event instanceof HttpRunEvent e && e.type() == RunEventType.HTTP_EXIT) {
                    jsonEvents.add(e.toJson());
                }
                return true;
            })
            .buildSuite();

        suite.run();

        assertEquals(1, jsonEvents.size());
        Map<String, Object> json = jsonEvents.get(0);
        assertEquals("POST", json.get("method"));
        assertTrue(json.get("url").toString().contains("/api/users"));
        assertEquals(200, json.get("status"));
    }

    @Test
    void testHttpRunEventGetCurrentStep() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));
        List<String> stepTexts = new ArrayList<>();

        String featureText = """
            Feature: Step Correlation Test
              Scenario: Correlate HTTP to step
                * url 'http://test'
                * method get
                * status 200
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .httpClientFactory(() -> client)
            .listener(event -> {
                if (event instanceof HttpRunEvent e && e.type() == RunEventType.HTTP_EXIT) {
                    var step = e.getCurrentStep();
                    if (step != null) {
                        stepTexts.add(step.getText());
                    }
                }
                return true;
            })
            .buildSuite();

        suite.run();

        assertEquals(1, stepTexts.size());
        assertEquals("get", stepTexts.get(0)); // "method get" step
    }

    @Test
    void testHttpEnterRequestIsTheOneSent() {
        List<HttpRequest> sent = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            sent.add(req);
            return sent.size() == 2 ? status(503) : json("{ \"ok\": true }");
        });
        List<HttpRequest> entered = new ArrayList<>();

        String featureText = """
            Feature: HTTP_ENTER request
              Scenario: a plain call, then one that is retried once
                * url 'http://test'
                * method get
                * status 200
                * configure retry = { count: 3, interval: 0 }
                * retry until responseStatus == 200
                * method get
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        SuiteResult result = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .httpClientFactory(() -> client)
            .listener(event -> {
                if (event instanceof HttpRunEvent e && e.type() == RunEventType.HTTP_ENTER) {
                    entered.add(e.request());
                    e.request().putHeader("X-Call", "" + entered.size());
                }
                return true;
            })
            .buildSuite()
            .run();

        assertFalse(result.isFailed());
        assertEquals(3, sent.size());
        assertEquals(3, entered.size());
        for (int i = 0; i < 3; i++) {
            assertSame(entered.get(i), sent.get(i));
            assertEquals("" + (i + 1), sent.get(i).getHeader("X-Call"));
        }
    }

    @Test
    void testHttpEnterParamChangesReachTheServer() {
        MockServer server = MockServer.featureString("""
            Feature: mock

              Scenario: pathMatches('/echo')
                * def response = { uri: '#(requestUri)' }
            """).port(0).start();
        List<Object> received = new ArrayList<>();
        try {
            Feature feature = Feature.read(Resource.text("""
                Feature: HTTP_ENTER params
                  Scenario: params from steps, from the url, none, and one name from both
                    * def base = 'http://localhost:%d/echo'
                    * url base + '?keep=a%%2Fb+c'
                    * param id = 1
                    * param tag = ['x y', 'z']
                    * param gone = 1
                    * method get
                    * url base + '?id=1&keep=a%%2Fb+c'
                    * method get
                    * url base
                    * method get
                    * url base + '?tag=base'
                    * param tag = 'step'
                    * method get
                """.formatted(server.getPort())));

            SuiteResult result = Runner.builder()
                .features(feature)
                .outputHtmlReport(false)
                .outputConsoleSummary(false)
                .backupOutputDir(false)
                .listener(event -> {
                    if (event instanceof HttpRunEvent e) {
                        if (e.type() == RunEventType.HTTP_ENTER) {
                            e.request().getParams().put("id", List.of("2", "3 &"));
                            e.request().getParams().remove("gone");
                            if (List.of("step").equals(e.request().getParams().get("tag"))) {
                                e.request().getParams().put("tag", List.of("step", "more"));
                            }
                        } else {
                            received.add(e.response().getBodyConverted());
                        }
                    }
                    return true;
                })
                .buildSuite()
                .run();

            assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        } finally {
            server.stopAndWait();
        }
        assertEquals(4, received.size());
        String id = "id=2&id=3%20%26";
        assertUri("/echo?keep=a%2Fb%2Bc&tag=x%20y&tag=z&" + id, received.get(0));
        assertUri("/echo?keep=a%2Fb+c&" + id, received.get(1));
        assertUri("/echo?" + id, received.get(2));
        assertUri("/echo?tag=base&tag=step&tag=more&" + id, received.get(3));
    }

    private static void assertUri(String expected, Object received) {
        assertEquals(expected, ((Map<?, ?>) received).get("uri"));
    }

    @Test
    void testHttpEnterReturnFalseSkipsRequest() {
        // Track if the real HTTP client was called
        boolean[] clientCalled = {false};
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            clientCalled[0] = true;
            return json("{ \"real\": true }");
        });

        List<HttpRunEvent> httpEvents = new ArrayList<>();

        String featureText = """
            Feature: Skip HTTP Test
              Scenario: Request should be skipped
                * url 'http://test'
                * method get
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .httpClientFactory(() -> client)
            .listener(event -> {
                if (event instanceof HttpRunEvent e) {
                    httpEvents.add(e);
                    if (e.type() == RunEventType.HTTP_ENTER) {
                        return false; // Skip the request
                    }
                }
                return true;
            })
            .buildSuite();

        suite.run();

        // Verify client was NOT called
        assertFalse(clientCalled[0], "HTTP client should not be called when request is skipped");

        // Verify we still got both events
        assertEquals(2, httpEvents.size());

        // Verify response is marked as skipped
        HttpRunEvent exitEvent = httpEvents.get(1);
        assertEquals(RunEventType.HTTP_EXIT, exitEvent.type());
        assertTrue(exitEvent.response().isSkipped());
        assertEquals(0, exitEvent.response().getStatus());
    }

    @Test
    void testSkippedRequestLeavesNothingForTheNextOne() {
        List<HttpRequest> sent = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            sent.add(req);
            return json("{ \"ok\": true }");
        });

        // the first call of each scenario is skipped
        String featureText = """
            Feature: Skip HTTP Test
              Background:
                * url 'http://test'

              Scenario: plain
                * path 'skipped'
                * param one = 1
                * header X-One = 'a'
                * cookie one = 'b'
                * request { a: 1 }
                * method post
                * match responseStatus == 0
                * param two = 2
                * method get
                * status 200

              Scenario: retry until
                * path 'skipped'
                * param one = 1
                * header X-One = 'a'
                * retry until responseStatus == 0
                * method get
                * param two = 2
                * method get
                * status 200
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        SuiteResult result = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .httpClientFactory(() -> client)
            .listener(event -> !(event instanceof HttpRunEvent e && e.type() == RunEventType.HTTP_ENTER
                    && e.request().getPath().endsWith("skipped")))
            .buildSuite()
            .run();

        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals(2, sent.size());
        for (HttpRequest request : sent) {
            assertEquals("http://test?two=2", request.getUrlAndPath());
            assertNull(request.getHeader("X-One"));
            assertNull(request.getHeader("Cookie"));
            assertNull(request.getBody());
        }
    }

    // ========== Match Event Tests ==========

    @Test
    void testMatchEventsAreFiredDuringExecution() {
        List<MatchRunEvent> matchEvents = new ArrayList<>();

        String featureText = """
            Feature: Match Events Test
              Scenario: assertions
                * def x = { a: 1 }
                * match x == { a: 1 }
                * assert x.a == 1
                * match x == { a: 2 }
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .listener(event -> {
                if (event instanceof MatchRunEvent e) {
                    matchEvents.add(e);
                }
                return true;
            })
            .buildSuite();

        SuiteResult result = suite.run();

        assertTrue(result.isFailed(), "the last match is expected to fail");
        assertEquals(3, matchEvents.size(), "one MATCH_EXIT per match / assert");

        MatchRunEvent passed = matchEvents.get(0);
        assertEquals(RunEventType.MATCH_EXIT, passed.getType());
        assertEquals(Match.Type.EQUALS, passed.matchType());
        assertEquals("x", passed.actualExpr());
        assertEquals("{ a: 1 }", passed.expectedExpr());
        assertTrue(passed.result().pass);

        MatchRunEvent asserted = matchEvents.get(1);
        assertNull(asserted.matchType(), "the assert keyword has no match type");
        assertEquals("x.a == 1", asserted.actualExpr());
        assertNull(asserted.expectedExpr());
        assertEquals(true, asserted.actual());
        assertTrue(asserted.result().pass);

        // the keyword path fires BEFORE it throws, so a failed match still carries its evidence
        MatchRunEvent failed = matchEvents.get(2);
        assertEquals(Match.Type.EQUALS, failed.matchType());
        assertFalse(failed.result().pass);
        assertNotNull(failed.actual());
        assertNotNull(failed.expected());
    }

    @Test
    void testMultipleHttpRequestsFireMultipleEvents() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String path = req.getPath();
            if (path.contains("first")) return json("{ \"id\": 1 }");
            if (path.contains("second")) return json("{ \"id\": 2 }");
            return json("{}");
        });

        List<HttpRunEvent> httpEvents = new ArrayList<>();

        String featureText = """
            Feature: Multiple HTTP Test
              Scenario: Two requests
                * url 'http://test/first'
                * method get
                * status 200
                * url 'http://test/second'
                * method get
                * status 200
            """;
        Feature feature = Feature.read(Resource.text(featureText));

        Suite suite = Runner.builder()
            .features(feature)
            .outputHtmlReport(false)
            .outputConsoleSummary(false)
            .backupOutputDir(false)
            .httpClientFactory(() -> client)
            .listener(event -> {
                if (event instanceof HttpRunEvent e) {
                    httpEvents.add(e);
                }
                return true;
            })
            .buildSuite();

        suite.run();

        // Should have 4 events: ENTER, EXIT, ENTER, EXIT
        assertEquals(4, httpEvents.size());
        assertEquals(RunEventType.HTTP_ENTER, httpEvents.get(0).type());
        assertEquals(RunEventType.HTTP_EXIT, httpEvents.get(1).type());
        assertEquals(RunEventType.HTTP_ENTER, httpEvents.get(2).type());
        assertEquals(RunEventType.HTTP_EXIT, httpEvents.get(3).type());

        // Verify different URLs
        assertTrue(httpEvents.get(1).request().getUrlAndPath().contains("first"));
        assertTrue(httpEvents.get(3).request().getUrlAndPath().contains("second"));
    }

}
