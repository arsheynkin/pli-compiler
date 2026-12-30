package pli.db;

/**
 * A database bridge: what the PL/I database library (pli.db.Db, %INCLUDE PLIDB) talks to.
 *
 * <p>JDBC is built in ({@link JdbcBridge}, for URLs that start with "jdbc:"). Another bridge is a Java
 * class with a public no-argument constructor that implements this interface. It is found by
 * DB_USE('class.name') in the program, or through java.util.ServiceLoader (a file
 * META-INF/services/pli.db.Bridge in its jar that names the class), with the jar or folder on the Java
 * class path (plic -cp, or java: in the deps file / Dependencies in the IDE). DB_CONNECT asks the bridges
 * in turn, the most recently registered first, whether they accept the URL.
 *
 * <p>Any exception a bridge throws is an SQL error: it raises CONDITION(SQLERROR) in the program. A
 * java.sql.SQLException gives DB_SQLSTATE and DB_SQLCODE their values.
 *
 * <p>Values passed to a statement are Long, java.math.BigDecimal, Double, String, Boolean or null
 * (SQL NULL). Column values may be any object: Number, String, Boolean, byte[], java.sql dates and
 * times, java.time values, java.sql.Clob; anything else is taken by its toString().
 */
public interface Bridge {
    /** in {@link Statement#outputs()}: a parameter that is an input only */
    Object IN = new Object() {
        @Override
        public String toString() { return "IN"; }
    };

    /** a column of a statement's rows, or one of its parameters (DESCRIBE): its type is one of java.sql.Types */
    final class Column {
        public final String name;
        public final int type, precision, scale;
        public final boolean nullable;
        /** the database's name for the type, such as DECFLOAT (empty if not known) */
        public final String typeName;

        public Column(String name, int type, int precision, int scale, boolean nullable) {
            this(name, type, precision, scale, nullable, "");
        }

        public Column(String name, int type, int precision, int scale, boolean nullable, String typeName) {
            this.name = name == null ? "" : name;
            this.type = type;
            this.precision = precision;
            this.scale = scale;
            this.nullable = nullable;
            this.typeName = typeName == null ? "" : typeName;
        }
    }

    /** whether this bridge serves the URL */
    boolean accepts(String url);

    /** open a session; user and password are empty when DB_CONNECT was given only the URL */
    Session connect(String url, String user, String password) throws Exception;

    /** a connection to a database */
    interface Session {
        /** an SQL statement, with ? for its parameters */
        Statement prepare(String sql) throws Exception;

        /**
         * A query for a cursor (EXEC SQL): scroll, its rows can be read in any order ({@link Cursor#move});
         * updatable, its current row can be changed ({@link Cursor#update}, {@link Cursor#delete}); hold, it
         * stays open after COMMIT. A bridge that has none of these needs only {@link #prepare(String)}.
         */
        default Statement prepare(String sql, boolean scroll, boolean updatable, boolean hold) throws Exception {
            if (scroll) throw new UnsupportedOperationException("this database bridge has no scrollable cursors");
            if (updatable) throw new UnsupportedOperationException("this database bridge has no updatable cursors (WHERE CURRENT OF)");
            return prepare(sql);
        }

        /** CALL of a stored procedure: its output parameters are given by {@link Statement#outputs()} */
        default Statement prepareCall(String sql) throws Exception {
            return prepare(sql);
        }

        void autoCommit(boolean on) throws Exception;

        void commit() throws Exception;

        void rollback() throws Exception;

        void close() throws Exception;
    }

    interface Statement {
        /**
         * Run the statement with these parameter values (params[0] is the first ?). Returns its rows, or
         * null when it gives none (then {@link #updateCount()} says how many rows it changed).
         */
        Cursor run(Object[] params) throws Exception;

        /** after a run that gave no rows: the number of rows it changed (-1: not known) */
        long updateCount() throws Exception;

        /**
         * After a run of a CALL ({@link Session#prepareCall}): the value of each parameter, {@link Bridge#IN} for
         * one that is an input only. null: none is an output.
         */
        default Object[] outputs() throws Exception {
            return null;
        }

        /** DESCRIBE: the columns of the rows the statement gives (none if it gives no rows), or with input its parameters */
        default Column[] describe(boolean input) throws Exception {
            throw new UnsupportedOperationException("this database bridge cannot DESCRIBE a statement");
        }

        void close() throws Exception;
    }

    /** the rows of a query, read forward */
    interface Cursor {
        int columns() throws Exception;

        /** the name of column col (1 is the first) */
        String columnName(int col) throws Exception;

        /** move to the next row: false when there are no more */
        boolean next() throws Exception;

        /**
         * FETCH of a scrollable cursor: how is NEXT, PRIOR, FIRST, LAST, CURRENT, BEFORE, AFTER, ABSOLUTE or
         * RELATIVE (n: the row for the last two). False when there is no row there (always for BEFORE and AFTER).
         */
        default boolean move(String how, long n) throws Exception {
            if (how.equals("NEXT")) return next();
            throw new UnsupportedOperationException("this database bridge has no scrollable cursors (FETCH " + how + ")");
        }

        /** UPDATE ... WHERE CURRENT OF: the columns of the current row get these values (null: SQL NULL) */
        default void update(String[] columns, Object[] values) throws Exception {
            throw new UnsupportedOperationException("this database bridge has no updatable cursors (WHERE CURRENT OF)");
        }

        /** DELETE ... WHERE CURRENT OF: the current row is deleted */
        default void delete() throws Exception {
            throw new UnsupportedOperationException("this database bridge has no updatable cursors (WHERE CURRENT OF)");
        }

        /** the value in column col of the current row; null for SQL NULL */
        Object get(int col) throws Exception;

        void close() throws Exception;
    }
}
