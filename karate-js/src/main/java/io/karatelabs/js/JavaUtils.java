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

import java.lang.reflect.*;
import java.util.*;

public class JavaUtils {

    static String jsTypeName(Class<?> clazz) {
        if (clazz == null) return "Object";
        if (Map.class.isAssignableFrom(clazz)) return "Object";
        if (List.class.isAssignableFrom(clazz)) return "Array";
        if (clazz.isArray()) return "Array";
        if (clazz == String.class) return "String";
        if (Number.class.isAssignableFrom(clazz) || clazz == int.class
                || clazz == double.class || clazz == long.class
                || clazz == float.class || clazz == short.class
                || clazz == byte.class) return "Number";
        if (clazz == Boolean.class || clazz == boolean.class) return "Boolean";
        if (clazz == Character.class || clazz == char.class) return "String";
        if (Set.class.isAssignableFrom(clazz)) return "Set";
        return clazz.getSimpleName();
    }

    static Object construct(Class<?> clazz, Object[] args) {
        Constructor<?> constructor = findConstructor(clazz, args);
        try {
            return constructor.newInstance(args);
        } catch (InvocationTargetException e) {
            // a throwing constructor body is the Java code's own error, not a
            // construction failure — surface it exactly as invokeStatic does
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(cause == null ? e.getMessage() : cause.getMessage(), cause);
        } catch (IllegalArgumentException e) {
            throw noMatchingConstructor(clazz, args);
        } catch (ReflectiveOperationException e) {
            throw JsErrorException.typeError(jsTypeName(clazz) + " is not a constructor");
        }
    }

    private static JsErrorException noMatchingConstructor(Class<?> clazz, Object[] args) {
        StringBuilder sb = new StringBuilder();
        for (Object arg : args) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(arg == null ? "null" : jsTypeName(arg.getClass()));
        }
        return JsErrorException.typeError(jsTypeName(clazz) + " has no constructor matching (" + sb + ")");
    }

    static Object invokeStatic(Class<?> clazz, String name, Object[] args) {
        Method method = findMethod(clazz, name, args);
        if (method == null) {
            throw JsErrorException.typeError("." + name + " is not a function (called on " + jsTypeName(clazz) + ")");
        }
        try {
            return invoke(null, method, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(cause == null ? e.getMessage() : cause.getMessage(), cause);
        } catch (IllegalAccessException e) {
            throw JsErrorException.typeError("." + name + " is not accessible (on " + jsTypeName(clazz) + ")");
        }
    }

    static Object invoke(Object object, String name, Object[] args) {
        Method method = findMethod(object.getClass(), name, args);
        if (method == null) {
            throw JsErrorException.typeError("." + name + " is not a function (called on " + jsTypeName(object.getClass()) + ")");
        }
        try {
            return invoke(object, method, args);
        } catch (InvocationTargetException e) {
            // Unwrap so the underlying Java exception (and its message) reaches the caller
            // and can become a JS-catchable JsError at the host-function boundary.
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(cause == null ? e.getMessage() : cause.getMessage(), cause);
        } catch (IllegalAccessException e) {
            throw JsErrorException.typeError("." + name + " is not accessible (on " + jsTypeName(object.getClass()) + ")");
        }
    }

    static Object getStatic(Class<?> clazz, String name) {
        try {
            Field field = clazz.getField(name);
            return field.get(null);
        } catch (Exception e) {
            if (clazz != null) {
                // Try getter method first (e.g., Base64.encoder -> Base64.getEncoder())
                Method getter = findStaticGetter(clazz, name);
                if (getter != null) {
                    try {
                        return getter.invoke(null, EMPTY);
                    } catch (Exception ex) {
                        throw JsErrorException.typeError("." + name + " is not a function (called on " + jsTypeName(clazz) + ")");
                    }
                }
                // Fall back to method reference
                for (Method m : clazz.getMethods()) {
                    if (m.getName().equals(name)) {
                        JavaType jc = new JavaType(clazz);
                        return jc.getMethod(name);
                    }
                }
                // Static nested class / enum: e.g. Foo.Bar where Bar is a member type
                for (Class<?> nested : clazz.getClasses()) {
                    if (nested.getSimpleName().equals(name)) {
                        return new JavaType(nested);
                    }
                }
            }
            throw JsErrorException.typeError("." + name + " is not a property (on " + jsTypeName(clazz) + ")");
        }
    }

    /** The bean accessor form of {@code name}: Locale.ROOT, so a Turkish default locale cannot turn "id" into "İd". */
    private static String capitalize(String name) {
        return name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
    }

    private static Method findStaticGetter(Class<?> clazz, String name) {
        String getterSuffix = capitalize(name);
        Method method = findStaticMethod(clazz, "get" + getterSuffix);
        if (method == null) {
            method = findStaticMethod(clazz, "is" + getterSuffix);
        }
        return method;
    }

    private static Method findStaticMethod(Class<?> clazz, String name) {
        for (Method method : clazz.getMethods()) {
            if (method.getName().equals(name) && Modifier.isStatic(method.getModifiers())
                    && method.getParameterCount() == 0) {
                return method;
            }
        }
        return null;
    }

    static void setStatic(Class<?> clazz, String name, Object value) {
        try {
            Field field = clazz.getField(name);
            field.set(null, value);
        } catch (Exception e) {
            throw JsErrorException.typeError("cannot set ." + name + " (on " + jsTypeName(clazz) + ")");
        }
    }

    /**
     * Returned by {@link #getOrNotFound} when a Java object has no member of that name — the
     * <em>expected</em> outcome of a JS property read that misses, which is why it is a value
     * and not an exception. Never escapes into JS: the one caller
     * ({@code PropertyAccess.accessViaBridge}) turns it into {@code undefined}.
     */
    static final Object NOT_FOUND = new Object();

    /** A member that is a method, not a getter or field — resolved to a callable on read. */
    private static final Object METHOD_MARKER = new Object();

    /**
     * Per-class resolution of a property name to the getter / field / method that serves it,
     * or {@link #NOT_FOUND}. Every entry here — the misses above all — used to be recomputed on
     * every read, and computing one costs up to three {@code Class.getMethods()} array copies
     * and two JDK reflection exceptions. A miss is not exceptional: JS reads absent properties
     * constantly ({@code karate.properties['x'] || 'default'}), and a Map key that is not in the
     * Map arrives here too.
     * <p>
     * {@link ClassValue} rather than a static Map so an unloaded class takes its entry with it.
     * Keyed by concrete class, so a class redefined at runtime keeps its old resolution — Karate
     * is not a hot-swap host, and the alternative is paying the lookup forever.
     */
    private static final ClassValue<Map<String, Object>> MEMBERS = new ClassValue<>() {
        @Override
        protected Map<String, Object> computeValue(Class<?> type) {
            return new java.util.concurrent.ConcurrentHashMap<>();
        }
    };

    /**
     * A pathological script — {@code pojo[key]} over unbounded generated keys — would otherwise
     * grow the negative cache without limit. Past this, resolution still works, it just is not
     * remembered.
     */
    private static final int MEMBERS_LIMIT = 1024;

    private static Object resolveMember(Class<?> clazz, String name) {
        Map<String, Object> cache = MEMBERS.get(clazz);
        Object found = cache.get(name);
        if (found != null) {
            return found;
        }
        Object resolved = lookupMember(clazz, name);
        if (cache.size() < MEMBERS_LIMIT) {
            cache.put(name, resolved);
        }
        return resolved;
    }

    private static Object lookupMember(Class<?> clazz, String name) {
        Method getter = findGetter(clazz, name);
        if (getter != null) {
            return getter;
        }
        try {
            return clazz.getField(name);
        } catch (Exception e) {
            // no public field of that name — fall through to the method scan
        }
        for (Method m : clazz.getMethods()) {
            if (m.getName().equals(name)) {
                return METHOD_MARKER;
            }
        }
        return NOT_FOUND;
    }

    /** Whether {@code object}'s class has a public getter, field or method serving {@code name}. */
    static boolean hasMember(Object object, String name) {
        return resolveMember(object.getClass(), name) != NOT_FOUND;
    }

    static Object get(Object object, String name) {
        Object result = getOrNotFound(object, name);
        if (result == NOT_FOUND) {
            throw JsErrorException.typeError("no instance property: " + name);
        }
        return result;
    }

    /**
     * {@link #get} for callers that treat "no such property" as an ordinary answer rather than
     * an error — the JS bridge, which turns it into {@code undefined}. Building a TypeError for
     * that, stack trace and all, was pure cost on a path that discards it. A getter that throws
     * still raises, because that is a real failure.
     */
    static Object getOrNotFound(Object object, String name) {
        Object member = resolveMember(object.getClass(), name);
        if (member == NOT_FOUND) {
            return NOT_FOUND;
        }
        if (member == METHOD_MARKER) {
            return new JavaObject(object).getMethod(name);
        }
        try {
            if (member instanceof Field field) {
                return field.get(object);
            }
            return ((Method) member).invoke(object, EMPTY);
        } catch (Exception e) {
            throw JsErrorException.typeError("cannot get ." + name + " (on " + jsTypeName(object.getClass()) + ")");
        }
    }

    static void set(Object object, String name, Object value) {
        String setterName = "set" + capitalize(name);
        Object[] args = new Object[]{value};
        try {
            Method method = findMethod(object.getClass(), setterName, args);
            if (method == null) {
                throw new RuntimeException("no such method: " + setterName);
            }
            method.invoke(object, args);
        } catch (Exception e) {
            throw JsErrorException.typeError("cannot set ." + name + " (on " + jsTypeName(object.getClass()) + ")");
        }
    }

    //==================================================================================================================
    //
    static final Object[] EMPTY = new Object[0];

    private static Class<?>[] paramTypes(Object[] args) {
        Class<?>[] paramTypes = new Class[args.length];
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            paramTypes[i] = arg == null ? Object.class : arg.getClass();
        }
        return paramTypes;
    }

    private static Object invoke(Object object, Method method, Object[] args) throws InvocationTargetException, IllegalAccessException {
        if (method.isVarArgs()) {
            Class<?>[] paramTypes = method.getParameterTypes();
            int fixedCount = paramTypes.length - 1;
            Class<?> varArgArrayType = paramTypes[fixedCount];
            // if caller already passed the correct array type, use standard invocation
            if (args.length == paramTypes.length && args[fixedCount] != null
                    && varArgArrayType.isAssignableFrom(args[fixedCount].getClass())) {
                return method.invoke(object, args);
            }
            // pack individual args into varargs array
            Object[] invokeArgs = new Object[paramTypes.length];
            for (int i = 0; i < fixedCount; i++) {
                invokeArgs[i] = args[i];
            }
            Class<?> componentType = varArgArrayType.getComponentType();
            int varArgCount = Math.max(0, args.length - fixedCount);
            Object varArgArray = Array.newInstance(componentType, varArgCount);
            for (int i = 0; i < varArgCount; i++) {
                Array.set(varArgArray, i, args[fixedCount + i]);
            }
            invokeArgs[fixedCount] = varArgArray;
            return method.invoke(object, invokeArgs);
        }
        Class<?>[] paramTypes = method.getParameterTypes();
        // pack trailing args into a non-varargs Object[] parameter, unless the caller already passed one
        if (paramTypes.length > 0 && paramTypes[paramTypes.length - 1].equals(Object[].class)
                && !(args.length == paramTypes.length && args[args.length - 1] instanceof Object[])) {
            List<Object> argsList = new ArrayList<>();
            for (int i = 0; i < (paramTypes.length - 1); i++) {
                argsList.add(args[i]);
            }
            List<Object> lastArg = new ArrayList<>();
            for (int i = paramTypes.length - 1; i < args.length; i++) {
                lastArg.add(args[i]);
            }
            argsList.add(lastArg.toArray());
            return method.invoke(object, argsList.toArray());
        } else {
            return method.invoke(object, args);
        }
    }

    private static Method findGetter(Class<?> clazz, String name) {
        if (name.isEmpty()) {
            return null;
        }
        String getterSuffix = capitalize(name);
        Method method = findMethod(clazz, "get" + getterSuffix, EMPTY);
        if (method == null) {
            method = findMethod(clazz, "is" + getterSuffix, EMPTY);
        }
        return method;
    }

    private static Constructor<?> findConstructor(Class<?> clazz, Object[] args) {
        if (clazz.isInterface() || java.lang.reflect.Modifier.isAbstract(clazz.getModifiers())
                || clazz.getConstructors().length == 0) {
            throw JsErrorException.typeError(jsTypeName(clazz) + " is not a constructor");
        }
        try {
            return clazz.getConstructor(paramTypes(args));
        } catch (Exception e) {
            for (Constructor<?> constructor : clazz.getConstructors()) {
                Class<?>[] argTypes = constructor.getParameterTypes();
                if (match(argTypes, args)) {
                    return constructor;
                }
            }
        }
        throw noMatchingConstructor(clazz, args);
    }

    private static Method findMethod(Class<?> clazz, String name, Object[] args) {
        Method method = findMethodDirect(clazz, name, args);
        if (method == null) {
            return null;
        }
        // Check if the method's declaring class is accessible (public and exported)
        // If not, find the same method on an accessible interface or superclass
        // This handles internal JDK classes like ImmutableCollections$ListN
        Class<?> declaringClass = method.getDeclaringClass();
        if (!Modifier.isPublic(declaringClass.getModifiers()) || isModuleRestricted(declaringClass)) {
            Method accessibleMethod = findAccessibleMethod(clazz, name, method.getParameterTypes());
            if (accessibleMethod != null) {
                return accessibleMethod;
            }
        }
        return method;
    }

    private static Method findMethodDirect(Class<?> clazz, String name, Object[] args) {
        try {
            return clazz.getMethod(name, paramTypes(args));
        } catch (Exception e) {
            for (Method method : clazz.getMethods()) {
                if (method.getName().equals(name)) {
                    Class<?>[] argTypes = method.getParameterTypes();
                    if (match(argTypes, args)) {
                        return method;
                    }
                }
            }
            return null;
        }
    }

    private static boolean isModuleRestricted(Class<?> clazz) {
        // Check if the class is in a module that restricts reflective access
        // Internal JDK classes like ImmutableCollections$ListN are in java.base but not exported
        Module module = clazz.getModule();
        if (module == null || !module.isNamed()) {
            return false;
        }
        String packageName = clazz.getPackageName();
        // If the package is not exported to our module, it's restricted
        return !module.isExported(packageName, JavaUtils.class.getModule());
    }

    private static Method findAccessibleMethod(Class<?> clazz, String name, Class<?>[] paramTypes) {
        // First try interfaces (most common case: List, Map, Set, etc.)
        for (Class<?> iface : clazz.getInterfaces()) {
            try {
                Method method = iface.getMethod(name, paramTypes);
                if (Modifier.isPublic(iface.getModifiers())) {
                    return method;
                }
            } catch (NoSuchMethodException e) {
                // Continue to next interface
            }
        }
        // Then try superclass chain
        Class<?> superclass = clazz.getSuperclass();
        while (superclass != null && superclass != Object.class) {
            if (Modifier.isPublic(superclass.getModifiers()) && !isModuleRestricted(superclass)) {
                try {
                    return superclass.getMethod(name, paramTypes);
                } catch (NoSuchMethodException e) {
                    // Continue to parent
                }
            }
            // Also check interfaces of superclass
            for (Class<?> iface : superclass.getInterfaces()) {
                try {
                    Method method = iface.getMethod(name, paramTypes);
                    if (Modifier.isPublic(iface.getModifiers())) {
                        return method;
                    }
                } catch (NoSuchMethodException e) {
                    // Continue
                }
            }
            superclass = superclass.getSuperclass();
        }
        return null;
    }

    private static boolean matchSingle(Class<?> type, Object arg) {
        if (arg == null) {
            return true;
        }
        if (type.equals(int.class)) return arg instanceof Integer;
        if (type.equals(double.class)) return arg instanceof Number;
        if (type.equals(long.class)) return arg instanceof Integer || arg instanceof Long;
        if (type.equals(boolean.class)) return arg instanceof Boolean;
        if (type.equals(byte.class)) return arg instanceof Byte;
        if (type.equals(char.class)) return arg instanceof Character;
        if (type.equals(float.class)) return arg instanceof Number;
        if (type.equals(short.class)) return arg instanceof Short;
        return type.isAssignableFrom(arg.getClass());
    }

    /**
     * Whether a method with these parameter types accepts {@code args}. A JS array (a List)
     * matches an array parameter only if every element fits the component type, and is
     * converted to that array in {@code args} only once the whole signature has matched, so
     * a rejected overload neither throws nor leaves the next candidate a converted argument.
     */
    private static boolean match(Class<?>[] types, Object[] args) {
        Object[] converted = new Object[args.length];
        boolean matched = matchArgs(types, args, converted);
        if (matched) {
            for (int i = 0; i < args.length; i++) {
                if (converted[i] != null) {
                    args[i] = converted[i];
                }
            }
        }
        return matched;
    }

    private static boolean matchArgs(Class<?>[] types, Object[] args, Object[] converted) {
        boolean lastIsArray = types.length > 0 && types[types.length - 1].isArray();
        for (int i = 0; i < types.length; i++) {
            if (i >= args.length) {
                // allow zero varargs elements
                return lastIsArray && i == types.length - 1;
            }
            Object arg = args[i];
            Class<?> argType = types[i];
            if (argType.isArray()) {
                if (arg instanceof List<?> list) {
                    Object array = listToArray(list, argType.getComponentType());
                    if (array == null) {
                        return false;
                    }
                    converted[i] = array;
                } else if (arg != null) {
                    if (argType.isAssignableFrom(arg.getClass())) {
                        // already the correct array type
                    } else if (i == types.length - 1 && matchSingle(argType.getComponentType(), arg)) {
                        // varargs: individual element matching component type
                    } else {
                        return false;
                    }
                }
                if (i == (types.length - 1)) { // var args
                    // validate any extra args match the component type
                    Class<?> componentType = argType.getComponentType();
                    for (int k = i + 1; k < args.length; k++) {
                        if (!matchSingle(componentType, args[k])) {
                            return false;
                        }
                    }
                    return true;
                }
                continue;
            }
            if (!matchSingle(argType, arg)) {
                return false;
            }
        }
        return types.length == args.length;
    }

    /** The list as an array of {@code componentType}, or null if an element does not fit. */
    static Object listToArray(List<?> list, Class<?> componentType) {
        int count = list.size();
        Object result = Array.newInstance(componentType, count);
        for (int j = 0; j < count; j++) {
            Object item = list.get(j);
            if (componentType.isArray() && item instanceof List<?> nested) { // int[][] from [[1], [2]]
                item = listToArray(nested, componentType.getComponentType());
                if (item == null) {
                    return null;
                }
            } else if (item == null ? componentType.isPrimitive() : !matchSingle(componentType, item)) {
                return null;
            }
            try {
                Array.set(result, j, item);
            } catch (IllegalArgumentException e) { // a narrowing the array store refuses, e.g. double into float[]
                return null;
            }
        }
        return result;
    }

    /**
     * Deliberately thin Java-bean → Map conversion. Used by
     * {@link JavaObject#toMap()} when JS code does {@code Object.keys(bean)}
     * or {@code JSON.stringify(bean)} against a host object.
     *
     * <p>Pass-through for the JSON-shape types (Map, List/Array, String,
     * Number, Boolean, null). For anything else, a shallow public-getter +
     * public-field walk produces a {@link LinkedHashMap}. This is enough for
     * debugging/inspection of plain POJOs; it does NOT replicate the json-smart
     * ASM bean unpacker's full surface (Lombok beans, JPA entities with
     * side-effecting getters, JDK temporals, Optional, Enum/BigDecimal coercion,
     * {@code byte[]} → base64, etc.).
     *
     * <p>Consumers needing the rich surface (e.g. karate-core, which still
     * depends on json-smart) should convert Java objects to Map/List at the
     * bind boundary before they reach karate-js, rather than expanding this
     * stub.
     */
    @SuppressWarnings("unchecked")
    static Object toMap(Object object) {
        if (object == null) {
            return null;
        }
        if (object instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) object;
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(k, toMap(v)));
            return result;
        }
        if (object instanceof List) {
            List<Object> list = (List<Object>) object;
            List<Object> result = new ArrayList<>(list.size());
            for (Object v : list) {
                result.add(toMap(v));
            }
            return result;
        }
        // binary and dates are leaf values: byte[] crosses into JS as a Uint8Array,
        // and the JSON formatter renders both
        if (object instanceof byte[] || object instanceof java.util.Date
                || object.getClass().getPackageName().startsWith("java.time")) {
            return object;
        }
        if (object.getClass().isArray()) {
            int n = Array.getLength(object);
            List<Object> result = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                result.add(toMap(Array.get(object, i)));
            }
            return result;
        }
        if (object instanceof String || object instanceof Number || object instanceof Boolean
                || object instanceof Character) {
            return object;
        }
        return beanToMap(object);
    }

    private static Map<String, Object> beanToMap(Object object) {
        Map<String, Object> result = new LinkedHashMap<>();
        Class<?> clazz = object.getClass();
        // public getters (getXxx / isXxx — exclude getClass)
        for (Method m : clazz.getMethods()) {
            if (m.getParameterCount() != 0) continue;
            if (Modifier.isStatic(m.getModifiers())) continue;
            if (m.getDeclaringClass() == Object.class) continue;
            String name = m.getName();
            String prop;
            if (name.startsWith("get") && name.length() > 3 && !"getClass".equals(name)) {
                prop = decapitalize(name.substring(3));
            } else if (name.startsWith("is") && name.length() > 2
                    && (m.getReturnType() == boolean.class || m.getReturnType() == Boolean.class)) {
                prop = decapitalize(name.substring(2));
            } else {
                continue;
            }
            try {
                Object value = m.invoke(object);
                result.put(prop, value == object ? null : toMap(value));
            } catch (Exception e) {
                // skip getters that fail — keep the walk best-effort
            }
        }
        // public fields (e.g. final public fields not covered by a getter)
        for (Field f : clazz.getFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            String name = f.getName();
            if (result.containsKey(name)) continue;
            try {
                Object value = f.get(object);
                result.put(name, value == object ? null : toMap(value));
            } catch (Exception e) {
                // skip
            }
        }
        return result;
    }

    private static String decapitalize(String s) {
        if (s.isEmpty()) return s;
        // matches java.beans.Introspector.decapitalize: leave "URL" / "FOO" alone
        if (s.length() > 1 && Character.isUpperCase(s.charAt(1)) && Character.isUpperCase(s.charAt(0))) {
            return s;
        }
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    static Object convertIfArray(Object o) {
        // byte[] is binary, not a generic array: wrap it as JsUint8Array (the same
        // special-case Terms.toJsValue / toJsArray already make) so a Java method
        // returning byte[] round-trips back to byte[] at the external-call boundary,
        // instead of degrading to a List<Byte> that no longer reads as binary.
        switch (HostMirror.kind(o)) {
            case BYTES:
                return Terms.toJsValue(o);
            case JAVA_ARRAY:
                List<Object> list = new ArrayList<>();
                int count = Array.getLength(o);
                for (int i = 0; i < count; i++) {
                    list.add(Array.get(o, i));
                }
                return list;
            default:
                return o;
        }
    }

}
