package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.Map;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Code generation for expressions: operators, comparisons and references.
 */
abstract class GenExpr extends GenBase {
    GenExpr(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    // ---------------------------------------------------- expressions

    void genExpr(Expr e) {
        if (e instanceof NumLit) {
            String text = ((NumLit) e).text.replaceAll("#.*", ""); // 1011B is 11#S4 (see Resolver.literalType)
            switch (e.type.kind) {
                case BIN: {
                    String digits = text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
                    code.lconst(Long.parseLong(digits));
                    return;
                }
                case FLT: code.dconst(Double.parseDouble(text)); return;
                case CPLX:
                    // an imaginary constant: 2I, 1.5E3I
                    code.dconst(0);
                    code.dconst(Double.parseDouble(text.substring(0, text.length() - 1)));
                    bi("cplx2", "(DD)Ljava/lang/Object;");
                    return;
                default:
                    code.sconst(text);
                    code.iconst(-1);
                    code.invokestatic(RT, "strToDec", "(" + S + "I)" + BDD);
                    return;
            }
        }
        if (e instanceof StrLit) {
            code.sconst(((StrLit) e).value);
            return;
        }
        if (e instanceof Temp) {
            tempLoad((Temp) e);
            return;
        }
        if (e instanceof Ref) {
            genRef((Ref) e);
            return;
        }
        if (e instanceof Unary) {
            genUnary((Unary) e);
            return;
        }
        genBinary((Binary) e);
    }

    void genRef(Ref r) {
        switch (r.kind) {
            case SCALAR:
                scalarAddress(r);
                arrLoad(r.type);
                return;
            case ELEMENT:
                elementAddress(r);
                arrLoad(r.type);
                return;
            case ARRAY:
                storage(r);
                return;
            case CALL:
                genCall(r);
                return;
            case ENTRYVAL:
                genEntryValue(r.proc, r.line);
                return;
            case LABEL:
                genLabelValue(r);
                return;
            default:
                genBuiltin(r);
        }
    }

    /** a label constant (or an element of a subscripted label) as a LABEL value */
    void genLabelValue(Ref r) {
        if (r.extra instanceof LabelInfo) {
            LabelInfo li = (LabelInfo) r.extra;
            code.iconst(li.id);
            code.sconst(li.name);
            bi("labelVal", "(I" + S + ")" + OBJ);
            return;
        }
        @SuppressWarnings("unchecked")
        java.util.TreeMap<Long, LabelInfo> m = (java.util.TreeMap<Long, LabelInfo>) r.extra;
        genAs(r.args.get(0), Type.BIN31);
        int sl = code.allocLocal(2);
        code.lstore(sl);
        Label end = code.label();
        for (Map.Entry<Long, LabelInfo> e : m.entrySet()) {
            Label next = code.label();
            code.lload(sl);
            code.lconst(e.getKey());
            code.op(LCMP, -3);
            code.jump(IFNE, next);
            code.iconst(e.getValue().id);
            code.sconst(e.getValue().name);
            bi("labelVal", "(I" + S + ")" + OBJ);
            code.jump(GOTO, end);
            code.place(next);
        }
        code.lload(sl);
        code.sconst(r.names.get(0));
        bi("labelRange", "(J" + S + ")" + RTEX);
        code.op(ATHROW, -1);
        code.place(end);
    }

    void genUnary(Unary u) {
        if (u.op.equals("^")) {
            if (u.type.kind == Kind.BIT) {
                genExpr(u.e);
                code.invokestatic(RT, "bitNot", "(" + S + ")" + S);
            } else {
                cond(u.e);
                code.iconst(1);
                code.op(IXOR, -1);
            }
            return;
        }
        genAs(u.e, u.type);
        if (u.op.equals("-")) {
            switch (u.type.kind) {
                case CPLX: bi("cNeg", "(Ljava/lang/Object;)Ljava/lang/Object;"); break;
                case BIN: code.op(LNEG, 0); break;
                case FLT: code.op(DNEG, 0); break;
                default: code.invokevirtual(BD, "negate", "()" + BDD);
            }
        }
    }

    void genBinary(Binary x) {
        Type ot = x.operandType;
        switch (x.op) {
            case "+":
            case "-":
            case "*": {
                if (ot.kind == Kind.PTR) {
                    // pointer arithmetic, in bytes
                    Type lt = x.l.type, rt = x.r.type;
                    if (lt.kind == Kind.PTR && rt.kind == Kind.PTR) {
                        genExpr(x.l);
                        genExpr(x.r);
                        bp("diff", "(" + OBJ + OBJ + ")J");
                        return;
                    }
                    Expr pe = lt.kind == Kind.PTR ? x.l : x.r, ne = lt.kind == Kind.PTR ? x.r : x.l;
                    genExpr(pe);
                    genAs(ne, Type.bin(63));
                    if (x.op.equals("-")) code.op(LNEG, 0);
                    bp("add", "(" + OBJ + "J)" + OBJ);
                    return;
                }
                genAs(x.l, ot);
                genAs(x.r, ot);
                switch (ot.kind) {
                    case CPLX: bi(x.op.equals("+") ? "cAdd" : x.op.equals("-") ? "cSub" : "cMul", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"); break;
                    case BIN:
                        // UNSIGNED FIXED BIN(64): modulo 2**64
                        if (ot.u64()) code.op(x.op.equals("+") ? LADD : x.op.equals("-") ? LSUB : LMUL, -2);
                        else bi(x.op.equals("+") ? "addL" : x.op.equals("-") ? "subL" : "mulL", "(JJ)J");
                        break;
                    case FLT: bi(x.op.equals("+") ? "addD" : x.op.equals("-") ? "subD" : "mulD", "(DD)D"); break;
                    default:
                        code.invokevirtual(BD, x.op.equals("+") ? "add" : x.op.equals("-") ? "subtract" : "multiply",
                                "(" + BDD + ")" + BDD);
                }
                return;
            }
            case "/": {
                genAs(x.l, ot);
                genAs(x.r, ot);
                if (ot.kind == Kind.CPLX) bi("cDiv", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                else if (ot.kind == Kind.FLT) code.invokestatic(RT, "divD", "(DD)D");
                else code.invokestatic(RT, "divB", "(" + BDD + BDD + ")" + BDD);
                return;
            }
            case "**": {
                switch (ot.kind) {
                    case CPLX:
                        genAs(x.l, ot);
                        genAs(x.r, ot);
                        bi("cPow", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                        break;
                    case BIN:
                        genAs(x.l, Type.BIN31);
                        genAs(x.r, Type.BIN31);
                        code.invokestatic(RT, "powL", "(JJ)J");
                        break;
                    case DEC:
                        genAs(x.l, Type.DECDYN);
                        genAs(x.r, Type.BIN31);
                        code.invokestatic(RT, "powB", "(" + BDD + "J)" + BDD);
                        break;
                    default:
                        genAs(x.l, ot);
                        genAs(x.r, ot);
                        code.invokestatic(RT, "powD", "(DD)D");
                }
                return;
            }
            case "=":
            case "^=":
            case "<":
            case ">":
            case "<=":
            case ">=": {
                genAs(x.l, ot);
                genAs(x.r, ot);
                compareOp(ot, x.op);
                return;
            }
            case "&":
            case "|":
            case "^":
                if (ot.kind == Kind.BIT) {
                    genAs(x.l, x.lBits != null ? x.lBits : ot);
                    genAs(x.r, x.rBits != null ? x.rBits : ot);
                    code.invokestatic(RT, x.op.equals("&") ? "bitAnd" : x.op.equals("|") ? "bitOr" : "bitXor", "(" + S + S + ")" + S);
                } else {
                    cond(x.l);
                    cond(x.r);
                    code.op(x.op.equals("&") ? IAND : x.op.equals("|") ? IOR : IXOR, -1);
                }
                return;
            case "||":
                genAs(x.l, ot);
                genAs(x.r, ot);
                code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
                return;
            default:
                throw err(x.line, "internal: operator " + x.op);
        }
    }

    /** ASSERT: if it fails, RT.assertFail raises ASSERTION (ONCODE 431-436); after its ON-unit, the next statement */
    void genAssert(AssertStmt a) {
        Label ok = code.label();
        int sa = -1, sb = -1;
        Type ot = null;
        switch (a.kind) {
            case "TRUE": cond(a.test); code.jump(IFNE, ok); break;
            case "FALSE": cond(a.test); code.jump(IFEQ, ok); break;
            case "COMPARE": {
                // each value is found once: kept for the comparison and for ONACTUAL and ONEXPECTED
                ot = a.cmp.operandType;
                genAs(a.cmp.l, ot);
                sa = keep(ot);
                genAs(a.cmp.r, ot);
                sb = keep(ot);
                reload(ot, sa);
                reload(ot, sb);
                compareOp(ot, a.cmp.op);
                code.jump(IFNE, ok);
                break;
            }
            default: // UNREACHABLE
        }
        int base = a.kind.equals("COMPARE") ? 435 : a.kind.equals("UNREACHABLE") ? 433 : 431;
        code.iconst(base + (a.text != null ? 1 : 0));
        code.sconst("ASSERT " + a.kind);
        if (a.text != null) genAs(a.text, Type.CHARVAR);
        else code.op(ACONST_NULL, 1);
        boolean text = ot != null && !(ot.kind == Kind.CHAR && ot.wide());
        for (int k : new int[] {sa, sb}) {
            if (text) {
                reload(ot, k);
                convert(ot, Type.CHARVAR);
            } else {
                code.op(ACONST_NULL, 1);
            }
        }
        if (ot != null) code.sconst(a.op);
        else code.op(ACONST_NULL, 1);
        code.sconst(a.pkg);
        bi("assertFail", "(I" + S + S + S + S + S + S + ")V");
        code.place(ok);
    }

    /** the value of type t on the stack, kept in a new local: its slot */
    int keep(Type t) {
        switch (t.kind) {
            case BIN: { int k = code.allocLocal(2); code.lstore(k); return k; }
            case FLT: { int k = code.allocLocal(2); code.dstore(k); return k; }
            case BOOL: { int k = code.allocLocal(1); code.istore(k); return k; }
            default: { int k = code.allocLocal(1); code.astore(k); return k; }
        }
    }

    void reload(Type t, int k) {
        switch (t.kind) {
            case BIN: code.lload(k); break;
            case FLT: code.dload(k); break;
            case BOOL: code.iload(k); break;
            default: code.aload(k);
        }
    }

    /** the two values of type ot on the stack compared with op (= ^= < > <= >=): 1 if true, else 0 */
    void compareOp(Type ot, String op) {
        switch (ot.kind) {
            case BIN: code.op(LCMP, -3); break;
            case FLT: code.op(DCMPL, -3); break;
            case PTR: code.invokestatic(RT, "ptrCmp", "(Ljava/lang/Object;Ljava/lang/Object;)I"); break;
            case LABEL: code.invokestatic(RT, "labelCmp", "(Ljava/lang/Object;Ljava/lang/Object;)I"); break;
            case JOBJ: bj("same", "(Ljava/lang/Object;Ljava/lang/Object;)I"); break;
            case CPLX: code.invokestatic(RT, "cCmp", "(Ljava/lang/Object;Ljava/lang/Object;)I"); break;
            case DEC: code.invokevirtual(BD, "compareTo", "(" + BDD + ")I"); break;
            case CHAR: code.invokestatic(RT, "cmpStr", "(" + S + S + ")I"); break;
            case BIT: code.invokestatic(RT, "cmpBit", "(" + S + S + ")I"); break;
            default: code.op(ISUB, -1);
        }
        int br;
        switch (op) {
            case "=": br = IFEQ; break;
            case "^=": br = IFNE; break;
            case "<": br = IFLT; break;
            case ">": br = IFGT; break;
            case "<=": br = IFLE; break;
            default: br = IFGE;
        }
        Label t = code.label(), end = code.label();
        code.jump(br, t);
        code.iconst(0);
        code.jump(GOTO, end);
        code.place(t);
        code.iconst(1);
        code.place(end);
    }
}
