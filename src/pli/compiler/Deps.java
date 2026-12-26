package pli.compiler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * The dependencies of a PL/I source file: where the external procedures it calls are looked for.
 * They are listed in NAME.deps next to NAME.pli, one per line, relative to that folder:
 * <ul>
 * <li>a source file (.pli, .pl1): compiled with the program, as another compilation unit;</li>
 * <li>an object library (.jar, made with plic -c): linked with the program;</li>
 * <li>a folder: searched for NAME.pli or NAME.jar for each external procedure not found elsewhere
 * (autocall), and for %INCLUDE files.</li>
 * </ul>
 * A line "java: PATH" is not one of them: it adds a jar or folder to the Java class path, where
 * the classes that OPTIONS(JAVA) entries call are found (like plic -cp).
 * Blank lines and lines starting with # are ignored.
 */
public final class Deps {
    private Deps() {}

    public enum Kind { SOURCE, LIBRARY, FOLDER, MISSING, OTHER }

    /** NAME.deps for NAME.pli */
    public static Path fileFor(Path source) {
        String n = source.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return source.resolveSibling((dot > 0 ? n.substring(0, dot) : n) + ".deps");
    }

    /** the prefix of a Java class path line in NAME.deps */
    public static final String JAVA = "java:";

    /** the dependencies listed for source (absolute paths); empty if it has no NAME.deps */
    public static List<Path> read(Path source) throws IOException {
        return read(source, false);
    }

    /** the Java class path listed for source (its java: lines, as absolute paths) */
    public static List<Path> readClassPath(Path source) throws IOException {
        return read(source, true);
    }

    private static boolean isJava(String s) {
        return s.regionMatches(true, 0, JAVA, 0, JAVA.length());
    }

    private static List<Path> read(Path source, boolean java) throws IOException {
        Path f = fileFor(source);
        List<Path> out = new ArrayList<>();
        if (!Files.isRegularFile(f)) return out;
        Path dir = source.toAbsolutePath().getParent();
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (isJava(s) != java) continue;
            if (java) s = s.substring(JAVA.length()).strip();
            if (s.isEmpty()) continue;
            if (s.startsWith("~/") || s.equals("~")) s = System.getProperty("user.home") + s.substring(1);
            out.add(dir.resolve(s).normalize());
        }
        return out;
    }

    /** write NAME.deps for source (paths relative to its folder when inside it); none: remove it */
    public static void write(Path source, List<Path> deps) throws IOException {
        write(source, deps, List.of());
    }

    /** the same, with the Java class path (written as java: lines) */
    public static void write(Path source, List<Path> deps, List<Path> classPath) throws IOException {
        Path f = fileFor(source);
        if (deps.isEmpty() && classPath.isEmpty()) {
            Files.deleteIfExists(f);
            return;
        }
        Path dir = source.toAbsolutePath().getParent();
        StringBuilder sb = new StringBuilder("# dependencies of " + source.getFileName()
                + ": where its external procedures are looked for (source files, object libraries, folders)\n");
        for (Path p : deps) sb.append(relative(dir, p).replace('\\', '/')).append('\n');
        if (!classPath.isEmpty()) sb.append("# the Java class path: where the classes that OPTIONS(JAVA) entries call are\n");
        for (Path p : classPath) sb.append(JAVA).append(' ').append(relative(dir, p).replace('\\', '/')).append('\n');
        Files.writeString(f, sb.toString(), StandardCharsets.UTF_8);
    }

    /** p as written in a NAME.deps in dir */
    public static String relative(Path dir, Path p) {
        Path a = p.toAbsolutePath().normalize();
        if (dir == null) return a.toString();
        Path d = dir.toAbsolutePath().normalize();
        if (a.getRoot() != null && !a.getRoot().equals(d.getRoot())) return a.toString();
        String rel = d.relativize(a).toString();
        if (rel.isEmpty()) return ".";
        // more than two levels up reads better as an absolute path
        return rel.startsWith(".." + p.getFileSystem().getSeparator() + ".." + p.getFileSystem().getSeparator() + "..")
                ? a.toString() : rel;
    }

    public static Kind kind(Path p) {
        if (Files.isDirectory(p)) return Kind.FOLDER;
        if (!Files.exists(p)) return Kind.MISSING;
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        if (n.endsWith(".jar")) return Kind.LIBRARY;
        if (n.endsWith(".pli") || n.endsWith(".pl1") || n.endsWith(".inc") || n.endsWith(".cpy")) return Kind.SOURCE;
        return Kind.OTHER;
    }

    /**
     * What a dependency offers, for showing it: the external procedures a source file or library
     * defines, or the procedures a folder can supply by autocall (its NAME.pli and NAME.jar files).
     */
    public static List<String> provides(Path p) throws IOException {
        List<String> out = new ArrayList<>();
        switch (kind(p)) {
            case LIBRARY:
                for (Resolver.Export e : Linker.readLibrary(p).exports) out.add(e.name);
                break;
            case SOURCE: {
                Linker l = new Linker();
                l.includeDirs.add(p.toAbsolutePath().getParent());
                Linker.Unit u = l.compileSource(Linker.readSource(p), p.getFileName().toString(), p.toAbsolutePath().getParent(), true);
                for (Resolver.Export e : u.exports) out.add(e.name);
                if (u.mainName != null) out.add(0, "(main procedure " + u.mainName + ")");
                break;
            }
            case FOLDER: {
                TreeSet<String> names = new TreeSet<>();
                try (var s = Files.list(p)) {
                    s.forEach(f -> {
                        String n = f.getFileName().toString(), low = n.toLowerCase(Locale.ROOT);
                        if (low.endsWith(".pli") || low.endsWith(".pl1") || low.endsWith(".jar"))
                            names.add(n.substring(0, n.lastIndexOf('.')).toUpperCase(Locale.ROOT));
                    });
                }
                out.addAll(names);
                break;
            }
            default:
                break;
        }
        return out;
    }

    /** a jar made with plic -c (not a jar of Java classes) */
    public static boolean isObjectLibrary(Path p) {
        if (!Files.isRegularFile(p) || !p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) return false;
        try (java.util.jar.JarFile jf = new java.util.jar.JarFile(p.toFile())) {
            return jf.getJarEntry(Linker.EXPORTS) != null;
        } catch (IOException e) {
            return false;
        }
    }

    /** what a Java class path entry holds, for showing it: how many classes, in which packages */
    public static String javaInfo(Path p) throws IOException {
        if (!Files.exists(p)) return "This file or folder does not exist. The program will not compile until it is removed or created.";
        TreeSet<String> packages = new TreeSet<>();
        int[] n = {0};
        java.util.function.Consumer<String> add = name -> {
            if (!name.endsWith(".class") || name.endsWith("module-info.class") || name.startsWith("META-INF/")) return;
            n[0]++;
            int slash = name.lastIndexOf('/');
            packages.add(slash < 0 ? "(the unnamed package)" : name.substring(0, slash).replace('/', '.'));
        };
        if (Files.isDirectory(p)) {
            try (var s = Files.walk(p, 30)) {
                s.limit(100_000).filter(Files::isRegularFile).forEach(f -> add.accept(p.relativize(f).toString().replace('\\', '/')));
            }
        } else {
            try (java.util.jar.JarFile jf = new java.util.jar.JarFile(p.toFile())) {
                if (jf.getJarEntry(Linker.EXPORTS) != null)
                    return "This is a PL/I object library (made with plic -c), not a jar of Java classes: add it as a"
                            + " dependency instead.";
                jf.stream().forEach(e -> add.accept(e.getName()));
            } catch (java.util.zip.ZipException e) {
                return "This is not a jar file: " + e.getMessage();
            }
        }
        if (n[0] == 0) return Files.isDirectory(p) ? "The folder has no .class files yet. (Give the folder that holds the"
                + " package folders: for com.example.Util, the folder that has com/example/Util.class.)" : "The jar has no classes.";
        StringBuilder sb = new StringBuilder(n[0] + " class" + (n[0] == 1 ? "" : "es") + ", in " + (packages.size() == 1 ? "the package" : "the packages") + ":\n");
        int shown = 0;
        for (String pk : packages) {
            if (shown++ == 40) {
                sb.append("   ... and ").append(packages.size() - 40).append(" more\n");
                break;
            }
            sb.append("   ").append(pk).append('\n');
        }
        return sb.append("\nCall a public static method of one of them with\n"
                + "   DCL F ENTRY(...) RETURNS(...) OPTIONS(JAVA) EXTERNAL('package.Class.method');").toString();
    }

    /**
     * Add the dependencies to a build: folders to the search and %INCLUDE directories, libraries
     * and source files as compilation units. self: the program's own source (skipped if listed).
     */
    static void apply(Linker l, List<Path> deps, List<Linker.Unit> units, Path self, String listedIn) {
        Path me = self == null ? null : self.toAbsolutePath().normalize();
        for (Path p : deps) {
            Path a = p.toAbsolutePath().normalize();
            if (a.equals(me)) continue;
            switch (kind(a)) {
                case FOLDER:
                    if (!l.searchDirs.contains(a)) l.searchDirs.add(a);
                    if (!l.includeDirs.contains(a)) l.includeDirs.add(a);
                    break;
                case LIBRARY:
                    try {
                        units.add(Linker.readLibrary(a));
                    } catch (IOException e) {
                        throw new CompileError(listedIn, 0, "dependency " + a + ": " + e.getMessage());
                    }
                    break;
                case SOURCE: {
                    String text;
                    try {
                        text = Linker.readSource(a);
                    } catch (IOException e) {
                        throw new CompileError(listedIn, 0, "cannot read dependency " + a + ": " + e.getMessage());
                    }
                    Linker.Unit u = l.compileSource(text, a.getFileName().toString(), a.getParent(), true);
                    if (u.mainName != null)
                        throw new CompileError(u.file, 0, "dependency " + a.getFileName() + " has a procedure with OPTIONS(MAIN)"
                                + " (" + u.mainName + "); a dependency can only supply external procedures (it is listed in " + listedIn + ")");
                    units.add(u);
                    break;
                }
                case MISSING:
                    throw new CompileError(listedIn, 0, "dependency " + a + " does not exist");
                default:
                    throw new CompileError(listedIn, 0, "dependency " + a + " is not a PL/I source file (.pli), an object library"
                            + " (.jar) or a folder");
            }
        }
    }
}
