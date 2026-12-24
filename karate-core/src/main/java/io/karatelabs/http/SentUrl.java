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

import java.net.URI;

/**
 * An absolute URL as {@link ApacheHttpClient} sends it, which is what a signature has to cover. {@code uri} routes the
 * request; {@code target} is the path and query on the request line when {@link URI} rejects the URL as given (a raw
 * {@code |}, {@code {}, space ...), null when they are the {@code uri}'s own.
 */
record SentUrl(URI uri, String target) {

    static SentUrl of(String url) {
        try {
            return new SentUrl(URI.create(url), null);
        } catch (IllegalArgumentException e) {
            // sent as given: the URI, escaped, only routes the request
            int start = HttpUtils.pathStart(url);
            int hash = url.indexOf('#', start);
            String target = url.substring(start, hash == -1 ? url.length() : hash);
            if (target.isEmpty() || target.charAt(0) != '/') {
                target = "/" + target;
            }
            URI uri = URI.create(url.substring(0, start) + HttpUtils.escapeForUri(target, false));
            return new SentUrl(uri, HttpUtils.escapeForUri(target, true));
        }
    }

    /** The path as sent; null or empty when the URL has none. */
    String path() {
        if (target == null) {
            return uri.getRawPath();
        }
        int q = target.indexOf('?');
        return q == -1 ? target : target.substring(0, q);
    }

    /** The query as sent; null when the URL has none. */
    String query() {
        if (target == null) {
            return uri.getRawQuery();
        }
        int q = target.indexOf('?');
        return q == -1 ? null : target.substring(q + 1);
    }

    /** {@code host[:port]}, read from the authority: {@link URI#getHost} is null for a name with an underscore. */
    String hostAndPort() {
        String authority = uri.getRawAuthority();
        if (authority == null) {
            return null;
        }
        String hostAndPort = authority.substring(authority.lastIndexOf('@') + 1);
        return hostAndPort.endsWith(":") ? hostAndPort.substring(0, hostAndPort.length() - 1) : hostAndPort;
    }

    String host() {
        String hostAndPort = hostAndPort();
        int colon = portColon(hostAndPort);
        return colon == -1 ? hostAndPort : hostAndPort.substring(0, colon);
    }

    /** -1 when the URL has none. */
    int port() {
        String hostAndPort = hostAndPort();
        int colon = portColon(hostAndPort);
        return colon == -1 ? -1 : Integer.parseInt(hostAndPort.substring(colon + 1));
    }

    private static int portColon(String hostAndPort) {
        int colon = hostAndPort.lastIndexOf(':');
        return colon > hostAndPort.lastIndexOf(']') ? colon : -1; // an IPv6 address has colons of its own
    }

}
