# The command-line compiler

```
plic [options] main.pli [more.pli ... lib.jar ...]     compile to main.jar
plic -r [options] main.pli [...] [program arguments]   compile and run
plic -c [options] lib.pli [...]                        make an object library
```

`plic --help` lists the options:

* `-o FILE` names the output jar.
* `-r` runs the program without writing a jar. The arguments after the sources, or
  after `--`, go to the program.
* `-d DIR` also writes the `.class` files.
* `-w` hides warnings.
* `-L DIR` adds a directory to search for external procedures.
* `-I DIR` adds a directory to search for `%INCLUDE` files.
* `-D NAME=VALUE` sets a preprocessor variable, and `-D NAME` sets it to 1. See
  [the preprocessor](preprocessor.md).
* `-c` compiles the sources into an object library (a jar). A library has no MAIN
  procedure and can be linked into a program later.
* `--no-deps` ignores `NAME.deps` files.
* `--charset=48` reads the sources in the 48-character set (see [the 48-character set](preprocessor.md#the-48-character-set)).
* `--json=OPTIONS` sets the JSON option, as `JSON(...)` on a `*PROCESS` line does: `asis`,
  `lower`, `upper`, `skip` (see [JSON](libraries.md#json)).
* `-cp PATH` gives the jars and directories that hold Java classes the program calls
  (see [Calling Java methods](java.md)). Separate several entries with `:` (`;` on Windows).
* `--mainframe`, `--map=ibm`, `--ebcdic[=CP]` and `--hexadec` lay data out as z/OS does
  (see [mainframe data](mainframe.md)); `--map=plic`, `--ascii` and `--ieee` turn them
  off again.
* `--version` shows the version.

Errors and warnings name the file and the line, as `prog.pli:12: error: ...`, the form
editors can follow. A compile error gives exit code 1, and a problem with the command line, such as an
unknown option or a missing file, exit code 2. With `-r`, the exit code is the program's.

## Running a compiled program

`java -jar prog.jar` runs it. A program that stores into large `CHAR` or `BIT` arrays (a
sieve of a million bits, say) runs several times faster with Java's parallel garbage
collector than with its default one:

```sh
java -XX:+UseParallelGC -jar prog.jar
```

`plic -r` and the IDE use the parallel collector already, unless `JDK_JAVA_OPTIONS` or
`JAVA_TOOL_OPTIONS` chooses one.

## External procedures and linking

Each source file is a compilation unit, and it may hold several external procedures:
the ones that are not nested in another procedure. Exactly one unit of a program has
`OPTIONS(MAIN)`. Calls between units work like this:

* `DCL SUB ENTRY(FIXED BIN(31), CHAR(*) VARYING) RETURNS(FLOAT);` declares the
  parameters, so arguments are converted to them, as dummy arguments if needed.
  `EXTERNAL('name')` calls a procedure by another name.
* A `CALL` of an undeclared name takes it to be an external procedure. Its arguments
  are passed as they are. A warning suggests an `ENTRY` declaration.
* **Autocall:** an external procedure `SUB` that no given unit defines is looked for as
  `SUB.pli`, `sub.pli` or `sub.pl1`, or as an object library `SUB.jar`. The search
  covers the `-L` directories and the directories of the sources.
* **Dependencies:** `NAME.deps`, next to `NAME.pli`, lists more places to look, one
  per line, relative to that folder. Blank lines and `#` comments are ignored. Each
  line is one of:
  * a source file, which is compiled as another unit of the program;
  * an object library (`.jar`);
  * a folder, which is searched for autocall and for `%INCLUDE` files;
  * `java: PATH`, a jar or folder of Java classes, added to the Java class path as if
    it were given with `-cp`.

  Folders are searched in the order listed, then the `-L` directories, then the
  program's own folder. With `-c`, only the folders are used. The IDE's
  **Dependencies** dialog writes this file. For example:

  ```
  # main.deps
  ../shared/strutil.pli
  ../lib/mathlib.jar
  ../procs
  java: ../lib/util.jar
  ```
* The linker compares each call's `ENTRY` declaration with the `PROCEDURE` statement
  it calls, and reports a mismatch as a compile error that names both. An
  undeclared call whose arguments do not match is reported in the same way.
* `DCL TOTAL FIXED BIN(31) EXTERNAL;` is one variable shared by every unit that
  declares it. The declarations must agree. Only one of them should have `INIT`.
* `ENTRY` variables (`DCL F ENTRY(FLOAT) RETURNS(FLOAT) VARIABLE;`) and `ENTRY`
  parameters take any procedure, internal or external. An internal procedure passed
  this way keeps access to the variables of its enclosing block.
  * `LIMITED ENTRY`, an `ENTRY` member of a structure, an `ENTRY` with `INITIAL(proc)` and
    a `TYPE` of an `ENTRY` alias all declare entry variables.
  * A `STATIC` one can be initialised only with a procedure that does not use the
    variables of an enclosing procedure.
  * For an `ENTRY` member of an array of structures, `S(I).F(X)` calls element `I` with
    argument `X`.
* File constants are `EXTERNAL` by default: two units that declare `DCL LOG FILE` share
  one file. `INTERNAL` makes a file private to its block.
