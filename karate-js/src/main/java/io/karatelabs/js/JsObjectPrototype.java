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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Singleton prototype for Object instances.
 * Contains instance methods like toString, valueOf, hasOwnProperty.
 * This is the root of the prototype chain (its __proto__ is null).
 */
class JsObjectPrototype extends Prototype {

    /**
     * The default {@code Object.prototype.toString} implementation. Exposed so
     * pretty-printers (e.g. {@link JsConsole}) can detect a user-overridden
     * {@code toString} vs the default by reference identity.
     * <p>
     * Returns {@code "[object <Tag>]"} where {@code <Tag>} is — in spec order —
     * the value of {@code @@toStringTag} on the receiver (or its prototype chain)
     * if a string, otherwise the host-class-derived tag from {@link #builtinTag}:
     * {@code Array}/{@code Date}/{@code RegExp}/{@code Error}/{@code Map}/{@code Set}/
     * {@code Boolean}/{@code Number}/{@code String}/{@code Function}/{@code Null}/
     * {@code Undefined}, or {@code Object} for plain objects.
     * <p>
     * Declared BEFORE {@link #INSTANCE} so static-init order initializes it
     * first — the constructor reads it via {@code install("toString", DEFAULT_TO_STRING)}.
     */
    static final JsCallable DEFAULT_TO_STRING = (context, args) -> "[object " + tag(context.getThisObject()) + "]";

    static String tag(Object o) {
        if (o instanceof byte[] bytes) {
            o = new JsUint8Array(bytes);
        }
        // a host SimpleObject answers only its own names, and may refuse any other
        if (o instanceof ObjectLike ol && !(o instanceof SimpleObject) && ol.getMember("@@toStringTag") instanceof String s) {
            return s;
        }
        return builtinTag(o);
    }

    static final JsObjectPrototype INSTANCE = new JsObjectPrototype();

    private static String builtinTag(Object o) {
        if (o == null) return "Null";
        if (o == Terms.UNDEFINED) return "Undefined";
        HostMirror.Kind host = HostMirror.kind(o);
        if (o instanceof JsArray || host == HostMirror.Kind.LIST) return "Array";
        if (o instanceof JsDate || host == HostMirror.Kind.UTIL_DATE) return "Date";
        if (o instanceof JsRegex) return "RegExp";
        if (o instanceof JsError) return "Error";
        if (o instanceof JsSymbol) return "Symbol";
        if (o instanceof JsMap) return "Map";
        if (o instanceof JsSet) return "Set";
        if (o instanceof JsBoolean || o instanceof Boolean) return "Boolean";
        if (o instanceof JsString || o instanceof String) return "String";
        if (o instanceof JsNumber || o instanceof Number) return "Number";
        if (o instanceof JsFunctionNode fn) {
            // the @@toStringTag of GeneratorFunction.prototype and its siblings
            return fn.generator ? (fn.async ? "AsyncGeneratorFunction" : "GeneratorFunction")
                    : fn.async ? "AsyncFunction" : "Function";
        }
        if (o instanceof JsFunction) return "Function";
        if (o instanceof JsObject jo && jo.isJsFunction()) return "Function";
        // Bare JsCallable (e.g. JsInvokable lambdas in initGlobal) — not an
        // ObjectLike, so the spec's [[Call]] check applies. After R2 this also
        // wouldn't catch the JsString/JsNumber/JsBoolean/etc. wrappers (they
        // implement JsCallable AND ObjectLike), but they're already tagged
        // by the typed branches above.
        if (!(o instanceof ObjectLike) && o instanceof JsCallable) return "Function";
        return "Object";
    }

    private JsObjectPrototype() {
        super(null); // Object.prototype.__proto__ === null
        // toString stays unwrapped — JsConsole compares against DEFAULT_TO_STRING
        // by reference identity to detect a user-overridden toString.
        install("toString", DEFAULT_TO_STRING);
        // Spec §20.1.3.7 valueOf step 1: ToObject(this). Also §20.1.3.{2,4,7}
        // hasOwnProperty / propertyIsEnumerable / isPrototypeOf — all start
        // with O = ToObject(this), which throws on null/undefined per the
        // ToObject definition. Threaded uniformly via the small lambda
        // preamble below; the error message is the same as
        // Terms.requireObjectCoercible's so debug output is consistent.
        install("valueOf", 0, (context, args) -> {
            Object thisObj = context.getThisObject();
            requireObject(thisObj);
            return thisObj;
        });
        install("hasOwnProperty", 1, this::hasOwnProperty);
        install("isPrototypeOf", 1, this::isPrototypeOf);
        install("propertyIsEnumerable", 1, this::propertyIsEnumerable);
        install("toLocaleString", 0, this::toLocaleString);
        // Annex B.2.2 legacy accessor methods. Web-compat-mandated; thin
        // wrappers over Object.defineProperty (define*) and the prototype
        // chain walk (lookup*). Spec ordering: ToObject(this) gates first
        // (throws on null/undefined before any other side effects), then
        // IsCallable(getter/setter) on define*, then ToPropertyKey(P).
        install("__defineGetter__", 2, (ctx, args) -> defineAccessor(ctx, args, true));
        install("__defineSetter__", 2, (ctx, args) -> defineAccessor(ctx, args, false));
        install("__lookupGetter__", 1, (ctx, args) -> lookupAccessor(ctx, args, true));
        install("__lookupSetter__", 1, (ctx, args) -> lookupAccessor(ctx, args, false));
        // Spec §20.1.3.1: Object.prototype.constructor === Object — resolved
        // per access against the reading Engine's constructor instance.
        installConstructor("Object");
    }

    private static void requireObject(Object thisObj) {
        if (thisObj == null || thisObj == Terms.UNDEFINED) {
            throw JsErrorException.typeError("Cannot convert undefined or null to object");
        }
    }

    private static Object defineAccessor(Context context, Object[] args, boolean isGetter) {
        String label = isGetter
                ? "Object.prototype.__defineGetter__"
                : "Object.prototype.__defineSetter__";
        Object thisObj = context.getThisObject();
        Terms.requireObjectCoercible(thisObj, label);
        Object fn = args.length < 2 ? Terms.UNDEFINED : args[1];
        if (!(fn instanceof JsCallable callable)) {
            throw JsErrorException.typeError(label + ": Expecting function");
        }
        // ToPropertyKey runs AFTER IsCallable per spec — the getter-non-callable
        // test asserts the key's toString is never called when the function
        // arg is rejected.
        String key = args.length == 0 ? "undefined" : Terms.toPropertyKey(args[0]);
        Map<String, Object> desc = new LinkedHashMap<>();
        desc.put(isGetter ? "get" : "set", callable);
        desc.put("enumerable", true);
        desc.put("configurable", true);
        JsObjectConstructor objectConstructor =
                (JsObjectConstructor) context.getEngine().builtinConstructor("Object");
        objectConstructor.defineProperty(context, new Object[]{thisObj, key, desc});
        return Terms.UNDEFINED;
    }

    private static Object lookupAccessor(Context context, Object[] args, boolean isGetter) {
        String label = isGetter
                ? "Object.prototype.__lookupGetter__"
                : "Object.prototype.__lookupSetter__";
        Object thisObj = context.getThisObject();
        Terms.requireObjectCoercible(thisObj, label);
        String key = args.length == 0 ? "undefined" : Terms.toPropertyKey(args[0]);
        ObjectLike start = thisObj instanceof ObjectLike ol ? ol : Terms.toObjectLike(thisObj);
        // Spec walk: at each level inspect the OWN slot. Accessor → return
        // its getter/setter (or undefined when the slot lacks that half).
        // Data own slot → return undefined (lookup terminates without
        // continuing up the chain). Absent → continue to __proto__.
        for (ObjectLike current = start; current != null; current = current.getPrototype()) {
            PropertySlot slot = PropertyAccess.ownSlot(current, key);
            if (slot instanceof AccessorSlot acc) {
                JsCallable fn = isGetter ? acc.getter : acc.setter;
                return fn == null ? Terms.UNDEFINED : fn;
            }
            if (slot != null) return Terms.UNDEFINED;
        }
        return Terms.UNDEFINED;
    }

    // Spec §20.1.3.5 — toLocaleString defers to the receiver's own toString.
    // Default behavior on plain objects: invoke this.toString(). Throws
    // TypeError if `this` is null/undefined per the ToObject step.
    private Object toLocaleString(Context context, Object[] args) {
        Object thisObj = context.getThisObject();
        Terms.requireObjectCoercible(thisObj, "Object.prototype.toLocaleString");
        if (thisObj instanceof ObjectLike ol) {
            Object fn = ol.getMember("toString");
            if (fn instanceof JsCallable jsc) {
                CoreContext cc = context instanceof CoreContext c ? c : null;
                if (cc != null) {
                    return Interpreter.invokeGetter(jsc, ol, cc);
                }
                return Interpreter.call(jsc, context, new Object[0]);
            }
        }
        return Interpreter.call(DEFAULT_TO_STRING, context, args);
    }

    private Object isPrototypeOf(Context context, Object[] args) {
        if (args.length == 0 || !(args[0] instanceof ObjectLike target)) {
            return false;
        }
        Object thisObj = context.getThisObject();
        if (!(thisObj instanceof ObjectLike)) {
            return false;
        }
        ObjectLike cur = target.getPrototype();
        while (cur != null) {
            if (cur == thisObj) {
                return true;
            }
            cur = cur.getPrototype();
        }
        return false;
    }

    private Object propertyIsEnumerable(Context context, Object[] args) {
        // Spec §20.1.3.4 step 1: ToPropertyKey(V) BEFORE the ToObject(this)
        // step — the property-key coercion can throw too. step 2 is the
        // O = ToObject(this) gate that rejects null/undefined receivers.
        if (args.length == 0) {
            // The ToPropertyKey gate runs even with no arg — undefined → "undefined".
            // Continue with the spec preamble below before bailing on absence.
        }
        String prop = args.length == 0 ? "undefined" : Terms.toPropertyKey(args[0]);
        Object thisObj = context.getThisObject();
        requireObject(thisObj);
        // Reuse hasOwnProperty's own-key check, then layer the enumerable bit on top.
        // Returns false for non-own keys (including missing) and for own keys
        // whose attribute byte has ENUMERABLE cleared.
        if (!Terms.isTruthy(hasOwnProperty(context, args))) {
            return false;
        }
        if (thisObj instanceof JsObject jo) {
            return jo.isEnumerable(prop);
        }
        if (thisObj instanceof JsArray ja) {
            return ja.isEnumerable(prop);
        }
        if (thisObj instanceof Prototype p) {
            // Prototype singletons (Array.prototype, RegExp.prototype, …) own
            // built-in members whose attrs come from {@link Prototype#getOwnAttrs}.
            // Without this branch, accessor descriptors installed via
            // {@code installAccessor} (e.g. {@code RegExp.prototype.global})
            // wrongly report enumerable when called on the prototype itself.
            return (p.getOwnAttrs(prop) & PropertySlot.ENUMERABLE) != 0;
        }
        return true;
    }

    private Object hasOwnProperty(Context context, Object[] args) {
        // Spec §20.1.3.2 step 1: ToPropertyKey(V); step 2: ToObject(this).
        // Both can throw — keep the coercion order.
        JsSymbol sym = args.length == 0 ? null : JsSymbol.keyedBy(args[0]);
        String prop = args.length == 0 ? "undefined" : Terms.toPropertyKey(args[0]);
        Object thisObj = context.getThisObject();
        requireObject(thisObj);
        if (sym != null) {
            return thisObj instanceof JsObject jo && jo.hasSymbol(sym);
        }
        // Single dispatch through ObjectLike.isOwnProperty — JsObject /
        // JsArray / Prototype each override with the storage-specific check
        // (own-slot non-tombstoned, intrinsic-installed, or numeric-index
        // non-HOLE), and the interface default falls back to toMap for any
        // future ObjectLike. Raw Java Maps fall through to the Map branch.
        if (thisObj instanceof ObjectLike ol) {
            return ol.isOwnProperty(prop);
        }
        if (thisObj instanceof Map<?, ?> map) {
            return map.containsKey(prop);
        }
        return false;
    }

}
