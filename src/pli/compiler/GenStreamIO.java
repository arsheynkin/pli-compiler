package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;
import java.util.ArrayList;
import static pli.compiler.Code.*;
import static pli.compiler.CodeGen.*;

/**
 * Code generation for stream I/O: PUT and GET.
 */
abstract class GenStreamIO extends GenControl {
    GenStreamIO(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    // ----------------------------------------------------- PUT / GET

    void genPut(PutStmt s) {
        Temp f = s.fileTemp;
        if (s.string != null) {
            bi("putString", "()" + OBJ);
        } else {
            if (s.file != null) genExpr(s.file);
            else bi("sysprint", "()" + OBJ);
            bi("putFile", "(" + OBJ + ")" + OBJ);
        }
        tempStore(f);
        if (s.page) {
            tempLoad(f);
            bi("page", "(" + OBJ + ")V");
        }
        if (s.lineNo != null) {
            tempLoad(f);
            genAs(s.lineNo, Type.BIN31);
            bi("line", "(" + OBJ + "J)V");
        }
        if (s.hasSkip) {
            tempLoad(f);
            if (s.skip != null) genAs(s.skip, Type.BIN31);
            else code.lconst(1);
            bi("skip", "(" + OBJ + "J)V");
        }
        if (s.mode != null) {
            switch (s.mode) {
                case "LIST":
                    for (DataItem di : s.items) putItem(di, false, f);
                    break;
                case "EDIT":
                    for (EditPart ep : s.edit) {
                        tempLoad(f);
                        genFormats(ep);
                        bi("editBegin", "(" + OBJ + S + ")V");
                        for (DataItem di : ep.items) putItem(di, true, f);
                        tempLoad(f);
                        bi("editEnd", "(" + OBJ + ")V");
                    }
                    break;
                case "DATA":
                    for (Ref r : s.dataTargets) {
                        String name = r.dataName != null ? r.dataName : r.var.qual;
                        Type t = r.type;
                        if (r.kind == RefKind.ARRAY) {
                            tempLoad(f);
                            code.sconst(name);
                            storage(r);
                            code.iconst(t.arrKind());
                            code.iconst(t.u64() ? 64 : t.kind == Kind.FLT || t.kind == Kind.CPLX ? t.prec : t.kind == Kind.DEC ? t.scale : 0);
                            bi("putDataArr", "(" + OBJ + S + PARRD + "II)V");
                            continue;
                        }
                        tempLoad(f);
                        if (r.kind == RefKind.ELEMENT) {
                            // A(3,1)= with the subscripts' values
                            code.sconst(name + "(");
                            for (int i = 0; i < r.args.size(); i++) {
                                if (i > 0) {
                                    code.sconst(",");
                                    code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
                                }
                                genAs(r.args.get(i), Type.BIN31);
                                convert(Type.BIN31, Type.CHARVAR);
                                code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
                            }
                            code.sconst(")=");
                            code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
                        } else {
                            code.sconst(name + "=");
                        }
                        genExpr(r);
                        if (t.kind == Kind.CHAR) bi("quote", "(" + S + ")" + S);
                        else if (t.isBitLike()) {
                            convert(t, Type.bit(-1));
                            bi("quote", "(" + S + ")" + S);
                            code.sconst("B");
                            code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
                        } else convert(t, Type.CHARVAR);
                        code.invokevirtual("java/lang/String", "concat", "(" + S + ")" + S);
                        bi("putData", "(" + OBJ + S + ")V");
                    }
                    tempLoad(f);
                    bi("putDataEnd", "(" + OBJ + ")V");
                    break;
                default:
                    throw err(s.line, "internal: PUT mode");
            }
        }
        if (s.string != null) {
            genStore(s.string, () -> {
                tempLoad(f);
                bi("putStringEnd", "(" + OBJ + ")" + S);
            }, Type.CHARVAR);
        } else {
            tempLoad(f);
            bi("putDone", "(" + OBJ + ")V"); // a network file sends what the PUT wrote
        }
    }

    void putItem(DataItem di, boolean edit, Temp f) {
        if (di.group != null) {
            Loop lp = new Loop();
            lp.names = new ArrayList<>();
            lp.brk = code.label();
            lp.cont = code.label();
            genLoop(di.loop, lp, () -> {
                for (DataItem sub : di.group) putItem(sub, edit, f);
            });
            code.place(lp.brk);
            return;
        }
        Expr e = di.expr;
        Type t = e.type;
        tempLoad(f);
        if (e instanceof Ref && ((Ref) e).kind == RefKind.ARRAY && t.kind == Kind.CPLX) {
            storage((Ref) e);
            code.iconst(t.cplxFixed() ? t.scale : t.prec);
            code.iconst(t.cplxFixed() ? 1 : 0);
            bi(edit ? "editCplxArr" : "putCplxArr", "(" + OBJ + PARRD + "II)V");
            return;
        }
        if (t.kind == Kind.CPLX) {
            // PUT LIST: re+imI; PUT EDIT: the real and the imaginary part, each with its own format item
            genExpr(e);
            if (edit) {
                bi("editCplx", "(" + OBJ + "Ljava/lang/Object;)V");
            } else {
                convert(t, Type.CHARVAR);
                bi("putData", "(" + OBJ + S + ")V");
            }
            return;
        }
        if (e instanceof Ref && ((Ref) e).kind == RefKind.ARRAY && t.numericPic()) {
            storage((Ref) e);
            code.sconst(t.pic);
            bi(edit ? "editPicArr" : "putPicArr", "(" + OBJ + PARRD + S + ")V");
            return;
        }
        if (t.numericPic()) {
            // PUT LIST: the edited value, unquoted; PUT EDIT: the number (A format: the edited value)
            genExpr(e);
            code.sconst(t.pic);
            String d = t.kind == Kind.DEC ? BDD : "D";
            bi((edit ? "editPic" : "putPic") + (t.kind == Kind.DEC ? "B" : "D"), "(" + OBJ + d + S + ")V");
            return;
        }
        if (e instanceof Ref && ((Ref) e).kind == RefKind.ARRAY) {
            storage((Ref) e);
            code.iconst(t.arrKind());
            code.iconst(t.u64() ? 64 : t.kind == Kind.FLT || t.kind == Kind.CPLX ? t.prec : t.kind == Kind.DEC ? t.scale : 0);
            bi(edit ? "editArr" : "putArr", "(" + OBJ + PARRD + "II)V");
            return;
        }
        genExpr(e);
        if (t.kind == Kind.JOBJ) {
            // a Java object is written as its toString()
            convert(t, Type.CHARVAR);
            t = Type.CHARVAR;
        }
        if (t.u64()) {
            // UNSIGNED FIXED BIN(64): written as its value, a decimal integer
            convert(t, Type.dec(31, 0));
            t = Type.dec(31, 0);
        }
        switch (t.kind) {
            case BIN: bi(edit ? "editL" : "putL", "(" + OBJ + "J)V"); break;
            case FLT:
                if (edit) bi("editD", "(" + OBJ + "D)V");
                else {
                    code.iconst(t.prec);
                    bi("putD", "(" + OBJ + "DI)V");
                }
                break;
            case DEC:
                if (edit) bi("editB", "(" + OBJ + BDD + ")V");
                else {
                    code.iconst(t.scale);
                    bi("putB", "(" + OBJ + BDD + "I)V");
                }
                break;
            case CHAR: bi(edit ? "editS" : "putS", "(" + OBJ + S + ")V"); break;
            case BIT: bi(edit ? "editBit" : "putBit", "(" + OBJ + S + ")V"); break;
            case BOOL:
                bi("boolToBit", "(I)" + S);
                bi(edit ? "editBit" : "putBit", "(" + OBJ + S + ")V");
                break;
            default:
                throw err(di.line, "data item has no value");
        }
    }

    void genGet(GetStmt g) {
        Temp f = g.fileTemp;
        if (g.string != null) {
            genAs(g.string, Type.CHARVAR);
            bi("getString", "(" + S + ")" + OBJ);
        } else {
            if (g.file != null) genExpr(g.file);
            else bi("sysin", "()" + OBJ);
            bi("getFile", "(" + OBJ + ")" + OBJ);
        }
        tempStore(f);
        if (g.copy) {
            tempLoad(f);
            bi("getCopyBegin", "(" + OBJ + ")V");
        }
        if (g.skip) {
            tempLoad(f);
            if (g.skipCount != null) genAs(g.skipCount, Type.BIN31);
            else code.lconst(1);
            bi("getSkip", "(" + OBJ + "J)V");
        }
        Label done = code.label();
        if ("DATA".equals(g.mode)) {
            genGetData(g, done);
            code.place(done);
            genCopyEnd(g);
            return;
        }
        for (DataItem di : g.items) getItem(g, di, done, false);
        for (EditPart ep : g.edit) {
            tempLoad(f);
            genFormats(ep);
            bi("getEditBegin", "(" + OBJ + S + ")V");
            for (DataItem di : ep.items) getItem(g, di, done, true);
            tempLoad(f);
            bi("getEditEnd", "(" + OBJ + ")V");
        }
        code.place(done);
        genCopyEnd(g);
    }

    void genCopyEnd(GetStmt g) {
        if (!g.copy) return;
        tempLoad(g.fileTemp);
        if (g.copyFile != null) genExpr(g.copyFile);
        else bi("sysprint", "()" + OBJ);
        bi("getCopyEnd", "(" + OBJ + OBJ + ")V");
    }

    /** GET DATA: the run time reads name=value items; each is stored into the variable it names */
    void genGetData(GetStmt g, Label done) {
        StringBuilder spec = new StringBuilder();
        for (Ref r : g.dataTargets) {
            if (spec.length() > 0) spec.append('\n');
            spec.append(r.var.qual).append('\t').append(r.kind == RefKind.ARRAY ? r.var.dims.size() : 0);
        }
        tempLoad(g.fileTemp);
        code.sconst(spec.toString());
        bi("getDataBegin", "(" + OBJ + S + ")" + OBJ);
        tempStore(g.dataTemp);
        Label loop = code.label();
        code.place(loop);
        tempLoad(g.dataTemp);
        bi("getDataNext", "(" + OBJ + ")I");
        code.jump(IFEQ, done);
        for (int i = 0; i < g.dataTargets.size(); i++) {
            Ref r = g.dataTargets.get(i);
            Label next = code.label();
            tempLoad(g.dataTemp);
            code.iconst(i);
            bi("getDataIs", "(" + OBJ + "I)I");
            code.jump(IFEQ, next);
            if (r.kind == RefKind.ARRAY) {
                Type t = r.type;
                tempLoad(g.dataTemp);
                storage(r);
                code.iconst(t.arrKind());
                code.iconst(Math.max(t.len, 0));
                code.iconst(t.varying ? 1 : 0);
                code.iconst(t.kind == Kind.DEC ? t.scale : 0);
                bi("getDataArr", "(" + OBJ + PARRD + "IIII)V");
            } else {
                genStore(r, () -> {
                    tempLoad(g.dataTemp);
                    bi("getDataValue", "(" + OBJ + ")" + S);
                }, Type.CHARVAR);
            }
            code.jump(GOTO, loop);
            code.place(next);
        }
        code.jump(GOTO, loop);
    }

    void getItem(GetStmt g, DataItem di, Label done, boolean edit) {
        if (di.group != null) {
            Loop lp = new Loop();
            lp.names = new ArrayList<>();
            lp.brk = code.label();
            lp.cont = code.label();
            genLoop(di.loop, lp, () -> {
                for (DataItem sub : di.group) getItem(g, sub, done, edit);
            });
            code.place(lp.brk);
            return;
        }
        Ref r = (Ref) di.expr;
        if (r.kind == RefKind.ARRAY) {
            Type t = r.type;
            tempLoad(g.fileTemp);
            storage(r);
            code.iconst(t.arrKind());
            code.iconst(Math.max(t.len, 0));
            code.iconst(t.varying ? 1 : 0);
            code.iconst(t.kind == Kind.DEC ? t.scale : 0);
            bi(edit ? "getEditArr" : "getArr", "(" + OBJ + PARRD + "IIII)I");
            code.jump(IFEQ, done);
            return;
        }
        Label ok = code.label();
        tempLoad(g.fileTemp);
        bi(edit ? "getEditItem" : "getItem", "(" + OBJ + ")" + S);
        code.op(DUP, 1);
        code.jump(IFNONNULL, ok);
        code.op(POP, -1);
        code.jump(GOTO, done);
        code.place(ok);
        tempStore(g.temp);
        genStore(r, () -> tempLoad(g.temp), Type.CHARVAR);
    }
}
