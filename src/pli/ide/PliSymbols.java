package pli.ide;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The names a PL/I source declares, for code completion: variables (with their attributes),
 * structures and their members, procedures and entries (with their parameters), statement labels,
 * and the blocks they belong to. A quick, forgiving scan: the text is usually half-typed.
 */
final class PliSymbols {
    enum Kind { VARIABLE, STRUCTURE, MEMBER, PROCEDURE, ENTRY, EXTERNAL, LABEL, KEYWORD, BUILTIN, SNIPPET }

    static final class Sym {
        String name;
        Kind kind;
        /** attributes, RETURNS(...), and so on */
        String detail = "";
        /** NAME(a, b) for something called with arguments, or null */
        String signature;
        /** the parameters, for signature help */
        List<String> params;
        String doc = "";
        /** qualified name (structures and members: PT.INNER.Y) */
        String qual;
        /** a member's structure (qualified), or null */
        String parent;
        /** the procedure it is declared in (null: outside any) */
        String block;
        int line;
        /** where its declaration is in the text */
        int pos = -1;

        Sym(String name, Kind kind) {
            this.name = name;
            this.kind = kind;
            this.qual = name;
        }
    }

    /** a procedure or BEGIN block: from start to end of the text */
    private static final class Block {
        final String name;
        final int start;
        int end;

        Block(String name, int start) {
            this.name = name;
            this.start = start;
            this.end = Integer.MAX_VALUE;
        }
    }

    final String text;
    /** where code is (not a comment or a string) */
    final boolean[] code;
    final List<Sym> syms = new ArrayList<>();
    private final List<Block> blocks = new ArrayList<>();

    private PliSymbols(String text) {
        this.text = text;
        this.code = new boolean[text.length()];
    }

    // ================================================================ scanning

    private static final String ID = "[A-Za-z_#@$][A-Za-z0-9_#@$]*";
    private static final Pattern LABEL = Pattern.compile("^\\s*(?:\\(\\s*[A-Za-z, ]+\\)\\s*:\\s*)*(" + ID + ")(\\s*\\(\\s*[-+]?\\d+\\s*\\))?\\s*:(?!=)");
    private static final Pattern NEW_LABEL = Pattern.compile("\n[ \t]*" + ID + "[ \t]*(\\([ \t]*[-+]?\\d+[ \t]*\\))?[ \t]*:(?!=)");
    private static final Pattern ID_P = Pattern.compile(ID);
    private static final Pattern START_ID_P = Pattern.compile("^" + ID);
    private static final Pattern LEVEL_P = Pattern.compile("^(\\d+)\\s*");
    private static final Pattern ENTRY_ATTR_P = Pattern.compile("^ENTRY\\s*\\(((?:[^()]|\\([^()]*\\))*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PREFIX = Pattern.compile("^\\s*\\(\\s*[A-Za-z, ]+\\)\\s*:");
    private static final Pattern PROC = Pattern.compile("^(PROC|PROCEDURE)\\b\\s*(\\(([^)]*)\\))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENTRY = Pattern.compile("^ENTRY\\b\\s*(\\(([^)]*)\\))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern RETURNS = Pattern.compile("\\bRETURNS\\s*\\(((?:[^()]|\\([^()]*\\))*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern GROUP = Pattern.compile("(^|\\bTHEN\\s+|\\bELSE\\s+|\\bOTHERWISE\\s+|\\bOTHER\\s+|\\bWHEN\\s*\\(.*\\)\\s*)(DO|SELECT)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BEGIN = Pattern.compile("(^|\\s)BEGIN\\s*(ORDER|REORDER)?\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DCL = Pattern.compile("^(DCL|DECLARE)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern END = Pattern.compile("^END\\b", Pattern.CASE_INSENSITIVE);

    static PliSymbols scan(String text) {
        PliSymbols s = new PliSymbols(text);
        String masked = s.mask();
        Deque<Block> stack = new ArrayDeque<>();
        Deque<Boolean> nest = new ArrayDeque<>(); // true: a block (PROC, BEGIN); false: DO or SELECT
        int start = 0;
        Matcher lm = NEW_LABEL.matcher(masked);
        for (int i = 0; i <= masked.length(); i++) {
            if (i < masked.length() && masked.charAt(i) != ';') continue;
            // an unfinished statement (being typed) ends where a labelled one starts on a new line
            if (masked.indexOf('\n', start) < i) lm.region(start, i);
            else lm.region(i, i);
            while (lm.find()) {
                if (masked.substring(start, lm.start()).isBlank()) continue;
                s.statement(masked, start, lm.start(), stack, nest);
                start = lm.start();
            }
            s.statement(masked, start, i, stack, nest);
            start = i + 1;
        }
        for (Block b : stack) b.end = Integer.MAX_VALUE;
        return s;
    }

    /** comments and strings become blanks (code[] says where code is) */
    private String mask() {
        StringBuilder m = new StringBuilder(text);
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int e = text.indexOf("*/", i + 2);
                e = e < 0 ? n : e + 2;
                for (int k = i; k < e; k++) if (text.charAt(k) != '\n') m.setCharAt(k, ' ');
                i = e - 1;
            } else if (c == '\'' || c == '"') {
                int k = i + 1;
                while (k < n) {
                    if (text.charAt(k) == c) {
                        if (k + 1 < n && text.charAt(k + 1) == c) {
                            k += 2;
                            continue;
                        }
                        break;
                    }
                    if (text.charAt(k) == '\n') break;
                    k++;
                }
                int e = Math.min(n, k + 1);
                for (int j = i; j < e; j++) if (text.charAt(j) != '\n') m.setCharAt(j, ' ');
                i = e - 1;
            } else {
                code[i] = true;
            }
        }
        return m.toString();
    }

    private int[] lineStarts;

    private int lineOf(int pos) {
        if (lineStarts == null) {
            List<Integer> l = new ArrayList<>();
            l.add(0);
            for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') l.add(i + 1);
            lineStarts = l.stream().mapToInt(Integer::intValue).toArray();
        }
        int k = Arrays.binarySearch(lineStarts, pos);
        return (k >= 0 ? k : -k - 2) + 1;
    }

    private String innermost(Deque<Block> stack) { return stack.isEmpty() ? null : stack.peek().name; }

    private void statement(String masked, int from, int to, Deque<Block> stack, Deque<Boolean> nest) {
        String st = masked.substring(from, to);
        int off = from;
        // condition prefixes and labels
        List<String> labels = new ArrayList<>();
        List<Integer> labelPos = new ArrayList<>();
        while (true) {
            Matcher m = LABEL.matcher(st);
            if (m.find()) {
                labels.add(m.group(1));
                labelPos.add(off + m.start(1));
                off += m.end();
                st = st.substring(m.end());
                continue;
            }
            Matcher p = PREFIX.matcher(st);
            if (p.find()) {
                off += p.end();
                st = st.substring(p.end());
                continue;
            }
            break;
        }
        String body = st.trim();
        int bodyOff = off + (st.length() - st.stripLeading().length());
        Matcher pm = PROC.matcher(body);
        if (pm.find() && !labels.isEmpty()) {
            List<String> params = names(pm.group(3));
            Matcher rm = RETURNS.matcher(body);
            String ret = rm.find() ? "RETURNS(" + squash(rm.group(1)) + ")" : "";
            boolean main = body.toUpperCase(Locale.ROOT).matches("(?s).*\\bOPTIONS\\s*\\(.*\\bMAIN\\b.*");
            for (int k = 0; k < labels.size(); k++) {
                Sym y = new Sym(labels.get(k), Kind.PROCEDURE);
                y.params = params;
                y.signature = params.isEmpty() ? null : y.name + "(" + String.join(", ", params) + ")";
                y.detail = (main ? "OPTIONS(MAIN)" : "") + (main && !ret.isEmpty() ? " " : "") + ret;
                if (y.detail.isEmpty()) y.detail = "procedure";
                y.block = innermost(stack);
                y.pos = labelPos.get(k);
                y.line = lineOf(y.pos);
                syms.add(y);
            }
            Block b = new Block(labels.get(0), from);
            stack.push(b);
            blocks.add(b);
            nest.push(true);
            return;
        }
        Matcher em = ENTRY.matcher(body);
        if (em.find() && !labels.isEmpty() && !DCL.matcher(body).find()) {
            List<String> params = names(em.group(2));
            for (int k = 0; k < labels.size(); k++) {
                Sym y = new Sym(labels.get(k), Kind.ENTRY);
                y.params = params;
                y.signature = params.isEmpty() ? null : y.name + "(" + String.join(", ", params) + ")";
                y.detail = "entry point";
                y.block = innermost(stack);
                y.pos = labelPos.get(k);
                y.line = lineOf(y.pos);
                syms.add(y);
            }
            return;
        }
        for (int k = 0; k < labels.size(); k++) {
            Sym y = new Sym(labels.get(k), Kind.LABEL);
            y.detail = "label";
            y.block = innermost(stack);
            y.pos = labelPos.get(k);
            y.line = lineOf(y.pos);
            syms.add(y);
        }
        if (END.matcher(body).find()) {
            if (!nest.isEmpty() && nest.pop()) {
                Block b = stack.pop();
                b.end = to;
            }
            return;
        }
        if (BEGIN.matcher(body).find()) {
            Block b = new Block(innermost(stack), from);
            stack.push(b);
            blocks.add(b);
            nest.push(true);
            return;
        }
        if (GROUP.matcher(body).find()) {
            nest.push(false);
            return;
        }
        Matcher dm = DCL.matcher(body);
        if (dm.find()) declarations(body.substring(dm.end()), bodyOff + dm.end(), innermost(stack));
    }

    /** the items of a DECLARE: names (factored or not), levels, attributes */
    private void declarations(String body, int off, String block) {
        Deque<Object[]> structure = new ArrayDeque<>(); // {level, Sym}
        for (int[] part : topLevelSplit(body)) {
            String item = body.substring(part[0], part[1]);
            int ioff = off + part[0];
            String t = item.stripLeading();
            ioff += item.length() - t.length();
            int level = 0;
            Matcher lm = LEVEL_P.matcher(t);
            if (lm.find()) {
                level = Integer.parseInt(lm.group(1));
                t = t.substring(lm.end());
                ioff += lm.end();
            }
            List<String> names = new ArrayList<>();
            List<Integer> where = new ArrayList<>();
            String attrs;
            if (t.startsWith("(")) {
                int close = matching(t, 0);
                String inner = t.substring(1, close < 0 ? t.length() : close);
                Matcher nm = ID_P.matcher(inner);
                while (nm.find()) {
                    names.add(nm.group());
                    where.add(ioff + 1 + nm.start());
                }
                attrs = close < 0 ? "" : t.substring(close + 1);
            } else {
                Matcher nm = START_ID_P.matcher(t);
                if (!nm.find()) continue;
                names.add(nm.group());
                where.add(ioff);
                attrs = t.substring(nm.end());
            }
            attrs = squash(attrs);
            for (int k = 0; k < names.size(); k++) {
                String n = names.get(k);
                Sym y = new Sym(n, Kind.VARIABLE);
                y.detail = attrs.length() > 70 ? attrs.substring(0, 67) + "..." : attrs;
                y.block = block;
                y.pos = where.get(k);
                y.line = lineOf(y.pos);
                String up = attrs.toUpperCase(Locale.ROOT);
                if (level > 0) {
                    while (!structure.isEmpty() && (int) structure.peek()[0] >= level) structure.pop();
                    if (!structure.isEmpty()) {
                        Sym parent = (Sym) structure.peek()[1];
                        if (parent.kind == Kind.VARIABLE) parent.kind = Kind.STRUCTURE;
                        if (parent.detail.isEmpty() || parent.detail.matches("(?i)(BASED|CONTROLLED|CTL|STATIC|AUTOMATIC|EXTERNAL|EXT|\\s|\\(.*\\))*"))
                            parent.detail = ("structure " + parent.detail).trim();
                        y.kind = Kind.MEMBER;
                        y.parent = parent.qual;
                        y.qual = parent.qual + "." + n;
                    }
                    structure.push(new Object[] {level, y});
                } else {
                    structure.clear();
                }
                if (up.startsWith("ENTRY") && y.kind == Kind.VARIABLE) {
                    // DCL NAME ENTRY(...) RETURNS(...): an external procedure
                    y.kind = Kind.EXTERNAL;
                    Matcher am = ENTRY_ATTR_P.matcher(attrs);
                    if (am.find()) {
                        y.params = new ArrayList<>();
                        for (int[] p : topLevelSplit(am.group(1))) y.params.add(squash(am.group(1).substring(p[0], p[1])));
                        y.params.removeIf(String::isEmpty);
                        if (!y.params.isEmpty()) y.signature = n + "(" + String.join(", ", y.params) + ")";
                    }
                }
                syms.add(y);
            }
        }
    }

    // ================================================================ queries

    /** the procedures containing pos, innermost first */
    List<String> scopeAt(int pos) {
        List<Block> in = new ArrayList<>();
        for (Block b : blocks) if (b.start <= pos && pos <= b.end) in.add(b);
        in.sort((a, b) -> Integer.compare(b.start, a.start));
        List<String> out = new ArrayList<>();
        for (Block b : in) if (b.name != null && !out.contains(b.name)) out.add(b.name);
        return out;
    }

    boolean isCode(int pos) { return pos >= 0 && pos < code.length ? code[pos] : pos == code.length && (pos == 0 || code[pos - 1]); }

    /** the structure or member a (partly) qualified name designates (names: PT, INNER), or null */
    String structureFor(List<String> names) {
        String best = null;
        for (Sym y : syms) {
            if (y.kind != Kind.STRUCTURE && y.kind != Kind.MEMBER) continue;
            List<String> parts = Arrays.asList(y.qual.toUpperCase(Locale.ROOT).split("\\."));
            if (!parts.get(parts.size() - 1).equalsIgnoreCase(names.get(names.size() - 1))) continue;
            int i = 0;
            for (String p : parts) if (i < names.size() && p.equalsIgnoreCase(names.get(i))) i++;
            if (i != names.size()) continue;
            boolean hasMembers = false;
            for (Sym m : syms) if (y.qual.equals(m.parent)) hasMembers = true;
            if (hasMembers && (best == null || y.qual.length() < best.length())) best = y.qual;
        }
        return best;
    }

    List<Sym> membersOf(String qual) {
        List<Sym> out = new ArrayList<>();
        for (Sym y : syms) if (qual.equals(y.parent)) out.add(y);
        return out;
    }

    // ================================================================ external procedures

    private static final Map<Path, Object[]> CACHE = new HashMap<>(); // path -> {mtime, procs}

    /** the top-level procedures of a source file (cached until it changes) */
    static List<Sym> proceduresIn(Path p) {
        try {
            long t = Files.getLastModifiedTime(p).toMillis();
            synchronized (CACHE) {
                Object[] c = CACHE.get(p);
                if (c != null && (long) c[0] == t) return castList(c[1]);
            }
            if (Files.size(p) > 2_000_000) return List.of();
            PliSymbols s = scan(new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1));
            List<Sym> out = new ArrayList<>();
            for (Sym y : s.syms) if ((y.kind == Kind.PROCEDURE || y.kind == Kind.ENTRY) && y.block == null) out.add(y);
            synchronized (CACHE) {
                CACHE.put(p, new Object[] {t, out});
            }
            return out;
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Sym> castList(Object o) { return (List<Sym>) o; }

    /**
     * the external procedures a program can call: those of its dependencies (source files, and
     * NAME.pli in dependency folders) and of the .pli files in its own folder
     */
    static List<Sym> externals(List<Path> deps, File self) {
        List<Sym> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<Path> files = new ArrayList<>();
        for (Path d : deps) {
            if (Files.isDirectory(d)) files.addAll(pliFiles(d));
            else if (d.toString().toLowerCase(Locale.ROOT).matches(".*\\.pl[i1]")) files.add(d);
        }
        if (self != null && self.getAbsoluteFile().getParentFile() != null) files.addAll(pliFiles(self.getAbsoluteFile().getParentFile().toPath()));
        Path me = self == null ? null : self.toPath().toAbsolutePath().normalize();
        for (Path f : files) {
            if (me != null && f.toAbsolutePath().normalize().equals(me)) continue;
            for (Sym p : proceduresIn(f)) {
                if (!seen.add(p.name.toUpperCase(Locale.ROOT))) continue;
                Sym e = new Sym(p.name, Kind.EXTERNAL);
                e.params = p.params;
                e.signature = p.signature;
                e.detail = "in " + f.getFileName();
                e.doc = "External procedure in " + f + (p.detail.equals("procedure") ? "" : "\n" + p.detail);
                out.add(e);
            }
        }
        return out;
    }

    private static List<Path> pliFiles(Path dir) {
        List<Path> l = new ArrayList<>();
        File[] fs = dir.toFile().listFiles();
        if (fs == null) return l;
        Arrays.sort(fs);
        for (File f : fs) {
            if (l.size() >= 300) break;
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).matches(".*\\.pl[i1]")) l.add(f.toPath());
        }
        return l;
    }

    // ================================================================ helpers

    /** the parameter names in "A, B, C" */
    private static List<String> names(String list) {
        List<String> out = new ArrayList<>();
        if (list == null) return out;
        Matcher m = ID_P.matcher(list);
        while (m.find()) out.add(m.group());
        return out;
    }

    static String squash(String s) { return s.replaceAll("\\s+", " ").trim(); }

    /** where s splits at commas outside parentheses: {from, to} pairs */
    static List<int[]> topLevelSplit(String s) {
        List<int[]> out = new ArrayList<>();
        int depth = 0, start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            else if (c == ',' && depth == 0) {
                out.add(new int[] {start, i});
                start = i + 1;
            }
        }
        out.add(new int[] {start, s.length()});
        return out;
    }

    private static int matching(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            if (s.charAt(i) == '(') depth++;
            else if (s.charAt(i) == ')' && --depth == 0) return i;
        }
        return -1;
    }
}
