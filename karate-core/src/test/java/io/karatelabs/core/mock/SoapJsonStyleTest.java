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
package io.karatelabs.core.mock;

import io.karatelabs.core.MockServer;
import io.karatelabs.core.Runner;
import io.karatelabs.core.SuiteResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code soap-json-style.feature} against one message from two SOAP stacks: a JAX-WS one
 * ({@code soap:} and {@code ns2:} prefixes, {@code xsi:nil}) and a WCF one ({@code s:}, a default
 * namespace, {@code i:nil}). The feature's JSON-style assertions name no prefix, so the same
 * steps hold for both, prefix-blind and namespace-aware.
 */
class SoapJsonStyleTest {

    private static MockServer server;

    @BeforeAll
    static void startServer() {
        server = MockServer.featureString("""
            Feature: one customer service, as two stacks serialize it

            Background:
              * def responseHeaders = { 'Content-Type': 'text/xml; charset=utf-8' }

            Scenario: pathMatches('/cxf')
              * def response =
                \"\"\"
                <soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">
                  <soap:Body>
                    <ns2:getCustomersByNameResponse xmlns:ns2="urn:customer">
                      <return>
                        <customerId>3</customerId><name>Smith</name><type>BUSINESS</type><balance>0.00</balance><active>true</active>
                        <closedOn xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:nil="true"/>
                        <orders><order id="o-1">laptop</order><order id="o-2">dock</order></orders>
                      </return>
                      <return>
                        <customerId>7</customerId><name>Smith</name><type>PERSON</type><balance>1250.50</balance><active>false</active>
                        <closedOn>2024-01-31</closedOn>
                        <orders/>
                      </return>
                    </ns2:getCustomersByNameResponse>
                  </soap:Body>
                </soap:Envelope>
                \"\"\"

            Scenario: pathMatches('/wcf')
              * def response =
                \"\"\"
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                  <s:Body xmlns:i="http://www.w3.org/2001/XMLSchema-instance">
                    <getCustomersByNameResponse xmlns="urn:customer">
                      <return xmlns="">
                        <customerId>3</customerId><name>Smith</name><type>BUSINESS</type><balance>0</balance><active>true</active>
                        <closedOn i:nil="true"/>
                        <orders><order id="o-1">laptop</order><order id="o-2">dock</order></orders>
                      </return>
                      <return xmlns="">
                        <customerId>7</customerId><name>Smith</name><type>PERSON</type><balance>1250.5</balance><active>false</active>
                        <closedOn>2024-01-31</closedOn>
                        <orders/>
                      </return>
                    </getCustomersByNameResponse>
                  </s:Body>
                </s:Envelope>
                \"\"\"
            """)
                .start();
    }

    @AfterAll
    static void stopServer() {
        server.stopAsync();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sameAssertionsHoldForBothStacks(boolean namespaceAware) {
        SuiteResult result = Runner.builder()
                .path("classpath:io/karatelabs/core/mock/soap-json-style.feature")
                .systemProperty("soap.port", server.getPort() + "")
                .systemProperty("soap.namespaceAware", namespaceAware + "")
                .outputConsoleSummary(false)
                .outputHtmlReport(false)
                .backupOutputDir(false)
                .parallel(1);
        assertEquals(2, result.getScenarioCount());
        assertTrue(result.isPassed(), () -> String.valueOf(result.getErrors()));
    }

}
