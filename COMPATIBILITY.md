# Compatibility with IBM PL/I

This page is for PL/I programmers who want to know whether their code will run under
`plic`. It compares `plic` with **IBM Enterprise PL/I for z/OS**, the dialect most
existing PL/I code is written in.

> **Status: draft.** The behaviour of `plic` described here was checked with small test
> programs on 2026-12-26 (commit 4f34552, and the additions after it). The IBM side is described from IBM's
> documentation and has not been checked against IBM's compiler. Corrections are
> welcome: see [Reporting a difference](#reporting-a-difference).

## In short

`plic` compiles most of the PL/I language as it is used in self-contained programs:
the data types, structures, arrays, storage classes, conditions, stream and record
I/O, and the preprocessor. Its test suite has 185 programs, and it runs 256 Rosetta
Code solutions.

It is **not** a replacement for the mainframe environment. Code that uses `EXEC CICS`,
IMS or Language Environment services will need changes. EBCDIC data, hexadecimal
floating point and IBM's structure mapping are available with `--mainframe`, so records
written by z/OS programs can be read as they are ([details](docs/mainframe.md)).
`EXEC SQL` works with any JDBC database, within the limits listed below.

| Area | Status |
|---|---|
| Statements, blocks, procedures, ON-units | Supported |
| Data types and declarations | Supported, with differences in precision and storage layout |
| Stream I/O (`GET`/`PUT` `LIST`, `EDIT`, `DATA`) | Supported, with differences in number formatting |
| Record I/O (`CONSECUTIVE`, `REGIONAL`, `INDEXED`) | Supported, in local files |
| Preprocessor | Supported, with the common built-ins |
| Built-in functions | The common ones; many newer Enterprise PL/I ones are missing |
| Tasking (`TASK`, `EVENT`, `WAIT`, `ATTACH`) | Supported, on Java threads |
| `EXEC SQL` | Supported, translated to JDBC calls: static and dynamic SQL, cursors, `WHENEVER`, the SQLCA ([details](docs/databases.md#embedded-sql-exec-sql)) |
| `EXEC CICS`, `EXEC DLI` | Not supported |
| EBCDIC, hexadecimal floating point, IBM structure mapping | Options (`--mainframe` or `*PROCESS MAINFRAME`); the default is ASCII, IEEE and no padding ([details](docs/mainframe.md)) |
| Compiler options (`*PROCESS`) | Accepted; only `CHARSET(48)`, `JSON(...)`, `XML(...)`, `DEFAULT(EBCDIC\|ASCII, HEXADEC\|IEEE)` and `CODEPAGE` have an effect |

## Supported

[The language page](docs/language.md) lists everything in detail. In summary:

* **Program structure:** `PROCEDURE`, `BEGIN`, nested and external procedures,
  `RECURSIVE`, secondary `ENTRY` points, `PACKAGE`, `FETCH` and `RELEASE`,
  `OPTIONAL` parameters with `OMITTED` and `PRESENT`, and `OPTIONS(MAIN)` with a
  parameter string.
* **Data:** `FIXED BINARY` and `FIXED DECIMAL` (including scaled), `FLOAT`,
  `CHARACTER`, `BIT`, `VARYING` and `VARYINGZ`, `WIDECHAR`, `UCHAR`, `GRAPHIC`, `PICTURE`,
  `COMPLEX`, `POINTER`, `OFFSET`, `AREA`, `LABEL`, `ENTRY`, `FILE`, `EVENT`, `TASK`,
  `UNSIGNED`.
* **Declarations:** structures with qualification, arrays of structures, `LIKE`,
  `BY NAME`, `DEFINED` (simple, iSUB and string overlay), `REFER`, `UNION`,
  `INITIAL` with repetition factors, `DEFAULT RANGE`, `GENERIC`, and the types
  `DEFINE ALIAS`, `DEFINE ORDINAL` and `DEFINE STRUCTURE` with `HANDLE`.
* **Storage:** `AUTOMATIC`, `STATIC`, `CONTROLLED`, `BASED` with `ALLOCATE` and `FREE`,
  `AREA`s, locate mode, and pointer arithmetic within a variable.
* **Statements:** every form of `DO`, `SELECT`, `LEAVE` and `ITERATE`, `GO TO`
  (including out of blocks and ON-units), `FORMAT`, `DISPLAY` with `REPLY`, `STOP`,
  `EXIT`, compound assignment (`+=`).
* **Conditions:** the standard conditions with `ON`, `REVERT` and `SIGNAL`,
  programmer-named `CONDITION`s, `CHECK`, condition prefixes, `ONCODE`, `ONSOURCE`
  and `ONCHAR` (also as pseudovariables), `PLIRETC`. The `ASSERT` statement (`TRUE`,
  `FALSE`, `COMPARE`, `UNREACHABLE`, with `TEXT`) and the `ASSERTION` condition.
* **Files:** stream and record files, `PRINT` files with pages, `KEYED` and `DIRECT`
  access, `TITLE`, and `$DD_name` environment variables in place of DD statements.
* **Preprocessor:** `%INCLUDE` and `%XINCLUDE`, `%DECLARE`, `%IF`, `%DO`, `%GO TO`,
  `%SELECT`, `%ITERATE` and `%LEAVE`, preprocessor procedures, `%REPLACE`,
  `%ACTIVATE` and `%DEACTIVATE`, `%NOTE`.
* **JSON:** the `JSONPUT...` and `JSONGET...` built-ins, `JSONVALID`, the `JSONNAME` and
  `JSONOMIT` attributes, and the `JSON(CASE(...))` option on `*PROCESS`. The JSON text is
  checked against IBM's examples only. Choices IBM's manual does not settle: `BIT(1)` is
  written as `true` or `false`, fixed-length strings without trailing blanks, and `FLOAT`
  values in their shortest form.
* **XML:** `XMLCHAR` with `XMLATTR`, `XMLCONTENT`, `XMLOMIT` and `XMLNAME`, and
  `XMLSCRUB`, and the `PLISAXA` and `PLISAXB` event parsers.
* **Sorting:** `PLISRTA`–`PLISRTD`, with E15 and E35 exit procedures, done in memory
  in place of DFSORT ([details](docs/libraries.md#sorting-plisrta-to-plisrtd)).
* **Environment:** `GETENV` and `PUTENV`.
* **The 48-character set** of PL/I (F) (`GT`, `CAT`, `..`, `,.`), which Enterprise
  PL/I no longer has: see [the 48-character set](docs/preprocessor.md#the-48-character-set).

## Differences in behaviour

These are the differences most likely to change what an existing program does. The
language page has [the full list](docs/language.md#deliberate-differences-from-ibm-pli).

### Arithmetic

* **Declared precision is not enforced.** A value that does not fit its variable is
  kept whole, and no condition is raised unless `SIZE` is enabled:

  | Statement | IBM PL/I | `plic` |
  |---|---|---|
  | `N = 32767 + 1;` with `N FIXED BIN(15)` | `SIZE` if enabled; otherwise the result is undefined | 32768 |
  | `N = 2147483647 + 1;` with `N FIXED BIN(31)` | `FIXEDOVERFLOW` or `SIZE` | 2147483648, no condition |
  | `D = 12345;` with `D FIXED DEC(3)` | `SIZE` if enabled; otherwise the result is undefined | 12345 |
  | `(SIZE): D = 12345;` | `SIZE` | `SIZE` |

  Binary values are held in 64 bits, and decimal values have no fixed limit, so
  `FIXED DEC(31)` arithmetic can go past 31 digits.
* **Binary division is exact decimal:** `10/4` is 2.5. PL/I's scaled-binary
  precision rules are not modelled, so the number of fraction digits in an
  intermediate result can differ from IBM's.
* **Every `FLOAT` is an IEEE value:** a `FLOAT DEC(6)` is a 4-byte float and anything
  longer is a double, about 16 digits. `FLOAT DEC(33)` and extended precision are
  not available, and the `D` and `Q` exponents are read as `E`. On z/OS, IBM's default
  is hexadecimal floating point, so `UNSPEC` and record data of `FLOAT` values differ
  unless `DEFAULT(HEXADEC)` (or `--hexadec`) is given. Values are still computed as
  doubles, and converted when they are stored.

### Characters and data layout

* **Text is ASCII and Latin-1 by default, not EBCDIC.** That changes `RANK`, `COLLATE`,
  the order of `<` and `>` comparisons (digits sort before letters, and upper case
  before lower case), sorted keys, hex constants such as `'C1'X`, and `UNSPEC` of
  character data. `DEFAULT(EBCDIC)` (or `--ebcdic`) holds characters in EBCDIC, code
  page 037, 1140, 1047, 500 or 1148, and all of these follow it. Keys of `INDEXED`
  files are still compared as Java strings, and `PUT`/`GET` on the console are text
  as usual.
* **Structures have no alignment padding by default.** With `--map=ibm` they are mapped
  by IBM's rules for structure mapping, and `STORAGE`, `LOCATION`, `BITLOCATION`,
  record I/O and `BASED` overlays follow the map. IBM's pairing rules leave little
  padding: in `DCL 1 S, 2 A CHAR(1), 2 B FIXED BIN(31);`, `A` is moved up to `B`, and
  `STORAGE(S)` is 5 in both. They differ for `B` first: `DCL 1 S, 2 B FIXED BIN(31),
  2 A CHAR(1), 2 C FIXED BIN(15);` is 7 bytes by default and 8 with `--map=ibm`.
  * Not checked against IBM's compiler: the length of an array of structures counts
    the padding after its last element (each element is padded to its alignment).
  * `UNION`s, and structures with `REFER` lengths or `WIDECHAR VARYINGZ` members, keep
    the default layout. `WIDECHAR` members are on halfword boundaries
    when `ALIGNED`, as on z/OS.
* **Variable-length records** from z/OS are read with `TYPE(LLZZ)` (a 4-byte record
  descriptor word), as in IBM's workstation PL/I; `TYPE(LL)`, `TYPE(VARMS)` and
  `TYPE(VARLS)` are also supported. Text files have `CHARSET(ASCII)` unless they say
  `CHARSET(EBCDIC)`.
* **Binary data is big-endian**, as on z/OS (IBM PL/I on Windows is little-endian).
  `FIXED DEC` is packed decimal, as on IBM.
* **Storage is kept per item**, not as raw bytes. A `BASED` variable can overlay other
  storage, but pointers cannot leave the variable they came from.
  * A pointer stored in bytes holds an address that `plic` gives each storage: it is not
    a machine address, but distances between pointers into the same storage are kept.
    A pointer is 8 bytes, or 4 with `--map=ibm`. `NULL` and `SYSNULL` are both 0.
  * A `DEFINED` item must have the attributes of its base, except for `CHARACTER` and
    `BIT` strings (a `CHAR` string can also be defined on a structure). So
    `N FIXED BIN(31) DEFINED C` on a `CHAR(4)` is rejected; a `BASED` variable can do
    that overlay instead.

### Output

* **Numbers converted to characters are trimmed.** `PUT LIST` and `||` give `3.50`,
  not the value right-aligned in a field the width of its precision. Output compared
  column by column with IBM's will differ.
* A program does not begin its output with the blank line that an initial `PUT SKIP`
  would otherwise give.

### Control flow and conditions

* **`LEAVE` and `ITERATE` without a label** act on the innermost *loop*. IBM PL/I acts
  on the innermost `DO` group, including a plain `DO;`.
* **`SUBSCRIPTRANGE` and `STRINGRANGE` are enabled by default.** IBM PL/I disables
  them unless a prefix enables them. Code that relies on unchecked subscripts raises a
  condition instead.
* **`*PROCESS` options are ignored**, except `CHARSET(48)`, `JSON(...)`, `XML(...)`,
  `CODEPAGE(...)`, and `EBCDIC`, `ASCII`, `HEXADEC` and `IEEE` in `DEFAULT(...)`.
  `MAP(IBM)` and `MAINFRAME` are `plic`'s own, for IBM's mapping. So
  `RULES(...)`, `LIMITS(...)`, the other `DEFAULT(...)` suboptions and the like have no
  effect.
* **Using an omitted `OPTIONAL` parameter raises `ERROR`.** IBM PL/I passes a null
  pointer and leaves the result undefined, usually a protection exception. A
  `*` parameter descriptor, as in `ENTRY(* OPTIONAL)`, is not accepted: give the
  parameter's attributes.

### EXEC SQL

* **The SQL goes to the database as written**, so it must be in that database's
  dialect, not necessarily DB2's.
* **SQLCODE** has DB2's numbers for 100, +236, -305, -811, -501, -502, -508, -510, -518,
  -804, -842, -843 and -900. For other errors it
  is the database's own error code made negative, so it differs from DB2's. Test
  SQLSTATE, or `SQLCODE < 0`.
* **A `CHAR` host variable loses its trailing blanks** when it is used as a value, so that
  it compares equal to a `VARCHAR` column, as DB2's blank-padded comparison would.
* **Values are converted by PL/I's rules**: a column assigned to a numeric host variable
  that does not hold a number raises `CONVERSION`, where DB2 gives an SQLCODE.
* Host variables are found by name, as IBM's preprocessor finds them, so a host
  structure must be declared before the statement that uses it.
* **Positioned `UPDATE` changes the row through the cursor** (a JDBC updatable result
  set), not by sending the statement. An SQL expression such as `n + 1` is worked out
  first, as `VALUES (...)`, with the cursor's row giving the values of its columns, so
  an expression can name only the columns the cursor's `SELECT` gives. The cursor must
  be declared `FOR UPDATE`, and the database must allow the query to be updatable (for
  most, one table and its key).
* **A scrollable cursor is insensitive**: `SENSITIVE` is accepted, but the cursor does not
  see changes made after it was opened.
* **`CALL` finds the output parameters by asking the database** (JDBC parameter metadata).
  A database that does not say treats them all as inputs.
* **`DESCRIBE` gives the types the database reports**, in DB2's codes: a type DB2 does
  not have, such as `BOOLEAN`, is described as the nearest one (`SMALLINT`), and a
  `VARCHAR` without a length as 254 characters. A database that cannot say whether a
  parameter can be `NULL` gives an odd `SQLTYPE` for it.
* **The SQLDA is 16 + 52 bytes per `SQLVAR`**, as `SQLDABC` says, because a pointer is 8
  bytes here. With `--map=ibm` it is 16 + 44, as on z/OS.
* **`SQLDA2` is laid over the SQLDA member by member**, not byte by byte, so its
  `SQLVAR2(i)` holds what `SQLVAR(i)` does in the same order. It has one more member than
  IBM's, `SQLRSVDP POINTER` after `SQLDATAL`, and is 4 or 8 bytes longer per entry.
* **`DECFLOAT` is binary floating point here**: an SQLDA's `DECFLOAT` (`SQLTYPE` 996) is
  stored as a `FLOAT DEC(16)` or `FLOAT DEC(34)`, which keep about 16 digits.
* **Several connections** follow DB2's type 2 rules, with ANSI's `CONNECT TO ... AS name`
  to name them (a DB2 location name is a URL here). `RELEASE` ends a connection at once,
  after committing it, not at the next `COMMIT`.

## Not supported

* **Embedded statements:** `EXEC CICS` and `EXEC DLI`.
* **In `EXEC SQL`:** LOB host variables (`SQL TYPE IS BLOB(n)`, ...) and LOB locators,
  and distinct types (`SQLTNAME` is always empty).
* **IBM services:** `PLITDLI` and `CEETDLI`, and
  Language Environment callable services (`CEE...`). `PLIDUMP` writes only a
  traceback of the active procedures.
* **Built-in functions missing.** IBM's current Language Reference names about 400
  built-in functions, subroutines and pseudovariables; about 25 of them are not here, all
  of them for z/OS alone:
  * `ONOFFSET` (the machine offset of the failing instruction) has no meaning on the JVM.
  * z/OS only, with nothing to stand for here: `STACKADDR`, `REG12`, `GETJCLSYMBOL`,
    `ISJCLSYMBOL`, `GETSYSINT`, `GETSYSWORD`, `PLISTCK...` (store clock),
    `STCKETODATE`, `PLICKPT`, `PLIREST`, `PLICANC`, `PLIATTN`, `PLIDELETE`,
    `PLITRAN11`–`PLITRAN22`, and the XML parsers `PLISAXC` and `PLISAXD`, which use
    z/OS XML System Services.
* **VARYINGZ in storage:** a `VARYINGZ` string's bytes (for `BASED` overlays and record
  I/O) are its characters and a null byte, as IBM's are. `ADDR` of a `VARYING` string
  points to its 2-byte length prefix, as on z/OS. `WIDECHAR` is UTF-16, big-endian, 2
  bytes a character, as on z/OS; `WIDECHAR VARYINGZ` is its characters and a 2-byte
  null.
* **UCHAR:** a `UCHAR` string is Unicode text whose length counts characters, and its
  `STORAGE` is 4 bytes a character, as IBM's is (4n + 1 for `VARYINGZ`). Its bytes are
  UTF-8, as on z/OS, in records, `BASED` overlays, `UNSPEC` and `HEX`. IBM does not say
  what fills the bytes after the UTF-8 of a `UCHAR(n)`: here it is blanks (`'20'x`), and
  `'00'x` after a `VARYINGZ`. `UNSPEC` and `HEX` of a `UCHAR VARYING` give its count and
  its UTF-8, not the unused bytes after it. Only `LENGTH`, `SUBSTR`, `INDEX` and
  `VERIFY` count its characters; the other string built-ins treat it as `CHARACTER` text
  (the same for all but characters outside the Basic Multilingual Plane). `'...'U` and
  `'...'UX` are its constants.
* **Built-in functions that differ:**
  * The `...16` buffer functions (`BASE64ENCODE16`, `WSCOLLAPSE16`, `MEMCU21` ...) use
    UTF-16 big-endian, the order of `WIDECHAR` here. `MEMCONVERT` uses Java's code page
    converters, and ignores the technique argument. `CHARGRAPHIC` gives the characters
    without shift codes (there are no mixed strings here).
  * `FILEREAD`, `FILEWRITE`, `FILESEEK` and `FILETELL` need a `RECORD` file with
    `ENVIRONMENT(TYPE(U))`, as on z/OS (zFS files); such a file is its bytes, with no
    records, so `READ` and `WRITE` cannot be used on it. `FILEID` is a number for the
    file, not the address of a DCB. Of `FILEDDINT`, `BLKSIZE`, `BUFSIZE`, `DELAY`,
    `RETRY`, `KEYLEN` and `KEYLOC` are 0; `FILEDDWORD(f, 'DSORG')` is `zFS`, `SHARE` is
    `NONE`, and `AMTHD` is `FILESYS` (`ISAM` for `INDEXED` files).
  * `REGEX` uses Java's regular expressions, with POSIX's leftmost-longest match and
    its bracket classes (`[:alpha:]` ...); other POSIX details, such as `\` taken as an
    ordinary character inside brackets, differ. The code page argument is ignored.
    `STRINGRANGE` is enabled by default here, so a bad start raises it.
  * The arguments after a `LIST` parameter are passed `BYADDR` unless the procedure (or
    its `ENTRY` declaration) has `OPTIONS(BYVALUE)`. `BYVALUE` arguments are each padded
    to a multiple of 4 bytes, as `VARGSIZE` says, and must be arithmetic, `CHARACTER`
    or `BIT` scalars.
  * `FOLDEDFULLMATCH` and `FOLDEDSIMPLEMATCH` use Java's case mapping, which is close to
    Unicode's case folding but not the same for a few characters. `CHARACTER` text is
    taken as UTF-8 when it is valid UTF-8.
  * `CHECKSTG` is always `'1'B` (storage cannot be overwritten here), and `ALLOC31` is
    `ALLOCATE(n)`. `CS` and `CDS` are atomic only among themselves.
  * `ONSUBCODE2` is always 0 (there are no VSAM codes). `ONPACKAGE` is the name of the
    outermost procedure when the `ASSERT` is not in a `PACKAGE`.
  * `ASSERT` always works as IBM's does under `ASSERT(CONDITION)`: a failure raises
    `ASSERTION`. IBM's default, `ASSERT(ENTRY)`, calls the routines `IBMPAST`, `IBMPASC`
    and `IBMPASU` instead; plic does not call them. `ONACTUAL` and `ONEXPECTED` are the
    two values converted to `CHARACTER` (after they are converted to a common type
    for the comparison).
  * `EDIT` raises `SIZE` when the value does not fit the picture, as plic's assignment
    to a `PICTURE` variable does; IBM drops the high-order digits unless `SIZE` is
    enabled (so IBM's `EDIT(123456789, 'ZZ9V.99')` is `'789.00'`).
  * `MPSTR` ignores its rules argument: there is no DBCS text here. `SYSTEM` runs the
    command with `sh -c` (`cmd /c` on Windows), and is -1 in the browser playground.
  * `ALLOCATE(n)` and `ALLOCNEXT(n, a)` give storage that a `BASED` variable of any
    layout can overlay, but `ALLOCSIZE` knows only the sizes of these and of
    `ALLOCATE` statements.
  * `ONCOUNT` is always 0, and `ONSUBCODE` is 0 except after the JSON built-ins find
    invalid text. `SAMEKEY` is always `'0'B` (keys
    are unique here).
  * `UTF8` ignores its code page: `CHARACTER` text is Latin-1.
  * `PRECVAL` of a `FLOAT` value gives its precision in decimal digits (16 for
    `FLOAT BIN(53)`), since that is how plic records it.
  * `VALID` can only be `'0'B` for data read through a `BASED` overlay: a variable of
    its own always holds a valid value here. `UTF8TOCHAR` turns a character that
    Latin-1 (or the EBCDIC code page) lacks into `'1A'X`.
  * `PLISRTA`–`PLISRTD` compare `CH` fields in the order of their bytes: ASCII
    (Latin-1) by default, EBCDIC with `DEFAULT(EBCDIC)`. Only
    the formats `CH`, `AC`, `BI`, `FI`, `PD`, `ZD` and `FS` are supported, on whole
    bytes. The storage, message level and sort technique arguments are ignored, and the
    sort is always stable.
  * `PUTENV` does not change the environment of the process, only what the program
    itself sees.
  * `PLISAXA` and `PLISAXB` read single-byte text (ASCII or Latin-1). They ignore the code
    page and the encoding declaration, so the exceptions for encoding conflicts (50–61,
    300 and up, 100,001 and up) never occur, and a UTF-16 document is not read. An event
    member with no value is passed over.
  * `LOCATION` is not available for members of arrays of structures, and
    `BITLOCATION` is 0 except for `UNALIGNED` bit strings under `--map=ibm`.
  * `COMPARE`, `HEXIMAGE`, `PLIMOVE` and `PLIFILL` work within one variable's
    storage, in the byte layout described [above](#characters-and-data-layout).
* **Unchecked:** many less common `ENVIRONMENT` options, VSAM features beyond keyed
  access, and the details of `PUT DATA` and `GET DATA` formatting.

## Extensions

`plic` adds features that IBM PL/I does not have:

* [Calling Java](docs/java.md): static and instance methods,
  constructors and fields, Java objects (`HANDLE JAVA`), and PL/I procedures as
  [callbacks](docs/java.md#callbacks).
* [PLIDB](docs/databases.md#databases-plidb): SQL through JDBC, with a replaceable bridge.
* `JSON(SKIP)` for the JSON built-ins: names that are not in the structure are read over,
  in any order and without regard to case (see [JSON](docs/libraries.md#json)).
* [PLIHTTP](docs/libraries.md#http-and-rest-plihttp): HTTP requests for REST services, with an
  `HTTPERROR` condition. (IBM's programs do this through z/OS Client Web Enablement.)
* Network files: `TITLE('tcp://host:port')` and `TITLE('https://...')`.
* An IDE with a debugger, and program jars that run anywhere Java does.

## Reporting a difference

If a program behaves differently under `plic` than under IBM PL/I, please open an
issue with the [Difference from IBM PL/I](https://github.com/arsheynkin/pli-compiler/issues/new?template=ibm_difference.yml)
form. It asks for:

* the smallest program that shows the difference;
* what IBM PL/I gives, and which compiler version and options produced it;
* what `plic` gives.
