package pli.db;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Properties;
import java.util.ServiceLoader;

/** The built-in bridge: JDBC, for URLs that start with "jdbc:". The driver's jar must be on the Java class path. */
public final class JdbcBridge implements Bridge {
    @Override
    public boolean accepts(String url) {
        return url.regionMatches(true, 0, "jdbc:", 0, 5);
    }

    @Override
    public Session connect(String url, String user, String password) throws SQLException {
        Properties p = new Properties();
        if (!user.isEmpty()) p.setProperty("user", user);
        if (!password.isEmpty()) p.setProperty("password", password);
        // Drivers on the program's class path are not seen by DriverManager (it only gives a driver to code
        // that its own class loader can see), so look for one through the context loader first.
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl != null) {
            for (Driver d : ServiceLoader.load(Driver.class, cl)) {
                if (d.acceptsURL(url)) {
                    Connection c = d.connect(url, p);
                    if (c != null) return new JSession(c);
                }
            }
        }
        try {
            return new JSession(DriverManager.getConnection(url, p));
        } catch (SQLException e) {
            if ("08001".equals(e.getSQLState()) && e.getMessage() != null && e.getMessage().startsWith("No suitable driver"))
                throw new SQLException("no JDBC driver for " + url + " on the Java class path (put the driver's jar "
                        + "on it: plic -cp, or java: in the deps file / Dependencies in the IDE)", "08001", e);
            throw e;
        }
    }

    private static final class JSession implements Session {
        final Connection c;

        JSession(Connection c) {
            this.c = c;
        }

        @Override
        public Statement prepare(String sql) throws SQLException {
            return new JStatement(c.prepareStatement(sql));
        }

        @Override
        public Statement prepare(String sql, boolean scroll, boolean updatable, boolean hold) throws SQLException {
            return new JStatement(c.prepareStatement(sql, scroll ? ResultSet.TYPE_SCROLL_INSENSITIVE : ResultSet.TYPE_FORWARD_ONLY,
                    updatable ? ResultSet.CONCUR_UPDATABLE : ResultSet.CONCUR_READ_ONLY,
                    hold ? ResultSet.HOLD_CURSORS_OVER_COMMIT : ResultSet.CLOSE_CURSORS_AT_COMMIT));
        }

        @Override
        public Statement prepareCall(String sql) throws SQLException {
            return new JCall(c.prepareCall(sql));
        }

        @Override
        public void autoCommit(boolean on) throws SQLException {
            c.setAutoCommit(on);
        }

        @Override
        public void commit() throws SQLException {
            if (!c.getAutoCommit()) c.commit();
        }

        @Override
        public void rollback() throws SQLException {
            if (!c.getAutoCommit()) c.rollback();
        }

        @Override
        public void close() throws SQLException {
            c.close();
        }
    }

    /**
     * CALL: the parameters the database says are OUT or INOUT are registered as outputs (with the type it
     * gives them); one whose mode it does not know is an input.
     */
    private static final class JCall extends JStatement {
        final java.sql.CallableStatement cs;
        int[] modes, types;

        JCall(java.sql.CallableStatement cs) {
            super(cs);
            this.cs = cs;
        }

        @Override
        public Cursor run(Object[] params) throws SQLException {
            if (modes == null) {
                modes = new int[params.length];
                types = new int[params.length];
                try {
                    java.sql.ParameterMetaData md = cs.getParameterMetaData();
                    for (int i = 0; i < params.length && i < md.getParameterCount(); i++) {
                        modes[i] = md.getParameterMode(i + 1);
                        types[i] = md.getParameterType(i + 1);
                    }
                } catch (SQLException | UnsupportedOperationException e) {
                    // modes not known: all inputs
                }
            }
            for (int i = 0; i < params.length; i++) {
                boolean out = modes[i] == java.sql.ParameterMetaData.parameterModeOut
                        || modes[i] == java.sql.ParameterMetaData.parameterModeInOut;
                if (modes[i] != java.sql.ParameterMetaData.parameterModeOut) {
                    if (params[i] == null) cs.setNull(i + 1, Types.NULL);
                    else cs.setObject(i + 1, params[i]);
                }
                if (out) cs.registerOutParameter(i + 1, types[i] == 0 ? Types.VARCHAR : types[i]);
            }
            return cs.execute() ? new JCursor(cs.getResultSet()) : null;
        }

        @Override
        public Object[] outputs() throws SQLException {
            if (modes == null) return null;
            Object[] v = new Object[modes.length];
            boolean any = false;
            for (int i = 0; i < v.length; i++) {
                boolean out = modes[i] == java.sql.ParameterMetaData.parameterModeOut
                        || modes[i] == java.sql.ParameterMetaData.parameterModeInOut;
                v[i] = out ? cs.getObject(i + 1) : IN;
                any |= out;
            }
            return any ? v : null;
        }
    }

    private static class JStatement implements Statement {
        final PreparedStatement ps;

        JStatement(PreparedStatement ps) {
            this.ps = ps;
        }

        @Override
        public Cursor run(Object[] params) throws SQLException {
            for (int i = 0; i < params.length; i++) {
                if (params[i] == null) ps.setNull(i + 1, Types.NULL);
                else ps.setObject(i + 1, params[i]);
            }
            return ps.execute() ? new JCursor(ps.getResultSet()) : null;
        }

        @Override
        public Column[] describe(boolean input) throws SQLException {
            if (input) {
                java.sql.ParameterMetaData m = ps.getParameterMetaData();
                Column[] c = new Column[m.getParameterCount()];
                for (int i = 1; i <= c.length; i++)
                    c[i - 1] = new Column("", m.getParameterType(i), m.getPrecision(i), m.getScale(i),
                            m.isNullable(i) != java.sql.ParameterMetaData.parameterNoNulls, typeName(m, i));
                return c;
            }
            ResultSetMetaData m = ps.getMetaData();
            if (m == null) return new Column[0];
            Column[] c = new Column[m.getColumnCount()];
            for (int i = 1; i <= c.length; i++)
                c[i - 1] = new Column(m.getColumnLabel(i), m.getColumnType(i), m.getPrecision(i), m.getScale(i),
                        m.isNullable(i) != ResultSetMetaData.columnNoNulls, m.getColumnTypeName(i));
            return c;
        }

        private static String typeName(java.sql.ParameterMetaData m, int i) {
            try {
                return m.getParameterTypeName(i);
            } catch (SQLException | RuntimeException e) {
                return "";
            }
        }

        @Override
        public long updateCount() throws SQLException {
            try {
                return ps.getLargeUpdateCount();
            } catch (UnsupportedOperationException | SQLException e) {
                return ps.getUpdateCount();
            }
        }

        @Override
        public void close() throws SQLException {
            ps.close();
        }
    }

    private static final class JCursor implements Cursor {
        final ResultSet rs;
        final ResultSetMetaData md;

        JCursor(ResultSet rs) throws SQLException {
            this.rs = rs;
            this.md = rs.getMetaData();
        }

        @Override
        public int columns() throws SQLException {
            return md.getColumnCount();
        }

        @Override
        public String columnName(int col) throws SQLException {
            return md.getColumnLabel(col);
        }

        @Override
        public boolean next() throws SQLException {
            return rs.next();
        }

        @Override
        public boolean move(String how, long n) throws SQLException {
            switch (how) {
                case "NEXT": return rs.next();
                case "PRIOR": return rs.previous();
                case "FIRST": return rs.first();
                case "LAST": return rs.last();
                case "CURRENT": return rs.getRow() != 0;
                case "BEFORE": rs.beforeFirst(); return false;
                case "AFTER": rs.afterLast(); return false;
                case "ABSOLUTE": return rs.absolute((int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, n)));
                case "RELATIVE": return rs.relative((int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, n)));
                default: throw new SQLException("FETCH " + how + " is not known");
            }
        }

        @Override
        public void update(String[] columns, Object[] values) throws SQLException {
            for (int i = 0; i < columns.length; i++) {
                if (values[i] == null) rs.updateNull(columns[i]);
                else rs.updateObject(columns[i], values[i]);
            }
            rs.updateRow();
        }

        @Override
        public void delete() throws SQLException {
            rs.deleteRow();
        }

        @Override
        public Object get(int col) throws SQLException {
            return rs.getObject(col);
        }

        @Override
        public void close() throws SQLException {
            rs.close();
        }
    }
}
