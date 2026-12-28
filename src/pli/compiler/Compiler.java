package pli.compiler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Public API used by tools such as the IDE. */
public final class Compiler {
    private Compiler() {}

    public static final class Result {
        public final boolean ok;
        /** the class with the program's main method */
        public final String className;
        public final byte[] classBytes;
        /** every class of the program (its compilation units, and any found by autocall) */
        public final Map<String, byte[]> classes;
        public final List<String> warnings;
        public final String error;
        public final int errorLine;
        /** the source file the error is in */
        public final String errorFile;
        final Linker.Program program;
        /** each external procedure linked into the program (not in the main source), with the file it came from */
        public final Map<String, String> externals = new LinkedHashMap<>();
        /** for a debugger: the variables, procedures and line numbers of each class */
        public final DebugInfo debug = new DebugInfo();

        Result(Linker.Program p, String error, String errorFile, int errorLine) {
            this.ok = p != null;
            this.program = p;
            this.className = p == null ? null : p.main.className;
            this.classBytes = p == null ? null : p.classes.get(p.main.className);
            this.classes = p == null ? Collections.emptyMap() : Collections.unmodifiableMap(p.classes);
            this.warnings = p == null ? Collections.emptyList() : p.warnings;
            this.error = error;
            this.errorFile = errorFile;
            this.errorLine = errorLine;
            if (p != null) for (Linker.Unit u : p.units) if (u.debug != null) debug.classes.put(u.debug.className, u.debug);
            if (p != null) for (Linker.Unit u : p.units) {
                if (u == p.main) continue;
                for (int i = 0; i < u.exports.size(); i++) {
                    Resolver.Export e = u.exports.get(i);
                    String f = u.library ? u.file + (i < u.exportFiles.size() ? " (" + u.exportFiles.get(i) + ")" : "")
                            : e.file != null ? e.file : u.file;
                    externals.put(e.name, f);
                }
            }
        }
    }

    /** as plic --mainframe: EBCDIC, hexadecimal floating point and IBM's structure mapping (*PROCESS can still say otherwise) */
    public static volatile boolean mainframe;

    /** Compile PL/I source text. Never throws for errors in the program; see Result.ok. */
    public static Result compile(String source, String fileName) {
        return compile(source, fileName, null);
    }

    /**
     * Compile PL/I source text into a program. External procedures it calls that it does not
     * define are looked for as NAME.pli in dir (if not null).
     */
    public static Result compile(String source, String fileName, Path dir) {
        return compile(source, fileName, dir, List.of(), null);
    }

    /**
     * Compile with dependencies (see Deps): source files and object libraries linked with the
     * program, and folders searched for its external procedures. self: the program's own file, or
     * null; depsName: the file that lists them, for messages.
     */
    public static Result compile(String source, String fileName, Path dir, List<Path> deps, Path self) {
        return compile(source, fileName, dir, deps, self, List.of());
    }

    /**
     * The same, with a Java class path: the jars and folders of the Java classes the program's
     * OPTIONS(JAVA) entries call (the JDK's own classes need none).
     */
    public static Result compile(String source, String fileName, Path dir, List<Path> deps, Path self, List<Path> classPath) {
        synchronized (JavaLink.class) { // the class path is the compiler's, for the length of one compilation
            for (Path p : classPath)
                if (!java.nio.file.Files.exists(p))
                    return new Result(null, "Java class path entry " + p + " does not exist", self != null
                            ? Deps.fileFor(self).getFileName().toString() : fileName, 0);
            JavaLink.reset(classPath);
            try {
                Result r = compileWith(source, fileName, dir, deps, self);
                if (r.program != null) r.program.classPath.addAll(JavaLink.classPath);
                return r;
            } finally {
                JavaLink.reset(List.of());
            }
        }
    }

    private static Result compileWith(String source, String fileName, Path dir, List<Path> deps, Path self) {
        try {
            Linker l = new Linker();
            if (mainframe) l.data.option("--mainframe");
            List<Linker.Unit> units = new ArrayList<>();
            Linker.Unit u = null;
            String listed = self != null ? Deps.fileFor(self).getFileName().toString() : fileName;
            // the dependency folders are also where %INCLUDE looks, so they are added first
            List<Linker.Unit> depUnits = new ArrayList<>();
            Deps.apply(l, deps, depUnits, self, listed);
            if (dir != null && !l.searchDirs.contains(dir.toAbsolutePath().normalize())) l.searchDirs.add(dir);
            u = l.compileSource(source, fileName, dir, false);
            units.add(u);
            units.addAll(depUnits);
            Linker.Program p = l.link(units, true);
            return new Result(p, null, null, 0);
        } catch (CompileError e) {
            return new Result(null, e.getMessage(), e.file == null ? fileName : e.file, e.line);
        } catch (RuntimeException e) {
            return new Result(null, "internal compiler error: " + e, fileName, 0);
        }
    }

    /** Write a runnable jar (program plus run-time library). */
    public static void writeJar(Result r, Path out) throws IOException {
        if (!r.ok) throw new IllegalArgumentException("program did not compile");
        Main.writeJar(out, r.program);
    }
}
