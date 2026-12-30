package pli.db;

import pli.runtime.RT;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * EXEC SQL at run time: the compiler turns each EXEC SQL statement into calls of these methods
 * (OPTIONS(JAVA) entries named PLISQL$..., see pli/include/plisql.inc), as IBM's SQL preprocessor turns
 * them into calls of DB2.
 *
 * <p>As with DB2, an error does not raise a condition: it sets SQLCODE and SQLSTATE, which the program
 * tests (or WHENEVER tests for it). SQLCODE is 0 when the statement worked, 100 when there was no row,
 * and negative for an error: DB2's numbers for the errors this class finds itself (-305 NULL without an
 * indicator, -811 more than one row, -501 and -502 for cursors), the database's own error code, made
 * negative, for the errors it reports.
 *
 * <p>A connection is made by CONNECT or, at the first statement, from the environment variables
 * PLISQL_URL, PLISQL_USER and PLISQL_PASSWORD. CONNECT TO ... AS name makes another, named, one, as DB2's
 * type 2 connections are: statements go to the current connection, which SET CONNECTION chooses; DISCONNECT
 * and RELEASE end one, or ALL. Statements form a unit of work, ended by COMMIT or ROLLBACK, for every
 * connection; when the program ends, it is committed, or rolled back if the program ended with an error.
 */
public final class Sql {
    private Sql() {}

    /** a connection, and the statements prepared on it */
    private static final class Conn {
        final String name;
        Bridge.Session session;
        String url;
        /** prepared statements, by their SQL text */
        final Map<String, Bridge.Statement> cache = new HashMap<>();

        Conn(String name) {
            this.name = name;
        }
    }

    /** the connections, by name ("" for the one CONNECT without AS made) */
    private static final Map<String, Conn> conns = new LinkedHashMap<>();
    /** the current connection, or null */
    private static Conn cur;

    /** an open cursor: its rows, its connection, and how it was declared */
    private static final class Open {
        Bridge.Cursor rows;
        Conn conn;
        boolean scroll, updatable, hold;
        /** positioned on a row (that UPDATE or DELETE WHERE CURRENT OF can change) */
        boolean onRow;
    }

    /** open cursors, by name */
    private static final Map<String, Open> cursors = new HashMap<>();
    /** PREPARE s FROM ...: the statement's SQL text, by name */
    private static final Map<String, String> prepared = new HashMap<>();
    private static boolean hooked;

    // the statement being run
    private static String sql = "";
    private static final List<Object> params = new ArrayList<>();
    /** UPDATE ... WHERE CURRENT OF: the columns SET names, in order (params has their values) */
    private static final List<String> setColumns = new ArrayList<>();
    /** and for each of them its SQL expression (null for a value, the next in params); an expression's ? are next in params */
    private static final List<String> setExprs = new ArrayList<>();
    /** the values of the row that INTO assigns (null: none); for CALL, the parameters' (Bridge.IN: an input) */
    private static Object[] row;

    // the outcome: what the SQLCA gets
    private static int code;
    private static String state = "00000", msg = "";
    private static long rows;

    // ------------------------------------------------------------------ the outcome

    private static void ok() {
        code = 0;
        state = "00000";
        msg = "";
    }

    private static void error(int c, String st, String m) {
        code = c;
        state = st;
        msg = m;
        row = null;
    }

    private static void fail(Exception e) {
        if (e instanceof SQLException) {
            SQLException q = (SQLException) e;
            int c = q.getErrorCode();
            error(c < 0 ? c : c > 0 ? -c : -1, q.getSQLState() == null ? "HY000" : q.getSQLState(), message(e));
        } else {
            error(-1, "HY000", message(e));
        }
    }

    private static String message(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getName() : m;
    }

    private static void notFound() {
        error(100, "02000", "no row was found");
    }

    /** SQLCODE */
    public static synchronized int code() {
        return code;
    }

    /** SQLSTATE */
    public static synchronized String state() {
        return state;
    }

    /** SQLERRM: the message, cut to the 70 characters of the SQLCA */
    public static synchronized String errm() {
        return msg.length() > 70 ? msg.substring(0, 70) : msg;
    }

    /** SQLERRD(3): the rows that INSERT, UPDATE or DELETE changed */
    public static synchronized int rows() {
        return (int) Math.min(rows, Integer.MAX_VALUE);
    }

    /** SQLWARN0: 'W' after a warning (SQLCODE greater than 0 other than 100), else a blank */
    public static synchronized String warn() {
        return code > 0 && code != 100 ? "W" : " ";
    }

    // ------------------------------------------------------------------ the connections

    /** CONNECT TO url [USER u USING p]: the current connection is replaced (there is one if no AS is used) */
    public static synchronized void connect(String u) {
        connect(u, "", "");
    }

    public static synchronized void connect(String u, String user, String password) {
        Conn c = cur != null ? cur : conns.get("");
        String name = c != null ? c.name : "";
        if (c != null) disconnectQuietly(c, false);
        open(name, u, user, password);
    }

    /** CONNECT TO url AS name [USER u USING p]: another connection, which becomes the current one */
    public static synchronized void connectAs(String u, String name, String user, String password) {
        String n = name.trim().toUpperCase(Locale.ROOT);
        if (conns.containsKey(n)) {
            ok();
            rows = 0;
            error(-842, "08002", "a connection named " + n + " already exists");
            return;
        }
        open(n, u, user, password);
    }

    private static void open(String name, String u, String user, String password) {
        ok();
        rows = 0;
        String target = u.trim();
        Bridge b = Db.bridgeFor(target);
        try {
            Conn c = new Conn(name);
            c.session = b.connect(target, user.trim(), password.trim());
            c.session.autoCommit(false);
            c.url = target;
            conns.put(name, c);
            cur = c;
            hook();
        } catch (Exception e) {
            if (cur != null && cur.session == null) cur = null;
            fail(e);
        }
    }

    /** SET CONNECTION name */
    public static synchronized void setConnection(String name) {
        ok();
        rows = 0;
        Conn c = conns.get(name.trim().toUpperCase(Locale.ROOT));
        if (c == null) error(-843, "08003", "there is no connection named " + name.trim().toUpperCase(Locale.ROOT));
        else cur = c;
    }

    /** CONNECT RESET, DISCONNECT and RELEASE [CURRENT]: the current connection, its unit of work committed */
    public static synchronized void disconnect() {
        ok();
        rows = 0;
        if (cur == null) return;
        end(cur);
    }

    /** DISCONNECT name, RELEASE name; ALL: every connection */
    public static synchronized void disconnect(String name) {
        ok();
        rows = 0;
        String n = name.trim().toUpperCase(Locale.ROOT);
        if (n.equals("ALL")) {
            for (Conn c : new ArrayList<>(conns.values())) end(c);
            return;
        }
        if (n.equals("CURRENT")) {
            if (cur != null) end(cur);
            return;
        }
        Conn c = conns.get(n);
        if (c == null) error(-843, "08003", "there is no connection named " + n);
        else end(c);
    }

    private static void end(Conn c) {
        try {
            c.session.commit();
        } catch (Exception e) {
            fail(e);
        }
        disconnectQuietly(c, false);
    }

    private static void disconnectQuietly(Conn c, boolean rollback) {
        cursors.values().removeIf(o -> {
            if (o.conn != c) return false;
            closeQuietly(o.rows);
            return true;
        });
        for (Bridge.Statement s : c.cache.values()) {
            try {
                s.close();
            } catch (Exception e) {
                // closing anyway
            }
        }
        c.cache.clear();
        try {
            if (rollback) c.session.rollback();
        } catch (Exception e) {
            // closing anyway
        }
        try {
            c.session.close();
        } catch (Exception e) {
            // closing anyway
        }
        conns.remove(c.name);
        if (cur == c) cur = null;
    }

    private static void hook() {
        if (hooked) return;
        hooked = true;
        RT.atEnd(rc -> {
            synchronized (Sql.class) {
                for (Conn c : new ArrayList<>(conns.values())) {
                    if (rc == 0) {
                        try {
                            c.session.commit();
                        } catch (Exception e) {
                            for (Conn d : new ArrayList<>(conns.values())) disconnectQuietly(d, true);
                            throw RT.signal("ERROR", "EXEC SQL: the unit of work could not be committed as the program ended: "
                                    + message(e));
                        }
                    }
                    disconnectQuietly(c, rc != 0);
                }
            }
        });
    }

    /** the current connection, made from PLISQL_URL at the first statement */
    private static boolean session() {
        if (cur != null) return true;
        if (!conns.isEmpty()) {
            error(-900, "08003", "there is no current connection: use SET CONNECTION, or CONNECT");
            return false;
        }
        String u = pli.runtime.RTX.env("PLISQL_URL");
        if (u == null || u.isBlank())
            throw RT.signal("ERROR", "EXEC SQL: there is no database connection. Run EXEC SQL CONNECT TO :url first, or set the"
                    + " environment variable PLISQL_URL (for example jdbc:h2:./orders), with PLISQL_USER and PLISQL_PASSWORD"
                    + " if the database needs them");
        String user = pli.runtime.RTX.env("PLISQL_USER"), pw = pli.runtime.RTX.env("PLISQL_PASSWORD");
        connect(u, user == null ? "" : user, pw == null ? "" : pw);
        return cur != null;
    }

    /** COMMIT [WORK]: every connection; cursors declared WITH HOLD stay open */
    public static synchronized void commit() {
        ok();
        rows = 0;
        for (Conn c : conns.values()) {
            try {
                c.session.commit();
            } catch (Exception e) {
                fail(e);
            }
        }
        closeCursors(false);
    }

    /** ROLLBACK [WORK]: every connection */
    public static synchronized void rollback() {
        ok();
        rows = 0;
        for (Conn c : conns.values()) {
            try {
                c.session.rollback();
            } catch (Exception e) {
                fail(e);
            }
        }
        closeCursors(true);
    }

    /** COMMIT and ROLLBACK close the cursors (COMMIT not those declared WITH HOLD) */
    private static void closeCursors(boolean all) {
        cursors.values().removeIf(o -> {
            if (o.hold && !all) return false;
            closeQuietly(o.rows);
            return true;
        });
    }

    private static void closeQuietly(Bridge.Cursor c) {
        try {
            c.close();
        } catch (Exception e) {
            // closing anyway
        }
    }

    // ------------------------------------------------------------------ a statement

    /** the start of a statement: its SQL text, with ? for each host variable */
    public static synchronized void start(String text) {
        sql = text;
        params.clear();
        setColumns.clear();
        setExprs.clear();
        row = null;
        rows = 0;
        ok();
    }

    /** the start of EXECUTE s, or OPEN of a cursor declared FOR s: the text PREPARE gave s */
    public static synchronized void startPrepared(String name) {
        start("");
        String t = prepared.get(name);
        if (t == null) error(-518, "07003", "statement " + name + " has not been prepared");
        else sql = t;
    }

    /** a host variable's value, for the next ? */
    public static synchronized void in(long v) {
        params.add(v);
    }

    public static synchronized void in(BigDecimal v) {
        params.add(v);
    }

    public static synchronized void in(double v) {
        params.add(v);
    }

    /** CHARACTER values lose their trailing blanks, so that a CHAR(n) host variable compares equal to a VARCHAR column */
    public static synchronized void in(String v) {
        int n = v.length();
        while (n > 0 && v.charAt(n - 1) == ' ') n--;
        params.add(v.substring(0, n));
    }

    public static synchronized void in(boolean v) {
        params.add(v);
    }

    /** a host variable whose indicator variable is negative: NULL */
    public static synchronized void inNull() {
        params.add(null);
    }

    private static Bridge.Statement statement() throws Exception {
        return statement(sql);
    }

    /** the prepared statement for key: the SQL text, or for a cursor its name and text (a cursor has its own) */
    private static Bridge.Statement statement(String key) throws Exception {
        return statement(key, 0);
    }

    /** kind: 0 a statement, 1 a CALL, 2 a cursor's query (then the OPEN flags, shifted by 2) */
    private static Bridge.Statement statement(String key, int kind) throws Exception {
        Bridge.Statement st = cur.cache.get(key);
        if (st == null) {
            if (kind == 1) st = cur.session.prepareCall(sql);
            else if (kind >= 2) {
                int f = kind >> 2;
                st = f == 0 ? cur.session.prepare(sql) : cur.session.prepare(sql, (f & 1) != 0, (f & 2) != 0, (f & 4) != 0);
            } else st = cur.session.prepare(sql);
            cur.cache.put(key, st);
        }
        return st;
    }

    /** INSERT, UPDATE, DELETE, and other statements that give no rows */
    public static synchronized void exec() {
        if (code < 0 || !session()) return;
        try {
            Bridge.Cursor r = statement().run(params.toArray());
            if (r != null) r.close();
            rows = r == null ? Math.max(statement().updateCount(), 0) : 0;
            String verb = firstWord(sql);
            if (rows == 0 && (verb.equals("UPDATE") || verb.equals("DELETE") || verb.equals("INSERT") || verb.equals("MERGE")))
                notFound();
        } catch (Exception e) {
            fail(e);
        }
    }

    /** CALL of a stored procedure: its output parameters go back to their host variables (see isOut) */
    public static synchronized void call() {
        if (code < 0 || !session()) return;
        try {
            Bridge.Statement st = statement("CALL\n" + sql, 1);
            Bridge.Cursor r = st.run(params.toArray());
            if (r != null) r.close();
            row = st.outputs();
        } catch (Exception e) {
            fail(e);
        }
    }

    /** after CALL: whether parameter k (1 is the first) is an output, that its host variable gets */
    public static synchronized boolean isOut(int k) {
        return row != null && code >= 0 && k <= row.length && row[k - 1] != Bridge.IN;
    }

    private static String firstWord(String s) {
        String t = s.trim();
        int i = 0;
        while (i < t.length() && Character.isLetter(t.charAt(i))) i++;
        return t.substring(0, i).toUpperCase(Locale.ROOT);
    }

    /** SELECT ... INTO: the one row it gives (100 if none, -811 if more than one) */
    public static synchronized void select() {
        if (code < 0 || !session()) return;
        Bridge.Cursor r = null;
        try {
            r = statement().run(params.toArray());
            if (r == null) {
                error(-1, "07005", "the statement gives no rows, so it cannot have INTO");
                return;
            }
            if (!r.next()) {
                notFound();
                return;
            }
            Object[] v = values(r);
            if (r.next()) {
                error(-811, "21000", "the SELECT INTO gives more than one row");
                return;
            }
            row = v;
        } catch (Exception e) {
            fail(e);
        } finally {
            if (r != null) closeQuietly(r);
        }
    }

    private static Object[] values(Bridge.Cursor r) throws Exception {
        Object[] v = new Object[r.columns()];
        for (int i = 0; i < v.length; i++) {
            Object x = r.get(i + 1);
            // a LOB is read now, while the row is current
            if (x instanceof java.sql.Blob) {
                java.sql.Blob b = (java.sql.Blob) x;
                x = b.getBytes(1, (int) Math.min(b.length(), Integer.MAX_VALUE));
            } else if (x instanceof java.sql.Clob) {
                x = Db.Values.str(x);
            }
            v[i] = x;
        }
        return v;
    }

    /** OPEN cursor: run its query with the host variables' values now */
    public static synchronized void open(String name) {
        open(name, 0);
    }

    /** flags: 1 SCROLL, 2 FOR UPDATE (WHERE CURRENT OF can change its rows), 4 WITH HOLD */
    public static synchronized void open(String name, int flags) {
        if (code < 0 || !session()) return;
        if (cursors.containsKey(name)) {
            error(-502, "24502", "cursor " + name + " is already open");
            return;
        }
        try {
            Bridge.Cursor r = statement("CURSOR " + name + " " + flags + "\n" + sql, 2 + (flags << 2)).run(params.toArray());
            if (r == null) {
                error(-1, "07005", "the statement of cursor " + name + " gives no rows");
                return;
            }
            Open o = new Open();
            o.rows = r;
            o.conn = cur;
            o.scroll = (flags & 1) != 0;
            o.updatable = (flags & 2) != 0;
            o.hold = (flags & 4) != 0;
            cursors.put(name, o);
        } catch (Exception e) {
            fail(e);
        }
    }

    /** FETCH cursor INTO ...: the next row (100 after the last) */
    public static synchronized void fetch(String name) {
        fetch(name, "NEXT", 0);
    }

    /** FETCH how [n] FROM cursor (a SCROLL cursor's): PRIOR, FIRST, LAST, CURRENT, BEFORE, AFTER, ABSOLUTE n, RELATIVE n */
    public static synchronized void fetch(String name, String how, long n) {
        start("");
        Open o = cursors.get(name);
        if (o == null) {
            error(-501, "24501", "cursor " + name + " is not open");
            return;
        }
        try {
            boolean at = how.equals("NEXT") ? o.rows.next() : o.rows.move(how, n);
            o.onRow = at;
            if (at) row = values(o.rows);
            else if (!how.equals("BEFORE") && !how.equals("AFTER")) notFound();
        } catch (Exception e) {
            o.onRow = false;
            fail(e);
        }
    }

    /** UPDATE ... SET column = value WHERE CURRENT OF: the column, whose value is the next one bound */
    public static synchronized void setColumn(String column) {
        setColumns.add(column);
        setExprs.add(null);
    }

    /**
     * UPDATE ... SET column = expression WHERE CURRENT OF: the column, and its SQL expression (with ? for the host
     * variables bound next). The database works it out (VALUES) with the values of the cursor's row for the names of
     * its columns, just before the row is changed.
     */
    public static synchronized void setExpr(String column, String expr) {
        setColumns.add(column);
        setExprs.add(expr);
    }

    /** UPDATE ... WHERE CURRENT OF cursor */
    public static synchronized void updateCurrent(String name) {
        Open o = positioned(name);
        if (o == null) return;
        try {
            Object[] v = new Object[setColumns.size()];
            StringBuilder q = new StringBuilder();
            List<Object> qp = new ArrayList<>();
            List<Integer> at = new ArrayList<>();
            int p = 0;
            for (int i = 0; i < v.length; i++) {
                String e = setExprs.get(i);
                if (e == null) {
                    v[i] = params.get(p++);
                    continue;
                }
                p = withRow(e, o.rows, p, q.append(q.length() == 0 ? "VALUES (" : ", "), qp);
                at.add(i);
            }
            if (!at.isEmpty()) {
                Bridge.Statement st = o.conn.session.prepare(q.append(")").toString());
                try {
                    Bridge.Cursor r = st.run(qp.toArray());
                    if (r == null || !r.next()) throw new SQLException("VALUES of the SET expressions gave no row", "HY000");
                    for (int j = 0; j < at.size(); j++) v[at.get(j)] = r.get(j + 1);
                    r.close();
                } finally {
                    st.close();
                }
            }
            o.rows.update(setColumns.toArray(new String[0]), v);
            rows = 1;
        } catch (Exception e) {
            fail(e);
        }
    }

    /**
     * expr with each name of a column of the cursor's rows (not followed by "(", so not a function) replaced by its
     * value in the current row, appended to q; its ? markers take the values in params from p (returns the next p).
     * A value is put in the text as a constant, so that the database knows its type; one that has no constant
     * (a date, say) is a ? in q, with qp the values for q's ? markers.
     */
    private static int withRow(String expr, Bridge.Cursor rows, int p, StringBuilder q, List<Object> qp) throws Exception {
        Map<String, Integer> cols = new HashMap<>();
        Map<String, Integer> exact = new HashMap<>();
        for (int c = rows.columns(); c >= 1; c--) {
            cols.put(rows.columnName(c).toUpperCase(Locale.ROOT), c);
            exact.put(rows.columnName(c), c);
        }
        int n = expr.length();
        for (int i = 0; i < n; ) {
            char c = expr.charAt(i);
            if (c == '\'') {
                int j = i + 1;
                while (j < n && (expr.charAt(j) != '\'' || j + 1 < n && expr.charAt(j + 1) == '\'')) j += expr.charAt(j) == '\'' ? 2 : 1;
                j = Math.min(j + 1, n);
                q.append(expr, i, j);
                i = j;
            } else if (c == '?') {
                // a host variable's value: a constant too (a ? would get its type from the other operand: in 1 + ?, INTEGER)
                constant(q, qp, params.get(p++));
                i++;
            } else if (c == '"' || Character.isLetter(c) || c == '_' || c == '$' || c == '#' || c == '@') {
                // a name, maybe qualified (T.N): its last part, quoted or not
                int j = i;
                String last;
                boolean quoted;
                while (true) {
                    quoted = expr.charAt(j) == '"';
                    int k = j;
                    if (quoted) {
                        k = expr.indexOf('"', j + 1);
                        k = k < 0 ? n : k + 1;
                        last = expr.substring(j + 1, Math.max(j + 1, k - 1));
                    } else {
                        while (k < n && (Character.isLetterOrDigit(expr.charAt(k)) || "_$#@".indexOf(expr.charAt(k)) >= 0)) k++;
                        last = expr.substring(j, k);
                    }
                    j = k;
                    if (j + 1 < n && expr.charAt(j) == '.' && (expr.charAt(j + 1) == '"' || Character.isLetter(expr.charAt(j + 1)))) j++;
                    else break;
                }
                int k = j;
                while (k < n && Character.isWhitespace(expr.charAt(k))) k++;
                Integer col = k < n && expr.charAt(k) == '(' ? null : quoted ? exact.get(last) : cols.get(last.toUpperCase(Locale.ROOT));
                if (col == null) q.append(expr, i, j);
                else constant(q, qp, rows.get(col));
                i = j;
            } else if (Character.isDigit(c)) {
                // a number: its digits and letters (1E5) are not names
                int j = i;
                while (j < n && (Character.isLetterOrDigit(expr.charAt(j)) || expr.charAt(j) == '.'
                        || (expr.charAt(j) == '+' || expr.charAt(j) == '-') && (expr.charAt(j - 1) == 'E' || expr.charAt(j - 1) == 'e'))) j++;
                q.append(expr, i, j);
                i = j;
            } else {
                q.append(c);
                i++;
            }
        }
        return p;
    }

    /** v as an SQL constant in q, in parentheses (so that a sign does not join the operator before it); or a ? */
    private static void constant(StringBuilder q, List<Object> qp, Object v) {
        if (v == null) q.append("NULL");
        else if (v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte || v instanceof java.math.BigInteger)
            q.append('(').append(v).append(')');
        else if (v instanceof BigDecimal) q.append('(').append(((BigDecimal) v).toPlainString()).append(')');
        else if ((v instanceof Double || v instanceof Float) && Double.isFinite(((Number) v).doubleValue()))
            q.append('(').append(Double.toString(((Number) v).doubleValue())).append(')');
        else if (v instanceof String) q.append('\'').append(((String) v).replace("'", "''")).append('\'');
        else if (v instanceof Boolean) q.append((Boolean) v ? "TRUE" : "FALSE");
        else {
            q.append('?');
            qp.add(v);
        }
    }

    /** DELETE ... WHERE CURRENT OF cursor: the cursor is then before the next row */
    public static synchronized void deleteCurrent(String name) {
        Open o = positioned(name);
        if (o == null) return;
        try {
            o.rows.delete();
            o.onRow = false;
            rows = 1;
        } catch (Exception e) {
            fail(e);
        }
    }

    private static Open positioned(String name) {
        if (code < 0) return null;
        Open o = cursors.get(name);
        if (o == null) {
            error(-501, "24501", "cursor " + name + " is not open");
            return null;
        }
        if (!o.updatable) {
            error(-510, "42828", "cursor " + name + " is not declared FOR UPDATE, so WHERE CURRENT OF cannot change its rows");
            return null;
        }
        if (!o.onRow) {
            error(-508, "24504", "cursor " + name + " is not positioned on a row");
            return null;
        }
        return o;
    }

    /** CLOSE cursor */
    public static synchronized void close(String name) {
        start("");
        Open o = cursors.remove(name);
        if (o == null) {
            error(-501, "24501", "cursor " + name + " is not open");
            return;
        }
        try {
            o.rows.close();
        } catch (Exception e) {
            fail(e);
        }
    }

    /** PREPARE name FROM text: the text is checked by preparing it */
    public static synchronized void prepare(String name, String text) {
        start(text.trim());
        prepared.remove(name);
        if (!session()) return;
        try {
            statement();
            prepared.put(name, sql);
        } catch (Exception e) {
            fail(e);
        }
    }

    /** EXECUTE IMMEDIATE text */
    public static synchronized void immediate(String text) {
        start(text.trim());
        exec();
    }

    // ------------------------------------------------------------------ the SQLDA

    /** DESCRIBE: what the statement's rows (or parameters) are */
    private static Bridge.Column[] described;

    /** DESCRIBE [INPUT] name INTO :sqlda (and PREPARE name INTO :sqlda): input 1 for the parameters */
    public static synchronized void describe(String name, int input) {
        start("");
        described = null;
        String t = prepared.get(name);
        if (t == null) {
            error(-518, "07003", "statement " + name + " has not been prepared");
            return;
        }
        if (!session()) return;
        sql = t;
        try {
            described = statement().describe(input != 0);
        } catch (Exception e) {
            fail(e);
        }
    }

    /** SQLD: the number of columns (or parameters) DESCRIBE found */
    public static synchronized int dCount() {
        return described == null ? 0 : described.length;
    }

    /**
     * Whether the SQLDA has room (SQLN) for them: 0 no (its SQLVARs are not set), 1 for the SQLVARs, 2 for them and
     * the extended SQLVARs too (doubled: the SQLDA asked for them with '2' or '3' in byte 7 of SQLDAID, and SQLN is at
     * least twice SQLD). Without room, SQLCODE is +236; +238 if a column is a LOB, which needs the extended SQLVARs.
     */
    public static synchronized int dFits(int sqln, int doubled) {
        if (described == null || code < 0) return 0;
        int n = described.length;
        if (doubled != 0 && sqln >= 2 * n) return 2;
        boolean lob = false;
        for (Bridge.Column c : described) lob |= lob(db2Type(c)[0]);
        if (!lob && sqln >= n) return 1;
        if (code == 0) {
            code = lob ? 238 : 236;
            state = "01005";
            msg = lob ? "the statement has LOB columns, so the SQLDA needs the extended SQLVARs: SQLN at least "
                    + 2 * n + " (2 * SQLD) and '2' in byte 7 of SQLDAID (it has SQLN " + sqln + ")"
                    : "the SQLDA has room for " + sqln + " SQLVAR entries (SQLN), but the statement has " + n;
        }
        return 0;
    }

    /** SQLTYPE of column k: DB2's code, odd if the column can be NULL */
    public static synchronized int dType(int k) {
        return db2Type(described[k - 1])[0];
    }

    /** SQLLEN of column k: its length in bytes (characters for strings), or for DECIMAL precision * 256 + scale; 0 for a LOB */
    public static synchronized int dLen(int k) {
        return db2Type(described[k - 1])[1];
    }

    /** SQLLONGL of column k, in its extended SQLVAR: the length of a LOB (bytes, or characters for a DBCLOB), else 0 */
    public static synchronized int dLong(int k) {
        int[] t = db2Type(described[k - 1]);
        return lob(t[0]) ? t[2] : 0;
    }

    /** SQLNAME of column k (at most 30 characters) */
    public static synchronized String dName(int k) {
        String n = described[k - 1].name;
        return n.length() > 30 ? n.substring(0, 30) : n;
    }

    /** whether SQLTYPE type is a LOB's: BLOB, CLOB or DBCLOB */
    static boolean lob(int type) {
        int t = type & ~1;
        return t == 404 || t == 408 || t == 412;
    }

    /** DB2's SQLTYPE and SQLLEN for a column of a JDBC type, and for a LOB its length (SQLLONGL) */
    static int[] db2Type(Bridge.Column c) {
        int t, len, lobLen = 0;
        int p = c.precision;
        String tn = c.typeName.toUpperCase(Locale.ROOT);
        switch (tn.startsWith("DECFLOAT") ? Integer.MIN_VALUE : c.type) {
            case Integer.MIN_VALUE: t = 996; len = p > 0 && p <= 16 ? 8 : 16; break;
            case java.sql.Types.CHAR: case java.sql.Types.NCHAR: t = 452; len = p > 0 && p <= 32767 ? p : 254; break;
            case java.sql.Types.LONGVARCHAR: case java.sql.Types.LONGNVARCHAR: t = 456; len = p > 0 && p <= 32767 ? p : 32767; break;
            case java.sql.Types.BLOB: case java.sql.Types.CLOB: case java.sql.Types.NCLOB:
                t = c.type == java.sql.Types.BLOB ? 404 : c.type == java.sql.Types.CLOB ? 408 : 412;
                len = 0;
                lobLen = p > 0 ? p : 1048576;
                break;
            case java.sql.Types.INTEGER: t = 496; len = 4; break;
            case java.sql.Types.SMALLINT: case java.sql.Types.TINYINT: case java.sql.Types.BOOLEAN: case java.sql.Types.BIT:
                t = 500; len = 2; break;
            case java.sql.Types.BIGINT: t = 492; len = 8; break;
            case java.sql.Types.REAL: t = 480; len = 4; break;
            case java.sql.Types.FLOAT: case java.sql.Types.DOUBLE: t = 480; len = 8; break;
            case java.sql.Types.DECIMAL: case java.sql.Types.NUMERIC: {
                int prec = p > 0 && p <= 31 ? p : 31, sc = Math.max(0, Math.min(c.scale, prec));
                t = 484; len = prec * 256 + sc; break;
            }
            case java.sql.Types.DATE: t = 384; len = 10; break;
            case java.sql.Types.TIME: case java.sql.Types.TIME_WITH_TIMEZONE: t = 388; len = 8; break;
            case java.sql.Types.TIMESTAMP: case java.sql.Types.TIMESTAMP_WITH_TIMEZONE: t = 392; len = 26; break;
            default: t = 448; len = p > 0 && p <= 32767 ? p : 254; break;
        }
        return new int[] {t + (c.nullable ? 1 : 0), len, lobLen};
    }

    /** the layout item (see pli.runtime.PFile) of the storage SQLDATA points to for SQLTYPE type and SQLLEN len; null if none */
    static String item(int type, int len) {
        switch (type & ~1) {
            case 452: case 384: case 388: case 392: return "C" + len;
            case 448: case 456: return "V" + len;
            case 464: return "G" + len;
            case 468: case 472: return "J" + len;
            case 496: return "B4";
            case 500: return "B2";
            case 492: return "B8";
            case 480: return len == 4 ? "E4" : "E8";
            // DECFLOAT: a FLOAT DEC(16) or FLOAT DEC(34), which hold binary floating point here
            case 996: return len == 8 ? "E8" : len == 16 ? "E16" : null;
            case 484: return "P" + (len >> 8) + "." + (len & 255);
            default: return null;
        }
    }

    private static String itemOrError(int k, int type, int len, Object data) {
        String it = item(type, len);
        if (it == null && (type & ~1) == 996)
            error(-804, "07002", "SQLVAR " + k + " of the SQLDA is a DECFLOAT with SQLLEN " + len + ", not 8 or 16");
        else if (it == null) error(-804, "07002", "SQLVAR " + k + " of the SQLDA has SQLTYPE " + type + ", which is not supported");
        else if (data == null) error(-804, "07002", "SQLVAR " + k + " of the SQLDA has no SQLDATA (it is NULL)");
        else if ((type & ~1) == 484 && ((len >> 8) < 1 || (len >> 8) > 31 || (len & 255) > (len >> 8)))
            error(-804, "07002", "SQLVAR " + k + " of the SQLDA has SQLLEN " + len + ", which is no DECIMAL precision and scale");
        else return it;
        return null;
    }

    /** a LOB's SQLVAR k: whether it can be used (it has SQLDATA, and SQLLONGL from its extended SQLVAR) */
    private static boolean lobOk(int k, int type, long longl, Object data) {
        if (data == null) error(-804, "07002", "SQLVAR " + k + " of the SQLDA has no SQLDATA (it is NULL)");
        else if (longl <= 0)
            error(-804, "07002", "SQLVAR " + k + " of the SQLDA is a LOB (SQLTYPE " + type + "), whose length is SQLLONGL in"
                    + " its extended SQLVAR: the SQLDA must be doubled (SQLN at least 2 * SQLD, and '2' in byte 7 of SQLDAID)");
        else return true;
        return false;
    }

    /** a LOB's value as the bytes of its data: a BLOB's bytes, a CLOB's characters in the code page, a DBCLOB's in UTF-16 */
    private static byte[] lobBytes(int type, Object v) {
        if ((type & ~1) == 404) return v instanceof byte[] ? (byte[]) v : pli.runtime.CharMap.rep().bytes(Db.Values.str(v));
        String s = Db.Values.str(v);
        return (type & ~1) == 412 ? s.getBytes(java.nio.charset.StandardCharsets.UTF_16BE) : pli.runtime.CharMap.rep().bytes(s);
    }

    /** FETCH ... USING DESCRIPTOR: column k of the row into the storage SQLDATA points to (the indicator SQLIND) */
    public static synchronized void toVar(int k, int type, int len, Object data, Object ind, int longl) {
        if (row == null || code < 0) return;
        if (k > row.length) {
            error(-804, "07002", "the SQLDA describes " + k + " or more columns, but the row has " + row.length);
            return;
        }
        boolean lob = lob(type);
        String it = lob ? (lobOk(k, type, longl, data) ? "" : null) : itemOrError(k, type, len, data);
        if (it == null) return;
        Object v = row[k - 1];
        if (v == null) {
            if ((type & 1) == 0 || ind == null) {
                error(-305, "22002", "column " + k + " is NULL, and its SQLVAR has no indicator (an even SQLTYPE, or no SQLIND)");
                return;
            }
            pli.runtime.Views.storeAs(ind, "B2", -1L);
            return;
        }
        if (lob) {
            // the LOB's structure: its length (FIXED BIN(31)), then its data, of at most SQLLONGL bytes (DBCLOB: characters)
            byte[] b = lobBytes(type, v);
            int unit = (type & ~1) == 412 ? 2 : 1;
            int n = Math.min(b.length / unit, longl);
            byte[] o = new byte[4 + n * unit];
            o[0] = (byte) (n >>> 24);
            o[1] = (byte) (n >>> 16);
            o[2] = (byte) (n >>> 8);
            o[3] = (byte) n;
            System.arraycopy(b, 0, o, 4, n * unit);
            pli.runtime.Views.storeBytes(data, o);
            if (ind != null && (type & 1) != 0) pli.runtime.Views.storeAs(ind, "B2", 0L);
            return;
        }
        char c = it.charAt(0);
        Object x = c == 'C' || c == 'V' || c == 'G' || c == 'J' ? Db.Values.str(v)
                : v instanceof Boolean ? (Object) ((Boolean) v ? 1L : 0L)
                : c == 'E' && v instanceof BigDecimal ? (Object) ((BigDecimal) v).doubleValue()
                : v instanceof BigDecimal || v instanceof Double || v instanceof Long ? v
                : v instanceof Number ? (Object) ((Number) v).longValue() : Db.Values.str(v);
        try {
            pli.runtime.Views.storeAs(data, it, x);
        } catch (NumberFormatException e) {
            error(-302, "22003", "column " + k + " (" + Db.Values.str(v) + ") cannot be stored as SQLTYPE " + type);
            return;
        }
        if (ind != null && (type & 1) != 0) pli.runtime.Views.storeAs(ind, "B2", 0L);
    }

    /** OPEN or EXECUTE ... USING DESCRIPTOR: the value SQLDATA points to, for the next ? (NULL if SQLIND says so) */
    public static synchronized void fromVar(int type, int len, Object data, Object ind, int longl) {
        if (code < 0) return;
        int k = params.size() + 1;
        if ((type & 1) != 0 && ind != null && ((Number) pli.runtime.Views.loadAs(ind, "B2")).longValue() < 0) {
            params.add(null);
            return;
        }
        if (lob(type)) {
            if (!lobOk(k, type, longl, data)) return;
            long n = ((Number) pli.runtime.Views.loadAs(data, "B4")).longValue();
            if (n < 0 || n > longl) {
                error(-311, "22501", "the LOB SQLDATA of SQLVAR " + k + " points to has length " + n
                        + ", which is negative or more than its SQLLONGL (" + longl + ")");
                return;
            }
            int unit = (type & ~1) == 412 ? 2 : 1;
            byte[] b = pli.runtime.Views.loadBytes(data, 4 + n * unit);
            byte[] d = java.util.Arrays.copyOfRange(b, 4, b.length);
            if ((type & ~1) == 404) params.add(d);
            else if (unit == 2) params.add(new String(d, java.nio.charset.StandardCharsets.UTF_16BE));
            else {
                StringBuilder t = new StringBuilder(d.length);
                pli.runtime.CharMap cm = pli.runtime.CharMap.rep();
                for (byte x : d) t.append(cm.toChar(x & 0xFF));
                params.add(t.toString());
            }
            return;
        }
        String it = itemOrError(k, type, len, data);
        if (it == null) return;
        Object v = pli.runtime.Views.loadAs(data, it);
        if (v instanceof String) in((String) v);
        else if ((type & ~1) == 996 && Double.isFinite((Double) v)) params.add(new BigDecimal(Double.toString((Double) v)));
        else params.add(v);
    }

    // ------------------------------------------------------------------ INTO: the row's values

    /**
     * Whether column col of the row goes to its host variable: '0'B when there is no row (or an error), and
     * when the value is NULL. NULL for a host variable without an indicator variable is error -305.
     */
    public static synchronized boolean got(int col, boolean indicator) {
        if (row == null || code < 0) return false;
        if (col <= row.length && row[col - 1] == Bridge.IN) return false;
        if (col > row.length) {
            error(-1, "07001", "INTO names more host variables than the " + row.length + " column(s) the statement gives");
            return false;
        }
        if (row[col - 1] == null) {
            if (!indicator) error(-305, "22002", "column " + col + " is NULL, and its host variable has no indicator variable");
            return false;
        }
        return true;
    }

    /** the indicator variable of column col: -1 for NULL, else 0 */
    public static synchronized int ind(int col) {
        if (row == null || col > row.length) return 0;
        return row[col - 1] == null ? -1 : 0;
    }

    /** the value of column col, as a string (PL/I converts it to the host variable's type) */
    public static synchronized String str(int col) {
        return Db.Values.str(row[col - 1]);
    }
}
