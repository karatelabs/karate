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

import io.karatelabs.js.Terms;
import io.karatelabs.parser.JsLexer;
import io.karatelabs.parser.JsParser;
import io.karatelabs.parser.Node;
import io.karatelabs.parser.NodeType;
import io.karatelabs.parser.Token;
import io.karatelabs.parser.TokenType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Finds, in the value a JS object or array literal evaluated to, the strings the literal itself
 * wrote, by the place each has in the literal: {@code ({ id: '#(id)', body: response })} wrote the
 * string at {@code id} and nothing under {@code body}, whatever text {@code response} holds. Only
 * a string literal that is the whole value of a property or an element counts, in the literal or
 * in a literal nested in it. A value the literal refers to, calls for or computes is not looked into.
 *
 * <p>A place is known only when nothing could have written it later: a spread, a computed key, a
 * method or an accessor makes every property before it unknown, and in an array only the elements
 * before the first spread and after the last have a place.</p>
 */
final class WrittenStrings {

    private WrittenStrings() {
    }

    /**
     * @param program what a step's JS parsed to
     * @param value   what it evaluated to
     * @param written given each string the literal wrote, answers what takes its place
     * @param removed what {@code written} answers for a string whose key or element is to go
     * @return {@code value} when {@code program} is no literal, or else its containers, as far as
     * the literal wrote them, copied with those strings replaced
     */
    static Object resolve(Node program, Object value, Function<String, Object> written, Object removed) {
        Node expr = soleExpression(program);
        if (expr == null) {
            return value;
        }
        Object result = at(expr, value, written, removed);
        return result == removed ? null : result;
    }

    /** True if all of {@code program} is an object or array literal, in any number of round brackets. */
    static boolean isLiteral(Node program) {
        Node expr = soleExpression(program);
        Node node = expr == null ? null : literal(expr);
        return node != null && (node.type == NodeType.LIT_OBJECT || node.type == NodeType.LIT_ARRAY);
    }

    /** True if all of {@code program} is one quoted string, or a template with nothing to substitute, in any number of round brackets. */
    static boolean isString(Node program) {
        Node expr = soleExpression(program);
        Node node = expr == null ? null : literal(expr);
        return node != null && (node.isToken() || (node.type == NodeType.LIT_TEMPLATE && template(node) != null));
    }

    private static Node soleExpression(Node program) {
        Node statement = null;
        for (int i = 0, n = program.size(); i < n; i++) {
            Node child = program.get(i);
            if (child.isToken()) {
                continue;
            }
            if (statement != null || child.type != NodeType.STATEMENT) {
                return null;
            }
            statement = child;
        }
        if (statement == null || statement.size() == 0 || statement.getFirst().type != NodeType.EXPR_LIST) {
            return null;
        }
        for (int i = 1, n = statement.size(); i < n; i++) {
            if (statement.get(i).type != NodeType.EOS) {
                return null;
            }
        }
        return statement.getFirst();
    }

    /** The string token, template or literal that is all of {@code expr}, through round brackets; null for anything else. */
    private static Node literal(Node expr) {
        Node node = expr;
        while (true) {
            switch (node.type) {
                case EXPR, EXPR_LIST, LIT_EXPR -> {
                    if (node.size() != 1) {
                        return null;
                    }
                    node = node.get(0);
                }
                case PAREN_EXPR -> {
                    if (node.size() != 3) {
                        return null;
                    }
                    node = node.get(1);
                }
                case TOKEN -> {
                    return node.token.type == TokenType.S_STRING || node.token.type == TokenType.D_STRING ? node : null;
                }
                case LIT_OBJECT, LIT_ARRAY, LIT_TEMPLATE -> {
                    return node;
                }
                default -> {
                    return null;
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Object at(Node expr, Object value, Function<String, Object> written, Object removed) {
        Node node = literal(expr);
        if (node == null) {
            return value;
        }
        return switch (node.type) {
            case LIT_OBJECT -> value instanceof Map<?, ?> map ? object(node, (Map<String, Object>) map, written, removed) : value;
            case LIT_ARRAY -> value instanceof List<?> list ? array(node, (List<Object>) list, written, removed) : value;
            default -> {
                String text = node.isToken() ? (String) Terms.literalValue(node.token) : template(node);
                // the place says the literal wrote this string: anything else there means it did not
                yield text != null && text.equals(value) ? written.apply(text) : value;
            }
        };
    }

    /** The text of a template with nothing to substitute, null for one with a placeholder. */
    private static String template(Node node) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = node.size(); i < n; i++) {
            Node child = node.get(i);
            if (!child.isToken()) {
                return null;
            }
            if (child.token.type == TokenType.T_STRING) {
                sb.append(JsLexer.cookTemplate(child.token.getText()));
            }
        }
        return sb.toString();
    }

    private static Object object(Node node, Map<String, Object> map, Function<String, Object> written, Object removed) {
        Map<String, Node> writers = new HashMap<>();
        for (int i = 1, last = node.size() - 1; i < last; i++) {
            Node elem = node.get(i);
            if (elem.type != NodeType.OBJECT_ELEM) {
                continue;
            }
            Node key = elem.getFirst();
            boolean named = key.isToken() && key.token.type != TokenType.DOT_DOT_DOT && key.token.type != TokenType.L_BRACKET;
            if (named && elem.size() >= 3 && isToken(elem.get(1), TokenType.COLON)) {
                if (!JsParser.isProtoSetter(elem)) {
                    writers.put(keyOf(key.token), elem.get(2));
                }
            } else if (named && (elem.size() == 1 || (elem.size() == 2 && isToken(elem.get(1), TokenType.COMMA)))) {
                writers.remove(key.getText()); // shorthand: the value of a variable
            } else {
                writers.clear();
            }
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            Node writer = writers.get(entry.getKey());
            Object result = writer == null ? entry.getValue() : at(writer, entry.getValue(), written, removed);
            if (result != removed) {
                copy.put(entry.getKey(), result);
            }
        }
        return copy;
    }

    private static Object array(Node node, List<Object> list, Function<String, Object> written, Object removed) {
        List<Node> elems = new ArrayList<>();
        int firstSpread = -1;
        int lastSpread = -1;
        for (int i = 1, last = node.size() - 1; i < last; i++) {
            Node elem = node.get(i);
            if (elem.type != NodeType.ARRAY_ELEM) {
                continue;
            }
            Node first = elem.getFirst();
            if (isToken(first, TokenType.DOT_DOT_DOT)) {
                lastSpread = elems.size();
                if (firstSpread == -1) {
                    firstSpread = lastSpread;
                }
            }
            elems.add(first.isToken() ? null : first); // a spread or a hole has no value of its own
        }
        int size = list.size();
        int count = elems.size();
        if (firstSpread == -1 && size != count) {
            return list;
        }
        List<Object> copy = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            Node writer = null;
            if (firstSpread == -1 || i < firstSpread) {
                writer = elems.get(i);
            } else {
                int fromEnd = count - (size - i);
                if (fromEnd > lastSpread) {
                    writer = elems.get(fromEnd);
                }
            }
            Object item = list.get(i);
            Object result = writer == null ? item : at(writer, item, written, removed);
            if (result != removed) {
                copy.add(result);
            }
        }
        return copy;
    }

    private static boolean isToken(Node node, TokenType type) {
        return node.isToken() && node.token.type == type;
    }

    /** As the engine names the property a literal key writes. */
    private static String keyOf(Token token) {
        if (token.type == TokenType.S_STRING || token.type == TokenType.D_STRING) {
            return (String) Terms.literalValue(token);
        }
        if (token.type == TokenType.NUMBER) {
            return Terms.toPropertyKey(Terms.literalValue(token));
        }
        return token.getText();
    }

}
