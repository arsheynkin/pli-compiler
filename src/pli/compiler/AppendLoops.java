package pli.compiler;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.Var;

/**
 * Finds loops that build a string by appending to it, as in {@code DO ...; S = S || x; END;}.
 *
 * <p>A CHAR VARYING value is a Java String, so each such append copies all of S: n appends
 * take time n squared. In a loop found here the code generator keeps S in a StringBuilder
 * instead, and stores it back into S when the loop ends, however it ends. That is only right
 * when nothing can read S while the loop runs, so a loop is taken only when:
 *
 * <ul>
 * <li>S is a scalar CHAR VARYING with storage of its own (AUTOMATIC, or the MAIN procedure's),
 *     not a parameter, STATIC, CONTROLLED, BASED, DEFINED, EXTERNAL, a structure member, or
 *     CHECKed; no other variable is DEFINED on it; its address is never taken; it is never
 *     passed to a procedure or Java method (which could keep its address);
 * <li>S is used only in the block that declares it: not in a nested procedure, BEGIN block or
 *     ON-unit, so no procedure the loop calls and no ON-unit can see it;
 * <li>in the loop, S is used only in statements {@code S = S || e;} (e not using S), and not in
 *     the loop's own WHILE, UNTIL, TO or BY;
 * <li>the loop has no GO TO and no ENTRY, and no statement in it can be reached by a GO TO from
 *     outside it; its LEAVE and ITERATE statements stay in it.
 * </ul>
 *
 * The syntax tree is searched for uses of S by reflection over every field of every node, so
 * that no kind of statement or expression can be missed.
 */
final class AppendLoops {
    /** the loops found: for each, the variables appended to (with one reference to each) */
    final Map<DoStmt, List<Ref>> loops = new IdentityHashMap<>();
    /** the append statements in those loops: the variable each appends to */
    final Map<AssignStmt, Var> appends = new IdentityHashMap<>();

    /** a use of a variable: the block (ProcStmt, BeginStmt or OnStmt) it is in */
    private final Map<Var, Set<Node>> useBlocks = new HashMap<>();
    /** variables whose address is taken or that are passed by reference */
    private final Set<Var> aliased = new HashSet<>();
    /** labels that GO TO statements name, or that are used as values */
    private final Set<String> jumpTargets = new HashSet<>();

    static AppendLoops find(Resolver res) {
        AppendLoops a = new AppendLoops();
        try {
            a.run(res);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // an analysis that fails leaves the program as it is: no loop is changed
            a.loops.clear();
            a.appends.clear();
        }
        return a;
    }

    private void run(Resolver res) throws ReflectiveOperationException {
        List<Node> roots = new ArrayList<>();
        for (Symbols.Proc p : res.procs) if (p.node != null) roots.add(p.node);
        for (Symbols.OnUnit u : res.onUnits) if (u.node != null) roots.add(u.node);
        for (Node r : roots) scan(r, r, new IdentityHashMap<>());

        Set<Var> excluded = new HashSet<>(aliased);
        for (Var v : res.allVars) {
            // a variable DEFINED on S reads S's storage
            if (v.definedBase != null) excluded.addAll(varsIn(v.definedBase));
            if (v.position != null) excluded.addAll(varsIn(v.position));
        }
        for (Symbols.Proc p : res.procs) excluded.addAll(p.captured);

        for (Node r : roots) {
            if (r instanceof ProcStmt && ((ProcStmt) r).sym != null)
                searchBlock(r, ((ProcStmt) r).body, ((ProcStmt) r).sym.block, excluded);
        }
        for (Node b : beginBlocks) searchBlock(b, ((BeginStmt) b).body, ((BeginStmt) b).block, excluded);
    }

    private final List<Node> beginBlocks = new ArrayList<>();

    /** in the statements of one block (not of the blocks inside it), the loops to change */
    private void searchBlock(Node blockNode, List<Stmt> body, Symbols.Block block, Set<Var> excluded)
            throws ReflectiveOperationException {
        if (block == null) return;
        List<Var> cands = new ArrayList<>();
        for (Var v : block.vars) {
            if (!candidate(v) || excluded.contains(v)) continue;
            Set<Node> blocks = useBlocks.get(v);
            if (blocks == null || blocks.size() != 1 || !blocks.contains(blockNode)) continue;
            cands.add(v);
        }
        if (cands.isEmpty()) return;
        for (Stmt s : body) searchStmt(s, cands);
    }

    private void searchStmt(Stmt s, List<Var> cands) throws ReflectiveOperationException {
        if (s == null || s instanceof ProcStmt || s instanceof BeginStmt || s instanceof OnStmt) return;
        if (s instanceof IfStmt) {
            searchStmt(((IfStmt) s).then, cands);
            searchStmt(((IfStmt) s).otherwise, cands);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) searchStmt(w.body, cands);
            searchStmt(((SelectStmt) s).otherwise, cands);
        } else if (s instanceof DoStmt) {
            DoStmt d = (DoStmt) s;
            List<Var> rest = new ArrayList<>();
            if (d.iterative && closed(d)) {
                List<Ref> taken = new ArrayList<>();
                for (Var v : cands) {
                    List<AssignStmt> as = new ArrayList<>();
                    Ref one = appendsOnly(d, v, as);
                    if (one != null) {
                        taken.add(one);
                        for (AssignStmt a : as) appends.put(a, v);
                    } else {
                        rest.add(v);
                    }
                }
                if (!taken.isEmpty()) loops.put(d, taken);
            } else {
                rest.addAll(cands);
            }
            if (!rest.isEmpty()) for (Stmt b : d.body) searchStmt(b, rest);
        }
    }

    static boolean candidate(Var v) {
        Type t = v.type;
        return t != null && t.kind == Type.Kind.CHAR && t.varying && t.len > 0 && t.pic == null
                && (t.flags & (Type.UCHAR | Type.WIDE | Type.GRAPHIC)) == 0
                && !v.param && !v.isStatic && !v.controlled && !v.based && !v.structure && !v.external
                && !v.isDefined() && !v.checked && !v.arrTemp && !v.fileConst && v.dims == null
                && (v.root == null || v.root == v) && v.autoLen == null && v.lenExpr == null
                && v.javaName != null && v.optional == false;
    }

    /** the loop has no GO TO or ENTRY, no statement a GO TO can reach, and no LEAVE out of it */
    private boolean closed(DoStmt d) {
        Set<String> inside = new HashSet<>(d.labels);
        boolean[] ok = {true};
        forStmts(d.body, s -> {
            for (String l : s.labels) {
                inside.add(l);
                if (jumpTargets.contains(l)) ok[0] = false;
            }
            if (s instanceof GotoStmt || s instanceof EntryStmt) ok[0] = false;
        });
        forStmts(d.body, s -> {
            if (s instanceof LeaveStmt && ((LeaveStmt) s).target != null && !inside.contains(((LeaveStmt) s).target))
                ok[0] = false;
        });
        return ok[0];
    }

    /** the statements in the list, and the statements inside them, other than those of other blocks */
    private static void forStmts(List<Stmt> l, java.util.function.Consumer<Stmt> f) {
        for (Stmt s : l) forStmt(s, f);
    }

    private static void forStmt(Stmt s, java.util.function.Consumer<Stmt> f) {
        if (s == null) return;
        f.accept(s);
        if (s instanceof IfStmt) {
            forStmt(((IfStmt) s).then, f);
            forStmt(((IfStmt) s).otherwise, f);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) forStmt(w.body, f);
            forStmt(((SelectStmt) s).otherwise, f);
        } else if (s instanceof DoStmt) {
            forStmts(((DoStmt) s).body, f);
        } else if (s instanceof BeginStmt) {
            forStmts(((BeginStmt) s).body, f);
        } else if (s instanceof OnStmt) {
            forStmt(((OnStmt) s).body, f);
        }
    }

    /**
     * If every use of v in loop d is in an append to v, and there is one, the appends (into as)
     * and a reference to v; otherwise null.
     */
    private Ref appendsOnly(DoStmt d, Var v, List<AssignStmt> as) throws ReflectiveOperationException {
        int[] uses = {0};
        countUses(d, v, uses, new IdentityHashMap<>());
        if (uses[0] == 0) return null;
        Ref[] one = {null};
        forStmts(d.body, s -> {
            Ref t = appendTarget(s, v);
            if (t != null) {
                as.add((AssignStmt) s);
                one[0] = t;
            }
        });
        // each append uses v twice: as the target and as the left operand
        return one[0] != null && uses[0] == 2 * as.size() ? one[0] : null;
    }

    /** s is S = S || e with S the variable v: S (the target); otherwise null */
    private static Ref appendTarget(Stmt s, Var v) {
        if (!(s instanceof AssignStmt)) return null;
        AssignStmt a = (AssignStmt) s;
        if (a.targets.size() != 1 || a.expanded != null || a.byName || a.byDimacross != null
                || (a.checks != null && !a.checks.isEmpty()) || (a.checkConds != null && !a.checkConds.isEmpty()))
            return null;
        if (!(a.value instanceof Binary) || !plain(a.targets.get(0), v)) return null;
        // S || e, or S || e1 || e2 ... (((S || e1) || e2) ...): S is the leftmost operand
        Expr x = a.value;
        while (x instanceof Binary) {
            Binary b = (Binary) x;
            if (!catOp(b)) return null;
            x = b.l;
        }
        return plain(x, v) ? (Ref) a.targets.get(0) : null;
    }

    /** a || that makes a CHARACTER string */
    static boolean catOp(Binary b) {
        return b.op.equals("||") && !b.internal && b.operandType != null && b.operandType.kind == Type.Kind.CHAR
                && b.operandType.flags == 0 && b.operandType.pic == null;
    }

    /** the operands appended by S = S || e1 || e2 ...: e1, e2, ... in order */
    static List<Expr> appended(Expr value) {
        List<Expr> l = new ArrayList<>();
        Expr x = value;
        while (x instanceof Binary) {
            l.add(0, ((Binary) x).r);
            x = ((Binary) x).l;
        }
        return l;
    }

    private static boolean plain(Expr e, Var v) {
        if (!(e instanceof Ref)) return false;
        Ref r = (Ref) e;
        return r.var == v && r.kind == RefKind.SCALAR && r.args == null && r.qualifier == null && r.jmethod == null;
    }

    // ------------------------------------------------------------ the reflective walk

    private static final Map<Class<?>, List<Field>> FIELDS = new HashMap<>();

    private static List<Field> fields(Class<?> c) {
        return FIELDS.computeIfAbsent(c, k -> {
            List<Field> l = new ArrayList<>();
            for (Class<?> x = k; x != null && x.getName().startsWith("pli.compiler.Ast$"); x = x.getSuperclass()) {
                for (Field f : x.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
                    f.setAccessible(true);
                    l.add(f);
                }
            }
            return l;
        });
    }

    private static boolean astClass(Object o) {
        return !(o instanceof Enum) && o.getClass().getName().startsWith("pli.compiler.Ast$");
    }

    /** record every use of a variable under o, in block blk */
    private void scan(Object o, Node blk, IdentityHashMap<Object, Boolean> path) throws ReflectiveOperationException {
        if (o == null) return;
        if (o instanceof List) {
            for (Object e : (List<?>) o) scan(e, blk, path);
            return;
        }
        if (o instanceof Object[]) {
            for (Object e : (Object[]) o) scan(e, blk, path);
            return;
        }
        if (!astClass(o) || path.containsKey(o)) return;
        path.put(o, Boolean.TRUE);
        if (o instanceof ProcStmt || o instanceof BeginStmt || o instanceof OnStmt) {
            blk = (Node) o;
            if (o instanceof BeginStmt && !beginBlocks.contains(o)) beginBlocks.add((Node) o);
        }
        if (o instanceof GotoStmt && ((GotoStmt) o).target != null) jumpTargets.add(((GotoStmt) o).target);
        if (o instanceof GotoStmt && ((GotoStmt) o).targetExpr != null) jumpTargets.addAll(labelNames(((GotoStmt) o).targetExpr));
        if (o instanceof Ref) {
            Ref r = (Ref) o;
            if (r.kind == RefKind.LABEL || (r.kind == null && r.var == null)) jumpTargets.add(r.fullName());
            if (r.var != null) useBlocks.computeIfAbsent(r.var, k -> new HashSet<>()).add(blk);
            boolean byRef = r.kind == RefKind.CALL || r.kind == RefKind.ENTRYVAL || r.jmethod != null || r.proc != null
                    || (r.kind == RefKind.BUILTIN && r.builtin != null && !VALUE_BUILTINS.contains(r.builtin));
            if (byRef) {
                for (List<Expr> l : List.of(nz(r.args), nz(r.vargs), nz(r.args2)))
                    for (Expr a : l)
                        if (a instanceof Ref && ((Ref) a).var != null) aliased.add(((Ref) a).var);
            }
        }
        for (Field f : fields(o.getClass())) scan(f.get(o), blk, path);
        path.remove(o);
    }

    private static List<Expr> nz(List<Expr> l) { return l == null ? List.of() : l; }

    /** names of labels inside e (GO TO L(I)) */
    private static Set<String> labelNames(Expr e) {
        Set<String> s = new HashSet<>();
        if (e instanceof Ref) s.add(((Ref) e).fullName());
        return s;
    }

    /**
     * Built-in functions that only read the value of a variable given to them. A variable given
     * to any other built-in (ADDR, a pseudovariable, ...) is not changed into a StringBuilder.
     */
    private static final Set<String> VALUE_BUILTINS = Set.of(
            "LENGTH", "MAXLENGTH", "SUBSTR", "INDEX", "SEARCH", "SEARCHR", "VERIFY", "VERIFYR", "TRIM",
            "LEFT", "RIGHT", "CENTER", "CENTRE", "REVERSE", "TRANSLATE", "UPPERCASE", "LOWERCASE",
            "COPY", "REPEAT", "TALLY", "COLLAPSE", "HEX", "CHAR", "BIT", "BINARY", "DECIMAL", "FIXED",
            "FLOAT", "ISIGNED", "IUNSIGNED", "SIGNED", "UNSIGNED", "INDEXR", "REPLACE", "SCRUBOUT",
            "CHARVAL", "RANK", "MIN", "MAX", "VALID", "STRING", "SIZE", "STORAGE",
            "CURRENTSIZE", "CURRENTSTORAGE", "LOWER2", "RAISE2");

    /** the variables used in e */
    private static Set<Var> varsIn(Object e) throws ReflectiveOperationException {
        Set<Var> s = new HashSet<>();
        collect(e, s, new IdentityHashMap<>());
        return s;
    }

    private static void collect(Object o, Set<Var> out, IdentityHashMap<Object, Boolean> path) throws ReflectiveOperationException {
        if (o == null) return;
        if (o instanceof List) {
            for (Object e : (List<?>) o) collect(e, out, path);
            return;
        }
        if (!astClass(o) || path.containsKey(o)) return;
        path.put(o, Boolean.TRUE);
        if (o instanceof Ref && ((Ref) o).var != null) out.add(((Ref) o).var);
        for (Field f : fields(o.getClass())) collect(f.get(o), out, path);
        path.remove(o);
    }

    /** count the uses of v under o */
    private static void countUses(Object o, Var v, int[] n, IdentityHashMap<Object, Boolean> path) throws ReflectiveOperationException {
        if (o == null) return;
        if (o instanceof List) {
            for (Object e : (List<?>) o) countUses(e, v, n, path);
            return;
        }
        if (o instanceof Object[]) {
            for (Object e : (Object[]) o) countUses(e, v, n, path);
            return;
        }
        if (!astClass(o) || path.containsKey(o)) return;
        path.put(o, Boolean.TRUE);
        if (o instanceof Ref && ((Ref) o).var == v) n[0]++;
        for (Field f : fields(o.getClass())) countUses(f.get(o), v, n, path);
        path.remove(o);
    }
}
