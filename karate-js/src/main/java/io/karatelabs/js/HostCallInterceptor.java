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

/**
 * Makes each call JS code places to a host function (a {@link JavaCallable} the embedder
 * bound, or one a host object handed out): a call written in the script, a promise
 * reaction or timer callback, {@code Function.prototype.call} / {@code apply} / a bound
 * function, and {@code Reflect.apply}. What {@link #call} returns is the call's result
 * and what it throws is the call's error, so an implementation can refuse a call, or
 * see an exception before a {@code try/catch} or a promise in the script takes it.
 * <p>
 * A host function a built-in invokes as its callback ({@code [1].forEach(hostFn)}) is
 * called directly, not through here.
 */
@FunctionalInterface
public interface HostCallInterceptor {

    /** Make the call, normally as {@code fn.call(context, args)}. */
    Object call(JavaCallable fn, Context context, Object[] args);

}
