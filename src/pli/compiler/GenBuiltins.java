package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.List;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Code generation for built-in functions and pseudovariables.
 */
abstract class GenBuiltins extends GenBuiltinCases {
    GenBuiltins(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    // ------------------------------------------------------- builtins

    void bi(String name, String desc) {
        code.invokestatic(RT, name, desc);
    }

    /** the century window, argument i if given: (window, true), else (0, false) for the default */
    void genWindow(List<Expr> a, int i) {
        if (a.size() > i) {
            genAs(a.get(i), Type.BIN31);
            code.iconst(1);
        } else {
            code.lconst(0);
            code.iconst(0);
        }
    }

    void bx(String name, String desc) {
        code.invokestatic("pli/runtime/RTX", name, desc);
    }

    void bp(String name, String desc) {
        code.invokestatic("pli/runtime/Ptrs", name, desc);
    }

    /** the value (of type t) on the stack: its internal representation, as a bit string */
    void unspecOf(Type t, int line) {
        if (t.numericPic()) {
            convert(t, Type.CHARVAR);
            t = Type.chr(pli.runtime.Pic.of(t.pic).len, false);
        }
        switch (t.kind) {
            case BIN:
                if (t.decimalBase && t.ord() == null) {
                    convert(t, Type.dec(t.prec, 0));
                    code.iconst(t.prec);
                    code.iconst(0);
                    bx("unspecB", "(" + BDD + "II)" + S);
                } else {
                    code.iconst(t.bytes() * 8);
                    bx("unspecL", "(JI)" + S);
                }
                return;
            case DEC:
                code.iconst(t.prec);
                code.iconst(Math.max(t.scale, 0));
                bx("unspecB", "(" + BDD + "II)" + S);
                return;
            case FLT:
                code.iconst(t.prec <= 6 ? 32 : 64);
                bx("unspecD", "(DI)" + S);
                return;
            case CPLX: bx("unspecC", "(" + OBJ + ")" + S); return;
            case CHAR:
                if (t.uchar()) {
                    // UCHAR: its UTF-8 bytes (after a 2-byte count of characters, if VARYING); UCHAR(n): its 4n bytes
                    code.iconst((t.flags & Type.VARZ) != 0 ? 2 : t.varying ? 1 : 0);
                    code.iconst(t.len);
                    bx("unspecU", "(" + S + "II)" + S);
                    return;
                }
                code.iconst(t.wide() ? 1 : 0);
                code.iconst(t.varying ? 1 : 0);
                code.iconst((t.flags & Type.VARZ) != 0 ? 1 : 0);
                bx("unspecS", "(" + S + "III)" + S);
                return;
            case BIT: return;
            case BOOL: bi("boolToBit", "(I)" + S); return;
            case PTR: code.iconst(t.bytes() * 8); bx("unspecP", "(" + OBJ + "I)" + S); return;
            default: throw err(line, "UNSPEC of a " + t + " is not supported");
        }
    }

    /** the bit string on the stack: the value of type t it represents */
    void fromBits(Type t, int line) {
        if (t.uchar()) {
            // UTF-8 bytes (see unspecOf), as a UCHAR value
            code.iconst((t.flags & Type.VARZ) != 0 ? 2 : t.varying ? 1 : 0);
            code.iconst(Math.max(t.len, 0));
            bx("bitsToUchar", "(" + S + "II)" + S);
            return;
        }
        if (t.numericPic()) {
            int n = pli.runtime.Pic.of(t.pic).len;
            code.iconst(0);
            code.iconst(0);
            code.iconst(0);
            code.iconst(n);
            bx("bitsToS", "(" + S + "IIII)" + S);
            code.sconst(t.pic);
            if (t.kind == Kind.DEC) bx("picValueB", "(" + S + S + ")" + BDD);
            else bx("picValueD", "(" + S + S + ")D");
            return;
        }
        switch (t.kind) {
            case BIN:
                if (t.decimalBase && t.ord() == null) {
                    code.iconst(t.prec);
                    code.iconst(0);
                    bx("bitsToB", "(" + S + "II)" + BDD);
                    code.invokevirtual(BD, "longValue", "()J");
                } else {
                    code.iconst(t.bytes() * 8);
                    bx((t.flags & Type.UNSIGNED) != 0 ? "bitsToU" : "bitsToL", "(" + S + "I)J");
                }
                return;
            case DEC:
                code.iconst(t.prec);
                code.iconst(Math.max(t.scale, 0));
                bx("bitsToB", "(" + S + "II)" + BDD);
                return;
            case FLT:
                code.iconst(t.prec <= 6 ? 32 : 64);
                bx("bitsToD", "(" + S + "I)D");
                return;
            case CPLX: bx("bitsToC", "(" + S + ")" + OBJ); return;
            case CHAR:
                code.iconst(t.wide() ? 1 : 0);
                code.iconst(t.varying ? 1 : 0);
                code.iconst((t.flags & Type.VARZ) != 0 ? 1 : 0);
                code.iconst(Math.max(t.len, 0));
                bx("bitsToS", "(" + S + "IIII)" + S);
                return;
            case BIT:
                if (t.len >= 0) {
                    code.iconst(t.len);
                    bi("fitBit", "(" + S + "I)" + S);
                }
                return;
            case PTR: code.iconst(t.bytes() * 8); bx("bitsToP", "(" + S + "I)" + OBJ); return;
            default: throw err(line, "UNSPEC of a " + t + " is not supported");
        }
    }

    /** push the bit string of the members of structure reference x, one after another */
    @SuppressWarnings("unchecked")
    void unspecStruct(Ref x) {
        code.sconst("");
        for (Ref lr : (List<Ref>) x.extra) {
            genExpr(lr);
            unspecOf(lr.type, x.line);
            code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
        }
    }

    /** the JSON built-ins: calls of pli.runtime.Json (see JsonArgs for the variable's shape) */
    void genJson(Ref r, String n, List<Expr> a) {
        final String J = "pli/runtime/Json";
        genExpr(a.get(0));
        genAs(a.get(1), Type.BIN31);
        String punct = n.endsWith("OBJECTSTART") ? "{" : n.endsWith("OBJECTEND") ? "}" : n.endsWith("ARRAYSTART") ? "["
                : n.endsWith("ARRAYEND") ? "]" : n.endsWith("COLON") ? ":" : n.endsWith("COMMA") ? "," : null;
        if (punct != null) {
            code.sconst(punct);
            code.sconst(n);
            code.invokestatic(J, n.startsWith("JSONPUT") ? "putChar" : "getChar", "(" + OBJ + "J" + S + S + ")J");
            return;
        }
        if (n.equals("JSONVALID")) {
            code.invokestatic(J, "valid", "(" + OBJ + "J)J");
            return;
        }
        boolean member = n.endsWith("MEMBER"), put = n.startsWith("JSONPUT");
        JsonArgs.Arg g = (JsonArgs.Arg) r.extra;
        if (g == null) { // JSONGETVALUE(p, n), JSONGETMEMBER(p, n): read over it
            code.iconst(member ? 1 : 0);
            code.sconst(n);
            code.invokestatic(J, "skip", "(" + OBJ + "JZ" + S + ")J");
            return;
        }
        pushShape(g, put);
        if (member) code.sconst(g.name);
        else code.op(ACONST_NULL, 1);
        if (put) {
            code.sconst(n);
            code.invokestatic(J, "putValue", "(" + OBJ + "J" + S + "[" + OBJ + "[" + OBJ + S + S + ")J");
            return;
        }
        genJsonGet(g, n);
    }

    /** XMLCHAR(x, p, n) and XMLSCRUB(p, m, q, n) */
    void genXml(Ref r, String n, List<Expr> a) {
        final String X = "pli/runtime/Xml";
        if (n.equals("XMLCHAR")) {
            JsonArgs.Arg g = (JsonArgs.Arg) r.extra;
            genExpr(a.get(1));
            genAs(a.get(2), Type.BIN31);
            pushShape(g, true);
            code.sconst(g.name);
            code.invokestatic(X, "xmlChar", "(" + OBJ + "J" + S + "[" + OBJ + "[" + OBJ + S + ")J");
            return;
        }
        genExpr(a.get(0));
        genAs(a.get(1), Type.BIN31);
        genExpr(a.get(2));
        genAs(a.get(3), Type.BIN31);
        code.invokestatic(X, "scrub", "(" + OBJ + "J" + OBJ + "J)J");
    }

    /** PLISAXA(e, p, x, n [, c]) and PLISAXB(e, p, x [, c]): the events are the ENTRY values of e's members */
    void genSax(Ref r, String n, List<Expr> a) {
        @SuppressWarnings("unchecked")
        List<Ref> leaves = (List<Ref>) r.extra;
        code.iconst(leaves.size());
        code.anewarray("java/lang/Object");
        for (int i = 0; i < leaves.size(); i++) {
            code.op(DUP, 1);
            code.iconst(i);
            genExpr(leaves.get(i));
            code.op(AASTORE, -3);
        }
        genExpr(a.get(1));
        boolean buf = n.equals("PLISAXA");
        if (buf) {
            genExpr(a.get(2));
            genAs(a.get(3), Type.BIN31);
        } else {
            genAs(a.get(2), Type.CHARVAR);
        }
        int c = buf ? 4 : 3;
        if (a.size() > c) genAs(a.get(c), Type.BIN31);
        else code.lconst(-1);
        if (buf) code.invokestatic("pli/runtime/Sax", "saxa", "([" + OBJ + OBJ + OBJ + "JJ)V");
        else code.invokestatic("pli/runtime/Sax", "saxb", "([" + OBJ + OBJ + S + "J)V");
    }

    /** the shape, leaves and prefix subscripts of a JSON or XML built-in's variable */
    void pushShape(JsonArgs.Arg g, boolean put) {
        code.sconst(g.shape);
        code.iconst(g.leaves.size());
        code.anewarray("java/lang/Object");
        for (int i = 0; i < g.leaves.size(); i++) {
            Ref lr = g.leaves.get(i);
            code.op(DUP, 1);
            code.iconst(i);
            if (lr.kind == RefKind.ARRAY) {
                storage(lr);
            } else if (put) {
                // the value, as a string for Json to write in JSON's form
                genExpr(lr);
                Type t = lr.type;
                if (t.isBitLike()) convert(t, Type.bit(-1));
                else convert(t, Type.CHARVAR);
            } else {
                code.op(ACONST_NULL, 1);
            }
            code.op(AASTORE, -3);
        }
        code.iconst(g.prefix.size());
        code.anewarray("java/lang/Object");
        for (int i = 0; i < g.prefix.size(); i++) {
            code.op(DUP, 1);
            code.iconst(i);
            genAs(g.prefix.get(i), Type.BIN31);
            code.invokestatic("java/lang/Long", "valueOf", "(J)Ljava/lang/Long;");
            code.op(AASTORE, -3);
        }
    }

    /** JSONGETVALUE and JSONGETMEMBER with a variable: the call, after its arguments, and the stores */
    void genJsonGet(JsonArgs.Arg g, String n) {
        final String J = "pli/runtime/Json";
        code.iconst(res.json.runtimeFlags());
        code.sconst(n);
        code.invokestatic(J, "getValue", "(" + OBJ + "J" + S + "[" + OBJ + "[" + OBJ + S + "I" + S + ")" + OBJ);
        // store each scalar item that the text gave a value for, converting it as an assignment does
        int got = code.allocLocal(1);
        code.astore(got);
        for (int i = 0; i < g.leaves.size(); i++) {
            Ref lr = g.leaves.get(i);
            if (lr.kind == RefKind.ARRAY) continue;
            final int k = i;
            Label none = code.label();
            code.aload(got);
            code.iconst(k);
            code.invokestatic(J, "has", "(" + OBJ + "I)I");
            code.jump(IFEQ, none);
            genStore(lr, () -> {
                code.aload(got);
                code.iconst(k);
                code.invokestatic(J, "value", "(" + OBJ + "I)" + S);
            }, Type.CHARVAR);
            code.place(none);
        }
        code.aload(got);
        code.invokestatic(J, "read", "(" + OBJ + ")J");
    }

    void genBuiltin(Ref r) {
        List<Expr> a = r.args;
        Type rt = r.type;
        String n = r.builtin;
        if (rt.kind == Kind.CPLX && a.size() == 1 && !n.matches("CONJG|FIXED|FLOAT|BINARY|DECIMAL|SUM|PROD")) {
            // SQRT EXP LOG SIN COS TAN SINH COSH TANH of a complex value
            genAs(a.get(0), rt);
            code.sconst(n);
            bi("cFunc", "(Ljava/lang/Object;" + S + ")Ljava/lang/Object;");
            return;
        }
        Builtins.Simple sm = Builtins.simpleOf(n);
        if (sm != null) {
            StringBuilder d = new StringBuilder("(");
            String method = sm.method;
            for (int i = 0; i < a.size(); i++) {
                char k = sm.args.charAt(i);
                if (k == 'Q') k = a.get(i).type.kind == Kind.PTR ? 'P' : 'S';
                switch (k) {
                    case 'U':
                        // CHARACTER (UTF-8) or WIDECHAR (UTF-16): the method for WIDECHAR ends in W
                        if (a.get(i).type.wide()) {
                            genAs(a.get(i), Builtins.WCHARVAR);
                            method += "W";
                        } else {
                            genAs(a.get(i), Type.CHARVAR);
                        }
                        d.append(S);
                        break;
                    case 'S': genAs(a.get(i), Type.CHARVAR); d.append(S); break;
                    case 'D': genAs(a.get(i), Type.FLT16); d.append('D'); break;
                    case 'P': case 'A': genExpr(a.get(i)); d.append(OBJ); break;
                    default: genAs(a.get(i), Type.bin(63)); d.append('J');
                }
            }
            d.append(')').append("SBWUGY".indexOf(sm.ret) >= 0 ? S : sm.ret == 'P' ? OBJ : sm.ret == 'D' ? "D" : sm.ret == 'V' ? "V" : "J");
            bx(method, d.toString());
            return;
        }
        if (n.startsWith("XML")) {
            genXml(r, n, a);
            return;
        }
        if (n.startsWith("PLISAX")) {
            genSax(r, n, a);
            return;
        }
        if (n.startsWith("PLISRT")) {
            Builtins.SortArgs sa = (Builtins.SortArgs) r.extra;
            genStore((Ref) a.get(3), () -> {
                genAs(a.get(0), Type.CHARVAR);
                genAs(a.get(1), Type.CHARVAR);
                if (sa.e15 != null) genExpr(sa.e15);
                else code.op(ACONST_NULL, 1);
                if (sa.e35 != null) genExpr(sa.e35);
                else code.op(ACONST_NULL, 1);
                code.iconst(sa.e35Len);
                if (sa.prefix != null) genAs(sa.prefix, Type.CHARVAR);
                else code.op(ACONST_NULL, 1);
                code.sconst(n);
                code.invokestatic("pli/runtime/Sort", "run", "(" + S + S + OBJ + OBJ + "I" + S + S + ")J");
            }, Type.BIN31);
            return;
        }
        if (n.startsWith("JSON")) {
            genJson(r, n, a);
            return;
        }
        switch (n) {
            case "REAL":
            case "IMAG":
                if (a.get(0).type.kind != Kind.CPLX) {
                    if (n.equals("REAL")) genAs(a.get(0), rt);
                    else pushDefault(rt);
                    return;
                }
                genExpr(a.get(0));
                bi(n.equals("REAL") ? "cRe" : "cIm", "(Ljava/lang/Object;)D");
                convert(Type.FLT16, rt);
                return;
            case "CONJG":
                genAs(a.get(0), rt);
                bi("cConjg", "(Ljava/lang/Object;)Ljava/lang/Object;");
                return;
            case "CPLX":
                genAs(a.get(0), Type.FLT16);
                genAs(a.get(1), Type.FLT16);
                bi("cplx2", "(DD)Ljava/lang/Object;");
                fit(rt);
                return;
            case "ABS":
                if (a.get(0).type.kind == Kind.CPLX) {
                    genExpr(a.get(0));
                    bi("cAbs", "(Ljava/lang/Object;)D");
                    return;
                }
                genAs(a.get(0), rt);
                if (rt.kind == Kind.BIN) code.invokestatic("java/lang/Math", "abs", "(J)J");
                else if (rt.kind == Kind.FLT) code.invokestatic("java/lang/Math", "abs", "(D)D");
                else code.invokevirtual(BD, "abs", "()" + BDD);
                return;
            case "SIGN": {
                Type x = TypeRules.arithOperand(a.get(0).type, r.line);
                genAs(a.get(0), x);
                if (x.kind == Kind.BIN) {
                    code.invokestatic("java/lang/Long", "signum", "(J)I");
                    code.op(I2L, 1);
                } else if (x.kind == Kind.FLT) {
                    code.invokestatic("java/lang/Math", "signum", "(D)D");
                    code.op(D2L, 0);
                } else {
                    code.invokevirtual(BD, "signum", "()I");
                    code.op(I2L, 1);
                }
                return;
            }
            case "MOD":
            case "REM": {
                genAs(a.get(0), rt);
                genAs(a.get(1), rt);
                boolean mod = n.equals("MOD");
                switch (rt.kind) {
                    case BIN: bi(mod ? "modL" : "remL", "(JJ)J"); break;
                    case FLT:
                        if (mod) bi("modD", "(DD)D");
                        else code.op(115 /* DREM */, -2);
                        break;
                    default:
                        if (mod) bi("modB", "(" + BDD + BDD + ")" + BDD);
                        else code.invokevirtual(BD, "remainder", "(" + BDD + ")" + BDD);
                }
                return;
            }
            case "MAX":
            case "MIN": {
                String m = n.equals("MAX") ? "max" : "min";
                genAs(a.get(0), rt);
                for (int i = 1; i < a.size(); i++) {
                    genAs(a.get(i), rt);
                    switch (rt.kind) {
                        case BIN:
                            if (rt.u64()) bx(m + "U64", "(JJ)J");
                            else code.invokestatic("java/lang/Math", m, "(JJ)J");
                            break;
                        case FLT: code.invokestatic("java/lang/Math", m, "(DD)D"); break;
                        default: code.invokevirtual(BD, m, "(" + BDD + ")" + BDD);
                    }
                }
                fit(rt);
                return;
            }
            case "SQRT": genAs(a.get(0), rt); bi("sqrt", "(D)D"); return;
            case "ATANH": genAs(a.get(0), rt); bi("atanh", "(D)D"); return;
            case "SCRUBOUT":
                genAs(a.get(0), Type.CHARVAR);
                genAs(a.get(1), Type.CHARVAR);
                if (a.size() > 2) genAs(a.get(2), Type.BIN31);
                else code.lconst(1);
                bx("scrubout", "(" + S + S + "J)" + S);
                return;
            case "REPLACEBY2":
                for (int i = 0; i < 3; i++) genAs(a.get(i), Type.CHARVAR);
                bx("replaceby2", "(" + S + S + S + ")" + S);
                return;
            case "SUBTO":
                genAs(a.get(0), rt);
                genAs(a.get(1), Type.BIN31);
                if (a.size() == 3) {
                    genAs(a.get(2), Type.BIN31);
                    bx("subto", "(" + S + "JJ)" + S);
                } else {
                    bi("substr2", "(" + S + "J)" + S);
                }
                return;
            case "VALIDDATE":
            case "REPATTERN": {
                // VALIDDATE(d [, p [, w]]);  REPATTERN(d, p [, q [, w]])
                genAs(a.get(0), Type.CHARVAR);
                int pats = n.equals("VALIDDATE") ? 1 : 2;
                for (int i = 1; i <= pats; i++) {
                    if (a.size() > i) genAs(a.get(i), Type.CHARVAR);
                    else code.op(ACONST_NULL, 1);
                }
                genWindow(a, pats + 1);
                if (n.equals("VALIDDATE")) bx("validdate", "(" + S + S + "JZ)" + S);
                else bx("repattern", "(" + S + S + S + "JZ)" + S);
                return;
            }
            case "Y4DATE": case "Y4YEAR": case "Y4JULIAN":
                genAs(a.get(0), Type.CHARVAR);
                genWindow(a, 1);
                bx(n.toLowerCase(), "(" + S + "JZ)" + S);
                return;
            case "DAYSTOSECS":
                genAs(a.get(0), Type.FLT16);
                code.dconst(86400);
                code.op(DMUL, -2);
                return;
            case "SECSTODAYS":
                genAs(a.get(0), Type.FLT16);
                bx("secsToDays", "(D)J");
                return;
            case "UTF8":
                genAs(a.get(0), Type.CHARVAR);
                bx("utf8", "(" + S + ")" + S);
                return;
            case "RAISE2":
            case "LOWER2":
                genAs(a.get(0), Type.bin(63));
                genAs(a.get(1), Type.BIN31);
                bx(n.toLowerCase(), "(JJ)J");
                return;
            case "ONCOUNT":
                code.lconst(0); // conditions are handled one at a time
                return;
            case "ONSUBCODE": bx("onsubcode", "()J"); return;
            case "ONWCHAR": bx("onwchar", "()" + S); return;
            case "ONWSOURCE": bx("onwsource", "()" + S); return;
            case "LOCATION": case "BITLOCATION":
                code.lconst((Long) r.extra);
                return;
            case "SAMEKEY":
                genExpr(a.get(0));
                code.op(POP, -1);
                code.sconst("0"); // keys are unique in keyed files here: no record has the same key as the next
                return;
            case "UNALLOCATED":
                genExpr(a.get(0));
                bx("unallocated", "(" + OBJ + ")" + S);
                return;
            case "HEXIMAGE":
            case "HEXIMAGE8":
                genExpr(a.get(0));
                genAs(a.get(1), Type.BIN31);
                if (a.size() > 2) genAs(a.get(2), Type.CHARVAR);
                else code.op(ACONST_NULL, 1);
                bx("heximage", "(" + OBJ + "J" + S + ")" + S);
                if (n.equals("HEXIMAGE8")) bx("utf8Text", "(" + S + ")" + S);
                return;
            case "CHARGRAPHIC":
                genAs(a.get(0), Builtins.WCHARVAR);
                if (a.size() > 1) {
                    genAs(a.get(1), Type.BIN31);
                    bx("chargraphic", "(" + S + "J)" + S);
                }
                return;
            case "COMPARE":
            case "PLIMOVE":
                genExpr(a.get(0));
                genExpr(a.get(1));
                genAs(a.get(2), Type.BIN31);
                if (n.equals("COMPARE")) bx("compare", "(" + OBJ + OBJ + "J)J");
                else bx("plimove", "(" + OBJ + OBJ + "J)V");
                return;
            case "PLIFILL":
                genExpr(a.get(0));
                genAs(a.get(1), Type.CHARVAR);
                genAs(a.get(2), Type.BIN31);
                bx("plifill", "(" + OBJ + S + "J)V");
                return;
            case "PLIDUMP":
                if (a.size() > 0) genAs(a.get(0), Type.CHARVAR);
                else code.sconst("");
                if (a.size() > 1) genAs(a.get(1), Type.CHARVAR);
                else code.sconst("");
                bx("plidump", "(" + S + S + ")V");
                return;
            case "MAXLENGTH": {
                Type x = a.get(0).type;
                if (x.len >= 0) {
                    code.lconst(x.len); // the declared length, VARYING or not
                    return;
                }
                genExpr(a.get(0));
                if (x.kind == Kind.BOOL) convert(Type.BOOL, Type.bit(1));
                code.invokevirtual("java/lang/String", "length", "()I");
                code.op(I2L, 1);
                return;
            }
            case "INDEXR": {
                Type st = a.get(0).type.isBitLike() && a.get(1).type.isBitLike() ? Type.bit(-1) : Type.CHARVAR;
                genAs(a.get(0), st);
                genAs(a.get(1), st);
                if (a.size() == 3) {
                    genAs(a.get(2), Type.BIN31);
                    bi("indexrFrom", "(" + S + S + "J)J");
                } else {
                    bi("indexr", "(" + S + S + ")J");
                }
                return;
            }
            case "LOG": genAs(a.get(0), rt); bi("log", "(D)D"); return;
            case "LOG2": genAs(a.get(0), rt); bi("log2", "(D)D"); return;
            case "LOG10": genAs(a.get(0), rt); bi("log10", "(D)D"); return;
            case "SIN": case "COS": case "TAN": case "ASIN": case "ACOS": case "SINH": case "COSH":
            case "TANH": case "EXP":
                genAs(a.get(0), rt);
                code.invokestatic("java/lang/Math", n.toLowerCase(), "(D)D");
                return;
            case "ATAN":
                genAs(a.get(0), rt);
                if (a.size() == 2) {
                    genAs(a.get(1), rt);
                    code.invokestatic("java/lang/Math", "atan2", "(DD)D");
                } else {
                    code.invokestatic("java/lang/Math", "atan", "(D)D");
                }
                return;
            case "FLOOR":
            case "CEIL":
            case "TRUNC": {
                Type x = TypeRules.arithOperand(a.get(0).type, r.line);
                genAs(a.get(0), x);
                if (x.kind == Kind.DEC) {
                    bi(n.equals("FLOOR") ? "floorB" : n.equals("CEIL") ? "ceilB" : "truncB", "(" + BDD + ")J");
                } else if (x.kind == Kind.FLT) {
                    if (n.equals("TRUNC")) bi("truncD", "(D)D");
                    else code.invokestatic("java/lang/Math", n.equals("FLOOR") ? "floor" : "ceil", "(D)D");
                }
                return;
            }
            case "ROUND": {
                Type x = TypeRules.arithOperand(a.get(0).type, r.line);
                int k = a.size() > 1 ? Builtins.constInt(a.get(1)) : 0;
                genAs(a.get(0), x);
                code.lconst(k);
                if (x.kind == Kind.BIN) bi("roundL", "(JJ)J");
                else if (x.kind == Kind.FLT) bi("roundD", "(DJ)D");
                else bi("roundB", "(" + BDD + "J)" + BDD);
                return;
            }
            case "FIXED": case "BINARY": case "DECIMAL": case "FLOAT": case "CHAR": case "BIT":
            case "FIXEDBIN": case "FIXEDDEC": case "FLOATBIN": case "FLOATDEC": case "SIGNED": case "UNSIGNED":
                genAs(a.get(0), rt);
                fit(rt);
                return;
            case "PLI$EXPR":
                genAs(a.get(0), rt);
                return;
            case "ENTRYADDR":
                genExpr(a.get(0));
                return;
            case "NULLENTRY":
                code.aconstNull();
                return;
            case "VARGLIST":
                code.aload(varglistSlot);
                return;
            case "VARGSIZE":
                genAs(a.get(0), Type.bin(63));
                bx("vargSize", "(J)J");
                return;
            case "THREADID":
                genExpr(a.get(0));
                bx("threadId", "(" + OBJ + ")" + OBJ);
                return;
            case "FOLDEDFULLMATCH": case "FOLDEDSIMPLEMATCH":
                for (int i = 0; i < 2; i++) {
                    boolean w = a.get(i).type.wide();
                    genAs(a.get(i), w ? Builtins.WCHARVAR : Type.CHARVAR);
                    code.iconst(w ? 1 : 0);
                }
                code.iconst(n.equals("FOLDEDFULLMATCH") ? 1 : 0);
                bx("foldedMatch", "(" + S + "Z" + S + "ZZ)J");
                return;
            case "REGEX": {
                // the match: index * 2**32 + length, or -1 (none); i and j are set from it, and the result is 0 or 1
                genAs(a.get(2), Type.CHARVAR);
                genAs(a.get(3), Type.CHARVAR);
                if (a.size() > 4) genAs(a.get(4), Type.bin(63));
                else code.lconst(1);
                bx("regex", "(" + S + S + "J)J");
                int m = code.allocLocal(2);
                code.lstore(m);
                genStore((Ref) a.get(0), () -> {
                    code.lload(m);
                    bx("regexIndex", "(J)J");
                }, Type.bin(63));
                genStore((Ref) a.get(1), () -> {
                    code.lload(m);
                    bx("regexLength", "(J)J");
                }, Type.bin(63));
                code.lload(m);
                bx("regexResult", "(J)J");
                return;
            }
            case "QUICKSORTX": case "BINSEARCHX": {
                // ADDR(x), STORAGE(x), f [, the key's address [, n [, m]]]
                genExpr(a.get(0));
                genAs(a.get(1), Type.bin(63));
                genExpr(a.get(2));
                if (n.equals("QUICKSORTX")) {
                    bx("quickSortX", "(" + OBJ + "J" + OBJ + ")V");
                    return;
                }
                genExpr(a.get(3));
                if (a.size() > 4) genAs(a.get(4), Type.bin(63));
                else code.lconst(Long.MIN_VALUE);
                if (a.size() > 5) genAs(a.get(5), Type.bin(63));
                else code.lconst(-1);
                bx("binSearchX", "(" + OBJ + "J" + OBJ + OBJ + "JJ)J");
                return;
            }
            default:
                // the switch goes on in GenBuiltinCases (one method would be too long to read)
                genBuiltin2(r);
                return;
        }
    }

    /** bytes from one element of an array of structures (mapped layout) to the next: the structure's length, rounded to its alignment */
    int elementBytes(String mapped) {
        String el = pli.runtime.Mapping.elementLayout(mapped);
        pli.runtime.Mapping m = pli.runtime.Mapping.of(el != null ? el : mapped);
        if (m == null) return 0;
        return (int) ((m.bits + m.align - 1) / m.align * m.align / 8);
    }

    /** STORAGE(x): the bytes x takes (arrays: element size times the number of elements) */
    @SuppressWarnings("unchecked")
    void genStorageSize(Expr e) {
        Ref x = (Ref) e;
        String mapped = x.kind == RefKind.STRUCT ? res.mappedLayout(x.var) : null;
        if (mapped != null) {
            // IBM's mapping: the structure's bytes, padding included
            pli.runtime.Mapping m = pli.runtime.Mapping.of(mapped);
            if (m != null) {
                code.lconst(m.bytes());
                return;
            }
            List<Ref> ls = (List<Ref>) x.extra;
            code.iconst(ls.size());
            code.anewarray("java/lang/Object");
            for (int i = 0; i < ls.size(); i++) {
                code.op(DUP, 1);
                code.iconst(i);
                storage(ls.get(i));
                code.op(AASTORE, -3);
            }
            code.sconst(mapped);
            code.invokestatic("pli/runtime/Mapping", "size", "([" + OBJ + S + ")J");
            return;
        }
        if (x.kind == RefKind.STRUCT) {
            code.lconst(0);
            for (Ref lr : (List<Ref>) x.extra) {
                genStorageSize(lr);
                code.op(LADD, -2);
            }
            return;
        }
        if (x.extra instanceof Long) {
            code.lconst((Long) x.extra);
            return;
        }
        int bytes = x.type.bytes();
        if (x.kind == RefKind.ARRAY) {
            storage(x);
            code.getfield(PARR, "size", "I");
            code.op(I2L, 1);
            code.lconst(bytes);
            code.op(LMUL, -2);
            return;
        }
        if (x.type.kind == Kind.CHAR && x.type.len < 0) {
            genExpr(x);
            code.invokevirtual("java/lang/String", "length", "()I");
            code.op(I2L, 1);
            return;
        }
        code.lconst(bytes);
    }
}
