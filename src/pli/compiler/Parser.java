package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Lexer.T;
import pli.compiler.Lexer.Token;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Recursive-descent parser for the supported PL/I subset. */
final class Parser {
    private final List<Token> toks;
    private int p = 0;

    Parser(List<Token> toks) {
        this.toks = toks;
    }

    // ------------------------------------------------------------- EXEC SQL

    private final SqlTranslator sql = new SqlTranslator();
    /** an EXEC SQL statement has been seen in the outermost procedure being parsed */
    private boolean sqlUsed;

    /** EXEC SQL ...;: the PL/I statement the translator makes of it */
    private Stmt parseExec() {
        Token t = next();
        String[] kv = t.text.split("\n", 2);
        if (!kv[0].equals("SQL"))
            throw new CompileError(t.line, "EXEC " + kv[0] + " is not supported by this compiler (EXEC SQL is)");
        String code = sql.translate(kv[1], t.line);
        sqlUsed = true;
        Parser sub = new Parser(new Lexer(code, t.line).run());
        Stmt st = sub.parseStatement();
        if (sub.peek().type != T.EOF) throw new CompileError(t.line, "internal: EXEC SQL made more than one statement");
        if (st instanceof DeclStmt) sql.noteDecl((DeclStmt) st);
        return st;
    }

    /** the declarations of the PLISQL$ entries that EXEC SQL calls (pli/include/plisql.inc), for procedure ps */
    private static List<Stmt> sqlDecls(int line) {
        String text;
        try (java.io.InputStream in = Parser.class.getResourceAsStream("/pli/include/plisql.inc")) {
            if (in == null) throw new CompileError(line, "internal: pli/include/plisql.inc is missing");
            text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new CompileError(line, "internal: cannot read pli/include/plisql.inc: " + e.getMessage());
        }
        Parser sub = new Parser(new Lexer(text.replace('\n', ' ').replace('\r', ' '), line).run());
        List<Stmt> out = new ArrayList<>();
        while (sub.peek().type != T.EOF) out.add(sub.parseStatement());
        return out;
    }

    // ------------------------------------------------------------- utilities

    private Token peek() { return toks.get(p); }

    private Token peek(int k) { return toks.get(Math.min(p + k, toks.size() - 1)); }

    private Token next() { return toks.get(p++); }

    private boolean at(String s) { return peek().is(s); }

    private boolean accept(String s) {
        if (at(s)) {
            p++;
            return true;
        }
        return false;
    }

    private Token expect(String s) {
        if (!at(s)) throw err("expected '" + s + "' but found " + peek());
        return next();
    }

    private String expectIdent(String what) {
        Token t = peek();
        if (t.type != T.IDENT) throw err("expected " + what + " but found " + t);
        p++;
        return t.text;
    }

    private CompileError err(String msg) {
        return new CompileError(peek().line, msg);
    }

    private boolean atKw(String... kws) {
        Token t = peek();
        if (t.type != T.IDENT) return false;
        for (String k : kws) if (t.text.equals(k)) return true;
        return false;
    }

    private int expectInt(String what) {
        boolean neg = accept("-");
        Token t = peek();
        if (t.type != T.NUMBER || !t.text.matches("\\d+")) throw err("expected an integer " + what + " but found " + t);
        p++;
        long v = Long.parseLong(t.text);
        if (v > Integer.MAX_VALUE) throw err(what + " is too large");
        return (int) (neg ? -v : v);
    }

    // --------------------------------------------------------------- program

    /** the warnings found while parsing (they go to the program) */
    private final List<String> warnings = new ArrayList<>();

    Program parseProgram() {
        Program prog = new Program();
        while (peek().type != T.EOF) {
            if (peek().type == T.IDENT && peek(1).is(":") && peek(2).is("PACKAGE")) {
                parsePackage(prog);
                continue;
            }
            sqlUsed = false;
            Stmt s = parseStatement();
            if (s instanceof ProcStmt) prog.procs.add((ProcStmt) s);
            else throw new CompileError(s.line, "only PROCEDUREs may appear at the outermost level");
            if (sqlUsed) ((ProcStmt) s).body.addAll(0, sqlDecls(s.line));
        }
        if (prog.procs.isEmpty()) throw new CompileError(1, "no procedure found");
        prog.warnings.addAll(warnings);
        return prog;
    }

    /**
     * name: PACKAGE [EXPORTS(...)] [OPTIONS(...)] [RESERVES(...)]; declarations and procedures END name;
     * Each procedure becomes an outermost procedure; each declaration of the package is given to every
     * procedure (that does not declare the name itself) as STATIC EXTERNAL, so they all share it.
     */
    private void parsePackage(Program prog) {
        String pkg = next().text;
        prog.packageName = pkg;
        int line = next().line;
        next(); // PACKAGE
        while (!at(";")) {
            Token t = next();
            if (t.type != T.IDENT || !(t.is("EXPORTS") || t.is("OPTIONS") || t.is("RESERVES")))
                throw err("unexpected " + t + " in the PACKAGE statement (expected EXPORTS, OPTIONS or RESERVES)");
            if (accept("(")) {
                int depth = 1;
                while (depth > 0) {
                    Token x = next();
                    if (x.type == T.EOF) throw err("missing ) in the PACKAGE statement");
                    if (x.is("(")) depth++;
                    else if (x.is(")")) depth--;
                }
            }
        }
        expect(";");
        List<Integer> declStarts = new ArrayList<>();
        List<ProcStmt> procs = new ArrayList<>();
        sqlUsed = false;
        while (true) {
            if (peek().type == T.EOF) {
                prog.warnings.add("line " + line + ": PACKAGE " + pkg + " has no END; one is assumed at the end of the source");
                break;
            }
            if (at("END") && (peek(1).is(";") || peek(1).type == T.IDENT && peek(2).is(";"))) {
                next();
                if (peek().type == T.IDENT) {
                    Token n = next();
                    if (!n.text.equals(pkg)) throw err("END " + n.text + " does not match PACKAGE " + pkg);
                }
                expect(";");
                break;
            }
            int start = p;
            Stmt s = parseStatement();
            if (s instanceof ProcStmt) procs.add((ProcStmt) s);
            else if (s instanceof DeclStmt || s instanceof DefaultStmt || s instanceof DefineStmt) declStarts.add(start);
            else if (!(s instanceof NullStmt))
                throw new CompileError(s.line, "only declarations and procedures can be in PACKAGE " + pkg);
        }
        if (procs.isEmpty()) throw new CompileError(line, "PACKAGE " + pkg + " has no procedures");
        int end = p;
        for (ProcStmt ps : procs) {
            Set<String> own = new HashSet<>(ps.params);
            for (Stmt x : ps.body)
                if (x instanceof DeclStmt) for (DeclItem it : ((DeclStmt) x).items) own.add(it.name);
            List<Stmt> shared = new ArrayList<>();
            for (int start : declStarts) {
                p = start;
                Stmt s = parseStatement(); // parsed again: each procedure has its own copy of the nodes
                if (s instanceof DeclStmt) {
                    DeclStmt d = (DeclStmt) s;
                    d.items.removeIf(it -> own.contains(it.name));
                    if (d.items.isEmpty()) continue;
                    for (DeclItem it : d.items) packageItem(it.attrs);
                }
                shared.add(s);
            }
            ps.body.addAll(0, shared);
            if (sqlUsed) ps.body.addAll(0, sqlDecls(ps.line));
            prog.procs.add(ps);
        }
        p = end;
    }

    /** a package-level variable: STATIC EXTERNAL (one copy, shared by the package's procedures) */
    private static void packageItem(Attrs a) {
        if (a.builtin || a.condition || a.generic != null || a.entry || a.based || a.defined != null || a.isLabel) return;
        if (!a.controlled && !a.isFile) a.isStatic = true;
        if (!a.internal) a.external = true;
    }

    private static final Set<String> ASSIGN_OPS =
            new HashSet<>(Arrays.asList("=", "+=", "-=", "*=", "/=", "||="));

    private boolean keywordStatement() {
        Token n = peek(1);
        if (n.type == T.OP && (ASSIGN_OPS.contains(n.text) || n.text.equals(",") || n.text.equals("."))) return false;
        return true;
    }

    private static final Set<String> PREFIX_CONDS = new HashSet<>(Arrays.asList(
            "SIZE", "SUBSCRIPTRANGE", "SUBRG", "STRINGRANGE", "STRG", "STRINGSIZE", "STRZ", "CONVERSION", "CONV",
            "FIXEDOVERFLOW", "FOFL", "OVERFLOW", "OFL", "UNDERFLOW", "UFL", "ZERODIVIDE", "ZDIV", "INVALIDOP", "CHECK"));

    /** a condition prefix list: (SIZE, NOFOFL, CHECK(A, B)): */
    private boolean atPrefix() {
        if (!at("(") || peek(1).type != T.IDENT) return false;
        String n = peek(1).text;
        String base = n.startsWith("NO") ? n.substring(2) : n;
        return PREFIX_CONDS.contains(base) || PREFIX_CONDS.contains(n);
    }

    Stmt parseStatement() {
        List<String> labels = new ArrayList<>();
        List<String> check = null;
        boolean noCheck = false;
        List<String> conds = new ArrayList<>();
        while (atPrefix()) {
            next();
            do {
                String n = expectIdent("condition name");
                if (n.equals("CHECK")) {
                    if (check == null) check = new ArrayList<>();
                    if (accept("(")) {
                        do {
                            Ref r = parseRef();
                            check.add(r.fullName());
                        } while (accept(","));
                        expect(")");
                    }
                } else if (n.equals("NOCHECK")) {
                    noCheck = true;
                } else {
                    boolean no = n.startsWith("NO") && !PREFIX_CONDS.contains(n);
                    String base = no ? n.substring(2) : n;
                    if (!PREFIX_CONDS.contains(base)) throw err("unknown condition " + n + " in a condition prefix");
                    conds.add((no ? "NO" : "") + normCondition(base.equals("STRZ") ? "STRINGSIZE" : base));
                }
            } while (accept(","));
            expect(")");
            expect(":");
        }
        while (true) {
            if (peek().type == T.IDENT && peek(1).is(":")) {
                labels.add(next().text);
                next();
                continue;
            }
            // a subscripted label: L(3):
            boolean neg = peek(2).is("-");
            int k = neg ? 3 : 2;
            if (peek().type == T.IDENT && peek(1).is("(") && peek(k).type == T.NUMBER && peek(k + 1).is(")") && peek(k + 2).is(":")
                    && peek(k).text.matches("[0-9]+")) {
                String n = next().text;
                next();
                if (neg) next();
                String v = next().text;
                next();
                next();
                labels.add(n + "(" + (neg ? "-" : "") + Long.parseLong(v) + ")");
                continue;
            }
            break;
        }
        int line = peek().line;
        Stmt s = parseUnlabeled(labels);
        if (s.line == 0) s.line = line;
        s.labels.addAll(labels);
        if (check != null) s.checkNames = check;
        s.noCheck = noCheck;
        if (!conds.isEmpty()) s.condPrefixes = conds;
        return s;
    }

    /** the open DO groups, SELECT groups, BEGIN blocks and procedures, innermost last: for END label */
    private final List<Group> groups = new ArrayList<>();
    /** the labels of the statement being parsed */
    private List<String> stmtLabels = List.of();

    private record Group(List<String> labels, String kind, int line) {}

    /**
     * At END [label];, in the group g: does the END belong to a group around g instead? (END label ends every
     * group up to the one with that label: g is ended too, and the END is left for the enclosing groups.)
     */
    private boolean endsOuter(Group g) {
        int k = at("END") ? 1 : 0;
        if (peek(k).type != T.IDENT || !peek(k + 1).is(";")) return false;
        String l = peek(k).text;
        if (g.labels.contains(l)) return false;
        for (int i = groups.size() - 1; i >= 0; i--) {
            Group o = groups.get(i);
            if (o == g) continue;
            if (o.labels.contains(l)) {
                warnings.add("line " + peek().line + ": END " + l + " also ends the " + g.kind + " at line " + g.line
                        + ", which has no END of its own");
                return true;
            }
        }
        warnings.add("line " + peek().line + ": END " + l + ": no group labelled " + l + " is open; this END ends the "
                + g.kind + " at line " + g.line);
        return false;
    }

    private Stmt parseUnlabeled(List<String> labels) {
        stmtLabels = labels;
        Token t = peek();
        if (t.is(";")) {
            next();
            return new NullStmt();
        }
        if (t.type == T.EOF) throw err("unexpected end of file (missing END?)");
        if (t.type == T.EXEC) return parseExec();
        if (t.type == T.OP && t.text.equals("%")) throw err("preprocessor statements (%...) are not supported");
        if (t.type == T.IDENT && keywordStatement()) {
            switch (t.text) {
                case "PROC":
                case "PROCEDURE": return parseProc(labels);
                case "DCL":
                case "DECLARE": return parseDecl();
                case "IF": return parseIf();
                case "DO": return parseDo();
                case "SELECT": return parseSelect();
                case "BEGIN": return parseBegin();
                case "CALL": return parseCall();
                case "RETURN": return parseReturn();
                case "GO":
                case "GOTO": return parseGoto();
                case "LEAVE":
                case "ITERATE": return parseLeave();
                case "STOP":
                case "EXIT": {
                    next();
                    expect(";");
                    return new StopStmt();
                }
                case "PUT": return parsePut();
                case "GET": return parseGet();
                case "ON": return parseOn();
                case "SIGNAL": return parseSignal();
                case "ASSERT":
                    if (peek(1).type == T.IDENT && ASSERT_KINDS.contains(peek(1).text)) return parseAssert();
                    break;
                case "REVERT": return parseRevert();
                case "OPEN": return parseOpen();
                case "CLOSE": return parseClose();
                case "READ":
                case "WRITE":
                case "REWRITE":
                case "DELETE": return parseRecord();
                case "DISPLAY": return parseDisplay();
                case "LOCATE": return parseRecord();
                case "END": throw err("unexpected END");
                case "ELSE": throw err("ELSE without matching IF");
                case "WHEN":
                case "OTHERWISE": throw err(t.text + " outside SELECT");
                case "ALLOCATE":
                case "ALLOC": return parseAllocate();
                case "FREE": return parseFree();
                case "WAIT": return parseWait();
                case "DELAY": return parseDelay();
                case "ATTACH": return parseAttach();
                case "DETACH": {
                    // resources of a finished thread need no explicit release here
                    next();
                    while (!at(";") && peek().type != T.EOF) next();
                    expect(";");
                    return new NullStmt();
                }
                case "DEFAULT":
                case "DFT": return parseDefault();
                case "FORMAT": return parseFormatStmt(labels);
                case "ENTRY": return parseEntryStmt(labels);
                case "DEFINE": return parseDefine();
                case "FETCH":
                case "RELEASE": return parseFetch();
                default:
                    break;
            }
        }
        return parseAssignment();
    }

    /** Statements up to and including the matching END (an END label of an enclosing group: not including it). */
    private List<Stmt> parseBody(List<String> labels, String kind, int line) {
        Group g = new Group(labels, kind, line);
        groups.add(g);
        try {
            return parseBody(g);
        } finally {
            groups.remove(groups.size() - 1);
        }
    }

    private List<Stmt> parseBody(Group g) {
        List<Stmt> body = new ArrayList<>();
        while (true) {
            Token t = peek();
            if (t.type == T.EOF)
                throw new CompileError(g.line(), "the " + g.kind() + " that starts here has no END (each DO, SELECT,"
                        + " BEGIN and PROCEDURE needs one; the file ends at line " + t.line + ")");
            int i = 0;
            while (peek(i).type == T.IDENT && peek(i + 1).is(":")) i += 2;
            if (i > 0 && peek(i).is("END") && (peek(i + 1).is(";") || (peek(i + 1).type == T.IDENT && peek(i + 2).is(";")))) {
                // a labelled END: the label is at the end of the group (GO TO it ends this iteration of a loop)
                NullStmt n = new NullStmt();
                n.line = t.line;
                for (int k = 0; k < i; k += 2) {
                    n.labels.add(next().text);
                    next();
                }
                body.add(n);
                t = peek();
            }
            if (t.is("END") && (peek(1).is(";") || (peek(1).type == T.IDENT && peek(2).is(";")))) {
                if (endsOuter(g)) return body;
                next();
                if (peek().type == T.IDENT) next();
                expect(";");
                return body;
            }
            body.add(parseStatement());
        }
    }

    // ------------------------------------------------------------ procedures

    private ProcStmt parseProc(List<String> labels) {
        ProcStmt ps = new ProcStmt();
        ps.line = peek().line;
        next();
        if (labels.isEmpty()) throw err("a PROCEDURE statement needs a label giving its name");
        ps.name = labels.get(labels.size() - 1);
        if (accept("(")) {
            if (!at(")")) {
                do {
                    ps.params.add(expectIdent("parameter name"));
                } while (accept(","));
            }
            expect(")");
        }
        while (!at(";")) {
            if (atKw("OPTIONS")) {
                next();
                expect("(");
                int depth = 1;
                while (depth > 0) {
                    Token t = next();
                    if (t.type == T.EOF) throw err("unterminated OPTIONS");
                    if (t.is("(")) depth++;
                    else if (t.is(")")) depth--;
                    else if (t.is("MAIN")) ps.main = true;
                    else if (t.is("BYVALUE") && depth == 1) ps.byValue = true;
                }
            } else if (atKw("RECURSIVE")) {
                next();
                ps.recursive = true;
            } else if (atKw("RETURNS")) {
                next();
                expect("(");
                ps.returns = new Attrs();
                ps.returns.line = peek().line;
                parseAttrs(ps.returns, true);
                expect(")");
            } else if (atKw("REORDER", "ORDER", "NONRECURSIVE", "EXTERNAL", "EXT", "CHARGRAPHIC", "NOCHARGRAPHIC")) {
                next();
            } else {
                throw err("unexpected " + peek() + " in PROCEDURE statement");
            }
        }
        expect(";");
        ps.body = parseBody(labels, "procedure " + ps.name, ps.line);
        ps.endLine = toks.get(p - 1).line;
        return ps;
    }

    // ---------------------------------------------------------- declarations

    private DeclStmt parseDecl() {
        DeclStmt d = new DeclStmt();
        next();
        List<DeclItem> flat = new ArrayList<>();
        do {
            flat.addAll(parseDeclItem());
        } while (accept(","));
        expect(";");
        // OFFSET LOCATES(attributes): a hidden BASED variable of those attributes, which LOCVAL(x) is x -> it
        java.util.Map<Attrs, String> hidden = new java.util.IdentityHashMap<>();
        for (DeclItem it : new ArrayList<>(flat)) {
            Attrs loc = it.attrs.locates;
            if (loc == null) continue;
            String hn = hidden.get(loc);
            if (hn == null) {
                hn = "LOCATES$" + (++locatesCount);
                hidden.put(loc, hn);
                DeclItem h = new DeclItem();
                h.level = 1;
                h.name = hn;
                h.line = it.line;
                Attrs ha = new Attrs();
                ha.line = it.line;
                merge(ha, loc);
                ha.based = true;
                h.attrs = ha;
                flat.add(h);
            }
            it.attrs.locatesName = hn;
        }
        d.items.addAll(buildTree(flat));
        sql.noteDecl(d);
        return d;
    }

    /** structure trees from level numbers */
    private static List<DeclItem> buildTree(List<DeclItem> flat) {
        List<DeclItem> out = new ArrayList<>();
        List<DeclItem> stack = new ArrayList<>();
        for (DeclItem it : flat) {
            if (it.level <= 1) {
                out.add(it);
                stack.clear();
                stack.add(it);
                continue;
            }
            while (!stack.isEmpty() && stack.get(stack.size() - 1).level >= it.level) stack.remove(stack.size() - 1);
            if (stack.isEmpty()) throw new CompileError(it.line, "structure member " + it.name + " has no parent level");
            stack.get(stack.size() - 1).members.add(it);
            stack.add(it);
        }
        return out;
    }

    /** unnamed declarations so far (DCL 1 *): each gets the name *n */
    private int fillers;
    /** the hidden variables of LOCATES attributes so far */
    private int locatesCount;

    private List<DeclItem> parseDeclItem() {
        int line = peek().line;
        int level = 0;
        if (peek().type == T.NUMBER) level = expectInt("level number");
        List<DeclItem> group = new ArrayList<>();
        boolean factored = false;
        if (accept("(")) {
            factored = true;
            do {
                group.addAll(parseDeclItem());
            } while (accept(","));
            expect(")");
        } else {
            DeclItem it = new DeclItem();
            if (accept("*")) {
                // DCL 1 *, 2 * CHAR(1): a filler, which has no name of its own
                it.name = "*" + (++fillers);
            } else {
                it.rawName = peek().raw;
                it.name = expectIdent("a name to declare");
            }
            it.line = line;
            group.add(it);
        }
        List<Bound> dims = null;
        if (at("(")) dims = parseBounds();
        Attrs a = new Attrs();
        a.line = line;
        parseAttrs(a, false);
        for (DeclItem it : group) {
            if (factored || it.level == 0) it.level = level;
            if (dims != null && it.dims == null) it.dims = dims;
            merge(it.attrs, a);
            if (it.attrs.dimacrossBounds != null) {
                if (it.dims != null) throw new CompileError(line, it.name + " has both dimensions and DIMACROSS(...) bounds");
                it.dims = it.attrs.dimacrossBounds;
            }
        }
        return group;
    }

    static void merge(Attrs into, Attrs from) {
        if (into.scale == null) into.scale = from.scale;
        if (into.base == null) into.base = from.base;
        if (into.prec == null) {
            into.prec = from.prec;
            into.frac = from.frac;
        }
        if (!into.isChar && !into.isBit) {
            into.isChar = from.isChar;
            into.isBit = from.isBit;
            into.strLen = from.strLen;
            into.starLen = from.starLen;
            into.strLenExpr = from.strLenExpr;
            into.strLenRefer = from.strLenRefer;
            into.noLen = from.noLen;
        }
        into.varying |= from.varying;
        into.complex |= from.complex;
        into.isStatic |= from.isStatic;
        into.builtin |= from.builtin;
        into.condition |= from.condition;
        into.unsigned |= from.unsigned;
        into.optional |= from.optional;
        into.dimacross |= from.dimacross;
        if (into.dimacrossBounds == null) into.dimacrossBounds = from.dimacrossBounds;
        into.list |= from.list;
        if (into.offsetArea == null) into.offsetArea = from.offsetArea;
        into.isOffset |= from.isOffset;
        if (into.locates == null) into.locates = from.locates;
        if (into.valueList == null) into.valueList = from.valueList;
        if (into.rangeLo == null) {
            into.rangeLo = from.rangeLo;
            into.rangeHi = from.rangeHi;
        }
        into.entry |= from.entry;
        into.isLabel |= from.isLabel;
        into.external |= from.external;
        into.internal |= from.internal;
        into.isFile |= from.isFile;
        into.variable |= from.variable;
        if (!from.fileAttrs.isEmpty())
            into.fileAttrs = into.fileAttrs.isEmpty() ? from.fileAttrs : into.fileAttrs + " " + from.fileAttrs;
        if (into.env == null) into.env = from.env;
        if (into.entryParams == null) into.entryParams = from.entryParams;
        if (into.extName == null) {
            into.extName = from.extName;
            into.extNameRaw = from.extNameRaw;
        }
        into.javaOpt |= from.javaOpt;
        into.byValueOpt |= from.byValueOpt;
        if (into.defined == null) into.defined = from.defined;
        if (into.pic == null) into.pic = from.pic;
        if (into.like == null) into.like = from.like;
        if (into.typeName == null) into.typeName = from.typeName;
        if (into.ordType == null) into.ordType = from.ordType;
        if (into.handleType == null) into.handleType = from.handleType;
        if (into.javaType == null) into.javaType = from.javaType;
        into.union |= from.union;
        if (into.align == 0) into.align = from.align;
        into.strFlags |= from.strFlags;
        if (into.generic == null) into.generic = from.generic;
        if (into.position == null) into.position = from.position;
        into.controlled |= from.controlled;
        if (!into.based && from.based) {
            into.based = true;
            into.basedPtr = from.basedPtr;
        }
        if (!into.isPtr && !into.isEvent && !into.isTask && !into.isArea) {
            into.isPtr = from.isPtr;
            into.isEvent = from.isEvent;
            into.isTask = from.isTask;
            into.isArea = from.isArea;
            into.areaSize = from.areaSize;
        }
        if (into.returns == null) into.returns = from.returns;
        if (into.init == null) into.init = from.init;
        if (into.jsonName == null) into.jsonName = from.jsonName;
        into.jsonOmit |= from.jsonOmit;
        if (into.xmlName == null) into.xmlName = from.xmlName;
        into.xmlFlags |= from.xmlFlags;
    }

    private List<Bound> parseBounds() {
        expect("(");
        List<Bound> dims = new ArrayList<>();
        do {
            Bound b = new Bound();
            if (accept("*")) {
                b.star = true;
            } else {
                Expr e = parseExpr();
                if (!atKw("REFER") && accept(":")) {
                    if (accept("*")) {
                        // (0:*): for a parameter, the argument gives the bounds (as with (*))
                        b.star = true;
                        dims.add(b);
                        continue;
                    }
                    b.lo = e;
                    b.hi = parseExpr();
                } else {
                    b.hi = e;
                }
                if (atKw("REFER")) {
                    next();
                    expect("(");
                    b.refer = parseRef();
                    expect(")");
                }
            }
            dims.add(b);
        } while (accept(","));
        expect(")");
        return dims;
    }

    private void parseAttrs(Attrs a, boolean inParens) {
        while (true) {
            Token t = peek();
            if (t.is(",") || t.is(";") || t.is(")") || t.type == T.EOF) return;
            parseOneAttr(a);
        }
    }

    /** the name after TYPE, ORDINAL or HANDLE: t or (t) */
    private String typeRef() {
        if (accept("(")) {
            String n = expectIdent("a type name");
            expect(")");
            return n;
        }
        return expectIdent("a type name");
    }

    private void parseOneAttr(Attrs a) {
        {
            Token t = peek();
            if (t.type != T.IDENT) throw err("unexpected " + t + " in attribute list");
            next();
            switch (t.text) {
                case "FIXED":
                case "FLOAT":
                    a.scale = t.text;
                    parsePrecision(a);
                    break;
                case "BINARY":
                case "BIN":
                    a.base = "BINARY";
                    parsePrecision(a);
                    break;
                case "DECIMAL":
                case "DEC":
                    a.base = "DECIMAL";
                    parsePrecision(a);
                    break;
                case "PRECISION":
                case "PREC":
                    parsePrecision(a);
                    break;
                case "CHARACTER":
                case "CHAR":
                case "BIT":
                case "WIDECHAR":
                case "WCHAR":
                case "UCHAR":
                case "GRAPHIC":
                case "G":
                    if (t.text.equals("BIT")) a.isBit = true;
                    else a.isChar = true;
                    if (t.text.equals("UCHAR")) a.strFlags |= Type.UCHAR;
                    if (t.text.startsWith("W")) a.strFlags |= Type.WIDE;
                    if (t.text.startsWith("G")) a.strFlags |= Type.GRAPHIC;
                    if (accept("(")) {
                        if (accept("*")) {
                            a.starLen = true;
                        } else if (peek().type == T.NUMBER && peek(1).is(")")) {
                            a.strLen = expectInt("string length");
                        } else {
                            // CHAR(expr REFER(name)): the length of a member of a self-defining structure
                            // or CHAR(expr): the length of an AUTOMATIC string, computed on block entry
                            a.strLenExpr = parseExpr();
                            if (atKw("REFER")) {
                                next();
                                expect("(");
                                a.strLenRefer = parseRef();
                                expect(")");
                            }
                            a.starLen = true;
                        }
                        expect(")");
                    } else if (a.strLen == null && !a.starLen && a.strLenExpr == null) {
                        // CHARACTER without a length is CHARACTER(1), unless a length came earlier
                        // (CHARACTER (20) CHARACTER VARYING)
                        a.strLen = 1;
                        a.noLen = true;
                    }
                    break;
                case "VARYING":
                case "VAR":
                    a.varying = true;
                    break;
                case "NONVARYING":
                case "NONVAR":
                    break;
                case "STATIC":
                    a.isStatic = true;
                    break;
                case "AUTOMATIC":
                case "AUTO":
                    break;
                case "BUILTIN":
                    a.builtin = true;
                    break;
                case "JSONNAME": {
                    expect("(");
                    Token n = next();
                    if (n.type != T.STRING || n.text.isEmpty()) throw err("JSONNAME('name') needs a character string constant");
                    a.jsonName = n.text;
                    expect(")");
                    break;
                }
                case "JSONOMIT":
                    a.jsonOmit = true;
                    break;
                case "XMLNAME": {
                    expect("(");
                    Token n = next();
                    if (n.type != T.STRING || n.text.isEmpty()) throw err("XMLNAME('name') needs a character string constant");
                    a.xmlName = n.text;
                    expect(")");
                    break;
                }
                case "XMLOMIT":
                    a.xmlFlags |= Attrs.XML_OMIT;
                    break;
                case "XMLATTR":
                    a.xmlFlags |= Attrs.XML_ATTR;
                    break;
                case "XMLCONTENT":
                    a.xmlFlags |= Attrs.XML_CONTENT;
                    break;
                case "EXTERNAL":
                case "EXT":
                    a.external = true;
                    if (accept("(")) {
                        Token n = next();
                        if (n.type != T.STRING) throw err("EXTERNAL('name') needs a character string constant");
                        a.extName = n.text.toUpperCase(java.util.Locale.ROOT);
                        a.extNameRaw = n.text;
                        expect(")");
                    }
                    break;
                case "INTERNAL":
                case "INT":
                    a.internal = true;
                    break;
                case "COMPLEX":
                case "CPLX":
                    a.complex = true;
                    break;
                case "ALIGNED":
                    a.align = 1;
                    break;
                case "UNALIGNED":
                case "UNAL":
                    a.align = 2;
                    break;
                case "UNSIGNED":
                    a.unsigned = true;
                    break;
                case "REAL":
                case "SIGNED":
                case "BUFFERED":
                case "BUF":
                case "UNBUFFERED":
                case "UNBUF":
                case "IRREDUCIBLE":
                case "REDUCIBLE":
                    break;
                case "PRINT":
                case "STREAM":
                case "RECORD":
                case "INPUT":
                case "OUTPUT":
                case "UPDATE":
                case "SEQUENTIAL":
                case "SEQL":
                case "DIRECT":
                case "KEYED":
                    a.fileAttrs += (a.fileAttrs.isEmpty() ? "" : " ") + (t.text.equals("SEQL") ? "SEQUENTIAL" : t.text);
                    break;
                case "ENVIRONMENT":
                case "ENV":
                    a.env = parseEnvironment();
                    break;
                case "FILE":
                    a.isFile = true;
                    break;
                case "VARIABLE":
                case "LIMITED":
                    // LIMITED ENTRY: an entry variable that refers to a procedure without enclosing blocks; here like VARIABLE
                    a.variable = true;
                    break;
                case "OPTIONS":
                    // OPTIONS(JAVA) marks a Java method; other options have no effect here
                    if (at("(")) {
                        int from = p;
                        skipBalanced();
                        for (int k = from; k < p; k++) {
                            if (toks.get(k).type == T.IDENT && toks.get(k).text.equals("JAVA")) a.javaOpt = true;
                            if (toks.get(k).type == T.IDENT && toks.get(k).text.equals("BYVALUE")) a.byValueOpt = true;
                        }
                    }
                    break;
                case "ENTRY":
                    a.entry = true;
                    if (at("(")) a.entryParams = parseDescriptors();
                    break;
                case "RETURNS": {
                    expect("(");
                    a.returns = new Attrs();
                    parseAttrs(a.returns, true);
                    expect(")");
                    break;
                }
                case "LABEL":
                    a.isLabel = true;
                    if (at("(") && peek(1).type == T.IDENT) {
                        // LABEL(L1, L2, ...): the labels the variable may hold (not checked)
                        next();
                        do expectIdent("label"); while (accept(","));
                        expect(")");
                    }
                    break;
                case "CONTROLLED":
                case "CTL":
                    a.controlled = true;
                    break;
                case "BASED":
                    a.based = true;
                    if (accept("(")) {
                        a.basedPtr = parseExpr();
                        expect(")");
                    }
                    break;
                case "POINTER":
                case "PTR":
                    a.isPtr = true;
                    break;
                case "OFFSET":
                    // an offset is held as a pointer; the area is used by LOCNEWSPACE and LOCNEWVALUE
                    a.isPtr = true;
                    a.isOffset = true;
                    if (accept("(")) {
                        if (!at(")")) a.offsetArea = parseExpr();
                        expect(")");
                    }
                    break;
                case "LOCATES": {
                    expect("(");
                    Attrs in = new Attrs();
                    in.line = a.line;
                    parseAttrs(in, true);
                    expect(")");
                    a.locates = in;
                    break;
                }
                case "DIMACROSS":
                    a.dimacross = true;
                    if (at("(")) a.dimacrossBounds = parseBounds();
                    break;
                case "LIST":
                    a.list = true;
                    break;
                case "AREA":
                    a.isArea = true;
                    a.areaSize = 1000;
                    if (accept("(")) {
                        if (accept("*")) a.areaSize = -1;
                        else a.areaSize = expectInt("area size");
                        expect(")");
                    }
                    break;
                case "EVENT":
                    a.isEvent = true;
                    break;
                case "TASK":
                    a.isTask = true;
                    break;

                case "INITIAL":
                case "INIT":
                    a.init = parseInitList();
                    break;
                case "LIKE":
                    a.like = parseRef();
                    break;
                case "PICTURE":
                case "PIC": {
                    Token n = next();
                    if (n.type != T.STRING) throw err("PICTURE needs a character string constant: PICTURE '999V.99'");
                    a.pic = picture(n.text);
                    break;
                }
                case "DEFINED":
                case "DEF":
                    if (accept("(")) {
                        a.defined = parseRef();
                        expect(")");
                    } else {
                        a.defined = parseRef();
                    }
                    break;
                case "POSITION":
                case "POS":
                    expect("(");
                    a.position = parseExpr();
                    expect(")");
                    break;
                case "VALUE": {
                    expect("(");
                    InitItem ii = new InitItem();
                    ii.value = parseExpr();
                    expect(")");
                    a.init = new ArrayList<>(List.of(ii));
                    a.isStatic = true;
                    break;
                }
                case "TYPE":
                    a.typeName = typeRef();
                    break;
                case "ORDINAL":
                    a.ordType = typeRef();
                    break;
                case "HANDLE":
                    if (atKw("JAVA") && peek(1).is("(")) {
                        // HANDLE JAVA('java.util.ArrayList'): a Java object
                        next();
                        expect("(");
                        Token jn = next();
                        if (jn.type != T.STRING) throw err("expected the Java class name as a string in HANDLE JAVA('...')");
                        a.javaType = jn.text.trim();
                        expect(")");
                        break;
                    }
                    a.handleType = typeRef();
                    a.isPtr = true;
                    break;
                case "UNION":
                case "CELL":
                    a.union = true;
                    break;
                case "OPTIONAL":
                    a.optional = true;
                    break;
                case "VALUELIST": {
                    expect("(");
                    a.valueList = new ArrayList<>();
                    do a.valueList.add(parseExpr()); while (accept(","));
                    expect(")");
                    break;
                }
                case "VALUERANGE":
                    expect("(");
                    a.rangeLo = parseExpr();
                    expect(",");
                    a.rangeHi = parseExpr();
                    expect(")");
                    break;
                case "NONASSIGNABLE":
                case "NONASGN":
                case "ASSIGNABLE":
                case "ASGN":
                case "BYADDR":
                case "BYVALUE":
                case "CONNECTED":
                case "NONCONNECTED":
                case "NATIVE":
                case "NONNATIVE":
                case "BIGENDIAN":
                case "LITTLEENDIAN":
                    break;
                case "VARYINGZ":
                case "VARZ":
                    a.varying = true;
                    a.strFlags |= Type.VARZ;
                    break;
                case "GENERIC":
                    a.generic = parseGeneric();
                    break;
                case "CONDITION":
                case "COND":
                    a.condition = true;
                    break;
                default:
                    // a name on a new line, after the attributes: most likely the next statement
                    Token before = p >= 2 ? toks.get(p - 2) : null;
                    if (before != null && before.line < t.line)
                        throw new CompileError(before.line, "is a ';' missing at the end of this line? The declaration goes"
                                + " on with " + t.text + " on line " + t.line + ", which is not an attribute");
                    throw new CompileError(t.line, "attribute " + t.text + " is not supported by this compiler");
            }
        }
    }

    /** GENERIC (entry WHEN (descriptors), ..., entry OTHERWISE) or GENERIC (entry ENTRY(descriptors), ...) */
    private List<GenericAlt> parseGeneric() {
        expect("(");
        List<GenericAlt> l = new ArrayList<>();
        do {
            GenericAlt g = new GenericAlt();
            g.line = peek().line;
            g.entry = expectIdent("an entry name");
            if (atKw("OTHERWISE")) {
                next();
                g.otherwise = true;
            } else if (atKw("WHEN", "ENTRY")) {
                next();
                expect("(");
                if (!at(")")) {
                    do {
                        ParamDesc d = new ParamDesc();
                        d.line = peek().line;
                        if (at("*") && (peek(1).is(",") || peek(1).is(")"))) {
                            next();
                            d.any = true;
                        } else if (at(",") || at(")")) {
                            d.any = true;
                        } else {
                            if (at("(")) d.dims = parseBounds();
                            d.attrs = new Attrs();
                            d.attrs.line = d.line;
                            parseAttrs(d.attrs, true);
                        }
                        g.descs.add(d);
                    } while (accept(","));
                }
                expect(")");
            } else {
                throw err("expected WHEN(...) or OTHERWISE after " + g.entry + " in GENERIC");
            }
            l.add(g);
        } while (accept(","));
        expect(")");
        return l;
    }

    /** ENVIRONMENT(...): its options as text, e.g. "F RECSIZE(80)" */
    private String parseEnvironment() {
        expect("(");
        StringBuilder sb = new StringBuilder();
        int depth = 1;
        Token prev = null;
        while (true) {
            Token t = next();
            if (t.type == T.EOF) throw err("unbalanced parentheses in ENVIRONMENT");
            if (t.is("(")) depth++;
            else if (t.is(")")) {
                if (--depth == 0) break;
            }
            boolean paren = t.is("(") || t.is(")");
            if (sb.length() > 0 && !paren && prev != null && !prev.is("(")) sb.append(' ');
            sb.append(t.type == T.STRING ? "'" + t.text + "'" : t.text);
            prev = t;
        }
        return sb.toString();
    }

    /** ENTRY(descriptor, ...) */
    private List<ParamDesc> parseDescriptors() {
        expect("(");
        List<ParamDesc> l = new ArrayList<>();
        if (accept(")")) return l;
        do {
            ParamDesc d = new ParamDesc();
            d.line = peek().line;
            if (peek().type == T.NUMBER) {
                // a structure descriptor: 1, 2 attributes, 2 attributes, ... (level numbers, no names)
                List<DeclItem> flat = new ArrayList<>();
                int k = 0;
                while (true) {
                    DeclItem it = new DeclItem();
                    it.line = peek().line;
                    it.level = expectInt("level number");
                    it.name = "M" + (++k);
                    if (at("(")) it.dims = parseBounds();
                    it.attrs = new Attrs();
                    it.attrs.line = it.line;
                    parseAttrs(it.attrs, true);
                    flat.add(it);
                    if (at(",") && peek(1).type == T.NUMBER && peek(1).text.matches("\\d+")
                            && Integer.parseInt(peek(1).text) > 1) {
                        next();
                        continue;
                    }
                    break;
                }
                List<DeclItem> top = buildTree(flat);
                if (top.size() != 1 || top.get(0).level != 1 || top.get(0).members.isEmpty())
                    throw new CompileError(d.line, "a structure descriptor starts with level 1 and has members: ENTRY(1, 2 FIXED, 2 CHAR(5))");
                d.struct = top.get(0);
                l.add(d);
                continue;
            }
            if (at("*") && (peek(1).is(",") || peek(1).is(")"))) next();
            if (at(",") || at(")")) {
                // ENTRY(CHAR(8), *) or ENTRY(CHAR(8), ): no descriptor, so the argument is passed as it is
                d.any = true;
                l.add(d);
                continue;
            }
            if (at("(")) d.dims = parseBounds();
            d.attrs = new Attrs();
            d.attrs.line = d.line;
            parseAttrs(d.attrs, true);
            l.add(d);
        } while (accept(","));
        expect(")");
        return l;
    }

    private void skipBalanced() {
        expect("(");
        int depth = 1;
        while (depth > 0) {
            Token t = next();
            if (t.type == T.EOF) throw err("unbalanced parentheses");
            if (t.is("(")) depth++;
            else if (t.is(")")) depth--;
        }
    }

    private void parsePrecision(Attrs a) {
        if (!at("(")) return;
        next();
        a.prec = expectInt("precision");
        if (accept(",")) a.frac = expectInt("scale factor");
        expect(")");
    }

    private List<InitItem> parseInitList() {
        expect("(");
        List<InitItem> items = new ArrayList<>();
        do {
            items.add(parseInitItem());
        } while (accept(","));
        expect(")");
        return items;
    }

    /** at "(" of "(factor) item" rather than of a list "(a, b)" */
    private boolean nestedInitItem() {
        int depth = 0;
        for (int k = 0; k < 200; k++) {
            Token t = peek(k);
            if (t.type == T.EOF) return false;
            if (t.is("(")) depth++;
            else if (t.is(")") && --depth == 0) return !peek(k + 1).is(",") && !peek(k + 1).is(")");
            else if (depth == 1 && t.is(",")) return false;
        }
        return false;
    }

    private InitItem parseInitItem() {
        InitItem ii = new InitItem();
        if (at("(")) {
            int save = p;
            next();
            boolean star = accept("*");
            Expr e = star ? null : parseExpr();
            if (accept(")") && !at(",") && !at(")")) {
                // (2)'AB' is a string repetition factor: the one value 'ABAB' (as in PL/I);
                // (2)('AB') or (2)(1)'AB' repeats the item
                Token st = peek();
                if (!star && (st.type == T.STRING || st.type == T.BITSTRING) && e instanceof NumLit
                        && Builtins.constInt(e) != null && !peek(1).is("(")) {
                    next();
                    StrLit sl = new StrLit(st.text.repeat(Math.max(0, Builtins.constInt(e))), st.type == T.BITSTRING);
                    sl.line = st.line;
                    ii.value = sl;
                    return ii;
                }
                // it was an iteration factor
                ii.repeat = e;
                ii.starRepeat = star;
                if (at("(") && nestedInitItem()) {
                    // (6)(1)' ': the item that follows has its own factor
                    ii.group = new ArrayList<>(List.of(parseInitItem()));
                } else if (at("(")) {
                    ii.group = parseInitList();
                } else {
                    ii.value = parseUnaryPrefixed();
                }
                return ii;
            }
            p = save;
        }
        ii.value = parseExpr();
        return ii;
    }

    // ----------------------------------------------------------- statements

    private IfStmt parseIf() {
        IfStmt s = new IfStmt();
        s.line = next().line;
        s.cond = parseExpr();
        if (!atKw("THEN")) throw err("expected THEN but found " + peek());
        next();
        s.then = parseStatement();
        if (atKw("ELSE") && keywordStatement()) {
            next();
            s.otherwise = parseStatement();
        }
        return s;
    }

    private DoStmt parseDo() {
        DoStmt d = new DoStmt();
        List<String> labels = stmtLabels;
        d.line = next().line;
        if (accept(";")) {
            d.body = parseBody(labels, "DO group", d.line);
            return d;
        }
        d.iterative = true;
        if (atKw("WHILE", "UNTIL") && peek(1).is("(")) {
            parseWhileUntil(d);
        } else if (atKw("FOREVER", "LOOP") && peek(1).is(";")) {
            next();
        } else {
            d.var = parseRef();
            expect("=");
            parseSpecs(d, ";");
        }
        expect(";");
        d.body = parseBody(labels, "DO group", d.line);
        return d;
    }

    /** the specifications of DO I = ...: from [TO e] [BY e] | [REPEAT e] [WHILE(c)] [UNTIL(c)], ... */
    private void parseSpecs(DoStmt d, String end) {
        DoStmt cur = d;
        cur.from = parseExpr();
        while (!at(end)) {
            if (atKw("TO")) {
                next();
                if (cur.to != null) throw err("TO specified twice");
                if (cur.repeat != null) throw err("TO cannot be combined with REPEAT");
                cur.to = parseExpr();
            } else if (atKw("BY")) {
                next();
                if (cur.by != null) throw err("BY specified twice");
                if (cur.repeat != null) throw err("BY cannot be combined with REPEAT");
                cur.by = parseExpr();
            } else if (atKw("UPTHRU", "DOWNTHRU")) {
                boolean up = next().text.equals("UPTHRU");
                if (cur.to != null || cur.by != null || cur.repeat != null)
                    throw err((up ? "UPTHRU" : "DOWNTHRU") + " cannot be combined with TO, BY or REPEAT");
                cur.to = parseExpr();
                NumLit one = new NumLit("1");
                one.line = cur.line;
                if (up) {
                    cur.by = one;
                } else {
                    Unary m = new Unary("-", one);
                    m.line = cur.line;
                    cur.by = m;
                }
                cur.thru = true;
            } else if (atKw("REPEAT")) {
                next();
                if (cur.repeat != null) throw err("REPEAT specified twice");
                if (cur.to != null || cur.by != null) throw err("REPEAT cannot be combined with TO or BY");
                cur.repeat = parseExpr();
            } else if (atKw("WHILE", "UNTIL")) {
                parseWhileUntil(cur);
            } else if (accept(",")) {
                cur = new DoStmt();
                cur.line = d.line;
                cur.iterative = true;
                d.more.add(cur);
                cur.from = parseExpr();
            } else {
                throw err("unexpected " + peek() + " in " + (end.equals(";") ? "DO statement" : "repetitive specification"));
            }
        }
    }

    private void parseWhileUntil(DoStmt d) {
        while (atKw("WHILE", "UNTIL")) {
            String k = next().text;
            expect("(");
            Expr e = parseExpr();
            expect(")");
            if (k.equals("WHILE")) d.whileE = e;
            else d.untilE = e;
        }
    }

    private SelectStmt parseSelect() {
        SelectStmt s = new SelectStmt();
        Group g = new Group(stmtLabels, "SELECT group", peek().line);
        groups.add(g);
        try {
            return parseSelect(s, g);
        } finally {
            groups.remove(groups.size() - 1);
        }
    }

    private SelectStmt parseSelect(SelectStmt s, Group g) {
        s.line = next().line;
        if (accept("(")) {
            s.subject = parseExpr();
            expect(")");
        }
        expect(";");
        while (true) {
            if (atKw("WHEN")) {
                When w = new When();
                w.line = next().line;
                expect("(");
                do {
                    w.values.add(parseExpr());
                } while (accept(","));
                expect(")");
                w.body = parseStatement();
                s.whens.add(w);
            } else if (atKw("OTHERWISE", "OTHER")) {
                next();
                if (s.hasOtherwise) throw err("more than one OTHERWISE");
                s.hasOtherwise = true;
                s.otherwise = parseStatement();
            } else if (atKw("END")) {
                if (endsOuter(g)) return s;
                next();
                if (peek().type == T.IDENT) next();
                expect(";");
                return s;
            } else {
                throw err("expected WHEN, OTHERWISE or END in SELECT but found " + peek());
            }
        }
    }

    private BeginStmt parseBegin() {
        List<String> labels = stmtLabels;
        BeginStmt b = new BeginStmt();
        b.line = next().line;
        while (!at(";")) next(); // OPTIONS etc. ignored
        expect(";");
        b.body = parseBody(labels, "BEGIN block", b.line);
        return b;
    }

    private CallStmt parseCall() {
        CallStmt c = new CallStmt();
        c.line = next().line;
        c.target = parseRef();
        while (!at(";")) {
            if (atKw("TASK")) {
                next();
                c.task = true;
                if (accept("(")) {
                    c.taskVar = parseRef();
                    expect(")");
                }
            } else if (atKw("EVENT")) {
                next();
                c.task = true;
                expect("(");
                c.eventVar = parseRef();
                expect(")");
            } else if (atKw("PRIORITY")) {
                next();
                c.task = true;
                expect("(");
                c.priority = parseExpr();
                expect(")");
            } else {
                throw err("expected ';' or TASK, EVENT or PRIORITY after CALL " + c.target.fullName() + " but found " + peek());
            }
        }
        expect(";");
        return c;
    }

    /** ATTACH entry [(args)] [THREAD(t)] [TSTACK(n)] [ENVIRONMENT(...)]; */
    private CallStmt parseAttach() {
        CallStmt c = new CallStmt();
        c.line = next().line;
        c.task = true;
        c.target = parseRef();
        while (!at(";")) {
            if (atKw("THREAD")) {
                next();
                expect("(");
                c.taskVar = parseRef();
                expect(")");
            } else if (atKw("TSTACK", "ENVIRONMENT", "ENV")) {
                next();
                if (at("(")) skipBalanced();
            } else {
                throw err("expected ';' or THREAD after ATTACH " + c.target.fullName() + " but found " + peek());
            }
        }
        expect(";");
        return c;
    }

    /** a variable name for ALLOCATE / FREE, possibly qualified and pointer-qualified */
    private Ref parseStorageName() {
        Token t = peek();
        if (t.type != T.IDENT) throw err("expected a variable name but found " + t);
        Ref r = null;
        while (true) {
            Token n = peek();
            if (n.type != T.IDENT) throw err("expected a variable name but found " + n);
            next();
            List<String> names = new ArrayList<>();
            names.add(n.text);
            while (at(".") && peek(1).type == T.IDENT) {
                next();
                names.add(next().text);
            }
            Ref x = new Ref(names, null);
            x.line = n.line;
            x.qualifier = r;
            r = x;
            if (!accept("->")) return r;
        }
    }

    private AllocateStmt parseAllocate() {
        AllocateStmt s = new AllocateStmt();
        s.line = next().line;
        do {
            AllocItem it = new AllocItem();
            it.line = peek().line;
            if (peek().type == T.NUMBER) throw err("level numbers in ALLOCATE are not supported");
            it.target = parseStorageName();
            if (it.target.qualifier != null) throw err("ALLOCATE takes a variable name; use SET(pointer) to say where the pointer goes");
            if (at("(")) it.dims = parseBounds();
            while (!at(",") && !at(";")) {
                if (atKw("SET")) {
                    next();
                    expect("(");
                    it.set = parseRef();
                    expect(")");
                } else if (atKw("IN")) {
                    next();
                    expect("(");
                    it.in = parseRef();
                    expect(")");
                } else if (atKw("CHARACTER", "CHAR")) {
                    next();
                    expect("(");
                    it.charLen = parseExpr();
                    expect(")");
                } else if (atKw("INITIAL", "INIT")) {
                    next();
                    if (it.init != null) throw err("INITIAL is given twice in ALLOCATE");
                    it.init = parseInitList();
                } else {
                    throw err("unexpected " + peek() + " in ALLOCATE (expected SET, IN, CHAR or INITIAL)");
                }
            }
            s.items.add(it);
        } while (accept(","));
        expect(";");
        return s;
    }

    private FreeStmt parseFree() {
        FreeStmt s = new FreeStmt();
        s.line = next().line;
        do {
            FreeItem it = new FreeItem();
            it.line = peek().line;
            it.target = parseStorageName();
            if (atKw("IN")) {
                next();
                expect("(");
                it.in = parseRef();
                expect(")");
            }
            s.items.add(it);
        } while (accept(","));
        expect(";");
        return s;
    }

    private WaitStmt parseWait() {
        WaitStmt w = new WaitStmt();
        w.line = next().line;
        if (atKw("THREAD")) {
            next();
            expect("(");
            w.thread = parseRef();
            expect(")");
        } else {
            expect("(");
            do {
                w.events.add(parseExpr());
            } while (accept(","));
            expect(")");
            if (accept("(")) {
                w.count = parseExpr();
                expect(")");
            }
        }
        expect(";");
        return w;
    }

    private DelayStmt parseDelay() {
        DelayStmt d = new DelayStmt();
        d.line = next().line;
        expect("(");
        d.millis = parseExpr();
        expect(")");
        expect(";");
        return d;
    }

    // ---------------------------------------------------------- file statements

    private Expr parseFileOpt() {
        expect("(");
        Expr f = parseRef();
        expect(")");
        return f;
    }

    private Expr parenExpr() {
        expect("(");
        Expr e = parseExpr();
        expect(")");
        return e;
    }

    private static final Set<String> OPEN_ATTRS = new HashSet<>(Arrays.asList(
            "STREAM", "RECORD", "INPUT", "OUTPUT", "UPDATE", "PRINT", "SEQUENTIAL", "SEQL", "DIRECT", "KEYED",
            "BUFFERED", "BUF", "UNBUFFERED", "UNBUF"));

    private OpenStmt parseOpen() {
        OpenStmt s = new OpenStmt();
        s.line = next().line;
        do {
            OpenItem it = new OpenItem();
            it.line = peek().line;
            StringBuilder opts = new StringBuilder();
            while (!at(",") && !at(";")) {
                Token t = peek();
                if (t.type != T.IDENT) throw err("unexpected " + t + " in OPEN statement");
                if (t.is("FILE")) {
                    next();
                    if (it.file != null) throw err("FILE given twice in one OPEN item; separate files with ','");
                    it.file = parseFileOpt();
                } else if (t.is("TITLE")) {
                    next();
                    it.title = parenExpr();
                } else if (t.is("LINESIZE")) {
                    next();
                    it.linesize = parenExpr();
                } else if (t.is("PAGESIZE")) {
                    next();
                    it.pagesize = parenExpr();
                } else if (OPEN_ATTRS.contains(t.text)) {
                    next();
                    String a = t.text.equals("SEQL") ? "SEQUENTIAL" : t.text;
                    if (!a.startsWith("BUF") && !a.startsWith("UNBUF")) opts.append(opts.length() > 0 ? " " : "").append(a);
                } else if (t.is("ENVIRONMENT") || t.is("ENV")) {
                    throw err("ENVIRONMENT belongs in the DECLARE statement of the file, not in OPEN");
                } else {
                    throw err("unexpected " + t + " in OPEN statement");
                }
            }
            if (it.file == null) throw err("OPEN needs FILE(name)");
            it.opts = opts.toString();
            s.items.add(it);
        } while (accept(","));
        expect(";");
        return s;
    }

    private CloseStmt parseClose() {
        CloseStmt s = new CloseStmt();
        s.line = next().line;
        do {
            if (!atKw("FILE")) throw err("CLOSE needs FILE(name)");
            next();
            s.files.add(parseFileOpt());
            if (atKw("ENVIRONMENT", "ENV")) {
                next();
                skipBalanced();
            }
        } while (accept(","));
        expect(";");
        return s;
    }

    /** READ / WRITE / REWRITE / DELETE */
    private RecordStmt parseRecord() {
        Token v = next();
        RecordStmt s = new RecordStmt(v.text);
        s.line = v.line;
        if (v.text.equals("LOCATE")) s.data = parseRef();
        while (!at(";")) {
            Token t = peek();
            if (t.type != T.IDENT) throw err("unexpected " + t + " in " + v.text + " statement");
            next();
            switch (t.text) {
                case "FILE":
                    s.file = parseFileOpt();
                    break;
                case "INTO":
                case "FROM": {
                    boolean into = t.text.equals("INTO");
                    if (into != v.text.equals("READ") || v.text.equals("DELETE") || v.text.equals("LOCATE"))
                        throw err(t.text + " cannot be used in " + v.text);
                    expect("(");
                    s.data = parseRef();
                    expect(")");
                    break;
                }
                case "KEY":
                    if (v.text.equals("WRITE") || v.text.equals("LOCATE")) throw err(v.text + " takes KEYFROM(k), not KEY");
                    s.key = parenExpr();
                    break;
                case "KEYFROM":
                    if (!v.text.equals("WRITE") && !v.text.equals("LOCATE")) throw err("KEYFROM can only be used in WRITE and LOCATE (use KEY)");
                    s.key = parenExpr();
                    break;
                case "KEYTO":
                    if (!v.text.equals("READ")) throw err("KEYTO can only be used in READ");
                    expect("(");
                    s.keyTo = parseRef();
                    expect(")");
                    break;
                case "SET":
                    if (!v.text.equals("READ") && !v.text.equals("LOCATE")) throw err("SET can be used only in READ and LOCATE");
                    expect("(");
                    s.set = parseRef();
                    expect(")");
                    break;
                case "IGNORE":
                    if (!v.text.equals("READ")) throw err("IGNORE can only be used in READ");
                    s.ignore = parenExpr();
                    break;
                case "NOLOCK":
                    break;
                case "EVENT":
                    if (s.event != null) throw err("EVENT given twice");
                    expect("(");
                    s.event = parseRef();
                    expect(")");
                    break;
                default:
                    throw err("unexpected " + t + " in " + v.text + " statement");
            }
        }
        expect(";");
        if (s.file == null) throw new CompileError(s.line, v.text + " needs FILE(name)");
        if (s.ignore != null && (s.data != null || s.set != null || s.key != null || s.keyTo != null))
            throw new CompileError(s.line, "READ ... IGNORE(n) cannot have INTO, SET, KEY or KEYTO");
        if (s.data == null && s.set == null && s.ignore == null && v.text.equals("READ")) throw new CompileError(s.line, "READ needs INTO(variable) or SET(pointer)");
        if (s.data != null && s.set != null && v.text.equals("READ")) throw new CompileError(s.line, "READ takes INTO or SET, not both");
        if (s.data == null && v.text.equals("WRITE")) throw new CompileError(s.line, "WRITE needs FROM(variable)");
        if (s.key != null && s.keyTo != null) throw new CompileError(s.line, "KEY and KEYTO cannot both be given");
        return s;
    }

    /** name: ENTRY [(params)] [RETURNS(attrs)] [OPTIONS(...)] ; */
    private EntryStmt parseEntryStmt(List<String> labels) {
        EntryStmt e = new EntryStmt();
        e.line = next().line;
        if (labels.isEmpty()) throw err("an ENTRY statement needs a label giving the entry name");
        e.name = labels.get(labels.size() - 1);
        if (accept("(")) {
            if (!at(")")) {
                do e.params.add(expectIdent("parameter name")); while (accept(","));
            }
            expect(")");
        }
        while (!at(";")) {
            if (atKw("RETURNS")) {
                next();
                expect("(");
                e.returns = new Attrs();
                e.returns.line = peek().line;
                parseAttrs(e.returns, true);
                expect(")");
            } else if (atKw("OPTIONS")) {
                next();
                skipBalanced();
            } else if (atKw("RECURSIVE", "REORDER", "ORDER", "EXTERNAL", "EXT")) {
                next();
            } else {
                throw err("unexpected " + peek() + " in ENTRY statement");
            }
        }
        expect(";");
        return e;
    }

    /** label: FORMAT (format list); */
    private FormatStmt parseFormatStmt(List<String> labels) {
        FormatStmt f = new FormatStmt();
        f.line = next().line;
        if (labels.isEmpty()) throw err("a FORMAT statement needs a label: L: FORMAT (...); and R(L) uses it");
        parseFormatList(f.codes);
        expect(";");
        return f;
    }

    /** DEFAULT RANGE(...) attributes [VALUE(...)], ...;  DEFAULT DESCRIPTORS attributes; */
    private DefaultStmt parseDefault() {
        DefaultStmt d = new DefaultStmt();
        d.line = next().line;
        do {
            DefaultRule r = new DefaultRule();
            r.line = peek().line;
            if (atKw("RANGE")) {
                next();
                expect("(");
                do {
                    DefaultRange g = new DefaultRange();
                    if (accept("*")) {
                        g.all = true;
                    } else {
                        String a = expectIdent("a letter or name prefix in RANGE");
                        if (accept(":")) {
                            String b = expectIdent("a letter in RANGE");
                            if (a.length() != 1 || b.length() != 1) throw err("RANGE(x:y) needs single letters");
                            g.from = a;
                            g.to = b;
                        } else {
                            g.prefix = a;
                        }
                    }
                    r.ranges.add(g);
                } while (accept(","));
                expect(")");
            } else if (atKw("DESCRIPTORS", "DESCRIPTOR")) {
                next();
                r.descriptors = true;
            } else if (atKw("NONE")) {
                next();
                DefaultRange g = new DefaultRange();
                g.all = true;
                r.ranges.add(g);
            } else {
                throw err("DEFAULT needs RANGE(...) or DESCRIPTORS");
            }
            r.attrs.line = r.line;
            while (!at(",") && !at(";")) {
                if (atKw("VALUE")) {
                    next();
                    expect("(");
                    do {
                        Attrs v = new Attrs();
                        v.line = peek().line;
                        parseAttrs(v, true);
                        r.values.add(v);
                    } while (accept(","));
                    expect(")");
                    continue;
                }
                int before = p;
                parseAttrsUntilValue(r.attrs);
                if (p == before) break;
            }
            d.rules.add(r);
        } while (accept(","));
        expect(";");
        return d;
    }

    /** attributes of a DEFAULT rule, up to VALUE, ',' or ';' */
    private void parseAttrsUntilValue(Attrs a) {
        while (peek().type == T.IDENT && !atKw("VALUE")) parseOneAttr(a);
    }

    /** DEFINE STRUCTURE 1 t, 2 ...;  DEFINE ALIAS t attributes;  DEFINE ORDINAL t (a, b VALUE(5), ...) [PRECISION(p)] [SIGNED]; */
    private DefineStmt parseDefine() {
        DefineStmt d = new DefineStmt();
        d.line = next().line;
        String what = expectIdent("STRUCTURE, ALIAS or ORDINAL");
        if (what.equals("STRUCT")) what = "STRUCTURE";
        d.what = what;
        switch (what) {
            case "STRUCTURE": {
                List<DeclItem> flat = new ArrayList<>();
                do flat.addAll(parseDeclItem()); while (accept(","));
                expect(";");
                List<DeclItem> top = buildTree(flat);
                if (top.size() != 1 || top.get(0).level != 1 || top.get(0).members.isEmpty())
                    throw new CompileError(d.line, "DEFINE STRUCTURE needs one level-1 structure: DEFINE STRUCTURE 1 name, 2 member ...;");
                d.struct = top.get(0);
                d.name = d.struct.name;
                return d;
            }
            case "ALIAS": {
                d.name = expectIdent("the alias name");
                d.attrs = new Attrs();
                d.attrs.line = d.line;
                parseAttrs(d.attrs, false);
                expect(";");
                return d;
            }
            case "ORDINAL": {
                d.name = expectIdent("the ordinal name");
                expect("(");
                do {
                    d.members.add(expectIdent("an ordinal member name"));
                    if (atKw("VALUE")) {
                        next();
                        expect("(");
                        d.values.add(parseExpr());
                        expect(")");
                    } else {
                        d.values.add(null);
                    }
                } while (accept(","));
                expect(")");
                while (!at(";")) {
                    if (atKw("PRECISION", "PREC")) {
                        next();
                        expect("(");
                        d.prec = expectInt("precision");
                        expect(")");
                    } else if (atKw("SIGNED")) {
                        next();
                        d.signed = true;
                    } else if (atKw("UNSIGNED")) {
                        next();
                    } else {
                        throw err("unexpected " + peek() + " in DEFINE ORDINAL");
                    }
                }
                expect(";");
                return d;
            }
            default:
                throw err("DEFINE " + what + " is not supported (use DEFINE STRUCTURE, ALIAS or ORDINAL)");
        }
    }

    /** FETCH name [TITLE(t)], ...;  RELEASE name, ...; */
    private FetchStmt parseFetch() {
        FetchStmt f = new FetchStmt();
        Token t = next();
        f.line = t.line;
        f.release = t.text.equals("RELEASE");
        do {
            f.names.add(expectIdent("an entry name"));
            Expr title = null;
            if (!f.release && atKw("TITLE")) {
                next();
                title = parenExpr();
            }
            f.titles.add(title);
        } while (accept(","));
        expect(";");
        return f;
    }

    private DisplayStmt parseDisplay() {
        DisplayStmt s = new DisplayStmt();
        s.line = next().line;
        s.value = parenExpr();
        while (!at(";")) {
            if (atKw("REPLY")) {
                next();
                expect("(");
                s.reply = parseRef();
                expect(")");
            } else if (atKw("EVENT")) {
                throw err("DISPLAY ... EVENT is not supported");
            } else {
                throw err("unexpected " + peek() + " in DISPLAY statement");
            }
        }
        expect(";");
        return s;
    }

    private ReturnStmt parseReturn() {
        ReturnStmt r = new ReturnStmt();
        r.line = next().line;
        if (accept("(")) {
            r.value = parseExpr();
            expect(")");
        }
        expect(";");
        return r;
    }

    private GotoStmt parseGoto() {
        GotoStmt g = new GotoStmt();
        g.line = peek().line;
        if (next().text.equals("GO")) {
            if (!atKw("TO")) throw err("expected TO after GO");
            next();
        }
        if (peek().type == T.IDENT && peek(1).is(";")) {
            g.target = next().text;
        } else {
            // a LABEL variable, or an element of a subscripted label or of an array of LABEL variables
            g.targetExpr = parseRef();
        }
        expect(";");
        return g;
    }

    private LeaveStmt parseLeave() {
        Token t = next();
        LeaveStmt l = new LeaveStmt(t.text.equals("ITERATE"));
        l.line = t.line;
        if (peek().type == T.IDENT) l.target = next().text;
        expect(";");
        return l;
    }

    private static String normCondition(String c) {
        switch (c) {
            case "ZDIV": return "ZERODIVIDE";
            case "ATTN": return "ATTENTION";
            case "CONV": return "CONVERSION";
            case "SUBRG": return "SUBSCRIPTRANGE";
            case "STRG": return "STRINGRANGE";
            case "OFL": return "OVERFLOW";
            case "UFL": return "UNDERFLOW";
            case "FOFL": return "FIXEDOVERFLOW";
            default: return c;
        }
    }

    private static final Set<String> CONDITIONS = new HashSet<>(Arrays.asList(
            "ENDFILE", "ERROR", "ZERODIVIDE", "CONVERSION", "SUBSCRIPTRANGE", "STRINGRANGE",
            "OVERFLOW", "UNDERFLOW", "FIXEDOVERFLOW", "FINISH", "STORAGE", "SIZE", "CONDITION", "AREA",
            "ENDPAGE", "UNDEFINEDFILE", "KEY", "RECORD", "TRANSMIT", "NAME", "CHECK", "STRINGSIZE",
            // ATTENTION (an interrupt from the terminal) is accepted but never raised
            "ATTENTION", "ASSERTION"));
    static final Set<String> FILE_CONDITIONS = new HashSet<>(Arrays.asList(
            "ENDFILE", "ENDPAGE", "UNDEFINEDFILE", "KEY", "RECORD", "TRANSMIT", "NAME"));

    /** the file of the condition just parsed (ENDFILE(f) etc.) */
    private Expr condFile;

    private String parseCondition() {
        String c = normCondition(expectIdent("condition name"));
        if (c.equals("UNDF")) c = "UNDEFINEDFILE";
        if (!CONDITIONS.contains(c)) throw err("unknown or unsupported condition " + c);
        condFile = null;
        if (FILE_CONDITIONS.contains(c)) {
            if (accept("(")) {
                condFile = parseRef();
                expect(")");
            } else if (c.equals("ENDFILE") || c.equals("ENDPAGE") || c.equals("NAME")) {
                Ref r = new Ref(new ArrayList<>(List.of(c.equals("ENDPAGE") ? "SYSPRINT" : "SYSIN")), null);
                r.line = peek().line;
                condFile = r;
            } else {
                throw err(c + " needs a file name: " + c + "(f)");
            }
            return c;
        }
        if (c.equals("CHECK") && accept("(")) {
            // CHECK(name): the CHECK condition of one variable
            Ref r = parseRef();
            expect(")");
            return "CHECK:" + r.fullName();
        }
        if (accept("(")) {
            String f = expectIdent("condition name");
            expect(")");
            if (!c.equals("CONDITION")) throw err(c + " does not take a name in parentheses");
            c = "CONDITION:" + f;
        }
        return c;
    }

    private OnStmt parseOn() {
        OnStmt o = new OnStmt();
        o.line = next().line;
        o.condition = parseCondition();
        o.file = condFile;
        if (atKw("SNAP")) next();
        if (atKw("SYSTEM") && peek(1).is(";")) {
            next();
            next();
            o.system = true;
        } else {
            o.body = parseStatement();
        }
        return o;
    }

    private OnStmt parseRevert() {
        OnStmt o = new OnStmt();
        o.line = next().line;
        o.condition = parseCondition();
        o.file = condFile;
        expect(";");
        o.system = true;
        o.revert = true;
        return o;
    }

    private static final Set<String> ASSERT_KINDS = new HashSet<>(Arrays.asList("TRUE", "FALSE", "COMPARE", "UNREACHABLE"));
    static final java.util.Map<String, String> ASSERT_OPS = java.util.Map.of("EQ", "=", "NE", "^=", "LT", "<", "LE", "<=", "GT", ">", "GE", ">=");

    private AssertStmt parseAssert() {
        AssertStmt s = new AssertStmt();
        s.line = next().line;
        s.kind = next().text;
        if (s.kind.equals("TRUE") || s.kind.equals("FALSE")) {
            expect("(");
            s.test = parseExpr();
            expect(")");
        } else if (s.kind.equals("COMPARE")) {
            expect("(");
            s.actual = parseExpr();
            expect(",");
            s.expected = parseExpr();
            if (accept(",")) {
                Token o = next();
                if (o.type != T.STRING) throw err("the ASSERT COMPARE operator must be a CHAR(2) constant, such as 'LT'");
                s.op = o.text.toUpperCase(java.util.Locale.ROOT);
                if (!ASSERT_OPS.containsKey(s.op))
                    throw err("the ASSERT COMPARE operator must be 'EQ', 'NE', 'LT', 'LE', 'GT' or 'GE', not '" + o.text + "'");
            }
            expect(")");
        }
        if (peek().type == T.IDENT && peek().text.equals("TEXT") && peek(1).is("(")) {
            next();
            expect("(");
            s.text = parseExpr();
            expect(")");
        }
        expect(";");
        return s;
    }

    private SignalStmt parseSignal() {
        SignalStmt s = new SignalStmt();
        s.line = next().line;
        s.condition = parseCondition();
        s.file = condFile;
        expect(";");
        return s;
    }

    private Stmt parseAssignment() {
        int line = peek().line;
        List<Expr> targets = new ArrayList<>();
        targets.add(parseRef());
        while (accept(",")) targets.add(parseRef());
        Token op = peek();
        if (op.type != T.OP || !ASSIGN_OPS.contains(op.text))
            throw err("expected '=' or a statement, found " + op + " after " + ((Ref) targets.get(0)).fullName());
        next();
        Expr value = parseExpr();
        if (!op.text.equals("=")) {
            if (targets.size() != 1) throw err("compound assignment allows only one target");
            String bop = op.text.substring(0, op.text.length() - 1);
            Binary b = new Binary(bop, targets.get(0), value);
            b.line = line;
            value = b;
        }
        boolean byName = false;
        Expr byDimacross = null;
        if (accept(",")) {
            if (!atKw("BY")) throw err("unexpected ','");
            next();
            if (atKw("DIMACROSS")) {
                next();
                if (!op.text.equals("=")) throw err("BY DIMACROSS needs a plain '=' assignment");
                if (targets.size() != 1) throw err("BY DIMACROSS is not allowed in a multiple assignment");
                expect("(");
                byDimacross = parseExpr();
                expect(")");
            } else {
                if (!atKw("NAME")) throw err("expected BY NAME or BY DIMACROSS");
                next();
                if (!op.text.equals("=")) throw err("BY NAME needs a plain '=' assignment");
                byName = true;
            }
        }
        expect(";");
        AssignStmt a = new AssignStmt(targets, value);
        a.byName = byName;
        a.byDimacross = byDimacross;
        a.line = line;
        return a;
    }

    // ------------------------------------------------------------- PUT / GET

    private PutStmt parsePut() {
        PutStmt s = new PutStmt();
        s.line = next().line;
        while (!at(";")) {
            if (atKw("FILE")) {
                next();
                if (s.file != null || s.string != null) throw err("FILE or STRING given twice");
                expect("(");
                s.file = parseRef();
                expect(")");
            } else if (atKw("STRING")) {
                next();
                if (s.file != null || s.string != null) throw err("FILE or STRING given twice");
                expect("(");
                s.string = parseRef();
                expect(")");
            } else if (atKw("SKIP")) {
                next();
                s.hasSkip = true;
                if (accept("(")) {
                    s.skip = parseExpr();
                    expect(")");
                }
            } else if (atKw("PAGE")) {
                next();
                s.page = true;
            } else if (atKw("LINE")) {
                next();
                expect("(");
                s.lineNo = parseExpr();
                expect(")");
            } else if (atKw("LIST", "DATA")) {
                if (s.mode != null) throw err("only one of LIST, EDIT, DATA may be given");
                s.mode = next().text;
                if (at("(")) s.items = parseDataList();
                else if (s.mode.equals("LIST")) throw err("LIST needs a data list");
            } else if (atKw("EDIT")) {
                if (s.mode != null) throw err("only one of LIST, EDIT, DATA may be given");
                next();
                s.mode = "EDIT";
                do {
                    EditPart ep = new EditPart();
                    ep.items = parseDataList();
                    if (!at("(")) throw err("EDIT data list must be followed by a format list");
                    List<String> codes = new ArrayList<>();
                    fmtExprs = ep.fexprs;
                    try {
                        parseFormatList(codes);
                    } finally {
                        fmtExprs = null;
                    }
                    ep.formats = String.join(",", codes);
                    s.edit.add(ep);
                } while (at("("));
            } else if (at("(") && s.mode == null) {
                // PUT (data list): list-directed, as with LIST (an IBM extension)
                s.mode = "LIST";
                s.items = parseDataList();
            } else {
                throw err("unexpected " + peek() + " in PUT statement");
            }
        }
        expect(";");
        return s;
    }

    private GetStmt parseGet() {
        GetStmt s = new GetStmt();
        s.line = next().line;
        while (!at(";")) {
            if (atKw("FILE")) {
                next();
                if (s.file != null || s.string != null) throw err("FILE or STRING given twice");
                expect("(");
                s.file = parseRef();
                expect(")");
            } else if (atKw("STRING")) {
                next();
                if (s.file != null || s.string != null) throw err("FILE or STRING given twice");
                expect("(");
                s.string = parseExpr();
                expect(")");
            } else if (atKw("SKIP")) {
                next();
                s.skip = true;
                if (accept("(")) {
                    s.skipCount = parseExpr();
                    expect(")");
                }
            } else if (atKw("LIST")) {
                if (s.mode != null) throw err("only one of LIST, EDIT and DATA may be given");
                next();
                s.mode = "LIST";
                s.items = parseDataList();
            } else if (atKw("EDIT")) {
                if (s.mode != null) throw err("only one of LIST, EDIT and DATA may be given");
                next();
                s.mode = "EDIT";
                do {
                    EditPart ep = new EditPart();
                    ep.items = parseDataList();
                    if (!at("(")) throw err("EDIT data list must be followed by a format list");
                    List<String> codes = new ArrayList<>();
                    fmtExprs = ep.fexprs;
                    try {
                        parseFormatList(codes);
                    } finally {
                        fmtExprs = null;
                    }
                    ep.formats = String.join(",", codes);
                    s.edit.add(ep);
                } while (at("("));
            } else if (atKw("DATA")) {
                if (s.mode != null) throw err("only one of LIST, EDIT and DATA may be given");
                next();
                s.mode = "DATA";
                if (at("(")) s.items = parseDataList(); // no list: every variable known here
            } else if (atKw("COPY")) {
                next();
                s.copy = true;
                if (accept("(")) {
                    s.copyFile = parseRef();
                    expect(")");
                }
            } else if (at("(") && s.mode == null) {
                // GET (data list): list-directed, as with LIST (an IBM extension)
                s.mode = "LIST";
                s.items = parseDataList();
            } else {
                throw err("unexpected " + peek() + " in GET statement");
            }
        }
        expect(";");
        return s;
    }

    private List<DataItem> parseDataList() {
        expect("(");
        List<DataItem> items = new ArrayList<>();
        if (at(")")) throw err("empty data list");
        do {
            items.add(parseDataItem());
        } while (accept(","));
        expect(")");
        return items;
    }

    /** Does the parenthesised group starting at the current '(' contain a top-level DO? */
    private boolean groupHasDo() {
        int depth = 0;
        for (int i = p; i < toks.size(); i++) {
            Token t = toks.get(i);
            if (t.is("(")) depth++;
            else if (t.is(")")) {
                depth--;
                if (depth == 0) return false;
            } else if (depth == 1 && t.is("DO")) return true;
            else if (t.type == T.EOF || t.is(";")) return false;
        }
        return false;
    }

    private DataItem parseDataItem() {
        DataItem di = new DataItem();
        di.line = peek().line;
        if (at("(") && groupHasDo()) {
            next();
            di.group = new ArrayList<>();
            do {
                di.group.add(parseDataItem());
            } while (accept(","));
            if (!atKw("DO")) throw err("expected DO in repetitive data specification");
            DoStmt d = new DoStmt();
            d.line = next().line;
            d.iterative = true;
            d.var = parseRef();
            expect("=");
            parseSpecs(d, ")");
            expect(")");
            di.loop = d;
        } else {
            di.expr = parseExpr();
        }
        return di;
    }

    private String picture(String text) {
        try {
            return pli.runtime.Pic.of(text).text;
        } catch (IllegalArgumentException e) {
            throw err("PICTURE '" + text + "': " + e.getMessage());
        }
    }

    private void parseFormatList(List<String> codes) {
        expect("(");
        do {
            parseFormatItem(codes);
        } while (accept(","));
        expect(")");
    }

    /** the expressions of the format list being parsed (PUT/GET EDIT), or null (FORMAT statement) */
    private List<Expr> fmtExprs;

    /** a number in a format item: an integer, or (in PUT and GET EDIT) an expression, coded #k */
    private String fmtNum(String what) {
        if (peek().type == T.NUMBER && (peek(1).is(")") || peek(1).is(","))) return String.valueOf(expectInt(what));
        if (fmtExprs == null) throw err("expected an integer " + what + " but found " + peek() + " (a FORMAT statement needs constants)");
        Expr e = parseExpr();
        fmtExprs.add(e);
        return "#" + (fmtExprs.size() - 1);
    }

    /** at "(expression)" followed by a format item: a repetition factor that is not a constant */
    private boolean atRepeatExpr() {
        if (!at("(") || fmtExprs == null) return false;
        int depth = 0;
        for (int k = 0; k < 400; k++) {
            Token t = peek(k);
            if (t.type == T.EOF) return false;
            if (t.is("(")) depth++;
            else if (t.is(")") && --depth == 0) return peek(k + 1).type == T.IDENT || peek(k + 1).is("(");
            else if (depth == 1 && (t.is(",") || t.is(";"))) return false;
        }
        return false;
    }

    private void parseFormatItem(List<String> codes) {
        int repeat = 1;
        String repeatExpr = null;
        if (peek().type == T.NUMBER) {
            repeat = expectInt("repetition factor");
        } else if (at("(") && peek(1).type == T.NUMBER && peek(2).is(")")) {
            next();
            repeat = expectInt("repetition factor");
            expect(")");
        } else if (atRepeatExpr()) {
            next();
            Expr e = parseExpr();
            expect(")");
            fmtExprs.add(e);
            repeatExpr = "{#" + (fmtExprs.size() - 1);
        }
        List<String> one = new ArrayList<>();
        if (at("(")) {
            parseFormatList(one);
        } else {
            String f = expectIdent("format item");
            switch (f) {
                case "P": {
                    // P'picture': the picture's commas are written as ';' in the format codes
                    Token n = next();
                    if (n.type != T.STRING) throw err("the P format item needs a picture: P'ZZ9V.99'");
                    String pic = picture(n.text);
                    one.add("Q" + pic.replace(',', ';'));
                    break;
                }
                case "A":
                case "B":
                    if (accept("(")) {
                        String w = fmtNum("field width");
                        expect(")");
                        one.add(f + w);
                    } else {
                        one.add(f);
                    }
                    break;
                case "F":
                case "E": {
                    expect("(");
                    String w = fmtNum("field width");
                    String c = f + w;
                    if (accept(",")) {
                        c += "." + fmtNum("decimal digits");
                        if (accept(",")) {
                            // F(w,d,p): scale factor p;  E(w,d,s): s significant digits
                            boolean neg = accept("-");
                            if (!neg) accept("+");
                            int x = expectInt(f.equals("F") ? "scale factor" : "number of significant digits");
                            c += "." + (neg ? -x : x);
                        }
                    }
                    expect(")");
                    one.add(c);
                    break;
                }
                case "X": {
                    expect("(");
                    one.add("X" + fmtNum("spacing"));
                    expect(")");
                    break;
                }
                case "SKIP": {
                    int n = 1;
                    if (accept("(")) {
                        String k = fmtNum("line count");
                        expect(")");
                        one.add("S" + k);
                        break;
                    }
                    one.add("S" + n);
                    break;
                }
                case "LINE": {
                    expect("(");
                    one.add("L" + fmtNum("line number"));
                    expect(")");
                    break;
                }
                case "COL":
                case "COLUMN": {
                    expect("(");
                    one.add("C" + fmtNum("column"));
                    expect(")");
                    break;
                }
                case "PAGE":
                    one.add("P");
                    break;
                case "L":
                    // L: the rest of the line (an IBM extension); "L" is taken by LINE(n)
                    one.add("N");
                    break;
                case "B1": case "B2": case "B3": case "B4":
                    // B3 octal, B4 hexadecimal (B1 is B): the bits n at a time, coded Yn[.w]
                    if (accept("(")) {
                        String w = fmtNum("field width");
                        expect(")");
                        one.add("Y" + f.charAt(1) + "." + w);
                    } else {
                        one.add("Y" + f.charAt(1));
                    }
                    break;
                case "R": {
                    // the format list of a FORMAT statement, put in place by the Resolver
                    expect("(");
                    one.add("R:" + expectIdent("the label of a FORMAT statement"));
                    expect(")");
                    break;
                }
                default:
                    throw err("format item " + f + " is not supported (use A, F, E, B, B3, B4, P, L, X, SKIP, COL, LINE, PAGE, R)");
            }
        }
        if (repeatExpr != null) {
            // (N) A: repeated at run time ({n ... } in the codes)
            codes.add(repeatExpr);
            codes.addAll(one);
            codes.add("}");
            return;
        }
        for (int i = 0; i < repeat; i++) codes.addAll(one);
    }

    // ------------------------------------------------------------ expressions

    Expr parseExpr() { return parseOr(); }

    private Expr bin(String op, Expr l, Expr r, int line) {
        Binary b = new Binary(op, l, r);
        b.line = line;
        return b;
    }

    private Expr parseOr() {
        Expr l = parseAnd();
        while (at("|") || at("^")) {
            // infix ^ (or ¬): exclusive or, with the priority of | (an IBM extension)
            Token op = next();
            l = bin(op.text, l, parseAnd(), op.line);
        }
        return l;
    }

    private Expr parseAnd() {
        Expr l = parseCompare();
        while (at("&")) {
            int line = next().line;
            l = bin("&", l, parseCompare(), line);
        }
        return l;
    }

    private static final Set<String> CMP = new HashSet<>(Arrays.asList("=", "^=", "<", ">", "<=", ">=", "^<", "^>"));

    private Expr parseCompare() {
        Expr l = parseConcat();
        while (peek().type == T.OP && CMP.contains(peek().text)) {
            Token t = next();
            String op = t.text.equals("^<") ? ">=" : t.text.equals("^>") ? "<=" : t.text;
            l = bin(op, l, parseConcat(), t.line);
        }
        return l;
    }

    private Expr parseConcat() {
        Expr l = parseAdd();
        while (at("||")) {
            int line = next().line;
            l = bin("||", l, parseAdd(), line);
        }
        return l;
    }

    private Expr parseAdd() {
        Expr l = parseMul();
        while (at("+") || at("-")) {
            Token t = next();
            l = bin(t.text, l, parseMul(), t.line);
        }
        return l;
    }

    private Expr parseMul() {
        Expr l = parseUnaryPrefixed();
        while (at("*") || at("/")) {
            Token t = next();
            l = bin(t.text, l, parseUnaryPrefixed(), t.line);
        }
        return l;
    }

    /** Level-1 operators: prefix + - ^ and **, evaluated right to left. */
    private Expr parseUnaryPrefixed() {
        if (at("+") || at("-") || at("^")) {
            Token t = next();
            Unary u = new Unary(t.text, parseUnaryPrefixed());
            u.line = t.line;
            return u;
        }
        Expr base = parsePrimary();
        if (at("**")) {
            int line = next().line;
            return bin("**", base, parseUnaryPrefixed(), line);
        }
        return base;
    }

    private Expr parsePrimary() {
        Token t = peek();
        switch (t.type) {
            case NUMBER: {
                next();
                NumLit n = new NumLit(t.text);
                n.line = t.line;
                return n;
            }
            case STRING:
            case BITSTRING:
            case WSTRING:
            case USTRING: {
                next();
                StrLit s = new StrLit(t.text, t.type == T.BITSTRING);
                s.wide = t.type == T.WSTRING;
                s.uchar = t.type == T.USTRING;
                s.line = t.line;
                return s;
            }
            case IDENT:
                if ((t.text.equals("THEN") || t.text.equals("ELSE")) && !peek(1).is("=") && !peek(1).is("("))
                    throw err("expected an expression before " + t.text);
                return parseRef();
            default:
                if (t.is("(")) {
                    next();
                    Expr e = parseExpr();
                    expect(")");
                    Token n = peek();
                    if ((n.type == T.STRING || n.type == T.BITSTRING) && e instanceof NumLit
                            && ((NumLit) e).text.matches("\\d+")) {
                        // string repetition factor: (3)'AB'
                        next();
                        int k = Integer.parseInt(((NumLit) e).text);
                        StrLit s = new StrLit(n.text.repeat(k), n.type == T.BITSTRING);
                        s.line = n.line;
                        return s;
                    }
                    if (e instanceof Ref) ((Ref) e).parenthesized = true;
                    return e;
                }
                if (t.is("=") && p > 0 && toks.get(p - 1).is("="))
                    throw err("'==' is not a PL/I operator: '=' compares (and '^=' or '<>' is not equal)");
                throw err("expected an expression but found " + t);
        }
    }

    Ref parseRef() {
        Token t = peek();
        if (t.type != T.IDENT) throw err("expected a name but found " + t);
        if ((t.text.equals("NEW") || t.text.equals("FIRST") || t.text.equals("LAST")) && peek(1).is("(") && peek(2).is(":")) {
            // NEW(:t:), FIRST(:t:), LAST(:t:)
            next();
            next();
            next();
            Ref r = new Ref(new ArrayList<>(List.of(t.text)), null);
            r.line = t.line;
            r.typeArg = expectIdent("a type name");
            expect(":");
            expect(")");
            return r;
        }
        next();
        List<String> names = new ArrayList<>();
        names.add(t.text);
        // subscripts may follow any part of a qualified name: S(I).A(J) is S.A(I,J)
        List<Expr> args = null;
        while (true) {
            if (at("(")) {
                next();
                if (args == null) args = new ArrayList<>();
                if (!at(")")) {
                    do {
                        if (at("*") && (peek(1).is(",") || peek(1).is(")"))) {
                            Token st = next();
                            Star x = new Star();
                            x.line = st.line;
                            args.add(x);
                            continue;
                        }
                        args.add(parseExpr());
                    } while (accept(","));
                }
                expect(")");
            }
            if (at(".") && peek(1).type == T.IDENT) {
                next();
                names.add(next().text);
                continue;
            }
            break;
        }
        Ref r = new Ref(names, args);
        r.line = t.line;
        if (args != null && at("(")) {
            // E(I)(X): an element of an array of ENTRY variables, called with arguments X
            next();
            r.args2 = new ArrayList<>();
            if (!at(")")) {
                do r.args2.add(parseExpr()); while (accept(","));
            }
            expect(")");
        }
        if (accept("=>")) {
            // H=>X: X of the structure type of HANDLE H
            Ref x = parseRef();
            Ref innermost = x;
            while (innermost.qualifier != null) innermost = (Ref) innermost.qualifier;
            innermost.qualifier = r;
            innermost.viaHandle = true;
            return x;
        }
        if (accept("->")) {
            // P->X: the reference that follows is located by the pointer value of r
            Ref x = parseRef();
            Ref innermost = x;
            while (innermost.qualifier != null) innermost = (Ref) innermost.qualifier;
            innermost.qualifier = r;
            return x;
        }
        return r;
    }
}
