# Databases

Two ways to use SQL databases from PL/I, both through JDBC: the PLIDB library, and
embedded SQL (`EXEC SQL`) as IBM's SQL preprocessor and DB2 provide it.

## Databases (PLIDB)

`%INCLUDE PLIDB;` declares a small SQL library. It comes with plic, so no `-I` is
needed; a file of the same name in an include directory takes its place. The library
reaches the database through a *bridge*. JDBC is built in, so any database with a JDBC
driver works: put the driver's jar on the Java class path (`plic -cp`, a `java:` line in
the deps file, or **Dependencies... ▸ Add Java Jar** in the IDE).

```pli
DEMO: PROC OPTIONS(MAIN);
  %INCLUDE PLIDB;
  DCL (C, S, R) FIXED BIN(31), N FIXED BIN(63), TOTAL FIXED DEC(11,2);
  ON CONDITION(SQLERROR) PUT SKIP LIST(DB_SQLSTATE() || ' ' || DB_MSG());
  C = DB_CONNECT('jdbc:postgresql://localhost/shop', 'app', 'secret');
  S = DB_PREPARE(C, 'SELECT title, price FROM product WHERE price < ?');
  CALL DB_BIND(S, 1, 100.00);
  R = DB_QUERY(S);
  DO WHILE(DB_NEXT(R));
    PUT SKIP LIST(DB_STR(R, 'TITLE'), DB_DEC(R, 2));
  END;
  N = DB_EXEC(C, 'DELETE FROM basket');
  CALL DB_CLOSE(C);
END DEMO;
```

* Connections, statements and cursors are `FIXED BIN(31)` handles:
  * `DB_CONNECT(url)` or `DB_CONNECT(url, user, password)` opens a connection.
  * `DB_PREPARE(c, sql)` prepares a statement, with `?` for each parameter.
  * `DB_QUERY(c, sql)` or `DB_QUERY(s)` runs a query and gives a cursor.
  * `DB_CLOSE(h)` closes any of them. Closing a connection closes its statements and cursors.
* `DB_EXEC(c, sql)` or `DB_EXEC(s)` runs a statement that gives no rows, and returns how
  many rows it changed.
* `DB_BIND(s, n, value)` gives parameter *n* a value. The value's PL/I type decides the
  SQL one: `FIXED BIN` is an integer, `FIXED DEC` an exact decimal, `FLOAT` a double,
  `CHARACTER` a string and `BIT(1)` a boolean. Trailing blanks are dropped from strings;
  `DB_BIND_EXACT` keeps them. `DB_BIND_NULL(s, n)` binds NULL. A value stays bound
  until it is replaced, so a statement can run many times.
* `DB_NEXT(r)` moves to the next row and returns `'0'B` after the last one.
* `DB_STR`, `DB_INT`, `DB_DEC` and `DB_FLOAT` get a value from the current row. Their
  second argument is the column's number or its name (case does not matter). NULL gives
  the null string or 0; `DB_ISNULL(r, col)` tells them apart.
  * `DB_DEC` returns `FIXED DEC(31,10)`. Assign it to the precision you want.
  * Dates and times come back as strings such as `2026-12-01 10:30:00`.
  * `DB_COLUMNS(r)` and `DB_COLNAME(r, n)` describe the columns.
* Transactions: `DB_AUTOCOMMIT(c, '0'B)` stops committing after each statement. Then
  `DB_COMMIT(c)` or `DB_ROLLBACK(c)` ends each transaction.
* **Errors.** An error from the database raises `CONDITION(SQLERROR)`.
  * `DB_SQLSTATE()`, `DB_SQLCODE()` and `DB_MSG()` describe the error. After each call
    that works they are `'00000'`, 0 and the null string.
  * If the ON-unit returns, the call gives 0, -1, `'0'B` or the null string.
  * With no ON-unit, the error raises `ERROR` with the database's message.
  * Using the library wrongly also raises `ERROR`. Examples are a handle that is not open,
    or reading a row before `DB_NEXT`.

**Other bridges.** A bridge is a Java class that implements `pli.db.Bridge`, about a
dozen methods: connect, prepare, run, read rows, commit, close (see
`src/pli/db/Bridge.java`).
* `CALL DB_USE('com.example.MyBridge');` adds one, and `DB_CONNECT` then offers each URL
  to the bridges, the newest first.
* A jar can also announce its bridge to `java.util.ServiceLoader`, in
  `META-INF/services/pli.db.Bridge`. Then putting the jar on the Java class path is
  enough.

A bridge can wrap a database without JDBC, or an HTTP service, or fake one for tests:
`tests/java/plitest/TestBridge.java` is the one the tests use.

`examples/database.pli` keeps an order book in H2, a database written in Java, with a
report, a parameter query and a transaction that is rolled back. To run it, download
`h2-*.jar` and run `plic -r examples/database.pli -cp h2.jar`. `tests/fetch-libs.sh`
fetches the jar for the tests; without it, those tests are skipped.

## Embedded SQL (EXEC SQL)

`EXEC SQL` statements are translated into calls of the same JDBC bridge, as IBM's SQL
preprocessor translates them into calls of DB2. So a DB2-style program runs against any
JDBC database. The SQL text goes to the database as written, so it must be in that
database's dialect.

```pli
EXEC SQL INCLUDE SQLCA;
DCL NAME CHAR(12) VAR, QTY FIXED BIN(31), NOTE CHAR(20) VAR, NOTEI FIXED BIN(15);
EXEC SQL CONNECT TO :URL USER :USR USING :PW;
EXEC SQL SELECT qty, note INTO :QTY, :NOTE :NOTEI FROM fruit WHERE name = :NAME;
IF SQLCODE = 100 THEN PUT SKIP LIST('no such fruit');

EXEC SQL DECLARE C1 CURSOR FOR SELECT name, qty FROM fruit WHERE qty > :QTY;
EXEC SQL OPEN C1;
EXEC SQL WHENEVER NOT FOUND GO TO DONE;
DO WHILE('1'B);
  EXEC SQL FETCH C1 INTO :NAME, :QTY;
  PUT SKIP LIST(NAME, QTY);
END;
DONE: EXEC SQL CLOSE C1;
EXEC SQL COMMIT;
```

* **Statements:**
  * `SELECT ... INTO`, `INSERT`, `UPDATE`, `DELETE` and the other statements that give
    no rows, such as `CREATE TABLE`.
  * Cursors: `DECLARE c CURSOR FOR`, `OPEN`, `FETCH [NEXT] [FROM] ... INTO`, `CLOSE`.
    `WITH HOLD` keeps a cursor open after `COMMIT`.
  * Scrollable cursors: `DECLARE c SCROLL CURSOR FOR`, then `FETCH PRIOR`, `FIRST`,
    `LAST`, `CURRENT`, `ABSOLUTE n` and `RELATIVE n` (`n` an integer or a host variable),
    and `FETCH BEFORE` or `AFTER` to move without reading a row.
  * Positioned changes: `UPDATE t SET col = value, ... WHERE CURRENT OF c` and `DELETE
    FROM t WHERE CURRENT OF c`, for a cursor whose `SELECT` ends `FOR UPDATE [OF ...]`.
    The row is changed through the cursor (a JDBC updatable result set). A value is a
    host variable, a constant, `NULL` or an SQL expression, such as `n * 2 + :x` or
    `UPPER(name)`. The database works out an expression (as `VALUES`), with the row's
    values for the names of the cursor's columns.
  * `CALL proc(...)`: the host variables that the database says are `OUT` or `INOUT`
    parameters get their values back, with indicators for `NULL`.
  * `COMMIT` and `ROLLBACK`.
  * Dynamic SQL: `PREPARE s FROM :text`, `EXECUTE s USING ...`, `EXECUTE IMMEDIATE`, and a
    cursor `FOR s` opened `USING ...`.
  * The SQLDA, for statements whose columns are known only at run time. `INCLUDE SQLDA`
    declares DB2's `SQLDA BASED(SQLDAPTR)`, with `SQLVAR(SQLSIZE REFER(SQLN))`.
    * `DESCRIBE s INTO :sqlda` and `PREPARE s INTO :sqlda FROM :text` set `SQLD` and each
      column's `SQLTYPE`, `SQLLEN` and `SQLNAME`, with DB2's codes (496 `INTEGER`, 449 a
      `VARCHAR` that can be `NULL`, 484 `DECIMAL` with `SQLLEN` = precision * 256 +
      scale, 404, 408 and 412 `BLOB`, `CLOB` and `DBCLOB`, 996 `DECFLOAT`, ...). If `SQLN`
      is too small, only `SQLD` is set and SQLCODE is +236.
    * **The extended SQLDA** (`SQLVAR2`) is for LOBs. The program asks for it with
      `SQLN` at least twice the number of columns and `SQLDOUBLED` ('2') in byte 7 of
      `SQLDAID`. Then `SQLVAR2(SQLD + k)`, in `SQLDA2` (declared by `INCLUDE SQLDA`), has
      `SQLLONGL`, the length of LOB column `k`. Without it, a statement with LOB columns
      gets only `SQLD`, and SQLCODE +238.
    * **A LOB's `SQLDATA`** points to DB2's LOB structure: a `FIXED BIN(31)` length, then
      the data (`CHAR` for `BLOB` and `CLOB`, `WIDECHAR` for `DBCLOB`). `SQLLONGL` is how
      much it holds, in bytes (characters for `DBCLOB`): `FETCH` cuts a longer value to it,
      and on input a longer length is SQLCODE -311.
    * **A `DECFLOAT`'s `SQLDATA`** (`SQLLEN` 8 or 16) points to a `FLOAT DEC(16)` or
      `FLOAT DEC(34)`, which are binary floating point here, so about 16 digits are kept.
    * `DESCRIBE INPUT s INTO :sqlda` describes the `?` parameters.
    * `FETCH c USING DESCRIPTOR :sqlda` stores each column, in DB2's form for its
      `SQLTYPE`, where `SQLDATA` points, and its indicator where `SQLIND` points.
      `OPEN c USING DESCRIPTOR` and `EXECUTE s USING DESCRIPTOR` take the parameters'
      values from there.
    * `SQLDATA` can point to a variable of the column's type, or to any storage, such as
      a `CHAR` buffer, that a `BASED` variable then reads.
  * `SET :x = expression` and `VALUES ... INTO`.
  * `WHENEVER SQLERROR | SQLWARNING | NOT FOUND`, with `CONTINUE` or `GO TO label`.
  * `INCLUDE SQLCA` and `INCLUDE SQLDA`, and `INCLUDE member` for host declarations (as
    `%INCLUDE`).
  * `BEGIN/END DECLARE SECTION` and `DECLARE ... TABLE` are accepted.
* **Host variables:**
  * They are written `:name`, `:a.b`, `:name:ind` or `:name INDICATOR :ind`.
  * A host structure stands for its members, in order, and an indicator array goes with it.
  * The values are numbers, strings and `BIT(1)`, converted by PL/I's rules. A `CHAR` value
    loses its trailing blanks, so it compares equal to a `VARCHAR` column.
  * A `NULL` leaves the host variable as it was and sets its indicator to -1. A `NULL`
    without an indicator is SQLCODE -305.
* **Errors** do not raise a condition. They set the SQLCA, as DB2 does:
  * SQLCODE is 100 for no row, including an `UPDATE` or `DELETE` that changes none.
  * DB2's own numbers are used for the errors found here: -305, -811 (more than one row),
    -501 and -502 (a cursor that is not open, or already open), -508 and -510 (`WHERE
    CURRENT OF` a cursor that is not on a row, or not `FOR UPDATE`), -518 (a statement
    that is not prepared), -804 (an SQLDA with no `SQLDATA` or an `SQLTYPE` that is not
    supported, or a LOB without the extended SQLDA), -311 (a LOB longer than its
    `SQLLONGL`), +236 and +238 (an SQLDA too small, or not doubled for LOBs), and -842,
    -843 and -900 for connections.
  * Other errors give the database's error code, made negative.
  * SQLSTATE, SQLERRM and SQLERRD(3), the rows changed, are set too.
* **The connection** is made by `CONNECT TO :url [USER :u USING :p]`. Without one, it is
  made at the first statement from the environment variables `PLISQL_URL`, `PLISQL_USER`
  and `PLISQL_PASSWORD`.
  * Statements form a unit of work, as on DB2. When the program ends, the work is
    committed, or rolled back if the program ended with an error.
  * `CONNECT RESET` and `DISCONNECT` commit and close the connection.
  * **Several connections:** `CONNECT TO :url AS name` opens another one, as DB2's type
    2 connections do, and makes it current. `SET CONNECTION name` chooses the current
    one. `DISCONNECT` or `RELEASE` with `name`, `CURRENT` or `ALL` ends one or all.
    `COMMIT` and `ROLLBACK` apply to every connection. A `CONNECT` without `AS`
    replaces the current connection, as before.
* **Not supported:** LOB host variables (`SQL TYPE IS CLOB(n)`) and LOB locators; use an
  SQLDA, or a `CHAR` or `VARCHAR` host variable for a `CLOB` that fits.

`examples/embeddedsql.pli` (host variables, cursors, `WHERE CURRENT OF`, `ROLLBACK`) and
`examples/dynsql.pli` (an SQLDA that prints any query) are longer examples.
`tests/sql_h2.pli`, `tests/sql_more.pli`, `tests/sql_cursors.pli`, `tests/sql_sqlda.pli`
and `tests/sql_lob.pli` run against H2, and
`tests/sql_derby.pli` against Apache Derby, for stored procedures with `OUT` parameters.
