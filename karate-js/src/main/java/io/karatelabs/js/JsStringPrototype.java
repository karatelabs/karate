/*
 * The MIT License
 *
 * Copyright 2024 Karate Labs Inc.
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;

/**
 * Singleton prototype for String instances. Methods wrapped via
 * {@link Prototype#method(String, int, JsCallable)} for spec
 * {@code length}+{@code name}; the base class caches wrapped instances
 * per-Engine.
 * <p>
 * Every method opens with {@link #thisString} — spec
 * {@code RequireObjectCoercible(this)} + {@code ToString(this)}. Arg coercion
 * goes through {@link #argString} (string args) or {@link #argInt} (integer
 * args) so {@code "x".indexOf(undefined)}, {@code "x".charAt({})}, etc. land
 * on the spec ToString / ToInteger pipeline rather than blowing up with a
 * {@code ClassCastException}.
 */
class JsStringPrototype extends Prototype {

    static final JsStringPrototype INSTANCE = new JsStringPrototype();

    private JsStringPrototype() {
        super(JsObjectPrototype.INSTANCE);
        install("indexOf", 1, this::indexOf);
        install("startsWith", 1, this::startsWith);
        install("getBytes", 0, this::getBytes);
        install("split", 2, this::split);
        install("charAt", 1, this::charAt);
        install("charCodeAt", 1, this::charCodeAt);
        install("codePointAt", 1, this::codePointAt);
        install("concat", 1, this::concat);
        install("endsWith", 1, this::endsWith);
        install("includes", 1, this::includes);
        install("lastIndexOf", 1, this::lastIndexOf);
        install("padEnd", 1, this::padEnd);
        install("padStart", 1, this::padStart);
        install("repeat", 1, this::repeat);
        install("slice", 2, this::slice);
        install("substring", 2, this::substring);
        install("substr", 2, this::substr);
        install("toLowerCase", 0, this::toLowerCase);
        install("toUpperCase", 0, this::toUpperCase);
        install("trim", 0, this::trim);
        // trimLeft / trimRight are spec aliases of trimStart / trimEnd, but
        // each must report its own name (see name.js tests).
        install("trimStart", 0, this::trimStart);
        install("trimLeft", 0, this::trimStart);
        install("trimEnd", 0, this::trimEnd);
        install("trimRight", 0, this::trimEnd);
        install("replace", 2, this::replace);
        install("replaceAll", 2, this::replaceAll);
        install("match", 1, this::match);
        install("matchAll", 1, this::matchAll);
        install("search", 1, this::search);
        install("valueOf", 0, this::valueOf);
        install("toLocaleLowerCase", 0, this::toLocaleLowerCase);
        install("toLocaleUpperCase", 0, this::toLocaleUpperCase);
        install("at", 1, this::at);
        install("toString", 0, this::valueOf);
        install("normalize", 0, this::normalize);
        install("localeCompare", 1, this::localeCompare);
        install(IterUtils.SYMBOL_ITERATOR, 0, IterUtils.SYMBOL_ITERATOR_METHOD);
    }

    // Spec preamble for every String.prototype.* method:
    //   1. RequireObjectCoercible(this) — null / undefined throws TypeError.
    //   2. ToString(this) — primitive fast paths, fall through to the full
    //      ToPrimitive-then-ToString pipeline so a host with a JS toString
    //      returns the user's string, not "[object Object]".
    private static String thisString(Context context, String methodName) {
        Object thisObj = context.getThisObject();
        Terms.requireObjectCoercible(thisObj, "String.prototype." + methodName);
        if (thisObj instanceof JsString js) return js.text;
        if (thisObj instanceof String s) return s;
        return Terms.toStringCoerce(thisObj, context instanceof CoreContext cc ? cc : null);
    }

    // Spec ToString for an argument. No RequireObjectCoercible — args[k] of
    // undefined is legal (coerces to "undefined"); only `this` is gated.
    private static String argString(Object[] args, int idx, Context context) {
        Object arg = idx < args.length ? args[idx] : Terms.UNDEFINED;
        if (arg instanceof String s) return s;
        if (arg instanceof JsString js) return js.text;
        return Terms.toStringCoerce(arg, context instanceof CoreContext cc ? cc : null);
    }

    // Spec ToIntegerOrInfinity-then-clamp helper for integer arguments: an object
    // converts through its valueOf / toString. One that throws leaves the error
    // pending on the context, and whatever the method then returns is discarded.
    private static int argInt(Object[] args, int idx, int defaultValue, Context context) {
        if (idx >= args.length) return defaultValue;
        Object arg = args[idx];
        if (arg == null || arg == Terms.UNDEFINED) return defaultValue;
        double d = argNumber(arg, context);
        if (Double.isNaN(d)) return 0;
        if (d > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (d < Integer.MIN_VALUE) return Integer.MIN_VALUE;
        return (int) d;
    }

    private static double argNumber(Object arg, Context context) {
        if (arg instanceof Number n) return n.doubleValue();
        CoreContext cc = context instanceof CoreContext c ? c : null;
        if (cc != null && cc.isError()) return Double.NaN; // an argument before this one threw
        return Terms.toNumberCoerce(arg, cc).doubleValue();
    }

    // Instance methods

    private Object indexOf(Context context, Object[] args) {
        String s = thisString(context, "indexOf");
        String search = argString(args, 0, context);
        int from = argInt(args, 1, 0, context);
        return s.indexOf(search, from);
    }

    private Object startsWith(Context context, Object[] args) {
        String s = thisString(context, "startsWith");
        String search = argString(args, 0, context);
        int from = Math.max(0, Math.min(argInt(args, 1, 0, context), s.length()));
        return s.startsWith(search, from);
    }

    private Object getBytes(Context context, Object[] args) {
        return thisString(context, "getBytes").getBytes(StandardCharsets.UTF_8);
    }

    private Object split(Context context, Object[] args) {
        String s = thisString(context, "split");
        // JS semantics:
        //   str.split() / str.split(undefined) → [str]
        //   str.split('') → each char as element
        //   str.split(sep) → literal match on sep (NOT a regex)
        //   str.split(/re/) → regex match
        //   limit (arg[1]) if provided truncates the result
        if (args.length == 0 || args[0] == null || args[0] == Terms.UNDEFINED) {
            JsArray single = new JsArray(new ArrayList<>(1));
            single.list.add(s);
            return single;
        }
        // lim is ToUint32(limit) — `'a,b'.split(',', -1)` keeps everything.
        long limit = -1; // -1 = unlimited
        if (args.length > 1 && args[1] != null && args[1] != Terms.UNDEFINED) {
            limit = Terms.toUint32(args[1]);
            if (limit == 0) return new JsArray(new ArrayList<>());
        }
        if (args[0] instanceof JsRegex regex) {
            return regexSplit(s, regex, limit);
        }
        String sep = argString(args, 0, context);
        if (sep.isEmpty()) {
            int capped = limit < 0 ? s.length() : (int) Math.min(limit, s.length());
            List<Object> result = new ArrayList<>(capped);
            for (int i = 0; i < capped; i++) {
                result.add(String.valueOf(s.charAt(i)));
            }
            return new JsArray(result);
        }
        List<String> parts = new ArrayList<>();
        int from = 0;
        for (int at = s.indexOf(sep); at >= 0; at = s.indexOf(sep, from)) {
            parts.add(s.substring(from, at));
            from = at + sep.length();
        }
        parts.add(s.substring(from));
        int take = (limit >= 0 && parts.size() > limit) ? (int) limit : parts.size();
        List<Object> result = new ArrayList<>(take);
        for (int i = 0; i < take; i++) result.add(parts.get(i));
        return new JsArray(result);
    }

    /**
     * Spec §22.2.6.14 {@code RegExp.prototype[@@split]}. Java's
     * {@code Pattern.split} is not usable here: it drops the capture groups,
     * which the spec interleaves into the result
     * ({@code 'a1b2c'.split(/(\d)/)} → {@code ['a','1','b','2','c']}).
     * <p>
     * The walk is the spec's own: advance {@code q} one position at a time,
     * attempting an ANCHORED match there (the spec clones the regex with the
     * {@code y} flag; here that is a region + {@code lookingAt}, with
     * transparent non-anchoring bounds so {@code ^} / {@code $} / lookbehind
     * still see the whole input). The receiver's {@code lastIndex} is never
     * read or written — a {@code /g} separator splits identically.
     */
    private static Object regexSplit(String s, JsRegex regex, long limit) {
        List<Object> result = new ArrayList<>();
        Matcher matcher = regex.javaPattern.matcher(s);
        matcher.useTransparentBounds(true);
        matcher.useAnchoringBounds(false);
        int size = s.length();
        if (size == 0) {
            // An empty input yields [] when the separator matches it, [''] otherwise.
            if (!matchAt(matcher, s, 0)) result.add(s);
            return new JsArray(result);
        }
        boolean unicode = regex.flags.indexOf('u') >= 0;
        int p = 0;
        int q = 0;
        while (q < size) {
            if (!matchAt(matcher, s, q)) {
                q = advanceStringIndex(s, q, unicode);
                continue;
            }
            int e = Math.min(matcher.end(), size);
            if (e == p) {
                q = advanceStringIndex(s, q, unicode);
                continue;
            }
            result.add(s.substring(p, q));
            if (result.size() == limit) return new JsArray(result);
            p = e;
            for (int i = 1; i <= matcher.groupCount(); i++) {
                String group = matcher.group(i);
                result.add(group != null ? group : Terms.UNDEFINED);
                if (result.size() == limit) return new JsArray(result);
            }
            q = p;
        }
        result.add(s.substring(p, size));
        return new JsArray(result);
    }

    private static boolean matchAt(Matcher matcher, String s, int q) {
        matcher.region(q, s.length());
        return matcher.lookingAt();
    }

    private Object charAt(Context context, Object[] args) {
        String s = thisString(context, "charAt");
        int index = argInt(args, 0, 0, context);
        if (index < 0 || index >= s.length()) {
            return "";
        }
        return String.valueOf(s.charAt(index));
    }

    private Object charCodeAt(Context context, Object[] args) {
        String s = thisString(context, "charCodeAt");
        int index = argInt(args, 0, 0, context);
        if (index < 0 || index >= s.length()) {
            return Double.NaN;
        }
        return (int) s.charAt(index);
    }

    private Object codePointAt(Context context, Object[] args) {
        String s = thisString(context, "codePointAt");
        int index = argInt(args, 0, 0, context);
        if (index < 0 || index >= s.length()) {
            return Terms.UNDEFINED;
        }
        return s.codePointAt(index);
    }

    private Object concat(Context context, Object[] args) {
        String s = thisString(context, "concat");
        StringBuilder sb = new StringBuilder(s);
        for (int i = 0; i < args.length; i++) {
            sb.append(argString(args, i, context));
        }
        return sb.toString();
    }

    private Object endsWith(Context context, Object[] args) {
        String s = thisString(context, "endsWith");
        String search = argString(args, 0, context);
        if (args.length > 1 && args[1] != null && args[1] != Terms.UNDEFINED) {
            // spec clamps endPosition into [0, length] — a negative one is an
            // empty prefix, not a Java substring error
            int endPosition = Math.max(0, Math.min(argInt(args, 1, s.length(), context), s.length()));
            return s.substring(0, endPosition).endsWith(search);
        }
        return s.endsWith(search);
    }

    private Object includes(Context context, Object[] args) {
        String s = thisString(context, "includes");
        String search = argString(args, 0, context);
        int from = argInt(args, 1, 0, context);
        return s.indexOf(search, from) >= 0;
    }

    private Object lastIndexOf(Context context, Object[] args) {
        String s = thisString(context, "lastIndexOf");
        String search = argString(args, 0, context);
        if (args.length > 1 && args[1] != null && args[1] != Terms.UNDEFINED) {
            // spec reads a NaN position as +Infinity here, not as 0
            double d = argNumber(args[1], context);
            int from = Double.isNaN(d) ? s.length() : (int) Math.max(0, Math.min(d, s.length()));
            return s.lastIndexOf(search, from);
        }
        return s.lastIndexOf(search);
    }

    private Object padEnd(Context context, Object[] args) {
        String s = thisString(context, "padEnd");
        int targetLength = argInt(args, 0, 0, context);
        // before the filler converts: nothing to pad, or a length that threw
        if (s.length() >= targetLength || context instanceof CoreContext cc && cc.isError()) {
            return s;
        }
        String padString = (args.length > 1 && args[1] != Terms.UNDEFINED) ? argString(args, 1, context) : " ";
        if (padString.isEmpty()) {
            return s;
        }
        int padLength = targetLength - s.length();
        StringBuilder sb = new StringBuilder(s);
        for (int i = 0; i < padLength; i++) {
            sb.append(padString.charAt(i % padString.length()));
        }
        return sb.toString();
    }

    private Object padStart(Context context, Object[] args) {
        String s = thisString(context, "padStart");
        int targetLength = argInt(args, 0, 0, context);
        // before the filler converts: nothing to pad, or a length that threw
        if (s.length() >= targetLength || context instanceof CoreContext cc && cc.isError()) {
            return s;
        }
        String padString = (args.length > 1 && args[1] != Terms.UNDEFINED) ? argString(args, 1, context) : " ";
        if (padString.isEmpty()) {
            return s;
        }
        int padLength = targetLength - s.length();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < padLength; i++) {
            sb.append(padString.charAt(i % padString.length()));
        }
        sb.append(s);
        return sb.toString();
    }

    private Object repeat(Context context, Object[] args) {
        String s = thisString(context, "repeat");
        // Spec: ToIntegerOrInfinity, then RangeError if < 0 or +Infinity.
        // We only carry double precision through argInt; check the original
        // numeric for the -0 / +Infinity edge before clamping.
        if (args.length == 0 || args[0] == null || args[0] == Terms.UNDEFINED) return "";
        double d = argNumber(args[0], context);
        if (Double.isNaN(d)) return "";
        if (d <= -1 || Double.isInfinite(d)) {
            throw JsErrorException.rangeError("Invalid count value: " + Terms.toStringCoerce(args[0], null));
        }
        int count = (int) d;
        return s.repeat(count);
    }

    private Object slice(Context context, Object[] args) {
        String s = thisString(context, "slice");
        int beginIndex = argInt(args, 0, 0, context);
        int endIndex = (args.length > 1 && args[1] != Terms.UNDEFINED) ? argInt(args, 1, s.length(), context) : s.length();
        // handle negative indices
        if (beginIndex < 0) beginIndex = Math.max(s.length() + beginIndex, 0);
        if (endIndex < 0) endIndex = Math.max(s.length() + endIndex, 0);
        // ensure proper range
        beginIndex = Math.min(beginIndex, s.length());
        endIndex = Math.min(endIndex, s.length());
        if (beginIndex >= endIndex) return "";
        return s.substring(beginIndex, endIndex);
    }

    private Object substring(Context context, Object[] args) {
        String s = thisString(context, "substring");
        int beginIndex = argInt(args, 0, 0, context);
        int endIndex = (args.length > 1 && args[1] != Terms.UNDEFINED) ? argInt(args, 1, s.length(), context) : s.length();
        // ensure indices within bounds
        beginIndex = Math.min(Math.max(beginIndex, 0), s.length());
        endIndex = Math.min(Math.max(endIndex, 0), s.length());
        // swap if beginIndex > endIndex (per JS spec)
        if (beginIndex > endIndex) {
            int temp = beginIndex;
            beginIndex = endIndex;
            endIndex = temp;
        }
        return s.substring(beginIndex, endIndex);
    }

    // Annex B §B.2.2.1 — legacy String.prototype.substr(start, length).
    // Kept for v1 parity: widely used in older test suites
    // (e.g. `id.substr(-4)`), and modern engines still expose it.
    //   - Negative `start` → max(len + start, 0).
    //   - `length` defaults to len - start, clamped to [0, len - start].
    //   - `length <= 0` (or NaN) returns "".
    private Object substr(Context context, Object[] args) {
        String s = thisString(context, "substr");
        int len = s.length();
        int start = argInt(args, 0, 0, context);
        if (start < 0) start = Math.max(len + start, 0);
        if (start >= len) return "";
        int defaultLength = len - start;
        int length;
        if (args.length > 1 && args[1] != null && args[1] != Terms.UNDEFINED) {
            length = argInt(args, 1, defaultLength, context);
        } else {
            length = defaultLength;
        }
        if (length <= 0) return "";
        int end = start + Math.min(length, defaultLength);
        return s.substring(start, end);
    }

    // Locale.ROOT: the spec's mapping is locale-independent, and a Turkish default locale would
    // turn 'TITLE' into 'tıtle'. The toLocale* pair below keep the default locale.
    private Object toLowerCase(Context context, Object[] args) {
        return thisString(context, "toLowerCase").toLowerCase(Locale.ROOT);
    }

    private Object toUpperCase(Context context, Object[] args) {
        return thisString(context, "toUpperCase").toUpperCase(Locale.ROOT);
    }

    private Object toLocaleLowerCase(Context context, Object[] args) {
        return thisString(context, "toLocaleLowerCase").toLowerCase();
    }

    private Object toLocaleUpperCase(Context context, Object[] args) {
        return thisString(context, "toLocaleUpperCase").toUpperCase();
    }

    private Object trim(Context context, Object[] args) {
        return trimSpec(thisString(context, "trim"), true, true);
    }

    private Object trimStart(Context context, Object[] args) {
        return trimSpec(thisString(context, "trimStart"), true, false);
    }

    private Object trimEnd(Context context, Object[] args) {
        return trimSpec(thisString(context, "trimEnd"), false, true);
    }

    // Spec §22.1.3.31 trim / .31.1 trimStart / .31.2 trimEnd: strip
    // {@code WhiteSpace} ∪ {@code LineTerminator} per §11.2/11.3. Java's
    // {@code String.trim} only handles ASCII <= U+0020; {@code \s} misses
    // NBSP / ZWNBSP / U+1680 / U+2000–200A / U+2028 / U+2029 / U+202F /
    // U+205F / U+3000. Walk codepoints and consult {@link #isJsWhitespace}.
    private static String trimSpec(String s, boolean leading, boolean trailing) {
        int len = s.length();
        int start = 0, end = len;
        if (leading) {
            while (start < end) {
                int cp = s.codePointAt(start);
                if (!isJsWhitespace(cp)) break;
                start += Character.charCount(cp);
            }
        }
        if (trailing) {
            while (end > start) {
                int cp = s.codePointBefore(end);
                if (!isJsWhitespace(cp)) break;
                end -= Character.charCount(cp);
            }
        }
        return (start == 0 && end == len) ? s : s.substring(start, end);
    }

    // JS WhiteSpace ∪ LineTerminator. Listed code points are explicit per
    // spec; the Zs fallback catches the rest of the Space_Separator block
    // (U+1680, U+2000–U+200A, U+202F, U+205F, U+3000). U+180E is *not*
    // included — reclassified out of Zs in Unicode 6.3 (test262 u180e.js).
    private static boolean isJsWhitespace(int c) {
        return c == 0x09 || c == 0x0B || c == 0x0C || c == 0x20
                || c == 0xA0 || c == 0xFEFF
                || c == 0x0A || c == 0x0D || c == 0x2028 || c == 0x2029
                || (c >= 0x1680 && Character.getType(c) == Character.SPACE_SEPARATOR);
    }

    private Object replace(Context context, Object[] args) {
        String s = thisString(context, "replace");
        Object search = args.length > 0 ? args[0] : Terms.UNDEFINED;
        Object replacement = args.length > 1 ? args[1] : Terms.UNDEFINED;
        if (search instanceof JsRegex regex) {
            if (replacement instanceof JsCallable fn) {
                return regexReplace(s, regex, fn, context, regex.global);
            }
            return regex.replace(s, argString(args, 1, context));
        }
        String searchStr = argString(args, 0, context);
        String replaceStr = replacement instanceof JsCallable ? null : argString(args, 1, context);
        int idx = s.indexOf(searchStr);
        if (idx < 0) return s;
        StringBuilder sb = new StringBuilder(s.length()).append(s, 0, idx);
        appendStringReplacement(sb, s, searchStr, idx, replacement, replaceStr, context);
        return sb.append(s, idx + searchStr.length(), s.length()).toString();
    }

    // The replacement for one match of a string pattern: a function's result
    // coerced to string, or the template through GetSubstitution.
    private static void appendStringReplacement(StringBuilder sb, String s, String searchStr, int idx,
                                                Object replacement, String replaceStr, Context context) {
        if (replaceStr == null) {
            Object r = Interpreter.call((JsCallable) replacement, context, new Object[]{searchStr, idx, s});
            sb.append(Terms.toStringCoerce(r, context instanceof CoreContext cc ? cc : null));
        } else {
            JsRegex.appendSubstitution(sb, replaceStr, s, idx, idx + searchStr.length());
        }
    }

    private Object replaceAll(Context context, Object[] args) {
        String s = thisString(context, "replaceAll");
        Object search = args.length > 0 ? args[0] : Terms.UNDEFINED;
        Object replacement = args.length > 1 ? args[1] : Terms.UNDEFINED;
        if (search instanceof JsRegex regex) {
            if (!regex.global) {
                throw JsErrorException.typeError("String.prototype.replaceAll called with a non-global RegExp argument");
            }
            if (replacement instanceof JsCallable fn) {
                return regexReplace(s, regex, fn, context, true);
            }
            return regex.replace(s, argString(args, 1, context));
        }
        String searchStr = argString(args, 0, context);
        String replaceStr = replacement instanceof JsCallable ? null : argString(args, 1, context);
        // Spec §22.1.3.20: matches are non-overlapping, left to right; an empty
        // search matches at every position, the start and the end included.
        int advance = Math.max(1, searchStr.length());
        StringBuilder sb = new StringBuilder(s.length());
        int end = 0;
        for (int idx = s.indexOf(searchStr); idx >= 0;
             idx = idx + advance > s.length() ? -1 : s.indexOf(searchStr, idx + advance)) {
            sb.append(s, end, idx);
            appendStringReplacement(sb, s, searchStr, idx, replacement, replaceStr, context);
            end = idx + searchStr.length();
        }
        return sb.append(s, end, s.length()).toString();
    }

    // Spec §22.1.3.18 — for each match: call fn(match, p1...pN, offset, string)
    // — plus a trailing {@code groups} object when the pattern has named
    // captures — coerce result to string, splice in. {@code global=false}
    // stops after the first hit. Local to JsStringPrototype because JsRegex
    // shouldn't depend on JsCallable / Context.
    private static String regexReplace(String s, JsRegex regex, JsCallable fn, Context context, boolean global) {
        if (global) {
            // @@replace: global matching starts from 0 and leaves lastIndex at 0
            regex.resetLastIndex();
        }
        java.util.regex.Matcher m = regex.javaPattern.matcher(s);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        CoreContext cc = context instanceof CoreContext c ? c : null;
        boolean hasNamed = !regex.groupNames.isEmpty();
        while (m.find()) {
            sb.append(s, last, m.start());
            int groups = m.groupCount();
            Object[] callArgs = new Object[groups + 3 + (hasNamed ? 1 : 0)];
            callArgs[0] = m.group(0);
            for (int i = 1; i <= groups; i++) {
                String g = m.group(i);
                callArgs[i] = g != null ? g : Terms.UNDEFINED;
            }
            callArgs[groups + 1] = m.start();
            callArgs[groups + 2] = s;
            if (hasNamed) {
                callArgs[groups + 3] = regex.buildGroups(m);
            }
            Object r = Interpreter.call(fn, context, callArgs);
            sb.append(Terms.toStringCoerce(r, cc));
            last = m.end();
            if (!global) break;
        }
        sb.append(s, last, s.length());
        return sb.toString();
    }

    private Object match(Context context, Object[] args) {
        String s = thisString(context, "match");
        if (args.length == 0 || args[0] == null || args[0] == Terms.UNDEFINED) {
            return List.of("");
        }
        JsRegex regex = (args[0] instanceof JsRegex r) ? r : new JsRegex(argString(args, 0, context));
        return regex.match(s);
    }

    private Object matchAll(Context context, Object[] args) {
        String s = thisString(context, "matchAll");
        // Spec: if regexp is a RegExp object, it must have the global flag.
        // Otherwise we coerce to a global RegExp (string-source patterns are auto-g).
        final JsRegex regex;
        if (args.length == 0 || args[0] == null || args[0] == Terms.UNDEFINED) {
            regex = new JsRegex("", "g");
        } else if (args[0] instanceof JsRegex r) {
            if (!r.global) {
                throw JsErrorException.typeError("String.prototype.matchAll called with a non-global RegExp argument");
            }
            regex = r;
        } else {
            regex = new JsRegex(argString(args, 0, context), "g");
        }
        java.util.regex.Matcher matcher = regex.javaPattern.matcher(s);
        JsIterator iter = new JsIterator() {
            boolean fetched;
            boolean done;
            JsArray pending;
            // §22.2.6.9 @@matchAll clones the receiver's matching state: start
            // from its current lastIndex, keep position iterator-local (the
            // original regex is never mutated), honor sticky anchoring.
            final boolean unicode = regex.flags.indexOf('u') >= 0;
            int nextIndex = regex.currentLastIndex();

            private void fetch() {
                if (fetched || done) return;
                if (nextIndex < 0 || nextIndex > s.length() || !matcher.find(nextIndex)
                        || (regex.sticky && matcher.start() != nextIndex)) {
                    done = true;
                    return;
                }
                nextIndex = matcher.end() == matcher.start()
                        ? advanceStringIndex(s, matcher.end(), unicode)
                        : matcher.end();
                List<Object> groups = new ArrayList<>();
                groups.add(matcher.group(0));
                for (int i = 1; i <= matcher.groupCount(); i++) {
                    String g = matcher.group(i);
                    groups.add(g != null ? g : Terms.UNDEFINED);
                }
                JsArray match = new JsArray(groups);
                match.putMember("index", matcher.start());
                match.putMember("input", s);
                match.putMember("groups", regex.buildGroups(matcher));
                pending = match;
                fetched = true;
            }

            @Override
            public boolean hasNext() {
                fetch();
                return !done;
            }

            @Override
            public Object next() {
                fetch();
                if (done) {
                    throw new java.util.NoSuchElementException();
                }
                fetched = false;
                JsArray v = pending;
                pending = null;
                return v;
            }
        };
        return IterUtils.toIteratorObject(iter);
    }

    /** §6.1.4 AdvanceStringIndex: with the `u` flag a position advances over a
     *  whole surrogate pair, never through the middle of one. */
    private static int advanceStringIndex(String s, int index, boolean unicode) {
        if (unicode && index + 1 < s.length()
                && Character.isHighSurrogate(s.charAt(index))
                && Character.isLowSurrogate(s.charAt(index + 1))) {
            return index + 2;
        }
        return index + 1;
    }

    private Object search(Context context, Object[] args) {
        String s = thisString(context, "search");
        if (args.length == 0 || args[0] == null || args[0] == Terms.UNDEFINED) {
            return 0;
        }
        JsRegex regex = (args[0] instanceof JsRegex r) ? r : new JsRegex(argString(args, 0, context));
        return regex.search(s);
    }

    private Object valueOf(Context context, Object[] args) {
        // Spec thisStringValue: if the receiver is a String primitive or a
        // wrapped JsString, return its text — else TypeError. The thisString
        // helper coerces objects to "[object Object]"; for valueOf we want
        // the strict identity check.
        Object thisObj = context.getThisObject();
        if (thisObj instanceof JsString js) return js.text;
        if (thisObj instanceof String s) return s;
        Terms.requireObjectCoercible(thisObj, "String.prototype.valueOf");
        throw JsErrorException.typeError("String.prototype.valueOf requires that 'this' be a String");
    }

    private Object at(Context context, Object[] args) {
        String s = thisString(context, "at");
        int index = argInt(args, 0, 0, context);
        if (index < 0) {
            index = s.length() + index;
        }
        if (index < 0 || index >= s.length()) {
            return Terms.UNDEFINED;
        }
        return String.valueOf(s.charAt(index));
    }

    private Object normalize(Context context, Object[] args) {
        String s = thisString(context, "normalize");
        String form = (args.length > 0 && args[0] != Terms.UNDEFINED) ? argString(args, 0, context) : "NFC";
        return switch (form) {
            case "NFC" -> java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC);
            case "NFD" -> java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD);
            case "NFKC" -> java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC);
            case "NFKD" -> java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD);
            default -> throw JsErrorException.rangeError("The normalization form should be one of NFC, NFD, NFKC, NFKD.");
        };
    }

    private Object localeCompare(Context context, Object[] args) {
        String s = thisString(context, "localeCompare");
        String other = argString(args, 0, context);
        return Integer.signum(s.compareToIgnoreCase(other));
    }

}
