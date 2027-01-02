package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The state of the resolver, and the linkage of external procedures: the entries a
 * compilation unit imports and exports.
 */
abstract class ResolverBase {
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

    int nextId = 1;
    int nextLabel = 1;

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
    final Set<String> importKeys = new HashSet<>();
    /** the expression being resolved is in a context that takes an ENTRY value (no call) */
    boolean entryCtx;
    /** the OPTIONS(JAVA) reference being resolved is the target of an assignment (a field pseudovariable) */
    boolean javaAssign;
    /** a Java field may be the target here (an assignment statement, not GET or a DO variable) */
    boolean javaTargetOk;

    static final Object BUILTIN = new Object();

    /** Block in which each ON-unit appeared (needed to resolve its body). */
    final java.util.Map<OnUnit, Block> unitBlocks = new java.util.HashMap<>();


    final List<Object[]> pendingLike = new ArrayList<>();

    /** names in FETCH and RELEASE statements: those procedures are loaded at run time, not linked */
    final Set<String> fetchNames = new HashSet<>();


    int nextUnion = 1;

    final java.util.Map<Proc, Set<String>> paramNameSets = new java.util.HashMap<>();

    /** the CHECK prefixes in force: each a list of names (empty: every variable), or null for NOCHECK */
    final java.util.ArrayDeque<List<String>> checkScopes = new java.util.ArrayDeque<>();
    static final List<String> NOCHECK = new ArrayList<>();

    final Set<Var> declResolved = new HashSet<>();

    final List<Var> hiddenIndexes = new ArrayList<>();


    /** built-in functions that take a whole array (they are not applied element by element) */
    static final Set<String> ARRAY_BUILTINS = new HashSet<>(List.of("SUM", "PROD", "ALL", "ANY", "POLY", "LBOUND",
            "HBOUND", "DIM", "DIMENSION", "STRING", "INARRAY", "BINSEARCH", "QUICKSORT", "BINSEARCHX", "QUICKSORTX",
            "ENTRYADDR", "VALIDVALUE", "AVAILABLEAREA", "ALLOCNEXT", "LOCSTG", "INDICATORS", "HBOUNDACROSS", "LBOUNDACROSS", "ADDR", "STORAGE", "STG", "SIZE", "CURRENTSTORAGE", "CSTG", "CURRENTSIZE", "ALLOCATION",
            "ALLOCATED", "ALLOC", "ALLOCN", "UNSPEC", "NULL", "EMPTY", "SYSNULL", "HANDLE", "TYPE", "NEW", "BIND", "PLIRETV",
            "ONCODE", "ONCHAR", "ONSOURCE", "ONLOC", "ONKEY", "ONFILE", "DATAFIELD", "COMPLETION", "STATUS", "PRIORITY",
            "LOCATION", "LOC", "BITLOCATION", "BITLOC", "MAXLENGTH", "ONCOUNT", "ONSUBCODE", "ONWCHAR", "ONWSOURCE",
            "ADDRDATA", "OMITTED", "PRESENT", "JSONGETMEMBER", "JSONGETVALUE", "JSONPUTMEMBER", "JSONPUTVALUE", "XMLCHAR", "PLISAXA", "PLISAXB", "PLISRTA", "PLISRTB", "PLISRTC", "PLISRTD"));
    /** of those, the ones whose first argument is an array that may be the value of an array expression */
    static final Set<String> ARRAY_ARG_BUILTINS = new HashSet<>(List.of("SUM", "PROD", "ALL", "ANY", "POLY", "LBOUND",
            "HBOUND", "DIM", "DIMENSION", "STRING"));

    /** the loop indexes of array expressions in use (those below this are taken by loops containing the one being made) */
    int idxBase = 0;
    final java.util.Map<Ctx, List<Var>> ctxIndexes = new java.util.HashMap<>();
    int nextArrTemp = 1;

    /** IBM's mapping, for the static layoutItem: FLOAT BIN(21) takes 4 bytes */
    static final ThreadLocal<Boolean> MAP_IBM = ThreadLocal.withInitial(() -> false);

    /** ALIGNED (1) or UNALIGNED (2) given by the structures around the member being declared */
    int inhAlign;
    /** IBM's structure mapping (--map=ibm): structures are laid out with ALIGNED items on their boundaries */
    boolean ibmMap;
    /** EBCDIC and HEXADEC, for the main procedure to tell the runtime (see DataOpts.runtime); null for the defaults */
    String dataRuntime;
    /** the source file, and where the preprocessor's lines came from (null if it did not run): SOURCEFILE, SOURCELINE */
    String sourceName;
    Preprocessor.LineMap lineMap;
    /** the name of the PACKAGE, if the source has one: PACKAGENAME */
    String packageName;

    final java.util.Map<Ref, Boolean> arrayLeaves = new java.util.IdentityHashMap<>();

    /** the context being resolved (for H=>M in lookup) */
    Ctx curCtx;

    int qualDepth = 0;
    /** resolving the argument of STORAGE: a BASED variable needs no pointer */
    boolean sizeOnly;

    int definedDepth = 0;


    /** STATIC ENTRY variables with INITIAL(procedure): {Var, Ref}, checked once captures are known */
    final List<Object[]> staticEntryInits = new ArrayList<>();

    // ---------------------------------------- the methods of the later parts that earlier ones call

    abstract Temp temp(Type t, Ctx ctx);
    abstract void declareStmt(Stmt s, Block b, Ctx ctx);
    abstract void declareItem(DeclItem it, Block b, Ctx ctx, String prefix, Var root, List<Bound> outer);
    abstract void declareUnion(DeclItem it, Var sv, Block b, Ctx ctx, String qual, Var root, List<Bound> dims, boolean top);
    abstract Set<String> paramNames(Proc p);
    abstract void declareRefer(Var v, Attrs a, DeclItem it, String qual);
    abstract Var referMember(Var v, Ref name, int line);
    abstract Var implicitVar(String name, Block b, Ctx owner, int line);
    abstract Proc entrySig(Attrs a, String name, int line);
    abstract void declareEntry(DeclItem it, Block b);
    abstract Type typeOf(Attrs a, String name, int line);
    abstract void resolveCreation(Var v, List<Bound> dims, Ctx ctx, int line);
    abstract Var hiddenVar(String name, Type t, List<Bound> dims, Ctx ctx, int line);
    abstract void resolveAssign(AssignStmt a, Block b, Ctx ctx);
    abstract void resolveTarget(Ref r, Block b, Ctx ctx);
    abstract void resolveCond(Expr e, Block b, Ctx ctx);
    abstract void resolveLoopHeader(DoStmt d, Block b, Ctx ctx);
    abstract void resolveSelect(SelectStmt s, Block b, Ctx ctx);
    abstract void resolveAllocate(AllocItem it, Block b, Ctx ctx);
    abstract void resolveFree(FreeItem it, Block b, Ctx ctx);
    abstract void resolveWait(WaitStmt w, Block b, Ctx ctx);
    abstract void resolveTaskOptions(CallStmt c, Block b, Ctx ctx);
    abstract void resolveReturn(ReturnStmt r, Block b, Ctx ctx);
    abstract void resolveGoto(GotoStmt g, Block b, Ctx ctx);
    abstract void resolvePut(PutStmt s, Block b, Ctx ctx);
    abstract void resolveGet(GetStmt g, Block b, Ctx ctx);
    abstract void resolveRecord(RecordStmt s, Block b, Ctx ctx);
    abstract void resolveAssert(AssertStmt a, Block b, Ctx ctx);
    abstract void checkEntryValue(Expr e, Proc sig, int line, String where);
    abstract Type resolveExpr(Expr e, Block b, Ctx ctx, boolean allowArray);
    abstract void byDimacross(AssignStmt as, Block b);
    abstract void locNew(CallStmt c, Block b, Ctx ctx);
    abstract Object lookup(Ref r, Block b);
    abstract Proc topProc(Ctx ctx);
    abstract void noteVar(Var v, Ctx ctx, int line);
    abstract void resolveRef(Ref r, Block b, Ctx ctx, boolean allowArray, boolean allowVoid);
    abstract void resolveQualifier(Ref r, Var v, Block b, Ctx ctx);
    abstract void resolveRef(Ref r, Block b, Ctx ctx, boolean allowArray, boolean allowVoid, boolean allowStruct);
    abstract void resolveCall(Ref r, Proc p, Var via, Block b, Ctx ctx, boolean allowVoid);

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
    void descLeaves(DeclItem it, List<Var> out, int outerDims) {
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
    void checkStructArg(Ref a, Var param, String pname, int i, int line) {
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
    void noteImport(Proc p, List<Var> ps, int line) {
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

    static void needInteger(Type t, int line, String what) {
        if (!t.isNumeric() && t.kind != Kind.BOOL && t.kind != Kind.BIT && t.kind != Kind.CHAR)
            throw new CompileError(line, what + " must be numeric");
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

    static boolean hasISub(Expr e) {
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

    static Expr num(long v, int line) {
        NumLit n = new NumLit(String.valueOf(v));
        n.line = line;
        return n;
    }

    static Expr bin(String op, Expr a, Expr b) {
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
}
