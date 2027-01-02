package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static pli.compiler.Code.*;

/** Generates a JVM class from the resolved syntax tree. */
final class CodeGen {
    /** long bit operations: LSHL LSHR LUSHR LAND LOR LXOR */
    static final int LSHL = 121, LSHR = 123, LUSHR = 125, LAND = 127, LOR = 129, LXOR = 131;
    static final String RT = "pli/runtime/RT";
    static final String PARR = "pli/runtime/PArr";
    static final String BD = "java/math/BigDecimal";
    static final String S = "Ljava/lang/String;";
    static final String BDD = "Ljava/math/BigDecimal;";
    static final String PARRD = "Lpli/runtime/PArr;";
    static final String RTEX = "Ljava/lang/RuntimeException;";
    static final String OBJ = "Ljava/lang/Object;";

    final Resolver res;
    final String cls;
    final ClassFile cf;
    private final String sourceFile;
    /** the preprocessor's line map (Preprocessor.LineMap.encode), or null */
    String lineMap;
    /** the lines where the disabled conditions change (CondPrefixes.table), or null if no prefix is used */
    String condTable;

    CodeGen(Resolver res, String className, String sourceFile) {
        this.res = res;
        this.cls = className;
        this.sourceFile = sourceFile;
        this.cf = new ClassFile(className, sourceFile);
    }

    /** the compilation unit has BASED variables (whose stores may go to overlays) */
    boolean anyBased;
    /** loops that append to a string, kept in a StringBuilder while they run */
    AppendLoops appendLoops;

    byte[] generate() {
        appendLoops = AppendLoops.find(res);
        for (Var v : res.allVars) if (v.based) anyBased = true;
        for (Var v : res.allVars) if (v.isField) cf.addField(v.javaName, v.fieldDesc());
        for (Proc p : res.procs) {
            if (p.entryImpl != null) new MethodGen(this, p).genEntryStub();
            else new MethodGen(this, p).genProc();
        }
        for (OnUnit u : res.onUnits) new MethodGen(this, u).genOnUnit();
        genDispatcher();
        if (res.mainProc != null) genMain();
        genClinit();
        if (condTable != null) {
            Code c = new Code(cf, 0);
            c.sconst(condTable);
            c.op(Code.ARETURN, -1);
            cf.addMethod("$conds", "()Ljava/lang/String;", c);
        }
        if (lineMap != null) {
            Code c = new Code(cf, 0);
            c.sconst(lineMap);
            c.op(Code.ARETURN, -1);
            cf.addMethod("$lines", "()Ljava/lang/String;", c);
        }
        return cf.toBytes();
    }

    /**
     * For each external procedure of this compilation unit other than the one the class is named
     * after: a class of its own name whose static method of that name calls it, so that other
     * compilation units find every external procedure P as P.P.
     */
    Map<String, byte[]> stubs() {
        Map<String, byte[]> m = new java.util.LinkedHashMap<>();
        for (Resolver.Export e : res.exports) {
            if (e.cls.equals(cls) && e.method.equals(e.cls)) continue;
            ClassFile scf = new ClassFile(e.cls, sourceFile);
            Proc p = e.proc;
            Code c = new Code(scf, p.params.size());
            for (int i = 0; i < p.params.size(); i++) c.aload(i);
            c.invokestatic(cls, p.method, p.descriptor());
            switch (p.ret.kind) {
                case VOID: c.op(RETURN, 0); break;
                case BIN: c.op(LRETURN, -2); break;
                case FLT: c.op(DRETURN, -2); break;
                default: c.op(ARETURN, -1);
            }
            scf.addMethod(e.cls, p.descriptor(), c);
            m.put(e.cls, scf.toBytes());
        }
        return m;
    }

    /** attributes an EXTERNAL variable must have in every compilation unit that declares it */
    static String extSig(Var v) {
        StringBuilder sb = new StringBuilder(v.type.toString());
        if (v.controlled) sb.insert(0, "CONTROLLED ");
        if (v.dims != null) {
            sb.append(" DIMENSION(");
            for (int i = 0; i < v.dims.size(); i++) {
                Bound b = v.dims.get(i);
                if (i > 0) sb.append(',');
                Integer lo = b.lo == null ? Integer.valueOf(1) : Builtins.constInt(b.lo), hi = b.hi == null ? null : Builtins.constInt(b.hi);
                sb.append(lo == null ? "?" : lo).append(':').append(hi == null ? "?" : hi);
            }
            sb.append(')');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ debugging

    /** the debugger's view of this class (see DebugInfo) */
    DebugInfo.ClassInfo debugInfo(String file) {
        DebugInfo.ClassInfo ci = new DebugInfo.ClassInfo();
        ci.className = cls;
        ci.file = file;
        ci.lineMap = lineMap;
        for (Proc p : res.procs) {
            if (p.method == null || p.external || p.isSig) continue;
            DebugInfo.ProcInfo pi = new DebugInfo.ProcInfo();
            pi.method = p.method;
            pi.name = p.name;
            Proc parent = p.parentProc != null ? p.parentProc : p.entryImpl != null ? p.entryImpl.parentProc : null;
            pi.parent = parent != null ? parent.method : null;
            if (p.entryImpl != null && p.entryImpl != p) pi.parent = p.entryImpl.method;
            ci.procs.putIfAbsent(p.method, pi);
        }
        for (OnUnit u : res.onUnits) {
            DebugInfo.ProcInfo pi = new DebugInfo.ProcInfo();
            pi.method = u.method;
            pi.name = "ON " + u.node.condition;
            pi.parent = u.lexParent != null ? u.lexParent.method : null;
            pi.onUnit = true;
            ci.procs.put(u.method, pi);
        }
        for (Var v : res.allVars) {
            if (!debugVisible(v) || v.owner == null || v.owner.method == null) continue;
            DebugInfo.VarInfo vi = new DebugInfo.VarInfo();
            vi.javaName = v.javaName;
            vi.name = v.name;
            vi.qual = v.qual;
            vi.type = extSig(v) + (v.based ? " BASED" : "") + (v.isStatic ? " STATIC" : "") + (v.external ? " EXTERNAL" : "");
            vi.format = debugFormat(v.type);
            vi.setType = debugSetType(v.type);
            vi.method = v.owner.method;
            vi.field = v.isField || v.controlled;
            vi.controlled = v.controlled;
            vi.based = v.based;
            vi.array = v.isArray();
            vi.param = v.param;
            vi.basedOn = v.root != null && v.root.basedPtr instanceof Ref ? String.join(".", ((Ref) v.root.basedPtr).names) : null;
            vi.line = v.line;
            ci.vars.put(v.javaName, vi);
        }
        return ci;
    }

    /** a variable the debugger shows: declared by the program, with storage of its own */
    static boolean debugVisible(Var v) {
        if (v.javaName == null || v.javaName.startsWith("PLI$") || v.name == null || v.name.startsWith("PLI$")) return false;
        if (v.arrTemp || v.isDefined() || v.fileConst || v.structure) return false;
        return v.type != null && v.type.kind != Kind.VOID;
    }

    /** how pli.runtime.Dbg shows a value of type t */
    static String debugFormat(Type t) {
        switch (t.kind) {
            case BIN: return "L";
            case FLT: return "D" + t.prec;
            case DEC: return "B" + t.scale;
            case CHAR: return "C";
            case BIT: return "T";
            case CPLX: return "X" + (t.cplxFixed() ? t.scale : t.prec) + ":" + (t.cplxFixed() ? 1 : 0);
            case PTR: return "P";
            default: return "O";
        }
    }

    /** how pli.runtime.Dbg.set converts a value to type t (null: the debugger cannot set it) */
    static String debugSetType(Type t) {
        if (t.pic != null || t.kind == Kind.CHAR && (t.wide() || t.uchar())) return null;
        switch (t.kind) {
            case BIN: return "L" + t.prec;
            case DEC: return "B" + t.prec + "," + Math.max(t.scale, 0);
            case FLT: return "D";
            case CHAR: return "C" + (t.varying ? "V" : "") + (t.len < 0 ? "*" : String.valueOf(t.len));
            case BIT: return "T" + (t.varying ? "V" : "") + (t.len < 0 ? "*" : String.valueOf(t.len));
            case PTR: return "P";
            default: return null;
        }
    }

    /** the descriptors of a method's arguments, in slot order (long and double take two slots) */
    static List<String> argDescs(String desc) {
        List<String> out = new ArrayList<>();
        int i = 1;
        while (desc.charAt(i) != ')') {
            int s = i;
            while (desc.charAt(i) == '[') i++;
            if (desc.charAt(i) == 'L') i = desc.indexOf(';', i);
            i++;
            String d = desc.substring(s, i);
            out.add(d);
            if (d.equals("J") || d.equals("D")) out.add("-");
        }
        return out;
    }

    private void genMain() {
        Code c = new Code(cf, 1);
        if (res.dataRuntime != null) {
            c.sconst(res.dataRuntime);
            c.invokestatic(RT, "dataOptions", "(" + S + ")V");
        }
        c.classConst(cls);
        c.sconst(res.mainProc.name);
        c.aload(0);
        c.invokestatic(RT, "start", "(Ljava/lang/Class;" + S + "[" + S + ")V");
        c.op(RETURN, 0);
        cf.addMethod("main", "([Ljava/lang/String;)V", c);
    }

    private void genDispatcher() {
        Code c = new Code(cf, 1);
        for (OnUnit u : res.onUnits) {
            Label next = c.label();
            c.iload(0);
            c.iconst(u.id);
            c.jump(IF_ICMPNE, next);
            c.invokestatic(cls, u.method, "()V");
            c.op(RETURN, 0);
            c.place(next);
        }
        c.op(RETURN, 0);
        cf.addMethod("$onunit", "(I)V", c);
    }

    private void genClinit() {
        boolean any = false;
        for (Var v : res.allVars) if (v.isStatic || v.controlled) any = true;
        if (!any) return;
        MethodGen m = new MethodGen(this, res.mainProc != null ? res.mainProc : res.procs.get(0), true);
        for (Var v : res.allVars) {
            if (v.controlled && v.param) continue;
            if (v.controlled) {
                m.code.sconst(v.qual);
                m.code.invokestatic(RT, "newCtl", "(" + S + ")Lpli/runtime/Ctl;");
                if (v.external) m.external(v, "pli/runtime/Ctl");
                m.code.putstatic(cls, v.javaName, v.fieldDesc());
                continue;
            }
            if (!v.isStatic || v.arrTemp) continue;
            m.code.line(v.line);
            if (v.fileConst) {
                m.code.sconst(v.name);
                m.code.sconst(v.fileAttrs == null ? "" : v.fileAttrs);
                m.code.sconst(v.env == null ? "" : v.env);
                m.code.iconst(v.external ? 1 : 0);
                m.bi("declFile", "(" + S + S + S + "I)" + OBJ);
                m.makeCell(Type.FILE);
            } else {
                m.create(v);
                if (v.external) m.external(v, v.storageClass());
            }
            m.code.putstatic(cls, v.javaName, v.storageDesc());
        }
        m.code.op(RETURN, 0);
        cf.addMethod("<clinit>", "()V", m.code);
    }

    /**
     * Record each statement's line at run time (Conds.at). Only on a JVM whose stack traces
     * have no line numbers, such as CheerpJ in a browser: the runtime finds the statement
     * running, for condition prefixes and messages, from the stack elsewhere. The property
     * plic.trackLines=true forces it, to test this code under a normal JVM.
     */
    static final boolean TRACK_LINES = Boolean.getBoolean("plic.trackLines")
            || new Throwable().getStackTrace()[0].getLineNumber() <= 0;

}
