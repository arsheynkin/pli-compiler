package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolution of array expressions.
 */
abstract class ResolveArrays extends ResolveStmts {
    /** where a compiler variable of ctx is declared: its procedure's block (STATIC, in the outermost one, for an ON-unit) */
    Var hiddenVar(String name, Type t, List<Bound> dims, Ctx ctx, int line) {
        Var v = new Var();
        v.name = v.qual = name;
        v.type = t;
        v.dims = dims;
        v.id = nextId++;
        v.line = line;
        v.root = v;
        v.leaves = new ArrayList<>(List.of(v));
        if (ctx instanceof OnUnit) {
            Proc top = topProc(ctx);
            v.owner = top;
            v.declBlock = top.block;
            v.isStatic = true;
            v.isField = true;
        } else {
            Proc p = (Proc) ctx;
            v.owner = p;
            v.declBlock = p.block;
            v.isField = p.isMain;
        }
        v.javaName = sanitize(v.name) + "$" + v.id;
        v.declBlock.add(v);
        allVars.add(v);
        declResolved.add(v);
        return v;
    }

    /** a reference to loop index k of the array expressions of ctx */
    Ref arrIndex(int k, Ctx ctx, int line) {
        List<Var> l = ctxIndexes.computeIfAbsent(ctx, x -> new ArrayList<>());
        while (l.size() <= k) l.add(hiddenVar("PLI$X" + (l.size() + 1) + "_" + nextId, Type.BIN31, null, ctx, line));
        Ref r = new Ref(new ArrayList<>(List.of(l.get(k).name)), null);
        r.line = line;
        return r;
    }

    static int stars(Ref r) {
        int n = 0;
        if (r.args != null) for (Expr a : r.args) if (a instanceof Star) n++;
        return n;
    }

    Var arrayVarOf(Ref r, Block b) {
        Object s;
        try {
            s = lookup(r, b);
        } catch (CompileError e) {
            return null;
        }
        if (!(s instanceof Var)) return null;
        Var v = (Var) s;
        if (v.structure || v.dims == null) return null;
        return v;
    }

    /** the number of dimensions of e as an array expression: 0 for a scalar value */
    int rankOf(Expr e, Block b) {
        if (e instanceof Unary) return rankOf(((Unary) e).e, b);
        if (e instanceof Binary) {
            int l = rankOf(((Binary) e).l, b), r = rankOf(((Binary) e).r, b);
            if (l != 0 && r != 0 && l != r)
                throw new CompileError(e.line, "the operands of " + ((Binary) e).op + " are arrays with different numbers of"
                        + " dimensions (" + l + " and " + r + ")");
            return Math.max(l, r);
        }
        if (!(e instanceof Ref)) return 0;
        Ref r = (Ref) e;
        Var v = arrayVarOf(r, b);
        if (v != null) {
            if (v.type.kind == Kind.ENTRY && r.args2 != null) return 0;
            if (r.args == null) return v.dims.size();
            int n = stars(r);
            if (n > 0) return n;
            if (r.args.size() < v.dims.size() && v.root != v) return v.dims.size() - r.args.size(); // S(2).X for an array X
            return 0;
        }
        if (r.args == null || r.names.size() != 1 || r.qualifier != null) return 0;
        String name = r.names.get(0);
        Object s;
        try {
            s = lookup(r, b);
        } catch (CompileError x) {
            return 0;
        }
        if (s != BUILTIN && !(s == null && Builtins.isBuiltin(name))) return 0;
        if (ARRAY_BUILTINS.contains(name)) return 0;
        int rank = 0;
        for (Expr a : r.args) {
            int k = rankOf(a, b);
            if (k != 0 && rank != 0 && k != rank)
                throw new CompileError(r.line, "the arguments of " + name + " are arrays with different numbers of dimensions");
            rank = Math.max(rank, k);
        }
        return rank;
    }

    /** a whole array variable, with no subscripts (passed and assigned as it is, without a temporary) */
    boolean plainArray(Expr e, Block b) {
        if (!(e instanceof Ref) || ((Ref) e).args != null) return false;
        Var v = arrayVarOf((Ref) e, b);
        // an array DEFINED with iSUB is not stored as one: it is used element by element
        return v != null && !isubDefined(v);
    }

    /** an array with no storage of its own: DEFINED with iSUB, or a member of a UNION (an overlay) */
    static boolean isubDefined(Var v) {
        return v.isDefined() && v.definedBase != null && hasISub(v.definedBase) || v.unionBits != null;
    }

    /** a copy of e with each array in it subscripted by the loop indexes idx: one element of the array expression */
    Expr elementize(Expr e, List<Expr> idx, Block b) {
        if (e instanceof Unary) {
            Unary u = new Unary(((Unary) e).op, elementize(((Unary) e).e, idx, b));
            u.line = e.line;
            return u;
        }
        if (e instanceof Binary) {
            Binary x = (Binary) e;
            Binary y = new Binary(x.op, elementize(x.l, idx, b), elementize(x.r, idx, b));
            y.internal = x.internal;
            y.line = e.line;
            return y;
        }
        if (!(e instanceof Ref) || rankOf(e, b) == 0) return copyExpr(e);
        Ref r = (Ref) e;
        Ref c = (Ref) copyExpr(r);
        Var v = arrayVarOf(r, b);
        if (v != null) {
            List<Expr> args = new ArrayList<>();
            if (r.args == null) {
                for (Expr i : idx) args.add(copyExpr(i));
            } else if (stars(r) > 0) {
                int k = 0;
                for (Expr a : r.args) args.add(a instanceof Star ? copyExpr(idx.get(k++)) : copyExpr(a));
            } else {
                for (Expr a : r.args) args.add(copyExpr(a));
                for (Expr i : idx) args.add(copyExpr(i));
            }
            c.args = args;
            return c;
        }
        // an elementwise built-in function
        List<Expr> args = new ArrayList<>();
        for (Expr a : r.args) args.add(elementize(a, idx, b));
        c.args = args;
        return c;
    }

    /** an array of the array expression e (rank n) whose bounds the loops follow */
    Ref modelOf(Expr e, Block b, int n) {
        if (e instanceof Unary) return modelOf(((Unary) e).e, b, n);
        if (e instanceof Binary) {
            Ref m = modelOf(((Binary) e).l, b, n);
            return m != null ? m : modelOf(((Binary) e).r, b, n);
        }
        if (!(e instanceof Ref) || rankOf(e, b) != n) return null;
        Ref r = (Ref) e;
        if (arrayVarOf(r, b) != null) return r;
        for (Expr a : r.args) {
            Ref m = modelOf(a, b, n);
            if (m != null) return m;
        }
        return null;
    }

    /** for each dimension of the array expression whose model is m: its bounds, as LBOUND and HBOUND of m's array */
    List<Expr[]> boundsOf(Ref m, Block b) {
        Var v = arrayVarOf(m, b);
        Ref whole = (Ref) copyExpr(m);
        whole.args = null;
        List<Integer> dims = new ArrayList<>();
        if (m.args == null) {
            for (int k = 1; k <= v.dims.size(); k++) dims.add(k);
        } else if (stars(m) > 0) {
            for (int k = 0; k < m.args.size(); k++) if (m.args.get(k) instanceof Star) dims.add(k + 1);
        } else {
            for (int k = m.args.size() + 1; k <= v.dims.size(); k++) dims.add(k);
        }
        List<Expr[]> out = new ArrayList<>();
        if (isubDefined(v)) {
            // its declared bounds (it has no storage of its own to ask)
            for (int d : dims) {
                Bound bd = v.dims.get(d - 1);
                Expr lo = bd.lo != null ? copyExpr(bd.lo) : new NumLit("1");
                lo.line = m.line;
                Expr hi = copyExpr(bd.hi);
                out.add(new Expr[] {lo, hi});
            }
            return out;
        }
        for (int d : dims)
            out.add(new Expr[] {boundCall("LBOUND", (Ref) copyExpr(whole), d, m.line), boundCall("HBOUND", (Ref) copyExpr(whole), d, m.line)});
        return out;
    }

    /** DO idx(0) = ... (DO idx(1) = ... (body)): the loops over the bounds, outermost first; returns the outermost */
    DoStmt arrayLoops(List<Expr[]> bounds, List<Expr> idx, Stmt body, int line) {
        Stmt st = body;
        DoStmt outer = null;
        for (int k = bounds.size() - 1; k >= 0; k--) {
            DoStmt d = new DoStmt();
            d.line = line;
            d.iterative = true;
            d.var = (Ref) copyExpr(idx.get(k));
            d.from = bounds.get(k)[0];
            d.to = bounds.get(k)[1];
            d.body.add(st);
            st = d;
            outer = d;
        }
        return outer;
    }

    List<Expr> indexes(int n, Ctx ctx, int line) {
        List<Expr> idx = new ArrayList<>();
        for (int k = 0; k < n; k++) idx.add(arrIndex(idxBase + k, ctx, line));
        return idx;
    }

    /**
     * An assignment with an array expression or a cross section: done element by element, in
     * row-major order (so, as in PL/I, an element assigned early is seen by later ones).
     * Returns false if the assignment is not one.
     */
    /** e calls RANDOM or a procedure of the program (so its value may differ each time) */
    boolean callsFunction(Expr e, Block b) {
        if (e instanceof Binary) return callsFunction(((Binary) e).l, b) || callsFunction(((Binary) e).r, b);
        if (e instanceof Unary) return callsFunction(((Unary) e).e, b);
        if (!(e instanceof Ref)) return false;
        Ref r = (Ref) e;
        if (r.args != null) for (Expr x : r.args) if (callsFunction(x, b)) return true;
        if (r.names.size() != 1 || r.qualifier != null) return false;
        Object s = lookup(r, b);
        if (s instanceof Proc) return true;
        return !(s instanceof Var) && r.names.get(0).equals("RANDOM");
    }

    boolean resolveArrayAssign(AssignStmt a, Block b, Ctx ctx) {
        int vr = rankOf(a.value, b);
        int tr = -1;
        boolean cross = false, allPlain = plainArray(a.value, b);
        for (Expr t : a.targets) {
            if (!(t instanceof Ref)) return false;
            int r = rankOf(t, b);
            if (r > 0 && !plainArray(t, b)) cross = true;
            if (!plainArray(t, b)) allPlain = false;
            if (tr >= 0 && r != tr)
                throw new CompileError(a.line, "the targets of the assignment have different numbers of dimensions");
            tr = r;
        }
        // scalar = scalar, or array = scalar; but A = RANDOM() * 99 (or a call of a procedure) is computed
        // for each element, as in PL/I
        if (!cross && vr == 0 && !(tr > 0 && callsFunction(a.value, b))) return false;
        if (allPlain) {
            // A = B for whole arrays: copied as it is if the elements are alike, else element by element
            Var src = arrayVarOf((Ref) a.value, b);
            boolean same = true;
            for (Expr t : a.targets) {
                Var tv = arrayVarOf((Ref) t, b);
                if (!(tv.type.sameStorage(src.type) || tv.type.kind == Kind.CHAR && src.type.kind == Kind.CHAR)) same = false;
            }
            if (same) return false;
        }
        if (tr == 0)
            throw new CompileError(a.line, "an array expression cannot be assigned to a scalar ("
                    + ((Ref) a.targets.get(0)).fullName() + ")");
        if (vr != 0 && vr != tr)
            throw new CompileError(a.line, "the array expression has " + n(vr, "dimension") + ", but the target has " + tr);
        int base = idxBase;
        List<Expr> idx = indexes(tr, ctx, a.line);
        idxBase += tr;
        try {
            List<Expr> ts = new ArrayList<>();
            for (Expr t : a.targets) ts.add(elementize(t, idx, b));
            AssignStmt x = new AssignStmt(ts, elementize(a.value, idx, b));
            x.line = a.line;
            DoStmt loops = arrayLoops(boundsOf((Ref) a.targets.get(0), b), idx, x, a.line);
            a.expanded = new ArrayList<>(List.of(loops));
            resolveStmt(loops, b, ctx);
        } finally {
            idxBase = base;
        }
        return true;
    }

    static Type tempType(Type t) {
        if (t.kind == Kind.BOOL) return Type.bit(1);
        if (t.kind == Kind.CHAR && t.varying) return Type.chr(t.len < 0 ? 32767 : t.len, true, t.flags);
        if (t.kind == Kind.CHAR && t.len < 0) return Type.CHARVAR;
        if (t.kind == Kind.BIT && t.len < 0) return Type.bitVar(32767);
        if (t.pic != null) return t.unpictured();
        return t;
    }

    /**
     * A temporary array holding the value of array expression e (with element type want, or the
     * expression's own): a reference to it whose arrFill computes it where it is used.
     */
    Ref arrayTemp(Expr e, Type want, Block b, Ctx ctx) {
        int n = rankOf(e, b);
        Ref model = modelOf(e, b, n);
        if (model == null) throw new CompileError(e.line, "internal: no array in the array expression");
        int base = idxBase;
        List<Expr> idx = indexes(n, ctx, e.line);
        idxBase += n;
        try {
            Expr elem = elementize(e, idx, b);
            Type t = want != null && want.len >= 0 ? want : tempType(resolveExpr(copyExpr(elem), b, ctx, false));
            if (!t.isData() && t.kind != Kind.PTR) throw new CompileError(e.line, "an array expression of " + t + " values is not supported");
            List<Bound> dims = new ArrayList<>();
            for (Expr[] bd : boundsOf(model, b)) {
                Bound x = new Bound();
                x.lo = bd[0];
                x.hi = bd[1];
                resolveExpr(x.lo, b, ctx, false);
                resolveExpr(x.hi, b, ctx, false);
                dims.add(x);
            }
            Var tv = hiddenVar("PLI$AT" + (nextArrTemp++), t, dims, ctx, e.line);
            tv.arrTemp = true;
            Ref el = new Ref(new ArrayList<>(List.of(tv.name)), new ArrayList<>(idx));
            el.line = e.line;
            AssignStmt x = new AssignStmt(new ArrayList<>(List.of(el)), elem);
            x.line = e.line;
            DoStmt fill = arrayLoops(boundsOf(model, b), idx, x, e.line);
            resolveStmt(fill, b, ctx);
            Ref r = new Ref(new ArrayList<>(List.of(tv.name)), null);
            r.line = e.line;
            r.arrFill = fill;
            return r;
        } finally {
            idxBase = base;
        }
    }

    /** an argument that is an array expression (or a cross section): a temporary array, or e itself */
    Expr arrayArg(Expr e, Var param, Block b, Ctx ctx) {
        if (rankOf(e, b) == 0 || plainArray(e, b)) return e;
        Type want = param != null ? param.type : null;
        Ref t = arrayTemp(e, want, b, ctx);
        if (param != null && e instanceof Ref && stars((Ref) e) > 0) {
            // a cross section: the procedure may change the parameter; copy it back
            Var av = arrayVarOf((Ref) e, b);
            if (av != null && (av.type.sameStorage(param.type) || param.type.len < 0 && av.type.kind == param.type.kind)) {
                Ref back = new Ref(new ArrayList<>(t.names), null);
                back.line = e.line;
                AssignStmt x = new AssignStmt(new ArrayList<>(List.of(copyExpr(e))), back);
                x.line = e.line;
                resolveStmt(x, b, ctx);
                t.arrPost = x;
            }
        }
        return t;
    }

    /** a GET or PUT item that is an array expression or a cross section: a repetitive group over its elements */
    DataItem arrayItem(DataItem di, Block b, Ctx ctx) {
        int n = rankOf(di.expr, b);
        Ref model = modelOf(di.expr, b, n);
        List<Expr> idx = indexes(n, ctx, di.line);
        List<Expr[]> bounds = boundsOf(model, b);
        DataItem x = new DataItem();
        x.expr = elementize(di.expr, idx, b);
        x.line = di.line;
        for (int k = n - 1; k >= 0; k--) {
            DoStmt d = new DoStmt();
            d.line = di.line;
            d.iterative = true;
            d.var = (Ref) copyExpr(idx.get(k));
            d.from = bounds.get(k)[0];
            d.to = bounds.get(k)[1];
            DataItem g = new DataItem();
            g.group = new ArrayList<>(List.of(x));
            g.loop = d;
            g.line = di.line;
            x = g;
        }
        return x;
    }

    void resolveAssign(AssignStmt a, Block b, Ctx ctx) {
        complexPseudo(a, b);
        if (stringPseudo(a, b, ctx)) return;
        if (a.byName) {
            resolveByName(a, b, ctx);
            return;
        }
        if (isStructRef(a.targets.get(0), b)) {
            resolveStructAssign(a, b, ctx);
            return;
        }
        if (isStructRef(a.value, b))
            throw new CompileError(a.line, "a structure can be assigned only to a structure");
        if (resolveArrayAssign(a, b, ctx)) return;
        boolean arrayTarget = false;
        for (Expr t : a.targets) {
            Ref r = (Ref) t;
            javaTargetOk = true;
            try {
                resolveTarget(r, b, ctx);
            } finally {
                javaTargetOk = false;
            }
            if (r.kind == RefKind.ARRAY) arrayTarget = true;
        }
        boolean entryTargets = true;
        for (Expr t : a.targets) if (t.type == null || t.type.kind != Kind.ENTRY || ((Ref) t).kind == RefKind.BUILTIN) entryTargets = false;
        entryCtx = entryTargets;
        Type vt = resolveExpr(a.value, b, ctx, arrayTarget);
        entryCtx = false;
        if (entryTargets) for (Expr t : a.targets) checkEntryValue(a.value, ((Ref) t).var.sig, a.line, "assigned to " + ((Ref) t).var.qual);
        if (a.value instanceof Ref && ((Ref) a.value).kind == RefKind.ARRAY) {
            for (Expr t : a.targets) {
                Ref r = (Ref) t;
                if (r.kind != RefKind.ARRAY)
                    throw new CompileError(a.line, "cannot assign array " + ((Ref) a.value).fullName() + " to a scalar");
                if (!r.var.type.sameStorage(vt) && !(r.var.type.kind == vt.kind && vt.kind == Kind.CHAR))
                    throw new CompileError(a.line, "array assignment needs arrays with the same element type");
            }
        } else {
            for (Expr t : a.targets) checkAssignable(vt, t.type, a.line, false);
        }
        if (a.targets.size() > 1) a.temp = temp(vt, ctx);
    }

    /**
     * STRING(s) = v, s a structure of CHARACTER and PICTURE members (or of BIT members): v becomes a string as long as
     * all of them together, and each member gets its piece of it. (STRING(x) = v of a string x is x = v.)
     */
    boolean stringPseudo(AssignStmt a, Block b, Ctx ctx) {
        if (a.targets.size() != 1 || !(a.targets.get(0) instanceof Ref)) return false;
        Ref t = (Ref) a.targets.get(0);
        if (t.names.size() != 1 || t.qualifier != null || t.args == null || !t.names.get(0).equals("STRING")) return false;
        Object found = lookup(t, b);
        if (found instanceof Var || found instanceof Proc) return false; // a variable or procedure of that name
        if (t.args.size() != 1 || !(t.args.get(0) instanceof Ref))
            throw new CompileError(a.line, "the STRING pseudovariable needs a structure or a string variable");
        Ref x = (Ref) t.args.get(0);
        if (!isStructRef(x, b)) {
            a.targets.set(0, x);
            return false;
        }
        Ref probe = (Ref) copyExpr(x);
        resolveRef(probe, b, ctx, true, false, true);
        if (probe.var.dims != null && probe.args == null)
            throw new CompileError(a.line, "the STRING pseudovariable needs a structure, not an array of structures");
        boolean bits = true, chars = true;
        int total = 0;
        List<Integer> lens = new ArrayList<>();
        for (Var leaf : probe.var.leaves) {
            Type lt = leaf.type;
            if (probe.args == null ? leaf.isArray() : extraDims(probe, leaf) != 0)
                throw new CompileError(a.line, "STRING(" + probe.var.qual + ") = ...: member " + leaf.qual + " is an array,"
                        + " which the STRING pseudovariable does not support");
            if (lt.kind != Kind.BIT || lt.varying) bits = false;
            if (!(lt.kind == Kind.CHAR && !lt.varying && !lt.wide() && !lt.uchar()) && !lt.numericPic()) chars = false;
            int n = lt.numericPic() ? pli.runtime.Pic.of(lt.pic).len : lt.len;
            if (n < 0) chars = bits = false;
            lens.add(n);
            total += n;
        }
        if (!bits && !chars || total == 0)
            throw new CompileError(a.line, "STRING(" + probe.var.qual + ") = ...: the members must all be CHARACTER (or"
                    + " PICTURE), or all BIT, with fixed lengths");
        Var tmp = hiddenVar("PLI$STR" + nextId, bits ? Type.bit(total) : Type.chr(total, false), null, ctx, a.line);
        a.expanded = new ArrayList<>();
        Ref tr = new Ref(new ArrayList<>(List.of(tmp.name)), null);
        tr.line = a.line;
        AssignStmt first = new AssignStmt(new ArrayList<>(List.of(tr)), a.value);
        first.line = a.line;
        resolveStmt(first, b, ctx);
        a.expanded.add(first);
        int at = 1;
        for (int i = 0; i < probe.var.leaves.size(); i++) {
            Var leaf = probe.var.leaves.get(i);
            Ref piece = new Ref(new ArrayList<>(List.of(tmp.name)), null);
            piece.line = a.line;
            Ref sub = new Ref(new ArrayList<>(List.of("SUBSTR")), new ArrayList<>(List.of(piece, num(at, a.line), num(lens.get(i), a.line))));
            sub.line = a.line;
            at += lens.get(i);
            AssignStmt x2 = new AssignStmt(new ArrayList<>(List.of(leafRef(x, leaf, new ArrayList<>(), a.line))), sub);
            x2.line = a.line;
            resolveStmt(x2, b, ctx);
            a.expanded.add(x2);
        }
        return true;
    }

    /** REAL(z) = v becomes z = COMPLEX(v, IMAG(z)); IMAG(z) = v becomes z = COMPLEX(REAL(z), v) */
    void complexPseudo(AssignStmt a, Block b) {
        if (a.targets.size() != 1 || !(a.targets.get(0) instanceof Ref)) return;
        Ref t = (Ref) a.targets.get(0);
        if (t.names.size() != 1 || t.qualifier != null || t.args == null || t.args.size() != 1) return;
        String n = t.names.get(0);
        if (!n.equals("REAL") && !n.equals("IMAG")) return;
        Object found = lookup(t, b);
        if (found instanceof Var || found instanceof Proc) return; // a variable or procedure of that name
        Expr z = t.args.get(0);
        if (!(z instanceof Ref)) throw new CompileError(a.line, n + " pseudovariable needs a COMPLEX variable");
        Ref other = new Ref(new ArrayList<>(List.of(n.equals("REAL") ? "IMAG" : "REAL")), new ArrayList<>(List.of(copyExpr(z))));
        other.line = a.line;
        List<Expr> args = new ArrayList<>();
        args.add(n.equals("REAL") ? a.value : other);
        args.add(n.equals("REAL") ? other : a.value);
        Ref c = new Ref(new ArrayList<>(List.of("COMPLEX")), args);
        c.line = a.line;
        a.targets.set(0, z);
        a.value = c;
    }

    /** a variable that a built-in subroutine assigns to (the return code of PLISRTx) */
    void resolveAssignedArg(Ref r, Block b, Ctx ctx) {
        resolveTarget(r, b, ctx);
    }

    /** an argument that is an ENTRY value (the procedure itself, not a call): its signature, or null if unknown */
    Proc resolveEntryArg(Expr e, Block b, Ctx ctx, String what) {
        if (!(e instanceof Ref)) throw new CompileError(e.line, what + " must be the name of a procedure or an ENTRY variable");
        boolean ec = entryCtx;
        entryCtx = true;
        try {
            resolveExpr(e, b, ctx, false);
        } finally {
            entryCtx = ec;
        }
        Ref r = (Ref) e;
        if (r.kind == RefKind.ENTRYVAL) return r.proc;
        if (r.type != null && r.type.kind == Kind.ENTRY && r.var != null) return r.var.sig;
        throw new CompileError(e.line, what + " must be the name of a procedure or an ENTRY variable, not " + r.fullName());
    }

    void resolveTarget(Ref r, Block b, Ctx ctx) {
        boolean fieldOk = javaTargetOk;
        javaTargetOk = false;
        if (r.args == null && r.names.size() == 1 && lookup(r, b) instanceof Proc && ((Proc) lookup(r, b)).javaClass != null)
            throw new CompileError(r.line, r.fullName() + " is an OPTIONS(JAVA) entry: to set a field, write " + r.fullName()
                    + "(object) = value, or " + r.fullName() + "() = value for a static field");
        entryCtx = true; // an ENTRY variable on the left is assigned to, not called
        javaAssign = r.args != null; // FIELD(object) = value: the entry is a pseudovariable
        try {
            resolveRef(r, b, ctx, true, false);
        } finally {
            javaAssign = false;
        }
        if (r.kind == RefKind.CALL && r.jmethod instanceof java.lang.reflect.Field) {
            if (!fieldOk)
                throw new CompileError(r.line, r.proc.name + ": a Java field can be set only by an assignment statement (FIELD(object) = value)");
            return;
        }
        switch (r.kind) {
            case SCALAR:
            case ELEMENT:
            case ARRAY:
                if (r.var.fileConst)
                    throw new CompileError(r.line, "file " + r.var.qual + " is a file constant and cannot be assigned to"
                            + " (declare a FILE VARIABLE to hold different files)");
                return;
            case BUILTIN:
                if (r.builtin.equals("COMPLETION") || r.builtin.equals("STATUS") || r.builtin.equals("PRIORITY")) {
                    if (r.args.isEmpty()) throw new CompileError(r.line, "PRIORITY() needs a TASK variable when assigned to");
                    Expr x = r.args.get(0);
                    if (!(x instanceof Ref) || (((Ref) x).kind != RefKind.SCALAR && ((Ref) x).kind != RefKind.ELEMENT))
                        throw new CompileError(r.line, r.builtin + " pseudovariable needs a variable");
                    return;
                }
                if (r.builtin.equals("ONSOURCE") || r.builtin.equals("ONCHAR") || r.builtin.equals("ONGSOURCE")
                        || r.builtin.equals("ONUSOURCE") || r.builtin.equals("ONUCHAR")) return;
                if (r.builtin.equals("ENTRYADDR")) {
                    Expr x = r.args.get(0);
                    if (!(x instanceof Ref) || x.type == null || x.type.kind != Kind.ENTRY
                            || (((Ref) x).kind != RefKind.SCALAR && ((Ref) x).kind != RefKind.ELEMENT))
                        throw new CompileError(r.line, "the ENTRYADDR pseudovariable needs an ENTRY variable");
                    return;
                }
                if (r.builtin.equals("PLI$UNION")) return;
                if (r.builtin.equals("UNSPEC")) {
                    Expr s = r.args.get(0);
                    if (!(s instanceof Ref) || (((Ref) s).kind != RefKind.SCALAR && ((Ref) s).kind != RefKind.ELEMENT
                            && ((Ref) s).kind != RefKind.BUILTIN))
                        throw new CompileError(r.line, "UNSPEC pseudovariable needs a scalar variable or an array element");
                    if (((Ref) s).kind == RefKind.BUILTIN && !((Ref) s).builtin.equals("PLI$UNION"))
                        throw new CompileError(r.line, "UNSPEC pseudovariable needs a variable");
                    return;
                }
                if (r.builtin.equals("SUBSTR")) {
                    Expr s = r.args.get(0);
                    if (!(s instanceof Ref) || (((Ref) s).kind != RefKind.SCALAR && ((Ref) s).kind != RefKind.ELEMENT
                            && !(((Ref) s).kind == RefKind.BUILTIN && ((Ref) s).builtin.equals("PLI$UNION")))
                            || (s.type.kind != Kind.CHAR && s.type.kind != Kind.BIT))
                        throw new CompileError(r.line, "SUBSTR pseudovariable needs a CHARACTER or BIT variable");
                    return;
                }
                throw new CompileError(r.line, r.builtin + " is a built-in function and cannot be assigned to"
                        + " (declare a variable with this name if you meant one)");
            default:
                throw new CompileError(r.line, r.fullName() + " is a procedure and cannot be assigned to");
        }
    }

    void resolveCond(Expr e, Block b, Ctx ctx) {
        Type t = resolveExpr(e, b, ctx, false);
        if (t.kind == Kind.VOID) throw new CompileError(e.line, "condition has no value");
        if (t.kind == Kind.CPLX) throw new CompileError(e.line, "a COMPLEX value cannot be used as a condition");
        if (!t.isData()) throw new CompileError(e.line, "a " + t + " value cannot be used as a condition");
    }

    void resolveLoopHeader(DoStmt d, Block b, Ctx ctx) {
        if (d.var != null) {
            resolveRef(d.var, b, ctx, false, false);
            if (d.var.kind != RefKind.SCALAR && d.var.kind != RefKind.ELEMENT)
                throw new CompileError(d.line, "DO control variable must be a variable");
            Type vt = d.var.type;
            if (!vt.isNumeric()) {
                if (d.to != null || d.by != null || !(vt.isData() || vt.kind == Kind.PTR))
                    throw new CompileError(d.line, "DO control variable must be numeric (or use DO X = e REPEAT next)");
                checkAssignable(resolveExpr(d.from, b, ctx, false), vt, d.line, false);
                if (d.repeat != null) checkAssignable(resolveExpr(d.repeat, b, ctx, false), vt, d.line, false);
                d.repeat = d.repeat == null ? null : d.repeat;
                d.once = d.repeat == null;
                d.increment = d.repeat;
                if (d.whileE != null) resolveCond(d.whileE, b, ctx);
                if (d.untilE != null) resolveCond(d.untilE, b, ctx);
                for (DoStmt m : d.more) {
                    m.var = (Ref) copyExpr(d.var);
                    m.var.line = d.line;
                    resolveLoopHeader(m, b, ctx);
                }
                return;
            }
            resolveExpr(d.from, b, ctx, false);
            if (d.to != null) {
                resolveExpr(d.to, b, ctx, false);
                d.toTemp = temp(vt, ctx);
            }
            if (d.by != null) resolveExpr(d.by, b, ctx, false);
            d.byTemp = temp(vt.ord() != null ? Type.bin(vt.ord().prec) : vt, ctx);
            if (d.by == null || d.by instanceof NumLit) d.bySign = 1;
            else if (d.by instanceof Unary && ((Unary) d.by).op.equals("-") && ((Unary) d.by).e instanceof NumLit) d.bySign = -1;
            if (d.by instanceof NumLit && Double.parseDouble(((NumLit) d.by).text.replaceAll("#.*", "")) == 0) d.bySign = 0;
            if (d.toTemp != null) {
                d.testUp = new Binary(">", d.var, d.toTemp);
                d.testDown = new Binary("<", d.var, d.toTemp);
                d.testUp.line = d.testDown.line = d.line;
                ((Binary) d.testUp).internal = ((Binary) d.testDown).internal = true;
                resolveExpr(d.testUp, b, ctx, false);
                resolveExpr(d.testDown, b, ctx, false);
            }
            if (vt.ord() != null) {
                if (!d.thru) throw new CompileError(d.line, "a DO loop over an ORDINAL needs UPTHRU or DOWNTHRU");
                Ref step = new Ref(new ArrayList<>(List.of(d.bySign != null && d.bySign < 0 ? "ORDINALPRED" : "ORDINALSUCC")),
                        new ArrayList<>(List.of(copyExpr(d.var))));
                step.line = d.line;
                d.increment = step;
            } else {
                d.increment = new Binary("+", d.var, d.byTemp);
                d.increment.line = d.line;
                ((Binary) d.increment).internal = true;
            }
            resolveExpr(d.increment, b, ctx, false);
            if (d.thru) {
                Binary end = new Binary("=", copyExpr(d.var), d.toTemp);
                end.line = d.line;
                end.internal = true;
                resolveExpr(end, b, ctx, false);
                d.thruEnd = end;
            }
            NumLit zero = new NumLit("0");
            d.byNonNeg = new Binary(">=", d.byTemp, zero);
            d.byNonNeg.line = d.line;
            ((Binary) d.byNonNeg).internal = true;
            resolveExpr(d.byNonNeg, b, ctx, false);
        }
        if (d.repeat != null) {
            resolveExpr(d.repeat, b, ctx, false);
            d.increment = d.repeat;
        }
        d.once = d.var != null && d.to == null && d.by == null && d.repeat == null;
        if (d.whileE != null) resolveCond(d.whileE, b, ctx);
        if (d.untilE != null) resolveCond(d.untilE, b, ctx);
        for (DoStmt m : d.more) {
            m.var = (Ref) copyExpr(d.var);
            m.var.line = d.line;
            resolveLoopHeader(m, b, ctx);
        }
    }

    void resolveSelect(SelectStmt s, Block b, Ctx ctx) {
        if (s.subject != null) {
            Type st = resolveExpr(s.subject, b, ctx, false);
            s.subjectTemp = temp(st, ctx);
        }
        for (When w : s.whens) {
            w.conds = new ArrayList<>();
            for (Expr v : w.values) {
                if (s.subject != null) {
                    Binary eq = new Binary("=", s.subjectTemp, v);
                    eq.line = w.line;
                    resolveExpr(eq, b, ctx, false);
                    w.conds.add(eq);
                } else {
                    resolveCond(v, b, ctx);
                    w.conds.add(v);
                }
            }
            resolveStmt(w.body, b, ctx);
        }
        resolveStmt(s.otherwise, b, ctx);
    }
}
