package io.karatelabs.js;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Spec invariants pinned ahead of the whole-engine refactor sweep
 * (plan: humble-conjuring-lighthouse). Tests here lock down behavior
 * that the sealed-Slot / eager-intrinsic / PropertyKey / property-access /
 * strict-mode / coercion changes must preserve.
 *
 * <p>If any of these tests start failing, the refactor has changed an
 * observable invariant and needs to be re-evaluated.
 */
class SpecPinTest extends EvalBase {

    // -------------------------------------------------------------------------
    // Sparse arrays — hasOwnProperty distinguishes HOLE from undefined.
    // Critical for HOLE-elimination experiment in mega-commit 1F.
    // (The `in` operator isn't supported by the parser today, so all these
    // sparse-vs-undefined invariants are pinned through hasOwnProperty.)
    // -------------------------------------------------------------------------

    @Test
    void sparseHole_hasOwnProperty_false() {
        assertEquals(false, eval("[,,,].hasOwnProperty(0)"));
        assertEquals(false, eval("[,,,1].hasOwnProperty(0)"));
        assertEquals(true, eval("[,,,1].hasOwnProperty(3)"));
    }

    @Test
    void explicitUndefined_hasOwnProperty_true() {
        assertEquals(true, eval("[undefined].hasOwnProperty(0)"));
    }

    @Test
    void sparseHole_readReturnsUndefined() {
        assertEquals("undefined", eval("typeof [,,,1][0]"));
        assertEquals(1, eval("[,,,1][3]"));
    }

    @Test
    void sparseHole_lengthIsCorrect() {
        assertEquals(4, eval("[,,,1].length"));
        assertEquals(3, eval("[,,,].length")); // trailing comma elision
    }

    // -------------------------------------------------------------------------
    // Accessor PropertyDescriptor shape — must remain {get, set, enumerable,
    // configurable}, NOT {value, writable, ...}. Critical for sealed Slot
    // (DataSlot vs AccessorSlot) and JsAccessor deletion.
    // -------------------------------------------------------------------------

    @Test
    void accessorDescriptor_hasAccessorShape() {
        assertEquals(true, eval(
                "var o = {}; Object.defineProperty(o, 'x', {get: function(){return 1;}});"
                        + " var d = Object.getOwnPropertyDescriptor(o, 'x');"
                        + " typeof d.get === 'function'"));
        assertEquals("undefined", eval(
                "var o = {}; Object.defineProperty(o, 'x', {get: function(){return 1;}});"
                        + " var d = Object.getOwnPropertyDescriptor(o, 'x');"
                        + " typeof d.value"));
        assertEquals("undefined", eval(
                "var o = {}; Object.defineProperty(o, 'x', {get: function(){return 1;}});"
                        + " var d = Object.getOwnPropertyDescriptor(o, 'x');"
                        + " typeof d.writable"));
    }

    @Test
    void dataDescriptor_hasDataShape() {
        assertEquals("undefined", eval(
                "var d = Object.getOwnPropertyDescriptor({a: 1}, 'a'); typeof d.get"));
        assertEquals("undefined", eval(
                "var d = Object.getOwnPropertyDescriptor({a: 1}, 'a'); typeof d.set"));
        assertEquals(1, eval("Object.getOwnPropertyDescriptor({a: 1}, 'a').value"));
        assertEquals(true, eval("Object.getOwnPropertyDescriptor({a: 1}, 'a').writable"));
    }

    @Test
    void getOnlyAccessor_writeIsLenient() {
        // get-only accessor: writes are silently ignored in sloppy mode.
        // (The strict-mode TypeError flip is pinned in strict_setGetterOnlyThrows.)
        assertEquals(7, eval(
                "var o = {}; Object.defineProperty(o, 'x', {get: function(){return 7;}});"
                        + " o.x = 99; o.x"));
    }

    @Test
    void setOnlyAccessor_readReturnsUndefined() {
        assertEquals("undefined", eval(
                "var captured; var o = {};"
                        + " Object.defineProperty(o, 'x', {set: function(v){captured = v;}});"
                        + " typeof o.x"));
    }

    // -------------------------------------------------------------------------
    // Spec-correct iteration — Object.values/entries on accessor descriptors
    // must invoke the getter, not surface as null. Pins refactor E's
    // ctx-aware {@link JsObject#jsEntries(CoreContext)} variant.
    // -------------------------------------------------------------------------

    @Test
    void objectValues_invokesAccessorGetter() {
        assertEquals(42, eval(
                "var o = {}; Object.defineProperty(o, 'x',"
                        + " {get: function(){return 42;}, enumerable: true});"
                        + " Object.values(o)[0]"));
    }

    @Test
    void objectEntries_invokesAccessorGetter() {
        assertEquals(7, eval(
                "var o = {}; Object.defineProperty(o, 'a',"
                        + " {get: function(){return 7;}, enumerable: true});"
                        + " Object.entries(o)[0][1]"));
    }

    // -------------------------------------------------------------------------
    // Method identity — eager intrinsic install must preserve `===` across
    // repeated reads. Critical for mega-commit 1C.
    // -------------------------------------------------------------------------

    @Test
    void prototypeMethod_identityStable() {
        assertEquals(true, eval("Array.prototype.push === Array.prototype.push"));
        assertEquals(true, eval("Object.prototype.hasOwnProperty === Object.prototype.hasOwnProperty"));
        assertEquals(true, eval("String.prototype.indexOf === String.prototype.indexOf"));
    }

    @Test
    void userPrototypeAssignment_winsOverIntrinsic() {
        // Foo.prototype = X must surface X verbatim — even when X is itself a
        // function. The auto-allocated prototype is the fallback for
        // un-assigned functions; explicit own-slot writes must win. (Locked
        // down to prevent regression of the old "fromSuper instanceof JsFunction"
        // carve-out that silently discarded function-valued assignments.)
        assertEquals(true, eval(
                "function Foo() {} function Bar() {} Foo.prototype = Bar; Foo.prototype === Bar"));
        assertEquals(true, eval(
                "function Foo() {} var p = {x: 1}; Foo.prototype = p; Foo.prototype === p"));
    }

    @Test
    void instanceMethodLookup_identityStable() {
        // arr.push and (same arr).push resolve to the same function via prototype chain.
        assertEquals(true, eval("var a = []; a.push === a.push"));
        // Across two arrays sharing Array.prototype, identity holds.
        assertEquals(true, eval("[].push === [].push"));
        // Instance method === prototype method.
        assertEquals(true, eval("var a = []; a.push === Array.prototype.push"));
    }

    @Test
    void mathConstantIdentity_stableForSameEngine() {
        assertEquals(true, eval("Math.PI === Math.PI"));
        assertEquals(true, eval("Math.abs === Math.abs"));
    }

    // -------------------------------------------------------------------------
    // Captured-binding mutability — closures mutate cells but cannot
    // structurally extend captured scope. Critical for BindingsStore
    // immutable flag in mega-commit 1E.
    // -------------------------------------------------------------------------

    @Test
    void closure_mutatesEnclosingLet() {
        assertEquals(2, eval(
                "function makeCounter() {"
                        + "  var n = 0;"
                        + "  return function() { return ++n; };"
                        + "}"
                        + "var c = makeCounter(); c(); c()"));
    }

    @Test
    void closure_capturesByReference_notValue() {
        assertEquals(42, eval(
                "var x = 1;"
                        + "function f() { return x; }"
                        + "x = 42;"
                        + "f()"));
    }

    @Test
    void closure_isolatedPerInvocation() {
        // Two counters share a function but have independent `n` cells.
        assertEquals(1, eval(
                "function makeCounter() { var n = 0; return function(){ return ++n; }; }"
                        + "var c1 = makeCounter();"
                        + "var c2 = makeCounter();"
                        + "c1(); c2()")); // c2's first call → 1, not 2
    }

    // -------------------------------------------------------------------------
    // Per-Engine isolation — built-in intrinsics survive across Engine
    // instances; user-set state on prototypes does not leak.
    // Critical for mega-commit 1D (per-Engine constructors).
    // -------------------------------------------------------------------------

    @Test
    void perEngine_intrinsicsAlwaysAvailable() {
        // Each fresh Engine sees Array.prototype.push, Math.PI, etc.
        assertEquals(true, new Engine().eval("typeof Array.prototype.push === 'function'"));
        assertEquals(true, new Engine().eval("typeof Math.PI === 'number'"));
        assertEquals(true, new Engine().eval("typeof Object.keys === 'function'"));
    }

    @Test
    void perEngine_userExtensionsDoNotLeak() {
        // Engine A extends Array.prototype; Engine B does not see it.
        Engine a = new Engine();
        a.eval("Array.prototype.fooBar = function() { return 42; };");
        assertEquals(42, a.eval("[].fooBar()"));
        Engine b = new Engine();
        assertEquals("undefined", b.eval("typeof [].fooBar"));
    }

    @Test
    void perEngine_freezeDoesNotLeak() {
        // freeze on Engine A's Object doesn't affect Engine B.
        Engine a = new Engine();
        a.eval("Object.freeze(Array.prototype);");
        Engine b = new Engine();
        // Engine B can still extend Array.prototype.
        b.eval("Array.prototype.fresh = function() { return 'ok'; };");
        assertEquals("ok", b.eval("[].fresh()"));
    }

    // -------------------------------------------------------------------------
    // Property attribute defaults — built-in intrinsic methods are W|C, no E.
    // Built-in numeric constants (Math.PI) are no-W, no-E, no-C.
    // length/name on functions are C-only. Critical for mega-commit 1A
    // (sealed Slot attrs byte must preserve these defaults).
    // -------------------------------------------------------------------------

    @Test
    void builtinMethod_attributes_writableConfigurable_notEnumerable() {
        assertEquals(true, eval(
                "var d = Object.getOwnPropertyDescriptor(Array.prototype, 'push');"
                        + " d.writable === true && d.configurable === true && d.enumerable === false"));
        assertEquals(true, eval(
                "var d = Object.getOwnPropertyDescriptor(Object.prototype, 'hasOwnProperty');"
                        + " d.writable === true && d.configurable === true && d.enumerable === false"));
    }

    @Test
    void mathPI_attributes_allFalse() {
        assertEquals(false, eval(
                "var d = Object.getOwnPropertyDescriptor(Math, 'PI'); d.writable"));
        assertEquals(false, eval(
                "var d = Object.getOwnPropertyDescriptor(Math, 'PI'); d.enumerable"));
        assertEquals(false, eval(
                "var d = Object.getOwnPropertyDescriptor(Math, 'PI'); d.configurable"));
    }

    @Test
    void functionLength_attributes_configurableOnly() {
        assertEquals(true, eval(
                "var d = Object.getOwnPropertyDescriptor(Math.cos, 'length');"
                        + " d.writable === false && d.enumerable === false && d.configurable === true"));
    }

    // -------------------------------------------------------------------------
    // Optional chaining (?.) propagation — critical for PropertyAccess unify
    // (mega-commit 2H, ?. baked into resolveProperty).
    // -------------------------------------------------------------------------

    @Test
    void optionalChain_propagatesNull() {
        assertEquals("undefined", eval("typeof (null?.foo)"));
        assertEquals("undefined", eval("typeof (undefined?.foo)"));
        assertEquals("undefined", eval("typeof (null?.foo?.bar)"));
        assertEquals("undefined", eval("typeof (null?.foo.bar)")); // short-circuit BEFORE the .bar
    }

    @Test
    void optionalChain_normalAccessOnNonNull() {
        assertEquals(1, eval("var o = {a: 1}; o?.a"));
        assertEquals(2, eval("var o = {a: {b: 2}}; o?.a?.b"));
    }

    @Test
    void optionalCall_short_circuit() {
        assertEquals("undefined", eval("typeof (null?.())"));
        assertEquals("undefined", eval("var o = {f: null}; typeof o.f?.()"));
    }

    @Test
    void optionalBracket_short_circuit() {
        assertEquals("undefined", eval("typeof (null?.[0])"));
        assertEquals(1, eval("[1, 2, 3]?.[0]"));
    }

    // -------------------------------------------------------------------------
    // Coercion — pinning current behavior so Terms.* in-place fixes
    // (mega-commit 2M) preserve the visible JS semantics.
    // -------------------------------------------------------------------------

    @Test
    void objectToNumber_NaN_notNull() {
        // Number({}) → NaN (spec ToNumber on object → ToPrimitive("number") → ...)
        assertEquals(true, eval("isNaN(Number({}))"));
        assertEquals(true, eval("isNaN(+{})"));
    }

    @Test
    void toPrimitive_hintNumber_callsValueOf() {
        assertEquals(7, eval(
                "var o = {valueOf: function(){return 7;}, toString: function(){return 'x';}};"
                        + " +o"));
    }

    @Test
    void toPrimitive_objectWithOnlyToString_concatsAsString() {
        // ES §13.15.3 binary `+`: ToPrimitive(o, "default") on a plain object,
        // which OrdinaryToPrimitive runs as valueOf-then-toString. With no
        // valueOf override, falls through to toString.
        assertEquals("x", eval(
                "var o = {toString: function(){return 'x';}};"
                        + " o + ''"));
    }

    @Test
    void toBoolean_emptyArrayIsTruthy() {
        // Spec: any object including [] is truthy under ToBoolean.
        assertEquals(true, eval("Boolean([])"));
        assertEquals(true, eval("Boolean({})"));
    }

    @Test
    void toBoolean_zeroAndEmptyAreFalsy() {
        assertEquals(false, eval("Boolean(0)"));
        assertEquals(false, eval("Boolean('')"));
        assertEquals(false, eval("Boolean(null)"));
        assertEquals(false, eval("Boolean(undefined)"));
        assertEquals(false, eval("Boolean(NaN)"));
    }

    // -------------------------------------------------------------------------
    // Sloppy mode (no directive) stays lenient: rejected [[Set]] / [[Delete]]
    // are silent no-ops. The strict-mode counterparts below pin the TypeError /
    // ReferenceError flips that a "use strict" directive activates. Both halves
    // are load-bearing — the lenient default is the documented engine policy.
    // -------------------------------------------------------------------------

    @Test
    void lenient_writeToFrozenIsSilent() {
        assertEquals(1, eval(
                "var o = {a: 1}; Object.freeze(o); o.a = 99; o.a"));
    }

    @Test
    void lenient_writeToReadOnlyIsSilent() {
        assertEquals(1, eval(
                "var o = {};"
                        + " Object.defineProperty(o, 'x', {value: 1, writable: false});"
                        + " o.x = 99; o.x"));
    }

    @Test
    void lenient_deleteNonConfigurableIsSilent() {
        assertEquals(true, eval(
                "var o = {};"
                        + " Object.defineProperty(o, 'x', {value: 1, configurable: false});"
                        + " delete o.x;"
                        + " o.hasOwnProperty('x')"));
    }

    // --- strict-mode flips (assert via JS try/catch so the engine's own error
    //     routing is part of the invariant) ------------------------------------

    /** Helper: run {@code body} under "use strict" and return the caught
     *  error's {@code .name}, or "no-throw" if it completed normally. */
    private Object strictErrName(String body) {
        return eval("'use strict';"
                + " try { " + body + "; 'no-throw'; } catch (e) { e.name; }");
    }

    @Test
    void strict_undeclaredAssignThrowsReferenceError() {
        assertEquals("ReferenceError", strictErrName("undeclaredName = 1"));
        // sloppy: same code creates an implicit global (no throw).
        assertEquals(1, eval("(function(){ sloppyGlobal = 1; return sloppyGlobal; })()"));
    }

    @Test
    void strict_writeToFrozenThrowsTypeError() {
        assertEquals("TypeError",
                strictErrName("var o = {a: 1}; Object.freeze(o); o.a = 99"));
    }

    @Test
    void strict_writeToReadOnlyThrowsTypeError() {
        assertEquals("TypeError", strictErrName(
                "var o = {}; Object.defineProperty(o, 'x', {value: 1, writable: false}); o.x = 9"));
    }

    @Test
    void strict_setGetterOnlyThrowsTypeError() {
        assertEquals("TypeError", strictErrName(
                "var o = {}; Object.defineProperty(o, 'x', {get: function(){return 7;}}); o.x = 9"));
    }

    @Test
    void strict_addToNonExtensibleThrowsTypeError() {
        assertEquals("TypeError", strictErrName(
                "var o = {}; Object.preventExtensions(o); o.y = 1"));
    }

    @Test
    void strict_deleteNonConfigurableThrowsTypeError() {
        assertEquals("TypeError", strictErrName(
                "var o = {}; Object.defineProperty(o, 'x', {value: 1, configurable: false}); delete o.x"));
    }

    @Test
    void strict_thisInPlainCallIsUndefined() {
        // sloppy: `this` substitutes to the global object → typeof "object".
        assertEquals("object", eval("function f(){ return typeof this; } f()"));
        // strict: no substitution → undefined.
        assertEquals("undefined", eval(
                "'use strict'; function f(){ return typeof this; } f()"));
    }

    @Test
    void strict_isLexicallyInherited() {
        // A nested function defined inside a strict function is itself strict,
        // even without its own directive: the undeclared assign throws.
        assertEquals("ReferenceError", strictErrName(
                "function outer(){ function inner(){ leaked = 1; } inner(); } outer()"));
    }

    @Test
    void strict_directiveOnlyAppliesToOwnAndNestedScopes() {
        // A "use strict" *inside* a function does not leak to the caller's
        // sloppy scope: the implicit global after the call still works.
        assertEquals(2, eval(
                "function strictFn(){ 'use strict'; return 1; }"
                        + " strictFn(); afterCall = 2; afterCall"));
    }

    // -------------------------------------------------------------------------
    // Object.freeze / seal / preventExtensions on JsArray — indexed-write
    // enforcement that the dense `list` backing store also honors (the
    // namedProps overrides honored attrs all along; the dense list path
    // didn't until the freeze-enforcement work landed).
    // -------------------------------------------------------------------------

    @Test
    void lenient_writeToFrozenArrayIndexIsSilent() {
        assertEquals(1, eval(
                "var a = [1, 2, 3]; Object.freeze(a); a[0] = 99; a[0]"));
    }

    @Test
    void lenient_extendFrozenArrayIsSilent() {
        assertEquals(3, eval(
                "var a = [1, 2, 3]; Object.freeze(a); a[5] = 'x'; a.length"));
    }

    @Test
    void frozenArrayDescriptorReportsNonWritableNonConfigurable() {
        assertEquals(false, eval(
                "var a = [1]; Object.freeze(a);"
                        + " Object.getOwnPropertyDescriptor(a, 0).writable"));
        assertEquals(false, eval(
                "var a = [1]; Object.freeze(a);"
                        + " Object.getOwnPropertyDescriptor(a, 0).configurable"));
    }

    @Test
    void sealedArrayAllowsExistingIndexWriteButBlocksNewIndex() {
        // Sealed: existing-index modification still allowed (writable=true);
        // adding a new index is blocked (non-extensible).
        assertEquals(99, eval(
                "var a = [1, 2, 3]; Object.seal(a); a[0] = 99; a[0]"));
        assertEquals(3, eval(
                "var a = [1, 2, 3]; Object.seal(a); a[5] = 'x'; a.length"));
    }

    @Test
    void sealedArrayDescriptorReportsNonConfigurableButWritable() {
        assertEquals(true, eval(
                "var a = [1]; Object.seal(a);"
                        + " Object.getOwnPropertyDescriptor(a, 0).writable"));
        assertEquals(false, eval(
                "var a = [1]; Object.seal(a);"
                        + " Object.getOwnPropertyDescriptor(a, 0).configurable"));
    }

    @Test
    void nonExtensibleArrayBlocksNewIndexButAllowsExisting() {
        assertEquals(99, eval(
                "var a = [1, 2, 3]; Object.preventExtensions(a); a[0] = 99; a[0]"));
        assertEquals(3, eval(
                "var a = [1, 2, 3]; Object.preventExtensions(a); a[5] = 'x'; a.length"));
    }

    @Test
    void nonExtensibleArrayBlocksLengthExtension() {
        assertEquals(3, eval(
                "var a = [1, 2, 3]; Object.preventExtensions(a); a.length = 10; a.length"));
    }

    @Test
    void frozenArrayBlocksHoleFill() {
        // Filling a HOLE creates a new own property — frozen blocks it.
        // Use [1,,3] not [,,,] because the implementation reads list[i] for
        // hole detection; HOLE positions count as "key absent".
        assertEquals(false, eval(
                "var a = [1,,3]; Object.freeze(a); a[1] = 2; a.hasOwnProperty(1)"));
    }

    @Test
    void pastEndIndexedWritePadsWithHoles() {
        // Spec: arr[i] = x for i >= length extends length and leaves
        // [oldLen, i) as absent indices (sparse holes), not as explicit
        // undefined. So hasOwnProperty must report false for the gap.
        assertEquals(false, eval("var a = []; a[5] = 'x'; a.hasOwnProperty(0)"));
        assertEquals(false, eval("var a = []; a[5] = 'x'; a.hasOwnProperty(4)"));
        assertEquals(true, eval("var a = []; a[5] = 'x'; a.hasOwnProperty(5)"));
        assertEquals(6, eval("var a = []; a[5] = 'x'; a.length"));
        // The gap reads as undefined per JS semantics — same as a literal
        // hole. typeof of a hole is "undefined".
        assertEquals("undefined", eval("var a = []; a[5] = 'x'; typeof a[0]"));
    }

    @Test
    void joinEmitsEmptyForHoles() {
        // Spec §23.1.3.18: join walks 0..length-1, holes contribute "".
        // Pre-rewrite, join used the hole-skipping {@code jsEntries} which
        // produced "0,3" — wrong. Locked down so a future "use jsEntries
        // for join" simplification doesn't regress.
        assertEquals("0,,,3", eval("[0,,,3].join()"));
        assertEquals("0,,,3", eval("var x=[]; x[0]=0; x[3]=3; x.join()"));
        assertEquals(",,,", eval("[,,,,].join()")); // 4 holes → 3 commas
    }

    @Test
    void toStringEmitsEmptyForHoles() {
        // Array.prototype.toString delegates to join — same hole semantics.
        assertEquals("0,,,3", eval("[0,,,3].toString()"));
    }

    // -------------------------------------------------------------------------
    // Object.getPrototypeOf dispatches via ObjectLike for all three storage
    // shapes — JsObject, JsArray, and Prototype singletons. Without the
    // unified ObjectLike branch, Set.prototype / Map.prototype etc. wrongly
    // returned null. See JS_ENGINE.md § Prototype machinery.
    // -------------------------------------------------------------------------

    @Test
    void getPrototypeOf_setPrototype_returnsObjectPrototype() {
        assertEquals(true, eval("Object.getPrototypeOf(Set.prototype) === Object.prototype"));
        assertEquals(true, eval("Object.getPrototypeOf(Map.prototype) === Object.prototype"));
        assertEquals(true, eval("Object.getPrototypeOf(Array.prototype) === Object.prototype"));
    }

    // -------------------------------------------------------------------------
    // ES2025 Set.prototype set-algebra (§24.2.4) — bypasses Set.prototype.add
    // (verified by test262 add-not-called.js); honors size-based ordering;
    // normalizes -0 to +0 on values pulled from foreign keys() iteration.
    // -------------------------------------------------------------------------

    @Test
    void setUnion_combinesSetsPreservingOrder() {
        assertEquals("1,2,3", eval(
                "Array.from(new Set([1,2]).union(new Set([2,3]))).join(',')"));
    }

    @Test
    void setIntersection_orderFollowsSmallerOperand() {
        // this.size <= other.size: order from this.
        assertEquals("1,3", eval(
                "Array.from(new Set([1,3,5]).intersection(new Set([3,2,1]))).join(',')"));
        // this.size > other.size: order from other.
        assertEquals("1,3", eval(
                "Array.from(new Set([3,2,1,0]).intersection(new Set([1,3,5]))).join(',')"));
    }

    @Test
    void setDifferenceAndSymDiff_basics() {
        assertEquals("1", eval(
                "Array.from(new Set([1,2]).difference(new Set([2,3]))).join(',')"));
        assertEquals("1,3", eval(
                "Array.from(new Set([1,2]).symmetricDifference(new Set([2,3]))).join(',')"));
    }

    @Test
    void setSubsetSupersetDisjoint_basics() {
        assertEquals(true, eval("new Set([1,2]).isSubsetOf(new Set([1,2,3]))"));
        assertEquals(false, eval("new Set([1,2]).isSubsetOf(new Set([2,3]))"));
        assertEquals(true, eval("new Set([1,2,3]).isSupersetOf(new Set([1,2]))"));
        assertEquals(true, eval("new Set([1,2]).isDisjointFrom(new Set([3,4]))"));
        assertEquals(false, eval("new Set([1,2]).isDisjointFrom(new Set([2,3]))"));
    }

    // -------------------------------------------------------------------------
    // ES2024 grouping — Object.groupBy returns a null-prototype object;
    // Map.groupBy returns a fresh Map with -0 → +0 key normalization.
    // -------------------------------------------------------------------------

    @Test
    void objectGroupBy_returnsNullPrototype() {
        assertEquals(true, eval(
                "var o = Object.groupBy([1,2,3], i => i % 2 ? 'odd' : 'even');"
                        + " Object.getPrototypeOf(o) === null"));
        assertEquals("undefined", eval(
                "typeof Object.groupBy([1], () => 'k').hasOwnProperty"));
    }

    @Test
    void mapGroupBy_normalizesNegativeZero() {
        // -0 and +0 collapse into a single Map key after spec normalization.
        assertEquals(1, eval(
                "var m = Map.groupBy([-0, +0], i => i); m.size"));
        assertEquals(2, eval(
                "var m = Map.groupBy([-0, +0], i => i); m.get(0).length"));
    }

    // -------------------------------------------------------------------------
    // ES2025 upsert: Map.prototype.{getOrInsert, getOrInsertComputed}.
    // getOrInsertComputed must NOT invoke the callback when the key is
    // already present, and must surface Java-null callback returns as
    // undefined (no `null` leaking into JS land).
    // -------------------------------------------------------------------------

    @Test
    void mapGetOrInsert_returnsExistingValueWithoutOverwrite() {
        assertEquals("a", eval("var m = new Map([[1,'a']]); m.getOrInsert(1, 'b')"));
        assertEquals("a", eval("var m = new Map([[1,'a']]); m.getOrInsert(1, 'b'); m.get(1)"));
    }

    @Test
    void mapGetOrInsertComputed_callbackSkippedWhenKeyPresent() {
        assertEquals(false, eval(
                "var called = false;"
                        + " var m = new Map([[1,'a']]);"
                        + " m.getOrInsertComputed(1, () => { called = true; return 'b'; });"
                        + " called"));
    }

    @Test
    void mapGetOrInsertComputed_voidReturnSurfacesAsUndefined() {
        assertEquals("undefined", eval(
                "var m = new Map();"
                        + " m.getOrInsertComputed(1, () => {});"
                        + " typeof m.get(1)"));
    }

    @Test
    void popInvokesPrototypeGetterForHoleAtLastIndex() {
        // Spec: Array.prototype.pop step 4d Get(O, ToString(len-1)) walks
        // the proto chain when the index is a hole (own property absent).
        // A getter installed on Array.prototype["0"] for [<hole>] fires
        // exactly once during pop. Pre-rewrite never invoked the getter.
        assertEquals(1, eval(
                "var a = new Array(1); var calls = 0;"
                        + " Object.defineProperty(Array.prototype, '0',"
                        + "   {get: function(){ calls++; }, configurable: true});"
                        + " try { a.pop(); } catch (e) {}"
                        + " var c = calls;"
                        + " delete Array.prototype['0'];"
                        + " c"));
    }

    // -------------------------------------------------------------------------
    // Abrupt completion from an if-statement test expression.
    //
    // The engine propagates errors via {@code context.stopAndThrow} (a
    // sentinel-style mechanism) rather than Java exceptions, so each
    // control-flow site that evaluates a sub-expression must check
    // {@code isStopped()} before acting on the result. {@link
    // Interpreter#evalIfStmt} previously ignored the stop signal; a thrown
    // error inside the condition surfaced as an undefined return, the
    // truthy check read it as falsy, and the else-branch silently ran. The
    // pending throw was eaten before reaching the surrounding try/catch.
    //
    // Pinned because a regression here is silent in production code (a
    // catch block runs with the wrong message or the throw never surfaces
    // at all) and was the root cause of ~10 test262 length-descriptor
    // verifyProperty failures whose isWritable RangeError got swallowed by
    // the inner if.
    // -------------------------------------------------------------------------

    @Test
    void ifConditionThrowPropagatesToCatch() {
        // Spec: a thrown exception in the if condition skips both branches
        // and propagates to the surrounding catch.
        assertEquals("caught:boom", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch';"
                        + " try { if (thrower()) msg='if-true'; else msg='if-false'; }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg"));
    }

    @Test
    void ifConditionThrowInOrChain_propagates() {
        // Same invariant exercised through a complex condition (||, !==).
        // Mirrors {@code propertyHelper.verifyProperty}'s
        // {@code desc.writable !== isWritable(obj, name)} call shape.
        assertEquals("caught:boom", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch';"
                        + " try { if (false || true !== thrower()) msg='if-true'; else msg='if-false'; }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg"));
    }

    @Test
    void whileConditionThrow_propagates() {
        // §14.7.3 abrupt completion in the while loop-test must skip the body
        // and surface the throw to the surrounding catch — was: body silently ran
        // because Terms.isTruthy(thrownJsError) returned true.
        assertEquals("caught:boom", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch';"
                        + " try { while (thrower()) msg='body-ran'; }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg"));
    }

    @Test
    void doWhileConditionThrow_propagates() {
        // §14.7.2 doWhile evaluates body first, then test; if test throws,
        // the second iteration must not run and the throw must propagate.
        // Body should have run exactly once before the throw.
        assertEquals("caught:boom:1", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch'; var count = 0;"
                        + " try { do { count++; } while (thrower()); }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg + ':' + count"));
    }

    @Test
    void forConditionThrow_propagates() {
        // §14.7.4 abrupt completion in the C-style for loop-test must exit
        // without running the body or the increment.
        assertEquals("caught:boom", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch';"
                        + " try { for (var i=0; thrower(); i++) msg='body-ran'; }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg"));
    }

    @Test
    void switchDiscriminantThrow_propagates() {
        // §14.12 abrupt completion in the switch discriminant must skip the body.
        assertEquals("caught:boom", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch';"
                        + " try { switch (thrower()) { case 1: msg='one'; break; default: msg='dflt'; } }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg"));
    }

    @Test
    void switchCaseLabelThrow_propagates() {
        // Abrupt completion in a CaseClause expression must propagate.
        assertEquals("caught:boom", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch';"
                        + " try { switch (1) { case thrower(): msg='matched'; break; default: msg='dflt'; } }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg"));
    }

    @Test
    void objectAssign_mutatesAndReturnsTheTargetAndFiresItsSetters() {
        // §20.1.2.1: identity is observable, and step 4c is Set(to, key, value, true)
        assertEquals(true, eval("var t = {}; Object.assign(t, {a: 1}) === t"));
        assertEquals(1, eval("var t = {}; Object.assign(t, {a: 1}); t.a"));
        assertEquals(3, eval("var seen; var t = { set x(v){ seen = v } }; Object.assign(t, {x: 3}); seen"));
    }

    @Test
    void protoSetter_escapedStringSpellingCounts() {
        // B.3.1 compares the StringValue — an escaped "__proto__" key is
        // still the proto-setter form
        assertEquals(true, eval("Object.getPrototypeOf({\"__prot\\u006f__\": null}) === null"));
    }

    @Test
    void matchAll_honorsStickyAndClonesLastIndex() {
        // §22.2.6.9: sticky anchoring applies, and the iterator's position is
        // cloned from the receiver — the original regex is never mutated
        assertEquals(0, eval("[...'ba'.matchAll(/a/gy)].length"));
        assertEquals(2, eval("[...'aab'.matchAll(/a/gy)].length"));
        assertEquals(0, eval("var y = /a/gy; [...'aab'.matchAll(y)]; y.lastIndex"));
        // empty matches advance and terminate
        assertEquals(3, eval("[...'ba'.matchAll(/(?:)/gu)].length"));
    }

    @Test
    void split_unicodeFlagAdvancesOverSurrogatePairs() {
        // §6.1.4 AdvanceStringIndex under /u — never through a surrogate pair
        assertEquals(3, eval("'a😀b'.split(/(?:)/u).length"));
        assertEquals("😀", eval("'a😀b'.split(/(?:)/u)[1]"));
    }

    @Test
    void jsonStringify_arrayHoleReadsThroughGet() {
        // §25.5.2: Get(array, i) — an own accessor at a hole index fires
        assertEquals("[7]", eval(
                "var a = new Array(1); Object.defineProperty(a, '0', { get: function(){ return 7 }, enumerable: true });"
                        + " JSON.stringify(a)"));
    }

    @Test
    void switch_caseMatchingIsStrictEquality() {
        // §14.12.9 CaseClauseIsSelected uses IsStrictlyEqual — NaN selects default
        assertEquals(2, eval("var r; switch (NaN) { case NaN: r = 1; break; default: r = 2; } r"));
    }

    @Test
    void switch_clauseLexicalBindingsAreInTdzFromCaseBlockEntry() {
        // §14.12.11: the CaseBlock environment exists (bindings uninitialized)
        // while case expressions evaluate — on the slotted and the store path
        // (a shadowed or closure-captured name) alike.
        assertEquals("ReferenceError", eval(
                "var msg; try { switch (0) { case 0: u; msg = 'no-tdz'; break; } }"
                        + " catch (e) { msg = e.name; } switch (0) { case 1: let u = 1; } msg"));
        assertEquals("ReferenceError", evalBothSlotModes(
                "function f() { let u = 'outer'; var msg; switch (0) { case 0: try { msg = u; } catch (e) { msg = e.name; }"
                        + " break; case 1: let u = 1; } return msg; } f() && f()"));
        // test262 switch/scope-lex-open-dflt: the discriminant is outside the
        // CaseBlock, a clause statement inside it
        assertEquals("outside,inside", evalBothSlotModes(
                "let x = 'outside'; var probeExpr, probeStmt;"
                        + " switch (probeExpr = function() { return x; }) {"
                        + " default: probeStmt = function() { return x; }; let x = 'inside'; }"
                        + " probeExpr() + ',' + probeStmt()"));
        // a class declared in a clause is lexical to the CaseBlock (test262 switch/scope-lex-class)
        assertEquals("undefined", evalBothSlotModes("switch (0) { default: class Sx {} } typeof Sx"));
    }

    // -------------------------------------------------------------------------
    // Temporal dead zone (§14.2.3 BlockDeclarationInstantiation, §10.2.11
    // FunctionDeclarationInstantiation, §16.1.7 GlobalDeclarationInstantiation,
    // §14.7.5.6 ForIn/OfHeadEvaluation): a scope's let / const / class bindings
    // exist from scope ENTRY, uninitialized. Any read or write before the
    // declaration runs throws ReferenceError — it never falls through to an outer
    // binding of the same name, never creates an implicit global, and a closure
    // created before the declaration (a hoisted function) sees the same TDZ.
    // Every pin runs with slot frames on and off (SlotFrameTest's invariant), and
    // functions are called twice so the deferred frame attaches on the second call.
    // -------------------------------------------------------------------------

    /** Evaluate with slot frames on and off; assert identical results; return it. */
    private Object evalBothSlotModes(String src) {
        boolean prev = SlotTable.ENABLED;
        try {
            SlotTable.ENABLED = true;
            Object on = eval(src);
            SlotTable.ENABLED = false;
            Object off = eval(src);
            assertEquals(off, on, "slot frames on vs off differ for:\n" + src);
            return on;
        } finally {
            SlotTable.ENABLED = prev;
        }
    }

    @Test
    void tdz_readBeforeBlockLetDoesNotReachOuterBinding() {
        // the read is a ReferenceError, not the outer `s`
        assertEquals("tdz,tdz", evalBothSlotModes(
                "function t() { var s = 1; { var seen; try { seen = s; } catch (e) { seen = 'tdz'; } let s = 2;"
                        + " return seen; } } t() + ',' + t()"));
        // same with the name only ever declared in the block (slot-eligible shape)
        assertEquals("tdz,tdz", evalBothSlotModes(
                "function t() { for (var i = 0; i < 1; i++) { var seen; try { seen = q; } catch (e) { seen = 'tdz'; }"
                        + " let q = 2; } return seen; } t() + ',' + t()"));
        // const and a function-body-level let
        assertEquals("ReferenceError,ReferenceError", evalBothSlotModes(
                "var c = 'outer'; function t() { try { return c; } catch (e) { return e.name; } const c = 1; }"
                        + " t() + ',' + t()"));
    }

    @Test
    void tdz_writeBeforeDeclarationThrows() {
        // plain, compound and destructuring assignment — never the outer binding,
        // never an implicit global (test262 assignment/dstr/*-put-let)
        assertEquals("ReferenceError,1", evalBothSlotModes(
                "var x = 1; var r; { try { x = 2; } catch (e) { r = e.name; } let x; } r + ',' + x"));
        assertEquals("ReferenceError,undefined", evalBothSlotModes(
                "var r; { try { fresh = 2; } catch (e) { r = e.name; } let fresh; } r + ',' + typeof fresh"));
        assertEquals("ReferenceError", evalBothSlotModes(
                "function t() { try { n += 1; } catch (e) { return e.name; } let n = 0; } t() && t()"));
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; try { [d] = [1]; } catch (e) { r = e.name; } let d; r"));
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; try { ({ k: d2 } = { k: 1 }); } catch (e) { r = e.name; } let d2; r"));
    }

    @Test
    void tdz_closureCreatedBeforeDeclarationSeesTheTdz() {
        // test262 statements/let/{block-local,function-local,global}-closure-set-before-initialization
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; try { { function f() { x = 1; } f(); let x; } } catch (e) { r = e.name; } r"));
        assertEquals("ReferenceError,ReferenceError", evalBothSlotModes(
                "function t() { function f() { x = 1; } try { f(); } catch (e) { return e.name; } let x; }"
                        + " t() + ',' + t()"));
        assertEquals("ReferenceError", evalBothSlotModes(
                "function f() { x = 1; } var r; try { f(); } catch (e) { r = e.name; } let x; r"));
        // ... and the same captured cell once the declaration initializes it
        assertEquals("5,5", evalBothSlotModes(
                "function t() { { function f() { return x; } let x = 5; return f(); } } t() + ',' + t()"));
        // a fresh cell per block entry: each iteration's hoisted closure keeps its own value
        assertEquals("0,1,2", evalBothSlotModes(
                "var fs = []; for (var i = 0; i < 3; i++) { function g() { return v; } let v = i; fs.push(g); }"
                        + " fs.map(function (f) { return f(); }).join()"));
    }

    @Test
    void tdz_typeofThrowsForATdzBinding() {
        // §13.5.3: only an unresolvable reference reads "undefined"
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; { try { r = typeof q; } catch (e) { r = e.name; } let q; } r"));
        assertEquals("ReferenceError", evalBothSlotModes(
                "function t() { try { return typeof q; } catch (e) { return e.name; } let q; } t() && t()"));
        assertEquals("undefined", evalBothSlotModes("typeof neverDeclaredAnywhere"));
    }

    @Test
    void tdz_classDeclarationIsLexical() {
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; try { new C(); } catch (e) { r = e.name; } class C {} r"));
        // block-scoped, not hoisted to the function / script
        assertEquals("function,undefined", evalBothSlotModes(
                "var r; { class D {} r = typeof D; } r + ',' + typeof D"));
        // the heritage evaluates with the class's own name uninitialized
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; try { class E extends E {} } catch (e) { r = e.name; } r"));
        // methods and static initializers see the inner binding
        assertEquals(true, evalBothSlotModes(
                "class F { static self = F; static make() { return new F(); } } F.make() instanceof F && F.self === F"));
        // a class EXPRESSION's name is bound only inside the class
        assertEquals("Inner,undefined", evalBothSlotModes(
                "var X = class Inner { static who() { return Inner.name; } }; X.who() + ',' + typeof Inner"));
        // the declaration's binding is mutable (let-like), the inner one is not
        assertEquals("2,TypeError", evalBothSlotModes(
                "class G { static m() { try { G = 1; } catch (e) { return e.name; } } } var r = G.m(); G = 2; G + ',' + r"));
    }

    @Test
    void tdz_forHeadBindingsAreInTdzWhileTheHeadEvaluates() {
        // test262 for-of / for-in head-{let,const}-bound-names-fordecl-tdz
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; let x = 1; try { for (let x of [x]) {} } catch (e) { r = e.name; } r"));
        assertEquals("ReferenceError", evalBothSlotModes(
                "var r; const y = {a: 1}; try { for (const y in y) {} } catch (e) { r = e.name; } r"));
        // C-style init (§14.7.4.2: the loop environment exists before the initializer)
        assertEquals("ReferenceError,ReferenceError", evalBothSlotModes(
                "function t() { let z = 1; try { for (let z = z; z < 2; z++) {} } catch (e) { return e.name; } }"
                        + " t() + ',' + t()"));
        // test262 for-of/scope-head-lex-open: a closure created in the head sees the TDZ binding
        assertEquals("outside,ReferenceError", evalBothSlotModes(
                "let w = 'outside'; var probeBefore = function () { return w; }; var probeExpr;"
                        + " for (let w of (probeExpr = function () { typeof w; }, [])) ;"
                        + " var r; try { probeExpr(); } catch (e) { r = e.name; } probeBefore() + ',' + r"));
    }

    @Test
    void forHead_destructuringBindsItsBoundNamesOnly() {
        // `let { x: y }` binds y — the property key x is not a binding
        // (test262 statements/for/dstr/*-obj-ptrn-prop-*)
        assertEquals("23,ReferenceError", evalBothSlotModes(
                "var out; for (let { x: y } = { x: 23 }; !out; ) { var r; try { x; } catch (e) { r = e.name; }"
                        + " out = y + ',' + r; } out"));
    }

    @Test
    void tdz_parameterDefaultsResolveOutsideTheBody() {
        // a body-level let is NOT yet in scope while the parameter list evaluates
        // (a separate environment, §10.2.11 step 28) — the default reaches the outer x
        assertEquals("1,1", evalBothSlotModes(
                "var x = 1; function f(a = x) { let x = 2; return a; } f() + ',' + f()"));
    }

    @Test
    void tdz_scriptTopLevelAndReplRedeclaration() {
        boolean prev = SlotTable.ENABLED;
        try {
            for (boolean slots : new boolean[]{true, false}) {
                SlotTable.ENABLED = slots;
                Engine engine = new Engine();
                // a script-level let is in its TDZ for the whole script before it
                assertEquals("ReferenceError", engine.eval(
                        "var r; try { top; } catch (e) { r = e.name; } let top = 1; r"));
                // a later eval may re-declare it (karate's REPL semantics): no TDZ window
                // reopens for the earlier binding, closures from the first eval keep working
                // and see the re-declared value
                engine.eval("function readTop() { return top; }");
                assertEquals(1, engine.eval("readTop()"));
                assertEquals("1,2", engine.eval("var before = readTop(); let top = 2; before + ',' + readTop()"));
                assertEquals(2, engine.eval("top"));
                // a host binding is shadowed by a script let from script entry
                engine.put("hosted", 7);
                assertEquals("ReferenceError,8", engine.eval(
                        "var r; try { r = hosted; } catch (e) { r = e.name; } let hosted = 8; r + ',' + hosted"));
            }
        } finally {
            SlotTable.ENABLED = prev;
        }
    }

    @Test
    void delete_returnsSpecBooleans() {
        // §13.5.1.2: primitive bases ToObject into a temp wrapper (delete
        // succeeds); sloppy delete of a non-configurable own property is false
        assertEquals(true, eval("delete (1).x"));
        assertEquals(true, eval("delete 'ab'.x"));
        assertEquals(false, eval("delete 'ab'.length"));
        assertEquals(false, eval("delete 'ab'[0]"));
        assertEquals(false, eval(
                "var o = {}; Object.defineProperty(o, 'x', { value: 1, configurable: false }); delete o.x"));
        assertEquals(true, eval("var o = { x: 1 }; delete o.x"));
    }

    @Test
    void exponentiation_unaryBaseIsParseError() {
        // §13.6: the base of ** must be an UpdateExpression
        for (String src : new String[]{"delete ({a:1}).a ** 2", "typeof 1 ** 2", "-1 ** 2", "!1 ** 2", "void 0 ** 2"}) {
            assertThrows(Exception.class, () -> eval(src), src);
        }
        assertEquals(0.5, eval("2 ** -1"));   // unary on the RHS is legal
        assertEquals(1, eval("(-1) ** 2"));   // parenthesized base is legal
    }

    @Test
    void numericLiteral_exponentRequiresDigits() {
        assertThrows(Exception.class, () -> eval("1.e"));
        assertThrows(Exception.class, () -> eval("1e+"));
        assertEquals(100, eval("1.e2"));
    }

    @Test
    void jsonStringify_readsThroughGetAndReturnsUndefinedForUnrepresentableRoot() {
        // §25.5.2 SerializeJSONProperty does Get(holder, key): accessors run
        assertEquals("{\"x\":1}", eval("JSON.stringify({get x(){ return 1 }})"));
        // PropertyList keys resolve through the prototype chain
        assertEquals("{\"x\":7}", eval(
                "var p = { get x(){ return 7 } }; JSON.stringify(Object.create(p), ['x'])"));
        assertEquals("undefined", eval("typeof JSON.stringify(undefined)"));
        assertEquals("undefined", eval("typeof JSON.stringify(function(){})"));
    }

    @Test
    void switch_caseBlockIsOneSharedLexicalEnvironment() {
        // §14.12.11: the whole CaseBlock gets ONE fresh declarative environment.
        // A clause-level `let` must not collide with an outer binding of the same
        // name, must be shared across fallthrough clauses, and must not leak out.
        assertEquals("outer", eval(
                "let x = 'outer'; switch (0) { case 0: let x = 'inner'; } x"));
        assertEquals(9, eval(
                "var got; switch (2) { case 2: const c = 9; case 3: got = c; break; } got"));
        assertEquals("no-leak", eval(
                "switch (0) { default: let y = 1; }"
                        + " var msg; try { y; msg = 'leaked'; } catch (e) { msg = 'no-leak'; } msg"));
    }

    @Test
    void ternaryTestThrow_propagates() {
        // §13.14 abrupt completion in the ?: test must skip both branches.
        assertEquals("caught:boom", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var msg = 'no-catch';"
                        + " try { msg = thrower() ? 'a' : 'b'; }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg"));
    }

    @Test
    void logicAndShortCircuitOnThrow_propagates() {
        // §13.13 abrupt completion in the LHS of && / || must not evaluate the RHS.
        // rhsRan must remain false because the throw short-circuits.
        assertEquals("caught:boom:false", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var rhsRan = false;"
                        + " function rhs(){ rhsRan = true; return 1; }"
                        + " var msg = 'no-catch';"
                        + " try { var x = thrower() && rhs(); msg='unreached'; }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg + ':' + rhsRan"));
    }

    @Test
    void logicNullishShortCircuitOnThrow_propagates() {
        // §13.13 ?? must propagate LHS throw without evaluating RHS.
        assertEquals("caught:boom:false", eval(
                "function thrower(){ throw new Error('boom'); }"
                        + " var rhsRan = false;"
                        + " function rhs(){ rhsRan = true; return 1; }"
                        + " var msg = 'no-catch';"
                        + " try { var x = thrower() ?? rhs(); msg='unreached'; }"
                        + " catch (e) { msg = 'caught:' + e.message; }"
                        + " msg + ':' + rhsRan"));
    }

    // -------------------------------------------------------------------------
    // Generic descriptor preserves existing accessor type.
    //
    // Spec ValidateAndApplyPropertyDescriptor §10.1.6.3: when the new
    // descriptor specifies neither value/writable nor get/set, the existing
    // descriptor's *type* is preserved — only the attribute byte changes.
    // Pre-fix {@link JsObjectConstructor#defineProperty} clobbered an
    // existing AccessorSlot with a fresh DataSlot carrying undefined when
    // the new descriptor had only enumerable/configurable fields.
    // -------------------------------------------------------------------------

    @Test
    void genericDescriptor_onAccessor_preservesGetSet() {
        assertEquals("data", eval(
                "var obj = {}; obj.v = 'data';"
                        + " Object.defineProperty(obj, '0',"
                        + "   {get: function(){ return obj.v; },"
                        + "    set: function(x){ obj.v = x; },"
                        + "    enumerable: true, configurable: true});"
                        + " Object.defineProperty(obj, '0', {enumerable: false});"
                        + " obj['0']"));
    }

    @Test
    void genericDescriptor_onAccessor_preservesShape() {
        assertEquals(true, eval(
                "var obj = {};"
                        + " Object.defineProperty(obj, 'x', {get: function(){ return 7; }, configurable: true});"
                        + " Object.defineProperty(obj, 'x', {enumerable: false});"
                        + " var d = Object.getOwnPropertyDescriptor(obj, 'x');"
                        + " typeof d.get === 'function' && d.value === undefined"));
    }

    // -------------------------------------------------------------------------
    // for-in walks the prototype chain for enumerable string keys.
    //
    // Spec §14.7.5.6 EnumerateObjectProperties yields enumerable own string
    // keys at every chain level, dedup'd. {@link Terms#forInIterable} is
    // the back-end. Earlier toIterable-only path yielded own properties
    // only — silent miss for the inherited case (test262
    // {@code defineProperty/15.2.3.6-4-{404,414,419,580,585,590,595}}).
    // -------------------------------------------------------------------------

    @Test
    void forIn_walksPrototypeChain_yieldsInheritedEnumerable() {
        assertEquals(true, eval(
                "Object.defineProperty(Function.prototype, 'p',"
                        + "   {value: 1, writable: true, enumerable: true, configurable: true});"
                        + " var fn = function(){};"
                        + " var found = false;"
                        + " for (var k in fn) { if (k === 'p') found = true; }"
                        + " delete Function.prototype.p;"
                        + " found"));
    }

    @Test
    void forIn_skipsInheritedNonEnumerable() {
        assertEquals(false, eval(
                "Object.defineProperty(Function.prototype, 'p',"
                        + "   {value: 1, writable: true, enumerable: false, configurable: true});"
                        + " var fn = function(){};"
                        + " var found = false;"
                        + " for (var k in fn) { if (k === 'p') found = true; }"
                        + " delete Function.prototype.p;"
                        + " found"));
    }

    // -------------------------------------------------------------------------
    // defineProperty on a Prototype with a data descriptor stores the attrs.
    //
    // {@link JsObjectConstructor#applyDefine} previously fell through to
    // {@code putMember} for Prototype targets, dropping the descriptor's
    // attribute byte. {@link Prototype#defineOwn} carries it now so that
    // the for-in enumerable filter (above) and getOwnPropertyDescriptor
    // both see the spec-correct attrs.
    // -------------------------------------------------------------------------

    @Test
    void defineProperty_onPrototype_dataDescriptor_storesAttrs() {
        assertEquals(false, eval(
                "Object.defineProperty(Function.prototype, 'p',"
                        + "   {value: 1, writable: true, enumerable: false, configurable: true});"
                        + " var d = Object.getOwnPropertyDescriptor(Function.prototype, 'p');"
                        + " var enumerable = d.enumerable;"
                        + " delete Function.prototype.p;"
                        + " enumerable"));
    }

    // -------------------------------------------------------------------------
    // Reading a literal-null own value on a JsArray surfaces as null,
    // not undefined.
    //
    // {@link PropertyAccess#getByName}'s {@code isFound} fallback wrongly
    // converted a found-but-null result to undefined when the receiver was
    // a JsArray (the JsObject branch already had a containsKey-first
    // bypass; the JsArray branch did not). Test262
    // {@code defineProperty/15.2.3.6-4-216} writes
    // {@code defineProperty(arr, "0", {value: null})} and reads back —
    // {@code arr[0] === null} must hold.
    // -------------------------------------------------------------------------

    @Test
    void jsArray_definePropertyValueNull_readsAsNull() {
        assertEquals(true, eval(
                "var a = []; Object.defineProperty(a, '0', {value: null});"
                        + " a[0] === null"));
    }

    // -------------------------------------------------------------------------
    // Object.defineProperty rejects a non-callable, non-undefined getter or
    // setter with TypeError. Per spec ToPropertyDescriptor §6.2.5.5: the
    // get/set field must be undefined or callable; null is non-callable
    // non-undefined → TypeError. Pre-fix our engine accepted null silently.
    // -------------------------------------------------------------------------

    @Test
    void definePropertyNullGetter_throwsTypeError() {
        assertEquals(true, eval(
                "var threw = false;"
                        + " try { Object.defineProperty({}, 'x', {get: null}); }"
                        + " catch (e) { threw = e instanceof TypeError; }"
                        + " threw"));
    }

    @Test
    void definePropertyNullSetter_throwsTypeError() {
        assertEquals(true, eval(
                "var threw = false;"
                        + " try { Object.defineProperty({}, 'x', {set: null}); }"
                        + " catch (e) { threw = e instanceof TypeError; }"
                        + " threw"));
    }

    // -------------------------------------------------------------------------
    // Parser strict-mode early errors (JsParser.checkStrictEarlyErrors). Each is
    // a SyntaxError at parse phase under strict code AND a no-op under sloppy
    // code — the dual invariant is load-bearing: the checks are strict-gated, so
    // a regression that fires them in sloppy mode would break idiomatic JS.
    // Strictness is lexical — program prologue, function-body prologue, or class
    // body — so we pin a representative spread of each.
    // -------------------------------------------------------------------------

    private static void assertParseError(String src) {
        // A strict early error must abort at parse phase, before any evaluation.
        assertThrows(io.karatelabs.parser.ParserException.class, () -> new Engine().eval(src));
    }

    @Test
    void strict_octalLiteralIsParseError() {
        assertParseError("'use strict'; var n = 0755;");
        assertParseError("'use strict'; var n = 08;");          // NonOctalDecimal
        assertParseError("'use strict'; var n = 09;");
        // sloppy: legacy octal / non-octal-decimal forms still parse (the early
        // error is strict-only; their Annex-B numeric value is a separate concern).
        assertEquals("number", eval("typeof 0755"));
        assertEquals("number", eval("typeof 08"));
        // strict but legitimately non-octal numeric forms still parse.
        assertEquals(255, eval("'use strict'; var n = 0xff; n"));
        assertEquals(0.5, eval("'use strict'; var n = 0.5; n"));
        assertEquals(0, eval("'use strict'; var n = 0; n"));
    }

    @Test
    void strict_assignToEvalOrArgumentsIsParseError() {
        assertParseError("'use strict'; eval = 1;");
        assertParseError("'use strict'; arguments = 1;");
        assertParseError("'use strict'; eval += 1;");
        assertParseError("'use strict'; ++arguments;");
        // sloppy: assigning to eval / arguments is allowed.
        assertEquals(1, eval("eval = 1; eval"));
        // member targets are fine even in strict mode.
        assertEquals("undefined", eval("'use strict'; var o = {}; o.eval = 1; typeof undefinedX"));
    }

    @Test
    void strict_bindEvalOrArgumentsIsParseError() {
        assertParseError("'use strict'; var eval = 1;");
        assertParseError("'use strict'; let arguments = 1;");
        assertParseError("'use strict'; function eval() {}");
        assertParseError("'use strict'; function f(eval) {}");
        assertParseError("'use strict'; function f(arguments) {}");
    }

    @Test
    void strict_duplicateParametersIsParseError() {
        assertParseError("'use strict'; function f(a, a) {}");
        assertParseError("'use strict'; function f(a, b, a) {}");
        assertParseError("'use strict'; var g = function(x, x) {};");
        // sloppy: duplicate simple parameters are permitted (last wins).
        assertEquals(2, eval("function f(a, a) { return a; } f(1, 2)"));
    }

    @Test
    void strict_isLexical_functionBodyAndInheritance() {
        // A directive inside a function body makes that function (and nested
        // functions) strict — the octal in the nested body is a parse error.
        assertParseError("function outer() { 'use strict'; function inner() { return 0755; } }");
        // ...but a sibling sloppy function in the same program is unaffected.
        assertEquals("number", eval(
                "function strictFn() { 'use strict'; return 1; }"
                        + " function sloppyFn() { return 0755; } typeof sloppyFn()"));
    }

    @Test
    void strict_classBodyIsAlwaysStrict() {
        // Class bodies are strict regardless of any enclosing directive (§15.7):
        // a duplicate-parameter method is a parse error even with no directive.
        assertParseError("class C { m(a, a) {} }");
        assertParseError("class C { m() { return 0755; } }");
    }

    @Test
    void strict_parenthesizedDirectiveDoesNotActivate() {
        // ("use strict") is a ParenthesizedExpression, not a directive prologue,
        // so the octal that follows stays legal (parses without a SyntaxError).
        assertEquals("number", eval("(\"use strict\"); typeof 0755"));
    }

    // -------------------------------------------------------------------------
    // Duplicate-BoundNames early errors over binding patterns
    // (JsParser.checkFormalParameters / checkCatchParameter / collectBoundNames).
    // Duplicate bound names are a SyntaxError for arrow params, non-simple
    // parameter lists, and catch params ALWAYS (not strict-gated); simple
    // duplicate params in a sloppy non-arrow function stay legal. BoundNames
    // mirror the binding structure — keys, defaults, and renamed targets must
    // NOT false-positive, the load-bearing guard the sweep is built around.
    // -------------------------------------------------------------------------

    @Test
    void dupParams_arrowIsAlwaysParseError() {
        assertParseError("var f = (a, a) => a;");           // arrow: UniqueFormalParameters
        assertParseError("var f = (a, b, a) => a;");
        // sloppy non-arrow simple list stays legal (last wins).
        assertEquals(2, eval("function f(a, a) { return a; } f(1, 2)"));
    }

    @Test
    void dupParams_nonSimpleListIsAlwaysParseError() {
        assertParseError("function f(a, a = 1) {}");         // has a default -> non-simple
        assertParseError("function f({a}, a) {}");           // has a pattern  -> non-simple
        assertParseError("function f(a, ...a) {}");          // has a rest     -> non-simple
        assertParseError("function f([a, a]) {}");           // dup inside one array pattern
        assertParseError("function f({a, b: a}) {}");        // shorthand a + target a -> dup
    }

    @Test
    void boundNames_mirrorStructure_noFalsePositive() {
        // Key, default, and renamed targets are NOT bound names of the property.
        assertEquals(12, eval("var f = ({a: x = 9, b: y}) => x + y; f({b: 3})"));  // x defaults to 9, y=3
        assertEquals(3, eval("function f({x: a, y: b}) { return a + b; } f({x: 1, y: 2})"));
        // Duplicate property KEY but distinct binding targets is valid (only
        // duplicate bound NAMES are an error).
        assertEquals(2, eval("function f({x: a, x: b}) { return b; } f({x: 2})"));
        // Nested patterns with all-distinct names parse and bind correctly.
        assertEquals(6, eval("var f = ([a, {b}, [c]]) => a + b + c; f([1, {b: 2}, [3]])"));
    }

    @Test
    void dupCatchParam_isAlwaysParseError() {
        assertParseError("try {} catch ([x, x]) {}");
        assertParseError("try {} catch ({a, b: a}) {}");
        // distinct destructured catch names are fine; simple catch never collides.
        assertEquals(3, eval("try { throw [1, 2]; } catch ([x, y]) { x + y; }"));
        assertEquals("ok", eval("try { throw 'ok'; } catch (e) { e; }"));
    }

    @Test
    void evalArguments_boundInsidePattern_strictOnly() {
        assertParseError("'use strict'; function f({eval}) {}");
        assertParseError("'use strict'; function f([arguments]) {}");
        assertParseError("'use strict'; var {eval} = {};");
        assertParseError("'use strict'; try {} catch ({arguments}) {}");
        // sloppy: eval/arguments bound inside a pattern is permitted.
        assertEquals(7, eval("function f({eval}) { return eval; } f({eval: 7})"));
    }

    // -------------------------------------------------------------------------
    // C-style for-loop with a `let` binding: §14.7.4.3 CreatePerIterationEnvironment
    // copies the just-completed iteration's binding values forward. A body-internal
    // update with no increment clause must carry across iterations — otherwise the
    // binding resets to its initial value every iteration and the loop never ends.
    // -------------------------------------------------------------------------

    @Test
    void forLet_inBodyUpdate_carriesForward_noIncrementClause() {
        // Without copy-forward this loops forever (x resets to 0 each iteration).
        assertEquals(10, eval("var count = 0; for (let x = 0; x < 10;) { x++; count++; } count;"));
        // continue does not skip the copy-forward.
        assertEquals(10, eval("var count = 0; for (let x = 0; x < 10;) { x++; count++; continue; } count;"));
        // a shadowing inner block before the continue must not clobber the outer binding.
        assertEquals(10, eval(
                "var count = 0; for (let x = 0; x < 10;) { x++; count++; { let x = 'hi'; continue; } } count;"));
        // nested let-bound loops, inner in-body update.
        assertEquals(20, eval(
                "var count = 0; for (let x = 0; x < 10;) { x++; for (let y = 0; y < 2;) { y++; count++; } } count;"));
    }

    @Test
    void forLet_initializerNamesAreNotCaptured() {
        // The binding is only `i`; the initializer references the outer `const digits`,
        // which the per-iteration capture must NOT attempt to re-declare or reassign.
        assertEquals("012", eval(
                "const digits = [2, 1, 0]; var out = '';"
                        + " for (let i = digits.length - 1; i >= 0; i--) { out += digits[i]; } out;"));
    }

    @Test
    void forLet_perIterationBindingCapturedByClosures() {
        // Each iteration captures a distinct `i` binding (classic loop-closure test).
        assertEquals("0,1,2", eval(
                "var fns = []; for (let i = 0; i < 3; i++) { fns.push(function() { return i; }); }"
                        + " fns.map(function(f) { return f(); }).join(',');"));
    }

    // -------------------------------------------------------------------------
    // C-style for-loop header: each of init / condition / increment may be absent
    // (§14.7.4). An absent condition is always-true — the loop runs until an
    // abrupt completion (break / return / throw) — and an absent init shifts the
    // header's child positions, which must not change how the parts are found.
    // -------------------------------------------------------------------------

    @Test
    void forHeader_absentCondition_loopsUntilAbruptCompletion() {
        // return exits
        assertEquals(3, eval("function f() { for (var i = 0; ; i++) { if (i >= 3) return i; } } f()"));
        // break exits, and the body really runs (side effects observed)
        assertEquals("start,iter,iter,end", eval(
                "var log = 'start,'; for (var i = 0; ; i++) { log += 'iter,'; if (i >= 1) break; } log + 'end'"));
        // throw exits and is catchable
        assertEquals(2, eval(
                "var r; try { for (var i = 0; ; i++) { if (i >= 2) throw i; } } catch (e) { r = e; } r"));
        // fully empty header
        assertEquals(4, eval("var n = 0; for (;;) { n++; if (n >= 4) break; } n"));
        // absent increment with init + no condition
        assertEquals(4, eval("var n = 0; for (var i = 0;;) { n++; if (n >= 4) break; } n"));
        // absent init + condition, increment present
        assertEquals(6, eval("var n = 0; for (;; n++) { if (n >= 6) break; } n"));
    }

    @Test
    void forHeader_absentInit_conditionAndIncrementStillFound() {
        assertEquals("xxx", eval("var s = ''; for (; s.length < 3; ) { s += 'x'; } s"));
        assertEquals(5, eval("var n = 0; for (; n < 5; n++) {} n"));
    }

    @Test
    void forHeader_absentCondition_letBindingIsPerIteration() {
        // The per-iteration let path must also treat the absent condition as true.
        assertEquals(3, eval("function f() { for (let i = 0; ; i++) { if (i >= 3) return i; } } f()"));
        // Per-iteration capture semantics hold without a condition clause.
        assertEquals("0,1,2", eval(
                "var fns = []; for (let i = 0; ; i++) { if (i >= 3) break; fns.push(function() { return i; }); }"
                        + " fns.map(function(f) { return f(); }).join(',');"));
    }

    // -------------------------------------------------------------------------
    // FunctionDeclaration is a StatementListItem, never a Statement — so it may
    // not be the sole body of a loop or (in strict mode) an `if` clause (§13.6,
    // §13.7). Loop bodies are an early error in BOTH modes (no Annex B carve-out);
    // the `if` clause is sloppy-legal (Annex B.3.4) but a strict-mode early error.
    // -------------------------------------------------------------------------

    @Test
    void functionDeclAsLoopBody_isAlwaysParseError() {
        assertParseError("for (;;) function f() {}");
        assertParseError("while (x) function f() {}");
        assertParseError("do function f() {} while (x);");
        assertParseError("for (k in o) function f() {}");
        assertParseError("for (k of o) function f() {}");
        // a braced body is a Block (StatementList) — function declaration is fine there.
        assertEquals(1, eval("for (var i = 0; i < 1; i++) { function f() { return 1; } } f();"));
    }

    @Test
    void functionDeclAsIfBody_isStrictOnlyParseError() {
        assertParseError("'use strict'; if (x) function f() {}");
        assertParseError("'use strict'; if (x) {} else function f() {}");
        // Annex B.3.4: sloppy-mode `if`-clause function declaration is legal and runs.
        assertEquals("function", eval("if (true) function f() {} typeof f;"));
        assertEquals("function", eval("if (false) {} else function f() {} typeof f;"));
        // braced body stays legal even in strict mode.
        assertEquals(7, eval("'use strict'; if (true) { function f() { return 7; } return f(); }"));
    }

    // -------------------------------------------------------------------------
    // A LexicalDeclaration (let/const) and a ClassDeclaration are Declarations,
    // not Statements, so they may not be the sole body of an `if`/`else`/loop
    // clause (§13.6, §14.x). Unlike FunctionDeclaration there is NO Annex B
    // carve-out, so this is an early error in BOTH sloppy and strict code. A
    // braced body (Block) is fine; a `var` declaration hoists and stays legal.
    // -------------------------------------------------------------------------

    @Test
    void lexicalOrClassDeclAsClauseBody_isAlwaysParseError() {
        assertParseError("if (x) let y = 1;");
        assertParseError("if (x) {} else const y = 1;");
        assertParseError("for (;;) let y = 1;");
        assertParseError("while (x) const y = 1;");
        assertParseError("do let y = 1; while (x);");
        assertParseError("for (k in o) let y = 1;");
        assertParseError("for (k of o) class C {}");
        assertParseError("if (x) class C {}");
        // `var` hoists — legal as a clause body; braced lexical bodies are fine.
        assertEquals(1, eval("if (true) var y = 1; y;"));
        assertEquals(2, eval("if (true) { let y = 2; y; }"));
    }

    @Test
    void letAsIdentifierWithLineTerminator_isNotALexicalDeclaration() {
        // `let` is not reserved in sloppy mode: a LineTerminator after it forces ASI,
        // so the clause body is the standalone ExpressionStatement identifier `let`
        // (skipped here, condition false) and what follows is a separate statement —
        // this must parse, not raise the lexical-declaration-as-clause-body error.
        // (The trailing literal confirms parse success without depending on the
        // engine's ASI handling of the skipped body.)
        assertEquals(99, eval("if (false) let\n x = 1; 99"));
        assertEquals(7, eval("while (false) let\n x; 7"));
        // `const` is a reserved word, so it has no such ASI escape — still an error.
        assertParseError("if (x) const\n y = 1;");
    }

    // -------------------------------------------------------------------------
    // Per-scope redeclaration early errors (§14.2.1 Block, §14.12.1 CaseBlock,
    // §16.1.1 Script): LexicallyDeclaredNames must have no duplicates and must
    // not intersect VarDeclaredNames. The sole Annex B.3.3 sloppy relaxation is
    // that a duplicate bound ONLY by FunctionDeclarations is legal (still a
    // strict error). FunctionDeclarations are lexical in a Block/CaseBlock but
    // var-scoped at Script / function-body top level.
    // -------------------------------------------------------------------------

    @Test
    void duplicateLexicalNamesInScope_isParseError() {
        // switch CaseBlock — all clauses share one lexical scope.
        assertParseError("switch (0) { case 1: let f; default: const f = 0 }");
        assertParseError("switch (0) { case 1: let f; default: let f }");
        assertParseError("switch (0) { case 1: class f {} default: const f = 0 }");
        // plain Block and Script top level.
        assertParseError("{ let x; let x; }");
        assertParseError("let x; const x = 1;");
        assertParseError("function g() { let x; let x; }");
        // duplicate BoundNames WITHIN a single lexical declaration's pattern.
        assertParseError("let {a, a} = obj;");
        assertParseError("const [b, b] = arr;");
    }

    @Test
    void lexicalNameClashingWithVar_isParseError() {
        // lexical ∩ var has NO Annex B carve-out — error in both modes.
        assertParseError("switch (0) { case 1: var f; default: let f }");
        assertParseError("switch (0) { case 1: var f; default: function f() {} }");
        assertParseError("switch (0) { case 1: function f() {} default: var f }");
        assertParseError("{ let x; var x; }");
        assertParseError("let x; var x;");
        // a `var` nested in an inner block still hoists into the outer scope.
        assertParseError("{ let x; { var x; } }");
    }

    @Test
    void duplicateFunctionDeclarations_areSloppyLegalStrictError() {
        // Annex B.3.3: duplicate names bound ONLY by FunctionDeclarations are legal
        // in sloppy code (in a Block / CaseBlock) ...
        assertEquals(5, eval("{ function f() {} function f() {} } 5"));
        assertEquals(6, eval("switch (0) { case 1: function f() {} default: function f() {} } 6"));
        // ... but a strict-mode early error.
        assertParseError("'use strict'; { function f() {} function f() {} }");
        // At Script / function-body top level a FunctionDeclaration is var-scoped, so a
        // duplicate is legal even in strict mode (no lexical name involved).
        assertEquals(7, eval("function f() {} function f() {} 7"));
        assertEquals(9, eval("function g() { 'use strict'; function f() {} function f() {} return 9; } g()"));
        // top-level function + var share var scope — legal.
        assertEquals(1, eval("function f() {} var f; 1"));
    }

    // -------------------------------------------------------------------------
    // ASI restricted productions — a LineTerminator after `return` is not
    // whitespace, it ends the statement. Getting this wrong is SILENT: the
    // wrong reading parses, runs, and returns the next expression instead of
    // undefined, which is how a guard clause quietly stops guarding.
    // -------------------------------------------------------------------------

    @Test
    void return_aLineTerminatorEndsTheStatement() {
        // the failure this pins: `return\n f()` must NOT read as `return f()`
        assertEquals(null, eval("(function () {\n  return\n  1 + 1\n})()"));
        assertEquals(2, eval("(function () {\n  return 1 + 1\n})()"));
        // the shape every guard clause is written in — the call below must still run
        assertEquals("guarded", eval("var log = 'none'\n"
                + "function f(x) {\n  if (!x) return\n  log = 'ran'\n}\n"
                + "f(null)\n log === 'none' ? 'guarded' : 'leaked'"));
        assertEquals("ran", eval("var log = 'none'\n"
                + "function f(x) {\n  if (!x) return\n  log = 'ran'\n}\n"
                + "f(1)\n log"));
        // and a return whose expression genuinely continues on the same line is untouched
        assertEquals(3, eval("(function () {\n  return (\n    1 + 2\n  )\n})()"));
    }

    @Test
    void return_everyLineTerminatorCountsAndNothingElseDoes() {
        // ES 11.3 lists four, and the three beyond LF are the ones a line-counter quietly misses
        assertEquals(null, eval("(function () { return\r1 + 1 })()"), "a lone CR is a LineTerminator");
        assertEquals(null, eval("(function () { return\r\n1 + 1 })()"));
        assertEquals(null, eval("(function () { return\u20281 + 1 })()"), "U+2028 LINE SEPARATOR");
        assertEquals(null, eval("(function () { return\u20291 + 1 })()"), "U+2029 PARAGRAPH SEPARATOR");
        // a terminator hidden inside a block comment still terminates the statement
        assertEquals(null, eval("(function () { return /*\n*/ 1 + 1 })()"));
        assertEquals(null, eval("(function () { return /*\r*/ 1 + 1 })()"));
        assertEquals(null, eval("(function () { return /*\u2028*/ 1 + 1 })()"));
        // ...and a vertical tab is NOT one, so this return really does carry its expression
        assertEquals(2, eval("(function () { return\u000B1 + 1 })()"));
    }

    @Test
    void throw_aLineTerminatorAfterItIsAnError() {
        // the spec makes this an EARLY error, not an ASI: there is no such thing as throwing nothing, so
        // `throw` + newline is a mistake to report rather than a statement to silently complete
        assertParseError("try { throw\n'boom' } catch (e) { e }");
        assertParseError("throw\nnew Error('x')");
        // ...and the ordinary form is untouched, including a multi-line expression that genuinely continues
        assertEquals("boom", eval("try { throw 'boom' } catch (e) { e }"));
        assertEquals("boom", eval("try { throw (\n  'boom'\n) } catch (e) { e }"));
    }

    @Test
    void postfix_aLineTerminatorBeforeItMakesItPrefix() {
        // ES 13.4: `a\n++\nb` is `a; ++b`, not `a++; b`
        assertEquals("1,2", eval("var a=1,b=1;\na\n++\nb;\n'' + [a, b]"));
        assertEquals("1,0", eval("var a=1,b=1;\na\n--\nb;\n'' + [a, b]"));
        assertEquals("1,2", eval("var a=1,b=1;\na /*\n*/ ++b;\n'' + [a, b]"));
        assertEquals("1,2", eval("var a=1,b=1;\na ++b;\n'' + [a, b]"));
        assertEquals("2,1", eval("var a=1,b=1;\na++\nb;\n'' + [a, b]"));
        assertEquals("2,1", eval("var a=1,b=1;\na /* c */ ++;\nb;\n'' + [a, b]"));
        assertEquals("1,2", eval("var o={x:1},b=1;\no.x\n++b;\n'' + [o.x, b]"));
    }

    @Test
    void arrow_aLineTerminatorBeforeTheArrowIsAnError() {
        // ES 15.3: ArrowParameters [no LineTerminator here] =>
        assertParseError("var f = x\n=> x");
        assertParseError("var f = ()\n=> {}");
        assertParseError("var f = (a)\n=> a");
        assertParseError("var f = (a) /*\n*/ => a");
        assertParseError("var async; var f = async (a)\n=> a");
        assertParseError("var async; var f = async a\n=> a");
        assertEquals(2, eval("var f = (a) =>\n  a; f(2)"));
    }

    @Test
    void yield_aLineTerminatorAfterItEndsTheExpression() {
        // ES 15.5: `yield [no LineTerminator here] AssignmentExpression` — `yield\n+ 1` is `yield; +1`
        assertEquals(5, eval("function* g(){ var r = yield\n+ 1; return r } var it = g(); it.next(); it.next(5).value"));
        assertParseError("function* g(){ yield\n* [1] }");
        assertEquals(6, eval("function* g(){ var r = (yield) + 1; return r } var it = g(); it.next(); it.next(5).value"));
    }

    // -------------------------------------------------------------------------
    // Assignment evaluation order (§13.15.2): the LHS Reference — base object
    // and computed key — evaluates BEFORE the RHS expression. For compound
    // assignment, GetValue(lref) also precedes the RHS. An abrupt completion at
    // any step skips the remaining steps: nothing evaluates past a throw.
    // -------------------------------------------------------------------------

    @Test
    void assignment_lhsReferenceEvaluatesBeforeRhs() {
        // computed key before RHS
        assertEquals("PE", eval("var order=''; function p(){order+='P';return 'k'}"
                + " function e(){order+='E';return 1} var b={}; b[p()]=e(); order"));
        // member base before RHS
        assertEquals("BE", eval("var order=''; function base(){order+='B';return {}}"
                + " function e(){order+='E';return 1} base().k=e(); order"));
        // nested member: outer reference fully resolves left-to-right first
        assertEquals("PQE", eval("var order=''; var o={x:{}};"
                + " function p(){order+='P';return 'x'} function q(){order+='Q';return 'y'}"
                + " function e(){order+='E';return 1} o[p()][q()]=e(); order"));
    }

    @Test
    void assignment_abruptCompletionStopsLaterOperands() {
        // a throwing key expression must prevent the RHS from running
        assertEquals("P", eval("var order=''; function p(){order+='P';throw new Error('x')}"
                + " function e(){order+='E';return 1} var o={}; try { o[p()]=e() } catch(err){} order"));
        // a throwing base must prevent both the key and the RHS
        assertEquals("B", eval("var order=''; function b(){order+='B';throw new Error('x')}"
                + " function i(){order+='I';return 0} try { b()[i()]=1 } catch(e){} order"));
        // ...including for inc/dec: the key's throw wins over the null-base TypeError
        assertEquals("DUMMY", eval("var base=null; function p(){throw new Error('DUMMY')}"
                + " var r; try { base[p()]-- } catch(e) { r=e.message } r"));
    }

    @Test
    void compoundAssignment_getValuePrecedesRhs() {
        // Get (via getter) → RHS → Set: order is G, E, S
        assertEquals("GES", eval("var order='';"
                + " var o = { get k(){order+='G';return 10}, set k(v){order+='S'} };"
                + " function e(){order+='E';return 1} o.k += e(); order"));
    }

    // -------------------------------------------------------------------------
    // Abrupt-completion forwarding: an error raised by user code inside the
    // iteration / destructuring machinery must surface unmodified — never
    // overwritten by the machinery's own TypeError, and never swallowed.
    // -------------------------------------------------------------------------

    @Test
    void iteration_throwingIteratorMethodErrorIsForwarded() {
        // a @@iterator method that throws: its error wins over "not iterable"
        assertEquals("POISON", eval("var it={}; it[Symbol.iterator]=function(){throw new Error('POISON')};"
                + " var r; try { var arr=[...it] } catch(e) { r=e.message } r"));
        assertEquals("POISON", eval("var it={}; it[Symbol.iterator]=function(){throw new Error('POISON')};"
                + " var r; try { var q; [q]=it } catch(e) { r=e.message } r"));
        // a non-callable @@iterator is still the engine's clean TypeError
        assertEquals(true, eval("var it={}; it[Symbol.iterator]=7;"
                + " var r; try { var arr=[...it] } catch(e) { r=e instanceof TypeError } r"));
    }

    @Test
    void iteration_absentStepValueReadsAsUndefined() {
        // {done:false} with no `value` member is undefined per GetV — a
        // destructuring default fires on it...
        assertEquals(42, eval("var it={ [Symbol.iterator]:function(){return this},"
                + " next:function(){return {done:false}} }; var a; [a=42]=it; a"));
        // ...but an explicit null value does NOT fire the default
        assertEquals("null", eval("var it={ [Symbol.iterator]:function(){return this},"
                + " next:function(){return {done:false, value:null}} }; var a; [a=42]=it; ''+a"));
    }

    @Test
    void iteratorClose_originalErrorWinsOverNonCallableReturn() {
        // IteratorClose during an abrupt completion discards its own failures —
        // here `return` is not callable, but the default-expr's error must win
        assertEquals("MyError", eval("function MyError(){}; function thrower(){ throw new MyError() };"
                + " var it={ [Symbol.iterator]:function(){return this},"
                + " next:function(){return {done:false}}, 'return': 0 };"
                + " var r; try { var a; [a=thrower()]=it }"
                + " catch(e){ r = (e instanceof MyError) ? 'MyError' : ('wrong: '+e) } r"));
    }

    @Test
    void destructuring_poisonedGetterErrorIsForwarded() {
        // an accessor on the source object fires (GetV) and its throw propagates
        String poisoned = "var p=Object.defineProperty({},'x',{get:function(){throw new Error('POI')}});";
        assertEquals("POI", eval(poisoned + " var r; try { var {x}=p } catch(e){ r=e.message } r"));
        assertEquals("POI", eval(poisoned + " var r; var x; try { ({x}=p) } catch(e){ r=e.message } r"));
        // in a for-init, the abrupt completion skips the loop — the test
        // expression (an undefined identifier here) must never evaluate
        assertEquals("POI", eval(poisoned + " var r;"
                + " try { (function(){ for (var {x}=p; notDefined < 1; ) { return; } })() }"
                + " catch(e){ r=e.message } r"));
    }

    @Test
    void superAssignment_nullBaseIsTypeErrorAfterRhs() {
        // a super reference with a null home prototype fails at PutValue —
        // AFTER the RHS has run, so count reaches 1
        assertEquals("TypeError count=1", eval("var count=0;"
                + " class C { static m() { super.x = (count += 1); } }"
                + " Object.setPrototypeOf(C, null);"
                + " var r; try { C.m() } catch(e) {"
                + " r = (e instanceof TypeError ? 'TypeError' : 'wrong: '+e) + ' count=' + count } r"));
        // the normal super write is untouched
        assertEquals(7, eval("class P {} class C extends P {"
                + " static m() { super.x = 7; return this.x; } } C.m()"));
    }

    // -------------------------------------------------------------------------
    // Computed member keys run spec ToPropertyKey (§7.1.19): an object key goes
    // through @@toPrimitive / toString / valueOf, exactly once per reference.
    // ToObject(base) precedes it, and for `o[k] = v` it follows the RHS.
    // -------------------------------------------------------------------------

    @Test
    void computedKey_arrayKeysByItsJoin() {
        assertEquals(1, eval("var o = {'1,2': 1}; o[[1,2]]"));
        assertEquals(2, eval("var o = {}; o[[1,2]] = 2; o['1,2']"));
        assertEquals(true, eval("var o = {'1,2': 1}; [1,2] in o"));
        assertEquals(false, eval("var o = {'1,2': 1}; delete o[[1,2]]; '1,2' in o"));
    }

    @Test
    void computedKey_userToStringRunsOnEveryOperation() {
        String k = "var k = {toString(){ return 'p' }}; var o = {p: 1};";
        assertEquals(1, eval(k + " o[k]"));
        assertEquals(5, eval(k + " o[k] = 5; o.p"));
        assertEquals(11, eval(k + " o[k] += 10; o.p"));
        assertEquals(true, eval(k + " o[k] ||= 9; o.p === 1"));
        assertEquals("1 2 3", eval(k + " var a = o[k]++; var b = ++o[k]; a + ' ' + (b - 1) + ' ' + o.p"));
        assertEquals(false, eval(k + " delete o[k]; 'p' in o"));
        assertEquals(true, eval(k + " k in o"));
        assertEquals(42, eval(k + " o.p = function(){ return this === o ? 42 : 0 }; o[k]()"));
        assertEquals(7, eval("var k = {toString(){ return 'm' }};"
                + " class P { m() { return 7 } } class C extends P { m() { return super[k]() } } new C().m()"));
        assertEquals("v", eval("var k = {toString(){ return 'x' }};"
                + " class P {} class C extends P { m() { super[k] = 'v'; return this.x } } new C().m()"));
        // a boxed symbol keys the symbol store
        assertEquals(3, eval("var s = Symbol('s'); var o = {[s]: 3}; o[Object(s)]"));
    }

    @Test
    void computedKey_throwingToStringPropagatesAndTouchesNothing() {
        String k = "var k = {toString(){ throw 'BOOM' }}; var o = {p: 1}; var r;";
        assertEquals("BOOM", eval(k + " try { o[k] } catch(e) { r = e } r"));
        assertEquals("BOOM 1", eval(k + " try { o[k] = 2 } catch(e) { r = e } r + ' ' + Object.keys(o).length"));
        assertEquals("BOOM 1", eval(k + " try { o[k] += 2 } catch(e) { r = e } r + ' ' + Object.keys(o).length"));
        assertEquals("BOOM 1", eval(k + " try { o[k]++ } catch(e) { r = e } r + ' ' + Object.keys(o).length"));
        assertEquals("BOOM 1", eval(k + " try { --o[k] } catch(e) { r = e } r + ' ' + Object.keys(o).length"));
        assertEquals("BOOM 1", eval(k + " try { delete o[k] } catch(e) { r = e } r + ' ' + Object.keys(o).length"));
        assertEquals("BOOM", eval(k + " try { k in o } catch(e) { r = e } r"));
    }

    @Test
    void computedKey_conversionOrder() {
        // assignment: ToPropertyKey after the RHS
        assertEquals("EK", eval("var order = ''; var k = {toString(){ order += 'K'; return 'p' }};"
                + " var o = {}; o[k] = (order += 'E', 1); order"));
        // compound / update: once, before the RHS
        assertEquals("KE", eval("var order = ''; var k = {toString(){ order += 'K'; return 'p' }};"
                + " var o = {p: 1}; o[k] += (order += 'E', 1); order"));
        assertEquals("K", eval("var order = ''; var k = {toString(){ order += 'K'; return 'p' }};"
                + " var o = {p: 1}; o[k]++; order"));
        // a null base is a TypeError before the key's toString runs
        assertEquals("TypeError", eval("var order = ''; var k = {toString(){ order += 'K'; return 'p' }};"
                + " var o = null; var r; try { o[k] } catch(e) { r = e.name } r + order"));
        assertEquals("TypeError", eval("var order = ''; var k = {toString(){ order += 'K'; return 'p' }};"
                + " var o; var r; try { o[k]++ } catch(e) { r = e.name } r + order"));
        // `in` rejects a non-object target before converting the key
        assertEquals("TypeError", eval("var order = ''; var k = {toString(){ order += 'K'; return 'p' }};"
                + " var r; try { k in 1 } catch(e) { r = e.name } r + order"));
    }

    // -------------------------------------------------------------------------
    // Lexing: IdentifierPart is ID_Continue plus ZWNJ/ZWJ (§12.7). A non-ASCII
    // char that is neither spec whitespace nor identifier material is a
    // SyntaxError — not a phantom identifier. eval-code that fails to parse
    // throws a JS SyntaxError the caller can catch.
    // -------------------------------------------------------------------------

    @Test
    void lexer_formatCharsAreNotIdentifierParts() {
        // U+180E (Mongolian vowel separator, Cf) must not fuse `var foo` into
        // one identifier — and is not whitespace either, so this is a parse error
        assertParseError("var᠎foo;");
        // ZWNJ / ZWJ are the two Cf chars the spec DOES allow inside identifiers
        assertEquals(5, eval("var ab‌cd = 5; ab‌cd"));
        assertEquals(3, eval("var café = 3; café"));
    }

    @Test
    void eval_parseFailureIsACatchableJsSyntaxError() {
        assertEquals(true, eval("var r; try { eval('var\\u180Efoo;') } catch (e) { r = e instanceof SyntaxError } r"));
        assertEquals(true, eval("var r; try { eval('1 +') } catch (e) { r = e instanceof SyntaxError } r"));
    }

    // -------------------------------------------------------------------------
    // Numeric operators perform spec ToNumeric on ObjectLike operands: the
    // @@toPrimitive / valueOf / toString protocol runs with the live context,
    // its result is used, and its abrupt completion propagates unmodified.
    // -------------------------------------------------------------------------

    @Test
    void numericOperators_dispatchToPrimitiveOnObjects() {
        assertEquals(42, eval("({valueOf:function(){return 6}}) * 7"));
        assertEquals(6, eval("10 - ({valueOf:function(){return 4}})"));
        assertEquals(2, eval("({valueOf:function(){return 6}}) & 3"));
        assertEquals(-9, eval("-({valueOf:function(){return 9}})"));
        assertEquals(-3, eval("~({valueOf:function(){return 2}})"));
        assertEquals(6, eval("[3] * 2"));
    }

    @Test
    void numericOperators_forwardAbruptToPrimitive() {
        // the poisoned @@toPrimitive's error wins over the operator's own
        // TypeError (here: BigInt has no unsigned right shift)
        assertEquals("MyError", eval("function MyError(){}; var r;"
                + " try { ({[Symbol.toPrimitive]: function(){throw new MyError()}}) >>> 0n }"
                + " catch(e) { r = (e instanceof MyError) ? 'MyError' : ('wrong: '+e) } r"));
        // a poisoned valueOf in a compound assignment likewise
        assertEquals("MyError", eval("function MyError(){}; var x = 5; var r;"
                + " try { x *= ({valueOf:function(){throw new MyError()}}) }"
                + " catch(e){ r = (e instanceof MyError) ? 'MyError' : ('wrong: '+e) } r"));
        // BigInt >>> stays a TypeError even for pure BigInt operands
        assertEquals(true, eval("var r; try { 2n >>> 0n } catch(e) { r = e instanceof TypeError } r"));
    }

    // -------------------------------------------------------------------------
    // IsLooselyEqual (§7.2.14) and IsLessThan (§7.2.13): an ObjectLike operand
    // of == / != / < / > / <= / >= runs the same ToPrimitive protocol the
    // arithmetic operators use, and two string primitives compare as strings.
    // -------------------------------------------------------------------------

    @Test
    void looseEquality_coercesObjectsToPrimitives() {
        assertEquals(true, eval("[1] == 1"));
        assertEquals(true, eval("[] == false"));
        assertEquals(true, eval("[] == ''"));
        assertEquals(true, eval("'' == false"));
        assertEquals(true, eval("[1,2] == '1,2'"));
        assertEquals(true, eval("({}) == '[object Object]'"));
        assertEquals(true, eval("({toString:function(){return 'b'}}) == 'b'"));
        assertEquals(true, eval("({valueOf:function(){return 3}}) == 3"));
        assertEquals(true, eval("[1] != 2"));
        // both operands objects: reference identity, no coercion
        assertEquals(false, eval("({}) == ({})"));
        assertEquals(false, eval("new Number(1) == new Number(1)"));
        assertEquals(true, eval("var o = {}; o == o"));
        // null / undefined are loosely equal only to each other
        assertEquals(false, eval("[] == null"));
        assertEquals(false, eval("({}) == undefined"));
        assertEquals(true, eval("null == undefined"));
        assertEquals(false, eval("null == 0"));
        assertEquals(true, eval("+0 == -0"));
        // StringToBigInt: whitespace-only is 0n, malformed is undefined
        assertEquals(true, eval("0n == ''"));
        assertEquals(true, eval("16n == '0x10'"));
        assertEquals(false, eval("0n == 'x'"));
    }

    @Test
    void relational_coercesObjectsToPrimitives() {
        assertEquals(true, eval("({valueOf:function(){return 3}}) > 1"));
        assertEquals(false, eval("({valueOf:function(){return 3}}) < 1"));
        assertEquals(true, eval("[2] > 1"));
        assertEquals(true, eval("[2] >= 2"));
        assertEquals(true, eval("1 < [2]"));
        assertEquals(true, eval("1 <= [1]"));
        assertEquals(true, eval("new Date(1) < new Date(2)"));
        assertEquals(false, eval("new Date(2) < new Date(1)"));
        assertEquals(true, eval("new Number(3) > 2"));
        assertEquals(true, eval("new String('a') < 'b'"));
        assertEquals(true, eval("'' < 1n"));
        assertEquals(true, eval("2n > true"));
        assertEquals(false, eval("1n < 'x'"));
    }

    @Test
    void relational_twoStringPrimitivesCompareAsStrings() {
        assertEquals(true, eval("'a' < 'b'"));
        assertEquals(false, eval("'b' < 'a'"));
        assertEquals(true, eval("'abc' < 'abd'"));
        assertEquals(true, eval("'a' <= 'a'"));
        assertEquals(true, eval("'Z' < 'a'")); // UTF-16 code-unit order
        assertEquals(true, eval("'10' < '9'"));
        assertEquals(false, eval("'10' < 9")); // one number operand → numeric
        assertEquals(true, eval("['a'] < 'b'"));
    }

    @Test
    void relational_coercesInSourceOrderAndForwardsAbrupt() {
        String probes = "var log = [];"
                + " var a = {valueOf:function(){log.push('a'); return 1}},"
                + " b = {valueOf:function(){log.push('b'); return 2}};";
        // the LeftFirst flag keeps the coercion order left-to-right for every
        // operator, including the ones the spec defines by swapping operands
        assertEquals("a,b", eval(probes + " a < b; log.join(',')"));
        assertEquals("a,b", eval(probes + " a > b; log.join(',')"));
        assertEquals("a,b", eval(probes + " a <= b; log.join(',')"));
        assertEquals("a,b", eval(probes + " a >= b; log.join(',')"));
        // a poisoned valueOf wins over the operator's own result, and the
        // other operand is not coerced afterwards
        assertEquals("MyError", eval("function MyError(){}; var r;"
                + " try { ({valueOf:function(){throw new MyError()}}) > 1 }"
                + " catch(e) { r = (e instanceof MyError) ? 'MyError' : ('wrong: '+e) } r"));
        assertEquals("MyError", eval("function MyError(){}; var r;"
                + " try { ({valueOf:function(){throw new MyError()}}) == 1 }"
                + " catch(e) { r = (e instanceof MyError) ? 'MyError' : ('wrong: '+e) } r"));
        assertEquals("", eval("var log = [];"
                + " var a = {valueOf:function(){throw new Error('poison')}},"
                + " b = {valueOf:function(){log.push('b'); return 1}};"
                + " try { a > b } catch(e) {} log.join(',')"));
        // neither branch runs on the abrupt completion
        assertEquals("none", eval("var r = 'none';"
                + " try { if (({valueOf:function(){throw new Error('poison')}}) < 1)"
                + " { r = 'then' } else { r = 'else' } } catch(e) {} r"));
    }

    @Test
    void comparison_nanIsNeverEqualAndNeverOrdered() {
        assertEquals(false, eval("NaN == NaN"));
        assertEquals(false, eval("NaN === NaN"));
        assertEquals(true, eval("NaN != NaN"));
        assertEquals(true, eval("NaN !== NaN"));
        assertEquals(false, eval("NaN < 1"));
        assertEquals(false, eval("NaN >= 1"));
        assertEquals(false, eval("NaN <= NaN"));
        assertEquals(false, eval("({valueOf:function(){return NaN}}) < 1"));
        assertEquals(false, eval("'x' < 1"));
    }

    // -------------------------------------------------------------------------
    // The JsArray iteration fast path defers to a tampered @@iterator: deleting
    // Array.prototype[Symbol.iterator] makes arrays non-iterable (TypeError),
    // and a replacement — on the prototype or as an own property — is invoked.
    // -------------------------------------------------------------------------

    @Test
    void arrayIteration_honorsTamperedIterator() {
        assertEquals(true, eval("delete Array.prototype[Symbol.iterator];"
                + " var r; try { var [x] = [] } catch(e) { r = e instanceof TypeError } r"));
        assertEquals("10,20,", eval("Array.prototype[Symbol.iterator] = function(){"
                + " var i=0, self=this; return { next: function(){"
                + " return i < self.length ? {value: self[i++]*10, done:false} : {done:true} } } };"
                + " var s=''; for (var x of [1,2]) s+=x+','; s"));
        assertEquals("none", eval("var arr=[1,2];"
                + " arr[Symbol.iterator] = function(){ return { next: function(){ return {done:true} } } };"
                + " var s='none'; for (var x of arr) s = 'iterated'; s"));
        // the untampered fast path is untouched
        assertEquals("123", eval("var s=''; for (var x of [1,2,3]) s += x; s"));
    }

    // -------------------------------------------------------------------------
    // Dense-append fast path (Array.prototype.push) — every condition that
    // must degrade to the generic spec Set pipeline. Guards the clean-array
    // invariant: exact JsArray, no own descriptors, standard prototype, no
    // numeric proto pollution, writable length, extensible receiver.
    // -------------------------------------------------------------------------

    @Test
    void push_degradesToSpecPathOnEveryDirtyCondition() {
        // Each dirty condition must produce the same result the generic spec
        // Set pipeline produces — the fast path may never change an outcome,
        // only skip work on provably clean arrays. Two of the expectations
        // below pin pre-existing engine deviations (not fast-path behavior):
        // the own-numeric-accessor setter is not fired by the generic path
        // either (integer-index accessor dispatch — deferred TODO), and a
        // non-writable length does not block the append (strict length
        // enforcement — deferred TODO). If either gap is fixed, update here.
        assertEquals("unset|2|2", eval("var seen = 'unset'; var a = [];"
                + " Object.defineProperty(a, '0', { set: function(v) { seen = v } });"
                + " var ret = a.push(42); [seen, a.length, ret].join('|')"));
        // poisoned Array.prototype[index]: setter fires for a plain array push
        assertEquals(7, eval("var seen; Object.defineProperty(Array.prototype, '0', {"
                + " set: function(v) { seen = v }, configurable: true });"
                + " [].push(7); delete Array.prototype[0]; seen"));
        // frozen array: push must not append
        assertEquals(0, eval("var a = []; Object.freeze(a);"
                + " try { a.push(1) } catch (e) {} a.length"));
        // sealed array: push must not append
        assertEquals(0, eval("var a = []; Object.seal(a);"
                + " try { a.push(1) } catch (e) {} a.length"));
        // non-extensible array: push must not append
        assertEquals(0, eval("var a = []; Object.preventExtensions(a);"
                + " try { a.push(1) } catch (e) {} a.length"));
        // non-writable length: generic path currently appends anyway (see note above)
        assertEquals(1, eval("var a = []; Object.defineProperty(a, 'length', { writable: false });"
                + " try { a.push(1) } catch (e) {} a.length"));
        // the clean path still appends and returns the new length
        assertEquals(3, eval("var a = [1]; a.push(2, 3)"));
        assertEquals("1,2,3", eval("var a = [1]; a.push(2, 3); a.join(',')"));
    }

    // -------------------------------------------------------------------------
    // CopyDataProperties (§7.3.26) — one seam behind Object.assign, object
    // spread and destructuring rest. Getters fire at copy time and the result
    // lands as a data property; non-enumerable own properties never copy.
    // -------------------------------------------------------------------------

    @Test
    void copyDataProperties_getterInvokedAtCopyTime() {
        assertEquals(2, eval("var o = {a: 1, get b() { return this.a + 1 }}; ({...o}).b"));
        assertEquals(2, eval("var o = {a: 1, get b() { return this.a + 1 }}; var {a, ...r} = o; r.b"));
        assertEquals(2, eval("var o = {a: 1, get b() { return this.a + 1 }}; Object.assign({}, o).b"));
        // the copy is a data property, not a shared accessor
        assertEquals(2, eval("var o = {a: 1, get b() { return this.a + 1 }};"
                + " var c = {...o}; o.a = 100; c.b"));
        // a throwing getter ends the copy — later properties are not copied
        assertEquals("boom", eval("var o = {get a() { throw new Error('boom') }, b: 2};"
                + " try { ({...o}) } catch (e) { e.message }"));
    }

    @Test
    void copyDataProperties_skipsNonEnumerable() {
        assertEquals(false, eval("var o = {a: 1};"
                + " Object.defineProperty(o, 'h', {value: 4, enumerable: false}); 'h' in {...o}"));
        assertEquals("b", eval("var o = {a: 1, b: 2};"
                + " Object.defineProperty(o, 'h', {value: 4, enumerable: false});"
                + " var {a, ...r} = o; Object.keys(r).join(',')"));
    }

    @Test
    void copyDataProperties_restExcludesBoundKeys() {
        assertEquals("c", eval("var {a, b, ...r} = {a: 1, b: 2, c: 3}; Object.keys(r).join(',')"));
        assertEquals("0,1", eval("var {length, ...r} = 'ab'; Object.keys(r).join(',')"));
    }

    @Test
    void objectSpread_sourceShapes() {
        assertEquals("{}", eval("JSON.stringify({...null})"));
        assertEquals("{}", eval("JSON.stringify({...undefined})"));
        assertEquals("{}", eval("JSON.stringify({...5})"));
        assertEquals("{\"0\":\"a\",\"1\":\"b\"}", eval("JSON.stringify({...'ab'})"));
        assertEquals("{\"0\":1,\"2\":3}", eval("JSON.stringify({...[1,,3]})")); // holes are not own keys
        // sources evaluate left to right, later wins
        assertEquals("{\"a\":1,\"b\":2,\"c\":2}", eval("JSON.stringify({...{a:1,b:1}, ...{b:2,c:2}})"));
        assertEquals("{\"a\":9}", eval("JSON.stringify({get a() { return 1 }, ...{a: 9}})"));
    }

    // -------------------------------------------------------------------------
    // B.3.1 __proto__ Property Names in Object Initializers — the plain
    // `__proto__: value` form sets [[Prototype]]; every other spelling stays
    // an ordinary own property.
    // -------------------------------------------------------------------------

    @Test
    void protoLiteral_setsPrototype() {
        assertNull(eval("Object.getPrototypeOf({__proto__: null})"));
        assertEquals("undefined", eval("typeof ({__proto__: null}).hasOwnProperty"));
        assertEquals("hi", eval("var p = {greet() { return 'hi' }}; ({__proto__: p}).greet()"));
        assertEquals("hi", eval("var p = {greet() { return 'hi' }}; ({\"__proto__\": p}).greet()"));
        assertEquals("[]", eval("var p = {x: 1}; JSON.stringify(Object.keys({__proto__: p}))"));
        assertEquals(1, eval("var p = {x: 1}; ({__proto__: p, a: 1}).x"));
    }

    @Test
    void protoLiteral_nonObjectValueIgnoredButStillEvaluated() {
        // no own property is created either way, and the prototype is unchanged
        assertEquals("[]", eval("JSON.stringify(Object.keys({__proto__: 5}))"));
        assertEquals(true, eval("Object.getPrototypeOf({__proto__: 5}) === Object.prototype"));
        assertEquals(true, eval("Object.getPrototypeOf({__proto__: undefined}) === Object.prototype"));
        assertEquals(1, eval("var n = 0; ({__proto__: (n++, 5)}); n"));
    }

    @Test
    void protoLiteral_onlyThePlainColonFormTriggers() {
        assertEquals("[\"__proto__\"]", eval("var __proto__ = 1;"
                + " JSON.stringify(Object.keys({__proto__}))"));
        assertEquals("[\"__proto__\"]", eval("var p = {x: 1};"
                + " JSON.stringify(Object.keys({['__proto__']: p}))"));
        assertEquals("[\"__proto__\"]", eval("JSON.stringify(Object.keys({__proto__() {}}))"));
        // spread of a literal that already consumed its __proto__ carries nothing over
        assertEquals("[]", eval("var p = {x: 1}; JSON.stringify(Object.keys({...{__proto__: p}}))"));
        // JSON.parse has no B.3.1 rule
        assertEquals("{\"__proto__\":1}", eval("JSON.stringify(JSON.parse('{\"__proto__\":1}'))"));
    }

    @Test
    void return_theCheckIsOnTheSourceNotOnLineNumbers() {
        // A guard clause whose body sits 65536 lines below its `return`: were the check a 16-bit line
        // comparison, the two would compare EQUAL and the body be swallowed as the return's argument —
        // silently, and in the direction that runs code the guard exists to skip.
        StringBuilder sb = new StringBuilder(400_000);
        sb.append("var log = 'none'\nfunction f(x) {\n  if (!x) return\n");
        sb.append("//\n".repeat(65535));
        sb.append("  log = 'ran'\n}\nf(null)\nlog");
        assertEquals("none", eval(sb.toString()));
    }

    @Test
    void typeof_onlyAnUnresolvableReferenceReadsAsUndefined() {
        assertEquals("undefined", eval("typeof undeclaredVar"));
        assertEquals("undefined", eval("typeof (undeclaredVar)"));
        assertEquals("undefined", eval("typeof ({}).missing"));
        assertEquals("undefined", eval("(() => typeof arguments)()"));
        assertEquals("object", eval("function f() { return typeof arguments } f()"));
        // every other operand evaluates normally, and its abrupt completion propagates
        assertEquals("TypeError", eval("try { typeof null.x; 'no throw' } catch (e) { e.name }"));
        assertEquals("TypeError", eval("try { typeof undefined.x; 'no throw' } catch (e) { e.name }"));
        assertEquals("TypeError", eval("var a = {}; try { typeof a.b.c; 'no throw' } catch (e) { e.name }"));
        assertEquals(1, eval("try { typeof (() => { throw 1 })(); 'no throw' } catch (e) { e }"));
        assertEquals("ReferenceError", eval("try { typeof (0, undeclaredVar); 'no throw' } catch (e) { e.name }"));
        EngineException ex = assertThrows(EngineException.class, () -> eval("typeof null.x"));
        assertEquals("TypeError", ex.getJsErrorName());
    }

    // ------------------------------------------------------------------ index arguments

    @Test
    void indexArgument_explicitUndefinedIsTheDefault() {
        assertEquals("2,3", eval("[1, 2, 3].slice(1, undefined).join()"));
        assertEquals("1,0,0", eval("[1, 2, 3].fill(0, 1, undefined).join()"));
        assertEquals("2,3,3", eval("[1, 2, 3].copyWithin(0, 1, undefined).join()"));
        assertEquals("bc", eval("'abc'.slice(1, undefined)"));
        assertEquals(1, eval("[1, 2].at()"));
    }

    @Test
    void indexArgument_objectConvertsThroughValueOf() {
        String one = "({ valueOf() { return 1 } })";
        assertEquals("bc", eval("'abc'.slice" + one));
        assertEquals("b", eval("'abc'.charAt" + one));
        assertEquals("abc", eval("'abc'.repeat" + one));
        assertEquals("2,3", eval("[1, 2, 3].slice" + one + ".join()"));
        assertEquals(2, eval("[1, 2, 3].at" + one));
    }

    @Test
    void indexArgument_thatThrowsLeavesTheReceiverAlone() {
        for (String call : new String[]{"fill(0, bad)", "splice(bad, 1)", "splice(0, bad)", "copyWithin(0, bad)"}) {
            assertEquals("boom 1,2,3", eval("var bad = { valueOf() { throw new Error('boom') } }, a = [1, 2, 3], r; "
                    + "try { a." + call + " } catch (e) { r = e.message } r + ' ' + a.join()"), call);
        }
        assertEquals("boom", eval("try { 'abc'.slice({ valueOf() { throw new Error('boom') } }) } catch (e) { e.message }"));
    }

    @Test
    void arrayIncludes_honoursFromIndex() {
        assertEquals("false,true,true", eval("[[1, 2].includes(1, 1), [1, 2].includes(2, -1), [1, 2].includes(1, -5)].join()"));
    }

    // ------------------------------------------------------------------ destructuring, names, literals

    @Test
    void objectPattern_readsAPrimitiveOrAnArrayLikeAnyPropertyRead() {
        assertEquals("3a", eval("const { length, 0: first } = 'abc'; length + first"));
        assertEquals("function", eval("const { toFixed } = 5; typeof toFixed"));
        assertEquals("4", eval("(({ length }) => '' + length)('abcd')"));
        assertEquals("null", eval("const { 0: x = 5 } = [null]; '' + x"));
        assertEquals("5", eval("const { 1: x = 5 } = [null]; '' + x"));
    }

    @Test
    void functionName_comesOnlyFromABindingWhoseExpressionIsTheFunction() {
        assertEquals("a", eval("var a = () => 1; a.name"));
        assertEquals("a", eval("var a = (function() { }); a.name"));
        assertEquals("a", eval("var a; a = () => 1; a.name"));
        assertEquals("a", eval("var a; a ??= () => 1; a.name"));
        assertEquals("a", eval("a = () => 1; a.name"));
        assertEquals("a", eval("var { a = () => 1 } = {}; a.name"));
        assertEquals("a", eval("var [a = class { }] = []; a.name"));
        assertEquals("m", eval("({ m() { } }).m.name"));
        for (String script : new String[]{"var a = (0, () => 1)", "var fns = [() => 1]; var a = fns[0]",
                "var fns = [() => 1]; let a; a = fns[0]", "var [a] = [() => 1]", "const a = (() => () => 1)()"}) {
            assertEquals("", eval(script + "; a.name"), script);
            assertEquals("", eval("(function() { " + script + "; return a.name })()"), script);
        }
        assertEquals("bound t", eval("Object.defineProperty(function() { }, 'name', { value: 't' }).bind().name"));
    }

    @Test
    void objectLiteralMethod_resolvesSuper() {
        assertEquals("p1c", eval("var p = { hi() { return 'p' + this.n } }; "
                + "({ __proto__: p, n: 1, hi() { return super.hi() + 'c' } }).hi()"));
        assertEquals(5, eval("var p = { get z() { return this.n } }, c = { n: 4, get z() { return super.z + 1 } }; "
                + "Object.setPrototypeOf(c, p); c.z"));
        assertEquals("P", eval("[...({ __proto__: { m() { return 'P' } }, *g() { yield super.m() } }).g()][0]"));
    }

    @Test
    void taggedTemplate_undefinedTagIsATypeError() {
        assertEquals("TypeError", eval("var o = {}; try { o.tag`x` } catch (e) { e.name }"));
    }

    @Test
    void caseSelector_takesACommaExpression() {
        assertEquals("y", eval("var r; switch (2) { case 1, 2: r = 'y'; break; default: r = 'n' } r"));
    }

    @Test
    void booleanWrapper_convertsToItsValue() {
        assertEquals("true false true", eval("String(new Boolean(true)) + ` ${new Boolean(false)} ` + [new Boolean(true)].join()"));
    }

    @Test
    void emptyStatements_completeWithUndefined() {
        for (String script : new String[]{"", "{ }", "if (false) { }", "for (; false;) { }", "while (false) { }",
                "do { } while (false)", "switch (1) { }"}) {
            assertEquals(true, eval("eval('" + script + "') === undefined"), script);
        }
    }

    @Test
    void promise_tryAndWithResolvers() {
        assertEquals("3 boom late", eval("""
                (async () => {
                    const sum = await Promise.try((a, b) => a + b, 1, 2);
                    let caught; try { await Promise.try(() => { throw new Error('boom') }) } catch (e) { caught = e.message }
                    const { promise, resolve, reject } = Promise.withResolvers();
                    setTimeout(() => { resolve('late'); reject('ignored') }, 1);
                    return sum + ' ' + caught + ' ' + await promise;
                })()"""));
    }

    @Test
    void indexArgument_conversionMayShrinkTheArray() {
        String shrink = "({ valueOf() { a.length = 0; return 0 } })";
        assertEquals("2 false", eval("var a = [1, 2]; var r = a.slice" + shrink + "; r.length + ' ' + r.hasOwnProperty(0)"));
        assertEquals("undefined", eval("var a = [1, 2]; typeof a.at" + shrink));
        assertEquals(2, eval("var a = [1, 2]; a.with({ valueOf() { a.length = 0; return 0 } }, 5).length"));
    }

    @Test
    void arraySearch_readsNothingBeforeFromIndexAndLengthOnce() {
        String poisoned = "var a = [0, 2]; Object.defineProperty(a, '0', { get() { throw new Error('read') } }); ";
        assertEquals(true, eval(poisoned + "a.includes(2, 1)"));
        assertEquals(1, eval(poisoned + "a.indexOf(2, 1)"));
        assertEquals(1, eval("var n = 0; [].includes.call({ get length() { n++; return 1 }, 0: 2 }, 2, 0); n"));
    }

    @Test
    void stringPad_convertsTheFillerLastAndOnlyWhenPadding() {
        assertEquals(1, eval("try { 'x'.padStart({ valueOf() { throw 1 } }, { toString() { throw 2 } }) } catch (e) { e }"));
        assertEquals("xyz", eval("'xyz'.padEnd(1, { toString() { throw 2 } })"));
    }

    @Test
    void objectPattern_keepsANullElementOfAHostList() {
        Engine engine = new Engine();
        engine.put("xs", java.util.Arrays.asList(null, 7));
        assertEquals("null 7 5 2", engine.eval("const { 0: a = 5, 1: b = 5, 2: c = 5, length } = xs; a + ' ' + b + ' ' + c + ' ' + length"));
    }

    @Test
    void promiseTry_rejectsForAnythingNotCallable() {
        assertEquals("TypeError", eval("(async () => { try { await Promise.try(Symbol()) } catch (e) { return e.name } })()"));
    }

    @Test
    void bind_readsTheTargetsNameThroughItsGetter() {
        assertEquals("bound G", eval("Object.defineProperty(function() { }, 'name', { get() { return 'G' } }).bind().name"));
        assertEquals(7, eval("try { Object.defineProperty(function() { }, 'name', { get() { throw 7 } }).bind() } catch (e) { e }"));
    }

    @Test
    void iterator_nextIsReadOnce() {
        assertEquals(1, eval("var reads = 0; var [a, b] = { [Symbol.iterator]() { return { "
                + "get next() { reads++; return () => ({ value: 1, done: false }) } } } }; reads"));
    }

    @Test
    void arrayAt_boundsByTheLengthBeforeConversionAndReadsAfterIt() {
        assertEquals("undefined", eval("var a = [1]; typeof a.at({ valueOf() { a.push(2); return 1 } })"));
        assertEquals("i", eval("var a = [1, 2], t = ''; Object.defineProperty(a, '1', { configurable: true, get() { t += 'g'; return 2 } }); "
                + "a.at({ valueOf() { t += 'i'; a.length = 0; return 1 } }); t"));
        assertEquals(true, eval("[1, null].at(1) === null"));
        assertEquals(7, eval("var a = [1], at = a.at; Object.setPrototypeOf(a, { 0: 7 }); at.call(a, { valueOf() { a.length = 0; return 0 } })"));
    }

}
