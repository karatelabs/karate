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

import java.util.Collection;
import java.util.List;

public class JsJava implements SimpleObject {

    final ExternalBridge bridge;

    JsJava(ExternalBridge bridge) {
        if (bridge == null) {
            throw new RuntimeException("java bridge not enabled");
        }
        this.bridge = bridge;
    }

    @Override
    public Collection<String> jsKeys() {
        return List.of("type", "to");
    }

    @Override
    public Object jsGet(String name) {
        return switch (name) {
            case "type" -> (JsInvokable) args -> {
                String className = (String) args[0];
                // forType() returns null on ClassNotFoundException — that
                // null-as-sentinel contract is needed by PropertyAccess for
                // the dotted-FQN probe, so we keep it. But here the script
                // explicitly asked for this class; a null result must surface
                // as a real error rather than silently propagating and
                // failing later as "cannot read properties of null".
                ExternalAccess type = bridge.forType(className);
                if (type == null) {
                    throw JsErrorException.typeError("Java.type: class not found: " + className);
                }
                return type;
            };
            case "to" -> (JsInvokable) args -> to(args.length > 0 ? args[0] : null, args.length > 1 ? args[1] : null);
            default -> throw JsErrorException.typeError("no such api on Java: " + name);
        };
    }

    /**
     * {@code Java.to(value, type)}, kept for scripts written for the GraalJS {@code Java}
     * object. A JS array already is a Java List and converts itself where a Java method takes
     * an array, so this is rarely needed: with an array type name ({@code 'java.lang.String[]'},
     * {@code 'int[][]'}) it builds that array, with no type it returns the Java value, with
     * any other type (a name or a {@code Java.type(...)}) it returns the value if it is one,
     * and a value that does not fit the type is a TypeError.
     */
    private Object to(Object value, Object type) {
        Object javaValue = value instanceof ExternalAccess ea ? ea.getJavaValue() : Engine.toJava(value);
        if (type == null || type == Terms.UNDEFINED) {
            return javaValue;
        }
        Class<?> target = toClass(type);
        if (javaValue == null) {
            if (target.isPrimitive()) {
                throw JsErrorException.typeError("Java.to: cannot convert null to " + target.getTypeName());
            }
            return null;
        }
        if (target.isArray() && javaValue instanceof List<?> list) {
            Object array = JavaUtils.listToArray(list, target.getComponentType());
            if (array != null) {
                return array;
            }
        } else if (target.isInstance(javaValue)) {
            return javaValue;
        }
        throw JsErrorException.typeError("Java.to: cannot convert " + javaValue.getClass().getTypeName() + " to " + target.getTypeName());
    }

    private Class<?> toClass(Object type) {
        if (type instanceof ExternalAccess ea && ea.getJavaValue() instanceof Class<?> c) {
            return c;
        }
        if (!(type instanceof String name)) {
            throw JsErrorException.typeError("Java.to: type must be a class name or a Java.type(), was: " + type);
        }
        if (name.endsWith("[]")) {
            return toClass(name.substring(0, name.length() - 2)).arrayType();
        }
        Class<?> primitive = switch (name) {
            case "int" -> int.class;
            case "long" -> long.class;
            case "double" -> double.class;
            case "float" -> float.class;
            case "short" -> short.class;
            case "byte" -> byte.class;
            case "char" -> char.class;
            case "boolean" -> boolean.class;
            default -> null;
        };
        if (primitive != null) {
            return primitive;
        }
        ExternalAccess ea = bridge.forType(name);
        if (ea == null || !(ea.getJavaValue() instanceof Class<?> c)) {
            throw JsErrorException.typeError("Java.to: class not found: " + name);
        }
        return c;
    }

}
