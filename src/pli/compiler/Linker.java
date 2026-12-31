package pli.compiler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Builds a program from compilation units: compiles the sources, finds the external procedures
 * they call (in the other sources, in object libraries, or by autocall: NAME.pli in a search
 * directory), and checks that every call matches the procedure's parameters.
 */
final class Linker {
    /** one compiled source file (or the content of an object library) */
    static final class Unit {
        String file;
        String className;
        final Map<String, byte[]> classes = new LinkedHashMap<>();
        final List<Resolver.Import> imports = new ArrayList<>();
        final List<Resolver.Export> exports = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final List<String[]> externVars = new ArrayList<>();
        String mainName;
        /** from an object library */
        boolean library;
        /** class names of the library's compilation units */
        final List<String> unitClasses = new ArrayList<>();
        /** what a debugger needs (null for a library) */
        DebugInfo.ClassInfo debug;
        /** for a library: the source file of each export */
        final List<String> exportFiles = new ArrayList<>();
    }

    static final class Program {
        final List<Unit> units = new ArrayList<>();
        final Map<String, byte[]> classes = new LinkedHashMap<>();
        Unit main;
        final List<String> warnings = new ArrayList<>();
        /** where the Java classes its OPTIONS(JAVA) entries call are (for a jar's Class-Path) */
        final List<Path> classPath = new ArrayList<>();
    }

    final List<Path> searchDirs = new ArrayList<>();
    /** directories %INCLUDE searches after the including file's own */
    final List<Path> includeDirs = new ArrayList<>();
    /** -D NAME=VALUE: preprocessor variables set before the source is read */
    final Map<String, String> defines = new LinkedHashMap<>();

    /** --charset=48: the sources are in the 48-character set (see Charset48) */
    boolean charset48;
    /** --json=...: the JSON compiler option, as in JSON(...) on a *PROCESS line */
    String jsonOption;
    /** --map=ibm, --ebcdic, --hexadec, --mainframe: how data is laid out */
    DataOpts data = new DataOpts();

    // ------------------------------------------------------------------ compiling

    static String readSource(Path p) throws IOException {
        byte[] b = Files.readAllBytes(p);
        try {
            return endAtSub(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(b)).toString());
        } catch (CharacterCodingException e) {
            return endAtSub(new String(b, StandardCharsets.ISO_8859_1));
        }
    }

    /**
     * Why a file could not be read, in words: Java's NoSuchFileException and its kin give only the path as
     * their message, which "cannot read X: " + message would repeat.
     */
    static String why(java.io.IOException e) {
        if (e instanceof java.nio.file.NoSuchFileException) return "no such file";
        if (e instanceof java.nio.file.AccessDeniedException) return "permission denied";
        if (e instanceof java.nio.file.FileSystemException) {
            String r = ((java.nio.file.FileSystemException) e).getReason();
            return r == null ? "cannot be opened" : r.isEmpty() ? r : Character.toLowerCase(r.charAt(0)) + r.substring(1);
        }
        if (e instanceof java.nio.charset.CharacterCodingException) return "not a text file";
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    /**
     * The text before its first Ctrl-Z ('1A'x): CP/M and DOS end a text file there, and fill the rest of its last
     * record with more of them.
     */
    static String endAtSub(String text) {
        int z = text.indexOf('\u001A');
        return z < 0 ? text : text.substring(0, z);
    }

    /** Compile one source file. separate: part of a program of several units (MAIN optional). */
    static Unit compile(String text, String fileName, boolean separate) {
        return new Linker().compileSource(text, fileName, null, separate);
    }

    /** Compile one source file; dir: its directory (where %INCLUDE looks first), or null */
    Unit compileSource(String text, String fileName, Path dir, boolean separate) {
        text = endAtSub(text);
        if (!(charset48 || Charset48.requested(text))) return compileSource(text, fileName, dir, separate, false);
        try {
            return compileSource(Charset48.convert(text), fileName, dir, separate, true);
        } catch (CompileError e) {
            throw Charset48.explain(e);
        }
    }

    private Unit compileSource(String text, String fileName, Path dir, boolean separate, boolean cs48) {
        text = SqlTranslator.includes(text);
        Preprocessor.LineMap map = null;
        List<String> ppWarnings = new ArrayList<>();
        if (Preprocessor.needed(text, defines)) {
            Preprocessor pp = new Preprocessor(includeDirs);
            pp.charset48 = cs48;
            Preprocessor.Result pr = pp.run(text, fileName, dir, defines);
            text = pr.text;
            map = pr.map;
            ppWarnings.addAll(pr.warnings);
        }
        try {
            Unit u = compileText(text, fileName, separate, map, jsonOption, data);
            u.warnings.addAll(0, ppWarnings);
            return u;
        } catch (CompileError e) {
            if (map != null && (e.file == null || e.file.equals(fileName))) {
                e.file = map.file(e.line, fileName);
                e.line = map.line(e.line);
            }
            throw e;
        }
    }

    private static final java.util.regex.Pattern WARNING_LINE = java.util.regex.Pattern.compile("line (\\d+): (.*)", java.util.regex.Pattern.DOTALL);

    private static Unit compileText(String text, String fileName, boolean separate, Preprocessor.LineMap map, String jsonOption,
            DataOpts data) {
        try {
            DataOpts d = data.copy();
            d.fromProcess(text);
            Lexer.CODE_PAGE.set(d.codePage == 0 ? pli.runtime.CharMap.ASCII : pli.runtime.CharMap.codePage(d.codePage));
            List<Lexer.Token> toks = new Lexer(text).run();
            Ast.Program prog = new Parser(toks).parseProgram();
            String condTable = CondPrefixes.assign(prog);
            Resolver r = new Resolver();
            r.separate = separate;
            if (jsonOption != null) r.json.apply(jsonOption);
            JsonArgs.fromProcess(text, r.json);
            JsonArgs.fromProcess(text, r.xml, "XML");
            r.ibmMap = d.ibmMap;
            Resolver.MAP_IBM.set(d.ibmMap);
            r.dataRuntime = d.runtime();
            r.sourceName = fileName;
            r.lineMap = map;
            r.run(prog);
            Unit u = new Unit();
            u.file = fileName;
            Symbols.Proc first = r.mainProc != null ? r.mainProc : r.procs.get(0);
            u.className = Resolver.sanitize(first.name);
            u.mainName = r.mainProc != null ? r.mainProc.name : null;
            CodeGen g = new CodeGen(r, u.className, fileName);
            if (map != null) g.lineMap = map.encode();
            g.condTable = condTable;
            try {
                u.classes.put(u.className, g.generate());
                u.classes.putAll(g.stubs());
                u.debug = g.debugInfo(fileName);
            } catch (IllegalStateException e) {
                throw new CompileError(0, "internal compiler error: " + e.getMessage());
            }
            for (Resolver.Import im : r.imports) {
                if (map != null) {
                    im.file = map.file(im.line, fileName);
                    im.line = map.line(im.line);
                }
                u.imports.add(im);
            }
            for (Resolver.Export e : r.exports) {
                if (map != null) {
                    e.file = map.file(e.line, fileName);
                    e.line = map.line(e.line);
                }
                u.exports.add(e);
            }
            for (String[] v : r.externVars) {
                int ln = Integer.parseInt(v[2]);
                u.externVars.add(new String[] {v[0], v[1], String.valueOf(map == null ? ln : map.line(ln)),
                        map == null ? fileName : map.file(ln, fileName)});
            }
            // "FILE:LINE: warning: ...", the form errors have, which editors can follow
            for (String w : r.warnings) {
                java.util.regex.Matcher m = WARNING_LINE.matcher(w);
                if (m.matches()) {
                    int ln = Integer.parseInt(m.group(1));
                    u.warnings.add((map == null ? fileName + ":" + ln : map.file(ln, fileName) + ":" + map.line(ln))
                            + ": warning: " + m.group(2));
                } else {
                    u.warnings.add(fileName + ": warning: " + w);
                }
            }
            u.unitClasses.add(u.className);
            return u;
        } catch (CompileError e) {
            if (e.file == null) e.file = fileName;
            throw e;
        }
    }

    // ---------------------------------------------------------- object libraries

    static final String EXPORTS = "META-INF/pli-exports.txt";
    static final String IMPORTS = "META-INF/pli-imports.txt";
    static final String UNITS = "META-INF/pli-units.txt";

    /** The tab-separated lines describing the external procedures a unit defines. */
    static String exportsText(List<Unit> units) {
        StringBuilder sb = new StringBuilder();
        for (Unit u : units) for (Resolver.Export e : u.exports)
            sb.append(String.join("\t", e.name, e.cls, e.desc, e.sig, e.pretty, e.file != null ? e.file : u.file, String.valueOf(e.line))).append('\n');
        return sb.toString();
    }

    static String importsText(List<Unit> units) {
        StringBuilder sb = new StringBuilder();
        for (Unit u : units) for (Resolver.Import i : u.imports)
            sb.append(String.join("\t", i.name, i.cls, i.desc, i.sig, i.pretty, i.file != null ? i.file : u.file, String.valueOf(i.line))).append('\n');
        return sb.toString();
    }

    static Unit readLibrary(Path jar) throws IOException {
        Unit u = new Unit();
        u.library = true;
        u.file = jar.getFileName().toString();
        try (JarFile jf = new JarFile(jar.toFile())) {
            JarEntry ex = jf.getJarEntry(EXPORTS);
            if (ex == null) throw new IOException(jar + " is not a PL/I object library (make one with plic -c);"
                    + " a jar of Java classes goes on the Java class path (-cp, or a java: line in NAME.deps)");
            for (String line : text(jf, ex).split("\n")) {
                if (line.isEmpty()) continue;
                String[] f = line.split("\t", -1);
                Resolver.Export e = new Resolver.Export();
                e.name = f[0];
                e.cls = f[1];
                e.desc = f[2];
                e.sig = f[3];
                e.pretty = f[4];
                e.line = Integer.parseInt(f[6]);
                u.exports.add(e);
                u.exportFiles.add(f[5]);
            }
            JarEntry im = jf.getJarEntry(IMPORTS);
            if (im != null) for (String line : text(jf, im).split("\n")) {
                if (line.isEmpty()) continue;
                String[] f = line.split("\t", -1);
                Resolver.Import i = new Resolver.Import();
                i.name = f[0];
                i.cls = f[1];
                i.desc = f[2];
                i.sig = f[3];
                i.pretty = f[4] + "\t" + f[5];
                i.line = Integer.parseInt(f[6]);
                u.imports.add(i);
            }
            JarEntry un = jf.getJarEntry(UNITS);
            if (un != null) for (String line : text(jf, un).split("\n")) if (!line.isEmpty()) u.unitClasses.add(line);
            for (java.util.Enumeration<JarEntry> en = jf.entries(); en.hasMoreElements(); ) {
                JarEntry e = en.nextElement();
                String n = e.getName();
                if (n.endsWith(".class") && !n.contains("/")) {
                    try (InputStream in = jf.getInputStream(e)) {
                        u.classes.put(n.substring(0, n.length() - 6), in.readAllBytes());
                    }
                }
            }
        }
        return u;
    }

    private static String text(JarFile jf, JarEntry e) throws IOException {
        try (InputStream in = jf.getInputStream(e)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String fileOf(Unit u, Resolver.Export e) {
        if (!u.library) return e.file != null ? e.file : u.file;
        int k = u.exports.indexOf(e);
        return u.exportFiles.get(k) + " (in " + u.file + ")";
    }

    // -------------------------------------------------------------------- linking

    /**
     * Link units into a program: resolve every external procedure (searching the search
     * directories for NAME.pli when no unit defines it), and check the calls.
     * requireMain: a runnable program (false for an object library).
     */
    Program link(List<Unit> given, boolean requireMain) {
        Program prog = new Program();
        prog.units.addAll(given);
        Map<String, Unit> byClass = new LinkedHashMap<>();
        Map<String, Resolver.Export> exports = new LinkedHashMap<>();
        for (Unit u : prog.units) addUnit(u, byClass, exports);
        // autocall: compile NAME.pli for every external procedure no unit defines
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Unit u : new ArrayList<>(prog.units)) {
                for (Resolver.Import im : u.imports) {
                    if (exports.containsKey(im.cls) || !requireMain) continue;
                    Unit found = autocall(im.cls, im.name);
                    if (found == null) continue;
                    prog.units.add(found);
                    addUnit(found, byClass, exports);
                    changed = true;
                }
            }
        }
        for (Unit u : prog.units) {
            for (Resolver.Import im : u.imports) {
                Resolver.Export e = exports.get(im.cls);
                String where = u.library ? im.pretty.substring(im.pretty.indexOf('\t') + 1) + " (in " + u.file + ")" : u.file;
                String imFile = im.file != null ? im.file : u.file;
                String what = u.library ? im.pretty.substring(0, im.pretty.indexOf('\t')) : im.pretty;
                if (e == null) {
                    if (!requireMain) continue; // resolved when the library is linked into a program
                    if (im.implicit)
                        throw new CompileError(imFile, im.line, im.name + " is not declared, and it is not an external procedure"
                                + " of any compilation unit either" + searched(im.cls));
                    throw new CompileError(u.library ? null : imFile, u.library ? 0 : im.line, "external procedure " + im.name
                            + (u.library ? " (called in " + where + ")" : "") + " is not defined: no compilation unit defines it"
                            + searched(im.cls));
                }
                if (!Resolver.sigMatches(im.sig, e.sig)) {
                    Unit def = byClass.get(e.cls);
                    if (!u.library && !im.checked)
                        throw new CompileError(imFile, im.line, im.name + " is called " + what + ", but its PROCEDURE statement in "
                                + fileOf(def, e) + " line " + e.line + " has parameters " + e.pretty + "; declare it with DCL "
                                + im.name + " ENTRY" + e.pretty + " to have the arguments converted");
                    throw new CompileError(u.library ? null : imFile, u.library ? 0 : im.line, im.name + " is called"
                            + (u.library ? " in " + where : "") + " as " + what + ", but its PROCEDURE statement in "
                            + fileOf(def, e) + " line " + e.line + " has parameters " + e.pretty);
                }
            }
        }
        Map<String, String[]> ext = new LinkedHashMap<>();
        Map<String, Unit> extUnit = new LinkedHashMap<>();
        for (Unit u : prog.units) {
            for (String[] v : u.externVars) {
                String[] prev = ext.get(v[0]);
                if (prev == null) {
                    ext.put(v[0], v);
                    extUnit.put(v[0], u);
                } else if (!prev[1].equals(v[1])) {
                    throw new CompileError(v.length > 3 ? v[3] : u.file, Integer.parseInt(v[2]), "EXTERNAL " + v[0] + " is declared as "
                            + v[1] + " here, but as " + prev[1] + " in " + (prev.length > 3 ? prev[3] : extUnit.get(v[0]).file)
                            + " line " + prev[2]);
                }
            }
        }
        Unit main = null;
        for (Unit u : prog.units) {
            if (u.mainName == null) continue;
            if (main != null)
                throw new CompileError(u.file, 0, "both " + main.file + " and " + u.file + " have a procedure with OPTIONS(MAIN)");
            main = u;
        }
        if (requireMain && main == null) {
            throw new CompileError(prog.units.get(0).file, 0, "no procedure has OPTIONS(MAIN)"
                    + (prog.units.size() > 1 ? " in any of the compilation units" : ""));
        }
        prog.main = main;
        for (Unit u : prog.units) {
            prog.classes.putAll(u.classes);
            if (!u.library) prog.warnings.addAll(u.warnings);
        }
        if (prog.units.size() > 1 && requireMain) {
            List<String> names = new ArrayList<>();
            for (Unit u : prog.units) names.addAll(u.unitClasses);
            prog.classes.put("PLI$Units", unitsClass(String.join(",", names)));
        }
        return prog;
    }

    private void addUnit(Unit u, Map<String, Unit> byClass, Map<String, Resolver.Export> exports) {
        for (String c : u.classes.keySet()) {
            Unit other = byClass.get(c);
            if (other != null && other != u) {
                Resolver.Export e1 = exports.get(c);
                String what = e1 != null ? "external procedure " + e1.name : "the name " + c;
                throw new CompileError(u.file, 0, what + " is defined both in " + other.file + " and in " + u.file);
            }
            byClass.put(c, u);
        }
        for (Resolver.Export e : u.exports) exports.put(e.cls, e);
    }

    private String searched(String cls) {
        if (searchDirs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(" (there is no ");
        sb.append(cls.toLowerCase(Locale.ROOT)).append(".pli in ");
        for (int i = 0; i < searchDirs.size(); i++) {
            if (i > 0) sb.append(i == searchDirs.size() - 1 ? " or " : ", ");
            String d = display(searchDirs.get(i));
            sb.append(d.equals(".") ? "the current directory" : d);
        }
        return sb.append(")").toString();
    }

    /** a directory as the user would write it: relative to the current directory when inside it */
    static String display(Path d) {
        Path cwd = Paths.get("").toAbsolutePath();
        Path a = d.toAbsolutePath().normalize();
        if (a.equals(cwd)) return ".";
        if (a.startsWith(cwd)) return cwd.relativize(a).toString();
        return a.toString();
    }

    /** NAME.pli (or name.pli, .pl1) or an object library NAME.jar in a search directory */
    private Unit autocall(String cls, String name) {
        for (Path d : searchDirs) {
            for (String base : new String[] {cls.toLowerCase(Locale.ROOT), cls, name.toLowerCase(Locale.ROOT), name}) {
                for (String ext : new String[] {".pli", ".pl1", ".PLI"}) {
                    Path p = d.resolve(base + ext);
                    if (!Files.isRegularFile(p)) continue;
                    String text;
                    try {
                        text = readSource(p);
                    } catch (IOException e) {
                        throw new CompileError(p.toString(), 0, "cannot read " + p + ": " + why(e));
                    }
                    Unit u = compileSource(text, p.getFileName().toString(), d, true);
                    boolean defines = false;
                    for (Resolver.Export e : u.exports) if (e.cls.equals(cls)) defines = true;
                    if (!defines) throw new CompileError(u.file, 0, u.file + " was compiled to find external procedure " + name
                            + ", but it does not define it");
                    if (u.mainName != null) throw new CompileError(u.file, 0, u.file + " was compiled to find external procedure "
                            + name + ", but it has a procedure with OPTIONS(MAIN)");
                    return u;
                }
                Path jar = d.resolve(base + ".jar");
                if (Files.isRegularFile(jar)) {
                    try {
                        Unit u = readLibrary(jar);
                        for (Resolver.Export e : u.exports) if (e.cls.equals(cls)) return u;
                    } catch (IOException e) {
                        // not an object library: ignore it
                    }
                }
            }
        }
        return null;
    }

    /** class PLI$Units { static String units() } listing the compilation units, for pli.runtime.RT.start */
    static byte[] unitsClass(String names) {
        ClassFile cf = new ClassFile("PLI$Units", "(linker)");
        Code c = new Code(cf, 0);
        c.sconst(names);
        c.op(Code.ARETURN, -1);
        cf.addMethod("units", "()Ljava/lang/String;", c);
        return cf.toBytes();
    }

    // ------------------------------------------------------------ run-time library

    /** the classes of package pli.runtime, from the compiler's own jar or class directory */
    /**
     * the packages a program's jar carries: the run-time library and the database library (PLIDB)
     */
    static final String[] RUNTIME_PACKAGES = {"pli/runtime/", "pli/db/", "pli/http/"};

    private static boolean runtimeEntry(String name) {
        if (!name.endsWith(".class")) return false;
        for (String pkg : RUNTIME_PACKAGES)
            if (name.startsWith(pkg) && name.indexOf('/', pkg.length()) < 0) return true;
        return false;
    }

    static Map<String, byte[]> runtimeClasses() throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        Path loc;
        try {
            loc = Paths.get(Linker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | SecurityException | NullPointerException e) {
            throw new IOException("cannot locate the PL/I run-time library: " + e);
        }
        if (Files.isDirectory(loc)) {
            for (String pkg : RUNTIME_PACKAGES) {
                Path dir = loc.resolve(pkg);
                if (!Files.isDirectory(dir)) continue;
                try (Stream<Path> s = Files.list(dir)) {
                    for (Path p : (Iterable<Path>) s.sorted()::iterator) {
                        String n = p.getFileName().toString();
                        if (n.endsWith(".class")) m.put(pkg + n, Files.readAllBytes(p));
                    }
                }
            }
        } else {
            try (JarFile jf = new JarFile(loc.toFile())) {
                for (java.util.Enumeration<JarEntry> en = jf.entries(); en.hasMoreElements(); ) {
                    JarEntry e = en.nextElement();
                    if (runtimeEntry(e.getName())) {
                        try (InputStream in = jf.getInputStream(e)) {
                            ByteArrayOutputStream b = new ByteArrayOutputStream();
                            in.transferTo(b);
                            m.put(e.getName(), b.toByteArray());
                        }
                    }
                }
            }
        }
        if (!m.containsKey("pli/runtime/RT.class")) throw new IOException("the PL/I run-time library was not found in " + loc);
        return m;
    }
}
