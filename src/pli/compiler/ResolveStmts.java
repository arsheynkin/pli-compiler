package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolution (the second pass): statements.
 */
abstract class ResolveStmts extends ResolveTypes {
    // ====================================================== resolution (pass 2)

    void resolveStmts(List<Stmt> stmts, Block b, Ctx ctx) {
        for (Stmt s : stmts) resolveStmt(s, b, ctx);
    }

    /** R(label) in a format list: the format list of the FORMAT statement with that label */
    String expandFormats(String codes, Block b, int line, int depth) {
        if (!codes.contains("R:")) return codes;
        if (depth > 20) throw new CompileError(line, "FORMAT statements refer to each other with R(...) in a loop");
        StringBuilder out = new StringBuilder();
        for (String c : codes.split(",")) {
            if (out.length() > 0) out.append(',');
            if (!c.startsWith("R:")) {
                out.append(c);
                continue;
            }
            String l = c.substring(2);
            FormatStmt f = null;
            for (Block x = b; x != null && f == null; x = x.parent) f = x.formats.get(l);
            if (f == null) throw new CompileError(line, "R(" + l + "): no FORMAT statement has the label " + l);
            out.append(expandFormats(String.join(",", f.codes), b, f.line, depth + 1));
        }
        return out.toString();
    }

    /** the CHECK prefixes of a procedure and of the procedures containing it */
    void procCheckScopes(Proc p) {
        checkScopes.clear();
        List<ProcStmt> chain = new ArrayList<>();
        for (Proc x = p; x != null; x = x.parentProc) if (x.node != null) chain.add(0, x.node);
        for (ProcStmt n : chain) {
            if (n.noCheck) checkScopes.push(NOCHECK);
            if (n.checkNames != null) checkScopes.push(n.checkNames);
        }
    }

    /** the CHECK condition name for an assignment to v, or null if CHECK is not enabled for it */
    String checkFor(Var v) {
        for (List<String> sc : checkScopes) {
            if (sc == NOCHECK) return null;
            if (sc.isEmpty()) return "CHECK:" + v.root.qual;
            for (String n : sc) {
                if (n.equals(v.qual) || n.equals(v.root.qual) || n.equals(v.name) || qualMatches(v.qual, java.util.Arrays.asList(n.split("\\."))))
                    return "CHECK:" + n;
                if (v.root != v && n.equals(v.root.name)) return "CHECK:" + n;
            }
        }
        return null;
    }

    /** CHECK of the targets of an assignment or GET: for each checked target, a PUT DATA of its new value */
    void addChecks(List<Expr> targets, Block b, Ctx ctx, List<String> conds, List<PutStmt> puts, int line) {
        if (checkScopes.isEmpty()) return;
        for (Expr e : targets) {
            if (!(e instanceof Ref)) continue;
            Ref t = (Ref) e;
            if (t.var == null || (t.kind != RefKind.SCALAR && t.kind != RefKind.ELEMENT && t.kind != RefKind.ARRAY)) continue;
            if (t.var.name.startsWith("PLI$")) continue;
            String c = checkFor(t.var);
            if (c == null) continue;
            PutStmt p = new PutStmt();
            p.line = line;
            p.mode = "DATA";
            p.hasSkip = true;
            DataItem di = new DataItem();
            di.line = line;
            Ref x = (Ref) copyExpr(t);
            if (t.defaultQual) x.qualifier = null;
            di.expr = x;
            p.items.add(di);
            List<List<String>> saved = new ArrayList<>(checkScopes);
            checkScopes.clear();
            resolvePut(p, b, ctx);
            for (int i = saved.size() - 1; i >= 0; i--) checkScopes.push(saved.get(i));
            conds.add(c);
            puts.add(p);
        }
    }

    void resolveStmt(Stmt s, Block b, Ctx ctx) {
        if (s == null) return;
        int pushed = 0;
        if (s.noCheck) {
            checkScopes.push(NOCHECK);
            pushed++;
        }
        if (s.checkNames != null && !(s instanceof ProcStmt)) {
            checkScopes.push(s.checkNames);
            pushed++;
        }
        try {
            resolveStmt0(s, b, ctx);
            if (s instanceof AssignStmt) {
                AssignStmt a = (AssignStmt) s;
                a.checkConds = new ArrayList<>();
                a.checks = new ArrayList<>();
                List<Expr> ts = new ArrayList<>(a.targets);
                if (a.expanded != null) for (Stmt x : a.expanded) if (x instanceof AssignStmt) ts.addAll(((AssignStmt) x).targets);
                addChecks(ts, b, ctx, a.checkConds, a.checks, s.line);
            } else if (s instanceof GetStmt) {
                GetStmt g = (GetStmt) s;
                g.checkConds = new ArrayList<>();
                g.checks = new ArrayList<>();
                List<Expr> ts = new ArrayList<>();
                if (g.dataTargets != null) ts.addAll(g.dataTargets);
                else {
                    for (DataItem d : g.items) if (d.expr != null) ts.add(d.expr);
                    for (EditPart ep : g.edit) for (DataItem d : ep.items) if (d.expr != null) ts.add(d.expr);
                }
                addChecks(ts, b, ctx, g.checkConds, g.checks, s.line);
            }
        } finally {
            for (int i = 0; i < pushed; i++) checkScopes.pop();
        }
    }

    void resolveStmt0(Stmt s, Block b, Ctx ctx) {
        curCtx = ctx;
        if (s instanceof PutStmt && ((PutStmt) s).edit != null)
            for (EditPart ep : ((PutStmt) s).edit) ep.formats = expandFormats(ep.formats, b, s.line, 0);
        if (s instanceof GetStmt && ((GetStmt) s).edit != null)
            for (EditPart ep : ((GetStmt) s).edit) ep.formats = expandFormats(ep.formats, b, s.line, 0);
        if (s instanceof ProcStmt || s instanceof DeclStmt || s instanceof NullStmt || s instanceof StopStmt) {
            // declarations are resolved per block (resolveVarDecl); procedures separately
        } else if (s instanceof AssignStmt) {
            AssignStmt as = (AssignStmt) s;
            if (as.byDimacross != null) byDimacross(as, b);
            resolveAssign(as, b, ctx);
        } else if (s instanceof IfStmt) {
            IfStmt i = (IfStmt) s;
            resolveCond(i.cond, b, ctx);
            resolveStmt(i.then, b, ctx);
            resolveStmt(i.otherwise, b, ctx);
        } else if (s instanceof DoStmt) {
            DoStmt d = (DoStmt) s;
            resolveLoopHeader(d, b, ctx);
            resolveStmts(d.body, b, ctx);
        } else if (s instanceof SelectStmt) {
            resolveSelect((SelectStmt) s, b, ctx);
        } else if (s instanceof BeginStmt) {
            BeginStmt bs = (BeginStmt) s;
            for (Var v : bs.block.vars) resolveVarDecl(v, bs.block, ctx);
            resolveStmts(bs.body, bs.block, ctx);
        } else if (s instanceof CallStmt) {
            CallStmt c = (CallStmt) s;
            Ref t = c.target;
            if (t.names.size() == 1 && t.qualifier == null && (t.names.get(0).equals("LOCNEWSPACE") || t.names.get(0).equals("LOCNEWVALUE"))
                    && lookup(t, b) == null) {
                locNew(c, b, ctx);
                return;
            }
            if (t.names.size() == 1 && t.qualifier == null && lookup(t, b) == null && !Builtins.isBuiltin(t.names.get(0))
                    && !isGeneric(t.names.get(0), b)) {
                // CALL of an undeclared name: contextually declared ENTRY EXTERNAL
                Proc e = new Proc();
                e.name = t.names.get(0);
                e.external = true;
                e.checked = false;
                e.implicit = true;
                e.extClass = e.method = sanitize(e.name);
                e.declLine = t.line;
                topProc(ctx).block.procs.put(e.name, e);
                warnings.add("line " + t.line + ": " + e.name + " is not declared; it is taken to be an external procedure"
                        + " (declare it with DCL " + e.name + " ENTRY(...) to have its arguments checked and converted)");
            }
            resolveRef(c.target, b, ctx, false, true);
            if (c.target.kind == RefKind.BUILTIN && Builtins.isSubroutine(c.target.builtin)) {
                if (c.task) throw new CompileError(s.line, c.target.builtin + " cannot be run as a task");
                return;
            }
            if (c.target.kind == RefKind.BUILTIN && c.target.type.kind == Kind.VOID)
                throw new CompileError(s.line, "internal: built-in subroutine " + c.target.builtin);
            if (c.target.kind != RefKind.CALL)
                throw new CompileError(s.line, c.target.fullName() + " is not a procedure");
            if (c.task) resolveTaskOptions(c, b, ctx);
        } else if (s instanceof ReturnStmt) {
            resolveReturn((ReturnStmt) s, b, ctx);
        } else if (s instanceof GotoStmt) {
            resolveGoto((GotoStmt) s, b, ctx);
        } else if (s instanceof LeaveStmt) {
            // checked by the code generator
        } else if (s instanceof AssertStmt) {
            resolveAssert((AssertStmt) s, b, ctx);
        } else if (s instanceof SignalStmt) {
            SignalStmt g = (SignalStmt) s;
            if (g.file != null) resolveFile(g.file, b, ctx, "SIGNAL " + g.condition);
        } else if (s instanceof PutStmt) {
            resolvePut((PutStmt) s, b, ctx);
        } else if (s instanceof GetStmt) {
            resolveGet((GetStmt) s, b, ctx);
        } else if (s instanceof OnStmt) {
            // body resolved separately in its own context
            OnStmt o = (OnStmt) s;
            ctx.setsUnits = true;
            b.setsUnits = true;
            if (o.file != null) resolveFile(o.file, b, ctx, "ON " + o.condition);
        } else if (s instanceof OpenStmt) {
            for (OpenItem it : ((OpenStmt) s).items) {
                resolveFile(it.file, b, ctx, "OPEN");
                if (it.title != null) checkAssignable(resolveExpr(it.title, b, ctx, false), Type.CHARVAR, it.line, false);
                if (it.linesize != null) needInteger(resolveExpr(it.linesize, b, ctx, false), it.line, "LINESIZE");
                if (it.pagesize != null) needInteger(resolveExpr(it.pagesize, b, ctx, false), it.line, "PAGESIZE");
            }
        } else if (s instanceof CloseStmt) {
            for (Expr f : ((CloseStmt) s).files) resolveFile(f, b, ctx, "CLOSE");
        } else if (s instanceof RecordStmt) {
            resolveRecord((RecordStmt) s, b, ctx);
        } else if (s instanceof DisplayStmt) {
            DisplayStmt d = (DisplayStmt) s;
            checkAssignable(resolveExpr(d.value, b, ctx, false), Type.CHARVAR, d.line, false);
            if (d.reply != null) {
                resolveTarget(d.reply, b, ctx);
                checkAssignable(Type.CHARVAR, d.reply.type, d.line, false);
            }
        } else if (s instanceof AllocateStmt) {
            for (AllocItem it : ((AllocateStmt) s).items) resolveAllocate(it, b, ctx);
        } else if (s instanceof FreeStmt) {
            for (FreeItem it : ((FreeStmt) s).items) resolveFree(it, b, ctx);
        } else if (s instanceof WaitStmt) {
            resolveWait((WaitStmt) s, b, ctx);
        } else if (s instanceof DelayStmt) {
            needInteger(resolveExpr(((DelayStmt) s).millis, b, ctx, false), s.line, "DELAY time");
        } else if (s instanceof FetchStmt) {
            resolveFetch((FetchStmt) s, b, ctx);
        } else if (s instanceof DefineStmt || s instanceof DefaultStmt || s instanceof FormatStmt || s instanceof EntryStmt) {
            // declarative; FORMAT statements are used by R(label); an ENTRY statement is passed through
        } else {
            throw new CompileError(s.line, "internal: unhandled statement " + s.getClass().getSimpleName());
        }
    }

    void resolveVarDecl(Var v, Block b, Ctx ctx) {
        if (v.structure || !declResolved.add(v)) return;
        if (v.isDefined()) return; // no storage: references are rewritten to the base
        if (v.controlled || v.based) {
            // no storage at block entry: bounds, lengths and INITIAL are evaluated by each ALLOCATE
            if (v.type.kind == Kind.AREA && v.type.len < 0)
                throw new CompileError(v.line, "AREA(*) is allowed only for parameters");
            return;
        }
        if (v.dims != null) {
            for (Bound bd : v.dims) {
                if (bd.star) {
                    if (!v.param) throw new CompileError(v.line, "(*) bounds are allowed only for parameters");
                    continue;
                }
                if (v.param) {
                    // the argument's bounds are used; the declared bounds are not checked
                    continue;
                }
                if (bd.lo != null) needInteger(resolveExpr(bd.lo, b, ctx, false), bd.lo.line, "array bound");
                needInteger(resolveExpr(bd.hi, b, ctx, false), bd.hi.line, "array bound");
                if (v.isStatic) {
                    if (bd.lo != null && !isConst(bd.lo) || !isConst(bd.hi))
                        throw new CompileError(v.line, "bounds of STATIC array " + v.name + " must be constants");
                }
            }
        }
        if (v.autoLen != null) needInteger(resolveExpr(v.autoLen, b, ctx, false), v.line, "string length");
        else if (v.type.len < 0 && !v.param)
            throw new CompileError(v.line, "(*) length is allowed only for parameters");
        if (v.init != null) resolveInit(v, v.init, b, ctx);
    }

    /** Resolve the bounds and INITIAL values of a CONTROLLED / BASED item for an ALLOCATE in ctx. */
    void resolveCreation(Var v, List<Bound> dims, Ctx ctx, int line) {
        if (dims != null) {
            for (Bound bd : dims) {
                if (bd.star)
                    throw new CompileError(line, "ALLOCATE " + v.qual + ": the array has (*) bounds, so the ALLOCATE must give them,"
                            + " e.g. ALLOCATE " + v.qual + "(n)");
                if (bd.lo != null) needInteger(resolveExpr(bd.lo, v.declBlock, ctx, false), bd.lo.line, "array bound");
                needInteger(resolveExpr(bd.hi, v.declBlock, ctx, false), bd.hi.line, "array bound");
            }
        }
        if (v.init != null) resolveInit(v, v.init, v.declBlock, ctx);
    }

    static boolean isConst(Expr e) {
        if (e instanceof NumLit) return true;
        if (e instanceof Unary) return isConst(((Unary) e).e);
        return false;
    }

    void resolveInit(Var v, List<InitItem> items, Block b, Ctx ctx) {
        for (InitItem ii : items) {
            if (ii.repeat != null) needInteger(resolveExpr(ii.repeat, b, ctx, false), v.line, "repetition factor");
            if (ii.group != null) resolveInit(v, ii.group, b, ctx);
            if (ii.value != null && v.type.kind == Kind.ENTRY) {
                // INITIAL(proc) of an ENTRY variable: the procedure itself, not a call
                entryCtx = true;
                try {
                    resolveExpr(ii.value, b, ctx, false);
                } finally {
                    entryCtx = false;
                }
                checkEntryValue(ii.value, v.sig, ii.value.line, "the INITIAL value of " + v.qual);
                if (v.isStatic && ((Ref) ii.value).kind == RefKind.ENTRYVAL) staticEntryInits.add(new Object[] {v, ii.value});
            } else if (ii.value != null) {
                Type t = resolveExpr(ii.value, b, ctx, false);
                checkAssignable(t, v.type, ii.value.line, false);
            }
            if (!v.isArray() && (ii.repeat != null || ii.group != null || items.size() > 1))
                throw new CompileError(v.line, "scalar " + v.name + " can have only one INITIAL value");
        }
    }

    boolean isStructRef(Expr e, Block b) {
        if (!(e instanceof Ref)) return false;
        Object s = lookup((Ref) e, b);
        return s instanceof Var && ((Var) s).structure;
    }

    /** dimensions of leaf beyond those the subscripts of sr give (0 if sr has none) */
    static int extraDims(Ref sr, Var leaf) {
        return (leaf.dims == null ? 0 : leaf.dims.size()) - (sr.args == null ? 0 : sr.args.size());
    }

    /**
     * A reference to elementary item leaf of the structure that sr refers to: the same subscripts
     * (for an element of an array of structures), then extra (for the leaf's own dimensions),
     * and the same locating pointer.
     */
    Ref leafRef(Ref sr, Var leaf, List<Expr> extra, int line) {
        List<Expr> args = new ArrayList<>();
        if (sr.args != null) for (Expr x : sr.args) args.add(copyExpr(x));
        for (Expr x : extra) args.add(copyExpr(x));
        Ref r = new Ref(new ArrayList<>(java.util.Arrays.asList(leaf.qual.split("\\."))), args.isEmpty() ? null : args);
        r.line = line;
        if (sr.qualifier != null && !sr.defaultQual) r.qualifier = copyExpr(sr.qualifier);
        return r;
    }

    /** resolved references to each elementary item of the structure x refers to (whole arrays, when the item is one) */
    List<Ref> structLeafRefs(Ref x, Block b, Ctx ctx, boolean allowArrays) {
        List<Ref> out = new ArrayList<>();
        for (Var leaf : x.var.leaves) {
            Ref lr = leafRef(x, leaf, new ArrayList<>(), x.line);
            if (x.defaultQual) lr.qualifier = null;
            boolean ec = entryCtx;
            entryCtx = leaf.type.kind == Kind.ENTRY; // an ENTRY member is its value, not a call
            try {
                resolveRef(lr, b, ctx, allowArrays, false);
            } finally {
                entryCtx = ec;
            }
            out.add(lr);
        }
        return out;
    }

    /** a compiler-made loop index (STATIC FIXED BIN(31)) for the k-th nested member loop */
    /** a new compiler-made STATIC variable of type t (READ INTO a member of a UNION, ...) */
    Ref hiddenVar(Type t, int line) {
        Proc top = mainProc != null ? mainProc : procs.get(0);
        Var v = new Var();
        v.id = nextId++;
        v.name = v.qual = "PLI$V" + v.id;
        v.type = t;
        v.owner = top;
        v.line = line;
        v.root = v;
        v.leaves = new ArrayList<>(List.of(v));
        v.declBlock = top.block;
        v.isStatic = true;
        v.isField = true;
        v.javaName = sanitize(v.name) + "$" + v.id;
        top.block.add(v);
        allVars.add(v);
        Ref r = new Ref(new ArrayList<>(List.of(v.name)), null);
        r.line = line;
        return r;
    }

    Ref hiddenIndex(int k, int line) {
        while (hiddenIndexes.size() <= k) {
            Proc top = mainProc != null ? mainProc : procs.get(0);
            Var v = new Var();
            v.name = v.qual = "PLI$I" + (hiddenIndexes.size() + 1);
            v.type = Type.BIN31;
            v.owner = top;
            v.id = nextId++;
            v.line = line;
            v.root = v;
            v.leaves = new ArrayList<>(List.of(v));
            v.declBlock = top.block;
            v.isStatic = true;
            v.isField = true;
            v.javaName = sanitize(v.name) + "$" + v.id;
            top.block.add(v);
            allVars.add(v);
            hiddenIndexes.add(v);
        }
        Ref r = new Ref(new ArrayList<>(List.of(hiddenIndexes.get(k).name)), null);
        r.line = line;
        return r;
    }

    /** DO PLI$Ik = LBOUND(leaf, d) TO HBOUND(leaf, d) for each extra dimension d of leaf: outermost first */
    List<DoStmt> memberLoops(Ref sr, Var leaf, int line, List<Expr> indexes) {
        List<DoStmt> loops = new ArrayList<>();
        int have = sr.args == null ? 0 : sr.args.size();
        for (int k = 0; k < extraDims(sr, leaf); k++) {
            DoStmt d = new DoStmt();
            d.line = line;
            d.iterative = true;
            d.var = hiddenIndex(k, line);
            Ref whole = leafRef(new Ref(sr.names, null), leaf, new ArrayList<>(), line);
            if (sr.qualifier != null && !sr.defaultQual) whole.qualifier = copyExpr(sr.qualifier);
            d.from = boundCall("LBOUND", whole, have + k + 1, line);
            d.to = boundCall("HBOUND", (Ref) copyExpr(whole), have + k + 1, line);
            loops.add(d);
            indexes.add(hiddenIndex(k, line));
        }
        return loops;
    }

    static boolean sameDims(Var a, Var b) {
        return (a.dims == null ? 0 : a.dims.size()) == (b.dims == null ? 0 : b.dims.size());
    }

    static Expr boundCall(String fn, Ref array, int dim, int line) {
        NumLit n = new NumLit(String.valueOf(dim));
        n.line = line;
        Ref r = new Ref(new ArrayList<>(List.of(fn)), new ArrayList<>(List.of(array, n)));
        r.line = line;
        return r;
    }

    /** S = T (member by member) or S = expression (to every member); S may be an element S(i) */
    void resolveStructAssign(AssignStmt a, Block b, Ctx ctx) {
        a.expanded = new ArrayList<>();
        Ref src = null;
        if (isStructRef(a.value, b)) {
            src = (Ref) a.value;
            resolveRef(src, b, ctx, true, false, true);
        }
        for (Expr t : a.targets) {
            if (!isStructRef(t, b))
                throw new CompileError(a.line, "in a multiple assignment the targets must all be structures, or none of them");
            Ref tr = (Ref) t;
            resolveRef(tr, b, ctx, true, false, true);
            List<Var> tl = tr.var.leaves;
            if (src != null) {
                List<Var> sl = src.var.leaves;
                if (sl.size() != tl.size())
                    throw new CompileError(a.line, "structures " + tr.var.qual + " and " + src.var.qual + " have different"
                            + " numbers of members (" + tl.size() + " and " + sl.size() + "), so one cannot be assigned to the other");
                if ((tr.var.dims != null && tr.args == null) != (src.var.dims != null && src.args == null))
                    throw new CompileError(a.line, "assign an array of structures to another array of structures, or an element"
                            + " to an element");
            }
            for (int i = 0; i < tl.size(); i++) {
                Var leaf = tl.get(i);
                List<Expr> idx = new ArrayList<>();
                // element by element when either side is an element of an array of structures
                boolean loop = tr.args != null || (src != null && src.args != null);
                List<DoStmt> loops = loop ? memberLoops(tr, leaf, a.line, idx) : new ArrayList<>();
                Expr v;
                if (src != null) {
                    Var sleaf = src.var.leaves.get(i);
                    if (loop ? extraDims(src, sleaf) != idx.size() : !sameDims(leaf, sleaf))
                        throw new CompileError(a.line, "members " + leaf.qual + " and " + sleaf.qual + " have different dimensions");
                    v = leafRef(src, sleaf, loop ? idx : new ArrayList<>(), a.line);
                } else {
                    v = copyExpr(a.value);
                }
                AssignStmt x = new AssignStmt(new ArrayList<>(List.of(leafRef(tr, leaf, idx, a.line))), v);
                x.line = a.line;
                Stmt st = x;
                for (int k = loops.size() - 1; k >= 0; k--) {
                    loops.get(k).body.add(st);
                    st = loops.get(k);
                }
                resolveStmt(st, b, ctx);
                a.expanded.add(st);
            }
        }
    }

    /** the name of member leaf relative to structure s: C.D for A.B.C.D in A.B */
    static String relPath(Var s, Var leaf) {
        return leaf == s ? "" : leaf.qual.substring(s.qual.length() + 1);
    }

    void collectStructRefs(Expr e, Block b, Ctx ctx, List<Ref> out) {
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            if (isStructRef(r, b)) {
                resolveRef(r, b, ctx, true, false, true);
                out.add(r);
                return;
            }
            if (r.args != null) for (Expr x : r.args) collectStructRefs(x, b, ctx, out);
        } else if (e instanceof Unary) {
            collectStructRefs(((Unary) e).e, b, ctx, out);
        } else if (e instanceof Binary) {
            collectStructRefs(((Binary) e).l, b, ctx, out);
            collectStructRefs(((Binary) e).r, b, ctx, out);
        }
    }

    /** a copy of e in which each structure reference is replaced by its member (with the loop indexes) */
    Expr substMembers(Expr e, java.util.IdentityHashMap<Ref, Var> m, List<Expr> idx, int line) {
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            if (m.containsKey(r))
                return leafRef(r, m.get(r), extraDims(r, m.get(r)) == 0 ? new ArrayList<>() : idx, line);
            List<Expr> args = null;
            if (r.args != null) {
                args = new ArrayList<>();
                for (Expr x : r.args) args.add(substMembers(x, m, idx, line));
            }
            Ref x = new Ref(new ArrayList<>(r.names), args);
            x.line = r.line;
            if (r.qualifier != null && !r.defaultQual) x.qualifier = copyExpr(r.qualifier);
            return x;
        }
        if (e instanceof Unary) {
            Unary u = new Unary(((Unary) e).op, substMembers(((Unary) e).e, m, idx, line));
            u.line = e.line;
            return u;
        }
        if (e instanceof Binary) {
            Binary x = new Binary(((Binary) e).op, substMembers(((Binary) e).l, m, idx, line),
                    substMembers(((Binary) e).r, m, idx, line));
            x.line = e.line;
            return x;
        }
        return copyExpr(e);
    }

    /**
     * T = expression, BY NAME: for each elementary member of T whose name (relative to T) is also a
     * member of every structure in the expression, T.m = the expression with each structure S as S.m.
     */
    void resolveByName(AssignStmt a, Block b, Ctx ctx) {
        a.expanded = new ArrayList<>();
        List<Ref> srcs = new ArrayList<>();
        collectStructRefs(a.value, b, ctx, srcs);
        for (Expr t : a.targets) {
            if (!isStructRef(t, b))
                throw new CompileError(a.line, "BY NAME assignment needs structure targets; " + ((Ref) t).fullName() + " is not a structure");
            Ref tr = (Ref) t;
            resolveRef(tr, b, ctx, true, false, true);
            int matched = 0;
            for (Var leaf : tr.var.leaves) {
                String path = relPath(tr.var, leaf);
                java.util.IdentityHashMap<Ref, Var> m = new java.util.IdentityHashMap<>();
                boolean all = true;
                for (Ref s : srcs) {
                    Var found = null;
                    for (Var l : s.var.leaves) if (relPath(s.var, l).equals(path)) found = l;
                    if (found == null) {
                        all = false;
                        break;
                    }
                    m.put(s, found);
                }
                if (!all) continue;
                List<Expr> idx = new ArrayList<>();
                List<DoStmt> loops = memberLoops(tr, leaf, a.line, idx);
                for (Ref s : srcs)
                    if (extraDims(s, m.get(s)) != idx.size() && extraDims(s, m.get(s)) != 0)
                        throw new CompileError(a.line, "BY NAME: members " + leaf.qual + " and " + m.get(s).qual
                                + " have different dimensions");
                AssignStmt x = new AssignStmt(new ArrayList<>(List.of(leafRef(tr, leaf, idx, a.line))),
                        substMembers(a.value, m, idx, a.line));
                x.line = a.line;
                Stmt st = x;
                for (int k = loops.size() - 1; k >= 0; k--) {
                    loops.get(k).body.add(st);
                    st = loops.get(k);
                }
                resolveStmt(st, b, ctx);
                a.expanded.add(st);
                matched++;
            }
            if (matched == 0)
                warnings.add("line " + a.line + ": BY NAME assignment to " + tr.var.qual + " matches no members; it does nothing");
        }
    }

    /** a structure in a GET or PUT data list stands for its members, in order */
    void expandStructItems(List<DataItem> items, Block b, String verb) {
        for (int i = 0; i < items.size(); i++) {
            DataItem di = items.get(i);
            if (di.group != null || !isStructRef(di.expr, b)) continue;
            Ref sr = (Ref) di.expr;
            Var sv = (Var) lookup(sr, b);
            if (sv.dims != null && sr.args == null) continue; // the whole array: resolveDataItems loops over it
            items.remove(i);
            int k = i;
            for (Var leaf : sv.leaves) {
                List<Expr> idx = new ArrayList<>();
                List<DoStmt> loops = sr.args != null ? memberLoops(sr, leaf, di.line, idx) : new ArrayList<>();
                DataItem x = new DataItem();
                x.expr = leafRef(sr, leaf, idx, di.line);
                x.line = di.line;
                for (int n = loops.size() - 1; n >= 0; n--) {
                    DataItem g = new DataItem();
                    g.group = new ArrayList<>(List.of(x));
                    g.loop = loops.get(n);
                    g.line = di.line;
                    x = g;
                }
                items.add(k++, x);
            }
            i = k - 1;
        }
    }
}
