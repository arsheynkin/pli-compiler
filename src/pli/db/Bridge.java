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
    /** whether this bridge serves the URL */
    boolean accepts(String url);

    /** open a session; user and password are empty when DB_CONNECT was given only the URL */
    Session connect(String url, String user, String password) throws Exception;

    /** a connection to a database */
    interface Session {
        /** an SQL statement, with ? for its parameters */
        Statement prepare(String sql) throws Exception;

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

        void close() throws Exception;
    }

    /** the rows of a query, read forward */
    interface Cursor {
        int columns() throws Exception;

        /** the name of column col (1 is the first) */
        String columnName(int col) throws Exception;

        /** move to the next row: false when there are no more */
        boolean next() throws Exception;

        /** the value in column col of the current row; null for SQL NULL */
        Object get(int col) throws Exception;

        void close() throws Exception;
    }
}
