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

import io.karatelabs.parser.JsLexer;
import io.karatelabs.parser.JsParser;
import io.karatelabs.parser.Node;
import io.karatelabs.parser.NodeType;
import io.karatelabs.parser.Token;
import io.karatelabs.parser.TokenType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

import static io.karatelabs.parser.TokenType.*;

class Interpreter {

    static final Logger logger = LoggerFactory.getLogger(Interpreter.class);

    static {
        // Build one throwaway stack-exceeded RangeError now: a boundary (Engine.eval,
        // a host call, a vthread base) builds one with whatever stack the host left,
        // and a class init or invokedynamic link that overflows there fails for the
        // life of the JVM. This class loads before any script runs.
        JsErrorException.stackExceeded();
    }

    /**
     * Spec §10.2.1.2 OrdinaryCallBindThis: a regular function called as
     * {@code f()} (no receiver, no {@code f.call(...)}, no {@code new}) gets
     * {@code this = globalThis} in sloppy mode, but {@code this = undefined}
     * under {@code "use strict"} — the callee's strictness ({@code strict})
     * decides, not the caller's.
     * <p>
     * Used by every regular-call dispatch site (FN_CALL_EXPR + tagged
     * template) and by {@link JsFunctionPrototype}'s {@code call}/{@code apply}
     * implementations. The {@code new}-keyword paths handle their own
     * {@code this} binding (newInstance for user fns, callable singleton for
     * built-ins) and don't go through here.
     */
    static Object bindThisForCall(Object receiver, CoreContext context, boolean strict) {
        if (receiver == null || receiver == Terms.UNDEFINED) {
            return strict ? Terms.UNDEFINED : context.root.thisObject;
        }
        return receiver;
    }

    /**
     * Spec §10.2.1.3: an arrow has no {@code this} of its own — it reads the
     * one in scope where it was written. The call frame is seeded from the
     * caller (dynamic chain), which only coincides with the definition site
     * when the arrow is invoked inside the frame that created it, so rebind
     * from the declaring context.
     */
    static void bindArrowThis(CoreContext callContext, JsFunctionNode arrowFn) {
        // Also marks the frame so `arguments` resolves lexically (an arrow has
        // no own `arguments` either — see CoreContext.argumentsForRead).
        callContext.arrowFrame = true;
        if (arrowFn.declaredContext != null) {
            callContext.thisObject = arrowFn.declaredContext.thisObject;
        }
    }

    /**
     * True iff {@code body} (a {@code PROGRAM} or a function {@code BLOCK})
     * opens with a {@code "use strict"} Directive Prologue (ES 11.2.1). The
     * prologue is the leading run of ExpressionStatements consisting of a
     * single string literal; the code is strict iff one of them is the exact
     * source text {@code "use strict"} / {@code 'use strict'} (no escapes,
     * per spec). Scanning stops at the first statement that isn't a lone
     * string literal. Cheap on the hot path: the common "first statement is
     * not a string" case bails after one c.
     */
    static boolean hasUseStrictDirective(Node body) {
        for (int i = 0, n = body.size(); i < n; i++) {
            Node child = body.get(i);
            if (child.isToken()) {
                continue; // structural L_CURLY / R_CURLY / EOF — keep scanning
            }
            if (child.type != NodeType.STATEMENT) {
                return false;
            }
            Token strTok = directiveStringToken(child);
            if (strTok == null) {
                return false; // first non-directive statement ends the prologue
            }
            String raw = strTok.getText();
            if ("\"use strict\"".equals(raw) || "'use strict'".equals(raw)) {
                return true;
            }
            // a different directive (e.g. "use asm") — keep scanning the prologue
        }
        return false;
    }

    /** If {@code stmt} is an expression statement consisting of exactly one
     *  string literal, returns its token; else {@code null}. Shape:
     *  {@code STATEMENT > EXPR_LIST > EXPR > LIT_EXPR > TOKEN(S_STRING|D_STRING)}. */
    private static Token directiveStringToken(Node stmt) {
        if (stmt.size() == 0) {
            return null;
        }
        Node exprList = stmt.getFirst();
        if (exprList.type != NodeType.EXPR_LIST || exprList.size() != 1) {
            return null;
        }
        Node expr = exprList.getFirst();
        if (expr.type != NodeType.EXPR || expr.size() != 1) {
            return null;
        }
        Node lit = expr.getFirst();
        if (lit.type != NodeType.LIT_EXPR || lit.size() != 1) {
            return null;
        }
        Node tok = lit.getFirst();
        if (!tok.isToken()) {
            return null;
        }
        TokenType tt = tok.token.type;
        return (tt == S_STRING || tt == D_STRING) ? tok.token : null;
    }

    /**
     * Loop-iteration safe-point: polls the executing thread's interrupt flag
     * and throws {@link EngineInterruptedException} if set. Called at the top
     * of every loop iteration (while / do-while / for / for-in / for-of) so a
     * runaway script can be terminated via {@link Thread#interrupt()} or
     * {@link java.util.concurrent.Future#cancel(boolean)}. The flag is restored
     * before the throw so callers higher in the stack still observe interrupt
     * status (Java convention).
     */
    static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new EngineInterruptedException();
        }
        // An async activation must also stop when its eval scope has closed:
        // host code can swallow or clear the interrupt, so thread state alone is
        // not enough to fence a stale activation out of a later eval. Gated on
        // the JVM-wide monotonic flag so purely synchronous scripts never even
        // read the thread-local.
        if (AsyncActivation.anyAsync) {
            AsyncActivation activation = AsyncActivation.current();
            if (activation != null && !activation.scope.isOpen()) {
                throw new EngineInterruptedException();
            }
        }
    }

    private static List<Node> fnArgs(Node fnArgs) {
        // less the two paren tokens — an async arrow's single parameter is wrapped in a
        // synthesized FN_DECL_ARGS that has no parens, so the floor matters
        List<Node> list = new ArrayList<>(Math.max(1, fnArgs.size() - 2));
        for (int i = 0, n = fnArgs.size(); i < n; i++) {
            Node fnArg = fnArgs.get(i);
            if (fnArg.type != NodeType.FN_DECL_ARG) {
                continue;
            }
            list.add(fnArg);
        }
        return list;
    }

    @SuppressWarnings("unchecked")
    static Object evalAssign(Node bindings, CoreContext context, BindScope bindScope, Object value, boolean initialized) {
        if (bindings.type == NodeType.LIT_ARRAY || bindings.type == NodeType.LIT_OBJECT) {
            destructurePattern(bindings, context, bindScope, value, initialized);
        } else if (bindScope == null
                && (bindings.type == NodeType.REF_DOT_EXPR || bindings.type == NodeType.REF_BRACKET_EXPR)) {
            // Assignment-target LHS (e.g. for-of `x.attr` / `x[i]`): PutValue so
            // accessor setters fire — not a binding declaration.
            PropertyAccess.set(bindings, context, value);
        } else if (bindings.isToken() && bindings.token.type == IDENT) {
            String name = bindings.getText();
            declareBinding(bindings, name, context, bindScope, value, initialized);
            if (context.root.listener != null) {
                context.root.listener.onBind(BindEvent.declare(name, value, bindScope, context, bindings));
            }
        } else {
            List<Node> varNames = bindings.findChildren(IDENT);
            for (Node varName : varNames) {
                String name = varName.getText();
                context.declare(name, value, toScope(bindScope), initialized, false);
                if (context.root.listener != null) {
                    context.root.listener.onBind(BindEvent.declare(name, value, bindScope, context, bindings));
                }
            }
        }
        return value;
    }

    private static Object evalAssignExpr(Node node, CoreContext context) {
        Node lhs = node.get(0);
        TokenType operator = node.get(1).token.type;
        // ES2021 logical-assignment (||=, &&=, ??=): short-circuit semantics +
        // read-once over the LHS reference (target+key evaluated once in spec
        // order; RHS lazy). All routed through PropertyAccess so the access
        // site resolves identically to the standard compound path.
        if (operator == PIPE_PIPE_EQ || operator == AMP_AMP_EQ || operator == QUES_QUES_EQ) {
            return PropertyAccess.logicalCompound(lhs, context, operator, node.get(2), node);
        }
        if (operator == EQ) {
            if (lhs.type == NodeType.LIT_EXPR) {
                // Destructuring assignment (`[a] = …` / `{a} = …`): per spec
                // §13.15.2 the RHS evaluates first; the pattern's targets are
                // resolved during destructuring, against the RHS value.
                Object value = eval(node.get(2), context);
                if (context.isStopped()) {
                    return value;
                }
                Node pattern = lhs.getFirst();
                if (pattern.type == NodeType.LIT_ARRAY || pattern.type == NodeType.LIT_OBJECT) {
                    destructurePattern(pattern, context, null, value, false);
                } else {
                    evalAssign(pattern, context, BindScope.VAR, value, true);
                }
                return value;
            }
            // §13.15.2: the LHS Reference (base + computed key) evaluates
            // before the RHS expression.
            return PropertyAccess.assign(lhs, context, node.get(2), node);
        }
        return PropertyAccess.compound(lhs, context, operator, node.get(2), node);
    }

    /**
     * Walk a destructuring pattern (LIT_ARRAY or LIT_OBJECT) and bind each leaf
     * target from the corresponding piece of `source`. When `bindScope` is
     * non-null the pattern is a declaration (`var/let/const [a] = ...`) and
     * leaves are declared; when null it is an assignment expression
     * (`[a] = ...`) and leaves are updated / applied via `PropertyAccess.set`.
     * Nested patterns recurse; default values fire only when the corresponding
     * source value is undefined.
     */
    @SuppressWarnings("unchecked")
    private static void destructurePattern(Node pattern, CoreContext context,
                                            BindScope bindScope, Object source, boolean initialized) {
        // Per spec 13.3.3.5: destructuring null/undefined throws TypeError.
        // ArrayBindingPattern calls GetIterator(value); ObjectBindingPattern
        // calls RequireObjectCoercible(value); both fail for null/undefined.
        if (source == null || source == Terms.UNDEFINED) {
            throw JsErrorException.typeError("cannot destructure " + source);
        }
        if (pattern.type == NodeType.LIT_ARRAY) {
            // Array destructuring per spec 13.3.3.5 calls GetIterator(value).
            // Pull through the unified iterator surface — IterUtils throws TypeError
            // for non-iterables (boolean, plain object without @@iterator, etc.).
            JsIterator iter = IterUtils.getIterator(source, context);
            if (context.isStopped()) {
                return;
            }
            int last = pattern.size() - 1;
            // Per spec 13.15.5.3 / 8.5.2: when the pattern finishes with the iterator
            // not yet exhausted (no rest element, or a rest never reached), perform
            // IteratorClose(iterator). A rest element drives next() to done, so close
            // then no-ops. On an abrupt completion (a binding / default expr throws),
            // IteratorClose still runs but the original throw wins.
            boolean abrupt = false;
            try {
                for (int i = 1; i < last; i++) {
                    Node elem = pattern.get(i);
                    Node first = elem.get(0);
                    if (first.isToken() && first.token.type == DOT_DOT_DOT) {
                        JsArray rest = new JsArray();
                        while (iter.hasNext()) {
                            rest.list.add(iter.next());
                        }
                        // an iterator step that threw reads as exhausted: nothing to bind
                        if (!context.isStopped()) {
                            bindTarget(elem.get(1), context, bindScope, rest, initialized);
                        }
                        abrupt = context.isError();
                        break;
                    } else if (first.isToken() && first.token.type == COMMA) {
                        if (iter.hasNext()) iter.next();
                    } else {
                        Object v = Terms.UNDEFINED;
                        if (iter.hasNext()) {
                            Object temp = iter.next();
                            if (temp != Terms.UNDEFINED) {
                                v = temp;
                            }
                        }
                        if (!context.isStopped()) { // as above
                            bindTarget(first, context, bindScope, v, initialized);
                        }
                    }
                    if (context.isStopped()) { // cooperative throw mid-binding
                        abrupt = context.isError();
                        break;
                    }
                }
            } catch (RuntimeException e) {
                iter.close(context, true); // swallows return()'s own error; original wins
                throw e;
            }
            iter.close(context, abrupt);
        } else if (pattern.type == NodeType.LIT_OBJECT) {
            // Use ObjectLike.getMember for property reads — Map.get on JsObject
            // auto-unwraps UNDEFINED → null via Engine.toJava, which would make
            // a present-but-undefined property look like an absent one, and
            // suppress the default-value branch below.
            ObjectLike objSource = (source instanceof ObjectLike) ? (ObjectLike) source : null;
            Map<String, Object> map = (source instanceof Map<?, ?>) ? (Map<String, Object>) source : null;
            Set<String> consumed = new HashSet<>();
            int last = pattern.size() - 1;
            for (int i = 1; i < last; i++) {
                Node elem = pattern.get(i);
                // Parser appends the trailing COMMA as the last child of OBJECT_ELEM
                // for every element except the last — so size includes a phantom slot
                // for inner elements. Trim it before shape-based dispatch below.
                int sz = elem.size();
                if (sz > 0 && elem.get(sz - 1).isToken() && elem.get(sz - 1).token.type == COMMA) {
                    sz--;
                }
                Node keyNode = elem.getFirst();
                TokenType keyType = keyNode.token.type;
                if (keyType == DOT_DOT_DOT) {
                    JsObject rest = new JsObject();
                    Terms.copyDataProperties(rest, source, consumed, context);
                    if (context.isError()) { // cooperative throw in a getter
                        return;
                    }
                    bindTarget(elem.get(1), context, bindScope, rest, initialized);
                    break;
                }
                boolean computed = keyType == L_BRACKET;
                int afterKeyPos = computed ? 3 : 1;
                String key;
                if (computed) {
                    Object keyValue = evalExpr(elem.get(1), context);
                    if (context.isStopped()) { // cooperative throw in the key expression
                        return;
                    }
                    key = Terms.toStringCoerce(keyValue, context);
                    if (context.isStopped()) { // cooperative throw in the key's toString
                        return;
                    }
                } else {
                    key = keyTokenString(keyNode.token);
                }
                consumed.add(key);
                Object v = Terms.UNDEFINED;
                if (source instanceof List || source instanceof String
                        || source instanceof Number || source instanceof Boolean) {
                    // `{length} = 'abc'`, `{0: first} = list`: the ordinary property read, which
                    // tells a null element from an absent one
                    int index = source instanceof List ? JsArray.parseIndex(key) : -1;
                    v = index >= 0 ? PropertyAccess.getByIndex(source, index, false, context, false)
                            : PropertyAccess.getByName(source, key, false, context, false);
                    if (context.isStopped()) {
                        return;
                    }
                } else if (objSource != null) {
                    // The receiver+ctx read fires accessor getters (spec GetV) —
                    // the 1-arg getMember returns null for an AccessorSlot, which
                    // would silently swallow both the getter and anything it
                    // throws. The raw slot value is preserved (UNDEFINED stays
                    // UNDEFINED, unlike Map.get which unwraps via Engine.toJava).
                    // But null is ambiguous: could be "present with explicit null"
                    // or "absent" — disambiguate via Map.containsKey on the own
                    // properties map so default fires only for true absence / undefined.
                    Object temp = objSource.getMember(key, objSource, context);
                    if (context.isError()) { // cooperative throw in a getter
                        return;
                    }
                    if (temp == Terms.UNDEFINED) {
                        // v stays UNDEFINED, default will fire
                    } else if (temp == null) {
                        if (map != null && map.containsKey(key)) v = null;
                        // else absent, v stays UNDEFINED, default fires
                    } else {
                        v = temp;
                    }
                } else if (map != null && map.containsKey(key)) {
                    Object temp = map.get(key);
                    if (temp != Terms.UNDEFINED) {
                        v = temp;
                    }
                }
                if (!computed && sz < 3) {
                    // shorthand {foo}
                    bindLeaf(keyNode, key, context, bindScope, v, initialized);
                } else if (!computed && sz == 3 && elem.get(1).token.type == EQ) {
                    // shorthand with default {foo = default}
                    if (v == Terms.UNDEFINED) {
                        v = evalExpr(elem.get(2), context);
                        if (context.isStopped()) { // nothing to bind
                            return;
                        }
                        inferName(v, elem.get(2), keyNode);
                    }
                    bindLeaf(keyNode, key, context, bindScope, v, initialized);
                } else {
                    // keyed: {foo: target} or {foo: target = default} or {[k]: target}
                    bindTarget(elem.get(afterKeyPos + 1), context, bindScope, v, initialized);
                }
                if (context.isStopped()) { // cooperative throw mid-binding (default expr / setter)
                    return;
                }
            }
        }
    }

    /**
     * Bind `value` to one destructuring target node. The target may be an
     * IDENT reference, a property reference (o.x / o[i], assignment mode only),
     * a nested array / object pattern, or any of those wrapped in a
     * default-value `ASSIGN_EXPR` layer that fires only when `value` is
     * undefined.
     */
    private static void bindTarget(Node target, CoreContext context,
                                    BindScope bindScope, Object value, boolean initialized) {
        Node node = target;
        if (node.type == NodeType.EXPR) {
            node = node.getFirst();
        }
        if (node.type == NodeType.ASSIGN_EXPR) {
            Node defaultNode = node.getLast();
            node = node.getFirst();
            if (value == Terms.UNDEFINED) {
                value = evalExpr(defaultNode, context);
                if (context.isStopped()) { // nothing to bind, or to destructure further
                    return;
                }
                if (node.type == NodeType.REF_EXPR || node.isToken()) {
                    inferName(value, defaultNode, node);
                }
            }
        }
        Node inner = node;
        if (node.type == NodeType.LIT_EXPR) {
            inner = node.getFirst();
        }
        if (inner.type == NodeType.LIT_ARRAY || inner.type == NodeType.LIT_OBJECT) {
            destructurePattern(inner, context, bindScope, value, initialized);
        } else if (node.type == NodeType.REF_EXPR) {
            bindLeaf(node, node.getText(), context, bindScope, value, initialized);
        } else if (node.type == NodeType.REF_DOT_EXPR || node.type == NodeType.REF_BRACKET_EXPR) {
            PropertyAccess.set(node, context, value, null);
        } else if (node.isToken() && node.token.type == IDENT) {
            bindLeaf(node, node.getText(), context, bindScope, value, initialized);
        }
    }

    private static void bindLeaf(Node node, String name, CoreContext context,
                                  BindScope bindScope, Object value, boolean initialized) {
        if (bindScope != null) {
            declareBinding(node, name, context, bindScope, value, initialized);
            if (context.root.listener != null) {
                context.root.listener.onBind(BindEvent.declare(name, value, bindScope, context, node));
            }
        } else {
            context.update(name, value, node);
        }
    }

    /** Declaration write, slot-aware: a binding IDENT annotated by SlotTable
     *  (scope-confined let/const — vars and body-top lets route by name inside
     *  CoreContext.declare instead) writes its frame slot directly, with the
     *  same name inference declare() applies. Callers fire the declare
     *  BindEvent themselves, identically for both storage paths. */
    private static void declareBinding(Node node, String name, CoreContext context,
                                       BindScope bindScope, Object value, boolean initialized) {
        int slot = node.slot;
        if (slot >= 0 && context.frame != null && bindScope != null) {
            context.frame[slot] = initialized ? value : SlotTable.TDZ;
            return;
        }
        context.declare(name, value, toScope(bindScope), initialized, false);
    }

    private static Object evalBlock(Node node, CoreContext context) {
        context.enterScope(ContextScope.BLOCK, node);
        context.event(EventType.CONTEXT_ENTER, node);
        instantiateLexicalScope(node, context);
        // Hoist function declarations before any statement runs so earlier
        // statements can still reference them. Re-running the FN_EXPR in normal
        // flow would replace the hoisted binding with a fresh JsFunctionNode and
        // drop any property assignments made on the hoisted function (e.g.
        // foo.prototype = X before function foo(){}); the loop below skips them.
        hoistFunctionDeclarations(node, context);
        Object blockResult = Terms.UNDEFINED;
        try {
            for (int i = 0, n = node.size(); i < n; i++) {
                Node child = node.get(i);
                if (child.type == NodeType.STATEMENT) {
                    // Function decls produce an empty completion per spec; skip
                    // here (they were already pre-bound by hoistFunctionDeclarations
                    // above) so blockResult continues to track the previous value.
                    if (isFunctionDeclarationStatement(child)) {
                        continue;
                    }
                    blockResult = eval(child, context);
                    if (context.isStopped()) {
                        break;
                    }
                }
            }
        } finally {
            context.event(EventType.CONTEXT_EXIT, node);
            context.exitScope();
        }
        // errors would be handled by caller
        return context.isStopped() ? context.getReturnValue() : blockResult;
    }

    private static Object evalBreakStmt(Node node, CoreContext context) {
        return context.stopAndBreak(node.size() > 1 ? node.get(1).getText() : null);
    }

    private static Object evalContinueStmt(Node node, CoreContext context) {
        return context.stopAndContinue(node.size() > 1 ? node.get(1).getText() : null);
    }

    private static Object evalLabelledStmt(Node node, CoreContext context) {
        Object result = eval(node.get(2), context);
        // A labelled break aimed at a loop or switch was already consumed there; what reaches
        // here is one aimed at a labelled statement of any other kind (`foo: { break foo }`).
        if (context.isBreaking() && node.getFirst().getText().equals(context.getExitLabel())) {
            context.reset();
        }
        return result;
    }

    /**
     * Does a pending BREAK / CONTINUE belong to this loop (or switch)? Unlabelled always does —
     * that is the innermost-enclosing rule, and the null check keeps the unlabelled path free of
     * any tree walking. A labelled one does only when the label is one of the statement's own.
     */
    private static boolean targetsStatement(CoreContext context, Node node) {
        String label = context.getExitLabel();
        return label == null || hasLabel(node, label);
    }

    /**
     * The labels a statement carries live on the LABELLED_STMT ancestors above it, one
     * STATEMENT wrapper apart; labels stack, so {@code a: b: for (…)} answers to both.
     */
    private static boolean hasLabel(Node node, String label) {
        Node parent = node.getParent();
        while (parent != null && parent.type == NodeType.STATEMENT) {
            parent = parent.getParent();
            if (parent == null || parent.type != NodeType.LABELLED_STMT) {
                return false;
            }
            if (label.equals(parent.getFirst().getText())) {
                return true;
            }
            parent = parent.getParent();
        }
        return false;
    }

    private static Object evalDeleteExpr(Node node, CoreContext context) {
        return PropertyAccess.delete(node.get(1).getFirst(), context);
    }

    private static Object evalExpr(Node node, CoreContext context) {
        node = node.getFirst();
        context.event(EventType.EXPRESSION_ENTER, node);
        try {
            Object result = eval(node, context);
            if (context.root.listener != null) {
                context.event(EventType.EXPRESSION_EXIT, node);
            }
            return result;
        } catch (Exception e) {
            if (context.root.listener != null) {
                Event event = new Event(EventType.EXPRESSION_EXIT, context, node);
                ExitResult exitResult = context.root.listener.onError(event, e);
                if (exitResult != null && exitResult.ignoreError) {
                    return exitResult.returnValue;
                }
            }
            throw e;
        }
    }

    private static Object evalExprList(Node node, CoreContext context) {
        Object result = null;
        for (int i = 0, n = node.size(); i < n; i++) {
            Node child = node.get(i);
            if (child.type == NodeType.EXPR) {
                result = eval(child, context);
                if (context.isStopped()) { // `(f(), g())`: g does not run when f threw
                    break;
                }
            }
        }
        return result;
    }

    // Converts the SHORT_CIRCUITED sentinel back to UNDEFINED at the chain root.
    // Inner chain steps see SHORT_CIRCUITED and propagate; only the outermost step
    // in an optional chain — the chain root — surfaces UNDEFINED to the rest of the program.
    private static Object chainStepResult(Object result, Node node) {
        if (result == PropertyAccess.SHORT_CIRCUITED && PropertyAccess.isChainRoot(node)) {
            return Terms.UNDEFINED;
        }
        return result;
    }

    private static Object evalFnCall(Node node, CoreContext context, boolean newKeyword) {
        Node fnArgsNode;
        if (newKeyword) {
            node = node.getFirst();
            // `new X` with no argument list: X is any member expression (`new a.B`, `new (C)`)
            if (node.type != NodeType.FN_CALL_EXPR) {
                fnArgsNode = null;
            } else {
                fnArgsNode = node.get(2);
                node = node.getFirst();
            }
        } else {
            fnArgsNode = node.get(2);
            node = node.getFirst();
        }
        if (node.type == NodeType.SUPER_EXPR) {
            return evalSuperCall(fnArgsNode, context);
        }
        Object o = PropertyAccess.getCallable(node, context);
        Object receiver = context.callReceiver; // consume immediately (see field contract)
        // a callee that completed abruptly is not a value to call, or to say is not a function
        if (context.isStopped()) return Terms.UNDEFINED;
        if (o == PropertyAccess.SHORT_CIRCUITED) return PropertyAccess.SHORT_CIRCUITED;
        // A Java type reached by value rather than by name (`new (Java.type('x'))()`,
        // `new (cond ? A : B)()`) arrives as the raw ExternalAccess; the named paths
        // in PropertyAccess already wrap it, so wrap here too.
        if (newKeyword && context.root.bridge != null && o instanceof ExternalAccess ea
                && ea.getJavaValue() instanceof Class) {
            o = PropertyAccess.externalConstructor(ea);
        }
        return invokeCallable(o, receiver, fnArgsNode, newKeyword, node, context);
    }

    // Handles `a?.(args)` shape: REF_DOT_EXPR[base, FN_CALL_EXPR[?., (, args, )]].
    // Per spec the chain head is the base (must be evaluated once); if nullish,
    // short-circuit the entire call without evaluating the args. Goes through
    // getCallable so a method-reference base (`a.b?.()`) keeps `a` as receiver.
    private static Object evalOptionalCall(Node node, CoreContext context) {
        Object o = PropertyAccess.getCallable(node.getFirst(), context);
        Object receiver = context.callReceiver; // consume immediately (see field contract)
        // a callee that completed abruptly is not a value to call, or to say is not a function
        if (context.isStopped()) return Terms.UNDEFINED;
        if (o == PropertyAccess.SHORT_CIRCUITED) return PropertyAccess.SHORT_CIRCUITED;
        if (o == null || o == Terms.UNDEFINED) return PropertyAccess.SHORT_CIRCUITED;
        Node callExpr = node.get(1); // FN_CALL_EXPR -> [?., (, FN_CALL_ARGS, )]
        Node fnArgsNode = callExpr.get(2);
        return invokeCallable(o, receiver, fnArgsNode, false, node.getFirst(), context);
    }

    private static Object invokeCallable(Object o, Object receiver, Node fnArgsNode,
                                          boolean newKeyword, Node node, CoreContext context) {
        if (o instanceof JsCallable callable) {
            if (newKeyword && !callable.isConstructable()) {
                throw JsErrorException.typeError(node.getTextIncludingWhitespace() + " is not a constructor");
            }
            if (!newKeyword && callable instanceof JsFunctionNode cf && cf.isClassConstructor) {
                String n = cf.name == null || cf.name.isEmpty() ? "" : cf.name + " ";
                throw JsErrorException.typeError("Class constructor " + n + "cannot be invoked without 'new'");
            }
            Object[] args = evalCallArgs(fnArgsNode, context);
            // An argument that threw means there is no call to make. evalSuperCall already does
            // this; every other call site did not, so `f(mustSucceed())` invoked f anyway.
            if (context.isStopped()) {
                return Terms.UNDEFINED;
            }
            if (callable.isExternal()) {
                marshalExternalArgs(args);
            }
            CoreContext callContext;
            ObjectLike newInstance = null;
            Object result;
            // For user-defined functions, create full function context with closure info
            if (callable instanceof JsFunctionNode jsFunc) {
                callContext = new CoreContext(context, node, args, jsFunc.declaredContext, jsFunc.capturedBindings);
                callContext.strict = jsFunc.strict;
                // needed before bindArgsAndExecute would set it: the instance-field
                // initializers below run first and may reference private names
                callContext.privateEnv = jsFunc.privateEnv;
                // Thread the active function for `super` resolution: a non-arrow
                // call is its own active function; an arrow inherits the method
                // it was defined in (from its declaring context).
                callContext.activeFunction = jsFunc.arrow
                        ? (jsFunc.declaredContext != null ? jsFunc.declaredContext.activeFunction : null)
                        : jsFunc;
                if (newKeyword) {
                    callContext.callInfo = new CallInfo(true, callable);
                    newInstance = allocateInstance(jsFunc);
                    Object proto = jsFunc.getMember("prototype");
                    if (proto instanceof ObjectLike protoObj) {
                        setInstancePrototype(newInstance, protoObj);
                    }
                    callContext.thisObject = newInstance;
                    // A `class X extends Y {}` with no explicit constructor runs
                    // the implicit `constructor(...args) { super(...args); }`.
                    if (jsFunc.isDefaultDerivedConstructor) {
                        runSuperConstructor(jsFunc, newInstance, args, callContext);
                        runInstanceFieldInitializers(jsFunc, newInstance, callContext); // after super
                    } else if (!jsFunc.isDerivedConstructor) {
                        // base class: fields init before the constructor body runs.
                        // (derived classes with an explicit constructor init their
                        // fields right after super() returns — see evalSuperCall.)
                        runInstanceFieldInitializers(jsFunc, newInstance, callContext);
                    }
                } else if (!jsFunc.arrow) {
                    // Regular functions get their own 'this'; arrow functions inherit from
                    // parent. Sloppy fns substitute null/undefined → globalThis; strict
                    // fns keep undefined (the helper decides on jsFunc.strict).
                    callContext.thisObject = bindThisForCall(receiver, context, jsFunc.strict);
                } else {
                    bindArrowThis(callContext, jsFunc);
                }
                callContext.event(EventType.CONTEXT_ENTER, node);
                // bindArgsAndExecute handles error propagation internally
                result = jsFunc.bindArgsAndExecute(callContext, context, args);
            } else {
                // For built-in callables, create function context with args for event tracking
                callContext = new CoreContext(context, node, args);
                if (newKeyword) {
                    callContext.callInfo = new CallInfo(true, callable);
                    // Built-in constructors handle their own construction
                    callContext.thisObject = callable;
                } else {
                    callContext.thisObject = bindThisForCall(receiver, context, false);
                }
                callContext.event(EventType.CONTEXT_ENTER, node);
                result = call(callable, callContext, args);
                // Post-host-return fence: host code may have swallowed the
                // interrupt, so re-test scope closure before anything else runs.
                if (AsyncActivation.anyAsync) {
                    AsyncSupport.hostReturnFence();
                }
                // Propagate exit state from built-in calls
                context.updateFrom(callContext);
            }
            if (newKeyword && newInstance != null) {
                // Return the new instance unless constructor explicitly returns an object
                if (!(result instanceof ObjectLike)) {
                    result = newInstance;
                }
            }
            return result;
        } else {
            throw JsErrorException.notAFunction(node);
        }
    }

    // Handles NEW_EXPR dispatch. Most operand shapes go through evalFnCall's
    // newKeyword path. FN_TAGGED_TEMPLATE_EXPR is special: per spec the tagged
    // template is itself a MemberExpression whose evaluation is the function
    // result, and `new` applies to that result with no arguments.
    private static Object evalNewExpr(Node node, CoreContext context) {
        // NEW_EXPR -> [NEW, EXPR -> [<operand>]]; evalFnCall expects the EXPR wrapper.
        Node exprWrap = node.get(1);
        Node operand = exprWrap.getFirst();
        if (operand.type != NodeType.FN_TAGGED_TEMPLATE_EXPR) {
            return evalFnCall(exprWrap, context, true);
        }
        // Per spec, `new tag`x`` applies new to the result of the tagged template
        // invocation, not to the tag itself. Evaluate the tagged template, then
        // construct the result with no args. (`new tag`x`()` parses as FN_CALL_EXPR
        // wrapping FN_TAGGED_TEMPLATE_EXPR and goes through the default path above.)
        Object callable = evalFnTaggedTemplate(operand, context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        if (!(callable instanceof JsCallable c) || !c.isConstructable()) {
            throw JsErrorException.typeError(operand.getTextIncludingWhitespace() + " is not a constructor");
        }
        return invokeAsConstructor(c, new Object[0], operand, context);
    }

    /**
     * Construct {@code callable} as if invoked via {@code new}. Used by
     * {@code Reflect.construct} which has no syntactic Node to thread through;
     * the engine creates a synthetic placeholder so event tracing has something
     * to attach to. Throws TypeError if the target is not constructable.
     */
    static Object constructFromHost(JsCallable callable, Object[] args, CoreContext context) {
        if (!callable.isConstructable()) {
            throw JsErrorException.typeError("target is not a constructor");
        }
        return invokeAsConstructor(callable, args, new Node(NodeType.NEW_EXPR), context);
    }

    /** Every call the engine places to a callable on a script's behalf: a host function goes through the
     *  engine's {@link HostCallInterceptor} when one is set, and its return is where an activation whose
     *  eval ended while it was in the call stops ({@link AsyncSupport#hostReturnFence}). */
    static Object call(JsCallable callable, Context context, Object[] args) {
        HostCallInterceptor hostCalls = context instanceof CoreContext cc ? cc.root.hostCalls : hostCalls(context);
        if ((hostCalls != null || AsyncActivation.anyAsync) && callable.isExternal()) {
            Object result = hostCalls != null && callable instanceof JavaCallable fn
                    ? hostCalls.call(fn, context, args) : callable.call(context, args);
            if (AsyncActivation.anyAsync) {
                AsyncSupport.hostReturnFence();
            }
            return result;
        }
        return callable.call(context, args);
    }

    private static HostCallInterceptor hostCalls(Context context) {
        if (context instanceof ContextRoot root) {
            return root.hostCalls;
        }
        Engine engine = Engine.current();
        return engine == null ? null : engine.root().hostCalls;
    }

    /**
     * JS → Java argument marshalling at the boundary, applied in place before
     * any external callable (Java method, Java constructor) sees the array:
     * undefined → null, and JsValue wrappers (JsDate, JsUint8Array) unwrap
     * via getJavaValue(). JsPrimitive is left alone so the String / Number /
     * Boolean constructors still receive their boxed argument.
     */
    static void marshalExternalArgs(Object[] args) {
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg == Terms.UNDEFINED) {
                args[i] = null;
            } else if (arg instanceof JsValue jv && !(arg instanceof JsPrimitive)) {
                args[i] = jv.getJavaValue();
            }
        }
    }

    private static Object invokeAsConstructor(JsCallable callable, Object[] args, Node node, CoreContext context) {
        if (callable.isExternal()) {
            marshalExternalArgs(args);
        }
        CoreContext callContext;
        ObjectLike newInstance = null;
        Object result;
        if (callable instanceof JsFunctionNode jsFunc) {
            callContext = new CoreContext(context, node, args, jsFunc.declaredContext, jsFunc.capturedBindings);
            callContext.strict = jsFunc.strict;
            callContext.callInfo = new CallInfo(true, callable);
            callContext.privateEnv = jsFunc.privateEnv;
            callContext.activeFunction = jsFunc;
            newInstance = allocateInstance(jsFunc);
            Object proto = jsFunc.getMember("prototype");
            if (proto instanceof ObjectLike protoObj) {
                setInstancePrototype(newInstance, protoObj);
            }
            callContext.thisObject = newInstance;
            // Same construction sequence as the syntactic `new` path in
            // invokeCallable — without this, Reflect.construct on a derived
            // class skipped the super() chain and field initializers, so an
            // exotic subclass came back allocated but empty.
            if (jsFunc.isDefaultDerivedConstructor) {
                runSuperConstructor(jsFunc, newInstance, args, callContext);
                runInstanceFieldInitializers(jsFunc, newInstance, callContext);
            } else if (!jsFunc.isDerivedConstructor) {
                runInstanceFieldInitializers(jsFunc, newInstance, callContext);
            }
            callContext.event(EventType.CONTEXT_ENTER, node);
            result = jsFunc.bindArgsAndExecute(callContext, context, args);
        } else {
            callContext = new CoreContext(context, node, args);
            callContext.callInfo = new CallInfo(true, callable);
            callContext.thisObject = callable;
            callContext.event(EventType.CONTEXT_ENTER, node);
            result = call(callable, callContext, args);
            if (AsyncActivation.anyAsync) {
                AsyncSupport.hostReturnFence();
            }
            context.updateFrom(callContext);
        }
        if (newInstance != null && !(result instanceof ObjectLike)) {
            result = newInstance;
        }
        return result;
    }

    // Tagged template: tag`abc ${x} def` invokes tag(strings, x, ...) where
    // strings is a JsArray of the cooked string segments with a .raw property
    // holding a parallel array of the un-escaped source segments.
    // Node shape: FN_TAGGED_TEMPLATE_EXPR -> [<callable_expr>, LIT_TEMPLATE]
    private static Object evalFnTaggedTemplate(Node node, CoreContext context) {
        Node callableNode = node.get(0);
        Node tpl = node.get(1);
        // §13.3.11.1: the tag evaluates before the substitutions
        Object o = PropertyAccess.getCallable(callableNode, context);
        Object receiver = context.callReceiver; // consume immediately (see field contract)
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        // Walk LIT_TEMPLATE children to recover paired cooked/raw segments and
        // substitution expressions. For N expressions there are always N+1
        // string slots (possibly empty).
        JsArray cooked = new JsArray();
        JsArray raw = new JsArray();
        List<Object> substitutions = new ArrayList<>();
        StringBuilder cookedAccum = new StringBuilder();
        StringBuilder rawAccum = new StringBuilder();
        for (int i = 0, n = tpl.size(); i < n; i++) {
            Node child = tpl.get(i);
            if (child.isToken()) {
                TokenType tt = child.token.type;
                if (tt == T_STRING) {
                    String text = child.token.getText();
                    rawAccum.append(text);
                    cookedAccum.append(unescapeString(text));
                } else if (tt == DOLLAR_L_CURLY) {
                    cooked.add(cookedAccum.toString());
                    raw.add(rawAccum.toString());
                    cookedAccum.setLength(0);
                    rawAccum.setLength(0);
                }
                // BACKTICK, R_CURLY: ignore
            } else if (child.type == NodeType.EXPR) {
                Object value = eval(child, context);
                if (context.isStopped()) {
                    return Terms.UNDEFINED;
                }
                substitutions.add(value);
            }
        }
        // Final trailing segment (always present, possibly empty)
        cooked.add(cookedAccum.toString());
        raw.add(rawAccum.toString());
        cooked.putMember("raw", raw);

        if (!(o instanceof JsCallable callable)) {
            throw JsErrorException.notAFunction(callableNode);
        }
        Object[] args = new Object[substitutions.size() + 1];
        args[0] = cooked;
        for (int i = 0; i < substitutions.size(); i++) {
            args[i + 1] = substitutions.get(i);
        }
        if (callable.isExternal()) {
            marshalExternalArgs(args);
        }
        CoreContext callContext;
        Object result;
        if (callable instanceof JsFunctionNode jsFunc) {
            callContext = new CoreContext(context, node, args, jsFunc.declaredContext, jsFunc.capturedBindings);
            callContext.strict = jsFunc.strict;
            if (!jsFunc.arrow) {
                callContext.thisObject = bindThisForCall(receiver, context, jsFunc.strict);
            } else {
                bindArrowThis(callContext, jsFunc);
            }
            callContext.event(EventType.CONTEXT_ENTER, node);
            result = jsFunc.bindArgsAndExecute(callContext, context, args);
        } else {
            callContext = new CoreContext(context, node, args);
            callContext.thisObject = bindThisForCall(receiver, context, false);
            callContext.event(EventType.CONTEXT_ENTER, node);
            result = call(callable, callContext, args);
            context.updateFrom(callContext);
        }
        return result;
    }

    // Pre-walk parent's STATEMENT children for function declarations
    // (FN_EXPR with leading `function` keyword + IDENT name) and bind each name
    // before any statement runs. Re-evaluation when the declaration is reached in
    // normal flow re-binds to a fresh JsFunctionNode with the same captures —
    // functionally equivalent, just a small extra allocation per declaration.
    /** Instantiate a scope's let / const / class bindings in their temporal
     *  dead zone on entry (BLOCK, FOR_STMT head, SWITCH_STMT CaseBlock) — see
     *  {@link LexicalScope}. Re-entry (a loop iteration) re-arms them. The
     *  common no-declarations case is one volatile read and a compare. */
    private static void instantiateLexicalScope(Node node, CoreContext context) {
        Object m = node.meta;
        LexicalScope ls = m instanceof LexicalScope l ? l : LexicalScope.of(node);
        if (ls != LexicalScope.NONE) {
            ls.instantiate(context);
        }
    }

    static void hoistFunctionDeclarations(Node parent, CoreContext context) {
        for (int i = 0, n = parent.size(); i < n; i++) {
            Node child = parent.get(i);
            if (isFunctionDeclarationStatement(child)) {
                evalFnExpr(child.getFirst(), context, true);
            }
        }
    }

    /**
     * True if {@code stmt} is a {@code STATEMENT} wrapping a named {@code FN_EXPR}
     * (i.e., a {@code function name(){}} declaration at statement position). Used
     * by both the hoisting pre-pass and the main eval loop to skip re-evaluation
     * — running the FN_EXPR twice would replace the hoisted binding with a fresh
     * {@link JsFunctionNode}, dropping any property assignments made on the
     * hoisted function before its lexical position (e.g. {@code foo.prototype = X}
     * before {@code function foo(){}}).
     */
    private static boolean isFunctionDeclarationStatement(Node stmt) {
        if (stmt.type != NodeType.STATEMENT) {
            return false;
        }
        // Memoized in Node.slot, which SlotTable assigns to identifier nodes
        // only — a STATEMENT node never carries a frame slot, so the field is
        // free here: -1 unknown, 1 yes, 0 no. Benign race per the Node class
        // doc (every thread computes the same value). The probe used to run
        // twice per statement per block ENTRY (hoisting pre-pass + main
        // loop), which profiled at ~7% of CPU on call-heavy workloads.
        short memo = stmt.slot;
        if (memo >= 0) {
            return memo == 1;
        }
        boolean result = computeFunctionDeclarationStatement(stmt);
        stmt.slot = result ? (short) 1 : (short) 0;
        return result;
    }

    private static boolean computeFunctionDeclarationStatement(Node stmt) {
        if (stmt.size() == 0) {
            return false;
        }
        Node first = stmt.getFirst();
        if (first.type != NodeType.FN_EXPR || first.size() < 2) {
            return false;
        }
        int nameIndex = fnNameOrArgsIndex(first);
        if (first.size() <= nameIndex) {
            return false;
        }
        Node second = first.get(nameIndex);
        return second.token != null && second.token.type == IDENT;
    }

    /**
     * Index of the {@code function} keyword within an {@code FN_EXPR} — 1 rather than 0
     * for `async function`, where the contextual `async` identifier precedes it.
     */
    private static int fnKeywordIndex(Node fnExpr) {
        return fnExpr.getFirst().token.type == FUNCTION ? 0 : 1;
    }

    /** Index of the optional name (or, for an anonymous form, the parameter
     *  list) within an {@code FN_EXPR}: past the {@code function} keyword and
     *  past the {@code *} of a generator. */
    private static int fnNameOrArgsIndex(Node fnExpr) {
        int i = fnKeywordIndex(fnExpr) + 1;
        Node child = fnExpr.get(i);
        if (child.token != null && child.token.type == TokenType.STAR) {
            return i + 1;
        }
        return i;
    }

    private static Object evalFnExpr(Node node, CoreContext context) {
        return evalFnExpr(node, context, false);
    }

    /** {@code declaration}: statement position, so the name is bound in the enclosing
     *  scope (the caller hoists). A named function <i>expression</i> binds its name in a
     *  scope of its own that only the function's body sees (§15.2.5), immutably. */
    private static Object evalFnExpr(Node node, CoreContext context, boolean declaration) {
        // Shorthand method syntax ({foo() {...}}) produces an FN_EXPR whose
        // first child is FN_DECL_ARGS (no leading `function` keyword / name).
        if (node.getFirst().type == NodeType.FN_DECL_ARGS) {
            return new JsFunctionNode(false, node, fnArgs(node.getFirst()), node.getLast(), context);
        }
        int i = fnNameOrArgsIndex(node);
        if (node.get(i).token.type != IDENT) {
            return new JsFunctionNode(false, node, fnArgs(node.get(i)), node.getLast(), context);
        }
        String name = node.get(i).getText();
        if (declaration) {
            JsFunctionNode fn = new JsFunctionNode(false, node, fnArgs(node.get(i + 1)), node.getLast(), context);
            context.put(name, fn);
            return fn;
        }
        CoreContext fnScope = new CoreContext(context.root, context, context.depth, node, ContextScope.BLOCK, null);
        JsFunctionNode fn = new JsFunctionNode(node, fnArgs(node.get(i + 1)), node.getLast(), fnScope, name);
        fnScope.declare(name, fn, BindScope.FUNCTION, true);
        return fn;
    }

    private static Object evalFnArrowExpr(Node node, CoreContext context) {
        List<Node> argNodes;
        // `x => ...` keeps its single parameter as the node's own first child; every
        // other form — including every async arrow — carries an FN_DECL_ARGS.
        Node first = node.async ? node.get(1) : node.getFirst();
        if (first.type == NodeType.FN_DECL_ARGS) {
            argNodes = fnArgs(first);
        } else {
            argNodes = Collections.singletonList(node);
        }
        return new JsFunctionNode(true, node, argNodes, node.getLast(), context);
    }

    // ES6 class — desugared at eval time onto the existing constructor-function
    // + prototype machinery (no AST rewrite). The class evaluates to a
    // constructor JsFunctionNode whose .prototype holds the instance methods;
    // static methods/accessors are installed on the constructor itself. Class
    // bodies are always strict (spec §15.7). Phase 2: `extends` links both the
    // instance prototype chain and the constructor [[Prototype]] (for statics +
    // super(...)); `super(...)` / `super.m()` resolve via the method's
    // [[HomeObject]] and the active-function seam. Fields remain Phase 3.
    //
    // Name bindings, per ClassDefinitionEvaluation (§15.7.14) and
    // BindingClassDeclarationEvaluation: a named class gets its own scope holding
    // an immutable inner binding of the name — uninitialized while the heritage
    // evaluates (`class C extends C {}` is a ReferenceError), initialized before
    // the static elements run, and captured by every method. A class DECLARATION
    // additionally initializes its let-like binding in the enclosing scope once the
    // definition completes; LexicalScope created that binding in its TDZ when the
    // scope was entered, so a use before the declaration throws. A class
    // expression's name never leaks into the enclosing scope.
    private static Object evalClassExpr(Node node, CoreContext context) {
        String className = null;
        if (node.size() > 1 && node.get(1).token != null && node.get(1).token.type == IDENT) {
            className = node.get(1).getText();
        }
        if (className == null) {
            return evalClassDefinition(node, context, null, null);
        }
        context.enterScope(ContextScope.BLOCK, node);
        Object result;
        try {
            context.declareUninitialized(className, BindScope.CONST);
            BindingSlot inner = context.bindings.getSlot(className);
            result = evalClassDefinition(node, context, className, inner);
        } finally {
            context.exitScope();
        }
        Node parent = node.getParent();
        if (parent != null && parent.type == NodeType.STATEMENT && result instanceof JsFunctionNode
                && !context.isStopped()) {
            context.declare(className, result, BindScope.LET, true);
        }
        return result;
    }

    private static Object evalClassDefinition(Node node, CoreContext context, String className,
                                              BindingSlot innerBinding) {
        // heritage: `extends <expr>` — the EXPR follows the EXTENDS token.
        boolean hasExtends = false;
        Object parentValue = null;
        for (int i = 0, n = node.size(); i < n; i++) {
            Node child = node.get(i);
            if (child.token != null && child.token.type == EXTENDS) {
                hasExtends = true;
                parentValue = eval(node.get(i + 1), context);
                break;
            }
        }
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        ObjectLike parentCtor = null;
        if (hasExtends && parentValue != null && parentValue != Terms.UNDEFINED) {
            if (!(parentValue instanceof JsCallable pc) || !pc.isConstructable() || !(parentValue instanceof ObjectLike)) {
                throw JsErrorException.typeError("Class extends value is not a constructor or null");
            }
            parentCtor = (ObjectLike) parentValue;
        }
        Node ctorFnExpr = null;
        List<ClassMember> members = new ArrayList<>();
        for (int i = 0, n = node.size(); i < n; i++) {
            Node child = node.get(i);
            if (child.type == NodeType.CLASS_STATIC_BLOCK) {
                // rides the member list so it interleaves with the static field
                // initializers in source order
                ClassMember block = new ClassMember();
                block.isStatic = true;
                block.staticBlock = child;
                members.add(block);
                continue;
            }
            if (child.type != NodeType.CLASS_METHOD) {
                continue; // CLASS / EXTENDS / name / heritage EXPR / braces / semicolons
            }
            ClassMember cm = analyzeClassMember(child);
            if (!cm.isField && !cm.isStatic && !cm.isAccessor && "constructor".equals(cm.simpleKey)) {
                ctorFnExpr = cm.fnExpr;
            } else {
                members.add(cm);
            }
        }
        // ES2022 PrivateEnvironment — one fresh set of private-name identities per
        // class EVALUATION, so `#x` in two classes (or in two evaluations of the same
        // class expression) never resolve to the same slot. Installed on the shared
        // context only for the span that builds the members: every JsFunctionNode
        // created here captures it eagerly, so restoring it afterwards is safe.
        PrivateEnv savedPrivateEnv = context.privateEnv;
        PrivateEnv classPrivateEnv = declarePrivateNames(members, savedPrivateEnv);
        if (classPrivateEnv != null) {
            context.privateEnv = classPrivateEnv;
        }
        try {
            JsFunctionNode ctor;
            if (ctorFnExpr != null) {
                ctor = new JsFunctionNode(false, ctorFnExpr, fnArgs(ctorFnExpr.getFirst()),
                        ctorFnExpr.getLast(), context, true);
            } else {
                // synthesize the implicit constructor — empty body. For a derived
                // class it acts as `constructor(...args) { super(...args); }`; the
                // super-forward runs at construction time (isDefaultDerivedConstructor).
                ctor = new JsFunctionNode(false, node, Collections.emptyList(),
                        new Node(NodeType.BLOCK), context, true);
            }
            ctor.name = className == null ? "" : className;
            ctor.isClassConstructor = true;
            if (hasExtends) {
                ctor.isDerivedConstructor = true;
                ctor.isDefaultDerivedConstructor = ctorFnExpr == null;
            }
            JsObject proto = ctor.getFunctionPrototype();
            // getFunctionPrototype installs `constructor` as enumerable (the ES5
            // function default); for a class it must be non-enumerable + writable +
            // configurable (spec §15.7) so it doesn't leak into for-in over instances.
            proto.defineOwn("constructor", ctor, (byte) (PropertySlot.WRITABLE | PropertySlot.CONFIGURABLE));
            if (hasExtends) {
                if (parentCtor != null) {
                    ctor.setPrototype(parentCtor); // static inheritance + super(...) target
                    ctor.baseBuiltinCtor = parentCtor instanceof JsFunctionNode parentFn
                            ? parentFn.baseBuiltinCtor
                            : exoticBaseBuiltin(parentCtor);
                    Object parentProto = parentCtor.getMember("prototype");
                    proto.setPrototype(parentProto instanceof ObjectLike pp ? pp : null);
                } else {
                    proto.setPrototype(null); // `extends null` — null instance prototype chain
                }
            }
            ctor.homeObject = proto; // [[HomeObject]] for super.m() inside the constructor
            // Initialized before the members run: the spec's class-scope ClassName
            // binding is in place while static field initializers and static blocks
            // execute, so `static { C.x = 1 }` and `static b = C.a` can name the class.
            if (innerBinding != null) {
                innerBinding.value = ctor;
                innerBinding.initialized = true;
            }
            // Phase 1 (spec ClassDefinitionEvaluation): resolve every member key — so
            // computed keys still evaluate in source order — and install the methods and
            // accessors. Nothing is *run* here: the static field initializers and static
            // blocks are collected and executed in phase 2 below, which is what lets one
            // of them call a method declared textually further down the class body.
            for (ClassMember cm : members) {
                if (cm.staticBlock != null) {
                    continue;
                }
                PrivateName pn = cm.privateName;
                Object keyValue = pn == null ? classMemberKeyValue(cm, context) : pn.name;
                JsSymbol symKey = JsSymbol.keyedBy(keyValue);
                String key = symKey != null ? symKey.toString() : (String) keyValue;
                if (context.isStopped()) {
                    return Terms.UNDEFINED;
                }
                if (cm.isField) {
                    // Computed name resolved once here; the value is run per-instance
                    // (instance fields) or in phase 2 (static fields).
                    if (cm.isStatic) {
                        cm.resolvedKey = key;
                        cm.resolvedSymbol = symKey;
                    } else {
                        if (ctor.instanceFields == null) {
                            ctor.instanceFields = new ArrayList<>();
                        }
                        ctor.instanceFields.add(new JsFunctionNode.FieldInit(
                                pn == null ? key : null, pn, cm.initExpr));
                    }
                    continue;
                }
                JsObject target = cm.isStatic ? ctor : proto;
                JsFunctionNode fn = new JsFunctionNode(false, cm.fnExpr,
                        fnArgs(cm.fnExpr.getFirst()), cm.fnExpr.getLast(), context, true);
                fn.name = key;
                fn.homeObject = target; // instance method → prototype; static method → constructor
                if (pn != null) {
                    // A private method / accessor is per-class, not a property: the
                    // function hangs off the private name and the object carries only
                    // the brand — installed on the constructor now for a static one,
                    // on each instance at construction time otherwise.
                    if (cm.isAccessor) {
                        if ("get".equals(cm.kind)) {
                            pn.getter = fn;
                        } else {
                            pn.setter = fn;
                        }
                    } else {
                        pn.method = fn;
                    }
                    if (cm.isStatic) {
                        ctor.putPrivate(pn, PrivateName.BRAND);
                    } else {
                        if (ctor.privateBrands == null) {
                            ctor.privateBrands = new ArrayList<>();
                        }
                        if (!ctor.privateBrands.contains(pn)) {
                            ctor.privateBrands.add(pn);
                        }
                    }
                } else if (cm.isAccessor && symKey != null) {
                    PropertySlot prior = target.ownSymbolSlot(symKey);
                    JsCallable g = prior instanceof AccessorSlot pa ? pa.getter : null;
                    JsCallable st = prior instanceof AccessorSlot pa ? pa.setter : null;
                    if ("get".equals(cm.kind)) {
                        g = fn;
                    } else {
                        st = fn;
                    }
                    target.defineOwnSymbolAccessor(symKey, g, st, PropertySlot.CONFIGURABLE);
                } else if (cm.isAccessor) {
                    PropertySlot existing = target.getOwnSlot(key);
                    JsCallable getter = existing instanceof AccessorSlot ea ? ea.getter : null;
                    JsCallable setter = existing instanceof AccessorSlot ea ? ea.setter : null;
                    if ("get".equals(cm.kind)) {
                        getter = fn;
                    } else {
                        setter = fn;
                    }
                    // class accessors are non-enumerable + configurable (no value/writable)
                    target.defineOwnAccessor(key, getter, setter, PropertySlot.CONFIGURABLE);
                } else if (symKey != null) {
                    // class methods are writable + configurable, non-enumerable
                    target.defineOwnSymbol(symKey, fn,
                            (byte) (PropertySlot.WRITABLE | PropertySlot.CONFIGURABLE));
                } else {
                    // class methods are writable + configurable, non-enumerable (spec §15.7)
                    target.defineOwn(key, fn, (byte) (PropertySlot.WRITABLE | PropertySlot.CONFIGURABLE));
                }
            }
            // Phase 2: the static elements, in source order — a field initializer and a
            // static block are the same kind of thing to the spec and interleave.
            for (ClassMember cm : members) {
                if (cm.staticBlock != null) {
                    runStaticBlock(cm.staticBlock, ctor, context);
                } else if (cm.isField && cm.isStatic) {
                    Object value = evalFieldInitializer(cm.initExpr, ctor, context);
                    if (!context.isStopped()) {
                        if (cm.resolvedSymbol != null) {
                            ctor.defineOwnSymbol(cm.resolvedSymbol, value, PropertySlot.ATTRS_DEFAULT);
                        } else if (cm.privateName == null) {
                            ctor.putMember(cm.resolvedKey, value); // public static fields are enumerable
                        } else {
                            ctor.putPrivate(cm.privateName, value);
                        }
                    }
                } else {
                    continue;
                }
                if (context.isStopped()) {
                    return Terms.UNDEFINED;
                }
            }
            return ctor;
        } finally {
            context.privateEnv = savedPrivateEnv;
        }
    }

    // Binds every `#name` the class body declares to a fresh identity. Returns null
    // (and allocates nothing) for a class with no private elements.
    private static PrivateEnv declarePrivateNames(List<ClassMember> members, PrivateEnv parent) {
        PrivateEnv env = null;
        for (ClassMember cm : members) {
            if (!cm.isPrivate) {
                continue;
            }
            if (env == null) {
                env = new PrivateEnv(parent);
            }
            cm.privateName = env.declare(cm.simpleKey, cm.isField ? PrivateName.Kind.FIELD
                    : cm.isAccessor ? PrivateName.Kind.ACCESSOR : PrivateName.Kind.METHOD);
        }
        return env;
    }

    // Collects call arguments (with spread) from an FN_CALL_ARGS node. Shared by
    // the ordinary call path (invokeCallable) and super(...) dispatch. Fills one
    // exact-size array in the common no-spread case; a spread argument (which
    // changes the count) switches to a spill list, materialized once at the end.
    private static Object[] evalCallArgs(Node fnArgsNode, CoreContext context) {
        int argsCount = fnArgsNode == null ? 0 : fnArgsNode.size();
        if (argsCount == 0) {
            return EMPTY_ARGS;
        }
        Object[] args = new Object[argsCount];
        List<Object> spill = null;
        int n = 0;
        for (int i = 0; i < argsCount; i++) {
            Node fnArgNode = fnArgsNode.get(i);
            Node argNode = fnArgNode.get(0);
            if (argNode.isToken()) { // DOT_DOT_DOT spread
                if (spill == null) {
                    spill = new ArrayList<>(argsCount + 8);
                    for (int k = 0; k < n; k++) {
                        spill.add(args[k]);
                    }
                }
                Object arg = eval(fnArgNode.get(1), context);
                if (context.isStopped()) {
                    break;
                }
                JsIterator iter = IterUtils.getIterator(arg, context);
                while (iter.hasNext()) {
                    spill.add(iter.next());
                }
            } else {
                Object v = eval(argNode, context);
                if (spill != null) {
                    spill.add(v);
                } else {
                    args[n++] = v;
                }
            }
            // One argument throwing ends the argument list. Without this the remaining arguments
            // were still evaluated — and, worse, every caller then went on to INVOKE the function
            // with them, so a callee ran on the strength of an argument expression that had
            // already failed. The throw did surface afterwards, which is what made this invisible:
            // the exception was right and the side effects along the way were not.
            if (context.isStopped()) {
                break;
            }
        }
        if (spill != null) {
            return spill.toArray();
        }
        return n == args.length ? args : java.util.Arrays.copyOf(args, n);
    }

    // `super(...)` in a derived constructor — runs the parent constructor against
    // the instance currently under construction (context.thisObject).
    private static Object evalSuperCall(Node fnArgsNode, CoreContext context) {
        JsFunctionNode active = context.activeFunction;
        if (active == null) {
            throw JsErrorException.syntaxError("'super' keyword is only valid inside a class");
        }
        Object[] args = evalCallArgs(fnArgsNode, context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        runSuperConstructor(active, context.thisObject, args, context);
        // A derived class's own instance fields init right after super() returns.
        runInstanceFieldInitializers(active, context.thisObject, context);
        return Terms.UNDEFINED; // the value of a super() call is unused as a statement
    }

    // The built-in constructors whose instances carry internal slots a plain
    // JsObject lacks, and whose state the super() shim can initialize in
    // place. `extends` on one of these makes `new` allocate the matching
    // exotic type (see allocateInstance). Error is deliberately absent — the
    // enumerable-prop copy-shim (message + stack) already covers it on a
    // plain JsObject. RegExp is absent because its compiled state is
    // immutable — `class X extends RegExp` stays on the copy-shim (exec/test
    // on such instances remain unsupported).
    private static JsCallable exoticBaseBuiltin(Object parentCtor) {
        return parentCtor instanceof JsArrayConstructor
                || parentCtor instanceof JsMapConstructor
                || parentCtor instanceof JsSetConstructor
                || parentCtor instanceof JsDateConstructor
                ? (JsCallable) parentCtor : null;
    }

    // Allocates the receiver for `new jsFunc(...)`: the exotic base type when
    // the class extends Array/Map/Set/Date (so Array.isArray, JSON/string
    // conversion, and the Map/Set/Date prototype methods find real internal
    // slots on `this`), else a plain JsObject.
    private static ObjectLike allocateInstance(JsFunctionNode ctor) {
        JsCallable base = ctor.baseBuiltinCtor;
        if (base == null) {
            return new JsObject();
        }
        if (base instanceof JsArrayConstructor) {
            return new JsArray();
        }
        if (base instanceof JsMapConstructor) {
            return new JsMap();
        }
        if (base instanceof JsSetConstructor) {
            return new JsSet();
        }
        if (base instanceof JsDateConstructor) {
            return new JsDate(Double.NaN); // invalid until super(...) initializes it
        }
        return new JsObject();
    }

    // ObjectLike has no setPrototype; the two concrete instance shapes
    // allocateInstance can return each carry their own.
    private static void setInstancePrototype(ObjectLike instance, ObjectLike proto) {
        if (instance instanceof JsObject jo) {
            jo.setPrototype(proto);
        } else if (instance instanceof JsArray ja) {
            ja.setPrototype(proto);
        }
    }

    // In-place initialization of an exotic receiver from the instance the
    // built-in super constructor produced. Returns true when handled — the
    // enumerable-prop copy-shim is then skipped (a fresh Array/Map/Set/Date
    // has no enumerable own props worth copying).
    private static boolean initializeExoticReceiver(Object thisObj, Object built) {
        if (thisObj instanceof JsArray dst && built instanceof JsArray src) {
            dst.list.addAll(src.list); // raw, so holes from `new Array(n)` survive
            return true;
        }
        if (thisObj instanceof JsMap dst && built instanceof JsMap src) {
            dst.entries.putAll(src.entries);
            return true;
        }
        if (thisObj instanceof JsSet dst && built instanceof JsSet src) {
            dst.elements.putAll(src.elements);
            return true;
        }
        if (thisObj instanceof JsDate dst && built instanceof JsDate src) {
            dst.setTimeValue(src.getTimeValue());
            return true;
        }
        return false;
    }

    // Runs the parent constructor of {@code derivedCtor} against an existing
    // instance ({@code thisObj}) — the derived `this`. The parent is the derived
    // constructor's [[Prototype]] (set to the superclass at class-eval time).
    static void runSuperConstructor(JsFunctionNode derivedCtor, Object thisObj, Object[] args, CoreContext context) {
        Object parent = derivedCtor.getPrototype(); // Child.__proto__ === Parent
        if (!(parent instanceof JsCallable parentCallable) || !parentCallable.isConstructable()) {
            throw JsErrorException.typeError("super: parent class is not a constructor");
        }
        if (parent instanceof JsFunctionNode parentFn) {
            CoreContext sc = new CoreContext(context, parentFn.node, args,
                    parentFn.declaredContext, parentFn.capturedBindings);
            sc.strict = parentFn.strict;
            sc.thisObject = thisObj;
            sc.activeFunction = parentFn;
            sc.callInfo = new CallInfo(true, parentFn);
            sc.privateEnv = parentFn.privateEnv;
            // If the parent is itself a derived class with an implicit
            // constructor, forward up the chain before running its (empty) body.
            // Either way the parent's own instance fields (and private brands) are
            // its responsibility, on the same before-body / after-super schedule the
            // top-level construction path uses; a parent with an explicit derived
            // constructor runs them from its own super() call instead.
            if (parentFn.isDefaultDerivedConstructor) {
                runSuperConstructor(parentFn, thisObj, args, sc);
                runInstanceFieldInitializers(parentFn, thisObj, sc);
            } else if (!parentFn.isDerivedConstructor) {
                runInstanceFieldInitializers(parentFn, thisObj, sc);
            }
            parentFn.bindArgsAndExecute(sc, context, args);
        } else {
            // Built-in superclass (Error/Array/Map/…). These constructors
            // allocate and return their own exotic instance rather than
            // initializing the receiver, so true exotic subclassing isn't
            // supported — as a pragmatic shim, construct one and copy its own
            // enumerable properties onto the derived instance (makes
            // `class AppError extends Error { } ; new AppError('x').message`
            // work for the common data-carrying case).
            Object built = constructFromHost(parentCallable, args, context);
            if (initializeExoticReceiver(thisObj, built)) {
                return;
            }
            if (built instanceof ObjectLike src && thisObj instanceof JsObject dst) {
                for (Map.Entry<String, Object> e : src.toMap().entrySet()) {
                    dst.putMember(e.getKey(), e.getValue());
                }
                if (built instanceof JsError err) {
                    // `stack` is a non-enumerable intrinsic, so it is absent from the
                    // toMap() view the copy above walks — carry it over by hand.
                    dst.defineOwn("stack", err.getMember("stack"),
                            (byte) (JsObject.WRITABLE | JsObject.CONFIGURABLE));
                }
            }
        }
    }

    // Evaluates a public field's initializer with `this` bound to {@code thisObj}
    // (the instance for an instance field, the constructor for a static field).
    private static Object evalFieldInitializer(Node initExpr, Object thisObj, CoreContext context) {
        if (initExpr == null) {
            return Terms.UNDEFINED; // `x;` — field declared with no initializer
        }
        // Own frame per initializer, not a save/restore of the shared context:
        // an arrow in the initializer keeps this frame as its declaredContext and
        // reads `this` off it when it is finally called, long after the
        // initializer returned.
        CoreContext fieldContext = new CoreContext(context, initExpr, null, context, null);
        fieldContext.strict = context.strict;
        fieldContext.thisObject = thisObj;
        Object result = eval(initExpr, fieldContext);
        if (fieldContext.isError()) {
            context.updateFrom(fieldContext);
        }
        return result;
    }

    // ES2022 `static { ... }`, run at class-definition time in source order with the
    // other static elements. The body is function-like: its own frame (so `var` and
    // let/const declared inside stay inside), `this` = the constructor, and a
    // synthetic JsFunctionNode whose [[HomeObject]] is the constructor — which is what
    // makes `super.x` resolve against the parent constructor, as for a static method.
    // The synthetic function is keyed on the CLASS_STATIC_BLOCK node, so its slot-frame
    // analysis caches separately from the BLOCK the interpreter evaluates.
    private static void runStaticBlock(Node blockNode, JsFunctionNode ctor, CoreContext context) {
        Node body = blockNode.getLast();
        JsFunctionNode blockFn = new JsFunctionNode(false, blockNode, Collections.emptyList(), body, context, true);
        blockFn.homeObject = ctor;
        CoreContext blockContext = new CoreContext(context, blockNode, EMPTY_ARGS, context, null);
        blockContext.strict = true;
        blockContext.thisObject = ctor;
        blockContext.activeFunction = blockFn;
        blockFn.bindArgsAndExecute(blockContext, context, EMPTY_ARGS);
    }

    // Runs a class's public instance-field initializers on a fresh instance, in
    // declaration order. Base class: before the constructor body. Derived class:
    // immediately after super() returns, so not at all when it threw.
    static void runInstanceFieldInitializers(JsFunctionNode ctor, Object thisObj, CoreContext context) {
        if (context.isStopped()) {
            return;
        }
        if (!(thisObj instanceof JsObject obj)) {
            // An `extends Array` instance is a JsArray (ObjectLike but not a
            // JsObject): public fields still apply via putMember; private
            // state lives on JsObject only, so privates are skipped there.
            if (thisObj instanceof ObjectLike ol && ctor.instanceFields != null) {
                for (JsFunctionNode.FieldInit f : ctor.instanceFields) {
                    Object value = evalFieldInitializer(f.initializer, thisObj, context);
                    if (context.isError()) {
                        return;
                    }
                    if (f.privateName == null) {
                        ol.putMember(f.key, value);
                    }
                }
            }
            return;
        }
        if (ctor.privateBrands != null) {
            // spec order: private methods/accessors are added before any field
            // initializer runs, so an initializer may already call one
            for (PrivateName pn : ctor.privateBrands) {
                obj.putPrivate(pn, PrivateName.BRAND);
            }
        }
        if (ctor.instanceFields == null) {
            return;
        }
        for (JsFunctionNode.FieldInit f : ctor.instanceFields) {
            Object value = evalFieldInitializer(f.initializer, thisObj, context);
            if (context.isError()) {
                return;
            }
            if (f.privateName == null) {
                obj.putMember(f.key, value); // public fields are enumerable own properties
            } else {
                obj.putPrivate(f.privateName, value);
            }
        }
    }

    // Resolves the property-lookup target for `super.x` / `super[x]`: the
    // [[Prototype]] of the active method's home object (the parent class's
    // prototype, or the parent constructor for a static method).
    static ObjectLike evalSuperBase(CoreContext context) {
        JsFunctionNode active = context.activeFunction;
        if (active == null || active.homeObject == null) {
            throw JsErrorException.syntaxError("'super' keyword is only valid inside a class method");
        }
        ObjectLike home = active.homeObject;
        Object proto = home.getPrototype();
        return proto instanceof ObjectLike ol ? ol : null;
    }

    // Resolved shape of a CLASS_METHOD node. Methods/accessors end in FN_EXPR;
    // fields have no FN_EXPR (optional trailing [EQ, EXPR] initializer):
    //   [modifier tokens...] <key (1 name token | L_BRACKET EXPR R_BRACKET)>
    //       ( FN_EXPR | [EQ EXPR]? )
    private static final class ClassMember {
        boolean isStatic;
        boolean isAccessor;
        boolean isField;
        boolean isPrivate;  // key was a `#name` token
        PrivateName privateName; // resolved identity, when private
        String kind;        // "get" / "set" / null
        boolean computed;
        Node keyExprNode;   // EXPR node, when computed
        String simpleKey;   // resolved literal key, when not computed (else null)
        Node fnExpr;        // the method's params + body (synthetic FN_EXPR); null for a field
        Node initExpr;      // a field's initializer EXPR; null for a method or a bare field
        Node staticBlock;   // the CLASS_STATIC_BLOCK node; the only non-null field for one
        String resolvedKey; // a static field's key, resolved in phase 1, installed in phase 2
        JsSymbol resolvedSymbol; // the same key when it is a symbol (resolvedKey is its toString)
    }

    private static ClassMember analyzeClassMember(Node m) {
        ClassMember cm = new ClassMember();
        int n = m.size();
        Node lastChild = m.get(n - 1);
        int keyEnd;
        if (lastChild.type == NodeType.FN_EXPR) {
            cm.fnExpr = lastChild;
            keyEnd = n - 2;
        } else {
            cm.isField = true;
            // a field's optional initializer is a trailing [EQ, EXPR]; the only
            // EQ that is a direct child of CLASS_METHOD is the field's `=`
            // (default-param `=` lives inside the method's FN_EXPR subtree).
            int eqIdx = -1;
            for (int i = 0; i < n; i++) {
                Node c = m.get(i);
                if (c.token != null && c.token.type == EQ) {
                    eqIdx = i;
                    break;
                }
            }
            if (eqIdx >= 0) {
                cm.initExpr = m.get(eqIdx + 1);
                keyEnd = eqIdx - 1;
            } else {
                // `x;` — the field tail's optional terminator is a child too, so the
                // key is the token before it
                keyEnd = lastChild.token != null && lastChild.token.type == SEMI ? n - 2 : n - 1;
            }
        }
        Node kc = m.get(keyEnd);
        int keyStart;
        if (kc.token != null && kc.token.type == R_BRACKET) {
            cm.computed = true;
            cm.keyExprNode = m.get(keyEnd - 1);
            keyStart = keyEnd - 2; // L_BRACKET index
        } else {
            cm.simpleKey = keyTokenString(kc.token);
            cm.isPrivate = kc.token.type == PRIVATE_NAME;
            keyStart = keyEnd;
        }
        for (int i = 0; i < keyStart; i++) {
            String t = m.get(i).getText();
            if ("static".equals(t)) {
                cm.isStatic = true;
            } else if ("get".equals(t)) {
                cm.isAccessor = true;
                cm.kind = "get";
            } else if ("set".equals(t)) {
                cm.isAccessor = true;
                cm.kind = "set";
            }
        }
        return cm;
    }

    /** A literal property name's key: a string's value, a number's ToString ({@code .5} is "0.5"), an identifier's text. */
    private static String keyTokenString(Token t) {
        if (t.type == S_STRING || t.type == D_STRING) {
            return (String) Terms.literalValue(t);
        }
        if (t.type == NUMBER) {
            return Terms.toPropertyKey(Terms.literalValue(t));
        }
        return t.getText();
    }

    /** The member's key as evaluated — a {@link JsSymbol} for a computed key that
     *  resolved to one (the caller routes it to the symbol store), else a String. */
    private static Object classMemberKeyValue(ClassMember cm, CoreContext context) {
        if (cm.computed) {
            Object keyValue = eval(cm.keyExprNode, context);
            JsSymbol sym = JsSymbol.keyedBy(keyValue);
            return sym != null ? sym : Terms.toPropertyKey(keyValue, context);
        }
        return cm.simpleKey;
    }

    /** True when every declarator in a C-style for-init let/const binds a
     *  simple IDENT that SlotTable annotated with a frame slot. */
    private static boolean loopVarsAllSlotted(Node varStmt) {
        boolean any = false;
        for (Node declarator : varStmt.findImmediateChildren(NodeType.VAR_DECL)) {
            Node binding = declarator.getFirst();
            if (!binding.isToken() || binding.token.type != IDENT || binding.slot < 0) {
                return false;
            }
            any = true;
        }
        return any;
    }

    private static Object evalForStmt(Node node, CoreContext context) {
        // Enter loop init scope
        context.enterScope(ContextScope.LOOP_INIT, node);
        context.event(EventType.CONTEXT_ENTER, node);
        instantiateLexicalScope(node, context);
        Node forBody = node.getLast();
        Object forResult = Terms.UNDEFINED;
        boolean enteredBodyScope = false;
        try {
            if (node.get(2).token.type == SEMI || node.get(3).token.type == SEMI) {
                // C-style for loop: for(init; condition; increment) — each of the
                // three header parts may be absent. An absent condition is always
                // true per §14.7.4: the loop exits only by abrupt completion
                // (break / return / throw).
                boolean noInit = node.get(2).token.type == SEMI;
                boolean isLetOrConst = false;
                BindScope loopVarScope = null;
                List<String> loopVarNames = null;
                if (!noInit && node.get(2).type == NodeType.VAR_STMT) {
                    evalVarStmt(node.get(2), context);
                    isLetOrConst = node.get(2).getFirstToken().type != VAR;
                    if (isLetOrConst && context.frame != null && loopVarsAllSlotted(node.get(2))) {
                        // Every loop var is a scope-confined frame slot: the
                        // analyzer proved no closure captures them, and the
                        // per-iteration machinery below emits no BindEvents, so
                        // the fresh-environment dance is unobservable — run the
                        // shared-binding var path on the slots instead. The
                        // init above already wrote them via their annotations.
                        isLetOrConst = false;
                    }
                    if (isLetOrConst) {
                        // Collect the bound names across declarators for per-iteration
                        // capture — from the binding target only (declarator.getFirst()),
                        // NOT the whole declarator. The initializer expression must be
                        // excluded: `for (let i = digits.length - 1; ...)` binds only `i`,
                        // and capturing `digits`/`length` would shadow them in the body and
                        // (via the per-iteration copy-back) attempt to reassign the outer
                        // `const digits`.
                        // A destructuring pattern contributes its BoundNames only — never
                        // a property key (`for (let { x: y } = …` binds y, not x) nor a
                        // name inside a default value.
                        loopVarNames = new ArrayList<>();
                        for (Node declarator : node.get(2).findImmediateChildren(NodeType.VAR_DECL)) {
                            JsParser.boundNames(declarator, loopVarNames);
                        }
                        loopVarScope = node.get(2).getFirstToken().type == LET ? BindScope.LET : BindScope.CONST;
                    }
                } else if (!noInit) {
                    eval(node.get(2), context);
                }
                if (context.isStopped()) {
                    // §14.7.4 abrupt completion in the init (a throwing
                    // initializer / destructure) skips the loop entirely — the
                    // test expression must not be evaluated, since its own
                    // failure (e.g. a ReferenceError) would overwrite the
                    // pending error. The finally closes the LOOP_INIT scope.
                    return null;
                }
                // The condition and increment sit relative to the first SEMI —
                // absolute child indices shift when the init is absent.
                int semi1 = noInit ? 2 : 3;
                Node forTest = node.get(semi1 + 1).token.type == SEMI ? null : node.get(semi1 + 1);
                int semi2 = forTest == null ? semi1 + 1 : semi1 + 2;
                Node forAfter = node.get(semi2 + 1).token.type == R_PAREN ? null : node.get(semi2 + 1);
                if (isLetOrConst && loopVarNames != null && !loopVarNames.isEmpty()) {
                    // §14.7.4.3 ForBodyEvaluation with per-iteration let/const bindings.
                    // The test and body run in one iteration environment, so a closure
                    // created in the body captures THAT iteration's distinct binding.
                    // CreatePerIterationEnvironment then copies the body's end-of-iteration
                    // values into a FRESH environment and the increment runs in it — so an
                    // in-body update (`for (let x = 0; x < 10;) { x++; }`, no increment
                    // clause) carries forward, while the increment stays isolated from the
                    // body's captured binding. The LOOP_INIT bindings are never mutated, so
                    // a closure created in the initializer (`for (let i = 0, f = () => i;
                    // …)`) keeps seeing the initial value. `carry` threads the values across
                    // iterations explicitly, never resolving back to the LOOP_INIT slots.
                    List<Object> carry = new ArrayList<>(loopVarNames.size());
                    for (String name : loopVarNames) {
                        carry.add(context.get(name));
                    }
                    int index = -1;
                    while (true) {
                        checkInterrupted();
                        index++;
                        context.iteration = index;
                        context.enterScope(ContextScope.LOOP_BODY, forBody);
                        enteredBodyScope = true;
                        for (int k = 0; k < loopVarNames.size(); k++) {
                            context.declare(loopVarNames.get(k), carry.get(k), loopVarScope, true);
                        }
                        Object forCondition = forTest == null ? Boolean.TRUE : eval(forTest, context);
                        // §14.7.4 abrupt completion in the loop-test expression must exit;
                        // a falsy test ends the loop. The open scope is closed by the finally.
                        if (context.isStopped() || !Terms.isTruthy(forCondition)) {
                            break;
                        }
                        forResult = eval(forBody, context);
                        if (context.isStopped()) {
                            if (context.isContinuing() && targetsStatement(context, node)) {
                                context.reset(); // continue still copies forward + increments
                            } else { // break, return or throw
                                break;
                            }
                        }
                        // CreatePerIterationEnvironment: copy this iteration's end values
                        // into a fresh scope, run the increment in it, and carry forward.
                        List<Object> bodyVals = new ArrayList<>(loopVarNames.size());
                        for (String name : loopVarNames) {
                            bodyVals.add(context.get(name));
                        }
                        context.exitScope();
                        context.enterScope(ContextScope.LOOP_BODY, forBody);
                        for (int k = 0; k < loopVarNames.size(); k++) {
                            context.declare(loopVarNames.get(k), bodyVals.get(k), loopVarScope, true);
                        }
                        if (forAfter != null) {
                            eval(forAfter, context);
                            if (context.isStopped()) { // the test must not run again
                                break;
                            }
                        }
                        for (int k = 0; k < loopVarNames.size(); k++) {
                            carry.set(k, context.get(loopVarNames.get(k)));
                        }
                        context.exitScope();
                        enteredBodyScope = false;
                    }
                } else {
                    // var loop variable (or none): a single shared scope, no per-iteration
                    // binding — the increment mutates the same binding the body sees.
                    int index = -1;
                    while (true) {
                        checkInterrupted();
                        index++;
                        context.iteration = index;
                        // A pending abrupt completion (from the increment) must
                        // exit before the test evaluates — same reasoning as the
                        // init guard above.
                        if (context.isStopped()) {
                            break;
                        }
                        if (forTest != null) {
                            Object forCondition = eval(forTest, context);
                            // §14.7.4 abrupt completion in the loop-test expression must exit.
                            if (context.isStopped()) {
                                break;
                            }
                            if (!Terms.isTruthy(forCondition)) {
                                break;
                            }
                        }
                        forResult = eval(forBody, context);
                        if (context.isStopped()) {
                            if (context.isContinuing() && targetsStatement(context, node)) {
                                context.reset();
                            } else { // break, return or throw
                                break;
                            }
                        }
                        if (forAfter != null) {
                            eval(forAfter, context);
                        }
                    }
                }
            } else { // for in / of
                boolean in = node.get(3).token.type == IN;
                Object forObject = eval(node.get(4), context);
                BindScope bindScope;
                Node bindings;
                if (node.get(2).type == NodeType.VAR_STMT) {
                    // Unwrap the single VAR_DECL to its inner binding (IDENT | LIT_ARRAY | LIT_OBJECT).
                    // for-in/of spec disallows more than one declarator and disallows initializers.
                    Node declarator = node.get(2).get(1);
                    bindings = declarator.getFirst();
                    bindScope = switch (node.get(2).getFirstToken().type) {
                        case LET -> BindScope.LET;
                        case CONST -> BindScope.CONST;
                        default -> BindScope.VAR;
                    };
                } else {
                    bindScope = BindScope.VAR;
                    bindings = node.get(2);
                    // for-of/in without var/let/const: per spec §13.7.5.13 step 4b
                    // the LHS is re-parsed as an AssignmentPattern when it's a
                    // destructuring shape. The token-list LHS arrives wrapped as
                    // EXPR_LIST → EXPR → LIT_EXPR → LIT_ARRAY/LIT_OBJECT; unwrap
                    // to the pattern and switch to assignment mode (bindScope=null
                    // so leaves route through context.update, not declare).
                    Node bare = bindings;
                    while (bare != null && !bare.isToken() && bare.size() > 0
                            && (bare.type == NodeType.EXPR_LIST
                                || bare.type == NodeType.EXPR
                                || bare.type == NodeType.LIT_EXPR)) {
                        bare = bare.getFirst();
                    }
                    if (bare != null && !bare.isToken()
                            && (bare.type == NodeType.LIT_ARRAY || bare.type == NodeType.LIT_OBJECT)) {
                        bindings = bare;
                        bindScope = null;
                    } else if (bare != null
                            && (bare.type == NodeType.REF_DOT_EXPR || bare.type == NodeType.REF_BRACKET_EXPR)) {
                        // Non-binding member-expression LHS (`for (x.attr of …)`) is an
                        // assignment target, not a declaration — route to PutValue so a
                        // throwing setter fires (closing the iterator and forwarding the
                        // error) instead of being silently treated as a var declaration,
                        // which otherwise loops forever on a non-terminating iterator.
                        bindings = bare;
                        bindScope = null;
                    }
                }
                boolean isLetOrConst = bindScope == BindScope.LET || bindScope == BindScope.CONST;
                // for-in keeps key-enumeration semantics (Object.keys-equivalent; null/undefined
                // sources are silently iterated zero times per spec). Walks the
                // [[GetPrototypeOf]] chain via {@link Terms#forInIterable} so
                // inherited enumerable string keys are yielded too — spec
                // §14.7.5.6 EnumerateObjectProperties.
                // for-of takes the spec iteration protocol: GetIterator(value) — TypeError on
                // null/undefined or any non-iterable, value-only enumeration.
                if (context.isStopped()) {
                    forResult = null; // the expression completed abruptly: there is nothing to iterate
                } else if (in) {
                    int index = -1;
                    for (KeyValue kv : Terms.forInIterable(forObject, context)) {
                        checkInterrupted();
                        index++;
                        context.iteration = index;
                        if (isLetOrConst) {
                            context.enterScope(ContextScope.LOOP_BODY, forBody);
                            enteredBodyScope = true;
                        }
                        evalAssign(bindings, context, bindScope, kv.key(), true);
                        // A destructuring LHS can complete abruptly (throwing getter
                        // / IteratorClose) — skip the body when it does, per spec
                        // ForIn/OfBodyEvaluation (binding precedes the Statement).
                        if (!context.isStopped()) {
                            forResult = eval(forBody, context);
                        }
                        if (isLetOrConst && enteredBodyScope) {
                            context.exitScope();
                            enteredBodyScope = false;
                        }
                        if (context.isStopped()) {
                            if (context.isContinuing() && targetsStatement(context, node)) {
                                context.reset();
                            } else {
                                break;
                            }
                        }
                    }
                } else {
                    JsIterator iter = IterUtils.getIterator(forObject, context);
                    int index = -1;
                    while (iter.hasNext()) {
                        checkInterrupted();
                        index++;
                        context.iteration = index;
                        Object varValue = iter.next();
                        if (isLetOrConst) {
                            context.enterScope(ContextScope.LOOP_BODY, forBody);
                            enteredBodyScope = true;
                        }
                        evalAssign(bindings, context, bindScope, varValue, true);
                        // A destructuring LHS can complete abruptly (throwing getter
                        // / IteratorClose) — skip the body when it does, per spec
                        // ForIn/OfBodyEvaluation (binding precedes the Statement).
                        if (!context.isStopped()) {
                            forResult = eval(forBody, context);
                        }
                        if (isLetOrConst && enteredBodyScope) {
                            context.exitScope();
                            enteredBodyScope = false;
                        }
                        if (context.isStopped()) {
                            if (context.isContinuing() && targetsStatement(context, node)) {
                                context.reset();
                            } else {
                                // break / return / throw exits the loop with the iterator
                                // not yet exhausted — perform IteratorClose (spec 7.4.6).
                                // dueToError on a throw (return()'s own error is swallowed,
                                // the original throw wins); on break/return a throwing
                                // return() propagates.
                                iter.close(context, context.isError());
                                break;
                            }
                        }
                    }
                }
            }
        } finally {
            // Ensure we exit body scope if still in it
            if (enteredBodyScope) {
                context.exitScope();
            }
            // break was consumed by this loop — don't propagate to parent block
            if (context.isBreaking() && targetsStatement(context, node)) {
                context.reset();
            }
            // in the finally: an initializer that threw returns before the loop starts
            context.event(EventType.CONTEXT_EXIT, node);
            // Exit loop init scope
            context.exitScope();
        }
        return forResult;
    }

    private static Object evalIfStmt(Node node, CoreContext context) {
        // Spec §14.6 IfStatement: the test expression's abrupt completion
        // (a thrown exception bubbled up via {@code context.stopAndThrow})
        // must skip both branches so the surrounding evalBlock observes
        // the stop and propagates. Without the {@code isStopped} guard the
        // condition's thrown error returns {@code undefined}, which the
        // truthy check reads as falsy, and the else-branch silently runs
        // — swallowing the throw to a downstream try/catch (test262
        // {@code defineProperty/15.2.3.6-4-{116,124,…}}'s
        // {@code propertyHelper.verifyProperty} flow exposed this:
        // {@code isWritable}'s spec-required RangeError gets eaten and the
        // failure is reported as "should be writable" instead).
        //
        // An `else if` chain is walked in this loop rather than by recursion: each
        // link would otherwise cost four Java frames, and a chain of a thousand (as
        // generated code has) comes within reach of a 1 MB thread stack.
        boolean link = false; // node is an `else if`, not the statement's own `if`
        while (true) {
            Node next;
            try {
                Object condition = eval(node.get(2), context);
                if (context.isStopped()) {
                    return null;
                }
                boolean taken = Terms.isTruthy(condition);
                context.event(EventType.BRANCH, node, taken);
                if (taken) {
                    return eval(node.get(4), context);
                }
                if (node.size() <= 5) {
                    return Terms.UNDEFINED;
                }
                Node elseStmt = node.get(6);
                next = elseIfLink(elseStmt, context);
                if (next == null) {
                    return eval(elseStmt, context);
                }
            } catch (StackOverflowError e) {
                if (!link) {
                    throw e;
                }
                throw statementFailure(JsErrorException.stackExceeded(e), node);
            } catch (Exception e) {
                if (!link) {
                    throw e;
                }
                // what the link's own statement would have made of it
                throw statementFailure(e, node);
            }
            node = next;
            link = true;
        }
    }

    /**
     * The `if` of an `else if`, when the else statement is one and evaluating it in
     * place is the same as going through {@link #evalStatement}: nothing observes the
     * statement (no listener, no debug interceptor, no trace logging), so all that
     * statement would add is how a failure is wrapped, which the caller reproduces.
     */
    private static Node elseIfLink(Node elseStmt, CoreContext context) {
        if (elseStmt.type != NodeType.STATEMENT) {
            return null;
        }
        Node inner = elseStmt.getFirst();
        if (inner.type != NodeType.IF_STMT) {
            return null;
        }
        if (context.root.listener != null || context.root.interceptor != null
                || logger.isTraceEnabled() || Engine.DEBUG) {
            return null;
        }
        return inner;
    }

    private static Object evalInstanceOfExpr(Node node, CoreContext context) {
        Object lhs = eval(node.get(0), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        Object rhs = eval(node.get(2), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        return Terms.instanceOf(lhs, rhs);
    }

    private static Object evalInExpr(Node node, CoreContext context) {
        if (node.get(0).type == NodeType.PRIVATE_NAME_EXPR) {
            // `#x in obj` — brand check; the only position a bare private name is
            // legal in (enforced at parse). No ToPropertyKey, no prototype walk.
            PrivateName pn = PrivateAccess.resolve(node.get(0).getText(), context);
            Object target = eval(node.get(2), context);
            return context.isStopped() ? Terms.UNDEFINED : PrivateAccess.has(target, pn);
        }
        Object lhs = eval(node.get(0), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        Object rhs = eval(node.get(2), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        return Terms.in(lhs, rhs, context);
    }

    private static BindScope toScope(BindScope scope) {
        return scope == BindScope.VAR ? null : scope;
    }

    private static Object evalLitArray(Node node, CoreContext context) {
        int last = node.size() - 1;
        JsArray array = new JsArray();
        List<Object> list = array.list;  // Direct access to internal list for building
        for (int i = 1; i < last; i++) {
            Node elem = node.get(i);
            Node exprNode = elem.get(0);
            if (exprNode.token.type == DOT_DOT_DOT) { // spread
                // Spread argument is any expression — function call, literal,
                // paren expression, etc. evalRefExpr would treat it as a bare
                // identifier (via node.getText()) and throw a misleading
                // ReferenceError on anything other than a single name.
                Object value = eval(elem.get(1), context);
                if (context.isStopped()) {
                    break;
                }
                JsIterator iter = IterUtils.getIterator(value, context);
                while (iter.hasNext()) {
                    list.add(iter.next());
                }
            } else if (exprNode.token.type == COMMA) { // sparse hole
                list.add(JsArray.HOLE);
            } else {
                list.add(evalExpr(exprNode, context));
            }
            // An element that threw ends the literal — the later elements are not evaluated, and
            // their side effects do not happen. Same rule as an argument list.
            if (context.isStopped()) {
                break;
            }
        }
        return array;
    }

    private static Object evalLitObject(Node node, CoreContext context) {
        int last = node.size() - 1;
        JsObject result = new JsObject(new LinkedHashMap<>(last - 1));
        for (int i = 1; i < last; i++) {
            Node elem = node.get(i);
            Node keyNode = elem.getFirst();
            TokenType token = keyNode.token.type;
            // ES6 getter/setter: OBJECT_ELEM starts with IDENT 'get' or 'set',
            // followed by the property name (IDENT/STRING/NUMBER or [expr]), then FN_EXPR.
            // Distinguished from shorthand methods named 'get'/'set' (which have FN_EXPR
            // directly at position 1, not position >=2).
            if (token == IDENT
                    && (isAccessorKeyword(keyNode.getText()))
                    && elem.size() > 2
                    && accessorFnExprPosition(elem) > 1) {
                evalAccessorElem(elem, keyNode.getText(), context, result);
                if (context.isStopped()) { // the computed key threw
                    break;
                }
                continue;
            }
            // ES2017 async method: `{ async m() {} }` — the same leading-modifier shape as
            // an accessor, so the key structure starts one child later. The method's
            // async-ness is already recorded on the synthetic FN_EXPR by the parser.
            // {async: 1} / {async} / {async() {}} have no FN_EXPR past position 1 and so
            // keep `async` as their key.
            int keyPos = 0;
            if (token == IDENT && "async".equals(keyNode.getText())
                    && elem.size() > 2 && accessorFnExprPosition(elem) > 1) {
                keyPos = 1;
                keyNode = elem.get(keyPos);
                token = keyNode.token.type;
            } else if (token == STAR) {
                // ES6 generator shorthand method `{ *g() {...} }` — the same
                // leading-modifier shape; the generator-ness is already on the
                // synthetic FN_EXPR.
                keyPos = 1;
                keyNode = elem.get(keyPos);
                token = keyNode.token.type;
            }
            // Computed keys: [expr] — OBJECT_ELEM starts with L_BRACKET, EXPR, R_BRACKET.
            // The value (or FN_EXPR for shorthand method) follows at position 3.
            boolean computed = token == L_BRACKET;
            int afterKeyPos = keyPos + (computed ? 3 : 1);
            String key;
            JsSymbol symKey = null;
            if (computed) {
                Object keyValue = evalExpr(elem.get(keyPos + 1), context);
                symKey = JsSymbol.keyedBy(keyValue);
                // §13.2.5.5 ToPropertyKey — a well-known symbol resolves to its
                // engine key here rather than throwing the ToString TypeError
                key = symKey != null ? null : Terms.toPropertyKey(keyValue, context);
                if (context.isStopped()) { // the value after the key is not evaluated
                    break;
                }
            } else if (token == DOT_DOT_DOT) {
                key = null; // spread has no key — handled below by spreadInto
            } else {
                key = keyTokenString(keyNode.token);
            }
            if (token == DOT_DOT_DOT) {
                // {...AssignmentExpression} — CopyDataProperties of the operand's own
                // enumerable properties. The operand is any expression, not just a bare ident.
                Terms.copyDataProperties(result, evalExpr(elem.get(1), context), null, context);
            } else if (elem.size() > afterKeyPos && elem.get(afterKeyPos).type == NodeType.FN_EXPR) {
                // Shorthand method: {foo() {...}} or {[k]() {...}} — the synthetic
                // FN_EXPR is the next child after the key structure.
                Object method = evalFnExpr(elem.get(afterKeyPos), context);
                if (method instanceof JsFunctionNode fn) {
                    fn.homeObject = result; // `super.x` in the method reads from the literal's prototype
                    if (key != null) {
                        fn.name = key;
                    }
                }
                putLiteralValue(result, key, symKey, method);
            } else if (!computed && elem.size() < 3) { // shorthand {foo}
                result.put(key, context.get(key));
            } else if (JsParser.isProtoSetter(elem)) {
                setLiteralPrototype(result, evalExpr(elem.get(afterKeyPos + 1), context), context);
            } else {
                Node valueNode = elem.get(afterKeyPos + 1);
                Object value = evalExpr(valueNode, context);
                if (symKey == null && value instanceof JsFunction fn && (fn.name == null || fn.name.isEmpty())
                        && isAnonymousFunctionDefinition(valueNode)) {
                    fn.name = key; // §13.2.5.5 PropertyDefinitionEvaluation: NamedEvaluation with the key
                }
                putLiteralValue(result, key, symKey, value);
            }
            // A property whose key or value threw ends the literal, as for an array or an
            // argument list — the remaining properties are not evaluated.
            if (context.isStopped()) {
                break;
            }
        }
        return result;
    }

    /**
     * NamedEvaluation (§8.4.5): a function takes the name of the identifier it is bound to only
     * when the expression bound <i>is</i> the function. {@code var f = fns[0]} names nothing: the
     * function belongs to whoever made it.
     */
    static void inferName(Object value, Node valueNode, Node identifier) {
        if (value instanceof JsFunction fn && (fn.name == null || fn.name.isEmpty())
                && isAnonymousFunctionDefinition(valueNode)) {
            fn.name = identifier.getText();
        }
    }

    /** §8.4.3 IsAnonymousFunctionDefinition: an unnamed function, arrow or class expression, through parentheses. */
    static boolean isAnonymousFunctionDefinition(Node node) {
        Node n = node;
        while (n.type == NodeType.EXPR || n.type == NodeType.PAREN_EXPR || n.type == NodeType.EXPR_LIST) {
            Node inner = null;
            for (int i = 0; i < n.size(); i++) {
                if (!n.get(i).isToken()) {
                    if (inner != null) {
                        return false;
                    }
                    inner = n.get(i);
                }
            }
            if (inner == null) {
                return false;
            }
            n = inner;
        }
        return n.type == NodeType.FN_EXPR || n.type == NodeType.FN_ARROW_EXPR || n.type == NodeType.CLASS_EXPR;
    }

    /** A computed key that evaluated to a minted symbol stores by identity;
     *  everything else is an ordinary string key. */
    private static void putLiteralValue(JsObject result, String key, JsSymbol symKey, Object value) {
        if (symKey != null) {
            result.defineOwnSymbol(symKey, value, PropertySlot.ATTRS_DEFAULT);
        } else {
            result.put(key, value);
        }
    }

    /**
     * Spec B.3.1 __proto__ Property Names in Object Initializers — the plain
     * {@code __proto__: value} form sets [[Prototype]] instead of creating an own
     * property. Only an object or null takes effect; any other value is silently
     * ignored, and either way no own property is created.
     */
    private static void setLiteralPrototype(JsObject result, Object value, CoreContext context) {
        if (context.isStopped()) {
            return;
        }
        if (value == null) {
            result.setPrototype(null);
        } else if (value instanceof ObjectLike proto) {
            result.setPrototype(proto);
        }
    }

    private static boolean isAccessorKeyword(String text) {
        return "get".equals(text) || "set".equals(text);
    }

    private static final Object[] EMPTY_ARGS = new Object[0];

    /** Invokes an accessor getter with {@code this} bound to the owning object. */
    static Object invokeGetter(JsCallable getter, Object thisObj, CoreContext context) {
        Object savedThis = context.thisObject;
        context.thisObject = thisObj;
        try {
            return call(getter, context, EMPTY_ARGS);
        } finally {
            context.thisObject = savedThis;
        }
    }

    /** Invokes an accessor setter with {@code this} bound to the owning object. */
    static void invokeSetter(JsCallable setter, Object thisObj, Object value, CoreContext context) {
        Object savedThis = context.thisObject;
        context.thisObject = thisObj;
        try {
            call(setter, context, new Object[]{value});
        } finally {
            context.thisObject = savedThis;
        }
    }

    /**
     * Returns the index of the FN_EXPR child (the accessor body) within an
     * OBJECT_ELEM, or {@code -1} if absent. The parser places it as the last
     * structural child; a trailing COMMA token may sit after it.
     */
    private static int accessorFnExprPosition(Node elem) {
        for (int j = elem.size() - 1; j >= 0; j--) {
            if (elem.get(j).type == NodeType.FN_EXPR) {
                return j;
            }
        }
        return -1;
    }

    private static void evalAccessorElem(Node elem, String kind, CoreContext context, JsObject target) {
        int fnPos = accessorFnExprPosition(elem);
        // Key is at position 1 (IDENT/STRING/NUMBER) or [L_BRACKET, EXPR, R_BRACKET]
        // starting at position 1.
        Node keyChild = elem.get(1);
        String key;
        JsSymbol symKey = null;
        if (keyChild.token != null && keyChild.token.type == L_BRACKET) {
            Object keyValue = evalExpr(elem.get(2), context);
            symKey = JsSymbol.keyedBy(keyValue);
            key = symKey != null ? symKey.toString() : Terms.toPropertyKey(keyValue, context);
        } else if (keyChild.token != null) {
            key = keyTokenString(keyChild.token);
        } else {
            key = keyChild.getText();
        }
        Object fn = evalFnExpr(elem.get(fnPos), context);
        if (!(fn instanceof JsCallable callable)) {
            return; // defensive; evalFnExpr always returns a JsFunctionNode
        }
        if (fn instanceof JsFunctionNode accessor) {
            accessor.homeObject = target;
        }
        // Merge with any existing accessor at this key — {get foo(){...},
        // set foo(v){...}} keeps both halves on the same AccessorSlot.
        // Object-literal accessors are non-writable per spec; use E|C only.
        PropertySlot existing = symKey != null ? target.ownSymbolSlot(symKey) : target.getOwnSlot(key);
        JsCallable getter = existing instanceof AccessorSlot ea ? ea.getter : null;
        JsCallable setter = existing instanceof AccessorSlot ea ? ea.setter : null;
        if ("get".equals(kind)) {
            getter = callable;
        } else {
            setter = callable;
        }
        if (symKey != null) {
            target.defineOwnSymbolAccessor(symKey, getter, setter,
                    (byte) (PropertySlot.ENUMERABLE | PropertySlot.CONFIGURABLE));
            return;
        }
        target.defineOwnAccessor(key,
                getter,
                setter,
                (byte) (PropertySlot.ENUMERABLE | PropertySlot.CONFIGURABLE));
    }

    private static String evalLitTemplate(Node node, CoreContext context) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0, n = node.size(); i < n; i++) {
            if (context.isStopped()) {
                return sb.toString();
            }
            Node child = node.get(i);
            if (child.token.type == T_STRING) {
                sb.append(unescapeString(child.token.getText()));
            } else if (child.type == NodeType.EXPR) {
                Object value = eval(child, context);
                if (context.isStopped()) {
                    return sb.toString();
                }
                sb.append(Terms.toStringCoerce(value, context));
            }
        }
        return sb.toString();
    }

    /**
     * Converts escape sequences in a string to their actual characters (standard JS behavior).
     * Handles: backslash-n, backslash-r, backslash-t, backslash-backslash, backslash-quote, etc.
     */
    private static String unescapeString(String s) {
        // body lives in the parser layer so JsParser.isProtoKeyText can compare
        // a string key's StringValue (escaped __proto__ spellings count, B.3.1)
        return JsLexer.unescapeStringLiteral(s);
    }

    private static Object evalLitExpr(Node node, CoreContext context) {
        node = node.getFirst();
        if (node.isToken()) {
            return Terms.literalValue(node.token);
        }
        return switch (node.type) {
            case NodeType.LIT_ARRAY -> evalLitArray(node, context);
            case NodeType.LIT_OBJECT -> evalLitObject(node, context);
            case NodeType.LIT_TEMPLATE -> evalLitTemplate(node, context);
            case NodeType.LIT_REGEX -> new JsRegex(node.getFirstToken().getText());
            default -> throw new RuntimeException("unexpected lit expr: " + node);
        };
    }

    // Binary operators: each operand is evaluated only if the one before it completed normally,
    // and the operator (whose ToPrimitive can call user code, and which has errors of its own)
    // is applied only if both did.
    private static Object evalLogicBitExpr(Node node, CoreContext context) {
        Object lhs = eval(node.get(0), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        Object rhs = eval(node.get(2), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        return switch (node.get(1).token.type) {
            case AMP -> Terms.bitAnd(lhs, rhs, context);
            case PIPE -> Terms.bitOr(lhs, rhs, context);
            case CARET -> Terms.bitXor(lhs, rhs, context);
            case GT_GT -> Terms.bitShiftRight(lhs, rhs, context);
            case LT_LT -> Terms.bitShiftLeft(lhs, rhs, context);
            case GT_GT_GT -> Terms.bitShiftRightUnsigned(lhs, rhs, context);
            default -> throw new RuntimeException("unexpected operator: " + node.get(1));
        };
    }

    private static boolean evalLogicExpr(Node node, CoreContext context) {
        Object lhs = eval(node.get(0), context);
        // Abrupt completion in LHS must not evaluate RHS. Caller propagates via isStopped.
        if (context.isStopped()) {
            return false;
        }
        Object rhs = eval(node.get(2), context);
        if (context.isStopped()) {
            return false;
        }
        TokenType logicOp = node.get(1).token.type;
        if (context.root.listener != null) {
            context.event(EventType.COMPARE, node, new Object[]{lhs, node.get(1).getText(), rhs});
        }
        // §13.10: `x > y` is IsLessThan(y, x, false) and `x <= y` is its negation,
        // so the operand swap pairs with clearing LeftFirst. An IsLessThan of
        // undefined (NaN operand) is false for all four relational operators.
        return switch (logicOp) {
            case EQ_EQ -> Terms.looseEq(lhs, rhs, context);
            case EQ_EQ_EQ -> Terms.strictEq(lhs, rhs);
            case NOT_EQ -> !Terms.looseEq(lhs, rhs, context);
            case NOT_EQ_EQ -> !Terms.strictEq(lhs, rhs);
            case LT -> Terms.isLessThan(lhs, rhs, true, context) == 1;
            case GT -> Terms.isLessThan(rhs, lhs, false, context) == 1;
            case LT_EQ -> Terms.isLessThan(rhs, lhs, false, context) == 0;
            case GT_EQ -> Terms.isLessThan(lhs, rhs, true, context) == 0;
            default -> throw new RuntimeException("unexpected operator: " + node.get(1));
        };
    }

    private static Object evalLogicAndExpr(Node node, CoreContext context) {
        Object lhsValue = eval(node.get(0), context);
        // §13.13 abrupt completion in the LHS short-circuits — must not evaluate RHS.
        if (context.isStopped()) {
            return null;
        }
        boolean lhs = Terms.isTruthy(lhsValue);
        context.event(EventType.BRANCH, node, lhs);
        if (node.get(1).token.type == AMP_AMP) {
            if (lhs) {
                return eval(node.get(2), context);
            } else {
                return lhsValue;
            }
        } else { // PIPE_PIPE
            if (lhs) {
                return lhsValue;
            } else {
                return eval(node.get(2), context);
            }
        }
    }

    private static Object evalLogicNullishExpr(Node node, CoreContext context) {
        Object lhsValue = eval(node.get(0), context);
        // §13.13 abrupt completion in the LHS short-circuits — must not evaluate RHS.
        if (context.isStopped()) {
            return null;
        }
        // ?? returns lhs if it's not null/undefined, otherwise rhs
        boolean defined = lhsValue != null && lhsValue != Terms.UNDEFINED;
        context.event(EventType.BRANCH, node, defined);
        if (!defined) {
            return eval(node.get(2), context);
        }
        return lhsValue;
    }

    private static Object evalLogicTernExpr(Node node, CoreContext context) {
        Object testValue = eval(node.get(0), context);
        // §13.14 abrupt completion in the test expression must skip both branches.
        if (context.isStopped()) {
            return null;
        }
        boolean taken = Terms.isTruthy(testValue);
        context.event(EventType.BRANCH, node, taken);
        if (taken) {
            return eval(node.get(2), context);
        } else {
            return eval(node.get(4), context);
        }
    }

    private static Object evalMathAddExpr(Node node, CoreContext context) {
        Object lhs = eval(node.get(0), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        Object rhs = eval(node.get(2), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        return switch (node.get(1).token.type) {
            case PLUS -> Terms.add(lhs, rhs, context);
            case MINUS -> Terms.min(lhs, rhs, context);
            default -> throw new RuntimeException("unexpected operator: " + node.get(1));
        };
    }

    private static Object evalMathExpExpr(Node node, CoreContext context) {
        Object lhs = eval(node.get(0), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        Object rhs = eval(node.get(2), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        return Terms.exp(lhs, rhs, context);
    }

    private static Object evalMathMulExpr(Node node, CoreContext context) {
        Object lhs = eval(node.get(0), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        Object rhs = eval(node.get(2), context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        return switch (node.get(1).token.type) {
            case STAR -> Terms.mul(lhs, rhs, context);
            case SLASH -> Terms.div(lhs, rhs, context);
            case PERCENT -> Terms.mod(lhs, rhs, context);
            default -> throw new RuntimeException("unexpected operator: " + node.get(1));
        };
    }

    private static Object evalMathPostExpr(Node node, CoreContext context) {
        boolean isIncrement = node.get(1).token.type == PLUS_PLUS;
        return PropertyAccess.postIncDec(node.get(0), context, isIncrement);
    }

    private static Object evalMathPreExpr(Node node, CoreContext context) {
        Node exprNode = node.get(1).getFirst();
        return switch (node.get(0).token.type) {
            case PLUS_PLUS -> PropertyAccess.preIncDec(exprNode, context, true);
            case MINUS_MINUS -> PropertyAccess.preIncDec(exprNode, context, false);
            case MINUS -> {
                Object v = eval(exprNode, context);
                // Rare path: BigInt unary negation needs to stay in the BigInt domain.
                // The plain-Number case below would TypeError because rhs (-1) is Integer.
                if (v instanceof java.math.BigInteger bi) {
                    yield Terms.narrowBigInt(bi.negate());
                }
                yield Terms.mul(v, -1, context);
            }
            case PLUS -> {
                Object v = eval(exprNode, context);
                // Spec: unary + on BigInt is a TypeError (no implicit BigInt → Number).
                if (v instanceof java.math.BigInteger) {
                    throw JsErrorException.typeError("Cannot convert a BigInt to a number using unary +");
                }
                // Spec ToNumber routes through ToPrimitive (hint=number) for
                // objects, so {valueOf: () => 7} returns 7 not NaN.
                yield Terms.toNumberCoerce(v, context);
            }
            default -> throw new RuntimeException("unexpected operator: " + node.getFirst());
        };
    }

    private static Object evalProgram(Node node, CoreContext context) {
        // A top-level "use strict" directive makes the whole script strict, and
        // must be resolved before hoisting so function objects created here
        // capture the right lexical strictness via their declaredContext.
        if (!context.strict && hasUseStrictDirective(node)) {
            context.strict = true;
        }
        // Program-scope slot frame: dense storage for let/const confined to
        // nested blocks / for-inits at top level (SlotTable.forProgram — the
        // store keeps everything the Engine.bindings contract can see). The
        // frame is per-eval; the analysis is cached on the node. The guard
        // keeps a PROGRAM evaluated on a context that already carries a
        // function frame (no such path today) from clobbering it.
        if (SlotTable.ENABLED && context.frame == null) {
            SlotTable table = SlotTable.forProgram(node);
            if (table != null) {
                context.frameTable = table;
                context.frame = table.newFrame();
            }
        }
        // GlobalDeclarationInstantiation: the script's top-level let / const / class
        // bindings exist (in their TDZ) before any statement runs — before the hoisting
        // below, so a hoisted function captures them. A name an earlier eval on this
        // Engine already declared is left alone (REPL re-declaration, see LexicalScope).
        LexicalScope lexical = LexicalScope.compute(node);
        if (lexical != LexicalScope.NONE) {
            lexical.instantiateGlobal(context);
        }
        // Script vars: a name the chain already resolves (a host binding, an earlier
        // eval's, a built-in) is kept, like a global object property (§16.1.7 step 16)
        List<String> vars = new ArrayList<>(2);
        JsParser.varDeclaredNames(node, vars);
        for (String name : vars) {
            if (!context.hasKey(name)) {
                context.declareVar(name);
            }
        }
        // Hoist top-level function declarations so they're visible before their lexical
        // position. Per ES5/ES6, `function foo() {}` at script-level is registered before
        // any other statement runs — code earlier in the source can still reference foo.
        hoistFunctionDeclarations(node, context);
        // Per spec, FunctionDeclaration produces an empty completion (the previous
        // value carries through). We additionally fall back to the last hoisted
        // function when the script contains *only* declarations — a karate-js
        // convention so host code that loads a script consisting of just a
        // function definition can use the eval result directly.
        Object progResult = Terms.UNDEFINED;
        boolean anyNonDecl = false;
        Object lastFnDecl = Terms.UNDEFINED;
        for (int i = 0, n = node.size(); i < n; i++) {
            Node child = node.get(i);
            if (child.isEof()) {
                break;
            }
            if (isFunctionDeclarationStatement(child)) {
                String fnName = child.getFirst().get(1).getText();
                lastFnDecl = context.get(fnName);
                continue;
            }
            progResult = eval(child, context);
            anyNonDecl = true;
            if (context.isError()) {
                throw errorAsException(context, child);
            }
        }
        return anyNonDecl ? progResult : lastFnDecl;
    }

    /**
     * Convert a context left in JS-error state ({@link CoreContext#isError()}) into the host-facing
     * {@link EngineException} — the single conversion that makes an uncaught JS {@code throw} look
     * JS-native to a Java caller (structured {@code jsErrorName} + {@code jsMessage}). Applied at the
     * top-level statement boundary ({@link #evalProgram}) and at the host-invocation boundary
     * ({@link JsFunctionNode#call} when a host calls a JS function directly, with no JS caller context),
     * so {@code someFn.call(null, args)} surfaces an uncaught throw exactly like {@code engine.eval}.
     *
     * @param node frames the host-facing (logging) message; the structured {@code jsErrorName}/
     *             {@code jsMessage} are framing-independent
     */
    static EngineException errorAsException(CoreContext context, Node node) {
        Object errorThrown = context.getErrorThrown();
        String errorMessage = null;
        String errorName = null;
        if (errorThrown instanceof JsObject jsError) {
            Object message = jsError.getMember("message");
            if (message instanceof String) {
                errorMessage = (String) message;
            }
            Object name = jsError.getMember("name");
            if (name instanceof String s && !s.isEmpty()) {
                errorName = s;
            } else if (jsError.getMember("constructor") instanceof JsFunction ctor
                    && ctor.getMember("name") instanceof String ctorName
                    && !ctorName.isEmpty()) {
                // User-defined error classes (e.g. test262's Test262Error) often omit
                // .name on the prototype; fall back to constructor.name so host callers
                // still see a meaningful error type.
                errorName = ctorName;
            }
        }
        // jsMessage is the unframed JS-side surface — what `e.message` in a
        // JS catch would see. Prefer the structured payload .message; fall
        // back to String.valueOf(errorThrown) for non-Error throws (`throw 42`,
        // `throw "x"`, and `throw null` — a legal authored throw whose value is
        // null, so dereferencing it here would turn the JS failure into a host
        // NPE and lose the authored-throw provenance). No "<Name>: " prefix
        // here — that's a getMessage() logging convenience, not the JS-side
        // .message contract.
        String jsMessage = errorMessage == null ? String.valueOf(errorThrown) : errorMessage;
        String rawMessage = jsMessage;
        // Keep a readable prefix in the host-facing message for logging,
        // but the structured errorName is what callers (like the test262
        // runner) should consult.
        if (errorName != null && !rawMessage.startsWith(errorName + ":")) {
            rawMessage = errorName + ": " + rawMessage;
        }
        String message = node.toStringError(rawMessage);
        boolean authored = context.isErrorAuthored();
        // a host exception that became a JS Error (e.g. a rejection crossing an await) stays the cause
        Throwable cause = errorThrown instanceof JsError je ? je.getJavaCause() : null;
        return new EngineException(message, cause, errorName, jsMessage,
                authored, authored ? errorThrown : null, authored ? context.getErrorAuthoredLine() : 0);
    }

    private static Object evalRefExpr(Node node, CoreContext context) {
        if (node.getFirst().type == NodeType.FN_ARROW_EXPR) { // arrow function
            return evalFnArrowExpr(node.getFirst(), context);
        }
        int slot = node.slot;
        if (slot >= 0) {
            Object[] frame = context.frame;
            if (frame != null) {
                Object v = frame[slot];
                if (v != SlotTable.UNDECLARED) {
                    if (v == SlotTable.TDZ) {
                        throw SlotTable.tdzError(node.getText());
                    }
                    return v;
                }
            }
        }
        return evalRefExprByName(node, context);
    }

    // The name-keyed tail of evalRefExpr, outlined so the slot fast path above
    // stays small enough to inline reliably — an at-threshold hot method here
    // flips whole benchmark rows run to run depending on JIT timing.
    private static Object evalRefExprByName(Node node, CoreContext context) {
        String varName = node.getText();
        if ("this".equals(varName)) {
            return context.getThisObject();
        }
        if (context.callArgs != null && "arguments".equals(varName)) {
            JsArray a = context.argumentsForRead();
            if (a != null) {
                return a;
            }
            // arrow frame with no enclosing function — ordinary resolution
        }
        BindingSlot s = context.resolve(varName);
        if (s == null) {
            throw JsErrorException.referenceError(varName + " is not defined");
        }
        return context.readSlot(s, varName);
    }

    private static Object evalReturnStmt(Node node, CoreContext context) {
        if (node.size() > 1) {
            Object value = eval(node.get(1), context);
            // `return somethingThatThrew()` — a callee that threw has already propagated its throw
            // onto THIS context (JsFunctionNode.bindArgsAndExecute), and stopAndReturn would clear
            // it and complete the function normally. The throw then no longer exists anywhere: a
            // surrounding try/catch never fires, and the host-call boundary sees a clean return.
            // Leave the context in its error state and let the exit unwind carry it.
            if (context.isStopped()) {
                return value;
            }
            return context.stopAndReturn(value);
        } else {
            // a valueless `return` completes with undefined, not null — the two are
            // distinct in JS-land (typeof, ===) even though the Java boundary
            // collapses undefined to null on the way out
            return context.stopAndReturn(Terms.UNDEFINED);
        }
    }

    private static Object evalStatement(Node node, CoreContext context) {
        if (isFunctionDeclarationStatement(node)) {
            // a declaration no block hoisted: the body of an `if` (Annex B.3.4) or a label
            return evalFnExpr(node.getFirst(), context, true);
        }
        node = node.getFirst(); // go straight to relevant node
        if (node.token.type == SEMI) { // ignore empty statements
            return Terms.UNDEFINED;
        }
        context.event(EventType.STATEMENT_ENTER, node);

        // Check interceptor before execution
        @SuppressWarnings("unchecked")
        RunInterceptor<Object> interceptor = (RunInterceptor<Object>) context.root.interceptor;
        DebugPointFactory<Object> pointFactory = null;
        Object point = null;
        if (interceptor != null && context.root.pointFactory != null) {
            @SuppressWarnings("unchecked")
            DebugPointFactory<Object> factory = (DebugPointFactory<Object>) context.root.pointFactory;
            pointFactory = factory;
            Token first = node.getFirstToken();
            String sourcePath = first.getResource() != null ? first.getResource().getRelativePath() : null;
            point = factory.create(DebugPointFactory.JS_STATEMENT, first.line, sourcePath, node, context);
            RunInterceptor.Action action = interceptor.beforeExecute(point);
            if (action == RunInterceptor.Action.SKIP) {
                context.event(EventType.STATEMENT_EXIT, node);
                return Terms.UNDEFINED;
            } else if (action == RunInterceptor.Action.WAIT) {
                action = interceptor.waitForResume();
                if (action == RunInterceptor.Action.SKIP) {
                    context.event(EventType.STATEMENT_EXIT, node);
                    return Terms.UNDEFINED;
                }
            }
        }

        try {
            Object statementResult;
            try {
                statementResult = eval(node, context);
            } catch (StackOverflowError e) {
                // a recursive built-in (JSON, array join, structuredClone) on a deep
                // structure has unwound its Java frames, so this statement's JS catch
                // sees the RangeError; the innermost statements of a JS recursion have
                // no such headroom and let the raw error pass to a frame that does
                throw JsErrorException.stackExceeded(e);
            }
            if (logger.isTraceEnabled() || Engine.DEBUG) {
                NodeType nodeType = node.type;
                if (nodeType != NodeType.EXPR && nodeType != NodeType.BLOCK) {
                    Token first = node.getFirstToken();
                    logger.trace("{}{} {} | {}", first.getResource(), first.getPositionDisplay(), statementResult, node);
                    if (Engine.DEBUG) {
                        System.out.println(first.getResource() + first.getPositionDisplay() + " " + statementResult + " | " + node);
                    }
                }
            }
            // Notify interceptor of successful execution
            if (interceptor != null && pointFactory != null) {
                if (point == null) {
                    Token first = node.getFirstToken();
                    String sourcePath = first.getResource() != null ? first.getResource().getRelativePath() : null;
                    point = pointFactory.create(DebugPointFactory.JS_STATEMENT, first.line, sourcePath, node, context);
                }
                interceptor.afterExecute(point, statementResult, null);
            }
            context.event(EventType.STATEMENT_EXIT, node);
            return statementResult;
        } catch (Exception e) {
            // Notify interceptor of failed execution
            if (interceptor != null && pointFactory != null) {
                if (point == null) {
                    Token first = node.getFirstToken();
                    String sourcePath = first.getResource() != null ? first.getResource().getRelativePath() : null;
                    point = pointFactory.create(DebugPointFactory.JS_STATEMENT, first.line, sourcePath, node, context);
                }
                interceptor.afterExecute(point, null, e);
            }
            if (context.root.listener != null) {
                Event event = new Event(EventType.STATEMENT_EXIT, context, node);
                ExitResult exitResult = context.root.listener.onError(event, e);
                if (exitResult != null && exitResult.ignoreError) {
                    return exitResult.returnValue;
                }
            }
            throw statementFailure(e, node);
        }
    }

    /**
     * What a statement's failure surfaces as: an {@link EngineException} naming the
     * statement's source position, or the exception itself when it is already one or
     * is a host's flow-control signal.
     */
    private static RuntimeException statementFailure(Exception e, Node node) {
        // Avoid wrapping already-wrapped JS errors (prevents duplicate error messages)
        if (e instanceof EngineException ee) {
            return ee;
        }
        // Flow-control signals from host functions are intentional — never wrap as errors
        if (e instanceof FlowControlSignal) {
            return (RuntimeException) e;
        }
        Token first = node.getFirstToken();
        // Carry engine-origin JS error identity across the host boundary
        // so EngineException.getJsErrorName() works without re-parsing the
        // message. Non-JsErrorException Java throwables intentionally
        // surface as-is (jsErrorName=null) — leaked Java exceptions are
        // engine bugs, not JS errors, and the unwrapped message + Java
        // cause chain preserves the IDE-hyperlinkable stack trace.
        String jsErrorName = null;
        String jsMessage = null;
        JsErrorException jex = findJsErrorException(e);
        if (jex != null) {
            Object nameVal = jex.payload.getMember("name");
            Object msgVal = jex.payload.getMember("message");
            jsErrorName = nameVal == null ? null : nameVal.toString();
            jsMessage = (msgVal == null || msgVal == Terms.UNDEFINED) ? null : msgVal.toString();
        }
        String body = e.getMessage();
        if (body == null || body.isEmpty()) {
            // A leaked Java throwable with no message (e.g. UnsupportedOperationException from
            // mutating an immutable collection, or a bare NPE) would render as "Error: null" — name
            // the exception type so the failure is self-describing instead of a dead end.
            body = e.getClass().getSimpleName();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("js failed:\n");
        sb.append("==========\n");
        if (first.getResource().isFile()) {
            sb.append("  File: ").append(first.getResource()).append("\n");
        }
        if (first.line != 0) {
            sb.append("  Line: ").append(first.line + 1).append(", Col: ").append(first.col).append("\n");
        }
        sb.append("  Code: ").append(first.getLineText().trim()).append("\n");
        sb.append("  Error: ").append(body).append("\n");
        sb.append("==========");
        if (first.getResource().isFile()) {
            // StringBuilder, not +: this can be the first run, on an almost exhausted stack
            // (runaway recursion), and a concat call site whose first link overflows is broken
            // for the life of the JVM
            System.err.println(new StringBuilder("file://").append(first.getResource().getUri().getPath())
                    .append(':').append(first.line + 1).append(':').append(first.col + 1).append(' ').append(e));
        }
        return new EngineException(sb.toString(), e, jsErrorName, jsMessage);
    }

    private static Object evalSwitchStmt(Node node, CoreContext context) {
        Object switchValue = eval(node.get(2), context);
        // §14.12 abrupt completion in the discriminant must skip the switch body.
        if (context.isStopped()) {
            return null;
        }
        // Clauses in source order — `default` may sit anywhere among the cases.
        // §14.12.9: every CaseClause is tested in order; the DefaultClause is entered
        // only if none matched, and execution then falls through the clauses after it.
        List<Node> clauses = new ArrayList<>();
        int defaultAt = -1;
        for (int i = 0, n = node.size(); i < n; i++) {
            Node child = node.get(i);
            if (child.isToken()) {
                continue;
            }
            if (child.type == NodeType.DEFAULT_BLOCK) {
                defaultAt = clauses.size();
                clauses.add(child);
            } else if (child.type == NodeType.CASE_BLOCK) {
                clauses.add(child);
            }
        }
        // §14.12.11: the entire CaseBlock runs in ONE new declarative environment —
        // case expressions included. Lexical declarations in any clause are shared
        // across clauses and invisible outside the switch.
        context.enterScope(ContextScope.BLOCK, node);
        context.event(EventType.CONTEXT_ENTER, node);
        instantiateLexicalScope(node, context);
        Object result = Terms.UNDEFINED;
        try {
            for (Node clause : clauses) {
                hoistFunctionDeclarations(clause, context);
            }
            int enterAt = -1;
            for (int i = 0; i < clauses.size(); i++) {
                if (i == defaultAt) {
                    continue;
                }
                Node caseNode = clauses.get(i);
                Object caseValue = eval(caseNode.get(1), context);
                // Abrupt completion in a CaseClause expression propagates.
                if (context.isStopped()) {
                    return null;
                }
                // §14.12.9 CaseClauseIsSelected uses IsStrictlyEqual — NaN matches nothing
                boolean matched = Terms.strictEq(switchValue, caseValue);
                context.event(EventType.BRANCH, caseNode, matched);
                if (matched) {
                    enterAt = i;
                    break;
                }
            }
            if (enterAt < 0) {
                enterAt = defaultAt;
            }
            if (enterAt < 0) {
                return Terms.UNDEFINED;
            }
            for (int i = enterAt; i < clauses.size(); i++) {
                Node clause = clauses.get(i);
                // CASE_BLOCK: [CASE, expr, COLON, stmt...]; DEFAULT_BLOCK: [DEFAULT, COLON, stmt...]
                for (int j = clause.type == NodeType.CASE_BLOCK ? 3 : 2, m = clause.size(); j < m; j++) {
                    result = eval(clause.get(j), context);
                    if (context.isStopped()) {
                        return result;
                    }
                }
            }
            return result;
        } finally {
            context.event(EventType.CONTEXT_EXIT, node);
            context.exitScope();
            // break was consumed by this switch — don't propagate to parent block
            if (context.isBreaking() && targetsStatement(context, node)) {
                context.reset();
            }
        }
    }

    private static Object evalThrowStmt(Node node, CoreContext context) {
        Object result = eval(node.get(1), context);
        // `throw makeError()` where building the error is itself what failed: the inner throw is
        // already on this context and is the real cause. Overwriting it with whatever the failed
        // expression evaluated to loses it — and that value is typically nothing at all, which is
        // how this surfaced as a bare NullPointerException rather than as a JS error.
        if (context.isStopped()) {
            return result;
        }
        return context.stopAndThrowAuthored(result, node.getFirstToken().line + 1);
    }

    /**
     * Walks the cause chain looking for a {@link JsErrorException}. Returns it
     * when found, or {@code null} otherwise. Used at both the JS-catch boundary
     * ({@link #evalTryStmt}) and the host boundary ({@link #evalStatement}) to
     * read the structured JS-error payload without re-parsing messages.
     */
    /**
     * {@code await expr}. A rejection comes back through the ordinary JS throw
     * path (the same {@code stopAndThrow} an explicit {@code throw} uses), so a
     * surrounding {@code try/catch} sees it exactly as it would a sync throw.
     */
    private static Object evalAwaitExpr(Node node, CoreContext context) {
        Object value = eval(node.get(1), context);
        if (context.isStopped()) {
            return value;
        }
        try {
            return AsyncSupport.await(value, context);
        } catch (AsyncSupport.AwaitRejection e) {
            context.stopAndThrow(e.reason);
            return Terms.UNDEFINED;
        }
    }

    /**
     * {@code yield x} / {@code yield* iterable}. Node shape:
     * [yield-token, STAR?, EXPR?]. Runs only on a generator's vthread —
     * {@link GeneratorActivation#current()} is the brand.
     */
    private static Object evalYieldExpr(Node node, CoreContext context) {
        GeneratorActivation act = GeneratorActivation.current();
        if (act == null) {
            throw JsErrorException.syntaxError("yield is only valid inside a generator function");
        }
        boolean star = node.size() > 1 && node.get(1).isToken()
                && node.get(1).token.type == TokenType.STAR;
        Node operandNode = null;
        if (star) {
            operandNode = node.get(2);
        } else if (node.size() > 1) {
            operandNode = node.get(1);
        }
        Object operand = operandNode == null ? Terms.UNDEFINED : eval(operandNode, context);
        if (context.isStopped()) {
            return operand;
        }
        if (star) {
            return evalYieldStar(operand, context, act);
        }
        return applyResume(act.yieldAndReceive(operand), context);
    }

    // Maps a driver resume input onto the interpreter's completion machinery
    // at the yield site: NEXT is the yield's value; THROW is a cooperative
    // throw (catchable, finally runs); RETURN is a return completion (finally
    // runs via evalTryStmt's save/clear/restore — and a yield inside that
    // finally suspends normally, the pending completion parked on this
    // vthread's own stack).
    private static Object applyResume(GeneratorActivation.ResumeSignal sig, CoreContext context) {
        return switch (sig.kind) {
            case NEXT -> sig.value;
            case THROW -> {
                context.stopAndThrow(sig.value);
                yield Terms.UNDEFINED;
            }
            case RETURN -> {
                context.stopAndReturn(sig.value);
                yield Terms.UNDEFINED;
            }
        };
    }

    /**
     * {@code yield*} delegation, spec §27.5.3.7 — an explicit state machine
     * over the raw iterator record (iterator object + its methods invoked
     * with arguments), NOT the value-only JsIterator walk: sent values,
     * throw/return forwarding, and the delegate's final completion value all
     * survive. Each re-yield goes through the same activation handoff, so
     * the next resume kind comes from whatever the driver sends.
     */
    private static Object evalYieldStar(Object operand, CoreContext context, GeneratorActivation act) {
        // GetIterator: call operand[@@iterator]() with operand as `this`
        JsIterator probe = null; // only to reuse getIterator's TypeError wording on non-iterables
        Object iteratorFn = operand instanceof ObjectLike ol
                ? ol.getMember(IterUtils.SYMBOL_ITERATOR, ol, context) : null;
        ObjectLike iterObj;
        if (iteratorFn instanceof JsCallable callable && operand instanceof ObjectLike receiver) {
            Object iter = callWith(callable, receiver, context);
            if (context.isStopped()) {
                return Terms.UNDEFINED;
            }
            if (!(iter instanceof ObjectLike io)) {
                throw JsErrorException.typeError("Result of the Symbol.iterator method is not an object");
            }
            iterObj = io;
        } else {
            // strings / raw lists / Java iterables — wrap the engine iterator
            // in the standard iterator-object shape so one loop serves all
            probe = IterUtils.getIterator(operand, context);
            iterObj = IterUtils.toIteratorObject(probe);
        }
        GeneratorActivation.ResumeKind kind = GeneratorActivation.ResumeKind.NEXT;
        Object sent = Terms.UNDEFINED;
        while (true) {
            Object step;
            switch (kind) {
                case NEXT -> {
                    step = invokeIteratorMethod(iterObj, "next", sent, context, true);
                    if (context.isStopped()) {
                        return Terms.UNDEFINED;
                    }
                }
                case THROW -> {
                    Object throwFn = iterObj.getMember("throw", iterObj, context);
                    if (context.isStopped()) {
                        return Terms.UNDEFINED; // a throwing `throw` getter wins outright
                    }
                    if (throwFn == null || throwFn == Terms.UNDEFINED) {
                        // ABSENT throw: close the delegate (validating
                        // return()'s result when present), then TypeError
                        Object closed = invokeIteratorMethod(iterObj, "return", null, context, false);
                        if (context.isStopped()) {
                            return Terms.UNDEFINED;
                        }
                        if (closed != null && !(closed instanceof ObjectLike)) {
                            throw JsErrorException.typeError("iterator result is not an object");
                        }
                        throw JsErrorException.typeError(
                                "The iterator does not provide a 'throw' method");
                    }
                    if (!(throwFn instanceof JsCallable throwCallable)) {
                        // GetMethod: a PRESENT non-callable throws immediately,
                        // with no iterator close
                        throw JsErrorException.typeError("iterator.throw is not a function");
                    }
                    step = invokeIteratorCallable(iterObj, throwCallable, sent, context);
                    if (context.isStopped()) {
                        return Terms.UNDEFINED;
                    }
                    if (!(step instanceof ObjectLike)) {
                        throw JsErrorException.typeError("iterator result is not an object");
                    }
                }
                case RETURN -> {
                    Object returned = invokeIteratorMethod(iterObj, "return", sent, context, false);
                    if (context.isStopped()) {
                        return Terms.UNDEFINED;
                    }
                    if (returned == null) {
                        // no return method: propagate the return completion
                        context.stopAndReturn(sent);
                        return Terms.UNDEFINED;
                    }
                    if (!(returned instanceof ObjectLike)) {
                        throw JsErrorException.typeError("iterator result is not an object");
                    }
                    step = returned;
                }
                default -> throw new IllegalStateException();
            }
            ObjectLike stepObj = (ObjectLike) step;
            boolean done = Terms.isTruthy(stepObj.getMember("done", stepObj, context));
            if (context.isStopped()) {
                return Terms.UNDEFINED;
            }
            Object value = stepObj.getMember("value", stepObj, context);
            if (context.isStopped()) {
                return Terms.UNDEFINED;
            }
            if (value == null) {
                value = Terms.UNDEFINED;
            }
            if (done) {
                if (kind == GeneratorActivation.ResumeKind.RETURN) {
                    // the original return completion continues outward with
                    // the delegate's final value (outer finally still runs)
                    context.stopAndReturn(value);
                    return Terms.UNDEFINED;
                }
                return value; // NEXT / THROW: yield* evaluates to the final value
            }
            GeneratorActivation.ResumeSignal sig = act.yieldAndReceive(value);
            kind = sig.kind;
            sent = sig.value;
        }
    }

    /** Invoke {@code iterObj[name](arg)} with {@code iterObj} as `this`.
     *  Spec GetMethod semantics: a nullish member is absent (TypeError when
     *  {@code required}, null return otherwise — caller decides); a PRESENT
     *  non-callable member is always a TypeError. A null {@code arg} means
     *  call with no arguments. Cooperative errors surface via
     *  context.isStopped(). */
    private static Object invokeIteratorMethod(ObjectLike iterObj, String name, Object arg,
                                               CoreContext context, boolean required) {
        Object fn = iterObj.getMember(name, iterObj, context);
        if (context.isStopped()) {
            return Terms.UNDEFINED;
        }
        if (fn == null || fn == Terms.UNDEFINED) {
            if (required) {
                throw JsErrorException.typeError("iterator." + name + " is not a function");
            }
            return null;
        }
        if (!(fn instanceof JsCallable callable)) {
            throw JsErrorException.typeError("iterator." + name + " is not a function");
        }
        Object result = invokeIteratorCallable(iterObj, callable, arg, context);
        if (!context.isStopped() && required && !(result instanceof ObjectLike)) {
            throw JsErrorException.typeError("iterator result is not an object");
        }
        return result;
    }

    private static Object invokeIteratorCallable(ObjectLike iterObj, JsCallable callable,
                                                 Object arg, CoreContext context) {
        Object savedThis = context.thisObject;
        context.thisObject = iterObj;
        try {
            return call(callable, context, arg == null ? new Object[0] : new Object[]{arg});
        } finally {
            context.thisObject = savedThis;
        }
    }

    private static Object callWith(JsCallable callable, ObjectLike receiver, CoreContext context) {
        Object savedThis = context.thisObject;
        context.thisObject = receiver;
        try {
            return call(callable, context, new Object[0]);
        } finally {
            context.thisObject = savedThis;
        }
    }

    private static JsErrorException findJsErrorException(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof JsErrorException jex) return jex;
            Throwable next = cur.getCause();
            if (next == null || next == cur) return null;
            cur = next;
        }
        return null;
    }

    /**
     * Build the {@link JsError} that JS code observes in a {@code catch} clause.
     * Prefers a structured {@link JsErrorException} payload from the cause
     * chain; otherwise wraps the throwable as a generic {@code Error} via
     * {@link JsErrorException#wrap(Throwable)} so the JS-visible value carries
     * a real {@link JsErrorPrototype#ERROR} prototype (and thus an inheritable
     * {@code .constructor}, spec-shape {@code instanceof Error}, etc.) while
     * the original Java throwable is preserved as the cause for IDE
     * stack-trace hyperlinks.
     */
    static JsError buildCaughtError(Throwable e) {
        JsErrorException jex = findJsErrorException(e);
        if (jex != null) return jex.payload;
        Throwable cause = e;
        while (cause instanceof EngineException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return JsErrorException.wrap(cause).payload;
    }

    private static Object evalTryStmt(Node node, CoreContext context) {
        Object tryValue;
        try {
            tryValue = eval(node.get(1), context);
        } catch (RuntimeException e) {
            // FlowControlSignal (e.g. template redirect) is intentional — never JS-catch
            if (e instanceof FlowControlSignal) {
                throw e;
            }
            // Host-initiated cancel — JS try/catch must not swallow it
            if (e instanceof EngineInterruptedException) {
                throw e;
            }
            JsError errObj = buildCaughtError(e);
            // Engine-raised errors (JsErrorException.typeError and friends) are
            // built deep inside built-ins with no context to hand; this is the
            // first place one becomes a JS value, so stamp `.stack` here. A
            // no-op for errors the JS `new Error(...)` path already captured.
            errObj.captureStack(context);
            context.stopAndThrow(errObj);
            tryValue = null;
        }
        Node finallyBlock = null;
        // a host exception that escaped the catch block: rethrown as-is once the finally has run
        RuntimeException pending = null;
        if (node.get(2).token.type == CATCH) {
            // The CatchParameter is optional, so the catch block — and therefore the
            // `finally` keyword after it — sits at one of two offsets.
            boolean hasParam = node.get(3).token.type == L_PAREN;
            int catchBlockAt = hasParam ? 6 : 3;
            if (node.size() > catchBlockAt + 1) {
                finallyBlock = node.get(catchBlockAt + 2);
            }
            if (context.isError()) {
                Object errorThrown = context.getErrorThrown();
                context.reset(); // Clear error before entering catch
                context.enterScope(ContextScope.CATCH, node);
                context.event(EventType.CONTEXT_ENTER, node);
                try {
                    try {
                        if (hasParam) {
                            Node param = node.get(4);
                            if (param.type == NodeType.LIT_ARRAY || param.type == NodeType.LIT_OBJECT) {
                                // Destructuring CatchParameter (`catch ([a,b])` / `catch ({e})`).
                                // BindScope.VAR → toScope null → each leaf declares with the same
                                // current-scope semantics as the bare-ident context.put below.
                                destructurePattern(param, context, BindScope.VAR, errorThrown, true);
                            } else {
                                context.put(param.getText(), errorThrown);
                            }
                        }
                        // a catch parameter that threw while binding: the block does not run
                        tryValue = context.isStopped() ? null : eval(node.get(catchBlockAt), context);
                    } catch (RuntimeException e) {
                        if (finallyBlock == null || e instanceof FlowControlSignal
                                || e instanceof EngineInterruptedException) {
                            throw e;
                        }
                        pending = e;
                        tryValue = null;
                    }
                    if (context.isError()) { // catch threw error
                        tryValue = null;
                    }
                } finally {
                    context.event(EventType.CONTEXT_EXIT, node);
                    context.exitScope();
                }
            }
        } else if (node.get(2).token.type == FINALLY) {
            finallyBlock = node.get(3);
        }
        if (finallyBlock != null) {
            // Save the WHOLE completion the try (or catch) left, then clear it, so the finally
            // block is evaluated against a clean context. Clearing only on the error path left an
            // exitType of RETURN — or BREAK, or CONTINUE — in place, and a block stops at its first
            // statement when its context is already stopped (see evalBlock). A multi-statement
            // finally after `return` therefore ran only its first statement and silently skipped
            // the rest of the cleanup, which is the one thing a finally block exists to do.
            ExitType savedExit = context.getExitType();
            String savedLabel = context.getExitLabel();
            Object savedReturn = context.getReturnValue();
            Object savedError = context.getErrorThrown();
            boolean savedAuthored = context.isErrorAuthored();
            int savedAuthoredLine = context.getErrorAuthoredLine();
            if (savedExit != null) {
                context.reset();
            }
            context.enterScope(ContextScope.BLOCK, node);
            context.event(EventType.CONTEXT_ENTER, node);
            try {
                eval(finallyBlock, context);
            } finally {
                context.event(EventType.CONTEXT_EXIT, node);
                context.exitScope();
            }
            // A finally that completes abruptly REPLACES what the try or catch left; only a normal
            // completion restores it. That is the whole rule, and it is what makes
            // `try { throw 'x' } finally { return 42 }` return 42 — and what makes a throw raised
            // in here the one that propagates. It used to be raised as a Java RuntimeException
            // instead, which no JS `catch` could ever see.
            if (context.getExitType() == null) {
                if (pending != null) {
                    throw pending;
                }
                if (savedExit != null) {
                    context.restoreCompletion(savedExit, savedLabel, savedReturn, savedError,
                            savedAuthored, savedAuthoredLine);
                }
            }
        }
        return tryValue;
    }

    private static Object evalTypeofExpr(Node node, CoreContext context) {
        Node operand = node.get(1);
        if (isUnresolvableReference(operand, context)) {
            return "undefined";
        }
        return Terms.typeOf(eval(operand, context));
    }

    // §13.5.3: only an unresolvable Reference reads as "undefined" — a bare identifier,
    // through any parens, that names no binding. Every other operand evaluates normally
    // and its abrupt completion propagates (`typeof null.x`, `typeof f()`, a TDZ read).
    private static boolean isUnresolvableReference(Node n, CoreContext context) {
        while (true) {
            if (n.type == NodeType.PAREN_EXPR) {
                n = n.get(1);
            } else if ((n.type == NodeType.EXPR || n.type == NodeType.EXPR_LIST) && n.size() == 1) {
                n = n.getFirst();
            } else {
                break;
            }
        }
        if (n.type != NodeType.REF_EXPR || n.getFirst().type == NodeType.FN_ARROW_EXPR) {
            return false;
        }
        int slot = n.slot;
        if (slot >= 0 && context.frame != null && context.frame[slot] != SlotTable.UNDECLARED) {
            return false;
        }
        String name = n.getText();
        if ("this".equals(name)
                || (context.callArgs != null && "arguments".equals(name) && context.argumentsForRead() != null)) {
            return false;
        }
        return context.resolve(name) == null;
    }

    private static Object evalUnaryExpr(Node node, CoreContext context) {
        Object unaryValue = eval(node.get(1), context);
        return switch (node.getFirst().token.type) {
            case NOT -> !Terms.isTruthy(unaryValue);
            case TILDE -> Terms.bitNot(unaryValue, context);
            case VOID -> Terms.UNDEFINED; // operand evaluated for side effects, result discarded
            default -> throw new RuntimeException("unexpected operator: " + node.getFirst());
        };
    }

    private static Object evalVarStmt(Node node, CoreContext context) {
        BindScope bindScope = switch (node.getFirstToken().type) {
            case CONST -> BindScope.CONST;
            case LET -> BindScope.LET;
            default -> BindScope.VAR;
        };
        Object lastValue = Terms.UNDEFINED;
        for (int i = 0, n = node.size(); i < n; i++) {
            Node child = node.get(i);
            if (child.type != NodeType.VAR_DECL) {
                continue;
            }
            Node binding = child.getFirst();
            Object value;
            boolean initialized;
            if (child.size() > 2) { // binding, EQ, expr
                value = eval(child.get(2), context);
                if (context.isStopped()) {
                    // no value to bind: the binding keeps what it had, and a pattern has
                    // nothing to destructure. The declarators after it do not run either.
                    return Terms.UNDEFINED;
                }
                initialized = true;
                if (binding.isToken()) {
                    inferName(value, child.get(2), binding);
                }
            } else if (bindScope == BindScope.VAR && binding.isToken()) {
                // §14.3.2.1: no initializer, no write — the hoisted binding keeps its value
                context.declareVar(binding.getText());
                lastValue = Terms.UNDEFINED;
                continue;
            } else {
                // §14.3.1.2: a let (or var) declarator with no initializer INITIALIZES the binding to
                // undefined — the TDZ ends at the declaration, it does not outlive it; only a const
                // declarator stays uninitialized (a missing const initializer is a syntax error)
                value = Terms.UNDEFINED;
                initialized = bindScope != BindScope.CONST;
            }
            evalAssign(binding, context, bindScope, value, initialized);
            if (context.isStopped()) { // a pattern threw while binding
                return Terms.UNDEFINED;
            }
            lastValue = value;
        }
        return lastValue;
    }

    /** §14.11.2: the body runs in an object environment over the expression's value
     *  ({@link WithContext}), whose completion is then this context's. */
    private static Object evalWithStmt(Node node, CoreContext context) {
        Object value = eval(node.get(2), context);
        if (context.isStopped()) {
            return null;
        }
        if (value == null || value == Terms.UNDEFINED) {
            throw JsErrorException.typeError("cannot convert " + value + " to object");
        }
        ObjectLike object = Terms.toObjectLike(value);
        if (object == null) {
            throw JsErrorException.typeError("cannot convert value to object");
        }
        WithContext withContext = new WithContext(context, node, object);
        Object result = eval(node.getLast(), withContext);
        if (withContext.getExitType() != null) {
            context.restoreCompletion(withContext.getExitType(), withContext.getExitLabel(),
                    withContext.getReturnValue(), withContext.getErrorThrown(),
                    withContext.isErrorAuthored(), withContext.getErrorAuthoredLine());
        }
        return result;
    }

    private static Object evalWhileStmt(Node node, CoreContext context) {
        context.enterScope(ContextScope.LOOP_INIT, node);
        context.event(EventType.CONTEXT_ENTER, node);
        Node whileBody = node.getLast();
        Node whileExpr = node.get(2);
        Object whileResult = Terms.UNDEFINED;
        try {
            while (true) {
                checkInterrupted();
                Object whileCondition = eval(whileExpr, context);
                // §14.7.3 abrupt completion in the loop-test expression must skip the
                // body. Without this guard a thrown error in the condition is returned
                // as a truthy JsError and the body silently runs.
                if (context.isStopped()) {
                    break;
                }
                if (!Terms.isTruthy(whileCondition)) {
                    break;
                }
                whileResult = eval(whileBody, context);
                if (context.isStopped()) {
                    if (context.isContinuing() && targetsStatement(context, node)) {
                        context.reset();
                    } else { // break, return or throw
                        break;
                    }
                }
            }
        } finally {
            // break was consumed by this loop — don't propagate to parent block
            if (context.isBreaking() && targetsStatement(context, node)) {
                context.reset();
            }
            context.event(EventType.CONTEXT_EXIT, node);
            context.exitScope();
        }
        return whileResult;
    }

    private static Object evalDoWhileStmt(Node node, CoreContext context) {
        context.enterScope(ContextScope.LOOP_INIT, node);
        context.event(EventType.CONTEXT_ENTER, node);
        Node doBody = node.get(1);
        Node doExpr = node.get(4);
        Object doResult = Terms.UNDEFINED;
        try {
            while (true) {
                checkInterrupted();
                doResult = eval(doBody, context);
                if (context.isStopped()) {
                    if (context.isContinuing() && targetsStatement(context, node)) {
                        context.reset();
                    } else { // break, return or throw
                        break;
                    }
                }
                Object doCondition = eval(doExpr, context);
                // §14.7.2 abrupt completion in the loop-test expression must exit the loop.
                if (context.isStopped()) {
                    break;
                }
                if (!Terms.isTruthy(doCondition)) {
                    break;
                }
            }
        } finally {
            // break was consumed by this loop — don't propagate to parent block
            if (context.isBreaking() && targetsStatement(context, node)) {
                context.reset();
            }
            context.event(EventType.CONTEXT_EXIT, node);
            context.exitScope();
        }
        return doResult;
    }

    static Object eval(Node node, CoreContext context) {
        return switch (node.type) {
            case ASSIGN_EXPR -> evalAssignExpr(node, context);
            case BLOCK -> evalBlock(node, context);
            case BREAK_STMT -> evalBreakStmt(node, context);
            case CONTINUE_STMT -> evalContinueStmt(node, context);
            case LABELLED_STMT -> evalLabelledStmt(node, context);
            case DELETE_EXPR -> evalDeleteExpr(node, context);
            case EXPR -> evalExpr(node, context);
            case EXPR_LIST -> evalExprList(node, context);
            case LIT_EXPR -> evalLitExpr(node, context);
            case FN_EXPR -> evalFnExpr(node, context);
            case FN_ARROW_EXPR -> evalFnArrowExpr(node, context);
            case FN_CALL_EXPR -> chainStepResult(evalFnCall(node, context, false), node);
            case FN_TAGGED_TEMPLATE_EXPR -> chainStepResult(evalFnTaggedTemplate(node, context), node);
            case FOR_STMT -> evalForStmt(node, context);
            case IF_STMT -> evalIfStmt(node, context);
            case INSTANCEOF_EXPR -> evalInstanceOfExpr(node, context);
            case IN_EXPR -> evalInExpr(node, context);
            // only reachable in error-recovery mode, which skips the early-error walk
            case PRIVATE_NAME_EXPR -> throw JsErrorException.syntaxError(
                    "unexpected private name " + node.getText());
            case LOGIC_EXPR -> evalLogicExpr(node, context);
            case LOGIC_AND_EXPR -> evalLogicAndExpr(node, context);
            case LOGIC_NULLISH_EXPR -> evalLogicNullishExpr(node, context);
            case LOGIC_BIT_EXPR -> evalLogicBitExpr(node, context);
            case LOGIC_TERN_EXPR -> evalLogicTernExpr(node, context);
            case MATH_ADD_EXPR -> evalMathAddExpr(node, context);
            case MATH_EXP_EXPR -> evalMathExpExpr(node, context);
            case MATH_MUL_EXPR -> evalMathMulExpr(node, context);
            case MATH_POST_EXPR -> evalMathPostExpr(node, context);
            case MATH_PRE_EXPR -> evalMathPreExpr(node, context);
            case NEW_EXPR -> evalNewExpr(node, context);
            case PAREN_EXPR -> eval(node.get(1), context);
            case CLASS_EXPR -> evalClassExpr(node, context);
            case SUPER_EXPR -> evalSuperBase(context); // base for super.x / super[x] reads

            case PROGRAM -> evalProgram(node, context);
            case REF_EXPR -> evalRefExpr(node, context);
            case REF_BRACKET_EXPR -> chainStepResult(PropertyAccess.get(node, context), node);
            case REF_DOT_EXPR -> {
                // Special case: `a?.(args)` parses as REF_DOT_EXPR[base, FN_CALL_EXPR[?., (, args, )]]
                // — dispatch as a call rather than a property get so the function is invoked.
                Node second = node.size() > 1 ? node.get(1) : null;
                Object result = (second != null && second.type == NodeType.FN_CALL_EXPR)
                        ? evalOptionalCall(node, context)
                        : PropertyAccess.get(node, context);
                yield chainStepResult(result, node);
            }
            case RETURN_STMT -> evalReturnStmt(node, context);
            case STATEMENT -> evalStatement(node, context);
            case SWITCH_STMT -> evalSwitchStmt(node, context);
            case THROW_STMT -> evalThrowStmt(node, context);
            case TRY_STMT -> evalTryStmt(node, context);
            case TYPEOF_EXPR -> evalTypeofExpr(node, context);
            case UNARY_EXPR -> evalUnaryExpr(node, context);
            // `await <expr>` — parse-level support only for now: the operand is evaluated
            // and passed through unchanged. There are no promises to unwrap yet, and an
            // async function runs synchronously, so awaiting an already-settled value is
            // the identity. The runtime phase replaces this with the real unwrap.
            case AWAIT_EXPR -> evalAwaitExpr(node, context);
            case YIELD_EXPR -> evalYieldExpr(node, context);
            case VAR_STMT -> evalVarStmt(node, context);
            case WHILE_STMT -> evalWhileStmt(node, context);
            case WITH_STMT -> evalWithStmt(node, context);
            case DO_WHILE_STMT -> evalDoWhileStmt(node, context);
            default -> throw new RuntimeException(node.toStringError("eval - unexpected node"));
        };
    }

}
