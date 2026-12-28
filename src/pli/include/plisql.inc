/* EXEC SQL at run time: the compiler declares these in each outermost procedure that has EXEC SQL
   statements, and turns the statements into calls of them (see pli.db.Sql) */
DCL PLISQL$START         ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.start');
DCL PLISQL$STARTPREPARED ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.startPrepared');
DCL PLISQL$IN            ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.in');
DCL PLISQL$INNULL        ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.inNull');
DCL PLISQL$EXEC          ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.exec');
DCL PLISQL$SELECT        ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.select');
DCL PLISQL$OPEN          ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.open');
DCL PLISQL$FETCH         ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.fetch');
DCL PLISQL$CLOSE         ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.close');
DCL PLISQL$PREPARE       ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.prepare');
DCL PLISQL$IMMEDIATE     ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.immediate');
DCL PLISQL$COMMIT        ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.commit');
DCL PLISQL$ROLLBACK      ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.rollback');
DCL PLISQL$CONNECT       ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.connect');
DCL PLISQL$DISCONNECT    ENTRY OPTIONS(JAVA) EXT('pli.db.Sql.disconnect');
DCL PLISQL$GOT           ENTRY RETURNS(BIT(1)) OPTIONS(JAVA) EXT('pli.db.Sql.got');
DCL PLISQL$IND           ENTRY RETURNS(FIXED BIN(15)) OPTIONS(JAVA) EXT('pli.db.Sql.ind');
DCL PLISQL$STR           ENTRY RETURNS(CHAR(32767) VAR) OPTIONS(JAVA) EXT('pli.db.Sql.str');
DCL PLISQL$CODE          ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.db.Sql.code');
DCL PLISQL$STATE         ENTRY RETURNS(CHAR(5)) OPTIONS(JAVA) EXT('pli.db.Sql.state');
DCL PLISQL$ERRM          ENTRY RETURNS(CHAR(70) VAR) OPTIONS(JAVA) EXT('pli.db.Sql.errm');
DCL PLISQL$ROWS          ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('pli.db.Sql.rows');
DCL PLISQL$WARN          ENTRY RETURNS(CHAR(1)) OPTIONS(JAVA) EXT('pli.db.Sql.warn');
