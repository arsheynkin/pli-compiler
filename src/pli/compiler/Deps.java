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

    /** the dependencies listed for source (absolute paths); empty if it has no NAME.deps */
    public static List<Path> read(Path source) throws IOException {
        Path f = fileFor(source);
        List<Path> out = new ArrayList<>();
        if (!Files.isRegularFile(f)) return out;
        Path dir = source.toAbsolutePath().getParent();
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (s.startsWith("~/") || s.equals("~")) s = System.getProperty("user.home") + s.substring(1);
            out.add(dir.resolve(s).normalize());
        }
        return out;
    }

    /** write NAME.deps for source (paths relative to its folder when inside it); none: remove it */
    public static void write(Path source, List<Path> deps) throws IOException {
        Path f = fileFor(source);
        if (deps.isEmpty()) {
            Files.deleteIfExists(f);
            return;
        }
        Path dir = source.toAbsolutePath().getParent();
        StringBuilder sb = new StringBuilder("# dependencies of " + source.getFileName()
                + ": where its external procedures are looked for (source files, object libraries, folders)\n");
        for (Path p : deps) sb.append(relative(dir, p).replace('\\', '/')).append('\n');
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
