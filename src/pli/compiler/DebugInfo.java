package pli.compiler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a debugger needs to know about a compiled program: for each class, its PL/I variables (by
 * the Java names of their storage), its procedures and ON-units (by method), and how the line
 * numbers in its code map to source lines.
 */
public final class DebugInfo {
    /** a PL/I variable (or an elementary item of a structure) */
    public static final class VarInfo {
        /** the Java name of its storage: a local variable of a method, or a static field */
        public String javaName;
        /** its name, and its qualified name (S.A.X for a structure member) */
        public String name, qual;
        /** its attributes as declared, e.g. FIXED BIN(31) DIMENSION(1:10) */
        public String type;
        /** how to show its value: see pli.runtime.Dbg.show */
        public String format;
        /** how to give it a value (pli.runtime.Dbg.set), or null if the debugger cannot */
        public String setType;
        /** the method of the procedure or ON-unit that declares it */
        public String method;
        /** held in a static field (not a local of the method) */
        public boolean field;
        public boolean controlled, based, array, param;
        /** BASED(p): the pointer, as written */
        public String basedOn;
        public int line;
    }

    /** a procedure, an entry point or an ON-unit: one JVM method */
    public static final class ProcInfo {
        public String method;
        /** as the user sees it: the procedure's name, or ON ZERODIVIDE */
        public String name;
        /** the method of the enclosing procedure, or null */
        public String parent;
        public boolean onUnit;
    }

    /** one class: one compilation unit */
    public static final class ClassInfo {
        public String className;
        /** the source file */
        public String file;
        /** null: the line numbers in the code are those of file; else the preprocessor's map (see RT.sourceLine) */
        public String lineMap;
        public final Map<String, VarInfo> vars = new LinkedHashMap<>();
        public final Map<String, ProcInfo> procs = new LinkedHashMap<>();

        /** the variables a frame of method sees: its own and its enclosing procedures' */
        public List<VarInfo> visible(String method) {
            List<VarInfo> out = new ArrayList<>();
            List<String> chain = new ArrayList<>();
            for (String m = method; m != null && !chain.contains(m); ) {
                chain.add(m);
                ProcInfo p = procs.get(m);
                m = p == null ? null : p.parent;
            }
            for (String m : chain) for (VarInfo v : vars.values()) if (m.equals(v.method)) out.add(v);
            return out;
        }

        /** source (file, line) of a line number in the code */
        public Object[] source(int codeLine) {
            if (lineMap == null) return new Object[] {file, codeLine};
            String f = file;
            int line = codeLine;
            int best = -1;
            for (String run : lineMap.split("\n")) {
                if (run.isEmpty()) continue;
                String[] p = run.split(":", 3);
                int out = Integer.parseInt(p[0]);
                if (out <= codeLine && out > best) {
                    best = out;
                    f = p[2];
                    line = Integer.parseInt(p[1]) + (codeLine - out);
                }
            }
            return new Object[] {f, line};
        }

        /** the line numbers in the code that come from line of source file f */
        public List<Integer> codeLines(String f, int line) {
            List<Integer> out = new ArrayList<>();
            if (lineMap == null) {
                if (f.equals(file)) out.add(line);
                return out;
            }
            String[] runs = lineMap.split("\n");
            for (int i = 0; i < runs.length; i++) {
                if (runs[i].isEmpty()) continue;
                String[] p = runs[i].split(":", 3);
                if (!p[2].equals(f)) continue;
                int out0 = Integer.parseInt(p[0]), src0 = Integer.parseInt(p[1]);
                int end = Integer.MAX_VALUE;
                if (i + 1 < runs.length && !runs[i + 1].isEmpty()) end = Integer.parseInt(runs[i + 1].split(":", 3)[0]);
                int k = line - src0;
                if (k >= 0 && out0 + k < end) out.add(out0 + k);
            }
            return out;
        }
    }

    public final Map<String, ClassInfo> classes = new LinkedHashMap<>();
}
