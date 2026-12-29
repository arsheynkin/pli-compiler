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
        for (int i = 0; i < v.length; i++) v[i] = r.get(i + 1);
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
    }

    /** UPDATE ... WHERE CURRENT OF cursor */
    public static synchronized void updateCurrent(String name) {
        Open o = positioned(name);
        if (o == null) return;
        try {
            o.rows.update(setColumns.toArray(new String[0]), params.toArray());
            rows = 1;
        } catch (Exception e) {
            fail(e);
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

    /** whether the SQLDA has room (SQLN) for them: if not, its SQLVARs are not set, and SQLCODE is +236 */
    public static synchronized boolean dFits(int sqln) {
        if (described == null || code < 0) return false;
        if (sqln >= described.length) return true;
        if (code == 0) {
            code = 236;
            state = "01005";
            msg = "the SQLDA has room for " + sqln + " SQLVAR entries (SQLN), but the statement has " + described.length;
        }
        return false;
    }

    /** SQLTYPE of column k: DB2's code, odd if the column can be NULL */
    public static synchronized int dType(int k) {
        return db2Type(described[k - 1])[0];
    }

    /** SQLLEN of column k: its length in bytes (characters for strings), or for DECIMAL precision * 256 + scale */
    public static synchronized int dLen(int k) {
        return db2Type(described[k - 1])[1];
    }

    /** SQLNAME of column k (at most 30 characters) */
    public static synchronized String dName(int k) {
        String n = described[k - 1].name;
        return n.length() > 30 ? n.substring(0, 30) : n;
    }

    /** DB2's SQLTYPE and SQLLEN for a column of a JDBC type */
    static int[] db2Type(Bridge.Column c) {
        int t, len;
        int p = c.precision;
        switch (c.type) {
            case java.sql.Types.CHAR: case java.sql.Types.NCHAR: t = 452; len = p > 0 && p <= 32767 ? p : 254; break;
            case java.sql.Types.LONGVARCHAR: case java.sql.Types.LONGNVARCHAR: case java.sql.Types.CLOB: case java.sql.Types.NCLOB:
                t = 456; len = p > 0 && p <= 32767 ? p : 32767; break;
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
        return new int[] {t + (c.nullable ? 1 : 0), len};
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
            case 484: return "P" + (len >> 8) + "." + (len & 255);
            default: return null;
        }
    }

    private static String itemOrError(int k, int type, int len, Object data) {
        String it = item(type, len);
        if (it == null) error(-804, "07002", "SQLVAR " + k + " of the SQLDA has SQLTYPE " + type + ", which is not supported");
        else if (data == null) error(-804, "07002", "SQLVAR " + k + " of the SQLDA has no SQLDATA (it is NULL)");
        else if ((type & ~1) == 484 && ((len >> 8) < 1 || (len >> 8) > 31 || (len & 255) > (len >> 8)))
            error(-804, "07002", "SQLVAR " + k + " of the SQLDA has SQLLEN " + len + ", which is no DECIMAL precision and scale");
        else return it;
        return null;
    }

    /** FETCH ... USING DESCRIPTOR: column k of the row into the storage SQLDATA points to (the indicator SQLIND) */
    public static synchronized void toVar(int k, int type, int len, Object data, Object ind) {
        if (row == null || code < 0) return;
        if (k > row.length) {
            error(-804, "07002", "the SQLDA describes " + k + " or more columns, but the row has " + row.length);
            return;
        }
        String it = itemOrError(k, type, len, data);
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
        char c = it.charAt(0);
        Object x = c == 'C' || c == 'V' || c == 'G' || c == 'J' ? Db.Values.str(v)
                : v instanceof Boolean ? (Object) ((Boolean) v ? 1L : 0L)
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
    public static synchronized void fromVar(int type, int len, Object data, Object ind) {
        if (code < 0) return;
        int k = params.size() + 1;
        if ((type & 1) != 0 && ind != null && ((Number) pli.runtime.Views.loadAs(ind, "B2")).longValue() < 0) {
            params.add(null);
            return;
        }
        String it = itemOrError(k, type, len, data);
        if (it == null) return;
        Object v = pli.runtime.Views.loadAs(data, it);
        if (v instanceof String) in((String) v);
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
