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

import java.math.BigInteger;
import java.util.*;

/**
 * Singleton prototype for Array instances. Contains instance methods like map,
 * filter, reduce, push, pop, etc. Inherits from JsObjectPrototype.
 * <p>
 * Built-in methods are wrapped via {@link Prototype#method(String, int, JsCallable)}
 * so each exposes spec {@code length}+{@code name} as own properties (read by
 * test262 via {@code Array.prototype.push.length === 1} etc.); the base
 * {@code Prototype} caches the wrapped instances per-Engine so identity holds
 * and tombstones from {@code delete Array.prototype.push} apply to a stable
 * instance.
 */
class JsArrayPrototype extends Prototype {

    /**
     * The default {@code Array.prototype.toString} (spec §23.1.3.36): {@code this.join()}
     * when callable, else {@code Object.prototype.toString}. Exposed so pretty-printers
     * (e.g. {@link JsConsole}) can detect a user-overridden {@code toString} vs the
     * default by reference identity. Stand-alone identity (not wrapped in a
     * JsBuiltinMethod) since identity-comparison is the contract.
     * <p>
     * Declared BEFORE {@link #INSTANCE}: the constructor installs it.
     */
    static final JsCallable DEFAULT_TO_STRING = (context, args) -> {
        ObjectLike array = toReceiver(context.getThisObject());
        CoreContext cc = context instanceof CoreContext c ? c : null;
        JsCallable fn = array.getMember("join", array, cc) instanceof JsCallable join
                ? join : JsObjectPrototype.DEFAULT_TO_STRING;
        return cc != null ? Interpreter.invokeGetter(fn, array, cc) : Interpreter.call(fn, context, new Object[0]);
    };

    static final JsArrayPrototype INSTANCE = new JsArrayPrototype();

    private JsArrayPrototype() {
        super(JsObjectPrototype.INSTANCE);
        // toString uses DEFAULT_TO_STRING for identity-by-reference detection
        // (JsConsole compares against it); it stays unwrapped.
        install("toString", DEFAULT_TO_STRING);
        install("map", 1, this::map);
        install("filter", 1, this::filter);
        install("join", 1, this::join);
        install("find", 1, this::find);
        install("findIndex", 1, this::findIndex);
        install("push", 1, this::push);
        install("reverse", 0, this::reverse);
        install("includes", 1, this::includes);
        install("indexOf", 1, this::indexOf);
        install("slice", 2, this::slice);
        install("forEach", 1, this::forEach);
        install("concat", 1, this::concat);
        install("every", 1, this::every);
        install("some", 1, this::some);
        install("reduce", 1, this::reduce);
        install("reduceRight", 1, this::reduceRight);
        install("flat", 0, this::flat);
        install("flatMap", 1, this::flatMap);
        install("sort", 1, this::sort);
        install("fill", 1, this::fill);
        install("splice", 2, this::splice);
        install("shift", 0, this::shift);
        install("unshift", 1, this::unshift);
        install("lastIndexOf", 1, this::lastIndexOf);
        install("pop", 0, this::pop);
        install("at", 1, this::at);
        install("copyWithin", 2, this::copyWithin);
        install("keys", 0, this::keys);
        install("values", 0, this::values);
        install("entries", 0, this::entries);
        install("findLast", 1, this::findLast);
        install("findLastIndex", 1, this::findLastIndex);
        install("with", 2, this::withMethod);
        install("toReversed", 0, this::toReversed);
        install("toSorted", 1, this::toSorted);
        install("toSpliced", 2, this::toSpliced);
        install("group", 1, this::group);
        // Spec §23.1.3.1: Array.prototype.constructor === Array — resolved
        // per access against the reading Engine's constructor instance.
        installConstructor("Array");
        install(IterUtils.SYMBOL_ITERATOR, 0, IterUtils.SYMBOL_ITERATOR_METHOD);
    }

    // Helper methods

    @SuppressWarnings("unchecked")
    private static List<Object> rawList(Context context) {
        Object thisObj = context.getThisObject();
        if (thisObj instanceof JsArray arr) {
            // Fast path: plain array with no descriptors installed via
            // Object.defineProperty. toList() is shared with JsUint8Array etc.
            // whose subclass overrides provide alternate storage.
            if (!arr.hasAnyDescriptor()) {
                return arr.toList();
            }
            // Slow path: snapshot via getIndexedValue so accessor descriptors
            // installed at any index dispatch through the getter (matching the
            // ObjectLike branch below for non-array array-likes).
            CoreContext cc = context instanceof CoreContext cx ? cx : null;
            int len = arr.size();
            List<Object> snapshot = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                Object v = arr.getIndexedValue(i, arr, cc);
                snapshot.add(v == null ? Terms.UNDEFINED : v);
            }
            return snapshot;
        }
        if (thisObj instanceof List<?> list) {
            return (List<Object>) list;
        }
        // Handle raw Java arrays (String[], int[], Object[], etc.) and byte[] via toObjectLike
        // Note: toJsArray excludes byte[], but toObjectLike handles it via JsUint8Array
        ObjectLike ol = Terms.toObjectLike(thisObj);
        if (ol instanceof JsArray arr) {
            return arr.toList();
        }
        // Spec: Array.prototype.* are intentionally generic — they treat `this` as an
        // array-like object with a `.length` and indexed properties. Snapshot 0..len-1
        // for the read-only / new-array-returning methods (slice / concat / flat /
        // join / at / withMethod / group). Mutating
        // methods (push / pop / shift / unshift / sort / splice / reverse / fill /
        // copyWithin) bypass this and dispatch per-index through specGet / specSet /
        // specDelete on the receiver so writes propagate back to a non-array
        // ObjectLike `this`.
        if (ol != null) {
            Object lenObj = ol.getMember("length");
            if (lenObj instanceof Number n) {
                int len = Math.max(n.intValue(), 0);
                List<Object> snapshot = new ArrayList<>(len);
                CoreContext cc = context instanceof CoreContext cx ? cx : null;
                for (int i = 0; i < len; i++) {
                    // Accessor descriptors at any index resolve via the
                    // receiver-aware getMember. Setter-only / no-ctx
                    // accessors yield undefined.
                    Object v = ol.getMember(String.valueOf(i), ol, cc);
                    snapshot.add(v == null ? Terms.UNDEFINED : v);
                }
                return snapshot;
            }
        }
        return new ArrayList<>();
    }

    private static Iterable<KeyValue> jsEntries(Context context) {
        Object thisObj = context.getThisObject();
        if (thisObj instanceof JsArray arr && !arr.hasAnyDescriptor()) {
            return arr.jsEntries();
        }
        // Handle raw Java arrays (String[], int[], Object[], etc.) and byte[] via toObjectLike
        // Note: toJsArray excludes byte[], but toObjectLike handles it via JsUint8Array
        ObjectLike ol = Terms.toObjectLike(thisObj);
        if (ol instanceof JsArray arr && !arr.hasAnyDescriptor()) {
            return arr.jsEntries();
        }
        // Falls through to the array-like snapshot in rawList for ObjectLike with .length —
        // including JsArrays whose indices carry accessor descriptors, so the snapshot
        // resolves the getters with the right `this`.
        List<Object> list = rawList(context);
        return () -> new Iterator<>() {
            int index = 0;
            @Override
            public boolean hasNext() {
                return index < list.size();
            }
            @Override
            public KeyValue next() {
                int i = index++;
                return new KeyValue(thisObj, i, i + "", list.get(i));
            }
        };
    }

    private static final String LENGTH_NON_WRITABLE =
            "Cannot assign to read only property 'length' of object '[object Array]'";

    /**
     * Spec-shape {@code Set(O, "length", newLen, true)} for every mutating
     * method (pop/shift/push/unshift/sort/splice/reverse/fill/copyWithin).
     * On a {@link JsArray} routes through {@link JsArray#handleLengthAssign}
     * so {@link JsArray.ArrayLength#applySet} applies the truncate / extend
     * (and HOLE-pad as needed); throws TypeError when length is non-writable
     * per the spec's {@code Throw=true} contract. On a generic {@code ObjectLike}
     * receiver (the {@code obj.shift = Array.prototype.shift; obj.shift()}
     * pattern) writes via {@link PropertyAccess#setByName} so a setter
     * installed at {@code length} on the proto chain fires.
     * <p>
     * Critically called <em>after</em> the spec's Get / Delete / Set
     * per-element steps so prototype getter/setter side-effects observable
     * via call-count assertions ({@code set-length-array-length-is-non-writable.js}
     * cluster) match — a getter that flips length to non-writable still has
     * fired exactly once before the throw.
     */
    private static void setLength(ObjectLike target, int newLen, CoreContext ctx) {
        if (target instanceof JsArray arr) {
            if (!arr.handleLengthAssign(newLen, ctx)) {
                throw JsErrorException.typeError(LENGTH_NON_WRITABLE);
            }
            return;
        }
        PropertyAccess.setByName(target, "length", newLen, ctx, null);
    }

    /**
     * Spec-shape {@code Get(O, name)} — proto-walking via the receiver-aware
     * {@link ObjectLike#getMember(String, Object, CoreContext)} so accessor
     * descriptors installed anywhere in the chain dispatch with the right
     * {@code this}. Returns {@link Terms#UNDEFINED} when the chain bottoms
     * out so callers don't have to null-coalesce; {@code getMember} answers
     * Java null for a JS null value too, so a present property keeps it.
     */
    private static Object specGet(ObjectLike target, String name, CoreContext ctx) {
        if (target.getClass() == JsArray.class) {
            // an own null element reads as absent through getMember and would expose an inherited index
            JsArray array = (JsArray) target;
            int index = JsArray.parseIndex(name);
            if (index >= 0 && index < array.list.size() && array.list.get(index) == null
                    && !array.hasIndexedDescriptor(index)) return null;
        }
        Object v = target.getMember(name, target, ctx);
        if (v != null) return v;
        return hasPropertyChain(target, name) ? null : Terms.UNDEFINED;
    }

    /**
     * Spec-shape {@code Set(O, name, value, true)} — routes through
     * {@link PropertyAccess#setByName} so accessor-setters installed on the
     * proto chain fire (test262 {@code set-length-array-length-is-non-writable.js}
     * cluster) and JsArray length writes route through
     * {@link JsArray#handleLengthAssign}.
     */
    private static void specSet(ObjectLike target, String name, Object value, CoreContext ctx) {
        PropertyAccess.setByName(target, name, value, ctx, null);
    }

    /**
     * Spec-shape {@code DeletePropertyOrThrow(O, name)} — JsArray tombstones
     * the dense slot with {@link JsArray#HOLE} (so {@code hasOwnProperty(idx)}
     * reads false after); generic ObjectLike removes the entry from
     * {@code props} via {@link ObjectLike#removeMember}. Lenient on the spec's
     * configurable check; strict-mode TypeError flip tracked under the
     * JsArray.removeMember TODO.
     */
    private static void specDelete(ObjectLike target, String name) {
        target.removeMember(name);
    }

    /**
     * Spec-shape {@code HasProperty(O, name)} — own ({@link ObjectLike#isOwnProperty})
     * plus a walk of the {@code __proto__} chain. Used by shift/unshift's
     * move loop to distinguish "Set inherited value at the moved-to slot"
     * (fromPresent true; spec step Set(O, toKey, Get(O, fromKey), true))
     * from "delete the moved-to slot" (fromPresent false; spec step
     * DeletePropertyOrThrow(O, toKey)). Walks via {@link ObjectLike#getPrototype}
     * so {@code Array.prototype[i] = …} or accessor descriptors installed
     * higher up the chain are observed. Cycle-safe in practice (constructor
     * graphs have no proto cycles); a defensive depth-cap could be added if
     * a hostile bridge ever introduces one.
     */
    private static boolean hasPropertyChain(ObjectLike obj, String name) {
        for (ObjectLike o = obj; o != null; o = o.getPrototype()) {
            if (o.isOwnProperty(name)) return true;
        }
        return false;
    }

    /** Visitor for {@link #specIterate}; return false to short-circuit. */
    @FunctionalInterface
    private interface IndexVisitor {
        boolean visit(int index, Object value);
    }

    /**
     * Spec-correct length-bounded iteration for the
     * {@code Array.prototype.{every, some, forEach, map, filter, reduce,
     * reduceRight, find, findIndex, findLast, findLastIndex, includes,
     * indexOf, lastIndexOf, flat, flatMap}} family. Walks 0..len-1 (or
     * in reverse), invoking {@code visitor} for each index — with
     * {@code skipAbsent} true (every / some / forEach / map / filter /
     * reduce / indexOf / etc.) the visitor is skipped when
     * {@code HasProperty(O, ToString(k))} is false; with {@code skipAbsent}
     * false (find / findIndex / findLast / includes) every index is
     * visited and a hole reads as {@code undefined} via {@code Get}'s
     * proto walk.
     * <p>
     * Hot path: when {@code thisObj} is a plain {@link JsArray} with no
     * descriptors, its prototype is the standard {@code JsArrayPrototype}
     * singleton, and no canonical-numeric key was ever installed on a
     * prototype's userProps in this Engine
     * ({@link Prototype#isNumericPropPolluted} returns false), HasProperty
     * reduces to "own non-HOLE" — the loop reads dense {@code list} entries
     * directly, no per-element {@code String.valueOf} or chain walk. Slow
     * path (proto pollution, custom proto, descriptors, generic ObjectLike
     * receiver) walks {@link #hasPropertyChain} and {@link ObjectLike#getMember}
     * per index.
     */
    private static void specIterate(Context context, boolean ascending, boolean skipAbsent,
                                    IndexVisitor visitor) {
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        int len = lengthOf(target, cc);
        specIterate(target, len, ascending ? 0 : len - 1, ascending, skipAbsent, cc, visitor);
    }

    /** {@link #specIterate(Context, boolean, boolean, IndexVisitor)} from index {@code first} on, for a
     *  receiver whose length has been read: the indices before it are not touched. */
    private static void specIterate(ObjectLike target, int len, int first, boolean ascending, boolean skipAbsent,
                                    CoreContext cc, IndexVisitor visitor) {
        // Fast path: plain JsArray (exact class — buffer-backed
        // {@link JsUint8Array} routes through the slow path so its
        // {@link JsArray#hasOwnIndexedSlot} override fires), no descriptors,
        // standard {@code Array.prototype}, no proto pollution. Hot loop
        // reads dense {@code list} entries directly — the spec HasProperty
        // reduces to an in-bounds non-HOLE check, no per-element
        // {@code String.valueOf} or chain walk.
        boolean clean = target.getClass() == JsArray.class
                && !((JsArray) target).hasAnyDescriptor()
                && ((JsArray) target).getPrototype() == JsArrayPrototype.INSTANCE
                && !Prototype.isNumericPropPolluted();
        if (clean) {
            JsArray arr = (JsArray) target;
            List<Object> list = arr.list;
            // {@code len} is captured at start (spec semantics); the underlying
            // list may shrink ({@code arr.length = N} in callback) or grow
            // ({@code arr.push(…)}) mid-iteration. Re-check {@code list.size()}
            // per step so OOR positions are treated as absent (HasProperty
            // false), matching the slow path.
            if (ascending) {
                for (int k = first; k < len; k++) {
                    Object v = k < list.size() ? list.get(k) : JsArray.HOLE;
                    if (v == JsArray.HOLE) {
                        if (skipAbsent) continue;
                        v = Terms.UNDEFINED;
                    }
                    if (!visitor.visit(k, v)) return;
                }
            } else {
                for (int k = first; k >= 0; k--) {
                    Object v = k < list.size() ? list.get(k) : JsArray.HOLE;
                    if (v == JsArray.HOLE) {
                        if (skipAbsent) continue;
                        v = Terms.UNDEFINED;
                    }
                    if (!visitor.visit(k, v)) return;
                }
            }
            return;
        }
        if (ascending) {
            for (int k = first; k < len; k++) {
                if (!visitOneSlow(target, k, skipAbsent, cc, visitor)) return;
            }
        } else {
            for (int k = first; k >= 0; k--) {
                if (!visitOneSlow(target, k, skipAbsent, cc, visitor)) return;
            }
        }
    }

    /** Slow-path single-index step for {@link #specIterate}. Returns false
     *  to short-circuit (visitor said stop), true to continue (including
     *  the skipped-absent case). Spec semantics: a present index reads via
     *  proto-walking {@link ObjectLike#getMember}; an absent index either
     *  skips or visits with undefined (per {@code skipAbsent}). */
    private static boolean visitOneSlow(ObjectLike target, int k, boolean skipAbsent,
                                        CoreContext cc, IndexVisitor visitor) {
        String key = String.valueOf(k);
        boolean present = hasPropertyChain(target, key);
        if (!present) {
            if (skipAbsent) return true;
            return visitor.visit(k, Terms.UNDEFINED);
        }
        Object v = target.getMember(key, target, cc);
        if (v == null) v = Terms.UNDEFINED;
        return visitor.visit(k, v);
    }

    /** Resolve the spec {@code ToLength(? Get(O, "length"))} of an array-like
     *  receiver. {@link JsArray} uses the dense {@code list.size()} (already
     *  a clamped int). Generic ObjectLike receivers read {@code .length} via
     *  {@code getMember}, then route through {@link Terms#toNumberCoerce} so
     *  a {@code length: {valueOf(){return N}}} object resolves N via the
     *  spec-prescribed valueOf invocation (test262 {@code S15.4.4.{9,13}_A2_T5}
     *  cluster); valueOf abrupt-completion propagates via {@code ctx.isError()}
     *  — caller checks and bails. NaN / -Infinity / negative / undefined map
     *  to 0 per ToLength's clamp; result is further clamped to
     *  {@code [0, Integer.MAX_VALUE]}. The full Uint53 spec range needs a
     *  long-typed length field — deferred. */
    private static int lengthOf(ObjectLike target, CoreContext ctx) {
        if (target instanceof JsArray arr) return arr.size();
        Object lenObj = target.getMember("length", target, ctx);
        if (lenObj == null || lenObj == Terms.UNDEFINED) return 0;
        Number n = lenObj instanceof ObjectLike
                ? Terms.toNumberCoerce(lenObj, ctx)
                : Terms.objectToNumber(lenObj);
        if (ctx != null && ctx.isError()) return 0;
        double d = n == null ? Double.NaN : n.doubleValue();
        if (Double.isNaN(d) || d <= 0) return 0;
        if (d >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) d;
    }

    /** Spec ToIntegerOrInfinity for an index argument, saturated to int: an object converts
     *  through its valueOf / toString. One that throws leaves the error pending on the
     *  context — a method that mutates its receiver checks before it does. */
    private static int argInt(Object arg, Context context) {
        if (arg instanceof Integer i) return i;
        CoreContext cc = context instanceof CoreContext c ? c : null;
        if (cc != null && cc.isError()) return 0; // an argument before this one threw
        Number n = arg instanceof Number num ? num : Terms.toNumberCoerce(arg, cc);
        return (int) n.doubleValue(); // NaN is 0
    }

    /** An optional index argument that was given: an explicit undefined is the default, as if omitted. */
    private static boolean hasArg(Object[] args, int i) {
        return args.length > i && args[i] != Terms.UNDEFINED;
    }

    /** {@link #lengthOf} clamps a huge claimed length to Integer.MAX_VALUE;
     *  a result of that magnitude cannot be dense-allocated. The spec answer
     *  is RangeError (ArrayCreate §10.4.2.2 throws above 2^32-1; the store
     *  bound here is lower and documented in TEST262.md) — throwing it here
     *  keeps a lying {@code {length: 2**32}} array-like from OOMing the JVM
     *  through map / splice / toReversed / toSorted / toSpliced. */
    private static int checkResultLength(int len) {
        if (len == Integer.MAX_VALUE) {
            throw JsErrorException.rangeError("Invalid array length");
        }
        return len;
    }

    /** Spec §23.1.3.34 step 4 (unshift) / §23.1.3.31 (splice): a receiver
     *  whose length plus the inserted count would exceed 2^53-1 throws
     *  TypeError before any element is moved. Reads the raw double length —
     *  {@link #lengthOf}'s int clamp cannot see these magnitudes. */
    private static void checkLengthLimit(ObjectLike target, CoreContext ctx, int addCount) {
        Object lenObj = target.getMember("length", target, ctx);
        if (lenObj == null || lenObj == Terms.UNDEFINED) return;
        Number n = lenObj instanceof ObjectLike
                ? Terms.toNumberCoerce(lenObj, ctx)
                : Terms.objectToNumber(lenObj);
        if (ctx != null && ctx.isError()) return;
        double d = n == null ? Double.NaN : n.doubleValue();
        if (d + addCount > 9007199254740991.0) { // 2^53 - 1
            throw JsErrorException.typeError("Invalid array length");
        }
    }

    /** Spec-shape {@code O = ? ToObject(this value)}. Returns the receiver
     *  unchanged when it's already an {@link ObjectLike}; wraps raw Java
     *  Lists / arrays via {@link Terms#toObjectLike} (so a Java
     *  {@link java.util.ArrayList} surfaces as a {@link JsArray} sharing the
     *  underlying list — mutations propagate). Throws TypeError for
     *  {@code null} / {@code undefined} per spec — independent of strict
     *  mode (the spec ToObject step in every Array.prototype.* method
     *  rejects {@code null} / {@code undefined} directly). */
    private static ObjectLike toReceiver(Object thisObj) {
        if (thisObj == null || thisObj == Terms.UNDEFINED) {
            throw JsErrorException.typeError("Array.prototype.* called on null or undefined");
        }
        ObjectLike o = thisObj instanceof ObjectLike ol ? ol : Terms.toObjectLike(thisObj);
        if (o == null) {
            throw JsErrorException.typeError("Array.prototype.* called on null or undefined");
        }
        return o;
    }

    private static final Object[] EMPTY_ARGS = new Object[0];

    /** Spec {@code IsCallable} guard — every {@code Array.prototype.*}
     *  iteration method begins with a TypeError when the supplied callbackfn
     *  is not a function (spec FindViaPredicate / map / filter / forEach /
     *  every / some / reduce / reduceRight / flatMap step 1). The method
     *  name flows into the error so test262's
     *  {@code Array.prototype.map called on non-callable} style assertions
     *  carry the spec context. */
    private static JsCallable requireCallable(Object[] args, String methodName) {
        if (args.length > 0 && args[0] instanceof JsCallable callable) {
            return callable;
        }
        throw JsErrorException.typeError(Terms.typedDescription(args.length > 0 ? args[0] : Terms.UNDEFINED)
                + " is not a function");
    }

    /** Spec {@code Call(callbackfn, thisArg, …)} hookup for the iteration
     *  methods. When {@code methodArgs[thisArgIdx]} is supplied, wraps
     *  {@code inner} so each invocation temporarily binds the user-supplied
     *  {@code thisArg} as the call-site's {@code this} via save/restore on
     *  the live {@link CoreContext} — {@code Array.prototype.map.call(arr,
     *  fn, ctx)}'s {@code fn} then sees {@code this === ctx} per §23.1.3.21.
     *  Save/restore (rather than allocating a child context) keeps error
     *  propagation simple — the user function's throw lands on the same
     *  context the iteration loop checks via {@link CoreContext#isError()},
     *  no intermediate frame to {@code updateFrom}.
     *  <p>
     *  When {@code thisArg} is absent (caller passed fewer args), spec wants
     *  {@code Call(fn, undefined, …)}; for sloppy-mode callbacks ToObject
     *  then promotes {@code undefined} to {@code globalThis}. We don't model
     *  the strict / sloppy split, so when {@code thisArg} is absent we
     *  leave the existing {@code this} alone — keeps idiomatic
     *  {@code [].filter(function(){return this.x})} working under our
     *  effectively-sloppy default. */
    private static JsCallable bindThis(JsCallable inner, Object[] methodArgs, int thisArgIdx) {
        if (methodArgs.length <= thisArgIdx) return inner;
        Object boundThis = methodArgs[thisArgIdx] == null ? Terms.UNDEFINED : methodArgs[thisArgIdx];
        return (ctx, args) -> {
            if (ctx instanceof CoreContext core) {
                Object saved = core.thisObject;
                core.thisObject = boundThis;
                try {
                    return Interpreter.call(inner, ctx, args);
                } finally {
                    core.thisObject = saved;
                }
            }
            return Interpreter.call(inner, ctx, args);
        };
    }

    @SuppressWarnings("unchecked")
    private static void flatten(List<Object> source, List<Object> result, int depth) {
        for (Object item : JsArray.rawElements(source)) {
            // Spec FlattenIntoArray skips holes (HasProperty-skipping); the
            // raw List walk would otherwise add HOLE sentinels to the result
            // (visible to user code as the marker object).
            if (item == JsArray.HOLE) continue;
            if (depth > 0 && item instanceof List<?> list) {
                flatten((List<Object>) list, result, depth - 1);
            } else {
                result.add(item);
            }
        }
    }

    // Instance methods

    private Object map(Context context, Object[] args) {
        // Spec §23.1.3.21: result is a fresh Array of length=len. For each
        // k where HasProperty(O, k): result[k] = callback(Get(O, k), k, O).
        // Indices where HasProperty is false stay HOLE in the result so
        // {@code result.length} matches source length and sparse positions
        // round-trip (test262 `15.4.4.19-8-6.js` expects this).
        // Returns a plain {@code ArrayList} so {@link JsArray#get(int)}'s
        // toJava unwrap doesn't strip {@code Terms.UNDEFINED} / {@link JsDate}
        // wrappers (Java-interop callers in {@code JsJavaInteropTest} expect
        // raw values via {@code list.get(i)}); JS-side reads still go through
        // {@link Terms#toObjectLike} which wraps as {@link JsArray} for
        // chained {@code .filter} / {@code .length} access.
        Object thisObj = context.getThisObject();
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = thisObj instanceof ObjectLike o ? o : Terms.toObjectLike(thisObj);
        int len = target == null ? 0 : checkResultLength(lengthOf(target, cc));
        List<Object> results = new ArrayList<>(len);
        for (int i = 0; i < len; i++) results.add(JsArray.HOLE);
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.map"),
                args, 1);
        specIterate(context, true, true, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            results.set(k, r);
            return true;
        });
        return new JsArray(results);
    }

    private Object filter(Context context, Object[] args) {
        List<Object> results = new ArrayList<>();
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.filter"),
                args, 1);
        Object thisObj = context.getThisObject();
        specIterate(context, true, true, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (Terms.isTruthy(r)) results.add(v);
            return true;
        });
        return new JsArray(results);
    }

    private Object join(Context context, Object[] args) {
        StringBuilder sb = new StringBuilder();
        CoreContext cc = context instanceof CoreContext core ? core : null;
        String delimiter = ",";
        if (args.length > 0 && args[0] != Terms.UNDEFINED) {
            delimiter = Terms.toStringCoerce(args[0], cc);
        }
        // Spec §23.1.3.18: walks 0..length-1 reading each via [[Get]]; holes
        // contribute the empty string (per spec they read as undefined and
        // undefined → ""). The hole-skipping {@link #jsEntries} would
        // produce {@code [0,,,3].join() === "0,3"} which is wrong —
        // {@code "0,,,3"} is the spec answer. Use the dense {@code rawList}
        // snapshot (which already translates HOLE → UNDEFINED at the seam)
        // so the index walk respects length without the hole-skip filter.
        List<Object> snapshot = rawList(context);
        for (int i = 0, n = snapshot.size(); i < n; i++) {
            if (i > 0) {
                sb.append(delimiter);
            }
            Object v = snapshot.get(i);
            // Spec: null / undefined / hole elements contribute the empty
            // string. JsArray.unwrapHole already mapped HOLE → UNDEFINED
            // before snapshot; the rawList fast-path on a plain JsArray
            // returns toList() directly, which still carries HOLE — so
            // check for both.
            if (v != null && v != Terms.UNDEFINED && v != JsArray.HOLE) {
                sb.append(Terms.toStringCoerce(v, cc));
            }
        }
        return sb.toString();
    }

    private Object find(Context context, Object[] args) {
        // Spec §23.1.3.9: visits every index 0..len-1 (NO HasProperty filter)
        // — holes read as undefined via Get's proto walk. {@code skipAbsent=false}.
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.find"),
                args, 1);
        Object thisObj = context.getThisObject();
        Object[] result = {Terms.UNDEFINED};
        specIterate(context, true, false, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (Terms.isTruthy(r)) {
                result[0] = v;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object findIndex(Context context, Object[] args) {
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.findIndex"),
                args, 1);
        Object thisObj = context.getThisObject();
        int[] result = {-1};
        specIterate(context, true, false, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (Terms.isTruthy(r)) {
                result[0] = k;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object push(Context context, Object[] args) {
        // Spec §23.1.3.21 Array.prototype.push:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   5. For each E: Set(O, ToString(len), E, true); len += 1.
        //   6. Set(O, "length", len, true).
        // Per-item Set walks the proto chain so a setter installed on
        // Array.prototype["0"] fires (test262
        // set-length-array-length-is-non-writable.js push variant). On a
        // generic ObjectLike receiver (obj.push = Array.prototype.push) the
        // same Set / length-Set steps write back to obj — the snapshot path
        // we used to take here was non-spec.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return 0;
        // Dense fast path — the specIterate clean invariant (exact JsArray
        // class, no descriptors, standard prototype, no numeric proto
        // pollution) plus the write-side conditions (writable length,
        // extensible receiver). Under it the per-item Set reduces to a plain
        // append: no String.valueOf(index), no proto-chain walk, and the
        // trailing length-Set is the append itself. Everything else — own
        // numeric accessors, custom __proto__, frozen/sealed, non-writable
        // length, poisoned Array.prototype[i] — degrades to the spec path.
        if (target.getClass() == JsArray.class) {
            JsArray arr = (JsArray) target;
            if (!arr.hasAnyDescriptor()
                    && arr.getPrototype() == INSTANCE
                    && !Prototype.isNumericPropPolluted()
                    && arr.denseAppendable()) {
                List<Object> list = arr.list;
                for (Object arg : args) {
                    list.add(arg);
                }
                return list.size();
            }
        }
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        for (int i = 0; i < args.length; i++) {
            specSet(target, String.valueOf(len + i), args[i], cc);
        }
        int newLen = len + args.length;
        setLength(target, newLen, cc);
        return newLen;
    }

    private Object reverse(Context context, Object[] args) {
        // Spec §23.1.3.26 Array.prototype.reverse:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   3. middle = floor(len / 2).
        //   4. For lower in [0, middle): upper = len - lower - 1
        //      (lowerHas, lowerVal) = HasProperty(O, lowerKey) ? (T, Get) : (F, _)
        //      (upperHas, upperVal) = HasProperty(O, upperKey) ? (T, Get) : (F, _)
        //      If both: Set lowerKey = upperVal; Set upperKey = lowerVal
        //      Else if upperHas only: Set lowerKey = upperVal; Delete upperKey
        //      Else if lowerHas only: Delete lowerKey; Set upperKey = lowerVal
        //      Else: do nothing
        //   5. Return O.
        // Per-pair HasProperty/Get/Set/Delete dispatches through the proto
        // chain — required for test262 S15.4.4.8_A2_T1 cluster (generic
        // ObjectLike with sparse holes; reverse must mutate `this` and
        // return it, deleting moved-from-hole positions on the destination
        // side). The previous implementation returned a fresh list and
        // didn't mutate the receiver — non-spec for both array and
        // ObjectLike receivers.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        int middle = len >>> 1;
        for (int lower = 0; lower < middle; lower++) {
            int upper = len - lower - 1;
            String lowerKey = String.valueOf(lower);
            String upperKey = String.valueOf(upper);
            boolean lowerHas = hasPropertyChain(target, lowerKey);
            boolean upperHas = hasPropertyChain(target, upperKey);
            Object lowerVal = lowerHas ? specGet(target, lowerKey, cc) : null;
            Object upperVal = upperHas ? specGet(target, upperKey, cc) : null;
            if (lowerHas && upperHas) {
                specSet(target, lowerKey, upperVal, cc);
                specSet(target, upperKey, lowerVal, cc);
            } else if (upperHas) {
                specSet(target, lowerKey, upperVal, cc);
                specDelete(target, upperKey);
            } else if (lowerHas) {
                specDelete(target, lowerKey);
                specSet(target, upperKey, lowerVal, cc);
            }
        }
        return target;
    }

    private Object includes(Context context, Object[] args) {
        // Spec §23.1.3.13: visits every index 0..len-1 (NO HasProperty filter)
        // — `[1,2,,4].includes(undefined) === true` because the hole reads as
        // undefined via Get's proto walk. SameValueZero comparison —
        // `[NaN].includes(NaN)` is true, `[1].includes('1')` is false.
        Object searchElement = args.length > 0 ? args[0] : Terms.UNDEFINED;
        CoreContext cc = context instanceof CoreContext c ? c : null;
        ObjectLike target = toReceiver(context.getThisObject());
        int len = lengthOf(target, cc);
        if (len == 0) return false;
        int from = hasArg(args, 1) ? argInt(args[1], context) : 0;
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        if (from < 0) from = Math.max(len + from, 0);
        boolean[] found = {false};
        specIterate(target, len, from, true, false, cc, (k, v) -> {
            if (Terms.eq(v, searchElement, true)) {
                found[0] = true;
                return false;
            }
            return true;
        });
        return found[0];
    }

    private Object indexOf(Context context, Object[] args) {
        // Spec §23.1.3.16: HasProperty-skipping (holes contribute nothing —
        // never compared, never returned). The sparse-skip is observable:
        // `[,1].indexOf(undefined) === -1`, but
        // `[undefined,1].indexOf(undefined) === 0`. Comparison is
        // IsStrictlyEqual (NOT SameValueZero) — `[NaN].indexOf(NaN) === -1`.
        if (args.length == 0) return -1;
        Object searchElement = args[0];
        Object thisObj = context.getThisObject();
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = thisObj instanceof ObjectLike o ? o : Terms.toObjectLike(thisObj);
        int len = target == null ? 0 : lengthOf(target, cc);
        if (len == 0) return -1;
        int fromIndex = 0;
        if (hasArg(args, 1)) {
            fromIndex = argInt(args[1], context);
            if (fromIndex < 0) fromIndex = Math.max(len + fromIndex, 0);
        }
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        if (fromIndex >= len) return -1;
        int[] result = {-1};
        specIterate(target, len, fromIndex, true, true, cc, (k, v) -> {
            if (Terms.strictEq(v, searchElement)) {
                result[0] = k;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object slice(Context context, Object[] args) {
        List<Object> thisArray = rawList(context);
        int size = thisArray.size();
        int start = 0;
        int end = size;
        if (args.length > 0 && args[0] != null) {
            start = argInt(args[0], context);
            if (start < 0) {
                start = Math.max(size + start, 0);
            }
        }
        if (hasArg(args, 1)) {
            end = argInt(args[1], context);
            if (end < 0) {
                end = Math.max(size + end, 0);
            }
        }
        start = Math.min(start, size);
        end = Math.min(end, size);
        List<Object> result = new ArrayList<>();
        for (int i = start; i < end; i++) {
            // converting an argument can run user code that shrinks the array
            result.add(i < thisArray.size() ? thisArray.get(i) : JsArray.HOLE);
        }
        return new JsArray(result);
    }

    private Object forEach(Context context, Object[] args) {
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.forEach"),
                args, 1);
        Object thisObj = context.getThisObject();
        specIterate(context, true, true, (k, v) -> {
            if (context instanceof CoreContext cc) {
                cc.iteration = k;
            }
            Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            return true;
        });
        return Terms.UNDEFINED;
    }

    @SuppressWarnings("unchecked")
    private Object concat(Context context, Object[] args) {
        List<Object> thisArray = rawList(context);
        List<Object> result = new ArrayList<>(thisArray);
        for (Object arg : args) {
            if (arg instanceof List<?> list) {
                result.addAll(JsArray.rawElements(list));
            } else {
                result.add(arg);
            }
        }
        return new JsArray(result);
    }

    private Object every(Context context, Object[] args) {
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.every"),
                args, 1);
        Object thisObj = context.getThisObject();
        boolean[] result = {true};
        specIterate(context, true, true, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (!Terms.isTruthy(r)) {
                result[0] = false;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object some(Context context, Object[] args) {
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.some"),
                args, 1);
        Object thisObj = context.getThisObject();
        boolean[] result = {false};
        specIterate(context, true, true, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (Terms.isTruthy(r)) {
                result[0] = true;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object reduce(Context context, Object[] args) {
        // Spec §23.1.3.24: HasProperty-skipping. Initial accumulator is
        // args[1] when present; otherwise the first present value (and that
        // index is then skipped on the iteration). Empty + no initial throws.
        // callbackfn is called with thisArg always {@code undefined} (§23.1.3.24
        // step 9.b.iii).
        // Spec §23.1.3.24 step 9.b.iii: callbackfn is invoked with thisArg
        // {@code undefined}. We don't rebind here — sloppy-mode callbacks
        // would observe the outer {@code this} (often the array itself);
        // the rare {@code reduce} test that asserts {@code this === undefined}
        // is acceptable churn against the much larger
        // {@code (function(){return this.x}).reduce(...)} body of in-the-wild
        // code that depends on natural {@code this} propagation.
        JsCallable callable = requireCallable(args, "Array.prototype.reduce");
        Object thisObj = context.getThisObject();
        Object[] acc = new Object[1];
        boolean[] hasAcc = {args.length >= 2};
        if (hasAcc[0]) acc[0] = args[1];
        specIterate(context, true, true, (k, v) -> {
            if (!hasAcc[0]) {
                acc[0] = v;
                hasAcc[0] = true;
                return true;
            }
            acc[0] = Interpreter.call(callable, context, new Object[]{acc[0], v, k, thisObj});
            return true;
        });
        if (!hasAcc[0]) {
            throw JsErrorException.typeError("Reduce of empty array with no initial value");
        }
        return acc[0];
    }

    private Object reduceRight(Context context, Object[] args) {
        JsCallable callable = requireCallable(args, "Array.prototype.reduceRight");
        Object thisObj = context.getThisObject();
        Object[] acc = new Object[1];
        boolean[] hasAcc = {args.length >= 2};
        if (hasAcc[0]) acc[0] = args[1];
        specIterate(context, false, true, (k, v) -> {
            if (!hasAcc[0]) {
                acc[0] = v;
                hasAcc[0] = true;
                return true;
            }
            acc[0] = Interpreter.call(callable, context, new Object[]{acc[0], v, k, thisObj});
            return true;
        });
        if (!hasAcc[0]) {
            throw JsErrorException.typeError("Reduce of empty array with no initial value");
        }
        return acc[0];
    }

    private Object flat(Context context, Object[] args) {
        List<Object> thisArray = rawList(context);
        int depth = 1;
        if (args.length > 0 && args[0] != Terms.UNDEFINED) {
            // ToIntegerOrInfinity: NaN is 0, and Infinity saturates — flat(Infinity) flattens fully
            depth = argInt(args[0], context);
        }
        List<Object> result = new ArrayList<>();
        flatten(thisArray, result, depth);
        return new JsArray(result);
    }

    @SuppressWarnings("unchecked")
    private Object flatMap(Context context, Object[] args) {
        // Spec §23.1.3.11: HasProperty-skipping at the source level; mapper
        // result is flattened by 1 (so a returned array is spliced in,
        // anything else appended as-is). Returned holes inside the mapped
        // arrays are skipped (handled by {@link #flatten}'s HOLE check).
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.flatMap"),
                args, 1);
        Object thisObj = context.getThisObject();
        List<Object> mappedResult = new ArrayList<>();
        specIterate(context, true, true, (k, v) -> {
            Object mapped = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (mapped instanceof List<?> list) {
                for (Object item : JsArray.rawElements(list)) {
                    if (item == JsArray.HOLE) continue;
                    mappedResult.add(item);
                }
            } else {
                mappedResult.add(mapped);
            }
            return true;
        });
        return new JsArray(mappedResult);
    }

    private static void requireComparator(Object[] args) {
        if (args.length > 0 && args[0] != Terms.UNDEFINED && !(args[0] instanceof JsCallable)) {
            throw JsErrorException.typeError("The comparison function must be either a function or undefined: "
                    + (args[0] instanceof ObjectLike && !(args[0] instanceof List) ? "#<Object>"
                    : Terms.toStringCoerce(args[0], null)));
        }
    }

    /**
     * Spec SortCompare (§23.1.3.30.2) under a stable merge sort. A comparator
     * may be inconsistent (random, or never answering 0); the spec leaves the
     * order implementation-defined but the sort must still complete, which
     * {@code List.sort} does not guarantee — TimSort throws on a detected
     * contract violation. Returns false, leaving {@code items} unsorted, when
     * the comparator (or the ToNumber of its result) threw.
     */
    private static boolean sortItems(List<Object> items, Object[] args, Context context) {
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        JsCallable comparator = (args.length > 0 && args[0] instanceof JsCallable jc) ? jc : null;
        Comparator<Object> cmp = (a, b) -> {
            // undefined sorts last; both undefined → 0
            boolean aUndef = a == Terms.UNDEFINED;
            boolean bUndef = b == Terms.UNDEFINED;
            if (aUndef && bUndef) return 0;
            if (aUndef) return 1;
            if (bUndef) return -1;
            if (comparator != null) {
                if (cc != null && cc.isError()) return 0; // a call already threw: no further calls
                Object r = Interpreter.call(comparator, context, new Object[]{a, b});
                if (cc != null && cc.isError()) return 0;
                Object prim = r instanceof Number ? r : Terms.toPrimitive(r, "number", cc);
                if (cc != null && cc.isError()) return 0;
                if (prim instanceof BigInteger || prim instanceof JsSymbol) {
                    String type = prim instanceof JsSymbol ? "Symbol" : "BigInt";
                    throw JsErrorException.typeError("Cannot convert a " + type + " to a number");
                }
                double d = Terms.objectToNumber(prim).doubleValue();
                return d < 0 ? -1 : (d > 0 ? 1 : 0); // NaN is 0
            }
            String sa = Terms.toStringCoerce(a, cc);
            String sb = Terms.toStringCoerce(b, cc);
            return sa.compareTo(sb);
        };
        int n = items.size();
        if (n < 2) return true;
        Object[] a = items.toArray();
        mergeSort(a, new Object[n], 0, n, cmp);
        if (cc != null && cc.isError()) return false;
        for (int i = 0; i < n; i++) {
            items.set(i, a[i]);
        }
        return true;
    }

    private static void mergeSort(Object[] a, Object[] tmp, int from, int to, Comparator<Object> cmp) {
        if (to - from < 2) return;
        int mid = (from + to) >>> 1;
        mergeSort(a, tmp, from, mid, cmp);
        mergeSort(a, tmp, mid, to, cmp);
        if (cmp.compare(a[mid - 1], a[mid]) <= 0) return; // runs already in order
        System.arraycopy(a, from, tmp, from, to - from);
        int i = from, j = mid, k = from;
        while (i < mid && j < to) {
            // ties take the left item: keeps equal items in input order
            a[k++] = cmp.compare(tmp[i], tmp[j]) <= 0 ? tmp[i++] : tmp[j++];
        }
        while (i < mid) a[k++] = tmp[i++];
        while (j < to) a[k++] = tmp[j++];
    }

    private Object sort(Context context, Object[] args) {
        requireComparator(args);
        // Spec §23.1.3.30 Array.prototype.sort:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   Gather present items: items = [Get(O, k) for k in [0,len) if
        //     HasProperty(O, k)]. holeCount = len - items.length.
        //   Sort items via SortCompare (comparator if provided; else default
        //     ToString-based comparison; undefined entries always sort last).
        //   Write back: Set(O, k, items[k]) for k in [0, items.length);
        //     DeletePropertyOrThrow(O, k) for k in [items.length, len).
        //   Return O.
        // Default comparator uses ToString order (test262 S15.4.4.11_A3_T1
        // expects `[1, true, "a"].sort()` → ["1","a",true] by string order).
        // Generic ObjectLike receivers (test262 S15.4.4.11_A3_* cluster:
        // alphabetR.sort = Array.prototype.sort) must mutate `this` directly
        // and return it — the previous snapshot-and-replace path didn't.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        List<Object> items = new ArrayList<>(len);
        for (int k = 0; k < len; k++) {
            String key = String.valueOf(k);
            if (hasPropertyChain(target, key)) {
                items.add(specGet(target, key, cc));
            }
        }
        if (!sortItems(items, args, context)) return Terms.UNDEFINED;
        for (int k = 0; k < items.size(); k++) {
            specSet(target, String.valueOf(k), items.get(k), cc);
        }
        for (int k = items.size(); k < len; k++) {
            specDelete(target, String.valueOf(k));
        }
        return target;
    }

    private Object fill(Context context, Object[] args) {
        // Spec §23.1.3.7 Array.prototype.fill:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   3-9. actualStart, actualEnd via relative-index clamp.
        //   10. For k in [actualStart, actualEnd): Set(O, ToString(k), value, true).
        //   11. Return O.
        // Per-index Set means a generic ObjectLike receiver
        // (obj.fill = Array.prototype.fill; obj.length = N) is filled in
        // place — the previous snapshot-and-set path didn't write back.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        Object value = args.length > 0 ? args[0] : Terms.UNDEFINED;
        int start = 0;
        int end = len;
        if (args.length > 1 && args[1] != null) {
            int rel = argInt(args[1], context);
            start = rel < 0 ? Math.max(len + rel, 0) : Math.min(rel, len);
        }
        if (hasArg(args, 2)) {
            int rel = argInt(args[2], context);
            end = rel < 0 ? Math.max(len + rel, 0) : Math.min(rel, len);
        }
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        for (int k = start; k < end; k++) {
            specSet(target, String.valueOf(k), value, cc);
        }
        return target;
    }

    private Object splice(Context context, Object[] args) {
        // Spec §23.1.3.29 Array.prototype.splice:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   3-7. actualStart, actualDeleteCount, itemCount = ...
        //   9-10. Build result A: for k in [0, actualDeleteCount):
        //         from = ToString(actualStart + k); if HasProperty(O, from):
        //         CreateDataPropertyOrThrow(A, ToString(k), Get(O, from)).
        //   11-15. Move tail to make room (or close gap) via per-index
        //          HasProperty / Get / Set / Delete in the spec-mandated
        //          direction (high→low for itemCount>actualDeleteCount,
        //          low→high for itemCount<actualDeleteCount) so overlap is
        //          handled correctly.
        //   16-17. Write items at actualStart; Set(O, "length", len -
        //          actualDeleteCount + itemCount).
        // Generic ObjectLike receivers (test262 S15.4.4.12_A2_* cluster:
        // obj.splice = Array.prototype.splice) need this per-index dispatch
        // — the previous snapshot-and-replace path didn't write back.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        int actualStart;
        if (args.length == 0 || args[0] == null) {
            actualStart = 0;
        } else {
            int relativeStart = argInt(args[0], context);
            actualStart = relativeStart < 0
                    ? Math.max(len + relativeStart, 0)
                    : Math.min(relativeStart, len);
        }
        int actualDeleteCount;
        int itemCount;
        if (args.length == 0) {
            actualDeleteCount = 0;
            itemCount = 0;
        } else if (args.length == 1) {
            actualDeleteCount = len - actualStart;
            itemCount = 0;
        } else {
            int dc = args[1] == null ? 0 : argInt(args[1], context);
            actualDeleteCount = Math.min(Math.max(dc, 0), len - actualStart);
            itemCount = Math.max(args.length - 2, 0);
        }
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        if (len == Integer.MAX_VALUE) {
            // possibly-huge receiver (lengthOf clamp marker): only then is the
            // extra observable length read for the 2^53 check justified
            checkLengthLimit(target, cc, itemCount - actualDeleteCount);
        }
        List<Object> removed = new ArrayList<>(checkResultLength(actualDeleteCount));
        for (int k = 0; k < actualDeleteCount; k++) {
            String from = String.valueOf(actualStart + k);
            removed.add(hasPropertyChain(target, from)
                    ? specGet(target, from, cc) : Terms.UNDEFINED);
        }
        // Move tail to close (low→high) or open (high→low) the gap.
        if (itemCount < actualDeleteCount) {
            for (int k = actualStart; k < len - actualDeleteCount; k++) {
                String from = String.valueOf(k + actualDeleteCount);
                String to = String.valueOf(k + itemCount);
                if (hasPropertyChain(target, from)) {
                    specSet(target, to, specGet(target, from, cc), cc);
                } else {
                    specDelete(target, to);
                }
            }
            for (int k = len; k > len - actualDeleteCount + itemCount; k--) {
                specDelete(target, String.valueOf(k - 1));
            }
        } else if (itemCount > actualDeleteCount) {
            for (int k = len - actualDeleteCount; k > actualStart; k--) {
                String from = String.valueOf(k + actualDeleteCount - 1);
                String to = String.valueOf(k + itemCount - 1);
                if (hasPropertyChain(target, from)) {
                    specSet(target, to, specGet(target, from, cc), cc);
                } else {
                    specDelete(target, to);
                }
            }
        }
        for (int k = 0; k < itemCount; k++) {
            specSet(target, String.valueOf(actualStart + k), args[k + 2], cc);
        }
        setLength(target, len - actualDeleteCount + itemCount, cc);
        return new JsArray(removed);
    }

    /**
     * Spec §23.1.3.34 Array.prototype.toReversed (ES2023). Allocates a fresh
     * array; reads source via Get (NOT HasProperty), so holes surface as
     * undefined or proto-chain values rather than propagating.
     */
    private Object toReversed(Context context, Object[] args) {
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        List<Object> result = new ArrayList<>(checkResultLength(len));
        for (int k = 0; k < len; k++) {
            result.add(specGet(target, String.valueOf(len - k - 1), cc));
        }
        return new JsArray(result);
    }

    /**
     * Spec §23.1.3.35 Array.prototype.toSorted (ES2023). Same SortCompare as
     * {@link #sort} but writes to a fresh array; source is untouched. Holes
     * are read through the proto chain (treated as undefined for the sort).
     */
    private Object toSorted(Context context, Object[] args) {
        requireComparator(args);
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        List<Object> items = new ArrayList<>(checkResultLength(len));
        for (int k = 0; k < len; k++) {
            items.add(specGet(target, String.valueOf(k), cc));
        }
        if (!sortItems(items, args, context)) return Terms.UNDEFINED;
        return new JsArray(items);
    }

    /**
     * Spec §23.1.3.36 Array.prototype.toSpliced (ES2023). Builds a fresh array
     * with the same edit semantics as {@link #splice}, but never mutates the
     * receiver. Reads via Get (holes surface as undefined / proto-chain).
     */
    private Object toSpliced(Context context, Object[] args) {
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        int actualStart;
        if (args.length == 0 || args[0] == null) {
            actualStart = 0;
        } else {
            int relativeStart = argInt(args[0], context);
            actualStart = relativeStart < 0
                    ? Math.max(len + relativeStart, 0)
                    : Math.min(relativeStart, len);
        }
        int actualSkipCount;
        int itemCount;
        if (args.length == 0) {
            actualSkipCount = 0;
            itemCount = 0;
        } else if (args.length == 1) {
            actualSkipCount = len - actualStart;
            itemCount = 0;
        } else {
            int sc = args[1] == null ? 0 : argInt(args[1], context);
            actualSkipCount = Math.min(Math.max(sc, 0), len - actualStart);
            itemCount = Math.max(args.length - 2, 0);
        }
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        int newLen = checkResultLength(len - actualSkipCount + itemCount);
        List<Object> result = new ArrayList<>(newLen);
        for (int i = 0; i < actualStart; i++) {
            result.add(specGet(target, String.valueOf(i), cc));
        }
        for (int i = 0; i < itemCount; i++) {
            result.add(args[i + 2]);
        }
        for (int i = actualStart + actualSkipCount; i < len; i++) {
            result.add(specGet(target, String.valueOf(i), cc));
        }
        return new JsArray(result);
    }

    private Object shift(Context context, Object[] args) {
        // Spec §23.1.3.27 Array.prototype.shift:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   3. If len = 0: Set(O, "length", 0, true); return undefined.
        //   4. first = Get(O, "0").
        //   5-7. Repeat for k = 1 to len-1:
        //          fromKey = ToString(k); toKey = ToString(k-1)
        //          if HasProperty(O, fromKey): Set(O, toKey, Get(O, fromKey), true)
        //          else:                       DeletePropertyOrThrow(O, toKey)
        //   8. DeletePropertyOrThrow(O, ToString(len-1)).
        //   9. Set(O, "length", len-1, true).
        // Get/Set/Delete walk the proto chain so accessors / inherited indices
        // (Array.prototype[i] = …) fire at the spec-correct steps — covers
        // test262 S15.4.4.9_A4_T1 / A4_T2 (inherited proto value surfaces at
        // toKey when fromKey is a hole). On a generic ObjectLike receiver
        // (test262 S15.4.4.9_A2_* cluster: obj.shift = Array.prototype.shift)
        // the same per-index Set / Delete writes back to the receiver — the
        // snapshot path we used to take here was non-spec.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        if (len == 0) {
            setLength(target, 0, cc);
            return Terms.UNDEFINED;
        }
        Object first = specGet(target, "0", cc);
        for (int k = 1; k < len; k++) {
            String fromKey = String.valueOf(k);
            String toKey = String.valueOf(k - 1);
            if (hasPropertyChain(target, fromKey)) {
                specSet(target, toKey, specGet(target, fromKey, cc), cc);
            } else {
                specDelete(target, toKey);
            }
        }
        specDelete(target, String.valueOf(len - 1));
        setLength(target, len - 1, cc);
        return first;
    }

    private Object unshift(Context context, Object[] args) {
        // Spec §23.1.3.32 Array.prototype.unshift:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   4. If argCount > 0:
        //      Repeat for k = len down to 1:
        //        from = ToString(k-1); to = ToString(k+argCount-1)
        //        if HasProperty(O, from): Set(O, to, Get(O, from), true)
        //        else:                    DeletePropertyOrThrow(O, to)
        //      Repeat for j = 0 to argCount-1: Set(O, ToString(j), items[j], true)
        //   5. Set(O, "length", len + argCount, true).
        // Move loop dispatches through Get/Set/Delete so a proto-installed
        // accessor at an intermediate index fires at the spec-correct step
        // (test262 S15.4.4.13_A4_T2: inherited index surfaces at the moved-to
        // slot when the source slot is a hole). Per-arg Set walks proto
        // setters so a setter installed on Array.prototype["0"] fires
        // (set-length-array-length-is-non-writable.js unshift variant). On a
        // generic ObjectLike receiver (test262 S15.4.4.13_A2_* cluster: obj.
        // unshift = Array.prototype.unshift) the same Set / Delete writes
        // back to the receiver.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return 0;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        int argCount = args.length;
        if (argCount > 0) {
            if (len == Integer.MAX_VALUE) {
                checkLengthLimit(target, cc, argCount);
            }
            for (int k = len - 1; k >= 0; k--) {
                String fromKey = String.valueOf(k);
                String toKey = String.valueOf(k + argCount);
                if (hasPropertyChain(target, fromKey)) {
                    specSet(target, toKey, specGet(target, fromKey, cc), cc);
                } else {
                    specDelete(target, toKey);
                }
            }
            for (int j = 0; j < argCount; j++) {
                specSet(target, String.valueOf(j), args[j], cc);
            }
        }
        int newLen = len + argCount;
        setLength(target, newLen, cc);
        return newLen;
    }

    private Object lastIndexOf(Context context, Object[] args) {
        // Spec §23.1.3.18: HasProperty-skipping reverse search, IsStrictlyEqual.
        if (args.length == 0) return -1;
        Object searchElement = args[0];
        Object thisObj = context.getThisObject();
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = thisObj instanceof ObjectLike o ? o : Terms.toObjectLike(thisObj);
        int len = target == null ? 0 : lengthOf(target, cc);
        if (len == 0) return -1;
        int fromIndex = len - 1;
        if (args.length > 1) {
            // unlike the other index arguments, an explicit undefined is 0 here (step 4)
            fromIndex = argInt(args[1], context);
            if (fromIndex < 0) fromIndex = len + fromIndex;
            else if (fromIndex >= len) fromIndex = len - 1;
        }
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        if (fromIndex < 0) return -1;
        int[] result = {-1};
        specIterate(target, len, fromIndex, false, true, cc, (k, v) -> {
            if (Terms.strictEq(v, searchElement)) {
                result[0] = k;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object pop(Context context, Object[] args) {
        // Spec §23.1.3.20 Array.prototype.pop:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   3. If len = 0: Set(O, "length", +0, true); return undefined.
        //   4. Else: element = Get(O, ToString(len-1));
        //            DeletePropertyOrThrow(O, ToString(len-1));
        //            Set(O, "length", len-1, true); return element.
        // The Get walks the proto chain when the index is a hole — proto-
        // installed accessors (Array.prototype["last"] = {get:…}) fire
        // during pop, observable via call-count assertions in
        // set-length-array-length-is-non-writable.js. The length-set happens
        // AFTER the Get / Delete, so a getter side-effect that makes length
        // non-writable still throws at the spec-correct step. On JsArray the
        // explicit Delete is redundant with {@link JsArray.ArrayLength#applySet}'s
        // truncate (which removes trailing entries), but kept for spec-shape
        // uniformity — a no-op when truncate succeeds.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike target = toReceiver(context.getThisObject());
        if (target == null) return Terms.UNDEFINED;
        int len = lengthOf(target, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        if (len == 0) {
            setLength(target, 0, cc);
            return Terms.UNDEFINED;
        }
        int newLen = len - 1;
        String index = String.valueOf(newLen);
        Object element = specGet(target, index, cc);
        specDelete(target, index);
        setLength(target, newLen, cc);
        return element;
    }

    private Object at(Context context, Object[] args) {
        CoreContext cc = context instanceof CoreContext c ? c : null;
        ObjectLike target = toReceiver(context.getThisObject());
        int len = lengthOf(target, cc);
        int index = hasArg(args, 0) ? argInt(args[0], context) : 0;
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        if (index < 0) {
            index = len + index;
        }
        if (index < 0 || index >= len) {
            return Terms.UNDEFINED;
        }
        // read after the conversion, which can run user code that changes the array
        if (target instanceof JsArray arr && !arr.hasAnyDescriptor()) {
            List<Object> list = arr.toList();
            if (index < list.size() && list.get(index) != JsArray.HOLE) {
                return list.get(index);
            }
        } // an absent index may be inherited
        return specGet(target, String.valueOf(index), cc);
    }

    private Object copyWithin(Context context, Object[] args) {
        // Spec §23.1.3.4 Array.prototype.copyWithin:
        //   1. O = ToObject(this).  2. len = ToLength(Get(O, "length")).
        //   3-10. to, from, finalEnd, count via relative-index clamps.
        //   11. direction = (from < to && to < from + count) ? -1 : 1
        //       (high→low when source range overlaps destination start).
        //   12. While count > 0: HasProperty(O, fromKey) ? Set(O, toKey, Get)
        //       : DeletePropertyOrThrow(O, toKey). Step from/to by direction.
        //   13. Return O.
        // Per-index dispatch threads accessor descriptors and supports
        // generic ObjectLike receivers — the previous snapshot-and-replace
        // path didn't write back to a non-array `this`.
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        ObjectLike receiver = toReceiver(context.getThisObject());
        if (receiver == null) return Terms.UNDEFINED;
        int len = lengthOf(receiver, cc);
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        int to = 0;
        if (args.length > 0 && args[0] != null) {
            int rel = argInt(args[0], context);
            to = rel < 0 ? Math.max(len + rel, 0) : Math.min(rel, len);
        }
        int from = 0;
        if (args.length > 1 && args[1] != null) {
            int rel = argInt(args[1], context);
            from = rel < 0 ? Math.max(len + rel, 0) : Math.min(rel, len);
        }
        int finalEnd = len;
        if (hasArg(args, 2)) {
            int rel = argInt(args[2], context);
            finalEnd = rel < 0 ? Math.max(len + rel, 0) : Math.min(rel, len);
        }
        if (cc != null && cc.isError()) return Terms.UNDEFINED;
        int count = Math.min(finalEnd - from, len - to);
        int direction;
        if (from < to && to < from + count) {
            direction = -1;
            from += count - 1;
            to += count - 1;
        } else {
            direction = 1;
        }
        while (count > 0) {
            String fromKey = String.valueOf(from);
            String toKey = String.valueOf(to);
            if (hasPropertyChain(receiver, fromKey)) {
                specSet(receiver, toKey, specGet(receiver, fromKey, cc), cc);
            } else {
                specDelete(receiver, toKey);
            }
            from += direction;
            to += direction;
            count--;
        }
        return receiver;
    }

    private Object keys(Context context, Object[] args) {
        return IterUtils.toIteratorObject(arrayIterator(context, IterationKind.KEYS));
    }

    private Object values(Context context, Object[] args) {
        // Spec §23.1.3.36: returns an Array Iterator object (next/value/done),
        // not the raw backing list — so `arr.values().next()` works.
        return IterUtils.toIteratorObject(arrayIterator(context, IterationKind.VALUES));
    }

    private Object entries(Context context, Object[] args) {
        return IterUtils.toIteratorObject(arrayIterator(context, IterationKind.ENTRIES));
    }

    private enum IterationKind {KEYS, VALUES, ENTRIES}

    /** %ArrayIteratorPrototype%.next (§23.1.5.2.1): each step re-reads the receiver's
     *  length and, unless only keys are asked for, Gets the element. */
    private static JsIterator arrayIterator(Context context, IterationKind kind) {
        ObjectLike target = toReceiver(context.getThisObject());
        CoreContext cc = context instanceof CoreContext cx ? cx : null;
        return new JsIterator() {
            int i = 0;
            boolean done;
            boolean lengthRead; // hasNext() then next() read the length once per step

            @Override
            public boolean hasNext() {
                if (!done && !lengthRead) {
                    done = i >= lengthOf(target, cc);
                    lengthRead = !done;
                }
                return !done;
            }

            @Override
            public Object next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                lengthRead = false;
                int index = i++;
                if (kind == IterationKind.KEYS) {
                    return index;
                }
                Object value = specGet(target, String.valueOf(index), cc);
                if (kind == IterationKind.VALUES) {
                    return value;
                }
                List<Object> pair = new ArrayList<>(2);
                pair.add(index);
                pair.add(value);
                return new JsArray(pair);
            }
        };
    }

    private Object findLast(Context context, Object[] args) {
        // Spec §23.1.3.11: visits every index len-1..0 (NO HasProperty filter).
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.findLast"),
                args, 1);
        Object thisObj = context.getThisObject();
        Object[] result = {Terms.UNDEFINED};
        specIterate(context, false, false, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (Terms.isTruthy(r)) {
                result[0] = v;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object findLastIndex(Context context, Object[] args) {
        JsCallable callable = bindThis(requireCallable(args, "Array.prototype.findLastIndex"),
                args, 1);
        Object thisObj = context.getThisObject();
        int[] result = {-1};
        specIterate(context, false, false, (k, v) -> {
            Object r = Interpreter.call(callable, context, new Object[]{v, k, thisObj});
            if (Terms.isTruthy(r)) {
                result[0] = k;
                return false;
            }
            return true;
        });
        return result[0];
    }

    private Object withMethod(Context context, Object[] args) {
        List<Object> thisArray = rawList(context);
        int size = thisArray.size();
        int index = hasArg(args, 0) ? argInt(args[0], context) : 0;
        if (context instanceof CoreContext cc && cc.isError()) return Terms.UNDEFINED;
        if (index < 0) {
            index = size + index;
        }
        if (index < 0 || index >= size) {
            throw JsErrorException.rangeError("Invalid index : " + Terms.toStringCoerce(args.length > 0 ? args[0] : 0, null));
        }
        Object value = args.length > 1 ? args[1] : Terms.UNDEFINED;
        // Create a copy of the original array
        List<Object> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) { // a hole, or an index gone since `size` was read, is undefined
            result.add(i < thisArray.size() ? JsArray.unwrapHole(thisArray.get(i)) : Terms.UNDEFINED);
        }
        // Replace the value at the specified index
        result.set(index, value);
        return new JsArray(result);
    }

    private Object group(Context context, Object[] args) {
        List<Object> thisArray = rawList(context);
        JsCallable callable = requireCallable(args, "Array.prototype.group");
        Map<String, List<Object>> groups = new HashMap<>();
        for (KeyValue kv : jsEntries(context)) {
            Object key = Interpreter.call(callable, context, new Object[]{kv.value(), kv.index(), thisArray});
            String keyStr = key == null ? "null" : key.toString();
            if (!groups.containsKey(keyStr)) {
                groups.put(keyStr, new ArrayList<>());
            }
            groups.get(keyStr).add(kv.value());
        }
        JsObject result = new JsObject();
        for (Map.Entry<String, List<Object>> entry : groups.entrySet()) {
            result.putMember(entry.getKey(), entry.getValue());
        }
        return result;
    }

}
