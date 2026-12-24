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
import io.karatelabs.http.AuthHandler;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpRequestBuilder;
import io.karatelabs.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.karatelabs.core.InMemoryHttpClient.json;
import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A request sent through {@code karate.http()} gets what a {@code method} step adds from {@code configure}, under
 * what its script set, on a builder that is not the steps' own.
 */
public class KarateHttpConfigureTest {

    final List<HttpRequest> received = Collections.synchronizedList(new ArrayList<>());

    final InMemoryHttpClient client = new InMemoryHttpClient(req -> {
        received.add(req);
        if (req.getPath().endsWith("/token")) {
            return json("{ \"access_token\": \"tok\", \"token\": \"tok\", \"expires_in\": 3600 }");
        }
        HttpResponse response = json("{ \"ok\": true }");
        if (req.getPath().endsWith("/login")) {
            response.setHeader("Set-Cookie", List.of("sid=abc123; Path=/"));
        } else if (req.getPath().endsWith("/login2")) {
            response.setHeader("Set-Cookie", List.of("js=1; Path=/"));
        }
        return response;
    });

    static final String BASIC = "Basic " + Base64.getEncoder().encodeToString("user:pass".getBytes());

    String sent(int i) {
        return received.get(i).getMethod() + " " + received.get(i).getUrlAndPath();
    }

    String header(int i, String name) {
        return received.get(i).getHeader(name);
    }

    @Test
    void basicAuth() {
        assertPassed(run(client, """
            * configure auth = { type: 'basic', username: 'user', password: 'pass' }
            * def res = karate.http('http://test/items').get()
            * match res.status == 200
            * url 'http://test/other'
            * def res = karate.http().path('x').post({ a: 1 })
            """));
        assertEquals(List.of("GET http://test/items", "POST http://test/other/x"), List.of(sent(0), sent(1)));
        assertEquals(BASIC, header(0, "Authorization"));
        assertEquals(BASIC, header(1, "Authorization"));
    }

    @Test
    void bearerAuthFromConfigJsStyleConfigure() {
        assertPassed(run(client, """
            * karate.configure('auth', { type: 'bearer', token: 'abc' })
            * def http = karate.http('http://test')
            * http.path('one').get()
            * http.path('two').get()
            """));
        assertEquals("Bearer abc", header(0, "Authorization"));
        assertEquals("Bearer abc", header(1, "Authorization"), "a builder sent again gets configure again");
    }

    @Test
    void oauth2TokenFetchedOnceAndItsRequestIsNotConfigured() {
        assertPassed(run(client, """
            * configure headers = { 'X-Configured': 'yes' }
            * configure auth = { type: 'oauth2', accessTokenUrl: 'http://test/token', clientId: 'app', clientSecret: 's3c' }
            * karate.http('http://test/one').get()
            * karate.http('http://test/two').get()
            """));
        assertEquals(List.of("POST http://test/token", "GET http://test/one", "GET http://test/two"),
                List.of(sent(0), sent(1), sent(2)));
        assertNull(header(0, "X-Configured"));
        assertNull(header(0, "Authorization"));
        assertEquals("Bearer tok", header(1, "Authorization"));
        assertEquals("yes", header(1, "X-Configured"));
        assertEquals("Bearer tok", header(2, "Authorization"));
    }

    @Test
    void configuredHeadersMapAndFunction() {
        assertPassed(run(client, """
            * def live = { 'X-One': 'before', 'X-List': ['a', 'b'] }
            * configure headers = live
            * live['X-One'] = 'after'
            * karate.http('http://test/items').get()
            * configure headers = function(request){ return { 'X-Method': request.method, 'X-Url': request.url } }
            * karate.http('http://test/items').param('q', 'a').post({ a: 1 })
            """));
        assertEquals("after", header(0, "X-One"));
        assertEquals(List.of("a", "b"), received.get(0).getHeaderValues("X-List"));
        assertEquals("POST", header(1, "X-Method"));
        assertEquals("http://test/items?q=a", header(1, "X-Url"));
        assertNull(header(1, "X-One"));
    }

    @Test
    void configuredCookiesAndCookieJar() {
        assertPassed(run(client, """
            * configure cookies = { one: '1', two: '2' }
            * url 'http://test/login'
            * method get
            * karate.http('http://test/items').cookie('one', 'script').get()
            * karate.http('http://test/login2').get()
            * url 'http://test/items'
            * method get
            """));
        assertNull(received.get(0).getCookies().get("sid"));
        var cookies = received.get(1).getCookies();
        assertEquals("abc123", cookies.get("sid").get("value"), "from the jar");
        assertEquals("2", cookies.get("two").get("value"));
        assertEquals("script", cookies.get("one").get("value"), "a cookie the script set is kept, as a step's is");
        assertEquals("1", received.get(3).getCookies().get("one").get("value"));
        assertNull(received.get(3).getCookies().get("js"), "only a method step's response fills the jar");
    }

    @Test
    void cookieTheScriptSetIsSentAloneOverAStoredOneWithAPath() {
        assertPassed(run(client, """
            * url 'http://test/login'
            * method get
            * karate.http('http://test/items').cookie('sid', 'mine').get()
            * karate.http('http://test/items').get()
            """));
        assertEquals("sid=mine", header(1, "Cookie"));
        assertEquals("sid=abc123", header(2, "Cookie"));
    }

    @Test
    void configuredUrlIsTheBaseWhenNoneIsGiven() {
        assertPassed(run(client, """
            * configure url = 'http://test/configured'
            * karate.http().path('a').get()
            * karate.http('http://test/given').path('b').get()
            * url 'http://test/step'
            * karate.http().path('c').get()
            """));
        assertEquals(List.of("GET http://test/configured/a", "GET http://test/given/b", "GET http://test/step/c"),
                List.of(sent(0), sent(1), sent(2)));
    }

    @Test
    void headerTheScriptSetWins() {
        assertPassed(run(client, """
            * configure headers = { 'X-One': 'configured', 'X-Two': 'configured', 'Content-Type': 'text/plain' }
            * karate.http('http://test/items').header('x-one', 'script').post({ a: 1 })
            * configure headers = function(){ return { 'X-One': 'configured', 'Content-Type': 'text/plain' } }
            * karate.http('http://test/items').header('x-one', 'script').post({ a: 1 })
            * karate.http('http://test/items').contentType('application/xml').post('<a/>')
            """));
        for (int i = 0; i < 2; i++) {
            assertEquals("script", header(i, "X-One"));
            assertEquals(1, received.get(i).getHeaderValues("X-One").size());
            assertTrue(header(i, "Content-Type").startsWith("text/plain"), header(i, "Content-Type"));
        }
        assertEquals("configured", header(0, "X-Two"));
        assertTrue(header(2, "Content-Type").startsWith("application/xml"), header(2, "Content-Type"));
    }

    @Test
    void authorizationHeaderTheScriptSetIsSentAsSet() {
        assertPassed(run(client, """
            * configure auth = { type: 'basic', username: 'user', password: 'pass' }
            * karate.http('http://test/items').header('authorization', 'Custom abc').get()
            * karate.http('http://test/items').headers({ Authorization: 'Custom def' }).get()
            * karate.http('http://test/items').get()
            """));
        assertEquals("Custom abc", header(0, "Authorization"));
        assertEquals("Custom def", header(1, "Authorization"));
        assertEquals(BASIC, header(2, "Authorization"));
    }

    @Test
    void authNullSendsNoAuthAndAuthMapReplacesIt() {
        assertPassed(run(client, """
            * configure headers = { 'X-One': '1' }
            * configure auth = { type: 'basic', username: 'user', password: 'pass' }
            * karate.http('http://test/items').auth(null).get()
            * karate.http('http://test/items').auth({ type: 'bearer', token: 'mine' }).get()
            * def http = karate.http('http://test/items')
            * http.auth({ type: 'oauth2', accessTokenUrl: '/token', clientId: 'app', clientSecret: 's3c' }).get()
            * http.auth({ type: 'oauth2', accessTokenUrl: '/token', clientId: 'app', clientSecret: 's3c' }).get()
            * http.get()
            """));
        assertNull(header(0, "Authorization"));
        assertEquals("1", header(0, "X-One"));
        assertEquals("Bearer mine", header(1, "Authorization"));
        assertEquals(List.of("POST http://test/token", "GET http://test/items", "GET http://test/items"),
                List.of(sent(2), sent(3), sent(4)), "the suite keeps the token of an auth given per call too");
        assertEquals("Bearer tok", header(4, "Authorization"));
        assertEquals(BASIC, header(5, "Authorization"), "auth(...) is for one request");
    }

    @Test
    void authOfATypeTheClientAnswersOrUnknownFails() {
        assertFailedWith(run(client, "* karate.http('http://test').auth({ type: 'digest', username: 'u', password: 'p' }).get()"),
                "configure auth");
        assertFailedWith(run(client, "* karate.http('http://test').auth({ type: 'nope' }).get()"), "not supported: nope");
        assertFailedWith(run(client, "* karate.http('http://test').auth('basic').get()"), "auth() needs a map");
        assertFailedWith(run(client, "* karate.http('http://test').auth().get()"), "auth() needs a map");
        assertEquals(0, received.size());
    }

    @Test
    void authNullDropsAConfiguredAuthorizationHeader() {
        assertPassed(run(client, """
            * configure headers = { Authorization: 'Configured', 'X-One': '1' }
            * karate.http('http://test/items').get()
            * karate.http('http://test/items').auth(null).get()
            * karate.http('http://test/items').auth(null).header('authorization', 'Mine').get()
            * configure headers = function(){ return { AUTHORIZATION: 'Configured', 'X-One': '1' } }
            * karate.http('http://test/items').auth(null).get()
            """));
        assertEquals("Configured", header(0, "Authorization"));
        assertNull(header(1, "Authorization"));
        assertEquals("1", header(1, "X-One"));
        assertEquals("Mine", header(2, "Authorization"));
        assertNull(header(3, "Authorization"));
        assertEquals("1", header(3, "X-One"));
    }

    @Test
    void authSetByAConfiguredFunctionOnTheBuilderItIsSendingForIsTheScriptsAuth() {
        assertPassed(run(client, """
            * configure auth = { type: 'basic', username: 'user', password: 'pass' }
            * def h1 = karate.http('http://test/items')
            * configure headers = function(){ h1.auth(null); return { Authorization: 'Configured', 'X-One': '1' } }
            * h1.get()
            * def h2 = karate.http('http://test/items')
            * configure headers = function(){ h2.auth({ type: 'bearer', token: 'mine' }); return { 'X-One': '2' } }
            * h2.get()
            * def h3 = karate.http('http://test/items')
            * configure headers = null
            * configure cookies = function(){ h3.auth(null); return { c: '1' } }
            * h3.get()
            * configure cookies = null
            * karate.http('http://test/items').get()
            """));
        assertNull(header(0, "Authorization"));
        assertEquals("1", header(0, "X-One"));
        assertEquals("Bearer mine", header(1, "Authorization"));
        assertEquals("2", header(1, "X-One"));
        assertNull(header(2, "Authorization"));
        assertEquals("c=1", header(2, "Cookie"));
        assertEquals(BASIC, header(3, "Authorization"));
    }

    static final AtomicInteger APPLIED = new AtomicInteger();

    public static AuthHandler countingAuth() {
        return new AuthHandler() {
            @Override
            public void apply(HttpRequestBuilder builder) {
                builder.header("Authorization", "Counted " + APPLIED.incrementAndGet());
            }

            @Override
            public String getType() {
                return "counting";
            }
        };
    }

    @Test
    void authOfTheScriptIsAppliedOnceAfterAHeadersFunctionThatSeesNone() {
        APPLIED.set(0);
        assertPassed(run(client, """
            * configure headers = function(request){ return { 'X-Seen': '' + request.header('Authorization') } }
            * def counting = Java.type('io.karatelabs.core.KarateHttpConfigureTest').countingAuth()
            * karate.http('http://test/items').auth(counting).get()
            * karate.http('http://test/items').auth({ type: 'hawk', authId: 'id', authKey: 'key', algorithm: 'sha256' }).get()
            """));
        assertEquals(1, APPLIED.get());
        assertEquals("Counted 1", header(0, "Authorization"));
        assertEquals("null", header(0, "X-Seen"));
        assertTrue(header(1, "Authorization").startsWith("Hawk id=\"id\""), header(1, "Authorization"));
        assertEquals("null", header(1, "X-Seen"));
    }

    @Test
    void protocolParamsAnAuthPutInTheQueryAreGoneFromABuilderSentAgain() {
        assertPassed(run(client, """
            * def http = karate.http('http://test/items?a=1')
            * http.auth({ type: 'oauth1', consumerKey: 'k', consumerSecret: 's', addParamsTo: 'query' }).get()
            * http.auth(null).get()
            """));
        assertTrue(sent(0).contains("oauth_signature="), sent(0));
        assertEquals("GET http://test/items?a=1", sent(1));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void helperSharedThroughCallSingleSendsForTheScenarioThatCallsIt(int threads, @TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("util.js"), """
            function fn() {
              return { send: function(name){ karate.http('http://test/' + name + '/given').get(); return karate.http().path('current').get() } };
            }
            """);
        Files.writeString(dir.resolve("karate-config.js"), """
            function fn() {
              return { send: karate.callSingle('util.js').send };
            }
            """);
        List<String> paths = new ArrayList<>();
        for (String name : List.of("a", "b", "c")) {
            Path feature = dir.resolve(name + ".feature");
            Files.writeString(feature, """
                Feature: %s
                Scenario: %s
                * url 'http://test/%s'
                * configure auth = { type: 'bearer', token: '%s' }
                * configure headers = { 'X-Scenario': '%s' }
                * send('%s')
                """.formatted(name, name, name, name, name, name));
            paths.add(feature.toString());
        }
        SuiteResult result = Runner.path(paths).workingDir(dir).configDir(dir.toString()).httpClientFactory(() -> client)
                .outputConsoleSummary(false).outputHtmlReport(false).backupOutputDir(false).parallel(threads);
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals(List.of("/a/current", "/a/given", "/b/current", "/b/given", "/c/current", "/c/given"),
                received.stream().map(HttpRequest::getPath).sorted().toList());
        for (HttpRequest request : received) {
            String name = request.getPath().substring(1, 2);
            assertEquals("Bearer " + name, request.getHeader("Authorization"), request.getUrlAndPath());
            assertEquals(name, request.getHeader("X-Scenario"), request.getUrlAndPath());
        }
    }

    static final String TOKEN_IN_HEADERS = """
            * configure auth = { type: 'basic', username: 'user', password: 'pass' }
            * configure cookies = { one: '1' }
            * def calls = []
            * configure headers = function(){ calls.push(1); return { 'X-Token': karate.http('http://test/token').get().body.token } }
            """;

    @Test
    @Timeout(30)
    void tokenFetchedInAHeadersFunctionLeavesTheMethodStepRequestAlone() {
        assertPassed(run(client, TOKEN_IN_HEADERS + """
            * url 'http://test/orders'
            * path 'new'
            * param q = 'a'
            * request { id: 1 }
            * method post
            * match calls == [1]
            """));
        assertTokenThenOrder();
    }

    @Test
    @Timeout(30)
    void tokenFetchedInAHeadersFunctionLeavesTheScriptRequestAlone() {
        assertPassed(run(client, TOKEN_IN_HEADERS + """
            * def res = karate.http('http://test/orders').path('new').param('q', 'a').post({ id: 1 })
            * match calls == [1]
            """));
        assertTokenThenOrder();
    }

    @Test
    @Timeout(30)
    void tokenFetchedInAHeadersFunctionOfTheCallerServesACalledFeature(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("called.feature"), """
            Feature:
            Scenario:
            * url 'http://test/orders'
            * path 'new'
            * param q = 'a'
            * request { id: 1 }
            * method post
            * def res = karate.http('http://test/orders').path('new').param('q', 'a').post({ id: 1 })
            """);
        Feature feature = Feature.read(Resource.text("Feature:\nScenario:\n" + TOKEN_IN_HEADERS + """
            * call read('called.feature')
            * match calls == [1, 1]
            """, dir));
        SuiteResult result = Runner.builder().features(feature).workingDir(dir).httpClientFactory(() -> client)
                .outputConsoleSummary(false).outputHtmlReport(false).backupOutputDir(false).parallel(1);
        assertFalse(result.isFailed(), () -> String.join("\n", result.getErrors()));
        assertEquals(List.of("GET http://test/token", "POST http://test/orders/new?q=a", "GET http://test/token", "POST http://test/orders/new?q=a"),
                List.of(sent(0), sent(1), sent(2), sent(3)));
        assertNull(header(2, "Authorization"));
        assertEquals("tok", header(3, "X-Token"));
        assertEquals(BASIC, header(3, "Authorization"));
    }

    void assertTokenThenOrder() {
        assertEquals(List.of("GET http://test/token", "POST http://test/orders/new?q=a"), List.of(sent(0), sent(1)));
        assertEquals(2, received.size());
        for (String name : List.of("Authorization", "X-Token", "Cookie", "Content-Type")) {
            assertNull(header(0, name), name);
        }
        assertEquals("tok", header(1, "X-Token"));
        assertEquals(BASIC, header(1, "Authorization"));
        assertEquals("one=1", header(1, "Cookie"));
        assertTrue(header(1, "Content-Type").startsWith("application/json"), header(1, "Content-Type"));
        assertEquals("{\"id\":1}", received.get(1).getBodyString());
    }

    @Test
    void requestLeftUnsentDoesNotReachTheNextMethodStep() {
        assertPassed(run(client, """
            * configure headers = { 'X-One': '1' }
            * def pending = karate.http('http://test/a').path('x').param('p', '1').header('X-Script', 's').body({ a: 1 })
            * url 'http://test/b'
            * method get
            * match response == { ok: true }
            """));
        assertEquals("GET http://test/b", sent(0));
        assertNull(header(0, "X-Script"));
        assertNull(received.get(0).getBody());
    }

    @Test
    void pendingStepsDoNotReachARequestTheScriptSends() {
        assertPassed(run(client, """
            * url 'http://test/b'
            * path 'p'
            * param q = '1'
            * header X-Step = 's'
            * cookie c = '1'
            * request { a: 1 }
            * def res = karate.http('http://test/c').get()
            * def res = karate.http().path('z').get()
            * method post
            """));
        assertEquals(List.of("GET http://test/c", "GET http://test/b/z", "POST http://test/b/p?q=1"),
                List.of(sent(0), sent(1), sent(2)));
        for (int i = 0; i < 2; i++) {
            assertNull(header(i, "X-Step"));
            assertNull(header(i, "Cookie"));
            assertNull(received.get(i).getBody());
        }
        assertEquals("s", header(2, "X-Step"));
        assertEquals("c=1", header(2, "Cookie"));
        assertEquals("{\"a\":1}", received.get(2).getBodyString());
    }

}
