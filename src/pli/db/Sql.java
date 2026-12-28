package pli.db;

import pli.runtime.RT;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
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
 * <p>There is one connection, made by CONNECT or, at the first statement, from the environment variables
 * PLISQL_URL, PLISQL_USER and PLISQL_PASSWORD. Statements form a unit of work, ended by COMMIT or
 * ROLLBACK; when the program ends, it is committed, or rolled back if the program ended with an error.
 */
public final class Sql {
    private Sql() {}

    private static Bridge.Session session;
    private static String url;
    /** prepared statements, by their SQL text */
    private static final Map<String, Bridge.Statement> cache = new HashMap<>();
    /** open cursors, by name */
    private static final Map<String, Bridge.Cursor> cursors = new HashMap<>();
    /** PREPARE s FROM ...: the statement's SQL text, by name */
    private static final Map<String, String> prepared = new HashMap<>();
    private static boolean hooked;

    // the statement being run
    private static String sql = "";
    private static final List<Object> params = new ArrayList<>();
    /** the values of the row that INTO assigns (null: none) */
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

    // ------------------------------------------------------------------ the connection

    /** CONNECT TO url [USER u USING p] */
    public static synchronized void connect(String u) {
        connect(u, "", "");
    }

    public static synchronized void connect(String u, String user, String password) {
        disconnectQuietly(false);
        ok();
        rows = 0;
        String target = u.trim();
        Bridge b = Db.bridgeFor(target);
        try {
            session = b.connect(target, user.trim(), password.trim());
            session.autoCommit(false);
            url = target;
            hook();
        } catch (Exception e) {
            session = null;
            fail(e);
        }
    }

    /** CONNECT RESET and DISCONNECT: the unit of work is committed */
    public static synchronized void disconnect() {
        ok();
        rows = 0;
        if (session == null) return;
        try {
            session.commit();
        } catch (Exception e) {
            fail(e);
        }
        disconnectQuietly(false);
    }

    private static void disconnectQuietly(boolean rollback) {
        if (session == null) return;
        for (Bridge.Cursor c : cursors.values()) closeQuietly(c);
        cursors.clear();
        for (Bridge.Statement s : cache.values()) {
            try {
                s.close();
            } catch (Exception e) {
                // closing anyway
            }
        }
        cache.clear();
        try {
            if (rollback) session.rollback();
        } catch (Exception e) {
            // closing anyway
        }
        try {
            session.close();
        } catch (Exception e) {
            // closing anyway
        }
        session = null;
        url = null;
    }

    private static void hook() {
        if (hooked) return;
        hooked = true;
        RT.atEnd(rc -> {
            synchronized (Sql.class) {
                if (session == null) return;
                if (rc == 0) {
                    try {
                        session.commit();
                    } catch (Exception e) {
                        disconnectQuietly(true);
                        throw RT.signal("ERROR", "EXEC SQL: the unit of work could not be committed as the program ended: "
                                + message(e));
                    }
                }
                disconnectQuietly(rc != 0);
            }
        });
    }

    /** the connection, made from PLISQL_URL at the first statement */
    private static boolean session() {
        if (session != null) return true;
        String u = pli.runtime.RTX.env("PLISQL_URL");
        if (u == null || u.isBlank())
            throw RT.signal("ERROR", "EXEC SQL: there is no database connection. Run EXEC SQL CONNECT TO :url first, or set the"
                    + " environment variable PLISQL_URL (for example jdbc:h2:./orders), with PLISQL_USER and PLISQL_PASSWORD"
                    + " if the database needs them");
        String user = pli.runtime.RTX.env("PLISQL_USER"), pw = pli.runtime.RTX.env("PLISQL_PASSWORD");
        connect(u, user == null ? "" : user, pw == null ? "" : pw);
        return session != null;
    }

    /** COMMIT [WORK] */
    public static synchronized void commit() {
        ok();
        rows = 0;
        if (session == null) return;
        try {
            session.commit();
        } catch (Exception e) {
            fail(e);
        }
        closeCursors();
    }

    /** ROLLBACK [WORK] */
    public static synchronized void rollback() {
        ok();
        rows = 0;
        if (session == null) return;
        try {
            session.rollback();
        } catch (Exception e) {
            fail(e);
        }
        closeCursors();
    }

    /** COMMIT and ROLLBACK close the cursors */
    private static void closeCursors() {
        for (Bridge.Cursor c : cursors.values()) closeQuietly(c);
        cursors.clear();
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
        Bridge.Statement st = cache.get(key);
        if (st == null) {
            st = session.prepare(sql);
            cache.put(key, st);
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
        for (int i = 0; i < v.length; i++) v[i] = r.get(i + 1);
        return v;
    }

    /** OPEN cursor: run its query with the host variables' values now */
    public static synchronized void open(String name) {
        if (code < 0 || !session()) return;
        if (cursors.containsKey(name)) {
            error(-502, "24502", "cursor " + name + " is already open");
            return;
        }
        try {
            Bridge.Cursor r = statement("CURSOR " + name + "\n" + sql).run(params.toArray());
            if (r == null) {
                error(-1, "07005", "the statement of cursor " + name + " gives no rows");
                return;
            }
            cursors.put(name, r);
        } catch (Exception e) {
            fail(e);
        }
    }

    /** FETCH cursor INTO ...: the next row (100 after the last) */
    public static synchronized void fetch(String name) {
        start("");
        Bridge.Cursor r = cursors.get(name);
        if (r == null) {
            error(-501, "24501", "cursor " + name + " is not open");
            return;
        }
        try {
            if (r.next()) row = values(r);
            else notFound();
        } catch (Exception e) {
            fail(e);
        }
    }

    /** CLOSE cursor */
    public static synchronized void close(String name) {
        start("");
        Bridge.Cursor r = cursors.remove(name);
        if (r == null) {
            error(-501, "24501", "cursor " + name + " is not open");
            return;
        }
        try {
            r.close();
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

    // ------------------------------------------------------------------ INTO: the row's values

    /**
     * Whether column col of the row goes to its host variable: '0'B when there is no row (or an error), and
     * when the value is NULL. NULL for a host variable without an indicator variable is error -305.
     */
    public static synchronized boolean got(int col, boolean indicator) {
        if (row == null || code < 0) return false;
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
