package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import java.util.ArrayList;
import java.util.List;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Code generation for IF, DO, SELECT, LEAVE and RETURN.
 */
abstract class GenControl extends GenStatements {
    GenControl(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    void genIf(IfStmt s) {
        Label els = code.label();
        cond(s.cond);
        code.jump(IFEQ, els);
        genStmt(s.then);
        if (s.otherwise != null) {
            Label end = code.label();
            code.jump(GOTO, end);
            code.place(els);
            genStmt(s.otherwise);
            code.place(end);
        } else {
            code.place(els);
        }
    }

    void genDo(DoStmt d) {
        List<Ref> built = appendLoops.loops.get(d);
        if (built == null) {
            genDo0(d);
            return;
        }
        // S = S || e in this loop appends to a StringBuilder; S gets its value when the loop ends,
        // and when an exception (a condition, a GO TO out of an ON-unit, STOP) leaves it
        for (Ref r : built) {
            int slot = code.allocLocal(1);
            code.newObject("java/lang/StringBuilder");
            code.op(DUP, 1);
            genRef(r);
            code.invokeInit("java/lang/StringBuilder", "(" + S + ")V");
            code.astore(slot);
            builders.put(r.var, slot);
        }
        Label start = code.label(), end = code.label(), handler = code.label(), after = code.label();
        code.place(start);
        genDo0(d);
        code.place(end);
        for (Ref r : built) builderToVar(r);
        code.jump(GOTO, after);
        code.placeHandler(handler);
        for (Ref r : built) builderToVar(r);
        code.op(ATHROW, -1);
        code.addHandler(start, end, handler, "java/lang/Throwable");
        code.place(after);
        for (Ref r : built) builders.remove(r.var);
    }

    /** S = the string in S's StringBuilder */
    void builderToVar(Ref r) {
        scalarAddress(r);
        code.aload(builders.get(r.var));
        code.invokevirtual("java/lang/StringBuilder", "toString", "()" + S);
        arrStore(r.var.type);
    }

    /**
     * S = S || e in a loop of AppendLoops: e is appended to S's StringBuilder, cut off at S's maximum
     * length; with STRINGSIZE enabled, only when it fits. Otherwise (and under the debugger) S gets the
     * builder's string, the assignment is made as any other, and the builder starts again from S.
     */
    void genAppend(AssignStmt a, Var v) {
        Ref t = (Ref) a.targets.get(0);
        int sb = builders.get(v), e = code.allocLocal(1);
        // S = S || e1 || e2 ...: the string appended is e1 || e2 ...
        List<Expr> parts = AppendLoops.appended(a.value);
        for (int i = 0; i < parts.size(); i++) {
            genAs(parts.get(i), Type.CHARVAR);
            if (i > 0) code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
        }
        code.astore(e);
        code.aload(sb);
        code.aload(e);
        code.iconst(v.type.len);
        code.invokestatic(RT, enabled(pli.runtime.Conds.STRINGSIZE) ? "appendFits" : "appendCut",
                "(Ljava/lang/StringBuilder;" + S + "I)Z");
        Label done = code.label();
        code.jump(IFNE, done);
        builderToVar(t);
        genStore(t, () -> {
            genAs(t, Type.CHARVAR);
            code.aload(e);
            code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
        }, a.value.type);
        code.aload(sb);
        code.iconst(0);
        code.invokevirtual("java/lang/StringBuilder", "setLength", "(I)V");
        code.aload(sb);
        genRef(t);
        code.invokevirtual("java/lang/StringBuilder", "append", "(" + S + ")Ljava/lang/StringBuilder;");
        code.op(POP, -1);
        code.place(done);
    }

    void genDo0(DoStmt d) {
        Loop lp = new Loop();
        lp.names = d.labels;
        lp.brk = code.label();
        lp.cont = code.label();
        lp.iterative = d.iterative;
        loops.push(lp);
        if (!d.iterative) {
            genStmts(d.body);
            code.place(lp.cont);
        } else {
            genLoop(d, lp, () -> genStmts(d.body));
        }
        loops.pop();
        code.place(lp.brk);
    }

    /** The loop machinery for DO and for repetitive data specifications. */
    void genLoop(DoStmt d, Loop lp, Runnable body) {
        if (d.more.isEmpty() && !d.once) {
            Label top = code.label();
            initSpec(d);
            code.place(top);
            testSpec(d, lp.brk);
            body.run();
            code.place(lp.cont);
            if (d.untilE != null) {
                cond(d.untilE);
                code.jump(IFNE, lp.brk);
            }
            if (d.thruEnd != null) {
                cond(d.thruEnd);
                code.jump(IFNE, lp.brk);
            }
            if (d.var != null) genStore(d.var, () -> genExpr(d.increment), d.increment.type);
            code.jump(GOTO, top);
            return;
        }
        // DO I = 1, 5 TO 9, 20 REPEAT ...: the specifications one after another, with one body;
        // 'which' says which specification is running, so ITERATE steps that one
        List<DoStmt> specs = new ArrayList<>();
        specs.add(d);
        specs.addAll(d.more);
        int n = specs.size();
        int which = code.allocLocal(1);
        Label[] init = new Label[n + 1], test = new Label[n], step = new Label[n];
        for (int k = 0; k < n; k++) {
            init[k] = code.label();
            test[k] = code.label();
            step[k] = code.label();
        }
        init[n] = lp.brk;
        Label bodyL = code.label();
        // every specification's TO and BY temporaries get a value first: the verifier
        // must see them set on every path into the shared body and steps
        for (DoStmt sp : specs) {
            if (sp.var == null) continue;
            for (Temp tp : new Temp[] {sp.toTemp, sp.byTemp}) {
                if (tp == null) continue;
                pushDefault(tp.type);
                tempStore(tp);
            }
        }
        for (int k = 0; k < n; k++) {
            DoStmt sp = specs.get(k);
            code.place(init[k]);
            code.iconst(k);
            code.istore(which);
            initSpec(sp);
            code.place(test[k]);
            testSpec(sp, init[k + 1]);
            code.jump(GOTO, bodyL);
        }
        code.place(bodyL);
        body.run();
        code.place(lp.cont);
        for (int k = 0; k < n; k++) {
            code.iload(which);
            code.iconst(k);
            code.jump(IF_ICMPEQ, step[k]);
        }
        code.jump(GOTO, lp.brk);
        for (int k = 0; k < n; k++) {
            DoStmt sp = specs.get(k);
            code.place(step[k]);
            if (sp.untilE != null) {
                cond(sp.untilE);
                code.jump(IFNE, init[k + 1]);
            }
            if (sp.once || sp.var == null) {
                code.jump(GOTO, init[k + 1]);
                continue;
            }
            if (sp.thruEnd != null) {
                cond(sp.thruEnd);
                code.jump(IFNE, init[k + 1]);
            }
            genStore(sp.var, () -> genExpr(sp.increment), sp.increment.type);
            code.jump(GOTO, test[k]);
        }
    }

    /** I = from; the TO and BY values are evaluated once, at the start */
    void initSpec(DoStmt d) {
        if (d.var == null) return;
        genStore(d.var, () -> genExpr(d.from), d.from.type);
        if (d.to != null) {
            genExpr(d.to);
            convertStore(d.to.type, d.var.type);
            tempStore(d.toTemp);
        }
        if (d.byTemp == null) return; // DO P = e REPEAT next, with a non-numeric P
        if (d.by != null) {
            genExpr(d.by);
            convertStore(d.by.type, d.byTemp.type);
        } else {
            code.lconst(1);
            convert(Type.BIN31, d.byTemp.type);
        }
        tempStore(d.byTemp);
    }

    /** go to done when I is past TO (in the direction of BY) or WHILE is false */
    void testSpec(DoStmt d, Label done) {
        if (d.var != null && d.to != null) {
            if (d.bySign == null) {
                Label neg = code.label(), go = code.label();
                cond(d.byNonNeg);
                code.jump(IFEQ, neg);
                cond(d.testUp);
                code.jump(IFNE, done);
                code.jump(GOTO, go);
                code.place(neg);
                cond(d.testDown);
                code.jump(IFNE, done);
                code.place(go);
            } else if (d.bySign >= 0) {
                cond(d.testUp);
                code.jump(IFNE, done);
            } else {
                cond(d.testDown);
                code.jump(IFNE, done);
            }
        }
        if (d.whileE != null) {
            cond(d.whileE);
            code.jump(IFEQ, done);
        }
    }

    void genLeave(LeaveStmt l) {
        String what = l.iterate ? "ITERATE" : "LEAVE";
        for (Loop lp : loops) {
            boolean match = l.target == null ? lp.iterative : lp.names.contains(l.target);
            if (!match) continue;
            if (l.iterate && !lp.iterative)
                throw err(l.line, "ITERATE " + l.target + " refers to a non-iterative DO group");
            for (int i = activeUnitBlocks.size() - 1; i >= lp.blockDepth; i--)
                blockUnitsLeave(blockUnitSlots.get(activeUnitBlocks.get(i)));
            code.jump(GOTO, l.iterate ? lp.cont : lp.brk);
            return;
        }
        if (l.target != null) throw err(l.line, what + " " + l.target + ": no enclosing DO group has that label");
        throw err(l.line, what + " is not inside a loop");
    }

    void genSelect(SelectStmt s) {
        if (s.subject != null) {
            genExpr(s.subject);
            tempStore(s.subjectTemp);
        }
        Label end = code.label();
        for (When w : s.whens) {
            Label body = code.label(), next = code.label();
            for (Expr c : w.conds) {
                cond(c);
                code.jump(IFNE, body);
            }
            code.jump(GOTO, next);
            code.place(body);
            genStmt(w.body);
            code.jump(GOTO, end);
            code.place(next);
        }
        if (s.hasOtherwise) {
            genStmt(s.otherwise);
        } else {
            bi("selectFail", "()" + RTEX);
            code.op(ATHROW, -1);
        }
        code.place(end);
    }

    void genReturn(ReturnStmt r) {
        if (ctx instanceof OnUnit || r.value == null) {
            unitsLeave();
            code.op(RETURN, 0);
            return;
        }
        Type rt = ((Proc) ctx).ret;
        genExpr(r.value);
        convertStore(r.value.type, rt);
        unitsLeave();
        switch (rt.kind) {
            case BIN: code.op(LRETURN, -2); break;
            case FLT: code.op(DRETURN, -2); break;
            default: code.op(ARETURN, -1);
        }
    }
}
