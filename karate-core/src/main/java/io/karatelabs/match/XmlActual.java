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

import io.karatelabs.js.XmlRead;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;

/**
 * What evaluating a match's actual expression read out of XML by a path, where the value itself
 * no longer says so: its strings are XML text, compared by value against a number or boolean,
 * the text of an {@code xsi:nil} element also matches null, and an XPath that found nothing is
 * not present and null. It is filled in by the evaluation it is handed to and by nothing else,
 * and one that was told of no XML says nothing, of any expression.
 */
public final class XmlActual implements Consumer<XmlRead> {

    private Set<Object> nil;
    private XmlRead path = XmlRead.NONE;
    private boolean read;
    private boolean missing;
    private boolean missingAsNotPresent;

    /** Records that the actual value came from XML. */
    public void read() {
        read = true;
    }

    public boolean isRead() {
        return read;
    }

    /** What the JavaScript engine says the expression it just evaluated read out of XML. */
    @Override
    public void accept(XmlRead path) {
        if (this.path != path) {
            this.path = path;
        }
    }

    /** What the engine last said, which is forgotten here: it is of that one evaluation. */
    public XmlRead takePath() {
        XmlRead taken = path;
        if (taken != XmlRead.NONE) {
            path = XmlRead.NONE;
        }
        return taken;
    }

    /**
     * Records that the actual value is that of an XPath that found nothing, which is null and
     * not present. A marker's script runs for one of the two, the one this spelling of the
     * XPath hands it: {@code #notpresent} for {@code var /xpath}, null for the others.
     */
    public void missing(boolean asNotPresent) {
        read = true;
        missing = true;
        missingAsNotPresent = asNotPresent;
    }

    boolean isMissing() {
        return missing;
    }

    boolean isMissingAsNotPresent() {
        return missingAsNotPresent;
    }

    /** The text of an {@code xsi:nil} element as a string of its own, which is how the match tells it apart. */
    public String nil(String text) {
        String own = new String(text);
        if (nil == null) {
            nil = Collections.newSetFromMap(new IdentityHashMap<>());
        }
        nil.add(own);
        return own;
    }

    boolean isNil(Object value) {
        return nil != null && nil.contains(value);
    }

}
