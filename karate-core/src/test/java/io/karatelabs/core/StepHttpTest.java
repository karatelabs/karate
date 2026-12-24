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

import io.karatelabs.common.Json;
import io.karatelabs.common.Resource;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.karatelabs.core.InMemoryHttpClient.*;
import static io.karatelabs.core.TestUtils.*;
import static org.junit.jupiter.api.Assertions.*;

class StepHttpTest {

    @Test
    void testSimpleGet() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"id\": 1 }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * match response == { id: 1 }
            """);
        assertPassed(sr);
    }

    @Test
    void testGetWithPath() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            // Verify path was set correctly
            String path = req.getPath();
            if (path.endsWith("/users/123")) {
                return json("{ \"id\": 123 }");
            }
            return status(404);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * path 'users', '123'
            * method get
            * match response.id == 123
            """);
        assertPassed(sr);
    }

    @Test
    void testGetWithParams() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String page = req.getParam("page");
            String size = req.getParam("size");
            if ("1".equals(page) && "10".equals(size)) {
                return json("{ \"page\": 1, \"size\": 10 }");
            }
            return json("{ \"error\": \"missing params\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/items'
            * param page = 1
            * param size = 10
            * method get
            * match response == { page: 1, size: 10 }
            """);
        assertPassed(sr);
    }

    @Test
    void testStatusAssertion() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> status(404));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * status 200
            """);
        assertFailed(sr);
    }

    @Test
    void testStatusAssertionSuccess() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> status(201));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method post
            * status 201
            """);
        assertPassed(sr);
    }

    @Test
    void testPostWithJsonBody() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            // Echo back request body
            Object body = req.getBodyConverted();
            if (body != null) {
                return json("{ \"received\": true }");
            }
            return status(400);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * request { name: 'test' }
            * method post
            * status 200
            * match response.received == true
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestWithEmbeddedExpressions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            // Echo back the request body to verify embedded expressions were resolved
            Object body = req.getBodyConverted();
            return json(Json.stringifyStrict(body));
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def myName = 'John'
            * def myAge = 30
            * request { name: '#(myName)', age: '#(myAge)' }
            * method post
            * status 200
            * match response == { name: 'John', age: 30 }
            """);
        assertPassed(sr);
    }

    @Test
    void testHeaders() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String auth = req.getHeader("Authorization");
            if ("Bearer token123".equals(auth)) {
                return json("{ \"authorized\": true }");
            }
            return status(401);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * header Authorization = 'Bearer token123'
            * method get
            * status 200
            * match response.authorized == true
            """);
        assertPassed(sr);
    }

    @Test
    void testResponseStatus() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> status(204));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method delete
            * status 204
            """);
        assertPassed(sr);
        assertEquals(204, get(sr, "responseStatus"));
    }

    @Test
    void testResponseHeaders() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            var resp = json("{}");
            resp.setHeader("X-Custom-Header", "custom-value");
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * status 200
            """);
        assertPassed(sr);
        Object headers = get(sr, "responseHeaders");
        assertNotNull(headers);
    }

    @Test
    void testUrlFromVariable() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));

        ScenarioRuntime sr = run(client, """
            * def baseUrl = 'http://test'
            * url baseUrl
            * method get
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testPutMethod() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            if ("PUT".equals(req.getMethod())) {
                return json("{ \"updated\": true }");
            }
            return status(405);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/item/1'
            * request { name: 'updated' }
            * method put
            * status 200
            * match response.updated == true
            """);
        assertPassed(sr);
    }

    @Test
    void testPatchMethod() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            if ("PATCH".equals(req.getMethod())) {
                return json("{ \"patched\": true }");
            }
            return status(405);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/item/1'
            * request { status: 'active' }
            * method patch
            * status 200
            """);
        assertPassed(sr);
    }

    @Test
    void testFormParams() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("Content-Type");
            if (contentType != null && contentType.contains("form")) {
                return json("{ \"form\": true }");
            }
            return status(400);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/login'
            * form field username = 'admin'
            * form field password = 'secret'
            * method post
            * status 200
            """);
        assertPassed(sr);
    }

    @Test
    void testFormFieldListSendsOneFieldPerElement() {
        List<String> bodies = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            bodies.add(req.getBodyString());
            return status(200);
        });
        assertPassed(run(client, """
            * url 'http://test'
            * form field x = ['1', null, 2]
            * method post
            * form fields { x: ['1', null, 2] }
            * method post
            """));
        assertEquals(List.of("x=1&x=2", "x=1&x=2"), bodies);
    }

    @Test
    void testFormFieldNullIsOmittedAsParamDoes() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"body\": \"" + req.getBodyString() + "\" }"));
        assertPassed(run(client, """
            * url 'http://test'
            * form field a = 1
            * form field gone = null
            * form fields { b: 2, gone: null }
            * method post
            * match response.body == 'a=1&b=2'
            """));
    }

    @Test
    void testFormFieldListOnGetGoesToTheQueryAsParamDoes() {
        List<String> urls = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            urls.add(req.getUrlAndPath());
            return status(200);
        });
        assertPassed(run(client, """
            * url 'http://test'
            * param x = ['1', null, 2]
            * method get
            * form field x = ['1', null, 2]
            * method get
            * form fields { x: ['1', null, 2] }
            * method get
            """));
        assertEquals(List.of("http://test?x=1&x=2", "http://test?x=1&x=2", "http://test?x=1&x=2"), urls);
    }

    @Test
    void testCookie() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("session=abc123")) {
                return json("{ \"session\": 'valid' }");
            }
            return status(401);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * cookie session = 'abc123'
            * method get
            * status 200
            """);
        assertPassed(sr);
    }

    @Test
    void testCookieWithMapValue() {
        // V1 supports cookie with map value: cookie foo = { value: 'bar' }
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("foo=bar")) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"cookie\": \"" + cookie + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * cookie foo = { value: 'bar' }
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testResponseCookies() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            HttpResponse resp = json("{ \"ok\": true }");
            resp.setHeader("Set-Cookie", java.util.List.of(
                "session=abc123; Path=/; HttpOnly",
                "token=xyz789; Domain=test.com"
            ));
            resp.setStartTime(1234567890L);
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * status 200
            * match responseCookies.session.value == 'abc123'
            * match responseCookies.session.path == '/'
            * match responseCookies.token.value == 'xyz789'
            * match responseCookies.token.domain == 'test.com'
            * match requestTimeStamp == 1234567890
            """);
        assertPassed(sr);
    }

    @Test
    void testPrevRequest() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test/users'
            * request { name: 'John' }
            * method post
            * status 200
            * def prev = karate.prevRequest
            * match prev.method == 'POST'
            * match prev.url contains '/users'
            """);
        assertPassed(sr);
    }

    @Test
    void testPathKeepsPcharRaw() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test/v1:x'
            * path 'users/john@example.com/items:search'
            * param q = 'a&b'
            * method get
            * status 200
            * match karate.prevRequest.url == 'http://test/v1:x/users/john@example.com/items:search?q=a%26b'
            """);
        assertPassed(sr);
    }

    @Test
    void testPrevRequestBodyIsBytes() {
        // V1 compatibility: karate.prevRequest.body returns byte[], not parsed body
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test/users'
            * request { name: 'Billie' }
            * method post
            * status 200
            * def requestBody = karate.prevRequest.body
            # convert byte array to string
            * def requestString = new java.lang.String(requestBody, 'utf-8')
            * match requestString == '{"name":"Billie"}'
            """);
        assertPassed(sr);
    }

    @Test
    void testPrevRequestUpdatesAfterEachCall() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test/first'
            * method get
            * status 200
            * match karate.prevRequest.method == 'GET'
            * match karate.prevRequest.url contains '/first'

            * url 'http://test/second'
            * request { data: 123 }
            * method post
            * status 200
            * match karate.prevRequest.method == 'POST'
            * match karate.prevRequest.url contains '/second'
            """);
        assertPassed(sr);
    }

    @Test
    void testOutlineDocStringWithTypeHintReachesRequestBody() {
        // Verifies that <column> substitution inside a `request` doc-string
        // works with the `!` type-hint (which used to NPE during outline expansion)
        // AND that the substituted values actually reach the HTTP request body.
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json(req.getBodyString()));

        ScenarioRuntime sr = runFeature(client, """
            Feature:

            Scenario Outline:
            * url 'http://test'
            * request
            \"\"\"
            { firstName: <firstName>, lastName: <lastName>, active: <active> }
            \"\"\"
            * method post
            * match response == { firstName: <firstName>, lastName: <lastName>, active: <active> }

            Examples:
            | firstName! | lastName! | active! |
            | 'Bob'      | 'Jones'   | false   |
            """);
        assertPassed(sr);
    }

    // ========== Embedded Expression Tests ==========
    // Tests for V1 compatibility: embedded expressions like #(varName) in JSON literals

    @Test
    void testParamsWithEmbeddedExpressions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String page = req.getParam("page");
            String size = req.getParam("size");
            if ("5".equals(page) && "20".equals(size)) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"page\": \"" + page + "\", \"size\": \"" + size + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def myPage = 5
            * def mySize = 20
            * params { page: '#(myPage)', size: '#(mySize)' }
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testHeadersWithEmbeddedExpressions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String auth = req.getHeader("Authorization");
            String custom = req.getHeader("X-Custom");
            if ("Bearer secret123".equals(auth) && "myvalue".equals(custom)) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"auth\": \"" + auth + "\", \"custom\": \"" + custom + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def token = 'secret123'
            * def customVal = 'myvalue'
            * headers { Authorization: 'Bearer #(token)', 'X-Custom': '#(customVal)' }
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testCookiesWithEmbeddedExpressions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("session=abc123") && cookie.contains("user=john")) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"cookie\": \"" + cookie + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def sessionId = 'abc123'
            * def username = 'john'
            * cookies { session: '#(sessionId)', user: '#(username)' }
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testFormFieldsWithEmbeddedExpressions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("Content-Type");
            Object body = req.getBodyConverted();
            // For form data, body is typically a string like "username=admin&password=secret"
            String bodyStr = body != null ? body.toString() : "";
            if (contentType != null && contentType.contains("form")
                && bodyStr.contains("admin") && bodyStr.contains("secret123")) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"body\": \"" + bodyStr + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def user = 'admin'
            * def pass = 'secret123'
            * form fields { username: '#(user)', password: '#(pass)' }
            * method post
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestWithNestedEmbeddedExpressions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            Object body = req.getBodyConverted();
            return json(Json.stringifyStrict(body));
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def user = { name: 'John', age: 30 }
            * def items = ['a', 'b', 'c']
            * request { user: '#(user)', items: '#(items)', count: '#(items.length)' }
            * method post
            * status 200
            * match response.user == { name: 'John', age: 30 }
            * match response.items == ['a', 'b', 'c']
            * match response.count == 3
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestWithOptionalEmbeddedExpressions() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            Object body = req.getBodyConverted();
            return json(Json.stringifyStrict(body));
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def name = 'John'
            * def missing = null
            * request { name: '#(name)', optional: '##(missing)' }
            * method post
            * status 200
            * match response == { name: 'John' }
            """);
        assertPassed(sr);
    }

    // ========== Header Name Tests ==========

    @Test
    void testHeaderWithHyphenatedName() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("Content-Type");
            if ("application/json".equals(contentType)) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"contentType\": \"" + contentType + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * header Content-Type = 'application/json'
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testHeaderWithLowercaseHyphenatedName() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("content-type");
            if ("application/json".equals(contentType)) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"contentType\": \"" + contentType + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * header content-type = 'application/json'
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testMatchResponseHeaderExpression() {
        // V1 supports "match header <name>" to access response headers
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            HttpResponse resp = json("{ \"ok\": true }");
            resp.setHeader("Content-Type", "application/json; charset=utf-8");
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * status 200
            * match header Content-Type contains 'application/json'
            """);
        assertPassed(sr);
    }

    @Test
    void testMatchResponseHeaderCaseInsensitive() {
        // V1 behavior: header name lookup is case-insensitive
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            HttpResponse resp = json("{ \"ok\": true }");
            resp.setHeader("Content-Type", "application/json");
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * status 200
            * match header content-type contains 'application/json'
            """);
        assertPassed(sr);
    }

    @Test
    void testMatchResponseHeaderEqualsAndContains() {
        // Both 'match header X == value' and 'match header X contains value' should work,
        // and both should be case-insensitive on the header name lookup.
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            HttpResponse resp = json("{ \"ok\": true }");
            resp.setHeader("Content-Type", "application/json");
            resp.setHeader("X-Trace-Id", "abc-123");
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * status 200
            # equals form
            * match header Content-Type == 'application/json'
            * match header content-type == 'application/json'
            * match header X-Trace-Id == 'abc-123'
            * match header x-trace-id == 'abc-123'
            # contains form
            * match header Content-Type contains 'application/json'
            * match header content-type contains 'json'
            """);
        assertPassed(sr);
    }

    @Test
    void testSingleParamWithNullValueOmitted() {
        // V1 behavior: `param name = value` where value is null should omit the
        // query parameter instead of throwing an NPE on value.toString()
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String reason = req.getParam("reason");
            if (reason == null) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"error\": \"reason should be null\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/get'
            * def value = null
            * param reason = value
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testSingleParamWithNullInList() {
        // V1 behavior: null items in a list value should be skipped, not stringified
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            java.util.List<String> values = req.getParams().get("items");
            if (values != null && values.size() == 2
                && "a".equals(values.get(0)) && "b".equals(values.get(1))) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"error\": \"unexpected items\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/search'
            * param items = ['a', null, 'b']
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testParamsWithNullValues() {
        // V1 behavior: params with null values should be skipped
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String name = req.getParam("name");
            String country = req.getParam("country");
            // country should be null/missing since it was set to null
            if ("foo".equals(name) && country == null) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"error\": \"country should be null\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/search'
            * def query = { name: 'foo', country: null }
            * params query
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testParamsWithNullValuesInList() {
        // V1 behavior: null items in list should be skipped
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            // Should only have non-null values
            java.util.List<String> values = req.getParams().get("items");
            if (values != null && values.size() == 2
                && "a".equals(values.get(0)) && "b".equals(values.get(1))) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"error\": \"unexpected items\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/search'
            * def query = { items: ['a', null, 'b'] }
            * params query
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    // ========== Configure Headers/Cookies with JS Function Tests ==========

    @Test
    void testConfigureHeadersWithJsFunction() {
        // V1 supports: configure headers = read('headers.js')
        // The JS function should be called before each request and return headers
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String auth = req.getHeader("Authorization");
            String requestId = req.getHeader("X-Request-Id");
            if ("Bearer secret-token".equals(auth) && requestId != null) {
                return json("{ \"ok\": true, \"requestId\": \"" + requestId + "\" }");
            }
            return json("{ \"error\": \"missing headers\", \"auth\": \"" + auth + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def token = 'secret-token'
            * def headersFn = function(){ return { 'Authorization': 'Bearer ' + token, 'X-Request-Id': java.util.UUID.randomUUID() + '' } }
            * configure headers = headersFn
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureHeadersWithJsFunctionMultipleCalls() {
        // Headers function should be called for each request
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String requestId = req.getHeader("X-Request-Id");
            return json("{ \"requestId\": \"" + requestId + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def counter = { value: 0 }
            * def headersFn = function(){ counter.value++; return { 'X-Request-Id': 'req-' + counter.value } }
            * configure headers = headersFn

            * method get
            * status 200
            * match response.requestId == 'req-1'

            * url 'http://test'
            * method get
            * status 200
            * match response.requestId == 'req-2'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureHeadersAccessesKarateVariables() {
        // V1 behavior: headers function can access variables via karate.get()
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String auth = req.getHeader("Authorization");
            if (auth != null && auth.contains("token123") && auth.contains("time456")) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"auth\": \"" + auth + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def token = 'token123'
            * def time = 'time456'
            * def headersFn = function(){ var t = karate.get('token'); var tm = karate.get('time'); return { 'Authorization': t + tm } }
            * configure headers = headersFn
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureCookiesWithJsFunction() {
        // V1 supports: configure cookies = read('cookies.js')
        // The JS function should be called before each request and return cookies
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("session=abc123") && cookie.contains("tracking=")) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"cookie\": \"" + cookie + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def sessionId = 'abc123'
            * def cookiesFn = function(){ return { 'session': sessionId, 'tracking': java.util.UUID.randomUUID() + '' } }
            * configure cookies = cookiesFn
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureCookiesWithJsFunctionMultipleCalls() {
        // Cookies function should be called for each request
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            // Extract counter value from cookie
            if (cookie != null && cookie.contains("counter=")) {
                int start = cookie.indexOf("counter=") + 8;
                int end = cookie.indexOf(";", start);
                if (end == -1) end = cookie.length();
                String counterValue = cookie.substring(start, end);
                return json("{ \"counter\": \"" + counterValue + "\" }");
            }
            return json("{ \"cookie\": \"" + cookie + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def counter = { value: 0 }
            * def cookiesFn = function(){ counter.value++; return { 'counter': counter.value + '' } }
            * configure cookies = cookiesFn

            * method get
            * status 200
            * match response.counter == '1'

            * url 'http://test'
            * method get
            * status 200
            * match response.counter == '2'
            """);
        assertPassed(sr);
    }

    @Test
    void testResponseCookiesAutoSend() {
        // V1 behavior: responseCookies should be auto-sent on subsequent requests
        // When server sends Set-Cookie, the cookie should be sent back automatically
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String path = req.getPath();
            if (path.endsWith("/login")) {
                // First request: set a session cookie
                HttpResponse resp = json("{ \"token\": \"abc123\" }");
                resp.setHeader("Set-Cookie", java.util.List.of("session=xyz789; Path=/"));
                return resp;
            } else if (path.endsWith("/protected")) {
                // Second request: check if session cookie was sent
                String cookie = req.getHeader("Cookie");
                if (cookie != null && cookie.contains("session=xyz789")) {
                    return json("{ \"ok\": true }");
                }
                return json("{ \"error\": \"no session cookie\", \"cookie\": \"" + cookie + "\" }");
            }
            return status(404);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/login'
            * method get
            * status 200
            * match responseCookies.session.value == 'xyz789'

            * url 'http://test/protected'
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testResponseCookiesAutoSendAcrossMultipleRequests() {
        // V1 behavior: cookies set by client and echoed back by server should persist
        // This mirrors the karate-demo cookies.feature test
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("foo=bar")) {
                // Echo back the cookies as response
                HttpResponse resp = json("[{ \"name\": \"foo\", \"value\": \"bar\" }]");
                resp.setHeader("Set-Cookie", java.util.List.of("foo=bar; Path=/"));
                return resp;
            }
            return json("[]");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/cookies'
            * cookie foo = 'bar'
            * method get
            * status 200
            * match response == '#[1]'
            * match response[0] contains { name: 'foo', value: 'bar' }

            # Second request - cookie should be auto-sent
            * url 'http://test/cookies'
            * request {}
            * method post
            * status 200
            * match response == '#[1]'
            * match response[0] contains { name: 'foo', value: 'bar' }
            """);
        assertPassed(sr);
    }

    @Test
    void testACookieTheServerDeletesLeavesTheJar() {
        List<String> sent = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            sent.add(req.getHeader("Cookie"));
            HttpResponse resp = json("{}");
            if (sent.size() == 1) {
                resp.setHeader("Set-Cookie", java.util.List.of("sid=abc; Path=/"));
            } else if (sent.size() == 2) {
                resp.setHeader("Set-Cookie", java.util.List.of("sid=deleted; Path=/; Max-Age=0"));
            }
            return resp;
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * method get
            * method get
            * configure cookies = { sid: 'fresh' }
            * method get
            """);
        assertPassed(sr);
        assertEquals(java.util.Arrays.asList(null, "sid=abc", null, "sid=fresh"), sent);
    }

    @Test
    void testCookieResetWithConfigureNull() {
        // V1 behavior: configure cookies = null should clear all cookies
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("foo=bar")) {
                HttpResponse resp = json("[{ \"name\": \"foo\", \"value\": \"bar\" }]");
                resp.setHeader("Set-Cookie", java.util.List.of("foo=bar; Path=/"));
                return resp;
            }
            return json("[]");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/cookies'
            * cookie foo = 'bar'
            * method get
            * status 200
            * match response == '#[1]'

            # Reset cookies
            * configure cookies = null
            * url 'http://test/cookies'
            * method get
            * status 200
            * match response == []
            """);
        assertPassed(sr);
    }

    @Test
    void testCookieOverrideOnSubsequentRequest() {
        // V1 behavior: explicit cookie should override persisted cookies
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("foo=blah")) {
                HttpResponse resp = json("[{ \"name\": \"foo\", \"value\": \"blah\" }]");
                resp.setHeader("Set-Cookie", java.util.List.of("foo=blah; Path=/"));
                return resp;
            } else if (cookie != null && cookie.contains("foo=bar")) {
                HttpResponse resp = json("[{ \"name\": \"foo\", \"value\": \"bar\" }]");
                resp.setHeader("Set-Cookie", java.util.List.of("foo=bar; Path=/"));
                return resp;
            }
            return json("[]");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/cookies'
            * cookie foo = 'bar'
            * method get
            * status 200
            * match response[0].value == 'bar'

            # Reset and send different cookie
            * configure cookies = null
            * url 'http://test/cookies'
            * cookie foo = 'blah'
            * request {}
            * method post
            * status 200
            * match response[0].value == 'blah'
            """);
        assertPassed(sr);
    }

    @Test
    void testMultipleResponseCookiesPersisted() {
        // V1 behavior: multiple Set-Cookie headers should all be persisted
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String path = req.getPath();
            if (path.endsWith("/login")) {
                HttpResponse resp = json("{ \"ok\": true }");
                resp.setHeader("Set-Cookie", java.util.List.of(
                    "session=abc123; Path=/",
                    "token=xyz789; Path=/",
                    "user=john; Path=/"
                ));
                return resp;
            } else if (path.endsWith("/check")) {
                String cookie = req.getHeader("Cookie");
                boolean hasSession = cookie != null && cookie.contains("session=abc123");
                boolean hasToken = cookie != null && cookie.contains("token=xyz789");
                boolean hasUser = cookie != null && cookie.contains("user=john");
                if (hasSession && hasToken && hasUser) {
                    return json("{ \"allCookies\": true }");
                }
                return json("{ \"cookie\": \"" + cookie + "\" }");
            }
            return status(404);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/login'
            * method get
            * status 200
            * match responseCookies.session.value == 'abc123'
            * match responseCookies.token.value == 'xyz789'
            * match responseCookies.user.value == 'john'

            # All three cookies should be sent on next request
            * url 'http://test/check'
            * method get
            * status 200
            * match response.allCookies == true
            """);
        assertPassed(sr);
    }

    @Test
    void testResponseCookiesFromPostSentInGet() {
        // V1 behavior: cookies from POST response should be sent in subsequent GET
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String path = req.getPath();
            if (path.endsWith("/login") && "POST".equals(req.getMethod())) {
                HttpResponse resp = json("{ \"loggedIn\": true }");
                resp.setHeader("Set-Cookie", java.util.List.of("auth=secret123; Path=/"));
                return resp;
            } else if (path.endsWith("/profile") && "GET".equals(req.getMethod())) {
                String cookie = req.getHeader("Cookie");
                if (cookie != null && cookie.contains("auth=secret123")) {
                    return json("{ \"profile\": \"visible\" }");
                }
                return json("{ \"error\": \"unauthorized\" }");
            }
            return status(404);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/login'
            * request { username: 'admin', password: 'secret' }
            * method post
            * status 200
            * match responseCookies.auth.value == 'secret123'

            # Cookie from POST should be sent in GET
            * url 'http://test/profile'
            * method get
            * status 200
            * match response.profile == 'visible'
            """);
        assertPassed(sr);
    }

    @Test
    void testHeadersFeatureFlow() {
        // This simulates the v1 demo/headers/headers.feature flow:
        // 1. GET /headers -> returns token and sets 'time' cookie
        // 2. GET /headers/{token}?url=baseUrl with Authorization header
        //    - Server validates time cookie + Authorization = token + time + url
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String path = req.getPath();
            if (path.equals("/headers")) {
                // Sign-in: return token and set time cookie
                String token = "my-token-123";
                String time = System.currentTimeMillis() + "";
                HttpResponse resp = json("\"" + token + "\""); // Response is the token as a string
                resp.setHeader("Set-Cookie", java.util.List.of("time=" + time + "; Path=/"));
                return resp;
            } else if (path.contains("/headers/")) {
                // Validate token, time cookie, and Authorization header
                String cookie = req.getHeader("Cookie");
                String auth = req.getHeader("Authorization");
                String url = req.getParam("url");

                // Extract token from path (e.g., /headers/my-token-123)
                String pathToken = path.substring(path.lastIndexOf("/") + 1);

                // Check if time cookie is present
                boolean hasTimeCookie = cookie != null && cookie.contains("time=");

                // Check if Authorization matches expected format: token + time + url
                // We can't check exact value since time is dynamic, just check it contains the token
                boolean hasAuth = auth != null && auth.contains(pathToken);

                if (hasTimeCookie && hasAuth) {
                    return json("{ \"ok\": true }");
                }
                return status(400);
            }
            return status(404);
        });

        ScenarioRuntime sr = run(client, """
            * def demoBaseUrl = 'http://test'
            * url demoBaseUrl
            * path 'headers'
            * method get
            * status 200
            * def token = response
            * def time = responseCookies.time.value
            * match responseCookies contains { time: '#notnull' }

            # Use configure headers with JS function
            * def headersFn = function(){ var t = karate.get('token'); var tm = karate.get('time'); var url = karate.get('demoBaseUrl'); return { 'Authorization': t + tm + url } }
            * configure headers = headersFn
            * path 'headers', token
            * param url = demoBaseUrl
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureHeadersWithEmbeddedExpressions() {
        // V1 behavior: configure headers = { key: '#(variable)' } should evaluate embedded expressions
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String auth = req.getHeader("Authorization");
            if ("token123time456".equals(auth)) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"auth\": \"" + auth + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def token = 'token123'
            * def time = 'time456'
            * configure headers = { Authorization: '#(token + time)' }
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureCookiesWithEmbeddedExpressions() {
        // V1 behavior: configure cookies = { key: '#(variable)' } should evaluate embedded expressions
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            if (cookie != null && cookie.contains("session=abc123") && cookie.contains("time=456")) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"cookie\": \"" + cookie + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def sessionId = 'abc123'
            * def timeValue = '456'
            * configure cookies = { session: '#(sessionId)', time: '#(timeValue)' }
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureHeadersAndCookiesWithEmbeddedExpressions() {
        // Combined test: both headers and cookies with embedded expressions
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            String auth = req.getHeader("Authorization");
            boolean hasTimeCookie = cookie != null && cookie.contains("time=time789");
            boolean hasAuth = auth != null && auth.contains("token123");
            if (hasTimeCookie && hasAuth) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"cookie\": \"" + cookie + "\", \"auth\": \"" + auth + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def token = 'token123'
            * def time = 'time789'
            * configure headers = { Authorization: '#(token + time)' }
            * configure cookies = { time: '#(time)' }
            * method get
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestWithInlineXml() {
        // Tests V1 syntax: And request <name>value</name>
        // Inline XML should be parsed and sent as body
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            // Check raw bytes for XML content
            byte[] bodyBytes = req.getBody();
            String bodyStr = bodyBytes != null ? new String(bodyBytes) : "";
            if (bodyStr.contains("Müller") || bodyStr.contains("M\\u00FCller")) {
                return json("{ \"ok\": true }");
            }
            return status(400);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/echo'
            * request <name>Müller</name>
            * method post
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestWithXmlDocstring() {
        // Tests XML in docstring
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            byte[] bodyBytes = req.getBody();
            String bodyStr = bodyBytes != null ? new String(bodyBytes) : "";
            if (bodyStr.contains("Add") && bodyStr.contains("intA")) {
                return json("{ \"result\": 5 }");
            }
            return status(400);
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/soap'
            * request
            \"\"\"
            <?xml version="1.0"?>
            <Add>
              <intA>2</intA>
              <intB>3</intB>
            </Add>
            \"\"\"
            * method post
            * status 200
            * match response.result == 5
            """);
        assertPassed(sr);
    }

    @Test
    void testSoapAction() {
        // V1 syntax: When soap action 'http://tempuri.org/Add'
        // Sets SOAPAction header, Content-Type: text/xml, and does POST
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String method = req.getMethod();
            String soapAction = req.getHeader("SOAPAction");
            String contentType = req.getHeader("Content-Type");
            if ("POST".equals(method)
                && "http://tempuri.org/Add".equals(soapAction)
                && contentType != null && contentType.contains("text/xml")) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"method\": \"" + method + "\", \"soapAction\": \"" + soapAction + "\", \"contentType\": \"" + contentType + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/soap'
            * request
            \"\"\"
            <?xml version="1.0"?>
            <Add>
              <intA>2</intA>
              <intB>3</intB>
            </Add>
            \"\"\"
            * soap action 'http://tempuri.org/Add'
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testSoapActionWithExpression() {
        // Test that soap action evaluates expressions
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String soapAction = req.getHeader("SOAPAction");
            if ("http://example.com/MyAction".equals(soapAction)) {
                return json("{ \"ok\": true }");
            }
            return json("{ \"soapAction\": \"" + soapAction + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/soap'
            * def action = 'http://example.com/MyAction'
            * request <test/>
            * soap action action
            * status 200
            * match response.ok == true
            """);
        assertPassed(sr);
    }

    @Test
    void testDefaultCharsetAddedToContentType() {
        // V1 behavior: charset=utf-8 is auto-added to JSON content-type
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("Content-Type");
            return json("{ \"contentType\": \"" + contentType + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * request { foo: 'bar' }
            * method post
            * status 200
            * match response.contentType contains 'application/json'
            * match response.contentType contains 'charset=UTF-8'
            """);
        assertPassed(sr);
    }

    @Test
    void testCharsetAddedToCustomContentType() {
        // V1 behavior: charset=utf-8 is auto-added even for custom JSON content-types
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("Content-Type");
            return json("{ \"contentType\": \"" + contentType + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * header Content-Type = 'application/vnd.app.test+json;version=1'
            * request { foo: 'bar' }
            * method post
            * status 200
            * match response.contentType contains 'application/vnd.app.test+json'
            * match response.contentType contains 'charset=UTF-8'
            * match response.contentType contains 'version=1'
            """);
        assertPassed(sr);
    }

    // ========== karate.response Tests ==========
    // V2: karate.response is exposed in normal test context (not just mocks),
    // and provides case-insensitive header lookup via .header(name).

    @Test
    void testKarateResponseHeaderCaseInsensitive() {
        // karate.response.header('content-type') should work in test context
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            HttpResponse resp = json("{ \"ok\": true }");
            resp.setHeader("Content-Type", "application/json; charset=utf-8");
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * status 200
            * match karate.response.header('content-type') contains 'application/json'
            * match karate.response.header('Content-Type') contains 'application/json'
            * match karate.response.header('CONTENT-TYPE') contains 'application/json'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateResponseStatusAndBody() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            HttpResponse resp = json("{ \"id\": 42, \"name\": 'Bob' }");
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * match karate.response.status == 200
            * match karate.response.body == { id: 42, name: 'Bob' }
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateResponseHeaderMissingReturnsNull() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{}"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * match karate.response.header('X-Missing') == null
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateResponseUpdatesAfterEachCall() {
        // Each request should refresh karate.response
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            HttpResponse resp = json("{ \"path\": \"" + req.getPath() + "\" }");
            resp.setHeader("X-Path", req.getPath());
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test/first'
            * method get
            * match karate.response.header('x-path') == '/first'
            * match karate.response.body.path == '/first'

            * url 'http://test/second'
            * method get
            * match karate.response.header('x-path') == '/second'
            * match karate.response.body.path == '/second'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateResponseBytesFollowTheResponseVariable() {
        // the bytes stay as received until the response is changed, and responseBytes never changes
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"id\" : 1 }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * string received = '{ "id" : 1 }'
            * match karate.response.bodyString == received
            * match new java.lang.String(responseBytes) == received
            * set response.id = 2
            * match karate.response.bodyString == '{"id":2}'
            * match new java.lang.String(responseBytes) == received
            """);
        assertPassed(sr);
    }

    @Test
    void testCharsetIsAddedToEveryRequestOfAScenarioAndStaysOffOnceConfiguredNull() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("Content-Type");
            return json("{ \"contentType\": \"" + contentType + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * request { foo: 'bar' }
            * method post
            * match response.contentType contains 'charset=UTF-8'
            * request { foo: 'again' }
            * method post
            * match response.contentType contains 'charset=UTF-8'
            * configure charset = 'ISO-8859-1'
            * request { foo: 'configured' }
            * method post
            * request { foo: 'configured again' }
            * method post
            * match response.contentType contains 'charset=ISO-8859-1'
            * configure charset = null
            * request { foo: 'off' }
            * method post
            * request { foo: 'off again' }
            * method post
            * match response.contentType !contains 'charset'
            """);
        assertPassed(sr);
    }

    @Test
    void testConfigureCharsetNull() {
        // V1 behavior: configure charset = null disables auto-charset
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String contentType = req.getHeader("Content-Type");
            return json("{ \"contentType\": \"" + contentType + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure charset = null
            * header Content-Type = 'application/json'
            * request { foo: 'bar' }
            * method post
            * status 200
            * match response.contentType == 'application/json'
            * match response.contentType !contains 'charset'
            """);
        assertPassed(sr);
    }

    // ========== `method <expression>` Tests ==========

    @Test
    void testMethodFromVariable() {
        // V1 behavior: the word after `method` can be a variable holding the verb
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"method\": \"" + req.getMethod() + "\" }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def httpMethod = 'GET'
            * method httpMethod
            * status 200
            * match response.method == 'GET'
            """);
        assertPassed(sr);
    }

    @Test
    void testMethodFromVariableIsUpperCased() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"method\": \"" + req.getMethod() + "\" }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def httpMethod = 'post'
            * request { foo: 'bar' }
            * method httpMethod
            * status 200
            * match response.method == 'POST'
            """);
        assertPassed(sr);
    }

    @Test
    void testMethodFromExpression() {
        // anything that is not a bare word is evaluated - quoted strings, function calls
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"method\": \"" + req.getMethod() + "\" }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def verbs = { update: 'put' }
            * method verbs.update
            * status 200
            * match response.method == 'PUT'

            * url 'http://test'
            * method 'delete'
            * status 200
            * match response.method == 'DELETE'

            * url 'http://test'
            * def pick = function(){ return 'patch' }
            * method pick()
            * status 200
            * match response.method == 'PATCH'
            """);
        assertPassed(sr);
    }

    @Test
    void testMethodNameWinsOverVariableOfSameName() {
        // V1 behavior: a known verb is never evaluated, even if a variable shadows it
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"method\": \"" + req.getMethod() + "\" }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def get = 'POST'
            * method get
            * status 200
            * match response.method == 'GET'
            """);
        assertPassed(sr);
    }

    @Test
    void testCustomMethodStaysLiteral() {
        // a bare word that is not a variable is a custom verb, not a typo'd expression
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"method\": \"" + req.getMethod() + "\" }"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method PURGE
            * status 200
            * match response.method == 'PURGE'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateHttpApiWithDynamicMethod() {
        // the karate.http() API takes the verb as a plain string argument, no DSL magic needed
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"method\": \"" + req.getMethod() + "\" }"));

        ScenarioRuntime sr = run(client, """
            * def httpMethod = 'GET'
            * def res = karate.http('http://test').path('items').method(httpMethod)
            * match res.status == 200
            * match res.body.method == 'GET'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateHttpApiParamsAndHeaders() {
        // the plural forms take a map, and a value may be a scalar or a list - same as the
        // `params` and `headers` keywords
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            java.util.List<String> items = req.getParams().get("items");
            return json("{ \"page\": \"" + req.getParam("page") + "\""
                    + ", \"items\": " + Json.stringifyStrict(items)
                    + ", \"auth\": \"" + req.getHeader("Authorization") + "\""
                    + ", \"custom\": \"" + req.getHeader("X-Custom") + "\" }");
        });

        ScenarioRuntime sr = run(client, """
            * def res = karate.http('http://test').params({ page: 1, items: ['a', 'b'] }).headers({ Authorization: 'Bearer x', 'X-Custom': 'y' }).get()
            * match res.body.page == '1'
            * match res.body.items == ['a', 'b']
            * match res.body.auth == 'Bearer x'
            * match res.body.custom == 'y'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateHttpApiReachesTheRestOfTheBuilder() {
        // keys that are not in the JS fast path fall through to the Java bridge
        InMemoryHttpClient client = new InMemoryHttpClient(req ->
                json("{ \"path\": \"" + req.getPath() + "\""
                        + ", \"contentType\": \"" + req.getHeader("Content-Type") + "\""
                        + ", \"cookie\": \"" + req.getHeader("Cookie") + "\" }"));

        ScenarioRuntime sr = run(client, """
            * def res = karate.http('http://ignored').url('http://test/xyz').contentType('text/plain').cookie('foo', 'bar').post('hello')
            * match res.body.path == '/xyz'
            * match res.body.contentType contains 'text/plain'
            * match res.body.cookie contains 'foo=bar'
            """);
        assertPassed(sr);
    }

    @Test
    void testKarateHttpApiUnknownMethodFails() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"ok\": true }"));

        ScenarioRuntime sr = run(client, """
            * def res = karate.http('http://test').bogusMethod('x').get()
            """);
        assertFailed(sr);
    }

    @Test
    void testNdJsonResponseStaysAString() {
        // newline-delimited json is served as application/json by the likes of httpbin /stream/N,
        // and the lenient parser used to keep only the first line - the rest vanished silently
        InMemoryHttpClient client = new InMemoryHttpClient(req ->
                HttpResponse.json("{ \"id\": 0 }\n{ \"id\": 1 }\n{ \"id\": 2 }\n"));

        ScenarioRuntime sr = run(client, """
            * url 'http://test/stream/3'
            * method get
            * def lines = response.split('\\n').filter(line => line)
            * match lines.length == 3
            * match karate.get('responseType') == 'string'
            """);
        assertPassed(sr);
    }

    @Test
    void testCookieJarDisabled() {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            String cookie = req.getHeader("Cookie");
            HttpResponse resp = json(cookie == null ? "{ \"cookie\": null }" : "{ \"cookie\": \"" + cookie + "\" }");
            if (req.getPath().endsWith("/login")) {
                resp.setHeader("Set-Cookie", "session=abc; Path=/");
            } else if (req.getPath().endsWith("/other")) {
                resp.setHeader("Set-Cookie", "other=2; Path=/");
            }
            return resp;
        });

        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * path 'login'
            * method get
            * match karate.config.cookieJarEnabled == true
            * configure cookieJarEnabled = false
            * match karate.config.cookieJarEnabled == false
            * path 'other'
            * method get
            * match response.cookie == null
            * match responseCookies.other.value == '2'
            * cookie mine = '1'
            * configure cookies = { conf: 'x' }
            * method get
            * match response.cookie contains 'mine=1'
            * match response.cookie contains 'conf=x'
            * match response.cookie !contains 'session'
            * configure cookieJarEnabled = true
            * method get
            * match response.cookie contains 'session=abc'
            * match response.cookie !contains 'other'
            """);
        assertPassed(sr);
    }

    // ========== request body is a live reference (v1 parity) ==========

    private static InMemoryHttpClient echoBody() {
        return new InMemoryHttpClient(req -> json(req.getBodyString()));
    }

    @Test
    void testRequestVariableReflectsLaterSet() {
        // v1: `request foo` holds foo itself, so a `set` between `request` and `method`
        // reaches the wire - the pattern of declaring the body once in a Background
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def form = { x: 'old foo', y: 'old bar' }
            * request form
            * set form.x = 'new foo'
            * form.y = 'new bar'
            * method post
            * match response == { x: 'new foo', y: 'new bar' }
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestVariableListReflectsLaterMutation() {
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def items = [1, 2]
            * request items
            * items.push(3)
            * method post
            * match response == [1, 2, 3]
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestVariableStringIsSentAsItIs() {
        // a string the live body carries is data, not a template: it is sent as it is, with
        // whatever was set on the body before the request was built
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def form = { a: 1 }
            * form.b = '#(who)'
            * def who = 'first'
            * request form
            * set form.a = 2
            * method post
            * match response.a == 2
            * assert response.b == '#' + '(who)'
            * assert form.b == '#' + '(who)'
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestInlineLiteralResolvedAtRequestStep() {
        // an inline literal has no source object to keep live: it is resolved at the
        // `request` step, as before
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def who = 'first'
            * request { b: '#(who)' }
            * def who = 'second'
            * method post
            * match response == { b: 'first' }
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestParenWrappedLiteralResolvedAtRequestStep() {
        // JSON in round brackets is still a literal the step wrote, with its own '##(chunk)' rule
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def who = 'first'
            * request ({ b: '#(who)' })
            * def who = 'second'
            * method post
            * match response == { b: 'first' }
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestInlineLiteralResolvedOnlyOnce() {
        // a value that resolves to placeholder-shaped text is data: it is not evaluated again
        // when the request is sent
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def who = 'Alice'
            * def token = '#' + '(who)'
            * request { value: '#(token)' }
            * method post
            * assert response.value == '#' + '(who)'
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestCallResultResolvedOnlyOnce() {
        // a call result is resolved where it is evaluated, as before: not walked again when sent
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def who = 'Alice'
            * def token = '#' + '(who)'
            * def identity = function(x){ return x }
            * request call identity { value: '#(token)' }
            * method post
            * assert response.value == '#' + '(who)'
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestVariableStaysWithTheMethodStepAcrossKarateHttp() {
        // karate.http() builds a request of its own: the live body waits for the method step
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def who = 'Alice'
            * def form = { a: 1, name: '#(who)' }
            * request form
            * def res = karate.http().post({ b: 1 })
            * match res.body == { b: 1 }
            * set form.a = 2
            * method post
            * match response == { a: 2, name: 'Alice' }
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestVariableReplacedBodyNotResolvedLater() {
        // a body set later replaces the live one, and with it the pending resolution
        ScenarioRuntime sr = run(echoBody(), """
            * url 'http://test'
            * def form = { a: 1 }
            * request form
            * request { b: 2 }
            * set form.a = 3
            * method post
            * match response == { b: 2 }
            * request form
            * method post
            * match response == { a: 3 }
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestVariableRetrySendsOneBody() {
        // every retry attempt sends the body as the first one took it
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            seen.add(req.getBodyString());
            return seen.size() < 2 ? status(503) : json(req.getBodyString());
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * def form = { a: 1, id: '#(karate.uuid())' }
            * request form
            * retry until responseStatus == 200
            * method post
            * match response.id == '#uuid'
            """);
        assertPassed(sr);
        assertEquals(2, seen.size());
        assertEquals(seen.get(0), seen.get(1));
    }

    @Test
    void testRetryUntilRetriesACallThatFails() {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            seen.add(req.getMethod() + " " + req.getUrlAndPath() + " " + req.getBodyString());
            if (seen.size() < 3) {
                throw new RuntimeException("connection refused");
            }
            return json(req.getBodyString());
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * param b = 2
            * request { a: 1 }
            * retry until responseStatus == 200
            * method post
            * match response == { a: 1 }
            """);
        assertPassed(sr);
        assertEquals(3, seen.size());
        assertEquals(seen.get(0), seen.get(1));
        assertEquals(seen.get(0), seen.get(2));
    }

    @Test
    void testRetryUntilFailsWithTheErrorOfTheLastCall() {
        int[] calls = {0};
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            throw new RuntimeException("connection refused " + ++calls[0]);
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure retry = { count: 2, interval: 0 }
            * retry until responseStatus == 200
            * method get
            """);
        assertFailedWith(sr, "connection refused 2");
        assertEquals(2, calls[0]);
    }

    @Test
    void testRetryUntilDoesNotRetryACancelledCall() {
        assertNotRetried(new CancellationException("call cancelled"), false, false);
    }

    @Test
    void testRetryUntilDoesNotRetryAnInterruptedCall() {
        assertNotRetried(new RuntimeException("call interrupted", new IOException(new InterruptedException())), false, true);
    }

    @Test
    void testRetryUntilDoesNotRetryWhenTheThreadIsInterrupted() {
        assertNotRetried(new RuntimeException("call failed"), true, true);
    }

    @Test
    void testRetryUntilDoesNotRetryACallCancelledUnderAnotherException() {
        assertNotRetried(new RuntimeException("call failed", new CancellationException()), false, false);
    }

    @Test
    void testRetryUntilKeepsTheInterruptUnderACancelledCall() {
        CancellationException cancelled = new CancellationException("call cancelled");
        cancelled.initCause(new InterruptedException());
        assertNotRetried(cancelled, false, true);
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void testRetryUntilRetriesAFailureWhoseCausesLoop() {
        RuntimeException first = new RuntimeException("first");
        first.initCause(new RuntimeException("second", first));
        int[] calls = {0};
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            if (++calls[0] > 1) {
                return json("{}");
            }
            throw first;
        });
        ScenarioRuntime sr = new ScenarioRuntime(new KarateJs(Resource.path(""), client), Feature.read(Resource.text("""
            Feature:
            Scenario:
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * retry until responseStatus == 200
            * method get
            """)).getSections().getFirst().getScenario());
        ScenarioResult result = sr.call();
        assertFalse(result.isFailed(), result::getFailureMessage);
        assertEquals(2, calls[0]);
    }

    private static void assertNotRetried(RuntimeException failure, boolean interrupt, boolean interrupted) {
        int[] calls = {0};
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            if (++calls[0] > 1) {
                return json("{}");
            }
            if (interrupt) {
                Thread.currentThread().interrupt();
            }
            throw failure;
        });
        // no Suite: a cancelled or interrupted one stops the retry in its own wait
        ScenarioRuntime sr = new ScenarioRuntime(new KarateJs(Resource.path(""), client), Feature.read(Resource.text("""
            Feature:
            Scenario:
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * retry until responseStatus == 200
            * method get
            """)).getSections().getFirst().getScenario());
        ScenarioResult result;
        boolean flag;
        try {
            result = sr.call();
        } finally {
            flag = Thread.interrupted();
        }
        assertTrue(result.isFailed());
        assertTrue(result.getFailureMessage().contains(failure.getMessage()), result::getFailureMessage);
        assertEquals(1, calls[0]);
        assertEquals(interrupted, flag);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void testRetryUntilEndsWhenTheCountIsNotPositive(int count) {
        InMemoryHttpClient client = new InMemoryHttpClient(req -> status(503));
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure retry = { count: %d, interval: 0 }
            * retry until responseStatus == 200
            * method get
            """.formatted(count));
        assertFailedWith(sr, "retry failed after " + count + " attempts");
    }

    @ParameterizedTest
    @ValueSource(strings = {"headers", "cookies"})
    void testFailedMethodStepLeavesNothingForTheNextOne(String configured) {
        List<HttpRequest> sent = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            sent.add(req);
            return req.getPath().endsWith("other") ? json("{}") : status(503);
        });
        // the function throws for the second attempt of the retry, then for the plain call
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure continueOnStepFailure = true
            * configure retry = { count: 3, interval: 0 }
            * def calls = []
            * configure %1$s = function(){ calls.push(1); if (calls.length > 1) throw 'no %1$s'; return {} }
            * path 'first'
            * request { a: 1 }
            * retry until responseStatus == 200
            * method post
            * path 'second'
            * request { a: 2 }
            * method post
            * configure %1$s = null
            * path 'other'
            * method get
            """.formatted(configured));
        assertFailed(sr);
        assertEquals(2, sent.size());
        assertEquals("http://test/first", sent.get(0).getUrlAndPath());
        assertEquals("http://test/other", sent.get(1).getUrlAndPath());
        assertNull(sent.get(1).getBody());
    }

    @Test
    void testRetryUntilCallsTheHeadersAndCookiesFunctionsForEveryAttempt() {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            seen.add(req.getHeader("X-Step") + " " + req.getHeader("X-Count") + " " + req.getHeader("Cookie"));
            return seen.size() < 3 ? status(503) : json("{}");
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def headers = []
            * def cookies = []
            * configure headers = function(){ headers.push(1); return { 'X-Count': '' + headers.length } }
            * configure cookies = function(){ cookies.push(1); return { count: '' + cookies.length } }
            * configure retry = { count: 3, interval: 0 }
            * header X-Step = 'a'
            * retry until responseStatus == 200
            * method get
            """);
        assertPassed(sr);
        assertEquals(List.of("a 1 count=1", "a 2 count=2", "a 3 count=3"), seen);
    }

    @Test
    void testRetryUntilSendsTheCookiesOfTheLastReply() {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            seen.add("" + req.getHeader("Cookie"));
            HttpResponse response = seen.size() < 3 ? status(503) : json("{}");
            response.setHeader("Set-Cookie", "sid=" + seen.size());
            return response;
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * retry until responseStatus == 200
            * method get
            """);
        assertPassed(sr);
        assertEquals(List.of("null", "sid=1", "sid=2"), seen);
    }

    @Test
    void testStepCookieIsSentAloneOverAStoredOrConfiguredOneOfItsName() {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            seen.add("" + req.getHeader("Cookie"));
            HttpResponse response = json("{}");
            response.setHeader("Set-Cookie", "sid=abc; Path=/; Domain=test.com");
            return response;
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * method get
            * cookie sid = 'mine'
            * method get
            * configure cookies = { sid: 'configured' }
            * cookie sid = 'mine'
            * method get
            * method get
            """);
        assertPassed(sr);
        assertEquals(List.of("null", "sid=mine", "sid=mine", "sid=abc"), seen);
    }

    @Test
    void testRetryUntilSendsTheStepCookieAloneOnEveryAttempt() {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            seen.add("" + req.getHeader("Cookie"));
            HttpResponse response = seen.size() < 3 ? status(503) : json("{}");
            response.setHeader("Set-Cookie", "sid=" + seen.size() + "; Path=/p" + seen.size());
            return response;
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * cookie sid = 'mine'
            * retry until responseStatus == 200
            * method get
            """);
        assertPassed(sr);
        assertEquals(List.of("sid=mine", "sid=mine", "sid=mine"), seen);
    }

    @Test
    void testRetryUntilSendsTheSameParamsOnEveryAttempt() {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            seen.add(req.getUrlAndPath());
            return seen.size() < 3 ? status(503) : json("{}");
        });
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * param a = 1
            * form field b = 2
            * retry until responseStatus == 200
            * method get
            """);
        assertPassed(sr);
        assertEquals(3, seen.size());
        assertEquals("http://test?a=1&b=2", seen.get(0));
        assertEquals(seen.get(0), seen.get(1));
        assertEquals(seen.get(0), seen.get(2));
    }

    @Test
    void testConfigureHeadersVariableNamedGet() {
        // configure headers takes any JS expression: get['x'] is property access, not the get[N] form
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json("{ \"h\": \"" + req.getHeader("X-Test") + "\" }"));
        ScenarioRuntime sr = run(client, """
            * def get = { selected: { 'X-Test': 'yes' } }
            * configure headers = get['selected']
            * url 'http://test'
            * method get
            * match response.h == 'yes'
            """);
        assertPassed(sr);
    }

    @Test
    void testRequestVariableHeadersFunctionSeesLiveBody() {
        // a configured headers function builds the request: it must see the live body as sent
        InMemoryHttpClient client = new InMemoryHttpClient(req -> json(req.getHeader("X-Body")));
        ScenarioRuntime sr = run(client, """
            * url 'http://test'
            * def who = 'resolved'
            * def form = { a: 1, b: '#(who)' }
            * configure headers = function(req){ return { 'X-Body': req.bodyString } }
            * request form
            * set form.a = 2
            * method post
            * match response == { a: 2, b: 'resolved' }
            """);
        assertPassed(sr);
    }

    @Test
    void testPerfHookGetsTheRequestThatIsSent(@TempDir Path dir) throws Exception {
        List<HttpRequest> sent = new ArrayList<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            sent.add(req);
            return json("{}");
        });
        List<HttpRequest> named = new ArrayList<>();
        PerfHook hook = new PerfHook() {
            @Override
            public String getPerfEventName(HttpRequest request, ScenarioRuntime runtime) {
                named.add(request);
                return request.getMethod();
            }

            @Override
            public void reportPerfEvent(PerfEvent event) {
            }
        };
        Path feature = dir.resolve("perf.feature");
        Files.writeString(feature, """
            Feature:
            Scenario:
            * url 'http://test'
            * request { a: 1 }
            * method post
            """);
        FeatureResult result = Runner.runFeature(feature.toString(), null, hook, null,
                Runner.builder().httpClientFactory(() -> client));
        assertTrue(result.isPassed());
        assertEquals(1, sent.size());
        assertEquals(1, named.size());
        assertSame(named.getFirst(), sent.getFirst());
    }

    /**
     * Runs the steps in perf mode and returns the events reported, as "path status OK|KO". The n-th call to
     * /status answers { n: n }, /flaky fails on its first call, /down on every call, and /cancel cancels the run.
     * The steps can call down.feature, which calls /down.
     */
    private static List<String> perfEvents(Path dir, String steps) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Suite> suite = new AtomicReference<>();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            int n = req.getPath().equals("/login") ? 0 : calls.incrementAndGet();
            if (req.getPath().equals("/cancel")) {
                suite.get().cancel("test");
            }
            if (!Set.of("/login", "/status").contains(req.getPath()) && !(req.getPath().equals("/flaky") && n > 1)) {
                throw new RuntimeException("connection refused");
            }
            HttpResponse response = json("{ \"n\": " + n + " }");
            response.setStartTime(1000);
            response.setResponseTime(5);
            return response;
        });
        long testStart = System.currentTimeMillis();
        List<String> events = new ArrayList<>();
        PerfHook hook = new PerfHook() {
            @Override
            public String getPerfEventName(HttpRequest request, ScenarioRuntime runtime) {
                suite.set(runtime.getFeatureRuntime().getSuite());
                return request.getPath();
            }

            @Override
            public void reportPerfEvent(PerfEvent event) {
                if (event.getStatusCode() == 0) {
                    assertTrue(event.getStartTime() >= testStart && event.getEndTime() >= event.getStartTime());
                } else {
                    assertEquals(1000, event.getStartTime());
                    assertEquals(1005, event.getEndTime());
                }
                assertEquals(event.isFailed(), event.getMessage() != null);
                events.add(event.getName() + " " + event.getStatusCode() + (event.isFailed() ? " KO" : " OK"));
            }
        };
        Files.writeString(dir.resolve("down.feature"), """
            Feature:
            Scenario:
            * url 'http://test'
            * path 'down'
            * method get
            """);
        Path feature = dir.resolve("perf-events.feature");
        Files.writeString(feature, """
            Feature:
            Scenario:
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * path 'login'
            * method get
            """ + steps);
        Runner.runFeature(feature.toString(), null, hook, null, Runner.builder().httpClientFactory(() -> client));
        return events;
    }

    @Test
    void testPerfEventForEachRetryAttempt(@TempDir Path dir) throws Exception {
        assertEquals(List.of("/login 200 OK", "/status 200 OK", "/status 200 OK", "/status 200 OK"), perfEvents(dir, """
            * path 'status'
            * retry until response.n == 3
            * method get
            """));
        // the retries run out: the last attempt takes the failure, not the login before it
        assertEquals(List.of("/login 200 OK", "/status 200 OK", "/status 200 OK", "/status 200 KO"), perfEvents(dir, """
            * path 'status'
            * retry until response.n == 99
            * method get
            """));
        // an attempt whose call fails is reported too
        assertEquals(List.of("/login 200 OK", "/flaky 0 OK", "/flaky 200 OK"), perfEvents(dir, """
            * path 'flaky'
            * retry until response.n == 2
            * method get
            """));
        assertEquals(List.of("/login 200 OK", "/down 0 OK", "/down 0 OK", "/down 0 KO"), perfEvents(dir, """
            * path 'down'
            * retry until response.n == 99
            * method get
            """));
    }

    @Test
    void testPerfEventOfCallThatFailsTakesTheFailure(@TempDir Path dir) throws Exception {
        assertEquals(List.of("/login 200 OK", "/down 0 KO"), perfEvents(dir, """
            * path 'down'
            * method get
            """));
        // in a called feature: one KO, and not on the caller's request too
        assertEquals(List.of("/down 0 KO", "/login 200 OK"), perfEvents(dir, "* call read('down.feature')\n"));
        // a custom event may time the call that failed, so it is KO as well
        assertEquals(List.of("/down 0 KO", "/login 200 OK", "flow 200 KO"), perfEvents(dir, """
            * def flow = function(){ try { karate.call('down.feature') } finally { karate.capturePerfEvent('flow', 1000, 1005) } }
            * flow()
            """));
    }

    @Test
    void testRetryDoesNotSendAgainWhenPerfHookThrows(@TempDir Path dir) throws Exception {
        AtomicInteger posts = new AtomicInteger();
        AtomicBoolean thrown = new AtomicBoolean();
        InMemoryHttpClient client = new InMemoryHttpClient(req -> {
            if (req.getMethod().equals("POST")) {
                posts.incrementAndGet();
            }
            return json("{}");
        });
        PerfHook hook = new PerfHook() {
            @Override
            public String getPerfEventName(HttpRequest request, ScenarioRuntime runtime) {
                return request.getMethod();
            }

            @Override
            public void reportPerfEvent(PerfEvent event) {
                // the GET is reported when the POST that follows is captured. Thrown once only: a throw at the
                // end of the scenario would skip its teardown and leave it current on this thread
                if (event.getName().equals("GET") && !thrown.getAndSet(true)) {
                    throw new RuntimeException("hook failed");
                }
            }
        };
        Path feature = dir.resolve("perf-hook.feature");
        Files.writeString(feature, """
            Feature:
            Scenario:
            * url 'http://test'
            * configure retry = { count: 3, interval: 0 }
            * method get
            * retry until responseStatus == 200
            * method post
            """);
        FeatureResult result = Runner.runFeature(feature.toString(), null, hook, null,
                Runner.builder().httpClientFactory(() -> client));
        assertTrue(result.isFailed());
        assertTrue(thrown.get());
        assertEquals(1, posts.get());
    }

    @Test
    void testNoPerfEventForCancelledCall(@TempDir Path dir) throws Exception {
        // a cancelled scenario is not a failed one, so an event for the call would say it passed
        assertEquals(List.of("/login 200 OK"), perfEvents(dir, """
            * path 'cancel'
            * method get
            """));
    }

    @Test
    void testRequestVariableReflectsLaterSetFromBackground(@TempDir Path dir) throws Exception {
        List<String> seen = new ArrayList<>();
        InMemoryHttpClient.Factory factory = new InMemoryHttpClient.Factory(req -> {
            seen.add(req.getBodyString());
            return json(req.getBodyString());
        });
        Path feature = dir.resolve("request-live.feature");
        Files.writeString(feature, """
            Feature: request declared in Background, body changed per scenario

            Background:
            * url 'http://test'
            * def requestForm = { x: 'old foo', y: 'old bar' }
            * request requestForm

            Scenario: flow 1
            * set requestForm.x = 'new foo'
            * method post
            * match response == { x: 'new foo', y: 'old bar' }

            Scenario: flow 2
            * set requestForm.y = 'new bar'
            * method post
            * match response == { x: 'old foo', y: 'new bar' }
            """);
        SuiteResult result = Runner.builder()
                .path(feature.toString())
                .workingDir(dir)
                .httpClientFactory(factory)
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);
        assertTrue(result.isPassed(), "suite should pass: " + seen);
        assertEquals(2, seen.size());
    }

}
