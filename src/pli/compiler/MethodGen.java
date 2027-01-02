package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.List;
import java.util.Map;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Generates one JVM method: a procedure, an ENTRY point of one, or an ON-unit. The code
 * generator's parts are a chain of classes, from GenBase to this one; a part may call
 * a method of a later part through the abstract declarations in GenBase.
 */
final class MethodGen extends GenStreamIO {
    MethodGen(CodeGen g, Proc p) {
        super(g, p, new Code(g.cf, p.params.size() + p.captured.size()));
        int n = 0;
        for (Var v : p.params) slots.put(v, n++);
        for (Var v : p.captured) slots.put(v, n++);
        for (String l : p.labels.keySet()) labels.put(l, code.label());
    }

    /** for the static initializer */
    MethodGen(CodeGen g, Proc p, boolean clinit) {
        super(g, p, new Code(g.cf, 0));
    }

    MethodGen(CodeGen g, OnUnit u) {
        super(g, u, new Code(g.cf, 0));
        for (String l : u.labels.keySet()) labels.put(l, code.label());
    }

    // ------------------------------------------------------- methods

    void genProc() {
        Proc p = (Proc) ctx;
        if (p.node.condMask >= 0) curMask = p.node.condMask;
        code.line(p.node.line);
        track(p.node.line);
        Label initL = code.label(), bodyL = code.label();
        boolean init = ctx.needsGotoHandler || p.entries != null;
        if (init) {
            code.jump(GOTO, initL);
            code.place(bodyL);
        }
        preinit();
        if (!p.params.isEmpty() && p.params.get(p.params.size() - 1).list) {
            varglistSlot = code.allocLocal(1);
            bx("takeVargs", "()" + OBJ);
            code.astore(varglistSlot);
        }
        initBlock(p.block, true);
        blockUnitsInit(p.node.body);
        unitsEnter(!p.isMain);
        Label tryStart = code.label(), tryEnd = code.label();
        code.place(tryStart);
        if (p.entries != null) {
            // which entry point was called: go to its ENTRY statement
            for (int k = 1; k < p.entries.size(); k++) {
                code.aload(slots.get(p.params.get(0)));
                code.iconst(0);
                code.op(LALOAD, 0);
                code.lconst(k);
                code.op(LCMP, -3);
                code.jump(IFEQ, entryLabel(p.entries.get(k).entryStmt));
            }
        }
        genStmts(p.node.body);
        code.line(p.node.endLine);
        if (p.ret.kind == Kind.VOID) {
            unitsLeave();
            code.op(RETURN, 0);
        } else {
            code.invokestatic(RT, "errNoReturn", "()" + RTEX);
            code.op(ATHROW, -1);
        }
        code.place(tryEnd);
        genGotoHandler(tryStart, tryEnd);
        unitsHandler(tryStart);
        if (init) {
            code.place(initL);
            code.initLocals();
            code.jump(GOTO, bodyL);
        }
        debugLocals(p.descriptor());
        cf.addMethod(p.method, p.descriptor(), code);
    }

    /** the LocalVariableTable: the PL/I variables this method holds in locals */
    void debugLocals(String methodDesc) {
        List<String> args = argDescs(methodDesc);
        for (Map.Entry<Var, Integer> e : slots.entrySet()) {
            Var v = e.getKey();
            if (!debugVisible(v)) continue;
            int sl = e.getValue();
            String d = sl < args.size() ? args.get(sl) : v.storageDesc();
            if (d.length() == 1) continue; // a primitive argument: not storage
            code.localVars.add(new Object[] {v.javaName, d, sl});
        }
    }

    Label entryLabel(EntryStmt e) {
        return entryLabels.computeIfAbsent(e, k -> code.label());
    }

    /** an entry point of a procedure with ENTRY statements: call the procedure's code */
    void genEntryStub() {
        Proc st = (Proc) ctx;
        Proc r = st.entryImpl;
        code.line(st.entryStmt != null ? st.entryStmt.line : r.node.line);
        code.lconst(st.entryIndex);
        makeCell(Type.BIN31);
        for (int i = 1; i < r.params.size(); i++) {
            Var v = r.params.get(i);
            Integer sl = slots.get(v);
            if (sl != null && st.params.contains(v)) {
                code.aload(sl);
            } else if (v.isArray() || !v.type.isData()) {
                code.aconstNull(); // not a parameter of this entry point
            } else {
                pushDefault(v.type);
                makeCell(v.type);
            }
        }
        for (Var c : r.captured) code.aload(slots.get(c));
        code.invokestatic(cls, r.method, r.descriptor());
        switch (r.ret.kind) {
            case VOID: code.op(RETURN, 0); break;
            case BIN: code.op(LRETURN, -2); break;
            case FLT: code.op(DRETURN, -2); break;
            default: code.op(ARETURN, -1);
        }
        debugLocals(st.descriptor());
        cf.addMethod(st.method, st.descriptor(), code);
    }

    void genOnUnit() {
        OnUnit u = (OnUnit) ctx;
        if (u.node.condMask >= 0) curMask = u.node.condMask;
        Label initL = code.label(), bodyL = code.label();
        boolean init = ctx.needsGotoHandler;
        if (init) {
            code.jump(GOTO, initL);
            code.place(bodyL);
        }
        preinit();
        blockUnitsInit(List.of(u.node.body));
        unitsEnter(true);
        Label tryStart = code.label(), tryEnd = code.label();
        code.place(tryStart);
        genStmt(u.node.body);
        unitsLeave();
        code.op(RETURN, 0);
        code.place(tryEnd);
        genGotoHandler(tryStart, tryEnd);
        unitsHandler(tryStart);
        if (init) {
            code.place(initL);
            code.initLocals();
            code.jump(GOTO, bodyL);
        }
        debugLocals("()V");
        cf.addMethod(u.method, "()V", code);
    }
}
