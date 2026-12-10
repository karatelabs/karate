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
package io.karatelabs.js;

import java.util.Arrays;
import java.util.List;

/**
 * Minimal {@code Reflect} global exposing just enough surface to satisfy the
 * test262 {@code isConstructor.js} harness. Full {@code Reflect} stays
 * feature-gated via {@code expectations.yaml}; tests with the narrower
 * {@code Reflect.construct} / {@code Reflect.apply} feature keys run.
 */
class JsReflect extends JsObject {

    @Override
    protected Object resolveOwnIntrinsic(String name) {
        return switch (name) {
            case "construct" -> (JsCallable) this::construct;
            case "apply" -> (JsCallable) this::apply;
            case "ownKeys" -> (JsCallable) this::ownKeys;
            default -> null;
        };
    }

    private static final List<String> INTRINSIC_NAMES = List.of("construct", "apply", "ownKeys");

    /** §28.1.11 — [[OwnPropertyKeys]] in spec order: string keys, then the
     *  symbol values from the object's symbol store. */
    private Object ownKeys(Context context, Object[] args) {
        if (args.length < 1 || !(args[0] instanceof ObjectLike target)) {
            throw JsErrorException.typeError("Reflect.ownKeys called on non-object");
        }
        // §10.1.11.1 OrdinaryOwnPropertyKeys: integer indices ascending, then
        // strings in insertion order — the same helper Object.keys uses.
        // named half only for an array — toMap()'s index keys include holes,
        // and the spec index+length key set for arrays is a separate gap here
        List<Object> keys = new java.util.ArrayList<>(JsObject.orderedOwnKeys(
                target instanceof JsArray ja ? ja.namedPropsView().keySet() : target.toMap().keySet()));
        if (target instanceof JsObject jo) {
            keys.addAll(jo.ownSymbols());
        }
        return new JsArray(keys);
    }

    @Override
    protected Iterable<String> ownIntrinsicNames() {
        return INTRINSIC_NAMES;
    }

    // Reflect.construct(target, argumentsList[, newTarget])
    // Spec §28.1.2: throws TypeError if target or newTarget is not a constructor;
    // dispatches Construct(target, args, newTarget). For our minimal version,
    // newTarget mostly affects the result's [[Prototype]] — the test262
    // isConstructor harness only cares whether the call throws, so we use
    // newTarget purely as the constructable check when supplied.
    private Object construct(Context context, Object[] args) {
        Object t = javaTypeAsConstructor(args.length < 1 ? Terms.UNDEFINED : args[0], context);
        if (!(t instanceof JsCallable target)) {
            throw JsErrorException.typeError("Reflect.construct: target is not a constructor");
        }
        Object[] cArgs = listToArray(args.length >= 2 ? args[1] : null);
        JsCallable check = target;
        if (args.length >= 3) {
            if (!(javaTypeAsConstructor(args[2], context) instanceof JsCallable nt)) {
                throw JsErrorException.typeError("Reflect.construct: newTarget is not a constructor");
            }
            check = nt;
        }
        if (!check.isConstructable()) {
            throw JsErrorException.typeError("Reflect.construct: target is not a constructor");
        }
        if (!(context instanceof CoreContext cc)) {
            throw JsErrorException.typeError("Reflect.construct: bad context");
        }
        return Interpreter.constructFromHost(target, cArgs, cc);
    }

    // a Java type is constructable here exactly as under syntactic `new`
    private static Object javaTypeAsConstructor(Object o, Context context) {
        if (o instanceof ExternalAccess ea && ea.getJavaValue() instanceof Class
                && context instanceof CoreContext cc && cc.root.bridge != null) {
            return PropertyAccess.externalConstructor(ea);
        }
        return o;
    }

    // Reflect.apply(target, thisArgument, argumentsList) — spec §28.1.1.
    private Object apply(Context context, Object[] args) {
        if (args.length < 1 || !(args[0] instanceof JsCallable target)) {
            throw JsErrorException.typeError("Reflect.apply: target is not callable");
        }
        Object thisArg = args.length >= 2 ? args[1] : Terms.UNDEFINED;
        Object[] cArgs = listToArray(args.length >= 3 ? args[2] : null);
        if (target.isExternal()) {
            Interpreter.marshalExternalArgs(cArgs);
        }
        if (context instanceof CoreContext cc) {
            cc.thisObject = thisArg;
        }
        return Interpreter.call(target, context, cArgs);
    }

    private static Object[] listToArray(Object value) {
        if (value == null || value == Terms.UNDEFINED) {
            return new Object[0];
        }
        Object[] out = null;
        if (value instanceof List<?> list) {
            out = JsArray.rawElements(list).toArray();
        } else if (value instanceof Object[] arr) {
            // marshalling rewrites the array in place: a raw Java array is the
            // caller's, and its component type may not admit the converted value
            out = Arrays.copyOf(arr, arr.length, Object[].class);
        }
        if (out != null) {
            for (int i = 0; i < out.length; i++) {
                out[i] = JsArray.unwrapHole(out[i]);
            }
            return out;
        }
        throw JsErrorException.typeError("argumentsList must be an iterable object");
    }

}
