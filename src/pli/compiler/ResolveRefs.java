package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolution of references: names, qualifiers, subscripts and DEFINED items.
 */
abstract class ResolveRefs extends ResolveExprs {
    Object lookup(Ref r, Block b) {
        if (r.viaHandle) {
            // H=>M: M of the structure type of HANDLE H, located by H
            Type ht = resolveExpr(copyExpr(r.qualifier), b, curCtx, false);
            if (ht.handleOf() == null)
                throw new CompileError(r.line, "=> needs a HANDLE on its left (it is a " + ht + ")");
            Var t = structTemplate(ht.handleOf(), b, r.line);
            r.names.add(0, t.qual);
            r.viaHandle = false;
        }
        String last = r.names.get(r.names.size() - 1);
        String full = r.fullName();
        boolean simple = r.names.size() == 1;
        for (Block x = b; x != null; x = x.parent) {
            if (simple) {
                Proc p = x.procs.get(last);
                if (p != null) return p;
                if (x.builtins.contains(last)) return BUILTIN;
            }
            List<Var> l = x.byName.get(last);
            if (l != null) {
                List<Var> m = new ArrayList<>();
                for (Var v : l) if (v.qual.equals(full) || qualMatches(v.qual, r.names)) m.add(v);
                if (m.size() == 1) return m.get(0);
                if (m.size() > 1) {
                    for (Var v : m) if (v.qual.equals(full)) return v;
                    throw new CompileError(r.line, "reference " + full + " is ambiguous; qualify it (e.g. "
                            + m.get(0).qual + ")");
                }
            }
        }
        return null;
    }

    Proc topProc(Ctx ctx) {
        Proc p = ctx.proc();
        while (p.parentProc != null) p = p.parentProc;
        return p;
    }

    void noteVar(Var v, Ctx ctx, int line) {
        if (v.isField || v.owner == ctx) return;
        if (ctx instanceof OnUnit) {
            throw new CompileError(line, "ON-unit uses " + v.qual + ", a local variable of procedure "
                    + v.owner.proc().name + "; only variables of the MAIN procedure or STATIC variables"
                    + " can be used in an ON-unit (declare it STATIC)");
        }
        ((Proc) ctx).directFree.add(v);
    }

    void resolveRef(Ref r, Block b, Ctx ctx, boolean allowArray, boolean allowVoid) {
        resolveRef(r, b, ctx, allowArray, allowVoid, false);
    }

    /** Resolve the pointer that locates a reference to a BASED variable (explicit P->X, or the default). */
    void resolveQualifier(Ref r, Var v, Block b, Ctx ctx) {
        if (!v.based) {
            if (r.qualifier != null)
                throw new CompileError(r.line, v.qual + " is not BASED, so it cannot be located with a pointer (->)");
            return;
        }
        Var root = v.root;
        if (sizeOnly && (r.qualifier == null || r.defaultQual) && root.basedPtr == null) {
            r.qualifier = null; // STORAGE(x) of a BASED x: its size, from its declaration
            return;
        }
        if (r.qualifier == null || r.defaultQual) {
            if (root.basedPtr == null)
                throw new CompileError(r.line, v.qual + " is BASED without a default pointer; write P->" + r.fullName()
                        + " to say which pointer locates it");
            if (++qualDepth > 40) throw new CompileError(root.line, "the BASED pointer of " + root.qual + " refers to itself");
            try {
                r.qualifier = copyExpr(root.basedPtr);
                r.defaultQual = true;
                resolveExpr(r.qualifier, root.declBlock, ctx, false);
            } finally {
                qualDepth--;
            }
        } else {
            resolveExpr(r.qualifier, b, ctx, false);
        }
        if (r.qualifier.type.kind != Kind.PTR)
            throw new CompileError(r.line, "the pointer locating " + v.qual + " must be a POINTER (it is " + r.qualifier.type + ")");
        if (v == root && !v.structure && v.autoLen != null && !v.type.varying && (v.type.kind == Kind.CHAR || v.type.kind == Kind.BIT)) {
            // its length is evaluated at each reference, with the names of its declaration
            r.viewLen = copyExpr(v.autoLen);
            needInteger(resolveExpr(r.viewLen, root.declBlock, ctx, false), r.line, "string length");
        }
    }

    void resolveRef(Ref r, Block b, Ctx ctx, boolean allowArray, boolean allowVoid, boolean allowStruct) {
        boolean ec = entryCtx;
        entryCtx = false;
        curCtx = ctx;
        Object s = lookup(r, b);
        String name = r.names.get(0);
        if (s == null && r.names.size() == 1 && r.qualifier == null) {
            for (Block x = b; x != null && s == null; x = x.parent) {
                Type.Ordinal o = x.ordConsts.get(name);
                if (o != null) {
                    if (r.args != null) throw new CompileError(r.line, name + " is a member of ORDINAL " + o.name + ", not a function");
                    r.kind = RefKind.BUILTIN;
                    r.builtin = "PLI$ORD";
                    r.extra = o.values.get(o.names.indexOf(name));
                    r.type = Type.ordinal(o);
                    return;
                }
                List<GenericAlt> g = x.generics.get(name);
                if (g != null) {
                    String chosen = chooseGeneric(name, g, r, b, ctx);
                    r.names.set(0, chosen);
                    entryCtx = ec;
                    resolveRef(r, b, ctx, allowArray, allowVoid, allowStruct);
                    return;
                }
            }
        }
        if (s != null && r.names.size() == 1 && r.qualifier == null) {
            // a declared name that is also a label constant of the same block: a multiple declaration
            LabelInfo li = findLabel(ctx, name);
            java.util.TreeMap<Long, LabelInfo> la = findLabelArray(ctx, name);
            Ctx lc = li != null ? li.ctx : la != null ? la.firstEntry().getValue().ctx : null;
            if (lc != null && lc.proc() != null && s instanceof Var && lc.proc().block == ((Var) s).declBlock && !(lc instanceof OnUnit))
                throw new CompileError(r.line, name + " is declared and is also a label in the same block");
        }
        if (s == null && r.names.size() == 1 && r.qualifier == null) {
            // a label constant, or an element of a subscripted label, as a value
            LabelInfo li = r.args == null ? findLabel(ctx, name) : null;
            java.util.TreeMap<Long, LabelInfo> la = r.args != null && r.args.size() == 1 ? findLabelArray(ctx, name) : null;
            if (li != null || la != null) {
                r.kind = RefKind.LABEL;
                r.type = Type.LABEL;
                if (li != null) {
                    labelValueUsed(li);
                    r.extra = li;
                } else {
                    for (LabelInfo x : la.values()) labelValueUsed(x);
                    needInteger(resolveExpr(r.args.get(0), b, ctx, false), r.line, "label subscript");
                    r.extra = la;
                }
                return;
            }
        }
        if ((s == null || s == BUILTIN || s instanceof Proc) && r.qualifier != null && !r.defaultQual)
            throw new CompileError(r.line, r.fullName() + (s == null ? " is not declared" : " is not a BASED variable")
                    + ", so it cannot be located with a pointer (->)");
        if (s == BUILTIN || (s == null && r.names.size() == 1 && Builtins.isBuiltin(name))) {
            if (name.equals("LOCVAL")) {
                locval(r, b, ctx);
                resolveRef(r, b, ctx, allowArray, allowVoid, allowStruct);
                return;
            }
            if (name.equals("HBOUNDACROSS") || name.equals("LBOUNDACROSS")) {
                // the bounds of a DIMACROSS structure: those of its dimension, which its members have
                if (r.args == null || r.args.size() != 1 || !(r.args.get(0) instanceof Ref) || ((Ref) r.args.get(0)).args != null)
                    throw new CompileError(r.line, name + " takes one DIMACROSS structure (without subscripts)");
                Var dv = lookupVar((Ref) r.args.get(0), b);
                if (dv == null || !dv.dimacross) throw new CompileError(r.line, name + " needs a DIMACROSS structure, not " + ((Ref) r.args.get(0)).fullName());
                name = name.equals("HBOUNDACROSS") ? "HBOUND" : "LBOUND";
                r.names.set(0, name);
                NumLit one = new NumLit("1");
                one.line = r.line;
                r.args.add(one);
            }
            if (r.args != null && !r.args.isEmpty() && (name.equals("HBOUND") || name.equals("LBOUND") || name.equals("DIM") || name.equals("DIMENSION"))
                    && r.args.get(0) instanceof Ref && ((Ref) r.args.get(0)).args == null) {
                // HBOUND(S) of an array of structures: the bounds of its first elementary member, which has them
                Object so = lookup((Ref) r.args.get(0), b);
                if (so instanceof Var && ((Var) so).structure && ((Var) so).dims != null && !((Var) so).leaves.isEmpty())
                    r.args.set(0, leafRef((Ref) r.args.get(0), ((Var) so).leaves.get(0), new ArrayList<>(), r.line));
            }
            if (r.args != null && ARRAY_ARG_BUILTINS.contains(name)) {
                // SUM(A * B), ALL(A > 0), HBOUND(A(*, 2), 1): the array expression is computed into a temporary
                for (int i = 0; i < r.args.size() && i < (name.equals("POLY") ? 2 : 1); i++)
                    r.args.set(i, arrayArg(r.args.get(i), null, b, ctx));
            }
            r.kind = RefKind.BUILTIN;
            r.builtin = name;
            r.type = Builtins.resolve((Resolver) this, r, b, ctx);
            return;
        }
        if (s == null) {
            if (r.names.size() > 1) throw new CompileError(r.line, r.fullName() + " is not declared");
            if (r.args != null) throw new CompileError(r.line, name + " is not declared (undeclared array or function)");
            Proc top = topProc(ctx);
            Var v = implicitVar(name, top.block, top, r.line);
            warnings.add("line " + r.line + ": " + name + " is not declared; implicitly declared as " + v.type);
            s = v;
        }
        if (s instanceof Proc) {
            Proc p = (Proc) s;
            if (ec && r.args == null) {
                // the procedure itself, as an ENTRY value
                if (p.isMain) throw new CompileError(r.line, "the MAIN procedure cannot be used as an ENTRY value");
                if (p.external && !p.checked)
                    throw new CompileError(r.line, "to pass or assign " + p.name + " as an ENTRY value, declare its parameters:"
                            + " DCL " + p.name + " ENTRY(...)");
                if (p.javaClass != null)
                    throw new CompileError(r.line, p.name + " is an OPTIONS(JAVA) entry: it can be called, but not used as an ENTRY value");
                r.kind = RefKind.ENTRYVAL;
                r.proc = p;
                r.type = Type.ENTRY;
                if (p.external && !fetchNames.contains(p.name)) noteImport(p, p.params, r.line);
                if (p.external && fetchNames.contains(p.name)) p.fetchable = true;
                else addCallee(ctx, p);
                return;
            }
            resolveCall(r, p, null, b, ctx, allowVoid);
            return;
        }
        Var v = (Var) s;
        if (v.unionBits != null) {
            if (v.structure) {
                if (!allowStruct) throw new CompileError(r.line, "structure " + v.qual + " cannot be used as a whole; refer to its members");
                throw new CompileError(r.line, v.qual + " is a member of a UNION: use its elementary members");
            }
            rewriteUnion(r, v, b, ctx);
            return;
        }
        if (v.isDefined() && !v.structure) {
            if (++definedDepth > 40) throw new CompileError(v.line, v.qual + " is DEFINED on itself");
            try {
                rewriteDefined(r, v, b, ctx);
                resolveRef(r, b, ctx, allowArray, allowVoid, allowStruct);
            } finally {
                definedDepth--;
            }
            return;
        }
        if (v.structure && v.isDefined() && r.qualifier != null && !r.defaultQual)
            throw new CompileError(r.line, v.qual + " is DEFINED, so it cannot be located with a pointer (->)");
        resolveQualifier(r, v, b, ctx);
        if (v.structure) {
            if (allowStruct) {
                if (r.args != null) {
                    int n = v.dims == null ? 0 : v.dims.size();
                    if (r.args.size() != n)
                        throw new CompileError(r.line, n == 0 ? "structure " + v.qual + " is not an array"
                                : v.qual + " is an array of structures with " + n(n, "dimension") + ", but "
                                + given(r.args.size(), "subscript"));
                    for (Expr a : r.args) needInteger(resolveExpr(a, b, ctx, false), a.line, "subscript");
                }
                r.kind = RefKind.STRUCT;
                r.var = v;
                r.type = Type.VOID;
                return;
            }
            throw new CompileError(r.line, "structure " + v.qual + " cannot be used as a whole; refer to its members");
        }
        if (!v.based) noteVar(v, ctx, r.line);
        if (v.type.kind == Kind.ENTRY && v.isArray() && r.args != null && r.args2 == null && r.args.size() > v.dims.size()) {
            // S(I).E(X), an ENTRY member of an array of structures: the subscripts come first, then the arguments
            r.args2 = new ArrayList<>(r.args.subList(v.dims.size(), r.args.size()));
            r.args = new ArrayList<>(r.args.subList(0, v.dims.size()));
        }
        if (v.type.kind == Kind.ENTRY && v.isArray() && r.args != null && r.args.size() == v.dims.size()
                && (r.args2 != null || allowVoid || !ec)) {
            // a call of an element of an array of ENTRY variables: E(I)(arguments)
            for (Expr a : r.args) needInteger(resolveExpr(a, b, ctx, false), a.line, "subscript");
            Ref er = new Ref(new ArrayList<>(r.names), r.args);
            er.line = r.line;
            er.var = v;
            er.kind = RefKind.ELEMENT;
            er.type = v.type;
            er.qualifier = r.qualifier;
            er.defaultQual = r.defaultQual;
            r.entryElem = er;
            r.args = r.args2;
            r.args2 = null;
            resolveCall(r, v.sig, v, b, ctx, allowVoid);
            return;
        }
        if (r.args2 != null) throw new CompileError(r.line, r.fullName() + " is not an array of ENTRY variables, so it cannot have"
                + " two argument lists");
        if (v.type.kind == Kind.ENTRY && !v.isArray() && (r.args != null || allowVoid || !ec)) {
            // a call through an ENTRY variable or parameter
            resolveCall(r, v.sig, v, b, ctx, allowVoid);
            return;
        }
        r.var = v;
        r.type = v.type;
        if (v.isArray()) {
            if (r.args == null) {
                if (!allowArray) throw new CompileError(r.line, "array " + v.qual + " used without subscripts here");
                r.kind = RefKind.ARRAY;
                return;
            }
            if (r.args.size() != v.dims.size())
                throw new CompileError(r.line, "array " + v.qual + " has " + n(v.dims.size(), "dimension") + ", but "
                        + given(r.args.size(), "subscript"));
            for (Expr a : r.args) needInteger(resolveExpr(a, b, ctx, false), a.line, "subscript");
            r.kind = RefKind.ELEMENT;
        } else {
            if (r.args != null) throw new CompileError(r.line, v.qual + " is not an array or a function");
            r.kind = RefKind.SCALAR;
        }
    }

    /** make r refer to n instead (r is held by its parent expression, so it is changed in place) */
    static void become(Ref r, Ref n) {
        r.names.clear();
        r.names.addAll(n.names);
        r.args = n.args;
        r.qualifier = n.qualifier;
        r.defaultQual = false;
    }

    /** a copy of e with each iSUB replaced by (a copy of) the i-th subscript */
    static Expr substISub(Expr e, List<Expr> subs, Var d) {
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            if (r.names.size() == 1 && r.names.get(0).matches("\\d+SUB") && r.args == null) {
                int k = Integer.parseInt(r.names.get(0).substring(0, r.names.get(0).length() - 3));
                if (k < 1 || k > subs.size())
                    throw new CompileError(d.line, r.names.get(0) + " in the DEFINED base of " + d.qual + ": " + d.qual + " has "
                            + n(subs.size(), "dimension"));
                return copyExpr(subs.get(k - 1));
            }
            List<Expr> args = null;
            if (r.args != null) {
                args = new ArrayList<>();
                for (Expr a : r.args) args.add(substISub(a, subs, d));
            }
            Ref x = new Ref(new ArrayList<>(r.names), args);
            x.line = r.line;
            if (r.qualifier != null && !r.defaultQual) x.qualifier = substISub(r.qualifier, subs, d);
            return x;
        }
        if (e instanceof Unary) {
            Unary u = new Unary(((Unary) e).op, substISub(((Unary) e).e, subs, d));
            u.line = e.line;
            return u;
        }
        if (e instanceof Binary) {
            Binary x = new Binary(((Binary) e).op, substISub(((Binary) e).l, subs, d), substISub(((Binary) e).r, subs, d));
            x.line = e.line;
            return x;
        }
        return copyExpr(e);
    }

    /**
     * Rewrite a reference to DEFINED item d as a reference to (part of) its base:
     * simple defining (same attributes) refers to the base itself; iSUB defining substitutes
     * the subscripts; string overlay defining (CHARACTER or BIT, with POSITION) is a SUBSTR.
     */
    void rewriteDefined(Ref r, Var d, Block b, Ctx ctx) {
        if (r.qualifier != null && !r.defaultQual)
            throw new CompileError(r.line, d.qual + " is DEFINED, so it cannot be located with a pointer (->)");
        int line = r.line;
        if (d.definedBase == null) {
            // a member of a DEFINED structure: the member in the same position of the base structure
            Var root = d.root;
            Ref bs = (Ref) copyExpr(root.definedBase);
            bs.line = line;
            resolveRef(bs, b, ctx, true, false, true);
            if (bs.kind != RefKind.STRUCT)
                throw new CompileError(root.line, "structure " + root.qual + " is DEFINED on " + root.definedBase.fullName()
                        + ", which is not a structure");
            List<Var> bl = bs.var.leaves;
            if (bl.size() != root.leaves.size())
                throw new CompileError(root.line, "structure " + root.qual + " has " + root.leaves.size() + " members but its base "
                        + bs.var.qual + " has " + bl.size());
            Var base = bl.get(root.leaves.indexOf(d));
            if (!base.type.sameStorage(d.type) || extraDims(bs, base) != (d.dims == null ? 0 : d.dims.size()))
                throw new CompileError(root.line, "member " + d.qual + " (" + d.type + ") does not match " + base.qual + " ("
                        + base.type + ") of the base structure");
            become(r, leafRef((Ref) copyExpr(root.definedBase), base, r.args == null ? new ArrayList<>() : r.args, line));
            return;
        }
        Ref baseExpr = d.definedBase;
        if (hasISub(baseExpr)) {
            if (d.dims == null) throw new CompileError(d.line, "iSUB can be used only when the DEFINED item is an array");
            if (r.args == null)
                throw new CompileError(line, d.qual + " is DEFINED with iSUB subscripts, so it can be used only element by"
                        + " element (" + d.qual + "(i)), not as a whole array");
            Ref n = (Ref) substISub(baseExpr, r.args, d);
            Ref probe = (Ref) copyExpr(n);
            probe.line = line;
            resolveRef(probe, b, ctx, false, false);
            if (probe.kind != RefKind.ELEMENT && probe.kind != RefKind.SCALAR)
                throw new CompileError(d.line, "the iSUB base of " + d.qual + " must be an array element");
            if (!probe.type.sameStorage(d.type))
                throw new CompileError(d.line, d.qual + " (" + d.type + ") is DEFINED on " + probe.var.qual + " ("
                        + probe.type + "): with iSUB both must have the same attributes");
            become(r, n);
            return;
        }
        Ref probe = (Ref) copyExpr(baseExpr);
        probe.line = line;
        resolveRef(probe, b, ctx, true, false, true);
        if (probe.kind == RefKind.STRUCT) {
            Type dt = d.type;
            if (dt.kind != Kind.CHAR || dt.varying || dt.len < 0 || dt.wide() || dt.uchar())
                throw new CompileError(d.line, d.qual + " is DEFINED on structure " + probe.var.qual + "; only a structure, or a"
                        + " CHARACTER string that is not VARYING (to overlay its characters), can be DEFINED on a structure");
            // string overlay defining on a structure: its storage, as BASED(ADDR(base) + POSITION - 1)
            Ref addr = new Ref(new ArrayList<>(List.of("ADDR")), new ArrayList<>(List.of(copyExpr(baseExpr))));
            addr.line = d.line;
            Expr ptr = addr;
            if (d.position != null) {
                ptr = new Ref(new ArrayList<>(List.of("PTRADD")), new ArrayList<>(List.of(addr, bin("-", copyExpr(d.position), num(1, d.line)))));
                ptr.line = d.line;
            }
            d.based = true;
            d.basedPtr = ptr;
            d.definedBase = null;
            d.position = null;
            return; // resolved again, as BASED
        }
        if (probe.kind != RefKind.SCALAR && probe.kind != RefKind.ELEMENT && probe.kind != RefKind.ARRAY)
            throw new CompileError(d.line, "the base of DEFINED " + d.qual + " must be a variable");
        Type dt = d.type, bt = probe.type;
        boolean overlay = d.position != null || (dt.isString() && !dt.sameStorage(bt))
                || (d.dims != null && probe.kind != RefKind.ARRAY);
        if (overlay) {
            // string overlay: the characters (or bits) of the base, from POSITION
            if (!dt.isString() || dt.varying || dt.len < 0)
                throw new CompileError(d.line, d.qual + " overlays " + probe.var.qual + ", so it must be a fixed-length CHARACTER"
                        + " or BIT string (simple defining needs the same attributes as the base)");
            if (bt.kind != dt.kind || bt.varying || probe.kind == RefKind.ARRAY)
                throw new CompileError(d.line, d.qual + " (" + dt + ") can overlay only a " + (dt.kind == Kind.CHAR ? "CHARACTER"
                        : "BIT") + " string that is not VARYING; " + probe.var.qual + " is " + (probe.kind == RefKind.ARRAY
                        ? "an array" : String.valueOf(bt)));
            Expr start = d.position != null ? copyExpr(d.position) : num(1, line);
            if (d.dims != null) {
                if (r.args == null)
                    throw new CompileError(line, d.qual + " overlays a string, so it can be used only element by element ("
                            + d.qual + "(i)), not as a whole array");
                if (r.args.size() != d.dims.size())
                    throw new CompileError(line, "array " + d.qual + " has " + n(d.dims.size(), "dimension") + ", but "
                            + given(r.args.size(), "subscript"));
                // offset of the element, in elements, in row-major order
                Expr off = null;
                for (int k = 0; k < d.dims.size(); k++) {
                    Bound bd = d.dims.get(k);
                    Expr lo = bd.lo != null ? copyExpr(bd.lo) : num(1, line);
                    Expr idx = bin("-", copyExpr(r.args.get(k)), lo);
                    if (off != null) {
                        Expr ext = bin("+", bin("-", copyExpr(bd.hi), bd.lo != null ? copyExpr(bd.lo) : num(1, line)), num(1, line));
                        off = bin("+", bin("*", off, ext), idx);
                    } else {
                        off = idx;
                    }
                }
                start = bin("+", start, bin("*", off, num(dt.len, line)));
            } else if (r.args != null) {
                throw new CompileError(line, d.qual + " is not an array or a function");
            }
            Ref sub = new Ref(new ArrayList<>(List.of("SUBSTR")),
                    new ArrayList<>(List.of(copyExpr(baseExpr), start, num(dt.len, line))));
            sub.line = line;
            become(r, sub);
            return;
        }
        if (!dt.sameStorage(bt) || dt.kind != bt.kind)
            throw new CompileError(d.line, d.qual + " (" + dt + ") is DEFINED on " + probe.var.qual + " (" + bt + "): simple"
                    + " defining needs the same attributes (only CHARACTER and BIT strings can overlay others)");
        if (d.dims == null) {
            if (probe.kind == RefKind.ARRAY) throw new CompileError(d.line, "scalar " + d.qual + " cannot be DEFINED on an array");
            if (r.args != null) throw new CompileError(line, d.qual + " is not an array or a function");
            Ref n = (Ref) copyExpr(baseExpr);
            become(r, n);
            return;
        }
        if (probe.kind != RefKind.ARRAY || probe.var.dims.size() != d.dims.size())
            throw new CompileError(d.line, "array " + d.qual + " must be DEFINED on an array with the same number of dimensions"
                    + " (or use iSUB, e.g. DEFINED A(1SUB, 1SUB))");
        Ref n = (Ref) copyExpr(baseExpr);
        if (r.args != null) {
            n.args = r.args;
        } else {
            for (int k = 0; k < d.dims.size(); k++) {
                Bound x = d.dims.get(k), y = probe.var.dims.get(k);
                Long xl = constValue(x.lo), xh = constValue(x.hi), yl = constValue(y.lo), yh = constValue(y.hi);
                if (xl == null || xh == null || !xl.equals(yl) || !xh.equals(yh))
                    throw new CompileError(line, d.qual + " has other bounds than its base " + probe.var.qual + ", so it can be"
                            + " used only element by element (" + d.qual + "(i)), not as a whole array");
            }
        }
        become(r, n);
    }

    static void addCallee(Ctx ctx, Proc p) {
        if (ctx instanceof Proc) ((Proc) ctx).callees.add(p);
        else ((OnUnit) ctx).callees.add(p);
    }
}
