package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Declarations (the resolver's first pass): procedures and blocks, LIKE, DEFINE and TYPE.
 */
abstract class ResolveDecls extends ResolverBase {
    // ===================================================== declarations (pass 1)

    static String sanitize(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) sb.append(Character.isLetterOrDigit(c) || c == '_' ? c : '_');
        return sb.toString();
    }

    static boolean containsLike(DeclItem it) {
        if (it.attrs.like != null) return true;
        for (DeclItem m : it.members) if (containsLike(m)) return true;
        return false;
    }

    static DeclItem copyDecl(DeclItem src, int line) {
        DeclItem c = new DeclItem();
        c.level = src.level;
        c.name = src.name;
        c.rawName = src.rawName;
        c.line = line;
        c.attrs = src.attrs.copy();
        if (src.dims != null) {
            c.dims = new ArrayList<>();
            for (Bound bd : src.dims) {
                Bound n = new Bound();
                n.lo = bd.lo == null ? null : copyExpr(bd.lo);
                n.hi = bd.hi == null ? null : copyExpr(bd.hi);
                n.star = bd.star;
                n.refer = bd.refer == null ? null : (Ref) copyExpr(bd.refer);
                c.dims.add(n);
            }
        }
        for (DeclItem m : src.members) c.members.add(copyDecl(m, line));
        return c;
    }

    /** give each LIKE item the members of its structure; false if a structure is not declared (yet) */
    boolean expandLike(DeclItem it, Block b, boolean last) {
        boolean ok = true;
        if (it.attrs.like != null) {
            Ref like = it.attrs.like;
            if (!it.members.isEmpty())
                throw new CompileError(it.line, it.name + " is declared LIKE " + like.fullName() + ", so it cannot have members of its own");
            if (like.args != null || like.qualifier != null)
                throw new CompileError(it.line, "LIKE names a structure without subscripts or pointer: LIKE " + like.names.get(0));
            Object s = lookup(like, b);
            if (s instanceof Var && ((Var) s).structure && ((Var) s).decl != null) {
                for (DeclItem m : ((Var) s).decl.members) it.members.add(copyDecl(m, it.line));
                it.attrs.like = null;
            } else if (s != null && !(s instanceof Var && ((Var) s).structure)) {
                throw new CompileError(it.line, "LIKE " + like.fullName() + ": it is not a structure");
            } else {
                if (last) throw new CompileError(it.line, "LIKE " + like.fullName() + ": no structure of that name is declared"
                        + " (or it is itself declared LIKE this one)");
                return false;
            }
        }
        for (DeclItem m : it.members) ok &= expandLike(m, b, last);
        return ok;
    }

    void declareLikes() {
        while (!pendingLike.isEmpty()) {
            boolean progress = false;
            for (java.util.Iterator<Object[]> i = pendingLike.iterator(); i.hasNext(); ) {
                Object[] p = i.next();
                DeclItem it = (DeclItem) p[0];
                if (!expandLike(it, (Block) p[1], false)) continue;
                declareItem(it, (Block) p[1], (Ctx) p[2], null, null, null);
                i.remove();
                progress = true;
            }
            if (!progress) {
                Object[] p = pendingLike.get(0);
                expandLike((DeclItem) p[0], (Block) p[1], true);
            }
        }
    }

    void buildProc(ProcStmt ps, Block parentBlock, Proc parentProc) {
        Proc p = new Proc();
        p.node = ps;
        ps.sym = p;
        p.name = ps.name;
        p.parentProc = parentProc;
        p.lexParent = parentProc;
        if (ps.main && parentProc != null) throw new CompileError(ps.line, "a nested procedure cannot have OPTIONS(MAIN)");
        p.isMain = ps.main;
        p.byValue = ps.byValue;
        if (p.isMain) mainProc = p;
        Proc prev = parentBlock.procs.get(ps.name);
        if (prev != null && !prev.external) throw new CompileError(ps.line, "procedure " + ps.name + " is defined twice");
        parentBlock.procs.put(ps.name, p);
        p.block = new Block(parentBlock);
        if (p.isMain) p.method = "$main";
        else if (parentProc == null) p.method = sanitize(ps.name);
        else p.method = sanitize(ps.name) + "$" + (nextId++);
        procs.add(p);
        List<EntryStmt> ents = new ArrayList<>();
        for (Stmt st : ps.body) if (st instanceof EntryStmt) ents.add((EntryStmt) st);
        for (Stmt st : ps.body) noNestedEntry(st, true);
        if (!ents.isEmpty()) {
            if (p.isMain) throw new CompileError(ents.get(0).line, "the MAIN procedure cannot have ENTRY statements");
            Set<String> all = new java.util.LinkedHashSet<>(ps.params);
            for (EntryStmt e : ents) all.addAll(e.params);
            paramNameSets.put(p, all);
        }
        declareBlock(ps.body, p.block, p);
    }

    /** the parameters of procedure p (after LIKE is expanded: a parameter may be declared LIKE a structure) */
    void bindParams(Proc p) {
        ProcStmt ps = p.node;
        Block parentBlock = p.block.parent;
        List<EntryStmt> ents = new ArrayList<>();
        for (Stmt st : ps.body) if (st instanceof EntryStmt) ents.add((EntryStmt) st);
        if (p.isMain && !ps.params.isEmpty()) {
            // PROC(PARM) OPTIONS(MAIN): PARM receives the command line (its arguments, separated by blanks),
            // as an ordinary variable assigned when the program starts
            if (ps.params.size() > 1)
                throw new CompileError(ps.line, "the MAIN procedure can have one parameter, which receives the command line"
                        + " (declare it CHARACTER(100) VARYING)");
            String name = ps.params.remove(0);
            Ref target = new Ref(new ArrayList<>(List.of(name)), null);
            target.line = ps.line;
            Ref value = new Ref(new ArrayList<>(List.of("PLIMAINPARM$")), new ArrayList<>());
            value.line = ps.line;
            AssignStmt set = new AssignStmt(new ArrayList<>(List.of(target)), value);
            set.line = ps.line;
            ps.body.add(0, set);
        }
        for (String name : ps.params) {
            Var v = null;
            List<Var> l = p.block.byName.get(name);
            if (l != null) for (Var x : l) if (x.qual.equals(name)) v = x;
            if (v == null) {
                v = implicitVar(name, p.block, p, ps.line);
                warnings.add("line " + ps.line + ": parameter " + name + " of " + ps.name + " is not declared; assuming " + v.type);
            }
            if (v.structure) {
                // a structure parameter: passed as a pointer to the argument's storage
                if (v.structPtr == null) throw new CompileError(ps.line, "parameter " + name + " must be a level-1 structure");
                if (p.params.contains(v.structPtr)) throw new CompileError(ps.line, "parameter " + name + " listed twice");
                v.structPtr.param = true;
                p.params.add(v.structPtr);
                continue;
            }
            if (v.external) throw new CompileError(v.line, "parameter " + name + " cannot be EXTERNAL");
            if (v.fileConst) {
                // DCL F FILE for a parameter: a file parameter, not a file constant
                v.fileConst = false;
                v.isStatic = false;
            }
            if (v.based) throw new CompileError(v.line, "parameter " + name + " cannot be BASED");
            if (v.isStatic) throw new CompileError(v.line, "parameter " + name + " cannot be STATIC");
            if (v.init != null) throw new CompileError(v.line, "parameter " + name + " cannot have INITIAL");
            if (p.params.contains(v)) throw new CompileError(ps.line, "parameter " + name + " listed twice");
            v.param = true;
            v.isField = false;
            p.params.add(v);
        }
        if (ps.returns != null) p.ret = typeOf(ps.returns, null, ps.line);
        if (!ents.isEmpty()) makeEntries(p, ps, ents, parentBlock);
        for (Var v : p.block.vars) {
            if (v.optional && !v.param && (v.structPtr == null || !v.structPtr.param))
                throw new CompileError(v.line, v.qual + " is OPTIONAL but is not a parameter of " + ps.name);
        }
    }

    void findFetches(Stmt s) {
        if (s == null) return;
        if (s instanceof FetchStmt) fetchNames.addAll(((FetchStmt) s).names);
        else if (s instanceof ProcStmt) for (Stmt x : ((ProcStmt) s).body) findFetches(x);
        else if (s instanceof DoStmt) for (Stmt x : ((DoStmt) s).body) findFetches(x);
        else if (s instanceof BeginStmt) for (Stmt x : ((BeginStmt) s).body) findFetches(x);
        else if (s instanceof IfStmt) {
            findFetches(((IfStmt) s).then);
            findFetches(((IfStmt) s).otherwise);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) findFetches(w.body);
            findFetches(((SelectStmt) s).otherwise);
        } else if (s instanceof OnStmt) findFetches(((OnStmt) s).body);
    }

    void resolveFetch(FetchStmt f, Block b, Ctx ctx) {
        for (int i = 0; i < f.names.size(); i++) {
            String n = f.names.get(i);
            Ref r = new Ref(new ArrayList<>(List.of(n)), null);
            r.line = f.line;
            Object o = lookup(r, b);
            if (!(o instanceof Proc) || !((Proc) o).external)
                throw new CompileError(f.line, (f.release ? "RELEASE " : "FETCH ") + n + ": " + n
                        + " must be declared as an external entry (DCL " + n + " ENTRY ...)");
            Proc p = (Proc) o;
            p.fetchable = true;
            f.entries.add(p);
            Expr t = f.titles.get(i);
            if (t != null) checkAssignable(resolveExpr(t, b, ctx, false), Type.CHARVAR, f.line, false);
        }
    }

    /** ENTRY statements must be in the procedure's own statements, not inside DO, IF, SELECT or BEGIN */
    static void noNestedEntry(Stmt s, boolean top) {
        if (s == null) return;
        if (s instanceof EntryStmt && !top)
            throw new CompileError(s.line, "an ENTRY statement must be one of its procedure's own statements"
                    + " (not inside DO, IF, SELECT or BEGIN)");
        if (s instanceof DoStmt) for (Stmt x : ((DoStmt) s).body) noNestedEntry(x, false);
        else if (s instanceof BeginStmt) for (Stmt x : ((BeginStmt) s).body) noNestedEntry(x, false);
        else if (s instanceof IfStmt) {
            noNestedEntry(((IfStmt) s).then, false);
            noNestedEntry(((IfStmt) s).otherwise, false);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) noNestedEntry(w.body, false);
            noNestedEntry(((SelectStmt) s).otherwise, false);
        }
    }

    /**
     * A procedure with ENTRY statements: its code takes a hidden first parameter saying which entry point
     * was called, then the parameters of all its entry points. Each entry point (the procedure's own name
     * included) is a procedure of its own that calls that code.
     */
    void makeEntries(Proc p, ProcStmt ps, List<EntryStmt> ents, Block parentBlock) {
        Var which = new Var();
        which.name = which.qual = "PLI$ENTRY";
        which.type = Type.BIN31;
        which.owner = p;
        which.id = nextId++;
        which.line = ps.line;
        which.root = which;
        which.leaves = new ArrayList<>(List.of(which));
        which.declBlock = p.block;
        which.param = true;
        which.javaName = "PLI$ENTRY$" + which.id;
        p.block.add(which);
        allVars.add(which);
        List<Var> own = new ArrayList<>(p.params);
        List<List<Var>> entryParams = new ArrayList<>();
        entryParams.add(own);
        for (EntryStmt e : ents) {
            List<Var> l = new ArrayList<>();
            for (String name : e.params) {
                Var v = null;
                for (Var x : p.params) if (x.name.equals(name) && x.qual.equals(name)) v = x;
                if (v == null) {
                    List<Var> found = p.block.byName.get(name);
                    if (found != null) for (Var x : found) if (x.qual.equals(name)) v = x;
                    if (v == null) {
                        v = implicitVar(name, p.block, p, e.line);
                        warnings.add("line " + e.line + ": parameter " + name + " of entry " + e.name + " is not declared; assuming " + v.type);
                    }
                    if (v.external || v.controlled || v.isStatic || v.init != null || (v.based && v.structPtr == null))
                        throw new CompileError(v.line, "parameter " + name + " cannot be EXTERNAL, CONTROLLED, BASED, STATIC or have INITIAL");
                    if (v.fileConst) {
                        v.fileConst = false;
                        v.isStatic = false;
                    }
                    if (v.structPtr != null) v = v.structPtr;
                    v.param = true;
                    v.isField = false;
                    p.params.add(v);
                }
                if (l.contains(v)) throw new CompileError(e.line, "parameter " + name + " listed twice");
                l.add(v);
            }
            entryParams.add(l);
        }
        p.params.add(0, which);
        p.entries = new ArrayList<>();
        String base = p.method;
        p.method = base + "$impl";
        for (int k = 0; k <= ents.size(); k++) {
            EntryStmt e = k == 0 ? null : ents.get(k - 1);
            Proc st = new Proc();
            st.node = ps;
            st.name = e == null ? p.name : e.name;
            st.parentProc = p.parentProc;
            st.lexParent = p.lexParent;
            st.block = new Block(parentBlock);
            st.params = entryParams.get(k);
            st.ret = p.ret;
            if (e != null && e.returns != null) {
                Type rt = typeOf(e.returns, null, e.line);
                if (!rt.sameStorage(p.ret) || rt.kind != p.ret.kind)
                    throw new CompileError(e.line, "entry " + e.name + " RETURNS(" + rt + "), but " + p.name + " returns "
                            + (p.ret.kind == Kind.VOID ? "no value" : p.ret.toString()) + ": all entry points must return the same type");
            } else if (e != null && p.ret.kind != Kind.VOID && e.returns == null) {
                // the entry returns what the procedure does
            }
            st.entryImpl = p;
            st.entryIndex = k;
            st.entryStmt = e;
            st.callees.add(p);
            if (e == null) st.method = base;
            else if (p.parentProc == null) st.method = sanitize(e.name);
            else st.method = sanitize(e.name) + "$" + (nextId++);
            if (e != null) {
                e.sym = st;
                Proc prev = parentBlock.procs.get(e.name);
                if (prev != null && !prev.external) throw new CompileError(e.line, "entry name " + e.name + " is already a procedure");
            }
            parentBlock.procs.put(st.name, st);
            p.entries.add(st);
            procs.add(st);
        }
    }

    void addLabel(Ctx ctx, String name, Stmt s) {
        if (ctx.labels.containsKey(name)) throw new CompileError(s.line, "label " + name + " is defined twice");
        LabelInfo li = new LabelInfo(name, nextLabel++, ctx);
        ctx.labels.put(name, li);
        int k = name.indexOf('(');
        if (k > 0) ctx.labelArrays.computeIfAbsent(name.substring(0, k), x -> new java.util.TreeMap<>())
                .put(Long.parseLong(name.substring(k + 1, name.length() - 1)), li);
    }

    /** a label constant visible in ctx (in it or in a procedure containing it), or null */
    static LabelInfo findLabel(Ctx ctx, String name) {
        for (Ctx c = ctx; c != null; c = c.lexParent) {
            LabelInfo li = c.labels.get(name);
            if (li != null) return li;
        }
        return null;
    }

    static java.util.TreeMap<Long, LabelInfo> findLabelArray(Ctx ctx, String name) {
        for (Ctx c = ctx; c != null; c = c.lexParent) {
            java.util.TreeMap<Long, LabelInfo> m = c.labelArrays.get(name);
            if (m != null) return m;
        }
        return null;
    }

    /** a label used as a value can be the target of GO TO through a variable, from anywhere */
    static void labelValueUsed(LabelInfo li) {
        li.valueUsed = true;
        li.nonLocalTarget = true;
        li.ctx.needsGotoHandler = true;
    }

    void declare(List<Stmt> stmts, Block b, Ctx ctx) {
        for (Stmt s : stmts) declareStmt(s, b, ctx);
    }

    /** the statements of a block: first its DEFINE and DEFAULT statements, which apply to the whole block */
    void declareBlock(List<Stmt> stmts, Block b, Ctx ctx) {
        List<Stmt> found = new ArrayList<>();
        for (Stmt s : stmts) prescan(s, found);
        for (Stmt s : found) if (s instanceof DefaultStmt) b.defaults.addAll(((DefaultStmt) s).rules);
        for (Stmt s : found) if (s instanceof FormatStmt) for (String l : s.labels) {
            if (b.formats.containsKey(l)) throw new CompileError(s.line, "FORMAT label " + l + " is used twice in the same block");
            b.formats.put(l, (FormatStmt) s);
        }
        for (Stmt s : found) if (s instanceof DefineStmt) define((DefineStmt) s, b, ctx);
        declare(stmts, b, ctx);
    }

    static void prescan(Stmt s, List<Stmt> out) {
        if (s instanceof DefineStmt || s instanceof DefaultStmt || s instanceof FormatStmt) out.add(s);
        else if (s instanceof DoStmt) for (Stmt x : ((DoStmt) s).body) prescan(x, out);
        else if (s instanceof IfStmt) {
            if (((IfStmt) s).then != null) prescan(((IfStmt) s).then, out);
            if (((IfStmt) s).otherwise != null) prescan(((IfStmt) s).otherwise, out);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) if (w.body != null) prescan(w.body, out);
            if (((SelectStmt) s).otherwise != null) prescan(((SelectStmt) s).otherwise, out);
        }
    }

    // ------------------------------------------------------------- DEFINE and TYPE

    Object typeLookup(String name, Block b) {
        for (Block x = b; x != null; x = x.parent) {
            Object t = x.types.get(name);
            if (t != null) return t;
        }
        return null;
    }

    /** the type named by an ORDINAL or ALIAS; null if the name is a structure type or not a type */
    Type namedType(String name, Block b, int line) {
        Object t = typeLookup(name, b);
        if (t instanceof Type.Ordinal) return Type.ordinal((Type.Ordinal) t);
        if (t instanceof Attrs) return typeOf((Attrs) t, null, line);
        return null;
    }

    /** the hidden BASED structure that stands for a DEFINE STRUCTURE */
    Var structTemplate(String name, Block b, int line) {
        Object t = typeLookup(name, b);
        if (!(t instanceof Var)) throw new CompileError(line, name + " is not a structure type (DEFINE STRUCTURE 1 " + name + ", ...)");
        return (Var) t;
    }

    /** NEW(:t:) in ctx: resolve what creating the structure evaluates (bounds, lengths, INITIAL) */
    void prepareNew(Var v, Ctx ctx, int line) {
        for (Var leaf : v.leaves) {
            resolveCreation(leaf, leaf.dims, ctx, line);
            if (leaf.lenExpr != null) needInteger(resolveExpr(leaf.lenExpr, leaf.declBlock, ctx, false), line, "string length");
        }
    }

    void define(DefineStmt d, Block b, Ctx ctx) {
        if (b.types.containsKey(d.name)) throw new CompileError(d.line, "type " + d.name + " is defined twice in the same block");
        switch (d.what) {
            case "ALIAS":
                expandTypeAttrs(d.attrs, b, d.line);
                b.types.put(d.name, d.attrs);
                return;
            case "ORDINAL": {
                Type.Ordinal o = new Type.Ordinal(d.name);
                long next = 0;
                for (int i = 0; i < d.members.size(); i++) {
                    long v = next;
                    Expr ve = d.values.get(i);
                    if (ve != null) {
                        Integer k = Builtins.constInt(ve);
                        if (k == null) throw new CompileError(d.line, "VALUE of ordinal member " + d.members.get(i) + " must be an integer constant");
                        v = k;
                        if (i > 0 && v <= o.last())
                            throw new CompileError(d.line, "the values of the members of ordinal " + d.name + " must increase");
                    }
                    String m = d.members.get(i);
                    if (o.names.contains(m)) throw new CompileError(d.line, "ordinal " + d.name + " has member " + m + " twice");
                    if (b.ordConsts.containsKey(m)) throw new CompileError(d.line, m + " is already a member of ordinal " + b.ordConsts.get(m).name);
                    o.names.add(m);
                    o.values.add(v);
                    next = v + 1;
                }
                o.signed = d.signed || o.first() < 0;
                long big = Math.max(Math.abs(o.first()), Math.abs(o.last()));
                o.prec = d.prec != null ? d.prec : big < 128 ? 7 : big < 32768 ? 15 : 31;
                b.types.put(d.name, o);
                for (String m : o.names) b.ordConsts.put(m, o);
                return;
            }
            default: {
                // a structure type: a hidden BASED structure gives its layout, for TYPE, HANDLE and NEW
                b.types.put(d.name, Boolean.TRUE); // a HANDLE of the type may appear in its own members
                DeclItem t = copyDecl(d.struct, d.line);
                t.name = "PLI$T_" + d.name;
                t.attrs = new Attrs();
                t.attrs.based = true;
                t.attrs.line = d.line;
                expandTypes(t, b, false);
                if (containsLike(t)) throw new CompileError(d.line, "LIKE cannot be used in DEFINE STRUCTURE; use TYPE");
                declareItem(t, b, ctx, null, null, null);
                Var v = null;
                for (Var x : b.byName.get(t.name)) if (x.qual.equals(t.name)) v = x;
                b.types.put(d.name, v);
            }
        }
    }

    /** TYPE t of ALIAS or ORDINAL: the attributes it stands for */
    void expandTypeAttrs(Attrs a, Block b, int line) {
        for (int depth = 0; a.typeName != null; depth++) {
            if (depth > 40) throw new CompileError(line, "TYPE " + a.typeName + " refers to itself");
            Object t = typeLookup(a.typeName, b);
            if (t == null) throw new CompileError(line, "TYPE " + a.typeName + ": no type of that name is defined");
            if (t instanceof Var || t == Boolean.TRUE)
                throw new CompileError(line, "TYPE " + a.typeName + " is a structure type: it can be used only for a structure");
            String n = a.typeName;
            a.typeName = null;
            if (t instanceof Type.Ordinal) a.ordType = n;
            else {
                Parser.merge(a, ((Attrs) t).copy());
                if (a.entry) a.variable = true; // TYPE of an ENTRY alias declares an entry variable
            }
        }
        if (a.ordType != null) {
            Object t = typeLookup(a.ordType, b);
            if (!(t instanceof Type.Ordinal)) throw new CompileError(line, "ORDINAL " + a.ordType + ": no ordinal of that name is defined");
            a.ordinal = (Type.Ordinal) t;
        }
    }

    /** expand TYPE (of structure types, aliases and ordinals) in a declaration; members of TYPE t are copied */
    void expandTypes(DeclItem it, Block b, boolean topLevel) {
        Attrs a = it.attrs;
        if (a.typeName != null) {
            Object t = typeLookup(a.typeName, b);
            if (t instanceof Var) {
                if (!it.members.isEmpty())
                    throw new CompileError(it.line, it.name + " is declared TYPE " + a.typeName + ", so it cannot have members of its own");
                it.attrs = a = a.copy();
                for (DeclItem m : ((Var) t).decl.members) it.members.add(copyDecl(m, it.line));
                a.typeName = null;
            } else if (t == Boolean.TRUE) {
                throw new CompileError(it.line, "TYPE " + a.typeName + " is used inside its own DEFINE STRUCTURE (use HANDLE " + a.typeName + ")");
            } else {
                it.attrs = a = a.copy();
                expandTypeAttrs(a, b, it.line);
            }
        } else if (a.ordType != null) {
            expandTypeAttrs(a, b, it.line);
        }
        for (DeclItem m : it.members) expandTypes(m, b, false);
    }
}
