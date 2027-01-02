# Changelog

The changes in each version of plic, newest first. A version's section is also the text
of its [GitHub release](https://github.com/arsheynkin/pli-compiler/releases).
All 0.x versions are pre-releases.

## Unreleased

### Added
- `UCHAR` in byte storage, as on z/OS: `UCHAR(n)` is the UTF-8 of its characters in
  4n bytes. `VARYING` starts with a 2-byte count of characters and `VARYINGZ` ends
  with `'00'x`. So `UCHAR` data can be in records, `BASED` overlays and the IBM mapping,
  and `UNSPEC` and `HEX` give its bytes.
- The `STRING` pseudovariable: `STRING(S) = v` gives each member of a structure its
  piece of `v`.
- A `CHAR` string `DEFINED` on a structure overlays the structure's storage.
- `ENTRY` parameter descriptors given as `*` or left empty, as in
  `ENTRY(FIXED BIN(31), *)`: that argument is passed as it is.
- `END label;` also ends the groups inside the labelled one that have no `END` of their
  own (multiple closure), with a warning.
- Source files from CP/M and DOS: a Ctrl-Z (`'1A'x`) ends the source.
- `%INCLUDE` finds a file whose name differs only in case (`'diomod.dcl'` finds
  `DIOMOD.DCL`).
- A file opened for input without `TITLE` is also looked for under its name as written
  (`CUSTFILE`) when there is no file with the lower-case name.
- CI builds and tests on Windows and macOS as well as Linux.
- CI also runs `plic.cmd` on Windows: arguments, standard input and exit codes.
- The API documentation, made from the source comments by `./javadoc.sh`, is published
  with the playground at https://arsheynkin.github.io/pli-compiler/api/.
- `CONTRIBUTING.md`, issue forms (bug, difference from IBM PL/I, feature request) and a
  pull request template.

### Changed
- `&`, `|` and `^` on a number or a `CHAR` string convert it to a bit string first, as
  in IBM PL/I, and work on the bits. Before, they treated such operands as true or false.
  So `'1'B & 1` is now `'0'B`, as with IBM's compiler.
- A scale factor means `FIXED`: `DEC(12,2)` is `FIXED DEC(12,2)`. It was an error before.
- On Windows, plic's messages end their lines with a line feed, like program output.
- The README is short; the reference is in `docs/`, one page per subject.
- Warnings have the form of errors, `prog.pli:12: warning: ...`, which editors can follow.
  They were `prog.pli: warning: line 12: ...`.
- `plic --help` groups the options and lists them all (`--version`, `--class-path`,
  `--ascii`, `--ieee`, `--map=plic`, `--charset=60` were missing); it is printed on standard
  output. With no arguments, plic shows the usage lines only.
- Clearer messages: a missing `;` at the end of a declaration, a group with no `END` (it names
  the group and its line), `==` in a comparison, a missing or unreadable file (`no such file`,
  `permission denied`), a directory given as a source, and counts (`1 argument`, not
  `1 argument(s)`).
- `END L;` when no open group is labelled `L` gives a warning.
- `plic -r` and programs run from the IDE use Java's parallel garbage collector: a program
  that stores into large `CHAR` or `BIT` arrays runs several times faster than with the
  default one (a sieve of ten million bits: 1.4 s instead of 7 s).
- A loop that builds a string with `S = S || x` (or `S = S || x || y ...`) runs in time
  proportional to the string's length, not to its square: 300,000 appends take 0.6 s
  instead of 3.8 s. The compiler keeps `S` in a Java `StringBuilder` while the loop runs,
  when nothing else can see `S` until the loop ends.

### Fixed
- Compiling a program twice gives the same class files. The names of local variables
  for debuggers could come in a different order.
- `STOP` in an ON-unit raised inside a library or Java call (such as `HTTPERROR` or
  `SQLERROR`) stops the program. Before, it raised `ERROR` saying the Java method threw
  `StopSignal`.
- `INITIAL` with a large iteration factor, such as `INIT((100000)(1)'1'B)` or
  `INIT((50000)(1, 2))`, no longer makes the class file too large: it becomes one fill, or
  one group copied by the run-time library.
- Error messages list the Java methods a call could have meant in a fixed order.

## 0.8.1 — 2026-12-30

### Added
- `EXEC SQL` SQLDA: `BLOB`, `CLOB` and `DBCLOB` columns, `DECFLOAT`, and the extended
  SQLDA (`SQLVAR2`, `SQLLONGL`) for LOB lengths. SQLCODEs +238 and -311.
- Positioned `UPDATE ... WHERE CURRENT OF` with SQL expressions as values, such as
  `SET amt = amt * (1 + :rate)`.
- `OPTIONS(JAVA)`: a `POINTER` can be passed for an `Object` parameter, returned from an
  `Object` result, and be a parameter of a callback.
- New examples: `embeddedsql`, `dynsql`, `pointers`, `builtins` and `javaptr`.

## 0.8 — 2026-12-29

### Added
- Pointers in byte storage: `POINTER`, `OFFSET` and `HANDLE` take 8 bytes (4 with
  `--map=ibm`). Pointers survive records, overlays, `PLIMOVE` and `UNSPEC`, and
  `POINTERVALUE(BINARYVALUE(p) + n)` works.
- `EXEC SQL` SQLDA: `INCLUDE SQLDA`, `DESCRIBE`, `PREPARE ... INTO`, and
  `FETCH`/`OPEN`/`EXECUTE ... USING DESCRIPTOR`, with DB2's `SQLTYPE` and `SQLLEN` codes.

### Changed
- The arguments after a `LIST` parameter are passed `BYADDR` unless `OPTIONS(BYVALUE)`,
  as in IBM's samples.

### Fixed
- A `REFER` in the bounds of an array of structures sets its member at `ALLOCATE`.

## 0.7.4 — 2026-12-29

### Added
- `EXEC SQL` scrollable cursors (`SCROLL`, `WITH HOLD`, `FETCH PRIOR/FIRST/LAST/
  ABSOLUTE n/RELATIVE n`...).
- Positioned `UPDATE` and `DELETE` (`WHERE CURRENT OF`) for `FOR UPDATE` cursors.
- Named connections: `CONNECT TO ... AS name`, `SET CONNECTION`, `DISCONNECT`/`RELEASE`.
- `CALL` of a stored procedure returns `OUT` and `INOUT` parameters into host variables.
- More DB2 SQLCODEs: -501, -508, -510, -842, -843 and -900.

## 0.7.3 — 2026-12-29

### Added
- `UNSIGNED FIXED BIN(64)`, with values up to 2\*\*64-1, and `'FFFFFFFFFFFFFFFF'XU`
  constants.
- Binary constants with a fraction: `10.1B` is `FIXED BIN(3,1)`, 2.5.
- A byte layout for `WIDECHAR VARYINGZ` (UTF-16, then a 2-byte null).

## 0.7.2 — 2026-12-29

### Changed
- An ON-unit established in a `BEGIN` block ends with the block. `REVERT` brings back
  the ON-unit that was in effect when the block was entered.
- A normal return from an ON-unit follows IBM's rules: `ERROR` after `ZERODIVIDE`,
  `OVERFLOW`, `SUBSCRIPTRANGE`, `INVALIDOP`, `STORAGE` and `CONVERSION`; going on with the
  revised `SUBSTR` after `STRINGRANGE`; going on after a `SIGNAL`.

### Added
- `HEX` and `UNSPEC` of `BIT(*)` values.
- `--map=ibm` lays out `WIDECHAR` members by IBM's rules.

## 0.7.1 — 2026-12-29

### Changed
- A new IDE screenshot in the README. The compiler is the same as in 0.7.

## 0.7 — 2026-12-29

### Added
- About 200 more IBM built-in functions, in seven batches: strings, buffers, dates,
  floating-point inquiry, sorting and searching arrays, `REGEX`, the `ON...` condition
  built-ins, areas and offsets, `LIST`/`VARGLIST`, `DIMACROSS`, `OFFSET LOCATES`, the
  workstation file functions (`FILEREAD`, `FILESEEK`...), and UTF-8/UTF-16 conversions.
- The `UCHAR` type and `'text'U` constants.
- The `ASSERT` statement and the `ASSERTION` condition.
- `VALUELIST`, `VALUERANGE` and `VALIDVALUE`.
- Overpunched signs in pictures (`T`, `I`, `R`), and `*PROCESS MAINFRAME` and
  `MAP(IBM|PLIC)`.
- IDE: Help > Built-in Functions (Shift+F1), describing every built-in with examples,
  and Run > Mainframe Data.
- `examples/mainframe.pli`: records as a z/OS program writes them.

### Changed
- An ON-unit ends when the procedure that established it ends.
- `VARYINGZ` and `WIDECHAR` have IBM's byte layouts.

## 0.6 — 2026-12-28

### Added
- Mainframe data: IBM's structure mapping (`--map=ibm`), EBCDIC (`DEFAULT(EBCDIC)`,
  `CODEPAGE(n)`, `--ebcdic`) and hexadecimal floating point (`DEFAULT(HEXADEC)`,
  `--hexadec`); `--mainframe` turns on all three.
- Length-prefixed records (`TYPE(LLZZ)`, `TYPE(VARMS)`...) and `CHARSET(EBCDIC)` files.

## 0.5 — 2026-12-28

### Added
- `EXEC SQL`, translated into JDBC calls: `SELECT INTO`, `INSERT`, `UPDATE`, `DELETE`,
  cursors, dynamic SQL, `COMMIT`, `ROLLBACK`, `WHENEVER`, the SQLCA, host structures and
  indicator variables.
- IBM's sort interface, `PLISRTA` to `PLISRTD`.
- `GETENV` and `PUTENV`.

## 0.4 — 2026-12-28

### Added
- `OPTIONAL` parameters, with `OMITTED` and `PRESENT`.
- `XMLCHAR` and `XMLSCRUB`, and the `XMLNAME`, `XMLATTR`, `XMLCONTENT` and `XMLOMIT`
  attributes.
- `PLISAXA` and `PLISAXB`, IBM's SAX-style XML parser.
- `LIMITED ENTRY`, `ENTRY` members of structures, and `PROCNAME`.

## 0.3 — 2026-12-27

### Added
- A browser playground, at <https://arsheynkin.github.io/pli-compiler/>.
- Programs in the 48-character set (`*PROCESS CHARSET(48)`): `GT`, `AND`, `CAT`...
- `%INCLUDE PLIHTTP`: HTTP requests for REST services.
- IBM's JSON built-in functions (`JSONPUTVALUE`, `JSONGETVALUE`...), with the `JSONNAME`
  and `JSONOMIT` attributes.

## 0.2 — 2026-12-27

### Added
- `install-desktop.sh`, which adds the IDE to the desktop's application menu.
- An IDE screenshot in the README.

## 0.1 — 2026-12-27

The first release.

- A PL/I compiler for the JVM, with its run-time library: the data types, structures,
  arrays, storage classes, conditions and ON-units, stream and record I/O, the
  preprocessor, and tasking.
- An IDE, with a debugger and the bundled examples.
- Calling Java from PL/I (`OPTIONS(JAVA)`): static and instance methods, constructors,
  fields, `HANDLE JAVA` objects, and PL/I procedures as callbacks.
- `%INCLUDE PLIDB`: an SQL database library.
- Most of IBM's built-in functions.
- A regression test suite, run by GitHub Actions.
