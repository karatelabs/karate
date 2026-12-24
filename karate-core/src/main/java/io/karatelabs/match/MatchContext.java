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
package io.karatelabs.match;

import io.karatelabs.js.Engine;

public class MatchContext {

    final Engine engine;
    final MarkerPolicy policy; // null: every marker runs in engine
    final Operation root;
    final int depth;
    final boolean xml;
    final String path;
    final String name;
    final int index;
    final boolean fromXml; // the actual value here was read out of XML: strings are XML text, maps are Xml.toObject's
    final boolean expectedXml; // the expected value here is XML too, where a prefix is part of a name

    MatchContext(Engine engine, MarkerPolicy policy, Operation root, boolean xml, int depth, String path, String name, int index) {
        this(engine, policy, root, xml, depth, path, name, index, false, false);
    }

    private MatchContext(Engine engine, MarkerPolicy policy, Operation root, boolean xml, int depth, String path, String name, int index,
                         boolean fromXml, boolean expectedXml) {
        this.fromXml = fromXml;
        this.expectedXml = expectedXml;
        this.engine = engine;
        this.policy = policy;
        this.root = root;
        this.xml = xml;
        this.depth = depth;
        this.path = path;
        this.name = name;
        this.index = index;
    }

    Engine engineFor(String marker) {
        if (policy == null) {
            return engine;
        }
        String writtenAs = root.writtenAs(marker);
        return (writtenAs == null ? policy.trusted(marker) : policy.trustedAs(marker, writtenAs)) ? engine : root.sandbox();
    }

    /**
     * This context once it is known where its two values come from: each origin holds from here
     * down, whatever the values are turned into on the way. Itself when nothing new is known.
     */
    MatchContext origins(boolean fromXml, boolean expectedXml) {
        boolean actual = this.fromXml || fromXml;
        boolean expected = this.expectedXml || expectedXml;
        if (actual == this.fromXml && expected == this.expectedXml) {
            return this;
        }
        return new MatchContext(engine, policy, root, xml, depth, path, name, index, actual, expected);
    }

    /**
     * This context for the children of an element, matched here as a document is: what fails
     * beneath is told by its XML path, which starts at {@code /} when this is the root of the match.
     */
    MatchContext asXml() {
        return xml ? this : new MatchContext(engine, policy, root, true, depth, path, "", -1, fromXml, expectedXml);
    }

    /** The {@code _} of the pair of an element with attributes: one level down, and still that element. */
    MatchContext pairValue() {
        return new MatchContext(engine, policy, root, xml, depth + 1, path, name, -1, fromXml, expectedXml);
    }

    MatchContext descend(String name) {
        if (xml) {
            String childPath = path.endsWith("/@") ? path + name : (depth == 0 ? "" : path) + "/" + name;
            return new MatchContext(engine, policy, root, xml, depth + 1, childPath, name, -1, fromXml, expectedXml);
        } else {
            boolean needsQuotes = name.indexOf('-') != -1 || name.indexOf(' ') != -1 || name.indexOf('.') != -1;
            String childPath = needsQuotes ? path + "['" + name + "']" : path + '.' + name;
            return new MatchContext(engine, policy, root, xml, depth + 1, childPath, name, -1, fromXml, expectedXml);
        }
    }

    MatchContext descend(int index) {
        if (xml) {
            return new MatchContext(engine, policy, root, xml, depth + 1, path + "[" + (index + 1) + "]", name, index, fromXml, expectedXml);
        } else {
            return new MatchContext(engine, policy, root, xml, depth + 1, path + "[" + index + "]", name, index, fromXml, expectedXml);
        }
    }

}
