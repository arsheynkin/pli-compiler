package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Resolution of calls: of Java methods and of procedures, with their arguments.
 */
abstract class ResolveCalls extends ResolveRefs {
    /** A call of procedure p, or (via != null) through ENTRY variable via whose signature is p. */
    /** a call of an OPTIONS(JAVA) entry: the arguments, and the Java method that suits them */
    void resolveJavaCall(Ref r, Proc p, Block b, Ctx ctx, boolean allowVoid) {
        boolean assigning = javaAssign;
        javaAssign = false; // not for the arguments
        r.kind = RefKind.CALL;
        r.proc = p;
        List<Expr> args = r.args == null ? new ArrayList<>() : r.args;
        r.args = args;
        if (p.checked && args.size() != p.params.size())
            throw new CompileError(r.line, p.name + " expects " + n(p.params.size(), "argument") + ", but " + given(args.size()));
        List<JavaLink.ArgShape> shapes = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            Expr a = args.get(i);
            if (a instanceof Star) throw new CompileError(r.line, "an argument of the OPTIONS(JAVA) entry " + p.name + " cannot be omitted");
            Var param = p.checked && !p.params.get(i).noDesc ? p.params.get(i) : null;
            boolean wantArray = param != null ? param.isArray() : plainArray(a, b);
            // a procedure named without an argument list is the procedure itself (for a callback)
            entryCtx = true;
            Type at;
            try {
                at = resolveExpr(a, b, ctx, wantArray);
            } finally {
                entryCtx = false;
            }
            if (at.kind == Kind.VOID) throw new CompileError(r.line, "argument " + (i + 1) + " of " + p.name + " has no value");
            boolean isArray = a instanceof Ref && ((Ref) a).kind == RefKind.ARRAY;
            if (wantArray && !isArray)
                throw new CompileError(r.line, "argument " + (i + 1) + " of " + p.name + " must be an array");
            if (isArray) {
                if (!plainArray(a, b))
                    throw new CompileError(r.line, "argument " + (i + 1) + " of " + p.name + ": only a whole array that is"
                            + " stored as one (not DEFINED or in a UNION) can be passed to a Java method");
                Var av = ((Ref) a).var;
                if (param != null && !(av.type.sameStorage(param.type) || param.type.len < 0 && av.type.kind == param.type.kind))
                    throw new CompileError(r.line, "array argument " + (i + 1) + " of " + p.name + " must have element type "
                            + param.type + " (it has " + av.type + ")");
                shapes.add(new JavaLink.ArgShape(av.type, true));
            } else if (at.kind == Kind.ENTRY) {
                // a PL/I procedure for a Java interface (a callback)
                Proc cb = a instanceof Ref ? (((Ref) a).kind == RefKind.ENTRYVAL ? ((Ref) a).proc : ((Ref) a).var != null ? ((Ref) a).var.sig : null) : null;
                if (cb == null)
                    throw new CompileError(r.line, "argument " + (i + 1) + " of " + p.name + ": an ENTRY given to Java must be a"
                            + " procedure, or an ENTRY variable declared with its parameters and RETURNS");
                if (cb.javaClass != null)
                    throw new CompileError(r.line, "argument " + (i + 1) + " of " + p.name + ": " + cb.name
                            + " is itself a Java method (OPTIONS(JAVA)); give Java a PL/I procedure");
                if (!cb.checked || cb.params == null)
                    throw new CompileError(r.line, "argument " + (i + 1) + " of " + p.name + ": " + cb.name
                            + " must be declared with its parameter descriptors, ENTRY(...), to be given to Java");
                usesTasks = true; // a callback may run on another thread: PUT statements are serialised
                shapes.add(new JavaLink.ArgShape(at, false, cb));
            } else {
                // a POINTER goes to Java as it is, for a parameter of class Object (and SQLDATA and SQLIND to pli.db.Sql)
                boolean ptr = at.kind == Kind.PTR && at.handleOf() == null;
                boolean sqldaPtr = ptr && (p.name.equals("PLISQL$TOVAR") || p.name.equals("PLISQL$FROMVAR"));
                if (!at.isData() && at.kind != Kind.JOBJ && !at.isNullPtr() && !sqldaPtr && p.name.startsWith("PLISQL$"))
                    throw new CompileError(r.line, "EXEC SQL: a host variable is " + Type.an(at) + "; host variables are"
                            + " numbers, character strings and BIT(1) values");
                if (!at.isData() && at.kind != Kind.JOBJ && !at.isNullPtr() && !ptr)
                    throw new CompileError(r.line, "argument " + (i + 1) + " of " + p.name + " is " + Type.an(at)
                        + ", which cannot be passed to a Java method");
                if (param != null) checkAssignable(at, param.type, r.line, true);
                shapes.add(new JavaLink.ArgShape(param != null ? param.type : at, false));
            }
        }
        Class<?> cls = JavaLink.findClass(p.javaClass, p.name, r.line);
        java.lang.reflect.Member m;
        try {
            m = JavaLink.choose(cls, p.javaMethod, shapes, p.name, r.line);
        } catch (CompileError ce) {
            throw callbackHint(ce, cls, p.javaMethod, shapes);
        }
        r.jmethod = m;
        if (m instanceof java.lang.reflect.Executable) {
            Class<?>[] pts = ((java.lang.reflect.Executable) m).getParameterTypes();
            int first = JavaLink.isInstance(m) ? 1 : 0;
            for (int i = 0; i < pts.length; i++) {
                JavaLink.ArgShape sh = shapes.get(first + i);
                if (sh.entry == null) continue;
                if (r.jsigs == null) r.jsigs = new String[shapes.size()];
                r.jsigs[first + i] = JavaLink.callbackSig(pts[i], sh.entry);
            }
        }
        r.jowner = JavaLink.owner(cls, m);
        if (assigning) {
            if (!(m instanceof java.lang.reflect.Field))
                throw new CompileError(r.line, p.name + " is " + JavaLink.signature(m) + ", a "
                        + (m instanceof java.lang.reflect.Constructor ? "constructor" : "method")
                        + "; only a Java field can be assigned to");
            if (java.lang.reflect.Modifier.isFinal(m.getModifiers()))
                throw new CompileError(r.line, p.name + ": " + JavaLink.signature(m) + " is final, so it cannot be assigned to");
            if (p.ret.kind == Kind.VOID)
                throw new CompileError(r.line, p.name + " needs RETURNS(...) to be assigned to: the PL/I type of "
                        + JavaLink.signature(m) + ", which the value is converted to first");
            // the value becomes RETURNS(...), then the field's class, as an argument of a call would
            if (JavaLink.score(((java.lang.reflect.Field) m).getType(), new JavaLink.ArgShape(p.ret, false)) < 0)
                throw new CompileError(r.line, p.name + ": a " + p.ret + " cannot be stored in " + JavaLink.signature(m));
            r.type = p.ret;
            return;
        }
        if (p.ret.kind != Kind.VOID) {
            if (JavaLink.valueClass(m) == void.class)
                throw new CompileError(r.line, p.name + " has RETURNS(" + p.ret + "), but " + JavaLink.signature(m) + " returns nothing");
            checkAssignable(JavaLink.resultType(JavaLink.valueClass(m), p.ret), p.ret, r.line, false);
        } else if (!allowVoid) {
            throw new CompileError(r.line, "OPTIONS(JAVA) entry " + p.name + " has no RETURNS attribute and cannot be used as a"
                    + " function (declare RETURNS(...) for the result of " + JavaLink.signature(m) + ")");
        }
        r.type = p.ret;
    }

    /** no method fits, and a procedure was given: say why it does not suit the interfaces it might have been */
    static CompileError callbackHint(CompileError ce, Class<?> cls, String name, List<JavaLink.ArgShape> shapes) {
        boolean anyEntry = false;
        for (JavaLink.ArgShape sh : shapes) anyEntry |= sh.entry != null;
        if (!anyEntry || !ce.getMessage().contains("can take")) return ce;
        java.util.Set<String> why = new java.util.LinkedHashSet<>();
        List<java.lang.reflect.Executable> cands = new ArrayList<>();
        if (name.equals("new")) cands.addAll(List.of(cls.getConstructors()));
        else for (java.lang.reflect.Method m : cls.getMethods()) if (m.getName().equals(name)) cands.add(m);
        for (java.lang.reflect.Executable m : cands) {
            Class<?>[] ps = m.getParameterTypes();
            int first = JavaLink.isInstance(m) ? 1 : 0;
            if (ps.length + first != shapes.size()) continue;
            for (int i = 0; i < ps.length; i++) {
                JavaLink.ArgShape sh = shapes.get(first + i);
                if (sh.entry == null || !ps[i].isInterface()) continue;
                String w = JavaLink.callbackProblem(ps[i], sh.entry);
                if (w != null) why.add(w);
            }
        }
        if (why.isEmpty()) return ce;
        return new CompileError(ce.line, ce.getMessage().replaceFirst("^\\S+:\\d+: error: ", "") + "\n  (" + String.join(";\n   ", why) + ")");
    }

    /**
     * Argument ai of a call that has no parameter descriptor for it: passed as it is (a structure as a pointer to its
     * storage). The result describes the parameter that receives it.
     */
    Var asIs(Ref r, int ai, String pname, Block b, Ctx ctx) {
        List<Expr> args = r.args;
        Expr a = args.get(ai);
        if (a instanceof Star)
            throw new CompileError(r.line, "argument " + (ai + 1) + " of " + pname + " is omitted (*), which needs an ENTRY"
                    + " declaration with parameter descriptors that make it OPTIONAL");
        if (rankOf(a, b) > 0 && !plainArray(a, b)) args.set(ai, a = arrayArg(a, null, b, ctx));
        if (a instanceof Ref && !((Ref) a).parenthesized) {
            Object o = lookup((Ref) copyExpr(a), b);
            if (o instanceof Var && ((Var) o).structure) {
                // a structure: passed as a pointer to its storage
                Ref probe = (Ref) copyExpr(a);
                resolveRef(probe, b, ctx, false, false, true);
                Ref addr = new Ref(new ArrayList<>(List.of("ADDR")), new ArrayList<>(List.of(a)));
                addr.line = a.line;
                addr.parenthesized = true;
                args.set(ai, addr);
                resolveExpr(addr, b, ctx, false);
                Var pv = new Var();
                pv.param = true;
                pv.name = pv.qual = pname + " argument";
                pv.type = Type.PTR;
                pv.structLeaves = new ArrayList<>(probe.var.leaves);
                pv.root = pv;
                return pv;
            }
        }
        entryCtx = true;
        Type at = resolveExpr(a, b, ctx, true);
        entryCtx = false;
        if (at.kind == Kind.VOID) throw new CompileError(r.line, "an argument of " + pname + " has no value");
        Var pv = new Var();
        pv.param = true;
        pv.name = pv.qual = pname + " argument";
        Ref ar = a instanceof Ref ? (Ref) a : null;
        if (ar != null && ar.kind == RefKind.ARRAY) {
            pv.type = ar.var.type;
            pv.dims = ar.var.dims;
        } else if (ar != null && (ar.kind == RefKind.SCALAR || ar.kind == RefKind.ELEMENT) && !ar.parenthesized) {
            pv.type = ar.var.type;
        } else {
            pv.type = at.kind == Kind.BOOL ? Type.bit(1) : at.kind == Kind.CHAR && !at.varying ? Type.chr(at.len, false) : at;
            if (pv.type.kind == Kind.CHAR && pv.type.varying) pv.type = Type.CHARVAR;
        }
        pv.root = pv;
        return pv;
    }

    void resolveCall(Ref r, Proc p, Var via, Block b, Ctx ctx, boolean allowVoid) {
        if (p.javaClass != null) {
            if (via != null) throw new CompileError(r.line, "an OPTIONS(JAVA) entry cannot be called through an ENTRY variable");
            resolveJavaCall(r, p, b, ctx, allowVoid);
            return;
        }
        r.kind = RefKind.CALL;
        r.proc = p;
        r.var = via;
        String pname = via != null ? via.qual : p.name;
        List<Expr> args = r.args == null ? new ArrayList<>() : r.args;
        r.args = args;
        if (!p.checked) {
            // no parameter descriptors: each argument is passed as it is
            r.argParams = new ArrayList<>();
            for (int ai = 0; ai < args.size(); ai++) r.argParams.add(asIs(r, ai, pname, b, ctx));
        } else {
            if (!p.params.isEmpty() && p.params.get(p.params.size() - 1).list) {
                // LIST: the arguments after the parameters are passed by value, as storage VARGLIST points to
                r.vargs = new ArrayList<>();
                while (args.size() > p.params.size()) r.vargs.add(args.remove(p.params.size()));
                r.vargsByAddr = !p.byValue;
                for (int vi = 0; vi < r.vargs.size(); vi++) {
                    Expr va = r.vargs.get(vi);
                    if (va instanceof Star) throw new CompileError(r.line, "an argument after the LIST parameter of " + pname + " cannot be omitted");
                    if (r.vargsByAddr && va instanceof Ref && !((Ref) va).parenthesized && lookup((Ref) va, b) instanceof Var
                            && !((Var) lookup((Ref) va, b)).fileConst) {
                        // BYADDR: the address of the variable itself
                        Ref ad = new Ref(new ArrayList<>(List.of("ADDR")), new ArrayList<>(List.of(va)));
                        ad.line = r.line;
                        resolveExpr(ad, b, ctx, false);
                        r.vargs.set(vi, ad);
                        continue;
                    }
                    Type vt = resolveExpr(va, b, ctx, false);
                    if (!vt.isData() || vt.kind == Kind.CPLX || vt.wide() || vt.len < 0 && (vt.kind == Kind.CHAR || vt.kind == Kind.BIT)
                            || va instanceof Ref && (((Ref) va).kind == RefKind.ARRAY || ((Ref) va).kind == RefKind.STRUCT))
                        throw new CompileError(r.line, "the arguments after the LIST parameter of " + pname
                                + " must be REAL arithmetic, CHARACTER or BIT scalars (not " + vt + ")");
                }
            }
            int need = p.params.size();
            while (need > 0 && p.params.get(need - 1).optional) need--;
            if (args.size() > p.params.size() || args.size() < need)
                throw new CompileError(r.line, pname + " expects " + (need == p.params.size() ? "" : need + " to ")
                        + n(p.params.size(), "argument") + ", but " + given(args.size())
                        + (args.size() < need && need < p.params.size() ? " (only OPTIONAL parameters at the end can be left out)" : ""));
            while (args.size() < p.params.size()) {
                // trailing OPTIONAL parameters left out: passed as omitted
                Star st = new Star();
                st.line = r.line;
                args.add(st);
            }
            for (int i = 0; i < args.size(); i++) {
                Var param = p.params.get(i);
                Expr a = args.get(i);
                if (param.noDesc) {
                    // ENTRY(..., *, ...): this argument is passed as it is, the others as their descriptors say
                    if (r.argParams == null) r.argParams = new ArrayList<>(p.params);
                    r.argParams.set(i, asIs(r, i, pname, b, ctx));
                    continue;
                }
                if (a instanceof Star) {
                    if (!param.optional)
                        throw new CompileError(r.line, "argument " + (i + 1) + " of " + pname + " is omitted (*), but its"
                                + " parameter is not OPTIONAL");
                    a.type = param.type;
                    continue;
                }
                if (param.structLeaves != null) {
                    // a structure: pass ADDR of it
                    if (!(a instanceof Ref)) throw new CompileError(r.line, "argument " + (i + 1) + " of " + pname + " must be a structure");
                    Ref probe = (Ref) copyExpr(a);
                    resolveRef(probe, b, ctx, false, false, true);
                    if (probe.kind != RefKind.STRUCT)
                        throw new CompileError(r.line, "argument " + (i + 1) + " of " + pname + " must be a structure");
                    checkStructArg(probe, param, pname, i, r.line);
                    if (param.optional && probe.var.structPtr != null && probe.var.structPtr.optional && probe.args == null) {
                        // an OPTIONAL structure parameter passed on: its pointer, which is null if it was omitted
                        Ref pr = new Ref(new ArrayList<>(List.of(probe.var.structPtr.qual)), null);
                        pr.line = a.line;
                        args.set(i, pr);
                        Ref saved = r;
                        resolveExpr(pr, b, ctx, false);
                        r = saved;
                        continue;
                    }
                    Ref addr = new Ref(new ArrayList<>(List.of("ADDR")), new ArrayList<>(List.of(a)));
                    addr.line = a.line;
                    addr.parenthesized = true;
                    args.set(i, addr);
                    Ref saved = r;
                    resolveExpr(addr, b, ctx, false);
                    r = saved;
                    continue;
                }
                if (param.type.kind == Kind.ENTRY && !param.isArray()) {
                    entryCtx = true;
                    resolveExpr(a, b, ctx, false);
                    entryCtx = false;
                    checkEntryValue(a, param.sig, r.line, "passed as argument " + (i + 1) + " of " + pname);
                    continue;
                }
                if (param.controlled) {
                    // the argument must be a CONTROLLED variable with the same attributes (not an element)
                    if (a instanceof Ref) resolveExpr(a, b, ctx, true);
                    Var av = a instanceof Ref && !((Ref) a).parenthesized && ((Ref) a).args == null ? ((Ref) a).var : null;
                    if (av == null || !av.controlled || av.structure || ((Ref) a).kind == RefKind.STRUCT)
                        throw new CompileError(r.line, "argument " + (i + 1) + " of " + pname
                                + " must be a CONTROLLED variable (its parameter " + param.name + " is CONTROLLED)");
                    if (param.structure) throw new CompileError(param.line, "a CONTROLLED parameter cannot be a structure");
                    if ((av.dims == null ? 0 : av.dims.size()) != (param.dims == null ? 0 : param.dims.size())
                            || !(av.type.sameStorage(param.type) || param.type.len < 0 && av.type.kind == param.type.kind))
                        throw new CompileError(r.line, "argument " + (i + 1) + " of " + pname + " must be CONTROLLED "
                                + param.type + (param.dims == null ? "" : " with " + n(param.dims.size(), "dimension"))
                                + " (it is " + av.type + ")");
                    continue;
                }
                if (param.isArray()) args.set(i, a = arrayArg(a, param, b, ctx));
                Type at = resolveExpr(a, b, ctx, param.isArray());
                if (param.isArray()) {
                    if (!(a instanceof Ref) || ((Ref) a).kind != RefKind.ARRAY)
                        throw new CompileError(r.line, "argument " + (i + 1) + " of " + pname + " must be an array");
                    Var av = ((Ref) a).var;
                    if (av.dims.size() != param.dims.size())
                        throw new CompileError(r.line, "argument " + (i + 1) + " of " + pname + " has the wrong number of dimensions");
                    if (av.type.arrKind() != param.type.arrKind() || !(av.type.sameStorage(param.type) || param.type.len < 0))
                        throw new CompileError(r.line, "array argument " + (i + 1) + " of " + pname
                                + " must have element type " + param.type + " (it has " + av.type + ")");
                } else {
                    checkAssignable(at, param.type, r.line, true);
                }
            }
        }
        if (p.external && !fetchNames.contains(p.name)) noteImport(p, r.argParams != null ? r.argParams : p.params, r.line);
        if (p.external && fetchNames.contains(p.name)) p.fetchable = true;
        else if (via == null) addCallee(ctx, p);
        if (p.ret.kind == Kind.VOID && !allowVoid)
            throw new CompileError(r.line, (via != null ? "ENTRY " : "procedure ") + pname
                    + " has no RETURNS attribute and cannot be used as a function");
        r.type = p.ret;
    }
}
