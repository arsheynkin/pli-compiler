package pli.compiler;

import pli.compiler.Ast.DeclItem;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * EXEC SQL: each statement becomes PL/I that calls the run-time class pli.db.Sql (through the PLISQL$
 * entries of pli/include/plisql.inc), as IBM's SQL preprocessor turns it into calls of DB2.
 *
 * <p>Host variables (:name, :name:indicator, :name INDICATOR :indicator) become ? markers, bound to their
 * values when the statement runs; INTO assigns the row's columns to them with PL/I's conversions. A host
 * structure stands for its elementary members. After each executable statement the SQLCA is set (when
 * EXEC SQL INCLUDE SQLCA came before it), and the WHENEVER actions in force are taken.
 *
 * <p>The translation follows the source text, as IBM's does: WHENEVER applies to the statements after it,
 * and a cursor and a host structure must be declared before they are used.
 */
final class SqlTranslator {
    /** WHENEVER SQLERROR, NOT FOUND, SQLWARNING: the label to go to, or null for CONTINUE */
    private String onError, onNotFound, onWarning;
    /** EXEC SQL INCLUDE SQLCA has been seen */
    private boolean sqlca;

    private static final class Cursor {
        /** the query, with ? for host variables; null if the cursor is for a prepared statement */
        String sql;
        List<Host> in = new ArrayList<>();
        /** DECLARE c CURSOR FOR s: the prepared statement */
        String stmt;
        /** SCROLL; FOR UPDATE (UPDATE and DELETE WHERE CURRENT OF can change its rows); WITH HOLD */
        boolean scroll, updatable, hold;

        int flags() {
            return (scroll ? 1 : 0) | (updatable ? 2 : 0) | (hold ? 4 : 0);
        }
    }

    private final Map<String, Cursor> cursors = new HashMap<>();

    /** the elementary members of each structure declared so far, by its qualified name (and its own name) */
    private final Map<String, List<String>> structs = new HashMap<>();

    /** a host variable: the PL/I reference, and its indicator variable's (or null) */
    private static final class Host {
        String ref, ind;
    }

    // ------------------------------------------------------------------ host structures

    /** a DECLARE statement: remember its structures, so that :s can stand for their members */
    void noteDecl(Ast.DeclStmt d) {
        for (DeclItem it : d.items) note(it, it.name);
    }

    private List<String> note(DeclItem it, String qual) {
        List<String> leaves = new ArrayList<>();
        if (it.members.isEmpty()) {
            if (it.attrs.like != null) {
                List<String> src = structs.get(it.attrs.like.fullName());
                if (src != null) {
                    String from = it.attrs.like.fullName();
                    for (String l : src) leaves.add(qual + l.substring(from.length()));
                    structs.put(qual, leaves);
                    structs.putIfAbsent(it.name, leaves);
                    return leaves;
                }
            }
            leaves.add(qual);
            return leaves;
        }
        for (DeclItem m : it.members) {
            if (m.name.equals("*")) continue;
            leaves.addAll(note(m, qual + "." + m.name));
        }
        structs.put(qual, leaves);
        structs.putIfAbsent(it.name, leaves);
        return leaves;
    }

    // ------------------------------------------------------------------ reading the statement

    /** the statement's text, with each host variable replaced by ? (several for a structure) and noted in hosts */
    private final class Text {
        final StringBuilder sql = new StringBuilder();
        final List<Host> hosts = new ArrayList<>();
    }

    private CompileError err(int line, String msg) {
        return new CompileError(line, "EXEC SQL: " + msg);
    }

    /** SQL text: comments dropped, white space outside strings made single blanks */
    private static String normalize(String s) {
        StringBuilder b = new StringBuilder();
        int i = 0, n = s.length();
        boolean space = false;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int j = i + 1;
                while (j < n && s.charAt(j) != c) j++;
                if (space && b.length() > 0) b.append(' ');
                space = false;
                b.append(s, i, Math.min(j + 1, n));
                i = j + 1;
            } else if (c == '-' && i + 1 < n && s.charAt(i + 1) == '-') {
                while (i < n && s.charAt(i) != '\n') i++;
                space = true;
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int j = s.indexOf("*/", i + 2);
                i = j < 0 ? n : j + 2;
                space = true;
            } else if (Character.isWhitespace(c)) {
                space = true;
                i++;
            } else {
                if (space && b.length() > 0) b.append(' ');
                space = false;
                b.append(c);
                i++;
            }
        }
        return b.toString();
    }

    private static boolean identStart(char c) {
        return Lexer.identStart(c);
    }

    /** replace host variables in s by ?; structures by one ? per member, separated by commas */
    private Text hostVars(String s, int line) {
        Text t = new Text();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int j = i + 1;
                while (j < n && s.charAt(j) != c) j++;
                t.sql.append(s, i, Math.min(j + 1, n));
                i = j + 1;
                continue;
            }
            if (c == ':' && i + 1 < n && identStart(s.charAt(i + 1))) {
                int[] end = new int[1];
                String ref = hostRef(s, i + 1, end, line);
                i = end[0];
                String ind = null;
                int k = i;
                while (k < n && s.charAt(k) == ' ') k++;
                if (s.regionMatches(true, k, "INDICATOR", 0, 9) && (k + 9 >= n || !Lexer.identPart(s.charAt(k + 9)))) {
                    k += 9;
                    while (k < n && s.charAt(k) == ' ') k++;
                    if (k >= n || s.charAt(k) != ':') throw err(line, "INDICATOR must be followed by an indicator variable (:name)");
                }
                if (k < n && s.charAt(k) == ':' && k + 1 < n && identStart(s.charAt(k + 1))) {
                    ind = hostRef(s, k + 1, end, line);
                    i = end[0];
                }
                List<String> members = structs.get(ref.toUpperCase(Locale.ROOT));
                if (members != null && members.size() > 0 && !(members.size() == 1 && members.get(0).equalsIgnoreCase(ref))) {
                    for (int m = 0; m < members.size(); m++) {
                        Host h = new Host();
                        h.ref = members.get(m);
                        if (ind != null) h.ind = ind + "(" + (m + 1) + ")";
                        t.hosts.add(h);
                        t.sql.append(m == 0 ? "?" : ", ?");
                    }
                } else {
                    Host h = new Host();
                    h.ref = ref;
                    h.ind = ind;
                    t.hosts.add(h);
                    t.sql.append('?');
                }
                continue;
            }
            t.sql.append(c);
            i++;
        }
        return t;
    }

    /** a host variable's name at from: a qualified name, with subscripts if any; end[0] is where it ends */
    private static String hostRef(String s, int from, int[] end, int line) {
        int i = from, n = s.length();
        StringBuilder b = new StringBuilder();
        while (true) {
            int st = i;
            while (i < n && Lexer.identPart(s.charAt(i))) i++;
            b.append(s, st, i);
            if (i + 1 < n && s.charAt(i) == '.' && identStart(s.charAt(i + 1))) {
                b.append('.');
                i++;
                continue;
            }
            break;
        }
        if (i < n && s.charAt(i) == '(') {
            int depth = 0, st = i;
            while (i < n) {
                char c = s.charAt(i);
                if (c == '(') depth++;
                else if (c == ')' && --depth == 0) {
                    i++;
                    break;
                }
                i++;
            }
            b.append(s, st, i);
        }
        end[0] = i;
        return b.toString().toUpperCase(Locale.ROOT);
    }

    /** the words of s at parenthesis depth 0, outside strings, upper-cased, with where each starts */
    private static List<int[]> words(String s, List<String> out) {
        List<int[]> at = new ArrayList<>();
        int i = 0, n = s.length(), depth = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"') {
                int j = i + 1;
                while (j < n && s.charAt(j) != c) j++;
                i = j + 1;
            } else if (c == '(') {
                depth++;
                i++;
            } else if (c == ')') {
                depth--;
                i++;
            } else if (identStart(c) && (i == 0 || !Lexer.identPart(s.charAt(i - 1)) && s.charAt(i - 1) != ':')) {
                int j = i;
                while (j < n && Lexer.identPart(s.charAt(j))) j++;
                if (depth == 0) {
                    out.add(s.substring(i, j).toUpperCase(Locale.ROOT));
                    at.add(new int[] {i, j});
                }
                i = j;
            } else {
                i++;
            }
        }
        return at;
    }

    // ------------------------------------------------------------------ the PL/I it becomes

    private static String str(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    private static void bind(StringBuilder o, List<Host> hosts) {
        for (Host h : hosts) {
            if (h.ind != null) o.append("IF ").append(h.ind).append(" < 0 THEN CALL PLISQL$INNULL(); ELSE ");
            o.append("CALL PLISQL$IN(").append(h.ref).append("); ");
        }
    }

    private static void into(StringBuilder o, List<Host> hosts) {
        for (int k = 0; k < hosts.size(); k++) {
            Host h = hosts.get(k);
            int col = k + 1;
            o.append("IF PLISQL$GOT(").append(col).append(h.ind != null ? ", '1'B" : ", '0'B").append(") THEN ")
                    .append(h.ref).append(" = PLISQL$STR(").append(col).append("); ");
            if (h.ind != null) o.append("IF PLISQL$CODE() >= 0 THEN ").append(h.ind).append(" = PLISQL$IND(").append(col).append("); ");
        }
    }

    /** the end of an executable statement: the SQLCA, then the WHENEVER actions */
    private String finish(StringBuilder o) {
        if (sqlca) {
            o.append("SQLCA.SQLCODE = PLISQL$CODE(); SQLCA.SQLSTATE = PLISQL$STATE(); SQLCA.SQLERRM = PLISQL$ERRM(); ")
                    .append("SQLCA.SQLERRD(3) = PLISQL$ROWS(); SQLCA.SQLWARN0 = PLISQL$WARN(); ");
        }
        if (onError != null) o.append("IF PLISQL$CODE() < 0 THEN GO TO ").append(onError).append("; ");
        if (onNotFound != null) o.append("IF PLISQL$CODE() = 100 THEN GO TO ").append(onNotFound).append("; ");
        if (onWarning != null) o.append("IF PLISQL$CODE() > 0 & PLISQL$CODE() ^= 100 THEN GO TO ").append(onWarning).append("; ");
        return "DO; " + o + "END;";
    }

    /** a host variable or a string constant: the PL/I expression for the text it gives */
    private Host operand(String s, String what, int line) {
        s = s.trim();
        if (s.startsWith("'")) {
            Host h = new Host();
            h.ref = s;
            return h;
        }
        Text t = hostVars(s, line);
        if (t.hosts.size() != 1 || !t.sql.toString().trim().equals("?"))
            throw err(line, what + " must be a host variable (:name) or a string constant");
        return t.hosts.get(0);
    }

    private static final String SQLCA_DECL = "DCL 1 SQLCA, 2 SQLCAID CHAR(8) INIT('SQLCA'), 2 SQLCABC FIXED BIN(31) INIT(136),"
            + " 2 SQLCODE FIXED BIN(31) INIT(0), 2 SQLERRM CHAR(70) VARYING INIT(''), 2 SQLERRP CHAR(8) INIT(''),"
            + " 2 SQLERRD(6) FIXED BIN(31) INIT((6) 0),"
            + " 2 SQLWARN, 3 (SQLWARN0, SQLWARN1, SQLWARN2, SQLWARN3, SQLWARN4, SQLWARN5, SQLWARN6, SQLWARN7) CHAR(1) INIT(' '),"
            + " 2 SQLEXT, 3 (SQLWARN8, SQLWARN9, SQLWARNA) CHAR(1) INIT(' '), 3 SQLSTATE CHAR(5) INIT('00000');";

    /** EXEC SQL INCLUDE SQLDA: DB2's SQL descriptor area, as its PL/I declaration has it */
    /** whether EXEC SQL INCLUDE SQLDA has been seen, which declares SQLDA2 (the extended SQLVARs) */
    private boolean sqlda2;

    private static String sqldaDecl() {
        return "DCL 1 SQLDA BASED(SQLDAPTR), 2 SQLDAID CHAR(8), 2 SQLDABC FIXED BIN(31),"
            + " 2 SQLN FIXED BIN(15), 2 SQLD FIXED BIN(15), 2 SQLVAR(SQLSIZE REFER(SQLN)), 3 SQLTYPE FIXED BIN(15),"
            + " 3 SQLLEN FIXED BIN(15), 3 SQLDATA POINTER, 3 SQLIND POINTER, 3 SQLNAME CHAR(30) VARYING,"
            // the extended SQLDA: SQLVAR2(SQLD + k), over SQLVAR(SQLD + k), is the extended SQLVAR of column k. With
            // its bounds given by REFER, it is laid over SQLDA member by member, not byte by byte: SQLLONGL is where
            // SQLTYPE is, SQLRSVDL SQLLEN, SQLDATAL SQLDATA, SQLRSVDP (which IBM's has not) SQLIND, SQLTNAME SQLNAME
            + " 1 SQLDA2 BASED(SQLDAPTR), 2 SQLDAID2 CHAR(8), 2 SQLDABC2 FIXED BIN(31),"
            + " 2 SQLN2 FIXED BIN(15), 2 SQLD2 FIXED BIN(15), 2 SQLVAR2(SQLSIZE REFER(SQLN2)),"
            + " 3 SQLBIGLEN, 4 SQLLONGL FIXED BIN(31), 4 SQLRSVDL FIXED BIN(31), 3 SQLDATAL POINTER, 3 SQLRSVDP POINTER,"
            + " 3 SQLTNAME CHAR(30) VARYING,"
            + " SQLSIZE FIXED BIN(15), SQLDAPTR POINTER,"
            + " SQLTRIPLED CHAR(1) STATIC INIT('3'), SQLDOUBLED CHAR(1) STATIC INIT('2'), SQLSINGLED CHAR(1) STATIC INIT(' ');";
    }

    /** :name of an SQLDA (in s from index from, up to index to): its PL/I reference */
    private String descriptor(String s, int from, int to, String what, int line) {
        String t = s.substring(from, to).trim();
        if (!t.matches(":\\s*[A-Za-z_$#@][A-Za-z0-9_$#@]*(\\s*(\\.|->)\\s*[A-Za-z_$#@][A-Za-z0-9_$#@]*)*"))
            throw err(line, what + " must be the name of an SQLDA (:name, or :pointer->name)");
        return t.substring(1).replaceAll("\\s+", "");
    }

    /** DESCRIBE of prepared statement name into SQLDA d: SQLD, and an SQLVAR for each column (or parameter) */
    private void describeInto(StringBuilder o, String name, boolean input, String d) {
        String v = d + ".SQLVAR(PLISQL$K)", x = "PLISQL$P->SQLDA2.SQLVAR2(" + d + ".SQLD + PLISQL$K)";
        // doubled: '2' or '3' in byte 7 of SQLDAID asks for the extended SQLVARs (SQLVAR2), after the SQLD SQLVARs
        o.append("PLISQL$L = INDEX('23', SUBSTR(").append(d).append(".SQLDAID, 7, 1)); ");
        o.append("CALL PLISQL$DESCRIBE(").append(str(name)).append(", ").append(input ? 1 : 0).append("); ");
        o.append("IF PLISQL$CODE() >= 0 THEN DO; ")
                .append("IF PLISQL$L = 0 THEN ").append(d).append(".SQLDAID = 'SQLDA'; ELSE ")
                .append(d).append(".SQLDAID = 'SQLDA ' || SUBSTR(").append(d).append(".SQLDAID, 7, 1); ")
                .append(d).append(".SQLDABC = STORAGE(").append(d).append("); ")
                .append(d).append(".SQLD = PLISQL$DCOUNT(); ")
                .append("PLISQL$L = PLISQL$DFITS(").append(d).append(".SQLN, PLISQL$L); ")
                .append("IF PLISQL$L > 0 THEN DO PLISQL$K = 1 TO ").append(d).append(".SQLD; ")
                .append(v).append(".SQLTYPE = PLISQL$DTYPE(PLISQL$K); ")
                .append(v).append(".SQLLEN = PLISQL$DLEN(PLISQL$K); ")
                .append(v).append(".SQLNAME = PLISQL$DNAME(PLISQL$K); ")
                // the extended SQLVAR (SQLDA2, which INCLUDE SQLDA declares): SQLLONGL, the length of a LOB
                .append(sqlda2 ? "IF PLISQL$L = 2 THEN DO; PLISQL$P = ADDR(" + d + "); "
                        + x + ".SQLLONGL = PLISQL$DLONG(PLISQL$K); " + x + ".SQLRSVDL = 0; "
                        + x + ".SQLDATAL = NULL(); " + x + ".SQLRSVDP = NULL(); " + x + ".SQLTNAME = ''; END; " : "")
                .append("END; END; ");
    }

    /**
     * In a loop on PLISQL$K over the SQLVARs of d: PLISQL$L is SQLLONGL of the extended SQLVAR, if the SQLDA is
     * doubled (else 0). The extended SQLVARs are known only with INCLUDE SQLDA, which declares SQLDA2.
     */
    private String longl(String d) {
        if (!sqlda2) return "PLISQL$L = 0; ";
        return "PLISQL$L = 0; IF " + d + ".SQLN >= 2 * " + d + ".SQLD THEN IF INDEX('23', SUBSTR(" + d
                + ".SQLDAID, 7, 1)) > 0 THEN DO; PLISQL$P = ADDR(" + d + "); PLISQL$L = PLISQL$P->SQLDA2.SQLVAR2("
                + d + ".SQLD + PLISQL$K).SQLLONGL; END; ";
    }

    /** USING DESCRIPTOR d on OPEN and EXECUTE: the values its SQLVARs point to, for the statement's ? markers */
    private void bindDescriptor(StringBuilder o, String d) {
        String v = d + ".SQLVAR(PLISQL$K)";
        o.append("DO PLISQL$K = 1 TO ").append(d).append(".SQLD; ").append(longl(d)).append("CALL PLISQL$FROMVAR(")
                .append(v).append(".SQLTYPE, ").append(v).append(".SQLLEN, ").append(v).append(".SQLDATA, ")
                .append(v).append(".SQLIND, PLISQL$L); END; ");
    }

    /** DESCRIBE [OUTPUT | INPUT] statement-name INTO :sqlda [USING NAMES | LABELS | ANY | BOTH] */
    private String describe(String s, List<String> w, List<int[]> at, int line) {
        int k = 1;
        boolean input = false;
        if (k < w.size() && (w.get(k).equals("INPUT") || w.get(k).equals("OUTPUT"))) input = w.get(k++).equals("INPUT");
        if (k + 1 >= w.size() || !w.get(k + 1).equals("INTO"))
            throw err(line, "expected DESCRIBE [INPUT] statement-name INTO :sqlda");
        String name = w.get(k);
        int u = w.indexOf("USING");
        String d = descriptor(s, at.get(k + 1)[1], u > k ? at.get(u)[0] : s.length(), "the SQLDA of DESCRIBE", line);
        StringBuilder o = new StringBuilder();
        describeInto(o, name, input, d);
        return finish(o);
    }

    /**
     * The PL/I for one EXEC SQL statement (text: what follows EXEC SQL, up to its ';'): one statement, a DO
     * group for an executable one, a DECLARE for INCLUDE SQLCA, or ';' for one that only declares.
     */
    String translate(String text, int line) {
        String s = normalize(text);
        List<String> w = new ArrayList<>();
        List<int[]> at = words(s, w);
        if (w.isEmpty()) throw err(line, "the statement is empty");
        String verb = w.get(0);
        StringBuilder o = new StringBuilder();
        switch (verb) {
            case "INCLUDE": {
                String what = w.size() > 1 ? w.get(1) : "";
                if (what.equals("SQLCA")) {
                    sqlca = true;
                    return SQLCA_DECL;
                }
                if (what.equals("SQLDA")) {
                    sqlda2 = true;
                    return sqldaDecl();
                }
                throw err(line, "INCLUDE " + what + ": use %INCLUDE " + what + "; for host variable declarations");
            }
            case "BEGIN":
            case "END":
                if (w.size() >= 3 && w.get(1).equals("DECLARE") && w.get(2).equals("SECTION")) return ";";
                break;
            case "WHENEVER":
                return whenever(s, w, line);
            case "DECLARE":
                return declare(s, w, at, line);
            case "OPEN":
                return open(s, w, at, line);
            case "FETCH":
                return fetch(s, w, at, line);
            case "CLOSE": {
                if (w.size() != 2) throw err(line, "expected CLOSE cursor-name");
                cursor(w.get(1), line);
                o.append("CALL PLISQL$CLOSE(").append(str(w.get(1))).append("); ");
                return finish(o);
            }
            case "COMMIT":
            case "ROLLBACK":
                if (w.size() == 1 || w.size() == 2 && w.get(1).equals("WORK")) {
                    o.append("CALL PLISQL$").append(verb).append("(); ");
                    return finish(o);
                }
                break; // ROLLBACK TO SAVEPOINT ...: as the database has it
            case "CONNECT":
                return connect(s, w, at, line);
            case "DISCONNECT":
            case "RELEASE": {
                // DISCONNECT [name | :host | CURRENT | ALL [SQL]]
                List<String> rest = new ArrayList<>(w.subList(1, w.size()));
                if (!rest.isEmpty() && rest.get(rest.size() - 1).equals("SQL")) rest.remove(rest.size() - 1);
                String tail = s.substring(at.get(0)[1]).trim().replaceFirst("(?i)\\s*\\bSQL$", "");
                if (tail.isEmpty() || rest.size() == 1 && rest.get(0).equals("CURRENT"))
                    o.append("CALL PLISQL$DISCONNECT(); ");
                else if (tail.startsWith(":")) o.append("CALL PLISQL$DISCONNECT(").append(operand(tail, verb, line).ref).append("); ");
                else if (rest.size() == 1 && tail.equalsIgnoreCase(rest.get(0))) o.append("CALL PLISQL$DISCONNECT(").append(str(rest.get(0))).append("); ");
                else throw err(line, "expected " + verb + " [connection-name | CURRENT | ALL]");
                return finish(o);
            }
            case "CALL":
                return call(s, line);
            case "PREPARE":
                return prepare(s, w, at, line);
            case "EXECUTE":
                return execute(s, w, at, line);
            case "DESCRIBE":
                return describe(s, w, at, line);
            case "SELECT":
                return selectInto(s, w, at, line);
            case "VALUES": {
                int k = w.indexOf("INTO");
                if (k < 0) break;
                Text into = hostVars(s.substring(at.get(k)[1]), line);
                return query(hostVars(s.substring(0, at.get(k)[0]), line), into, line);
            }
            case "SET":
                if (w.size() >= 2 && w.get(1).equals("CONNECTION")) {
                    String tail = s.substring(at.get(1)[1]).trim();
                    if (tail.startsWith(":")) o.append("CALL PLISQL$SETCONNECTION(").append(operand(tail, "SET CONNECTION", line).ref).append("); ");
                    else if (w.size() == 3 && tail.equalsIgnoreCase(w.get(2))) o.append("CALL PLISQL$SETCONNECTION(").append(str(w.get(2))).append("); ");
                    else throw err(line, "expected SET CONNECTION connection-name");
                    return finish(o);
                }
                if (s.length() > 4 && s.substring(3).trim().startsWith(":")) {
                    // SET :x = expression: the value of VALUES (expression)
                    int eq = s.indexOf('=');
                    if (eq < 0) throw err(line, "expected SET :host-variable = expression");
                    Text into = hostVars(s.substring(4, eq), line);
                    return query(hostVars("VALUES (" + s.substring(eq + 1).trim() + ")", line), into, line);
                }
                break;
            default:
                break;
        }
        int wc = w.indexOf("CURRENT");
        if (wc > 0 && w.get(wc - 1).equals("WHERE") && wc + 1 < w.size() && w.get(wc + 1).equals("OF"))
            return positioned(s, w, at, wc, line);
        // INSERT, UPDATE, DELETE, CREATE, ...: run it as the database has it
        Text t = hostVars(s, line);
        o.append("CALL PLISQL$START(").append(str(t.sql.toString())).append("); ");
        bind(o, t.hosts);
        o.append("CALL PLISQL$EXEC(); ");
        return finish(o);
    }

    /**
     * UPDATE table SET column = value, ... WHERE CURRENT OF cursor, DELETE FROM table WHERE CURRENT OF cursor:
     * through the cursor's rows (it must be declared FOR UPDATE). A value that is not a host variable, a constant or
     * NULL is an SQL expression, worked out by the database with the values of the cursor's row.
     */
    private String positioned(String s, List<String> w, List<int[]> at, int wc, int line) {
        String verb = w.get(0);
        if (wc + 3 != w.size()) throw err(line, "expected WHERE CURRENT OF cursor-name at the end of the " + verb);
        String name = w.get(wc + 2);
        Cursor c = cursor(name, line);
        if (!c.updatable)
            throw err(line, "WHERE CURRENT OF " + name + " needs a cursor declared with FOR UPDATE (DECLARE " + name
                    + " CURSOR FOR SELECT ... FOR UPDATE)");
        StringBuilder o = new StringBuilder();
        if (verb.equals("DELETE")) {
            o.append("CALL PLISQL$START(''); CALL PLISQL$DELETECURRENT(").append(str(name)).append("); ");
            return finish(o);
        }
        if (!verb.equals("UPDATE")) throw err(line, "WHERE CURRENT OF is for UPDATE and DELETE");
        int set = w.indexOf("SET");
        if (set < 0 || set > wc) throw err(line, "expected UPDATE table SET column = value, ... WHERE CURRENT OF " + name);
        String list = s.substring(at.get(set)[1], at.get(wc - 1)[0]);
        o.append("CALL PLISQL$START(''); ");
        for (String item : splitTop(list)) {
            int eq = item.indexOf('=');
            String col = eq < 0 ? "" : item.substring(0, eq).trim();
            if (!col.matches("[A-Za-z_$#@][A-Za-z0-9_$#@]*"))
                throw err(line, "expected column = value in the SET of a positioned UPDATE, not " + item.trim());
            String v = item.substring(eq + 1).trim();
            if (v.isEmpty()) throw err(line, "expected a value for " + col + " in the SET of a positioned UPDATE");
            boolean constant = v.equalsIgnoreCase("NULL") || v.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([Ee][+-]?\\d+)?")
                    || v.matches("'([^']|'')*'");
            Text t = constant ? null : hostVars(v, line);
            if (t != null && !(t.hosts.size() == 1 && t.sql.toString().trim().equals("?"))) {
                // an SQL expression, such as N + 1: the database works it out from the cursor's row (see Sql.setExpr)
                o.append("CALL PLISQL$SETEXPR(").append(str(col.toUpperCase(Locale.ROOT))).append(", ")
                        .append(str(t.sql.toString())).append("); ");
                bind(o, t.hosts);
                continue;
            }
            o.append("CALL PLISQL$SETCOLUMN(").append(str(col.toUpperCase(Locale.ROOT))).append("); ");
            if (v.equalsIgnoreCase("NULL")) o.append("CALL PLISQL$INNULL(); ");
            else if (v.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([Ee][+-]?\\d+)?") || v.matches("'([^']|'')*'"))
                o.append("CALL PLISQL$IN(").append(v).append("); ");
            else bind(o, t.hosts);
        }
        o.append("CALL PLISQL$UPDATECURRENT(").append(str(name)).append("); ");
        return finish(o);
    }

    /** s split at its commas that are outside parentheses and strings */
    private static List<String> splitTop(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'') {
                int j = s.indexOf('\'', i + 1);
                while (j >= 0 && j + 1 < s.length() && s.charAt(j + 1) == '\'') j = s.indexOf('\'', j + 2);
                i = j < 0 ? s.length() : j;
            } else if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) {
                out.add(s.substring(from, i));
                from = i + 1;
            }
        }
        out.add(s.substring(from));
        return out;
    }

    /** CALL procedure [(arguments)]: the host variables that are output parameters get their values back */
    private String call(String s, int line) {
        Text t = hostVars(s, line);
        StringBuilder o = new StringBuilder();
        o.append("CALL PLISQL$START(").append(str(t.sql.toString())).append("); ");
        bind(o, t.hosts);
        o.append("CALL PLISQL$CALL(); ");
        for (int k = 0; k < t.hosts.size(); k++) {
            Host h = t.hosts.get(k);
            int col = k + 1;
            o.append("IF PLISQL$ISOUT(").append(col).append(") THEN DO; ");
            o.append("IF PLISQL$GOT(").append(col).append(h.ind != null ? ", '1'B" : ", '0'B").append(") THEN ")
                    .append(h.ref).append(" = PLISQL$STR(").append(col).append("); ");
            if (h.ind != null) o.append("IF PLISQL$CODE() >= 0 THEN ").append(h.ind).append(" = PLISQL$IND(").append(col).append("); ");
            o.append("END; ");
        }
        return finish(o);
    }

    private String whenever(String s, List<String> w, int line) {
        int k = 1;
        String cond;
        if (w.size() > 2 && w.get(1).equals("NOT") && w.get(2).equals("FOUND")) {
            cond = "NOT FOUND";
            k = 3;
        } else if (w.size() > 1 && (w.get(1).equals("SQLERROR") || w.get(1).equals("SQLWARNING"))) {
            cond = w.get(1);
            k = 2;
        } else {
            throw err(line, "expected WHENEVER SQLERROR, SQLWARNING or NOT FOUND");
        }
        String label;
        if (w.size() == k + 1 && w.get(k).equals("CONTINUE")) {
            label = null;
        } else if (w.size() == k + 3 && w.get(k).equals("GO") && w.get(k + 1).equals("TO")) {
            label = w.get(k + 2);
        } else if (w.size() == k + 2 && (w.get(k).equals("GOTO") || w.get(k).equals("GO"))) {
            label = w.get(k + 1);
        } else {
            throw err(line, "WHENEVER " + cond + " must be followed by CONTINUE or GO TO label");
        }
        if (cond.equals("SQLERROR")) onError = label;
        else if (cond.equals("SQLWARNING")) onWarning = label;
        else onNotFound = label;
        return ";";
    }

    private Cursor cursor(String name, int line) {
        Cursor c = cursors.get(name);
        if (c == null) throw err(line, "cursor " + name + " is not declared (DECLARE " + name + " CURSOR FOR ... must come first)");
        return c;
    }

    private String declare(String s, List<String> w, List<int[]> at, int line) {
        if (w.size() >= 3 && w.get(2).equals("TABLE")) return ";"; // documentation for the precompiler
        if (w.size() >= 2 && w.get(w.size() - 1).equals("STATEMENT")) return ";";
        int cu = w.indexOf("CURSOR");
        if (cu >= 2 && w.size() >= cu + 2) {
            int f = w.indexOf("FOR");
            if (f < 0 || f + 1 >= w.size()) throw err(line, "expected DECLARE cursor-name CURSOR FOR select-statement");
            Cursor c = new Cursor();
            // DECLARE c [INSENSITIVE | SENSITIVE [STATIC | DYNAMIC] | ASENSITIVE] [NO] SCROLL CURSOR
            // [WITH HOLD | WITHOUT HOLD] [WITH RETURN ... | WITHOUT RETURN] FOR ...
            for (int k = 2; k < cu; k++) {
                String x = w.get(k);
                if (x.equals("SCROLL")) c.scroll = !(k > 2 && w.get(k - 1).equals("NO"));
                else if (!x.matches("INSENSITIVE|SENSITIVE|ASENSITIVE|STATIC|DYNAMIC|NO"))
                    throw err(line, "expected DECLARE " + w.get(1) + " [INSENSITIVE | SENSITIVE] [SCROLL] CURSOR ..., not " + x);
            }
            for (int k = cu + 1; k < f; k++) {
                String x = w.get(k);
                if (x.equals("HOLD")) c.hold = w.get(k - 1).equals("WITH");
                else if (!x.matches("WITH|WITHOUT|RETURN|TO|CALLER|CLIENT|ROWSET|POSITIONING"))
                    throw err(line, "expected WITH HOLD or WITH RETURN after CURSOR, not " + x);
            }
            String q = s.substring(at.get(f)[1]).trim();
            if (f + 2 == w.size() && !w.get(f + 1).equals("SELECT") && !w.get(f + 1).equals("VALUES")
                    && !w.get(f + 1).equals("WITH")) {
                c.stmt = w.get(f + 1);
            } else {
                Text t = hostVars(q, line);
                if (t.sql.toString().matches("(?is).*\\bINTO\\s*\\?.*"))
                    throw err(line, "the SELECT of a cursor has no INTO: name the host variables on FETCH");
                c.sql = t.sql.toString();
                c.in = t.hosts;
                // FOR UPDATE [OF columns]: its rows can be changed through the cursor
                c.updatable = c.sql.matches("(?is).*\\bFOR\\s+UPDATE\\b.*");
            }
            if (c.stmt != null) c.updatable = true; // a prepared statement: perhaps FOR UPDATE (the database says, if not)
            cursors.put(w.get(1), c);
            return ";";
        }
        throw err(line, "expected DECLARE name CURSOR FOR ..., DECLARE name TABLE or DECLARE name STATEMENT");
    }

    private String open(String s, List<String> w, List<int[]> at, int line) {
        if (w.size() < 2) throw err(line, "expected OPEN cursor-name");
        String name = w.get(1);
        Cursor c = cursor(name, line);
        StringBuilder o = new StringBuilder();
        List<Host> using = new ArrayList<>();
        if (w.size() > 2) {
            if (!w.get(2).equals("USING") || c.stmt == null)
                throw err(line, c.stmt == null ? "the cursor's host variables are named in its DECLARE: expected OPEN " + name
                        : "expected OPEN " + name + " [USING :host-variable, ...]");
            if (w.size() > 3 && w.get(3).equals("DESCRIPTOR")) {
                o.append("CALL PLISQL$STARTPREPARED(").append(str(c.stmt)).append("); ");
                bindDescriptor(o, descriptor(s, at.get(3)[1], s.length(), "the SQLDA of OPEN ... USING DESCRIPTOR", line));
                o.append("CALL PLISQL$OPEN(").append(str(name));
                if (c.flags() != 0) o.append(", ").append(c.flags());
                o.append("); ");
                return finish(o);
            }
            using = hostVars(s.substring(at.get(2)[1]), line).hosts;
        }
        if (c.stmt != null) o.append("CALL PLISQL$STARTPREPARED(").append(str(c.stmt)).append("); ");
        else o.append("CALL PLISQL$START(").append(str(c.sql)).append("); ");
        bind(o, c.stmt != null ? using : c.in);
        o.append("CALL PLISQL$OPEN(").append(str(name));
        if (c.flags() != 0) o.append(", ").append(c.flags());
        o.append("); ");
        return finish(o);
    }

    private static final String ORIENTATIONS = "NEXT|PRIOR|FIRST|LAST|CURRENT|BEFORE|AFTER|ABSOLUTE|RELATIVE";

    /** FETCH [orientation] [FROM] cursor [INTO :host-variable, ...] */
    private String fetch(String s, List<String> w, List<int[]> at, int line) {
        int k = 1;
        String how = "NEXT", n = "0";
        if (k < w.size() && w.get(k).matches("SENSITIVE|INSENSITIVE")) k++;
        if (k < w.size() && w.get(k).matches(ORIENTATIONS) && k + 1 < w.size()) {
            how = w.get(k++);
            if (how.equals("ABSOLUTE") || how.equals("RELATIVE")) {
                // the row: an integer constant or a host variable, before FROM or the cursor's name
                int from = at.get(k - 1)[1], to = k < w.size() ? at.get(k)[0] : s.length();
                String num = s.substring(from, to).trim();
                if (num.isEmpty() && k < w.size()) throw err(line, "FETCH " + how + " needs the row: an integer or a host variable");
                if (num.startsWith(":")) n = operand(num, "the row of FETCH " + how, line).ref;
                else if (num.matches("[+-]?\\d+")) n = num;
                else throw err(line, "FETCH " + how + " needs the row: an integer or a host variable, not " + num);
            }
        }
        if (k < w.size() && w.get(k).equals("FROM")) k++;
        if (k >= w.size()) throw err(line, "expected FETCH cursor-name INTO :host-variable, ...");
        String name = w.get(k);
        Cursor c = cursor(name, line);
        if (!how.equals("NEXT") && !c.scroll)
            throw err(line, "FETCH " + how + " needs a scrollable cursor: DECLARE " + name + " SCROLL CURSOR FOR ...");
        int i = w.indexOf("INTO");
        boolean noRow = how.equals("BEFORE") || how.equals("AFTER");
        // USING DESCRIPTOR :sqlda (or INTO DESCRIPTOR :sqlda): the row goes where its SQLVARs point
        String desc = null;
        int u = i < 0 ? w.indexOf("USING") : i;
        if (u == k + 1 && u + 1 < w.size() && w.get(u + 1).equals("DESCRIPTOR")) {
            if (noRow) throw err(line, "FETCH " + how + " positions the cursor, so it has no USING DESCRIPTOR");
            desc = descriptor(s, at.get(u + 1)[1], s.length(), "the SQLDA of FETCH ... USING DESCRIPTOR", line);
            i = -1;
        }
        if (noRow && i >= 0) throw err(line, "FETCH " + how + " positions the cursor, so it has no INTO");
        if (!noRow && desc == null && i != k + 1) throw err(line, "expected FETCH " + name + " INTO :host-variable, ...");
        if (noRow && k + 1 != w.size()) throw err(line, "expected FETCH " + how + " FROM " + name);
        StringBuilder o = new StringBuilder();
        if (how.equals("NEXT")) o.append("CALL PLISQL$FETCH(").append(str(name)).append("); ");
        else o.append("CALL PLISQL$FETCH(").append(str(name)).append(", ").append(str(how)).append(", BINARY(").append(n).append(", 63)); ");
        if (desc != null) {
            String v = desc + ".SQLVAR(PLISQL$K)";
            o.append("DO PLISQL$K = 1 TO ").append(desc).append(".SQLD; ").append(longl(desc))
                    .append("CALL PLISQL$TOVAR(PLISQL$K, ").append(v).append(".SQLTYPE, ").append(v).append(".SQLLEN, ")
                    .append(v).append(".SQLDATA, ").append(v).append(".SQLIND, PLISQL$L); END; ");
        } else if (!noRow) {
            Text into = hostVars(s.substring(at.get(i)[1]), line);
            if (into.hosts.isEmpty()) throw err(line, "INTO names no host variables");
            into(o, into.hosts);
        }
        return finish(o);
    }

    private String selectInto(String s, List<String> w, List<int[]> at, int line) {
        int i = w.indexOf("INTO");
        if (i < 0) throw err(line, "a SELECT needs INTO :host-variable, ... (or DECLARE a cursor for it)");
        int end = s.length();
        for (int k = i + 1; k < w.size(); k++) {
            if (w.get(k).equals("FROM")) {
                end = at.get(k)[0];
                break;
            }
        }
        Text into = hostVars(s.substring(at.get(i)[1], end), line);
        Text q = hostVars(s.substring(0, at.get(i)[0]) + s.substring(end), line);
        return query(q, into, line);
    }

    /** a query that gives one row, assigned to into's host variables */
    private String query(Text q, Text into, int line) {
        if (into.hosts.isEmpty()) throw err(line, "INTO names no host variables");
        StringBuilder o = new StringBuilder();
        o.append("CALL PLISQL$START(").append(str(q.sql.toString().trim())).append("); ");
        bind(o, q.hosts);
        o.append("CALL PLISQL$SELECT(); ");
        into(o, into.hosts);
        return finish(o);
    }

    private String connect(String s, List<String> w, List<int[]> at, int line) {
        StringBuilder o = new StringBuilder();
        if (w.size() == 2 && w.get(1).equals("RESET")) {
            o.append("CALL PLISQL$DISCONNECT(); ");
            return finish(o);
        }
        if (w.size() < 2 || !w.get(1).equals("TO") || at.size() < 2)
            throw err(line, "expected CONNECT TO :url [USER :user USING :password] (or CONNECT RESET)");
        int u = w.indexOf("USER"), p = w.indexOf("USING"), as = w.indexOf("AS");
        if (as > 0 && u > 0 && as > u) throw err(line, "expected CONNECT TO :url AS name USER :user USING :password");
        String target = s.substring(at.get(1)[1], as > 0 ? at.get(as)[0] : u > 0 ? at.get(u)[0] : s.length());
        Host t = operand(target, "the database to CONNECT TO", line);
        String name = null;
        if (as > 0) {
            // AS name, or AS :host-variable
            String n = s.substring(at.get(as)[1], u > 0 ? at.get(u)[0] : s.length()).trim();
            if (n.startsWith(":")) name = operand(n, "the connection name", line).ref;
            else if (n.matches("[A-Za-z_$#@][A-Za-z0-9_$#@]*")) name = str(n.toUpperCase(Locale.ROOT));
            else if (n.startsWith("'")) name = n;
            else throw err(line, "expected CONNECT TO ... AS connection-name");
        }
        if (u > 0) {
            if (p < u) throw err(line, "expected CONNECT TO :url USER :user USING :password");
            Host us = operand(s.substring(at.get(u)[1], at.get(p)[0]), "USER", line);
            Host pw = operand(s.substring(at.get(p)[1]), "USING", line);
            if (name != null) o.append("CALL PLISQL$CONNECTAS(").append(t.ref).append(", ").append(name).append(", ").append(us.ref).append(", ").append(pw.ref).append("); ");
            else o.append("CALL PLISQL$CONNECT(").append(t.ref).append(", ").append(us.ref).append(", ").append(pw.ref).append("); ");
        } else if (name != null) {
            o.append("CALL PLISQL$CONNECTAS(").append(t.ref).append(", ").append(name).append(", '', ''); ");
        } else {
            o.append("CALL PLISQL$CONNECT(").append(t.ref).append("); ");
        }
        return finish(o);
    }

    private String prepare(String s, List<String> w, List<int[]> at, int line) {
        int f = w.indexOf("FROM");
        if (w.size() < 3 || f < 0) throw err(line, "expected PREPARE statement-name FROM :host-variable");
        String d = null;
        if (w.get(2).equals("INTO")) {
            // PREPARE s INTO :sqlda [USING NAMES | ...] FROM ...: then DESCRIBE s INTO :sqlda
            int u = w.indexOf("USING");
            d = descriptor(s, at.get(2)[1], u > 2 && u < f ? at.get(u)[0] : at.get(f)[0], "the SQLDA of PREPARE ... INTO", line);
        }
        Host src = operand(s.substring(at.get(f)[1]), "the statement text of PREPARE", line);
        StringBuilder o = new StringBuilder();
        o.append("CALL PLISQL$PREPARE(").append(str(w.get(1))).append(", ").append(src.ref).append("); ");
        if (d != null) {
            o.append("IF PLISQL$CODE() >= 0 THEN DO; ");
            describeInto(o, w.get(1), false, d);
            o.append("END; ");
        }
        return finish(o);
    }

    private String execute(String s, List<String> w, List<int[]> at, int line) {
        StringBuilder o = new StringBuilder();
        if (w.size() >= 2 && w.get(1).equals("IMMEDIATE")) {
            Host src = operand(s.substring(at.get(1)[1]), "the statement text of EXECUTE IMMEDIATE", line);
            o.append("CALL PLISQL$IMMEDIATE(").append(src.ref).append("); ");
            return finish(o);
        }
        if (w.size() < 2) throw err(line, "expected EXECUTE statement-name [USING :host-variable, ...]");
        List<Host> using = new ArrayList<>();
        if (w.size() > 2) {
            if (!w.get(2).equals("USING")) throw err(line, "expected EXECUTE " + w.get(1) + " [USING :host-variable, ...]");
            if (w.size() > 3 && w.get(3).equals("DESCRIPTOR")) {
                o.append("CALL PLISQL$STARTPREPARED(").append(str(w.get(1))).append("); ");
                bindDescriptor(o, descriptor(s, at.get(3)[1], s.length(), "the SQLDA of EXECUTE ... USING DESCRIPTOR", line));
                o.append("CALL PLISQL$EXEC(); ");
                return finish(o);
            }
            using = hostVars(s.substring(at.get(2)[1]), line).hosts;
        }
        o.append("CALL PLISQL$STARTPREPARED(").append(str(w.get(1))).append("); ");
        bind(o, using);
        o.append("CALL PLISQL$EXEC(); ");
        return finish(o);
    }

    private static final java.util.regex.Pattern INCLUDE = java.util.regex.Pattern.compile(
            "(?i)EXEC\\s+SQL\\s+INCLUDE\\s+([A-Za-z_$#@][A-Za-z0-9_$#@]*)\\s*;");

    /**
     * EXEC SQL INCLUDE member; (other than SQLCA and SQLDA) becomes %INCLUDE member;, so that the
     * preprocessor includes the member (host variable declarations, such as DCLGEN makes) as it does any.
     */
    static String includes(String text) {
        if (text.toUpperCase(Locale.ROOT).indexOf("INCLUDE") < 0) return text;
        StringBuilder b = new StringBuilder();
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int j = text.indexOf("*/", i + 2);
                j = j < 0 ? n : j + 2;
                b.append(text, i, j);
                i = j;
            } else if (c == '\'' || c == '"') {
                int j = text.indexOf(c, i + 1);
                j = j < 0 ? n : j + 1;
                b.append(text, i, j);
                i = j;
            } else if ((c == 'E' || c == 'e') && (i == 0 || !Lexer.identPart(text.charAt(i - 1)))) {
                java.util.regex.Matcher m = INCLUDE.matcher(text).region(i, n);
                if (m.lookingAt() && !m.group(1).equalsIgnoreCase("SQLCA") && !m.group(1).equalsIgnoreCase("SQLDA")) {
                    String all = m.group();
                    // the same number of lines, so that line numbers stay as they were
                    StringBuilder nl = new StringBuilder();
                    for (int k = 0; k < all.length(); k++) if (all.charAt(k) == '\n') nl.append('\n');
                    b.append("%INCLUDE ").append(m.group(1)).append(';').append(nl);
                    i = m.end();
                } else {
                    b.append(c);
                    i++;
                }
            } else {
                b.append(c);
                i++;
            }
        }
        return b.toString();
    }
}
