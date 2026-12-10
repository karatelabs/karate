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
package io.karatelabs.parser;

import java.util.ArrayDeque;
import java.util.List;

/**
 * An unquoted object key spelled with hyphens ({@code { Content-Type: 'x' }}) lexes as a subtraction
 * and fails at the {@code -} or the {@code :}. The hint fires only when the hyphenated run sits in key
 * position (right after {@code {}, or a {@code ,} whose enclosing bracket is a {@code {}), is followed
 * by {@code :}, and has no whitespace between its tokens — so {@code a - b} in a value never matches.
 * A segment is a word or a number ({@code X-2}). A failure past the first key can backtrack to the
 * object's {@code {}, so from there the object's span is scanned forward.
 * <p>
 * Runs only while an error is being constructed.
 */
public class HyphenatedKeyHint {

    private HyphenatedKeyHint() {
    }

    private static final int MAX_LOOKBACK = 32;
    private static final int MAX_LOOKAHEAD = 256;

    /**
     * Walk back from the failing token over word, {@code -} and {@code :} tokens to the key's opener;
     * anything else first means the failure is not inside such a key.
     */
    static String forFailure(List<Token> tokens, int position) {
        int i = Math.min(position, tokens.size() - 1);
        if (i >= 0 && tokens.get(i).type == TokenType.L_CURLY) {
            return forObjectAt(tokens, i);
        }
        int limit = Math.max(0, i - MAX_LOOKBACK);
        for (; i >= limit; i--) {
            TokenType type = tokens.get(i).type;
            if (type == TokenType.L_CURLY) {
                return forKeyAfter(tokens, i, position);
            }
            if (type == TokenType.COMMA) {
                return inCurly(tokens, i) ? forKeyAfter(tokens, i, position) : null;
            }
            if (!isSegment(type) && type != TokenType.MINUS && type != TokenType.COLON) {
                return null;
            }
        }
        return null;
    }

    /** Whether the bracket open at {@code at} is a {@code {}: a comma there separates members. */
    private static boolean inCurly(List<Token> tokens, int at) {
        int closed = 0;
        for (int i = at - 1, limit = Math.max(0, at - MAX_LOOKAHEAD); i >= limit; i--) {
            TokenType type = tokens.get(i).type;
            if (type == TokenType.R_CURLY || type == TokenType.R_BRACKET || type == TokenType.R_PAREN) {
                closed++;
            } else if (isOpener(type) && closed-- == 0) {
                return type == TokenType.L_CURLY;
            }
        }
        return false;
    }

    private static String forObjectAt(List<Token> tokens, int start) {
        int end = Math.min(tokens.size(), start + MAX_LOOKAHEAD);
        ArrayDeque<TokenType> open = new ArrayDeque<>();
        for (int i = start; i < end; i++) {
            TokenType type = tokens.get(i).type;
            if (isOpener(type)) {
                open.push(type);
            } else if (type == TokenType.R_CURLY || type == TokenType.R_BRACKET || type == TokenType.R_PAREN) {
                open.poll();
                if (open.isEmpty()) {
                    return null;
                }
            }
            if (type == TokenType.L_CURLY || type == TokenType.COMMA && open.peek() == TokenType.L_CURLY) {
                String hint = forKeyAfter(tokens, i, i);
                if (hint != null) {
                    return hint;
                }
            }
        }
        return null;
    }

    private static String forKeyAfter(List<Token> tokens, int opener, int position) {
        int i = opener + 1;
        if (i >= tokens.size() || !isSegment(tokens.get(i).type)) {
            return null;
        }
        Token first = tokens.get(i);
        Token last = first;
        StringBuilder key = new StringBuilder(first.getText());
        while (i + 2 < tokens.size() && tokens.get(i + 1).type == TokenType.MINUS
                && isSegment(tokens.get(i + 2).type)) {
            Token minus = tokens.get(i + 1);
            Token word = tokens.get(i + 2);
            if (!adjacent(last, minus) || !adjacent(minus, word)) {
                return null;
            }
            key.append('-').append(word.getText());
            last = word;
            i += 2;
        }
        int colon = i + 1;
        if (last == first || colon >= tokens.size() || tokens.get(colon).type != TokenType.COLON
                || position > colon) {
            return null;
        }
        return "hint: line " + (first.line + 1) + " col " + (first.col + 1) + ": quote the key: '" + key + "'";
    }

    private static boolean isSegment(TokenType type) {
        return type == TokenType.IDENT || type.keyword || type == TokenType.NUMBER;
    }

    private static boolean isOpener(TokenType type) {
        return type == TokenType.L_CURLY || type == TokenType.L_BRACKET || type == TokenType.L_PAREN
                || type == TokenType.DOLLAR_L_CURLY;
    }

    private static boolean adjacent(Token a, Token b) {
        return a.pos + a.length == b.pos;
    }

}
