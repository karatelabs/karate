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
package io.karatelabs.core;

import io.karatelabs.common.Resource;
import io.karatelabs.parser.JsLexer;
import io.karatelabs.parser.Token;
import io.karatelabs.parser.TokenType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The text the author of the tests wrote: the features that run, the scripts they evaluate and
 * the files they {@code read()}. A match marker that a value carries sees a scenario's variables
 * only when it is in one of them, verbatim (see {@link ScenarioRuntime#markerPolicy}). One for the
 * whole Suite, since a schema one feature defines is matched in another. A comment of a feature or
 * of a script is not such text.
 *
 * <p>It is asked only when a marker that runs JS is evaluated, so a text that could hold one is kept
 * as it came and indexed on the first question.</p>
 */
final class AuthorText {

    // a run that builds a new marker for every match must not grow the verdicts without end
    private static final int MAX_VERDICTS = 10_000;
    private static final Integer HELD = -1;

    private enum Kind { TEXT, FEATURE, SCRIPT }

    // the same text read as a script and as text is two sources: only one of them has its comments
    private record Key(Kind kind, String text) {
    }

    private final Path writeDir; // where karate.write puts its files, null when no Suite says
    private volatile Path realWriteDir; // once it exists
    private final Set<Path> written = ConcurrentHashMap.newKeySet();
    private final List<Source> sources = new ArrayList<>(); // guarded by itself
    private final Set<Key> added = new HashSet<>(); // guarded by sources: a text added is one a question finds
    // HELD, or how many of the sources were searched without finding the marker
    private final Map<String, Integer> verdicts = new ConcurrentHashMap<>();

    AuthorText(Path writeDir) {
        this.writeDir = writeDir == null ? null : normal(writeDir);
    }

    /** The text of a feature, where a comment line does not count: unless the run wrote the file. */
    void addFeature(Resource resource) {
        if (!isWritten(resource)) {
            add(resource.getText(), Kind.FEATURE);
        }
    }

    /** The text of a JS file, where a comment does not count. */
    void addScript(String text) {
        add(text, Kind.SCRIPT);
    }

    void add(String text) {
        add(text, Kind.TEXT);
    }

    private void add(String text, Kind kind) {
        if (text != null && mayHoldMarker(text)) {
            synchronized (sources) {
                if (added.add(new Key(kind, text))) {
                    sources.add(new Source(text, kind));
                }
            }
        }
    }

    // a marker that runs JS has a ( [ or ? close after its #: a data file with no such text is not kept
    private static boolean mayHoldMarker(String text) {
        for (int i = text.indexOf('#'); i != -1; i = text.indexOf('#', i + 1)) {
            for (int j = i + 1, end = Math.min(text.length(), i + 24); j < end; j++) {
                char c = text.charAt(j);
                if (c == '(' || c == '[' || c == '?') {
                    return true;
                }
                if (c != '#' && c != ' ' && !Character.isLetter(c)) {
                    break;
                }
            }
        }
        return false;
    }

    /**
     * Called for a file {@code karate.write} writes, before it does, so that nothing reads the file
     * as the author's in between, and again after: see {@link #isWritten}.
     */
    void wrote(Path file) {
        written.add(normal(file));
        written.add(real(file));
    }

    /**
     * True for a file this run wrote, or one in the directory {@code karate.write} writes to. What
     * such a file holds is data a test put there, a response as likely as not, and reading it back
     * does not make it the author's.
     */
    boolean isWritten(Resource resource) {
        // a classpath: file is one the build put there, even when the reports go to the build's directory
        boolean underDir = writeDir != null && !resource.isClassPath();
        if (written.isEmpty() && !underDir) {
            return false;
        }
        Path path = resource.isFile() ? resource.getPath() : null;
        if (path == null) {
            return false;
        }
        Path real = real(path);
        return written.contains(real) || written.contains(normal(path)) || (underDir && real.startsWith(realWriteDir()));
    }

    private Path realWriteDir() {
        Path dir = realWriteDir;
        if (dir == null) {
            dir = real(writeDir);
            if (Files.exists(dir)) {
                realWriteDir = dir;
            }
        }
        return dir;
    }

    private static Path normal(Path path) {
        return path.toAbsolutePath().normalize();
    }

    // the file a path leads to, whatever link it goes by: of one not there yet, as far as its directories are
    // A link is followed before a .. after it is taken, as the file system does: not the other way round.
    private static Path real(Path path) {
        Path absolute = path.toAbsolutePath();
        try {
            return absolute.toRealPath();
        } catch (IOException | RuntimeException e) {
            Path parent = absolute.getParent();
            return parent == null ? absolute.normalize() : real(parent).resolve(absolute.getFileName()).normalize();
        }
    }

    /** True if {@code marker}, which starts with {@code #}, is in one of the texts exactly as it is. */
    boolean holds(String marker) {
        if (marker.isEmpty() || marker.charAt(0) != '#') {
            return false;
        }
        Integer verdict = verdicts.get(marker);
        if (HELD.equals(verdict)) {
            return true;
        }
        int searched = verdict == null ? 0 : verdict;
        List<Source> pending;
        synchronized (sources) {
            if (searched == sources.size()) {
                return false;
            }
            pending = new ArrayList<>(sources.subList(searched, sources.size()));
        }
        boolean held = false;
        for (Source source : pending) {
            if (source.holds(marker)) {
                held = true;
                break;
            }
        }
        if (verdicts.size() >= MAX_VERDICTS) {
            verdicts.clear();
        }
        verdicts.put(marker, held ? HELD : Integer.valueOf(searched + pending.size()));
        return held;
    }

    private static final class Source {

        private String text; // as it came, until indexed
        private final Kind kind;
        private int[] hashes; // where text has a '#'

        Source(String text, Kind kind) {
            this.text = text;
            this.kind = kind;
        }

        synchronized boolean holds(String marker) {
            if (hashes == null) {
                if (kind == Kind.FEATURE) {
                    text = ScenarioRuntime.withoutComments(text);
                } else if (kind == Kind.SCRIPT) {
                    text = withoutJsComments(text);
                }
                int count = 0;
                for (int i = text.indexOf('#'); i != -1; i = text.indexOf('#', i + 1)) {
                    count++;
                }
                hashes = new int[count];
                count = 0;
                for (int i = text.indexOf('#'); i != -1; i = text.indexOf('#', i + 1)) {
                    hashes[count++] = i;
                }
            }
            for (int at : hashes) {
                if (text.startsWith(marker, at)) {
                    return true;
                }
            }
            return false;
        }

    }

    // by the lexer, so that a // or /* in a string or a regex stays; text it cannot read is no text
    // of the test at all, since nothing tells its comments from the rest
    private static String withoutJsComments(String text) {
        if (text.indexOf("//") == -1 && text.indexOf("/*") == -1 && !text.startsWith("#!")) {
            return text;
        }
        try {
            StringBuilder sb = new StringBuilder(text.length());
            JsLexer lexer = new JsLexer(Resource.text(text));
            int from = 0;
            for (Token token = lexer.nextToken(); token.type != TokenType.EOF; token = lexer.nextToken()) {
                if (token.type == TokenType.L_COMMENT || token.type == TokenType.B_COMMENT) {
                    sb.append(text, from, token.pos).append(' ');
                    from = token.pos + token.length;
                }
            }
            return sb.append(text, from, text.length()).toString();
        } catch (RuntimeException e) {
            return "";
        }
    }

}
