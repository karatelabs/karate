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
 * What an evaluated text read out of XML, which it does only when all of it is one path of
 * member reads ({@code doc.a.b[0]}, {@code doc['a']?.b}) from a DOM node, every step of it a
 * name or an index of the XML. A step that JavaScript or Java answers instead (the length of
 * a text, a method of the node) leaves the XML, as does anything that is not a member read.
 */
public enum XmlRead {

    /** Not such a path. */
    NONE,
    /** An element as its map, repeated elements as a list, or a text. */
    VALUE,
    /** An element that has nothing in it, which reads as null. */
    EMPTY,
    /** A name or an index the XML does not have, or a step from where it has nothing. */
    ABSENT

}
