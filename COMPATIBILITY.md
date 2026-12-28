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
I/O, and the preprocessor. Its test suite has 148 programs, and it runs 256 Rosetta
Code solutions.

It is **not** a replacement for the mainframe environment. Code that uses `EXEC CICS`,
IMS, Language Environment services, EBCDIC data or the exact byte layout of IBM
structures will need changes. `EXEC SQL` works with any JDBC database, within the limits
listed below.

| Area | Status |
|---|---|
| Statements, blocks, procedures, ON-units | Supported |
| Data types and declarations | Supported, with differences in precision and storage layout |
| Stream I/O (`GET`/`PUT` `LIST`, `EDIT`, `DATA`) | Supported, with differences in number formatting |
| Record I/O (`CONSECUTIVE`, `REGIONAL`, `INDEXED`) | Supported, in local files |
| Preprocessor | Supported, with the common built-ins |
| Built-in functions | The common ones; many newer Enterprise PL/I ones are missing |
| Tasking (`TASK`, `EVENT`, `WAIT`, `ATTACH`) | Supported, on Java threads |
| `EXEC SQL` | Supported, translated to JDBC calls: static and dynamic SQL, cursors, `WHENEVER`, the SQLCA ([details](README.md#embedded-sql-exec-sql)) |
| `EXEC CICS`, `EXEC DLI` | Not supported |
| EBCDIC | Not supported: text is ASCII and Latin-1 |
| Compiler options (`*PROCESS`) | Accepted; only `CHARSET(48)` and `JSON(...)` have an effect |

## Supported

The [README](README.md#supported-language) lists everything in detail. In summary:

* **Program structure:** `PROCEDURE`, `BEGIN`, nested and external procedures,
  `RECURSIVE`, secondary `ENTRY` points, `PACKAGE`, `FETCH` and `RELEASE`,
  `OPTIONAL` parameters with `OMITTED` and `PRESENT`, and `OPTIONS(MAIN)` with a
  parameter string.
* **Data:** `FIXED BINARY` and `FIXED DECIMAL` (including scaled), `FLOAT`,
  `CHARACTER`, `BIT`, `VARYING` and `VARYINGZ`, `WIDECHAR`, `GRAPHIC`, `PICTURE`,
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
  and `ONCHAR` (also as pseudovariables), `PLIRETC`.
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
  in place of DFSORT ([details](README.md#sorting-plisrta-to-plisrtd)).
* **Environment:** `GETENV` and `PUTENV`.
* **The 48-character set** of PL/I (F) (`GT`, `CAT`, `..`, `,.`), which Enterprise
  PL/I no longer has: see [the README](README.md#the-48-character-set).

## Differences in behaviour

These are the differences most likely to change what an existing program does. The
README has [the full list](README.md#deliberate-differences-from-ibm-pli).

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
  is hexadecimal floating point, so `UNSPEC` and record data of `FLOAT` values differ.

### Characters and data layout

* **Text is ASCII and Latin-1, not EBCDIC.** That changes `RANK`, `COLLATE`, the
  order of `<` and `>` comparisons (digits sort before letters, and upper case before
  lower case), sorted keys, hex constants such as `'C1'X`, and `UNSPEC` of character
  data.
* **Structures have no alignment padding.** In
  `DCL 1 S, 2 A CHAR(1), 2 B FIXED BIN(31);`, `STORAGE(S)` is 5. In IBM PL/I, `B` is
  aligned on a word boundary by default, so `S` is 8 bytes. This happens even with
  `ALIGNED` written explicitly. Code that overlays a structure with a character
  string, or reads records written by an IBM program, will see different offsets.
* **Binary data is big-endian**, as on z/OS (IBM PL/I on Windows is little-endian).
  `FIXED DEC` is packed decimal, as on IBM.
* **Storage is kept per item**, not as raw bytes. A `BASED` variable can overlay other
  storage, but pointers cannot leave the variable they came from. A `DEFINED` item
  must have the attributes of its base, except for `CHARACTER` and `BIT` strings, so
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
* **`*PROCESS` options are ignored**, except `CHARSET(48)`, `JSON(...)` and `XML(...)`. So
  `RULES(...)`, `LIMITS(...)`, `DEFAULT(...)` and the like have no effect.
* **Using an omitted `OPTIONAL` parameter raises `ERROR`.** IBM PL/I passes a null
  pointer and leaves the result undefined, usually a protection exception. A
  `*` parameter descriptor, as in `ENTRY(* OPTIONAL)`, is not accepted: give the
  parameter's attributes.

### EXEC SQL

* **The SQL goes to the database as written**, so it must be in that database's
  dialect, not necessarily DB2's.
* **SQLCODE** has DB2's numbers for 100, -305, -811, -501 and -502. For other errors it
  is the database's own error code made negative, so it differs from DB2's. Test
  SQLSTATE, or `SQLCODE < 0`.
* **A `CHAR` host variable loses its trailing blanks** when it is used as a value, so that
  it compares equal to a `VARCHAR` column, as DB2's blank-padded comparison would.
* **Values are converted by PL/I's rules**: a column assigned to a numeric host variable
  that does not hold a number raises `CONVERSION`, where DB2 gives an SQLCODE.
* Host variables are found by name, as IBM's preprocessor finds them, so a host
  structure must be declared before the statement that uses it.

## Not supported

* **Embedded statements:** `EXEC CICS` and `EXEC DLI`.
* **In `EXEC SQL`:** `WHERE CURRENT OF` (positioned `UPDATE` and `DELETE`), scrollable
  cursors, the SQLDA (`DESCRIBE`, `USING DESCRIPTOR`), several connections at once, and
  output parameters of stored procedures.
* **IBM services:** `PLITDLI` and `CEETDLI`, and
  Language Environment callable services (`CEE...`). `PLIDUMP` writes only a
  traceback of the active procedures.
* **Built-in functions missing**, among those in IBM's current Language Reference:
  * `STACKADDR`: there is no stack storage to point to.
  * XML: `PLISAXC` and `PLISAXD`, which use z/OS XML System Services, and `XMLSCRUB16`
    (`XMLCLEAN`), since `WIDECHAR` text has no byte layout here.
* **Built-in functions that differ:**
  * `ONCOUNT` is always 0, and `ONSUBCODE` is 0 except after the JSON built-ins find
    invalid text. `SAMEKEY` is always `'0'B` (keys
    are unique here).
  * `UTF8` ignores its code page: `CHARACTER` text is Latin-1.
  * `PLISRTA`–`PLISRTD` compare `CH` fields in ASCII (Latin-1) order, not EBCDIC. Only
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
    `BITLOCATION` is always 0.
  * `COMPARE`, `HEXIMAGE`, `PLIMOVE` and `PLIFILL` work within one variable's
    storage, in the byte layout described [above](#characters-and-data-layout).
* **Unchecked:** many less common `ENVIRONMENT` options, VSAM features beyond keyed
  access, and the details of `PUT DATA` and `GET DATA` formatting.

## Extensions

`plic` adds features that IBM PL/I does not have:

* [Calling Java](README.md#calling-java-methods): static and instance methods,
  constructors and fields, Java objects (`HANDLE JAVA`), and PL/I procedures as
  [callbacks](README.md#callbacks).
* [PLIDB](README.md#databases-plidb): SQL through JDBC, with a replaceable bridge.
* `JSON(SKIP)` for the JSON built-ins: names that are not in the structure are read over,
  in any order and without regard to case (see [JSON](README.md#json)).
* [PLIHTTP](README.md#http-and-rest-plihttp): HTTP requests for REST services, with an
  `HTTPERROR` condition. (IBM's programs do this through z/OS Client Web Enablement.)
* Network files: `TITLE('tcp://host:port')` and `TITLE('https://...')`.
* An IDE with a debugger, and program jars that run anywhere Java does.

## Reporting a difference

If a program behaves differently under `plic` than under IBM PL/I, please open an
issue with:

* the smallest program that shows the difference;
* what IBM PL/I gives, and which compiler version and options produced it;
* what `plic` gives.
