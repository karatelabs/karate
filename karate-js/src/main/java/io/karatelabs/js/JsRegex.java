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
package io.karatelabs.js;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Instance type for RegExp values — produced by {@code /foo/} literals,
 * {@code new RegExp(pattern, flags)}, and the {@code RegExp(...)} call form.
 * The global {@code RegExp} constructor lives on {@link JsRegexConstructor}.
 */
public class JsRegex extends JsObject {

    public final String pattern;
    public final String flags;
    public final Pattern javaPattern;
    public final boolean global;
    // Spec §22.2.7.2: `y` consults and advances lastIndex exactly like `g`,
    // and additionally requires the match to start AT lastIndex.
    public final boolean sticky;
    // Named-group names in source order, derived by scanning the pattern.
    // Java's pre-JDK-20 Matcher/Pattern doesn't expose the name list, so
    // we extract it ourselves at construction. Empty when the pattern has
    // no `(?<name>…)` groups.
    public final List<String> groupNames;
    // Every declared JS group name to the name it compiles under. Java group
    // names are ASCII letters and digits only; a JS name outside that set
    // (`user_id`, `$x`, `café`) gets an alias, every other name is its own.
    private final Map<String, String> javaGroupNames;

    private int lastIndex = 0;

    // Spec @@replace: a global replace sets lastIndex to 0 both before matching
    // and after the final match — callers that run their own Matcher loop
    // (JsStringPrototype.regexReplace) use this to honor that contract.
    void resetLastIndex() {
        lastIndex = 0;
    }

    // @@matchAll clones matching state — the iterator starts from the
    // receiver's current position without ever writing it back.
    int currentLastIndex() {
        return lastIndex;
    }

    JsRegex() {
        this("(?:)");
    }

    JsRegex(String literalText) {
        super(null, JsRegexPrototype.INSTANCE);
        if (literalText.startsWith("/")) {
            int lastSlashIndex = literalText.lastIndexOf('/');
            if (lastSlashIndex <= 0) {
                throw JsErrorException.syntaxError("Invalid RegExp literal: " + literalText);
            }
            // extract pattern and flags from the literal
            this.pattern = literalText.substring(1, lastSlashIndex);
            this.flags = lastSlashIndex < literalText.length() - 1
                    ? literalText.substring(lastSlashIndex + 1)
                    : "";
        } else {
            // string patterns without delimiters
            this.pattern = literalText;
            this.flags = "";
        }
        this.global = this.flags.contains("g");
        this.sticky = this.flags.contains("y");
        this.groupNames = extractGroupNames(this.pattern);
        this.javaGroupNames = aliasGroupNames(this.groupNames, this.pattern, this.flags);
        int javaFlags = translateJsFlags(this.flags);
        try {
            // unescape js-specific regex syntax that differs from Java
            String javaPattern = translateJsRegexToJava(this.pattern, this.flags.contains("u") || this.flags.contains("v"),
                    javaGroupNames);
            this.javaPattern = Pattern.compile(javaPattern, javaFlags);
        } catch (PatternSyntaxException e) {
            throw invalid(pattern, flags, e);
        }
    }

    JsRegex(String pattern, String flags) {
        super(null, JsRegexPrototype.INSTANCE);
        this.pattern = pattern;
        this.flags = flags != null ? flags : "";
        for (int i = 0; i < this.flags.length(); i++) {
            char f = this.flags.charAt(i);
            if ("dgimsuvy".indexOf(f) == -1 || this.flags.indexOf(f) != i) {
                throw JsErrorException.syntaxError("Invalid flags supplied to RegExp constructor '" + this.flags + "'");
            }
        }
        this.global = this.flags.contains("g");
        this.sticky = this.flags.contains("y");
        this.groupNames = extractGroupNames(this.pattern);
        this.javaGroupNames = aliasGroupNames(this.groupNames, this.pattern, this.flags);
        int javaFlags = translateJsFlags(this.flags);
        try {
            String javaPattern = translateJsRegexToJava(this.pattern, this.flags.contains("u") || this.flags.contains("v"),
                    javaGroupNames);
            this.javaPattern = Pattern.compile(javaPattern, javaFlags);
        } catch (PatternSyntaxException e) {
            throw invalid(pattern, this.flags, e);
        }
    }

    private static JsErrorException invalid(String pattern, String flags, PatternSyntaxException e) {
        String desc = e.getDescription();
        if (desc.startsWith("Unclosed group")) {
            desc = "Unterminated group";
        } else if (desc.startsWith("Unclosed character class")) {
            desc = "Unterminated character class";
        } else if (desc.startsWith("Dangling meta character")) {
            desc = "Nothing to repeat";
        } else if (desc.startsWith("Unmatched closing ')'")) {
            desc = "Unmatched ')'";
        } else if (desc.startsWith("Illegal character range")) {
            desc = "Range out of order in character class";
        } else if (desc.startsWith("Illegal/unsupported escape")) {
            desc = "Invalid escape";
        }
        return JsErrorException.syntaxError("Invalid regular expression: /" + pattern + "/" + flags + ": " + desc);
    }

    // Scan a JS regex source for named-capture group names `(?<name>…)`,
    // in source order. Skips escaped parens (`\(`), character classes
    // (`[ … ]`, where `(` is literal), and the lookbehind cover forms
    // `(?<=` / `(?<!` which share the `(?<` prefix but bind no name.
    private static List<String> extractGroupNames(String p) {
        List<String> names = new ArrayList<>();
        boolean inClass = false;
        int n = p.length();
        for (int i = 0; i < n; i++) {
            char c = p.charAt(i);
            if (c == '\\') {
                i++; // skip the escaped char
                continue;
            }
            if (inClass) {
                if (c == ']') inClass = false;
                continue;
            }
            if (c == '[') {
                inClass = true;
                continue;
            }
            if (c == '(' && i + 2 < n && p.charAt(i + 1) == '?' && p.charAt(i + 2) == '<') {
                char d = i + 3 < n ? p.charAt(i + 3) : '\0';
                if (d != '=' && d != '!') {
                    int close = p.indexOf('>', i + 3);
                    if (close > i + 3) {
                        names.add(p.substring(i + 3, close));
                        i = close;
                    }
                }
            }
        }
        return names;
    }

    // A name spelled with a unicode escape is left to Java, which rejects it.
    private static Map<String, String> aliasGroupNames(List<String> names, String pattern, String flags) {
        if (names.isEmpty()) return Map.of();
        Map<String, String> aliases = new LinkedHashMap<>();
        Set<String> taken = new HashSet<>(names);
        int next = 0;
        for (String name : names) {
            if (aliases.containsKey(name)) continue;
            if (isJavaGroupName(name) || name.indexOf('\\') >= 0) {
                aliases.put(name, name);
                continue;
            }
            if (!isGroupName(name)) {
                throw JsErrorException.syntaxError("Invalid regular expression: /" + pattern + "/" + flags
                        + ": Invalid capture group name");
            }
            String alias;
            do {
                alias = "g" + next++;
            } while (!taken.add(alias));
            aliases.put(name, alias);
        }
        return aliases;
    }

    private static boolean isJavaGroupName(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
            if (!letter && (i == 0 || c < '0' || c > '9')) return false;
        }
        return true;
    }

    // RegExpIdentifierName (§22.2.1) without escapes: ID_Start, `$` or `_`, then
    // ID_Continue, `$`, ZWNJ or ZWJ. A lone surrogate is neither.
    private static boolean isGroupName(String name) {
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            boolean ok = cp == '$' || cp == '_' || (i == 0
                    ? Character.isUnicodeIdentifierStart(cp)
                    : cp == 0x200C || cp == 0x200D
                    || (Character.isUnicodeIdentifierPart(cp) && !Character.isIdentifierIgnorable(cp)));
            if (!ok) return false;
            i += Character.charCount(cp);
        }
        return true;
    }

    private String javaGroupName(String name) {
        return javaGroupNames.get(name);
    }

    // Spec §22.2.7.2 RegExpBuiltinExec: the match result's `groups` is an
    // OrdinaryObjectCreate(null) mapping each name to its capture (or
    // {@code undefined} when that group didn't participate), and is
    // {@code undefined} when the pattern declares no named groups. Returns
    // {@link Terms#UNDEFINED} in that case so callers can attach it
    // unconditionally as an own property.
    Object buildGroups(Matcher matcher) {
        if (groupNames.isEmpty()) {
            return Terms.UNDEFINED;
        }
        JsObject groups = new JsObject();
        groups.setPrototype(null);
        for (String name : groupNames) {
            String g = matcher.group(javaGroupName(name));
            groups.putMember(name, g != null ? g : Terms.UNDEFINED);
        }
        return groups;
    }

    // Inside a JS character class `[` and `&` are literal, where Java reads a nested class and `&&`
    // intersection; `[^]` matches any character and `[]` none (§22.2.1).
    static String translateJsRegexToJava(String jsPattern, boolean unicode, Map<String, String> groupAliases) {
        if (jsPattern.indexOf('[') < 0 && jsPattern.indexOf("\\0") < 0 && jsPattern.indexOf('{') < 0
                && groupAliases.isEmpty()) {
            return jsPattern;
        }
        int n = jsPattern.length();
        StringBuilder sb = new StringBuilder(n + 8);
        boolean inClass = false;
        for (int i = 0; i < n; i++) {
            char c = jsPattern.charAt(i);
            if (c == '\\' && i + 1 < n) {
                char e = jsPattern.charAt(++i);
                if (e == '0' && (i + 1 == n || jsPattern.charAt(i + 1) < '0' || jsPattern.charAt(i + 1) > '7')) {
                    // NUL (§22.2.2.9 CharacterEscape); Java reads a lone \0 as a broken octal
                    // escape. \0 with an octal digit after it is Annex B octal in both.
                    sb.append("\\x00");
                } else if ((e == 'p' || e == 'P' || e == 'u' && unicode) && i + 1 < n && jsPattern.charAt(i + 1) == '{') {
                    int close = jsPattern.indexOf('}', i + 1); // a property or code point escape keeps its braces
                    int end = close < 0 ? n : close + 1;
                    sb.append(c).append(e == 'u' ? 'x' : e).append(jsPattern, i + 1, end);
                    i = end - 1;
                } else if (inClass && e == 'b') {
                    sb.append("\\x08"); // ClassEscape `\b` is backspace; Java has no such escape
                } else if (e == 'k' && !inClass && !groupAliases.isEmpty()) {
                    // with named groups `\k` must name a declared one: checked against the
                    // JS names, so a reference spelled like a generated alias cannot resolve
                    int close = jsPattern.startsWith("<", i + 1) ? jsPattern.indexOf('>', i + 2) : -1;
                    String alias = close < 0 ? null : groupAliases.get(jsPattern.substring(i + 2, close));
                    if (alias == null) {
                        throw new PatternSyntaxException("Invalid named capture referenced", jsPattern, i - 1);
                    }
                    sb.append("\\k<").append(alias).append('>');
                    i = close;
                } else {
                    sb.append(c).append(e);
                }
            } else if (!inClass && c == '[') {
                if (jsPattern.startsWith("[^]", i)) {
                    sb.append("[\\s\\S]");
                    i += 2;
                } else if (jsPattern.startsWith("[]", i)) {
                    sb.append("(?!)");
                    i += 1;
                } else {
                    inClass = true;
                    sb.append(c);
                    if (i + 1 < n && jsPattern.charAt(i + 1) == '^') {
                        sb.append('^');
                        i++;
                    }
                }
            } else if (!inClass && c == '(' && !groupAliases.isEmpty() && jsPattern.startsWith("?<", i + 1)) {
                int close = jsPattern.indexOf('>', i + 3);
                String alias = close < 0 ? null : groupAliases.get(jsPattern.substring(i + 3, close));
                if (alias != null) {
                    sb.append("(?<").append(alias).append('>');
                    i = close;
                } else {
                    sb.append(c); // lookbehind `(?<=` / `(?<!`
                }
            } else if (inClass && c == ']') {
                inClass = false;
                sb.append(c);
            } else if (inClass && (c == '[' || c == '&')) {
                sb.append('\\').append(c);
            } else if (!unicode && !inClass && c == '{' && !isQuantifier(jsPattern, i)) {
                sb.append("\\{"); // Annex B: a brace that does not open a quantifier is literal
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isQuantifier(String p, int open) {
        int i = open + 1;
        int n = p.length();
        int digits = 0;
        while (i < n && Character.isDigit(p.charAt(i))) {
            i++;
            digits++;
        }
        if (digits == 0) {
            return false;
        }
        if (i < n && p.charAt(i) == ',') {
            i++;
            while (i < n && Character.isDigit(p.charAt(i))) {
                i++;
            }
        }
        return i < n && p.charAt(i) == '}';
    }

    private static int translateJsFlags(String flags) {
        int javaFlags = 0;
        if (flags.contains("i")) {
            javaFlags |= Pattern.CASE_INSENSITIVE;
        }
        if (flags.contains("m")) {
            javaFlags |= Pattern.MULTILINE;
        }
        // The "s" flag (dotall) makes "." match newline characters
        if (flags.contains("s")) {
            javaFlags |= Pattern.DOTALL;
        }
        return javaFlags;
    }

    /**
     * Spec §22.2.7.2 RegExpBuiltinExec, matching half: {@code g} and {@code y}
     * both start at {@code lastIndex} and advance it past the match; {@code y}
     * additionally fails unless the match starts exactly at {@code lastIndex}.
     * A miss (or an out-of-range {@code lastIndex}) resets it to 0 and returns
     * null. Without either flag {@code lastIndex} is neither read nor written.
     */
    private Matcher matchFrom(String str) {
        Matcher matcher = javaPattern.matcher(str);
        if (!global && !sticky) {
            return matcher.find() ? matcher : null;
        }
        int start = lastIndex;
        if (start < 0 || start > str.length() || !matcher.find(start)
                || (sticky && matcher.start() != start)) {
            lastIndex = 0;
            return null;
        }
        lastIndex = matcher.end();
        return matcher;
    }

    public boolean test(String str) {
        return matchFrom(str) != null;
    }

    public String replace(String str, String replacement) {
        Matcher matcher = javaPattern.matcher(str);
        StringBuilder result = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            result.append(str, last, matcher.start());
            // Spec §22.1.3.18 GetSubstitution form — NOT Java's
            // Matcher.appendReplacement form. JS treats $1..$99 / $& / $` /
            // $' / $<name> / $$ specially; an unrecognized `$X` is the
            // literal two chars. Java's appendReplacement throws
            // "Illegal group reference" for the same input. Do the walk
            // explicitly so Java semantics never leak through.
            appendSubstitution(result, replacement, str, matcher.start(), matcher.end(), matcher, this);
            last = matcher.end();
            if (!global) {
                if (sticky) lastIndex = last;
                break;
            }
        }
        if (global) {
            resetLastIndex();
        }
        result.append(str, last, str.length());
        return result.toString();
    }

    // GetSubstitution for a string pattern: no captures, so only $$ $& $` $' are special.
    static void appendSubstitution(StringBuilder out, String tmpl, String input, int start, int end) {
        appendSubstitution(out, tmpl, input, start, end, null, null);
    }

    // Spec §22.1.3.18 GetSubstitution for the match input[start, end).
    // {@code captures} are the matcher's groups 1..N; a string pattern passes
    // no matcher and no regex, so `$n` stays literal, as does `$<` when there
    // are no named groups. Walks the replacement template and emits literal
    // text mixed with substitution slices.
    private static void appendSubstitution(StringBuilder out, String tmpl, String input, int start, int end,
                                           Matcher matcher, JsRegex regex) {
        int n = tmpl.length();
        // past the last `>` no `$<` can close: literal without a search, which keeps the walk linear
        int lastClose = regex == null || regex.groupNames.isEmpty() ? -1 : tmpl.lastIndexOf('>');
        for (int i = 0; i < n; i++) {
            char c = tmpl.charAt(i);
            if (c != '$' || i + 1 >= n) {
                out.append(c);
                continue;
            }
            char next = tmpl.charAt(i + 1);
            switch (next) {
                case '$' -> { out.append('$'); i++; }
                case '&' -> { out.append(input, start, end); i++; }
                case '`' -> { out.append(input, 0, start); i++; }
                case '\'' -> { out.append(input, end, input.length()); i++; }
                case '<' -> {
                    if (i + 2 > lastClose) { out.append(c); continue; }
                    int close = tmpl.indexOf('>', i + 2);
                    String name = tmpl.substring(i + 2, close);
                    // no such named group: the empty string
                    String g = regex.groupNames.contains(name) ? matcher.group(regex.javaGroupName(name)) : null;
                    if (g != null) out.append(g);
                    i = close;
                }
                default -> {
                    if (matcher == null || next < '0' || next > '9') {
                        out.append(c);
                        continue;
                    }
                    int total = matcher.groupCount();
                    int idx = next - '0';
                    int consumed = 1;
                    // Try a two-digit reference if (a) the second char is a
                    // digit AND (b) the resulting index is a valid group.
                    // Otherwise fall back to the single-digit form. Spec
                    // §22.1.3.18 step 11.
                    if (i + 2 < n) {
                        char nn = tmpl.charAt(i + 2);
                        if (nn >= '0' && nn <= '9') {
                            int two = idx * 10 + (nn - '0');
                            if (two >= 1 && two <= total) {
                                idx = two;
                                consumed = 2;
                            }
                        }
                    }
                    if (idx == 0 || idx > total) {
                        // $0 or out-of-range — JS leaves as literal.
                        out.append(c);
                        continue;
                    }
                    String g = matcher.group(idx);
                    if (g != null) out.append(g);
                    i += consumed;
                }
            }
        }
    }

    // Spec §22.2.5.7 String.prototype.match dispatch:
    //  - global: array of every match (group(0) per match), length-only;
    //    null when no match.
    //  - non-global: same shape as exec — array of [match, ...captures] with
    //    {@code index} and {@code input} attached as named properties.
    public Object match(String str) {
        if (global) {
            // Spec §22.2.6.8: lastIndex is zeroed, then RegExpExec is repeated
            // until it returns null — which routes `gy` through the anchored
            // path too. A zero-length match needs the explicit
            // AdvanceStringIndex bump or the loop never terminates.
            resetLastIndex();
            List<Object> matches = new ArrayList<>();
            Matcher matcher;
            while ((matcher = matchFrom(str)) != null) {
                matches.add(matcher.group(0));
                if (matcher.end() == matcher.start()) {
                    lastIndex = matcher.end() + 1;
                    if (lastIndex > str.length()) {
                        resetLastIndex();
                        break;
                    }
                }
            }
            if (matches.isEmpty()) return null;
            return new JsArray(matches);
        }
        return exec(str);
    }

    public int search(String str) {
        Matcher matcher = javaPattern.matcher(str);
        if (matcher.find()) {
            return matcher.start();
        }
        return -1;
    }

    JsArray exec(String str) {
        Matcher matcher = matchFrom(str);
        if (matcher == null) {
            return null;
        }
        // create result array with match and capture groups
        List<Object> matches = new ArrayList<>();
        matches.add(matcher.group(0)); // Full match
        // Spec §22.2.5.2.2: a capture group that didn't participate in the
        // match resolves to {@code undefined}, not the empty string.
        for (int i = 1; i <= matcher.groupCount(); i++) {
            String group = matcher.group(i);
            matches.add(group != null ? group : Terms.UNDEFINED);
        }
        // Create array with index and input properties
        JsArray result = new JsArray(matches);
        result.putMember("index", matcher.start());
        result.putMember("input", str);
        result.putMember("groups", buildGroups(matcher));
        return result;
    }

    @Override
    public String toString() {
        return "/" + pattern + "/" + flags;
    }

    // Spec §22.2.6: source / flags / global / ignoreCase / multiline /
    // dotAll / sticky / unicode are accessor getters on RegExp.prototype,
    // NOT own properties of instances. Only {@code lastIndex} is an own
    // data property of the instance per spec §22.2.7.1
    // ({@code [[Writable]]: true, [[Enumerable]]: false,
    // [[Configurable]]: false}).
    @Override
    protected Object resolveOwnIntrinsic(String name) {
        return "lastIndex".equals(name) ? lastIndex : null;
    }

    // Spec §22.2.7.1: {@code lastIndex} is a writable own data property.
    // Without this override, {@code re.lastIndex = 12} would land in
    // {@link JsObject#props} (a fresh DataSlot) while {@link #exec}
    // continues to read the {@code lastIndex} field — so global-flag exec
    // ignores user-set positions. Route through {@link Terms#objectToNumber}
    // to coerce non-Number assignments per spec ToInteger semantics.
    // JS assignment (`re.lastIndex = 12`) enters through the 4-arg overload
    // (PropertyAccess.setByName); without this the write lands in props and
    // shadows the field that exec consults.
    @Override
    public void putMember(String name, Object value, CoreContext ctx, boolean strict) {
        if ("lastIndex".equals(name)) {
            putMember(name, value);
            return;
        }
        super.putMember(name, value, ctx, strict);
    }

    @Override
    public void putMember(String name, Object value) {
        if ("lastIndex".equals(name)) {
            double d = Terms.objectToNumber(value).doubleValue();
            if (Double.isNaN(d)) {
                this.lastIndex = 0;
            } else if (d > Integer.MAX_VALUE) {
                this.lastIndex = Integer.MAX_VALUE;
            } else if (d < Integer.MIN_VALUE) {
                this.lastIndex = Integer.MIN_VALUE;
            } else {
                this.lastIndex = (int) d;
            }
            return;
        }
        super.putMember(name, value);
    }

    private static final List<String> INTRINSIC_NAMES = List.of("lastIndex");

    @Override
    protected Iterable<String> ownIntrinsicNames() {
        return INTRINSIC_NAMES;
    }

}
