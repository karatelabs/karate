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
 * Makes every call a script places to a host function (a {@link JavaCallable} the embedder
 * bound, or one a host object handed out), whatever places it: a call written in the script,
 * {@code Function.prototype.call} / {@code apply} / a bound function, {@code Reflect.apply},
 * an accessor, a built-in invoking its callback ({@code [1].forEach(hostFn)}, a sort
 * comparator, a {@code JSON.stringify} replacer or {@code toJSON}), a conversion
 * ({@code toString}, {@code valueOf}), the iteration protocol, and a promise reaction,
 * thenable or timer callback. What {@link #call} returns is the call's result and what it
 * throws is the call's error, so an implementation can refuse a call, or see an exception
 * before a {@code try/catch} or a promise in the script takes it.
 * <p>
 * A Java type's constructor reached through the {@link ExternalBridge} is the bridge's to
 * gate, and a {@link JsLazy} binding is read, not called.
 */
@FunctionalInterface
public interface HostCallInterceptor {

    /** Make the call, normally as {@code fn.call(context, args)}. */
    Object call(JavaCallable fn, Context context, Object[] args);

}
