package io.karatelabs.js;

import io.karatelabs.parser.ParserException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class JsStringTest extends EvalBase {

    @Test
    void testDev() {

    }

    @Test
    void testStringConcat() {
        assertEquals("foobar", eval("'foo' + 'bar'"));
        assertEquals("abc", eval("'a' + 'b' + 'c'"));
        assertEquals("a1", eval("'a' + 1"));
        assertEquals("1a", eval("1 + 'a'"));
    }

    @Test
    void testStringWithEscapes() {
        assertEquals("foo\nbar", eval("'foo\nbar'"));
        assertEquals("foo\nbar", eval("\"foo\nbar\""));
        assertEquals("foo\nbarxxxbaz", eval("var a = 'xxx'; 'foo\nbar' + a + 'baz'"));
        assertEquals("fooxxxbar", eval("'foo\nbar'.replaceAll('\n', 'xxx')"));
        assertEquals("fooxxxbar", eval("'foo\nbar'.replaceAll(\"\n\", 'xxx')"));
    }

    @Test
    void testStringConcatExpr() {
        assertEquals("foobar", eval("var a = function(){ return 'bar' }; 'foo' + a()"));
        assertEquals("foobar", eval("var a = ['bar']; b = 'foo' + a[0]; b"));
    }

    @Test
    void testStringAsArray() {
        assertEquals("o", eval("var a = 'foo'; a[1]"));
    }

    @Test
    void testStringTemplate() {
        assertEquals("foobar", eval("var a = 'foo'; `${a}bar`"));
        assertEquals("$foobar", eval("var a = 'foo'; `$${a}bar`"));
        assertEquals("Cost New: $100", eval("var a = 100; `Cost New: $${a}`"));
        assertEquals("Cost New: $$100", eval("var a = 100; `Cost New: $$${a}`"));
        assertEquals("foobar", eval("var a = x => 'foo'; `${a()}bar`"));
        assertEquals("[1, 2, 3]", eval("`[${[].map.call([1,2,3], String).join(', ')}]`"));
    }

    @Test
    void testCallPrototype() {
        assertEquals(2, eval("''.indexOf.call('hello', 'll')"));
        assertEquals("el", eval("''.slice.call('hello', 1, 3)"));
        assertEquals("aaaaa", eval("''.repeat.call('a', 5)"));
    }

    @Test
    void testStringTemplateException() {
        try {
            eval("`${foo}`");
            fail("should throw exception");
        } catch (Exception e) {
            assertTrue(e.getMessage().contains("foo is not defined"));
        }
    }

    @Test
    void testStringTemplateNested() {
        assertEquals("foofoo", eval("var name = 'foo'; `${ name + `${name}` }`"));
        assertEquals("[ xxfooxx ]", eval("var name = 'foo'; `[ ${name ? `xx${name}xx` : ''} ]`"));
    }

    @Test
    void testStringConstructor() {
        assertEquals("", eval("a = String()"));
        match(get("a"), "''");
        assertEquals("undefined", eval("String(undefined)"));
        // Spec §22.1.1.1: String(null) → "null". Pre-2026-04-27 we short-circuited
        // null → "" (Java-leaning); ToStringCoerce now routes through the spec.
        assertEquals("null", eval("String(null)"));
        assertEquals("42", eval("String(42)"));
        assertEquals("true", eval("String(true)"));
        assertEquals(true, eval("typeof String() === 'string'"));
        assertEquals("", eval("new String().valueOf()"));
        assertEquals("hello", eval("new String('hello').valueOf()"));
        assertEquals("", eval("new String"));
        assertEquals("", eval("new String()"));
        // intentional js spec non-compliance
        // assertEquals(true, eval("typeof new String() === 'object'"));
        // assertEquals(true, eval("new String('hello') instanceof String"));
    }

    @Test
    void testStringApi() {
        assertEquals(3, eval("a = 'foobar'; a.indexOf('bar')"));
        assertEquals(3, eval("a = 'foo'; a.length"));
        assertEquals(true, eval("a = 'foobar'; a.startsWith('foo')"));
        assertEquals("FOObar", eval("a = 'foobar'; a.replaceAll('foo', 'FOO')"));
        assertEquals(List.of("foo", "bar"), eval("a = 'foo bar'; a.split(' ')"));
        assertEquals(3, eval("a = 'foobar'; a.indexOf('bar', 1)"));
        assertEquals(-1, eval("a = 'foobar'; a.indexOf('bar', 4)"));
        assertEquals(true, eval("a = 'foobar'; a.startsWith('bar', 3)"));
        assertEquals("o", eval("a = 'foobar'; a.charAt(1)"));
        assertEquals("", eval("a = 'foobar'; a.charAt(10)"));
        assertEquals(111, eval("a = 'foobar'; a.charCodeAt(1)")); // 'o' is 111
        assertEquals(Double.NaN, eval("a = 'foobar'; a.charCodeAt(10)"));
        assertEquals(111, eval("a = 'foobar'; a.codePointAt(1)")); // 'o' is 111
        assertNull(eval("a = 'foobar'; a.codePointAt(10)"));
        assertEquals("foobarbaz", eval("a = 'foobar'; a.concat('baz')"));
        assertEquals("foobarbazqux", eval("a = 'foobar'; a.concat('baz', 'qux')"));
        assertEquals(true, eval("a = 'foobar'; a.endsWith('bar')"));
        assertEquals(false, eval("a = 'foobar'; a.endsWith('foo')"));
        assertEquals(true, eval("a = 'foobar'; a.endsWith('foo', 3)"));
        assertEquals(true, eval("a = 'foobar'; a.includes('bar')"));
        assertEquals(false, eval("a = 'foobar'; a.includes('baz')"));
        assertEquals(false, eval("a = 'foobar'; a.includes('foo', 3)"));
        assertEquals(3, eval("a = 'foobar'; a.lastIndexOf('bar')"));
        assertEquals(0, eval("a = 'foobar'; a.lastIndexOf('foo')"));
        assertEquals(0, eval("a = 'foobar'; a.lastIndexOf('foo', 0)"));
        assertEquals(3, eval("a = 'foofoobar'; a.lastIndexOf('foo', 4)"));
        assertEquals(0, eval("a = 'foofoobar'; a.lastIndexOf('foo', 2)"));
        assertEquals(-1, eval("a = 'foobar'; a.lastIndexOf('bar', 2)"));
        assertEquals("abc  ", eval("a = 'abc'; a.padEnd(5)"));
        assertEquals("abcxy", eval("a = 'abc'; a.padEnd(5, 'xyz')"));
        assertEquals("abc", eval("a = 'abc'; a.padEnd(3)"));
        assertEquals("  abc", eval("a = 'abc'; a.padStart(5)"));
        assertEquals("xyabc", eval("a = 'abc'; a.padStart(5, 'xyz')"));
        assertEquals("abc", eval("a = 'abc'; a.padStart(3)"));
        assertEquals("abcabcabc", eval("a = 'abc'; a.repeat(3)"));
        assertEquals("", eval("a = 'abc'; a.repeat(0)"));
        assertEquals("fxxbar", eval("a = 'foobar'; a.replace('oo', 'xx')"));
        assertEquals("bar", eval("a = 'foobar'; a.slice(3)"));
        assertEquals("ob", eval("a = 'foobar'; a.slice(2, 4)"));
        assertEquals("ob", eval("a = 'foobar'; a.slice(-4, -2)"));
        assertEquals("bar", eval("a = 'foobar'; a.substring(3)"));
        assertEquals("ob", eval("a = 'foobar'; a.substring(2, 4)"));
        assertEquals("oob", eval("a = 'foobar'; a.substring(4, 1)"));  // should swap indices
        // Annex B substr — kept for legacy / v1 parity
        assertEquals("bar", eval("a = 'foobar'; a.substr(3)"));
        assertEquals("oba", eval("a = 'foobar'; a.substr(2, 3)"));
        assertEquals("obar", eval("a = 'foobar'; a.substr(-4)"));
        assertEquals("oba", eval("a = 'foobar'; a.substr(-4, 3)"));
        assertEquals("foobar", eval("a = 'foobar'; a.substr(-99)"));      // start clamps to 0
        assertEquals("", eval("a = 'foobar'; a.substr(10)"));               // start past end
        assertEquals("", eval("a = 'foobar'; a.substr(2, 0)"));             // zero length
        assertEquals("", eval("a = 'foobar'; a.substr(2, -1)"));            // negative length
        assertEquals("obar", eval("a = 'foobar'; a.substr(2, 99)"));        // length past end clamps
        assertEquals("foobar", eval("a = 'FOOBAR'; a.toLowerCase()"));
        assertEquals("FOOBAR", eval("a = 'foobar'; a.toUpperCase()"));
        assertEquals("foo", eval("a = '  foo  '; a.trim()"));
        assertEquals("  foo", eval("a = '  foo  '; a.trimEnd()"));
        assertEquals("foo  ", eval("a = '  foo  '; a.trimStart()"));
        assertEquals("  foo", eval("a = '  foo  '; a.trimRight()"));
        assertEquals("foo  ", eval("a = '  foo  '; a.trimLeft()"));
        assertEquals("foobar", eval("a = 'foobar'; a.valueOf()"));
        assertEquals("ABC", eval("String.fromCharCode(65, 66, 67)"));
        assertEquals("😀", eval("String.fromCodePoint(128512)"));
    }

    @Test
    void testSearch() {
        assertEquals(4, eval("'hey JudE'.search(/[A-Z]/)"));
    }

    @Test
    void testSplitLiteralSeparator() {
        // String separators are literal — NOT regex. Previously '|' blew up as
        // regex alternation, causing '|a|b|'.split('|') to return 7 items and
        // breaking downstream index access with an IndexOutOfBounds.
        assertEquals(List.of("", "a", "b", ""), eval("'|a|b|'.split('|')"));
        assertEquals(List.of("", "a", "b", "c", ""), eval("'|a|b|c|'.split('|')"));
        assertEquals(List.of("a.b.c"), eval("'a.b.c'.split('*')")); // no match
        // regex metachar as literal separator
        assertEquals(List.of("a", "b", "c"), eval("'a.b.c'.split('.')"));
        assertEquals(List.of("a", "b", "c"), eval("'a+b+c'.split('+')"));
        assertEquals(List.of("a", "b", "c"), eval("'a$b$c'.split('$')"));
        // empty separator → each character
        assertEquals(List.of("a", "b", "c"), eval("'abc'.split('')"));
        // no separator → whole string
        assertEquals(List.of("abc"), eval("'abc'.split()"));
    }

    @Test
    void testSplitRegexSeparator() {
        // Regex separator uses the pattern directly
        assertEquals(List.of("a", "b", "c"), eval("'a1b2c'.split(/[0-9]/)"));
        assertEquals(List.of("a", "b"), eval("'a,b'.split(/,/)"));
    }

    @Test
    void testSplitWithLimit() {
        // Second arg caps result length
        assertEquals(List.of("a", "b"), eval("'a,b,c,d'.split(',', 2)"));
        assertEquals(new java.util.ArrayList<String>(), eval("'a,b,c'.split(',', 0)"));
    }

    @Test
    void testSplitLiteralSeparatorKeepsEverySegment() {
        assertEquals(List.of("", "a", "b"), eval("',a,b'.split(',')"));
        assertEquals(List.of("a", "b", ""), eval("'a,b,'.split(',')"));
        assertEquals(List.of("a", "", "", "b"), eval("'a,,,b'.split(',')"));
        assertEquals(List.of("", ""), eval("','.split(',')"));
        assertEquals(List.of("a", "b", "c"), eval("'a::b::c'.split('::')"));
        assertEquals(List.of("a", ":b"), eval("'a:::b'.split('::')"));
        assertEquals(List.of("a", "b", "c"), eval("'a.b.c'.split('.')"));
        assertEquals(List.of("a", "b", "c"), eval("'a|b|c'.split('|')"));
        assertEquals(List.of("a", "b", "c"), eval("'a\\\\b\\\\c'.split('\\\\')"));
        assertEquals(List.of("abc"), eval("'abc'.split(',')"));
        assertEquals(List.of(""), eval("''.split(',')"));
        assertEquals(List.of("", "a"), eval("'aaa'.split('aa')"));
        assertEquals(List.of("", "", ""), eval("'aaaa'.split('aa')"));
    }

    @Test
    void testSplitMatchesCodeUnitsNotCodePoints() {
        // a lone surrogate separator splits inside a surrogate pair, as the spec's code-unit search does
        assertEquals(List.of("", "\uDE00"), eval("'\\uD83D\\uDE00'.split('\\uD83D')"));
    }

    @Test
    void testSplitLiteralSeparatorWithLimit() {
        assertEquals(new java.util.ArrayList<String>(), eval("',a,b,'.split(',', 0)"));
        assertEquals(List.of(""), eval("',a,b,'.split(',', 1)"));
        assertEquals(List.of("", "a"), eval("',a,b,'.split(',', 2)"));
        assertEquals(List.of("", "a", "b", ""), eval("',a,b,'.split(',', 4)"));
        assertEquals(List.of("", "a", "b", ""), eval("',a,b,'.split(',', 10)"));
        assertEquals(List.of(""), eval("''.split(',', 5)"));
    }

    @Test
    void testSplitResultIsMutable() {
        // The array returned from split() must support pop/push/shift — surfaced
        // in D1 where 'Sarah Chen'.split(' ').pop() threw "Error: null" because
        // Arrays.asList() is fixed-size and .pop() internally calls .clear().
        assertEquals("Chen", eval("'Sarah Chen'.split(' ').pop()"));
        assertEquals("Sarah", eval("'Sarah Chen'.split(' ').shift()"));
        Object afterPush = eval("var a = 'a,b'.split(','); a.push('c'); a.length");
        assertEquals(3, ((Number) afterPush).intValue());
    }

    @Test
    void testSplitThenPipelineChain() {
        // The exact failure pattern from the D1 benchmark — '|'-delimited table
        // row parsed via split().map().filter().
        Object result = eval("var row = '| EXP-301 | Sarah Chen | Travel | 850.00 | Approved |';"
                + "var cols = row.split('|').map(function(c){return c.trim();}).filter(function(c){return c!=='';});"
                + "cols[3]");
        assertEquals("850.00", result);
    }

    @Test
    void testReplace() {
        assertEquals("xxFOOxx", eval("a = 'xxfooxx'; a.replace('foo', 'FOO')"));
        assertEquals("xxFOOxx", eval("a = 'xxfooxx'; a.replace(/foo/, 'FOO')"));
        assertEquals("xxFOOxx", eval("a = 'xxfooxx'; a.replace(/f../, 'FOO')"));
        assertEquals("the cat is", eval("'the Dog is'.replace(/dog/i, 'cat')"));
        assertEquals("oranges are round, oranges are juicy", eval("'Apples are round, apples are juicy'.replace(/apple/ig, 'orange')"));
        assertEquals("oranges are round, oranges are juicy", eval("'Apples are round, apples are juicy'.replaceAll(/apple/ig, 'orange')"));
    }

    @Test
    void testToString() {
        assertEquals("1234", eval("a = '1234'; a.toString()"));
        assertEquals("1234", eval("a = 1234; a.toString()"));
    }

    @Test
    void testMatch() {
        matchEval("a = 'xxfooxx'; a.match('foo')", "['foo']");
        matchEval("'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz'.match(/[A-E]/gi)", "['A','B','C','D','E','a','b','c','d','e']");
    }

    @Test
    void testEncoding() {
        byte[] bytes = (byte[]) eval("new TextEncoder().encode('hello')");
        assertEquals("hello", new String(bytes, StandardCharsets.UTF_8));
    }

    @Test
    void testDecoding() {
        assertEquals("hello world", eval("new TextDecoder().decode(new TextEncoder().encode('hello world'))"));
    }

    @Test
    void testByteArray() {
        byte[] bytes = (byte[]) eval("new Uint8Array(10)");
        assertEquals(10, bytes.length);
        for (byte b : bytes) {
            assertEquals(0, b);
        }
        bytes = (byte[]) eval("new Uint8Array([72, 101, 108, 108, 111])");
        assertEquals("Hello", new String(bytes, StandardCharsets.UTF_8));
    }

    @Test
    void testByteArrayIndexAccess() {
        assertEquals(72, eval("let b = new Uint8Array([72, 101, 108]); b[0]"));
        byte[] bytes = (byte[]) eval("let b = new Uint8Array([72, 101, 108]); b[1] = 65; b");
        assertEquals(65, bytes[1]);
    }

    @Test
    void testCaseMappingIgnoresTheDefaultLocale() {
        Locale prev = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            assertEquals("title", eval("'TITLE'.toLowerCase()"));
            assertEquals("TITLE", eval("'title'.toUpperCase()"));
            assertEquals("tıtle", eval("'TITLE'.toLocaleLowerCase()"), "toLocaleLowerCase keeps the default locale");
        } finally {
            Locale.setDefault(prev);
        }
    }

    @Test
    void testToLocaleLowerCase() {
        assertEquals("hello", eval("'HELLO'.toLocaleLowerCase()"));
        assertEquals("hello", eval("'Hello'.toLocaleLowerCase('en')"));
    }

    @Test
    void testToLocaleUpperCase() {
        assertEquals("HELLO", eval("'hello'.toLocaleUpperCase()"));
        assertEquals("HELLO", eval("'Hello'.toLocaleUpperCase('en')"));
    }

    @Test
    void testAt() {
        assertEquals("h", eval("'hello'.at(0)"));
        assertEquals("o", eval("'hello'.at(-1)"));
        assertEquals("l", eval("'hello'.at(-2)"));
        assertEquals("e", eval("'hello'.at(1)"));
        // Out of bounds returns undefined
        assertNull(eval("'hello'.at(10)"));
        assertNull(eval("'hello'.at(-10)"));
    }

    @Test
    void testStringToString() {
        assertEquals("hello", eval("'hello'.toString()"));
    }

    @Test
    void testNormalize() {
        // NFC is default
        assertEquals("é", eval("'\\u0065\\u0301'.normalize()"));
        assertEquals("é", eval("'\\u0065\\u0301'.normalize('NFC')"));
        // NFD decomposes
        assertEquals("e\u0301", eval("'\\u00e9'.normalize('NFD')"));
    }

    @Test
    void testLocaleCompare() {
        assertEquals(-1, eval("'a'.localeCompare('b')"));
        assertEquals(1, eval("'b'.localeCompare('a')"));
        assertEquals(0, eval("'a'.localeCompare('A')"));
    }

    @Test
    void testReplaceFunctionHonorsGlobalFlag() {
        assertEquals("a[1]b[2]", eval("'a1b2'.replace(/\\d/g, function(m){ return '[' + m + ']' })"));
        assertEquals("a[1]b2", eval("'a1b2'.replace(/\\d/, function(m){ return '[' + m + ']' })"));
        assertEquals(2, eval("var n = 0; 'a1b2'.replace(/\\d/g, function(){ n++; return '' }); n"));
        assertEquals("a-1-b-2-", eval("'a1b2'.replace(/\\d/g, function(m, off, s){ return '-' + m + '-' })"));
        // Symbol.replace resets lastIndex for a global regex and leaves it at 0
        assertEquals(0, eval("var re = /\\d/g; 'a1b2'.replace(re, function(m){ return m }); re.lastIndex"));
    }

    @Test
    void testReplaceAllEmptySearchWithFunction() {
        assertEquals("-a-b-", eval("'ab'.replaceAll('', function(){ return '-' })"));
        assertEquals("-", eval("''.replaceAll('', function(){ return '-' })"));
    }

    @Test
    void testEndsWithOutOfRangePosition() {
        assertEquals(false, eval("'abc'.endsWith('c', -1)"));
        assertEquals(true, eval("'abc'.endsWith('', -1)"));
        assertEquals(true, eval("'abc'.endsWith('a', 1)"));
        assertEquals(true, eval("'abc'.endsWith('c', 10)"));
    }

    @Test
    void testStartsWithOutOfRangePosition() {
        assertEquals(true, eval("'/api/orders'.startsWith('/api', -1)"));
        assertEquals(true, eval("'abc'.startsWith('a', -Infinity)"));
        assertEquals(true, eval("'abc'.startsWith('', 9)"));
        assertEquals(true, eval("'abc'.startsWith('', Infinity)"));
        assertEquals(false, eval("'abc'.startsWith('c', 9)"));
        assertEquals(true, eval("'abc'.startsWith('a', NaN)"));
        assertEquals(true, eval("'abc'.startsWith('b', 1.9)"));
    }

    @Test
    void testLastIndexOfOutOfRangePosition() {
        assertEquals(0, eval("'abc'.lastIndexOf('a', -1)"));
        assertEquals(0, eval("'abc'.lastIndexOf('', -Infinity)"));
        assertEquals(-1, eval("'abc'.lastIndexOf('b', -1)"));
        assertEquals(3, eval("'abca'.lastIndexOf('a', NaN)"));
        assertEquals(3, eval("'abca'.lastIndexOf('a', 'x')"));
        assertEquals(3, eval("'abca'.lastIndexOf('a', Infinity)"));
        assertEquals(0, eval("'abca'.lastIndexOf('a', 2.9)"));
    }

    @Test
    void testNullIndexIsZeroNotMissing() {
        assertEquals("", eval("'abc'.slice(0, null)"));
        assertEquals("abc", eval("'abc'.slice(null, undefined)"));
        assertEquals("ab", eval("'abc'.substring(2, null)"));
        assertEquals("bc", eval("'abc'.substring(1, undefined)"));
        assertEquals("", eval("'abc'.substr(1, null)"));
        assertEquals("bc", eval("'abc'.substr(1, undefined)"));
        assertEquals(false, eval("'abc'.endsWith('c', null)"));
        assertEquals(true, eval("'abc'.endsWith('', null)"));
        assertEquals(true, eval("'abc'.endsWith('c', undefined)"));
        assertEquals(0, eval("'abca'.lastIndexOf('a', null)"));
        assertEquals(3, eval("'abca'.lastIndexOf('a', undefined)"));
    }

    @Test
    void testNullPatternIsTheStringNull() {
        assertEquals(List.of("x", "x"), eval("'xnullx'.split(null)"));
        assertEquals(List.of("xnullx"), eval("'xnullx'.split(undefined)"));
        assertEquals(1, eval("'anull'.search(null)"));
        assertEquals(-1, eval("'abc'.search(null)"));
        assertEquals(0, eval("'anull'.search(undefined)"));
        assertEquals("null", eval("'anull'.match(null)[0]"));
        assertEquals(true, eval("'abc'.match(null) === null"));
        assertEquals("", eval("'anull'.match(undefined)[0]"));
        assertEquals("1,5", eval("Array.from('anullnull'.matchAll(null)).map(m => m.index).join()"));
        assertEquals(3, eval("Array.from('ab'.matchAll(undefined)).length"));
    }

    @Test
    void testSplitLimitCoercion() {
        assertEquals(List.of(), eval("'a,b,c'.split(',', null)"));
        assertEquals(List.of("a", "b", "c"), eval("'a,b,c'.split(',', undefined)"));
        assertEquals(List.of(), eval("'a1b'.split(/1/, null)"));
        assertEquals(List.of(), eval("'abc'.split(undefined, 0)"));
        assertEquals(List.of("a", "b"), eval("'a,b,c'.split(',', '2')"));
        assertEquals(List.of("a", "b"), eval("'a,b,c'.split(',', [2])"));
        assertEquals(List.of("a", "b"), eval("'a,b,c'.split(',', { valueOf: function(){ return 2 } })"));
        assertEquals("boom", eval("try { 'a,b'.split(',', { valueOf: function(){ throw 'boom' } }) } catch (e) { e }"));
    }

    @Test
    void testRepeatTruncatesCountBeforeRangeCheck() {
        assertEquals("", eval("'abc'.repeat(-0.9)"));
        assertEquals("abc", eval("'abc'.repeat(1.9)"));
        assertEquals("RangeError", eval("try { 'abc'.repeat(-1) } catch (e) { e.name }"));
    }

    @Test
    void testSubstrInfiniteLength() {
        assertEquals("bc", eval("'abc'.substr(1, Infinity)"));
        assertEquals("c", eval("'abc'.substr(-1, 2147483647)"));
    }


    @Test
    void testSplitInterleavesCaptureGroups() {
        // Spec §22.2.6.14: capture groups land in the result between segments.
        assertEquals(List.of("a", "1", "b", "2", "c"), eval("'a1b2c'.split(/(\\d)/)"));
        // The /g flag makes no difference — @@split ignores it (and lastIndex).
        assertEquals(List.of("a", "1", "b", "2", "c"), eval("'a1b2c'.split(/(\\d)/g)"));
        assertEquals(0, eval("var re = /(\\d)/g; 'a1b'.split(re); re.lastIndex"));
        // A non-participating group contributes undefined, not an empty string.
        assertEquals(true, eval("'a1b'.split(/(x)|(\\d)/)[1] === undefined"));
        assertEquals(List.of("a", "b"), eval("'a1b'.split(/\\d/)"));
        // limit truncates, counting captures too; ToUint32 makes -1 unlimited.
        assertEquals(List.of("a", "1"), eval("'a1b2c'.split(/(\\d)/, 2)"));
        assertEquals(List.of("a", "b"), eval("'a,b'.split(',', -1)"));
        assertEquals(List.of(), eval("'a,b'.split(',', 0)"));
        // Empty-match and empty-input corners.
        assertEquals(List.of("a", "b"), eval("'ab'.split(/(?:)/)"));
        assertEquals(List.of(), eval("''.split(/(?:)/)"));
        assertEquals(List.of(""), eval("''.split(/x/)"));
        // ^ is not re-anchored at each attempt position.
        assertEquals(List.of("", "bab"), eval("'abab'.split(/^a/)"));
    }


    @Test
    void testCodePointEscape() {
        assertEquals("A", eval("'\\u{41}'"));
        assertEquals("A", eval("'\\u{000041}'"));
        assertEquals(2, eval("'\\u{1F600}'.length"));
        assertEquals(0x1F600, eval("'\\u{1F600}'.codePointAt(0)"));
        assertEquals("A", eval("'\\u0041'"));
        assertEquals("\\u{41}", eval("'\\\\u{41}'"));
    }

    @Test
    void testNonEscapeCharacterIsTheCharacterItself() {
        assertEquals("d", eval("'\\d'"));
        assertEquals("/", eval("'\\/'"));
        assertEquals("-", eval("\"\\-\""));
        assertEquals("a.b$", eval("'a\\.b\\$'"));
        assertEquals("C:\temp", eval("'C:\\temp'"));
        assertEquals("\u000B\f\b", eval("'\\v\\f\\b'"));
        assertEquals("\0", eval("'\\0'"));
        assertEquals("AB\u00e9", eval("'\\x41\\u0042\\u{E9}'"));
        assertEquals("\\d", eval("'\\\\d'"));
    }

    @Test
    void testLegacyOctalAndNonOctalDecimalEscapes() {
        assertEquals("A", eval("'\\101'"));
        assertEquals("\u0001", eval("'\\01'"));
        assertEquals("\u00ff", eval("'\\377'"));
        assertEquals("\u001f" + "8", eval("'\\378'"));
        assertEquals("\u0000" + "8", eval("'\\08'"));
        assertEquals("89", eval("'\\8\\9'"));
    }

    @Test
    void testLineContinuation() {
        assertEquals("ab", eval("'a\\\nb'"));
        assertEquals("ab", eval("'a\\\r\nb'"));
        assertEquals("ab", eval("\"a\\\rb\""));
        assertEquals("ab", eval("'a\\" + '\u2028' + "b'"));
        assertEquals("ab", eval("'a\\" + '\u2029' + "b'"));
        assertEquals("ab", eval("`a\\\r\nb`"));
    }

    @Test
    void testMalformedStringEscapeIsASyntaxError() {
        for (String js : new String[]{"'\\x4'", "'\\xg0'", "'\\u12'", "'\\u{}'", "'\\u{110000}'", "\"\\u{41\"", "'\\u'"}) {
            assertThrows(ParserException.class, () -> eval(js), js);
        }
    }

    @Test
    void testTemplateEscapes() {
        assertEquals("`", eval("`\\``"));
        assertEquals("${x}", eval("var x = 1; `\\${x}`"));
        assertEquals("$1", eval("var x = 1; `\\$${x}`"));
        assertEquals("d/", eval("`\\d\\/`"));
        assertEquals("a\nb", eval("`a\r\nb`"));
        assertEquals("a\nb\nc", eval("`a\rb\r\nc`"));
        assertEquals("\0", eval("`\\0`"));
        for (String js : new String[]{"`\\x4`", "`\\u{110000}`", "`\\u12`", "`\\1`", "`\\01`", "`\\8`", "`a${1}\\x`"}) {
            assertThrows(ParserException.class, () -> eval(js), js);
        }
    }

    @Test
    void testTaggedTemplateRawAndInvalidEscapes() {
        assertEquals("\\d\\n\\`", eval("String.raw`\\d\\n\\``"));
        assertEquals("\\${x}", eval("String.raw`\\${x}`"));
        assertEquals("a\nb\nc", eval("String.raw`a\r\nb\rc`"));
        assertEquals("a\\\nb", eval("String.raw`a\\\r\nb`"));
        assertEquals(true, eval("function t(s) { return s[0] === undefined && s.raw[0] === '\\\\x4' && s[1] === 'ok' && s.raw[1] === 'ok' }"
                + " t`\\x4${1}ok`"));
        assertEquals(true, eval("function t(s) { return s[0] === undefined && s.raw[0] === '\\\\u{110000}\\\\1' } t`\\u{110000}\\1`"));
        assertEquals("\\unicode", eval("String.raw`\\unicode`"));
    }

    @Test
    void testRegexLiteralSourceIsVerbatim() {
        assertEquals("\\d+\\/[\\-\\]]\\.", eval("/\\d+\\/[\\-\\]]\\./.source"));
        assertEquals(true, eval("/^\\d+$/.test('123')"));
        assertEquals("a-b", eval("'a/b'.replace(/\\//, '-')"));
        assertEquals(true, eval("new RegExp('\\\\d+').test('42')"));
        // a single backslash in a string literal is consumed before RegExp sees it, as in a browser
        assertEquals(false, eval("new RegExp('^\\d+$').test('42')"));
        assertEquals(true, eval("new RegExp('^\\d+$').test('ddd')"));
    }

    @Test
    void testJsonParseHasItsOwnStringGrammar() {
        assertEquals("a/b\\", eval("JSON.parse('\"a\\\\/b\\\\\\\\\"')"));
        assertThrows(Exception.class, () -> eval("JSON.parse('\"\\\\d\"')"));
    }

    @Test
    void testArgumentCoercions() {
        assertEquals("a", eval("'abc'.at()"));
        assertEquals("\u0000", eval("String.fromCharCode('a')"));
        assertEquals("A", eval("String.fromCharCode('65')"));
        assertEquals("RangeError: Invalid count value: -1", eval("try { 'a'.repeat(-1) } catch (e) { e.name + ': ' + e.message }"));
    }

    @Test
    void testReplaceWithStringPattern() {
        // a string pattern replaces only the first occurrence
        assertEquals("a+b-c", eval("'a-b-c'.replace('-', '+')"));
        // GetSubstitution applies to a string replacement; with no captures $1 stays literal
        assertEquals("a[b]c", eval("'abc'.replace('b', '[$&]')"));
        assertEquals("a$c", eval("'abc'.replace('b', '$$')"));
        assertEquals("aac", eval("'abc'.replace('b', '$`')"));
        assertEquals("acc", eval("'abc'.replace('b', \"$'\")"));
        assertEquals("a$1c", eval("'abc'.replace('b', '$1')"));
        assertEquals("a$<x>c", eval("'abc'.replace('b', '$<x>')"));
        assertEquals("xabc", eval("'abc'.replace('', 'x')"));
        assertEquals("a[b,1,abc]c", eval("'abc'.replace('b', function (m, p, s) { return '[' + [m, p, s] + ']' })"));
    }

    @Test
    void testReplaceAllWithStringPattern() {
        assertEquals("a$b$c", eval("'aXbXc'.replaceAll('X', '$$')"));
        assertEquals("a[X]b[X]c", eval("'aXbXc'.replaceAll('X', '[$&]')"));
        assertEquals("xaxbx", eval("'ab'.replaceAll('', 'x')"));
        assertEquals("x", eval("''.replaceAll('', 'x')"));
        assertEquals("ba", eval("'aaa'.replaceAll('aa', 'b')"));
        assertEquals("a1b3c", eval("'aXbXc'.replaceAll('X', function (m, p) { return p })"));
    }

}
