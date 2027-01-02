package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * The state of the code generator for one JVM method, and its basic parts: where
 * variables are stored, byte layouts of overlays, temporaries and conversions.
 */
abstract class GenBase {
    final Resolver res;
    final String cls;
    final ClassFile cf;
    final boolean anyBased;
    /** loops that append to a string, kept in a StringBuilder while they run */
    final AppendLoops appendLoops;

    final Ctx ctx;
    final Code code;
    /** the line last recorded with track(), to record again after a call returns */
    int trackedLine;
    /** the local of each variable held in one; in order, so the LocalVariableTable is the same on every run */
    final Map<Var, Integer> slots = new LinkedHashMap<>();
    final Map<String, Label> labels = new HashMap<>();
    final Map<Var, String> descs = new HashMap<>();
    final Deque<Loop> loops = new ArrayDeque<>();
    /** in a loop of AppendLoops: the local holding each string's StringBuilder */
    final Map<Var, Integer> builders = new HashMap<>();

    final class Loop {
        List<String> names;
        Label brk, cont;
        boolean iterative;
        /** the BEGIN blocks that keep ON-units entered when the loop started (see activeUnitBlocks) */
        int blockDepth = activeUnitBlocks.size();
    }

    final Map<EntryStmt, Label> entryLabels = new HashMap<>();

    /** the local holding the caller's ON-units (see RT.unitsEnter); -1: this block sets none */
    int unitsSlot = -1;
    /** a procedure whose last parameter is LIST: the local holding VARGLIST() */
    int varglistSlot = -1;

    /** the BEGIN blocks of this method that keep ON-units: the local holding those they were entered with (null while not running) */
    final Map<Block, Integer> blockUnitSlots = new LinkedHashMap<>();
    /** of those, the ones the code being generated is in, outermost first */
    final List<Block> activeUnitBlocks = new ArrayList<>();
    /** each label of this method: the BEGIN blocks it is in */
    final Map<String, Set<Block>> labelBlocks = new HashMap<>();

    /** set just before pushing storage that may be an omitted OPTIONAL parameter (null) without an error */
    boolean omitOk;


    interface Gen {
        void gen();
    }

    /** the conditions disabled (pli.runtime.Conds bits) for the statement being generated */
    int curMask = pli.runtime.Conds.DEFAULT;

    GenBase(CodeGen g, Ctx ctx, Code code) {
        this.res = g.res;
        this.cls = g.cls;
        this.cf = g.cf;
        this.anyBased = g.anyBased;
        this.appendLoops = g.appendLoops;
        this.ctx = ctx;
        this.code = code;
    }

    // ---------------------------------------- the methods of the later parts that earlier ones call

    abstract Label entryLabel(EntryStmt e);
    abstract void create(Var v);
    abstract void create(Var v, List<Bound> dims, Expr charLen);
    abstract void pushDefault(Type t);
    abstract void makeCell(Type t);
    abstract void genExpr(Expr e);
    abstract void convertJava(Type from, Type to);
    abstract void bj(String name, String desc);
    abstract void genCall(Ref r);
    abstract void genEntryValue(Proc p, int line);
    abstract void bi(String name, String desc);
    abstract void genWindow(List<Expr> a, int i);
    abstract void bx(String name, String desc);
    abstract void bp(String name, String desc);
    abstract void unspecOf(Type t, int line);
    abstract void fromBits(Type t, int line);
    abstract void unspecStruct(Ref x);
    abstract void genBuiltin(Ref r);
    abstract int elementBytes(String mapped);
    abstract void genStorageSize(Expr e);
    abstract void genStore(Ref t, Gen vg, Type vt);
    abstract boolean enabled(int cond);
    abstract void genStmt(Stmt s);
    abstract void track(int line);
    abstract void genNewRec(Var v, List<Bound> dims, Expr charLen, int line);
    abstract void genIf(IfStmt s);
    abstract void genDo(DoStmt d);
    abstract void genAppend(AssignStmt a, Var v);
    abstract void genLeave(LeaveStmt l);
    abstract void genSelect(SelectStmt s);
    abstract void genReturn(ReturnStmt r);
    abstract void genPut(PutStmt s);
    abstract void genGet(GetStmt g);

    CompileError err(int line, String msg) {
        return new CompileError(line, msg);
    }

    /** with this unit's storage for EXTERNAL v on the stack: the program's shared storage for it */
    void external(Var v, String storageClass) {
        code.sconst(v.qual);
        code.sconst(extSig(v));
        bi("external", "(" + OBJ + S + S + ")" + OBJ);
        code.checkcast(storageClass);
    }

    // ----------------------------------------------------- storage

    /** a variable an inner procedure uses, as passed to it: its storage (the Ctl of a CONTROLLED parameter) */
    void pushCaptured(Var c, int line) {
        if (c.controlled && c.param) pushCtl(c, line);
        else {
            omitOk = true; // an omitted OPTIONAL parameter is passed on as it is (null)
            pushStorage(c, line);
        }
    }

    /** an OPTIONAL parameter passed on, as a whole, for an OPTIONAL parameter: it may be omitted (null) there too */
    boolean passOn(Var param, Expr a) {
        if (!param.optional || !(a instanceof Ref)) return false;
        Ref ar = (Ref) a;
        return ar.var != null && ar.var.optional && ar.var.param && ar.args == null && ar.qualifier == null && !ar.var.based;
    }

    /** the Ctl (stack of generations) of CONTROLLED v: its static field, or a CONTROLLED parameter's argument */
    void pushCtl(Var v, int line) {
        if (v.param) {
            Integer s = slots.get(v);
            if (s == null) throw err(line, "internal: CONTROLLED parameter " + v.qual + " is not accessible here");
            code.aload(s);
            return;
        }
        code.getstatic(cls, v.javaName, v.fieldDesc());
    }

    void pushStorage(Var v, int line) {
        if (v.based) throw err(line, "internal: BASED variable " + v.qual + " used without its pointer");
        if (v.controlled) {
            pushCtl(v, line);
            code.invokevirtual("pli/runtime/Ctl", "top", "()Ljava/lang/Object;");
            code.checkcast(v.storageClass());
            return;
        }
        if (v.isField) {
            code.getstatic(cls, v.javaName, v.storageDesc());
            return;
        }
        Integer s = slots.get(v);
        if (s == null) throw err(line, "internal: variable " + v.qual + " is not accessible here");
        code.aload(s);
        boolean ok = omitOk;
        omitOk = false;
        if (v.optional && v.param && !ok) {
            // an OPTIONAL parameter used: ERROR if its argument was omitted
            code.sconst(v.structOf != null ? v.structOf.qual : v.qual);
            bi("given", "(" + OBJ + S + ")" + OBJ);
            code.checkcast(v.storageClass());
        }
    }

    /** Push the storage (cell or PArr) that a variable reference designates. */
    void storage(Ref r) {
        Var v = r.var;
        if (r.arrFill != null) {
            // a temporary array for an array expression: make it, and compute its elements
            create(v);
            if (v.isField) code.putstatic(cls, v.javaName, v.storageDesc());
            else code.astore(slots.get(v));
            int saved = code.floor;
            code.floor = code.depth();
            try {
                genStmt(r.arrFill);
            } finally {
                code.floor = saved;
            }
        }
        if (!v.based) {
            pushStorage(v, r.line);
            return;
        }
        genExpr(r.qualifier);
        memberOf(v, r);
    }

    /** with the pointer on the stack: the storage of based v in the allocation it refers to */
    void memberOf(Var v, Ref r) {
        code.iconst(v.recIndex);
        code.classConst(v.storageClass());
        code.sconst(v.qual);
        if (pushDesc(v, r)) {
            bp("memberV", "(" + OBJ + "ILjava/lang/Class;" + S + S + ")" + OBJ);
        } else {
            code.invokestatic(RT, "member", "(Ljava/lang/Object;ILjava/lang/Class;" + S + ")Ljava/lang/Object;");
        }
        code.checkcast(v.storageClass());
    }

    // ---------------------------------------------- byte layouts (overlays)

    /** the record layout item of a value of type t, or null if it has none (it cannot be overlaid) */
    String itemOf(Type t) {
        if ((t.kind == Kind.CHAR || t.kind == Kind.BIT) && t.len < 0) return null;
        try {
            return Resolver.layoutItem(t, "", 0);
        } catch (CompileError e) {
            return null;
        }
    }

    /** the items of a variable's elementary items, joined; null if any has none */
    String itemsOf(List<Var> leaves) {
        StringBuilder sb = new StringBuilder();
        for (Var l : leaves) {
            String it = itemOf(l.type);
            if (it == null || l.lenExpr != null) return null;
            if (sb.length() > 0) sb.append(',');
            sb.append(it);
        }
        return sb.toString();
    }

    /** the byte layout of an allocation of based root v (Rec.layout), or null */
    String recLayout(Var v) {
        String mapped = res.mappedLayout(v);
        if (mapped != null) return mapped;
        String items = itemsOf(v.leaves);
        if (items == null) return null;
        return v.structure && v.dims != null ? "S" + v.dims.size() + "|" + items : items;
    }

    /** elements of the dimensions from dimension from on, if constant; -1 if not */
    long constCount(List<Bound> dims, int from) {
        long n = 1;
        if (dims == null) return 1;
        for (int k = from; k < dims.size(); k++) {
            Bound bd = dims.get(k);
            if (bd.star || bd.hi == null) return -1;
            Integer lo = bd.lo == null ? Integer.valueOf(1) : Builtins.constInt(bd.lo), hi = Builtins.constInt(bd.hi);
            if (lo == null || hi == null) return -1;
            n *= Math.max(hi - lo + 1, 0);
        }
        return n;
    }

    /** the description of based root v that pli.runtime.Views overlays bytes with, or null if it cannot */
    String viewDesc(Var v) {
        Var root = v.root;
        if (!root.based || root.structure && root.dims != null) return null;
        if (descs.containsKey(root)) return descs.get(root);
        StringBuilder sb = new StringBuilder();
        String d = null;
        boolean ok = true;
        for (Var l : root.leaves) {
            String it = itemOf(l.type);
            long n = constCount(l.dims, 0);
            if (it == null || n < 0 || l.lenExpr != null || l.boundRefers != null) {
                ok = false;
                break;
            }
            StringBuilder shape = new StringBuilder();
            if (l.dims != null) for (Bound bd : l.dims) {
                if (shape.length() > 0) shape.append(';');
                shape.append(bd.lo == null ? 1 : Builtins.constInt(bd.lo)).append(':').append(Builtins.constInt(bd.hi));
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(it).append('\t').append(n).append('\t').append(l.type.arrKind()).append('\t').append(shape);
        }
        if (ok) d = sb.toString();
        String mapped = ok ? res.mappedLayout(root) : null;
        if (mapped != null) d += "\u0001" + mapped; // IBM's mapping: where each member is
        descs.put(root, d);
        return d;
    }

    /** push the description Views overlays v's bytes with; false (nothing pushed) if it has none */
    boolean pushDesc(Var v, Ref r) {
        String d = viewDesc(v);
        if (d != null) {
            code.sconst(d);
            return true;
        }
        if (r == null || r.viewLen == null) return false;
        // CHAR(n) or BIT(n) BASED with n an expression: its description, with n as it is now
        code.sconst(v.type.kind == Kind.CHAR ? "C" : "T");
        genAs(r.viewLen, Type.bin(63));
        code.sconst("\t1\t" + v.type.arrKind() + "\t");
        code.invokestatic("pli/runtime/Views", "lenDesc", "(" + S + "J" + S + ")" + S);
        return true;
    }

    boolean hasView(Ref r) {
        Var v = r.var;
        return v.based && (viewDesc(v) != null || r.viewLen != null);
    }

    /** after a store into based v: an overlay temporary (its Java array on the stack) is written back */
    void flushStore(Var v) {
        Label skip = code.label(), done = code.label();
        code.getstatic("pli/runtime/Views", "any", "Z");
        code.jump(IFEQ, skip);
        code.invokestatic("pli/runtime/Views", "flush", "(" + OBJ + ")V");
        code.jump(GOTO, done);
        code.place(skip);
        code.op(POP, -1);
        code.place(done);
    }

    /** after a statement that may store into overlays as a whole */
    void flushAll() {
        if (descs.isEmpty() && !anyBased) return;
        Label skip = code.label();
        code.getstatic("pli/runtime/Views", "any", "Z");
        code.jump(IFEQ, skip);
        code.invokestatic("pli/runtime/Views", "flushAll", "()V");
        code.place(skip);
    }

    /** For a scalar reference: push the Java array holding its value and the index in it. */
    void scalarAddress(Ref r) {
        Var v = r.var;
        if (!v.based) {
            pushStorage(v, r.line);
            code.iconst(0);
            return;
        }
        // a based scalar: the pointer may refer to an element of an array (ADDR(A(3)))
        genExpr(r.qualifier);
        code.op(DUP, 1);
        code.iconst(v.recIndex);
        code.classConst(v.storageClass());
        code.sconst(v.qual);
        boolean d = pushDesc(v, r);
        if (d) {
            bp("memberArrV", "(" + OBJ + "ILjava/lang/Class;" + S + S + ")" + OBJ);
        } else {
            bp("memberArr", "(" + OBJ + "ILjava/lang/Class;" + S + ")" + OBJ);
        }
        code.checkcast(v.storageClass());
        code.op(SWAP, 0);
        code.iconst(v.recIndex);
        if (d) {
            pushDesc(v, r);
            bp("memberIdxV", "(" + OBJ + "I" + S + ")I");
        } else {
            bp("memberIdx", "(" + OBJ + "I)I");
        }
    }

    String dataField(Type t) {
        switch (t.kind) {
            case BIN: return "l";
            case FLT: return "d";
            case DEC: return "b";
            case CPLX: case PTR: case EVENT: case TASK: case AREA: case FILE: case ENTRY: case LABEL: case JOBJ: return "o";
            default: return "s";
        }
    }

    /** For an element reference: push the element vector and the flat index. */
    void elementAddress(Ref r) {
        storage(r);
        code.op(DUP, 1);
        code.getfield(PARR, dataField(r.var.type), r.var.type.cellDesc());
        code.op(SWAP, 0);
        genIndex(r);
    }

    void arrLoad(Type t) {
        switch (t.kind) {
            case BIN: code.op(LALOAD, 0); break;
            case FLT: code.op(DALOAD, 0); break;
            default: code.op(AALOAD, -1);
        }
    }

    /** [arr, idx] on the stack: becomes [arr, arr, idx], so the array is still there after the store */
    void keepArray() {
        code.op(SWAP, 0);
        code.op(DUP_X1, 1);
        code.op(SWAP, 0);
    }

    void arrStore(Type t) {
        switch (t.kind) {
            case BIN: code.op(LASTORE, -4); break;
            case FLT: code.op(DASTORE, -4); break;
            default: code.op(AASTORE, -3);
        }
    }

    /** With the PArr on the stack, push the flat index for the subscripts. */
    void genIndex(Ref r) {
        int n = r.args.size();
        if (n <= 3) {
            for (Expr a : r.args) genAs(a, Type.BIN31);
            String d = "(" + "J".repeat(n) + ")I";
            code.invokevirtual(PARR, "idx" + n, d);
        } else {
            code.iconst(n);
            code.newarray(T_LONG);
            for (int i = 0; i < n; i++) {
                code.op(DUP, 1);
                code.iconst(i);
                genAs(r.args.get(i), Type.BIN31);
                code.op(LASTORE, -4);
            }
            code.invokevirtual(PARR, "idxN", "([J)I");
        }
    }

    // --------------------------------------------------------- temps

    void tempStore(Temp t) {
        if (t.slot < 0) t.slot = code.allocLocal(t.type.slots());
        switch (t.type.kind) {
            case BIN: code.lstore(t.slot); break;
            case FLT: code.dstore(t.slot); break;
            case BOOL: code.istore(t.slot); break;
            default: code.astore(t.slot);
        }
    }

    void tempLoad(Temp t) {
        if (t.slot < 0) throw new IllegalStateException("internal: temp used before assignment");
        switch (t.type.kind) {
            case BIN: code.lload(t.slot); break;
            case FLT: code.dload(t.slot); break;
            case BOOL: code.iload(t.slot); break;
            default: code.aload(t.slot);
        }
    }

    // ---------------------------------------------------- conversions

    void genAs(Expr e, Type to) {
        genExpr(e);
        convert(e.type, to);
    }

    void cond(Expr e) {
        genExpr(e);
        convert(e.type, Type.BOOL);
    }

    /** Turn an int sign (-1/0/1 or any int) on the stack into 0/1. */
    void normalizeBool() {
        Label z = code.label(), end = code.label();
        code.jump(IFEQ, z);
        code.iconst(1);
        code.jump(GOTO, end);
        code.place(z);
        code.iconst(0);
        code.place(end);
    }

    void convert(Type from, Type to) {
        Kind f = from.kind, t = to.kind;
        if (f == Kind.JOBJ || t == Kind.JOBJ) {
            convertJava(from, to);
            return;
        }
        if (t == Kind.CPLX && f != Kind.CPLX) {
            if (f == Kind.CHAR) {
                bi("strToCplx", "(" + S + ")Ljava/lang/Object;");
            } else {
                convert(from, Type.FLT16);
                bi("cplxOf", "(D)Ljava/lang/Object;");
            }
            return;
        }
        if (f == Kind.CPLX && t != Kind.CPLX) {
            if (t == Kind.CHAR) {
                code.iconst(from.cplxFixed() ? from.scale : from.prec);
                code.iconst(from.cplxFixed() ? 1 : 0);
                bi("fmtCplx", "(Ljava/lang/Object;II)" + S);
            } else {
                // to a real type: the real part
                bi("cRe", "(Ljava/lang/Object;)D");
                convert(Type.FLT16, to);
            }
            return;
        }
        if (from.numericPic() && (t == Kind.CHAR || t == Kind.BIT)) {
            // the character value of a numeric picture is its edited form
            code.sconst(from.pic);
            if (f == Kind.DEC) bi("picEdit", "(" + BDD + S + ")" + S);
            else bi("picEditF", "(D" + S + ")" + S);
            if (t == Kind.BIT) code.invokestatic(RT, "strToBit", "(" + S + ")" + S);
            return;
        }
        if (from.u64() && !to.u64() && t != Kind.BIN) {
            // UNSIGNED FIXED BIN(64): its value as a decimal first, the bits as they are
            if (t == Kind.BIT) {
                bx("u64ToBit", "(J)" + S);
                return;
            }
            bx("u64ToDec", "(J)" + BDD);
            convert(Type.DECDYN, to);
            return;
        }
        if (to.u64() && t != f && f == Kind.FLT) {
            bx("dblToU64", "(D)J");
            return;
        }
        if (f == t) return;
        switch (t) {
            case BIN:
                switch (f) {
                    case DEC: code.invokevirtual(BD, "longValue", "()J"); return;
                    case FLT: code.op(D2L, 0); return;
                    case CHAR: code.invokestatic(RT, "strToLong", "(" + S + ")J"); return;
                    case BIT: code.invokestatic(RT, "bitToLong", "(" + S + ")J"); return;
                    case BOOL: code.op(I2L, 1); return;
                    default: break;
                }
                break;
            case FLT:
                switch (f) {
                    case BIN: code.op(L2D, 0); return;
                    case DEC: code.invokevirtual(BD, "doubleValue", "()D"); return;
                    case CHAR: code.invokestatic(RT, "strToDbl", "(" + S + ")D"); return;
                    case BIT:
                        code.invokestatic(RT, "bitToLong", "(" + S + ")J");
                        code.op(L2D, 0);
                        return;
                    case BOOL: code.op(I2D, 1); return;
                    default: break;
                }
                break;
            case DEC:
                switch (f) {
                    case BIN: code.invokestatic(BD, "valueOf", "(J)" + BDD); return;
                    case FLT:
                        code.iconst(-1);
                        code.invokestatic(RT, "dblToDec", "(DI)" + BDD);
                        return;
                    case CHAR:
                        code.iconst(-1);
                        code.invokestatic(RT, "strToDec", "(" + S + "I)" + BDD);
                        return;
                    case BIT:
                        code.invokestatic(RT, "bitToLong", "(" + S + ")J");
                        code.invokestatic(BD, "valueOf", "(J)" + BDD);
                        return;
                    case BOOL:
                        code.op(I2L, 1);
                        code.invokestatic(BD, "valueOf", "(J)" + BDD);
                        return;
                    default: break;
                }
                break;
            case CHAR:
                switch (f) {
                    case BIN: code.invokestatic(RT, "fmtL", "(J)" + S); return;
                    case FLT:
                        code.iconst(from.prec);
                        code.invokestatic(RT, "fmtD", "(DI)" + S);
                        return;
                    case DEC:
                        code.iconst(from.scale);
                        code.invokestatic(RT, "fmtB", "(" + BDD + "I)" + S);
                        return;
                    case BIT: return;
                    case BOOL: code.invokestatic(RT, "boolToBit", "(I)" + S); return;
                    default: break;
                }
                break;
            case BIT:
                switch (f) {
                    case BOOL: code.invokestatic(RT, "boolToBit", "(I)" + S); return;
                    case BIN:
                        // FIXED DECIMAL(p) held as a long: as FIXED BINARY(CEIL(p * 3.32)), as IBM converts it
                        code.iconst(from.decimalBase ? Math.min(63, (int) Math.ceil(from.prec * 3.32)) : from.prec);
                        code.invokestatic(RT, "longToBit", "(JI)" + S);
                        return;
                    case FLT:
                        code.op(D2L, 0);
                        code.iconst(53);
                        code.invokestatic(RT, "longToBit", "(JI)" + S);
                        return;
                    case DEC:
                        code.invokevirtual(BD, "longValue", "()J");
                        code.iconst(Math.min(63, (int) Math.ceil(Math.max(1, from.prec - Math.max(0, from.scale)) * 3.32)));
                        code.invokestatic(RT, "longToBit", "(JI)" + S);
                        return;
                    case CHAR: code.invokestatic(RT, "strToBit", "(" + S + ")" + S); return;
                    default: break;
                }
                break;
            case BOOL:
                switch (f) {
                    case BIT: code.invokestatic(RT, "bitTrue", "(" + S + ")I"); return;
                    case BIN:
                        code.lconst(0);
                        code.op(LCMP, -3);
                        normalizeBool();
                        return;
                    case FLT:
                        code.dconst(0);
                        code.op(DCMPL, -3);
                        normalizeBool();
                        return;
                    case DEC:
                        code.invokevirtual(BD, "signum", "()I");
                        normalizeBool();
                        return;
                    case CHAR:
                        code.invokestatic(RT, "strToBit", "(" + S + ")" + S);
                        code.invokestatic(RT, "bitTrue", "(" + S + ")I");
                        return;
                    default: break;
                }
                break;
            default:
                break;
        }
        throw new IllegalStateException("internal: cannot convert " + from + " to " + to);
    }

    /** Convert and then apply the target's length / scale. */
    void convertStore(Type from, Type to) {
        convert(from, to);
        fit(to);
    }

    void fit(Type to) {
        switch (to.kind) {
            case CHAR:
                if (to.len < 0) return;
                code.iconst(to.len);
                if (to.uchar()) {
                    // UCHAR: the length counts code points
                    code.iconst(to.varying ? 1 : 0);
                    bx("fitU", "(" + S + "IZ)" + S);
                    return;
                }
                code.invokestatic(RT, (to.varying ? "fitVar" : "fitChar") + (enabled(pli.runtime.Conds.STRINGSIZE) ? "Z" : ""),
                        "(" + S + "I)" + S);
                if (to.pic != null) {
                    code.sconst(to.pic);
                    bi("picCheck", "(" + S + S + ")" + S);
                }
                return;
            case BIT:
                if (to.len < 0) return;
                code.iconst(to.len);
                code.invokestatic(RT, (to.varying ? "fitVarBit" : "fitBit") + (enabled(pli.runtime.Conds.STRINGSIZE) ? "Z" : ""),
                        "(" + S + "I)" + S);
                return;
            case CPLX:
                if (to.cplxFixed()) {
                    code.iconst(to.scale);
                    bi("cFix", "(Ljava/lang/Object;I)Ljava/lang/Object;");
                }
                return;
            case DEC:
                if (to.pic != null) {
                    code.sconst(to.pic);
                    bi("picFit", "(" + BDD + S + ")" + BDD);
                    return;
                }
                if (to.scale < 0) return;
                code.iconst(to.scale);
                code.invokestatic(RT, "decScale", "(" + BDD + "I)" + BDD);
                if (to.binScale() != null) {
                    code.iconst(to.binScale().q);
                    bi("binScale", "(" + BDD + "I)" + BDD);
                    if (enabled(pli.runtime.Conds.SIZE)) {
                        code.iconst(to.binScale().p);
                        code.iconst(to.binScale().q);
                        bi("sizeBin", "(" + BDD + "II)" + BDD);
                    }
                    return;
                }
                if (enabled(pli.runtime.Conds.SIZE)) {
                    code.iconst(to.prec);
                    bi("sizeB", "(" + BDD + "I)" + BDD);
                }
                return;
            case BIN:
                if (enabled(pli.runtime.Conds.SIZE) && to.ord() == null && to.prec < 63) {
                    code.iconst(to.prec);
                    code.iconst(to.decimalBase ? 1 : 0);
                    bi("sizeL", "(JII)J");
                }
                return;
            default:
        }
    }
}
