package pli.compiler;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal JVM class-file writer. Classes are emitted as version 49 (Java 5), which the
 * JVM verifies by type inference, so no StackMapTable frames are needed.
 */
final class ClassFile {
    /**
     * Leave out the line-number tables (with the property plic.noLineNumbers=true), as a test
     * of how programs behave where stack traces have no line numbers, such as under CheerpJ.
     */
    static final boolean NO_LINE_NUMBERS = Boolean.getBoolean("plic.noLineNumbers");

    static final int ACC_PUBLIC = 0x0001, ACC_STATIC = 0x0008, ACC_SUPER = 0x0020;

    private final ByteArrayOutputStream poolBytes = new ByteArrayOutputStream();
    private final DataOutputStream pool = new DataOutputStream(poolBytes);
    private int poolCount = 1;
    private final Map<String, Integer> poolMap = new HashMap<>();

    final String name;
    private final int thisClass, superClass;
    private final List<byte[]> fields = new ArrayList<>();
    private final List<byte[]> methods = new ArrayList<>();
    private final String sourceFile;

    ClassFile(String name, String sourceFile) {
        this.name = name;
        this.sourceFile = sourceFile;
        thisClass = classRef(name);
        superClass = classRef("java/lang/Object");
    }

    // --------------------------------------------------------- constant pool

    private int entry(String key, int slots, IOConsumer w) {
        Integer i = poolMap.get(key);
        if (i != null) return i;
        int idx = poolCount;
        try {
            w.accept(pool);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        poolCount += slots;
        if (poolCount > 65535) throw new CompileError(0, "program too large: constant pool overflow");
        poolMap.put(key, idx);
        return idx;
    }

    interface IOConsumer {
        void accept(DataOutputStream d) throws IOException;
    }

    int utf8(String s) {
        return entry("U" + s, 1, d -> {
            d.writeByte(1);
            d.writeUTF(s);
        });
    }

    int classRef(String internalName) {
        int u = utf8(internalName);
        return entry("C" + internalName, 1, d -> {
            d.writeByte(7);
            d.writeShort(u);
        });
    }

    int string(String s) {
        if (s.length() > 20000) throw new CompileError(0, "string constant too long");
        int u = utf8(s);
        return entry("S" + s, 1, d -> {
            d.writeByte(8);
            d.writeShort(u);
        });
    }

    int integer(int v) {
        return entry("I" + v, 1, d -> {
            d.writeByte(3);
            d.writeInt(v);
        });
    }

    int longConst(long v) {
        return entry("J" + v, 2, d -> {
            d.writeByte(5);
            d.writeLong(v);
        });
    }

    int doubleConst(double v) {
        return entry("D" + Double.doubleToRawLongBits(v), 2, d -> {
            d.writeByte(6);
            d.writeDouble(v);
        });
    }

    private int nameAndType(String n, String desc) {
        int a = utf8(n), b = utf8(desc);
        return entry("N" + n + ":" + desc, 1, d -> {
            d.writeByte(12);
            d.writeShort(a);
            d.writeShort(b);
        });
    }

    int fieldRef(String owner, String n, String desc) {
        int c = classRef(owner), nt = nameAndType(n, desc);
        return entry("F" + owner + "." + n + ":" + desc, 1, d -> {
            d.writeByte(9);
            d.writeShort(c);
            d.writeShort(nt);
        });
    }

    int methodRef(String owner, String n, String desc) {
        int c = classRef(owner), nt = nameAndType(n, desc);
        return entry("M" + owner + "." + n + ":" + desc, 1, d -> {
            d.writeByte(10);
            d.writeShort(c);
            d.writeShort(nt);
        });
    }

    int interfaceMethodRef(String owner, String n, String desc) {
        int c = classRef(owner), nt = nameAndType(n, desc);
        return entry("I" + owner + "." + n + ":" + desc, 1, d -> {
            d.writeByte(11);
            d.writeShort(c);
            d.writeShort(nt);
        });
    }

    // ------------------------------------------------------------- members

    void addField(String n, String desc) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        try {
            d.writeShort(ACC_PUBLIC | ACC_STATIC);
            d.writeShort(utf8(n));
            d.writeShort(utf8(desc));
            d.writeShort(0);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        fields.add(b.toByteArray());
    }

    void addMethod(String n, String desc, Code code) {
        byte[] body = code.finish();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        try {
            d.writeShort(ACC_PUBLIC | ACC_STATIC);
            d.writeShort(utf8(n));
            d.writeShort(utf8(desc));
            d.writeShort(1);
            d.writeShort(utf8("Code"));
            // Code attribute
            ByteArrayOutputStream cb = new ByteArrayOutputStream();
            DataOutputStream c = new DataOutputStream(cb);
            c.writeShort(code.maxStack);
            c.writeShort(code.maxLocals);
            c.writeInt(body.length);
            c.write(body);
            c.writeShort(code.handlers.size());
            for (int[] h : code.handlers) {
                c.writeShort(h[0]);
                c.writeShort(h[1]);
                c.writeShort(h[2]);
                c.writeShort(h[3]);
            }
            List<int[]> lines = NO_LINE_NUMBERS ? List.of() : code.lines;
            List<Object[]> lv = code.localVars;
            c.writeShort((lines.isEmpty() ? 0 : 1) + (lv.isEmpty() ? 0 : 1));
            if (!lines.isEmpty()) {
                c.writeShort(utf8("LineNumberTable"));
                c.writeInt(2 + lines.size() * 4);
                c.writeShort(lines.size());
                for (int[] l : lines) {
                    c.writeShort(l[0]);
                    c.writeShort(l[1]);
                }
            }
            if (!lv.isEmpty()) {
                // for debuggers: the PL/I variables held in locals (named by their Java names; see DebugInfo)
                c.writeShort(utf8("LocalVariableTable"));
                c.writeInt(2 + lv.size() * 10);
                c.writeShort(lv.size());
                for (Object[] v : lv) {
                    c.writeShort(0);
                    c.writeShort(body.length);
                    c.writeShort(utf8((String) v[0]));
                    c.writeShort(utf8((String) v[1]));
                    c.writeShort((Integer) v[2]);
                }
            }
            byte[] attr = cb.toByteArray();
            d.writeInt(attr.length);
            d.write(attr);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        methods.add(b.toByteArray());
    }

    byte[] toBytes() {
        int sf = utf8("SourceFile");
        int sfName = utf8(sourceFile);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        try {
            d.writeInt(0xCAFEBABE);
            d.writeShort(0);
            d.writeShort(49);
            d.writeShort(poolCount);
            d.write(poolBytes.toByteArray());
            d.writeShort(ACC_PUBLIC | ACC_SUPER);
            d.writeShort(thisClass);
            d.writeShort(superClass);
            d.writeShort(0);
            d.writeShort(fields.size());
            for (byte[] f : fields) d.write(f);
            d.writeShort(methods.size());
            for (byte[] m : methods) d.write(m);
            d.writeShort(1);
            d.writeShort(sf);
            d.writeInt(2);
            d.writeShort(sfName);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return b.toByteArray();
    }
}
