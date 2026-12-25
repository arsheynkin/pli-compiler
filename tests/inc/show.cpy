%XINCLUDE emprec;     /* already included: skipped */
SHOW: PROC;
  PUT SKIP EDIT(ID, NAME, PAY)(F(5), X(2), A, F(10,2));
END SHOW;
DIVIDE_BY: PROC(N);
  DCL N FIXED BIN, Q FIXED BIN;
  Q = 100 / N;      /* line 7 of show.cpy */
END DIVIDE_BY;
