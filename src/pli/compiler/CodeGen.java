package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Code.Label;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static pli.compiler.Code.*;

/** Generates a JVM class from the resolved syntax tree. */
final class CodeGen {
    /** long bit operations: LSHL LSHR LUSHR LAND LOR LXOR */
    private static final int LSHL = 121, LSHR = 123, LUSHR = 125, LAND = 127, LOR = 129, LXOR = 131;
    static final String RT = "pli/runtime/RT";
    static final String PARR = "pli/runtime/PArr";
    static final String BD = "java/math/BigDecimal";
    static final String S = "Ljava/lang/String;";
    static final String BDD = "Ljava/math/BigDecimal;";
    static final String PARRD = "Lpli/runtime/PArr;";
    static final String RTEX = "Ljava/lang/RuntimeException;";
    static final String OBJ = "Ljava/lang/Object;";

    private final Resolver res;
    private final String cls;
    private final ClassFile cf;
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
    private boolean anyBased;
    /** loops that append to a string, kept in a StringBuilder while they run */
    private AppendLoops appendLoops;

    byte[] generate() {
        appendLoops = AppendLoops.find(res);
        for (Var v : res.allVars) if (v.based) anyBased = true;
        for (Var v : res.allVars) if (v.isField) cf.addField(v.javaName, v.fieldDesc());
        for (Proc p : res.procs) {
            if (p.entryImpl != null) new M(p).genEntryStub();
            else new M(p).genProc();
        }
        for (OnUnit u : res.onUnits) new M(u).genOnUnit();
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
        M m = new M(res.mainProc != null ? res.mainProc : res.procs.get(0), true);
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

    // ===================================================================
    /** Code generation state for one JVM method. */
    /**
     * Record each statement's line at run time (Conds.at). Only on a JVM whose stack traces
     * have no line numbers, such as CheerpJ in a browser: the runtime finds the statement
     * running, for condition prefixes and messages, from the stack elsewhere. The property
     * plic.trackLines=true forces it, to test this code under a normal JVM.
     */
    static final boolean TRACK_LINES = Boolean.getBoolean("plic.trackLines")
            || new Throwable().getStackTrace()[0].getLineNumber() <= 0;

    private final class M {
        final Ctx ctx;
        final Code code;
        /** the line last recorded with track(), to record again after a call returns */
        int trackedLine;
        final Map<Var, Integer> slots = new HashMap<>();
        final Map<String, Label> labels = new HashMap<>();
        private final Map<Var, String> descs = new HashMap<>();
        final Deque<Loop> loops = new ArrayDeque<>();
        /** in a loop of AppendLoops: the local holding each string's StringBuilder */
        final Map<Var, Integer> builders = new HashMap<>();

        final class Loop {
            List<String> names;
            Label brk, cont;
            boolean iterative;
            /** the BEGIN blocks that keep ON-units entered when the loop started (see activeUnitBlocks) */
            int blockDepth = activeUnitBlocks.size();
        }

        M(Proc p) {
            this.ctx = p;
            int n = 0;
            for (Var v : p.params) slots.put(v, n++);
            for (Var v : p.captured) slots.put(v, n++);
            code = new Code(cf, n);
            for (String l : p.labels.keySet()) labels.put(l, code.label());
        }

        M(Proc p, boolean clinit) {
            this.ctx = p;
            code = new Code(cf, 0);
        }

        M(OnUnit u) {
            this.ctx = u;
            code = new Code(cf, 0);
            for (String l : u.labels.keySet()) labels.put(l, code.label());
        }

        CompileError err(int line, String msg) {
            return new CompileError(line, msg);
        }

        /** with this unit's storage for EXTERNAL v on the stack: the program's shared storage for it */
        void external(Var v, String storageClass) {
            code.sconst(v.qual);
            code.sconst(extSig(v));
            bi("external", "(" + OBJ + S + S + ")" + OBJ);
            code.checkcast(storageClass);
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

        final Map<EntryStmt, Label> entryLabels = new HashMap<>();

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

        /** the local holding the caller's ON-units (see RT.unitsEnter); -1: this block sets none */
        int unitsSlot = -1;
        /** a procedure whose last parameter is LIST: the local holding VARGLIST() */
        int varglistSlot = -1;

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

        /** the BEGIN blocks of this method that keep ON-units: the local holding those they were entered with (null while not running) */
        final Map<Block, Integer> blockUnitSlots = new LinkedHashMap<>();
        /** of those, the ones the code being generated is in, outermost first */
        final List<Block> activeUnitBlocks = new ArrayList<>();
        /** each label of this method: the BEGIN blocks it is in */
        final Map<String, Set<Block>> labelBlocks = new HashMap<>();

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

        private void mapLabels(Stmt s, List<Block> in) {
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
        private void blockUnitsLeave(int slot) {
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

        // ----------------------------------------------------- storage

        /** a variable an inner procedure uses, as passed to it: its storage (the Ctl of a CONTROLLED parameter) */
        void pushCaptured(Var c, int line) {
            if (c.controlled && c.param) pushCtl(c, line);
            else {
                omitOk = true; // an omitted OPTIONAL parameter is passed on as it is (null)
                pushStorage(c, line);
            }
        }

        /** an OPTIONAL parameter passed on, as a whole, for an OPTIONAL parameter: it may be omitted (null) there too */
        boolean passOn(Var param, Expr a) {
            if (!param.optional || !(a instanceof Ref)) return false;
            Ref ar = (Ref) a;
            return ar.var != null && ar.var.optional && ar.var.param && ar.args == null && ar.qualifier == null && !ar.var.based;
        }

        /** the Ctl (stack of generations) of CONTROLLED v: its static field, or a CONTROLLED parameter's argument */
        void pushCtl(Var v, int line) {
            if (v.param) {
                Integer s = slots.get(v);
                if (s == null) throw err(line, "internal: CONTROLLED parameter " + v.qual + " is not accessible here");
                code.aload(s);
                return;
            }
            code.getstatic(cls, v.javaName, v.fieldDesc());
        }

        /** set just before pushing storage that may be an omitted OPTIONAL parameter (null) without an error */
        boolean omitOk;

        void pushStorage(Var v, int line) {
            if (v.based) throw err(line, "internal: BASED variable " + v.qual + " used without its pointer");
            if (v.controlled) {
                pushCtl(v, line);
                code.invokevirtual("pli/runtime/Ctl", "top", "()Ljava/lang/Object;");
                code.checkcast(v.storageClass());
                return;
            }
            if (v.isField) {
                code.getstatic(cls, v.javaName, v.storageDesc());
                return;
            }
            Integer s = slots.get(v);
            if (s == null) throw err(line, "internal: variable " + v.qual + " is not accessible here");
            code.aload(s);
            boolean ok = omitOk;
            omitOk = false;
            if (v.optional && v.param && !ok) {
                // an OPTIONAL parameter used: ERROR if its argument was omitted
                code.sconst(v.structOf != null ? v.structOf.qual : v.qual);
                bi("given", "(" + OBJ + S + ")" + OBJ);
                code.checkcast(v.storageClass());
            }
        }

        /** Push the storage (cell or PArr) that a variable reference designates. */
        void storage(Ref r) {
            Var v = r.var;
            if (r.arrFill != null) {
                // a temporary array for an array expression: make it, and compute its elements
                create(v);
                if (v.isField) code.putstatic(cls, v.javaName, v.storageDesc());
                else code.astore(slots.get(v));
                int saved = code.floor;
                code.floor = code.depth();
                try {
                    genStmt(r.arrFill);
                } finally {
                    code.floor = saved;
                }
            }
            if (!v.based) {
                pushStorage(v, r.line);
                return;
            }
            genExpr(r.qualifier);
            memberOf(v, r);
        }

        /** with the pointer on the stack: the storage of based v in the allocation it refers to */
        void memberOf(Var v, Ref r) {
            code.iconst(v.recIndex);
            code.classConst(v.storageClass());
            code.sconst(v.qual);
            if (pushDesc(v, r)) {
                bp("memberV", "(" + OBJ + "ILjava/lang/Class;" + S + S + ")" + OBJ);
            } else {
                code.invokestatic(RT, "member", "(Ljava/lang/Object;ILjava/lang/Class;" + S + ")Ljava/lang/Object;");
            }
            code.checkcast(v.storageClass());
        }

        // ---------------------------------------------- byte layouts (overlays)

        /** the record layout item of a value of type t, or null if it has none (it cannot be overlaid) */
        String itemOf(Type t) {
            if ((t.kind == Kind.CHAR || t.kind == Kind.BIT) && t.len < 0) return null;
            try {
                return Resolver.layoutItem(t, "", 0);
            } catch (CompileError e) {
                return null;
            }
        }

        /** the items of a variable's elementary items, joined; null if any has none */
        String itemsOf(List<Var> leaves) {
            StringBuilder sb = new StringBuilder();
            for (Var l : leaves) {
                String it = itemOf(l.type);
                if (it == null || l.lenExpr != null) return null;
                if (sb.length() > 0) sb.append(',');
                sb.append(it);
            }
            return sb.toString();
        }

        /** the byte layout of an allocation of based root v (Rec.layout), or null */
        String recLayout(Var v) {
            String mapped = res.mappedLayout(v);
            if (mapped != null) return mapped;
            String items = itemsOf(v.leaves);
            if (items == null) return null;
            return v.structure && v.dims != null ? "S" + v.dims.size() + "|" + items : items;
        }

        /** elements of the dimensions from dimension from on, if constant; -1 if not */
        long constCount(List<Bound> dims, int from) {
            long n = 1;
            if (dims == null) return 1;
            for (int k = from; k < dims.size(); k++) {
                Bound bd = dims.get(k);
                if (bd.star || bd.hi == null) return -1;
                Integer lo = bd.lo == null ? Integer.valueOf(1) : Builtins.constInt(bd.lo), hi = Builtins.constInt(bd.hi);
                if (lo == null || hi == null) return -1;
                n *= Math.max(hi - lo + 1, 0);
            }
            return n;
        }

        /** the description of based root v that pli.runtime.Views overlays bytes with, or null if it cannot */
        String viewDesc(Var v) {
            Var root = v.root;
            if (!root.based || root.structure && root.dims != null) return null;
            if (descs.containsKey(root)) return descs.get(root);
            StringBuilder sb = new StringBuilder();
            String d = null;
            boolean ok = true;
            for (Var l : root.leaves) {
                String it = itemOf(l.type);
                long n = constCount(l.dims, 0);
                if (it == null || n < 0 || l.lenExpr != null || l.boundRefers != null) {
                    ok = false;
                    break;
                }
                StringBuilder shape = new StringBuilder();
                if (l.dims != null) for (Bound bd : l.dims) {
                    if (shape.length() > 0) shape.append(';');
                    shape.append(bd.lo == null ? 1 : Builtins.constInt(bd.lo)).append(':').append(Builtins.constInt(bd.hi));
                }
                if (sb.length() > 0) sb.append('\n');
                sb.append(it).append('\t').append(n).append('\t').append(l.type.arrKind()).append('\t').append(shape);
            }
            if (ok) d = sb.toString();
            String mapped = ok ? res.mappedLayout(root) : null;
            if (mapped != null) d += "\u0001" + mapped; // IBM's mapping: where each member is
            descs.put(root, d);
            return d;
        }

        /** push the description Views overlays v's bytes with; false (nothing pushed) if it has none */
        boolean pushDesc(Var v, Ref r) {
            String d = viewDesc(v);
            if (d != null) {
                code.sconst(d);
                return true;
            }
            if (r == null || r.viewLen == null) return false;
            // CHAR(n) or BIT(n) BASED with n an expression: its description, with n as it is now
            code.sconst(v.type.kind == Kind.CHAR ? "C" : "T");
            genAs(r.viewLen, Type.bin(63));
            code.sconst("\t1\t" + v.type.arrKind() + "\t");
            code.invokestatic("pli/runtime/Views", "lenDesc", "(" + S + "J" + S + ")" + S);
            return true;
        }

        boolean hasView(Ref r) {
            Var v = r.var;
            return v.based && (viewDesc(v) != null || r.viewLen != null);
        }

        /** after a store into based v: an overlay temporary (its Java array on the stack) is written back */
        void flushStore(Var v) {
            Label skip = code.label(), done = code.label();
            code.getstatic("pli/runtime/Views", "any", "Z");
            code.jump(IFEQ, skip);
            code.invokestatic("pli/runtime/Views", "flush", "(" + OBJ + ")V");
            code.jump(GOTO, done);
            code.place(skip);
            code.op(POP, -1);
            code.place(done);
        }

        /** after a statement that may store into overlays as a whole */
        void flushAll() {
            if (descs.isEmpty() && !anyBased) return;
            Label skip = code.label();
            code.getstatic("pli/runtime/Views", "any", "Z");
            code.jump(IFEQ, skip);
            code.invokestatic("pli/runtime/Views", "flushAll", "()V");
            code.place(skip);
        }

        /** For a scalar reference: push the Java array holding its value and the index in it. */
        void scalarAddress(Ref r) {
            Var v = r.var;
            if (!v.based) {
                pushStorage(v, r.line);
                code.iconst(0);
                return;
            }
            // a based scalar: the pointer may refer to an element of an array (ADDR(A(3)))
            genExpr(r.qualifier);
            code.op(DUP, 1);
            code.iconst(v.recIndex);
            code.classConst(v.storageClass());
            code.sconst(v.qual);
            boolean d = pushDesc(v, r);
            if (d) {
                bp("memberArrV", "(" + OBJ + "ILjava/lang/Class;" + S + S + ")" + OBJ);
            } else {
                bp("memberArr", "(" + OBJ + "ILjava/lang/Class;" + S + ")" + OBJ);
            }
            code.checkcast(v.storageClass());
            code.op(SWAP, 0);
            code.iconst(v.recIndex);
            if (d) {
                pushDesc(v, r);
                bp("memberIdxV", "(" + OBJ + "I" + S + ")I");
            } else {
                bp("memberIdx", "(" + OBJ + "I)I");
            }
        }

        String dataField(Type t) {
            switch (t.kind) {
                case BIN: return "l";
                case FLT: return "d";
                case DEC: return "b";
                case CPLX: case PTR: case EVENT: case TASK: case AREA: case FILE: case ENTRY: case LABEL: case JOBJ: return "o";
                default: return "s";
            }
        }

        /** For an element reference: push the element vector and the flat index. */
        void elementAddress(Ref r) {
            storage(r);
            code.op(DUP, 1);
            code.getfield(PARR, dataField(r.var.type), r.var.type.cellDesc());
            code.op(SWAP, 0);
            genIndex(r);
        }

        void arrLoad(Type t) {
            switch (t.kind) {
                case BIN: code.op(LALOAD, 0); break;
                case FLT: code.op(DALOAD, 0); break;
                default: code.op(AALOAD, -1);
            }
        }

        /** [arr, idx] on the stack: becomes [arr, arr, idx], so the array is still there after the store */
        void keepArray() {
            code.op(SWAP, 0);
            code.op(DUP_X1, 1);
            code.op(SWAP, 0);
        }

        void arrStore(Type t) {
            switch (t.kind) {
                case BIN: code.op(LASTORE, -4); break;
                case FLT: code.op(DASTORE, -4); break;
                default: code.op(AASTORE, -3);
            }
        }

        /** With the PArr on the stack, push the flat index for the subscripts. */
        void genIndex(Ref r) {
            int n = r.args.size();
            if (n <= 3) {
                for (Expr a : r.args) genAs(a, Type.BIN31);
                String d = "(" + "J".repeat(n) + ")I";
                code.invokevirtual(PARR, "idx" + n, d);
            } else {
                code.iconst(n);
                code.newarray(T_LONG);
                for (int i = 0; i < n; i++) {
                    code.op(DUP, 1);
                    code.iconst(i);
                    genAs(r.args.get(i), Type.BIN31);
                    code.op(LASTORE, -4);
                }
                code.invokevirtual(PARR, "idxN", "([J)I");
            }
        }

        // --------------------------------------------------------- temps

        void tempStore(Temp t) {
            if (t.slot < 0) t.slot = code.allocLocal(t.type.slots());
            switch (t.type.kind) {
                case BIN: code.lstore(t.slot); break;
                case FLT: code.dstore(t.slot); break;
                case BOOL: code.istore(t.slot); break;
                default: code.astore(t.slot);
            }
        }

        void tempLoad(Temp t) {
            if (t.slot < 0) throw new IllegalStateException("internal: temp used before assignment");
            switch (t.type.kind) {
                case BIN: code.lload(t.slot); break;
                case FLT: code.dload(t.slot); break;
                case BOOL: code.iload(t.slot); break;
                default: code.aload(t.slot);
            }
        }

        // ---------------------------------------------------- conversions

        void genAs(Expr e, Type to) {
            genExpr(e);
            convert(e.type, to);
        }

        void cond(Expr e) {
            genExpr(e);
            convert(e.type, Type.BOOL);
        }

        /** Turn an int sign (-1/0/1 or any int) on the stack into 0/1. */
        void normalizeBool() {
            Label z = code.label(), end = code.label();
            code.jump(IFEQ, z);
            code.iconst(1);
            code.jump(GOTO, end);
            code.place(z);
            code.iconst(0);
            code.place(end);
        }

        void convert(Type from, Type to) {
            Kind f = from.kind, t = to.kind;
            if (f == Kind.JOBJ || t == Kind.JOBJ) {
                convertJava(from, to);
                return;
            }
            if (t == Kind.CPLX && f != Kind.CPLX) {
                if (f == Kind.CHAR) {
                    bi("strToCplx", "(" + S + ")Ljava/lang/Object;");
                } else {
                    convert(from, Type.FLT16);
                    bi("cplxOf", "(D)Ljava/lang/Object;");
                }
                return;
            }
            if (f == Kind.CPLX && t != Kind.CPLX) {
                if (t == Kind.CHAR) {
                    code.iconst(from.cplxFixed() ? from.scale : from.prec);
                    code.iconst(from.cplxFixed() ? 1 : 0);
                    bi("fmtCplx", "(Ljava/lang/Object;II)" + S);
                } else {
                    // to a real type: the real part
                    bi("cRe", "(Ljava/lang/Object;)D");
                    convert(Type.FLT16, to);
                }
                return;
            }
            if (from.numericPic() && (t == Kind.CHAR || t == Kind.BIT)) {
                // the character value of a numeric picture is its edited form
                code.sconst(from.pic);
                if (f == Kind.DEC) bi("picEdit", "(" + BDD + S + ")" + S);
                else bi("picEditF", "(D" + S + ")" + S);
                if (t == Kind.BIT) code.invokestatic(RT, "strToBit", "(" + S + ")" + S);
                return;
            }
            if (from.u64() && !to.u64() && t != Kind.BIN) {
                // UNSIGNED FIXED BIN(64): its value as a decimal first, the bits as they are
                if (t == Kind.BIT) {
                    bx("u64ToBit", "(J)" + S);
                    return;
                }
                bx("u64ToDec", "(J)" + BDD);
                convert(Type.DECDYN, to);
                return;
            }
            if (to.u64() && t != f && f == Kind.FLT) {
                bx("dblToU64", "(D)J");
                return;
            }
            if (f == t) return;
            switch (t) {
                case BIN:
                    switch (f) {
                        case DEC: code.invokevirtual(BD, "longValue", "()J"); return;
                        case FLT: code.op(D2L, 0); return;
                        case CHAR: code.invokestatic(RT, "strToLong", "(" + S + ")J"); return;
                        case BIT: code.invokestatic(RT, "bitToLong", "(" + S + ")J"); return;
                        case BOOL: code.op(I2L, 1); return;
                        default: break;
                    }
                    break;
                case FLT:
                    switch (f) {
                        case BIN: code.op(L2D, 0); return;
                        case DEC: code.invokevirtual(BD, "doubleValue", "()D"); return;
                        case CHAR: code.invokestatic(RT, "strToDbl", "(" + S + ")D"); return;
                        case BIT:
                            code.invokestatic(RT, "bitToLong", "(" + S + ")J");
                            code.op(L2D, 0);
                            return;
                        case BOOL: code.op(I2D, 1); return;
                        default: break;
                    }
                    break;
                case DEC:
                    switch (f) {
                        case BIN: code.invokestatic(BD, "valueOf", "(J)" + BDD); return;
                        case FLT:
                            code.iconst(-1);
                            code.invokestatic(RT, "dblToDec", "(DI)" + BDD);
                            return;
                        case CHAR:
                            code.iconst(-1);
                            code.invokestatic(RT, "strToDec", "(" + S + "I)" + BDD);
                            return;
                        case BIT:
                            code.invokestatic(RT, "bitToLong", "(" + S + ")J");
                            code.invokestatic(BD, "valueOf", "(J)" + BDD);
                            return;
                        case BOOL:
                            code.op(I2L, 1);
                            code.invokestatic(BD, "valueOf", "(J)" + BDD);
                            return;
                        default: break;
                    }
                    break;
                case CHAR:
                    switch (f) {
                        case BIN: code.invokestatic(RT, "fmtL", "(J)" + S); return;
                        case FLT:
                            code.iconst(from.prec);
                            code.invokestatic(RT, "fmtD", "(DI)" + S);
                            return;
                        case DEC:
                            code.iconst(from.scale);
                            code.invokestatic(RT, "fmtB", "(" + BDD + "I)" + S);
                            return;
                        case BIT: return;
                        case BOOL: code.invokestatic(RT, "boolToBit", "(I)" + S); return;
                        default: break;
                    }
                    break;
                case BIT:
                    switch (f) {
                        case BOOL: code.invokestatic(RT, "boolToBit", "(I)" + S); return;
                        case BIN:
                            // FIXED DECIMAL(p) held as a long: as FIXED BINARY(CEIL(p * 3.32)), as IBM converts it
                            code.iconst(from.decimalBase ? Math.min(63, (int) Math.ceil(from.prec * 3.32)) : from.prec);
                            code.invokestatic(RT, "longToBit", "(JI)" + S);
                            return;
                        case FLT:
                            code.op(D2L, 0);
                            code.iconst(53);
                            code.invokestatic(RT, "longToBit", "(JI)" + S);
                            return;
                        case DEC:
                            code.invokevirtual(BD, "longValue", "()J");
                            code.iconst(Math.min(63, (int) Math.ceil(Math.max(1, from.prec - Math.max(0, from.scale)) * 3.32)));
                            code.invokestatic(RT, "longToBit", "(JI)" + S);
                            return;
                        case CHAR: code.invokestatic(RT, "strToBit", "(" + S + ")" + S); return;
                        default: break;
                    }
                    break;
                case BOOL:
                    switch (f) {
                        case BIT: code.invokestatic(RT, "bitTrue", "(" + S + ")I"); return;
                        case BIN:
                            code.lconst(0);
                            code.op(LCMP, -3);
                            normalizeBool();
                            return;
                        case FLT:
                            code.dconst(0);
                            code.op(DCMPL, -3);
                            normalizeBool();
                            return;
                        case DEC:
                            code.invokevirtual(BD, "signum", "()I");
                            normalizeBool();
                            return;
                        case CHAR:
                            code.invokestatic(RT, "strToBit", "(" + S + ")" + S);
                            code.invokestatic(RT, "bitTrue", "(" + S + ")I");
                            return;
                        default: break;
                    }
                    break;
                default:
                    break;
            }
            throw new IllegalStateException("internal: cannot convert " + from + " to " + to);
        }

        /** Convert and then apply the target's length / scale. */
        void convertStore(Type from, Type to) {
            convert(from, to);
            fit(to);
        }

        void fit(Type to) {
            switch (to.kind) {
                case CHAR:
                    if (to.len < 0) return;
                    code.iconst(to.len);
                    if (to.uchar()) {
                        // UCHAR: the length counts code points
                        code.iconst(to.varying ? 1 : 0);
                        bx("fitU", "(" + S + "IZ)" + S);
                        return;
                    }
                    code.invokestatic(RT, (to.varying ? "fitVar" : "fitChar") + (enabled(pli.runtime.Conds.STRINGSIZE) ? "Z" : ""),
                            "(" + S + "I)" + S);
                    if (to.pic != null) {
                        code.sconst(to.pic);
                        bi("picCheck", "(" + S + S + ")" + S);
                    }
                    return;
                case BIT:
                    if (to.len < 0) return;
                    code.iconst(to.len);
                    code.invokestatic(RT, (to.varying ? "fitVarBit" : "fitBit") + (enabled(pli.runtime.Conds.STRINGSIZE) ? "Z" : ""),
                            "(" + S + "I)" + S);
                    return;
                case CPLX:
                    if (to.cplxFixed()) {
                        code.iconst(to.scale);
                        bi("cFix", "(Ljava/lang/Object;I)Ljava/lang/Object;");
                    }
                    return;
                case DEC:
                    if (to.pic != null) {
                        code.sconst(to.pic);
                        bi("picFit", "(" + BDD + S + ")" + BDD);
                        return;
                    }
                    if (to.scale < 0) return;
                    code.iconst(to.scale);
                    code.invokestatic(RT, "decScale", "(" + BDD + "I)" + BDD);
                    if (to.binScale() != null) {
                        code.iconst(to.binScale().q);
                        bi("binScale", "(" + BDD + "I)" + BDD);
                        if (enabled(pli.runtime.Conds.SIZE)) {
                            code.iconst(to.binScale().p);
                            code.iconst(to.binScale().q);
                            bi("sizeBin", "(" + BDD + "II)" + BDD);
                        }
                        return;
                    }
                    if (enabled(pli.runtime.Conds.SIZE)) {
                        code.iconst(to.prec);
                        bi("sizeB", "(" + BDD + "I)" + BDD);
                    }
                    return;
                case BIN:
                    if (enabled(pli.runtime.Conds.SIZE) && to.ord() == null && to.prec < 63) {
                        code.iconst(to.prec);
                        code.iconst(to.decimalBase ? 1 : 0);
                        bi("sizeL", "(JII)J");
                    }
                    return;
                default:
            }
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
        private int keep(Type t) {
            switch (t.kind) {
                case BIN: { int k = code.allocLocal(2); code.lstore(k); return k; }
                case FLT: { int k = code.allocLocal(2); code.dstore(k); return k; }
                case BOOL: { int k = code.allocLocal(1); code.istore(k); return k; }
                default: { int k = code.allocLocal(1); code.astore(k); return k; }
            }
        }

        private void reload(Type t, int k) {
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

        // ---------------------------------------------------------- calls

        /** conversions to and from HANDLE JAVA (Resolver.checkAssignable allowed them) */
        private void convertJava(Type from, Type to) {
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
        private void castCheck(String cls) {
            castCheck(cls, null);
        }

        /** the same, for the object an instance method (entry) is called on */
        private void castCheck(String cls, String entry) {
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
        private void genReceiver(Ref r, String what) {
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

        private void bj(String name, String desc) {
            code.invokestatic("pli/runtime/JavaCall", name, desc);
        }

        /** a PL/I value of type t on the stack, as the Java parameter type c */
        private void javaArg(Type t, Class<?> c) {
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
        private void boxFor(Type t) {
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
        private Type javaResult(Class<?> c) {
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

        // ---------------------------------------------------- assignment

        interface Gen {
            void gen();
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

        /** the conditions disabled (pli.runtime.Conds bits) for the statement being generated */
        int curMask = pli.runtime.Conds.DEFAULT;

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
}
