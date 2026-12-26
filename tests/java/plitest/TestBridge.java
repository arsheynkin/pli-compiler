package plitest;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Arrays;
import pli.db.Bridge;

/**
 * A database bridge for the tests (tests/db_bridge.pli): URLs test:NAME. It has no tables; its
 * "SQL" is a few commands, and it prints what is done to it.
 *   ROWS n   a query: n rows of ID, NAME, PRICE, RATIO, FLAG, NOTHING, WHEN
 *   ECHO     a query: one row, the parameters as columns P1, P2, ..., then TYPES
 *   FAIL msg fails when it runs (SQLSTATE 42000, code 42)
 *   other    an update: prints the text and parameters; changes as many rows as there are parameters
 */
public final class TestBridge implements Bridge {
    @Override
    public boolean accepts(String url) {
        return url.startsWith("test:");
    }

    @Override
    public Session connect(String url, String user, String password) throws SQLException {
        if (url.equals("test:down")) throw new SQLException("the test database is down", "08001", 7);
        System.out.println("[test] connect " + url + (user.isEmpty() ? "" : " as " + user));
        return new Session() {
            @Override
            public Statement prepare(String sql) throws SQLException {
                if (sql.isEmpty()) throw new SQLException("empty statement", "42000", 1);
                return new TStatement(sql);
            }

            @Override
            public void autoCommit(boolean on) {
                System.out.println("[test] autocommit " + on);
            }

            @Override
            public void commit() {
                System.out.println("[test] commit");
            }

            @Override
            public void rollback() {
                System.out.println("[test] rollback");
            }

            @Override
            public void close() {
                System.out.println("[test] close " + url);
            }
        };
    }

    private static final class TStatement implements Statement {
        final String sql;
        long count;

        TStatement(String sql) {
            this.sql = sql;
        }

        @Override
        public Cursor run(Object[] p) throws SQLException {
            String[] w = sql.split("\\s+", 2);
            switch (w[0].toUpperCase()) {
                case "FAIL":
                    throw new SQLException(w.length > 1 ? w[1] : "failed", "42000", 42);
                case "ROWS": {
                    int n = Integer.parseInt(w[1]);
                    Object[][] rows = new Object[n][];
                    for (int i = 1; i <= n; i++) {
                        rows[i - 1] = new Object[] {(long) i, "row " + i, new BigDecimal(i).multiply(new BigDecimal("1.25")),
                            i / 4.0, i % 2 == 0, null, Timestamp.valueOf("2026-12-2" + i + " 10:30:00")};
                    }
                    return new TCursor(new String[] {"ID", "NAME", "PRICE", "RATIO", "FLAG", "NOTHING", "WHEN"}, rows);
                }
                case "ECHO": {
                    String[] names = new String[p.length + 1];
                    Object[] row = Arrays.copyOf(p, p.length + 1);
                    StringBuilder types = new StringBuilder();
                    for (int i = 0; i < p.length; i++) {
                        names[i] = "P" + (i + 1);
                        types.append(i > 0 ? " " : "").append(p[i] == null ? "null" : p[i].getClass().getSimpleName());
                    }
                    names[p.length] = "TYPES";
                    row[p.length] = types.toString();
                    return new TCursor(names, new Object[][] {row});
                }
                default:
                    System.out.println("[test] run " + sql + " " + Arrays.toString(p));
                    count = p.length;
                    return null;
            }
        }

        @Override
        public long updateCount() {
            return count;
        }

        @Override
        public void close() {
        }
    }

    private static final class TCursor implements Cursor {
        final String[] names;
        final Object[][] rows;
        int at = -1;

        TCursor(String[] names, Object[][] rows) {
            this.names = names;
            this.rows = rows;
        }

        @Override
        public int columns() {
            return names.length;
        }

        @Override
        public String columnName(int col) throws SQLException {
            check(col);
            return names[col - 1];
        }

        @Override
        public boolean next() {
            return ++at < rows.length;
        }

        @Override
        public Object get(int col) throws SQLException {
            check(col);
            return rows[at][col - 1];
        }

        private void check(int col) throws SQLException {
            if (col < 1 || col > names.length) throw new SQLException("there is no column " + col, "07009", 3);
        }

        @Override
        public void close() {
            System.out.println("[test] cursor closed");
        }
    }
}
