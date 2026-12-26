package pli.db;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import pli.runtime.RT;

/**
 * The PL/I database library: the methods that the DB_ entries of %INCLUDE PLIDB call (OPTIONS(JAVA)).
 *
 * <p>PL/I holds connections, statements and cursors as FIXED BIN(31) handles (never 0). An error from the
 * database raises CONDITION(SQLERROR): if its ON-unit returns, the call returns a "nothing" value (0, -1,
 * '0'B or the null string, as each method says); with no ON-unit, it raises ERROR. DB_SQLSTATE, DB_SQLCODE
 * and DB_MSG describe the last error ("00000", 0 and the null string after a call that worked). A misuse,
 * such as a handle that is not open, raises ERROR at once.
 *
 * <p>The database itself is reached through a {@link Bridge}: JDBC is built in; others are added by DB_USE
 * or found through ServiceLoader.
 */
public final class Db {
    private Db() {}

    // ------------------------------------------------------------------ handles

    private static final class Conn {
        final Bridge.Session s;
        final String url;
        final Set<Integer> children = new LinkedHashSet<>();

        Conn(Bridge.Session s, String url) {
            this.s = s;
            this.url = url;
        }
    }

    private static final class Stmt {
        final int conn;
        final Bridge.Statement st;
        final List<Object> params = new ArrayList<>();
        /** made by DB_QUERY(conn, sql) for its cursor alone: closed with it */
        final boolean temp;
        int cursor;

        Stmt(int conn, Bridge.Statement st, boolean temp) {
            this.conn = conn;
            this.st = st;
            this.temp = temp;
        }
    }

    private static final class Cur {
        final int stmt;
        final Bridge.Cursor c;
        boolean onRow, done;
        Map<String, Integer> names;

        Cur(int stmt, Bridge.Cursor c) {
            this.stmt = stmt;
            this.c = c;
        }
    }

    /** a parameter that has not been bound */
    private static final Object UNSET = new Object();

    private static final Map<Integer, Object> handles = new ConcurrentHashMap<>();
    private static final AtomicInteger nextHandle = new AtomicInteger(1);
    private static final Deque<Bridge> registered = new ArrayDeque<>();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(Db::closeAll, "pli.db close"));
    }

    private static int add(Object o) {
        int h = nextHandle.getAndIncrement();
        handles.put(h, o);
        return h;
    }

    private static <T> T get(int h, Class<T> k, String what) {
        Object o = handles.get(h);
        if (k.isInstance(o)) return k.cast(o);
        if (o == null) {
            throw misuse(h == 0 ? "handle 0 is not a " + what + " (the call that should have given it failed)"
                    : "handle " + h + " is not an open " + what + " (it was closed, or never opened)");
        }
        throw misuse("handle " + h + " is a " + kind(o) + ", not a " + what);
    }

    private static String kind(Object o) {
        return o instanceof Conn ? "connection" : o instanceof Stmt ? "statement" : "cursor";
    }

    private static RuntimeException misuse(String msg) {
        return RT.signal("ERROR", "PLIDB: " + msg);
    }

    // ------------------------------------------------------------------ the error state

    private static final class State {
        String sqlstate = "00000", msg = "";
        int code;
    }

    private static final ThreadLocal<State> state = ThreadLocal.withInitial(State::new);

    private static void ok() {
        State s = state.get();
        s.sqlstate = "00000";
        s.code = 0;
        s.msg = "";
    }

    /** an exception from a bridge: raise SQLERROR; returns dflt if its ON-unit returns */
    private static <T> T fail(Exception e, T dflt) {
        State s = state.get();
        if (e instanceof SQLException) {
            SQLException q = (SQLException) e;
            s.sqlstate = q.getSQLState() == null ? "HY000" : q.getSQLState();
            s.code = q.getErrorCode();
        } else {
            s.sqlstate = "HY000";
            s.code = -1;
        }
        String m = e.getMessage();
        s.msg = m == null || m.isEmpty() ? e.getClass().getName() : m;
        return raise(dflt);
    }

    private static <T> T raise(T dflt) {
        State s = state.get();
        if (RT.raiseCondition("SQLERROR")) return dflt;
        throw RT.signal("ERROR", "SQL error (SQLSTATE " + s.sqlstate + (s.code != 0 ? ", code " + s.code : "")
                + "): " + s.msg + " [no ON CONDITION(SQLERROR) unit]");
    }

    /** DB_SQLSTATE(): the five-character SQLSTATE of the last error ("00000": none) */
    public static String sqlstate() {
        return state.get().sqlstate;
    }

    /** DB_SQLCODE(): the database's own error number for the last error (0: none) */
    public static int sqlcode() {
        return state.get().code;
    }

    /** DB_MSG(): the message of the last error (the null string: none) */
    public static String message() {
        return state.get().msg;
    }

    // ------------------------------------------------------------------ bridges

    /** DB_USE('class.name'): add a bridge (a Java class that implements pli.db.Bridge) */
    public static void use(String className) {
        String name = className.trim();
        Class<?> k = null;
        for (ClassLoader cl : loaders()) {
            try {
                k = Class.forName(name, true, cl);
                break;
            } catch (ClassNotFoundException e) {
                // try the next one
            }
        }
        if (k == null)
            throw misuse("DB_USE: there is no class " + name + " on the Java class path (plic -cp, or java: in the deps file)");
        if (!Bridge.class.isAssignableFrom(k)) throw misuse("DB_USE: " + name + " does not implement pli.db.Bridge");
        Bridge b;
        try {
            b = (Bridge) k.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            throw misuse("DB_USE: cannot make a " + name + " (it needs a public constructor with no arguments): " + c);
        }
        synchronized (registered) {
            registered.addFirst(b);
        }
    }

    private static List<ClassLoader> loaders() {
        List<ClassLoader> l = new ArrayList<>();
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl != null) l.add(cl);
        if (!l.contains(Db.class.getClassLoader())) l.add(Db.class.getClassLoader());
        return l;
    }

    private static Bridge bridgeFor(String url) {
        synchronized (registered) {
            for (Bridge b : registered) if (b.accepts(url)) return b;
        }
        for (ClassLoader cl : loaders()) {
            for (Bridge b : ServiceLoader.load(Bridge.class, cl)) if (b.accepts(url)) return b;
        }
        JdbcBridge j = new JdbcBridge();
        if (j.accepts(url)) return j;
        throw misuse("DB_CONNECT: no database bridge takes the URL '" + url + "' (JDBC URLs start with jdbc:; "
                + "another kind needs its bridge: DB_USE)");
    }

    // ------------------------------------------------------------------ connections

    /** DB_CONNECT(url): a connection handle (0 if it failed) */
    public static int connect(String url) {
        return connect(url, "", "");
    }

    /** DB_CONNECT(url, user, password) */
    public static int connect(String url, String user, String password) {
        String u = url.trim();
        Bridge b = bridgeFor(u);
        ok();
        try {
            return add(new Conn(b.connect(u, user.trim(), password.trim()), u));
        } catch (Exception e) {
            return fail(e, 0);
        }
    }

    /** DB_AUTOCOMMIT(conn, on): with '1'B (the start) each statement is committed when it ends */
    public static void autoCommit(int conn, boolean on) {
        Conn c = get(conn, Conn.class, "connection");
        ok();
        try {
            c.s.autoCommit(on);
        } catch (Exception e) {
            fail(e, null);
        }
    }

    /** DB_COMMIT(conn) */
    public static void commit(int conn) {
        Conn c = get(conn, Conn.class, "connection");
        ok();
        try {
            c.s.commit();
        } catch (Exception e) {
            fail(e, null);
        }
    }

    /** DB_ROLLBACK(conn) */
    public static void rollback(int conn) {
        Conn c = get(conn, Conn.class, "connection");
        ok();
        try {
            c.s.rollback();
        } catch (Exception e) {
            fail(e, null);
        }
    }

    /**
     * DB_CLOSE(handle): close a connection (with its statements and cursors), a statement (with its
     * cursor) or a cursor. A handle that is not open (0, or one already closed) is let be.
     */
    public static void close(int h) {
        Object o = handles.get(h);
        if (o == null) return;
        ok();
        Exception first = closeQuietly(h);
        if (first != null) fail(first, null);
    }

    /** close h and what belongs to it; returns the first exception, after closing everything */
    private static Exception closeQuietly(int h) {
        Object o = handles.remove(h);
        Exception first = null;
        try {
            if (o instanceof Conn) {
                Conn c = (Conn) o;
                for (int k : new ArrayList<>(c.children)) {
                    Exception e = closeQuietly(k);
                    if (first == null) first = e;
                }
                c.s.close();
            } else if (o instanceof Stmt) {
                Stmt s = (Stmt) o;
                if (s.cursor != 0) first = closeQuietly(s.cursor);
                Conn c = (Conn) handles.get(s.conn);
                if (c != null) c.children.remove(h);
                s.st.close();
            } else if (o instanceof Cur) {
                Cur u = (Cur) o;
                Object so = handles.get(u.stmt);
                if (so instanceof Stmt) {
                    Stmt s = (Stmt) so;
                    if (s.cursor == h) s.cursor = 0;
                    if (s.temp) first = closeQuietly(u.stmt);
                }
                if (!u.done) u.c.close();
            }
        } catch (Exception e) {
            if (first == null) first = e;
        }
        return first;
    }

    private static void closeAll() {
        for (Map.Entry<Integer, Object> e : handles.entrySet())
            if (e.getValue() instanceof Conn) closeQuietly(e.getKey());
    }

    // ------------------------------------------------------------------ statements

    /** DB_PREPARE(conn, sql): a statement handle (0 if it failed); ? marks each parameter */
    public static int prepare(int conn, String sql) {
        Conn c = get(conn, Conn.class, "connection");
        ok();
        try {
            int h = add(new Stmt(conn, c.s.prepare(sql.trim()), false));
            c.children.add(h);
            return h;
        } catch (Exception e) {
            return fail(e, 0);
        }
    }

    /** DB_EXEC(conn, sql): run a statement that has no parameters; the number of rows it changed (-1: it failed, or gave rows) */
    public static long exec(int conn, String sql) {
        Conn c = get(conn, Conn.class, "connection");
        ok();
        Bridge.Statement st;
        try {
            st = c.s.prepare(sql.trim());
        } catch (Exception e) {
            return fail(e, -1L);
        }
        try {
            Bridge.Cursor r = st.run(new Object[0]);
            if (r != null) {
                r.close();
                return -1;
            }
            return st.updateCount();
        } catch (Exception e) {
            return fail(e, -1L);
        } finally {
            closeStatement(st);
        }
    }

    private static void closeStatement(Bridge.Statement st) {
        try {
            st.close();
        } catch (Exception e) {
            // already reporting the error that matters
        }
    }

    /** DB_EXEC(stmt): run a prepared statement with the values bound to it */
    public static long exec(int stmt) {
        Stmt s = get(stmt, Stmt.class, "statement");
        Object[] p = params(s, stmt);
        closeCursorOf(s);
        ok();
        try {
            Bridge.Cursor r = s.st.run(p);
            if (r != null) {
                r.close();
                return -1;
            }
            return s.st.updateCount();
        } catch (Exception e) {
            return fail(e, -1L);
        }
    }

    private static Object[] params(Stmt s, int h) {
        Object[] p = s.params.toArray();
        for (int i = 0; i < p.length; i++)
            if (p[i] == UNSET) throw misuse("parameter " + (i + 1) + " of statement " + h + " has no value (DB_BIND it)");
        return p;
    }

    private static void closeCursorOf(Stmt s) {
        if (s.cursor != 0) {
            Exception e = closeQuietly(s.cursor);
            s.cursor = 0;
            if (e != null) fail(e, null);
        }
    }

    private static void set(int stmt, int index, Object v) {
        Stmt s = get(stmt, Stmt.class, "statement");
        if (index < 1) throw misuse("DB_BIND: parameter numbers start at 1, not " + index);
        while (s.params.size() < index) s.params.add(UNSET);
        s.params.set(index - 1, v);
    }

    /** DB_BIND(stmt, n, value): give parameter n (the n-th ?) a value; CHARACTER values lose their trailing blanks */
    public static void bind(int stmt, int index, long v) {
        set(stmt, index, v);
    }

    public static void bind(int stmt, int index, BigDecimal v) {
        set(stmt, index, v);
    }

    public static void bind(int stmt, int index, double v) {
        set(stmt, index, v);
    }

    public static void bind(int stmt, int index, String v) {
        set(stmt, index, stripTrailing(v));
    }

    public static void bind(int stmt, int index, boolean v) {
        set(stmt, index, v);
    }

    /** DB_BIND_EXACT(stmt, n, string): as DB_BIND, keeping trailing blanks */
    public static void bindExact(int stmt, int index, String v) {
        set(stmt, index, v);
    }

    /** DB_BIND_NULL(stmt, n): parameter n is SQL NULL */
    public static void bindNull(int stmt, int index) {
        set(stmt, index, null);
    }

    private static String stripTrailing(String s) {
        int n = s.length();
        while (n > 0 && s.charAt(n - 1) == ' ') n--;
        return s.substring(0, n);
    }

    // ------------------------------------------------------------------ cursors

    /** DB_QUERY(conn, sql): run a query that has no parameters; a cursor handle (0 if it failed) */
    public static int query(int conn, String sql) {
        Conn c = get(conn, Conn.class, "connection");
        ok();
        int sh;
        try {
            sh = add(new Stmt(conn, c.s.prepare(sql.trim()), true));
        } catch (Exception e) {
            return fail(e, 0);
        }
        c.children.add(sh);
        int h = open((Stmt) handles.get(sh), sh, new Object[0]);
        if (h == 0) closeQuietly(sh);
        return h;
    }

    /** DB_QUERY(stmt): run a prepared query with the values bound to it (a cursor it gave before is closed) */
    public static int query(int stmt) {
        Stmt s = get(stmt, Stmt.class, "statement");
        Object[] p = params(s, stmt);
        closeCursorOf(s);
        ok();
        return open(s, stmt, p);
    }

    private static int open(Stmt s, int sh, Object[] p) {
        Bridge.Cursor r;
        try {
            r = s.st.run(p);
        } catch (Exception e) {
            return fail(e, 0);
        }
        if (r == null) {
            Exception e = new SQLException("DB_QUERY: the statement gives no rows (use DB_EXEC for it)", "07005");
            return fail(e, 0);
        }
        int h = add(new Cur(sh, r));
        s.cursor = h;
        return h;
    }

    /** DB_NEXT(cursor): move to the next row; '0'B when there are no more (the cursor's rows are then let go) */
    public static boolean next(int cursor) {
        Cur u = get(cursor, Cur.class, "cursor");
        if (u.done) return false;
        ok();
        try {
            u.onRow = u.c.next();
            if (!u.onRow) {
                u.done = true;
                u.c.close();
            }
            return u.onRow;
        } catch (Exception e) {
            u.onRow = false;
            return fail(e, false);
        }
    }

    /** DB_COLUMNS(cursor): how many columns each row has */
    public static int columns(int cursor) {
        Cur u = get(cursor, Cur.class, "cursor");
        ok();
        try {
            return u.c.columns();
        } catch (Exception e) {
            return fail(e, 0);
        }
    }

    /** DB_COLNAME(cursor, n): the name (label) of column n */
    public static String columnName(int cursor, int col) {
        Cur u = get(cursor, Cur.class, "cursor");
        ok();
        try {
            return u.c.columnName(col);
        } catch (Exception e) {
            return fail(e, "");
        }
    }

    private static int column(Cur u, String name) {
        if (u.names == null) {
            Map<String, Integer> m = new HashMap<>();
            try {
                int n = u.c.columns();
                for (int i = n; i >= 1; i--) m.put(u.c.columnName(i).toUpperCase(Locale.ROOT), i);
            } catch (Exception e) {
                return fail(e, 0);
            }
            u.names = m;
        }
        Integer i = u.names.get(name.trim().toUpperCase(Locale.ROOT));
        if (i == null) throw misuse("the cursor has no column " + name.trim());
        return i;
    }

    private static final Object FAILED = new Object();

    /** the value in column col of the current row (FAILED if the bridge failed and SQLERROR's unit returned) */
    private static Object value(int cursor, int col) {
        Cur u = get(cursor, Cur.class, "cursor");
        return value(u, col);
    }

    private static Object value(Cur u, int col) {
        if (!u.onRow) throw misuse(u.done ? "the cursor has no more rows" : "the cursor is not on a row (call DB_NEXT first)");
        ok();
        try {
            return u.c.get(col);
        } catch (Exception e) {
            return fail(e, FAILED);
        }
    }

    private static Object value(int cursor, String name) {
        Cur u = get(cursor, Cur.class, "cursor");
        int col = column(u, name);
        return col == 0 ? FAILED : value(u, col);
    }

    /** DB_ISNULL(cursor, column): '1'B if the value is SQL NULL (column: its number or its name) */
    public static boolean isNull(int cursor, int col) {
        return value(cursor, col) == null;
    }

    public static boolean isNull(int cursor, String name) {
        return value(cursor, name) == null;
    }

    /** DB_STR(cursor, column): the value as a string (NULL: the null string) */
    public static String str(int cursor, int col) {
        return Values.str(value(cursor, col));
    }

    public static String str(int cursor, String name) {
        return Values.str(value(cursor, name));
    }

    /** DB_INT(cursor, column): the value as an integer (NULL: 0; a fraction is cut off) */
    public static long integer(int cursor, int col) {
        return Values.integer(value(cursor, col), String.valueOf(col));
    }

    public static long integer(int cursor, String name) {
        return Values.integer(value(cursor, name), name.trim());
    }

    /** DB_DEC(cursor, column): the value as a decimal number (NULL: 0) */
    public static BigDecimal dec(int cursor, int col) {
        return Values.dec(value(cursor, col), String.valueOf(col));
    }

    public static BigDecimal dec(int cursor, String name) {
        return Values.dec(value(cursor, name), name.trim());
    }

    /** DB_FLOAT(cursor, column): the value as a floating-point number (NULL: 0) */
    public static double flt(int cursor, int col) {
        return Values.flt(value(cursor, col), String.valueOf(col));
    }

    public static double flt(int cursor, String name) {
        return Values.flt(value(cursor, name), name.trim());
    }

    // ------------------------------------------------------------------ converting column values

    static final class Values {
        private Values() {}

        static String str(Object o) {
            if (o == null || o == FAILED) return "";
            if (o instanceof String) return (String) o;
            if (o instanceof BigDecimal) return ((BigDecimal) o).toPlainString();
            if (o instanceof Double || o instanceof Float) {
                double d = ((Number) o).doubleValue();
                if (d == Math.rint(d) && Math.abs(d) < 1e15) return Long.toString((long) d);
                return Double.toString(d);
            }
            if (o instanceof Boolean) return (Boolean) o ? "1" : "0";
            if (o instanceof byte[]) {
                StringBuilder b = new StringBuilder();
                for (byte x : (byte[]) o) b.append(String.format("%02X", x & 0xff));
                return b.toString();
            }
            if (o instanceof java.sql.Timestamp) return time(((java.sql.Timestamp) o).toLocalDateTime());
            if (o instanceof java.time.LocalDateTime) return time((java.time.LocalDateTime) o);
            if (o instanceof java.sql.Time) return o.toString();
            if (o instanceof java.time.temporal.TemporalAccessor) return o.toString().replace('T', ' ');
            if (o instanceof java.sql.Clob) {
                try {
                    java.sql.Clob c = (java.sql.Clob) o;
                    return c.getSubString(1, (int) Math.min(c.length(), Integer.MAX_VALUE));
                } catch (SQLException e) {
                    return fail(e, "");
                }
            }
            return o.toString();
        }

        /** a date and time as SQL writes it: 2024-05-01 13:45:00, with a fraction of a second only if there is one */
        private static String time(java.time.LocalDateTime t) {
            String s = t.toLocalDate() + " " + String.format("%02d:%02d:%02d", t.getHour(), t.getMinute(), t.getSecond());
            if (t.getNano() == 0) return s;
            String f = String.format("%09d", t.getNano()).replaceAll("0+$", "");
            return s + "." + f;
        }

        static BigDecimal dec(Object o, String col) {
            if (o == null || o == FAILED) return BigDecimal.ZERO;
            if (o instanceof BigDecimal) return (BigDecimal) o;
            if (o instanceof BigInteger) return new BigDecimal((BigInteger) o);
            if (o instanceof Long || o instanceof Integer || o instanceof Short || o instanceof Byte)
                return BigDecimal.valueOf(((Number) o).longValue());
            if (o instanceof Number) {
                double d = ((Number) o).doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) throw misuse("column " + col + " holds " + d + ", which is not a decimal number");
                return BigDecimal.valueOf(d);
            }
            if (o instanceof Boolean) return (Boolean) o ? BigDecimal.ONE : BigDecimal.ZERO;
            String s = str(o).trim();
            try {
                return new BigDecimal(s);
            } catch (NumberFormatException e) {
                throw misuse("column " + col + " holds '" + s + "', which is not a number");
            }
        }

        static long integer(Object o, String col) {
            if (o instanceof Long || o instanceof Integer || o instanceof Short || o instanceof Byte) return ((Number) o).longValue();
            BigDecimal d = dec(o, col);
            try {
                return d.toBigInteger().longValueExact();
            } catch (ArithmeticException e) {
                throw misuse("column " + col + " holds " + d.toPlainString() + ", which is too large for FIXED BINARY(63)");
            }
        }

        static double flt(Object o, String col) {
            if (o instanceof Number && !(o instanceof BigDecimal)) return ((Number) o).doubleValue();
            if (o == null || o == FAILED) return 0;
            return dec(o, col).doubleValue();
        }
    }
}
