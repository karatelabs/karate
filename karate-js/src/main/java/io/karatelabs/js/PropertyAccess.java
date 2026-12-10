/*
 * The MIT License
 *
 * Copyright 2024 Karate Labs Inc.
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

import io.karatelabs.common.Xml;
import io.karatelabs.parser.Node;
import io.karatelabs.parser.NodeType;
import io.karatelabs.parser.TokenType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.temporal.Temporal;
import java.util.List;
import java.util.Map;

/**
 * Static utility methods for property access operations.
 * Avoids object allocation by using static methods instead of instance-based approach.
 */
@SuppressWarnings("unchecked")
class PropertyAccess {

    static final Logger logger = LoggerFactory.getLogger(PropertyAccess.class);

    /**
     * An empty object used only to reach {@code Object.prototype} when a raw Map has no such
     * key. Shared because it holds no state of its own — {@code getMember} reads the prototype
     * chain and never mutates the receiver — and it is never handed to script code.
     */
    private static final JsObject PROTOTYPE_PROBE = new JsObject();

    private PropertyAccess() {} // Prevent instantiation

    /**
     * Sentinel returned when an optional-chaining step short-circuits. Propagates
     * up through chain steps (REF_DOT_EXPR, REF_BRACKET_EXPR, FN_CALL_EXPR,
     * FN_TAGGED_TEMPLATE_EXPR) and is converted to UNDEFINED at the chain root
     * in {@link Interpreter#eval(Node, CoreContext)}.
     * <p>
     * Distinct from {@link Terms#UNDEFINED} so a real undefined value produced by
     * a non-{@code ?.} step (e.g. accessing a missing property in the middle of
     * the chain) is not mistakenly treated as a short-circuit signal.
     */
    static final Object SHORT_CIRCUITED = new Object() {
        @Override public String toString() { return "<<short-circuited>>"; }
    };

    /**
     * True if {@code node} is the outermost chain step in its optional chain —
     * i.e., its parent is not a chain step that has {@code node} as its first
     * child. The chain root is where {@link #SHORT_CIRCUITED} is converted back
     * to {@link Terms#UNDEFINED}.
     */
    static boolean isChainRoot(Node node) {
        Node parent = node.getParent();
        if (parent == null) return true;
        if (parent.type == NodeType.REF_DOT_EXPR
                || parent.type == NodeType.REF_BRACKET_EXPR
                || parent.type == NodeType.FN_CALL_EXPR
                || parent.type == NodeType.FN_TAGGED_TEMPLATE_EXPR) {
            return parent.size() == 0 || parent.getFirst() != node;
        }
        return true;
    }

    /**
     * Decoded property-access site. {@code target} is the object being read or
     * written; {@code key} is a String for dot access ({@code .name}) or an
     * arbitrary value for bracket access ({@code [expr]}). {@code isIndex} lets
     * the consumer pick byIndex vs byName in one branch instead of repeating
     * the AST-shape dispatch in every operation.
     */
    private static final class AccessSite {
        final Object target;
        final Object key;
        final boolean isIndex;
        /** Non-null for {@code obj.#x}: the write goes to the object's private
         *  state, never to {@code props}, so {@code key} is unused. */
        final PrivateName privateName;
        /** Non-null only for a {@code super.x} / {@code super[x]} reference:
         *  the lookup walks {@code target} (the parent prototype) but every
         *  accessor invocation and data write uses this value — the method's
         *  {@code this} — as receiver (§13.3.7.3 MakeSuperPropertyReference). */
        final Object receiver;

        AccessSite(Object target, Object key, boolean isIndex) {
            this(target, key, isIndex, null, null);
        }

        AccessSite(Object target, Object key, boolean isIndex, PrivateName privateName) {
            this(target, key, isIndex, privateName, null);
        }

        AccessSite(Object target, Object key, boolean isIndex, PrivateName privateName, Object receiver) {
            this.target = target;
            this.key = key;
            this.isIndex = isIndex;
            this.privateName = privateName;
            this.receiver = receiver;
        }
    }

    /**
     * Returned instead of a real site when an optional-chaining step in the
     * target short-circuited. Kept distinct from the {@code null} (abrupt
     * completion) return so the two outcomes stay separable: an abrupt
     * completion leaves the pending throw to propagate, while a short circuit
     * makes the whole reference {@code undefined} — there is no reference, so
     * {@code delete} on it succeeds.
     */
    private static final AccessSite SHORT_CIRCUIT_SITE = new AccessSite(null, null, false);

    /**
     * Resolves a REF_DOT_EXPR / REF_BRACKET_EXPR for write operations
     * (set / compound / inc-dec / delete). Used by everything except the read
     * paths — the read paths additionally handle bridge fallback on eval
     * exceptions and ?.-aware short-circuit, both of which are unique to read.
     * <p>
     * Returns {@link #SHORT_CIRCUIT_SITE} when the chain short-circuited
     * (target evaluated to {@link #SHORT_CIRCUITED}), null on an abrupt
     * completion. Assignment / compound / inc-dec on an optional chain is a
     * parse-time early error (see
     * {@code JsParser.validateOptionalChainEarlyErrors}), so the short-circuit
     * reaches only {@code delete} and the destructuring-pattern leaves.
     * <p>
     * Throws TypeError for the {@code ?.()} call-only AST shape, which cannot
     * be a write target.
     */
    private static AccessSite resolveWriteSite(Node node, CoreContext context) {
        // The isStopped checks after each eval keep an abrupt completion (a
        // cooperative `throw` in the target or computed-key expression) from
        // reaching the by-index / by-name workers, whose own TypeErrors would
        // otherwise overwrite the pending error. A null site is a no-op at
        // every caller, so the abrupt completion propagates unmodified.
        // A super base's writes keep the method's `this` as receiver — the
        // eval of SUPER_EXPR below yields the parent prototype, so without
        // this the accessor/data write would land on the shared prototype.
        Object superReceiver = node.getFirst().type == NodeType.SUPER_EXPR
                ? context.thisObject : null;
        if (node.type == NodeType.REF_DOT_EXPR) {
            Node second = node.get(1);
            if (second.isToken()) {
                Node key = node.get(2);
                Object target = Interpreter.eval(node.getFirst(), context);
                if (target == SHORT_CIRCUITED) return SHORT_CIRCUIT_SITE;
                if (context.isStopped()) return null;
                if (key.token.type == TokenType.PRIVATE_NAME) {
                    return new AccessSite(target, null, false,
                            PrivateAccess.resolve(key.getText(), context));
                }
                return new AccessSite(target, key.getText(), false, null, superReceiver);
            }
            if (second.type == NodeType.REF_BRACKET_EXPR) {
                Object target = Interpreter.eval(node.getFirst(), context);
                if (target == SHORT_CIRCUITED) return SHORT_CIRCUIT_SITE;
                if (context.isStopped()) return null;
                Object index = Interpreter.eval(second.get(2), context);
                if (context.isStopped()) return null;
                return new AccessSite(target, index, true, null, superReceiver);
            }
            throw JsErrorException.typeError("cannot write to optional call expression");
        }
        // REF_BRACKET_EXPR
        Object target = Interpreter.eval(node.getFirst(), context);
        if (target == SHORT_CIRCUITED) return SHORT_CIRCUIT_SITE;
        if (context.isStopped()) return null;
        Object index = Interpreter.eval(node.get(2), context);
        if (context.isStopped()) return null;
        return new AccessSite(target, index, true, null, superReceiver);
    }

    /**
     * Spec {@code ToPropertyKey} for a computed key: an object key runs
     * {@code @@toPrimitive} / {@code toString} / {@code valueOf} (hint string)
     * with the live context and yields a String or a minted symbol. Any other
     * key passes through for the by-index / by-name workers to key. An abrupt
     * completion leaves the context stopped; callers check it.
     */
    static Object computedKey(Object key, CoreContext context) {
        if (!(key instanceof ObjectLike) || key instanceof JsSymbol) return key;
        Object prim = Terms.toPrimitive(key, "string", context);
        if (context.isStopped()) return null;
        return prim instanceof JsSymbol ? prim : Terms.toPropertyKey(prim);
    }

    /** The site with its computed key converted, null on an abrupt completion.
     *  A null / undefined base skips the conversion: ToObject(base) fails first. */
    private static AccessSite keyed(AccessSite site, CoreContext context) {
        if (!site.isIndex || !(site.key instanceof ObjectLike)
                || site.target == null || site.target == Terms.UNDEFINED) {
            return site;
        }
        Object key = computedKey(site.key, context);
        if (context.isStopped()) return null;
        return key == site.key ? site : new AccessSite(site.target, key, true, null, site.receiver);
    }

    /** V8's TypeError for a read or write through a null / undefined base:
     *  {@code Cannot set properties of undefined (setting 'x')}. */
    private static JsErrorException nullishBase(String access, AccessSite site) {
        String key = site.privateName != null || site.key instanceof ObjectLike ? null : Terms.toPropertyKey(site.key);
        return JsErrorException.typeError("Cannot " + access + " properties of " + (site.target == null ? "null" : "undefined")
                + (key == null ? "" : " (" + ("set".equals(access) ? "setting" : "reading") + " '" + key + "')"));
    }

    /** Site read honoring a super receiver; the non-super shape delegates to
     *  the ordinary index/name workers unchanged. */
    private static Object siteRead(AccessSite site, CoreContext context) {
        if (site.receiver == null) {
            return site.isIndex
                    ? getByIndex(site.target, site.key, false, context, false)
                    : getByName(site.target, (String) site.key, false, context, false);
        }
        if (site.isIndex && JsSymbol.keyedBy(site.key) != null) {
            return getByIndex(site.receiver, site.key, false, context, false);
        }
        return getByName(site.target,
                site.isIndex ? Terms.toPropertyKey(site.key) : (String) site.key,
                false, context, false, site.receiver);
    }

    /** Site write honoring a super receiver (see {@link AccessSite#receiver}). */
    private static void siteWrite(AccessSite site, Object value, CoreContext context, Node trackingNode) {
        if (site.receiver == null) {
            if (site.isIndex) setByIndex(site.target, site.key, value, context, trackingNode);
            else setByName(site.target, (String) site.key, value, context, trackingNode);
            return;
        }
        if (site.isIndex && JsSymbol.keyedBy(site.key) != null) {
            setByIndex(site.receiver, site.key, value, context, trackingNode);
            return;
        }
        setByName(site.target,
                site.isIndex ? Terms.toPropertyKey(site.key) : (String) site.key,
                value, context, trackingNode, site.receiver);
    }

    //=== Simple get/set operations ===

    /**
     * Get a property value from a node expression.
     */
    static Object get(Node node, CoreContext context) {
                return switch (node.type) {
            case REF_EXPR -> getRefExpr(node, context, false);
            case REF_DOT_EXPR -> getRefDotExpr(node, context, false);
            case REF_BRACKET_EXPR -> getRefBracketExpr(node, context, false);
            case LIT_EXPR -> Interpreter.eval(node, context);
            case PAREN_EXPR -> Interpreter.eval(node.get(1), context);
            case FN_CALL_EXPR -> Interpreter.eval(node, context);
            default -> throw JsErrorException.typeError("cannot get from: " + node);
        };
    }

    /**
     * Get a callable for method invocation, publishing its receiver (this
     * object) through {@link CoreContext#callReceiver} — read it immediately
     * after this returns, before any further evaluation (see the field's
     * contract note). For method calls like obj.method(), the receiver is
     * obj; for direct calls like foo(), it is null, or the object of the
     * {@code with} statement that binds foo.
     */
    static Object getCallable(Node node, CoreContext context) {
        return switch (node.type) {
            case REF_EXPR -> {
                context.callReceiver = null;
                yield getRefExpr(node, context, true);
            }
            case REF_DOT_EXPR -> getCallableRefDotExpr(node, context);
            case REF_BRACKET_EXPR -> getCallableRefBracketExpr(node, context);
            // Per spec the Reference Record from a PAREN_EXPR is the same as the inner
            // expression's — so `(a.b)()` and `(a?.b)()` must preserve `a` as `this`.
            // Recurse via getCallable on the inner property-access expression; for
            // anything else the parens just pass the value through with no receiver.
            case PAREN_EXPR -> getCallableParenInner(node, context);
            // any other callee (`null?.()`, a literal) is a plain value: no receiver,
            // and the caller decides whether it is callable
            default -> {
                Object c = Interpreter.eval(node, context);
                context.callReceiver = null;
                yield c;
            }
        };
    }

    /**
     * Set a property value on a node expression.
     */
    static void set(Node node, CoreContext context, Object value) {
        set(node, context, value, null);
    }

    /**
     * Set a property value on a node expression with tracking node for events.
     */
    static void set(Node node, CoreContext context, Object value, Node trackingNode) {
                switch (node.type) {
            case REF_EXPR -> {
                int slot = node.slot;
                Object[] frame;
                if (slot >= 0 && (frame = context.frame) != null && frame[slot] != SlotTable.UNDECLARED) {
                    context.updateSlot(slot, value, trackingNode);
                } else {
                    context.update(node.getText(), value, trackingNode);
                }
            }
            case REF_DOT_EXPR, REF_BRACKET_EXPR -> {
                AccessSite site = resolveWriteSite(node, context);
                if (site == null || site == SHORT_CIRCUIT_SITE) return;
                if (site.target == null || site.target == Terms.UNDEFINED) throw nullishBase("set", site);
                if ((site = keyed(site, context)) == null) return;
                if (site.privateName != null) PrivateAccess.set(site.target, site.privateName, value, context);
                else siteWrite(site, value, context, trackingNode);
            }
            default -> throw JsErrorException.typeError("cannot set on: " + node);
        }
    }

    //=== Assignment and compound operations ===

    /**
     * Simple assignment (`=`) in spec §13.15.2 evaluation order: the LHS
     * Reference — base object and computed key — is evaluated BEFORE the RHS
     * expression, and an abrupt completion at either step skips the write.
     * Returns the assigned value (the value of the whole assignment
     * expression).
     */
    static Object assign(Node node, CoreContext context, Node rhsNode, Node trackingNode) {
                return switch (node.type) {
            case REF_EXPR -> {
                // An identifier Reference resolves without observable side
                // effects; an unresolvable name only throws at PutValue time,
                // which is after the RHS has been evaluated.
                Object value = Interpreter.eval(rhsNode, context);
                if (context.isStopped()) yield value;
                Interpreter.inferName(value, rhsNode, node);
                // Same slot-or-name routing as set(): a scope-confined let/const
                // is reachable only through its stamped slot — it has no byName
                // entry, so a name-keyed update would miss it and fall through to
                // an outer binding or an implicit global.
                set(node, context, value, trackingNode);
                yield value;
            }
            case REF_DOT_EXPR, REF_BRACKET_EXPR -> {
                AccessSite site = resolveWriteSite(node, context);
                if (context.isStopped()) yield Terms.UNDEFINED;
                Object value = Interpreter.eval(rhsNode, context);
                if (site == null || site == SHORT_CIRCUIT_SITE || context.isStopped()) yield value;
                if (site.target == null && node.getFirst().type == NodeType.SUPER_EXPR) {
                    // A super reference whose home object has a null [[Prototype]]
                    // resolves to a null base; PutValue on it is a TypeError —
                    // AFTER the RHS has been evaluated (hence not in
                    // resolveWriteSite). Without this, setByName's null-target
                    // fallback would treat the write as a scope update.
                    throw JsErrorException.typeError("cannot set property on null 'super' base");
                }
                if (site.target == null || site.target == Terms.UNDEFINED) throw nullishBase("set", site);
                // ToPropertyKey follows the RHS (§13.15.2 / PutValue)
                if ((site = keyed(site, context)) == null) yield value;
                if (site.privateName != null) PrivateAccess.set(site.target, site.privateName, value, context);
                else siteWrite(site, value, context, trackingNode);
                yield value;
            }
            default -> throw JsErrorException.typeError("cannot set on: " + node);
        };
    }

    /**
     * Compound assignment (`op=`, e.g. +=, -=, *=) in spec §13.15 order:
     * resolve the LHS Reference, GetValue it, and only then evaluate the RHS —
     * a computed-key or getter side effect precedes any RHS side effect, and
     * an abrupt completion at each step skips the rest. Returns the new value.
     */
    static Object compound(Node node, CoreContext context, TokenType operator, Node rhsNode, Node trackingNode) {
                return switch (node.type) {
            case REF_EXPR -> {
                // Slot fast path, in the same spec order as the name tail below: read the
                // LHS (a TDZ read throws before any RHS side effect), THEN evaluate the RHS.
                int slot = node.slot;
                Object[] frame;
                if (slot >= 0 && (frame = context.frame) != null && frame[slot] != SlotTable.UNDECLARED) {
                    Object oldValue = frame[slot];
                    if (oldValue == SlotTable.TDZ) {
                        throw SlotTable.tdzError(node.getText());
                    }
                    Object operand = Interpreter.eval(rhsNode, context);
                    if (context.isStopped()) yield Terms.UNDEFINED;
                    Object newValue = applyOperator(oldValue, operator, operand, context);
                    context.updateSlot(slot, newValue, trackingNode);
                    yield newValue;
                }
                yield compoundRefByName(node, context, operator, rhsNode, trackingNode);
            }
            case REF_DOT_EXPR, REF_BRACKET_EXPR -> {
                AccessSite site = resolveWriteSite(node, context);
                if (site == null || site == SHORT_CIRCUIT_SITE || context.isStopped()) yield Terms.UNDEFINED;
                if ((site = keyed(site, context)) == null) yield Terms.UNDEFINED;
                Object oldValue = site.privateName != null
                        ? PrivateAccess.get(site.target, site.privateName, context)
                        : siteRead(site, context);
                if (context.isStopped()) yield Terms.UNDEFINED;
                Object operand = Interpreter.eval(rhsNode, context);
                if (context.isStopped()) yield Terms.UNDEFINED;
                Object newValue = applyOperator(oldValue, operator, operand, context);
                if (context.isStopped()) yield Terms.UNDEFINED;
                if (site.privateName != null) PrivateAccess.set(site.target, site.privateName, newValue, context);
                else siteWrite(site, newValue, context, trackingNode);
                yield newValue;
            }
            default -> throw JsErrorException.typeError("cannot apply compound assignment to: " + node);
        };
    }

    /**
     * ES2021 logical-assignment (||=, &&=, ??=) with short-circuit semantics.
     * The LHS reference is resolved once (target + key are evaluated in spec
     * order, so `base[key()] ||= rhs` calls `key()` exactly once); the RHS
     * expression is evaluated only when the operator's condition requires it.
     */
    static Object logicalCompound(Node node, CoreContext context, TokenType operator, Node rhsNode, Node trackingNode) {
                return switch (node.type) {
            case REF_EXPR -> {
                int slot = node.slot;
                Object[] frame;
                if (slot >= 0 && (frame = context.frame) != null && frame[slot] != SlotTable.UNDECLARED) {
                    Object oldValue = frame[slot];
                    if (oldValue == SlotTable.TDZ) {
                        throw SlotTable.tdzError(node.getText());
                    }
                    if (!shouldLogicalAssign(operator, oldValue)) yield oldValue;
                    Object newValue = Interpreter.eval(rhsNode, context);
                    if (context.isStopped()) yield null;
                    Interpreter.inferName(newValue, rhsNode, node);
                    context.updateSlot(slot, newValue, trackingNode);
                    yield newValue;
                }
                yield logicalCompoundRefByName(node, context, operator, rhsNode, trackingNode);
            }
            case REF_DOT_EXPR, REF_BRACKET_EXPR -> {
                AccessSite site = resolveWriteSite(node, context);
                if (site == null || site == SHORT_CIRCUIT_SITE) yield Terms.UNDEFINED;
                // JS-level throw inside the target or index eval surfaces as
                // context.isStopped() (eval returns null on abrupt completion).
                // Bail before doing any further checks so the in-flight throw
                // — not our own TypeError — is what the catch sees.
                if (context.isStopped()) yield null;
                // RequireObjectCoercible fires before ToPropertyKey on the index —
                // null/undefined target must throw TypeError before any toString
                // on a non-primitive key is invoked.
                if (site.target == null || site.target == Terms.UNDEFINED) {
                    throw nullishBase("read", site);
                }
                if ((site = keyed(site, context)) == null) yield null;
                if (site.privateName != null) {
                    Object oldValue = PrivateAccess.get(site.target, site.privateName, context);
                    if (!shouldLogicalAssign(operator, oldValue)) yield oldValue;
                    Object newValue = Interpreter.eval(rhsNode, context);
                    if (context.isStopped()) yield null;
                    PrivateAccess.set(site.target, site.privateName, newValue, context);
                    yield newValue;
                }
                if (site.receiver != null) {
                    // super reference — the fused by-index/by-name workers
                    // below have no receiver seam; run the generic sequence.
                    Object oldValue = siteRead(site, context);
                    if (context.isStopped()) yield null;
                    if (!shouldLogicalAssign(operator, oldValue)) yield oldValue;
                    Object newValue = Interpreter.eval(rhsNode, context);
                    if (context.isStopped()) yield null;
                    siteWrite(site, newValue, context, trackingNode);
                    yield newValue;
                }
                yield site.isIndex
                        ? logicalCompoundByIndex(site.target, site.key, operator, rhsNode, context, trackingNode)
                        : logicalCompoundByName(site.target, (String) site.key, operator, rhsNode, context, trackingNode);
            }
            default -> throw JsErrorException.typeError("cannot apply logical-assignment to: " + node);
        };
    }

    // Name-keyed REF_EXPR tails, outlined from their switch cases to keep the
    // slot fast paths small enough to inline reliably.

    private static Object compoundRefByName(Node node, CoreContext context, TokenType operator, Node rhsNode, Node trackingNode) {
        String name = node.getText();
        Object oldValue = context.get(name);
        if (context.isStopped()) return Terms.UNDEFINED;
        Object operand = Interpreter.eval(rhsNode, context);
        if (context.isStopped()) return Terms.UNDEFINED;
        Object newValue = applyOperator(oldValue, operator, operand, context);
        context.update(name, newValue, trackingNode);
        return newValue;
    }

    private static Object logicalCompoundRefByName(Node node, CoreContext context, TokenType operator, Node rhsNode, Node trackingNode) {
        String name = node.getText();
        Object oldValue = context.get(name);
        if (!shouldLogicalAssign(operator, oldValue)) return oldValue;
        Object newValue = Interpreter.eval(rhsNode, context);
        if (context.isStopped()) return null;
        Interpreter.inferName(newValue, rhsNode, node);
        context.update(name, newValue, trackingNode);
        return newValue;
    }

    private static Object incDecRefByName(Node node, CoreContext context, boolean isIncrement, boolean returnNew) {
        String name = node.getText();
        Object oldValue = context.get(name);
        Object step = Terms.incDecStep(oldValue);
        Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
        context.update(name, newValue);
        return returnNew ? newValue : oldValue;
    }

    private static boolean shouldLogicalAssign(TokenType operator, Object lhsValue) {
        return switch (operator) {
            case PIPE_PIPE_EQ -> !Terms.isTruthy(lhsValue);
            case AMP_AMP_EQ -> Terms.isTruthy(lhsValue);
            case QUES_QUES_EQ -> lhsValue == null || lhsValue == Terms.UNDEFINED;
            default -> throw new RuntimeException("unexpected logical-assignment operator: " + operator);
        };
    }

    private static Object logicalCompoundByIndex(Object object, Object index, TokenType operator, Node rhsNode, CoreContext context, Node trackingNode) {
        if (index instanceof Number n) {
            int i = denseIndex(n);
            if (object instanceof List && i >= 0) {
                List<Object> list = (List<Object>) object;
                Object oldValue = i < list.size() ? list.get(i) : Terms.UNDEFINED;
                if (!shouldLogicalAssign(operator, oldValue)) return oldValue;
                Object newValue = Interpreter.eval(rhsNode, context);
                if (context.isStopped()) return null;
                if (object instanceof JsArray ja) {
                    ja.checkDensePad(i);
                }
                while (list.size() <= i) list.add(Terms.UNDEFINED);
                list.set(i, newValue);
                firePropertySet(context, String.valueOf(i), newValue, oldValue, object, trackingNode);
                return newValue;
            }
        }
        return logicalCompoundByName(object, Terms.toPropertyKey(index), operator, rhsNode, context, trackingNode);
    }

    private static Object logicalCompoundByName(Object object, String name, TokenType operator, Node rhsNode, CoreContext context, Node trackingNode) {
        Object oldValue = getByName(object, name, false, context, false);
        if (!shouldLogicalAssign(operator, oldValue)) return oldValue;
        Object newValue = Interpreter.eval(rhsNode, context);
        if (context.isStopped()) return null;
        setByName(object, name, newValue, context, trackingNode);
        return newValue;
    }

    /**
     * Post-increment/decrement: returns old value, updates variable.
     */
    static Object postIncDec(Node node, CoreContext context, boolean isIncrement) {
                return switch (node.type) {
            case REF_EXPR -> {
                int slot = node.slot;
                Object[] frame;
                if (slot >= 0 && (frame = context.frame) != null && frame[slot] != SlotTable.UNDECLARED) {
                    Object oldValue = frame[slot];
                    if (oldValue == SlotTable.TDZ) {
                        throw SlotTable.tdzError(node.getText());
                    }
                    Object step = Terms.incDecStep(oldValue);
                    Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
                    context.updateSlot(slot, newValue, null);
                    yield oldValue;
                }
                yield incDecRefByName(node, context, isIncrement, false);
            }
            case REF_DOT_EXPR, REF_BRACKET_EXPR -> {
                AccessSite site = resolveWriteSite(node, context);
                if (site == null || site == SHORT_CIRCUIT_SITE) yield Terms.UNDEFINED;
                if ((site = keyed(site, context)) == null) yield Terms.UNDEFINED;
                if (site.privateName != null) yield privateIncDec(site, isIncrement, false, context);
                if (site.receiver != null) yield superIncDec(site, isIncrement, false, context);
                yield site.isIndex
                        ? postIncDecByIndex(site.target, site.key, isIncrement, context)
                        : postIncDecByName(site.target, (String) site.key, isIncrement, context);
            }
            case LIT_EXPR -> {
                // Handle literals like (x)++ where x is wrapped
                Object oldValue = Interpreter.eval(node, context);
                yield oldValue; // Can't actually modify a literal result
            }
            default -> throw JsErrorException.typeError("cannot apply post inc/dec to: " + node);
        };
    }

    /**
     * Pre-increment/decrement: updates variable, returns new value.
     */
    static Object preIncDec(Node node, CoreContext context, boolean isIncrement) {
                return switch (node.type) {
            case REF_EXPR -> {
                int slot = node.slot;
                Object[] frame;
                if (slot >= 0 && (frame = context.frame) != null && frame[slot] != SlotTable.UNDECLARED) {
                    Object oldValue = frame[slot];
                    if (oldValue == SlotTable.TDZ) {
                        throw SlotTable.tdzError(node.getText());
                    }
                    Object step = Terms.incDecStep(oldValue);
                    Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
                    context.updateSlot(slot, newValue, null);
                    yield newValue;
                }
                yield incDecRefByName(node, context, isIncrement, true);
            }
            case REF_DOT_EXPR, REF_BRACKET_EXPR -> {
                AccessSite site = resolveWriteSite(node, context);
                if (site == null || site == SHORT_CIRCUIT_SITE) yield Terms.UNDEFINED;
                if ((site = keyed(site, context)) == null) yield Terms.UNDEFINED;
                if (site.privateName != null) yield privateIncDec(site, isIncrement, true, context);
                if (site.receiver != null) yield superIncDec(site, isIncrement, true, context);
                yield site.isIndex
                        ? preIncDecByIndex(site.target, site.key, isIncrement, context)
                        : preIncDecByName(site.target, (String) site.key, isIncrement, context);
            }
            default -> throw JsErrorException.typeError("cannot apply pre inc/dec to: " + node);
        };
    }

    /**
     * Delete a property. Returns true on success.
     */
    static boolean delete(Node node, CoreContext context) {
                return switch (node.type) {
            case REF_EXPR -> node.getFirst().isToken() && context.deleteBinding(node.getText(), node);
            case REF_DOT_EXPR, REF_BRACKET_EXPR -> {
                AccessSite site;
                try {
                    site = resolveWriteSite(node, context);
                } catch (JsErrorException e) {
                    // delete on `?.()` shape: legacy behavior was to return false silently
                    yield false;
                }
                // a short-circuited chain leaves no reference to delete, which
                // per spec is a successful delete
                if (site == SHORT_CIRCUIT_SITE) yield true;
                if (site == null || (site = keyed(site, context)) == null) yield false;
                JsSymbol sym = JsSymbol.keyedBy(site.key);
                if (sym != null) {
                    yield !(site.target instanceof JsObject jo)
                            || jo.removeSymbol(sym, context.strict);
                }
                yield deleteByKey(site.target, Terms.toPropertyKey(site.key), context, node);
            }
            default -> false;
        };
    }

    //=== Private implementation methods ===

    private static Object getRefExpr(Node node, CoreContext context, boolean functionCall) {
        int slot = node.slot;
        if (slot >= 0) {
            Object[] frame = context.frame;
            if (frame != null) {
                Object v = frame[slot];
                if (v != SlotTable.UNDECLARED) {
                    if (v == SlotTable.TDZ) {
                        throw SlotTable.tdzError(node.getText());
                    }
                    if (functionCall && context.root.bridge != null && v instanceof ExternalAccess ea) {
                        return externalConstructor(ea);
                    }
                    return v;
                }
            }
        }
        return getRefExprByName(node, context, functionCall);
    }

    // Name-keyed tail of getRefExpr, outlined to keep the slot fast path small
    // enough to inline reliably.
    private static Object getRefExprByName(Node node, CoreContext context, boolean functionCall) {
        String name = node.getText();
        Object result = context.getOrNotFound(name, functionCall ? context : null);
        if (result == CoreContext.NOT_FOUND) {
            if (functionCall && "import".equals(name)) {
                throw JsErrorException.typeError("A dynamic import callback was not specified.");
            }
            throw JsErrorException.referenceError(name + " is not defined");
        }
        if (functionCall && context.root.bridge != null && result instanceof ExternalAccess ea) {
            return externalConstructor(ea);
        }
        return result;
    }

    static JsConstructor externalConstructor(ExternalAccess ea) {
        return (c, args) -> ea.construct(args);
    }

    /**
     * Shared {@code REF_DOT_EXPR} resolution for both the value-only
     * ({@link #getRefDotExpr}) and call-site ({@link #getCallableRefDotExpr})
     * paths. Captures every AST shape (named dot, optional dot, optional
     * bracket, optional call), the external-bridge fallback on eval failure,
     * and the {@code ?.} short-circuit propagation in one place.
     * <p>
     * When {@code wantReceiver} is true, the resolved LHS object is written
     * to {@link CoreContext#callReceiver} on the property-projection paths
     * ({@code obj.x} → {@code object}, {@code obj?.[expr]} → {@code object});
     * set to null on bridge-forType wraps and bare-object passthrough, left
     * untouched on {@code ?.} short-circuit (the caller ignores the receiver
     * for a SHORT_CIRCUITED callable). Each projection site writes the field
     * AFTER its projection call (getByName / getByIndex / PrivateAccess.get)
     * returns, so a getter that runs a nested same-context call cannot leave
     * a stale receiver behind — see the field's contract note.
     */
    private static Object resolveRefDot(Node node, CoreContext context, boolean functionCall, boolean wantReceiver) {
        String name;
        Object object;
        boolean optional;
        int from = OUT;

        // `super.x` — look the property up on the parent prototype, but bind the
        // method receiver (`this`) to the current instance, not the prototype.
        if (node.getFirst().type == NodeType.SUPER_EXPR && node.get(1).type == NodeType.TOKEN) {
            ObjectLike superProto = Interpreter.evalSuperBase(context);
            Object v = getByName(superProto, node.get(2).getText(), false, context, functionCall,
                    context.thisObject); // a getter on the parent runs with the instance as `this`
            clearXmlRead(context);
            if (wantReceiver) context.callReceiver = context.thisObject;
            return v;
        }

        if (node.get(1).type == NodeType.TOKEN) {
            optional = node.get(1).token.type == TokenType.QUES_DOT;
            Node keyNode = node.get(2);
            if (keyNode.token.type == TokenType.PRIVATE_NAME) {
                // Private state is not a property: no bridge fallback, no prototype
                // walk, and the brand check is what reports a foreign receiver.
                PrivateName pn = PrivateAccess.resolve(keyNode.getText(), context);
                Object receiver = Interpreter.eval(node.getFirst(), context);
                if (context.isStopped()) return abruptRead(context);
                clearXmlRead(context);
                if (receiver == SHORT_CIRCUITED) return SHORT_CIRCUITED;
                if (optional && (receiver == null || receiver == Terms.UNDEFINED)) return SHORT_CIRCUITED;
                Object v = PrivateAccess.get(receiver, pn, context);
                clearXmlRead(context);
                if (wantReceiver) context.callReceiver = receiver;
                return v;
            }
            name = keyNode.getText();
            try {
                object = Interpreter.eval(node.getFirst(), context);
            } catch (Exception e) {
                if (context.root.bridge != null) {
                    String base = node.getFirst().getText();
                    String path = base + "." + name;
                    ExternalAccess ja = context.root.bridge.forType(path);
                    if (ja != null) {
                        clearXmlRead(context);
                        if (wantReceiver) context.callReceiver = null;
                        if (functionCall) {
                            return (JsConstructor) (c, args) -> ja.construct(args);
                        }
                        return ja;
                    }
                    object = context.root.bridge.forType(base);
                } else {
                    object = null;
                }
                if (object == null) {
                    throw new RuntimeException("expression: " + node.getFirst().getText() + " - " + e.getMessage(), e);
                }
            }
            if (context.isStopped()) return abruptRead(context);
            from = takeXmlRead(node, object, context);
            // Propagate short-circuit from a deeper ?. step.
            if (object == SHORT_CIRCUITED) return shortCircuited(from, context);
            // Local ?. fires here.
            if (optional && (object == null || object == Terms.UNDEFINED)) return shortCircuited(from, context);
        } else {
            optional = true;
            if (node.get(1).type == NodeType.REF_BRACKET_EXPR) {
                object = Interpreter.eval(node.getFirst(), context);
                if (context.isStopped()) return abruptRead(context);
                from = takeXmlRead(node, object, context);
                if (object == SHORT_CIRCUITED) return shortCircuited(from, context);
                // ?.[expr] fires here — index is not evaluated when short-circuiting.
                if (object == null || object == Terms.UNDEFINED) return shortCircuited(from, context);
                Object index = Interpreter.eval(node.get(1).get(2), context);
                if (context.isStopped()) return abruptRead(context);
                Object v = readStep(node, object, index, from, false, false, context, functionCall);
                if (wantReceiver) context.callReceiver = object;
                return v;
            } else {
                object = Interpreter.eval(node.getFirst(), context);
                if (context.isStopped()) return abruptRead(context);
                clearXmlRead(context);
                if (object == SHORT_CIRCUITED) return SHORT_CIRCUITED;
                name = null;
            }
        }

        if (functionCall) {
            Object jsValue = Terms.toJsValue(object);
            if (jsValue != null) {
                object = jsValue;
            }
        }

        if (name == null) {
            // ?.() / bare-object passthrough — receiver stays null since the
            // dot didn't actually project a property.
            if (wantReceiver) context.callReceiver = null;
            if (functionCall && context.root.bridge != null && object instanceof ExternalAccess ea) {
                return (JsConstructor) (c, args) -> ea.construct(args);
            }
            return object;
        }

        Object v2 = readStep(node, object, name, from, true, optional, context, functionCall);
        if (wantReceiver) context.callReceiver = object;
        return v2;
    }

    private static Object getRefDotExpr(Node node, CoreContext context, boolean functionCall) {
        return resolveRefDot(node, context, functionCall, false);
    }

    private static Object getCallableRefDotExpr(Node node, CoreContext context) {
        return resolveRefDot(node, context, true, true);
    }

    private static Object getRefBracketExpr(Node node, CoreContext context, boolean functionCall) {
        // `super[x]` — same receiver rule as the dot form in resolveRefDot.
        if (node.getFirst().type == NodeType.SUPER_EXPR) {
            ObjectLike superProto = Interpreter.evalSuperBase(context);
            Object index = Interpreter.eval(node.get(2), context);
            if (context.isStopped()) return abruptRead(context);
            if (superProto != null) {
                index = computedKey(index, context);
                if (context.isStopped()) return Terms.UNDEFINED;
            }
            JsSymbol sym = JsSymbol.keyedBy(index);
            Object result;
            if (sym != null) {
                // the lookup walks the super base, but `this` stays the receiver
                result = superProto instanceof JsObject jo
                        ? jo.getSymbolMember(sym, context.thisObject, context) : Terms.UNDEFINED;
            } else {
                result = getByName(superProto, Terms.toPropertyKey(index), false, context, functionCall,
                        context.thisObject);
            }
            clearXmlRead(context);
            return result;
        }
        Object object = Interpreter.eval(node.getFirst(), context);
        if (context.isStopped()) return abruptRead(context);
        int from = takeXmlRead(node, object, context);
        if (object == SHORT_CIRCUITED) return shortCircuited(from, context);
        Object index = Interpreter.eval(node.get(2), context);
        if (context.isStopped()) return abruptRead(context);
        Object result = readStep(node, object, index, from, false, false, context, functionCall);
        // PROPERTY_GET: a value read (not a method-call receiver fetch). Guarded so the
        // Object[] is only built when a listener is attached (bracket reads are hot).
        if (!functionCall && context.root.listener != null) {
            Object read = context.xmlRead; // what the listener evaluates is no part of this read
            context.event(EventType.PROPERTY_GET, node, new Object[]{object, index, result});
            context.xmlRead = read;
        }
        return result;
    }

    // A DOM node reads as the map Xml.toObject builds of it, and in a path that starts at the
    // node a name may leave out its prefix. That holds for the path only: the map a step
    // returns is an ordinary map wherever else it is held, read by the keys it has.
    // CoreContext.xmlRead says what the member read that just returned read out of XML: the
    // map, list or text, or one of the two below when there is no object to say it with.

    /** An empty element. */
    private static final Object XML_NULL = new Object();
    /** No element: a name or an index the XML does not have, or a step from where there is none. */
    private static final Object XML_ABSENT = new Object();

    /** A step from where there is none: the member read that threw for it, and what it threw. */
    private record XmlGone(Node at, RuntimeException error) {
    }

    private static final Object NOT_XML = new Object();
    private static final int OUT = 0; // the object of the read is not in a path into XML
    private static final int IN = 1; // it is what the path read
    private static final int GONE = 2; // the path read nothing there: no element, or an empty one

    private static boolean isMemberRead(Node node) {
        return node.type == NodeType.REF_BRACKET_EXPR
                || node.type == NodeType.REF_DOT_EXPR && node.get(1).type != NodeType.FN_CALL_EXPR;
    }

    /**
     * The result of a member read whose base or computed key completed abruptly: there is no
     * value to read from. Going on would read a property of the null left in its place, and the
     * TypeError for that would replace the pending error. The read-side twin of the null site
     * {@link #resolveWriteSite} returns.
     */
    private static Object abruptRead(CoreContext context) {
        clearXmlRead(context);
        return Terms.UNDEFINED;
    }

    private static void clearXmlRead(CoreContext context) {
        if (context.xmlRead != null) {
            context.xmlRead = null;
        }
    }

    /**
     * Where {@code object}, the object of the member read {@code node}, stands in a path into
     * XML: it does only as what the member read it is written as just read out of it. Taken
     * once: forgotten here.
     */
    private static int takeXmlRead(Node node, Object object, CoreContext context) {
        Object read = context.xmlRead;
        if (read == null) {
            return OUT;
        }
        context.xmlRead = null;
        if (!isMemberRead(node.getFirst())) {
            return OUT;
        }
        if (read == object) {
            return IN;
        }
        boolean nothing = object == null || object == Terms.UNDEFINED || object == SHORT_CIRCUITED;
        return nothing && (read == XML_NULL || read == XML_ABSENT) ? GONE : OUT;
    }

    // an optional step from where the XML has nothing is still a path that found nothing there
    private static Object shortCircuited(int from, CoreContext context) {
        if (from == GONE) {
            context.xmlRead = XML_ABSENT;
        }
        return SHORT_CIRCUITED;
    }

    /** The member read {@code node} of {@code key}, by name or by index: a step into XML when {@link Xml#step} reads it. */
    private static Object readStep(Node node, Object object, Object key, int from, boolean byName, boolean optional,
                                   CoreContext context, boolean functionCall) {
        if (functionCall || from == OUT && !(object instanceof org.w3c.dom.Node)) {
            Object value = byName ? getByName(object, (String) key, optional, context, functionCall)
                    : getByIndex(object, key, false, context, functionCall);
            clearXmlRead(context);
            return value;
        }
        return readXmlStep(node, object, key, from, byName, optional, context);
    }

    // apart from readStep, which every member read runs and which stays small enough to inline
    private static Object readXmlStep(Node node, Object object, Object key, int from, boolean byName, boolean optional,
                                      CoreContext context) {
        if (!byName && key instanceof ObjectLike && object != null && object != Terms.UNDEFINED) {
            key = computedKey(key, context); // once: what it gives is the name asked of the XML and of JavaScript
            if (context.isStopped()) {
                clearXmlRead(context);
                return Terms.UNDEFINED;
            }
        }
        Object at = object instanceof org.w3c.dom.Node dom ? Xml.toObject(dom) : from == IN ? object : null;
        boolean named = at instanceof Xml.ElementMap && !(key instanceof String) && !(key instanceof JsSymbol);
        Object asked = named ? Terms.toPropertyKey(key) : key;
        Object found = Xml.step(at, asked, NOT_XML);
        if (found != NOT_XML) {
            if (found == null && (at instanceof List || at instanceof Map<?, ?> names && names.containsKey(asked))) {
                // an empty element under the very key asked: it is there, and its value is the one
                // JavaScript reads of that key, undefined for an index written as a string or for
                // a member of a node with no Java bridge to say it is null
                Object value = byName ? getByName(object, (String) key, optional, context, false)
                        : getByIndex(object, key, false, context, false);
                context.xmlRead = value == null || value == Terms.UNDEFINED ? XML_NULL : null;
                return value;
            }
            context.xmlRead = found == null ? XML_NULL : found;
            return found;
        }
        context.xmlRead = null;
        if (from == GONE && !context.isStopped()) {
            // nothing to read from, which is an error unless the key is a symbol: that error, and
            // no other the evaluation ends in, says the path found nothing here
            try {
                Object value = byName ? getByName(object, (String) key, optional, context, false)
                        : getByIndex(object, key, false, context, false);
                context.xmlRead = XML_ABSENT;
                return value;
            } catch (RuntimeException e) {
                context.xmlRead = new XmlGone(node, e);
                throw e;
            }
        }
        // the XML has no such step. It is absent from the XML when an element was asked for a
        // name or a list for an index; anything else is JavaScript's to read, and leaves the path
        boolean absent = object instanceof org.w3c.dom.Node || at instanceof Xml.ElementMap
                || at instanceof List && Xml.index(key) >= 0;
        Object value = byName ? getByName(object, (String) key, optional, context, false)
                : getByIndex(object, key, false, context, false);
        context.xmlRead = absent && (value == null || value == Terms.UNDEFINED) ? XML_ABSENT : null;
        return value;
    }

    /** What {@code program} read out of XML, asked as its evaluation on {@code context} ends in {@code result}. */
    static XmlRead xmlRead(Node program, CoreContext context, Object result) {
        Object read = context.xmlRead;
        if (read == null) {
            return XmlRead.NONE;
        }
        Node top = onlyExpression(program);
        if (top == null || !isMemberRead(top)) {
            return XmlRead.NONE;
        }
        if (read == XML_NULL) {
            return result == null || result == Terms.UNDEFINED ? XmlRead.EMPTY : XmlRead.NONE;
        }
        if (read == XML_ABSENT) {
            return result == null || result == Terms.UNDEFINED ? XmlRead.ABSENT : XmlRead.NONE;
        }
        return read == result ? XmlRead.VALUE : XmlRead.NONE;
    }

    /**
     * {@link #xmlRead} for an evaluation that ended in {@code thrown}. It read a path that found
     * nothing only when what was thrown is the error of a member read stepping on from where the
     * XML has nothing, and every read from the text down to that one is a member read.
     */
    static XmlRead xmlReadThrown(Node program, CoreContext context, Throwable thrown) {
        if (!(context.xmlRead instanceof XmlGone gone)) {
            return XmlRead.NONE;
        }
        Throwable cause = thrown;
        for (int depth = 0; cause != gone.error; depth++) {
            cause = cause.getCause();
            if (cause == null || depth > 100) {
                return XmlRead.NONE;
            }
        }
        Node top = onlyExpression(program);
        for (Node at = top; at != null && isMemberRead(at); at = at.getFirst()) {
            if (at == gone.at) {
                return XmlRead.ABSENT;
            }
        }
        return XmlRead.NONE;
    }

    private static Node onlyExpression(Node program) {
        if (program.type != NodeType.PROGRAM || program.size() != 2 || program.getFirst().type != NodeType.STATEMENT) {
            return null;
        }
        Node list = program.getFirst().getFirst();
        if (list.type != NodeType.EXPR_LIST || list.size() != 1 || list.getFirst().type != NodeType.EXPR
                || list.getFirst().size() != 1) {
            return null;
        }
        return list.getFirst().getFirst();
    }

    // Unwraps PAREN_EXPR -> [(, EXPR_LIST[EXPR[<inner>]], )] to preserve the
    // inner reference for receiver binding — `(a.b)()` must call with `this = a`,
    // `(a?.b)()` likewise when `a?.b` resolves, and `(f)()` a with statement's
    // object as `f()` does. Only single-expression parens
    // qualify; comma operators (`(a, b)()`) drop the reference per spec.
    // Parens also terminate the optional chain — a short-circuit inside the
    // parens surfaces as undefined here, so the outer call gets a "not a function"
    // TypeError rather than silently returning undefined.
    private static Object getCallableParenInner(Node node, CoreContext context) {
        Node body = node.size() > 1 ? node.get(1) : null;
        Node inner = null;
        if (body != null && body.type == NodeType.EXPR_LIST && body.size() == 1) {
            Node onlyExpr = body.getFirst();
            if (onlyExpr.type == NodeType.EXPR && onlyExpr.size() == 1) {
                inner = onlyExpr.getFirst();
            }
        }
        if (inner != null && (inner.type == NodeType.REF_EXPR && inner.getFirst().isToken()
                || inner.type == NodeType.REF_DOT_EXPR
                || inner.type == NodeType.REF_BRACKET_EXPR
                || inner.type == NodeType.PAREN_EXPR)) {
            Object result = getCallable(inner, context);
            if (result == SHORT_CIRCUITED) {
                context.callReceiver = null;
                return Terms.UNDEFINED;
            }
            return result; // inner getCallable already set callReceiver
        }
        Object result = Interpreter.eval(node.get(1), context);
        context.callReceiver = null;
        return result;
    }

    private static Object getCallableRefBracketExpr(Node node, CoreContext context) {
        // `super[x]()` — the method is found on the parent prototype but must
        // be invoked with the current instance as `this`, matching the dot form.
        if (node.getFirst().type == NodeType.SUPER_EXPR) {
            ObjectLike superProto = Interpreter.evalSuperBase(context);
            Object index = Interpreter.eval(node.get(2), context);
            if (context.isStopped()) return abruptRead(context);
            if (superProto != null) {
                index = computedKey(index, context);
                if (context.isStopped()) return Terms.UNDEFINED;
            }
            JsSymbol sym = JsSymbol.keyedBy(index);
            Object result = sym != null
                    ? (superProto instanceof JsObject jo
                            ? jo.getSymbolMember(sym, context.thisObject, context) : Terms.UNDEFINED)
                    : getByName(superProto, Terms.toPropertyKey(index), false, context, true,
                            context.thisObject);
            context.callReceiver = context.thisObject;
            return result;
        }
        Object object = Interpreter.eval(node.getFirst(), context);
        if (context.isStopped()) return abruptRead(context);
        if (object == SHORT_CIRCUITED) return SHORT_CIRCUITED;
        Object index = Interpreter.eval(node.get(2), context);
        if (context.isStopped()) return abruptRead(context);
        Object result = getByIndex(object, index, false, context, true);
        clearXmlRead(context);
        context.callReceiver = object;
        return result;
    }

    static Object getByIndex(Object object, Object index, boolean optional,
                             CoreContext context, boolean functionCall) {
        JsSymbol sym = JsSymbol.keyedBy(index);
        if (sym != null) {
            // a minted symbol addresses the symbol store, never a string key
            return object instanceof JsObject jo ? jo.getSymbolMember(sym, object, context) : Terms.UNDEFINED;
        }
        if (!functionCall && index instanceof Number n) {
            int i = denseIndex(n);
            if (i < 0) {
                return getByName(object, Terms.toPropertyKey(index), optional, context, functionCall);
            }
            if (object == null || object == Terms.UNDEFINED) {
                if (optional) return Terms.UNDEFINED;
                throw JsErrorException.typeError("Cannot read properties of " + object + " (reading '" + i + "')");
            }
            if (object instanceof JsArray array) {
                return array.getIndexedValue(i, array, context);
            }
            if (object instanceof List<?> list) {
                if (i < 0 || i >= list.size()) return Terms.UNDEFINED;
                // Translate JsArray.HOLE → undefined so callers reading from
                // a raw List that was sourced from a sparse JsArray (e.g.
                // Array.prototype.* methods that return rawList directly)
                // never see the sentinel.
                return JsArray.unwrapHole(list.get(i));
            }
            if (object instanceof String s) {
                if (i < 0 || i >= s.length()) return Terms.UNDEFINED;
                return s.substring(i, i + 1);
            }
            if (object instanceof byte[] bytes) {
                if (i < 0 || i >= bytes.length) return Terms.UNDEFINED;
                return bytes[i] & 0xFF;
            }
            ObjectLike converted = Terms.toObjectLike(object);
            if (converted instanceof JsArray jsArray) {
                return jsArray.getIndexedValue(i, jsArray, context);
            }
            if (object instanceof Map || object instanceof ObjectLike) {
                return getByName(object, Terms.toPropertyKey(index), optional, context, functionCall);
            }
            throw JsErrorException.typeError("get by index [" + i + "] for non-array: " + object);
        }
        if (index instanceof ObjectLike && object != null && object != Terms.UNDEFINED) {
            Object key = computedKey(index, context);
            if (context.isStopped()) return Terms.UNDEFINED;
            if (key != index) return getByIndex(object, key, optional, context, functionCall);
        }
        return getByName(object, Terms.toPropertyKey(index), optional, context, functionCall);
    }

    static Object getByName(Object object, String name, boolean optional,
                            CoreContext context, boolean functionCall) {
        return getByName(object, name, optional, context, functionCall, object);
    }

    /** Receiver-aware variant for super references (§13.3.7.3): the lookup
     *  walks {@code object}'s chain, but any getter runs with {@code receiver}
     *  as its {@code this}. All non-super callers pass {@code object} itself
     *  via the delegating overload above. */
    private static Object getByName(Object object, String name, boolean optional,
                                     CoreContext context, boolean functionCall, Object receiver) {
        if (object == null || object == Terms.UNDEFINED) {
            // Reading a property of null/undefined is a TypeError (or undefined under ?.).
            // Do NOT fall back to a same-named scope variable: `a.b.c` where `a.b` is null
            // must not silently resolve to a variable `c` that happens to be in scope. That
            // false resolution made `match obj.nullNode.id == '...'` pass by reading an
            // unrelated `id` binding (e.g. a Scenario-Outline Examples column) instead of
            // degrading to #notpresent.
            if (optional) return Terms.UNDEFINED;
            throw JsErrorException.typeError("Cannot read properties of " + object + " (reading '" + name + "')");
        }

        // java.time is a Java object first, raw or as the call path's JsDateView: a
        // name Java defines resolves there before Date.prototype (an own slot still wins)
        if (context.root.bridge != null) {
            Temporal host = HostMirror.hostFirstSource(object);
            if (host != null && JavaUtils.hasMember(host, name)
                    && !(object instanceof JsObject jo && jo.getOwnSlot(name) != null)) {
                return accessViaBridge(host, name, context, functionCall);
            }
        }

        if (object instanceof JsObject jsObj) {
            // Single own-slot probe replaces the historical containsKey +
            // getMember pair (containsKey was exactly getOwnSlot != null, and
            // the own-hit branch of 3-arg getMember is exactly slot.read).
            PropertySlot own = jsObj.getOwnSlot(name);
            if (own != null) {
                return own.read(receiver, context);
            }
            Object result = jsObj.getMember(name, receiver, context);
            if (isFound(result)) return result;
            // JsValue wrappers may carry an original Java value (e.g. JsDate
            // from a ZonedDateTime); route the missed lookup through it via
            // the unified bridge fallback below so native methods like
            // ZonedDateTime.format remain callable. A plain JsObject without
            // an original returns UNDEFINED here — bridge access on a JS-only
            // object would expose wrapper internals and shadow the
            // intentionally-undefined property.
            if (object instanceof JsValue && context.root.bridge != null && chainHasSlot(jsObj, name)) {
                return result;
            }
            if (object instanceof JsPrimitive prim) {
                // A boxed primitive that missed its prototype is the call-site
                // shape of a raw primitive (the call path boxes the receiver
                // before lookup). Route it through the bridge on the raw value
                // so `s.equalsIgnoreCase(x)` resolves exactly as the non-call
                // read `s.equalsIgnoreCase` and `s['equalsIgnoreCase']` already
                // do. Without a bridge this is UNDEFINED, so pure-JS semantics
                // are untouched.
                return accessViaBridge(prim.getJavaValue(), name, context, functionCall);
            }
            if (!(object instanceof JsValue jv) || jv.getOriginalJavaValue() == null) {
                return Terms.UNDEFINED;
            }
        } else if (object instanceof JsArray jsArr) {
            // Single fused pass replaces the historical isOwnProperty +
            // getMember pair, which probed namedProps twice and ran
            // parseIndex on every name twice. Own properties pass through
            // raw — preserves a literal {@code null} value at an
            // index/named key (test262
            // {@code defineProperty/15.2.3.6-4-{207,208,216,312}} install a
            // value of {@code null} via {@code defineProperty(arr, "0",
            // {value: null})} and then read {@code arr[0]}; without the
            // raw return the {@link #isFound} fallback wrongly converts
            // {@code null} → {@code undefined}).
            PropertySlot ownSlot = jsArr.getOwnSlot(name);
            if (ownSlot != null) {
                return ownSlot.read(receiver, context);
            }
            if ("__proto__".equals(name)) {
                ObjectLike p = jsArr.getPrototype();
                return p != null ? p : Terms.UNDEFINED;
            }
            // length, or a present dense element — virtual, so buffer-backed
            // subclass storage is honored. A stored literal null reads as
            // absent here and is recovered by the own-slot tail below.
            Object intrinsic = jsArr.resolveOwnIntrinsic(name);
            if (intrinsic != null) return intrinsic;
            ObjectLike proto = jsArr.getPrototype();
            Object result = proto == null ? null : proto.getMember(name, receiver, context);
            if (isFound(result)) return result;
            // Rare tail: an own dense element holding literal null is
            // indistinguishable from a hole in resolveOwnIntrinsic, but it
            // IS an own property — return the chain result raw, matching
            // the historical getMember raw return for an own key.
            if (!name.isEmpty()) {
                char c0 = name.charAt(0);
                if (c0 >= '0' && c0 <= '9' && jsArr.hasOwnIndexedSlot(JsArray.parseIndex(name))) {
                    return result;
                }
            }
            return Terms.UNDEFINED;
        } else if (object instanceof ObjectLike ol) {
            Object result = ol.getMember(name, receiver, context);
            if (isFound(result)) return result;
        } else if (object instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) object;
            if (map.containsKey(name)) return map.get(name);
            // The key is not in the map, so only the Object prototype can answer — `toString`,
            // `hasOwnProperty` and friends. This used to ask a fresh JsObject seeded with the
            // whole map, which copied every entry into a Slot to then miss on all of them: an
            // O(size) allocation on every missed key read, and `response.absentField` on a large
            // JSON body is exactly that. An empty probe reaches the same prototype chain, and the
            // receiver passed along is still the real map.
            Object result = PROTOTYPE_PROBE.getMember(name, receiver, context);
            if (result != null) return result;
            // an inherited null reads the same as a miss; only a slot walk tells
            // it apart before the bridge would resolve the Java member instead
            if (context.root.bridge != null && chainHasSlot(PROTOTYPE_PROBE, name)) return result;
        } else {
            ObjectLike ol = Terms.toObjectLike(object);
            if (ol != null) {
                Object result = ol.getMember(name, receiver, context);
                if (isFound(result)) return result;
                if (context.root.bridge != null && chainHasSlot(ol, name)) return result;
            }
        }

        if (object instanceof JsCallable callable) {
            return new JsFunction() {
                @Override
                public Object call(Context context, Object[] args) {
                    return Interpreter.call(callable, context, args);
                }
            }.getMember(name);
        }

        // Unified bridge fallback. A JsValue wrapper exposing an original Java
        // value (JsDate from a ZonedDateTime / Instant / LocalDate*, etc.)
        // routes through it so native Java methods are reachable. Raw Java
        // objects (Map, List, POJO) route through the object itself.
        Object bridgeTarget = (object instanceof JsValue jv) ? jv.getOriginalJavaValue() : object;
        if (bridgeTarget == null) return Terms.UNDEFINED;
        return accessViaBridge(bridgeTarget, name, context, functionCall);
    }

    /** A Number index usable on the dense fast paths: an exact non-negative
     *  int. Negative, fractional, and beyond-int values return -1 and route
     *  through the name path (Terms.toPropertyKey), where they behave as
     *  ordinary property keys — the truncating {@code intValue()} used to
     *  wrap {@code arr[2**32-2]} to a negative raw list index and crash with
     *  a Java IndexOutOfBounds leak. */
    private static int denseIndex(Number n) {
        int i = n.intValue();
        return i >= 0 && n.doubleValue() == (double) i ? i : -1;
    }

    private static void setByIndex(Object object, Object index, Object value, CoreContext context, Node trackingNode) {
        JsSymbol sym = JsSymbol.keyedBy(index);
        if (sym != null) {
            if (object instanceof JsObject jo) {
                jo.setSymbol(sym, value, context, context.strict);
            }
            return;
        }
        if (index instanceof Number n) {
            int i = denseIndex(n);
            if (i < 0) {
                setByName(object, Terms.toPropertyKey(index), value, context, trackingNode);
                return;
            }
            // JsArray with a descriptor at this index (accessor or attributed
            // data property installed via Object.defineProperty) takes the slow
            // path through setByName, which honors AccessorSlot setters and
            // writable=false enforcement. The hot path (no descriptor) skips
            // the check via JsArray.hasIndexedDescriptor's null guard.
            // <p>
            // Non-extensible / sealed / frozen arrays also route through
            // setByName so {@link JsArray#putMember} can enforce the integrity
            // bits — the dense {@code list.set(i, value)} path below would
            // otherwise silently overwrite a frozen index or extend a sealed
            // array. Hot path stays branch-light: {@code isExtensible()} is a
            // single boolean read.
            JsTypedArray typed = object instanceof byte[] bytes ? new JsUint8Array(bytes)
                    : object instanceof JsTypedArray t ? t : null;
            if (typed != null) {
                Object oldValue = typed.getElement(i);
                typed.setIndexed(i, value, context);
                if (i < typed.length && !context.isStopped()) {
                    firePropertySet(context, String.valueOf(i), typed.getElement(i), oldValue, object, trackingNode);
                }
                return;
            }
            if (object instanceof JsArray array
                    && (array.hasIndexedDescriptor(i) || !array.isExtensible())) {
                setByName(object, String.valueOf(i), value, context, trackingNode);
                return;
            }
            if (object instanceof List) {
                List<Object> list = (List<Object>) object;
                Object oldValue = i < list.size() ? list.get(i) : Terms.UNDEFINED;
                if (i < list.size()) {
                    list.set(i, value);
                } else {
                    // JS semantics: arr[i] = x for i >= length extends the
                    // array with holes (sparse positions whose own property
                    // is absent). JsArray distinguishes HOLE from explicit
                    // undefined via the dedicated sentinel — use it here so
                    // hasOwnProperty(intermediate) === false. Raw List hosts
                    // (Java ArrayList passed in by the user) don't model
                    // holes; UNDEFINED is the closest representable value.
                    Object pad = object instanceof JsArray ? JsArray.HOLE : Terms.UNDEFINED;
                    if (object instanceof JsArray ja) {
                        ja.checkDensePad(i);
                    }
                    while (list.size() < i) {
                        list.add(pad);
                    }
                    list.add(value);
                }
                firePropertySet(context, String.valueOf(i), value, oldValue, object, trackingNode);
                return;
            }
        }
        setByName(object, Terms.toPropertyKey(index), value, context, trackingNode);
    }

    /**
     * Spec-shape {@code [[Set]]} entry — walks the prototype chain for accessor
     * descriptors (so a setter installed on {@code Array.prototype["0"]} fires
     * when {@code Array.prototype.{push, unshift}} stores at index 0), routes
     * {@code length} through {@code JsArray.handleLengthAssign} for the spec
     * Uint32 + writable + partial-truncate dance, and otherwise falls through
     * to {@code putMember}. Package-private so {@code JsArrayPrototype.{push,
     * unshift}} can do per-item Set in the spec sequence.
     */
    static void setByName(Object object, String name, Object value, CoreContext context, Node trackingNode) {
        setByName(object, name, value, context, trackingNode, object);
    }

    /** Receiver-aware variant for super references (§10.1.9 OrdinarySet with a
     *  distinct receiver): the accessor lookup walks {@code object}'s chain —
     *  the super base — but a setter runs with {@code receiver} as its
     *  {@code this}, and a data write creates/updates the property on
     *  {@code receiver}, never on the shared prototype. All non-super callers
     *  pass {@code object} itself via the delegating overload above. */
    static void setByName(Object object, String name, Object value, CoreContext context, Node trackingNode, Object receiver) {
        if (name == null) {
            throw JsErrorException.typeError("unexpected set [null]:" + value + " on: " + object);
        }
        if (object == null) {
            context.update(name, value, trackingNode);
        } else if (object instanceof ObjectLike objectLike) {
            // Spec ArraySetLength dispatch needs context for valueOf/toString
            // coercion; route through the JsArray-specific entry point.
            // Throws RangeError on invalid Uint32; silently ignores writable=false
            // and partial-truncate failures (lenient mode — strict-mode TypeError
            // flip lives elsewhere).
            if (objectLike instanceof JsArray ja && "length".equals(name)) {
                Object oldLen = ja.size();
                ja.handleLengthAssign(value, context);
                firePropertySet(context, name, ja.size(), oldLen, object, trackingNode);
                return;
            }
            // If an accessor descriptor lives at `name` anywhere in the
            // prototype chain, invoke its setter via slot.write —
            // bypassing putMember preserves the descriptor and threads
            // the live ctx so setters that read other properties or throw
            // see the correct call frame. Lenient: a get-only accessor
            // silently drops the write.
            AccessorSlot accSlot = findAccessorInChain(objectLike, name);
            if (accSlot != null) {
                accSlot.write(receiver, value, context, context.strict);
                return;
            }
            if (receiver != object) {
                if (receiver instanceof ObjectLike receiverObj) {
                    // super data write: no accessor anywhere on the base's
                    // chain, so the property is created/updated on the
                    // instance. putMember on the receiver still honors an own
                    // accessor and writable=false there (the spec's
                    // receiver-side checks).
                    Object oldValue = receiverObj.getMember(name);
                    receiverObj.putMember(name, value, context, context.strict);
                    firePropertySet(context, name, value, oldValue, receiver, trackingNode);
                    return;
                }
                // Non-object receiver (a super write with a primitive `this`,
                // e.g. B.prototype.m.call(3)): the write can neither create a
                // property on the primitive nor be allowed to land on the
                // shared prototype. Strict: TypeError; sloppy: silent no-op.
                if (context.strict) {
                    throw JsErrorException.typeError(
                            "cannot create property '" + name + "' on " + Terms.typeOf(receiver));
                }
                return;
            }
            Object oldValue = objectLike.getMember(name);
            objectLike.putMember(name, value, context, context.strict);
            firePropertySet(context, name, value, oldValue, object, trackingNode);
        } else if (object instanceof byte[] bytes) {
            JsUint8Array typed = new JsUint8Array(bytes);
            Object oldValue = typed.getMember(name);
            typed.putMember(name, value, context, context.strict);
            firePropertySet(context, name, value, oldValue, object, trackingNode);
        } else if (object instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) object;
            Object oldValue = map.get(name);
            map.put(name, value);
            firePropertySet(context, name, value, oldValue, object, trackingNode);
        } else if (context.root.bridge != null) {
            try {
                if (object instanceof ExternalAccess ja) {
                    ja.setProperty(name, value);
                } else {
                    ExternalAccess ja = context.root.bridge.forInstance(object);
                    ja.setProperty(name, value);
                }
                firePropertySet(context, name, value, null, object, trackingNode);
            } catch (Exception e) {
                logger.error("external bridge error: {}", e.getMessage());
                throw JsErrorException.typeError("cannot set '" + name + "'");
            }
        } else {
            throw JsErrorException.typeError("cannot set '" + name + "'");
        }
    }

    private static void firePropertySet(CoreContext context, String name, Object value, Object oldValue, Object target, Node node) {
        if (context.root.listener != null) {
            context.root.listener.onBind(BindEvent.propertySet(name, value, oldValue, target, context, node));
        }
    }

    private static Object postIncDecByIndex(Object object, Object index, boolean isIncrement, CoreContext context) {
        if (index instanceof Number n) {
            int i = denseIndex(n);
            if (object instanceof List && i >= 0) {
                List<Object> list = (List<Object>) object;
                Object oldValue = i < list.size() ? list.get(i) : Terms.UNDEFINED;
                Object step = Terms.incDecStep(oldValue);
                Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
                if (i < list.size()) {
                    list.set(i, newValue);
                } else {
                    // out-of-range: the guarded write path pads (with the
                    // DENSE_PAD_LIMIT cap) instead of a raw crashing set
                    setByIndex(object, i, newValue, context, null);
                }
                firePropertySet(context, String.valueOf(i), newValue, oldValue, object, null);
                return oldValue;
            }
        }
        return postIncDecByName(object, Terms.toPropertyKey(index), isIncrement, context);
    }

    private static Object superIncDec(AccessSite site, boolean isIncrement, boolean pre, CoreContext context) {
        Object oldValue = siteRead(site, context);
        Object step = Terms.incDecStep(oldValue);
        Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
        siteWrite(site, newValue, context, null);
        return pre ? newValue : oldValue;
    }

    private static Object privateIncDec(AccessSite site, boolean isIncrement, boolean pre, CoreContext context) {
        Object oldValue = PrivateAccess.get(site.target, site.privateName, context);
        Object step = Terms.incDecStep(oldValue);
        Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
        PrivateAccess.set(site.target, site.privateName, newValue, context);
        return pre ? newValue : oldValue;
    }

    private static Object postIncDecByName(Object object, String name, boolean isIncrement, CoreContext context) {
        Object oldValue = getByName(object, name, false, context, false);
        Object step = Terms.incDecStep(oldValue);
        Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
        setByName(object, name, newValue, context, null);
        return oldValue;
    }

    private static Object preIncDecByIndex(Object object, Object index, boolean isIncrement, CoreContext context) {
        if (index instanceof Number n) {
            int i = denseIndex(n);
            if (object instanceof List && i >= 0) {
                List<Object> list = (List<Object>) object;
                Object oldValue = i < list.size() ? list.get(i) : Terms.UNDEFINED;
                Object step = Terms.incDecStep(oldValue);
                Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
                if (i < list.size()) {
                    list.set(i, newValue);
                } else {
                    // out-of-range: the guarded write path pads (with the
                    // DENSE_PAD_LIMIT cap) instead of a raw crashing set
                    setByIndex(object, i, newValue, context, null);
                }
                firePropertySet(context, String.valueOf(i), newValue, oldValue, object, null);
                return newValue;
            }
        }
        return preIncDecByName(object, Terms.toPropertyKey(index), isIncrement, context);
    }

    private static Object preIncDecByName(Object object, String name, boolean isIncrement, CoreContext context) {
        Object oldValue = getByName(object, name, false, context, false);
        Object step = Terms.incDecStep(oldValue);
        Object newValue = isIncrement ? Terms.add(oldValue, step, context) : Terms.min(oldValue, step, context);
        setByName(object, name, newValue, context, null);
        return newValue;
    }

    static boolean deleteByKey(Object object, String key, CoreContext context, Node node) {
        Object oldValue = null;
        if (object instanceof ObjectLike ol) {
            // §13.5.1.2: sloppy delete of a non-configurable own property is
            // false (the strict-mode TypeError fires inside removeMember)
            if (!context.strict && ol instanceof JsObject jo && jo.isOwnProperty(key)
                    && (jo.getOwnAttrs(key) & JsObject.CONFIGURABLE) == 0) {
                return false;
            }
            oldValue = ol.getMember(key);
            ol.removeMember(key, context, context.strict);
            firePropertyDelete(context, key, oldValue, object, node);
            return true;
        } else if (object instanceof Map<?, ?> map) {
            oldValue = ((Map<String, Object>) map).get(key);
            ((Map<String, Object>) map).remove(key);
            firePropertyDelete(context, key, oldValue, object, node);
            return true;
        }
        // §13.5.1.2: a primitive base is ToObject'd into a temp wrapper, so the
        // delete succeeds — except a string's own non-configurable index/length
        if (object instanceof String s) {
            if ("length".equals(key)) {
                return false;
            }
            int idx = JsArray.parseIndex(key);
            return idx < 0 || idx >= s.length();
        }
        return object instanceof Number || object instanceof Boolean;
    }

    private static void firePropertyDelete(CoreContext context, String name, Object oldValue, Object target, Node node) {
        if (context.root.listener != null) {
            context.root.listener.onBind(BindEvent.propertyDelete(name, oldValue, target, context, node));
        }
    }

    //=== Helper methods ===

    private static Object applyOperator(Object oldValue, TokenType operator, Object operand, CoreContext context) {
        return switch (operator) {
            case PLUS_EQ -> Terms.add(oldValue, operand, context);
            case MINUS_EQ -> Terms.min(oldValue, operand, context);
            case STAR_EQ -> Terms.mul(oldValue, operand, context);
            case SLASH_EQ -> Terms.div(oldValue, operand, context);
            case PERCENT_EQ -> Terms.mod(oldValue, operand, context);
            case STAR_STAR_EQ -> Terms.exp(oldValue, operand, context);
            case GT_GT_EQ -> Terms.bitShiftRight(oldValue, operand, context);
            case LT_LT_EQ -> Terms.bitShiftLeft(oldValue, operand, context);
            case GT_GT_GT_EQ -> Terms.bitShiftRightUnsigned(oldValue, operand, context);
            case AMP_EQ -> Terms.bitAnd(oldValue, operand, context);
            case PIPE_EQ -> Terms.bitOr(oldValue, operand, context);
            case CARET_EQ -> Terms.bitXor(oldValue, operand, context);
            default -> throw new RuntimeException("unexpected operator: " + operator);
        };
    }

    private static boolean isFound(Object result) {
        return result != null && result != Terms.UNDEFINED;
    }

    /** Walks the prototype chain looking for an accessor slot at
     *  {@code name}. Returns the first {@link AccessorSlot} found, or
     *  {@code null} (no accessor in chain — write proceeds as a normal
     *  data put on the receiver). Stops at the first own slot at each
     *  level, even if it's a data slot — matches spec
     *  OrdinarySetWithOwnDescriptor semantics. */
    private static AccessorSlot findAccessorInChain(ObjectLike obj, String name) {
        ObjectLike current = obj;
        while (current != null) {
            PropertySlot s = ownSlot(current, name);
            if (s instanceof AccessorSlot acc) return acc;
            if (s != null) return null; // own data slot — accessor lookup stops here
            current = current.getPrototype();
        }
        return null;
    }

    /** True when {@code start} or something on its prototype chain owns a
     *  slot for {@code name}. The bridge fallback treats a nullish lookup
     *  result as a miss; this tells a genuine miss apart from a slot that
     *  legitimately holds {@code undefined} / {@code null} or a getter that
     *  returned one, so a JS-defined property under a Java member's name
     *  still shadows the Java member. */
    static boolean chainHasSlot(ObjectLike start, String name) {
        for (ObjectLike o = start; o != null; o = o.getPrototype()) {
            if (ownSlot(o, name) != null) return true;
        }
        return false;
    }

    /** Single-signature own-slot lookup across the three slot-bearing
     *  storage shapes ({@link JsObject}, {@link JsArray}, {@link Prototype}).
     *  Returns {@code null} for absent / tombstoned keys and for hosts
     *  without a slot store (raw Maps, Java-bridge objects). Cross-cutting
     *  helper for {@link #findAccessorInChain} and
     *  {@code Object.getOwnPropertyDescriptor}'s accessor-shape probe. */
    static PropertySlot ownSlot(Object obj, String key) {
        if (obj instanceof JsObject jo) return jo.getOwnSlot(key);
        if (obj instanceof JsArray ja) return ja.getOwnSlot(key);
        if (obj instanceof Prototype p) return p.getOwnSlot(key);
        return null;
    }

    private static Object accessViaBridge(Object object, String name, CoreContext context, boolean functionCall) {
        if (context.root.bridge == null) {
            return Terms.UNDEFINED;
        }
        try {
            ExternalAccess ja = object instanceof ExternalAccess ea
                    ? ea : context.root.bridge.forInstance(object);
            if (functionCall) {
                return ja.getMethod(name);
            }
            // a property read that misses is the common case here — every `x.y` on a Java
            // object where y is not a member, and every absent key on a Map, lands on it. It
            // comes back as a value rather than as an exception this catch would discard.
            Object result = ja.getPropertyOrNotFound(name);
            return result == JavaUtils.NOT_FOUND ? Terms.UNDEFINED : result;
        } catch (Exception e) {
            return Terms.UNDEFINED;
        }
    }

}
