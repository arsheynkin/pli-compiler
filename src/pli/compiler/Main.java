package pli.compiler;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/** Command-line entry point: plic [options] source.pli [more sources and object libraries] */
public final class Main {
    static final String VERSION = "0.8.1";

    private static final String USAGE = String.join("\n",
            "usage: plic [options] main.pli [more.pli ... lib.jar ...]   compile to main.jar",
            "       plic -r [options] main.pli [...] [program arguments]   compile and run",
            "       plic -c [options] lib.pli [...]                        make a library");

    /** plic --help: on standard output, so that it can be paged or searched */
    private static void usage() {
        System.out.println(String.join("\n",
                "plic " + VERSION + ": a PL/I compiler for the Java virtual machine",
                "",
                USAGE,
                "",
                "Output:",
                "  -o FILE         write the program or library to FILE (the default is the",
                "                  first source's name with .jar)",
                "  -r, --run       compile and run, without writing a jar; the arguments after",
                "                  the sources (or after --) go to the program",
                "  -c              write an object library: a jar of external procedures, with",
                "                  no MAIN procedure, to link into programs later",
                "  -d DIR          also write the generated .class files into DIR",
                "  -w              suppress warnings",
                "",
                "Finding code:",
                "  -L DIR          also look in DIR for external procedures (NAME.pli or",
                "                  NAME.jar); the sources' own directories are always searched",
                "  -I DIR          also look in DIR for %INCLUDE files, after the including",
                "                  file's own directory",
                "  -cp PATH        the jars and directories holding the Java classes that",
                "                  OPTIONS(JAVA) entries call, separated by " + java.io.File.pathSeparator
                        + " (also --class-path)",
                "  --no-deps       ignore NAME.deps files (the dependencies the IDE records)",
                "",
                "Language:",
                "  -D NAME=VALUE   set a preprocessor variable: FIXED if VALUE is a whole",
                "                  number, else CHARACTER; -D NAME sets it to 1",
                "  --charset=48    the sources are in the 48-character set (GT, CAT, ...), as",
                "                  *PROCESS CHARSET(48) does for one file; --charset=60 undoes it",
                "  --json=OPTIONS  the JSON built-ins, as JSON(...) on *PROCESS: ASIS, LOWER or",
                "                  UPPER for names, and SKIP to pass over names not in the",
                "                  structure (such as --json=lower,skip)",
                "",
                "Mainframe data, as z/OS holds it:",
                "  --mainframe     all three of the following",
                "  --map=ibm       map structures by IBM's rules (ALIGNED items on their",
                "                  boundaries), as *PROCESS MAP(IBM)",
                "  --ebcdic[=CP]   characters in EBCDIC: code page 37, or 1140, 1047, 500 or",
                "                  1148, as *PROCESS DEFAULT(EBCDIC) CODEPAGE(CP)",
                "  --hexadec       FLOAT in IBM's hexadecimal floating point, as *PROCESS",
                "                  DEFAULT(HEXADEC)",
                "  --map=plic, --ascii and --ieee turn these off again.",
                "",
                "  --version       show the version",
                "  -h, --help      show this help",
                "",
                "Several sources and object libraries are linked into one program. An external",
                "procedure that none of them defines is looked for as NAME.pli or NAME.jar in",
                "the search directories. NAME.deps, next to NAME.pli, lists more places to look:",
                "source files, object libraries and directories, one per line, and java: lines",
                "for the Java class path.",
                "",
                "Run a compiled program with:  java -jar main.jar",
                "Documentation: https://github.com/arsheynkin/pli-compiler/tree/main/docs"));
    }

    static boolean isOption(String a) {
        switch (a) {
            case "--": case "-o": case "-d": case "-L": case "-I": case "-D": case "-r": case "--run": case "-c": case "-w":
            case "--no-deps": case "-cp": case "--class-path": case "--charset=48": case "--charset=60":
                return true;
            default:
                if (a.startsWith("--json=")) return true;
                if (a.startsWith("--map=") || a.startsWith("--ebcdic") || a.equals("--mainframe") || a.equals("--hexadec")
                        || a.equals("--ascii") || a.equals("--ieee")) return true;
                return (a.startsWith("-L") || a.startsWith("-I") || a.startsWith("-D")) && a.length() > 2;
        }
    }

    private static void define(java.util.Map<String, String> defines, String d) {
        int k = d.indexOf('=');
        String name = k < 0 ? d : d.substring(0, k);
        if (!name.matches("[A-Za-z_#@$][A-Za-z0-9_#@$]*")) die("-D " + d + ": " + name + " is not a valid name");
        defines.put(name, k < 0 ? "1" : d.substring(k + 1));
    }

    static boolean isInput(String a) {
        String l = a.toLowerCase(Locale.ROOT);
        return l.endsWith(".pli") || l.endsWith(".pl1") || l.endsWith(".jar");
    }

    public static void main(String[] args) {
        pli.runtime.LfStream.install(false); // messages end lines with '\n' on Windows too
        String out = null, classDir = null;
        boolean run = false, quiet = false, objOnly = false;
        List<String> inputs = new ArrayList<>();
        List<String> searchDirs = new ArrayList<>();
        List<String> includeDirs = new ArrayList<>();
        java.util.Map<String, String> defines = new java.util.LinkedHashMap<>();
        List<String> progArgs = new ArrayList<>();
        boolean dashdash = false, noDeps = false, charset48 = false;
        String jsonOption = null;
        DataOpts data = new DataOpts();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (dashdash) {
                progArgs.add(a);
                continue;
            }
            if (!inputs.isEmpty() && !a.startsWith("-")) {
                if (isInput(a) && Files.isRegularFile(Paths.get(a)) && progArgs.isEmpty()) inputs.add(a);
                else progArgs.add(a);
                continue;
            }
            if (!inputs.isEmpty() && run && !isOption(a)) {
                progArgs.add(a); // an option-like program argument
                continue;
            }
            switch (a) {
                case "--":
                    dashdash = true;
                    break;
                case "-o":
                    if (++i >= args.length) die("-o needs a file name");
                    out = args[i];
                    break;
                case "-d":
                    if (++i >= args.length) die("-d needs a directory");
                    classDir = args[i];
                    break;
                case "-cp":
                case "--class-path":
                    if (++i >= args.length) die(a + " needs a class path (jars and directories)");
                    for (String e : args[i].split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
                        if (e.isEmpty()) continue;
                        if (!Files.exists(Paths.get(e))) die("class path entry " + e + " does not exist");
                        JavaLink.classPath.add(Paths.get(e).toAbsolutePath().normalize());
                    }
                    break;
                case "-L":
                    if (++i >= args.length) die("-L needs a directory");
                    searchDirs.add(args[i]);
                    break;
                case "-I":
                    if (++i >= args.length) die("-I needs a directory");
                    includeDirs.add(args[i]);
                    break;
                case "-D":
                    if (++i >= args.length) die("-D needs NAME=VALUE");
                    define(defines, args[i]);
                    break;
                case "-r":
                case "--run":
                    run = true;
                    break;
                case "-c":
                    objOnly = true;
                    break;
                case "-w":
                    quiet = true;
                    break;
                case "--no-deps":
                    noDeps = true;
                    break;
                case "--charset=48":
                    charset48 = true;
                    break;
                case "--charset=60":
                    charset48 = false;
                    break;
                case "-h":
                case "--help":
                    usage();
                    return;
                case "--version":
                    System.out.println("plic " + VERSION);
                    return;
                default:
                    if (a.startsWith("-L") && a.length() > 2) {
                        searchDirs.add(a.substring(2));
                        break;
                    }
                    if (a.startsWith("-I") && a.length() > 2) {
                        includeDirs.add(a.substring(2));
                        break;
                    }
                    if (a.startsWith("-D") && a.length() > 2) {
                        define(defines, a.substring(2));
                        break;
                    }
                    try {
                        if (data.option(a)) break;
                    } catch (CompileError e) {
                        die(e.getMessage());
                    }
                    if (a.startsWith("--json=")) {
                        if (!new JsonArgs.Options().apply(a.substring(7)))
                            die("--json takes CASE(UPPER), CASE(LOWER) or CASE(ASIS), and SKIP (such as --json=asis,skip)");
                        jsonOption = jsonOption == null ? a.substring(7) : jsonOption + "," + a.substring(7);
                        break;
                    }
                    if (a.startsWith("-") && a.length() > 1) die("unknown option " + a + " (try --help)");
                    inputs.add(a);
            }
        }
        if (inputs.isEmpty()) {
            System.err.println(USAGE);
            System.err.println("plic --help lists the options.");
            System.exit(2);
        }
        if (!run && !progArgs.isEmpty())
            die("unexpected argument " + progArgs.get(0) + " (options go before the source files;"
                    + " program arguments are only used with -r)");
        if (run && objOnly) die("-r and -c cannot be used together");

        Linker linker = new Linker();
        for (String d : includeDirs) linker.includeDirs.add(Paths.get(d));
        linker.defines.putAll(defines);
        linker.charset48 = charset48;
        linker.jsonOption = jsonOption;
        linker.data = data;
        List<Linker.Unit> units = new ArrayList<>();
        List<Path> sources = new ArrayList<>();
        for (String in : inputs) if (!in.toLowerCase(Locale.ROOT).endsWith(".jar")) sources.add(Paths.get(in));
        boolean separate = inputs.size() > 1 || objOnly;
        Linker.Program prog;
        try {
            // NAME.deps: the dependencies of each source (folders, libraries, other sources)
            List<Linker.Unit> depUnits = new ArrayList<>();
            if (!noDeps) {
                java.util.Set<Path> seen = new java.util.HashSet<>();
                for (String in : inputs) seen.add(Paths.get(in).toAbsolutePath().normalize());
                for (Path src : sources) {
                    List<Path> deps;
                    try {
                        deps = Deps.read(src);
                        for (Path j : Deps.readClassPath(src)) {
                            if (!Files.exists(j)) die(Deps.fileFor(src) + ": Java class path entry " + j + " does not exist");
                            if (!JavaLink.classPath.contains(j)) JavaLink.classPath.add(j);
                        }
                    } catch (IOException e) {
                        die("cannot read " + Deps.fileFor(src) + ": " + Linker.why(e));
                        return;
                    }
                    List<Path> fresh = new ArrayList<>();
                    for (Path d : deps) {
                        // a library (-c) takes only the folders: its procedures' dependencies are linked with the program
                        if (objOnly && !Files.isDirectory(d)) continue;
                        if (seen.add(d.toAbsolutePath().normalize()) || Files.isDirectory(d)) fresh.add(d);
                    }
                    Deps.apply(linker, fresh, depUnits, src, Deps.fileFor(src).getFileName().toString());
                }
                if (!depUnits.isEmpty()) separate = true;
            }
            for (String in : inputs) {
                Path p = Paths.get(in);
                if (Files.isDirectory(p)) die(in + " is a directory, not a source file or object library");
                if (in.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    try {
                        units.add(Linker.readLibrary(p));
                    } catch (IOException e) {
                        die("cannot read " + in + ": " + Linker.why(e));
                    }
                    continue;
                }
                String text;
                try {
                    text = Linker.readSource(p);
                } catch (IOException e) {
                    die("cannot read " + in + ": " + Linker.why(e));
                    return;
                }
                units.add(linker.compileSource(text, p.getFileName().toString(), p.toAbsolutePath().getParent(), separate));
            }
            units.addAll(depUnits);
            for (String d : searchDirs) linker.searchDirs.add(Paths.get(d));
            for (Path s : sources) {
                Path parent = s.toAbsolutePath().getParent();
                if (!linker.searchDirs.contains(parent)) linker.searchDirs.add(parent);
            }
            prog = linker.link(units, !objOnly);
            prog.classPath.addAll(JavaLink.classPath);
        } catch (CompileError e) {
            System.err.println((e.file != null ? e.file : inputs.get(0)) + (e.line > 0 ? ":" + e.line : "") + ": error: "
                    + e.getMessage());
            System.exit(1);
            return;
        }
        if (!quiet) for (String w : prog.warnings) System.err.println(w);

        try {
            if (classDir != null) {
                Path d = Paths.get(classDir);
                Files.createDirectories(d);
                for (Map.Entry<String, byte[]> e : prog.classes.entrySet()) Files.write(d.resolve(e.getKey() + ".class"), e.getValue());
            }
            if (run) {
                runInMemory(prog, progArgs);
                return;
            }
            if (out == null) {
                Path first = Paths.get(inputs.get(0));
                String fileName = first.getFileName().toString();
                String base = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;
                Path parent = first.toAbsolutePath().getParent();
                if (objOnly && fileName.toLowerCase(Locale.ROOT).endsWith(".jar")) die("-c needs source files");
                out = parent.resolve(base + ".jar").toString();
            }
            if (objOnly) writeLibrary(Paths.get(out), prog);
            else writeJar(Paths.get(out), prog);
        } catch (IOException e) {
            String f = e instanceof java.nio.file.FileSystemException && ((java.nio.file.FileSystemException) e).getFile() != null
                    ? ((java.nio.file.FileSystemException) e).getFile() : out;
            die("cannot write " + f + ": " + Linker.why(e));
        }
    }

    /** a runnable jar: the program's classes plus the run-time library */
    static void writeJar(Path out, Linker.Program prog) throws IOException {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().put(Attributes.Name.MAIN_CLASS, prog.main.className);
        if (!prog.classPath.isEmpty()) {
            // the Java classes the program calls: found where -cp named them (directories end in /)
            StringBuilder cp = new StringBuilder();
            for (Path e : prog.classPath) {
                String u = e.toUri().toString();
                if (Files.isDirectory(e) && !u.endsWith("/")) u += "/";
                cp.append(cp.length() > 0 ? " " : "").append(u);
            }
            mf.getMainAttributes().put(Attributes.Name.CLASS_PATH, cp.toString());
        }
        mf.getMainAttributes().put(new Attributes.Name("Created-By"), "plic " + VERSION);
        Map<String, byte[]> rt = Linker.runtimeClasses();
        try (OutputStream os = Files.newOutputStream(out); JarOutputStream jar = new JarOutputStream(os, mf)) {
            for (Map.Entry<String, byte[]> e : prog.classes.entrySet()) put(jar, e.getKey() + ".class", e.getValue());
            for (Map.Entry<String, byte[]> e : rt.entrySet()) put(jar, e.getKey(), e.getValue());
        }
    }

    /** an object library: the classes of external procedures, with the information to link them */
    static void writeLibrary(Path out, Linker.Program prog) throws IOException {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().put(new Attributes.Name("Created-By"), "plic " + VERSION);
        List<String> unitClasses = new ArrayList<>();
        for (Linker.Unit u : prog.units) unitClasses.addAll(u.unitClasses);
        try (OutputStream os = Files.newOutputStream(out); JarOutputStream jar = new JarOutputStream(os, mf)) {
            for (Map.Entry<String, byte[]> e : prog.classes.entrySet()) put(jar, e.getKey() + ".class", e.getValue());
            put(jar, Linker.EXPORTS, Linker.exportsText(prog.units).getBytes(StandardCharsets.UTF_8));
            put(jar, Linker.IMPORTS, Linker.importsText(prog.units).getBytes(StandardCharsets.UTF_8));
            put(jar, Linker.UNITS, (String.join("\n", unitClasses) + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void put(JarOutputStream jar, String name, byte[] b) throws IOException {
        jar.putNextEntry(new JarEntry(name));
        jar.write(b);
        jar.closeEntry();
    }

    private static void runInMemory(Linker.Program prog, List<String> progArgs) {
        ClassLoader loader = new ClassLoader(JavaLink.loader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] b = prog.classes.get(name);
                if (b != null) return defineClass(name, b, 0, b.length);
                throw new ClassNotFoundException(name);
            }
        };
        // library code (such as the pli.db bridges) finds classes on the -cp path through the context loader
        Thread.currentThread().setContextClassLoader(loader);
        try {
            Class<?> k = loader.loadClass(prog.main.className);
            k.getMethod("main", String[].class).invoke(null, (Object) progArgs.toArray(new String[0]));
        } catch (VerifyError | ClassFormatError e) {
            die("internal compiler error: generated code was rejected by the JVM: " + e);
        } catch (InvocationTargetException e) {
            Throwable t = e.getCause();
            if (t instanceof VerifyError) die("internal compiler error: generated code was rejected by the JVM: " + t);
            throw new RuntimeException(t);
        } catch (ReflectiveOperationException e) {
            die("cannot run program: " + e);
        }
    }

    private static void die(String msg) {
        System.err.println("plic: " + msg);
        System.exit(2);
    }
}
