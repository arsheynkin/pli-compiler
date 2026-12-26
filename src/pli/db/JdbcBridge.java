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

    private static final class JStatement implements Statement {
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
        public Object get(int col) throws SQLException {
            return rs.getObject(col);
        }

        @Override
        public void close() throws SQLException {
            rs.close();
        }
    }
}
