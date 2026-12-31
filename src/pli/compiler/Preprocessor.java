package pli.compiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The PL/I preprocessor (macro facility). It runs before the lexer and handles:
 * <ul>
 *   <li>%INCLUDE and %XINCLUDE (include once) of members or files;</li>
 *   <li>%DECLARE of FIXED and CHARACTER preprocessor variables, %assignments, and the
 *       replacement of active preprocessor names in the source text (the replacement is rescanned);</li>
 *   <li>%IF ... %THEN ... %ELSE, %DO groups, and %DO I = a TO b [BY c] and %DO WHILE loops;</li>
 *   <li>preprocessor procedures (%NAME: PROCEDURE(...) RETURNS(...); ... %END;), invoked from
 *       the source text or from preprocessor expressions;</li>
 *   <li>%ACTIVATE, %DEACTIVATE, %NOTE, and the listing statements %PAGE %SKIP %PRINT %NOPRINT
 *       %PUSH %POP, which have no effect here.</li>
 * </ul>
 * The output is ordinary PL/I text plus a {@link LineMap} giving the file and line each output line
 * came from, so that diagnostics and run-time conditions point into the right source.
 */
final class Preprocessor {

    // ------------------------------------------------------------------ line map

    /** for each line of the preprocessed text: the source file and line it came from */
    static final class LineMap {
        final List<String> files = new ArrayList<>();
        final List<Integer> lines = new ArrayList<>();

        String file(int outLine, String dflt) {
            if (outLine < 1 || files.isEmpty()) return dflt;
            return files.get(Math.min(outLine, files.size()) - 1);
        }

        int line(int outLine) {
            if (outLine < 1 || lines.isEmpty()) return outLine;
            if (outLine > lines.size()) return lines.get(lines.size() - 1) + (outLine - lines.size());
            return lines.get(outLine - 1);
        }

        boolean isIdentity(String mainFile) {
            for (int i = 0; i < files.size(); i++)
                if (!files.get(i).equals(mainFile) || lines.get(i) != i + 1) return false;
            return true;
        }

        /** "outLine:srcLine:file" for each run of consecutive lines, one run per line (see RT.sourceLine) */
        String encode() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < files.size(); i++) {
                boolean cont = i > 0 && files.get(i).equals(files.get(i - 1)) && lines.get(i) == lines.get(i - 1) + 1;
                if (!cont) sb.append(i + 1).append(':').append(lines.get(i)).append(':').append(files.get(i)).append('\n');
            }
            return sb.toString();
        }
    }

    static final class Result {
        String text;
        /** null when the output lines are the source lines of the main file */
        LineMap map;
        final List<String> warnings = new ArrayList<>();
    }

    /** Quick check: is there anything for the preprocessor to do? */
    static boolean needed(String text, Map<String, String> defines) {
        return !defines.isEmpty() || text.indexOf('%') >= 0;
    }

    // ------------------------------------------------------------------ state

    private final List<Path> includeDirs;
    private final Result result = new Result();
    private final StringBuilder out = new StringBuilder();
    private boolean bol = true;
    private final Map<String, PVar> globals = new LinkedHashMap<>();
    private final Map<String, ProcDef> procs = new HashMap<>();
    private final Set<String> activeProcs = new HashSet<>();
    private final Set<Path> included = new HashSet<>();
    private final List<Path> includeStack = new ArrayList<>();
    private Frame frame; // the preprocessor procedure being run, or null in open code
    private long steps;
    private int counter;
    private final Date now = new Date();

    /** the source is in the 48-character set: so are the files it includes (not plic's own) */
    boolean charset48;

    Preprocessor(List<Path> includeDirs) {
        this.includeDirs = includeDirs;
    }

    /** Preprocess a source file. dir: the directory %INCLUDE looks in first (null: none). */
    Result run(String text, String fileName, Path dir, Map<String, String> defines) {
        for (Map.Entry<String, String> d : defines.entrySet()) {
            String v = d.getValue();
            PVar pv = new PVar(isInteger(v) ? 'F' : 'C');
            pv.val = pv.type == 'F' ? (Object) Long.parseLong(v.trim()) : v;
            pv.active = true;
            globals.put(d.getKey().toUpperCase(Locale.ROOT), pv);
        }
        Src s = new Src(text, fileName, dir);
        List<Stmt> body = new OpenParser(s).parseAll();
        runOpen(body, s);
        result.text = out.toString();
        LineMap m = new LineMap();
        m.files.addAll(mapFiles);
        m.lines.addAll(mapLines);
        result.map = m.isIdentity(fileName) ? null : m;
        return result;
    }

    // ------------------------------------------------------------------ output

    private final List<String> mapFiles = new ArrayList<>();
    private final List<Integer> mapLines = new ArrayList<>();

    /** emit s; its first character is at line of file. advance: s is source text whose newlines are lines */
    private void put(String s, String file, int line, boolean advance) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (bol) {
                mapFiles.add(file);
                mapLines.add(line);
                bol = false;
            }
            out.append(c);
            if (c == '\n') {
                bol = true;
                if (advance) line++;
            }
        }
    }

    private void newlines(int n, String file, int line) {
        for (int i = 0; i < n; i++) put("\n", file, line + i, true);
    }

    // ------------------------------------------------------------------ sources and tokens

    static final class Src {
        final String text, name;
        final Path dir;

        Src(String text, String name, Path dir) {
            this.text = text;
            this.name = name;
            this.dir = dir;
        }
    }

    enum K { IDENT, NUMBER, STRING, BIT, OP, EOF }

    static final class Tok {
        final K k;
        final String text, raw;
        final int line;

        Tok(K k, String text, String raw, int line) {
            this.k = k;
            this.text = text;
            this.raw = raw;
            this.line = line;
        }

        boolean is(String s) {
            return (k == K.IDENT || k == K.OP) && text.equals(s);
        }

        @Override
        public String toString() {
            return k == K.EOF ? "end of file" : k == K.STRING ? "'" + text + "'" : "'" + raw + "'";
        }
    }

    /** reads preprocessor tokens, or raw text, from a source */
    final class Scan {
        final Src src;
        int pos, line = 1;

        Scan(Src src) {
            this.src = src;
        }

        CompileError err(int ln, String msg) {
            return new CompileError(src.name, ln, msg);
        }

        char ch(int k) {
            int p = pos + k;
            return p < src.text.length() ? src.text.charAt(p) : '\0';
        }

        boolean atEnd() {
            return pos >= src.text.length();
        }

        /** skip a comment starting at pos (counting lines) */
        void comment() {
            int start = line;
            pos += 2;
            while (pos < src.text.length() && !(ch(0) == '*' && ch(1) == '/')) {
                if (ch(0) == '\n') line++;
                pos++;
            }
            if (atEnd()) throw err(start, "unterminated comment");
            pos += 2;
        }

        /** skip a string constant starting at pos, and its B/X suffix; returns its value */
        String string() {
            int start = line;
            char q = ch(0);
            pos++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (atEnd()) throw err(start, "unterminated string constant");
                char c = ch(0);
                if (c == q) {
                    if (ch(1) == q) {
                        sb.append(q);
                        pos += 2;
                        continue;
                    }
                    pos++;
                    break;
                }
                if (c == '\n') line++;
                sb.append(c);
                pos++;
            }
            return sb.toString();
        }

        void skipBlanks() {
            while (!atEnd()) {
                char c = ch(0);
                if (c == '\n') {
                    line++;
                    pos++;
                } else if (Character.isWhitespace(c)) {
                    pos++;
                } else if (c == '/' && ch(1) == '*') {
                    comment();
                } else {
                    break;
                }
            }
        }

        Tok next() {
            skipBlanks();
            int ln = line;
            if (atEnd()) return new Tok(K.EOF, "", "", ln);
            char c = ch(0);
            int s = pos;
            if (Lexer.identStart(c)) {
                while (!atEnd() && Lexer.identPart(ch(0))) pos++;
                String raw = src.text.substring(s, pos);
                return new Tok(K.IDENT, raw.toUpperCase(Locale.ROOT), raw, ln);
            }
            if (Character.isDigit(c)) {
                while (!atEnd() && Character.isDigit(ch(0))) pos++;
                String n = src.text.substring(s, pos);
                if (Lexer.identPart(ch(0)) || ch(0) == '.')
                    throw err(ln, "preprocessor numbers are whole numbers: " + n + ch(0) + "...");
                return new Tok(K.NUMBER, n, n, ln);
            }
            if (c == '\'' || c == '"') {
                String v = string();
                char suf = Character.toUpperCase(ch(0));
                if (suf == 'B' && !Lexer.identPart(ch(1))) {
                    pos++;
                    for (char b : v.toCharArray())
                        if (b != '0' && b != '1') throw err(ln, "invalid bit string constant '" + v + "'B");
                    return new Tok(K.BIT, v, v, ln);
                }
                if (suf == 'X' && !Lexer.identPart(ch(1))) {
                    pos++;
                    if (v.length() % 2 != 0) throw err(ln, "hex string must have an even number of digits");
                    StringBuilder r = new StringBuilder();
                    for (int i = 0; i < v.length(); i += 2) r.append((char) Integer.parseInt(v.substring(i, i + 2), 16));
                    v = r.toString();
                }
                return new Tok(K.STRING, v, v, ln);
            }
            if (c == '¬' || c == '~') c = '^';
            String two = "" + c + ch(1);
            for (String op : new String[] {"||", "**", "^=", "<=", ">=", "^<", "^>", "<>", "!!"}) {
                if (two.equals(op) || (op.charAt(0) == '^' && (ch(0) == '¬' || ch(0) == '~') && ch(1) == op.charAt(1))) {
                    pos += 2;
                    String t = op.equals("<>") ? "^=" : op.equals("!!") ? "||" : op;
                    return new Tok(K.OP, t, t, ln);
                }
            }
            pos++;
            String t = c == '!' ? "|" : String.valueOf(c);
            if ("+-*/=<>()&|^,;:%".indexOf(t.charAt(0)) < 0) throw err(ln, "unexpected character '" + c + "' in a preprocessor statement");
            return new Tok(K.OP, t, t, ln);
        }

        Tok peek() {
            int p = pos, l = line;
            Tok t = next();
            pos = p;
            line = l;
            return t;
        }

        Tok expect(String s) {
            Tok t = next();
            if (!t.is(s)) throw err(t.line, "expected '" + s + "' but found " + t + " in a preprocessor statement");
            return t;
        }

        String ident() {
            Tok t = next();
            if (t.k != K.IDENT) throw err(t.line, "expected a name but found " + t + " in a preprocessor statement");
            return t.text;
        }

        /** is the source at "% word" (any case, blanks between allowed)? consumes it if so */
        boolean atPercentWord(String w) {
            int p = pos, l = line;
            skipBlanks();
            if (ch(0) == '%') {
                pos++;
                Tok t = next();
                if (t.is(w)) return true;
            }
            pos = p;
            line = l;
            return false;
        }
    }

    // ------------------------------------------------------------------ statements and expressions

    abstract static class Stmt {
        int line;
        /** newlines in the statement's own text (emitted to keep the line numbers) */
        int nl;
        /** labels: %L: statement (open code), L: statement (a procedure) */
        List<String> labels;
    }

    /** %GO TO label; */
    static final class Goto extends Stmt {
        String label;
    }

    static final class Text extends Stmt {
        final String text;

        Text(String text, int line) {
            this.text = text;
            this.line = line;
        }
    }

    static final class Assign extends Stmt {
        String name;
        Expr value;
    }

    static final class Decl extends Stmt {
        final List<String> names = new ArrayList<>();
        char type; // F, C or E (ENTRY)
    }

    static final class If extends Stmt {
        Expr cond;
        List<Stmt> then = new ArrayList<>(), els;
    }

    static final class Do extends Stmt {
        String var;
        Expr from, to, by, whileCond;
        final List<Stmt> body = new ArrayList<>();
    }

    static final class Include extends Stmt {
        boolean once;
        final List<String[]> specs = new ArrayList<>(); // {ddname or null, member or path, "'" if quoted}
    }

    static final class Activate extends Stmt {
        boolean on;
        final List<String> names = new ArrayList<>();
    }

    static final class Note extends Stmt {
        Expr msg, code;
    }

    static final class Return extends Stmt {
        Expr value;
    }

    static final class ProcDef extends Stmt {
        String name, file;
        char returns = 'C';
        final List<String> params = new ArrayList<>();
        final List<Stmt> body = new ArrayList<>();
    }

    static final class Nop extends Stmt {}

    /** %SELECT [(subject)]; %WHEN (e [, e]...) unit ... [%OTHERWISE unit] %END; */
    static final class Select extends Stmt {
        Expr subject;
        final List<List<Expr>> whens = new ArrayList<>();
        final List<Stmt> units = new ArrayList<>();
        Stmt otherwise;
    }

    /** %LEAVE [label]; and %ITERATE [label]; in a %DO group */
    static final class Leave extends Stmt {
        boolean iterate;
        String label;
    }

    abstract static class Expr {
        int line;
    }

    static final class Const extends Expr {
        final Object v;

        Const(Object v) {
            this.v = v;
        }
    }

    static final class Name extends Expr {
        String name;
        List<Expr> args; // null: no argument list
    }

    static final class Op extends Expr {
        String op;
        Expr a, b; // b null: prefix operator
    }

    // ------------------------------------------------------------------ parsing

    /** parses open code: source text with %statements */
    final class OpenParser {
        final Scan sc;

        OpenParser(Src s) {
            sc = new Scan(s);
        }

        List<Stmt> parseAll() {
            List<Stmt> body = new ArrayList<>();
            Tok end = parseUntil(body);
            if (end != null) throw sc.err(end.line, "%END without a matching %DO");
            return body;
        }

        /** text and statements up to %END (returned; the "%END [label];" is consumed) or end of file (null) */
        Tok parseUntil(List<Stmt> body) {
            while (true) {
                int ln = sc.line;
                String t = text();
                if (!t.isEmpty()) body.add(new Text(t, ln));
                if (sc.atEnd()) return null;
                sc.pos++; // the %
                int startLine = sc.line;
                Tok kw = sc.peek();
                if (kw.is("END")) {
                    sc.next();
                    Tok n = sc.next();
                    if (n.k == K.IDENT) n = sc.next();
                    if (!n.is(";")) throw sc.err(n.line, "expected ';' after %END");
                    return kw;
                }
                Stmt s = statement();
                s.line = startLine;
                body.add(s);
            }
        }

        /** source text up to the next % that starts a preprocessor statement (or the end) */
        String text() {
            int start = sc.pos;
            while (!sc.atEnd()) {
                char c = sc.ch(0);
                if (c == '\n') {
                    sc.line++;
                    sc.pos++;
                } else if (c == '/' && sc.ch(1) == '*') {
                    sc.comment();
                } else if (c == '\'' || c == '"') {
                    sc.string();
                } else if (c == '%') {
                    if (sc.src.text.regionMatches(true, sc.pos + 1, "PROCESS", 0, 7)) {
                        while (!sc.atEnd() && sc.ch(0) != '\n') sc.pos++; // *PROCESS options: for the lexer
                        continue;
                    }
                    break;
                } else {
                    sc.pos++;
                }
            }
            return sc.src.text.substring(start, sc.pos);
        }

        /** one statement after its %; also the THEN or ELSE unit of a %IF */
        Stmt statement() {
            int l0 = sc.line;
            Stmt s = statement0();
            if (!(s instanceof If) && !(s instanceof Do) && !(s instanceof ProcDef) && !(s instanceof Select)) s.nl = sc.line - l0;
            return s;
        }

        private Stmt statement0() {
            Tok t = sc.next();
            if (t.is(";")) return new Nop();
            if (t.k != K.IDENT) throw sc.err(t.line, "expected a preprocessor statement after % but found " + t);
            Tok after = sc.peek();
            if (after.is(":")) {
                sc.next();
                Tok p = sc.peek();
                if (p.is("PROC") || p.is("PROCEDURE")) {
                    sc.next();
                    return procedure(t.text, t.line);
                }
                // %L: statement: a label, for %GO TO L
                sc.skipBlanks();
                if (sc.ch(0) == '%') sc.pos++;
                Stmt x = statement0();
                if (x.labels == null) x.labels = new ArrayList<>();
                x.labels.add(0, t.text);
                return x;
            }
            if (after.is("=")) {
                sc.next();
                Assign a = new Assign();
                a.name = t.text;
                a.value = new ExprParser(sc).expr();
                sc.expect(";");
                return a;
            }
            switch (t.text) {
                case "DCL": case "DECLARE": return decl();
                case "IF": {
                    If s = new If();
                    int l0 = sc.line;
                    s.cond = new ExprParser(sc).expr();
                    if (!sc.atPercentWord("THEN")) throw sc.err(sc.line, "expected %THEN in %IF");
                    s.nl = sc.line - l0;
                    s.then.add(unit("%THEN"));
                    if (sc.atPercentWord("ELSE")) {
                        s.els = new ArrayList<>();
                        s.els.add(unit("%ELSE"));
                    }
                    return s;
                }
                case "DO": {
                    Do d = new Do();
                    int l0 = sc.line;
                    doHead(d, sc);
                    d.nl = sc.line - l0;
                    Tok end = parseUntil(d.body);
                    if (end == null) throw sc.err(t.line, "%DO without a matching %END");
                    return d;
                }
                case "INCLUDE": case "XINCLUDE": {
                    Include inc = new Include();
                    inc.once = t.text.equals("XINCLUDE");
                    do {
                        Tok a = sc.next();
                        if (a.k == K.STRING) {
                            inc.specs.add(new String[] {null, a.text, "'"});
                        } else if (a.k == K.IDENT) {
                            if (sc.peek().is("(")) {
                                sc.next();
                                Tok m = sc.next();
                                if (m.k != K.IDENT && m.k != K.STRING) throw sc.err(m.line, "expected a member name in %INCLUDE");
                                sc.expect(")");
                                inc.specs.add(new String[] {a.raw, m.k == K.STRING ? m.text : m.raw, m.k == K.STRING ? "'" : ""});
                            } else {
                                inc.specs.add(new String[] {null, a.raw, ""});
                            }
                        } else {
                            throw sc.err(a.line, "expected a name or a file name in quotes after %" + t.text);
                        }
                    } while (sc.peek().is(",") && sc.next() != null);
                    sc.expect(";");
                    return inc;
                }
                case "ACTIVATE": case "ACT": case "DEACTIVATE": case "DEACT": {
                    Activate a = new Activate();
                    a.on = t.text.startsWith("ACT");
                    do {
                        a.names.add(sc.ident());
                        if (sc.peek().is("RESCAN") || sc.peek().is("NORESCAN")) sc.next();
                    } while (sc.peek().is(",") && sc.next() != null);
                    sc.expect(";");
                    return a;
                }
                case "NOTE": return note(sc);
                case "PAGE": case "SKIP": case "PRINT": case "NOPRINT": case "PUSH": case "POP": case "CONTROL": case "OPTION": {
                    Tok x;
                    do x = sc.next(); while (!x.is(";") && x.k != K.EOF);
                    return new Nop();
                }
                case "GO": case "GOTO":
                    return gotoStmt(t, sc);
                case "LEAVE": case "ITERATE":
                    return leaveStmt(t, sc);
                case "SELECT": {
                    Select sel = selectHead(sc);
                    while (true) {
                        String gap = text();
                        if (!gap.isBlank() && !gap.replaceAll("(?s)/\\*.*?\\*/", "").isBlank())
                            throw sc.err(sc.line, "in a %SELECT group, only %WHEN, %OTHERWISE and %END may come (found text)");
                        if (sc.atEnd()) throw sc.err(t.line, "%SELECT without a matching %END");
                        sc.pos++; // the %
                        Tok w = sc.next();
                        if (w.is("END")) {
                            Tok n = sc.next();
                            if (n.k == K.IDENT) n = sc.next();
                            if (!n.is(";")) throw sc.err(n.line, "expected ';' after %END");
                            return sel;
                        }
                        if (w.is("WHEN")) {
                            if (sel.otherwise != null) throw sc.err(w.line, "%WHEN after %OTHERWISE");
                            sel.whens.add(whenList(sc));
                            sel.units.add(unit("%WHEN"));
                        } else if (w.is("OTHERWISE") || w.is("OTHER")) {
                            if (sel.otherwise != null) throw sc.err(w.line, "a second %OTHERWISE");
                            sel.otherwise = unit("%OTHERWISE");
                        } else {
                            throw sc.err(w.line, "in a %SELECT group, expected %WHEN, %OTHERWISE or %END but found %" + w.raw);
                        }
                    }
                }
                case "WHEN": case "OTHERWISE":
                    throw sc.err(t.line, "%" + t.text + " without a matching %SELECT");
                case "THEN": case "ELSE":
                    throw sc.err(t.line, "%" + t.text + " without a matching %IF");
                case "REPLACE": {
                    // %REPLACE name BY value [, name BY value]...; (an IBM and Iron Spring extension): from here
                    // on, name is replaced by the text of value, as %DECLARE name CHARACTER; %name = 'value'; does
                    Do group = new Do();
                    group.line = t.line;
                    Tok x;
                    do {
                        String name = sc.ident();
                        Tok by = sc.next();
                        if (!by.is("BY")) throw sc.err(by.line, "expected BY in %REPLACE " + name + " BY value;");
                        StringBuilder v = new StringBuilder();
                        for (x = sc.next(); !x.is(";") && !x.is(","); x = sc.next()) {
                            if (x.k == K.EOF) throw sc.err(t.line, "%REPLACE needs a ';'");
                            if (v.length() > 0) v.append(' ');
                            v.append(x.k == K.STRING ? "'" + x.text.replace("'", "''") + "'" : x.k == K.BIT ? "'" + x.text + "'B" : x.raw);
                        }
                        if (v.length() == 0) throw sc.err(t.line, "%REPLACE " + name + " BY needs a value");
                        Decl d = new Decl();
                        d.names.add("C" + name);
                        d.type = 'C';
                        d.line = t.line;
                        Assign as = new Assign();
                        as.name = name;
                        as.value = new Const(v.toString());
                        as.line = t.line;
                        group.body.add(d);
                        group.body.add(as);
                    } while (x.is(","));
                    return group;
                }
                default:
                    throw sc.err(t.line, "unknown preprocessor statement %" + t.raw + (t.text.equals("PROCESS") ? "" :
                            " (a preprocessor assignment is %" + t.raw + " = value;)"));
            }
        }

        /** the unit after %THEN or %ELSE: a %statement, a %DO group, or ; */
        private Stmt unit(String what) {
            sc.skipBlanks();
            if (sc.ch(0) == ';') {
                sc.pos++;
                return new Nop();
            }
            if (sc.ch(0) != '%') throw sc.err(sc.line, "after " + what + " comes a preprocessor statement (such as %DO; ... %END;)");
            sc.pos++;
            int ln = sc.line;
            Stmt s = statement();
            s.line = ln;
            return s;
        }

        private Decl decl() {
            Decl d = new Decl();
            declBody(d, sc);
            return d;
        }

        /** NAME: PROCEDURE [(params)] [RETURNS(type)] [STATEMENT]; body END [NAME]; */
        private ProcDef procedure(String name, int line) {
            ProcDef p = new ProcDef();
            p.name = name;
            p.file = sc.src.name;
            p.line = line;
            int l0 = line;
            Tok t = sc.next();
            if (t.is("(")) {
                if (!sc.peek().is(")")) {
                    do p.params.add(sc.ident()); while (sc.next().is(","));
                } else {
                    sc.next();
                }
                t = sc.next();
            }
            while (!t.is(";")) {
                if (t.is("RETURNS")) {
                    sc.expect("(");
                    String ty = sc.ident();
                    p.returns = typeChar(ty, t.line, sc);
                    sc.expect(")");
                } else if (!t.is("STATEMENT") && !t.is("STMT")) {
                    throw sc.err(t.line, "unexpected " + t + " in the PROCEDURE statement of preprocessor procedure " + name);
                }
                t = sc.next();
            }
            if (procBody(p.body, sc) == null) throw sc.err(line, "preprocessor procedure " + name + " has no END");
            p.nl = sc.line - l0;
            return p;
        }
    }

    static char typeChar(String ty, int line, Scan sc) {
        switch (ty) {
            case "FIXED": case "DEC": case "DECIMAL": case "BIN": case "BINARY": return 'F';
            case "CHAR": case "CHARACTER": return 'C';
            case "BIT": return 'C';
            default: throw sc.err(line, "preprocessor variables are FIXED or CHARACTER, not " + ty);
        }
    }

    /** %DCL (A, B) FIXED, C CHAR, P ENTRY; (after DCL) */
    static void declBody(Decl first, Scan sc) {
        // all names get the type of their own group; one Decl per type is simplest: collect pairs
        List<String> names = new ArrayList<>();
        while (true) {
            List<String> group = new ArrayList<>();
            if (sc.peek().is("(")) {
                sc.next();
                do group.add(sc.ident()); while (sc.next().is(","));
            } else {
                group.add(sc.ident());
            }
            Tok ty = sc.next();
            char c;
            if (ty.is("ENTRY")) {
                c = 'E';
                ty = sc.next();
            } else if (ty.k == K.IDENT) {
                c = typeChar(ty.text, ty.line, sc);
                ty = sc.next();
                if (ty.is("(")) { // CHAR(n) / FIXED(5): the length is not needed
                    while (!sc.next().is(")")) { /* skip */ }
                    ty = sc.next();
                }
                if (ty.is("VARYING") || ty.is("VAR")) ty = sc.next();
            } else {
                throw sc.err(ty.line, "%DECLARE " + group.get(0) + " needs FIXED or CHARACTER");
            }
            for (String g : group) names.add(c + g);
            if (ty.is(";")) break;
            if (!ty.is(",")) throw sc.err(ty.line, "expected ',' or ';' in %DECLARE but found " + ty);
        }
        // first.type/names hold the first type; encode each name's type in its first character
        first.type = '*';
        first.names.addAll(names);
    }

    /** after DO: ; or I = a TO b [BY c]; or WHILE(e); */
    static void doHead(Do d, Scan sc) {
        Tok t = sc.next();
        if (t.is(";")) return;
        if (t.is("WHILE")) {
            sc.expect("(");
            d.whileCond = new ExprParser(sc).expr();
            sc.expect(")");
            sc.expect(";");
            return;
        }
        if (t.k != K.IDENT) throw sc.err(t.line, "expected ';' or a control variable after DO");
        d.var = t.text;
        sc.expect("=");
        d.from = new ExprParser(sc).expr();
        Tok k = sc.next();
        while (!k.is(";")) {
            if (k.is("TO")) d.to = new ExprParser(sc).expr();
            else if (k.is("BY")) d.by = new ExprParser(sc).expr();
            else throw sc.err(k.line, "expected TO, BY or ';' in a preprocessor DO but found " + k);
            k = sc.next();
        }
        if (d.to == null) throw sc.err(t.line, "a preprocessor DO loop needs TO");
    }

    static Note note(Scan sc) {
        Note n = new Note();
        sc.expect("(");
        n.msg = new ExprParser(sc).expr();
        if (sc.peek().is(",")) {
            sc.next();
            n.code = new ExprParser(sc).expr();
        }
        sc.expect(")");
        sc.expect(";");
        return n;
    }

    /** statements of a preprocessor procedure (no % needed) up to END; returns the END token */
    static Tok procBody(List<Stmt> body, Scan sc) {
        while (true) {
            Tok t = sc.peek();
            if (t.k == K.EOF) return null;
            if (t.is("%")) {
                sc.next();
                t = sc.peek();
            }
            if (t.is("END")) {
                sc.next();
                Tok n = sc.next();
                if (n.k == K.IDENT) n = sc.next();
                if (!n.is(";")) throw sc.err(n.line, "expected ';' after END");
                return t;
            }
            body.add(procStmt(sc));
        }
    }

    static Leave leaveStmt(Tok t, Scan sc) {
        Leave l = new Leave();
        l.iterate = t.is("ITERATE");
        if (!sc.peek().is(";")) l.label = sc.ident();
        sc.expect(";");
        return l;
    }

    /** SELECT [(subject)]; */
    static Select selectHead(Scan sc) {
        Select sel = new Select();
        if (sc.peek().is("(")) {
            sc.next();
            sel.subject = new ExprParser(sc).expr();
            sc.expect(")");
        }
        sc.expect(";");
        return sel;
    }

    /** the (e [, e]...) after WHEN */
    static List<Expr> whenList(Scan sc) {
        List<Expr> l = new ArrayList<>();
        sc.expect("(");
        do l.add(new ExprParser(sc).expr()); while (sc.peek().is(",") && sc.next() != null);
        sc.expect(")");
        return l;
    }

    /** GO TO label; (GO and TO may be written GOTO) */
    static Goto gotoStmt(Tok t, Scan sc) {
        if (t.is("GO")) {
            Tok to = sc.next();
            if (!to.is("TO")) throw sc.err(to.line, "expected TO after GO");
        }
        Goto g = new Goto();
        g.label = sc.ident();
        sc.expect(";");
        return g;
    }

    static Stmt procStmt(Scan sc) {
        Tok t = sc.next();
        if (t.is("%")) t = sc.next();
        Stmt s;
        if (t.is(";")) {
            s = new Nop();
        } else if (t.k != K.IDENT) {
            throw sc.err(t.line, "expected a statement in a preprocessor procedure but found " + t);
        } else if (sc.peek().is("=")) {
            sc.next();
            Assign a = new Assign();
            a.name = t.text;
            a.value = new ExprParser(sc).expr();
            sc.expect(";");
            s = a;
        } else if (sc.peek().is(":")) {
            // L: statement
            sc.next();
            s = procStmt(sc);
            if (s.labels == null) s.labels = new ArrayList<>();
            s.labels.add(0, t.text);
            return s;
        } else {
            switch (t.text) {
                case "DCL": case "DECLARE": {
                    Decl d = new Decl();
                    declBody(d, sc);
                    s = d;
                    break;
                }
                case "RETURN": {
                    Return r = new Return();
                    if (!sc.peek().is(";")) {
                        sc.expect("(");
                        r.value = new ExprParser(sc).expr();
                        sc.expect(")");
                    }
                    sc.expect(";");
                    s = r;
                    break;
                }
                case "IF": {
                    If f = new If();
                    f.cond = new ExprParser(sc).expr();
                    Tok th = sc.next();
                    if (th.is("%")) th = sc.next();
                    if (!th.is("THEN")) throw sc.err(th.line, "expected THEN in IF");
                    f.then.add(procStmt(sc));
                    Tok e = sc.peek();
                    int p = sc.pos, l = sc.line;
                    if (e.is("%")) {
                        sc.next();
                        e = sc.peek();
                    }
                    if (e.is("ELSE")) {
                        sc.next();
                        f.els = new ArrayList<>();
                        f.els.add(procStmt(sc));
                    } else {
                        sc.pos = p;
                        sc.line = l;
                    }
                    s = f;
                    break;
                }
                case "DO": {
                    Do d = new Do();
                    doHead(d, sc);
                    if (procBody(d.body, sc) == null) throw sc.err(t.line, "DO without a matching END");
                    s = d;
                    break;
                }
                case "NOTE":
                    s = note(sc);
                    break;
                case "GO": case "GOTO":
                    s = gotoStmt(t, sc);
                    break;
                case "LEAVE": case "ITERATE":
                    s = leaveStmt(t, sc);
                    break;
                case "SELECT": {
                    Select sel = selectHead(sc);
                    while (true) {
                        Tok w = sc.next();
                        if (w.is("%")) w = sc.next();
                        if (w.is("END")) {
                            Tok n = sc.next();
                            if (n.k == K.IDENT) n = sc.next();
                            if (!n.is(";")) throw sc.err(n.line, "expected ';' after END");
                            break;
                        }
                        if (w.is("WHEN")) {
                            sel.whens.add(whenList(sc));
                            sel.units.add(procStmt(sc));
                        } else if (w.is("OTHERWISE") || w.is("OTHER")) {
                            sel.otherwise = procStmt(sc);
                        } else {
                            throw sc.err(w.line, "in a SELECT group, expected WHEN, OTHERWISE or END but found " + w);
                        }
                    }
                    s = sel;
                    break;
                }
                default:
                    throw sc.err(t.line, "unknown statement " + t.raw + " in a preprocessor procedure");
            }
        }
        s.line = t.line;
        return s;
    }

    /** preprocessor expressions, with PL/I precedence */
    static final class ExprParser {
        final Scan sc;

        ExprParser(Scan sc) {
            this.sc = sc;
        }

        Expr expr() {
            return or();
        }

        private Expr bin(String op, Expr a, Expr b, int line) {
            Op o = new Op();
            o.op = op;
            o.a = a;
            o.b = b;
            o.line = line;
            return o;
        }

        private Expr or() {
            Expr e = and();
            while (sc.peek().is("|")) {
                int ln = sc.next().line;
                e = bin("|", e, and(), ln);
            }
            return e;
        }

        private Expr and() {
            Expr e = cmp();
            while (sc.peek().is("&")) {
                int ln = sc.next().line;
                e = bin("&", e, cmp(), ln);
            }
            return e;
        }

        private Expr cmp() {
            Expr e = cat();
            while (true) {
                Tok t = sc.peek();
                if (t.k == K.OP && (t.is("=") || t.is("^=") || t.is("<") || t.is(">") || t.is("<=") || t.is(">=")
                        || t.is("^<") || t.is("^>"))) {
                    sc.next();
                    e = bin(t.text, e, cat(), t.line);
                } else {
                    return e;
                }
            }
        }

        private Expr cat() {
            Expr e = add();
            while (sc.peek().is("||")) {
                int ln = sc.next().line;
                e = bin("||", e, add(), ln);
            }
            return e;
        }

        private Expr add() {
            Expr e = mul();
            while (sc.peek().is("+") || sc.peek().is("-")) {
                Tok t = sc.next();
                e = bin(t.text, e, mul(), t.line);
            }
            return e;
        }

        private Expr mul() {
            Expr e = unary();
            while (sc.peek().is("*") || sc.peek().is("/")) {
                Tok t = sc.next();
                e = bin(t.text, e, unary(), t.line);
            }
            return e;
        }

        private Expr unary() {
            Tok t = sc.peek();
            if (t.is("+") || t.is("-") || t.is("^")) {
                sc.next();
                return bin(t.text, unary(), null, t.line);
            }
            Expr e = primary();
            if (sc.peek().is("**")) {
                Tok p = sc.next();
                e = bin("**", e, unary(), p.line);
            }
            return e;
        }

        private Expr primary() {
            Tok t = sc.next();
            Expr e;
            switch (t.k) {
                case NUMBER:
                    e = new Const(Long.parseLong(t.text));
                    break;
                case STRING:
                    e = new Const(t.text);
                    break;
                case BIT:
                    e = new Const(!t.text.isEmpty() && t.text.indexOf('0') < 0 ? Boolean.TRUE : Boolean.FALSE);
                    break;
                case IDENT: {
                    Name n = new Name();
                    n.name = t.text;
                    if (sc.peek().is("(")) {
                        sc.next();
                        n.args = new ArrayList<>();
                        if (sc.peek().is(")")) {
                            sc.next();
                        } else {
                            do n.args.add(expr()); while (sc.next().is(","));
                        }
                    }
                    e = n;
                    break;
                }
                default:
                    if (t.is("(")) {
                        e = expr();
                        sc.expect(")");
                        break;
                    }
                    throw sc.err(t.line, "expected a value in a preprocessor expression but found " + t);
            }
            e.line = t.line;
            return e;
        }
    }

    // ------------------------------------------------------------------ interpreting

    static final class PVar {
        final char type;
        Object val;
        boolean active;

        PVar(char type) {
            this.type = type;
            val = type == 'F' ? (Object) 0L : "";
        }
    }

    static final class Frame {
        final ProcDef proc;
        final Map<String, PVar> locals = new HashMap<>();
        final Set<String> set = new HashSet<>();

        Frame(ProcDef proc) {
            this.proc = proc;
        }
    }

    /** %GO TO: caught by the statement list that has the label */
    private static final class GoSig extends RuntimeException {
        final String label;
        final String file;
        final int line;

        GoSig(String label, String file, int line) {
            super(null, null, false, false);
            this.label = label;
            this.file = file;
            this.line = line;
        }
    }

    /** %LEAVE or %ITERATE on its way to the %DO group it names (or the innermost one) */
    private static final class LeaveSig extends RuntimeException {
        final Leave stmt;
        final String file;

        LeaveSig(Leave stmt, String file) {
            super(null, null, false, false);
            this.stmt = stmt;
            this.file = file;
        }

        boolean forGroup(Do d) {
            return stmt.label == null || d.labels != null && d.labels.contains(stmt.label);
        }
    }

    private CompileError noGroup(LeaveSig l) {
        String w = l.stmt.iterate ? "%ITERATE" : "%LEAVE";
        return err(l.file, l.stmt.line, l.stmt.label == null ? w + " outside a %DO group"
                : w + " " + l.stmt.label + ": there is no %DO group labelled " + l.stmt.label + " around it");
    }

    /** a %DO group: once, or as a loop; %ITERATE ends this time through, %LEAVE the group */
    private void runDo(Do d, String file, Runnable once) {
        Runnable body = () -> {
            try {
                once.run();
            } catch (LeaveSig l) {
                if (!l.stmt.iterate || !l.forGroup(d)) throw l;
            }
        };
        try {
            if (d.var == null && d.whileCond == null) body.run();
            else loop(d, file, body);
        } catch (LeaveSig l) {
            if (!l.forGroup(d)) throw l;
            // %ITERATE of a group that is not a loop ends it, as %LEAVE does
        }
    }

    /** the unit of the %WHEN that matches, or the %OTHERWISE unit (null: none) */
    private Stmt chosen(Select sel, String file) {
        Object subj = sel.subject == null ? null : eval(sel.subject, file);
        for (int i = 0; i < sel.whens.size(); i++) {
            for (Expr e : sel.whens.get(i)) {
                boolean hit;
                if (sel.subject == null) {
                    hit = truth(eval(e, file));
                } else {
                    Op eq = new Op();
                    eq.op = "=";
                    eq.a = new Const(subj);
                    eq.b = e;
                    eq.line = e.line;
                    hit = truth(eval(eq, file));
                }
                if (hit) return sel.units.get(i);
            }
        }
        if (sel.otherwise == null) throw err(file, sel.line, "no %WHEN of the %SELECT is true, and it has no %OTHERWISE");
        return sel.otherwise;
    }

    private static int labelIndex(List<Stmt> body, String label) {
        for (int i = 0; i < body.size(); i++) if (body.get(i).labels != null && body.get(i).labels.contains(label)) return i;
        return -1;
    }

    /** run a statement list; a %GO TO one of its labels continues there */
    private void execList(List<Stmt> body, java.util.function.Consumer<Stmt> ex) {
        int i = 0;
        while (true) {
            try {
                for (; i < body.size(); i++) ex.accept(body.get(i));
                return;
            } catch (GoSig g) {
                int k = labelIndex(body, g.label);
                if (k < 0) throw g;
                i = k;
            }
        }
    }

    private CompileError noLabel(GoSig g) {
        return err(g.file, g.line, "%GO TO " + g.label + ": there is no label " + g.label
                + " in the statements that contain the %GO TO (a %GO TO cannot go into a %DO group or another procedure)");
    }

    private static final class ReturnSignal extends RuntimeException {
        final Object value;

        ReturnSignal(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    private CompileError err(String file, int line, String msg) {
        return new CompileError(file, line, msg);
    }

    private void tick(String file, int line) {
        if (++steps > 20_000_000) throw err(file, line, "the preprocessor ran for too long (an endless %DO loop?)");
    }

    /** run open code of the source s */
    private void runOpen(List<Stmt> body, Src s) {
        for (Stmt st : body) if (st instanceof ProcDef) define((ProcDef) st); // procedures can be used anywhere
        try {
            execList(body, st -> execOpen(st, s));
        } catch (GoSig g) {
            throw noLabel(g);
        } catch (LeaveSig l) {
            throw noGroup(l);
        }
    }

    private void define(ProcDef p) {
        procs.put(p.name, p);
        activeProcs.add(p.name);
    }

    private void execOpen(Stmt st, Src s) {
        tick(s.name, st.line);
        if (st instanceof Text) {
            expand(((Text) st).text, s.name, st.line, true, 0, null);
            return;
        }
        newlines(st.nl, s.name, st.line);
        if (st instanceof If) {
            If f = (If) st;
            boolean c = truth(eval(f.cond, s.name));
            for (Stmt x : c ? f.then : f.els == null ? List.<Stmt>of() : f.els) execOpen(x, s);
            if (c || f.els == null) return;
        } else if (st instanceof Goto) {
            throw new GoSig(((Goto) st).label, s.name, st.line);
        } else if (st instanceof Do) {
            Do d = (Do) st;
            runDo(d, s.name, () -> execList(d.body, x -> execOpen(x, s)));
        } else if (st instanceof Select) {
            execOpen(chosen((Select) st, s.name), s);
        } else if (st instanceof Include) {
            for (String[] spec : ((Include) st).specs) include(spec, ((Include) st).once, s, st.line);
        } else if (st instanceof ProcDef) {
            define((ProcDef) st);
        } else {
            exec(st, s.name);
        }
    }

    /** statements other than text, %IF, %DO and %INCLUDE (open code and procedures) */
    private void exec(Stmt st, String file) {
        tick(file, st.line);
        if (st instanceof Nop) return;
        if (st instanceof Decl) {
            for (String n : ((Decl) st).names) {
                char ty = n.charAt(0);
                String name = n.substring(1);
                if (ty == 'E') {
                    if (frame == null) activeProcs.add(name);
                    continue;
                }
                PVar v = new PVar(ty);
                v.active = true;
                if (frame != null) {
                    PVar old = frame.locals.get(name);
                    if (old != null && frame.proc.params.contains(name)) {
                        // a parameter: keep the argument, converted to the declared type
                        v.val = convert(old.val, ty, file, st.line, name);
                    }
                    frame.locals.put(name, v);
                } else {
                    PVar old = globals.get(name);
                    if (old != null && old.type == ty) continue; // declared again: keep the value
                    globals.put(name, v);
                }
            }
        } else if (st instanceof Assign) {
            Assign a = (Assign) st;
            Object val = eval(a.value, file);
            PVar v = lookup(a.name);
            if (v == null) {
                if (procs.containsKey(a.name)) throw err(file, st.line, a.name + " is a preprocessor procedure: it cannot be assigned to");
                char ty = val instanceof String ? 'C' : 'F';
                v = new PVar(ty);
                v.active = true;
                (frame != null ? frame.locals : globals).put(a.name, v);
                result.warnings.add(file + ":" + st.line + ": warning: " + a.name + " is not declared with %DECLARE;"
                        + " it is taken to be " + (ty == 'C' ? "CHARACTER" : "FIXED"));
            }
            v.val = convert(val, v.type, file, st.line, a.name);
        } else if (st instanceof If) {
            If f = (If) st;
            boolean c = truth(eval(f.cond, file));
            for (Stmt x : c ? f.then : f.els == null ? List.<Stmt>of() : f.els) exec(x, file);
        } else if (st instanceof Do) {
            Do d = (Do) st;
            runDo(d, file, () -> execList(d.body, x -> exec(x, file)));
        } else if (st instanceof Select) {
            exec(chosen((Select) st, file), file);
        } else if (st instanceof Leave) {
            throw new LeaveSig((Leave) st, file);
        } else if (st instanceof Goto) {
            throw new GoSig(((Goto) st).label, file, st.line);
        } else if (st instanceof Activate) {
            Activate a = (Activate) st;
            for (String n : a.names) {
                PVar v = lookup(n);
                if (v != null) {
                    v.active = a.on;
                } else if (procs.containsKey(n)) {
                    if (a.on) activeProcs.add(n);
                    else activeProcs.remove(n);
                } else if (a.on) {
                    throw err(file, st.line, "%ACTIVATE " + n + ": " + n + " is not a preprocessor variable or procedure");
                }
            }
        } else if (st instanceof Note) {
            Note n = (Note) st;
            String msg = str(eval(n.msg, file));
            long code = n.code == null ? 0 : num(eval(n.code, file), file, st.line);
            if (code >= 8) throw err(file, st.line, msg);
            result.warnings.add(file + ": " + (code >= 4 ? "warning" : "note") + ": line " + st.line + ": " + msg);
        } else if (st instanceof Return) {
            if (frame == null) throw err(file, st.line, "RETURN outside a preprocessor procedure");
            throw new ReturnSignal(((Return) st).value == null ? "" : eval(((Return) st).value, file));
        } else if (st instanceof ProcDef) {
            throw err(file, st.line, "a preprocessor procedure cannot be defined inside another");
        } else if (st instanceof Text || st instanceof Include) {
            throw err(file, st.line, "source text and %INCLUDE cannot be used in a preprocessor procedure");
        }
    }

    private void loop(Do d, String file, Runnable body) {
        if (d.whileCond != null) {
            while (truth(eval(d.whileCond, file))) {
                tick(file, d.line);
                body.run();
            }
            return;
        }
        PVar v = lookup(d.var);
        if (v == null) {
            v = new PVar('F');
            v.active = true;
            (frame != null ? frame.locals : globals).put(d.var, v);
        }
        if (v.type != 'F') throw err(file, d.line, "the control variable " + d.var + " of a preprocessor DO must be FIXED");
        long from = num(eval(d.from, file), file, d.line);
        long to = num(eval(d.to, file), file, d.line);
        long by = d.by == null ? 1 : num(eval(d.by, file), file, d.line);
        if (by == 0) throw err(file, d.line, "BY 0 in a preprocessor DO would never end");
        v.val = from;
        while (by > 0 ? (long) v.val <= to : (long) v.val >= to) {
            tick(file, d.line);
            body.run();
            v.val = (long) v.val + by;
        }
    }

    private PVar lookup(String name) {
        if (frame != null) {
            PVar v = frame.locals.get(name);
            if (v != null) return v;
        }
        return globals.get(name);
    }

    // ------------------------------------------------------------------ %INCLUDE

    private void include(String[] spec, boolean once, Src from, int line) {
        String dd = spec[0], member = spec[1];
        boolean literal = spec[2].equals("'");
        List<Path> dirs = new ArrayList<>();
        if (dd != null) {
            String env = System.getenv("DD_" + dd.toUpperCase(Locale.ROOT));
            if (env != null) for (String d : env.split(java.io.File.pathSeparator)) if (!d.isEmpty()) dirs.add(Paths.get(d));
        }
        if (from.dir != null) dirs.add(from.dir);
        dirs.addAll(includeDirs);
        if (from.dir == null && includeDirs.isEmpty()) dirs.add(Paths.get(""));
        List<String> names = new ArrayList<>();
        if (literal || member.contains(".")) {
            names.add(member);
        }
        // a name without an extension, quoted or not: with the extensions include files have
        if (!literal || !member.contains(".") && !member.contains("/") && !member.contains("\\")) {
            for (String base : new String[] {member, member.toLowerCase(Locale.ROOT), member.toUpperCase(Locale.ROOT)})
                for (String ext : new String[] {".inc", ".cpy", ".mac", ".pli", ".pl1", ".INC", ".CPY", ".PLI"})
                    if (!names.contains(base + ext)) names.add(base + ext);
        }
        Path found = null;
        Path asGiven = Paths.get(member);
        if (literal && asGiven.isAbsolute()) {
            if (Files.isRegularFile(asGiven)) found = asGiven;
        } else {
            search:
            for (Path d : dirs) {
                for (String n : names) {
                    Path p = d.resolve(n);
                    if (Files.isRegularFile(p)) {
                        found = p;
                        break search;
                    }
                }
            }
            // as on Windows, DOS and z/OS: a file whose name differs only in case ('diomod.dcl' for DIOMOD.DCL)
            if (found == null) found = ignoringCase(dirs, names);
        }
        String what = (dd != null ? dd + "(" + member + ")" : literal ? "'" + member + "'" : member);
        // the include files that come with plic (such as PLIDB), when no directory has one of that name
        String builtin = null, builtinName = null;
        if (found == null && !asGiven.isAbsolute()) {
            for (String n : names) {
                String r = builtinInclude(n);
                if (r != null) {
                    builtin = r;
                    builtinName = n;
                    break;
                }
            }
        }
        if (found == null && builtin == null) {
            StringBuilder where = new StringBuilder();
            for (int i = 0; i < dirs.size(); i++) {
                if (i > 0) where.append(i == dirs.size() - 1 ? " or " : ", ");
                String ds = Linker.display(dirs.get(i));
                where.append(ds.equals(".") ? "the current directory" : ds);
            }
            String tried = member.contains(".") ? member
                    : literal ? member + " (or " + member + ".inc, .cpy, .mac, .pli)"
                    : member.toLowerCase(Locale.ROOT) + ".inc (or .cpy, .mac, .pli)";
            throw err(from.name, line, "%INCLUDE " + what + ": no file " + tried + " in " + where);
        }
        Path real;
        if (builtin != null) {
            real = Paths.get("plic.jar!", "pli", "include", builtinName);
        } else {
            try {
                real = found.toRealPath();
            } catch (IOException e) {
                real = found.toAbsolutePath().normalize();
            }
        }
        if (once && included.contains(real)) return;
        if (includeStack.contains(real))
            throw err(from.name, line, "%INCLUDE " + what + ": " + found.getFileName() + " includes itself");
        if (includeStack.size() >= 50) throw err(from.name, line, "%INCLUDE nested more than 50 deep");
        included.add(real);
        String text;
        if (builtin != null) {
            text = builtin;
        } else {
            try {
                text = Linker.readSource(found);
                if (charset48) text = Charset48.convert(text);
            } catch (IOException e) {
                throw err(from.name, line, "%INCLUDE " + what + ": cannot read " + found + ": " + Linker.why(e));
            }
        }
        if (!text.isEmpty() && !text.endsWith("\n")) text += "\n";
        Src s = builtin != null ? new Src(text, builtinName, null)
                : new Src(text, found.getFileName().toString(), found.toAbsolutePath().getParent());
        includeStack.add(real);
        try {
            List<Stmt> body = new OpenParser(s).parseAll();
            runOpen(body, s);
        } finally {
            includeStack.remove(includeStack.size() - 1);
        }
    }

    /** the first file in dirs whose name is one of names, ignoring case (names in a subdirectory: its last part) */
    private static Path ignoringCase(List<Path> dirs, List<String> names) {
        for (Path d : dirs) {
            for (String n : names) {
                Path rel = Paths.get(n);
                Path dir = rel.getParent() == null ? d : d.resolve(rel.getParent());
                String last = rel.getFileName().toString();
                try (java.util.stream.Stream<Path> files = Files.list(dir)) {
                    java.util.Optional<Path> m = files.filter(f -> f.getFileName().toString().equalsIgnoreCase(last)
                            && Files.isRegularFile(f)).sorted().findFirst();
                    if (m.isPresent()) return m.get();
                } catch (IOException | RuntimeException e) {
                    // not a directory, or not readable: the next one
                }
            }
        }
        return null;
    }

    /** the text of an include file that comes with plic (in plic.jar, pli/include/), or null */
    static String builtinInclude(String name) {
        if (!name.equals(name.toLowerCase(Locale.ROOT)) || name.contains("/") || name.contains("\\")) return null;
        try (java.io.InputStream in = Preprocessor.class.getResourceAsStream("/pli/include/" + name)) {
            return in == null ? null : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ replacement in source text

    /**
     * Emit source text, replacing active preprocessor names. advance: text is source text (its newlines
     * are source lines); otherwise it is replacement text, all of it at line.
     * collect: when not null, the result goes there instead of the output.
     */
    private void expand(String text, String file, int line, boolean advance, int depth, StringBuilder collect) {
        if (activeProcs.isEmpty() && !anyActive()) {
            emit(text, file, line, advance, collect);
            return;
        }
        int n = text.length(), i = 0, runStart = 0, runLine = line;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\n') {
                i++;
                if (advance) line++;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int e = text.indexOf("*/", i + 2);
                e = e < 0 ? n : e + 2;
                for (int k = i; k < e; k++) if (text.charAt(k) == '\n' && advance) line++;
                i = e;
            } else if (c == '\'' || c == '"') {
                i++;
                while (i < n) {
                    char d = text.charAt(i);
                    if (d == '\n' && advance) line++;
                    i++;
                    if (d == c) {
                        if (i < n && text.charAt(i) == c) {
                            i++;
                            continue;
                        }
                        break;
                    }
                }
                while (i < n && Lexer.identPart(text.charAt(i))) i++; // B, X suffixes
            } else if (Character.isDigit(c)) {
                while (i < n && (Lexer.identPart(text.charAt(i)) || text.charAt(i) == '.')) i++;
            } else if (Lexer.identStart(c)) {
                int s = i;
                while (i < n && Lexer.identPart(text.charAt(i))) i++;
                String name = text.substring(s, i).toUpperCase(Locale.ROOT);
                PVar v = lookup(name);
                boolean isProc = (v == null || !v.active) && activeProcs.contains(name) && procs.containsKey(name);
                if ((v == null || !v.active) && !isProc) continue;
                if (depth > 100) throw err(file, line, "replacing " + name + " does not end (its value contains " + name + " again?)");
                emit(text.substring(runStart, s), file, runLine, advance, collect);
                int nameLine = line;
                String value;
                if (isProc) {
                    ProcDef p = procs.get(name);
                    List<String> args = new ArrayList<>();
                    int j = i;
                    int jl = line;
                    while (j < n && Character.isWhitespace(text.charAt(j))) {
                        if (text.charAt(j) == '\n' && advance) jl++;
                        j++;
                    }
                    if (j < n && text.charAt(j) == '(') {
                        int[] endLine = {jl};
                        int close = args(text, j, args, endLine, advance, file);
                        i = close + 1;
                        line = endLine[0];
                        List<Object> vals = new ArrayList<>();
                        for (String a : args) {
                            StringBuilder sb = new StringBuilder();
                            expand(a, file, nameLine, false, depth + 1, sb);
                            vals.add(sb.toString().trim());
                        }
                        value = str(call(p, vals, file, nameLine, true));
                    } else {
                        value = str(call(p, new ArrayList<>(), file, nameLine, true));
                    }
                } else {
                    value = str(v.val);
                }
                expand(value, file, nameLine, false, depth + 1, collect);
                runStart = i;
                runLine = line;
            } else {
                i++;
            }
        }
        emit(text.substring(runStart), file, runLine, advance, collect);
    }

    private boolean anyActive() {
        for (PVar v : globals.values()) if (v.active) return true;
        if (frame != null) for (PVar v : frame.locals.values()) if (v.active) return true;
        return false;
    }

    private void emit(String s, String file, int line, boolean advance, StringBuilder collect) {
        if (collect != null) collect.append(s);
        else put(s, file, line, advance);
    }

    /** the arguments of a procedure invoked in source text: text at open (a "(") to the matching ")" */
    private int args(String text, int open, List<String> args, int[] line, boolean advance, String file) {
        int depth = 0, start = open + 1, n = text.length();
        for (int i = open; i < n; i++) {
            char c = text.charAt(i);
            if (c == '\n' && advance) line[0]++;
            if (c == '\'' || c == '"') {
                for (i++; i < n; i++) {
                    if (text.charAt(i) == '\n' && advance) line[0]++;
                    if (text.charAt(i) == c) {
                        if (i + 1 < n && text.charAt(i + 1) == c) i++;
                        else break;
                    }
                }
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int e = text.indexOf("*/", i + 2);
                i = e < 0 ? n : e + 1;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (--depth == 0) {
                    String a = text.substring(start, i);
                    if (!(args.isEmpty() && a.trim().isEmpty())) args.add(a);
                    return i;
                }
            } else if (c == ',' && depth == 1) {
                args.add(text.substring(start, i));
                start = i + 1;
            }
        }
        throw err(file, line[0], "missing ')' after the arguments of a preprocessor procedure");
    }

    // ------------------------------------------------------------------ procedures and expressions

    private Object call(ProcDef p, List<Object> args, String file, int line, boolean fromText) {
        if (args.size() > p.params.size())
            throw err(file, line, "preprocessor procedure " + p.name + " has " + p.params.size() + " parameter"
                    + (p.params.size() == 1 ? "" : "s") + ", but is given " + args.size() + " arguments");
        Frame f = new Frame(p);
        for (int i = 0; i < p.params.size(); i++) {
            PVar v = new PVar('C');
            if (i < args.size()) {
                v.val = args.get(i) instanceof Boolean ? str(args.get(i)) : args.get(i);
                f.set.add(p.params.get(i));
            }
            f.locals.put(p.params.get(i), v);
        }
        Frame saved = frame;
        frame = f;
        Object result = "";
        try {
            execList(p.body, x -> exec(x, p.file));
        } catch (ReturnSignal r) {
            result = r.value;
        } catch (GoSig g) {
            throw noLabel(g);
        } catch (LeaveSig l) {
            throw noGroup(l);
        } finally {
            frame = saved;
        }
        return convert(result, p.returns, p.file, p.line, "the RETURNS value of " + p.name);
    }

    private Object eval(Expr e, String file) {
        if (e instanceof Const) return ((Const) e).v;
        if (e instanceof Name) {
            Name n = (Name) e;
            if (n.args == null) {
                PVar v = lookup(n.name);
                if (v != null) return v.val;
            }
            ProcDef p = procs.get(n.name);
            if (p != null) {
                List<Object> vals = new ArrayList<>();
                if (n.args != null) for (Expr a : n.args) vals.add(eval(a, file));
                return call(p, vals, file, e.line, false);
            }
            return builtin(n, file);
        }
        Op o = (Op) e;
        if (o.b == null) {
            Object a = eval(o.a, file);
            switch (o.op) {
                case "-": return -num(a, file, e.line);
                case "+": return num(a, file, e.line);
                default: return !truth(a);
            }
        }
        if (o.op.equals("&")) return truth(eval(o.a, file)) && truth(eval(o.b, file));
        if (o.op.equals("|")) return truth(eval(o.a, file)) || truth(eval(o.b, file));
        Object a = eval(o.a, file), b = eval(o.b, file);
        switch (o.op) {
            case "||": return str(a) + str(b);
            case "+": return num(a, file, e.line) + num(b, file, e.line);
            case "-": return num(a, file, e.line) - num(b, file, e.line);
            case "*": return num(a, file, e.line) * num(b, file, e.line);
            case "/": {
                long d = num(b, file, e.line);
                if (d == 0) throw err(file, e.line, "division by zero in a preprocessor expression");
                return num(a, file, e.line) / d;
            }
            case "**": {
                long base = num(a, file, e.line), x = num(b, file, e.line), r = 1;
                for (long i = 0; i < x; i++) r *= base;
                return r;
            }
            default: {
                int c = compare(a, b);
                switch (o.op) {
                    case "=": return c == 0;
                    case "^=": return c != 0;
                    case "<": case "^>": return o.op.equals("<") ? c < 0 : c <= 0;
                    case ">": case "^<": return o.op.equals(">") ? c > 0 : c >= 0;
                    case "<=": return c <= 0;
                    case ">=": return c >= 0;
                    default: throw err(file, e.line, "unknown operator " + o.op);
                }
            }
        }
    }

    private Object builtin(Name n, String file) {
        List<Object> a = new ArrayList<>();
        if (n.args != null) for (Expr x : n.args) a.add(eval(x, file));
        int line = n.line;
        switch (n.name) {
            case "LENGTH": need(n, 1, 1, file); return (long) str(a.get(0)).length();
            case "SUBSTR": {
                need(n, 2, 3, file);
                String s = str(a.get(0));
                long i = num(a.get(1), file, line);
                long len = a.size() > 2 ? num(a.get(2), file, line) : s.length() - i + 1;
                if (i < 1 || len < 0 || i - 1 + len > s.length())
                    throw err(file, line, "SUBSTR('" + s + "', " + i + ", " + len + ") is outside the string");
                return s.substring((int) i - 1, (int) (i - 1 + len));
            }
            case "INDEX": need(n, 2, 2, file); return (long) str(a.get(0)).indexOf(str(a.get(1))) + 1;
            case "TRIM": need(n, 1, 1, file); return str(a.get(0)).trim();
            case "UPPERCASE": need(n, 1, 1, file); return str(a.get(0)).toUpperCase(Locale.ROOT);
            case "LOWERCASE": need(n, 1, 1, file); return str(a.get(0)).toLowerCase(Locale.ROOT);
            case "COPY": case "REPEAT": {
                need(n, 2, 2, file);
                long k = num(a.get(1), file, line) + (n.name.equals("REPEAT") ? 1 : 0);
                StringBuilder sb = new StringBuilder();
                for (long i = 0; i < k; i++) sb.append(str(a.get(0)));
                return sb.toString();
            }
            case "QUOTE": need(n, 1, 1, file); return "'" + str(a.get(0)).replace("'", "''") + "'";
            case "MAX": case "MIN": {
                need(n, 1, 99, file);
                long r = num(a.get(0), file, line);
                for (Object x : a) r = n.name.equals("MAX") ? Math.max(r, num(x, file, line)) : Math.min(r, num(x, file, line));
                return r;
            }
            case "ABS": need(n, 1, 1, file); return Math.abs(num(a.get(0), file, line));
            case "MOD": {
                need(n, 2, 2, file);
                long y = num(a.get(1), file, line);
                if (y == 0) throw err(file, line, "MOD(x, 0) in a preprocessor expression");
                return Math.floorMod(num(a.get(0), file, line), y);
            }
            case "COUNTER": need(n, 0, 0, file); return String.format("%05d", ++counter);
            case "COMPILETIME": need(n, 0, 0, file);
                return new SimpleDateFormat("dd MMM yy HH.mm.ss", Locale.ENGLISH).format(now).toUpperCase(Locale.ROOT);
            case "COMPILEDATE": need(n, 0, 0, file); return new SimpleDateFormat("yyyyMMddHHmmssSSS").format(now);
            // the compiler and its version, laid out as IBM's: the version starts in column 15
            case "SYSVERSION": need(n, 0, 0, file); return "PL/I for JVM  V" + Main.VERSION + " plic";
            case "PARMSET": {
                if (frame == null) throw err(file, line, "PARMSET can only be used in a preprocessor procedure");
                if (n.args == null || n.args.size() != 1 || !(n.args.get(0) instanceof Name))
                    throw err(file, line, "PARMSET needs one parameter name");
                String p = ((Name) n.args.get(0)).name;
                if (!frame.proc.params.contains(p)) throw err(file, line, p + " is not a parameter of " + frame.proc.name);
                return frame.set.contains(p);
            }
            default:
                throw err(file, line, n.name + " is not a preprocessor variable, procedure or built-in function"
                        + " (declare it with %DECLARE " + n.name + " FIXED; or CHARACTER;)");
        }
    }

    private void need(Name n, int min, int max, String file) {
        int k = n.args == null ? 0 : n.args.size();
        if (k < min || k > max)
            throw err(file, n.line, n.name + " needs " + (min == max ? String.valueOf(min) : min + " to " + max) + " argument"
                    + (max == 1 ? "" : "s"));
    }

    // ------------------------------------------------------------------ values

    private static boolean isInteger(String s) {
        return s.trim().matches("[+-]?\\d{1,18}");
    }

    static String str(Object v) {
        if (v instanceof Boolean) return (Boolean) v ? "1" : "0";
        return String.valueOf(v);
    }

    private long num(Object v, String file, int line) {
        if (v instanceof Long) return (Long) v;
        if (v instanceof Boolean) return (Boolean) v ? 1 : 0;
        String s = ((String) v).trim();
        if (isInteger(s)) return Long.parseLong(s.startsWith("+") ? s.substring(1) : s);
        throw err(file, line, "the preprocessor cannot convert '" + v + "' to FIXED");
    }

    private static boolean truth(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Long) return (Long) v != 0;
        String s = (String) v;
        if (s.isEmpty()) return false;
        if (s.matches("[01]+")) return s.indexOf('1') >= 0;
        return !s.trim().isEmpty();
    }

    private static int compare(Object a, Object b) {
        boolean na = !(a instanceof String) || isInteger((String) a);
        boolean nb = !(b instanceof String) || isInteger((String) b);
        if (na && nb && !(a instanceof String && b instanceof String)) {
            return Long.compare(asLong(a), asLong(b));
        }
        String x = str(a), y = str(b);
        int len = Math.max(x.length(), y.length());
        return pad(x, len).compareTo(pad(y, len));
    }

    private static long asLong(Object v) {
        if (v instanceof Long) return (Long) v;
        if (v instanceof Boolean) return (Boolean) v ? 1 : 0;
        String s = ((String) v).trim();
        return Long.parseLong(s.startsWith("+") ? s.substring(1) : s);
    }

    private static String pad(String s, int n) {
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < n) sb.append(' ');
        return sb.toString();
    }

    private Object convert(Object v, char type, String file, int line, String what) {
        if (type == 'F') {
            if (v instanceof String && !isInteger((String) v))
                throw err(file, line, "the preprocessor cannot convert '" + v + "' to FIXED for " + what);
            return num(v, file, line);
        }
        return str(v);
    }
}
