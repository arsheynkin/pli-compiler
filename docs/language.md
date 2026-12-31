# Supported language

## Program structure

`PROCEDURE OPTIONS(MAIN)`, nested and external (top-level)
procedures. `M: PROC(PARM) OPTIONS(MAIN); DCL PARM CHAR(100) VARYING;` gets the
command line (`plic -r m.pli -- a b` gives `'a b'`). Also `RECURSIVE`, `RETURNS(...)`, parameters including `(*)` array bounds and
`CHAR(*)`, `BEGIN` blocks, and labels. A parenthesized argument, as in `CALL P((X))`, is
passed as a dummy (a copy). A source file can have CR LF line ends, and a Ctrl-Z
(`'1A'x`) ends it, as in CP/M and DOS files.

## Data

`FIXED BINARY(p)`, `FIXED DECIMAL(p,q)` (exact, using BigDecimal), `FLOAT
DECIMAL/BINARY(p)`, `CHARACTER(n) [VARYING | VARYINGZ]`, `WIDECHAR(n)`, `UCHAR(n)`, `GRAPHIC(n)`,
`BIT(n)`, and arrays with any number of
dimensions and bounds `(lo:hi)`. Bounds can be expressions for automatic arrays.
Structures can be nested (`DCL 1 A, 2 B, 3 C ...`) and members can be named with full
or partial qualification. Also supported: `INITIAL` with repetition factors (`(5)0`,
`(*)'1'B`, `(N-1)0` with a constant expression), `STATIC`, `CONTROLLED`, `BASED`, factored declarations `DCL (A,B) FIXED`, the PL/I default
attributes (`FIXED` alone means `FIXED DEC(5)`, and a scale factor means `FIXED`:
`DEC(7,2)` is `FIXED DEC(7,2)`), and implicit declaration (names
starting I–N are `FIXED BIN(15)`, others `FLOAT DEC(6)`, with a warning).

## More declarations and statements

* In `INITIAL`, `(3)'AB'` is a string repetition factor: one value, `'ABABAB'`. To repeat
  a string item, give the item its own factor: `(3)(1)'AB'`, or `(*)((1)'1'B)`.
* `DCL W CHAR(LENGTH(S))` gives an `AUTOMATIC` string a length computed when its
  block is entered. A `CONTROLLED` or `BASED` one computes it at each `ALLOCATE`.
  Assignments keep that length, padding or truncating.
* `ALLOCATE A(3) INITIAL(10, 20, 30);` replaces the declared `INITIAL`.
* A `CONTROLLED` parameter (`DCL Q(*) FIXED BIN CONTROLLED`) takes a `CONTROLLED`
  argument of the same type. `ALLOCATE` and `FREE` in the procedure act on the
  argument's own stack of allocations.
* `(0:*)` bounds on a parameter are taken from the argument, as `(*)` bounds are.
* `OPTIONAL` parameters (`DCL C CHAR(8) OPTIONAL;`, and `ENTRY(FIXED BIN, PTR OPTIONAL)`
  in a declaration) can be omitted: write `*` for the argument, as in
  `CALL P(10, *, 1.5)`, or leave off trailing ones, as in `CALL P(10)`. `OMITTED(C)` and
  `PRESENT(C)` tell the procedure which were given. An omitted parameter can be passed on
  to another `OPTIONAL` parameter. Using one any other way raises `ERROR`. When a
  procedure is in another file, a parameter its `ENTRY` declaration makes `OPTIONAL` must
  be `OPTIONAL` in the procedure too, or linking fails.
* `DCL (U0, U1) CONDITION;` declares programmer-named conditions. `SIGNAL CONDITION(U1)`
  with no ON-unit writes a message and goes on, as in PL/I. `ATTENTION` is accepted but
  never raised.
* `REAL(Z) = x;` and `IMAG(Z) = y;` change one part of a complex variable.
* `UNSIGNED FIXED BINARY(n)` takes `n` bits (`BIN(8)` is one byte) in a `UNION` and
  in `UNSPEC`, and is read back without a sign.
* `DCL 1 *, 2 *` fillers and `DCL SYSIN FILE RECORD INPUT;` (standard input read
  record by record) are accepted.
* Members of a `UNION` and arrays `DEFINED` with `iSUB` can be used as whole arrays
  (`SUM(D)`, `ANY(DIAG = 5)`, `PUT EDIT (LETTERS)`). A scalar member of a `UNION`
  can be the target of `READ INTO` / `WRITE FROM` and can be named by `PUT DATA`.
* `HBOUND`, `LBOUND` and `DIM` of an array of structures give its bounds.
  `GET LIST (P)` and `PUT LIST (P)` for an array of structures transmit each element in
  turn, member by member.
* `A = RANDOM() * 99;` (or any call of a procedure) assigned to a whole array is
  computed for each element.
* `name: PACKAGE [EXPORTS(...)];` holds declarations and procedures. Its declarations
  are shared by all its procedures (as `STATIC EXTERNAL`). A procedure's own declaration
  of a name hides the package's. `EXPORTS` is accepted, but every procedure stays
  callable. A missing `END` at the end of the source is assumed, with a warning.

## Arrays of structures

`DCL 1 T(10), 2 NAME CHAR(8), 2 POS(3), 3 X FLOAT` gives
members the dimensions of the structures that contain them. You can write the
subscripts after any part of the name: `T(2).POS(3).X`, `T.POS.X(2,3)` and
`X(2,3)` all name the same element. Partial qualification can leave out middle levels,
as in `T.X`. `T(I) = T(J)` assigns a whole element, `T(1).POS = 0` assigns all of its
members, and data lists expand an element into its members. A whole array of
structures can be assigned, but it must be written element by element in a data
list (`(T(I) DO I = 1 TO 10)`).

## LIKE and BY NAME

`DCL 1 COPY LIKE EMP;` gives `COPY` the members of structure `EMP`,
with their attributes and dimensions. `EMP`'s own dimension and storage class are not
copied, so `DCL 1 TEAM(3) LIKE EMP` and `DCL 1 P BASED(Q) LIKE EMP` work too. The
structure may be declared later in the program. `T = S, BY NAME;` assigns only the
members whose names, relative to the structure, are the same in `T` and `S`, whatever
their order. An expression may hold several structures: `T = A + B, BY NAME;` uses the
names that all three have. A structure without dimensions is copied into every element of
an array of structures.

## DEFINED

a `DEFINED` item has no storage of its own; it names (part of) another
variable.
* Simple defining with the same attributes: `DCL ALIAS FIXED BIN DEFINED N;`, a
  member `DEFINED S.M`, or an array on an array with the same number of dimensions.
* iSUB defining: `DCL DIAG(3) DEFINED M(1SUB, 1SUB);` or the transpose
  `DEFINED M(2SUB, 1SUB)`.
* String overlay: a `CHAR` or `BIT` item, or an array of them, on a `CHAR` or `BIT`
  string that is not `VARYING`, from `POSITION(n)`:
  `DCL MONTH CHAR(2) DEFINED DATE POSITION(5);` or `DCL DIGITS(8) CHAR(1) DEFINED DATE;`.
  A `CHAR` item (not `VARYING`) can also overlay the storage of a structure:
  `DCL WHOLE CHAR(80) DEFINED RECORD;`.
* A structure `DEFINED` on a structure, with matching members, which are paired by
  position.

## REFER (self-defining structures)

in a `BASED` structure, `2 TEXT CHAR(N REFER(LEN))`
and `2 VALS(N REFER(COUNT)) FLOAT` take their length and bound from the expression at
`ALLOCATE`. Then `ALLOCATE` stores the value in the member named by `REFER`, which must
be an earlier `FIXED` scalar of the same structure.

## PICTURE

`PIC '$$$,$$9V.99'`, `PIC 'ZZ9'`, `PIC 'S999'`, `PIC '99/99/9999'`, `PIC
'ZZZ9V.99CR'`, `PIC '9V.999ES99'` (float) and character pictures such as `PIC
'AA9999'`. A numeric picture holds a number, and arithmetic uses it as one. Its
character value (`PUT LIST`, `||`, assignment to `CHAR`) is the edited form.
* Picture characters: `9 Z * Y`, `V`, the insertion characters `, . / B`, static and
  drifting `$ + - S`, `CR` and `DB`, `E` and `K`, and repetition factors `(5)9`.
* `T`, `I` and `R` are digits that carry the sign, overpunched as in zoned decimal:
  `{` and `A`–`I` for +0 to +9, `}` and `J`–`R` for −0 to −9. `T` always carries it,
  `I` only when the value is positive, and `R` only when it is negative. So
  `PIC '9999T'` holds −98765 as `9876N`, which is `F9F8F7F6D5` in EBCDIC.
* Assigning to a picture raises `SIZE` if the value has too many integer digits.
  A character picture raises `CONVERSION` for a character that does not fit its `X`,
  `A` or `9`.
* `PUT EDIT` and `GET EDIT` accept the format item `P'picture'`. In record I/O a
  pictured field is its edited characters.

## COMPLEX

`DCL Z COMPLEX FLOAT DEC(16)`, `COMPLEX FIXED DEC(7,2)` and `COMPLEX
FIXED BIN`. Imaginary constants are written `2I`, `1.5E3I`, and `3+4I` is an
expression.
* The operators `+ - * / **` and prefix `-` work on complex values. Mixed real and
  complex operands make a complex result, and `=` and `^=` compare.
* Built-ins: `REAL IMAG CPLX(re, im) COMPLEX CONJG`, and `ABS` (the modulus).
  `SQRT EXP LOG SIN COS TAN SINH COSH TANH` give the principal complex value.
* Assigning a complex value to a real variable takes the real part.
* `PUT LIST` writes `3+4I`, and `GET LIST` reads that form. In `PUT EDIT` a complex
  value takes two format items, one for the real part and one for the imaginary part.

## Types

* `DEFINE ALIAS NAME CHAR(20) VARYING;` names a set of attributes, used as `DCL N TYPE NAME;`.
* `DEFINE ORDINAL COLOR (RED, GREEN, BLUE VALUE(5));` defines an ordinal type, used
  as `DCL C ORDINAL COLOR;` or `TYPE COLOR`.
  * Ordinals can be assigned and compared only with the same ordinal.
  * They cannot be used in arithmetic or `PUT`.
  * Use the built-ins `ORDINALNAME ORDINALSUCC ORDINALPRED BINARYVALUE` and
    `FIRST(:COLOR:) LAST(:COLOR:)`.
  * `DO C = RED UPTHRU BLUE` steps through the members. `UPTHRU` and `DOWNTHRU` also
    work on numbers, and stop at the end value without stepping past it.
* `DEFINE STRUCTURE 1 NODE, 2 KEY FIXED BIN, 2 NEXT HANDLE NODE;` defines a structure
  type.
  * `DCL 1 S TYPE NODE;` declares a structure with its members.
  * `DCL H HANDLE NODE;` declares a typed pointer. `H = NEW(:NODE:);` allocates,
    `H=>KEY` refers to a member, and `CALL PLIFREE(H);` frees.
* `UNION` (or `CELL`) members share storage:
  `DCL 1 W UNION, 2 WORD FIXED BIN(31), 2 BYTES(4) CHAR(1);`.
  * The layout follows `ALIGNED` and `UNALIGNED`: arithmetic data and pointers are
    aligned by default, strings unaligned. (Structures outside a union have no
    padding unless `--map=ibm` is given: see [mainframe data](mainframe.md).)
  * Reading a member reinterprets the bytes (see `UNSPEC`). Values are big-endian.
* `DEFAULT RANGE(A:F) FIXED BIN(31), RANGE(TMP) CHAR VALUE(CHAR(10)), RANGE(*) ...;`
  gives the attributes of declared and implicitly declared names. A declaration's
  own attributes come first. `DEFAULT DESCRIPTORS ...` applies to parameter
  descriptors.
* `GENERIC`: `DCL SHOW GENERIC (SHOWN WHEN (FIXED BIN), SHOWC WHEN (CHAR), SHOWX
  OTHERWISE);`. The older `ENTRY(...)` form also works. The first alternative whose
  descriptors match the arguments is called. `*` matches any argument.
* In an `ENTRY` declaration, a parameter can be given no descriptor, with `*` or
  nothing: `DCL P ENTRY(FIXED BIN(31), *, , CHAR(8));`. That argument is passed as it
  is, so it must match the parameter.

## Statements

assignment, including multiple targets `A, B = 0`, compound forms
`+= -= *= /= ||=`, whole-array assignment `A = 0` and `A = B`, and the `SUBSTR`
pseudovariable. `STRING(S) = v` gives each member of a structure of `CHAR` and
`PICTURE` members (or of `BIT` members) its piece of `v`; a `PICTURE` member's piece
must fit its picture. Also `IF/THEN/ELSE`, and `DO` in all these forms: plain, `WHILE`,
`UNTIL`, `TO/BY` with any sign of `BY`, `REPEAT` (`DO K = 1 REPEAT K*2 WHILE(K < 100)`),
lists of specifications (`DO I = 1, 3, 5 TO 9, 20`, also in data lists), `DO I = e;` (runs
once), `FOREVER`, and labelled loops. `END label;` also ends the groups inside the one with
that label that have no `END` of their own (with a warning). Then
`LEAVE`/`ITERATE` with or without a label, `SELECT/WHEN/OTHERWISE` with or without a
subject, `CALL`, `RETURN`, `GO TO`, `STOP`, `EXIT`, `ON` / `REVERT` / `SIGNAL`, `ASSERT`,
`PUT`, `GET`, `OPEN`, `CLOSE`, `READ`, `WRITE`, `REWRITE`, `DELETE`, `LOCATE`,
`DISPLAY`, `ENTRY`, `FORMAT`, `DEFAULT`, `DEFINE`, `FETCH` and `RELEASE`.
* `name: ENTRY(params) [RETURNS(...)];` is a secondary entry point. It is one of its
  procedure's own statements, and execution passes through it.
  * Each entry point has its own parameters. A parameter that an entry point does not
    have must not be used when the procedure is entered there.
  * Entry points are exported like procedures, so other compilation units can call them.
* `L: FORMAT (A(10), F(8,2));` holds a format list, used in `GET`/`PUT EDIT` as
  `R(L)`. A `FORMAT` statement may itself use `R(...)`.
* **Condition prefixes:** `(SIZE, NOFOFL):` before a statement or `PROCEDURE` is
  accepted. These conditions are always enabled.
  * `(CHECK(X, Y)):` or `(CHECK):` raises `CHECK(X)` after each assignment or `GET`
    to `X`.
  * If no ON-unit handles it, the new value is printed with `PUT DATA`.
  * `ON CHECK(X)` and `SIGNAL CHECK(X)` work too, and `(NOCHECK):` turns checking
    off for a statement.

## Storage management

* `CONTROLLED` (`CTL`) scalars, arrays and structures, with `ALLOCATE` / `FREE` and
  `ALLOCATION(x)`. `ALLOCATE A(n)` and `ALLOCATE S CHAR(n)` give bounds or a length
  (needed when they are declared `(*)`). Bound expressions and `INITIAL` are evaluated
  at each `ALLOCATE`.
* `POINTER` (`PTR`) and `OFFSET` variables, arrays of pointers, and pointer parameters
  and `RETURNS(POINTER)`. Pointers can be compared with `=` and `^=`.
* `ADDR` of any variable: a scalar, an array, an array element, a structure or an
  element of an array of structures.
* Pointer arithmetic counts bytes:
  * `P + 4`, `P - 4` and `POINTERADD(P, n)` move a pointer.
  * `P - Q` and `POINTERDIFF(P, Q)` give the distance between two pointers.
  * A pointer must stay inside the variable it was made from, and move by whole
    elements (`STORAGE(x)` gives an element's size).
  * `BINARYVALUE(P)` and `POINTERVALUE(n)` convert between pointers and numbers.
* A `BASED` scalar can be read and written through any of these pointers. A `BASED`
  structure can be laid over a structure, or over an element of an array of structures.
* `BASED` and `BASED(p)` scalars, arrays and structures. You can write `P->X`,
  `P->S.M`, chains such as `P->NEXT->VAL`, and an implicit default pointer.
* `ALLOCATE x [SET(p)] [IN(area)]`, and `FREE [p->]x [IN(area)]`.
* `AREA(n)` with the `AREA` condition (the allocation is retried if the ON-unit makes
  room), `A = EMPTY()` (which frees everything in `A`), and `AREA(*)` parameters.
* The built-ins `ADDR NULL SYSNULL EMPTY POINTER OFFSET`.

## Tasking

* `EVENT` and `TASK` variables, including arrays of them.
* `CALL p(args) [TASK[(t)]] [EVENT(e)] [PRIORITY(n)]` and `ATTACH p(args) [THREAD(t)]`.
* `WAIT(e1, e2, ...) [(n)]`, where an item can be an array of events, and
  `WAIT THREAD(t)`. `DETACH` is accepted.
* `DELAY(ms)`.
* `COMPLETION(e)` and `STATUS(e)` as built-ins and as pseudovariables (to use an event as
  a signal between tasks), and `PRIORITY([t])`.
* A task that fails prints its condition, sets `STATUS` to 1 and completes its event;
  the program goes on, but exits with code 3. `STOP` in any task ends the program.
  When the main procedure ends, the tasks still running are ended too.

## Operators

`** prefix+ prefix- ^ * / + - || = ^= < > <= >= ^< ^> & | ^`, with PL/I
precedence. Infix `^` (or `¬`) is exclusive or, with the priority of `|`. Comparisons pad CHAR with blanks and BIT with zeros.
`&`, `|` and `^` on a number or a `CHAR` string first convert it to a bit string, as
`BIT(x)` does, so `A & M` with `A` and `M` `FIXED BIN(16)` works on their 16 bits. (A
decimal constant becomes a short bit string: `'1'B & 1` is `'0'B`, as in IBM PL/I.)

## Stream I/O

* `PUT [SKIP[(n)]] [PAGE] LIST(...)`, using PL/I tab stops every 24 columns.
* `PUT EDIT(...)(...)` with format items `A[(w)] F(w[,d]) E(w[,d]) P'picture' B L X(n)
  SKIP[(n)] COL(n) PAGE`, repetition factors and format groups.
  * Widths and repetition factors may be expressions, as in `F(LENGTH(S))`,
    `COL(I*4+1)` and `(N) F(6)`. A `FORMAT` statement needs constants.
  * An item that would pass the end of the line (the line size, 120 for `SYSPRINT`)
    goes on in the next line.
* `PUT (...)` and `GET (...)`, with a data list but no `LIST`, are list-directed (an
  IBM extension).
* `PUT DATA(...)` writes `NAME=value` items, ending with `;`. Arrays give each element,
  as in `A(1)=5`, and structures give each member, as in `EMP.ID=7`. With no data
  list, it writes every variable known in the block.
* `GET DATA(...)` reads such items, in any order, up to a `;`. Each name may be
  qualified fully or partly, and arrays are named by element. Items that are not in
  the list raise `NAME(f)`. `DATAFIELD()` gives the item in error. With no ON-unit,
  a message is printed and the item is skipped. With no data list, any known
  variable may be named.
* `GET [SKIP[(n)]] LIST(...)` reads blank- or comma-separated values. Strings may be
  quoted.
* `GET EDIT(...)(...)` reads with the same format items. A field never runs past the
  end of a line, and `A` with no width reads the rest of the line. `L` reads the rest
  of the line too, and the next item starts on the next line, so
  `GET EDIT(LINE)(L);` in a loop reads a file line by line (empty lines included).
* `PUT STRING(s) ...` and `GET STRING(s) ...` format into and read from a string.
* `DISPLAY(msg) [REPLY(var)]`.
* Data lists can contain whole arrays and repetitive specifications such as
  `((A(I,J) DO J = 1 TO N) DO I = 1 TO M)`.

## Files

* File constants and `FILE VARIABLE`s with the attributes `STREAM RECORD INPUT
  OUTPUT UPDATE PRINT SEQUENTIAL DIRECT KEYED ENVIRONMENT(...)`.
* `OPEN FILE(f) [attributes] TITLE('path') LINESIZE(n) PAGESIZE(n)`. With no
  `TITLE`, the path is `$DD_NAME`, or else the file name in lower case (or, for
  input, as written, if only `NAME` exists). A file is
  opened implicitly by its first `GET`, `PUT`, `READ` or `WRITE`. `CLOSE` closes it,
  and so does the end of the program.
* Stream files: `PUT/GET FILE(f)` with every form above. `PUT LIST` to a file that is
  not `PRINT` quotes strings, so that `GET LIST` reads them back.
* `PRINT` files: `PAGE`, `LINE(n)`, `PAGESIZE`, `ENDPAGE`, `LINENO`, `PAGENO`. A
  new page starts with a form feed.
* Record files: `READ INTO [KEY|KEYTO]`, `WRITE FROM [KEYFROM]`, `REWRITE FROM
  [KEY]` and `DELETE [KEY]`. The record is a scalar, an array, a structure or a whole
  array of structures (written element by element).
* Locate mode: `READ FILE(f) SET(p)` allocates the `BASED` variable that is declared
  `BASED(p)` and reads the record into it. `LOCATE x FILE(f) [SET(p)] [KEYFROM(k)]`
  allocates `x`, and the allocation becomes the file's next record. That record is
  written at the next `WRITE`, `LOCATE` or `CLOSE` of the file.
* Record organizations:
  * `CONSECUTIVE` (the default). Character records are text lines.
    `ENV(F RECSIZE(n))` gives fixed-length binary records: `FIXED BIN` is
    big-endian, `FIXED DEC` is packed decimal, `FLOAT` is IEEE, and `CHAR` is
    Latin-1 ([mainframe data](mainframe.md) is EBCDIC and hexadecimal floating
    point, with records that start with a length).
  * `REGIONAL(1)`: fixed-length records addressed by region number, from 0.
  * `REGIONAL(2)` and `REGIONAL(3)`: records with recorded keys. The last 8 characters
    of a source key are the region number, and the rest is the recorded key.
    * A keyed `READ` searches from that region onward for `REGIONAL(2)`, and only in
      that region for `REGIONAL(3)`.
    * Sequential reads go in region order. `KEYTO` gives the recorded key followed by
      the 8-digit region.
  * `INDEXED` (or `VSAM`): records in key order, by `CHAR` key.
* File conditions: `ENDFILE`, `ENDPAGE`, `KEY`, `RECORD`, `UNDEFINEDFILE`,
  `TRANSMIT` and `NAME`, with the built-ins `ONFILE`, `ONKEY`, `DATAFIELD` and
  `COUNT`.

## Conditions

`ENDFILE(f)`, `ZERODIVIDE`, `SUBSCRIPTRANGE` (always checked),
`STRINGRANGE`, `STRINGSIZE`, `CONVERSION`, `SIZE` (for pictures), `ERROR`, `AREA`,
`CHECK(x)`, the file conditions above, and `CONDITION(name)`.
* An ON-unit can be a single statement or a `BEGIN` block, and can `GO TO` out.
* An ON-unit lasts until the block (procedure, `BEGIN` block or ON-unit) that
  established it ends, however it ends (its `END`, `RETURN`, a `GO TO` or `LEAVE` out, a
  condition): then the ON-units it was entered with are back. `REVERT` brings back the
  ON-unit that was in effect when the block was entered.
* When an ON-unit returns, the program goes on as IBM's rules say for the condition:
  after `ZERODIVIDE`, `OVERFLOW`, `SUBSCRIPTRANGE`, `INVALIDOP` and `STORAGE`, `ERROR`
  is raised. After `SIZE`, `FIXEDOVERFLOW`, `UNDERFLOW`, `STRINGSIZE` and the I/O
  conditions, the program goes on. After `STRINGRANGE`, `SUBSTR` gives the part of the
  string that exists. After a `SIGNAL` of any condition but `ERROR`, the program goes on
  after the `SIGNAL`.
* An unhandled condition prints the source line and procedure, and the program exits
  with code 3.
* In an ON-unit, `ONCODE()` gives the condition's code, and `ONLOC()` the procedure.
  `ONSOURCE()` and `ONCHAR()` give the field and the character in error for
  `CONVERSION`.
* Assigning to the `ONSOURCE()` or `ONCHAR()` pseudovariable makes the conversion try
  again with the corrected text. An ON-unit that returns without correcting anything
  raises `ERROR`.
* `CALL PLIRETC(n)` sets the program's exit code, and `PLIRETV()` returns it.
* **ASSERT:** `ASSERT TRUE(x)`, `ASSERT FALSE(x)`, `ASSERT COMPARE(actual, expected [,
  'LT'])` (also `'EQ'`, `'NE'`, `'LE'`, `'GT'` and `'GE'`) and `ASSERT UNREACHABLE`, each
  with an optional `TEXT(message)`, raise `ASSERTION` when they fail. In its ON-unit,
  `ONTEXT()` is the message, `ONACTUAL()`, `ONEXPECTED()` and `ONOPERATOR()` give the
  comparison, and `ONPACKAGE()` the package (or the outermost procedure). When the
  ON-unit returns, the program goes on after the `ASSERT`; with no ON-unit, `ERROR` is
  raised and the program ends with a message such as `ASSERT COMPARE failed: actual 3,
  expected 4`.
* `GETENV(name)` returns an environment variable, or the null string.
  `PUTENV('NAME=value')` sets one for the rest of the program and returns `'1'B`. The
  variables it sets are seen by `$DD_NAME` file names, by `EXEC SQL`'s `PLISQL_URL`
  and by `GETENV`, but not by other programs, since Java cannot change its own
  environment.

| Condition | ONCODE |
|---|---|
| ERROR (`SIGNAL ERROR`, other errors) | 9, 1000 |
| FINISH | 4 |
| NAME | 10 |
| RECORD | 20 |
| TRANSMIT | 40 |
| KEY (signalled, not found, duplicate) | 50, 51, 52 |
| ENDFILE | 70 |
| UNDEFINEDFILE | 80 |
| ENDPAGE | 90 |
| STRINGSIZE | 150 |
| OVERFLOW, FIXEDOVERFLOW, ZERODIVIDE, UNDERFLOW, SIZE | 300, 310, 320, 330, 340 |
| STRINGRANGE | 350 |
| AREA | 360 |
| STORAGE | 454 |
| CONDITION | 500 |
| CHECK | 510 |
| SUBSCRIPTRANGE | 520 |
| CONVERSION (signalled, bad character) | 600, 612 |
| ASSERTION (`SIGNAL`; `TRUE`/`FALSE`, `UNREACHABLE`, `COMPARE` without and with `TEXT`) | 430; 431, 432; 433, 434; 435, 436 |

## Built-ins

`ABS MOD REM MAX MIN SIGN SQRT SIN COS TAN ASIN ACOS ATAN SINH COSH
TANH ATANH EXP LOG LOG2 LOG10 FLOOR CEIL TRUNC ROUND FIXED FLOAT BINARY DECIMAL CHAR BIT
DIVIDE LENGTH MAXLENGTH SUBSTR INDEX INDEXR VERIFY TRIM LTRIM RTRIM UPPERCASE LOWERCASE
TRANSLATE REVERSE REPEAT COPY LEFT RIGHT CENTER (CENTERLEFT) CENTERRIGHT SUM PROD HBOUND LBOUND DIM DATE TIME DATETIME RANDOM REAL
IMAG CPLX COMPLEX CONJG`, and the storage and tasking built-ins above. The `SUBSTR`
pseudovariable works on `CHAR` and `BIT` strings. Also:
* **Representation:** `UNSPEC` (also a pseudovariable), `HEX(x [,sep])`, `STORAGE`/`SIZE`,
  `CURRENTSTORAGE` (`CURRENTSIZE`), `BINARYVALUE`, `POINTERVALUE`, `UTF8(s)` (one
  character per byte).
  * `LOCATION(m)` gives the byte offset of member `m` in its structure, and
    `BITLOCATION(m)` is always 0, since a bit string starts a byte here. A member of
    an array of structures has no `LOCATION`: here each member of such an array is
    stored as an array of its own.
* **Storage by bytes**, through pointers, in the byte layout of record I/O:
  `HEXIMAGE(p, n [, sep])`, `COMPARE(p, q, n)`, and the subroutines
  `CALL PLIMOVE(to, from, n)` (also `PLIOVER`) and `CALL PLIFILL(to, c, n)`.
  `UNALLOCATED(p)` is `'1'B` unless `p` is storage from `ALLOCATE` or `NEW` that has
  not been freed. Storage holding strings whose length is not fixed, or items such as
  files and entries, has no byte layout, so these raise `ERROR` for it.
* **Pointers in bytes:** a `POINTER`, `OFFSET` or `HANDLE` is stored as an address of
  8 bytes, or 4 with `--map=ibm`, as on 31-bit z/OS (`STORAGE(P)` says which).
  * So structures with pointers can be written and read as records, laid over other
    storage and copied with `PLIMOVE`. `UNSPEC(P)` and `BINARYVALUE(P)` give the address,
    and `POINTERVALUE(n)` turns it back into the pointer.
  * The addresses are numbers that `plic` gives the storage, not machine addresses.
    They are valid only while the program runs. As on IBM, a pointer in a record from
    another run cannot be used, and `ERROR` is raised if it is.
  * `examples/pointers.pli` walks a buffer with `P + n`, keeps a linked list inside a
    `CHAR` buffer, and has a printf-like `LIST` procedure. `examples/builtins.pli` tours
    the date, bit, search and editing built-ins.
* **Strings:** `STRING`, `SEARCH`, `SEARCHR`, `TALLY`, `HIGH`, `LOW`, `COLLATE`,
  `RANK`, `BYTE` (also `CHARVAL`), `BOOL`, `WIDECHAR`, `GRAPHIC`, `SCRUBOUT(s, chars
  [, n])` (removes `chars` from position `n` on), `REPLACEBY2(s, pairs, chars)`,
  `SUBTO(s, from [, to])`.
  * `TRIM(s, y, z)` removes the characters in `y` from the left of `s` and those in
    `z` (a blank if omitted) from the right.
  * `LEFT`, `RIGHT`, `CENTER` (`CENTERLEFT`) and `CENTERRIGHT` take a padding
    character as a third argument. When the padding is odd, `CENTER` puts the extra
    character on the right and `CENTERRIGHT` on the left.
  * `INDEXR(s, find [, n])` searches from the right, starting at position `n`.
  * `MAXLENGTH(s)` is the declared length, of a `VARYING` string too.
* **Arrays and arithmetic:** `ALL`, `ANY` (of `BIT` arrays), `POLY`, `ADD`,
  `MULTIPLY`, `PRECISION`.
* **Pointers:** `POINTERADD`, `POINTERSUBTRACT`, `POINTERDIFF`, and `ADDRDATA(x)`,
  which points past the length prefix of a `VARYING` string (otherwise it is `ADDR`).
* **JSON:** IBM's `JSONPUT...`, `JSONGET...` and `JSONVALID`, described
  [below](libraries.md#json).
* **Sorting:** `PLISRTA`, `PLISRTB`, `PLISRTC` and `PLISRTD`, described
  [below](libraries.md#sorting-plisrta-to-plisrtd).
* **Conditions and return codes:** `ONCODE`, `ONCHAR`, `ONSOURCE`, `ONLOC`,
  `ONWCHAR`, `ONWSOURCE`, `ONGSOURCE`, `PLIRETC`, `PLIRETV`, and in an ON-unit
  `ONLINE()` (the line that raised the condition), `ONPROCEDURE()` (`ONPROC()`),
  `ONCONDID()` (IBM's number for the condition: 23 for `ZERODIVIDE`),
  `ONCONDCOND()` (the name of a `CONDITION`) and `ONAREA()` (the full `AREA`).
  `ONSUBCODE2` is 0. `ONTEXT`, `ONACTUAL`, `ONEXPECTED`, `ONOPERATOR` and `ONPACKAGE`
  tell about a failed `ASSERT`. `ONCOUNT` is always 0, since
  conditions are handled one at a time. `ONSUBCODE` is 0, except after the JSON
  built-ins find invalid text, where it is the index of the bad byte.
  `CALL PLIDUMP(options, title)` writes the title and the active procedures, with
  their lines, to standard error; the options are not used.
* **Files:** `SAMEKEY(f)` is always `'0'B`, since keys are unique in keyed files here.
* **Types:** `ORDINALNAME`, `ORDINALSUCC`, `ORDINALPRED`, `NEW`, `FIRST`, `LAST`,
  `PLIFREE`.
* **Dates:** `DAYS([date [, pattern]])` gives the Lilian day number (1 is 15 October
  1582) and `SECS(...)` the seconds since 14 October 1582. `DAYSTODATE(d [, pattern])`,
  `SECSTODATE(s [, pattern])`, `WEEKDAY([d])` (1 is Sunday) and
  `DATETIME([pattern])` also exist, and so do `DAYSTOSECS`, `SECSTODAYS`,
  `VALIDDATE(d [, pattern [, w]])`, `REPATTERN(d, to [, from [, w]])`, `Y4DATE`,
  `Y4YEAR` and `Y4JULIAN`.
  * Patterns use `YYYY YY MM MMM Mmm DD DDD HH MI SS 999 999999`. Other characters are
    taken as they are.
  * A two-digit year is in the century window: the 100 years from 1950, or from `w`
    when it is given (a negative `w` counts back from this year). `DAYS` and `SECS`
    take a window as a third argument too.
  * A date that does not fit its pattern raises `CONVERSION`.
* **Integers as bits:** `IAND IOR IEOR` (two or more arguments), `INOT`, `ISLL`,
  `ISRL`, `ISRA`, `RAISE2(x, n)` (x times 2**n) and `LOWER2(x, n)` (an arithmetic
  shift right).
* **Others:** `INDEX(s, find, start)` and `VERIFY(s, chars, start)`, `ASCII(n)` (as
  `BYTE`), `HUGE TINY EPSILON`, `PROCEDURENAME()` (`PROCNAME()`).
* **Mathematics:** `GAMMA`, `LOGGAMMA`, `ERF`, `ERFC`, `SQRTF` (as `SQRT`), and trigonometry in degrees:
  `SIND`, `COSD`, `TAND`, `ATAND(x [, y])`.
* **More strings:** `VERIFYR(s, chars [, n])`, `REPLACE(s, old, new [, n [, times]])`
  (`times` 0 replaces every one), `COLLAPSE(s, c [, n])` and `SQUEEZE(s, c [, n])` (runs
  of `c` made one; `COLLAPSE` also trims `c`), `UNHEX(h [, sep])`, `UPPERASCII`,
  `LOWERASCII`, `UPPERLATIN1`, `LOWERLATIN1`, `UUID()` (version 5) and `UUID4()`.
* **Buffers:** `BASE64ENCODE(p, m, q, n)`, `BASE64DECODE` and `HEXDECODE` return the
  bytes written to `p`, the bytes needed if `p` is `SYSNULL()`, or -1 if `m` is too
  small. `CALL PLIASCII(to, from, n)` and `CALL PLIEBCDIC(to, from, n)` translate
  between ASCII and EBCDIC (that of `DEFAULT(EBCDIC)`, else code page 037).
* **Floating point:** `ISNAN ISINF ISFINITE ISNORMAL ISZERO`, `EXPONENT`, `PLACES`,
  `RADIX`, `MAXEXP`, `MINEXP` (radix 16 with `DEFAULT(HEXADEC)`), `PRED`, `SUCC`.
* **Numbers:** `MAXVAL(x)` and `MINVAL(x)` (the range of x's type), `POPCNT`, `ICLZ`,
  `ROUNDTOEVEN(x, n)`, `ROUNDAWAYFROMZERO` (as `ROUND`), `FIXEDBIN`, `FIXEDDEC`,
  `FLOATBIN`, `FLOATDEC`, `SUBTRACT(x, y, p [, q])`, `DIMENSION` (as `DIM`).
* **Tests:** `BETWEEN(x, a, b)`, `BETWEENEXCLUSIVE`, `BETWEENLEFTEXCLUSIVE`,
  `BETWEENRIGHTEXCLUSIVE`, `INLIST(x, y1, y2, ...)`, `IFTHENELSE(test, a, b)` (only
  the chosen value is evaluated).
* **More dates:** `TIMESTAMP()` (`'YYYY-MM-DD-HH.MI.SS.999999'`), `UTCDATETIME`,
  `UTCSECS`, `UTCMICROSECS`, `MICROSECS([d [, pattern [, w]]])`, `MICROSECSTODATE`,
  `MICROSECSTODAYS`, `DAYSTOMICROSECS`, `MAXDATE(pattern)`, `MINDATE(pattern)`,
  `JULIANTOSMF`, `SMFTOJULIAN` (SMF's packed `0cyydddF`), `STCKTODATE(x [, pattern])`
  (a z/OS store-clock value).
* **Program information:** `SOURCEFILE()`, `SOURCELINE()`, `ISMAIN()`, `MAINNAME()`,
  `PACKAGENAME()`, `CODEPAGE()` (819, or the page of `DEFAULT(EBCDIC)`).
* **Arrays and structures:** `INARRAY(x, a)`, `BINSEARCH(a, x [, n [, m]])` (a sorted
  array; the result counts from 1), `CALL QUICKSORT(a)` (in place), and
  `ALLCOMPARE(s, t [, 'op'])`, which compares two structures member by member. The
  arrays are one-dimensional, of `FIXED`, `FLOAT`, `CHARACTER` or `BIT` elements.
* **Casts:** `SIGNED(x [, p [, q]])`, `UNSIGNED(x [, p])`, `ISIGNED(x)` and
  `IUNSIGNED(x)` (the same bits, as a signed or unsigned integer), `PRECVAL(x)` and
  `SCALEVAL(x)`. `VALID(x)` tells whether a `PICTURE` or `FIXED DECIMAL` variable holds
  valid data: one read through a `BASED` overlay (a record) can hold any bytes.
* **More buffers:** `MEMINDEX`, `MEMSEARCH`, `MEMSEARCHR`, `MEMVERIFY`, `MEMVERIFYR`,
  `MEMCOLLAPSE`, `MEMSQUEEZE`, `MEMREPLACE`, and `CHECKSUM(q, n)`, the checksum of
  z/Architecture's `CKSM` instruction.
* **Pictures:** `EDIT(x, pic)` (x as a variable with that picture would hold it),
  `PICSPEC(s, pic)` (the characters of `s` taken as a value of the picture) and
  `MPSTR(s, rules [, n])`. `SCALE(x, n)` is x times `RADIX(x)**n`.
* **Valid values:** `VALIDVALUE(x [, y])` tests a value against the `VALUELIST(...)`
  or `VALUERANGE(lo, hi)` attribute of `x`'s declaration.
* **Areas:** `AVAILABLEAREA(a)`, `ALLOCNEXT(n, a)` (`SYSNULL()` if there is no room),
  `ALLOCATE(n [, a])`, `ALLOCSIZE(p)`, and `OFFSETADD`, `OFFSETSUBTRACT`, `OFFSETDIFF`
  and `OFFSETVALUE` (offsets are pointers here).
* **Entries:** `ENTRYADDR(e)` (also a pseudovariable), `NULLENTRY()`, and
  `CALL QUICKSORTX(a, f)` and `BINSEARCHX(a, p, f [, n [, m]])`, which compare
  elements with `f(p, q)`, a function of two pointers that returns -1, 0 or 1. The
  arrays may be arrays of structures.
* **Shell:** `SYSTEM(command)` runs a command and gives its exit code.
* **Variable arguments:** a procedure whose last parameter has the `LIST` attribute
  takes more arguments after it, and `VARGLIST()` points to them. IBM's two printf
  samples run as they are:
  * By default (`BYADDR`), `VARGLIST()` points to the arguments' addresses:
    `P->P2->I` is the first, and `P += SIZE(P)` steps to the next. An argument that is
    a variable is passed by reference, so the procedure can change it.
  * With `OPTIONS(BYVALUE)`, it points to the values, and `VARGSIZE(x)` steps from
    one to the next.
* **DIMACROSS:** `DCL 1 XA(100) LIKE A DIMACROSS` (or `DIMACROSS(100)`) makes the
  members arrays; `A = XA, BY DIMACROSS(J)` copies row `J`, and `HBOUNDACROSS(XA)` and
  `LBOUNDACROSS(XA)` give the bounds.
* **LOCATES:** an `OFFSET(area) LOCATES(attributes)` locates a value of those
  attributes in the area: `CALL LOCNEWSPACE(x [, a])`, `CALL LOCNEWVALUE(v, x [, a])`,
  `LOCVAL(x)` (also a pseudovariable) and `LOCSTG(x)`.
* **Byte files:** a `RECORD` file with `ENVIRONMENT(TYPE(U))` holds bytes, not records:
  `FILEREAD(f, p, n)` and `FILEWRITE(f, p, n)` move bytes between it and storage,
  `FILESEEK(f, n, origin)` and `FILETELL(f)` set and give the position. `FILEOPEN(f)`,
  `FILEID(f)`, `FILENEW([f])`, and `FILEDDINT`, `FILEDDTEST` and `FILEDDWORD` (such as
  `FILEDDWORD(f, 'FILENAME')`) tell about any file.
* **More:** `REGEX(i, j, pattern, s [, n])` (POSIX extended regular expressions),
  `FOLDEDFULLMATCH`, `FOLDEDSIMPLEMATCH`, `CS` and `CDS` (compare and swap),
  `THREADID(t)`, `INDICATORS(s)`, `CHECKSTG`, `ALLOC31`.
* **Unicode:** UTF-8 in `CHARACTER` and UTF-16 in `WIDECHAR` strings: `ULENGTH`,
  `ULENGTH8`, `ULENGTH16`, `UPOS`, `USUBSTR`, `UVALID`, `UWIDTH`, `USUPPLEMENTARY`,
  `UTF8STG`, `UTF8TOCHAR` and `UTF8TOWCHAR`.
* **UCHAR:** `DCL U UCHAR(10)` holds Unicode text, 4 bytes of storage a character;
  `LENGTH`, `SUBSTR`, `INDEX` and `VERIFY` count its characters. In storage it is UTF-8,
  as on z/OS: `UCHAR(n)` is the UTF-8 of its n characters in 4n bytes, the rest blanks;
  `VARYING` has a 2-byte count of characters first, and `VARYINGZ` ends with `'00'x`
  (4n + 1 bytes). So it can be in records, `BASED` overlays and `PLIMOVE`. Its constants are
  `'Ä€'U` and `'C3_84E2_82AC'UX` (UTF-8 in hexadecimal). `BYTELENGTH(u)` is the number of
  bytes of its UTF-8; `UHIGH(n)`, `ULOW(n)`, `WHIGH(n)` and `WLOW(n)` give the highest or
  lowest characters; `ONUSOURCE` and `ONUCHAR` (also pseudovariables) are `ONSOURCE` and
  `ONCHAR` as `UCHAR`.
* **UTF buffers:** `MEMCU12(p, m, q, n)` converts the `n` bytes at `q` from UTF-8 to UTF-16
  into the `m` bytes at `p` (and `MEMCU14`, `MEMCU21`, `MEMCU24`, `MEMCU41`, `MEMCU42`:
  1 is UTF-8, 2 UTF-16, 4 UTF-32), and `MEMCONVERT(p, m, cp, q, n, cq)` between code pages
  (`819`, `1047`, `1208` ...). `BASE64ENCODE8`, `BASE64DECODE8`, `HEXDECODE8` and their
  `16` forms work on UTF-8 or UTF-16 text whatever the program's code page, as do
  `HEX8(x)`, `HEXIMAGE8(p, n)`, `WSCOLLAPSE`, `WSREPLACE`, `WSCOLLAPSE16`, `WSREPLACE16`
  and `XMLSCRUB16`. `CHARGRAPHIC(g [, n])` makes `GRAPHIC` text `CHARACTER`.
* Hexadecimal constants may have underscores between the digits: `'C1_C2'X`.
  `'FF'XN` is a signed integer (-1) and `'FF'XU` an unsigned one (255), 4 bits a
  digit. `1011B` is a `FIXED BINARY` integer (11), and `10.1B` a scaled one
  (`FIXED BIN(3,1)`, 2.5).
* `SUM` and `PROD` also take `BIT` arrays (each element as a number, so `SUM` of a
  `BIT(1)` array counts its `'1'B`s), `COMPLEX` arrays, and array expressions such as
  `SUM(M(I,*) * N(*,J))`.
* **Formats:** `B3` (octal) and `B4` (hexadecimal) write a bit string 3 or 4 bits per
  digit, with zeros added on the left (`B2` is base 4). They are output only.
* The preprocessor built-in `SYSVERSION` gives the compiler's name and version.

`UNSPEC` uses the IBM representation: `FIXED BIN` is two's complement in 8, 16, 32 or
64 bits, `FIXED DEC` is packed decimal, and `FLOAT` is IEEE (hexadecimal with
`DEFAULT(HEXADEC)`). `CHAR` is one byte per character (EBCDIC with `DEFAULT(EBCDIC)`) and `WIDECHAR` is UTF-16, with a 2-byte length prefix for `VARYING`. `UCHAR(n)` is its 4n bytes of storage (UTF-8, then blanks); a `UCHAR VARYING` is its count of characters and its UTF-8.

## Structure parameters

`P: PROC(S); DCL 1 S, 2 X FIXED BIN, 2 Y CHAR(4);` takes a
structure, an element of an array of structures, or a `BASED` structure. The argument's
members must match the parameter's in type and position. Their names can differ. A
descriptor is written with level numbers: `DCL P ENTRY(1, 2 FIXED BIN, 2 CHAR(4));`.

**Network files** (an extension: PL/I itself has no networking). A file whose `TITLE`
is a URL is a network connection, used with ordinary `GET`/`PUT` or `READ`/`WRITE`:
* `TITLE('tcp://host:port')` connects to a server. `TITLE('tcp://:port')` waits for one
  client to connect to that port.
* Two files opened with the same `tcp://` title share one connection, so a program
  reads with one (`INPUT`) and writes with the other (`OUTPUT`). Closing the `OUTPUT`
  file tells the other side that no more is coming. The connection closes when both
  files are closed.
* `PUT` sends what it wrote when the statement ends, and a record file sends each
  `WRITE` at once. A line ends at `SKIP`, so end each line with it:
  `PUT FILE(OUT) EDIT(LINE) (A, SKIP);`. Lines of network files are never split.
* `TITLE('http://...')` or `TITLE('https://...')` (`INPUT` only) reads the body of a GET
  request. Redirects are followed, and a status of 400 or more raises `UNDEFINEDFILE`.
* A refused `tcp://` connection is retried for up to 3 seconds, which covers a server
  that is still starting. A host that does not answer, an unknown host or a port in use
  raises `UNDEFINEDFILE`. At end of data, `GET` and `READ` raise `ENDFILE`.
* Network files are `SEQUENTIAL`, without `KEYED`, `DIRECT` or `UPDATE`. Text is UTF-8.

```pli
DCL (IN, OUT) FILE STREAM, LINE CHAR(200) VARYING;
OPEN FILE(OUT) TITLE('tcp://localhost:7000') OUTPUT,
     FILE(IN)  TITLE('tcp://localhost:7000') INPUT;
PUT FILE(OUT) EDIT('HELLO') (A, SKIP);
GET FILE(IN) EDIT(LINE) (L);
```

`examples/network.pli` is a fuller example: a key-value server and its client, and a
page read through `http://`, all in one program.

## FETCH and RELEASE

`DCL PLUGIN ENTRY(...); FETCH PLUGIN;` loads `PLUGIN.jar`, an
object library made with `plic -c plugin.pli -o PLUGIN.jar`, while the program runs.
* `FETCH` looks in the path from `TITLE(...)`, then in the `PLI_FETCH` path, the
  program's directory and the current directory.
* A call of a fetched entry fetches it first if needed.
* `RELEASE PLUGIN;` unloads it, so the next call fetches it again.
* A fetched procedure is not linked into the program.

## Arrays, labels, conditions and overlays

* **Array expressions and cross sections.** `C = A + B * 2`, `BITS = B > 5`,
  `M(*, 1) = 0`, `R = M(2, *)`, `S = S || '!'`, `PT.X = PT.Y * 10` (arrays of
  structures) are done element by element. Array expressions can also be arguments
  of `SUM`, `PROD`, `ALL`, `ANY`, `POLY`, `HBOUND`/`LBOUND`/`DIM`, items of
  `PUT`/`GET` lists, and arguments to procedures. A cross section passed to a
  procedure with matching attributes is copied back after the call.
* **LABEL variables.** `DCL L LABEL;  L = DONE;  GO TO L;`, arrays of labels,
  subscripted label constants (`CASE(2):`), and comparison of labels with `=` and `^=`.
* **Arrays of `AREA`, `ENTRY` and `FILE`**, for example `CALL OPS(I)(X, Y)`.
* **`BIT VARYING`** and **scaled `FIXED BINARY`** (`FIXED BIN(15,3)`). A scaled
  binary value prints its exact value, for example 0.33203125.
* **Scale factors in formats**: `F(w,d,p)` and `E(w,d,s)`.
* **`GET ... COPY`**, **`READ ... IGNORE(n)`**, and **`READ`/`WRITE ... EVENT(e)`**. Event
  I/O completes immediately. Conditions it raises, such as `ENDFILE`, are raised at
  `WAIT(e)`.
* **Condition prefixes disable and enable conditions**:
  * Conditions that can be disabled: `(NOZERODIVIDE):`, `(NOCONVERSION):`,
    `(NOFIXEDOVERFLOW):`, `(NOOVERFLOW):`, `(NOSUBSCRIPTRANGE):`, `(NOSTRINGRANGE):`.
  * Conditions that can be enabled: `(SIZE):` and `(STRINGSIZE):`. These are off by
    default.
  * `SUBSCRIPTRANGE` and `STRINGRANGE` are enabled by default (unlike IBM PL/I).
  * `UNDERFLOW` is raised only when an ON-unit for it has been established.
  * A prefix on a statement covers the source line that statement starts on. A prefix on
    a `PROC` or `BEGIN` covers the whole block.
* **Byte-level overlays.** A `BASED` variable can have different attributes or shape
  from the storage its pointer refers to:
  * a `CHAR(4)` over a `FIXED BIN(31)`;
  * a structure over a `CHAR(80)` buffer or over another structure;
  * a `FIXED BIN(15)` at `ADDR(N) + 2`;
  * an array or a longer string located by a pointer to an array element, for example
    `ADDR(A(4))`.

  Storage is laid out in bytes as record I/O lays it out: binary is big-endian, decimal
  is packed, and characters take one byte each. Stores through the overlay are written
  back into that storage. Data whose size is not fixed (`VARYING` strings with no
  declared maximum, wide characters, or extents set at run time) cannot be overlaid.
  * A `CHAR(n)` overlay can be longer than the storage it covers, as in the common
    `SUBSTR(P->CHARS, 1, LEN)` with `CHARS CHAR(32767) BASED`. Past the end of the
    storage it reads blanks, and a store there raises `ERROR`.
* `DEFINE` has only three forms in Enterprise PL/I: `DEFINE STRUCTURE`, `DEFINE ALIAS`
  and `DEFINE ORDINAL`. All three are supported.

## Deliberate differences from IBM PL/I

* `DEFINED` follows PL/I's rules for simple, iSUB and string-overlay defining, and a
  `CHAR` string can also be defined on a structure. Other overlays that depend on the
  byte layout, such as a `FIXED BIN` defined on a `CHAR` string, are rejected. Write
  them with `BASED`, which overlays storage byte for byte:
  `DCL F FIXED BIN(31) BASED(ADDR(C))`. A `DEFINED` item cannot be `BASED`, a
  parameter, or used with `->`, and a structure that is `DEFINED` cannot be
  transmitted by record I/O.
* `REFER` bounds and lengths are fixed at `ALLOCATE`. Changing the `REFER` member later
  does not resize the allocation.
* `COMPLEX` values are held as two doubles (about 16 digits). For `COMPLEX FIXED`, each
  part is truncated to the declared scale when it is assigned. Complex values cannot
  be transmitted by record I/O. `REAL` and `IMAG` are pseudovariables, but `COMPLEX`
  is not.
* `TITLE('/file,TYPE(FIXED),RECSIZE(n)')` with options after the name is read as in IBM
  PL/I for Windows: the file is the name after the `/`, relative to the current
  directory (`//dir/file` for an absolute path). `TYPE`, `RECSIZE`/`LRECL`, `CHARSET`
  and `APPEND(Y|N)` take effect, and `APPEND(Y)` is the default there, as in IBM PL/I.
  `TYPE(TEXT)` records end with a line feed, not CR LF. Other options are ignored.
  A title with no options is a path as it stands (`TITLE('/tmp/x.dat')`).
* `UNSIGNED` sets only the storage size and the reading of bits. Its range (0 to
  2**n-1) is not checked. `UNSIGNED FIXED BIN(64)` holds values up to 2**64-1:
  arithmetic with one is modulo 2**64, and comparisons, conversions and output use its
  unsigned value.
* An unsigned numeric picture (with no `S + - CR DB`) drops the sign of a negative value.
* A `CHAR(*) VARYING` parameter does not know its argument's maximum length. An
  assigned value that is longer than that maximum is kept whole instead of being cut.
* `1.5D3` and `1.5Q3` (double and extended precision) are read as `1.5E3`, because every
  `FLOAT` is held as a double.

* Numbers converted to character strings (by `PUT LIST` or `||`) are trimmed, with no
  leading blanks for the declared precision.
* `FIXED BIN / FIXED BIN` gives an exact decimal quotient: `10/4` is `2.5`. Assigning
  it to a `FIXED BIN` variable truncates, as PL/I does, but PL/I's scaled-binary
  precision rules are not modelled.
* `LEAVE` / `ITERATE` without a label act on the innermost *loop*, not on an enclosing
  plain `DO;` group.
* A `FIXED` value that does not fit its declared precision raises `SIZE` only where
  `SIZE` is enabled (`(SIZE):`). Otherwise it is kept whole: binary values are
  64-bit, and decimal values have no fixed limit. `FIXEDOVERFLOW` is not raised.
* A program does not start its output with the blank line that an initial `PUT SKIP`
  would otherwise produce.
* A new `EVENT` starts out incomplete (`'0'B`).
* `AREA` sizes are counted in approximate bytes per item: `FIXED BIN(31)` is 4 and
  `CHAR(n) VARYING` is n+2, for example. Allocations are not moved, so an area never
  needs compacting. Only `EMPTY()` can be assigned to an area.
* `PRIORITY` is a hint, relative to the attaching task, and is mapped onto Java thread
  priorities.
* `ENDPAGE` is raised only for a `PRINT` file that has an `ENDPAGE` ON-unit or an
  explicit `PAGESIZE`. Otherwise output is not split into pages. When `SKIP` or
  `LINE` raises `ENDPAGE` and the ON-unit starts a new page, the rest of that `SKIP`
  or `LINE` is ignored.
* `INDEXED` files are held in memory while open and written back at `CLOSE`, in a
  file format of this implementation. Keys are compared as Java strings.
* Text records that are shorter than a fixed `CHAR` variable are padded with blanks,
  with no `RECORD` condition. Longer ones raise `RECORD` and are truncated.
* An array element passed to a task is passed as a copy. Copy-out happens when a call
  returns, and a task's call returns at once.
