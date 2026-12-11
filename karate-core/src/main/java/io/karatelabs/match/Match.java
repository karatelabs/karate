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
package io.karatelabs.match;

import io.karatelabs.js.Context;
import io.karatelabs.js.Engine;
import io.karatelabs.parser.Node;

import java.util.function.BiConsumer;
import java.util.function.Function;

public class Match {

    public enum Type {

        EQUALS,
        NOT_EQUALS,
        CONTAINS,
        NOT_CONTAINS,
        CONTAINS_ONLY,
        CONTAINS_ANY,
        CONTAINS_DEEP,
        CONTAINS_ONLY_DEEP,
        CONTAINS_ANY_DEEP,
        EACH_EQUALS,
        EACH_NOT_EQUALS,
        EACH_CONTAINS,
        EACH_NOT_CONTAINS,
        EACH_CONTAINS_ONLY,
        EACH_CONTAINS_ANY,
        EACH_CONTAINS_DEEP,
        WITHIN,
        NOT_WITHIN

    }

    public static Value evaluate(Object actual, Context context, BiConsumer<Context, Result> onResult) {
        return new Value(Value.parseIfJsonOrXmlString(actual), context, onResult);
    }

    public static Value that(Object actual) {
        return new Value(Value.parseIfJsonOrXmlString(actual), null, (context, result) -> {
            if (!result.pass) {
                throw new RuntimeException(result.message);
            }
        });
    }

    public static Result execute(Engine engine, Type matchType, Object actual, Object expected) {
        return execute(engine, matchType, actual, expected, false);
    }

    public static Result execute(Engine engine, Type matchType, Object actual, Object expected, boolean matchEachEmptyAllowed) {
        return execute(engine, null, matchType, actual, expected, matchEachEmptyAllowed);
    }

    /**
     * @param policy decides per expected-side marker whether it runs in {@code engine} or in a fresh
     *               one that sees no variables; null lets every marker run in {@code engine}
     */
    public static Result execute(Engine engine, MarkerPolicy policy, Type matchType, Object actual, Object expected, boolean matchEachEmptyAllowed) {
        return execute(engine, policy, "$", matchType, actual, expected, matchEachEmptyAllowed);
    }

    /**
     * @param rootPath how failure paths name the actual value, e.g. {@code $.monthlyPremium} for
     *                 {@code match response.monthlyPremium == 125}; {@code $} when it has no simpler name
     */
    public static Result execute(Engine engine, MarkerPolicy policy, String rootPath, Type matchType, Object actual, Object expected, boolean matchEachEmptyAllowed) {
        return execute(engine, policy, rootPath, matchType, actual, expected, matchEachEmptyAllowed, null, null);
    }

    /**
     * A match whose actual value a path read out of XML.
     *
     * @param xml what the read left behind, which the value itself does not say; an actual value
     *            that is itself an XML node needs none and takes the other {@code execute}
     */
    public static Result execute(Engine engine, MarkerPolicy policy, String rootPath, Type matchType, Object actual, Object expected, boolean matchEachEmptyAllowed, XmlActual xml) {
        return execute(engine, policy, rootPath, matchType, actual, expected, matchEachEmptyAllowed, xml, null);
    }

    /**
     * Either {@code execute} above, with {@code xml} null for the one without it.
     *
     * @param programs the parsed form of a marker's JS for {@code engine}, such as from a cache; used
     *                 only for markers that run in {@code engine}, and null parses every marker
     */
    public static Result execute(Engine engine, MarkerPolicy policy, String rootPath, Type matchType, Object actual, Object expected, boolean matchEachEmptyAllowed, XmlActual xml,
                                 Function<String, Node> programs) {
        if (xml == null) {
            try (Value actualValue = new Value(actual); Value expectedValue = new Value(expected)) {
                Operation op = new Operation(engine, policy, rootPath, matchType, actualValue, expectedValue, matchEachEmptyAllowed);
                op.programs = programs;
                op.execute();
                return op.getResult();
            }
        }
        // an XPath that found nothing is null, except to the two markers that ask whether it is there
        // and to script, which sees the one value this spelling of the XPath always handed it
        Object read = xml.isMissing() ? missing(xml, expected) : actual;
        // kept in memory: what was read is told apart by identity, which the disk store does not keep
        try (Value actualValue = new Value(read, null, null, false); Value expectedValue = new Value(expected)) {
            Operation op = new Operation(engine, policy, rootPath, matchType, actualValue, expectedValue, matchEachEmptyAllowed, xml);
            op.programs = programs;
            op.execute();
            return op.getResult();
        }
    }

    /** What an XPath that found nothing is to {@code expected}: {@code #notpresent} or null. */
    static Object missing(XmlActual xml, Object expected) {
        String asked = expected instanceof String marker && !marker.startsWith("##") ? Operation.validatorName(marker) : null;
        boolean asksPresence = "present".equals(asked) || "notpresent".equals(asked);
        return asksPresence || xml.isMissingAsNotPresent() && Operation.evaluatesScript(expected) ? "#notpresent" : null;
    }

    public static Result execute(Engine engine, Type matchType, Object actual, Object expected, long memoryThreshold) {
        try (Value actualValue = new Value(actual, null, null, true, memoryThreshold);
             Value expectedValue = new Value(expected, null, null, true, memoryThreshold)) {
            Operation op = new Operation(engine, matchType, actualValue, expectedValue);
            op.execute();
            return op.getResult();
        }
    }

}
