 /* host variables for table FRUIT, as DCLGEN would declare them (EXEC SQL INCLUDE SQLFRUIT) */
 EXEC SQL DECLARE fruit TABLE (name VARCHAR(12) NOT NULL, qty INT, price DECIMAL(7,2), note VARCHAR(20));
 DCL 1 DCLFRUIT,
       2 NAME  CHAR(12) VAR,
       2 QTY   FIXED BIN(31),
       2 PRICE FIXED DEC(7,2);
 DCL IND(3) FIXED BIN(15);
