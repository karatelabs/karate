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

import io.karatelabs.common.Json;
import io.karatelabs.common.StringUtils;
import io.karatelabs.common.Xml;
import io.karatelabs.js.Engine;
import io.karatelabs.js.Terms;
import org.w3c.dom.Document;
import org.w3c.dom.Node;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Operation {

    static final String REGEX = "regex";
    static final int MAX_EACH_FAILURES = 5;

    final MatchContext context;
    final Match.Type type;
    final Value actual;
    final Value expected;
    final List<Operation> failures;
    final boolean matchEachEmptyAllowed;

    boolean pass = true;
    private String failReason;
    private Engine sandbox; // root only: where the policy sends markers it does not trust
    private java.util.Map<String, String> cutOut; // root only, by identity: a marker this match made, and the one it was part of
    private final BiFunction<String, String, io.karatelabs.parser.Node> programs; // root only: parsed markers for engine, or null; Node is taken by DOM
    private final XmlActual xmlActual; // root only: null unless the actual value was read out of XML by a path
    private Xml.ElementMap asItIs; // root only: the pair a marker is being matched against whole, not reduced beneath
    private boolean partToXml; // root only: a part read out of XML is being matched against expected XML

    Operation(Match.Type type, Value actual, Value expected) {
        this(new Engine(), null, "$", type, actual, expected, false);
    }

    Operation(Engine engine, Match.Type type, Value actual, Value expected) {
        this(engine, null, "$", type, actual, expected, false);
    }

    Operation(Engine engine, MarkerPolicy policy, Match.Type type, Value actual, Value expected, boolean matchEachEmptyAllowed) {
        this(engine, policy, "$", type, actual, expected, matchEachEmptyAllowed);
    }

    /** {@code rootPath} names the actual value in failure paths, e.g. {@code $.monthlyPremium}; XML roots stay {@code /}. */
    Operation(Engine engine, MarkerPolicy policy, String rootPath, Match.Type type, Value actual, Value expected, boolean matchEachEmptyAllowed) {
        this(engine, policy, null, rootPath, type, actual, expected, matchEachEmptyAllowed, null, null);
    }

    /** The root of a match whose actual value a path read out of XML, if {@code xmlActual} is not null. */
    Operation(Engine engine, MarkerPolicy policy, String rootPath, Match.Type type, Value actual, Value expected, boolean matchEachEmptyAllowed, XmlActual xmlActual,
              BiFunction<String, String, io.karatelabs.parser.Node> programs) {
        this(engine, policy, null, rootPath, type, actual, expected, matchEachEmptyAllowed, xmlActual, programs);
    }

    Operation(MatchContext context, Match.Type type, Value actual, Value expected, boolean matchEachEmptyAllowed) {
        this(null, null, context, null, type, actual, expected, matchEachEmptyAllowed, null, null);
    }

    private Operation(Engine engine, MarkerPolicy policy, MatchContext context, String rootPath, Match.Type type, Value actual, Value expected,
                      boolean matchEachEmptyAllowed, XmlActual xmlActual, BiFunction<String, String, io.karatelabs.parser.Node> programs) {
        this.type = type;
        this.programs = programs;
        this.actual = actual;
        this.expected = expected;
        this.matchEachEmptyAllowed = matchEachEmptyAllowed;
        this.xmlActual = xmlActual;
        MatchContext at;
        if (context == null) {
            if (engine == null) {
                engine = new Engine();
            }
            this.failures = new ArrayList<>();
            if (actual.isXml() && !expected.isMap()) {
                at = new MatchContext(engine, policy, this, true, 0, "/", "", -1);
            } else { // XML against a JSON object reports as the expected side is written
                at = new MatchContext(engine, policy, this, false, 0, rootPath, "", -1);
            }
        } else {
            at = context;
            this.failures = context.root.failures;
        }
        // where each side comes from is said here, once, and holds for everything matched beneath
        this.context = at.origins(actual.isXml() || xmlActual != null, expected.isXml());
    }

    Engine sandbox() {
        if (sandbox == null) {
            sandbox = new Engine();
        }
        return sandbox;
    }

    /** Notes on the root that this match made {@code marker} out of {@code writtenAs}: see {@link MarkerPolicy#trustedAs}. */
    private void cutOut(String marker, String writtenAs) {
        Operation root = context.root;
        if (root.cutOut == null) {
            root.cutOut = new java.util.IdentityHashMap<>();
        }
        root.cutOut.put(marker, root.cutOut.getOrDefault(writtenAs, writtenAs));
    }

    /** The marker a step or a value held, of which {@code marker} is a part this match cut out; null if it is none. */
    String writtenAs(String marker) {
        return cutOut == null ? null : cutOut.get(marker);
    }

    /** Runs the JS of a marker in the engine the policy picks for it, with {@code $} and {@code _} bound. */
    private Object evalMarker(String marker, String expr, Object underscore) {
        Engine engine = context.engineFor(marker);
        engine.put("$", context.root.actual.getValue());
        engine.put("_", underscore);
        try {
            BiFunction<String, String, io.karatelabs.parser.Node> programs = context.root.programs;
            return programs != null && engine == context.engine ? engine.eval(programs.apply(marker, expr)) : engine.eval(expr);
        } catch (RuntimeException e) {
            throw engine == context.engine ? e : context.policy.untrustedFailure(e);
        } finally {
            engine.remove("$");
            engine.remove("_");
        }
    }

    private Match.Type fromMatchEach() {
        return switch (type) {
            case EACH_CONTAINS -> Match.Type.CONTAINS;
            case EACH_NOT_CONTAINS -> Match.Type.NOT_CONTAINS;
            case EACH_CONTAINS_ONLY -> Match.Type.CONTAINS_ONLY;
            case EACH_CONTAINS_ANY -> Match.Type.CONTAINS_ANY;
            case EACH_EQUALS -> Match.Type.EQUALS;
            case EACH_NOT_EQUALS -> Match.Type.NOT_EQUALS;
            case EACH_CONTAINS_DEEP -> Match.Type.CONTAINS_DEEP;
            default -> throw new RuntimeException("unexpected outer match type: " + type);
        };
    }

    private static Match.Type macroToMatchType(boolean each, String macro) {
        if (macro.startsWith("^^")) {
            return each ? Match.Type.EACH_CONTAINS_ONLY : Match.Type.CONTAINS_ONLY;
        } else if (macro.startsWith("^+")) {
            return each ? Match.Type.EACH_CONTAINS_DEEP : Match.Type.CONTAINS_DEEP;
        } else if (macro.startsWith("^*")) {
            return each ? Match.Type.EACH_CONTAINS_ANY : Match.Type.CONTAINS_ANY;
        } else if (macro.startsWith("^")) {
            return each ? Match.Type.EACH_CONTAINS : Match.Type.CONTAINS;
        } else if (macro.startsWith("!^")) {
            return each ? Match.Type.EACH_NOT_CONTAINS : Match.Type.NOT_CONTAINS;
        } else if (macro.startsWith("!<")) {
            return Match.Type.NOT_WITHIN;
        } else if (macro.startsWith("<")) {
            return Match.Type.WITHIN;
        } else if (macro.startsWith("!=")) {
            return each ? Match.Type.EACH_NOT_EQUALS : Match.Type.NOT_EQUALS;
        } else {
            return each ? Match.Type.EACH_EQUALS : Match.Type.EQUALS;
        }
    }

    private static int matchTypeToStartPos(Match.Type mt) {
        return switch (mt) {
            case CONTAINS_ONLY, EACH_CONTAINS_ONLY, CONTAINS_DEEP, EACH_CONTAINS_DEEP, CONTAINS_ANY, EACH_CONTAINS_ANY,
                 NOT_CONTAINS, EACH_NOT_CONTAINS, NOT_EQUALS, EACH_NOT_EQUALS, NOT_WITHIN -> 2;
            case CONTAINS, EACH_CONTAINS, WITHIN -> 1;
            default -> 0;
        };
    }

    boolean execute() {
        switch (type) {
            case EACH_CONTAINS:
            case EACH_NOT_CONTAINS:
            case EACH_CONTAINS_ONLY:
            case EACH_CONTAINS_ANY:
            case EACH_EQUALS:
            case EACH_NOT_EQUALS:
            case EACH_CONTAINS_DEEP:
                if (actual.isList()) {
                    int count = actual.getListSize();
                    if (count == 0 && !matchEachEmptyAllowed) {
                        return fail("match each failed, empty array / list");
                    }
                    Match.Type nestedMatchType = fromMatchEach();
                    List<Integer> failedIndices = new ArrayList<>();
                    boolean stoppedEarly = false;
                    for (int i = 0; i < count; i++) {
                        Object o = actual.getListElement(i);
                        context.engine.put("_$", o);
                        Operation mo;
                        try (Value element = value(o)) {
                            mo = new Operation(context.descend(i), nestedMatchType, element, expected, matchEachEmptyAllowed);
                            mo.execute();
                        }
                        context.engine.remove("_$");
                        if (!mo.pass) {
                            failedIndices.add(i);
                            if (failedIndices.size() >= MAX_EACH_FAILURES && i < count - 1) {
                                stoppedEarly = true;
                                break;
                            }
                        }
                    }
                    if (!failedIndices.isEmpty()) {
                        String suffix = stoppedEarly ? " (stopped after " + MAX_EACH_FAILURES + " failures)" : "";
                        if (failedIndices.size() == 1) {
                            return fail("match each failed at index " + failedIndices.getFirst() + suffix);
                        }
                        return fail("match each failed at indices " + failedIndices + suffix);
                    }
                    return true;
                } else {
                    return fail("actual is not an array or list");
                }
            default:
                // do nothing
        }
        if (this == context.root && xmlActual != null && xmlActual.isMissing() && actual.isNull()) {
            Boolean held = asNotPresent(type, expected);
            if (held != null) {
                return held;
            }
        }
        if (actual.isNotPresent()) {
            if (!expected.isString() || !expected.getAsString().startsWith("#")) {
                return fail("actual path does not exist");
            }
        }
        if (context.fromXml) {
            Boolean read = executeFromXml();
            if (read != null) {
                return read;
            }
        }
        if (actual.type != expected.type) {
            // Special case: STRING contains XML-looking string - do substring matching
            // Must check BEFORE the list-wrapping logic below
            if (actual.isString() && expected.isXml() && isContainsType(type)) {
                String expStr = Xml.toString((org.w3c.dom.Node) expected.getValue(), false);
                Operation mo = new Operation(context, type, actual, new Value(expStr), matchEachEmptyAllowed);
                mo.execute();
                return mo.pass ? pass() : fail(mo.failReason);
            }
            switch (type) {
                case CONTAINS:
                case NOT_CONTAINS:
                case CONTAINS_ANY:
                case CONTAINS_ONLY:
                case CONTAINS_DEEP:
                case CONTAINS_ONLY_DEEP:
                case CONTAINS_ANY_DEEP:
                    // don't tamper with strings on the RHS that represent arrays or objects
                    if (!expected.isList() && !(expected.isString() && expected.isArrayObjectOrReference())) {
                        try (Value wrapped = new Value(Collections.singletonList(expected.getValue()))) {
                            Operation mo = new Operation(context, type, actual, wrapped, matchEachEmptyAllowed);
                            mo.execute();
                            return mo.pass ? pass() : fail(mo.failReason);
                        }
                    }
                    break;
                case WITHIN:
                case NOT_WITHIN:
                    // for WITHIN, if actual is not a list but expected is, wrap actual in a list
                    if (!actual.isList() && !(actual.isString() && actual.isArrayObjectOrReference())) {
                        try (Value wrapped = value(Collections.singletonList(actual.getValue()))) {
                            Operation mo = new Operation(context, type, wrapped, expected, matchEachEmptyAllowed);
                            mo.execute();
                            return mo.pass ? pass() : fail(mo.failReason);
                        }
                    }
                    break;
                default:
                    // do nothing
            }
            if (expected.isXml() && actual.isMap()) {
                // special case, auto-convert rhs: against a map read out of XML its names stay as they are written
                Operation mo = new Operation(context, type, actual, new Value(Xml.toObject(expected.getValue(), !context.fromXml)), matchEachEmptyAllowed);
                mo.execute();
                return mo.pass ? pass() : fail(mo.failReason);
            }
            if (expected.isString()) {
                String expStr = expected.getValue();
                if (!expStr.startsWith("#")) { // edge case if rhs is macro
                    return type == Match.Type.NOT_EQUALS ? pass() : fail("data types don't match");
                }
            } else {
                return type == Match.Type.NOT_EQUALS ? pass() : fail("data types don't match");
            }
        }
        if (expected.isString()) {
            String expStr = expected.getValue();
            if (expStr.startsWith("#")) {
                return switch (type) {
                    case NOT_EQUALS -> macroEqualsExpected(expStr) ? fail("is equal") : pass();
                    case NOT_CONTAINS -> macroEqualsExpected(expStr) ? fail("actual contains expected") : pass();
                    default -> macroEqualsExpected(expStr) ? pass() : fail(null);
                };
            }
        }
        switch (type) {
            case EQUALS:
                return actualEqualsExpected() ? pass() : fail("not equal");
            case NOT_EQUALS:
                return actualEqualsExpected() ? fail("is equal") : pass();
            case CONTAINS:
            case CONTAINS_ANY:
            case CONTAINS_ONLY:
            case CONTAINS_DEEP:
            case CONTAINS_ONLY_DEEP:
            case CONTAINS_ANY_DEEP:
                return actualContainsExpected() ? pass() : fail("actual does not contain expected");
            case NOT_CONTAINS:
                return actualContainsExpected() ? fail("actual contains expected") : pass();
            case WITHIN:
                return actualWithinExpected() ? pass() : fail("actual is not within expected");
            case NOT_WITHIN:
                return actualWithinExpected() ? fail("actual is within expected") : pass();
            default:
                throw new RuntimeException("unexpected match type: " + type);
        }
    }

    /**
     * The readings an actual value gets because it was read out of XML, each re-run as the match
     * it stands for; null when none applies and the comparison by type goes ahead.
     */
    private Boolean executeFromXml() {
        boolean marker = expected.isString() && expected.<String>getValue().startsWith("#");
        boolean nullish = expected.isNull() || marker && asksNull(expected.getValue());
        boolean notEquals = type == Match.Type.NOT_EQUALS;
        if (notEquals || type == Match.Type.NOT_CONTAINS) {
            // XML can hold under more than one reading (an element that only declares a namespace is
            // its text and its pair): the negative holds exactly when the positive holds under none
            if (holds(notEquals ? Match.Type.EQUALS : Match.Type.CONTAINS, actual, expected)) {
                return fail(nullish && actualIsNil() ? "actual is xsi:nil" : notEquals ? "is equal" : "actual contains expected");
            }
            return pass();
        }
        if (nullish && actualIsNil()) {
            Operation mo = new Operation(context, Match.Type.EQUALS, new Value(null), expected, matchEachEmptyAllowed);
            return mo.execute() ? pass() : fail("actual is xsi:nil");
        }
        if (actual.isXml()) {
            if (!expected.isMap()) {
                return null;
            }
            Node node = actual.getValue();
            Object content = Xml.toObject(node);
            if (node.getNodeType() == Node.DOCUMENT_NODE && content instanceof Map<?, ?> doc && doc.size() == 1) {
                // the root element's name is optional: an expected object that does not
                // have it is the root's content
                String root = (String) doc.keySet().iterator().next();
                Map<?, ?> exp = expected.getValue();
                if (!exp.containsKey(root) && !exp.containsKey(root.substring(root.indexOf(':') + 1))) {
                    content = doc.get(root);
                }
            }
            return rerun(type, value(content), expected);
        }
        if (actual.isString() && (type == Match.Type.EQUALS || isContainsType(type))) {
            // no XML text spells a number that is not finite
            Object typed = expected.isNumber() ? isFinite(expected.getValue()) ? xmlNumber(actual.getValue()) : null
                    : expected.isBoolean() ? xmlBoolean(actual.getValue()) : null;
            if (typed != null) {
                return rerun(type, new Value(typed), expected);
            }
        }
        if (expected.isXml()) {
            Object[] maps = partMaps(actual.getValue(), expected.getValue(), type == Match.Type.EQUALS);
            if (maps != null) {
                boolean outer = context.root.partToXml;
                context.root.partToXml = true;
                try {
                    // the children of an element against the XML expected of them: a failure beneath
                    // is told as one between two documents is, by the element's path and as XML
                    Operation mo = new Operation(Xml.isWrapper(maps[0]) ? context : context.asXml(), type,
                            maps[0] == actual.getValue() ? actual : value(maps[0]), new Value(maps[1]), matchEachEmptyAllowed);
                    mo.execute();
                    return mo.pass ? pass() : fail(mo.failReason);
                } finally {
                    context.root.partToXml = outer;
                }
            }
        }
        Object act = actual.getValue();
        Object exp = expected.getValue();
        boolean json = !context.expectedXml; // only JSON may leave a prefix out: in XML it is part of the name
        MatchContext at = context;
        if (act instanceof Xml.ElementMap pair && Xml.isWrapper(pair) && pair != context.root.asItIs
                && pair.get("@") instanceof Map<?, ?> all) {
            Map<String, Object> attrs = attributesFor(pair, exp);
            Object content = pair.get("_");
            boolean asPair = Xml.isWrapper(exp);
            if (attrs != all && marker) {
                // the pair as it is and what it reduces to are both tried only where the marker
                // evaluates no script: script runs once, for the reading the marker's validator chose
                String builtIn = withoutScript(expected.getValue());
                if (builtIn == null) {
                    return null; // #(…) is evaluated for the pair, and what it gives matched as any expected value
                }
                Xml.ElementMap outer = context.root.asItIs;
                context.root.asItIs = pair;
                try {
                    if (builtIn.equals(expected.getValue())) {
                        if (holds(type, actual, expected)) {
                            return pass(); // a marker that holds for the pair as it is still holds
                        }
                    } else if (builtIn.endsWith("#") || holds(type, actual, new Value(builtIn))) {
                        return rerun(type, actual, expected); // a predicate alone sees the pair, as it did
                    }
                } finally {
                    context.root.asItIs = outer;
                }
            }
            if (attrs.isEmpty() && !asPair) {
                act = content; // an element that only declares namespaces is its value
                if (context.root.partToXml && Xml.isElement(content)) {
                    at = context.asXml(); // and its children against expected XML fail as XML does
                }
            } else if (json && !asPair && containsSome() && content instanceof Map && exp instanceof Map) {
                act = content; // contained are its children; equal to it is only the pair
            } else if (attrs != all) {
                act = pairOf(content, json ? alignKeys(attrs, attributesOf(exp)) : attrs);
            }
        }
        // once: what the pair was reduced to is not reduced again, so a child named _ stays a child
        if (json && act instanceof Xml.ElementMap names && !Xml.isWrapper(names) && exp instanceof Map<?, ?> expMap) {
            act = alignKeys(names, expMap);
        }
        if (!json && context.root.partToXml && act instanceof Xml.ElementMap names && exp instanceof Xml.ElementMap expNames) {
            act = Xml.apart(names, expNames); // a prefix written alike is not the same name when the two sides bind it differently
        }
        if (!json && exp instanceof Xml.ElementMap pair && Xml.isWrapper(pair) && pair.get("@") instanceof Map<?, ?> all) {
            Map<String, Object> attrs = attributesFor(pair, actual.getValue());
            if (attrs.isEmpty() && !Xml.isWrapper(actual.getValue())) {
                exp = pair.get("_");
            } else if (attrs != all) {
                exp = pairOf(pair.get("_"), attrs);
            }
        }
        if (act == actual.getValue() && exp == expected.getValue()) {
            return null;
        }
        Operation mo = new Operation(at, type, act == actual.getValue() ? actual : value(act),
                exp == expected.getValue() ? expected : new Value(exp), matchEachEmptyAllowed);
        mo.execute();
        return mo.pass ? pass() : fail(mo.failReason);
    }

    private boolean containsSome() {
        return type == Match.Type.CONTAINS || type == Match.Type.CONTAINS_DEEP
                || type == Match.Type.CONTAINS_ANY || type == Match.Type.CONTAINS_ANY_DEEP;
    }

    // a list read out of XML stays in memory: the disk store keeps the values, not what XML said of them
    private Value value(Object o) {
        return context.fromXml ? new Value(o, null, null, false) : new Value(o);
    }

    // whether that match holds, leaving no failure behind. A reading that is tried and may be
    // left for another is tried only against what evaluates no script
    private boolean holds(Match.Type type, Value actual, Value expected) {
        int before = failures.size();
        boolean held = new Operation(context, type, actual, expected, matchEachEmptyAllowed).execute();
        while (failures.size() > before) {
            failures.removeLast();
        }
        return held;
    }

    // an XPath that found nothing is null, and what a path that is not present matches it matches too:
    // settled here when that is so. Script is handed one of the two, chosen before it runs
    private Boolean asNotPresent(Match.Type type, Value expected) {
        if (evaluatesScript(expected.getValue())) {
            return null;
        }
        boolean notEquals = type == Match.Type.NOT_EQUALS;
        boolean negative = notEquals || type == Match.Type.NOT_CONTAINS;
        if (holds(negative ? notEquals ? Match.Type.EQUALS : Match.Type.CONTAINS : type, new Value("#notpresent"), expected)) {
            return negative ? fail(notEquals ? "is equal" : "actual contains expected") : pass();
        }
        return null;
    }

    // what #(…) gave for an XPath that found nothing, matched as it is when written: the
    // spelling of the XPath chose what the script saw, not what its result is compared with
    private boolean missingAgainst(Match.Type type, Value given) {
        Value read = new Value(Match.missing(context.root.xmlActual, given.getValue()));
        if (read.isNull()) {
            Boolean held = asNotPresent(type, given);
            if (held != null) {
                return held;
            }
        }
        return new Operation(context, type, read, given, matchEachEmptyAllowed).execute();
    }

    private boolean rerun(Match.Type type, Value actual, Value expected) {
        Operation mo = new Operation(context, type, actual, expected, matchEachEmptyAllowed);
        mo.execute();
        return mo.pass ? pass() : fail(mo.failReason);
    }

    static boolean evaluatesScript(Object expected) {
        return expected instanceof String marker && marker.startsWith("#") && !marker.equals(withoutScript(marker));
    }

    /**
     * {@code marker} less the script that matching against it evaluates: {@code #number} of
     * {@code #number? _ > 0}, {@code #} of a predicate alone, and null where the script is not a
     * predicate of one validator: {@code #(…)}, a size that is computed, a match of each element
     * that evaluates script itself. The marker itself when it evaluates none.
     */
    private static String withoutScript(String marker) {
        int start = marker.startsWith("##") ? 2 : 1;
        String macro = marker.substring(start);
        if (macro.startsWith("(") && macro.endsWith(")")) {
            return null;
        }
        if (macro.startsWith("[")) {
            int close = macro.indexOf(']');
            if (close == -1) {
                return marker;
            }
            String size = macro.substring(1, close);
            String each = macro.substring(close + 1).trim();
            if (each.startsWith("(") && each.endsWith(")")) {
                each = each.substring(1, each.length() - 1);
            }
            boolean sized = size.isEmpty() || size.chars().allMatch(c -> c >= '0' && c <= '9');
            boolean plain = each.isEmpty() || each.startsWith("#") && each.equals(withoutScript(each));
            return sized && plain ? marker : null;
        }
        if (macro.startsWith(REGEX)) {
            return marker;
        }
        int question = macro.indexOf('?');
        if (question == -1 || macro.substring(question + 1).isBlank()) {
            return marker;
        }
        String name = validatorNameOf(macro);
        if (name != null && !Validators.VALIDATORS.containsKey(name)) {
            return marker; // text that happens to start with #
        }
        return marker.substring(0, start) + (name == null ? "" : name);
    }

    // the name of the validator in what follows the # of a marker, which a predicate may follow
    private static String validatorNameOf(String macro) {
        int question = macro.startsWith(REGEX) ? -1 : macro.indexOf('?'); // a regex keeps its '?'
        return StringUtils.trimToNull(question == -1 ? macro : macro.substring(0, question));
    }

    /**
     * The validator {@code marker} names as matching against it reads the name, {@code notnull}
     * of {@code '# notnull ? _'}; null when it names none: {@code #(…)}, {@code #[…]}, no marker.
     */
    static String validatorName(String marker) {
        int start = marker.startsWith("##") ? 2 : marker.startsWith("#") ? 1 : 0;
        if (start == 0 || marker.length() <= start + 1) {
            return null;
        }
        String macro = marker.substring(start);
        return macro.startsWith("(") && macro.endsWith(")") || macro.startsWith("[") ? null : validatorNameOf(macro);
    }

    // #notpresent or #ignore, which what is not there satisfies: as written where the actual value
    // is JSON, and by the name its validator reads where it was read out of XML
    private boolean allowsAbsent(String marker) {
        if (marker.equals("#notpresent") || marker.equals("#ignore")) {
            return true;
        }
        if (!context.fromXml || marker.startsWith("##") || marker.indexOf('?') != -1) {
            return false;
        }
        String name = validatorName(marker);
        return "notpresent".equals(name) || "ignore".equals(name);
    }

    // null satisfies it, or is what it asks about
    private static boolean asksNull(String marker) {
        if (marker.startsWith("##")) {
            return true;
        }
        String name = validatorName(marker);
        return "null".equals(name) || "notnull".equals(name);
    }

    private boolean actualIsNil() {
        Object value = actual.getValue();
        if (value instanceof Node node) {
            Node element = node instanceof Document doc ? doc.getDocumentElement() : node;
            return element != null && element.getNodeType() == Node.ELEMENT_NODE && Xml.isNil(element);
        }
        if (value instanceof Xml.ElementMap) {
            return Xml.isNilPair(value);
        }
        XmlActual xml = context.root.xmlActual;
        return xml != null && xml.isNil(value);
    }

    /** XML text as the number it spells in xs:decimal or xs:double form, null when it spells none. */
    private static BigDecimal xmlNumber(String text) {
        try {
            return new BigDecimal(text.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** XML text as the xs:boolean it spells: {@code true}, {@code false}, {@code 1} or {@code 0}. */
    private static Boolean xmlBoolean(String text) {
        return switch (text.strip()) {
            case "true", "1" -> Boolean.TRUE;
            case "false", "0" -> Boolean.FALSE;
            default -> null;
        };
    }

    private static boolean isXmlns(String name) {
        return name != null && (name.equals("xmlns") || name.startsWith("xmlns:"));
    }

    /**
     * The attributes of {@code pair} less the xmlns declarations {@code other} does not write
     * too: its own attribute map when none goes.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> attributesFor(Xml.ElementMap pair, Object other) {
        Map<?, ?> otherAttrs = attributesOf(other);
        Map<String, Object> attrs = (Map<String, Object>) pair.get("@");
        Map<String, Object> kept = attrs instanceof Xml.ElementMap map ? Xml.renamed(map, Map.of()) : new LinkedHashMap<>(attrs);
        kept.keySet().removeIf(name -> isXmlns(name) && !otherAttrs.containsKey(name));
        return kept.size() == attrs.size() ? attrs : kept;
    }

    /** The attributes {@code o} writes as the pair of an element, none when it is no pair. */
    private static Map<?, ?> attributesOf(Object o) {
        return Xml.isWrapper(o) && ((Map<?, ?>) o).get("@") instanceof Map<?, ?> attrs ? attrs : Map.of();
    }

    private static Map<String, Object> pairOf(Object content, Map<String, Object> attrs) {
        Map<String, Object> pair = new LinkedHashMap<>(2);
        pair.put("_", content);
        pair.put("@", attrs);
        return pair;
    }

    /** {@code actual} with each name the expected side spells without its prefix renamed to that spelling. */
    private static Map<String, Object> alignKeys(Map<String, Object> actual, Map<?, ?> expected) {
        Map<String, String> locals = null; // indexed once for all the names asked
        Map<String, String> renamed = null;
        for (Object key : expected.keySet()) {
            if (key instanceof String name && !actual.containsKey(name)) {
                if (locals == null) {
                    locals = Xml.localKeys(actual.keySet());
                }
                String prefixed = locals.get(name);
                if (prefixed != null && !expected.containsKey(prefixed)) {
                    if (renamed == null) {
                        renamed = new HashMap<>();
                    }
                    renamed.put(prefixed, name);
                }
            }
        }
        if (renamed == null) {
            return actual;
        }
        if (actual instanceof Xml.ElementMap map) {
            return Xml.renamed(map, renamed); // still what the XML said it is
        }
        Map<String, Object> aligned = new LinkedHashMap<>(actual.size());
        for (Map.Entry<String, Object> entry : actual.entrySet()) {
            aligned.put(renamed.getOrDefault(entry.getKey(), entry.getKey()), entry.getValue());
        }
        return aligned;
    }

    private boolean macroEqualsExpected(String expStr) {
        boolean optional = expStr.startsWith("##");
        if (optional && actual.isNull()) { // exit early
            return true;
        }
        int minLength = optional ? 3 : 2;
        if (expStr.length() > minLength) {
            String macro = expStr.substring(minLength - 1);
            if (macro.startsWith("(") && macro.endsWith(")")) {
                macro = macro.substring(1, macro.length() - 1);
                Match.Type nestedType = macroToMatchType(false, macro);
                int startPos = matchTypeToStartPos(nestedType);
                macro = macro.substring(startPos);
                Object evalResult = evalMarker(expStr, macro, actual.getValue());
                // For #(^expr), #(^*expr), etc. where actual is a list and evalResult is a Map,
                // we need to check if any element in the list matches the expected value
                // using the nestedType. This is different from "list contains exact element".
                // When evalResult is also a List, we use normal list-contains-list logic.
                // #(!^expr) is the negation of #(^expr), so it searches the same way and
                // inverts the verdict - it must not degrade to a per-element NOT_CONTAINS,
                // which would only mean "some element does not contain expected".
                boolean negated = nestedType == Match.Type.NOT_CONTAINS;
                Match.Type searchType = negated ? Match.Type.CONTAINS : nestedType;
                if (actual.isList() && evalResult instanceof java.util.Map
                        && (searchType == Match.Type.CONTAINS || searchType == Match.Type.CONTAINS_ANY)) {
                    Value expectedValue = new Value(evalResult);
                    int failuresBeforeSearch = failures.size();
                    for (int i = 0; i < actual.getListSize(); i++) {
                        try (Value elem = value(actual.getListElement(i))) {
                            Operation mo = new Operation(context.descend(i), searchType, elem, expectedValue, matchEachEmptyAllowed);
                            if (mo.execute()) {
                                if (negated) {
                                    return fail("an array element matches expected");
                                }
                                return true;
                            }
                        }
                    }
                    if (negated) { // no element matched, discard the per-element search failures
                        while (failures.size() > failuresBeforeSearch) {
                            failures.removeLast();
                        }
                        return true;
                    }
                    return fail("no array element matches expected");
                }
                try (Value evalValue = new Value(evalResult)) {
                    XmlActual xml = context.root.xmlActual;
                    if (xml != null && xml.isMissing() && actual == context.root.actual) {
                        return missingAgainst(nestedType, evalValue);
                    }
                    Operation mo = new Operation(context, nestedType, actual, evalValue, matchEachEmptyAllowed);
                    return mo.execute();
                }
            } else if (macro.startsWith("[")) {
                int closeBracketPos = macro.indexOf(']');
                if (closeBracketPos != -1) { // array, match each
                    if (!actual.isList()) {
                        return fail("actual is not an array");
                    }
                    if (closeBracketPos > 1) {
                        String bracketContents = macro.substring(1, closeBracketPos);
                        List<Object> listAct = actual.getValue();
                        int listSize = listAct.size();
                        String sizeExpr;
                        if (containsPlaceholderUnderscore(bracketContents)) { // #[_ < 5]
                            sizeExpr = bracketContents;
                        } else { // #[5] | #[$.foo]
                            sizeExpr = bracketContents + " == _";
                        }
                        Object evalResult = evalMarker(expStr, sizeExpr, listSize);
                        if (!Terms.isTruthy(evalResult)) {
                            return fail("actual array length is " + listSize);
                        }
                    }
                    if (macro.length() > closeBracketPos + 1) {
                        macro = StringUtils.trimToNull(macro.substring(closeBracketPos + 1));
                        if (macro != null) {
                            if (macro.startsWith("(") && macro.endsWith(")")) {
                                macro = macro.substring(1, macro.length() - 1); // strip parens
                            }
                            if (macro.startsWith("?")) { // #[]? _.length == 3
                                macro = "#" + macro;
                            }
                            if (macro.startsWith("#")) {
                                cutOut(macro, expStr);
                                Operation mo = new Operation(context, Match.Type.EACH_EQUALS, actual, new Value(macro), matchEachEmptyAllowed);
                                mo.execute();
                                return mo.pass ? pass() : fail("all array elements matched");
                            } else { // schema reference
                                Match.Type nestedType = macroToMatchType(true, macro); // match each
                                int startPos = matchTypeToStartPos(nestedType);
                                macro = macro.substring(startPos);
                                Object evalResult = evalMarker(expStr, macro, actual.getValue());
                                try (Value evalValue = new Value(evalResult)) {
                                    Operation mo = new Operation(context, nestedType, actual, evalValue, matchEachEmptyAllowed);
                                    return mo.execute();
                                }
                            }
                        }
                    }
                    return true; // expression within square brackets is ok
                }
            } else { // '#? _ != 0' | '#string' | '#number? _ > 0'
                int questionPos = macro.indexOf('?');
                String validatorName = validatorNameOf(macro);
                // in case of regex we don't want to remove the '?'
                if (questionPos != -1 && !macro.startsWith(REGEX)) {
                    if (macro.length() > questionPos + 1) {
                        macro = StringUtils.trimToEmpty(macro.substring(questionPos + 1));
                    } else {
                        macro = "";
                    }
                } else {
                    macro = "";
                }
                if (validatorName != null) {
                    Validators.Validator validator = null;
                    if (validatorName.startsWith(REGEX)) {
                        String regex = validatorName.substring(5).trim();
                        validator = new Validators.RegexValidator(regex);
                    } else {
                        validator = Validators.VALIDATORS.get(validatorName);
                    }
                    if (validator != null) {
                        if (optional && (actual.isNotPresent() || actual.isNull())) {
                            // pass
                        } else if (!optional && actual.isNotPresent()) {
                            // if the element is not present the expected result can only be
                            // the notpresent keyword, ignored or an optional comparison
                            return allowsAbsent(expected.getAsString()) || fail("actual path does not exist");
                        } else if (!isXmlTextOf(validatorName)) {
                            Result mr = validator.apply(actual);
                            if (!mr.pass) {
                                return fail(mr.message);
                            }
                        }
                    } else if (!validatorName.startsWith(REGEX)) { // expected is a string that happens to start with "#"
                        if (context.fromXml && !actual.isString()) { // an element or nothing, where text is expected
                            return fail(type == Match.Type.CONTAINS ? "actual does not contain expected" : "not equal");
                        }
                        String actualValue = actual.getValue();
                        return type == Match.Type.CONTAINS
                                ? actualValue.contains(expStr) || fail("actual does not contain expected")
                                : actualValue.equals(expStr) || fail("not equal");
                    }

                }
                macro = StringUtils.trimToNull(macro);
                if (macro != null && questionPos != -1) {
                    Object evalResult = evalMarker(expStr, macro, actual.getValue());
                    if (!Terms.isTruthy(evalResult)) {
                        return fail("evaluated to 'false'");
                    }
                }
            }
        }
        return true; // all ok
    }

    // '1' and '0' are numbers to #number, and not booleans to #boolean: no schema says which they are
    private boolean isXmlTextOf(String validatorName) {
        if (!context.fromXml || !actual.isString()) {
            return false;
        }
        String text = actual.<String>getValue().strip();
        return switch (validatorName) {
            case "number" -> xmlNumber(text) != null;
            case "boolean" -> text.equals("true") || text.equals("false");
            default -> false;
        };
    }

    private static final Pattern UNDERSCORE_PATTERN = Pattern.compile("\\W_\\W|\\W_|_\\W");

    private boolean containsPlaceholderUnderscore(String bracketContents) {
        Matcher m1 = UNDERSCORE_PATTERN.matcher(bracketContents);
        while (m1.find()) {
            return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private boolean actualEqualsExpected() {
        switch (actual.type) {
            case NULL:
                return true; // both are null
            case BOOLEAN:
                boolean actBoolean = actual.getValue();
                boolean expBoolean = expected.getValue();
                return actBoolean == expBoolean;
            case NUMBER:
                // a double holds only 53 bits of integer precision, so widening to double
                // would collapse distinct large integers onto the same value
                if (context.fromXml && !(isFinite(actual.getValue()) && isFinite(expected.getValue()))) {
                    return actual.<Number>getValue().doubleValue() == expected.<Number>getValue().doubleValue();
                }
                BigDecimal actBigDecimal = toBigDecimal(actual.getValue());
                BigDecimal expBigDecimal = toBigDecimal(expected.getValue());
                return actBigDecimal.compareTo(expBigDecimal) == 0;
            case STRING:
                return actual.getValue().equals(expected.getValue());
            case BYTES:
                byte[] actBytes = actual.getValue();
                byte[] expBytes = expected.getValue();
                return Arrays.equals(actBytes, expBytes);
            case LIST:
                int actListCount = actual.getListSize();
                int expListCount = expected.getListSize();
                if (actListCount != expListCount) {
                    return fail("actual array length is not equal to expected - " + actListCount + ":" + expListCount);
                }
                List<Integer> failedListIndices = new ArrayList<>();
                for (int i = 0; i < actListCount; i++) {
                    try (Value actListValue = value(actual.getListElement(i));
                         Value expListValue = new Value(expected.getListElement(i))) {
                        Operation mo = new Operation(context.descend(i), Match.Type.EQUALS, actListValue, expListValue, matchEachEmptyAllowed);
                        mo.execute();
                        if (!mo.pass) {
                            failedListIndices.add(i);
                        }
                    }
                }
                if (!failedListIndices.isEmpty()) {
                    if (failedListIndices.size() == 1) {
                        return fail("array match failed at index " + failedListIndices.getFirst());
                    }
                    return fail("array match failed at indices " + failedListIndices);
                }
                return true;
            case MAP:
                Map<String, Object> actMap = actual.getValue();
                Map<String, Object> expMap = expected.getValue();
                return matchMapValues(actMap, expMap);
            case XML: {
                Map<String, Object>[] maps = xmlMaps(actual.getValue(), expected.getValue(), true);
                return matchMapValues(maps[0], maps[1]);
            }
            case OTHER:
                return actual.getValue().equals(expected.getValue());
            default:
                throw new RuntimeException("unexpected type (match equals): " + actual.type);
        }
    }

    private boolean matchMapValues(Map<String, Object> actMap, Map<String, Object> expMap) { // combined logic for equals and contains
        if (actMap.size() > expMap.size() && (type == Match.Type.EQUALS || type == Match.Type.CONTAINS_ONLY || type == Match.Type.CONTAINS_ONLY_DEEP)) {
            int sizeDiff = actMap.size() - expMap.size();
            Map<String, Object> diffMap = new LinkedHashMap<>(actMap);
            for (String key : expMap.keySet()) {
                diffMap.remove(key);
            }
            return fail("actual has " + sizeDiff + " more key(s) than expected - " + Json.stringifyStrict(diffMap));
        }
        Set<String> unMatchedKeysAct = new LinkedHashSet<>(actMap.keySet());
        Set<String> unMatchedKeysExp = new LinkedHashSet<>(expMap.keySet());
        List<String> missingKeys = new ArrayList<>();
        List<String> failedKeys = new ArrayList<>();
        for (Map.Entry<String, Object> expEntry : expMap.entrySet()) {
            String key = expEntry.getKey();
            Object childExp = expEntry.getValue();
            if (!actMap.containsKey(key)) {
                if (childExp instanceof String) {
                    String childString = (String) childExp;
                    if (childString.startsWith("##") || allowsAbsent(childString)) {
                        if (type == Match.Type.CONTAINS_ANY || type == Match.Type.CONTAINS_ANY_DEEP) {
                            return true; // exit early
                        }
                        unMatchedKeysExp.remove(key);
                        if (unMatchedKeysExp.isEmpty()) {
                            if (type == Match.Type.CONTAINS || type == Match.Type.CONTAINS_DEEP) {
                                return true; // all expected keys matched
                            }
                        }
                        continue;
                    }
                }
                if (type != Match.Type.CONTAINS_ANY && type != Match.Type.CONTAINS_ANY_DEEP) {
                    missingKeys.add(key);
                }
                continue;
            }
            Operation mo;
            try (Value childActValue = value(actMap.get(key)); Value childExpValue = new Value(childExp)) {
                Match.Type childMatchType;
                if (type == Match.Type.CONTAINS_DEEP) {
                    childMatchType = childActValue.isMapOrListOrXml() ? Match.Type.CONTAINS_DEEP : Match.Type.EQUALS;
                } else if (type == Match.Type.CONTAINS_ONLY_DEEP) {
                    childMatchType = childActValue.isMapOrListOrXml() ? Match.Type.CONTAINS_ONLY_DEEP : Match.Type.EQUALS;
                } else {
                    childMatchType = Match.Type.EQUALS;
                }
                // the value of an element with attributes is still that element
                MatchContext child = context.xml && key.equals("_") && Xml.isWrapper(actMap) ? context.pairValue() : context.descend(key);
                mo = new Operation(child, childMatchType, childActValue, childExpValue, matchEachEmptyAllowed);
                mo.execute();
            }
            if (mo.pass) {
                if (type == Match.Type.CONTAINS_ANY || type == Match.Type.CONTAINS_ANY_DEEP) {
                    return true; // exit early
                }
                unMatchedKeysExp.remove(key);
                if (unMatchedKeysExp.isEmpty()) {
                    if (type == Match.Type.CONTAINS || type == Match.Type.CONTAINS_DEEP) {
                        return true; // all expected keys matched
                    }
                }
                unMatchedKeysAct.remove(key);
            } else if (type == Match.Type.EQUALS) {
                failedKeys.add(key);
            }
        }
        if (!missingKeys.isEmpty()) {
            if (missingKeys.size() == 1) {
                return fail("actual does not contain key - '" + missingKeys.get(0) + "'");
            }
            return fail("actual does not contain keys - " + missingKeys);
        }
        if (!failedKeys.isEmpty()) {
            if (failedKeys.size() == 1) {
                return fail("match failed for name: '" + failedKeys.get(0) + "'");
            }
            return fail("match failed for names: " + failedKeys);
        }
        if (type == Match.Type.CONTAINS_ANY || type == Match.Type.CONTAINS_ANY_DEEP) {
            return unMatchedKeysExp.isEmpty() || fail("no key-values matched");
        }
        if (unMatchedKeysExp.isEmpty()) {
            if (type == Match.Type.CONTAINS || type == Match.Type.CONTAINS_DEEP) {
                return true; // all expected keys matched, expMap was empty in the first place
            }
            if (type == Match.Type.NOT_CONTAINS && !expMap.isEmpty()) {
                return true; // hack alert: the NOT_CONTAINS will be reversed by the calling routine
            }
        }
        if (!unMatchedKeysExp.isEmpty()) {
            return fail("all key-values did not match, expected has un-matched keys - " + unMatchedKeysExp);
        }
        if (!unMatchedKeysAct.isEmpty()) {
            return fail("all key-values did not match, actual has un-matched keys - " + unMatchedKeysAct);
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private boolean actualContainsExpected() {
        switch (actual.type) {
            case STRING:
                String actString = actual.getValue();
                String expString = expected.getValue();
                return actString.contains(expString);
            case LIST:
                int actListCount = actual.getListSize();
                int expListCount = expected.getListSize();
                // visited array used to handle duplicates
                boolean[] actVisitedList = new boolean[actListCount];
                if (type != Match.Type.CONTAINS_ANY && type != Match.Type.CONTAINS_ANY_DEEP && expListCount > actListCount) {
                    return fail("actual array length is less than expected - " + actListCount + ":" + expListCount);
                }
                if ((type == Match.Type.CONTAINS_ONLY || type == Match.Type.CONTAINS_ONLY_DEEP) && expListCount != actListCount) {
                    return fail("actual array length is not equal to expected - " + actListCount + ":" + expListCount);
                }
                List<String> notFoundItems = new ArrayList<>();
                for (int j = 0; j < expListCount; j++) { // for each item in the expected list
                    boolean found = false;
                    try (Value expListValue = new Value(expected.getListElement(j))) {
                        int failuresBeforeSearch = failures.size(); // track failures before this search
                        for (int i = 0; i < actListCount; i++) {
                            try (Value actListValue = value(actual.getListElement(i))) {
                                Match.Type childMatchType;
                                switch (type) {
                                    case CONTAINS_DEEP:
                                        childMatchType = actListValue.isMapOrListOrXml() ? Match.Type.CONTAINS_DEEP : Match.Type.EQUALS;
                                        break;
                                    case CONTAINS_ONLY_DEEP:
                                        childMatchType = actListValue.isMapOrListOrXml() ? Match.Type.CONTAINS_ONLY_DEEP : Match.Type.EQUALS;
                                        break;
                                    case CONTAINS_ANY_DEEP:
                                        childMatchType = actListValue.isMapOrListOrXml() ? Match.Type.CONTAINS_ANY : Match.Type.EQUALS;
                                        break;
                                    default:
                                        childMatchType = Match.Type.EQUALS;
                                }
                                Operation mo = new Operation(context.descend(i), childMatchType, actListValue, expListValue, matchEachEmptyAllowed);
                                mo.execute();
                                if (mo.pass) {
                                    if (type == Match.Type.CONTAINS_ANY || type == Match.Type.CONTAINS_ANY_DEEP) {
                                        return true; // exit early
                                    }
                                    // contains only : If element is found also check its occurrence in actVisitedList
                                    // the deep variant differs only in how nested elements compare, so it has
                                    // to account for multiplicity the same way
                                    else if (type == Match.Type.CONTAINS_ONLY || type == Match.Type.CONTAINS_ONLY_DEEP) {
                                        // if not yet visited
                                        if (!actVisitedList[i]) {
                                            // mark it visited
                                            actVisitedList[i] = true;
                                            found = true;
                                            break; // next item in expected list
                                        }
                                        // else do nothing does not consider it a match
                                    } else {
                                        found = true;
                                        break; // next item in expected list
                                    }
                                }
                            }
                        }
                        if (found) {
                            // Remove search failures - they were just "not this one, keep looking"
                            while (failures.size() > failuresBeforeSearch) {
                                failures.removeLast();
                            }
                        }
                        if (!found && type != Match.Type.CONTAINS_ANY && type != Match.Type.CONTAINS_ANY_DEEP) {
                            notFoundItems.add(expListValue.getAsString());
                        }
                    }
                }
                if (!notFoundItems.isEmpty()) {
                    if (notFoundItems.size() == 1) {
                        return fail("actual array does not contain expected item - " + notFoundItems.get(0));
                    }
                    return fail("actual array does not contain expected items - " + notFoundItems);
                }
                if (type == Match.Type.CONTAINS_ANY || type == Match.Type.CONTAINS_ANY_DEEP) {
                    return fail("actual array does not contain any of the expected items");
                }
                return true; // if we reached here, all items in the expected list were found
            case MAP:
                Map<String, Object> actMap = actual.getValue();
                Map<String, Object> expMap = expected.getValue();
                return matchMapValues(actMap, expMap);
            case XML: {
                Map<String, Object>[] maps = xmlMaps(actual.getValue(), expected.getValue(), false);
                return matchMapValues(maps[0], maps[1]);
            }
            default:
                if (context.fromXml) { // an empty element contains what it equals
                    return actualEqualsExpected();
                }
                throw new RuntimeException("unexpected type (match contains): " + actual.type);
        }
    }

    @SuppressWarnings("unchecked")
    private boolean actualWithinExpected() {
        switch (actual.type) {
            case STRING:
                String actString = actual.getValue();
                String expString = expected.getValue();
                return expString.contains(actString); // reversed: expected contains actual
            case LIST:
                int actListCount = actual.getListSize();
                int expListCount = expected.getListSize();
                if (actListCount > expListCount) {
                    return fail("actual array length is greater than expected - " + actListCount + ":" + expListCount);
                }
                List<String> notFoundItems = new ArrayList<>();
                // for each item in actual, check if it exists in expected
                for (int i = 0; i < actListCount; i++) {
                    boolean found = false;
                    try (Value actListValue = value(actual.getListElement(i))) {
                        int failuresBeforeSearch = failures.size();
                        for (int j = 0; j < expListCount; j++) {
                            try (Value expListValue = new Value(expected.getListElement(j))) {
                                Operation mo = new Operation(context.descend(i), Match.Type.EQUALS, actListValue, expListValue, matchEachEmptyAllowed);
                                mo.execute();
                                if (mo.pass) {
                                    found = true;
                                    break;
                                }
                            }
                        }
                        // Remove search failures - they are just "not this one, keep looking"
                        while (failures.size() > failuresBeforeSearch) {
                            failures.removeLast();
                        }
                        if (!found) {
                            notFoundItems.add(actListValue.getAsString());
                        }
                    }
                }
                if (!notFoundItems.isEmpty()) {
                    if (notFoundItems.size() == 1) {
                        return fail("expected does not contain actual item - " + notFoundItems.get(0));
                    }
                    return fail("expected does not contain actual items - " + notFoundItems);
                }
                return true;
            case MAP:
                Map<String, Object> actMap = actual.getValue();
                Map<String, Object> expMap = expected.getValue();
                // for each key in actual, check if it exists in expected with same value
                List<String> missingKeys = new ArrayList<>();
                List<String> failedKeys = new ArrayList<>();
                for (Map.Entry<String, Object> actEntry : actMap.entrySet()) {
                    String key = actEntry.getKey();
                    if (!expMap.containsKey(key)) {
                        missingKeys.add(key);
                    } else {
                        try (Value actValue = value(actEntry.getValue()); Value expValue = new Value(expMap.get(key))) {
                            Operation mo = new Operation(context.descend(key), Match.Type.EQUALS, actValue, expValue, matchEachEmptyAllowed);
                            mo.execute();
                            if (!mo.pass) {
                                failedKeys.add(key);
                            }
                        }
                    }
                }
                if (!missingKeys.isEmpty()) {
                    if (missingKeys.size() == 1) {
                        return fail("expected does not contain key - '" + missingKeys.getFirst() + "'");
                    }
                    return fail("expected does not contain keys - " + missingKeys);
                }
                if (!failedKeys.isEmpty()) {
                    if (failedKeys.size() == 1) {
                        return fail("match failed for name: '" + failedKeys.getFirst() + "'");
                    }
                    return fail("match failed for names: " + failedKeys);
                }
                return true;
            case XML:
                Map<String, Object>[] maps = xmlMaps(actual.getValue(), expected.getValue(), false);
                // Recursively check using WITHIN with the converted maps
                Operation mo = new Operation(context, Match.Type.WITHIN, value(maps[0]), new Value(maps[1]), matchEachEmptyAllowed);
                mo.execute();
                return mo.pass;
            default:
                if (context.fromXml) { // as for contains
                    return actualEqualsExpected();
                }
                throw new RuntimeException("unexpected type (match within): " + actual.type);
        }
    }

    /**
     * The two XML sides as the maps a match compares. When either side is namespace-aware, names
     * compare by namespace URI and local name ({@link Xml#toExpandedObject}); the side that is not
     * is re-parsed namespace-aware first, and if it cannot be (a prefix it never declares) both
     * sides fall back to the prefix-based comparison a prefix-blind pair gets.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object>[] xmlMaps(Node actual, Node expected, boolean removeNamespace) {
        boolean actualAware = Xml.isNamespaceAware(actual);
        boolean expectedAware = Xml.isNamespaceAware(expected);
        if (actualAware || expectedAware) {
            try {
                Node act = actualAware ? actual : Xml.toXmlDoc(Xml.toString(actual), true);
                Node exp = expectedAware ? expected : Xml.toXmlDoc(Xml.toString(expected), true);
                return new Map[]{(Map<String, Object>) Xml.toExpandedObject(act), (Map<String, Object>) Xml.toExpandedObject(exp)};
            } catch (RuntimeException notWellFormedWithNamespaces) {
                // compared by prefixed names below
            }
        }
        return new Map[]{(Map<String, Object>) Xml.toObject(actual, removeNamespace), (Map<String, Object>) Xml.toObject(expected, removeNamespace)};
    }

    /**
     * A part a path read out of XML and the XML expected of it, as the two sides {@link #xmlMaps}
     * gives of two documents, so the part matches as the element it was read from would: by expanded
     * name when either side is namespace-aware, else by prefixed name. The part is the map as it
     * is now, each name in the namespace it was read in ({@link Xml#expandedOf}). Null when
     * {@code actual} is no such part.
     */
    private static Object[] partMaps(Object actual, Node expected, boolean removeNamespace) {
        if (!Xml.isElement(actual)) {
            return null;
        }
        boolean expectedAware = Xml.isNamespaceAware(expected);
        if (expectedAware || Xml.isOfNamespaceAware(actual)) {
            Object expanded = Xml.expandedOf(actual);
            if (expanded != null) {
                try {
                    Node exp = expectedAware ? expected : Xml.toXmlDoc(Xml.toString(expected), true);
                    return new Object[]{expanded, Xml.toExpandedObject(exp)};
                } catch (RuntimeException notWellFormedWithNamespaces) {
                    // compared by prefixed names below
                }
            }
        }
        return removeNamespace ? new Object[]{Xml.localOf(actual), Xml.toObject(expected, true)}
                : new Object[]{actual, Xml.toObject(expected, false)};
    }

    private static boolean isFinite(Number n) {
        return !(n instanceof Double || n instanceof Float) || Double.isFinite(n.doubleValue());
    }

    private static BigDecimal toBigDecimal(Object o) {
        if (o instanceof BigDecimal bd) {
            return bd;
        } else if (o instanceof BigInteger bi) {
            return new BigDecimal(bi);
        } else if (o instanceof Long || o instanceof Integer || o instanceof Short || o instanceof Byte) {
            // integral types convert exactly, going via doubleValue() would lose bits beyond 2^53
            return BigDecimal.valueOf(((Number) o).longValue());
        } else if (o instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue());
        } else {
            throw new RuntimeException("expected number instead of: " + o);
        }
    }

    boolean pass() {
        pass = true;
        return true;
    }

    boolean fail(String reason) {
        pass = false;
        if (reason == null) {
            return false;
        }
        failReason = failReason == null ? reason : reason + " | " + failReason;
        context.root.failures.add(this);
        return false;
    }

    String getFailureReasons() {
        return collectFailureReasons(this);
    }

    /**
     * Returns a Result with both string message and structured failures.
     */
    Result getResult() {
        if (pass) {
            return Result.PASS;
        }
        List<Result.Failure> structuredFailures = collectStructuredFailures(this);
        String message = collectFailureReasons(this);
        return Result.fail(message, structuredFailures);
    }

    private static List<Result.Failure> collectStructuredFailures(Operation root) {
        List<Result.Failure> result = new ArrayList<>();
        List<Operation> failuresCopy = new ArrayList<>(root.failures);
        Collections.reverse(failuresCopy);
        Set<String> previousPaths = new HashSet<>();
        for (Operation mo : failuresCopy) {
            if (previousPaths.contains(mo.context.path) || mo.isXmlAttributeOrMap()) {
                continue;
            }
            previousPaths.add(mo.context.path);
            result.add(new Result.Failure(
                    mo.context.path,
                    mo.failReason,
                    mo.actual.type,
                    mo.expected.type,
                    mo.actual.getValue(),
                    mo.expected.getValue(),
                    mo.context.depth
            ));
        }
        return result;
    }

    private boolean isXmlAttributeOrMap() {
        return context.xml && actual.isMap()
                && (context.name.equals("@") || Xml.isWrapper(actual.getValue()));
    }

    private static String collectFailureReasons(Operation root) {
        StringBuilder sb = new StringBuilder();
        sb.append("match failed: ").append(root.type).append('\n');
        Collections.reverse(root.failures);
        Set<String> previousPaths = new HashSet<>();
        List<Operation> visible = new ArrayList<>();
        for (Operation mo : root.failures) {
            if (previousPaths.contains(mo.context.path) || mo.isXmlAttributeOrMap()) {
                continue;
            }
            previousPaths.add(mo.context.path);
            visible.add(mo);
        }
        // rank unique depths in ascending order so XML's filtered intermediates
        // (depth 0 → 3 with no visible 1 or 2) collapse to consecutive indents
        TreeSet<Integer> uniqueDepths = new TreeSet<>();
        for (Operation mo : visible) {
            uniqueDepths.add(mo.context.depth);
        }
        Map<Integer, Integer> depthRank = new HashMap<>();
        int rank = 0;
        for (int d : uniqueDepths) {
            depthRank.put(d, rank++);
        }
        Iterator<Operation> iterator = visible.iterator();
        while (iterator.hasNext()) {
            Operation mo = iterator.next();
            String prefix = StringUtils.repeat(' ', (depthRank.get(mo.context.depth) + 1) * 2);
            sb.append(prefix).append(mo.context.path).append(" | ").append(mo.failReason);
            sb.append(" (").append(mo.actual.type).append(':').append(mo.expected.type).append(")");
            sb.append('\n');
            if (mo.context.xml) {
                sb.append(prefix).append("actual: ").append(mo.actual.getAsXmlString(mo.context)).append('\n');
                sb.append(prefix).append("expected: ").append(mo.expected.getAsXmlString(mo.context)).append('\n');
            } else if (mo.context.fromXml && mo.expected.isXml() && childrenOf(mo.actual.getValue()) instanceof Map<?, ?> children) {
                // the children a path read out of XML, against the XML expected of them
                try (Value part = new Value(children, null, null, false)) {
                    sb.append(prefix).append("actual: ").append(part.getAsXmlString(mo.context.asXml())).append('\n');
                }
                sb.append(prefix).append("expected: ").append(mo.expected.getAsString()).append('\n');
            } else {
                Value expected = mo.expected.getSortedLike(mo.actual);
                sb.append(prefix).append("actual: ").append(mo.actual.getWithinSingleQuotesIfString()).append('\n');
                sb.append(prefix).append("expected: ").append(expected.getWithinSingleQuotesIfString()).append('\n');
            }
            if (iterator.hasNext()) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    // the children an element read out of XML has: its own, or those of the pair it is when it
    // only declares namespaces. Null when it is neither
    private static Object childrenOf(Object part) {
        if (part instanceof Xml.ElementMap pair && Xml.isWrapper(pair) && pair.get("@") instanceof Map<?, ?> attrs
                && attrs.keySet().stream().allMatch(name -> name instanceof String s && isXmlns(s))) {
            part = pair.get("_");
        }
        return Xml.isElement(part) && !Xml.isWrapper(part) ? part : null;
    }

    private static boolean isContainsType(Match.Type t) {
        return t == Match.Type.CONTAINS || t == Match.Type.NOT_CONTAINS
                || t == Match.Type.CONTAINS_ANY || t == Match.Type.CONTAINS_ONLY
                || t == Match.Type.CONTAINS_DEEP || t == Match.Type.CONTAINS_ONLY_DEEP
                || t == Match.Type.CONTAINS_ANY_DEEP;
    }

}
