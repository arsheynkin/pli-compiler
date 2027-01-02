package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Code generation for blocks and storage: entering a block, its ON-units and GO TO
 * handlers, creating and initializing variables, ALLOCATE and FREE.
 */
abstract class GenBlocks extends GenBuiltins {
    GenBlocks(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    /**
     * When a GO TO from another block can enter this method, the JVM verifier must see every
     * local initialised at the handler: give temporaries and BEGIN-block locals a value first.
     */
    void preinit() {
        if (!ctx.needsGotoHandler && !(ctx instanceof Proc && ((Proc) ctx).entries != null)) return;
        for (Temp t : res.temps.getOrDefault(ctx, List.of())) {
            switch (t.type.kind) {
                case BIN: code.lconst(0); break;
                case FLT: code.dconst(0); break;
                case BOOL: code.iconst(0); break;
                default: code.aconstNull();
            }
            tempStore(t);
        }
        for (Block b : res.beginBlocks.getOrDefault(ctx, List.of())) {
            for (Var v : b.vars) {
                if (v.param || v.isStatic || v.controlled || v.based || v.isField || v.isDefined()) continue;
                int sl = code.allocLocal(1);
                slots.put(v, sl);
                code.aconstNull();
                code.astore(sl);
            }
        }
    }

    void unitsEnter(boolean allowed) {
        if (!ctx.setsUnits || !allowed) return;
        unitsSlot = code.allocLocal(1);
        bi("unitsEnter", "()" + OBJ);
        code.astore(unitsSlot);
    }

    void unitsLeave() {
        if (unitsSlot < 0) return;
        code.aload(unitsSlot);
        bi("unitsLeave", "(" + OBJ + ")V");
    }

    void blockUnitsInit(List<Stmt> body) {
        for (Stmt s : body) mapLabels(s, new ArrayList<>());
        for (Block b : res.beginBlocks.getOrDefault(ctx, List.of())) {
            if (!b.setsUnits) continue;
            int sl = code.allocLocal(1);
            blockUnitSlots.put(b, sl);
            code.aconstNull();
            code.astore(sl);
        }
    }

    void mapLabels(Stmt s, List<Block> in) {
        if (s == null) return;
        for (String l : s.labels) labelBlocks.put(l, new HashSet<>(in));
        if (s instanceof BeginStmt) {
            List<Block> inner = new ArrayList<>(in);
            inner.add(((BeginStmt) s).block);
            for (Stmt x : ((BeginStmt) s).body) mapLabels(x, inner);
        } else if (s instanceof DoStmt) {
            for (Stmt x : ((DoStmt) s).body) mapLabels(x, in);
        } else if (s instanceof IfStmt) {
            mapLabels(((IfStmt) s).then, in);
            mapLabels(((IfStmt) s).otherwise, in);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) mapLabels(w.body, in);
            mapLabels(((SelectStmt) s).otherwise, in);
        }
    }

    /** leaving a BEGIN block: the ON-units it was entered with again */
    void blockUnitsLeave(int slot) {
        code.aload(slot);
        bi("unitsLeave", "(" + OBJ + ")V");
        code.aconstNull();
        code.astore(slot);
    }

    /** a jump to label: first leave the running BEGIN blocks that do not contain it, innermost first */
    void leaveBlocksFor(String label) {
        Set<Block> in = labelBlocks.getOrDefault(label, Set.of());
        for (int i = activeUnitBlocks.size() - 1; i >= 0; i--)
            if (!in.contains(activeUnitBlocks.get(i))) blockUnitsLeave(blockUnitSlots.get(activeUnitBlocks.get(i)));
    }

    /** the ON-units the innermost block running was entered with (for REVERT), or null */
    void pushEntryUnits() {
        if (!activeUnitBlocks.isEmpty()) code.aload(blockUnitSlots.get(activeUnitBlocks.get(activeUnitBlocks.size() - 1)));
        else if (unitsSlot >= 0) code.aload(unitsSlot);
        else code.aconstNull();
    }

    /** leaving by an exception (a condition, STOP, a GO TO out): the caller's ON-units again */
    void unitsHandler(Label start) {
        if (unitsSlot < 0) return;
        Label end = code.label(), h = code.label();
        code.place(end);
        code.placeHandler(h);
        unitsLeave();
        code.op(ATHROW, -1);
        code.addHandler(start, end, h, "java/lang/Throwable");
    }

    void genGotoHandler(Label start, Label end) {
        if (!ctx.needsGotoHandler) return;
        Label h = code.label();
        code.placeHandler(h);
        int ex = code.allocLocal(1), id = code.allocLocal(1);
        code.astore(ex);
        code.aload(ex);
        code.getfield("pli/runtime/GotoSignal", "id", "I");
        code.istore(id);
        for (LabelInfo li : ctx.labels.values()) {
            if (!li.nonLocalTarget) continue;
            code.iload(id);
            code.iconst(li.id);
            if (blockUnitSlots.isEmpty()) {
                code.jump(IF_ICMPEQ, labels.get(li.name));
                continue;
            }
            // the BEGIN blocks keeping ON-units that the label is not in are left: those running get their ON-units back
            Label next = code.label();
            code.jump(IF_ICMPNE, next);
            Set<Block> in = labelBlocks.getOrDefault(li.name, Set.of());
            List<Block> all = new ArrayList<>(blockUnitSlots.keySet());
            for (int i = all.size() - 1; i >= 0; i--)
                if (!in.contains(all.get(i))) blockUnitsLeave(blockUnitSlots.get(all.get(i)));
            code.jump(GOTO, labels.get(li.name));
            code.place(next);
        }
        code.aload(ex);
        code.op(ATHROW, -1);
        code.addHandler(start, end, h, "pli/runtime/GotoSignal");
    }

    /** Allocate and initialise the variables of a block. */
    void initBlock(Block b, boolean procBlock) {
        List<Var> locals = new ArrayList<>();
        for (Var v : b.vars) {
            if (v.param || v.isStatic || v.controlled || v.based || v.isDefined()) continue;
            if (!v.isField && !slots.containsKey(v)) {
                int s = code.allocLocal(1);
                slots.put(v, s);
                code.aconstNull();
                code.astore(s);
            }
            locals.add(v);
        }
        for (Var v : locals) {
            if (v.arrTemp) continue; // made where it is used
            code.line(v.line);
            create(v);
            if (v.isField) code.putstatic(cls, v.javaName, v.storageDesc());
            else code.astore(slots.get(v));
        }
    }

    /** new storage for ALLOCATE item it: its bounds, length and INITIAL replace the declared ones */
    void createAlloc(Var v, AllocItem it) {
        List<InitItem> declared = v.init;
        if (it.init != null) v.init = it.init;
        try {
            create(v, it.dims != null ? it.dims : v.dims, it.charLen);
        } finally {
            v.init = declared;
        }
    }

    /** Push new storage (a cell or a PArr) for v, initialised. */
    void create(Var v) {
        create(v, v.dims, v.autoLen);
    }

    /**
     * Push new storage for v using the given bounds (ALLOCATE may replace the declared ones);
     * charLen, if not null, gives the length of a CHAR(*) CONTROLLED / BASED variable.
     */
    void create(Var v, List<Bound> dims, Expr charLen) {
        Type t = v.type;
        if (!v.isArray()) {
            if (v.init != null && !v.init.isEmpty()) {
                Expr e = v.init.get(0).value;
                genExpr(e);
                if (charLen != null) {
                    convert(e.type, t);
                    genAs(charLen, Type.BIN31);
                    code.op(L2I, -1);
                    code.invokestatic(RT, "fitChar", "(" + S + "I)" + S);
                } else {
                    convertStore(e.type, t);
                }
            } else if (charLen != null && t.varying) {
                code.sconst("");
            } else if (charLen != null) {
                genAs(charLen, Type.BIN31);
                code.op(L2I, -1);
                code.invokestatic(RT, t.kind == Kind.BIT ? "zeroBits" : "blanks", "(I)" + S);
            } else {
                pushDefault(t);
            }
            makeCell(t);
            return;
        }
        // bounds
        code.iconst(2 * dims.size());
        code.newarray(T_INT);
        for (int k = 0; k < dims.size(); k++) {
            Bound bd = dims.get(k);
            code.op(DUP, 1);
            code.iconst(2 * k);
            if (bd.lo != null) genAs(bd.lo, Type.BIN31);
            else code.lconst(1);
            code.op(L2I, -1);
            code.op(IASTORE, -3);
            code.op(DUP, 1);
            code.iconst(2 * k + 1);
            genAs(bd.hi, Type.BIN31);
            code.op(L2I, -1);
            code.op(IASTORE, -3);
        }
        switch (t.kind) {
            case BIN: code.invokestatic(PARR, "mkL", "([I)" + PARRD); break;
            case FLT: code.invokestatic(PARR, "mkD", "([I)" + PARRD); break;
            case DEC:
                code.iconst(t.scale);
                code.invokestatic(PARR, "mkB", "([II)" + PARRD);
                break;
            case CPLX:
            case PTR:
            case EVENT:
            case TASK:
            case LABEL:
            case ENTRY:
            case FILE:
            case JOBJ:
                code.iconst(t.kind == Kind.EVENT ? 1 : t.kind == Kind.TASK ? 2 : t.kind == Kind.CPLX ? 3 : 0);
                code.invokestatic(PARR, "mkO", "([II)" + PARRD);
                break;
            case AREA:
                code.iconst(Math.max(t.len, 0));
                code.invokestatic(PARR, "mkArea", "([II)" + PARRD);
                break;
            default:
                if (charLen != null && t.varying) {
                    code.sconst("");
                } else if (charLen != null) {
                    genAs(charLen, Type.BIN31);
                    code.op(L2I, -1);
                    code.invokestatic(RT, t.kind == Kind.BIT ? "zeroBits" : "blanks", "(I)" + S);
                } else {
                    pushDefault(t);
                }
                code.invokestatic(PARR, "mkS", "([I" + S + ")" + PARRD);
        }
        if (v.init != null) {
            int[] pos = {0};
            genArrayInit(v, v.init, pos, v.line);
        }
    }

    void genArrayInit(Var v, List<InitItem> items, int[] pos, int line) {
        for (InitItem ii : items) {
            int rep = 1;
            boolean star = ii.starRepeat;
            if (ii.repeat != null) {
                Long r = Resolver.constValue(ii.repeat);
                if (r == null) throw err(line, "INITIAL repetition factors must be integer constants");
                rep = (int) Math.max(0, Math.min(r, Integer.MAX_VALUE));
            }
            if (ii.group != null && star && ii.group.size() == 1 && ii.group.get(0).group == null
                    && (ii.group.get(0).repeat == null || Long.valueOf(1).equals(Resolver.constValue(ii.group.get(0).repeat)))) {
                // (*)((1)'1'B): every element gets the one value
                InitItem one = new InitItem();
                one.starRepeat = true;
                one.value = ii.group.get(0).value;
                genArrayInit(v, List.of(one), pos, line);
                continue;
            }
            if (ii.group != null && ii.group.size() == 1 && ii.group.get(0).group == null
                    && !ii.group.get(0).starRepeat && !star) {
                // (n)(k)'1'B: one item, n * k times (one fill, however large n is)
                InitItem in = ii.group.get(0);
                Long k = in.repeat == null ? Long.valueOf(1) : Resolver.constValue(in.repeat);
                if (k == null) throw err(line, "INITIAL repetition factors must be integer constants");
                InitItem one = new InitItem();
                one.value = in.value;
                one.repeat = new NumLit(String.valueOf(Math.max(0, Math.min((long) rep * k, Integer.MAX_VALUE))));
                genArrayInit(v, List.of(one), pos, line);
                continue;
            }
            if (ii.group != null) {
                if (star) throw err(line, "(*) cannot repeat a group of INITIAL values");
                if (rep <= 0) continue;
                // the group once, then copied by the run-time library the other rep - 1 times
                int start = pos[0];
                genArrayInit(v, ii.group, pos, line);
                int len = pos[0] - start;
                if (rep > 1 && len > 0) {
                    code.op(DUP, 1);
                    code.iconst(start);
                    code.iconst(len);
                    code.iconst(rep - 1);
                    code.invokevirtual(PARR, "repeatBlock", "(III)V");
                    pos[0] += len * (rep - 1);
                }
                continue;
            }
            if (rep <= 0 && !star) continue;
            code.op(DUP, 1);
            code.iconst(pos[0]);
            code.iconst(star ? -1 : rep);
            genExpr(ii.value);
            convertStore(ii.value.type, v.type);
            String m, d;
            switch (v.type.kind) {
                case BIN: m = "fillL"; d = "(IIJ)V"; break;
                case FLT: m = "fillD"; d = "(IID)V"; break;
                case DEC: m = "fillB"; d = "(II" + BDD + ")V"; break;
                case CPLX: case PTR: case LABEL: case ENTRY: case FILE: case JOBJ: m = "fillO"; d = "(IILjava/lang/Object;)V"; break;
                default: m = "fillS"; d = "(II" + S + ")V";
            }
            code.invokevirtual(PARR, m, d);
            pos[0] += star ? 0 : rep;
        }
    }

    void pushDefault(Type t) {
        switch (t.kind) {
            case BIN: code.lconst(0); break;
            case FLT: code.dconst(0); break;
            case DEC:
                code.getstatic(BD, "ZERO", BDD);
                code.iconst(Math.max(t.scale, 0));
                code.invokestatic(RT, "decScale", "(" + BDD + "I)" + BDD);
                break;
            case CHAR:
                if (t.varying || t.len < 0) code.sconst("");
                else {
                    code.iconst(t.len);
                    code.invokestatic(RT, "blanks", "(I)" + S);
                }
                break;
            case BIT:
                code.iconst(t.varying ? 0 : Math.max(t.len, 0));
                code.invokestatic(RT, "zeros", "(I)" + S);
                break;
            case PTR: case FILE: case ENTRY: case LABEL: case JOBJ: code.aconstNull(); break;
            case CPLX: code.invokestatic(RT, "cplxZero", "()Ljava/lang/Object;"); break;
            case EVENT: code.invokestatic(RT, "newEvent", "()Ljava/lang/Object;"); break;
            case TASK: code.invokestatic(RT, "newTask", "()Ljava/lang/Object;"); break;
            case AREA:
                code.lconst(Math.max(t.len, 0));
                code.invokestatic(RT, "newArea", "(J)Ljava/lang/Object;");
                break;
            default:
                throw new IllegalStateException("default of " + t);
        }
    }

    void makeCell(Type t) {
        switch (t.kind) {
            case BIN: code.invokestatic(RT, "cellL", "(J)[J"); break;
            case FLT: code.invokestatic(RT, "cellD", "(D)[D"); break;
            case DEC: code.invokestatic(RT, "cellB", "(" + BDD + ")[" + BDD); break;
            case CPLX: case PTR: case EVENT: case TASK: case AREA: case FILE: case ENTRY: case LABEL: case JOBJ:
                code.invokestatic(RT, "cellO", "(Ljava/lang/Object;)[Ljava/lang/Object;");
                break;
            default: code.invokestatic(RT, "cellS", "(" + S + ")[" + S);
        }
    }

    // ------------------------------------------------- ALLOCATE / FREE

    void genAllocate(AllocItem it) {
        Var v = it.var;
        if (v.controlled) {
            for (Var leaf : v.leaves) {
                pushCtl(leaf, it.line);
                if (leaf == v) createAlloc(leaf, it);
                else create(leaf);
                code.invokevirtual("pli/runtime/Ctl", "push", "(Ljava/lang/Object;)V");
            }
            return;
        }
        // BASED: a new Rec holding storage for every elementary item
        List<InitItem> declared = v.init;
        if (it.init != null) v.init = it.init;
        try {
            genNewRec(v, it.dims, it.charLen, it.line);
        } finally {
            v.init = declared;
        }
        tempStore(it.temp);
        if (it.in != null) {
            genExpr(it.in);
            tempLoad(it.temp);
            code.checkcast("pli/runtime/Rec");
            // size in bytes: fixed part plus the elements of arrays
            long fixed = 0;
            code.lconst(0);
            for (Var leaf : v.leaves) {
                if (!leaf.isArray()) {
                    fixed += leaf.type.bytes();
                    continue;
                }
                tempLoad(it.temp);
                code.checkcast("pli/runtime/Rec");
                code.getfield("pli/runtime/Rec", "m", "[Ljava/lang/Object;");
                code.iconst(leaf.recIndex);
                code.op(AALOAD, -1);
                code.checkcast(PARR);
                code.getfield(PARR, "size", "I");
                code.op(I2L, 1);
                code.lconst(leaf.type.bytes());
                code.op(LMUL, -2);
                code.op(LADD, -2);
            }
            code.lconst(fixed);
            code.op(LADD, -2);
            code.sconst(it.in instanceof Ref ? ((Ref) it.in).fullName() : ""); // for ONAREA
            bi("areaAlloc", "(Ljava/lang/Object;Lpli/runtime/Rec;J" + S + ")V");
        }
        genStore(it.set, () -> tempLoad(it.temp), Type.PTR);
    }

    /** push a new allocation (Rec) of based variable v, its members created and REFER members set */
    void genNewRec(Var v, List<Bound> dims, Expr charLen, int line) {
        code.iconst(v.leaves.size());
        code.sconst(v.qual);
        code.invokestatic(RT, "newRec", "(I" + S + ")Lpli/runtime/Rec;");
        String lay = recLayout(v);
        if (lay != null) {
            code.sconst(lay);
            bp("layout", "(Lpli/runtime/Rec;" + S + ")Lpli/runtime/Rec;");
        }
        for (Var leaf : v.leaves) {
            code.op(DUP, 1);
            code.getfield("pli/runtime/Rec", "m", "[Ljava/lang/Object;");
            code.iconst(leaf.recIndex);
            if (leaf == v) create(leaf, dims != null ? dims : leaf.dims, charLen);
            else create(leaf, leaf.dims, leaf.lenExpr);
            code.op(AASTORE, -3);
        }
        int sl = -1;
        // REFER: store each bound and length into the member it refers to
        for (Var leaf : v.leaves) {
            if (leaf.lenRefer == null && leaf.boundRefers == null) continue;
            if (sl < 0) {
                sl = code.allocLocal(1);
                code.astore(sl);
            }
            if (leaf.lenRefer != null) {
                code.aload(sl);
                code.iconst(leaf.recIndex);
                code.iconst(leaf.isArray() ? 1 : 0);
                code.aload(sl);
                code.iconst(leaf.lenRefer.recIndex);
                bi("referLength", "(Ljava/lang/Object;IILjava/lang/Object;I)V");
            }
            if (leaf.boundRefers != null) {
                for (int d = 0; d < leaf.boundRefers.size(); d++) {
                    Var ref = leaf.boundRefers.get(d);
                    if (ref == null) continue;
                    code.aload(sl);
                    code.iconst(leaf.recIndex);
                    code.iconst(d);
                    code.aload(sl);
                    code.iconst(ref.recIndex);
                    bi("referBound", "(Ljava/lang/Object;IILjava/lang/Object;I)V");
                }
            }
        }
        if (sl >= 0) code.aload(sl);
    }

    void genFree(FreeItem it) {
        Var v = it.var;
        if (v.controlled) {
            for (Var leaf : v.leaves) {
                pushCtl(leaf, it.line);
                code.invokevirtual("pli/runtime/Ctl", "pop", "()V");
            }
            return;
        }
        genExpr(it.target.qualifier);
        code.sconst(v.qual);
        bi("free", "(Ljava/lang/Object;" + S + ")V");
    }
}
