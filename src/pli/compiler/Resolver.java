package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Semantic analysis: builds blocks and symbols, resolves every name, computes expression
 * types, and works out which enclosing-procedure variables each nested procedure needs.
 */
final class Resolver {
    /** "1 dimension", "2 dimensions": a count in a message */
    static String n(int count, String word) {
        return count + " " + word + (count == 1 ? "" : "s");
    }

    /** "1 subscript is given", "2 subscripts are given" */
    static String given(int count, String word) {
        return n(count, word) + (count == 1 ? " is" : " are") + " given";
    }

    /** "1 is given", "2 are given": after a count of the same things */
    static String given(int count) {
        return count + (count == 1 ? " is" : " are") + " given";
    }

    final Block global = new Block(null);
    final List<Proc> procs = new ArrayList<>();
    final List<OnUnit> onUnits = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();
    final List<Var> allVars = new ArrayList<>();
    Proc mainProc;
    /** the program starts tasks: PUT statements are made atomic */
    boolean usesTasks;
    /** compiler temporaries and BEGIN blocks of each method (pre-initialised when GO TO can enter it) */
    final java.util.Map<Ctx, List<Temp>> temps = new java.util.HashMap<>();
    final java.util.Map<Ctx, List<Block>> beginBlocks = new java.util.HashMap<>();

    private Temp temp(Type t, Ctx ctx) {
        Temp x = new Temp(t);
        temps.computeIfAbsent(ctx, k -> new ArrayList<>()).add(x);
        return x;
    }
    private int nextId = 1;
    private int nextLabel = 1;

    /** this compilation unit is part of a program of several (or is compiled with -c): MAIN is optional */
    boolean separate;
    /** the JSON compiler option, for the JSON built-ins */
    JsonArgs.Options json = new JsonArgs.Options();
    /** the XML compiler option (CASE), for XMLCHAR */
    JsonArgs.Options xml = new JsonArgs.Options();

    /** a procedure of another compilation unit (or a sibling) used through an ENTRY declaration */
    static final class Import {
        String name, cls, desc, sig, pretty;
        int line;
        /** the source file of line, when the preprocessor included it from another file */
        String file;
        boolean implicit, checked;
    }

    /** an external procedure defined by this compilation unit */
    static final class Export {
        String name, cls, method, desc, sig, pretty;
        int line;
        String file;
        Proc proc;
    }

    final List<Import> imports = new ArrayList<>();
    /** EXTERNAL variables declared here: name, attributes (as CodeGen.extSig gives them), line */
    final List<String[]> externVars = new ArrayList<>();
    final List<Export> exports = new ArrayList<>();
    private final Set<String> importKeys = new HashSet<>();
    /** the expression being resolved is in a context that takes an ENTRY value (no call) */
    private boolean entryCtx;
    /** the OPTIONS(JAVA) reference being resolved is the target of an assignment (a field pseudovariable) */
    private boolean javaAssign;
    /** a Java field may be the target here (an assignment statement, not GET or a DO variable) */
    private boolean javaTargetOk;

    private static final Object BUILTIN = new Object();

    /** Block in which each ON-unit appeared (needed to resolve its body). */
    private final java.util.Map<OnUnit, Block> unitBlocks = new java.util.HashMap<>();

    void run(Program prog) {
        warnings.addAll(prog.warnings);
        packageName = prog.packageName;
        int mains = 0;
        for (ProcStmt ps : prog.procs) if (ps.main) mains++;
        if (mains > 1) throw new CompileError(prog.procs.get(0).line, "more than one procedure has OPTIONS(MAIN)");
        if (mains == 0 && separate) {
            // an external procedure (or several) to be linked with a MAIN procedure elsewhere
        } else if (mains == 0) {
            if (prog.procs.size() == 1) {
                prog.procs.get(0).main = true;
                warnings.add("line " + prog.procs.get(0).line + ": no OPTIONS(MAIN); treating " + prog.procs.get(0).name
                        + " as the main procedure");
            } else {
                throw new CompileError(prog.procs.get(0).line, "no procedure has OPTIONS(MAIN)");
            }
        }
        for (ProcStmt ps : prog.procs) findFetches(ps);
        for (ProcStmt ps : prog.procs) buildProc(ps, global, null);
        declareLikes();
        for (Proc p : new ArrayList<>(procs)) if (p.entryImpl == null) bindParams(p);
        for (Proc p : new ArrayList<>(procs)) {
            if (p.entryImpl != null) continue; // an entry point: its code is its procedure's
            procCheckScopes(p);
            resolveStmts(p.node.body, p.block, p);
        }
        checkScopes.clear();
        for (int i = 0; i < onUnits.size(); i++) {
            OnUnit u = onUnits.get(i);
            if (u.node.body != null) resolveStmts(List.of(u.node.body), unitBlocks.get(u), u);
        }
        computeCaptures();
        for (Var v : allVars) if (v.external && !v.fileConst)
            externVars.add(new String[] {v.qual, CodeGen.extSig(v), String.valueOf(v.line)});
        for (Proc p : procs) {
            if (p.parentProc != null || p.isMain || p.entries != null) continue;
            Export e = new Export();
            e.name = p.name;
            e.cls = sanitize(p.name);
            e.method = p.method;
            e.desc = p.descriptor();
            e.sig = linkSig(p.params, p.ret);
            e.pretty = pretty(p.params, p.ret);
            e.line = p.node.line;
            e.proc = p;
            exports.add(e);
        }
    }

    // ================================================== linkage of external procedures

    static String linkSig(List<Var> ps, Type ret) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < ps.size(); i++) {
            Var v = ps.get(i);
            if (i > 0) sb.append(',');
            if (v.structLeaves != null) sb.append(structSig(v));
            else {
                if (v.isArray()) sb.append('A').append(v.dims.size()).append(':');
                sb.append(v.type.linkSig());
            }
            if (v.optional) sb.append('?');
        }
        return sb.append(')').append(ret.kind == Kind.VOID ? "" : ret.linkSig()).toString();
    }

    static String pretty(List<Var> ps, Type ret) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < ps.size(); i++) {
            Var v = ps.get(i);
            if (i > 0) sb.append(", ");
            if (v.structLeaves != null) {
                sb.append("1");
                for (Var l : v.structLeaves) sb.append(", 2 ").append(memberDims(l) > 0 ? "(" + "*,".repeat(memberDims(l) - 1) + "*) " : "").append(l.type);
            } else {
                if (v.isArray()) sb.append("(").append("*,".repeat(v.dims.size() - 1)).append("*) ");
                sb.append(v.type);
            }
            if (v.optional) sb.append(" OPTIONAL");
        }
        sb.append(')');
        if (ret.kind != Kind.VOID) sb.append(" RETURNS(").append(ret).append(')');
        return sb.toString();
    }

    /** the dimensions of a structure member of its own (not those of the structure) */
    static int memberDims(Var l) {
        int n = l.dims == null ? 0 : l.dims.size();
        int outer = l.root != null && l.root != l && l.root.dims != null ? l.root.dims.size() : 0;
        return n - outer;
    }

    /** link signature of a structure parameter: its elementary members */
    static String structSig(Var v) {
        StringBuilder sb = new StringBuilder("S{");
        for (int i = 0; i < v.structLeaves.size(); i++) {
            Var l = v.structLeaves.get(i);
            if (i > 0) sb.append(';');
            int d = memberDims(l);
            if (d > 0) sb.append('A').append(d).append(':');
            sb.append(l.type.linkSig());
        }
        return sb.append('}').toString();
    }

    /** the elementary members of a structure descriptor ENTRY(1, 2 FIXED, 2 CHAR(5)), as stand-in variables */
    private void descLeaves(DeclItem it, List<Var> out, int outerDims) {
        int d = outerDims + (it.dims == null ? 0 : it.dims.size());
        if (!it.members.isEmpty()) {
            for (DeclItem m : it.members) descLeaves(m, out, d);
            return;
        }
        Var l = new Var();
        l.name = l.qual = it.name;
        l.type = typeOf(it.attrs, null, it.line);
        l.root = l;
        if (d > 0) {
            l.dims = new ArrayList<>();
            for (int k = 0; k < d; k++) {
                Bound bd = new Bound();
                bd.star = true;
                l.dims.add(bd);
            }
        }
        out.add(l);
    }

    /** an argument passed for a structure parameter: its members must match the parameter's */
    private void checkStructArg(Ref a, Var param, String pname, int i, int line) {
        Var sv = a.var;
        List<Var> al = sv.leaves;
        List<Var> pl = param.structLeaves;
        String what = "structure argument " + (i + 1) + " of " + pname;
        if (al.size() != pl.size())
            throw new CompileError(line, what + " has " + n(al.size(), "elementary member") + ", but the parameter has " + pl.size());
        int outer = sv.dims == null ? 0 : sv.dims.size();
        for (int k = 0; k < al.size(); k++) {
            Var x = al.get(k), y = pl.get(k);
            int xd = (x.dims == null ? 0 : x.dims.size()) - outer;
            if (a.args == null && outer > 0)
                throw new CompileError(line, what + " is an array of structures: pass one element (" + sv.qual + "(i))");
            if (xd != memberDims(y) || !x.type.sameStorage(y.type) || x.type.kind != y.type.kind)
                throw new CompileError(line, what + ": member " + (k + 1) + " (" + x.qual + ") is " + x.type
                        + (xd > 0 ? " array" : "") + ", but the parameter's is " + y.type + (memberDims(y) > 0 ? " array" : ""));
        }
    }

    /** a use of an external entry: recorded for the linker, which checks it against the definition */
    private void noteImport(Proc p, List<Var> ps, int line) {
        String desc = p.descriptor(ps);
        String sig = linkSig(ps, p.ret);
        if (!importKeys.add(p.extClass + " " + desc + " " + sig)) return;
        Import im = new Import();
        im.name = p.name;
        im.cls = p.extClass;
        im.desc = desc;
        im.sig = sig;
        im.pretty = p.checked ? "ENTRY" + pretty(ps, p.ret) : "with arguments " + pretty(ps, p.ret);
        im.checked = p.checked;
        im.line = line;
        im.implicit = p.implicit;
        imports.add(im);
    }

    // ===================================================== declarations (pass 1)

    static String sanitize(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) sb.append(Character.isLetterOrDigit(c) || c == '_' ? c : '_');
        return sb.toString();
    }

    // ------------------------------------------------------------------ LIKE

    private final List<Object[]> pendingLike = new ArrayList<>();

    private static boolean containsLike(DeclItem it) {
        if (it.attrs.like != null) return true;
        for (DeclItem m : it.members) if (containsLike(m)) return true;
        return false;
    }

    private static DeclItem copyDecl(DeclItem src, int line) {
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
    private boolean expandLike(DeclItem it, Block b, boolean last) {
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

    private void declareLikes() {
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

    private void buildProc(ProcStmt ps, Block parentBlock, Proc parentProc) {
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
    private void bindParams(Proc p) {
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

    /** names in FETCH and RELEASE statements: those procedures are loaded at run time, not linked */
    final Set<String> fetchNames = new HashSet<>();

    private void findFetches(Stmt s) {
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

    private void resolveFetch(FetchStmt f, Block b, Ctx ctx) {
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
    private static void noNestedEntry(Stmt s, boolean top) {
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
    private void makeEntries(Proc p, ProcStmt ps, List<EntryStmt> ents, Block parentBlock) {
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

    private void addLabel(Ctx ctx, String name, Stmt s) {
        if (ctx.labels.containsKey(name)) throw new CompileError(s.line, "label " + name + " is defined twice");
        LabelInfo li = new LabelInfo(name, nextLabel++, ctx);
        ctx.labels.put(name, li);
        int k = name.indexOf('(');
        if (k > 0) ctx.labelArrays.computeIfAbsent(name.substring(0, k), x -> new java.util.TreeMap<>())
                .put(Long.parseLong(name.substring(k + 1, name.length() - 1)), li);
    }

    /** a label constant visible in ctx (in it or in a procedure containing it), or null */
    private static LabelInfo findLabel(Ctx ctx, String name) {
        for (Ctx c = ctx; c != null; c = c.lexParent) {
            LabelInfo li = c.labels.get(name);
            if (li != null) return li;
        }
        return null;
    }

    private static java.util.TreeMap<Long, LabelInfo> findLabelArray(Ctx ctx, String name) {
        for (Ctx c = ctx; c != null; c = c.lexParent) {
            java.util.TreeMap<Long, LabelInfo> m = c.labelArrays.get(name);
            if (m != null) return m;
        }
        return null;
    }

    /** a label used as a value can be the target of GO TO through a variable, from anywhere */
    private static void labelValueUsed(LabelInfo li) {
        li.valueUsed = true;
        li.nonLocalTarget = true;
        li.ctx.needsGotoHandler = true;
    }

    private void declare(List<Stmt> stmts, Block b, Ctx ctx) {
        for (Stmt s : stmts) declareStmt(s, b, ctx);
    }

    /** the statements of a block: first its DEFINE and DEFAULT statements, which apply to the whole block */
    private void declareBlock(List<Stmt> stmts, Block b, Ctx ctx) {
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

    private static void prescan(Stmt s, List<Stmt> out) {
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

    private Object typeLookup(String name, Block b) {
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

    private void define(DefineStmt d, Block b, Ctx ctx) {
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
    private void expandTypeAttrs(Attrs a, Block b, int line) {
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
    private void expandTypes(DeclItem it, Block b, boolean topLevel) {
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

    // ------------------------------------------------------------------ DEFAULT

    private static boolean inRange(DefaultRule r, String name) {
        for (DefaultRange g : r.ranges) {
            if (g.all) return true;
            if (g.prefix != null && name.startsWith(g.prefix)) return true;
            if (g.from != null) {
                char c = name.charAt(0);
                if (c >= g.from.charAt(0) && c <= g.to.charAt(0)) return true;
            }
        }
        return false;
    }

    private static boolean typeless(Attrs a) {
        return !a.any() && !a.entry && !a.isLabel && a.generic == null && a.handleType == null;
    }

    /** complete a with the attributes of a DEFAULT rule r: only those a lacks and that fit with those it has */
    private static void fill(Attrs a, Attrs r) {
        if (typeless(a)) {
            a.scale = r.scale;
            a.base = r.base;
            a.prec = r.prec;
            a.frac = r.frac;
            a.isChar = r.isChar;
            a.isBit = r.isBit;
            a.strLen = r.strLen;
            a.noLen = r.noLen;
            a.starLen = r.starLen;
            a.varying |= r.varying;
            a.strFlags |= r.strFlags;
            a.complex = r.complex;
            a.isPtr = r.isPtr;
            a.isEvent = r.isEvent;
            a.isTask = r.isTask;
            a.isArea = r.isArea;
            a.areaSize = r.areaSize;
            a.pic = r.pic;
            a.ordType = r.ordType;
            a.ordinal = r.ordinal;
            a.handleType = r.handleType;
            if (r.isFile) a.isFile = true;
        } else if (!a.isChar && !a.isBit && a.pic == null && !a.isPtr && (a.scale != null || a.base != null)) {
            if (a.scale == null && a.frac != null) a.scale = "FIXED"; // DEC(7,2): a scale factor means FIXED, before defaults
            boolean arith = r.scale != null || r.base != null;
            if (arith && a.scale == null && (a.base == null || r.base == null || r.base.equals(a.base))) a.scale = r.scale;
            if (arith && a.base == null && (r.scale == null || r.scale.equals(a.scale))) a.base = r.base;
            if (a.prec == null && r.prec != null && java.util.Objects.equals(a.scale, r.scale != null ? r.scale : a.scale)
                    && java.util.Objects.equals(a.base, r.base != null ? r.base : a.base)) {
                a.prec = r.prec;
                a.frac = r.frac;
            }
            a.complex |= r.complex;
        }
        if (!a.isStatic && !a.controlled && !a.based) {
            a.isStatic = r.isStatic;
            a.controlled = r.controlled;
        }
        if (a.init == null) a.init = r.init;
        if (a.align == 0) a.align = r.align;
    }

    /** VALUE(...) of a DEFAULT rule: precisions and lengths for attributes given without them */
    private static void fillValue(Attrs a, Attrs v) {
        if ((a.isChar && v.isChar || a.isBit && v.isBit) && a.noLen && !a.starLen && v.strLen != null && !v.noLen) {
            if (a.isChar != v.isChar || (a.strFlags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR)) != (v.strFlags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR))) return;
            a.strLen = v.strLen;
            a.noLen = false;
            return;
        }
        if (a.prec != null || a.isChar || a.isBit || a.pic != null || v.prec == null) return;
        if (a.scale == null && a.base == null) return;
        String sa = a.scale != null ? a.scale : "FLOAT", ba = a.base != null ? a.base : "DECIMAL";
        String sv = v.scale != null ? v.scale : sa, bv = v.base != null ? v.base : ba;
        if (sa.equals(sv) && ba.equals(bv)) {
            a.prec = v.prec;
            a.frac = v.frac;
        }
    }

    /** a's attributes with the DEFAULT rules in force in block b for name applied (a itself if none applies) */
    private Attrs withDefaults(Attrs a, String name, Block b) {
        Attrs out = a;
        for (Block x = b; x != null; x = x.parent) {
            for (DefaultRule r : x.defaults) {
                if (r.descriptors || !inRange(r, name)) continue;
                if (out == a) out = a.copy();
                if (r.attrs.ordType != null && r.attrs.ordinal == null) expandTypeAttrs(r.attrs, x, r.line);
                if (r.attrs.typeName != null) expandTypeAttrs(r.attrs, x, r.line);
                fill(out, r.attrs);
                for (Attrs v : r.values) fillValue(out, v);
            }
        }
        return out;
    }

    /** DEFAULT DESCRIPTORS rules: complete the attributes of a parameter descriptor */
    private Attrs descriptorDefaults(Attrs a, Block b) {
        Attrs out = a;
        for (Block x = b; x != null; x = x.parent) {
            for (DefaultRule r : x.defaults) {
                if (!r.descriptors) continue;
                if (out == a) out = a.copy();
                fill(out, r.attrs);
                for (Attrs v : r.values) fillValue(out, v);
            }
        }
        return out;
    }

    private void declareStmt(Stmt s, Block b, Ctx ctx) {
        if (s == null) return;
        if (!(s instanceof ProcStmt)) for (String l : s.labels) addLabel(ctx, l, s);
        if (s instanceof DeclStmt) {
            for (DeclItem it : ((DeclStmt) s).items) {
                expandTypes(it, b, true);
                // LIKE is expanded once every declaration is known, since its structure may be declared later
                if (containsLike(it)) pendingLike.add(new Object[] {it, b, ctx});
                else declareItem(it, b, ctx, null, null, null);
            }
        } else if (s instanceof ProcStmt) {
            if (!(ctx instanceof Proc)) throw new CompileError(s.line, "a procedure cannot be defined inside an ON-unit");
            buildProc((ProcStmt) s, b, (Proc) ctx);
        } else if (s instanceof BeginStmt) {
            BeginStmt bs = (BeginStmt) s;
            bs.block = new Block(b);
            beginBlocks.computeIfAbsent(ctx, k -> new ArrayList<>()).add(bs.block);
            declareBlock(bs.body, bs.block, ctx);
        } else if (s instanceof DoStmt) {
            declare(((DoStmt) s).body, b, ctx);
        } else if (s instanceof IfStmt) {
            declareStmt(((IfStmt) s).then, b, ctx);
            declareStmt(((IfStmt) s).otherwise, b, ctx);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) declareStmt(w.body, b, ctx);
            declareStmt(((SelectStmt) s).otherwise, b, ctx);
        } else if (s instanceof OnStmt) {
            OnStmt o = (OnStmt) s;
            if (o.system) return;
            OnUnit u = new OnUnit();
            u.id = onUnits.size() + 1;
            u.node = o;
            u.lexParent = ctx;
            u.method = "$on" + u.id;
            o.unit = u;
            onUnits.add(u);
            unitBlocks.put(u, b);
            declareStmt(o.body, b, u);
        }
    }

    private static void jsonAttrs(Var v, DeclItem it) {
        v.rawName = it.rawName != null ? it.rawName : it.name;
        v.jsonName = it.attrs.jsonName;
        v.jsonOmit = it.attrs.jsonOmit;
        v.xmlName = it.attrs.xmlName;
        v.optional = it.attrs.optional;
        v.valueList = it.attrs.valueList;
        v.dimacross = it.attrs.dimacross;
        v.list = it.attrs.list;
        v.locatesName = it.attrs.locatesName;
        v.offsetArea = it.attrs.offsetArea;
        if (v.dimacross && it.members.isEmpty() && it.attrs.like == null)
            throw new CompileError(it.line, "DIMACROSS is for a structure, and " + it.name + " is not one");
        if (v.dimacross && it.dims == null)
            throw new CompileError(it.line, it.name + " is DIMACROSS but has no dimension: give " + it.name + "(n) DIMACROSS or DIMACROSS(n)");
        if (v.locatesName != null && !it.attrs.isOffset)
            throw new CompileError(it.line, "LOCATES is for an OFFSET, and " + it.name + " is not one");
        v.rangeLo = it.attrs.rangeLo;
        v.rangeHi = it.attrs.rangeHi;
        if (v.jsonOmit && !it.members.isEmpty())
            throw new CompileError(it.line, "JSONOMIT cannot be given for a structure (" + it.name + "), only for its members");
    }

    /** root: the level-1 structure this item is a member of (null for a level-1 item) */
    /** outer: the dimensions a member inherits from the arrays of structures that contain it */
    private void declareItem(DeclItem it, Block b, Ctx ctx, String prefix, Var root, List<Bound> outer) {
        if (it.attrs.optional && root != null)
            throw new CompileError(it.line, "OPTIONAL is for parameters, not for a member of a structure (" + it.name + ")");
        List<Bound> dims = it.dims;
        if (outer != null) {
            dims = new ArrayList<>(outer);
            if (it.dims != null) dims.addAll(it.dims);
        }
        Attrs a = it.attrs;
        if (a.builtin) {
            b.builtins.add(it.name);
            return;
        }
        if (a.condition) {
            // DECLARE U0 CONDITION; names a condition for ON / SIGNAL CONDITION(U0): no storage
            if (root != null || it.dims != null || !it.members.isEmpty())
                throw new CompileError(it.line, "CONDITION " + it.name + " must be a level-1 name without dimensions");
            return;
        }
        if (a.generic != null) {
            if (root != null || it.dims != null || !it.members.isEmpty())
                throw new CompileError(it.line, "GENERIC " + it.name + " must be a level-1 name without dimensions");
            if (b.generics.containsKey(it.name)) throw new CompileError(it.line, it.name + " is declared twice in the same block");
            b.generics.put(it.name, a.generic);
            return;
        }
        if (it.members.isEmpty()) a = withDefaults(a, it.name, b);
        if (a.union && it.members.isEmpty()) throw new CompileError(it.line, "UNION " + it.name + " needs members (alternatives)");
        String qual = prefix == null ? it.name : prefix + "." + it.name;
        boolean isParam = root == null && ctx instanceof Proc && b == ((Proc) ctx).block
                && ((Proc) ctx).node != null && paramNames(((Proc) ctx)).contains(it.name);
        if (!a.isFile && (!a.fileAttrs.isEmpty() || a.env != null)) a.isFile = true; // PRINT, RECORD ... imply FILE
        if (a.entry && !a.variable && !isParam && dims != null) a.variable = true; // an array of entries holds ENTRY values
        if (a.isFile && !a.variable && !isParam && dims != null) a.variable = true; // and an array of files, FILE values
        if (a.entry && root != null) a.variable = true; // an ENTRY member of a structure holds an ENTRY value
        if (a.entry && a.init != null && !isParam) a.variable = true; // and so does an ENTRY with INITIAL
        if (a.entry && !a.variable && !isParam) {
            declareEntry(it, b);
            return;
        }
        if (a.isFile && root != null) throw new CompileError(it.line, "a structure member cannot be a FILE");
        if (a.external && a.based) throw new CompileError(it.line, qual + " cannot be both EXTERNAL and BASED");
        if (a.external && root != null) throw new CompileError(it.line, "EXTERNAL goes on the level-1 name of a structure");
        List<Var> same = b.byName.get(it.name);
        if (same != null) for (Var v : same)
            if (v.qual.equals(qual)) throw new CompileError(it.line, qual + " is declared twice in the same block");
        boolean top = root == null;
        if (!top && (a.controlled || a.based))
            throw new CompileError(it.line, "CONTROLLED and BASED go on the level-1 name of a structure, not on member " + qual);
        if (a.controlled && a.based) throw new CompileError(it.line, qual + " cannot be both CONTROLLED and BASED");
        if ((a.controlled || a.based) && a.isStatic)
            throw new CompileError(it.line, qual + " cannot be STATIC and " + (a.controlled ? "CONTROLLED" : "BASED"));
        if (a.defined != null) {
            if (!top) throw new CompileError(it.line, "DEFINED goes on a level-1 name, not on member " + qual);
            if (a.based || a.controlled || a.isStatic || a.external || isParam || a.init != null)
                throw new CompileError(it.line, qual + " is DEFINED: it has no storage of its own, so it cannot be"
                        + " BASED, CONTROLLED, STATIC, EXTERNAL, a parameter, or have INITIAL");
            if (a.position != null && !it.members.isEmpty())
                throw new CompileError(it.line, "POSITION applies to a CHARACTER or BIT string DEFINED on another");
        } else if (a.position != null) {
            throw new CompileError(it.line, "POSITION can be given only with DEFINED");
        }
        if (!it.members.isEmpty()) {
            if (a.any() || a.init != null) throw new CompileError(it.line, "structure " + qual + " cannot have data attributes");
            Var sv = new Var();
            sv.structure = true;
            sv.name = it.name;
            sv.qual = qual;
            jsonAttrs(sv, it);
            sv.owner = ctx;
            sv.line = it.line;
            sv.type = Type.VOID;
            sv.declBlock = b;
            sv.leaves = new ArrayList<>();
            sv.dims = dims;
            sv.decl = it;
            if (top) {
                sv.root = sv;
                sv.definedBase = a.defined;
                sv.external = a.external;
                sv.isStatic = a.isStatic || (a.external && !a.controlled);
                sv.controlled = a.controlled;
                sv.based = a.based;
                sv.basedPtr = a.basedPtr;
                if (isParam) {
                    // a structure parameter: its members are located by a hidden POINTER parameter
                    if (a.based || a.controlled || a.isStatic || a.external || a.defined != null)
                        throw new CompileError(it.line, "parameter " + qual + " cannot be BASED, CONTROLLED, STATIC, EXTERNAL or DEFINED");
                    Var pv = new Var();
                    pv.name = pv.qual = "PLI$SP_" + it.name;
                    pv.type = Type.PTR;
                    pv.owner = ctx;
                    pv.id = nextId++;
                    pv.line = it.line;
                    pv.root = pv;
                    pv.leaves = new ArrayList<>(List.of(pv));
                    pv.declBlock = b;
                    pv.javaName = sanitize(pv.qual) + "$" + pv.id;
                    b.add(pv);
                    allVars.add(pv);
                    sv.structPtr = pv;
                    pv.structOf = sv;
                    pv.optional = a.optional;
                    sv.based = true;
                    Ref pr = new Ref(new ArrayList<>(List.of(pv.qual)), null);
                    pr.line = it.line;
                    sv.basedPtr = pr;
                }
            } else {
                sv.root = root;
                sv.isStatic = root.isStatic || a.isStatic;
                sv.controlled = root.controlled;
                sv.based = root.based;
            }
            b.byName.computeIfAbsent(sv.name, k -> new ArrayList<>()).add(sv);
            Var r = top ? sv : root;
            if (a.union) {
                declareUnion(it, sv, b, ctx, qual, r, dims, top);
                return;
            }
            sv.alignInh = top ? 0 : inhAlign;
            int savedAlign = inhAlign;
            inhAlign = a.align != 0 ? a.align : sv.alignInh;
            try {
                int first = r.leaves.size();
                for (DeclItem m : it.members) {
                    int before = r.leaves.size();
                    declareItem(m, b, ctx, qual, r, dims);
                    if (!top) sv.leaves.addAll(r.leaves.subList(before, r.leaves.size()));
                }
                if (it.dims != null && it.dims.stream().anyMatch(x -> x.refer != null)) {
                    // an array of structures with (e REFER(n)) bounds: each member's allocation stores them into n
                    if (top || !root.based)
                        throw new CompileError(it.line, "REFER can be used only in a member of a BASED structure (" + qual + ")");
                    int outerDims = dims.size() - it.dims.size();
                    for (Var l : r.leaves.subList(first, r.leaves.size())) {
                        if (l.boundRefers == null) l.boundRefers = new ArrayList<>();
                        while (l.boundRefers.size() < l.dims.size()) l.boundRefers.add(null);
                        for (int k = 0; k < it.dims.size(); k++) {
                            Bound bd = it.dims.get(k);
                            if (bd.refer != null) l.boundRefers.set(outerDims + k, referMember(l, bd.refer, it.line));
                        }
                    }
                }
            } finally {
                inhAlign = savedAlign;
            }
            if (top && sv.structPtr != null) sv.structPtr.structLeaves = sv.leaves;
            return;
        }
        Var v = new Var();
        v.name = it.name;
        v.qual = qual;
        jsonAttrs(v, it);
        v.type = typeOf(a, it.name, it.line);
        v.dims = dims;
        v.init = a.init;
        if (a.handleType != null && v.type.handleOf() == null)
            throw new CompileError(it.line, "HANDLE " + a.handleType + " gives the whole type of " + qual);
        v.owner = ctx;
        v.id = nextId++;
        v.line = it.line;
        v.declBlock = b;
        if (top) {
            v.root = v;
            v.leaves = new ArrayList<>();
            v.isStatic = a.isStatic;
            v.controlled = a.controlled;
            v.based = a.based;
            v.basedPtr = a.basedPtr;
            v.external = a.external && !a.isFile && !a.entry;
            if (v.external && !v.controlled) v.isStatic = true;
        } else {
            v.root = root;
            v.isStatic = a.isStatic || root.isStatic;
            v.controlled = root.controlled;
            v.based = root.based;
            v.external = root.external;
        }
        if (a.isFile && !a.variable && !isParam) {
            // a file constant (a FILE parameter is made a variable by buildProc)
            v.fileConst = true;
            v.isStatic = true;
            v.external = !a.internal;
            v.fileAttrs = a.fileAttrs;
            v.env = a.env;
            if (v.init != null) throw new CompileError(it.line, "file " + qual + " cannot have INITIAL");
            if (a.controlled || a.based) throw new CompileError(it.line, "a file constant cannot be CONTROLLED or BASED");
        }
        if (a.entry) v.sig = entrySig(a, it.name, it.line);
        if (top && a.defined != null) {
            v.definedBase = a.defined;
            v.position = a.position;
            if (a.isFile || a.entry || !v.type.isData())
                throw new CompileError(it.line, "only problem data (numbers and strings) can be DEFINED");
        }
        if (a.strLenRefer != null || (it.dims != null && it.dims.stream().anyMatch(x -> x.refer != null)))
            declareRefer(v, a, it, qual);
        else if (a.strLenExpr != null) {
            if (v.root != v || v.param || v.isStatic || v.isDefined() || v.external)
                throw new CompileError(it.line, qual + ": a string length given by an expression is allowed only for an AUTOMATIC,"
                        + " CONTROLLED or BASED scalar or array (or 'expression REFER(name)' in a BASED structure)");
            v.autoLen = a.strLenExpr;
        }
        v.recIndex = v.root.leaves.size();
        v.root.leaves.add(v);
        Kind k = v.type.kind;
        if (v.init != null && (k == Kind.EVENT || k == Kind.TASK || k == Kind.AREA || k == Kind.FILE))
            throw new CompileError(it.line, v.type + " variable " + qual + " cannot have INITIAL");
        v.isField = !v.based && !v.isDefined() && (v.isStatic || v.controlled || (ctx instanceof Proc && ((Proc) ctx).isMain));
        v.javaName = sanitize(qual) + "$" + v.id;
        b.add(v);
        if (!v.isDefined()) allVars.add(v);
    }

    // -------------------------------------------------------------------- UNION

    private int nextUnion = 1;

    /** bits and alignment (in bits) of an item of a UNION's layout */
    private long[] layout(DeclItem it, Block b, int inherited, java.util.IdentityHashMap<DeclItem, Long> offsets, long at) {
        Attrs a = it.attrs;
        int align = a.align != 0 ? a.align : inherited;
        long count = 1;
        if (it.dims != null) {
            for (Bound bd : it.dims) {
                Long lo = bd.lo == null ? Long.valueOf(1) : constValue(bd.lo), hi = bd.hi == null ? null : constValue(bd.hi);
                if (bd.star || lo == null || hi == null)
                    throw new CompileError(it.line, "an array in a UNION needs constant bounds (" + it.name + ")");
                count *= Math.max(hi - lo + 1, 0);
            }
        }
        long size, al;
        if (it.members.isEmpty()) {
            Attrs ea = withDefaults(a, it.name, b);
            Type t = typeOf(ea, it.name, it.line);
            if (t.kind == Kind.CHAR && t.len < 0 || t.kind == Kind.BIT && t.len < 0)
                throw new CompileError(it.line, "a string in a UNION needs a constant length (" + it.name + ")");
            int bits = Builtins.unspecBits(t);
            if (bits < 0 || ea.init != null && false)
                throw new CompileError(it.line, it.name + " is " + Type.an(t) + ", which cannot be a member of a UNION");
            size = bits;
            boolean unal = align == 2 || (align == 0 && (t.isString() || t.numericPic()));
            if (t.kind == Kind.BIT || t.kind == Kind.BOOL) al = unal ? 1 : 8;
            else if (unal) al = 8;
            else if (t.kind == Kind.CHAR && t.varying) al = 16;
            else if (t.kind == Kind.BIN && !t.decimalBase || t.kind == Kind.FLT || t.kind == Kind.PTR || t.kind == Kind.CPLX)
                al = Math.min(size, 64);
            else al = 8;
            if (a.init != null) throw new CompileError(it.line, "a member of a UNION cannot have INITIAL (" + it.name + ")");
            offsets.put(it, at);
        } else {
            boolean union = a.union;
            long off = 0, max = 0;
            al = 1;
            offsets.put(it, at);
            for (DeclItem m : it.members) {
                long[] probe = layout(m, b, align, new java.util.IdentityHashMap<>(), 0);
                long mal = probe[1];
                long start = union ? 0 : roundUp(off, mal);
                long[] got = layout(m, b, align, offsets, at + start);
                al = Math.max(al, mal);
                if (union) max = Math.max(max, got[0]);
                else off = start + got[0];
            }
            size = roundUp(union ? max : off, al);
        }
        long elem = roundUp(size, al);
        return new long[] {it.dims == null ? size : elem * count, al, elem};
    }

    private static long roundUp(long v, long a) { return a <= 1 ? v : (v + a - 1) / a * a; }

    /**
     * UNION u: its storage is a hidden BIT string (one element of it for each element of u);
     * each member is an overlay: its value is the bits at its offset, converted (see UNSPEC).
     */
    private void declareUnion(DeclItem it, Var sv, Block b, Ctx ctx, String qual, Var root, List<Bound> dims, boolean top) {
        java.util.IdentityHashMap<DeclItem, Long> offsets = new java.util.IdentityHashMap<>();
        long[] lay = layout(it, b, it.attrs.align, offsets, 0);
        long bits = it.dims == null ? lay[0] : lay[2];
        if (bits > 32767 * 8) throw new CompileError(it.line, "UNION " + qual + " is too large");
        DeclItem h = new DeclItem();
        h.level = it.level + 1;
        h.name = "PLI$U" + (nextUnion++);
        h.line = it.line;
        h.attrs = new Attrs();
        h.attrs.isBit = true;
        h.attrs.strLen = (int) bits;
        h.attrs.line = it.line;
        int before = root.leaves.size();
        declareItem(h, b, ctx, qual, root, dims);
        Var hid = root.leaves.get(root.leaves.size() - 1);
        if (!top) sv.leaves.addAll(root.leaves.subList(before, root.leaves.size()));
        else sv.leaves = root.leaves;
        int hdims = dims == null ? 0 : dims.size();
        for (DeclItem m : it.members) declareOverlay(m, b, ctx, qual, root, dims, hid, hdims, offsets, null);
    }

    private void declareOverlay(DeclItem it, Block b, Ctx ctx, String prefix, Var root, List<Bound> outer, Var hid, int hdims,
            java.util.IdentityHashMap<DeclItem, Long> offsets, Var parent) {
        List<Bound> dims = outer;
        if (it.dims != null) {
            dims = outer == null ? new ArrayList<>() : new ArrayList<>(outer);
            dims.addAll(it.dims);
        }
        String qual = prefix + "." + it.name;
        Attrs a = it.attrs;
        if (a.based || a.controlled || a.isStatic || a.external || a.defined != null || a.like != null)
            throw new CompileError(it.line, "a member of a UNION (" + qual + ") cannot have storage attributes, DEFINED or LIKE");
        List<Var> same = b.byName.get(it.name);
        if (same != null) for (Var v : same)
            if (v.qual.equals(qual)) throw new CompileError(it.line, qual + " is declared twice in the same block");
        Var v = new Var();
        v.name = it.name;
        v.qual = qual;
        jsonAttrs(v, it);
        v.owner = ctx;
        v.line = it.line;
        v.declBlock = b;
        v.dims = dims;
        v.root = root;
        v.based = root.based;
        v.unionBits = hid;
        v.unionOff = offsets.get(it);
        v.id = nextId++;
        if (!it.members.isEmpty()) {
            v.structure = true;
            v.type = Type.VOID;
            v.leaves = new ArrayList<>();
            v.decl = it;
            b.byName.computeIfAbsent(v.name, k -> new ArrayList<>()).add(v);
            for (DeclItem m : it.members) declareOverlay(m, b, ctx, qual, root, dims, hid, hdims, offsets, v);
        } else {
            a = withDefaults(a, it.name, b);
            v.type = typeOf(a, it.name, it.line);
            v.unionSize = Builtins.unspecBits(v.type);
            if (it.dims != null) {
                long[] lay = layout(it, b, a.align, new java.util.IdentityHashMap<>(), 0);
                v.unionSize = (int) lay[2];
            }
            v.javaName = sanitize(qual) + "$" + v.id;
            b.add(v);
        }
        for (Var x = parent; x != null; x = null) x.leaves.add(v);
        if (parent != null && v.structure) parent.leaves.addAll(v.leaves);
        if (parent != null && v.structure) parent.leaves.remove(v);
    }

    /** a reference to member v of a UNION: the bits of the union that hold it, as a value of v's type */
    private void rewriteUnion(Ref r, Var v, Block b, Ctx ctx) {
        Var hid = v.unionBits;
        int hd = hid.dims == null ? 0 : hid.dims.size();
        int vd = v.dims == null ? 0 : v.dims.size();
        int line = r.line;
        int given = r.args == null ? 0 : r.args.size();
        if (given != vd) {
            if (vd > 0 && given == 0)
                throw new CompileError(line, v.qual + " is an array in a UNION: use it element by element (" + v.qual + "(i))");
            throw new CompileError(line, v.qual + " has " + n(vd, "dimension") + ", but " + given(given, "subscript"));
        }
        List<Expr> hsubs = new ArrayList<>();
        for (int k = 0; k < hd; k++) hsubs.add(copyExpr(r.args.get(k)));
        Ref h = new Ref(new ArrayList<>(java.util.Arrays.asList(hid.qual.split("\\."))), hsubs.isEmpty() ? null : hsubs);
        h.line = line;
        if (r.qualifier != null && !r.defaultQual) h.qualifier = copyExpr(r.qualifier);
        Expr start = num(v.unionOff + 1, line);
        int bits = Builtins.unspecBits(v.type);
        if (vd > hd) {
            // the element of v's own dimensions, in row-major order
            Expr off = null;
            for (int k = hd; k < vd; k++) {
                Bound bd = v.dims.get(k);
                Expr lo = bd.lo != null ? copyExpr(bd.lo) : num(1, line);
                Expr idx = bin("-", copyExpr(r.args.get(k)), lo);
                if (off != null) {
                    Expr ext = bin("+", bin("-", copyExpr(bd.hi), bd.lo != null ? copyExpr(bd.lo) : num(1, line)), num(1, line));
                    off = bin("+", bin("*", off, ext), idx);
                } else {
                    off = idx;
                }
            }
            long elem = v.unionSize;
            start = bin("+", start, bin("*", off, num(elem, line)));
        }
        Ref sub = new Ref(new ArrayList<>(List.of("SUBSTR")), new ArrayList<>(List.of(h, start, num(bits, line))));
        sub.line = line;
        resolveRef(sub, b, ctx, false, false);
        r.names.clear();
        r.names.add("PLI$UNION");
        r.args = new ArrayList<>(List.of(sub));
        r.qualifier = null;
        r.defaultQual = false;
        r.kind = RefKind.BUILTIN;
        r.builtin = "PLI$UNION";
        r.type = v.type;
        r.var = null;
    }

    private static boolean isGeneric(String name, Block b) {
        for (Block x = b; x != null; x = x.parent) if (x.generics.containsKey(name)) return true;
        return false;
    }

    /** does an argument of type t (an array if arr) match GENERIC descriptor d? */
    private boolean genericMatch(ParamDesc d, Type t, boolean arr, int dimsGiven, Block b) {
        if (d.any) return true;
        boolean darr = d.dims != null;
        if (darr != arr) return false;
        if (darr && d.dims.size() != dimsGiven) return false;
        Attrs a = d.attrs.copy();
        if (a.typeName != null || a.ordType != null) expandTypeAttrs(a, b, d.line);
        if (a.ordinal != null) return t.ord() == a.ordinal;
        if (t.ord() != null) return false;
        if (a.handleType != null) return a.handleType.equals(t.handleOf());
        if (a.isPtr) return t.kind == Kind.PTR;
        if (a.isFile) return t.kind == Kind.FILE;
        if (a.entry) return t.kind == Kind.ENTRY;
        if (a.isEvent) return t.kind == Kind.EVENT;
        if (a.isTask) return t.kind == Kind.TASK;
        if (a.isArea) return t.kind == Kind.AREA;
        if (a.isChar) return t.kind == Kind.CHAR && (t.flags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR)) == (a.strFlags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR))
                && (!a.varying || t.varying);
        if (a.isBit) return t.kind == Kind.BIT || t.kind == Kind.BOOL;
        if (a.pic != null) return t.pic != null;
        if (a.complex) return t.kind == Kind.CPLX;
        if (a.scale == null && a.base == null && a.prec == null) return false;
        if (!t.isNumeric() || t.kind == Kind.CPLX) return false;
        boolean flt = t.kind == Kind.FLT;
        boolean dec = t.kind == Kind.DEC || t.decimalBase || t.pic != null;
        if (a.scale != null && a.scale.equals("FLOAT") != flt) return false;
        if (a.scale == null && !flt && a.base != null) { /* FIXED is the default only with a base: BIN means FIXED BIN */ }
        if (a.scale == null && flt) return false;
        if (a.base != null && a.base.equals("DECIMAL") != dec) return false;
        if (a.base == null && !dec && a.scale != null && !flt) return false; // FIXED alone means FIXED DECIMAL
        if (a.prec != null && a.prec != t.prec) return false;
        return true;
    }

    /** the alternative of a GENERIC chosen by the arguments of reference r */
    private String chooseGeneric(String name, List<GenericAlt> alts, Ref r, Block b, Ctx ctx) {
        List<Type> types = new ArrayList<>();
        List<Boolean> arrs = new ArrayList<>();
        List<Integer> dims = new ArrayList<>();
        if (r.args != null) {
            for (Expr a : r.args) {
                Expr c = copyExpr(a);
                Type t = resolveExpr(c, b, ctx, true);
                boolean arr = c instanceof Ref && ((Ref) c).kind == RefKind.ARRAY;
                types.add(t);
                arrs.add(arr);
                dims.add(arr ? ((Ref) c).var.dims.size() : 0);
            }
        }
        String otherwise = null;
        for (GenericAlt g : alts) {
            if (g.otherwise) {
                otherwise = g.entry;
                continue;
            }
            if (g.descs.size() != types.size()) continue;
            boolean ok = true;
            for (int i = 0; i < types.size() && ok; i++) ok = genericMatch(g.descs.get(i), types.get(i), arrs.get(i), dims.get(i), b);
            if (ok) return g.entry;
        }
        if (otherwise != null) return otherwise;
        StringBuilder sb = new StringBuilder();
        for (Type t : types) sb.append(sb.length() == 0 ? "" : ", ").append(t);
        throw new CompileError(r.line, "no alternative of GENERIC " + name + " matches the arguments (" + sb + ")");
    }

    private final java.util.Map<Proc, Set<String>> paramNameSets = new java.util.HashMap<>();

    /** the parameters of a procedure and of its ENTRY statements */
    private Set<String> paramNames(Proc p) {
        Set<String> n = paramNameSets.get(p);
        if (n != null) return n;
        return new HashSet<>(p.node.params);
    }

    /** a self-defining member: CHAR(e REFER(n)) or (e REFER(n)) bounds */
    private void declareRefer(Var v, Attrs a, DeclItem it, String qual) {
        if (v.root == v || !v.root.based)
            throw new CompileError(it.line, "REFER can be used only in a member of a BASED structure (" + qual + ")");
        if (a.strLenRefer != null) {
            if (a.varying) throw new CompileError(it.line, "a VARYING string cannot have a REFER length");
            v.lenExpr = a.strLenExpr;
            v.lenRefer = referMember(v, a.strLenRefer, it.line);
        }
        if (it.dims != null) {
            v.boundRefers = new ArrayList<>();
            int outer = v.dims.size() - it.dims.size();
            for (int k = 0; k < outer; k++) v.boundRefers.add(null);
            for (Bound bd : it.dims) v.boundRefers.add(bd.refer == null ? null : referMember(v, bd.refer, it.line));
        }
    }

    /** the member named in REFER(name): an earlier scalar FIXED member of the same structure */
    private Var referMember(Var v, Ref name, int line) {
        Var found = null;
        for (Var m : v.root.leaves)
            if (m.qual.equals(name.fullName()) || qualMatches(m.qual, name.names)) found = m;
        if (found == null)
            throw new CompileError(line, "REFER(" + name.fullName() + "): it must name an earlier member of structure " + v.root.qual);
        if (found.isArray() || found.type.kind != Kind.BIN)
            throw new CompileError(line, "REFER(" + name.fullName() + "): " + found.qual + " must be a scalar FIXED BINARY (or FIXED"
                    + " DECIMAL without a fraction) member");
        return found;
    }

    private Var implicitVar(String name, Block b, Ctx owner, int line) {
        Var v = new Var();
        v.name = name;
        v.qual = name;
        Attrs d = withDefaults(new Attrs(), name, b);
        v.type = typeless(d) ? defaultType(name) : typeOf(d, name, line);
        v.owner = owner;
        v.id = nextId++;
        v.line = line;
        v.implicit = true;
        v.root = v;
        v.leaves = new ArrayList<>(List.of(v));
        v.declBlock = b;
        v.isField = owner instanceof Proc && ((Proc) owner).isMain;
        v.javaName = sanitize(name) + "$" + v.id;
        b.add(v);
        allVars.add(v);
        return v;
    }

    /** The parameters and RETURNS of an ENTRY declaration. */
    private Proc entrySig(Attrs a, String name, int line) {
        Proc e = new Proc();
        e.name = name;
        e.declLine = line;
        e.checked = a.entryParams != null;
        e.byValue = a.byValueOpt;
        if (a.entryParams != null) {
            int i = 0;
            for (ParamDesc d : a.entryParams) {
                Var pv = new Var();
                pv.name = pv.qual = name + "#" + (++i);
                if (d.any) {
                    // no descriptor: each call passes the argument as it is (its type is the argument's)
                    pv.noDesc = true;
                    pv.type = Type.PTR;
                    pv.param = true;
                    pv.line = d.line;
                    pv.root = pv;
                    pv.leaves = new ArrayList<>(List.of(pv));
                    e.params.add(pv);
                    continue;
                }
                if (d.struct != null) {
                    pv.type = Type.PTR;
                    pv.structLeaves = new ArrayList<>();
                    descLeaves(d.struct, pv.structLeaves, 0);
                    pv.optional = d.struct.attrs.optional;
                    pv.param = true;
                    pv.line = d.line;
                    pv.root = pv;
                    pv.leaves = new ArrayList<>(List.of(pv));
                    e.params.add(pv);
                    continue;
                }
                Attrs da = d.attrs;
                if (!da.isFile && !da.fileAttrs.isEmpty()) da.isFile = true;
                pv.type = typeOf(da, null, d.line);
                pv.optional = da.optional;
                pv.list = da.list;
                if (da.entry) pv.sig = entrySig(da, name + " parameter " + i, d.line);
                pv.dims = d.dims;
                if (d.dims != null) for (Bound bd : d.dims) if (!bd.star)
                    throw new CompileError(d.line, "give array parameter descriptors with (*) bounds, e.g. ENTRY((*) FIXED BIN)");
                pv.param = true;
                pv.line = d.line;
                pv.root = pv;
                pv.leaves = new ArrayList<>(List.of(pv));
                e.params.add(pv);
            }
        }
        if (a.returns != null) {
            e.ret = typeOf(a.returns, null, line);
            if (e.ret.kind == Kind.AREA || e.ret.kind == Kind.EVENT || e.ret.kind == Kind.TASK)
                throw new CompileError(line, "RETURNS(" + e.ret + ") is not supported");
        }
        return e;
    }

    /** DECLARE name ENTRY [(descriptors)] [RETURNS(...)] [EXTERNAL[('name')]]: an external procedure. */
    private void declareEntry(DeclItem it, Block b) {
        Attrs a = it.attrs;
        if (a.any() || a.init != null || a.controlled || a.based || a.isStatic)
            throw new CompileError(it.line, "ENTRY " + it.name + " cannot have data attributes (put them in RETURNS(...))");
        Proc e = entrySig(a, it.name, it.line);
        e.external = true;
        if (a.javaOpt) {
            // OPTIONS(JAVA) EXTERNAL('pkg.Class.method'): a public static method of a Java class
            if (a.extNameRaw == null)
                throw new CompileError(it.line, "OPTIONS(JAVA) entry " + it.name + " needs EXTERNAL('package.Class.method'),"
                        + " e.g. EXTERNAL('java.lang.Math.sqrt')");
            String[] cm = JavaLink.split(a.extNameRaw, it.name, it.line);
            e.javaClass = cm[0];
            e.javaMethod = cm[1];
            JavaLink.findClass(e.javaClass, it.name, it.line); // reported at the declaration if it is missing
            if (e.params != null) for (Var pv : e.params)
                if (pv.structLeaves != null)
                    throw new CompileError(it.line, "OPTIONS(JAVA) entry " + it.name + ": a Java method cannot take structures");
        }
        String ext = a.extName != null ? a.extName : it.name;
        e.extClass = sanitize(ext);
        e.method = sanitize(ext);
        Proc prev = b.procs.get(it.name);
        if (prev != null) {
            if (prev.external) throw new CompileError(it.line, it.name + " is declared twice in the same block");
            return; // the ENTRY declaration of an internal procedure of this block: the procedure itself is used
        }
        b.procs.put(it.name, e);
    }

    /** A file constant declared by its use in FILE(name), in the outermost block of the procedure. */
    private Var implicitFile(String name, Ctx ctx, int line) {
        Proc top = topProc(ctx);
        Var v = new Var();
        v.name = v.qual = name;
        v.type = Type.FILE;
        v.owner = top;
        v.id = nextId++;
        v.line = line;
        v.root = v;
        v.leaves = new ArrayList<>(List.of(v));
        v.declBlock = top.block;
        v.fileConst = true;
        v.isStatic = true;
        v.isField = true;
        v.external = true;
        v.fileAttrs = "";
        v.javaName = sanitize(name) + "$" + v.id;
        top.block.add(v);
        allVars.add(v);
        if (!name.equals("SYSIN") && !name.equals("SYSPRINT"))
            warnings.add("line " + line + ": " + name + " is not declared; it is taken to be a FILE (EXTERNAL)");
        return v;
    }

    /** Resolve a file reference: FILE(f), ENDFILE(f), LINENO(f), ... */
    Type resolveFile(Expr e, Block b, Ctx ctx, String what) {
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            if (r.names.size() == 1 && r.args == null && r.qualifier == null && lookup(r, b) == null)
                implicitFile(r.names.get(0), ctx, r.line);
        }
        Type t = resolveExpr(e, b, ctx, false);
        if (t.kind != Kind.FILE) throw new CompileError(e.line, what + ": " + (e instanceof Ref ? ((Ref) e).fullName() + " is not a file"
                : "expected a file"));
        return t;
    }

    /** PL/I implicit typing: names starting with I-N are FIXED BIN(15), others FLOAT DEC(6). */
    static Type defaultType(String name) {
        char c = name.charAt(0);
        return (c >= 'I' && c <= 'N') ? Type.BIN15 : Type.FLT6;
    }

    Type typeOf(Attrs a, String name, int line) {
        if (a.complex) {
            if (a.pic != null || a.isChar || a.isBit || a.isPtr || a.isEvent || a.isTask || a.isArea || a.isFile || a.entry)
                throw new CompileError(line, "COMPLEX applies only to FIXED or FLOAT arithmetic data"
                        + (name != null ? " (" + name + ")" : ""));
            a.complex = false;
            try {
                Type real = typeOf(a, name, line);
                return Type.cplxOf(real);
            } finally {
                a.complex = true;
            }
        }
        int special = (a.isPtr ? 1 : 0) + (a.isEvent ? 1 : 0) + (a.isTask ? 1 : 0) + (a.isArea ? 1 : 0)
                + (a.isFile ? 1 : 0) + (a.entry ? 1 : 0) + (a.isLabel ? 1 : 0);
        if (a.ordinal != null || a.ordType != null) {
            if (a.ordinal == null) throw new CompileError(line, "ORDINAL " + a.ordType + " is not defined");
            if (special > 0 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.pic != null)
                throw new CompileError(line, "ORDINAL gives the whole type" + (name != null ? " of " + name : ""));
            return Type.ordinal(a.ordinal);
        }
        if (a.handleType != null && special == 1 && a.scale == null && a.base == null && !a.isChar && !a.isBit)
            return Type.handle(a.handleType);
        if (a.javaType != null) {
            if (special > 0 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.varying
                    || a.pic != null || a.complex)
                throw new CompileError(line, "HANDLE JAVA gives the whole type" + (name != null ? " of " + name : ""));
            return Type.jobj(JavaLink.handleClass(a.javaType, line));
        }
        if (a.pic != null) {
            if (special > 0 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.varying)
                throw new CompileError(line, "PICTURE gives the whole type" + (name != null ? " of " + name : "")
                        + "; it cannot be combined with FIXED, FLOAT, BINARY, DECIMAL, CHARACTER, BIT or VARYING");
            return Type.picture(pli.runtime.Pic.of(a.pic));
        }
        if (special > 0) {
            if (special > 1 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.varying)
                throw new CompileError(line, "conflicting attributes" + (name != null ? " for " + name : ""));
            if (a.isFile) return Type.FILE;
            if (a.entry) return Type.ENTRY;
            if (a.isLabel) return Type.LABEL;
            if (a.isPtr) return Type.PTR;
            if (a.isEvent) return Type.EVENT;
            if (a.isTask) return Type.TASK;
            return Type.area(a.areaSize);
        }
        if (a.isChar) return Type.chr(a.starLen ? -1 : a.strLen, a.varying, a.strFlags);
        if (a.isBit) {
            if (a.varying) return Type.bitVar(a.starLen ? -1 : a.strLen);
            return Type.bit(a.starLen ? -1 : a.strLen);
        }
        if (a.varying) throw new CompileError(line, "VARYING needs CHARACTER");
        if (a.scale == null && a.base == null) {
            if (a.prec != null) throw new CompileError(line, "precision given without FIXED/FLOAT/BINARY/DECIMAL");
            return name == null ? Type.FLT6 : defaultType(name);
        }
        // a scale factor means FIXED: DEC(12,2) is FIXED DEC(12,2) (otherwise FLOAT is the default)
        String scale = a.scale != null ? a.scale : a.frac != null ? "FIXED" : "FLOAT";
        String base = a.base != null ? a.base : "DECIMAL";
        if (scale.equals("FIXED")) {
            if (base.equals("BINARY")) {
                int p = a.prec != null ? a.prec : 15;
                if (p < 1 || p > (a.unsigned && (a.frac == null || a.frac == 0) ? 64 : 63))
                    throw new CompileError(line, a.unsigned ? "UNSIGNED FIXED BINARY precision must be 1..64" : "FIXED BINARY precision must be 1..63");
                if (a.frac != null && a.frac != 0) {
                    if (a.frac < -128 || a.frac > 127) throw new CompileError(line, "FIXED BINARY scale factor must be -128..127");
                    if (a.frac > 0 && a.frac > 60) throw new CompileError(line, "FIXED BINARY scale factor is too large (at most 60)");
                    return Type.binScaled(p, a.frac);
                }
                if (a.unsigned) {
                    return Type.binUnsigned(p);
                }
                return Type.bin(p);
            }
            int p = a.prec != null ? a.prec : 5;
            int q = a.frac != null ? a.frac : 0;
            if (p < 1 || p > 31) throw new CompileError(line, "FIXED DECIMAL precision must be 1..31");
            if (q < 0 || q > p) throw new CompileError(line, "FIXED DECIMAL scale must be 0..precision");
            if (q == 0 && p <= 18) return Type.fixedDec(p);
            return Type.dec(p, q);
        }
        if (a.frac != null) throw new CompileError(line, "FLOAT cannot have a scale factor");
        if (base.equals("BINARY")) {
            int p = a.prec != null ? a.prec : 21;
            int digits = Math.max(1, Math.min(17, (int) Math.ceil(p * 0.30103)));
            return p <= 21 ? Type.fltShort(digits) : Type.flt(digits);
        }
        int p = a.prec != null ? a.prec : 6;
        return Type.flt(Math.max(1, Math.min(17, p)));
    }

    // ====================================================== resolution (pass 2)

    private void resolveStmts(List<Stmt> stmts, Block b, Ctx ctx) {
        for (Stmt s : stmts) resolveStmt(s, b, ctx);
    }

    /** R(label) in a format list: the format list of the FORMAT statement with that label */
    private String expandFormats(String codes, Block b, int line, int depth) {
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

    /** the CHECK prefixes in force: each a list of names (empty: every variable), or null for NOCHECK */
    private final java.util.ArrayDeque<List<String>> checkScopes = new java.util.ArrayDeque<>();
    private static final List<String> NOCHECK = new ArrayList<>();

    /** the CHECK prefixes of a procedure and of the procedures containing it */
    private void procCheckScopes(Proc p) {
        checkScopes.clear();
        List<ProcStmt> chain = new ArrayList<>();
        for (Proc x = p; x != null; x = x.parentProc) if (x.node != null) chain.add(0, x.node);
        for (ProcStmt n : chain) {
            if (n.noCheck) checkScopes.push(NOCHECK);
            if (n.checkNames != null) checkScopes.push(n.checkNames);
        }
    }

    /** the CHECK condition name for an assignment to v, or null if CHECK is not enabled for it */
    private String checkFor(Var v) {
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
    private void addChecks(List<Expr> targets, Block b, Ctx ctx, List<String> conds, List<PutStmt> puts, int line) {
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

    private void resolveStmt(Stmt s, Block b, Ctx ctx) {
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

    private void resolveStmt0(Stmt s, Block b, Ctx ctx) {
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

    private final Set<Var> declResolved = new HashSet<>();

    private void resolveVarDecl(Var v, Block b, Ctx ctx) {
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
    private void resolveCreation(Var v, List<Bound> dims, Ctx ctx, int line) {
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

    private static boolean isConst(Expr e) {
        if (e instanceof NumLit) return true;
        if (e instanceof Unary) return isConst(((Unary) e).e);
        return false;
    }

    private void resolveInit(Var v, List<InitItem> items, Block b, Ctx ctx) {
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

    private static void needInteger(Type t, int line, String what) {
        if (!t.isNumeric() && t.kind != Kind.BOOL && t.kind != Kind.BIT && t.kind != Kind.CHAR)
            throw new CompileError(line, what + " must be numeric");
    }

    private boolean isStructRef(Expr e, Block b) {
        if (!(e instanceof Ref)) return false;
        Object s = lookup((Ref) e, b);
        return s instanceof Var && ((Var) s).structure;
    }

    /** dimensions of leaf beyond those the subscripts of sr give (0 if sr has none) */
    private static int extraDims(Ref sr, Var leaf) {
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

    private final List<Var> hiddenIndexes = new ArrayList<>();

    /** a compiler-made loop index (STATIC FIXED BIN(31)) for the k-th nested member loop */
    /** a new compiler-made STATIC variable of type t (READ INTO a member of a UNION, ...) */
    private Ref hiddenVar(Type t, int line) {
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

    private Ref hiddenIndex(int k, int line) {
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
    private List<DoStmt> memberLoops(Ref sr, Var leaf, int line, List<Expr> indexes) {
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

    private static boolean sameDims(Var a, Var b) {
        return (a.dims == null ? 0 : a.dims.size()) == (b.dims == null ? 0 : b.dims.size());
    }

    private static Expr boundCall(String fn, Ref array, int dim, int line) {
        NumLit n = new NumLit(String.valueOf(dim));
        n.line = line;
        Ref r = new Ref(new ArrayList<>(List.of(fn)), new ArrayList<>(List.of(array, n)));
        r.line = line;
        return r;
    }

    /** S = T (member by member) or S = expression (to every member); S may be an element S(i) */
    private void resolveStructAssign(AssignStmt a, Block b, Ctx ctx) {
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
    private static String relPath(Var s, Var leaf) {
        return leaf == s ? "" : leaf.qual.substring(s.qual.length() + 1);
    }

    private void collectStructRefs(Expr e, Block b, Ctx ctx, List<Ref> out) {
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
    private Expr substMembers(Expr e, java.util.IdentityHashMap<Ref, Var> m, List<Expr> idx, int line) {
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
    private void resolveByName(AssignStmt a, Block b, Ctx ctx) {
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
    private void expandStructItems(List<DataItem> items, Block b, String verb) {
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

    // ====================================================== array expressions

    /** built-in functions that take a whole array (they are not applied element by element) */
    private static final Set<String> ARRAY_BUILTINS = new HashSet<>(List.of("SUM", "PROD", "ALL", "ANY", "POLY", "LBOUND",
            "HBOUND", "DIM", "DIMENSION", "STRING", "INARRAY", "BINSEARCH", "QUICKSORT", "BINSEARCHX", "QUICKSORTX",
            "ENTRYADDR", "VALIDVALUE", "AVAILABLEAREA", "ALLOCNEXT", "LOCSTG", "INDICATORS", "HBOUNDACROSS", "LBOUNDACROSS", "ADDR", "STORAGE", "STG", "SIZE", "CURRENTSTORAGE", "CSTG", "CURRENTSIZE", "ALLOCATION",
            "ALLOCATED", "ALLOC", "ALLOCN", "UNSPEC", "NULL", "EMPTY", "SYSNULL", "HANDLE", "TYPE", "NEW", "BIND", "PLIRETV",
            "ONCODE", "ONCHAR", "ONSOURCE", "ONLOC", "ONKEY", "ONFILE", "DATAFIELD", "COMPLETION", "STATUS", "PRIORITY",
            "LOCATION", "LOC", "BITLOCATION", "BITLOC", "MAXLENGTH", "ONCOUNT", "ONSUBCODE", "ONWCHAR", "ONWSOURCE",
            "ADDRDATA", "OMITTED", "PRESENT", "JSONGETMEMBER", "JSONGETVALUE", "JSONPUTMEMBER", "JSONPUTVALUE", "XMLCHAR", "PLISAXA", "PLISAXB", "PLISRTA", "PLISRTB", "PLISRTC", "PLISRTD"));
    /** of those, the ones whose first argument is an array that may be the value of an array expression */
    private static final Set<String> ARRAY_ARG_BUILTINS = new HashSet<>(List.of("SUM", "PROD", "ALL", "ANY", "POLY", "LBOUND",
            "HBOUND", "DIM", "DIMENSION", "STRING"));

    /** the loop indexes of array expressions in use (those below this are taken by loops containing the one being made) */
    private int idxBase = 0;
    private final java.util.Map<Ctx, List<Var>> ctxIndexes = new java.util.HashMap<>();
    private int nextArrTemp = 1;

    /** where a compiler variable of ctx is declared: its procedure's block (STATIC, in the outermost one, for an ON-unit) */
    private Var hiddenVar(String name, Type t, List<Bound> dims, Ctx ctx, int line) {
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
    private Ref arrIndex(int k, Ctx ctx, int line) {
        List<Var> l = ctxIndexes.computeIfAbsent(ctx, x -> new ArrayList<>());
        while (l.size() <= k) l.add(hiddenVar("PLI$X" + (l.size() + 1) + "_" + nextId, Type.BIN31, null, ctx, line));
        Ref r = new Ref(new ArrayList<>(List.of(l.get(k).name)), null);
        r.line = line;
        return r;
    }

    private static int stars(Ref r) {
        int n = 0;
        if (r.args != null) for (Expr a : r.args) if (a instanceof Star) n++;
        return n;
    }

    private Var arrayVarOf(Ref r, Block b) {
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
    private int rankOf(Expr e, Block b) {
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
    private boolean plainArray(Expr e, Block b) {
        if (!(e instanceof Ref) || ((Ref) e).args != null) return false;
        Var v = arrayVarOf((Ref) e, b);
        // an array DEFINED with iSUB is not stored as one: it is used element by element
        return v != null && !isubDefined(v);
    }

    /** an array with no storage of its own: DEFINED with iSUB, or a member of a UNION (an overlay) */
    private static boolean isubDefined(Var v) {
        return v.isDefined() && v.definedBase != null && hasISub(v.definedBase) || v.unionBits != null;
    }

    /** a copy of e with each array in it subscripted by the loop indexes idx: one element of the array expression */
    private Expr elementize(Expr e, List<Expr> idx, Block b) {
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
    private Ref modelOf(Expr e, Block b, int n) {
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
    private List<Expr[]> boundsOf(Ref m, Block b) {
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
    private DoStmt arrayLoops(List<Expr[]> bounds, List<Expr> idx, Stmt body, int line) {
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

    private List<Expr> indexes(int n, Ctx ctx, int line) {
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
    private boolean callsFunction(Expr e, Block b) {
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

    private boolean resolveArrayAssign(AssignStmt a, Block b, Ctx ctx) {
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

    private static Type tempType(Type t) {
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
    private Ref arrayTemp(Expr e, Type want, Block b, Ctx ctx) {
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
    private Expr arrayArg(Expr e, Var param, Block b, Ctx ctx) {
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
    private DataItem arrayItem(DataItem di, Block b, Ctx ctx) {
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

    private void resolveAssign(AssignStmt a, Block b, Ctx ctx) {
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
    private boolean stringPseudo(AssignStmt a, Block b, Ctx ctx) {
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
    private void complexPseudo(AssignStmt a, Block b) {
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

    private void resolveTarget(Ref r, Block b, Ctx ctx) {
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

    /** forArg: an argument passed to a parameter of type to (EVENT, TASK and AREA may be passed). */
    static void checkAssignable(Type from, Type to, int line, boolean forArg) {
        if (from.kind == Kind.VOID) throw new CompileError(line, "a procedure without RETURNS has no value");
        if (to.kind == Kind.JOBJ) {
            if (from.kind == Kind.JOBJ) {
                if (!JavaLink.mayHold(to.javaClass(), from.javaClass()))
                    throw new CompileError(line, "a " + to + " can never hold a " + from.javaClass() + " object");
                return;
            }
            if (from.isNullPtr()) return;
            if (from.isData() && JavaLink.dataToObject(from, to.javaClass()) != null) return;
            throw new CompileError(line, "cannot assign " + (from.isData() ? "a value of type " : "a ") + from + " to a " + to);
        }
        if (from.kind == Kind.JOBJ) {
            if (to.isData() && JavaLink.objectToData(from.javaClass(), to)) return;
            throw new CompileError(line, "cannot assign a " + from + " to a " + to
                    + (to.isData() ? " (only CHARACTER takes any object, by its toString())" : ""));
        }
        if (to.isData()) {
            if (!from.isData()) throw new CompileError(line, "cannot assign a " + from + " value to a " + to + " variable");
            if (from.ord() != to.ord())
                throw new CompileError(line, "cannot assign " + (from.ord() != null ? "an ORDINAL " + from.ord().name : "a " + from)
                        + " to " + (to.ord() != null ? "an ORDINAL " + to.ord().name : "a " + to)
                        + (to.ord() == null ? " (use BINARYVALUE or ORDINALNAME)" : ""));
            return;
        }
        if (to.handleOf() != null && from.kind == Kind.PTR && from.handleOf() != null && !from.handleOf().equals(to.handleOf()))
            throw new CompileError(line, "cannot assign a HANDLE " + from.handleOf() + " to a HANDLE " + to.handleOf());
        if (from.kind != to.kind)
            throw new CompileError(line, "cannot assign " + (from.isData() ? "a value of type " : "a ") + from + " to a " + to.toString().replaceAll("\\(.*", "")
                    + (to.kind == Kind.PTR ? " (use ADDR(x), NULL() or another pointer)" : ""));
        if (forArg) return;
        if (to.kind == Kind.EVENT) throw new CompileError(line, "an EVENT cannot be assigned; set COMPLETION(e) or STATUS(e) instead");
        if (to.kind == Kind.TASK) throw new CompileError(line, "a TASK variable cannot be assigned");
        if (to.kind == Kind.AREA && from != Type.EMPTY_AREA)
            throw new CompileError(line, "assigning one AREA to another is not supported; only A = EMPTY() is");
    }

    private void resolveCond(Expr e, Block b, Ctx ctx) {
        Type t = resolveExpr(e, b, ctx, false);
        if (t.kind == Kind.VOID) throw new CompileError(e.line, "condition has no value");
        if (t.kind == Kind.CPLX) throw new CompileError(e.line, "a COMPLEX value cannot be used as a condition");
        if (!t.isData()) throw new CompileError(e.line, "a " + t + " value cannot be used as a condition");
    }

    private void resolveLoopHeader(DoStmt d, Block b, Ctx ctx) {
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

    private void resolveSelect(SelectStmt s, Block b, Ctx ctx) {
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

    // ============================================== storage and tasking statements

    /** The level-1 variable named in ALLOCATE / FREE / ALLOCATION. */
    private Var storageVar(Ref r, Block b, String what) {
        Object s = lookup(r, b);
        if (!(s instanceof Var)) throw new CompileError(r.line, what + ": " + r.fullName() + " is not a declared variable");
        Var v = (Var) s;
        if (v.root != v)
            throw new CompileError(r.line, what + " needs a level-1 name: " + v.qual + " is part of structure " + v.root.qual);
        if (!v.controlled && !v.based)
            throw new CompileError(r.line, what + " " + v.qual + ": only CONTROLLED and BASED variables can be "
                    + (what.equals("FREE") ? "freed" : "allocated"));
        return v;
    }

    private Var variableOf(Expr e, Kind k, String what, int line) {
        if (!(e instanceof Ref) || (((Ref) e).kind != RefKind.SCALAR && ((Ref) e).kind != RefKind.ELEMENT))
            throw new CompileError(line, what + " must be a variable");
        if (e.type.kind != k) throw new CompileError(line, what + " must be " + (k == Kind.AREA ? "an AREA" : "a " + k)
                + " variable (it is " + e.type + ")");
        return ((Ref) e).var;
    }

    private void resolveAllocate(AllocItem it, Block b, Ctx ctx) {
        Var v = storageVar(it.target, b, "ALLOCATE");
        it.var = v;
        if (it.dims != null) {
            if (v.structure || !v.isArray()) throw new CompileError(it.line, "ALLOCATE " + v.qual + ": bounds can be given only for an array");
            if (it.dims.size() != v.dims.size())
                throw new CompileError(it.line, "ALLOCATE gives " + n(it.dims.size(), "bound") + ", but " + v.qual + " has "
                        + n(v.dims.size(), "dimension"));
            for (Bound bd : it.dims) {
                if (bd.star) throw new CompileError(it.line, "ALLOCATE cannot use (*) bounds");
                if (bd.lo != null) needInteger(resolveExpr(bd.lo, b, ctx, false), bd.lo.line, "array bound");
                needInteger(resolveExpr(bd.hi, b, ctx, false), bd.hi.line, "array bound");
            }
        }
        if (it.charLen == null && v.autoLen != null) {
            // DCL S CHAR(LENGTH(E)) CONTROLLED: the length is computed by each ALLOCATE
            it.charLen = copyExpr(v.autoLen);
            it.charLen.line = it.line;
        }
        if (it.charLen != null) {
            if (v.structure || v.type.kind != Kind.CHAR || v.type.len >= 0)
                throw new CompileError(it.line, "CHAR(n) in ALLOCATE is allowed only for a CHAR(*) variable");
            needInteger(resolveExpr(it.charLen, b, ctx, false), it.line, "string length");
        }
        if (it.init != null) {
            if (v.structure) throw new CompileError(it.line, "ALLOCATE " + v.qual + " INITIAL: give INITIAL to the members of a structure in their declarations");
            resolveInit(v, it.init, b, ctx);
        }
        for (Var leaf : v.leaves) {
            boolean own = leaf == v;
            resolveCreation(leaf, own && it.dims != null ? null : leaf.dims, ctx, it.line);
            if (leaf.lenExpr != null) needInteger(resolveExpr(leaf.lenExpr, leaf.declBlock, ctx, false), it.line, "string length");
            if (leaf.type.len < 0 && !(own && it.charLen != null) && leaf.lenExpr == null
                    && (leaf.type.isString() || leaf.type.kind == Kind.AREA))
                throw new CompileError(it.line, "ALLOCATE " + leaf.qual + ": the length is (*), so give it, e.g. ALLOCATE "
                        + leaf.qual + " CHAR(n)");
        }
        if (v.controlled) {
            if (it.set != null || it.in != null)
                throw new CompileError(it.line, "SET and IN apply only to BASED variables; " + v.qual + " is CONTROLLED");
            return;
        }
        if (it.set == null) {
            if (v.basedPtr == null)
                throw new CompileError(it.line, "ALLOCATE " + v.qual + " needs SET(pointer): it is BASED without a default pointer");
            Expr d = copyExpr(v.basedPtr);
            if (!(d instanceof Ref))
                throw new CompileError(it.line, "the BASED pointer of " + v.qual + " is not a variable; use ALLOCATE ... SET(p)");
            it.set = (Ref) d;
            resolveTarget(it.set, v.declBlock, ctx);
        } else {
            resolveTarget(it.set, b, ctx);
        }
        variableOf(it.set, Kind.PTR, "SET(...)", it.line);
        if (it.in != null) {
            resolveExpr(it.in, b, ctx, false);
            variableOf(it.in, Kind.AREA, "IN(...)", it.line);
        }
        it.temp = temp(Type.PTR, ctx);
    }

    private void resolveFree(FreeItem it, Block b, Ctx ctx) {
        Var v = storageVar(it.target, b, "FREE");
        it.var = v;
        if (v.controlled) {
            if (it.target.qualifier != null) throw new CompileError(it.line, v.qual + " is CONTROLLED; it cannot be pointer-qualified");
            if (it.in != null) throw new CompileError(it.line, "IN applies only to BASED variables; " + v.qual + " is CONTROLLED");
            return;
        }
        resolveQualifier(it.target, v, b, ctx);
        if (it.in != null) {
            resolveExpr(it.in, b, ctx, false);
            variableOf(it.in, Kind.AREA, "IN(...)", it.line);
        }
    }

    private void resolveWait(WaitStmt w, Block b, Ctx ctx) {
        if (w.thread != null) {
            resolveExpr(w.thread, b, ctx, false);
            variableOf(w.thread, Kind.TASK, "THREAD(...)", w.line);
            return;
        }
        for (Expr e : w.events) {
            Type t = resolveExpr(e, b, ctx, true);
            if (t.kind != Kind.EVENT) throw new CompileError(w.line, "WAIT needs EVENT variables (or arrays of them); "
                    + "this item is " + (t.kind == Kind.VOID ? "not a value" : "a " + t));
        }
        if (w.count != null) needInteger(resolveExpr(w.count, b, ctx, false), w.line, "WAIT count");
    }

    private void resolveTaskOptions(CallStmt c, Block b, Ctx ctx) {
        usesTasks = true;
        if (ctx instanceof OnUnit) throw new CompileError(c.line, "a task cannot be started from an ON-unit");
        if (c.taskVar != null) {
            resolveExpr(c.taskVar, b, ctx, false);
            variableOf(c.taskVar, Kind.TASK, "the task name", c.line);
        }
        if (c.eventVar != null) {
            resolveExpr(c.eventVar, b, ctx, false);
            variableOf(c.eventVar, Kind.EVENT, "EVENT(...)", c.line);
        }
        if (c.priority != null) needInteger(resolveExpr(c.priority, b, ctx, false), c.line, "PRIORITY");
    }

    private void resolveReturn(ReturnStmt r, Block b, Ctx ctx) {
        if (ctx instanceof OnUnit) {
            if (r.value != null) throw new CompileError(r.line, "RETURN with a value inside an ON-unit");
            return;
        }
        Proc p = (Proc) ctx;
        if (r.value != null) {
            if (p.ret.kind == Kind.VOID)
                throw new CompileError(r.line, "procedure " + p.name + " has no RETURNS attribute, so RETURN cannot give a value");
            checkAssignable(resolveExpr(r.value, b, ctx, false), p.ret, r.line, true);
        } else if (p.ret.kind != Kind.VOID) {
            throw new CompileError(r.line, "function " + p.name + " must RETURN a value");
        }
    }

    private void resolveGoto(GotoStmt g, Block b, Ctx ctx) {
        if (g.targetExpr == null && findLabel(ctx, g.target) == null && lookup(new Ref(new ArrayList<>(List.of(g.target)), null), b) instanceof Var) {
            Ref r = new Ref(new ArrayList<>(List.of(g.target)), null);
            r.line = g.line;
            g.targetExpr = r;
        }
        if (g.targetExpr != null) {
            Type t = resolveExpr(g.targetExpr, b, ctx, false);
            if (t.kind != Kind.LABEL)
                throw new CompileError(g.line, "GO TO needs a label or a LABEL variable (" + ((Ref) g.targetExpr).fullName() + " is " + Type.an(t) + ")");
            return;
        }
        for (Ctx c = ctx; c != null; c = c.lexParent) {
            LabelInfo li = c.labels.get(g.target);
            if (li != null) {
                g.info = li;
                if (c != ctx) {
                    g.nonLocal = true;
                    li.nonLocalTarget = true;
                    c.needsGotoHandler = true;
                }
                return;
            }
        }
        throw new CompileError(g.line, "label " + g.target + " is not defined");
    }

    private void resolvePut(PutStmt s, Block b, Ctx ctx) {
        if (s.file != null) resolveFile(s.file, b, ctx, "PUT FILE");
        if (s.string != null) {
            resolveTarget(s.string, b, ctx);
            if (s.string.kind == RefKind.ARRAY || (s.string.type.kind != Kind.CHAR && s.string.kind != RefKind.BUILTIN))
                throw new CompileError(s.line, "PUT STRING needs a CHARACTER variable");
            if (s.hasSkip || s.page || s.lineNo != null)
                throw new CompileError(s.line, "SKIP, PAGE and LINE cannot be used with PUT STRING");
        }
        s.fileTemp = temp(Type.FILE, ctx);
        if (s.lineNo != null) needInteger(resolveExpr(s.lineNo, b, ctx, false), s.line, "LINE number");
        if (s.skip != null) needInteger(resolveExpr(s.skip, b, ctx, false), s.line, "SKIP count");
        if ("DATA".equals(s.mode)) {
            s.dataTargets = dataTargets(s.items, b, ctx, false, s.line);
            return;
        }
        resolveDataItems(s.items, b, ctx, false);
        for (EditPart ep : s.edit) {
            resolveDataItems(ep.items, b, ctx, false);
            for (Expr e : ep.fexprs) needInteger(resolveExpr(e, b, ctx, false), s.line, "a format width or repetition factor");
        }
    }

    private void resolveGet(GetStmt g, Block b, Ctx ctx) {
        if (g.file != null) resolveFile(g.file, b, ctx, "GET FILE");
        if (g.string != null) {
            Type t = resolveExpr(g.string, b, ctx, false);
            checkAssignable(t, Type.CHARVAR, g.line, false);
            if (g.skip) throw new CompileError(g.line, "SKIP cannot be used with GET STRING");
        }
        if (g.skipCount != null) needInteger(resolveExpr(g.skipCount, b, ctx, false), g.line, "SKIP count");
        if (g.copy && g.string != null) throw new CompileError(g.line, "COPY cannot be used with GET STRING");
        if (g.copyFile != null) resolveFile(g.copyFile, b, ctx, "GET ... COPY");
        g.temp = temp(Type.CHARVAR, ctx);
        g.fileTemp = temp(Type.FILE, ctx);
        if ("DATA".equals(g.mode)) {
            g.dataTargets = dataTargets(g.items, b, ctx, true, g.line);
            g.dataTemp = temp(Type.FILE, ctx);
            return;
        }
        resolveDataItems(g.items, b, ctx, true);
        for (EditPart ep : g.edit) {
            resolveDataItems(ep.items, b, ctx, true);
            for (Expr e : ep.fexprs) needInteger(resolveExpr(e, b, ctx, false), g.line, "a format width or repetition factor");
        }
    }

    /**
     * The data list of GET DATA or PUT DATA as the variables it names: scalars, arrays and (for PUT)
     * array elements; a structure stands for its members. No list: every variable known in the block.
     */
    private List<Ref> dataTargets(List<DataItem> items, Block b, Ctx ctx, boolean forGet, int line) {
        String verb = forGet ? "GET DATA" : "PUT DATA";
        List<Ref> out = new ArrayList<>();
        if (items.isEmpty()) {
            Set<String> seen = new HashSet<>();
            for (Block x = b; x != null; x = x.parent) {
                for (Var v : x.vars) {
                    if (v.structure || v.type == null || !v.type.isData() || v.based || v.controlled || v.fileConst) continue;
                    String top = v.qual.contains(".") ? v.qual.substring(0, v.qual.indexOf('.')) : v.qual;
                    if (!seen.add(v.qual) || (x != b && declaredBelow(top, b, x))) continue;
                    Ref r = new Ref(new ArrayList<>(java.util.Arrays.asList(v.qual.split("\\."))), null);
                    r.line = line;
                    resolveRef(r, b, ctx, true, false);
                    if (r.var == v) out.add(r);
                }
            }
            if (out.isEmpty()) throw new CompileError(line, verb + " without a data list: no variables are known here");
            return out;
        }
        for (DataItem di : items) {
            if (di.group != null) throw new CompileError(di.line, verb + " cannot have a repetitive specification (DO ...)"
                    + " in its data list; name the array instead");
            if (!(di.expr instanceof Ref)) throw new CompileError(di.line, verb + " items must be variables");
            Ref r = (Ref) di.expr;
            Object uv = lookup(r, b);
            String unionName = !forGet && uv instanceof Var && ((Var) uv).unionBits != null && !((Var) uv).structure
                    && (((Var) uv).dims == null || r.args != null && r.args.size() == ((Var) uv).dims.size()) ? ((Var) uv).qual : null;
            resolveRef(r, b, ctx, true, false, true);
            if (unionName != null && r.kind == RefKind.BUILTIN) {
                // PICT.X= : a member of a UNION, written as its value
                r.dataName = unionName;
                if (!r.type.isData()) throw new CompileError(di.line, verb + ": a " + r.type + " cannot be transmitted");
                out.add(r);
                continue;
            }
            if (r.kind == RefKind.STRUCT) {
                for (Var leaf : r.var.leaves) {
                    if (r.args != null && extraDims(r, leaf) > 0)
                        throw new CompileError(di.line, verb + "(" + r.fullName() + "(...)): member " + leaf.qual
                                + " is itself an array; name the members instead");
                    Ref lr = leafRef(r, leaf, new ArrayList<>(), di.line);
                    if (r.defaultQual) lr.qualifier = null;
                    resolveRef(lr, b, ctx, true, false);
                    checkDataTarget(lr, verb, di.line);
                    out.add(lr);
                }
                continue;
            }
            if (r.kind == RefKind.ELEMENT && forGet)
                throw new CompileError(di.line, "GET DATA names whole variables, not elements such as " + r.fullName()
                        + "(...): the input says which element, as in " + r.fullName() + "(2)=5;");
            checkDataTarget(r, verb, di.line);
            out.add(r);
        }
        return out;
    }

    private static boolean declaredBelow(String name, Block from, Block upTo) {
        for (Block y = from; y != upTo; y = y.parent) if (y.byName.containsKey(name)) return true;
        return false;
    }

    private static void checkDataTarget(Ref r, String verb, int line) {
        if (r.kind != RefKind.SCALAR && r.kind != RefKind.ELEMENT && r.kind != RefKind.ARRAY)
            throw new CompileError(line, verb + ": " + r.fullName() + " is not a variable");
        if (!r.type.isData()) throw new CompileError(line, verb + ": a " + r.type + " cannot be transmitted");
    }

    /** READ / WRITE / REWRITE / DELETE */
    /**
     * READ FILE(f) SET(p): ALLOCATE x SET(p); READ FILE(f) INTO(p->x), x being the BASED variable declared BASED(p).
     * LOCATE x FILE(f) [SET(p)]: ALLOCATE x [SET(p)]; then the allocation is the file's next record, written later.
     */
    private void expandLocate(RecordStmt s, Block b) {
        Ref x;
        if (s.verb.equals("READ")) {
            if (!(s.set instanceof Ref)) throw new CompileError(s.line, "SET needs a pointer variable");
            Var v = basedOn(s.set, b);
            if (v == null)
                throw new CompileError(s.line, "READ ... SET(" + s.set.fullName() + "): no BASED variable is declared BASED("
                        + s.set.fullName() + "), so the layout of the record is not known");
            x = new Ref(new ArrayList<>(List.of(v.name)), null);
            x.line = s.line;
        } else {
            x = s.data;
            if (x.qualifier != null || x.args != null)
                throw new CompileError(s.line, "LOCATE needs the name of a BASED variable (LOCATE X FILE(F) SET(P))");
        }
        AllocateStmt al = new AllocateStmt();
        al.line = s.line;
        AllocItem it = new AllocItem();
        it.line = s.line;
        it.target = (Ref) copyExpr(x);
        if (s.set != null) it.set = (Ref) copyExpr(s.set);
        al.items.add(it);
        RecordStmt rs = new RecordStmt(s.verb.equals("READ") ? "READ" : "LOCATE#");
        rs.line = s.line;
        rs.file = s.file;
        rs.key = s.key;
        rs.keyTo = s.keyTo;
        Ref d = (Ref) copyExpr(x);
        if (s.set != null) d.qualifier = copyExpr(s.set);
        rs.data = d;
        s.expanded = new ArrayList<>(List.of(al, rs));
    }

    /** the BASED variable whose declaration names p: BASED(P), for READ SET(P) */
    private Var basedOn(Ref p, Block b) {
        String want = p.fullName();
        for (Block x = b; x != null; x = x.parent) {
            for (List<Var> l : x.byName.values()) for (Var v : l) {
                if (v.root == v && v.based && v.basedPtr instanceof Ref && ((Ref) v.basedPtr).fullName().equals(want)
                        && ((Ref) v.basedPtr).args == null && v.structPtr == null)
                    return v;
            }
        }
        return null;
    }

    private void resolveRecord(RecordStmt s, Block b, Ctx ctx) {
        if (s.event != null) {
            Type et = resolveExpr(s.event, b, ctx, false);
            if (et.kind != Kind.EVENT) throw new CompileError(s.line, "EVENT(" + s.event.fullName() + ") needs an EVENT variable");
        }
        if (s.ignore != null) needInteger(resolveExpr(s.ignore, b, ctx, false), s.line, "IGNORE count");
        if (s.set != null || s.verb.equals("LOCATE")) {
            if (s.expanded == null) expandLocate(s, b);
            for (Stmt x : s.expanded) resolveStmt(x, b, ctx);
            return;
        }
        resolveFile(s.file, b, ctx, s.verb);
        if (s.key != null) checkAssignable(resolveExpr(s.key, b, ctx, false), Type.CHARVAR, s.line, false);
        if (s.keyTo != null) {
            resolveTarget(s.keyTo, b, ctx);
            if (s.keyTo.kind == RefKind.ARRAY) throw new CompileError(s.line, "KEYTO needs a scalar variable");
            checkAssignable(Type.CHARVAR, s.keyTo.type, s.line, false);
        }
        if (s.data == null) return;
        String what = s.verb.equals("READ") ? "INTO" : s.verb.equals("LOCATE#") ? "LOCATE" : "FROM";
        Ref r = s.data;
        Object uv = s.event == null ? lookup(r, b) : null;
        if (uv instanceof Var && ((Var) uv).unionBits != null && !((Var) uv).structure && ((Var) uv).dims == null
                && r.args == null && (s.verb.equals("READ") || s.verb.equals("WRITE") || s.verb.equals("REWRITE"))) {
            // INTO(R) / FROM(R) for a member R of a UNION: through a variable of R's type
            Var m = (Var) uv;
            Ref tmp = hiddenVar(m.type, s.line);
            RecordStmt x = new RecordStmt(s.verb);
            x.line = s.line;
            x.file = s.file;
            x.data = tmp;
            x.key = s.key;
            x.keyTo = s.keyTo;
            x.ignore = s.ignore;
            Ref t2 = (Ref) copyExpr(tmp);
            AssignStmt as = s.verb.equals("READ") ? new AssignStmt(new ArrayList<>(List.of(r)), t2)
                    : new AssignStmt(new ArrayList<>(List.of(t2)), r);
            as.line = s.line;
            s.expanded = s.verb.equals("READ") ? new ArrayList<>(List.of(x, as)) : new ArrayList<>(List.of(as, x));
            s.file = null;
            s.key = null;
            s.keyTo = null;
            s.ignore = null;
            for (Stmt y : s.expanded) resolveStmt(y, b, ctx);
            return;
        }
        resolveRef(r, b, ctx, true, false, true);
        if (r.kind == RefKind.ELEMENT)
            throw new CompileError(s.line, what + " needs an unsubscripted variable (a scalar, array or structure), not an array element");
        if (r.kind != RefKind.SCALAR && r.kind != RefKind.ARRAY && r.kind != RefKind.STRUCT)
            throw new CompileError(s.line, what + "(" + r.fullName() + "): not a variable");
        if (r.kind == RefKind.STRUCT && r.type == null) r.type = Type.VOID;
        if (r.kind == RefKind.STRUCT && r.var.isDefined() || r.kind == RefKind.STRUCT && r.var.definedBase != null)
            throw new CompileError(s.line, what + "(" + r.fullName() + "): a DEFINED structure cannot be transmitted; transmit"
                    + " its base " + r.var.definedBase.fullName());
        if (r.kind == RefKind.STRUCT && r.var.dims != null && r.args != null)
            throw new CompileError(s.line, what + "(" + r.fullName() + "): an element of an array of structures cannot be"
                    + " transmitted; transmit the whole array, or copy the element to a structure (T = " + r.var.qual + "(I);)");
        if (r.var.fileConst) throw new CompileError(s.line, what + "(" + r.fullName() + "): a file cannot be transmitted");
        List<Var> leaves = r.kind == RefKind.STRUCT ? r.var.leaves : List.of(r.var);
        s.leaves = leaves;
        StringBuilder layout = new StringBuilder();
        for (Var v : leaves) {
            if (!(v.based && r.kind == RefKind.STRUCT) && !v.based && !v.structure) noteVar(v, ctx, s.line);
            if (layout.length() > 0) layout.append(',');
            layout.append(layoutItem(v.type, v.qual, s.line));
        }
        if (leaves.size() == 1 && !leaves.get(0).isArray() && leaves.get(0).type.kind == Kind.CHAR && leaves.get(0).type.varying)
            layout = new StringBuilder("L" + leaves.get(0).type.len);
        if (r.kind == RefKind.STRUCT && r.var.dims != null) layout.insert(0, "S" + r.var.dims.size() + "|");
        s.layout = layout.toString();
        String mapped = r.kind == RefKind.STRUCT ? mappedLayout(r.var) : null;
        if (mapped != null) s.layout = mapped;
    }

    /**
     * LOCATION(v): the byte offset of member v in its level-1 structure, as the structure is laid out
     * for record I/O and overlays (0 if v is not a member of a structure)
     */
    long bitLocationOf(Var v, String raw, int line) {
        Var root = v.root;
        String m = root == null || root == v ? null : mappedLayout(root);
        pli.runtime.Mapping mp = m == null ? null : pli.runtime.Mapping.of(m);
        if (mp == null) return 8 * locationOf(v, raw, line);
        if (root.dims != null && !root.dims.isEmpty())
            throw new CompileError(line, raw + "(" + v.qual + "): a member of an array of structures has no single offset");
        Var target = v;
        while (target.structure && target.leaves != null && !target.leaves.isEmpty()) target = target.leaves.get(0);
        int i = root.leaves.indexOf(target);
        if (i < 0) return 8 * locationOf(v, raw, line);
        return mp.leaves[i].base();
    }

    long locationOf(Var v, String raw, int line) {
        Var root = v.root;
        if (root == null || root == v) return 0;
        if (root.dims != null && !root.dims.isEmpty())
            throw new CompileError(line, raw + "(" + v.qual + "): a member of an array of structures has no single offset here,"
                    + " because each member of the array is stored as an array of its own");
        Var target = v;
        long extra = 0;
        while (true) {
            if (target.unionBits != null) {
                extra += target.unionOff / 8;
                target = target.unionBits;
                break;
            }
            if (!target.structure) break;
            if (target.leaves == null || target.leaves.isEmpty()) return extra;
            target = target.leaves.get(0);
        }
        long off = 0;
        for (Var l : root.leaves) {
            if (l == target) return off + extra;
            long count = 1;
            if (l.dims != null) {
                for (Bound bd : l.dims) {
                    Long lo = bd.lo == null ? Long.valueOf(1) : constValue(bd.lo), hi = bd.hi == null ? null : constValue(bd.hi);
                    if (bd.star || lo == null || hi == null)
                        throw new CompileError(line, raw + "(" + v.qual + "): " + l.qual + ", which comes before it, has bounds that are not constant");
                    count *= Math.max(hi - lo + 1, 0);
                }
            }
            String item;
            try {
                item = layoutItem(l.type, l.qual, line);
            } catch (CompileError e) {
                throw new CompileError(line, raw + "(" + v.qual + "): " + l.qual + ", which comes before it, is a " + l.type
                        + ", which has no byte layout here");
            }
            if (l.type.isString() && l.type.len < 0)
                throw new CompileError(line, raw + "(" + v.qual + "): " + l.qual + ", which comes before it, has a length that is not constant");
            off += count * pli.runtime.PFile.size(item);
        }
        throw new CompileError(line, "internal: " + raw + " of " + v.qual);
    }

    /** IBM's mapping, for the static layoutItem: FLOAT BIN(21) takes 4 bytes */
    static final ThreadLocal<Boolean> MAP_IBM = ThreadLocal.withInitial(() -> false);

    /** ALIGNED (1) or UNALIGNED (2) given by the structures around the member being declared */
    private int inhAlign;
    /** IBM's structure mapping (--map=ibm): structures are laid out with ALIGNED items on their boundaries */
    boolean ibmMap;
    /** EBCDIC and HEXADEC, for the main procedure to tell the runtime (see DataOpts.runtime); null for the defaults */
    String dataRuntime;
    /** the source file, and where the preprocessor's lines came from (null if it did not run): SOURCEFILE, SOURCELINE */
    String sourceName;
    Preprocessor.LineMap lineMap;
    /** the name of the PACKAGE, if the source has one: PACKAGENAME */
    String packageName;

    /** ALLCOMPARE: unresolved references to each elementary member of the structure x refers to */
    List<Ref> leafRefsOf(Expr x, Block b, Ctx ctx, String fn, int line) {
        if (!(x instanceof Ref)) throw new CompileError(line, fn + " needs structures as its arguments");
        Ref xr = (Ref) copyExpr(x);
        Object o = lookup(xr, b);
        if (!(o instanceof Var) || !((Var) o).structure) throw new CompileError(line, fn + " needs structures as its arguments");
        Var v = (Var) o;
        if (v.dims != null && (xr.args == null || xr.args.isEmpty())) throw new CompileError(line, fn + " needs structures, not arrays of structures");
        List<Ref> out = new ArrayList<>();
        int given = xr.args == null ? 0 : xr.args.size();
        for (Var leaf : v.leaves) {
            Ref lr = leafRef(xr, leaf, new ArrayList<>(), line);
            if (leaf.dims != null && leaf.dims.size() > given) arrayLeaves.put(lr, Boolean.TRUE);
            out.add(lr);
        }
        return out;
    }

    private final java.util.Map<Ref, Boolean> arrayLeaves = new java.util.IdentityHashMap<>();

    /** whether the leaf reference r (from leafRefsOf) is an array */
    boolean isArrayLeaf(Ref r) {
        return arrayLeaves.containsKey(r);
    }

    /**
     * The layout of structure s as IBM maps it (see pli.runtime.Mapping), or null: if IBM's mapping
     * is not asked for, or s holds an item that has no byte layout (UCHAR), a UNION, or a REFER length.
     */
    String mappedLayout(Var s) {
        if (!ibmMap || s == null || !s.structure || s.decl == null || s.leaves == null) return null;
        StringBuilder sb = new StringBuilder("M|");
        int[] k = {0};
        if (!mapNode(s.decl, s.alignInh, s.leaves, k, sb) || k[0] != s.leaves.size()) return null;
        return sb.toString();
    }

    private boolean mapNode(DeclItem it, int inh, List<Var> leaves, int[] k, StringBuilder sb) {
        int al = it.attrs.align != 0 ? it.attrs.align : inh;
        if (it.attrs.union) return false;
        if (!it.members.isEmpty()) {
            sb.append('{').append(mapDims(it.dims));
            boolean first = true;
            for (DeclItem m : it.members) {
                if (!first) sb.append('~');
                first = false;
                if (!mapNode(m, al, leaves, k, sb)) return false;
            }
            sb.append('}');
            return true;
        }
        if (k[0] >= leaves.size()) return false;
        Var l = leaves.get(k[0]++);
        if (l.lenExpr != null || l.boundRefers != null || l.unionBits != null) return false;
        if ((l.type.kind == Kind.CHAR || l.type.kind == Kind.BIT) && l.type.len < 0) return false;
        String item;
        try {
            item = layoutItem(l.type, l.qual, 0);
        } catch (CompileError e) {
            return false;
        }
        // ALIGNED is the default, except for strings and pictures
        boolean str = l.type.kind == Kind.CHAR || l.type.kind == Kind.BIT || l.type.numericPic() || l.type.pic != null;
        boolean aligned = al == 1 || al == 0 && !str;
        sb.append(item.replace("~", "")).append(aligned ? "^" : "").append(mapDims(it.dims));
        return true;
    }

    private static String mapDims(List<Bound> dims) {
        if (dims == null || dims.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < dims.size(); i++) {
            Bound bd = dims.get(i);
            if (i > 0) sb.append(':');
            Long lo = bd.lo == null ? Long.valueOf(1) : constValue(bd.lo), hi = bd.hi == null ? null : constValue(bd.hi);
            if (bd.star || lo == null || hi == null) sb.append('*');
            else sb.append(Math.max(hi - lo + 1, 0));
        }
        return sb.append(']').toString();
    }

    private void resolveAssert(AssertStmt a, Block b, Ctx ctx) {
        String what = "ASSERT " + a.kind;
        if (a.test != null) {
            Type t = resolveExpr(a.test, b, ctx, false);
            if (!t.isData() || t.kind == Kind.CPLX)
                throw new CompileError(a.line, what + " needs a scalar computational value, converted to BIT");
        }
        if (a.actual != null) {
            for (Expr x : new Expr[] {a.actual, a.expected}) {
                Type t = resolveExpr(x, b, ctx, false);
                if (!t.isData())
                    throw new CompileError(a.line, "ASSERT COMPARE needs scalar computational values");
            }
            Binary c = new Binary(Parser.ASSERT_OPS.get(a.op), a.actual, a.expected);
            c.line = a.line;
            resolveExpr(c, b, ctx, false);
            if (c.operandType == null) throw new CompileError(a.line, "ASSERT COMPARE cannot compare these values");
            a.cmp = c;
        }
        if (a.text != null) {
            Type t = resolveExpr(a.text, b, ctx, false);
            if (!t.isString() && !t.isNumeric())
                throw new CompileError(a.line, what + ": TEXT needs a scalar CHARACTER value");
        }
        String name = packageName;
        if (name == null) {
            Symbols.Proc p = ctx.proc();
            while (p != null && p.parentProc != null) p = p.parentProc;
            name = p == null ? "" : p.name;
        }
        a.pkg = name.toUpperCase(java.util.Locale.ROOT);
    }

    /** the record layout item of a value of type t (see pli.runtime.PFile.encode) */
    static String layoutItem(Type t, String name, int line) {
        if (t.numericPic()) return "Q" + t.pic.replace(',', ';');
        if (t.binScale() != null) return "K" + t.bytes() + "." + t.binScale().q;
        if (t.kind == Kind.BIT && t.varying) return "U" + t.len;
        switch (t.kind) {
            case BIN: return t.decimalBase ? "P" + t.prec + ".0" : ((t.flags & Type.UNSIGNED) != 0 ? "W" : "B") + t.bytes();
            case DEC: return "P" + t.prec + "." + t.scale;
            case FLT: return "E" + (MAP_IBM.get() && (t.flags & Type.SHORT) != 0 ? 4 : t.bytes());
            case CHAR:
                // UCHAR: UTF-8 in 4 bytes a character (see pli.runtime.PFile.ucharBytes)
                if (t.uchar()) return ((t.flags & Type.VARZ) != 0 ? "N" : t.varying ? "D" : "R") + t.len;
                if (t.wide()) {
                    return ((t.flags & Type.VARZ) != 0 ? "Y" : t.varying ? "J" : "G") + t.len;
                }
                return ((t.flags & Type.VARZ) != 0 ? "Z" : t.varying ? "V" : "C") + t.len;
            case BIT: return "T" + t.len;
            case PTR: return "A" + t.bytes(); // POINTER, OFFSET and HANDLE: an address
            default:
                throw new CompileError(line, name + " is " + Type.an(t) + ", which cannot be transmitted by record I/O");
        }
    }

    /** an ENTRY value assigned or passed where an ENTRY with signature sig is expected */
    private void checkEntryValue(Expr e, Proc sig, int line, String where) {
        if (!(e instanceof Ref)) throw new CompileError(line, "only an ENTRY can be " + where);
        Ref r = (Ref) e;
        Proc actual = r.kind == RefKind.ENTRYVAL ? r.proc : r.var != null ? r.var.sig : null;
        if (r.kind != RefKind.ENTRYVAL && (r.type == null || r.type.kind != Kind.ENTRY))
            throw new CompileError(line, "only an ENTRY can be " + where);
        if (sig == null || actual == null || !sig.checked || !actual.checked || noDesc(sig) || noDesc(actual)) return;
        String want = linkSig(sig.params, sig.ret), got = linkSig(actual.params, actual.ret);
        if (!sigMatches(want, got))
            throw new CompileError(line, r.fullName() + " has parameters " + pretty(actual.params, actual.ret)
                    + ", which do not match the ENTRY" + pretty(sig.params, sig.ret) + " it is " + where);
    }

    /** does an ENTRY have a parameter without a descriptor ('*')? */
    private static boolean noDesc(Proc p) {
        for (Var v : p.params) if (v.noDesc) return true;
        return false;
    }

    /** does a call described by 'call' fit a procedure whose parameters are 'def'? ('*' lengths match any) */
    static boolean sigMatches(String call, String def) {
        if (call.equals(def)) return true;
        String[] a = split(call), d = split(def);
        if (a.length != d.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i].equals(d[i])) continue;
            String x = a[i], y = d[i];
            // an argument the caller may omit must be OPTIONAL in the procedure too (not the other way round)
            if (x.endsWith("?") && !y.endsWith("?")) return false;
            if (x.endsWith("?")) x = x.substring(0, x.length() - 1);
            if (y.endsWith("?")) y = y.substring(0, y.length() - 1);
            if (x.equals(y)) continue;
            if (y.contains("*")) {
                String pre = y.substring(0, y.indexOf('*'));
                String post = y.substring(y.indexOf('*') + 1);
                if (x.startsWith(pre) && x.endsWith(post) && x.length() > pre.length() + post.length()
                        && x.substring(pre.length(), x.length() - post.length()).matches("\\d+|\\*")) continue;
            }
            return false;
        }
        return true;
    }

    private static String[] split(String sig) {
        int close = sig.indexOf(')');
        String params = sig.substring(1, close);
        String ret = sig.substring(close + 1);
        List<String> l = new ArrayList<>(params.isEmpty() ? List.of() : List.of(params.split(",")));
        l.add("=" + ret);
        return l.toArray(new String[0]);
    }

    private void resolveDataItems(List<DataItem> items, Block b, Ctx ctx, boolean forGet) {
        expandStructItems(items, b, forGet ? "GET" : "PUT");
        for (int i = 0; i < items.size(); i++) {
            DataItem di = items.get(i);
            if (di.group == null && isStructRef(di.expr, b) && ((Ref) di.expr).args == null
                    && ((Var) lookup((Ref) di.expr, b)).dims != null) {
                // an array of structures: each element in turn (row-major order), member by member
                Ref sr = (Ref) di.expr;
                int n = ((Var) lookup(sr, b)).dims.size();
                List<Expr> idx = indexes(n, ctx, di.line);
                List<Expr> subs = new ArrayList<>();
                for (Expr x : idx) subs.add(copyExpr(x));
                Ref el = new Ref(new ArrayList<>(sr.names), subs);
                el.line = di.line;
                if (sr.qualifier != null) el.qualifier = copyExpr(sr.qualifier);
                el.defaultQual = sr.defaultQual;
                DataItem x = new DataItem();
                x.expr = el;
                x.line = di.line;
                for (int k = n - 1; k >= 0; k--) {
                    DoStmt d = new DoStmt();
                    d.line = di.line;
                    d.iterative = true;
                    d.var = (Ref) copyExpr(idx.get(k));
                    d.from = boundCall("LBOUND", (Ref) copyExpr(sr), k + 1, di.line);
                    d.to = boundCall("HBOUND", (Ref) copyExpr(sr), k + 1, di.line);
                    DataItem g = new DataItem();
                    g.group = new ArrayList<>(List.of(x));
                    g.loop = d;
                    g.line = di.line;
                    x = g;
                }
                items.set(i, x);
                int base = idxBase;
                idxBase += n;
                try {
                    resolveDataItems(new ArrayList<>(List.of(x)), b, ctx, forGet);
                } finally {
                    idxBase = base;
                }
                continue;
            }
            if (di.group == null && rankOf(di.expr, b) > 0 && !plainArray(di.expr, b)) {
                // an array expression or a cross section: its elements, in row-major order
                int n = rankOf(di.expr, b);
                DataItem g = arrayItem(di, b, ctx);
                items.set(i, g);
                int base = idxBase;
                idxBase += n;
                try {
                    resolveDataItems(new ArrayList<>(List.of(g)), b, ctx, forGet);
                } finally {
                    idxBase = base;
                }
                continue;
            }
            if (di.group != null) {
                resolveLoopHeader(di.loop, b, ctx);
                resolveDataItems(di.group, b, ctx, forGet);
                continue;
            }
            if (forGet) {
                if (!(di.expr instanceof Ref)) throw new CompileError(di.line, "GET items must be variables");
                Ref r = (Ref) di.expr;
                resolveRef(r, b, ctx, true, false);
                if (r.kind != RefKind.SCALAR && r.kind != RefKind.ELEMENT && r.kind != RefKind.ARRAY)
                    throw new CompileError(di.line, r.fullName() + " is not a variable");
                if (!r.type.isData()) throw new CompileError(di.line, "a " + r.type + " cannot be read by GET");
            } else {
                Type t = resolveExpr(di.expr, b, ctx, true);
                if (t.kind == Kind.VOID) throw new CompileError(di.line, "data item has no value");
                if (!t.isData() && !(t.kind == Kind.JOBJ && !(di.expr instanceof Ref && ((Ref) di.expr).kind == RefKind.ARRAY)))
                    throw new CompileError(di.line, "a " + t + " cannot be written by PUT");
            }
        }
    }

    // ============================================================= expressions

    Type resolveExpr(Expr e, Block b, Ctx ctx, boolean allowArray) {
        Type t = typeExpr(e, b, ctx, allowArray);
        e.type = t;
        return t;
    }

    private Type typeExpr(Expr e, Block b, Ctx ctx, boolean allowArray) {
        if (!(e instanceof Ref)) entryCtx = false;
        if (e instanceof NumLit) return literalType(((NumLit) e).text, e.line);
        if (e instanceof StrLit) {
            StrLit s = (StrLit) e;
            return s.bit ? Type.bit(s.value.length())
                    : Type.chr(s.uchar ? s.value.codePointCount(0, s.value.length()) : s.value.length(), false, s.wide ? Type.WIDE : s.uchar ? Type.UCHAR : 0);
        }
        if (e instanceof Temp) return e.type;
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            resolveRef(r, b, ctx, allowArray, false);
            return r.type;
        }
        if (e instanceof Unary) {
            Unary u = (Unary) e;
            Type t = resolveExpr(u.e, b, ctx, false);
            if (u.op.equals("^")) {
                if (t.kind == Kind.BIT) return t;
                if (t.kind == Kind.VOID) throw new CompileError(u.line, "operand has no value");
                if (!t.isData() || t.kind == Kind.CPLX) throw new CompileError(u.line, "'^' cannot be applied to a " + t);
                return Type.BOOL;
            }
            Type a = TypeRules.arithOperand(t, u.line);
            return a.kind == Kind.DEC ? Type.dec(31, a.scale) : a.unpictured();
        }
        if (e instanceof Binary) {
            Binary x = (Binary) e;
            Type l = resolveExpr(x.l, b, ctx, false);
            Type r = resolveExpr(x.r, b, ctx, false);
            switch (x.op) {
                case "+":
                case "-":
                case "*":
                case "/":
                case "**": {
                    if ((l.ord() != null || r.ord() != null) && !x.internal)
                        throw new CompileError(x.line, "ORDINAL values cannot be used in arithmetic (use ORDINALSUCC, ORDINALPRED or BINARYVALUE)");
                    if (l.handleOf() != null || r.handleOf() != null)
                        throw new CompileError(x.line, "HANDLE values cannot be used in arithmetic");
                    if ((x.op.equals("+") || x.op.equals("-")) && (l.kind == Kind.PTR || r.kind == Kind.PTR)) {
                        // pointer arithmetic: p + n, p - n (n bytes), p - q (bytes)
                        if (l.kind == Kind.PTR && r.kind == Kind.PTR) {
                            if (x.op.equals("+")) throw new CompileError(x.line, "two pointers cannot be added");
                            x.operandType = Type.PTR;
                            return Type.bin(63);
                        }
                        if (r.kind == Kind.PTR) {
                            if (x.op.equals("-")) throw new CompileError(x.line, "a pointer cannot be subtracted from a number");
                        }
                        needInteger(l.kind == Kind.PTR ? r : l, x.line, "pointer offset");
                        x.operandType = Type.PTR;
                        return Type.PTR;
                    }
                    Type t = TypeRules.arith(x.op, TypeRules.arithOperand(l, x.line), TypeRules.arithOperand(r, x.line));
                    x.operandType = t;
                    return t;
                }
                case "=":
                case "^=":
                case "<":
                case ">":
                case "<=":
                case ">=":
                    if ((l.ord() != null || r.ord() != null) && l.ord() != r.ord() && !x.internal)
                        throw new CompileError(x.line, "an ORDINAL " + (l.ord() != null ? l.ord().name : r.ord().name)
                                + " can be compared only with another of the same ORDINAL");
                    x.operandType = TypeRules.compare(l, r, x.line);
                    if (x.operandType.kind == Kind.PTR && !x.op.equals("=") && !x.op.equals("^="))
                        throw new CompileError(x.line, "pointers can only be compared with = and ^=");
                    if (x.operandType.kind == Kind.JOBJ && !x.op.equals("=") && !x.op.equals("^="))
                        throw new CompileError(x.line, "HANDLE JAVA values can only be compared with = and ^= (the same object, or not);"
                                + " call compareTo or equals to compare their contents");
                    if (x.operandType.kind == Kind.CPLX && !x.op.equals("=") && !x.op.equals("^="))
                        throw new CompileError(x.line, "complex values can only be compared with = and ^= (compare ABS(z) or REAL(z))");
                    return Type.BOOL;
                case "&":
                case "|":
                case "^":
                    if (l.kind == Kind.VOID || r.kind == Kind.VOID) throw new CompileError(x.line, "operand has no value");
                    if (!l.isData() || !r.isData() || l.kind == Kind.CPLX || r.kind == Kind.CPLX)
                        throw new CompileError(x.line, "'" + x.op + "' cannot be applied to a " + (l.isData() && l.kind != Kind.CPLX ? r : l));
                    if (l.kind == Kind.BIT && r.kind == Kind.BIT) {
                        x.operandType = Type.bit(Math.max(l.len, r.len));
                    } else if (!l.isBitLike() || !r.isBitLike()) {
                        // a number or a character string: each operand becomes a bit string (as BIT(x) gives), and the
                        // operation is on their bits: 3241 & 2048 is '0000100000000000'B
                        x.lBits = bitsOf(l);
                        x.rBits = bitsOf(r);
                        x.operandType = x.lBits.len < 0 || x.rBits.len < 0 ? Type.bit(-1) : Type.bit(Math.max(x.lBits.len, x.rBits.len));
                    } else {
                        x.operandType = Type.BOOL;
                    }
                    return x.operandType;
                case "||":
                    if (l.kind == Kind.VOID || r.kind == Kind.VOID) throw new CompileError(x.line, "operand has no value");
                    // a Java object is concatenated as its toString()
                    if (!(l.isData() || l.kind == Kind.JOBJ) || !(r.isData() || r.kind == Kind.JOBJ))
                        throw new CompileError(x.line, "'||' cannot be applied to a " + (l.isData() || l.kind == Kind.JOBJ ? r : l));
                    if (l.isBitLike() && r.isBitLike()) x.operandType = Type.bit(l.len + r.len);
                    else x.operandType = Type.CHARVAR;
                    return x.operandType;
                default:
                    throw new CompileError(x.line, "internal: unknown operator " + x.op);
            }
        }
        throw new CompileError(e.line, "internal: unknown expression");
    }

    /** the bit string a value of type t becomes, as BIT(x) with no length gives (length -1: as long as needed) */
    static Type bitsOf(Type t) {
        if (t.kind == Kind.BIN) return Type.bit(t.decimalBase ? Math.min(63, (int) Math.ceil(t.prec * 3.32)) : t.prec);
        if (t.kind == Kind.DEC) return Type.bit(Math.min(63, (int) Math.ceil(Math.max(1, t.prec - Math.max(0, t.scale)) * 3.32)));
        if (t.kind == Kind.BOOL) return Type.bit(1);
        if (t.kind == Kind.BIT) return t;
        return Type.bit(-1);
    }

    static Type literalType(String text, int line) {
        int hash = text.indexOf('#');
        if (hash >= 0) {
            // 1011B, 'FF'XN: value#S<precision>; 'FF'XU: value#U<precision>; 10.1B: value#B<p>,<q>
            if (text.charAt(hash + 1) == 'B') {
                String[] pq = text.substring(hash + 2).split(",");
                return Type.binScaled(Integer.parseInt(pq[0]), Integer.parseInt(pq[1]));
            }
            int p = Integer.parseInt(text.substring(hash + 2));
            return text.charAt(hash + 1) == 'U' ? Type.binUnsigned(p) : Type.bin(Math.max(1, p));
        }
        if (text.endsWith("I")) return Type.cplxOf(literalType(text.substring(0, text.length() - 1), line));
        if (text.contains("E")) {
            String mant = text.substring(0, text.indexOf('E')).replace(".", "");
            String digits = mant.replaceFirst("^0+(?=\\d)", "");
            return Type.flt(Math.max(1, Math.min(17, digits.length())));
        }
        int dot = text.indexOf('.');
        if (dot >= 0) {
            int q = text.length() - dot - 1;
            int p = text.length() - 1;
            if (q == 0) return Type.fixedDec(Math.max(1, p));
            if (p > 31) throw new CompileError(line, "decimal constant has too many digits");
            return Type.dec(Math.max(p, 1), q);
        }
        if (text.length() > 18) {
            if (text.length() > 31) throw new CompileError(line, "constant " + text + " is too large");
            return Type.dec(text.length(), 0);
        }
        return Type.fixedDec(text.length());
    }

    /** the context being resolved (for H=>M in lookup) */
    private Ctx curCtx;

    /** the variable a reference names, before any rewriting (null if it names none) */
    /** A = XA, BY DIMACROSS(J): the DIMACROSS structures among the operands are subscripted with (J) */
    private void byDimacross(AssignStmt as, Block b) {
        int n = 0;
        List<Expr> ops = new ArrayList<>(as.targets);
        ops.add(as.value);
        for (Expr e : ops) {
            if (!(e instanceof Ref)) continue;
            Ref r = (Ref) e;
            Var v = lookupVar(r, b);
            if (v == null || !(v.dimacross || v.root != null && v.root.dimacross)) continue;
            if (r.args != null) throw new CompileError(as.line, "with BY DIMACROSS, " + r.fullName() + " takes no subscripts: the DIMACROSS index is its subscript");
            r.args = new ArrayList<>(List.of(copyExpr(as.byDimacross)));
            n++;
        }
        if (n == 0) throw new CompileError(as.line, "BY DIMACROSS: neither side is a DIMACROSS structure");
    }

    /** a reference to an OFFSET declared with LOCATES: resolved; the hidden variable of its LOCATES */
    private Var locatesOf(Expr x, Block b, Ctx ctx, String fn, int line) {
        if (!(x instanceof Ref)) throw new CompileError(line, fn + " needs an OFFSET declared with LOCATES");
        Ref probe = (Ref) copyExpr(x);
        resolveExpr(probe, b, ctx, false);
        Var v = probe.var;
        if (v == null || v.locatesName == null || probe.kind == RefKind.ARRAY)
            throw new CompileError(line, fn + " needs one OFFSET declared with LOCATES (not " + ((Ref) x).fullName() + ")");
        return v;
    }

    /** LOCVAL(x [, a]): x -> the hidden BASED variable of x's LOCATES attributes */
    private void locval(Ref r, Block b, Ctx ctx) {
        if (r.args == null || r.args.isEmpty() || r.args.size() > 2) throw new CompileError(r.line, "LOCVAL takes an OFFSET and an optional AREA");
        Expr x = r.args.get(0);
        Var v = locatesOf(x, b, ctx, "LOCVAL", r.line);
        if (r.args.size() > 1) {
            Type at = resolveExpr(r.args.get(1), b, ctx, false);
            if (at.kind != Kind.AREA) throw new CompileError(r.line, "the second argument of LOCVAL must be an AREA");
        }
        r.names.clear();
        r.names.add(v.locatesName);
        r.args = null;
        r.qualifier = x;
        r.defaultQual = false;
    }

    /** CALL LOCNEWSPACE(x [, a]): ALLOCATE hidden IN(a) SET(x); CALL LOCNEWVALUE(v, x [, a]): that, then LOCVAL(x) = v */
    private void locNew(CallStmt c, Block b, Ctx ctx) {
        Ref t = c.target;
        String fn = t.names.get(0);
        boolean value = fn.equals("LOCNEWVALUE");
        List<Expr> a = t.args == null ? List.of() : t.args;
        int first = value ? 1 : 0;
        if (a.size() < first + 1 || a.size() > first + 2)
            throw new CompileError(c.line, fn + (value ? " takes a value, an OFFSET and an optional AREA" : " takes an OFFSET and an optional AREA"));
        Expr x = a.get(first);
        Var v = locatesOf(x, b, ctx, fn, c.line);
        Expr area = a.size() > first + 1 ? a.get(first + 1) : v.offsetArea != null ? copyExpr(v.offsetArea) : null;
        if (area == null)
            throw new CompileError(c.line, fn + ": give the AREA, since " + v.qual + " is declared OFFSET without one");
        AllocateStmt al = new AllocateStmt();
        al.line = c.line;
        AllocItem it = new AllocItem();
        it.line = c.line;
        it.target = new Ref(new ArrayList<>(List.of(v.locatesName)), null);
        it.target.line = c.line;
        it.in = area;
        if (!(x instanceof Ref)) throw new CompileError(c.line, fn + " needs an OFFSET variable");
        it.set = (Ref) copyExpr(x);
        al.items.add(it);
        c.replacement = new ArrayList<>(List.of(al));
        if (value) {
            Ref lv = new Ref(new ArrayList<>(List.of("LOCVAL")), new ArrayList<>(List.of(copyExpr(x))));
            lv.line = c.line;
            AssignStmt as = new AssignStmt(new ArrayList<>(List.of(lv)), a.get(0));
            as.line = c.line;
            c.replacement.add(as);
        }
        resolveStmts(c.replacement, b, ctx);
    }

    Var lookupVar(Ref r, Block b) {
        Object o = lookup(r, b);
        return o instanceof Var ? (Var) o : null;
    }

    private Object lookup(Ref r, Block b) {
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

    /**
     * PL/I partial qualification: the names written are some of the qualifying names, in order,
     * ending with the item's own (A.C for A.B.C)
     */
    static boolean qualMatches(String qual, List<String> names) {
        String[] q = qual.split("\\.");
        int j = names.size() - 1;
        if (!q[q.length - 1].equals(names.get(j))) return false;
        j--;
        for (int i = q.length - 2; i >= 0 && j >= 0; i--) if (q[i].equals(names.get(j))) j--;
        return j < 0;
    }

    private Proc topProc(Ctx ctx) {
        Proc p = ctx.proc();
        while (p.parentProc != null) p = p.parentProc;
        return p;
    }

    private void noteVar(Var v, Ctx ctx, int line) {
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

    private int qualDepth = 0;
    /** resolving the argument of STORAGE: a BASED variable needs no pointer */
    boolean sizeOnly;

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

    /** A fresh copy of an expression tree (for a BASED variable's default pointer, resolved at each use). */
    static Expr copyExpr(Expr e) {
        Expr c;
        if (e instanceof NumLit) c = new NumLit(((NumLit) e).text);
        else if (e instanceof Star) c = new Star();
        else if (e instanceof StrLit) {
            StrLit x = new StrLit(((StrLit) e).value, ((StrLit) e).bit);
            x.wide = ((StrLit) e).wide;
            c = x;
        }
        else if (e instanceof Unary) c = new Unary(((Unary) e).op, copyExpr(((Unary) e).e));
        else if (e instanceof Binary) {
            Binary x = new Binary(((Binary) e).op, copyExpr(((Binary) e).l), copyExpr(((Binary) e).r));
            x.internal = ((Binary) e).internal;
            c = x;
        } else if (e instanceof Ref) {
            Ref r = (Ref) e;
            List<Expr> args = null;
            if (r.args != null) {
                args = new ArrayList<>();
                for (Expr a : r.args) args.add(copyExpr(a));
            }
            Ref x = new Ref(new ArrayList<>(r.names), args);
            if (r.qualifier != null && !r.defaultQual) x.qualifier = copyExpr(r.qualifier);
            x.typeArg = r.typeArg;
            x.viaHandle = r.viaHandle;
            x.parenthesized = r.parenthesized;
            c = x;
        } else throw new CompileError(e.line, "internal: cannot copy expression");
        c.line = e.line;
        return c;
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
            r.type = Builtins.resolve(this, r, b, ctx);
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

    private int definedDepth = 0;

    /** make r refer to n instead (r is held by its parent expression, so it is changed in place) */
    private static void become(Ref r, Ref n) {
        r.names.clear();
        r.names.addAll(n.names);
        r.args = n.args;
        r.qualifier = n.qualifier;
        r.defaultQual = false;
    }

    private static boolean hasISub(Expr e) {
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            if (r.names.size() == 1 && r.names.get(0).matches("\\d+SUB") && r.args == null) return true;
            if (r.args != null) for (Expr a : r.args) if (hasISub(a)) return true;
            return r.qualifier != null && hasISub(r.qualifier);
        }
        if (e instanceof Unary) return hasISub(((Unary) e).e);
        if (e instanceof Binary) return hasISub(((Binary) e).l) || hasISub(((Binary) e).r);
        return false;
    }

    /** a copy of e with each iSUB replaced by (a copy of) the i-th subscript */
    private static Expr substISub(Expr e, List<Expr> subs, Var d) {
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

    private static Expr num(long v, int line) {
        NumLit n = new NumLit(String.valueOf(v));
        n.line = line;
        return n;
    }

    private static Expr bin(String op, Expr a, Expr b) {
        Binary x = new Binary(op, a, b);
        x.line = a.line;
        return x;
    }

    static Long constValue(Expr e) {
        if (e == null) return 1L;
        if (e instanceof NumLit && ((NumLit) e).text.matches("\\d+(#[SU]\\d+)?")) return Long.parseLong(((NumLit) e).text.replaceAll("#.*", ""));
        if (e instanceof Unary && ((Unary) e).op.equals("-")) {
            Long v = constValue(((Unary) e).e);
            return v == null ? null : -v;
        }
        if (e instanceof Unary && ((Unary) e).op.equals("+")) return constValue(((Unary) e).e);
        if (e instanceof Binary) {
            // (200000-7): integer arithmetic on constants
            Binary x = (Binary) e;
            Long l = constValue(x.l), r = constValue(x.r);
            if (l == null || r == null) return null;
            switch (x.op) {
                case "+": return l + r;
                case "-": return l - r;
                case "*": return l * r;
                case "/": return r != 0 && l % r == 0 ? l / r : null;
                default: return null;
            }
        }
        return null;
    }

    /**
     * Rewrite a reference to DEFINED item d as a reference to (part of) its base:
     * simple defining (same attributes) refers to the base itself; iSUB defining substitutes
     * the subscripts; string overlay defining (CHARACTER or BIT, with POSITION) is a SUBSTR.
     */
    private void rewriteDefined(Ref r, Var d, Block b, Ctx ctx) {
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

    private static void addCallee(Ctx ctx, Proc p) {
        if (ctx instanceof Proc) ((Proc) ctx).callees.add(p);
        else ((OnUnit) ctx).callees.add(p);
    }

    /** A call of procedure p, or (via != null) through ENTRY variable via whose signature is p. */
    /** a call of an OPTIONS(JAVA) entry: the arguments, and the Java method that suits them */
    private void resolveJavaCall(Ref r, Proc p, Block b, Ctx ctx, boolean allowVoid) {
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
    private static CompileError callbackHint(CompileError ce, Class<?> cls, String name, List<JavaLink.ArgShape> shapes) {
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
    private Var asIs(Ref r, int ai, String pname, Block b, Ctx ctx) {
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

    private void resolveCall(Ref r, Proc p, Var via, Block b, Ctx ctx, boolean allowVoid) {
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

    // =========================================================== capture analysis

    /** STATIC ENTRY variables with INITIAL(procedure): {Var, Ref}, checked once captures are known */
    private final List<Object[]> staticEntryInits = new ArrayList<>();

    private void computeCaptures() {
        // bounds/INITIAL of procedure-level variables (may add references and implicit variables)
        for (Proc p : procs) {
            if (p.entryImpl != null) continue;
            for (Var v : new ArrayList<>(p.block.vars)) resolveVarDecl(v, p.block, p);
        }
        for (Proc p : procs) p.captured.addAll(p.directFree);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Proc p : procs) {
                for (Proc q : p.callees) {
                    for (Var v : q.captured) {
                        if (v.owner != p && p.captured.add(v)) changed = true;
                    }
                }
            }
        }
        for (Proc p : procs) {
            if (p.parentProc == null && !p.captured.isEmpty())
                throw new CompileError(p.node.line, "internal: top-level procedure captures variables");
        }
        for (Object[] x : staticEntryInits) {
            Var v = (Var) x[0];
            Ref r = (Ref) x[1];
            if (!r.proc.captured.isEmpty()) {
                Var c = r.proc.captured.iterator().next();
                throw new CompileError(r.line, "STATIC " + v.qual + " cannot have INITIAL(" + r.proc.name + "): " + r.proc.name
                        + " uses " + c.qual + " of an enclosing procedure, which does not exist yet when STATIC storage is"
                        + " set up; make " + v.root.qual + " AUTOMATIC, or assign the ENTRY value in a statement");
            }
        }
        for (OnUnit u : onUnits) {
            for (Proc q : u.callees) {
                if (!q.captured.isEmpty())
                    throw new CompileError(u.node.line, "ON-unit calls " + q.name + ", which uses local variables of an"
                            + " enclosing procedure; this is not supported");
            }
        }
    }
}
