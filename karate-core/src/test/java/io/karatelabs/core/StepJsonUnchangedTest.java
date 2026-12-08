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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Paths and matches over plain JSON, each with the outcome it had before XML could be read the
 * JSON way: {@code +} passes, {@code -} fails. What XML gained, JSON did not change by.
 */
class StepJsonUnchangedTest {

    static final String DATA = """
            * def data = { a: { 'b-c': null, d: 1, e: [null, 2], f: { g: null }, 'x.y': 3 }, list: [null, 'x', { k: null }], n: '3', t: 'true', nul: null }
            * def arr = [null, 1, [null], { k: null }]
            * def nothing = null
            """;

    static final String STEPS = """
            + match data.a.d == 1
            + match data.a.d == '#present'
            + match data.a.zz == '#notpresent'
            - match data.a.zz == null
            - match data.a.zz == '#present'
            + match data.a.f.g == null
            + match data.a.f.g == '#present'
            - match data.a.f.g == '#notpresent'
            + match data.a.f.zz == '#notpresent'
            + match data.a.f.zz.deeper == '#notpresent'
            + match data.nul == null
            + match data.nul == '#present'
            - match data.nul == '#notpresent'
            + match data.nul.deeper == '#notpresent'
            + match data.zz == '#notpresent'
            + match data['a']['b-c'] == null
            + match data['a']['b-c'] == '#present'
            - match data['a']['b-c'] == '#notpresent'
            + match data['a']['x-y'] == null
            + match data['a']['x-y'] == '#present'
            - match data['a']['x-y'] == '#notpresent'
            + match data["a"]["x-y"] == null
            - match data["a"]["x-y"] == '#notpresent'
            - match data['a']['x-y']['deeper'] == '#notpresent'
            - match data['a']['x-y']['deeper'] == null
            + match data['zz'] == null
            - match data['zz'] == '#notpresent'
            + match data['zz'] == '#present'
            + match data['nul'] == null
            - match data['nul'] == '#notpresent'
            - match data.a['b-c'] == null
            - match data.a['b-c'] == '#present'
            + match data.a['b-c'] == '#notpresent'
            - match data.a['x-y'] == null
            + match data.a['x-y'] == '#notpresent'
            + match data.a['x.y'] == 3
            + match data['a'].d == 1
            + match data['a'].zz == '#notpresent'
            - match data['a'].zz == null
            + match data['a']['d'] == 1
            + match data['a']['d'] == '#present'
            - match data.a.e[0] == null
            - match data.a.e[0] == '#present'
            + match data.a.e[0] == '#notpresent'
            + match data.a.e[1] == 2
            - match data.a.e[5] == null
            + match data.a.e[5] == '#notpresent'
            - match data.a.e[5] == '#present'
            - match data.a.e['0'] == null
            - match data.a.e['0'] == '#present'
            + match data.a.e['0'] == '#notpresent'
            - match data.a.e['5'] == null
            + match data.a.e['5'] == '#notpresent'
            - match data.list[0] == null
            + match data.list[0] == '#notpresent'
            + match data.list[2].k == null
            + match data.list[2].k == '#present'
            - match data.list[2].k == '#notpresent'
            + match data.list[2].zz == '#notpresent'
            - match data.list[2]['k'] == null
            + match data.list[2]['k'] == '#notpresent'
            - match data.list[2]['zz'] == null
            + match data.list[2]['zz'] == '#notpresent'
            + match data.list.zz == '#notpresent'
            - match data.list.zz == null
            + match data.list.length == 3
            + match arr[0] == null
            + match arr[0] == '#present'
            - match arr[0] == '#notpresent'
            + match arr['0'] == null
            + match arr['0'] == '#present'
            - match arr['0'] == '#notpresent'
            + match arr["0"] == null
            - match arr["0"] == '#notpresent'
            + match arr['1'] == 1
            + match arr['9'] == null
            - match arr['9'] == '#notpresent'
            + match arr['9'] == '#present'
            + match arr[9] == null
            - match arr[9] == '#notpresent'
            + match arr[2][0] == null
            - match arr[2][0] == '#notpresent'
            + match arr[2]['0'] == null
            - match arr[2]['0'] == '#notpresent'
            + match arr[3].k == null
            - match arr[3].k == '#notpresent'
            + match arr[3]['k'] == null
            - match arr[3]['k'] == '#notpresent'
            + match arr[3]['zz'] == null
            - match arr[3]['zz'] == '#notpresent'
            + match arr.zz == '#notpresent'
            + match arr['zz'] == null
            - match arr['zz'] == '#notpresent'
            + match nothing == null
            + match nothing.a == '#notpresent'
            - match nothing['a'] == '#notpresent'
            - match nothing['a'] == null
            + match data.n == '3'
            - match data.n == 3
            + match data.n != 3
            - match data.n == '#number'
            + match data.n == '#string'
            - match data.t == true
            - match data.t == '#boolean'
            + match data.t != true
            + match data.list[*] == [null, 'x', { k: null }]
            + match data.a.e[*] == [null, 2]
            + match data..k == [null]
            + match data..n == ['3']
            - match data..n == [3]
            - match $data.n == 3
            + match $data.a.zz == '#notpresent'
            + match $data.a['b-c'] == null
            + match $data.a['x-y'] == '#notpresent'
            - match data contains { n: 3 }
            + match data !contains { n: 3 }
            - match data contains { n: '#number' }
            + match data contains {}
            + match data !contains {}
            + match data != {}
            + match data.a.f == { g: null }
            + match data.a.f == { g: '#null' }
            + match data.a.f == { g: '##string' }
            - match data.a.f == { g: '#notnull' }
            + match data.a.f != { g: '#notnull' }
            + match data.a.f contains { zz: '#notpresent' }
            + match data.a.f == '#object'
            - match data.a.f != '#object'
            - match data.a.f !contains '#object'
            - match data.a.f !contains '#string'
            - match data.n !contains '#string'
            - match data.n != '#string'
            + match data.list !contains 3
            + match data.list contains 'x'
            + match each data.a.e == '##number'
            + match karate.toJson(data) == data
            - match karate.toJson(data, true) == { a: { d: 1, e: [2], f: {}, 'x.y': 3 }, list: ['x', {}], n: '3', t: 'true' }
            + match karate.typeOf(karate.toJson(data)) == 'map'
            + match karate.toJson('{ "a": 1 }') == { a: 1 }
            - match karate.toJson('{ "a": 1 }') == '#string'
            + match karate.jsonPath(data, '$.a.d') == 1
            + match karate.get('$data.a.zz') == null
            + match karate.match(data.n, 3).pass == false
            + match karate.match("data.n == 3").pass == false
            """;

    @Test
    void jsonReadsAndMatchesAsItDid() {
        List<String> changed = new ArrayList<>();
        for (String line : STEPS.lines().toList()) {
            boolean passed = TestUtils.run(DATA + "* " + line.substring(2)).getResult().isPassed();
            if (passed != line.startsWith("+")) {
                changed.add(line);
            }
        }
        assertEquals(List.of(), changed);
    }

    @Test
    void valueBindsAsItIsHoweverLargeItIs() {
        ScenarioRuntime sr = TestUtils.run("""
                * eval karate.set('chain', (function(){ var top = {}; var at = top; for (var i = 0; i < 100000; i++) { at.next = {}; at = at.next } return top })())
                * eval karate.set('wide', (function(){ var list = []; for (var i = 0; i < 1000000; i++) list.push(i); return list })())
                * def chainAlias = $chain
                * def wideAlias = $wide
                * def wideByName = wide
                * json wideJson = wide
                * def holder = {}
                * set holder.wide = wide
                """);
        assertTrue(sr.getResult().isPassed(), String.valueOf(sr.getResult().getFailureMessage()));
        assertSame(sr.getVariable("chain"), sr.getVariable("chainAlias"));
        Object wide = sr.getVariable("wide");
        assertSame(wide, sr.getVariable("wideAlias"));
        for (Object bound : List.of(sr.getVariable("wideByName"), sr.getVariable("wideJson"),
                ((java.util.Map<?, ?>) sr.getVariable("holder")).get("wide"))) {
            assertEquals(1000000, ((List<?>) bound).size());
        }
    }

}
