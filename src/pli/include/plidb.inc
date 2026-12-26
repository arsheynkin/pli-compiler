/* PLIDB: SQL databases from PL/I (%INCLUDE PLIDB; inside a procedure).
   The database is reached through a bridge: JDBC is built in, for URLs that start with jdbc:
   (the driver's jar goes on the Java class path: plic -cp, or java: in the deps file).
   Connections, statements and cursors are FIXED BIN(31) handles.
   An error from the database raises CONDITION(SQLERROR); DB_SQLSTATE, DB_SQLCODE and DB_MSG
   describe it. With no ON CONDITION(SQLERROR) unit, it raises ERROR. */

DCL SQLERROR CONDITION;

/* DB_USE('class.name'): add a bridge (a Java class that implements pli.db.Bridge) */
DCL DB_USE        ENTRY OPTIONS(JAVA) EXT('pli.db.Db.use');

/* C = DB_CONNECT(url) or DB_CONNECT(url, user, password) */
DCL DB_CONNECT    ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.db.Db.connect');
/* CALL DB_AUTOCOMMIT(c, '0'B) to group statements, then DB_COMMIT(c) or DB_ROLLBACK(c) */
DCL DB_AUTOCOMMIT ENTRY OPTIONS(JAVA) EXT('pli.db.Db.autoCommit');
DCL DB_COMMIT     ENTRY OPTIONS(JAVA) EXT('pli.db.Db.commit');
DCL DB_ROLLBACK   ENTRY OPTIONS(JAVA) EXT('pli.db.Db.rollback');
/* DB_CLOSE(handle): a connection, a statement or a cursor */
DCL DB_CLOSE      ENTRY OPTIONS(JAVA) EXT('pli.db.Db.close');

/* N = DB_EXEC(c, sql), or DB_EXEC(s) for a prepared statement: the rows it changed */
DCL DB_EXEC       ENTRY RETURNS(FIXED BIN(63)) OPTIONS(JAVA) EXT('pli.db.Db.exec');
/* S = DB_PREPARE(c, sql), with ? for each parameter; then DB_BIND(s, n, value) */
DCL DB_PREPARE    ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.db.Db.prepare');
DCL DB_BIND       ENTRY OPTIONS(JAVA) EXT('pli.db.Db.bind');
DCL DB_BIND_EXACT ENTRY OPTIONS(JAVA) EXT('pli.db.Db.bindExact');
DCL DB_BIND_NULL  ENTRY OPTIONS(JAVA) EXT('pli.db.Db.bindNull');

/* R = DB_QUERY(c, sql) or DB_QUERY(s); DO WHILE(DB_NEXT(R)); ... END; */
DCL DB_QUERY      ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.db.Db.query');
DCL DB_NEXT       ENTRY RETURNS(BIT(1)) OPTIONS(JAVA) EXT('pli.db.Db.next');
DCL DB_COLUMNS    ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.db.Db.columns');
DCL DB_COLNAME    ENTRY RETURNS(CHAR(128) VAR) OPTIONS(JAVA) EXT('pli.db.Db.columnName');
/* the current row's values; the column is its number or its name */
DCL DB_STR        ENTRY RETURNS(CHAR(32767) VAR) OPTIONS(JAVA) EXT('pli.db.Db.str');
DCL DB_INT        ENTRY RETURNS(FIXED BIN(63)) OPTIONS(JAVA) EXT('pli.db.Db.integer');
DCL DB_DEC        ENTRY RETURNS(FIXED DEC(31,10)) OPTIONS(JAVA) EXT('pli.db.Db.dec');
DCL DB_FLOAT      ENTRY RETURNS(FLOAT BIN(53)) OPTIONS(JAVA) EXT('pli.db.Db.flt');
DCL DB_ISNULL     ENTRY RETURNS(BIT(1)) OPTIONS(JAVA) EXT('pli.db.Db.isNull');

/* the last error: '00000', 0 and '' after a call that worked */
DCL DB_SQLSTATE   ENTRY RETURNS(CHAR(5) VAR) OPTIONS(JAVA) EXT('pli.db.Db.sqlstate');
DCL DB_SQLCODE    ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.db.Db.sqlcode');
DCL DB_MSG        ENTRY RETURNS(CHAR(1000) VAR) OPTIONS(JAVA) EXT('pli.db.Db.message');
