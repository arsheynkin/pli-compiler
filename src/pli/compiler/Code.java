package pli.compiler;

import java.util.ArrayList;
import java.util.List;

/** Bytecode assembler for one method, with labels and automatic max-stack tracking. */
final class Code {
    // opcodes
    static final int ACONST_NULL = 1, ICONST_0 = 3, LCONST_0 = 9, DCONST_0 = 14, BIPUSH = 16, SIPUSH = 17,
            LDC = 18, LDC_W = 19, LDC2_W = 20, ILOAD = 21, LLOAD = 22, DLOAD = 24, ALOAD = 25,
            IALOAD = 46, LALOAD = 47, DALOAD = 49, AALOAD = 50,
            ISTORE = 54, LSTORE = 55, DSTORE = 57, ASTORE = 58,
            IASTORE = 79, LASTORE = 80, DASTORE = 82, AASTORE = 83,
            POP = 87, POP2 = 88, DUP = 89, DUP_X1 = 90, DUP2 = 92, SWAP = 95,
            IADD = 96, LADD = 97, DADD = 99, ISUB = 100, LSUB = 101, DSUB = 103, LMUL = 105, DMUL = 107,
            DDIV = 111, LNEG = 117, DNEG = 119, IAND = 126, IOR = 128, IXOR = 130,
            I2L = 133, I2D = 135, L2I = 136, L2D = 138, D2I = 142, D2L = 143,
            LCMP = 148, DCMPL = 151, DCMPG = 152,
            IFEQ = 153, IFNE = 154, IFLT = 155, IFGE = 156, IFGT = 157, IFLE = 158,
            IF_ICMPEQ = 159, IF_ICMPNE = 160, IF_ICMPLT = 161, IF_ICMPGE = 162, IF_ICMPGT = 163, IF_ICMPLE = 164,
            GOTO = 167, IRETURN = 172, LRETURN = 173, DRETURN = 175, ARETURN = 176, RETURN = 177,
            GETSTATIC = 178, PUTSTATIC = 179, GETFIELD = 180, PUTFIELD = 181,
            INVOKEVIRTUAL = 182, INVOKESPECIAL = 183, INVOKESTATIC = 184,
            NEW = 187, NEWARRAY = 188, ANEWARRAY = 189, ARRAYLENGTH = 190, ATHROW = 191, CHECKCAST = 192,
            WIDE = 196, IFNULL = 198, IFNONNULL = 199;

    static final int T_INT = 10, T_LONG = 11, T_DOUBLE = 7;

    static final class Label {
        int pos = -1;
        int depth = -1;
        final List<int[]> fixups = new ArrayList<>();
    }

    private final ClassFile cf;
    private byte[] buf = new byte[256];
    int len = 0;
    private int stack = 0;
    int maxStack = 0;
    int maxLocals = 0;
    private int nextLocal = 0;
    private boolean reachable = true;
    final List<int[]> handlers = new ArrayList<>();
    final List<int[]> lines = new ArrayList<>();
    /** LocalVariableTable entries {name, descriptor, slot}: each covers the whole method */
    final List<Object[]> localVars = new ArrayList<>();

    Code(ClassFile cf, int argSlots) {
        this.cf = cf;
        nextLocal = argSlots;
        maxLocals = argSlots;
        firstLocal = argSlots;
    }

    private final int firstLocal;
    /** for each local (not a parameter): the store instruction that first set it (each local has one type) */
    private final java.util.TreeMap<Integer, Integer> stores = new java.util.TreeMap<>();

    /**
     * Give every local of the method a value of its type. Run first when exception handlers can
     * jump into the middle of the code (GO TO from another block): then every local has the same
     * type everywhere, as the verifier needs at those jumps.
     */
    void initLocals() {
        for (java.util.Map.Entry<Integer, Integer> e : new java.util.TreeMap<>(stores).entrySet()) {
            int s = e.getKey();
            switch (e.getValue()) {
                case ISTORE: iconst(0); istore(s); break;
                case LSTORE: lconst(0); lstore(s); break;
                case DSTORE: dconst(0); dstore(s); break;
                default: aconstNull(); astore(s);
            }
        }
    }

    // ------------------------------------------------------------- raw output

    private void u1(int b) {
        if (len == buf.length) buf = java.util.Arrays.copyOf(buf, buf.length * 2);
        buf[len++] = (byte) b;
    }

    private void u2(int v) {
        u1(v >> 8);
        u1(v);
    }

    /**
     * The operand stack depth below the code being generated: 0, except for statements generated
     * in the middle of an expression (the loop that computes an array temporary).
     */
    int floor = 0;

    private void adjust(int delta) {
        if (!reachable) {
            reachable = true;
            stack = floor;
        }
        stack += delta;
        if (stack < 0) throw new IllegalStateException("internal: operand stack underflow");
        if (stack > maxStack) maxStack = stack;
    }

    /** emit a one-byte instruction with the given stack effect */
    void op(int opcode, int delta) {
        adjust(delta);
        u1(opcode);
        if (opcode == ATHROW || (opcode >= IRETURN && opcode <= RETURN)) reachable = false;
    }

    boolean isReachable() { return reachable; }

    int depth() { return stack; }

    int allocLocal(int slots) {
        int n = nextLocal;
        nextLocal += slots;
        if (nextLocal > maxLocals) maxLocals = nextLocal;
        if (nextLocal > 65535) throw new CompileError(0, "too many local variables");
        return n;
    }

    void line(int line) {
        if (line <= 0) return;
        if (!lines.isEmpty()) {
            int[] last = lines.get(lines.size() - 1);
            if (last[0] == len) {
                last[1] = line;
                return;
            }
            if (last[1] == line) return;
        }
        lines.add(new int[] {len, line});
    }

    // --------------------------------------------------------------- constants

    void iconst(int v) {
        if (v >= -1 && v <= 5) op(ICONST_0 + v, 1);
        else if (v >= -128 && v <= 127) {
            op(BIPUSH, 1);
            u1(v);
        } else if (v >= -32768 && v <= 32767) {
            op(SIPUSH, 1);
            u2(v);
        } else ldcIndex(cf.integer(v), 1);
    }

    void lconst(long v) {
        if (v == 0 || v == 1) op(LCONST_0 + (int) v, 2);
        else {
            adjust(2);
            u1(LDC2_W);
            u2(cf.longConst(v));
        }
    }

    void dconst(double v) {
        if ((v == 0 && 1 / v > 0) || v == 1) op(DCONST_0 + (int) v, 2);
        else {
            adjust(2);
            u1(LDC2_W);
            u2(cf.doubleConst(v));
        }
    }

    private void ldcIndex(int idx, int delta) {
        adjust(delta);
        if (idx < 256) {
            u1(LDC);
            u1(idx);
        } else {
            u1(LDC_W);
            u2(idx);
        }
    }

    void sconst(String s) { ldcIndex(cf.string(s), 1); }

    void classConst(String internalName) { ldcIndex(cf.classRef(internalName), 1); }

    void aconstNull() { op(ACONST_NULL, 1); }

    // ------------------------------------------------------------------ locals

    private void local(int opcode, int idx, int delta) {
        adjust(delta);
        if ((opcode == ISTORE || opcode == LSTORE || opcode == DSTORE || opcode == ASTORE) && idx >= firstLocal)
            stores.putIfAbsent(idx, opcode);
        if (idx < 256) {
            u1(opcode);
            u1(idx);
        } else {
            u1(WIDE);
            u1(opcode);
            u2(idx);
        }
    }

    void aload(int i) { local(ALOAD, i, 1); }

    void astore(int i) { local(ASTORE, i, -1); }

    void iload(int i) { local(ILOAD, i, 1); }

    void istore(int i) { local(ISTORE, i, -1); }

    void lload(int i) { local(LLOAD, i, 2); }

    void lstore(int i) { local(LSTORE, i, -2); }

    void dload(int i) { local(DLOAD, i, 2); }

    void dstore(int i) { local(DSTORE, i, -2); }

    // ----------------------------------------------------------- member access

    static int slots(String desc) {
        char c = desc.charAt(0);
        if (c == 'V') return 0;
        return (c == 'J' || c == 'D') ? 2 : 1;
    }

    static int argSlots(String methodDesc) {
        int n = 0;
        int i = 1;
        while (methodDesc.charAt(i) != ')') {
            char c = methodDesc.charAt(i);
            if (c == 'J' || c == 'D') {
                n += 2;
                i++;
            } else if (c == 'L') {
                n++;
                i = methodDesc.indexOf(';', i) + 1;
            } else if (c == '[') {
                while (methodDesc.charAt(i) == '[') i++;
                if (methodDesc.charAt(i) == 'L') i = methodDesc.indexOf(';', i) + 1;
                else i++;
                n++;
            } else {
                n++;
                i++;
            }
        }
        return n;
    }

    static int retSlots(String methodDesc) {
        return slots(methodDesc.substring(methodDesc.indexOf(')') + 1));
    }

    void invokestatic(String owner, String name, String desc) {
        adjust(-argSlots(desc) + retSlots(desc));
        u1(INVOKESTATIC);
        u2(cf.methodRef(owner, name, desc));
    }

    void invokevirtual(String owner, String name, String desc) {
        adjust(-argSlots(desc) - 1 + retSlots(desc));
        u1(INVOKEVIRTUAL);
        u2(cf.methodRef(owner, name, desc));
    }

    void invokeinterface(String owner, String name, String desc) {
        int n = argSlots(desc) + 1;
        adjust(-n + retSlots(desc));
        u1(185); // INVOKEINTERFACE
        u2(cf.interfaceMethodRef(owner, name, desc));
        u1(n);
        u1(0);
    }

    /** invokespecial of a constructor (the uninitialized reference and the arguments are popped) */
    void invokeInit(String owner, String desc) {
        adjust(-argSlots(desc) - 1);
        u1(INVOKESPECIAL);
        u2(cf.methodRef(owner, "<init>", desc));
    }

    void newObject(String cls) {
        adjust(1);
        u1(NEW);
        u2(cf.classRef(cls));
    }

    void instanceOf(String cls) {
        adjust(0);
        u1(193); // INSTANCEOF
        u2(cf.classRef(cls));
    }

    void getstatic(String owner, String name, String desc) {
        adjust(slots(desc));
        u1(GETSTATIC);
        u2(cf.fieldRef(owner, name, desc));
    }

    void putstatic(String owner, String name, String desc) {
        adjust(-slots(desc));
        u1(PUTSTATIC);
        u2(cf.fieldRef(owner, name, desc));
    }

    void putfield(String owner, String name, String desc) {
        adjust(-1 - slots(desc));
        u1(181); // PUTFIELD
        u2(cf.fieldRef(owner, name, desc));
    }

    void getfield(String owner, String name, String desc) {
        adjust(-1 + slots(desc));
        u1(GETFIELD);
        u2(cf.fieldRef(owner, name, desc));
    }

    void newarray(int type) {
        adjust(0);
        u1(NEWARRAY);
        u1(type);
    }

    void anewarray(String cls) {
        adjust(0);
        u1(ANEWARRAY);
        u2(cf.classRef(cls));
    }

    void checkcast(String cls) {
        adjust(0);
        u1(CHECKCAST);
        u2(cf.classRef(cls));
    }

    // ------------------------------------------------------------------ jumps

    private final List<Label> allLabels = new ArrayList<>();

    Label label() {
        Label l = new Label();
        allLabels.add(l);
        return l;
    }

    void jump(int opcode, Label l) {
        int pop;
        if (opcode == GOTO) pop = 0;
        else if (opcode >= IF_ICMPEQ && opcode <= 166) pop = 2;
        else pop = 1;
        adjust(-pop);
        if (l.depth >= 0 && l.depth != stack)
            throw new IllegalStateException("internal: inconsistent stack depth at jump");
        l.depth = stack;
        int at = len;
        u1(opcode);
        l.fixups.add(new int[] {at, len});
        u2(0);
        if (opcode == GOTO) reachable = false;
    }

    void place(Label l) {
        if (l.pos >= 0) throw new IllegalStateException("internal: label placed twice");
        if (l.depth >= 0) {
            if (reachable && stack != l.depth) throw new IllegalStateException("internal: inconsistent stack depth at label");
            stack = l.depth;
        } else {
            if (!reachable) stack = floor;
            l.depth = stack;
        }
        reachable = true;
        l.pos = len;
    }

    /** Place a label at which an exception handler starts (one reference on the stack). */
    void placeHandler(Label l) {
        l.pos = len;
        l.depth = 1;
        stack = 1;
        reachable = true;
        if (stack > maxStack) maxStack = stack;
    }

    void addHandler(Label start, Label end, Label handler, String exceptionClass) {
        handlers.add(new int[] {start.pos, end.pos, handler.pos, cf.classRef(exceptionClass)});
    }

    byte[] finish() {
        for (int[] h : handlers) {
            if (h[0] < 0 || h[1] < 0 || h[2] < 0) throw new IllegalStateException("internal: unplaced handler label");
        }
        if (len > 65535) throw new CompileError(0, "a procedure is too large (more than 64K of bytecode)");
        resolveLabels(allLabels);
        return java.util.Arrays.copyOf(buf, len);
    }

    /** Resolve jump offsets. Must be called after all labels are placed. */
    private void resolveLabels(List<Label> all) {
        for (Label l : all) {
            if (l.fixups.isEmpty()) continue;
            if (l.pos < 0) throw new IllegalStateException("internal: label used but never placed");
            for (int[] f : l.fixups) {
                int off = l.pos - f[0];
                if (off < -32768 || off > 32767)
                    throw new CompileError(0, "a procedure is too large (jump offset exceeds 32K); split it into smaller procedures");
                buf[f[1]] = (byte) (off >> 8);
                buf[f[1] + 1] = (byte) off;
            }
        }
    }
}
