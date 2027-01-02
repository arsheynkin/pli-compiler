package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.List;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Code generation for assignments and for most statements.
 */
abstract class GenStatements extends GenBlocks {
    GenStatements(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    /** Store a value (produced by vg, of type vt) into a scalar / element / SUBSTR target. */
    void genStore(Ref t, Gen vg, Type vt) {
        if (t.kind == RefKind.CALL && t.jmethod instanceof java.lang.reflect.Field) {
            genJavaStore(t, vg, vt);
            return;
        }
        switch (t.kind) {
            case SCALAR: {
                Var v = t.var;
                scalarAddress(t);
                boolean view = hasView(t);
                if (view) keepArray();
                vg.gen();
                storeValue(vt, v.type, () -> genRef(t));
                arrStore(v.type);
                if (view) flushStore(v);
                return;
            }
            case ELEMENT: {
                Var v = t.var;
                elementAddress(t);
                boolean view = hasView(t);
                if (view) keepArray();
                vg.gen();
                storeValue(vt, v.type, () -> genRef(t));
                arrStore(v.type);
                if (view) flushStore(v);
                return;
            }
            case BUILTIN:
                if (t.builtin.equals("ONSOURCE") || t.builtin.equals("ONCHAR") || t.builtin.equals("ONGSOURCE")
                        || t.builtin.equals("ONUSOURCE") || t.builtin.equals("ONUCHAR")) {
                    vg.gen();
                    convert(vt, Type.CHARVAR);
                    bx(t.builtin.endsWith("CHAR") ? "setOnchar" : "setOnsource", "(" + S + ")V");
                    return;
                }
                if (t.builtin.equals("ENTRYADDR")) {
                    // ENTRYADDR(e) = p: e is the entry p is the address of
                    Ref inner = (Ref) t.args.get(0);
                    genStore(inner, () -> {
                        vg.gen();
                        bx("entryOfAddr", "(" + OBJ + ")" + OBJ);
                    }, inner.type);
                    return;
                }
                if (t.builtin.equals("UNSPEC")) {
                    // UNSPEC(x) = bits: x gets the value whose representation the bits are
                    Ref inner = (Ref) t.args.get(0);
                    genStore(inner, () -> {
                        vg.gen();
                        convert(vt, Type.bit(-1));
                        fromBits(inner.type, t.line);
                    }, inner.type);
                    return;
                }
                if (t.builtin.equals("PLI$UNION")) {
                    // a member of a UNION: its bits in the union's storage
                    Type mt = t.type;
                    Ref sub = (Ref) t.args.get(0);
                    genStore(sub, () -> {
                        vg.gen();
                        convertStore(vt, mt);
                        unspecOf(mt, t.line);
                    }, Type.bit(-1));
                    return;
                }
                if (!t.builtin.equals("SUBSTR")) {
                    // COMPLETION(e) = b;  STATUS(e) = n;  PRIORITY(t) = n;
                    genExpr(t.args.get(0));
                    vg.gen();
                    if (t.builtin.equals("COMPLETION")) {
                        convert(vt, Type.BOOL);
                        bi("setCompletion", "(Ljava/lang/Object;I)V");
                    } else {
                        convert(vt, Type.BIN31);
                        bi(t.builtin.equals("STATUS") ? "setStatus" : "setPriority", "(Ljava/lang/Object;J)V");
                    }
                    return;
                }
            {
                // SUBSTR(s, i [, n]) = value
                Ref inner = (Ref) t.args.get(0);
                genStore(inner, () -> {
                    genRef(inner);
                    genAs(t.args.get(1), Type.BIN31);
                    if (t.args.size() == 3) genAs(t.args.get(2), Type.BIN31);
                    vg.gen();
                    boolean bit = inner.type.kind == Kind.BIT;
                    convert(vt, bit ? Type.bit(-1) : Type.CHARVAR);
                    if (t.args.size() == 3) bi(bit ? "substrAssignBit" : "substrAssign", "(" + S + "JJ" + S + ")" + S);
                    else bi(bit ? "substrAssignBit2" : "substrAssign2", "(" + S + "J" + S + ")" + S);
                }, inner.type.kind == Kind.BIT ? Type.bit(-1) : Type.CHARVAR);
                return;
            }
            default:
                throw err(t.line, "internal: bad assignment target");
        }
    }

    /** Convert the value on the stack for storing into a variable of type to. */
    void storeValue(Type vt, Type to, Gen oldValue) {
        if (to.kind == Kind.AREA) {
            // A = EMPTY(): the target keeps its own Area object, which is emptied
            oldValue.gen();
            bi("areaAssign", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
            return;
        }
        if (to.len < 0 && (to.kind == Kind.CHAR || to.kind == Kind.BIT)) {
            convert(vt, to);
            // CHAR(*): the argument's length stays; CHAR(*) VARYING takes the new value's length
            if (to.kind == Kind.CHAR && !to.varying) {
                oldValue.gen();
                bi("fitLike", "(" + S + S + ")" + S);
            }
            return;
        }
        convertStore(vt, to);
    }

    void genAssign(AssignStmt a) {
        Var app = appendLoops.appends.get(a);
        if (app != null && builders.containsKey(app)) {
            genAppend(a, app);
            return;
        }
        if (a.expanded != null) {
            for (Stmt x : a.expanded) genStmt(x);
            return;
        }
        Expr value = a.value;
        boolean arraySource = value instanceof Ref && ((Ref) value).kind == RefKind.ARRAY;
        if (a.targets.size() == 1) {
            assignOne((Ref) a.targets.get(0), () -> genExpr(value), value.type, arraySource ? (Ref) value : null);
            return;
        }
        if (arraySource) {
            for (Expr t : a.targets) assignOne((Ref) t, null, value.type, (Ref) value);
            return;
        }
        genExpr(value);
        tempStore(a.temp);
        for (Expr t : a.targets) assignOne((Ref) t, () -> tempLoad(a.temp), value.type, null);
    }

    void assignOne(Ref t, Gen vg, Type vt, Ref arraySource) {
        if (t.kind == RefKind.ARRAY) {
            Var v = t.var;
            storage(t);
            if (arraySource != null) {
                storage(arraySource);
                code.invokevirtual(PARR, "copyFrom", "(" + PARRD + ")V");
                return;
            }
            code.iconst(0);
            code.iconst(-1);
            vg.gen();
            convertStore(vt, v.type);
            switch (v.type.kind) {
                case BIN: code.invokevirtual(PARR, "fillL", "(IIJ)V"); break;
                case FLT: code.invokevirtual(PARR, "fillD", "(IID)V"); break;
                case DEC: code.invokevirtual(PARR, "fillB", "(II" + BDD + ")V"); break;
                case CPLX: case PTR: case LABEL: case ENTRY: case FILE: case JOBJ: code.invokevirtual(PARR, "fillO", "(IILjava/lang/Object;)V"); break;
                default: code.invokevirtual(PARR, v.type.kind == Kind.CHAR && v.type.len < 0 && !v.type.varying ? "fillSFit" : "fillS", "(II" + S + ")V");
            }
            return;
        }
        genStore(t, vg, vt);
    }

    // ---------------------------------------------------- statements

    void genStmts(List<Stmt> l) {
        for (Stmt s : l) genStmt(s);
    }

    Label labelOf(String name, int line) {
        Label l = labels.get(name);
        if (l == null) throw err(line, "internal: label " + name);
        return l;
    }

    boolean enabled(int cond) { return (curMask & cond) == 0; }

    void genStmt(Stmt s) {
        if (s == null) return;
        int saved = curMask;
        if (s.condMask >= 0) curMask = s.condMask;
        try {
            genStmt0(s);
        } finally {
            curMask = saved;
        }
    }

    /** see TRACK_LINES: the program is now at this line */
    void track(int line) {
        if (!TRACK_LINES || line <= 0 || !code.isReachable()) return;
        trackedLine = line;
        code.classConst(cls);
        code.iconst(line);
        code.invokestatic("pli/runtime/Conds", "at", "(Ljava/lang/Class;I)V");
    }

    void genStmt0(Stmt s) {
        if (s instanceof ProcStmt) return; // generated as its own method
        code.line(s.line);
        for (String l : s.labels) code.place(labelOf(l, s.line));
        track(s.line);
        if (s instanceof DeclStmt || s instanceof NullStmt) return;
        if (s instanceof AssignStmt) {
            genAssign((AssignStmt) s);
            flushAll();
            genChecks(((AssignStmt) s).checkConds, ((AssignStmt) s).checks);
        }
        else if (s instanceof IfStmt) genIf((IfStmt) s);
        else if (s instanceof DoStmt) genDo((DoStmt) s);
        else if (s instanceof SelectStmt) genSelect((SelectStmt) s);
        else if (s instanceof BeginStmt) {
            BeginStmt b = (BeginStmt) s;
            initBlock(b.block, false);
            Integer us = blockUnitSlots.get(b.block);
            if (us != null) {
                // a BEGIN block with ON or REVERT: its ON-units last until it ends
                bi("unitsEnter", "()" + OBJ);
                code.astore(us);
                activeUnitBlocks.add(b.block);
            }
            genStmts(b.body);
            if (us != null) {
                activeUnitBlocks.remove(activeUnitBlocks.size() - 1);
                if (code.isReachable()) blockUnitsLeave(us);
            }
        } else if (s instanceof CallStmt && ((CallStmt) s).replacement != null) {
            genStmts(((CallStmt) s).replacement);
        } else if (s instanceof CallStmt && ((CallStmt) s).task) {
            genTaskCall((CallStmt) s);
        } else if (s instanceof CallStmt && ((CallStmt) s).target.kind == RefKind.BUILTIN) {
            genBuiltin(((CallStmt) s).target);
        } else if (s instanceof CallStmt) {
            Ref r = ((CallStmt) s).target;
            genCall(r);
            Type rt = r.proc.ret;
            if (rt.kind != Kind.VOID) code.op(rt.slots() == 2 ? POP2 : POP, -rt.slots());
            flushAll();
        } else if (s instanceof ReturnStmt) genReturn((ReturnStmt) s);
        else if (s instanceof GotoStmt) {
            GotoStmt g = (GotoStmt) s;
            if (g.targetExpr != null) {
                // through a LABEL value: a label of this method, or else one of a block further out
                genExpr(g.targetExpr);
                bi("labelId", "(" + OBJ + ")I");
                int sl = code.allocLocal(1);
                code.istore(sl);
                for (LabelInfo li : ctx.labels.values()) {
                    if (!li.valueUsed) continue;
                    code.iload(sl);
                    code.iconst(li.id);
                    if (activeUnitBlocks.isEmpty()) {
                        code.jump(IF_ICMPEQ, labelOf(li.name, g.line));
                        continue;
                    }
                    Label next = code.label();
                    code.jump(IF_ICMPNE, next);
                    leaveBlocksFor(li.name);
                    code.jump(GOTO, labelOf(li.name, g.line));
                    code.place(next);
                }
                code.iload(sl);
                bi("goTo", "(I)" + RTEX);
                code.op(ATHROW, -1);
            } else if (g.nonLocal) {
                code.iconst(g.info.id);
                bi("goTo", "(I)" + RTEX);
                code.op(ATHROW, -1);
            } else {
                leaveBlocksFor(g.target);
                code.jump(GOTO, labelOf(g.target, g.line));
            }
        } else if (s instanceof LeaveStmt) genLeave((LeaveStmt) s);
        else if (s instanceof StopStmt) bi("stop", "()V");
        else if (s instanceof AssertStmt) genAssert((AssertStmt) s);
        else if (s instanceof SignalStmt) {
            SignalStmt g = (SignalStmt) s;
            code.sconst(g.condition);
            if (g.file != null) {
                genExpr(g.file);
                bi("fileCond", "(" + S + OBJ + ")" + S);
            }
            bi("signalStmt", "(" + S + ")V");
        } else if (s instanceof PutStmt) {
            if (res.usesTasks) bi("putBegin", "()V");
            genPut((PutStmt) s);
            if (res.usesTasks) bi("putEnd", "()V");
        } else if (s instanceof AllocateStmt) {
            for (AllocItem it : ((AllocateStmt) s).items) genAllocate(it);
        } else if (s instanceof FreeStmt) {
            for (FreeItem it : ((FreeStmt) s).items) genFree(it);
        } else if (s instanceof WaitStmt) {
            WaitStmt w = (WaitStmt) s;
            if (w.thread != null) {
                genExpr(w.thread);
                bi("waitTask", "(Ljava/lang/Object;)V");
            } else {
                code.iconst(w.events.size());
                code.anewarray("java/lang/Object");
                for (int i = 0; i < w.events.size(); i++) {
                    code.op(DUP, 1);
                    code.iconst(i);
                    genExpr(w.events.get(i));
                    code.op(AASTORE, -3);
                }
                if (w.count != null) genAs(w.count, Type.BIN31);
                else code.lconst(-1);
                bi("waitFor", "([Ljava/lang/Object;J)V");
            }
        } else if (s instanceof DelayStmt) {
            genAs(((DelayStmt) s).millis, Type.BIN31);
            bi("delay", "(J)V");
        } else if (s instanceof GetStmt) {
            genGet((GetStmt) s);
            flushAll();
            genChecks(((GetStmt) s).checkConds, ((GetStmt) s).checks);
        }
        else if (s instanceof OnStmt) {
            OnStmt o = (OnStmt) s;
            code.sconst(o.condition);
            if (o.file != null) {
                genExpr(o.file);
                bi("fileCond", "(" + S + OBJ + ")" + S);
            }
            if (o.revert) {
                pushEntryUnits();
                bi("revertUnit", "(" + S + OBJ + ")V");
            } else {
                code.iconst(o.system ? 0 : o.unit.id);
                code.classConst(cls);
                bi("onUnit", "(" + S + "ILjava/lang/Class;)V");
            }
        } else if (s instanceof OpenStmt) {
            for (OpenItem it : ((OpenStmt) s).items) {
                code.line(it.line);
                genExpr(it.file);
                code.sconst(it.opts);
                if (it.title != null) genAs(it.title, Type.CHARVAR);
                else code.aconstNull();
                if (it.linesize != null) genAs(it.linesize, Type.BIN31);
                else code.lconst(-1);
                if (it.pagesize != null) genAs(it.pagesize, Type.BIN31);
                else code.lconst(-1);
                bi("open", "(" + OBJ + S + S + "JJ)V");
            }
        } else if (s instanceof CloseStmt) {
            for (Expr f : ((CloseStmt) s).files) {
                genExpr(f);
                bi("close", "(" + OBJ + ")V");
            }
        } else if (s instanceof RecordStmt) {
            genRecord((RecordStmt) s);
            flushAll();
        } else if (s instanceof DisplayStmt) {
            DisplayStmt d = (DisplayStmt) s;
            genAs(d.value, Type.CHARVAR);
            if (d.reply == null) {
                bi("display", "(" + S + ")V");
            } else {
                bi("displayReply", "(" + S + ")" + S);
                int sl = code.allocLocal(1);
                code.astore(sl);
                genStore(d.reply, () -> code.aload(sl), Type.CHARVAR);
            }
        } else if (s instanceof FetchStmt) {
            FetchStmt f = (FetchStmt) s;
            for (int i = 0; i < f.entries.size(); i++) {
                Proc p = f.entries.get(i);
                code.sconst(p.name);
                if (f.release) {
                    bx("release", "(" + S + ")V");
                    continue;
                }
                code.sconst(p.extClass);
                if (f.titles.get(i) != null) genAs(f.titles.get(i), Type.CHARVAR);
                else code.aconstNull();
                bx("fetch", "(" + S + S + S + ")V");
            }
        } else if (s instanceof EntryStmt) {
            code.place(entryLabel((EntryStmt) s));
        } else if (s instanceof DefineStmt || s instanceof DefaultStmt || s instanceof FormatStmt) {
            // nothing to execute
        } else throw err(s.line, "internal: statement " + s.getClass().getSimpleName());
    }

    /** CHECK: raise CHECK(name); with no ON-unit for it, show the new value */
    void genChecks(List<String> conds, List<PutStmt> puts) {
        if (conds == null) return;
        for (int i = 0; i < conds.size(); i++) {
            Label skip = code.label();
            code.sconst(conds.get(i).substring(6));
            bx("check", "(" + S + ")I");
            code.jump(IFNE, skip);
            genStmt(puts.get(i));
            code.place(skip);
        }
    }

    /** READ / WRITE / REWRITE / DELETE */
    void genRecord(RecordStmt s) {
        if (s.event == null) {
            genRecord0(s);
            return;
        }
        // EVENT(e): conditions are kept in e and raised by WAIT(e)
        genExpr(s.event);
        bi("ioBegin", "(" + OBJ + ")V");
        Label start = code.label(), end = code.label(), handler = code.label(), after = code.label(), rethrow = code.label();
        code.place(start);
        genRecord0(s);
        code.place(end);
        bi("ioEnd", "()V");
        code.jump(GOTO, after);
        code.placeHandler(handler);
        bi("ioFail", "(Ljava/lang/Throwable;)Ljava/lang/Throwable;");
        code.op(DUP, 1);
        code.jump(IFNONNULL, rethrow);
        code.op(POP, -1);
        code.jump(GOTO, after);
        code.place(rethrow);
        code.op(ATHROW, -1);
        code.addHandler(start, end, handler, "java/lang/Throwable");
        code.place(after);
    }

    void genRecord0(RecordStmt s) {
        if (s.expanded != null) {
            for (Stmt x : s.expanded) genStmt(x);
            return;
        }
        genExpr(s.file);
        if (s.ignore != null) {
            genAs(s.ignore, Type.BIN31);
            bi("readIgnore", "(" + OBJ + "J)V");
            return;
        }
        if (s.verb.equals("DELETE")) {
            if (s.key != null) genAs(s.key, Type.CHARVAR);
            else code.aconstNull();
            bi("delete", "(" + OBJ + S + ")V");
            return;
        }
        if (s.data != null) {
            code.iconst(s.leaves.size());
            code.anewarray("java/lang/Object");
            for (int k = 0; k < s.leaves.size(); k++) {
                code.op(DUP, 1);
                code.iconst(k);
                leafStorage(s.data, s.leaves.get(k));
                code.op(AASTORE, -3);
            }
            code.sconst(s.layout);
        } else {
            code.aconstNull();
            code.sconst("");
        }
        if (s.key != null) genAs(s.key, Type.CHARVAR);
        else code.aconstNull();
        String d = "(" + OBJ + "[" + OBJ + S + S + ")";
        switch (s.verb) {
            case "READ": {
                bi("read", d + S);
                if (s.keyTo == null) {
                    code.op(POP, -1);
                    return;
                }
                int sl = code.allocLocal(1);
                code.astore(sl);
                Label skip = code.label();
                code.aload(sl);
                code.jump(IFNULL, skip);
                genStore(s.keyTo, () -> code.aload(sl), Type.CHARVAR);
                code.place(skip);
                return;
            }
            case "WRITE": bi("write", d + "V"); return;
            case "LOCATE#": bi("locate", d + "V"); return;
            default: bi("rewrite", d + "V");
        }
    }

    /** the storage of elementary item leaf of the variable data refers to */
    void leafStorage(Ref data, Var leaf) {
        if (data.kind != RefKind.STRUCT) {
            storage(data);
            return;
        }
        if (!leaf.based) {
            pushStorage(leaf, data.line);
            return;
        }
        genExpr(data.qualifier);
        memberOf(leaf, null);
    }
}
