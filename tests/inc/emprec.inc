/* employee record layout (included by preproc.pli) */
DCL 1 EMP,
      2 ID    FIXED BIN(31),
      2 NAME  CHAR(NAMELEN),
      2 PAY   FIXED DEC(9,2);
