package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.ArrayList;
import java.util.List;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Code generation for built-in functions, continued (see GenBuiltins.genBuiltin).
 */
abstract class GenBuiltinCases extends GenCalls {
    GenBuiltinCases(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    /** genBuiltin, continued: the cases from SCALE to RANDOM */
    void genBuiltin2(Ref r) {
        List<Expr> a = r.args;
        Type rt = r.type;
        String n = r.builtin;
        switch (n) {
            case "SCALE":
                genAs(a.get(0), Type.FLT16);
                genAs(a.get(1), Type.bin(63));
                code.iconst(rt.bytes() == 4 ? 1 : 0);
                bx("scale", "(DJZ)D");
                return;
            case "EDIT": {
                Type x = a.get(0).type;
                if (x.isString() && x.pic == null) {
                    genAs(a.get(0), Type.CHARVAR);
                    genAs(a.get(1), Type.CHARVAR);
                    bx("editS", "(" + S + S + ")" + S);
                } else if (TypeRules.arithOperand(x, r.line).kind == Kind.FLT) {
                    genAs(a.get(0), Type.FLT16);
                    genAs(a.get(1), Type.CHARVAR);
                    bx("editD", "(D" + S + ")" + S);
                } else {
                    genAs(a.get(0), Type.DECDYN);
                    genAs(a.get(1), Type.CHARVAR);
                    bx("editB", "(" + BDD + S + ")" + S);
                }
                return;
            }
            case "PICSPEC":
                // the characters taken as the picture's: de-edited to its value (a number) here
                genAs(a.get(0), Type.CHARVAR);
                if (rt.kind == Kind.CHAR) return;
                code.sconst(rt.pic);
                if (rt.kind == Kind.DEC) bx("picValueB", "(" + S + S + ")" + BDD);
                else bx("picValueD", "(" + S + S + ")D");
                return;
            case "MPSTR":
                genAs(a.get(0), Type.CHARVAR);
                genAs(a.get(1), Type.CHARVAR);
                code.op(POP, -1); // the rules (V, S) are for DBCS text: there is none here
                if (a.size() > 2) {
                    genAs(a.get(2), Type.bin(63));
                    bx("mpstr", "(" + S + "J)" + S);
                }
                return;
            case "INARRAY": case "BINSEARCH": case "QUICKSORT": {
                int at = n.equals("INARRAY") ? 1 : 0;
                Ref arr = (Ref) a.get(at);
                Type e = arr.var.type;
                char k = Builtins.sortKind(e);
                boolean bit = e.kind == Kind.BIT;
                String kd = k == 'D' ? "D" : k == 'B' ? BDD : k == 'S' ? S : "J";
                storage(arr);
                if (n.equals("QUICKSORT")) {
                    if (k == 'S') code.iconst(bit ? 1 : 0);
                    bx("quickSort" + k, "(" + PARRD + (k == 'S' ? "Z" : "") + ")V");
                    return;
                }
                Expr key = a.get(1 - at);
                switch (k) {
                    case 'D': genAs(key, Type.FLT16); break;
                    case 'B': genAs(key, Type.DECDYN); break;
                    case 'S': genAs(key, bit ? Type.bit(-1) : Type.CHARVAR); break;
                    default: genAs(key, e.unpictured());
                }
                if (k == 'S') code.iconst(bit ? 1 : 0);
                String z = k == 'S' ? "Z" : "";
                if (n.equals("INARRAY")) {
                    bx("inArray" + k, "(" + PARRD + kd + z + ")" + S);
                    return;
                }
                if (a.size() > 2) genAs(a.get(2), Type.bin(63));
                else code.lconst(Long.MIN_VALUE);
                if (a.size() > 3) genAs(a.get(3), Type.bin(63));
                else code.lconst(-1);
                bx("binSearch" + k, "(" + PARRD + kd + z + "JJ)J");
                return;
            }
            case "ISIGNED": case "IUNSIGNED": {
                Type x = Builtins.integerSource(a.get(0).type, n, r.line);
                genAs(a.get(0), x);
                code.iconst(8 * x.bytes());
                bx(n.toLowerCase(), "(JI)J");
                return;
            }
            case "VALID": {
                // the value is read with bad data noted rather than raising CONVERSION
                bx("validBegin", "()V");
                genAs(a.get(0), Type.DECDYN);
                code.op(POP, -1);
                bx("validEnd", "()" + S);
                return;
            }
            case "ROUNDTOEVEN": {
                Type x = TypeRules.arithOperand(a.get(0).type, r.line);
                int k = Builtins.constInt(a.get(1));
                genAs(a.get(0), x);
                code.lconst(k);
                if (x.kind == Kind.BIN) bx("roundEvenL", "(JJ)J");
                else if (x.kind == Kind.FLT) bx("roundEvenD", "(DJ)D");
                else bx("roundEvenB", "(" + BDD + "J)" + BDD);
                return;
            }
            case "POPCNT": case "ICLZ": {
                Type x = TypeRules.arithOperand(a.get(0).type, r.line).unpictured();
                boolean unsigned = (x.flags & Type.UNSIGNED) != 0;
                int bits = x.decimalBase ? 32 : 8 * x.bytes();
                if (n.equals("ICLZ") && bits < 32) bits = 32; // BIN(15) is taken as BIN(31), UNSIGNED BIN(16) as BIN(32)
                genAs(a.get(0), Type.bin(63));
                code.iconst(bits);
                code.iconst(unsigned ? 1 : 0);
                bx(n.equals("ICLZ") ? "iclz" : "popcnt", "(JIZ)J");
                return;
            }
            case "PRED": case "SUCC":
                genAs(a.get(0), Type.FLT16);
                code.iconst(rt.bytes() == 4 ? 1 : 0);
                bx(n.equals("PRED") ? "pred" : "succ", "(DZ)D");
                return;
            case "IFTHENELSE": {
                Label els = code.label(), end = code.label();
                cond(a.get(0));
                code.jump(IFEQ, els);
                genAs(a.get(1), rt);
                code.jump(GOTO, end);
                code.place(els);
                genAs(a.get(2), rt);
                code.place(end);
                return;
            }
            case "LENGTH":
                genExpr(a.get(0));
                if (a.get(0).type.kind == Kind.BOOL) convert(Type.BOOL, Type.bit(1));
                if (a.get(0).type.uchar()) {
                    bx("ulengthW", "(" + S + ")J"); // code points
                    return;
                }
                code.invokevirtual("java/lang/String", "length", "()I");
                code.op(I2L, 1);
                return;
            case "INDEX":
            case "VERIFY": {
                Type st = a.get(0).type.isBitLike() && a.get(1).type.isBitLike() ? Type.bit(-1) : Type.CHARVAR;
                genAs(a.get(0), st);
                genAs(a.get(1), st);
                if (a.get(0).type.uchar()) {
                    // UCHAR: positions count code points
                    if (a.size() == 3) genAs(a.get(2), Type.BIN31);
                    else code.lconst(1);
                    bx(n.toLowerCase() + "U", "(" + S + S + "J)J");
                    return;
                }
                if (a.size() == 3) {
                    // INDEX(s, find, start) / VERIFY(s, chars, start)
                    genAs(a.get(2), Type.BIN31);
                    bi(n.toLowerCase() + "From", "(" + S + S + "J)J");
                    return;
                }
                bi(n.toLowerCase(), "(" + S + S + ")J");
                return;
            }
            case "SUBSTR": {
                if (rt.uchar()) {
                    // UCHAR: positions count code points
                    genAs(a.get(0), rt);
                    genAs(a.get(1), Type.BIN31);
                    if (a.size() == 3) genAs(a.get(2), Type.BIN31);
                    else code.lconst(Long.MIN_VALUE);
                    bx("substrU", "(" + S + "JJ)" + S);
                    return;
                }
                genAs(a.get(0), rt);
                genAs(a.get(1), Type.BIN31);
                if (a.size() == 3) {
                    genAs(a.get(2), Type.BIN31);
                    bi("substr", "(" + S + "JJ)" + S);
                } else {
                    bi("substr2", "(" + S + "J)" + S);
                }
                return;
            }
            case "GETENV": case "PUTENV":
                genAs(a.get(0), Type.CHARVAR);
                bx(n.toLowerCase(), "(" + S + ")" + S);
                return;
            case "TRIM": case "LTRIM": case "RTRIM": case "REVERSE":
                genAs(a.get(0), Type.CHARVAR);
                if (a.size() > 1) {
                    // TRIM(x, y [, z]): y from the left, z (a blank if omitted) from the right
                    genAs(a.get(1), Type.CHARVAR);
                    if (a.size() > 2) genAs(a.get(2), Type.CHARVAR);
                    else code.sconst(" ");
                    bi("trim3", "(" + S + S + S + ")" + S);
                    return;
                }
                bi(n.toLowerCase(), "(" + S + ")" + S);
                return;
            case "UPPERCASE":
            case "LOWERCASE":
                genAs(a.get(0), Type.CHARVAR);
                bi(n.equals("UPPERCASE") ? "upper" : "lower", "(" + S + ")" + S);
                return;
            case "TRANSLATE":
                for (int i = 0; i < 3; i++) genAs(a.get(i), Type.CHARVAR);
                bi("translate", "(" + S + S + S + ")" + S);
                return;
            case "REPEAT":
            case "COPY":
                genAs(a.get(0), rt.kind == Kind.BIT ? rt : Type.CHARVAR);
                genAs(a.get(1), Type.BIN31);
                bi(n.toLowerCase(), "(" + S + "J)" + S);
                return;
            case "LEFT":
            case "RIGHT":
            case "CENTER":
            case "CENTERRIGHT":
                genAs(a.get(0), Type.CHARVAR);
                genAs(a.get(1), Type.BIN31);
                if (a.size() > 2) genAs(a.get(2), Type.chr(1, false));
                else code.sconst(" ");
                bi(n.toLowerCase(), "(" + S + "J" + S + ")" + S);
                return;
            case "SUM":
            case "PROD": {
                Var v = ((Ref) a.get(0)).var;
                storage((Ref) a.get(0));
                String m = n.toLowerCase();
                switch (v.type.kind) {
                    case BIN: bi(m + "L", "(" + PARRD + ")J"); break;
                    case FLT: bi(m + "D", "(" + PARRD + ")D"); break;
                    case BIT: bi(m + "Bits", "(" + PARRD + ")J"); break;
                    case CPLX: bi(m + "C", "(" + PARRD + ")" + OBJ); break;
                    default: bi(m + "B", "(" + PARRD + ")" + BDD);
                }
                return;
            }
            case "HBOUND":
            case "LBOUND":
            case "DIM": {
                storage((Ref) a.get(0));
                if (a.size() > 1) genAs(a.get(1), Type.BIN31);
                else code.lconst(1);
                code.invokevirtual(PARR, n.toLowerCase(), "(J)J");
                return;
            }
            case "DATE": bi("date", "()" + S); return;
            case "TIME": bi("time", "()" + S); return;
            case "DATETIME":
                if (a.isEmpty()) bi("datetime", "()" + S);
                else {
                    genAs(a.get(0), Type.CHARVAR);
                    bx("datetimePattern", "(" + S + ")" + S);
                }
                return;
            case "DAYS":
            case "SECS": {
                // DAYS() / DAYS(date) / DAYS(date, pattern) / DAYS(date, pattern, window)
                if (a.isEmpty()) code.op(ACONST_NULL, 1);
                else genAs(a.get(0), Type.CHARVAR);
                if (a.size() > 1) genAs(a.get(1), Type.CHARVAR);
                else code.op(ACONST_NULL, 1);
                if (a.size() > 2) {
                    genWindow(a, 2);
                    if (n.equals("DAYS")) bx("daysW", "(" + S + S + "JZ)J");
                    else bx("secsW", "(" + S + S + "JZ)D");
                    return;
                }
                if (n.equals("DAYS")) bx("days", "(" + S + S + ")J");
                else bx("secs", "(" + S + S + ")D");
                return;
            }
            case "DAYSTODATE":
            case "SECSTODATE":
                if (n.equals("DAYSTODATE")) genAs(a.get(0), Type.BIN31);
                else genAs(a.get(0), Type.FLT16);
                if (a.size() > 1) genAs(a.get(1), Type.CHARVAR);
                else code.op(ACONST_NULL, 1);
                bx(n.equals("DAYSTODATE") ? "daysToDate" : "secsToDate", "(" + (n.equals("DAYSTODATE") ? "J" : "D") + S + ")" + S);
                return;
            case "WEEKDAY":
                if (a.isEmpty()) {
                    code.op(ACONST_NULL, 1);
                    code.op(ACONST_NULL, 1);
                    bx("days", "(" + S + S + ")J");
                } else {
                    genAs(a.get(0), Type.BIN31);
                }
                bx("weekday", "(J)J");
                return;
            case "IAND":
            case "IOR":
            case "IEOR": {
                // integer bit operations on FIXED BINARY values
                genAs(a.get(0), Type.bin(63));
                for (int i = 1; i < a.size(); i++) {
                    genAs(a.get(i), Type.bin(63));
                    code.op(n.equals("IAND") ? LAND : n.equals("IOR") ? LOR : LXOR, -2);
                }
                return;
            }
            case "INOT":
                genAs(a.get(0), Type.bin(63));
                code.lconst(-1);
                code.op(LXOR, -2);
                return;
            case "ISLL":
            case "ISRL":
            case "ISRA":
                genAs(a.get(0), Type.bin(63));
                if (n.equals("ISRL") && rt.prec <= 31) {
                    // a 32-bit value shifted right logically: only its own 32 bits move
                    code.lconst(0xFFFFFFFFL);
                    code.op(LAND, -2);
                }
                genAs(a.get(1), Type.BIN31);
                code.op(L2I, -1);
                code.op(n.equals("ISLL") ? LSHL : n.equals("ISRL") ? LUSHR : LSHR, -1);
                return;
            case "ASCII":
                genAs(a.get(0), Type.BIN31);
                bx("byteOf", "(J)" + S);
                return;
            case "SIND":
            case "COSD":
            case "TAND":
                genAs(a.get(0), Type.FLT16);
                code.invokestatic("java/lang/Math", "toRadians", "(D)D");
                code.invokestatic("java/lang/Math", n.equals("SIND") ? "sin" : n.equals("COSD") ? "cos" : "tan", "(D)D");
                return;
            case "ATAND":
                genAs(a.get(0), Type.FLT16);
                if (a.size() > 1) {
                    genAs(a.get(1), Type.FLT16);
                    code.invokestatic("java/lang/Math", "atan2", "(DD)D");
                } else {
                    code.invokestatic("java/lang/Math", "atan", "(D)D");
                }
                code.invokestatic("java/lang/Math", "toDegrees", "(D)D");
                return;
            case "GAMMA":
            case "LOGGAMMA":
            case "ERF":
            case "ERFC":
                genAs(a.get(0), Type.FLT16);
                bx(n.toLowerCase(java.util.Locale.ROOT), "(D)D");
                return;
            case "HUGE":
                code.dconst(Double.MAX_VALUE);
                return;
            case "TINY":
                code.dconst(Double.MIN_NORMAL);
                return;
            case "EPSILON":
                code.dconst(Math.ulp(1.0));
                return;
            case "PROCEDURENAME":
                code.sconst(ctx.proc().name);
                return;
            case "PLIMAINPARM$":
                bi("mainParm", "()" + S);
                return;
            case "RANDOM":
                if (a.isEmpty()) bi("random", "()D");
                else {
                    genAs(a.get(0), Type.BIN31);
                    bi("randomSeed", "(J)D");
                }
                return;
            default:
                genBuiltin3(r);
                return;
        }
    }

    /** genBuiltin, continued: the cases from DIVIDE to the end */
    void genBuiltin3(Ref r) {
        List<Expr> a = r.args;
        Type rt = r.type;
        String n = r.builtin;
        switch (n) {
            case "DIVIDE": {
                boolean intArgs = a.get(0).type.kind == Kind.BIN && a.get(1).type.kind == Kind.BIN;
                if (rt.kind == Kind.BIN && intArgs) {
                    genAs(a.get(0), Type.BIN31);
                    genAs(a.get(1), Type.BIN31);
                    bi("divL", "(JJ)J");
                    return;
                }
                genAs(a.get(0), Type.DECDYN);
                genAs(a.get(1), Type.DECDYN);
                bi("divB", "(" + BDD + BDD + ")" + BDD);
                convert(Type.DECDYN, rt);
                fit(rt);
                return;
            }
            case "NULL": code.aconstNull(); return;
            case "ONFILE": bi("onfile", "()" + S); return;
            case "ONKEY": bi("onkey", "()" + S); return;
            case "DATAFIELD": bi("datafield", "()" + S); return;
            case "FILEOPEN":
                genExpr(a.get(0));
                bx("fileOpen", "(" + OBJ + ")" + S);
                return;
            case "FILETELL": case "FILEID":
                genExpr(a.get(0));
                bx(n.equals("FILETELL") ? "fileTell" : "fileId", "(" + OBJ + ")J");
                return;
            case "FILENEW":
                if (a.isEmpty()) {
                    bx("fileNew", "()" + OBJ);
                } else {
                    genExpr(a.get(0));
                    bx("fileNew", "(" + OBJ + ")" + OBJ);
                }
                return;
            case "FILEREAD": case "FILEWRITE":
                genExpr(a.get(0));
                genExpr(a.get(1));
                genAs(a.get(2), Type.bin(63));
                bx(n.equals("FILEREAD") ? "fileRead" : "fileWrite", "(" + OBJ + OBJ + "J)J");
                return;
            case "FILESEEK":
                genExpr(a.get(0));
                genAs(a.get(1), Type.bin(63));
                genAs(a.get(2), Type.bin(63));
                bx("fileSeek", "(" + OBJ + "JJ)J");
                return;
            case "FILEDDINT": case "FILEDDTEST": case "FILEDDWORD":
                genExpr(a.get(0));
                genAs(a.get(1), Type.CHARVAR);
                bx(n.equals("FILEDDINT") ? "fileDdInt" : n.equals("FILEDDTEST") ? "fileDdTest" : "fileDdWord",
                        "(" + OBJ + S + ")" + (n.equals("FILEDDWORD") ? S : "J"));
                return;
            case "LINENO":
            case "PAGENO":
            case "COUNT":
                genExpr(a.get(0));
                bi(n.toLowerCase(java.util.Locale.ROOT), "(" + OBJ + ")J");
                return;
            case "EMPTY": bi("emptyArea", "()Ljava/lang/Object;"); return;
            case "POINTER":
            case "OFFSET":
                genExpr(a.get(0));
                if (a.size() > 1) {
                    genExpr(a.get(1));
                    code.op(POP, -1);
                }
                return;
            case "ADDRDATA": {
                // ADDR, past the length prefix of a VARYING string
                r.builtin = "ADDR";
                try {
                    genExpr(r);
                } finally {
                    r.builtin = "ADDRDATA";
                }
                Type xt = ((Ref) a.get(0)).var.type;
                if (xt.varying && xt.bytes() == Math.max(xt.len, 0) * (xt.wide() ? 2 : 1) + 2) {
                    code.lconst(2);
                    bp("add", "(" + OBJ + "J)" + OBJ);
                }
                return;
            }
            case "ADDR": {
                Ref x = (Ref) a.get(0);
                Var v = x.var;
                if (v.based && v.root == v && x.kind != RefKind.ELEMENT && x.args == null) {
                    genExpr(x.qualifier); // the allocation itself
                    return;
                }
                String item = itemOf(v.type);
                if (item == null && x.kind == RefKind.SCALAR && v.type.kind == Kind.CHAR && !v.type.wide() && v.type.len < 0) {
                    // CHAR(*): the byte layout is that of the string's length now
                    storage(x);
                    code.sconst((v.type.flags & Type.VARZ) != 0 ? "Z" : v.type.varying ? "V" : "C");
                    bp("addrStar", "(" + OBJ + S + ")" + OBJ);
                    return;
                }
                switch (x.kind) {
                    case SCALAR:
                    case ARRAY:
                        storage(x);
                        code.iconst(v.type.bytes());
                        if (item != null) {
                            code.sconst(item);
                            bp("addrL", "(" + OBJ + "I" + S + ")" + OBJ);
                        } else {
                            bp("addr", "(" + OBJ + "I)" + OBJ);
                        }
                        return;
                    case ELEMENT:
                        storage(x);
                        code.op(DUP, 1);
                        genIndex(x);
                        code.iconst(v.type.bytes());
                        if (item != null) {
                            code.sconst(item);
                            bp("elemL", "(" + OBJ + "II" + S + ")" + OBJ);
                        } else {
                            bp("elem", "(" + OBJ + "II)" + OBJ);
                        }
                        return;
                    default: {
                        @SuppressWarnings("unchecked")
                        List<Ref> leaves = (List<Ref>) x.extra;
                        int bytes = 0;
                        code.iconst(leaves.size());
                        code.anewarray("java/lang/Object");
                        List<Var> lv = new ArrayList<>();
                        boolean sized = true;
                        for (int i = 0; i < leaves.size(); i++) {
                            code.op(DUP, 1);
                            code.iconst(i);
                            storage(leaves.get(i));
                            code.op(AASTORE, -3);
                            Var l = leaves.get(i).var;
                            lv.add(l);
                            long inner = constCount(l.dims, v.dims == null ? 0 : v.dims.size());
                            if (inner < 0) sized = false;
                            bytes += l.type.bytes() * (int) Math.max(inner, 1);
                        }
                        code.sconst(v.qual);
                        String items = itemsOf(lv);
                        String mapped = res.mappedLayout(v);
                        if (mapped != null) {
                            code.sconst(mapped);
                            bp("viewL", "([" + OBJ + S + S + ")Lpli/runtime/Rec;");
                            bytes = elementBytes(mapped);
                        } else if (items != null && sized) {
                            code.sconst(v.dims != null ? "S" + v.dims.size() + "|" + items : items);
                            bp("viewL", "([" + OBJ + S + S + ")Lpli/runtime/Rec;");
                        } else {
                            bp("view", "([" + OBJ + S + ")Lpli/runtime/Rec;");
                        }
                        if (x.args != null) {
                            int ns = x.args.size();
                            code.iconst(ns);
                            code.newarray(T_LONG);
                            for (int i = 0; i < ns; i++) {
                                code.op(DUP, 1);
                                code.iconst(i);
                                genAs(x.args.get(i), Type.bin(63));
                                code.op(LASTORE, -4);
                            }
                            code.iconst(bytes);
                            bp("structElem", "(Lpli/runtime/Rec;[JI)" + OBJ);
                        }
                        return;
                    }
                }
            }
            case "OMITTED":
            case "PRESENT": {
                omitOk = true;
                pushStorage((Var) r.extra, a.get(0).line);
                bi("omitted", "(" + OBJ + ")I");
                if (n.equals("PRESENT")) {
                    code.iconst(1);
                    code.op(IXOR, -1);
                }
                return;
            }
            case "ALLOCATION": {
                Var v = ((Ref) a.get(0)).var.leaves.get(0);
                pushCtl(v, a.get(0).line);
                code.invokevirtual("pli/runtime/Ctl", "count", "()J");
                return;
            }
            case "COMPLETION":
                genExpr(a.get(0));
                bi("completion", "(Ljava/lang/Object;)I");
                return;
            case "STATUS":
                genExpr(a.get(0));
                bi("status", "(Ljava/lang/Object;)J");
                return;
            case "PRIORITY":
                if (a.isEmpty()) bi("priorityOfCurrent", "()J");
                else {
                    genExpr(a.get(0));
                    bi("priority", "(Ljava/lang/Object;)J");
                }
                return;
            case "ONCODE": bx("oncode", "()J"); return;
            case "ONCHAR": bx("onchar", "()" + S); return;
            case "ONSOURCE": bx("onsource", "()" + S); return;
            case "ONLOC": bx("onloc", "()" + S); return;
            case "PLIRETV": bx("pliretv", "()J"); return;
            case "PLIRETC":
                genAs(a.get(0), Type.BIN31);
                bx("pliretc", "(J)V");
                return;
            case "PLIFREE":
                genExpr(a.get(0));
                code.sconst("PLIFREE");
                bi("free", "(Ljava/lang/Object;" + S + ")V");
                return;
            case "COLLATE": bx("collate", "()" + S); return;
            case "UNSPEC":
            case "HEX8":
            case "HEX": {
                Expr x = a.get(0);
                if (x instanceof Ref && ((Ref) x).kind == RefKind.STRUCT) unspecStruct((Ref) x);
                else {
                    genExpr(x);
                    unspecOf(x.type, r.line);
                }
                if (!n.equals("UNSPEC")) {
                    if (a.size() > 1) {
                        genAs(a.get(1), Type.CHARVAR);
                        bx("hexSep", "(" + S + S + ")" + S);
                    } else {
                        bx("hex", "(" + S + ")" + S);
                    }
                    if (n.equals("HEX8")) bx("utf8Text", "(" + S + ")" + S);
                }
                return;
            }
            case "STRING": {
                Expr x = a.get(0);
                if (x instanceof Ref && ((Ref) x).kind == RefKind.STRUCT) {
                    code.sconst("");
                    @SuppressWarnings("unchecked")
                    List<Ref> leaves = (List<Ref>) ((Ref) x).extra;
                    boolean bits = rt.kind == Kind.BIT;
                    for (Ref lr : leaves) {
                        if (lr.kind == RefKind.ARRAY) {
                            storage(lr);
                            bx("join", "(" + PARRD + ")" + S);
                        } else {
                            genAs(lr, bits ? Type.bit(-1) : Type.CHARVAR);
                        }
                        code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
                    }
                    return;
                }
                if (x instanceof Ref && ((Ref) x).kind == RefKind.ARRAY) {
                    storage((Ref) x);
                    bx("join", "(" + PARRD + ")" + S);
                    return;
                }
                genAs(x, rt);
                return;
            }
            case "ALL":
            case "ANY":
                storage((Ref) a.get(0));
                code.iconst(n.equals("ANY") ? 1 : 0);
                bx("allAny", "(" + PARRD + "I)" + S);
                return;
            case "HIGH":
            case "LOW":
                genAs(a.get(0), Type.BIN31);
                bx(n.toLowerCase(java.util.Locale.ROOT), "(J)" + S);
                return;
            case "RANK":
                genAs(a.get(0), Type.CHARVAR);
                bx("rank", "(" + S + ")J");
                return;
            case "BYTE":
            case "WCHARVAL":
                genAs(a.get(0), Type.BIN31);
                bx(n.equals("BYTE") ? "byteOf" : "wcharVal", "(J)" + S);
                return;
            case "WIDECHAR":
            case "GRAPHIC":
                genAs(a.get(0), Type.CHARVAR);
                fit(rt);
                return;
            case "STORAGE":
            case "CURRENTSTORAGE":
                genStorageSize(a.get(0));
                return;
            case "BINARYVALUE": {
                Type t = a.get(0).type;
                if (t.kind == Kind.PTR) {
                    genExpr(a.get(0));
                    bp("value", "(" + OBJ + ")J");
                } else if (t.ord() != null) {
                    genExpr(a.get(0));
                } else {
                    genAs(a.get(0), Type.BIN31);
                }
                return;
            }
            case "POINTERVALUE":
                genAs(a.get(0), Type.BIN31);
                bp("pointerValue", "(J)" + OBJ);
                return;
            case "POINTERADD":
            case "POINTERSUBTRACT":
                genExpr(a.get(0));
                genAs(a.get(1), Type.BIN31);
                if (n.equals("POINTERSUBTRACT")) code.op(LNEG, 0);
                bp("add", "(" + OBJ + "J)" + OBJ);
                return;
            case "POINTERDIFF":
                genExpr(a.get(0));
                genExpr(a.get(1));
                bp("diff", "(" + OBJ + OBJ + ")J");
                return;
            case "ORDINALNAME":
                genExpr(a.get(0));
                code.sconst(a.get(0).type.ord().table());
                bx("ordName", "(J" + S + ")" + S);
                return;
            case "ORDINALPRED":
            case "ORDINALSUCC":
                genExpr(a.get(0));
                code.sconst(a.get(0).type.ord().table());
                code.iconst(n.equals("ORDINALSUCC") ? 1 : -1);
                code.sconst(n);
                bx("ordStep", "(J" + S + "I" + S + ")J");
                return;
            case "FIRST":
                code.lconst(((Type.Ordinal) r.extra).first());
                return;
            case "LAST":
                code.lconst(((Type.Ordinal) r.extra).last());
                return;
            case "PLI$UNION":
                // a member of a UNION: the bits that hold it, as a value of its type
                genExpr(a.get(0));
                fromBits(r.type, r.line);
                return;
            case "PLI$ORD":
                code.lconst((Long) r.extra);
                return;
            case "NEW":
                genNewRec((Var) r.extra, null, null, r.line);
                return;
            case "TALLY":
                genAs(a.get(0), Type.CHARVAR);
                genAs(a.get(1), Type.CHARVAR);
                bx("tally", "(" + S + S + ")J");
                return;
            case "SEARCH":
            case "SEARCHR":
                genAs(a.get(0), Type.CHARVAR);
                genAs(a.get(1), Type.CHARVAR);
                if (a.size() > 2) genAs(a.get(2), Type.BIN31);
                else code.lconst(n.equals("SEARCH") ? 1 : 0);
                bx(n.toLowerCase(java.util.Locale.ROOT), "(" + S + S + "J)J");
                return;
            case "POLY": {
                storage((Ref) a.get(0));
                Expr x = a.get(1);
                if (x instanceof Ref && ((Ref) x).kind == RefKind.ARRAY) {
                    storage((Ref) x);
                    bx("polyArr", "(" + PARRD + PARRD + ")D");
                } else {
                    genAs(x, Type.FLT16);
                    bx("poly", "(" + PARRD + "D)D");
                }
                return;
            }
            case "BOOL":
                for (Expr x : a) genAs(x, Type.bit(-1));
                bx("bool", "(" + S + S + S + ")" + S);
                return;
            case "ADD":
            case "MULTIPLY":
            case "PRECISION": {
                int nv = n.equals("PRECISION") ? 1 : 2;
                Type ot = TypeRules.arithOperand(a.get(0).type, r.line);
                if (nv == 2) ot = TypeRules.arith(n.equals("ADD") ? "+" : "*", ot, TypeRules.arithOperand(a.get(1).type, r.line));
                genAs(a.get(0), ot);
                if (nv == 2) {
                    genAs(a.get(1), ot);
                    boolean add = n.equals("ADD");
                    switch (ot.kind) {
                        case BIN: code.op(add ? LADD : LMUL, -2); break;
                        case FLT: code.op(add ? DADD : DMUL, -2); break;
                        default: code.invokevirtual(BD, add ? "add" : "multiply", "(" + BDD + ")" + BDD);
                    }
                }
                convert(ot, rt);
                fit(rt);
                return;
            }
            default:
                throw err(r.line, "internal: built-in " + n);
        }
    }
}
