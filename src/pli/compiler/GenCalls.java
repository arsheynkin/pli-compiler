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
 * Code generation for calls: of procedures, ENTRY variables, Java methods and FETCHed
 * procedures, with their arguments.
 */
abstract class GenCalls extends GenExpr {
    GenCalls(CodeGen g, Ctx ctx, Code code) {
        super(g, ctx, code);
    }

    // ---------------------------------------------------------- calls

    /** conversions to and from HANDLE JAVA (Resolver.checkAssignable allowed them) */
    void convertJava(Type from, Type to) {
        if (to.kind == Kind.JOBJ) {
            if (from.kind == Kind.JOBJ) {
                if (!JavaLink.fits(to.javaClass(), from.javaClass())) castCheck(to.javaClass());
                return;
            }
            if (from.kind == Kind.PTR) return; // NULL(): null
            switch (JavaLink.dataToObject(from, to.javaClass())) {
                case "S": return;
                case "L":
                    convert(from, Type.bin(63));
                    bj("boxL", "(J)" + OBJ);
                    return;
                case "I":
                    convert(from, Type.bin(63));
                    code.op(L2I, -1);
                    code.invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
                    return;
                case "B":
                    convert(from, Type.DECDYN);
                    return;
                case "D":
                    convert(from, Type.FLT16);
                    bj("boxD", "(D)" + OBJ);
                    return;
                default:
                    convert(from, Type.BOOL);
                    bj("boxZ", "(I)" + OBJ);
                    return;
            }
        }
        switch (to.kind) {
            case CHAR:
                bj("str", "(" + OBJ + ")" + S);
                return;
            case BIN:
                bj("numL", "(" + OBJ + ")J");
                convert(Type.bin(63), to);
                return;
            case FLT:
                bj("numD", "(" + OBJ + ")D");
                return;
            case DEC:
                bj("numB", "(" + OBJ + ")" + BDD);
                return;
            case BOOL: case BIT:
                bj("bool", "(" + OBJ + ")I");
                convert(Type.BOOL, to);
                return;
            default:
                throw new IllegalStateException("internal: convert " + from + " to " + to);
        }
    }

    /** the object on the stack must be a cls (or null): ERROR if it is not */
    void castCheck(String cls) {
        castCheck(cls, null);
    }

    /** the same, for the object an instance method (entry) is called on */
    void castCheck(String cls, String entry) {
        Label ok = code.label();
        code.op(DUP, 1);
        code.instanceOf(cls.replace('.', '/'));
        code.jump(IFNE, ok);
        code.op(DUP, 1);
        code.sconst(cls);
        if (entry == null) {
            bj("castFail", "(" + OBJ + S + ")V");
        } else {
            code.sconst(entry);
            bj("notReceiver", "(" + OBJ + S + S + ")V");
        }
        code.place(ok);
    }

    /**
     * A call of an OPTIONS(JAVA) entry: invokestatic, invokevirtual or invokeinterface of the Java method
     * (an instance method is called on the first argument), a constructor, or getstatic of a field; its
     * exceptions raise ERROR.
     */
    void genJavaCall(Ref r) {
        Proc p = r.proc;
        java.lang.reflect.Member mem = r.jmethod;
        String what = javaWhat(r);
        boolean inst = JavaLink.isInstance(mem), ctor = mem instanceof java.lang.reflect.Constructor;
        Class<?>[] pts = mem instanceof java.lang.reflect.Executable ? ((java.lang.reflect.Executable) mem).getParameterTypes() : new Class<?>[0];
        int first = inst ? 1 : 0;
        if (ctor) {
            code.newObject(r.jowner);
            code.op(DUP, 1);
        }
        if (inst) genReceiver(r, what);
        for (int i = 0; i < pts.length; i++) {
            Expr a = r.args.get(first + i);
            Class<?> c = pts[i];
            if (c.isArray()) {
                storage((Ref) a);
                String f = c == long[].class ? "l" : c == double[].class ? "d" : c == java.math.BigDecimal[].class ? "b" : "s";
                code.getfield("pli/runtime/PArr", f, f.equals("s") ? "[" + S : JavaLink.desc(c));
                continue;
            }
            if (r.jsigs != null && r.jsigs[first + i] != null) {
                // a PL/I procedure as an object of the interface c (pli.runtime.Callback)
                genExpr(a);
                code.classConst(JavaLink.internalName(c));
                code.sconst(r.jsigs[first + i]);
                code.sconst((a instanceof Ref && ((Ref) a).proc != null ? ((Ref) a).proc.name : ((Ref) a).fullName())
                        + ", a " + c.getSimpleName() + " given to " + p.name);
                code.invokestatic("pli/runtime/Callback", "make", "(" + OBJ + "Ljava/lang/Class;" + S + S + ")" + OBJ);
                code.checkcast(JavaLink.internalName(c));
                continue;
            }
            Type decl = p.checked && !p.params.get(first + i).noDesc ? p.params.get(first + i).type : a.type;
            genAs(a, decl);
            javaArg(decl, c);
        }
        Label start = code.label(), end = code.label(), after = code.label(), h = code.label();
        code.place(start);
        Class<?> rc = JavaLink.valueClass(mem);
        if (mem instanceof java.lang.reflect.Field) {
            if (inst) code.getfield(r.jowner, mem.getName(), JavaLink.desc(rc));
            else code.getstatic(r.jowner, mem.getName(), JavaLink.desc(rc));
        } else if (ctor) {
            code.invokeInit(r.jowner, JavaLink.desc((java.lang.reflect.Executable) mem));
        } else {
            String d = JavaLink.desc((java.lang.reflect.Executable) mem);
            if (!inst) code.invokestatic(r.jowner, mem.getName(), d);
            else if (JavaLink.cls(r.jowner.replace('/', '.')).isInterface()) code.invokeinterface(r.jowner, mem.getName(), d);
            else code.invokevirtual(r.jowner, mem.getName(), d);
        }
        Type from;
        if (p.ret.kind == Kind.PTR && p.ret.handleOf() == null && rc == Object.class) {
            // a pointer Java was given, back (null: NULL)
            code.sconst(p.name);
            bj("ptr", "(" + OBJ + S + ")" + OBJ);
            from = p.ret;
        } else from = p.ret.kind == Kind.JOBJ && !rc.isPrimitive() ? Type.jobj(rc.getName()) : javaResult(rc);
        code.place(end);
        code.jump(GOTO, after);
        code.placeHandler(h);
        code.sconst(what);
        bj("error", "(Ljava/lang/Throwable;" + S + ")Ljava/lang/Throwable;");
        code.op(ATHROW, -1);
        code.addHandler(start, end, h, "java/lang/Throwable");
        code.place(after);
        if (p.ret.kind == Kind.VOID) {
            if (from != null) code.op(from.slots() == 2 ? POP2 : POP, -from.slots());
        } else {
            convertStore(from, p.ret); // a RETURNS(CHAR(8)) result has 8 characters, as a PL/I function's does
        }
        // CHARACTER arrays: the method may have stored strings of other lengths (or null)
        for (int i = 0; i < pts.length; i++) {
            if (!pts[i].isArray() || pts[i].getComponentType().isPrimitive() || pts[i] == java.math.BigDecimal[].class) continue;
            Var av = ((Ref) r.args.get(first + i)).var;
            storage((Ref) r.args.get(first + i));
            code.iconst(av.type.len);
            bj(av.type.varying ? "fitV" : "fitS", "(Lpli/runtime/PArr;I)V");
        }
    }

    /** the object an instance method is called on, or whose field is used: of the member's class, and not null */
    void genReceiver(Ref r, String what) {
        Expr a = r.args.get(0);
        Type decl = r.proc.checked && !r.proc.params.get(0).noDesc ? r.proc.params.get(0).type : a.type;
        genAs(a, decl);
        String owner = r.jowner.replace('/', '.');
        if (!JavaLink.fits(owner, decl.javaClass())) castCheck(owner, what);
        code.sconst(what);
        bj(r.jmethod instanceof java.lang.reflect.Field ? "recvField" : "recv", "(" + OBJ + S + ")" + OBJ);
        if (!owner.equals("java.lang.Object")) code.checkcast(r.jowner);
    }

    static String javaWhat(Ref r) {
        java.lang.reflect.Member mem = r.jmethod;
        return r.proc.name + " (" + mem.getDeclaringClass().getName() + "."
                + (mem instanceof java.lang.reflect.Constructor ? "new" : mem.getName()) + ")";
    }

    /** FIELD(object) = value, or FIELD() = value: the value as RETURNS(...), then putfield or putstatic */
    void genJavaStore(Ref r, Gen vg, Type vt) {
        java.lang.reflect.Field f = (java.lang.reflect.Field) r.jmethod;
        boolean inst = !java.lang.reflect.Modifier.isStatic(f.getModifiers());
        if (inst) genReceiver(r, javaWhat(r));
        vg.gen();
        convertStore(vt, r.proc.ret);
        javaArg(r.proc.ret, f.getType());
        if (inst) code.putfield(r.jowner, f.getName(), JavaLink.desc(f.getType()));
        else code.putstatic(r.jowner, f.getName(), JavaLink.desc(f.getType()));
    }

    void bj(String name, String desc) {
        code.invokestatic("pli/runtime/JavaCall", name, desc);
    }

    /** a PL/I value of type t on the stack, as the Java parameter type c */
    void javaArg(Type t, Class<?> c) {
        if (t.kind == Kind.JOBJ) {
            if (c != Object.class) code.checkcast(JavaLink.internalName(c));
            return;
        }
        if (t.kind == Kind.PTR) return; // NULL(): null
        if (!c.isPrimitive() && !t.numericPic() && c != String.class && c != CharSequence.class && c != Object.class
                && JavaLink.score(c, new JavaLink.ArgShape(t, false)) == 2) {
            // a number or bit for a parameter of class Number, Comparable, ...: boxed
            boxFor(t);
            return;
        }
        if (c == Object.class && t.kind != Kind.CHAR) {
            boxFor(t);
            return;
        }
        if (c == long.class || c == Long.class || c == int.class || c == Integer.class || c == short.class || c == Short.class
                || c == byte.class || c == Byte.class) {
            convert(t, Type.bin(63));
            if (c == long.class) return;
            if (c == Long.class) {
                code.invokestatic("java/lang/Long", "valueOf", "(J)Ljava/lang/Long;");
                return;
            }
            code.op(L2I, -1);
            if (c == short.class || c == Short.class) code.op(147, 0); // I2S
            if (c == byte.class || c == Byte.class) code.op(145, 0);   // I2B
            if (c == Integer.class) code.invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
            if (c == Short.class) code.invokestatic("java/lang/Short", "valueOf", "(S)Ljava/lang/Short;");
            if (c == Byte.class) code.invokestatic("java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;");
        } else if (c == double.class || c == Double.class || c == float.class || c == Float.class) {
            convert(t, Type.FLT16);
            if (c == Double.class) code.invokestatic("java/lang/Double", "valueOf", "(D)Ljava/lang/Double;");
            if (c == float.class || c == Float.class) code.op(144, -1); // D2F
            if (c == Float.class) code.invokestatic("java/lang/Float", "valueOf", "(F)Ljava/lang/Float;");
        } else if (c == java.math.BigDecimal.class || c == java.math.BigInteger.class) {
            convert(t, Type.DECDYN);
            if (c != java.math.BigDecimal.class) bj("bigInt", "(" + BDD + ")Ljava/math/BigInteger;");
        } else if (c == boolean.class || c == Boolean.class) {
            convert(t, Type.BOOL);
            if (c == Boolean.class) code.invokestatic("java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;");
        } else if (c == char.class || c == Character.class) {
            bj("toChar", "(" + S + ")C");
            if (c == Character.class) code.invokestatic("java/lang/Character", "valueOf", "(C)Ljava/lang/Character;");
        }
        // String, CharSequence, Object: the CHARACTER value (a String) as it is
    }

    /** a PL/I number or bit on the stack as the object it is given to Java as */
    void boxFor(Type t) {
        switch (t.kind) {
            case BIN: bj("boxL", "(J)" + OBJ); return;
            case FLT: bj("boxD", "(D)" + OBJ); return;
            case DEC: return;
            default:
                convert(t, Type.BOOL);
                bj("boxZ", "(I)" + OBJ);
        }
    }

    /** the Java result on the stack made a PL/I value; its PL/I type (null: none) */
    Type javaResult(Class<?> c) {
        if (c == void.class) return null;
        if (c == long.class) return Type.bin(63);
        if (c == int.class || c == short.class || c == byte.class) {
            code.op(I2L, 1);
            return Type.bin(63);
        }
        if (c == Long.class || c == Integer.class || c == Short.class || c == Byte.class) {
            bj("unboxL", "(" + OBJ + ")J");
            return Type.bin(63);
        }
        if (c == double.class) return Type.FLT16;
        if (c == float.class) {
            code.op(141, 1); // F2D
            return Type.FLT16;
        }
        if (c == Double.class || c == Float.class) {
            bj("unboxD", "(" + OBJ + ")D");
            return Type.FLT16;
        }
        if (c == boolean.class) return Type.BOOL;
        if (c == Boolean.class) {
            bj("unboxZ", "(Ljava/lang/Boolean;)I");
            return Type.BOOL;
        }
        if (c == java.math.BigDecimal.class || c == java.math.BigInteger.class) {
            bj("dec", "(" + OBJ + ")" + BDD);
            return Type.DECDYN;
        }
        if (c == char.class) {
            bj("strC", "(C)" + S);
            return Type.CHARVAR;
        }
        if (c == String.class || c == Character.class) {
            bj("str", "(" + OBJ + ")" + S);
            return Type.CHARVAR;
        }
        return Type.jobj(c.getName()); // any other object, as it is
    }

    /** the arguments after a LIST parameter: their values, as storage the callee's VARGLIST points to */
    void genVargs(Ref r) {
        if (r.vargs == null) return;
        StringBuilder lay = new StringBuilder();
        code.iconst(r.vargs.size());
        code.anewarray("java/lang/Object");
        for (int i = 0; i < r.vargs.size(); i++) {
            Expr x = r.vargs.get(i);
            Type t = x.type.kind == Kind.BOOL ? Type.bit(1) : x.type;
            if (t.pic != null) t = t.numericPic() ? t.unpictured() : Type.chr(t.len, false);
            if (t.kind == Kind.CHAR && !t.varying && x instanceof Ref == false && t.len < 0) t = Type.CHARVAR;
            String item = itemOf(t);
            if (item == null) throw new CompileError(r.line, "argument " + (r.args.size() + i + 1) + " cannot be passed after a LIST parameter");
            code.op(DUP, 1);
            code.iconst(i);
            if (r.vargsByAddr) {
                // BYADDR: a pointer to the argument (the variable, or a temporary holding the value)
                code.iconst(1);
                code.anewarray("java/lang/Object");
                code.op(DUP, 1);
                code.iconst(0);
                if (t.kind == Kind.PTR && x instanceof Ref && "ADDR".equals(((Ref) x).builtin)) {
                    genExpr(x);
                } else {
                    genAs(x, t);
                    makeCell(t);
                    code.iconst(t.bytes());
                    code.sconst(item);
                    bp("addrL", "(" + OBJ + "I" + S + ")" + OBJ);
                }
                code.op(AASTORE, -3);
                item = "A" + Type.PTR.bytes();
            } else {
                genAs(x, t);
                makeCell(t);
            }
            code.op(AASTORE, -3);
            if (lay.length() > 0) lay.append(',');
            lay.append(item);
        }
        code.sconst(lay.toString());
        code.iconst(r.vargsByAddr ? 1 : 0);
        bx("setVargs", "([" + OBJ + S + "I)V");
    }

    void genCall(Ref r) {
        Proc p = r.proc;
        if (p.javaClass != null) {
            genJavaCall(r);
            return;
        }
        List<Var> ps = r.argParams != null ? r.argParams : p.params;
        List<Runnable> writeBacks = new ArrayList<>();
        if (r.var != null || p.fetchable) {
            // through an ENTRY variable: pli.runtime.RT.callEntry(entry, arguments)
            if (r.entryElem != null) {
                genRef(r.entryElem);
            } else if (r.var != null) {
                storage(r);
                code.iconst(0);
                code.op(AALOAD, -1);
            } else {
                // a FETCHed procedure: loaded at run time (fetched now if it has not been)
                code.sconst(p.name);
                code.sconst(p.extClass);
                code.sconst(p.method);
                bx("fetchEntry", "(" + S + S + S + ")" + OBJ);
            }
            code.iconst(ps.size());
            code.anewarray("java/lang/Object");
            for (int i = 0; i < ps.size(); i++) {
                code.op(DUP, 1);
                code.iconst(i);
                pushArg(r, ps, i, writeBacks);
                code.op(AASTORE, -3);
            }
            code.sconst(r.var != null ? r.var.qual : p.name);
            genVargs(r);
            bi("callEntry", "(" + OBJ + "[" + OBJ + S + ")" + OBJ);
            genArrPosts(r);
            switch (p.ret.kind) {
                case VOID: code.op(POP, -1); break;
                case BIN:
                    code.checkcast("java/lang/Long");
                    code.invokevirtual("java/lang/Long", "longValue", "()J");
                    break;
                case FLT:
                    code.checkcast("java/lang/Double");
                    code.invokevirtual("java/lang/Double", "doubleValue", "()D");
                    break;
                case DEC: code.checkcast(BD); break;
                case CHAR: case BIT: code.checkcast("java/lang/String"); break;
                default: break;
            }
            for (Runnable w : writeBacks) w.run();
            return;
        }
        for (int i = 0; i < ps.size(); i++) pushArg(r, ps, i, writeBacks);
        for (Var c : p.captured) pushCaptured(c, r.line);
        genVargs(r);
        code.invokestatic(p.external ? p.extClass : cls, p.method, p.descriptor(ps));
        track(trackedLine); // the callee recorded its own lines
        for (Runnable w : writeBacks) w.run();
        genArrPosts(r);
    }

    /** a cross section passed as an argument: copy the parameter's array back into it */
    void genArrPosts(Ref r) {
        if (r.args == null) return;
        for (Expr a : r.args) {
            if (!(a instanceof Ref) || ((Ref) a).arrPost == null) continue;
            int saved = code.floor;
            code.floor = code.depth();
            try {
                genStmt(((Ref) a).arrPost);
            } finally {
                code.floor = saved;
            }
        }
    }

    /** a procedure as an ENTRY value (with the storage it captures from enclosing blocks) */
    void genEntryValue(Proc p, int line) {
        code.classConst(p.external ? p.extClass : cls);
        code.sconst(p.method);
        code.iconst(p.captured.size());
        code.anewarray("java/lang/Object");
        int k = 0;
        for (Var c : p.captured) {
            code.op(DUP, 1);
            code.iconst(k++);
            pushCaptured(c, line);
            code.op(AASTORE, -3);
        }
        code.sconst(p.name);
        bi("entry", "(Ljava/lang/Class;" + S + "[" + OBJ + S + ")" + OBJ);
    }

    /** CALL ... TASK / EVENT / PRIORITY, or ATTACH: run the procedure in a new thread. */
    void genTaskCall(CallStmt c) {
        Ref r = c.target;
        Proc p = r.proc;
        List<Var> ps = r.argParams != null ? r.argParams : p.params;
        code.classConst(p.external ? p.extClass : cls);
        code.sconst(p.method);
        int n = ps.size() + p.captured.size();
        code.iconst(n);
        code.anewarray("java/lang/Object");
        int k = 0;
        for (int i = 0; i < ps.size(); i++) {
            code.op(DUP, 1);
            code.iconst(k++);
            pushArg(r, ps, i, null);
            code.op(AASTORE, -3);
        }
        for (Var cv : p.captured) {
            code.op(DUP, 1);
            code.iconst(k++);
            pushCaptured(cv, r.line);
            code.op(AASTORE, -3);
        }
        if (c.taskVar != null) genExpr(c.taskVar);
        else code.aconstNull();
        if (c.eventVar != null) genExpr(c.eventVar);
        else code.aconstNull();
        if (c.priority != null) genAs(c.priority, Type.BIN31);
        else code.lconst(0);
        code.iconst(c.priority != null ? 1 : 0);
        code.sconst(p.name);
        bi("attach", "(Ljava/lang/Class;" + S + "[Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;JI" + S + ")V");
    }

    /**
     * Push argument i of a call: the variable's own storage when it can be passed by reference,
     * else a dummy. writeBacks == null (a task) passes array elements as dummies.
     */
    void pushArg(Ref r, List<Var> ps, int i, List<Runnable> writeBacks) {
        {
            Var param = ps.get(i);
            Expr a = r.args.get(i);
            Type pt = param.type;
            if (a instanceof Star) {
                // an omitted OPTIONAL argument
                code.aconstNull();
                return;
            }
            if (param.controlled) {
                // a CONTROLLED parameter: the argument's own stack of generations
                pushCtl(((Ref) a).var, a.line);
                return;
            }
            if (param.isArray()) {
                omitOk = passOn(param, a);
                storage((Ref) a);
                omitOk = false;
                return;
            }
            boolean starOk = pt.len < 0 && a.type.kind == pt.kind;
            if (a instanceof Ref && !((Ref) a).parenthesized) {
                Ref ar = (Ref) a;
                boolean compatible = ar.var != null && (ar.var.type.sameStorage(pt) || starOk);
                if (ar.kind == RefKind.SCALAR && compatible && (!ar.var.based || writeBacks == null)) {
                    omitOk = passOn(param, a);
                    storage(ar);
                    omitOk = false;
                    return;
                }
                if (ar.kind == RefKind.SCALAR && compatible) {
                    // a based scalar: copy in / copy out (its pointer may refer to an array element)
                    int arrSlot = code.allocLocal(1), idxSlot = code.allocLocal(1), cellSlot = code.allocLocal(1);
                    Type et = ar.var.type;
                    scalarAddress(ar);
                    code.istore(idxSlot);
                    code.astore(arrSlot);
                    code.aload(arrSlot);
                    code.iload(idxSlot);
                    arrLoad(et);
                    makeCell(et);
                    code.op(DUP, 1);
                    code.astore(cellSlot);
                    writeBacks.add(() -> {
                        code.aload(arrSlot);
                        code.iload(idxSlot);
                        code.aload(cellSlot);
                        code.iconst(0);
                        arrLoad(et);
                        arrStore(et);
                    });
                    return;
                }
                if (ar.kind == RefKind.ELEMENT && compatible && writeBacks != null) {
                    // copy in / copy out
                    int arrSlot = code.allocLocal(1), idxSlot = code.allocLocal(1), cellSlot = code.allocLocal(1);
                    Type et = ar.var.type;
                    storage(ar);
                    code.astore(arrSlot);
                    code.aload(arrSlot);
                    genIndex(ar);
                    code.istore(idxSlot);
                    code.aload(arrSlot);
                    code.getfield(PARR, dataField(et), et.cellDesc());
                    code.iload(idxSlot);
                    arrLoad(et);
                    makeCell(et);
                    code.op(DUP, 1);
                    code.astore(cellSlot);
                    writeBacks.add(() -> {
                        code.aload(arrSlot);
                        code.getfield(PARR, dataField(et), et.cellDesc());
                        code.iload(idxSlot);
                        code.aload(cellSlot);
                        code.iconst(0);
                        arrLoad(et);
                        arrStore(et);
                    });
                    return;
                }
            }
            // dummy argument
            genExpr(a);
            if (pt.len < 0) convert(a.type, pt);
            else convertStore(a.type, pt);
            makeCell(pt);
        }
    }

    /** the format codes of an edit part, with the values of its expressions put in (#k) */
    void genFormats(EditPart ep) {
        code.sconst(ep.formats);
        for (int k = 0; k < ep.fexprs.size(); k++) {
            code.iconst(k);
            genAs(ep.fexprs.get(k), Type.BIN31);
            bi("fmtSub", "(" + S + "IJ)" + S);
        }
    }
}
