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
package io.karatelabs.http;

public interface AuthHandler {

    void apply(HttpRequestBuilder builder);

    String getType();

    /**
     * False when what {@link #apply} adds is bound to that exact request, so a redirect must come
     * back to the caller rather than be replayed with a stale header.
     */
    default boolean followRedirects() {
        return true;
    }

    /**
     * True when what {@link #apply} adds is computed over the request (its method, URL, headers or body), so a change
     * to the built request before it is sent calls {@link #resign}.
     */
    default boolean signsRequest() {
        return false;
    }

    /**
     * Signs {@code request} again, in place, replacing what {@link #apply} added: called before a request that is no
     * longer the one {@link #apply} signed is sent. Not called when it is the {@code Authorization} header that
     * changed, which is sent as set.
     */
    default void resign(HttpRequest request) {
    }

    /**
     * Applies this handler for a curl preview when {@link #toCurlPreview} gives no argument: nothing sent, nothing
     * signed, a placeholder where a computed credential goes.
     */
    default void applyPreview(HttpRequestBuilder builder) {
        apply(builder);
    }

    /**
     * Returns the curl command argument for this auth handler, or null to use the default
     * behavior (including the Authorization header).
     * For example, BasicAuthHandler can return "-u username:password"
     *
     * @param platform "sh" for Unix/Linux/macOS, "cmd" for Windows CMD, "ps" for PowerShell
     */
    default String toCurlArgument(String platform) {
        return null;
    }

    /**
     * Returns the curl preview for this auth handler (without triggering side effects).
     * This is used for UI/preview purposes where we don't want to make network calls.
     * If null, falls back to toCurlArgument() behavior.
     * For OAuth handlers that need network access, this should return a placeholder.
     *
     * @param platform "sh" for Unix/Linux/macOS, "cmd" for Windows CMD, "ps" for PowerShell
     */
    default String toCurlPreview(String platform) {
        return toCurlArgument(platform);
    }

}
