# plic: a PL/I compiler for the JVM

[![tests](https://github.com/arsheynkin/pli-compiler/actions/workflows/tests.yml/badge.svg?branch=main)](https://github.com/arsheynkin/pli-compiler/actions/workflows/tests.yml)

`plic` compiles a large, practical subset of PL/I straight to JVM bytecode. There is
no intermediate Java source. The output is a self-contained, runnable `.jar`.

![The plic IDE running the Mandelbrot example](docs/ide-dark.png)

**Try it in your browser:** the [PL/I Playground](https://arsheynkin.github.io/pli-compiler/)
compiles and runs PL/I programs on your own machine, with nothing to install.

```sh
./build.sh                      # builds plic.jar (needs only a JDK 17+)
./plic examples/hello.pli       # -> examples/hello.jar
java -jar examples/hello.jar
./plic -r examples/sort.pli     # compile and run at once
tests/run.sh                    # regression tests
ROSETTA=0 tests/run.sh          # the same, without the Rosetta Code programs
```

## Download

Each [release](https://github.com/arsheynkin/pli-compiler/releases) has:
* `plic-VERSION.zip` and `plic-VERSION.tar.gz`: the compiler, the IDE, launchers for
  Linux and macOS (`plic`, `pli-ide`) and Windows (`plic.cmd`, `pli-ide.cmd`), the examples
  and this documentation.
* `plic.jar` on its own: `java -jar plic.jar file.pli` compiles a program, and
  `java -cp plic.jar pli.ide.Ide` starts the IDE.
* `SHA256SUMS`, to check the downloads.

What changed in each version is in [CHANGELOG.md](CHANGELOG.md).

All you need is Java 17 or later. The Windows launchers have not been tested yet.

A local copy may also have `tests/rosetta/`: Rosetta Code programs with the output this
compiler gave for them, checked by `tests/rosetta/run.sh` (`--update` records new output).
It is listed in `.gitignore` and is not committed, because the programs are Rosetta
Code's (GNU FDL 1.3).

## The playground

The [PL/I Playground](https://arsheynkin.github.io/pli-compiler/) is a web page with an
editor, the examples, and output with interactive input. It runs the same `plic.jar`
in the browser, with [CheerpJ](https://cheerpj.com/), a Java virtual machine in
WebAssembly. Nothing is sent to a server: programs are compiled and run on the visitor's
own machine.
* A run takes about 5–15 seconds, and the first one up to half a minute while CheerpJ
  loads. CPU-heavy programs run many times slower than under a normal JVM.
* Lines typed in the **Input** box go to `SYSIN`, also before the program asks for them.
  **End input** (Ctrl+D) ends it, so the next `GET` raises `ENDFILE`. **Stop** ends the
  program with return code 130.
* **Share** puts the program into the page's address, compressed, so the link opens it.
* Files a program writes are kept in CheerpJ's storage inside the browser, not on the
  visitor's disk. Network files, `PLIDB` and Java classes beyond the JDK are not available.
* CheerpJ's stack traces have no line numbers, which the runtime uses to find the
  statement running (for condition prefixes and messages). On such a JVM the compiler
  makes each statement record its line instead. `PLIDUMP` then gives the line of the
  innermost procedure only. The properties `plic.trackLines=true` and
  `plic.noLineNumbers=true` give the same behaviour under a normal JVM, for testing:
  `PLIC=<a launcher that sets them> tests/run.sh`.

The page is in `playground/`:
* `Launcher.java` loads the compiler afresh for each run, which gives each program fresh
  run-time state. It gives the program the input lines the page passes in, and stops
  the program when asked.
* `index.html` and `playground.js` are the page itself.
* `runner.html` is a frame that holds CheerpJ and the output. CheerpJ keeps memory for
  every program it has run, so the page replaces the frame after 20 runs.

To try it locally, build it and serve it with `playground/serve.py`. CheerpJ needs a
server that handles HTTP range requests, which Python's own `http.server` does not.

```sh
./build.sh && playground/build.sh                 # -> build/playground
python3 playground/serve.py build/playground      # http://127.0.0.1:8000/pli-compiler/
```

The `playground` workflow publishes it on GitHub Pages for each release tag.

## The IDE

```sh
./pli-ide                       # or: java -cp plic.jar pli.ide.Ide [file.pli]
```

On Linux, `./install-desktop.sh` adds the IDE to the desktop's application menu.

The IDE has these features:
* A syntax-highlighted editor with line numbers, auto-indent, undo/redo, go to line
  (Ctrl+L) and comment toggling (Ctrl+/).
  * The line with the caret is highlighted, and so is the bracket matching the one at
    the caret (brackets in strings and comments are skipped).
  * **Zoom** with Ctrl++ / Ctrl+− / Ctrl+0 or Ctrl+mouse wheel. The size is remembered.
* **Code completion** suggests names as you type (after two letters, or after `.`), or
  with **Ctrl+Space**. Enter or Tab inserts the selected name and Esc closes the list.
  * It offers the program's variables and procedures, labels after `GO TO` and
    procedures after `CALL`. It also offers built-in functions, keywords and statement
    templates (`do` → a `DO I = 1 TO N; … END;` loop, `put` → `PUT SKIP LIST(…);`,
    and so on).
  * Names are ranked by where the caret is. Variables of other procedures are left
    out, because they are not visible there.
  * After a structure name and `.` (`PT.`, `PT.INNER.`), it lists the members.
  * External procedures in the dependencies and in the file's own folder are offered
    too, with their parameters.
  * A panel under the list shows the selected name's declaration or the built-in's
    description.
  * Inside a call, a hint shows the function's parameters and underlines the current
    argument.
  * Templates follow the case you type in. **Edit ▸ Suggest While Typing** turns the
    as-you-type list off (Ctrl+Space still works).
* **Tabs:** each open file has its own tab, with its own undo history, breakpoints and
  dependencies.
  * New, Open (several files at once), the examples and the project view open files
    in tabs. Opening a file that is already open switches to its tab. An unchanged
    example or new program is replaced instead of piling up.
  * A dot marks unsaved changes. Close a tab with its ×, a middle-click or Ctrl+W.
    Switch tabs with Ctrl+Tab or Ctrl+PgUp / Ctrl+PgDn. Right-click a tab for Close
    Others, Close All, Reveal in Project and Copy Path.
  * The open files are reopened the next time. **File ▸ Open Recent** lists recent
    files, and **Save All** is Ctrl+Alt+S.
  * Breakpoints in every open tab reach the debugger. When the program stops in
    another file, such as a dependency, that file is shown.
* **Find and replace** is a bar above the editor (Ctrl+F, or Ctrl+H with replace).
  * Every match is highlighted, with a count such as "3 of 12".
  * Options: match case (Aa) and whole words (W).
  * Enter / F3 moves to the next match and Shift+Enter / Shift+F3 to the previous one.
    Replace and Replace All are on the second row, and Esc closes the bar.
* **Light and dark themes** (**View ▸ Theme**, or the sun/moon button at the right of
  the toolbar).
  * The look is flat, with drawn toolbar icons and slim scrollbars.
  * The editor's syntax colours, the output, the debugger and the project view follow
    the theme.
  * Switching takes effect at once, even while a program is stopped in the debugger.
* The status bar shows the program's state with a coloured dot: Running, Debugging,
  Paused, Finished, Failed or Error. The output has Copy and Clear buttons. A compile
  error in another file, such as a dependency, opens that file at the error.
* **F5** compiles and runs, **F9** only compiles, and **Shift+F5** stops a running program.
  Each program runs in its own JVM, so an endless loop cannot hang the IDE.
* Programs that use `GET LIST` read from the *Program input* box. **End input**
  (Ctrl+D) closes the input, which raises `ENDFILE(SYSIN)`.
* A compile error or an unhandled run-time condition highlights the offending line.
  You can also click an error message in the output to jump to its line.
* Files a program opens are relative to the folder of its source file. An unsaved
  program runs in `~/pli-work`. When a saved program calls an external procedure it
  does not define, the IDE looks for `NAME.pli` in the same folder.
* **The project view** (**View ▸ Project View**, Alt+1) shows the project folder as a
  tree on the left:
  * The project folder is the folder of the file you open; **View ▸ Choose Project
    Folder…** (Ctrl+Shift+O) picks another.
  * Each `.pli` file expands into an outline of its procedures, nested as in the
    source, including `ENTRY` points. Main programs are marked with a green ▶, and
    double-clicking a procedure jumps to it.
  * The file being edited is shown in bold. Its outline follows your edits as you type.
  * A **Dependencies of NAME.pli** group lists the program's dependencies, with what
    each provides, and its Java class path (`java:` entries).
  * The right-click menu offers New PL/I File (a main program or an external
    procedure), New Folder, Rename (F2), Delete (Del), Run, Add as Dependency / Remove
    from Dependencies, Set as Project Folder and Copy Path.
  * Text files such as `.dat`, `.txt` and `.deps` open in the editor.
  * The tree refreshes when files change on disk.
* **The debugger** (**Debug** button, **Run ▸ Debug**, Ctrl+F5) runs the program and
  stops at breakpoints:
  * Click a line number (or press Ctrl+F8) to set or clear a breakpoint, shown as a red
    dot. Breakpoints are remembered for each saved file.
  * **Condition breakpoints** (exception breakpoints) are set with **Conditions…** in
    the Call Stack heading, or **Run ▸ Stop on Conditions…**.
    * They stop the program when chosen PL/I conditions are raised, at the statement
      that raised them and before any ON-unit runs.
    * You can choose:
      * **Unhandled conditions**, which is on by default;
      * **All conditions**;
      * or particular ones: CONVERSION, ZERODIVIDE, SUBSCRIPTRANGE, ENDFILE, KEY, ERROR,
        STORAGE and so on, plus CONDITION for every programmer-defined `CONDITION(name)`.
    * The stop says whether an ON-unit will handle the condition. When one will, Step
      goes into the ON-unit.
    * A condition with no ON-unit (which becomes ERROR, then ends the program) stops
      once, not three times.
    * The choice is remembered.
  * **Logpoints** print a message in the output each time a line is reached, without
    stopping. To add one, right-click a line number and choose **Add Logpoint…**, or
    use **Run ▸ Add Logpoint…** (Ctrl+Alt+F8).
    * Each `{expression}` in the message is replaced by its value, for example
      `I = {I}, S = {S}, total {S * 2}`. Character values are shown without quotes.
      `{{` and `}}` give literal braces.
    * Messages appear in teal, each on its own line. They are written into the
      program's own output, so they are in the right order with what it printed.
    * A logpoint can also have a condition and a hit count.
    * A logpoint is a red diamond in the gutter. An expression that can't be
      evaluated shows `<expression: why>` in the message.
    * When the program stops, the output it has printed so far is shown, even though
      it is normally buffered.
  * **Conditional breakpoints:** right-click a line number, or use **Run ▸ Edit
    Breakpoint Condition…** (Ctrl+Shift+F8), to give a breakpoint a condition.
    * The condition is a watch expression, such as `I = 10`, `MOD(I, 3) = 0` or
      `NAME = 'X' & A(I) > 0`.
    * The program stops only when the condition is true: a bit string with a 1 in it,
      or a number other than 0.
    * **Stop from hit** N skips the first N−1 times the condition was true.
    * A condition that can't be evaluated (an unknown name, a subscript out of range)
      stops the program and says why.
    * Conditional breakpoints show an `=` in their dot. Hover the dot to see the
      condition. Conditions are remembered with the breakpoints.
  * When the program stops, the line is highlighted with an arrow in the gutter. The
    debugger panel shows the **call stack** of PL/I procedures and ON-units, and the
    **variables** of the selected frame, including the enclosing procedures' variables.
    Variables are shown with their attributes: structures as trees, and arrays expand
    into their elements. Values that changed since the last stop are red. Hovering
    over a name in the editor shows its value.
  * **Set Value…** changes a variable while the program is stopped.
    * In the Variables view, double-click a variable or array element, press F2, or
      right-click it. In the Watch window, edit a watch's Value cell, or right-click it.
    * The new value can be a constant or any watch expression (`N + 1`, `A(I) * 2`,
      `'text'`, `'101'B`, `NULL` for a pointer).
    * It is converted the way PL/I assignment converts it:
      * strings are cut or padded to the declared length;
      * FIXED DECIMAL keeps its scale;
      * a number too large for the variable is refused with SIZE;
      * text that is not a number is refused with CONVERSION;
      * a subscript out of range is refused with SUBSCRIPTRANGE.
    * You can set numbers, CHARACTER and BIT strings (fixed or VARYING), and pointers
      (only to NULL). You can't set structures, whole arrays, BASED variables, WIDECHAR,
      COMPLEX, PICTURE, AREA or LABEL variables.
    * A parameter passed by reference shares storage with its argument, so setting one
      changes both.
  * **Watch** expressions are evaluated each time the program stops, in the selected
    frame. Values that changed are red.
    * You can add one in the panel's **Add:** box, with **Run ▸ Add Watch…**
      (Ctrl+Shift+W, which starts from the selected text or the name at the caret), or
      by right-clicking a variable and choosing **Add to Watch**.
    * An expression can use names, including partly qualified ones (`X` for `PT.X`);
      subscripts computed from variables (`A(I+1)`, `M(I,J)`); `+ - * / **`; prefix
      `-` and `^`; `||`; comparisons; `&` and `|`; and constants (`'text'`, `'101'B`,
      `2.5`).
    * It can call LENGTH, SUBSTR, INDEX, TRIM, UPPERCASE, LOWERCASE, REVERSE, ABS,
      SIGN, MOD, MAX, MIN, SQRT, FLOOR, CEIL, TRUNC, ROUND, and on whole arrays SUM,
      PROD, ALL, ANY, HBOUND, LBOUND and DIM.
    * An error such as a subscript out of range is shown in place of the value.
    * Watches are remembered between sessions.
  * **Continue** (F8 or F5), **Step Over** (F10), **Step Into** (F11), **Step Out**
    (Shift+F11), **Run to Cursor** (Ctrl+F10), **Pause** and **Stop** (Shift+F5).
  * Stepping goes statement by statement, and into procedures in other files such as
    dependencies.
  * The program also stops where a condition is raised that nothing handles, before it
    ends, so you can see the variables at the point of the error.
  * The editor is read-only while debugging, so that line numbers keep matching the
    program. Breakpoints in `%INCLUDE`d text are not supported; you can still step
    through it.
  * It works through the JVM's debugging interface. Compiled classes carry a
    `LocalVariableTable`, and the run-time's `pli.runtime.Dbg` formats values in
    PL/I style.
* **Dependencies** (toolbar button, **Run ▸ Dependencies…**, Ctrl+Shift+D) lists
  where else to look for external procedures:
  * other **source files**, which are compiled with the program;
  * **object libraries** (`.jar` files made with `plic -c`);
  * **folders**, which are searched for `NAME.pli`, `NAME.jar` and `%INCLUDE` files.

  Below them is the program's **Java class path**: the jars and folders of `.class`
  files that hold the Java classes its `OPTIONS(JAVA)` entries call (see
  [Calling Java methods](#calling-java-methods)). It works like `plic -cp`. Add entries
  with **Add Java Jar…** and **Add Class Folder…**. A class folder is the one that holds
  the package folders: for `com.example.Util`, the folder with
  `com/example/Util.class`. A jar is put in the list it belongs to, whichever button
  added it, because a jar made with `plic -c` is a PL/I object library. Run and Debug
  start the program with this class path. **Export Runnable Jar** writes it into the
  jar's manifest. The IDE compiles with a fresh class loader each time, so a Java
  class you rebuild is seen at the next compile.

  You can add entries with the buttons or by dropping files on the lists, and reorder
  them. Select an entry to see the external procedures it provides, or the Java
  packages it holds. **Check** compiles
  the program and shows where each external procedure was found. The list is saved
  next to the program as `NAME.deps`, so `plic` uses it too (see below). An error in a
  dependency can be clicked to open that file at the line.
* **Examples** opens 49 bundled programs (see `examples/`), and **Help ▸ Quick
  Reference** (F1) summarises the language.
* **Help ▸ Built-in Functions** (Shift+F1) describes all 323 built-in functions,
  subroutines and pseudovariables by category, with their arguments and, for about
  150 of them, an example. Type in its search box to find one by name or by what it
  does. With the caret on a built-in's name, Shift+F1 opens its page. **Insert** (or
  Enter, or a double-click) puts a call into the editor.
* **File ▸ Export Runnable Jar** writes a stand-alone `.jar`.

## Command-line compiler

```
plic [options] main.pli [other.pli ... lib.jar ...] [-- program arguments]
```

* `-o FILE` names the output jar.
* `-r` runs the program without writing a jar.
* `-d DIR` also writes the `.class` files.
* `-w` hides warnings.
* `-L DIR` adds a directory to search for external procedures.
* `-I DIR` adds a directory to search for `%INCLUDE` files.
* `-D NAME=VALUE` sets a preprocessor variable, and `-D NAME` sets it to 1. See
  below.
* `-c` compiles the sources into an object library (a jar). A library has no MAIN
  procedure and can be linked into a program later.
* `--no-deps` ignores `NAME.deps` files.
* `--charset=48` reads the sources in the 48-character set (see below).
* `--json=OPTIONS` sets the JSON option, as `JSON(...)` on a `*PROCESS` line does: `asis`,
  `lower`, `upper`, `skip` (see [JSON](#json)).
* `-cp PATH` gives the jars and directories that hold Java classes the program calls
  (see below). Separate several entries with `:` (`;` on Windows).

### External procedures and linking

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

### Calling Java methods

An `ENTRY` declared with `OPTIONS(JAVA)` is a public method, constructor or field
of a Java class. `EXTERNAL('package.Class.method')` names it, case and all:

```pli
DCL JSQRT ENTRY(FLOAT BIN(53)) RETURNS(FLOAT BIN(53))
          OPTIONS(JAVA) EXTERNAL('java.lang.Math.sqrt');
DCL GREET ENTRY(CHAR(*)) RETURNS(CHAR(40) VARYING)
          OPTIONS(JAVA) EXTERNAL('com.example.Util.greet');
DCL SORT  ENTRY OPTIONS(JAVA) EXTERNAL('java.util.Arrays.sort');

PUT LIST(JSQRT(2), GREET('PL/I'));
CALL SORT(TABLE);                 /* an array: sorted in place */
```

```
plic -cp classes:lib/util.jar -r prog.pli
```

* **Finding the class.** The JDK's classes need nothing. Other classes are found on
  the Java class path: the `-cp` entries, and the `java:` lines of the program's
  `NAME.deps`, which the IDE's **Dependencies** dialog writes. A nested class is written `pkg.Outer.Inner`. A missing class or
  method is a compile error.
* **Choosing the method.** The method is chosen when the program is compiled, among
  the public methods with that name. It is the one whose parameters suit the
  arguments best. When the `ENTRY` gives parameter descriptors, each argument is
  first converted to its descriptor, as for a PL/I procedure. Without descriptors,
  the arguments' own types choose the method. If two methods fit equally well, the
  compiler asks for descriptors.
* **Types.** Values are converted both ways:

  | PL/I | Java |
  |---|---|
  | `FIXED BINARY`, whole `FIXED DECIMAL` | `long`, `int`, `short`, `byte` (and their wrapper classes), `BigInteger` |
  | `FLOAT` | `double`, `float` |
  | `FIXED DECIMAL` | `BigDecimal` (or `double`) |
  | `BIT(1)` | `boolean` |
  | `CHARACTER` | `String`, `CharSequence`, `Object`; `CHAR(1)` also `char` |

  `RETURNS(...)` takes the Java result: a number, `boolean`, `BigDecimal`,
  `BigInteger`, `char`, a `String`, or any other object. An object can be kept as
  a `HANDLE JAVA` (see [Java objects](#java-objects)), or taken as its `toString()`
  by a `CHARACTER` result (`null` gives the null string). Without `RETURNS`, the
  entry can only be `CALL`ed, and a result is ignored.
* **Pointers.** A `POINTER` is passed to a parameter of class `Object` as it is, and
  `NULL()` as `null`. Java can keep it, in a map or a list say, and give it back:
  `RETURNS(POINTER)` takes an `Object` result, and a PL/I procedure given to Java as a
  callback can have a `POINTER` parameter. Java cannot look into the storage it points
  to, and the pointer is no machine address, so it means nothing outside the program.
  A result that is not a pointer the program gave Java (a `String` Java made, say)
  raises `ERROR`. `examples/javaptr.pli` indexes PL/I structures in a `TreeMap`.
* **Arrays** are passed by reference, so changes the method makes are seen by the
  program. A `FIXED BINARY` array is a `long[]`, `FLOAT` is `double[]`,
  `FIXED DECIMAL` is `BigDecimal[]`, and `CHARACTER` is `String[]` (or `Object[]`).
  A many-dimensional array is passed as one array, in row-major order. Strings the
  method stores are padded or cut to the declared length.
* **Exceptions.** An exception thrown by the method raises `ERROR`, so an `ON ERROR`
  unit can handle it. The message names the entry and the Java exception.
* **Output.** Text the method writes to `System.out` goes through the same buffer as
  `SYSPRINT`, so the two stay in order.
* **Running a jar.** A jar that `plic` writes lists the `-cp` entries in its
  manifest's `Class-Path`, as absolute locations. `java -jar prog.jar` finds them
  there.
* **Not supported:** passing structures, entries or areas; varargs methods
  (unless the varargs array is passed whole); static methods of interfaces (such as
  `List.of`: wrap them in a static method of a class); using the entry as an
  `ENTRY` value.

#### Java objects

`HANDLE JAVA('class')` declares a variable that holds a Java object, or `NULL()`. A
class of `java.lang` can be named without its package: `HANDLE JAVA('String')`.

```pli
DCL NEWMAP ENTRY RETURNS(HANDLE JAVA('java.util.TreeMap'))
           OPTIONS(JAVA) EXT('java.util.TreeMap.new');            /* a constructor */
DCL MPUT   ENTRY OPTIONS(JAVA) EXT('java.util.Map.put');           /* instance methods */
DCL MGET   ENTRY RETURNS(HANDLE JAVA('Object')) OPTIONS(JAVA) EXT('java.util.Map.get');
DCL SIZE   ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('java.util.Map.size');
DCL MAXINT ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('java.lang.Integer.MAX_VALUE');
DCL M HANDLE JAVA('java.util.Map'), N FIXED BIN(31);

M = NEWMAP();
CALL MPUT(M, 'one', 1);          /* the object is the first argument */
N = MGET(M, 'one');              /* an Integer object, unboxed */
PUT LIST(SIZE(M), M, MAXINT());  /* 1  {one=1}  2147483647 */
```

* **Instance methods** take the object they are called on as their first argument.
  It must be a `HANDLE JAVA` of the method's class or of one it may be: a
  `HANDLE JAVA('Object')` holding a map can call `java.util.Map.size`, and is checked
  when the program runs. Calling a method on `NULL()` raises `ERROR`.
* **Constructors** are named `new`: `EXT('java.util.ArrayList.new')`. Overloaded
  constructors are chosen from the arguments, as methods are.
* **Fields.** When the class has no method of the name, the entry is its public
  field. A static field is read with no arguments: `EXT('java.lang.Integer.MAX_VALUE')`,
  or an enum constant such as `EXT('java.util.concurrent.TimeUnit.SECONDS')`. A
  field of each object takes the object as its only argument. The entry is also a
  pseudovariable, so a field that is not `final` is set by assigning to it:

  ```pli
  DCL WIDTH ENTRY RETURNS(FIXED BIN(31)) OPTIONS(JAVA) EXT('java.awt.Dimension.width');
  N = WIDTH(D);                    /* D: a HANDLE JAVA('java.awt.Dimension') */
  WIDTH(D) = N * 2;
  COUNTER() = COUNTER() + 1;       /* a static field */
  ```

  The value is converted to the `RETURNS` type, as a value assigned to a variable
  of that type would be, then to the field's class. A field can be set only by an
  assignment statement, not by `GET` or as a `DO` variable. Using a field of a null
  object raises `ERROR`. A `RETURNS(CHARACTER(n))` result, of a field or a method,
  has n characters, padded or cut.
* **Assignment.** A handle takes:
  * another handle whose class fits. One whose class may fit, such as an `Object`
    assigned to a `String` handle, is checked when the program runs, and a mismatch
    raises `ERROR`. One that can never fit is a compile error.
  * `NULL()` or `SYSNULL()`.
  * a PL/I value, as an object: `CHARACTER` as a `String`, `FIXED BINARY` as a
    `Long`, `FIXED DECIMAL` as a `BigDecimal`, `FLOAT` as a `Double`, `BIT(1)` as a
    `Boolean`, when the handle's class can hold it.

  The other way, `CHARACTER` takes any object, by its `toString()`. A number takes a
  `Number`, and a bit a `Boolean`. `PUT LIST`, `PUT EDIT` and `||` also use
  `toString()`.
* **Comparison.** `=` and `^=` say whether two handles hold the same object. To
  compare contents, call `equals` or `compareTo`.
* Handles can be parameters and `RETURNS` of PL/I procedures, `STATIC`, elements of
  arrays and members of structures, `BASED` and `CONTROLLED`. The garbage collector
  frees objects, so handles need no `FREE`. Things such as files and connections
  still need their `close` method called.
* **Not allowed** on handles: arithmetic, `<` and `>`, `UNSPEC`, overlays (`DEFINED`
  or `UNION`), `GET` and `PUT DATA`.
* **Threads.** Swing objects should be used only on Swing's event thread, and a PL/I
  program runs on its own. Build the window in a procedure given to
  `SwingUtilities.invokeAndWait`, and handle its events in [callbacks](#callbacks),
  which Swing calls on its thread: `examples/calculator.pli` does both.

`tests/javaobjects.pli` shows each of these, and `tests/javafields.pli` the fields.
`tests/jdbc_direct.pli` uses JDBC with no wrapper: `DriverManager.getConnection`,
then `Connection`, `PreparedStatement` and `ResultSet` methods. The [PLIDB](#databases-plidb) library is still the
shorter way to use a database.

#### Callbacks

A PL/I procedure can be given to Java where a method expects an interface: a
`Comparator`, a `Runnable`, an `ActionListener`. Name it without an argument list:

```pli
DCL SORT ENTRY OPTIONS(JAVA) EXT('java.util.List.sort');
CALL SORT(L, BYLEN);                        /* L: a HANDLE JAVA('java.util.List') */

BYLEN: PROC(A, B) RETURNS(FIXED BIN(31));   /* Comparator.compare(Object, Object) */
  DCL (A, B) CHAR(*) VARYING;               /* the objects, by their toString() */
  RETURN(LENGTH(A) - LENGTH(B));
END BYLEN;
```

* **Matching.** Every abstract method of the interface must take the same parameters.
  That holds for an interface with one method, and also for `WindowListener` or
  `MouseListener`, whose methods all take one event; then every method calls the
  procedure. The procedure must have as many parameters as the method, each of a
  type the Java value converts to: a number, `BIT(1)` for a `boolean`, `CHARACTER`
  for anything (by its `toString()`), or a `HANDLE JAVA` of the parameter's class. A
  generic parameter is an `Object`, so `HANDLE JAVA('Object')` or `CHARACTER` takes
  it. A method that returns a value needs a `RETURNS` that converts to it. A
  mismatch is a compile error that says what does not fit.
* An internal procedure sees the variables of the procedures it is in, so a
  callback can count, collect or set flags directly.
* **On the calling thread.** When Java calls back during a call from PL/I (`sort`,
  `forEach`, `removeIf`, `computeIfAbsent`), the callback is an ordinary nested
  call. The caller's ON-units apply to it, and a condition or `GO TO` out of it goes
  back through the Java code.
* **On another thread** (Swing's event thread, a `Timer`, a Java `Thread`), a
  callback starts as a task does: with no ON-units of its own, so the main
  procedure's do not apply. A condition it does not handle, or `STOP`, ends the
  program, with a message that names the callback. `PUT` statements of the threads
  do not mix.
* **Waiting.** The program ends when its main procedure ends, even if a window or a
  timer could still call back. A program that waits for events declares an `EVENT`
  and does `WAIT(DONE)`; a callback sets `COMPLETION(DONE) = '1'B` when it is time
  to finish. After the main procedure has ended, callbacks no longer run. Once a
  program has given Java a procedure, `WAIT` does not report a deadlock, since a
  callback may still complete the event.
* **Shared variables** that callbacks on other threads change are the program's
  to guard, as with tasks.

`tests/callbacks.pli` and `tests/callbacks_threads.pli` show each case, the second
with a Swing `Timer` and `SwingUtilities.invokeAndWait` (neither needs a display).

`examples/javacall.pli` uses classes of the JDK. `examples/calculator.pli` is a
desktop calculator written in PL/I alone, Swing window included:
* the window is Java objects (`HANDLE JAVA`): a `JFrame`, a `JLabel` for the display,
  and twenty `JButton`s in a `GridLayout`, made by constructors and set up by method
  calls;
* the buttons, the keyboard and the window report to PL/I procedures given to Swing
  as an `ActionListener`, a `KeyEventDispatcher` and a `WindowListener`
  ([callbacks](#callbacks));
* the window is built inside `SwingUtilities.invokeAndWait`, so every Swing call is
  made on Swing's event thread, and the main procedure waits with `WAIT(CLOSED)`
  until the window has closed.

All the arithmetic is PL/I's `FIXED DECIMAL`. With no display, the calculator reads
keys from SYSIN: `echo "0.1+0.2=" | plic -r examples/calculator.pli`.

### Databases (PLIDB)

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

### Embedded SQL (EXEC SQL)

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

### HTTP and REST (PLIHTTP)

`%INCLUDE PLIHTTP;` declares a small HTTP library for calling REST services. Like
PLIDB it comes with plic, and it uses Java's own HTTP client, so it needs nothing else.

```pli
DEMO: PROC OPTIONS(MAIN);
  %INCLUDE PLIHTTP;
  DCL S FIXED BIN(31);
  ON CONDITION(HTTPERROR) PUT SKIP LIST('failed: ' || HTTP_MSG());
  CALL HTTP_HEADER('Authorization', 'Bearer ' || TOKEN);
  S = HTTP_POST('https://api.example.com/orders', '{"item": "pen", "count": 3}');
  IF S = 201 THEN PUT SKIP LIST('created at ' || HTTP_RESPONSE_HEADER('Location'));
  S = HTTP_GET('https://api.example.com/orders?status=open');
  PUT SKIP LIST(HTTP_BODY());
END DEMO;
```

* **Requests** return the status code: `HTTP_GET(url)`, `HTTP_DELETE(url)`,
  `HTTP_POST(url, body)`, `HTTP_PUT(url, body)` and `HTTP_PATCH(url, body)`.
  `HTTP_REQUEST(method, url)` or `HTTP_REQUEST(method, url, body)` sends any other method.
  Redirects are followed.
* **The body** goes as UTF-8. Its `Content-Type` is `application/json` if it starts with
  `{` or `[`, and `text/plain` otherwise, unless a header says otherwise.
* `CALL HTTP_HEADER(name, value)` adds a header to the next request only.
  `CALL HTTP_TIMEOUT(seconds)` sets how long a request may take (at first 60 seconds).
* **The response** is kept until the next request of the same task:
  * `HTTP_BODY()` returns the body, decoded by its charset (UTF-8 if none). A body of
    more than 32767 characters, a string's limit, is read in parts with
    `HTTP_BODY(start, length)` and `HTTP_BODY_LENGTH()`, or written to a file with
    `CALL HTTP_SAVE(file)` and read from there.
  * `HTTP_RESPONSE_HEADER(name)` gives a header (case does not matter), or the null string.
  * `HTTP_STATUS()` repeats the status code.
* **Errors.** A request that fails (no connection, a time-out, a bad URL) or gets a status
  of 400 or more raises `CONDITION(HTTPERROR)`. `HTTP_MSG()` says what went wrong, for
  example `HTTP 404 Not Found (GET https://...)`.
  * If the ON-unit returns, the request returns the status, or 0 when there was no
    response. The body of an error response can still be read.
  * With no ON-unit, the error raises `ERROR` with the same message.
  * Using the library wrongly, such as a header name with a blank, raises `ERROR`.

`examples/rest.pli` asks GitHub's API about this repository and reads the reply with the
[JSON built-ins](#json). `tests/http_rest.pli`
tries each part against a small local server, `tests/java/plitest/TestServer.java`.
To read the body of a GET request as a file instead, see **Network files** under
[Supported language](#supported-language).

### JSON

plic has IBM's JSON built-in functions, which write JSON text from PL/I variables and read
it into them. They work on a buffer of UTF-8 text, given as a pointer and a number of bytes,
and return the number of bytes they wrote or read. So a program can build or take apart
text step by step, adding what each call returns to the pointer.

```pli
DCL 1 ORDER,
      2 ID FIXED BIN(31) INIT(1042),
      2 CUSTOMER CHAR(20) VAR INIT('Ada Lovelace'),
      2 ITEMS(2),
        3 SKU CHAR(8) VAR INIT('A-1', 'B-2'),
        3 QTY FIXED BIN(15) INIT(3, 1);
DCL BUF CHAR(1000), N FIXED BIN(31);

N = JSONPUTVALUE(ADDR(BUF), LENGTH(BUF), ORDER);
/* SUBSTR(BUF, 1, N) is now
   {"ID":1042,"CUSTOMER":"Ada Lovelace","ITEMS":[{"SKU":"A-1","QTY":3},{"SKU":"B-2","QTY":1}]} */
N = JSONGETVALUE(ADDR(BUF), N, ORDER);   /* and back */
```

* **Writing.** `JSONPUTVALUE(p, n, x)` writes the value of `x`, and `JSONPUTMEMBER(p, n, x)`
  writes `"name":value`.
  * A structure becomes an object, an array becomes an array (nested, for several
    dimensions), and an array of structures an array of objects.
  * Numbers are written as numbers, a `CHARACTER` value as a string (without the trailing
    blanks of a fixed-length one), a `BIT(1)` as `true` or `false`, and a longer `BIT`
    string as a string of `0` and `1`.
  * With `n` = 0 nothing is written, and the result is the number of bytes needed. If the
    text does not fit in `n` bytes, `ERROR` is raised.
  * `JSONPUTOBJECTSTART`, `JSONPUTOBJECTEND`, `JSONPUTARRAYSTART`, `JSONPUTARRAYEND`,
    `JSONPUTCOLON` and `JSONPUTCOMMA(p, n)` write one character, and return 1.
* **Reading.** `JSONGETVALUE(p, n, x)` reads a value into `x`, and `JSONGETMEMBER(p, n, x)`
  reads `"name":value`, whose name must be that of `x`. Without `x`, they read over the
  value or the member.
  * Names must match the structure's members, in the structure's order, but members can
    be left out. A JSON array can have fewer elements than the PL/I array; the others are
    unchanged, as is an item whose value is `null`.
  * Values are converted as an assignment converts them, so `"12"` can go into a
    `FIXED BIN` and `true` into a `BIT(1)`.
  * The `JSONGET...` functions for the punctuation return the bytes they read (blanks and
    the character), or 0 if the character is not next.
  * Invalid text, or a name that is not in the structure, raises `ERROR`, and `ONSUBCODE`
    gives the index of the byte (from 1).
* `JSONVALID(p, n)` is 0 if the bytes are one JSON value, and otherwise the index of the
  first invalid byte.
* **Names** are written in upper case. The `JSON(CASE(ASIS))` option keeps them as they
  are written in the source, and `JSON(CASE(LOWER))` writes them in lower case. Give it on a
  `*PROCESS` line at the start of the file, or as `--json=asis`. `JSONPUTVALUE` and
  `JSONPUTMEMBER` take the case as an optional fourth argument: `'LOWER'`, `'UPPER'` or
  `'ASIS'`.
  * The `JSONNAME('name')` attribute gives a member any name, such as one with a hyphen.
  * `JSONOMIT` leaves a member out of the written text when it is the null string (or blank)
    or 0.
* **`JSON(SKIP)`** (a plic extension, also `--json=skip`): the `JSONGET` functions read over
  names that are not in the structure, take names in any order, and compare them without
  regard to case. Without it, a REST reply with dozens of fields could not be read into a
  structure that names only the few a program needs.
* The text is UTF-8: `UTF8(s)` gives it from a string, and `ADDRDATA(s)` points to the text
  of a `VARYING` buffer.
* The variable cannot have `COMPLEX`, `WIDECHAR` or `GRAPHIC` items, `UNION`s, unnamed
  members, or non-computational items such as pointers.

`examples/json.pli` shows each part, and runs in the playground too.
`tests/json_ibm.pli` runs the examples of IBM's Language Reference, with the results it
gives. `tests/json_types.pli` and `tests/json_skip.pli` try the other parts.

### XML

`XMLCHAR(x, p, n)`, IBM's built-in, writes structure `x` as XML into the `n` bytes at
`p`, and returns the bytes written:

```pli
dcl 1 order,
      2 orderNr          char(20) init('1729'),
      2 customer,
        3 id     xmlattr fixed bin(31) init(2917),
        3 name   xmlattr char(32) init('jakob'),
        3 partno         fixed bin(31) init(1367),
        3 special xmlomit char(35) init('');
written = xmlchar(order, addr(buffer), stg(buffer));
/* <ORDER><ORDERNR>1729</ORDERNR><CUSTOMER ID='2917' NAME='jakob'><PARTNO>1367</PARTNO></CUSTOMER></ORDER> */
```

* Each item is an element, with its value converted to characters and trimmed. Each
  element of an array is an element of its own.
* `XMLATTR` makes an item an attribute of the structure that contains it, `XMLCONTENT`
  writes it as text without tags, and `XMLOMIT` leaves it out when it is the null string
  (or blank) or 0. `XMLNAME('name')` gives an item any name. An unnamed item (`*`) is left
  out.
* `&`, `<` and `>` are escaped, and quotes too in attributes.
* **If the buffer is too small,** it is filled and the bytes needed are returned, so
  `XMLCHAR(x, p, 0)` gives the size to allocate.
* **Names** are written in upper case. `*PROCESS XML(CASE(ASIS));` keeps them as they
  are written in the source.
* `x` must be a structure (an element, for an array of structures) of computational
  items, without `WIDECHAR` or `GRAPHIC`.
* `XMLSCRUB(p, m, q, n)` copies the `n` bytes of text at `q` into the `m` bytes at `p`,
  escaping `& < > " '`. It gives `&#xD;` for a carriage return, and a blank for other
  control characters. It returns the bytes written, the bytes needed if `p` is
  `SYSNULL()`, or -1 if the buffer is too small.

`tests/xml_ibm.pli` runs IBM's examples, with the results the Language Reference gives.

**Reading XML:** `CALL PLISAXA(e, p, x, n);` parses the `n` bytes of XML at `x`, and
`CALL PLISAXB(e, p, 'file.xml');` parses a file. As the parser reads the document, it
calls the procedures of the event structure `e`. That structure has 24 `ENTRY` members, in
IBM's order: `start_of_document`, `version_information` … `exception`. Each procedure
gets the pointer `p` first, then mostly a pointer to the text of the event inside the
document and its length:

```pli
dcl 1 events static,
      2 e01 limited entry(ptr, ptr, fixed bin(31)) returns(fixed bin(31))
            init(start_of_document),
      ...
call plisaxa(events, addr(state), addrdata(doc), length(doc));

dcl chars char(32767) based;
start_of_element: proc(token, text, len) returns(fixed bin(31));
  dcl token ptr, text ptr, len fixed bin(31);
  put skip list('element ' || substr(text->chars, 1, len));
  return(0);   /* anything else stops the parser */
end;
```

* The events and their arguments are IBM's. `&amp;` and the other four predefined
  references come as a `CHAR(1)`, character references (`&#233;`) as a number, other
  entity references as their name, and the content of an element in pieces between
  them.
* **Errors in the document** call `exception` with IBM's codes. For codes below 100
  (such as 5, end tag does not match), returning 0 continues as IBM's manual describes.
  Codes from 100 on (such as 115, the document ends inside an element) end parsing.
* The text is single-byte (ASCII or Latin-1): the code page argument and the
  encoding declaration are not checked. The parser does not validate against a DTD.
* `tests/sax_ibm.pli` is IBM's example, with the output IBM's Programming Guide gives,
  except for the hex codes, which are ASCII here. `tests/sax_more.pli` shows the other
  events and exceptions.

### Sorting (PLISRTA to PLISRTD)

IBM's interface to DFSORT is here, with the sort done in memory. The records come from
the file SORTIN or from an E15 procedure, and go to the file SORTOUT or to an E35
procedure:

| Call | Records from | Records to |
|---|---|---|
| `CALL PLISRTA(sort, record, storage, rc)` | SORTIN | SORTOUT |
| `CALL PLISRTB(sort, record, storage, rc, e15)` | E15 | SORTOUT |
| `CALL PLISRTC(sort, record, storage, rc, e35)` | SORTIN | E35 |
| `CALL PLISRTD(sort, record, storage, rc, e15, e35)` | E15 | E35 |

```pli
call plisrtd(' SORT FIELDS=(1,10,CH,A,11,4,FI,D) ', ' RECORD TYPE=F,LENGTH=(80) ',
             0, rc, getrec, putrec);
if rc ^= 0 then put skip list('the sort failed');

getrec: proc returns(char(80));          /* E15: gives the records */
  ...
  call pliretc(12);                       /* 12: here is a record; 8: there are no more */
  return(rec);
end;
putrec: proc(r);                          /* E35: takes them, in order */
  dcl r char(*);
  put skip list(r);
  call pliretc(4);                        /* 4: give the next one */
end;
```

* **The sort statement** is `SORT FIELDS=(start,length,format,A|D,...)`, or
  `FIELDS=(start,length,A|D,...),FORMAT=f`, or `FIELDS=COPY`. The formats are:
  * `CH` and `AC`: characters, compared byte by byte.
  * `BI`: unsigned binary.
  * `FI`: signed binary, as `FIXED BIN` is written in records.
  * `PD`: packed decimal (`FIXED DEC`).
  * `ZD`: zoned decimal, with the sign overpunched as `{`, `A`–`I` and `}`, `J`–`R`.
  * `FS` (or `CSF`): digits with a leading sign, as `PIC'S999'` gives.

  `SKIPREC=n` and `STOPAFT=n` are honoured, and the other options (`EQUALS`, `SIZE`,
  ...) are accepted. The sort is always stable, as with `EQUALS`.
* **The record statement** is `RECORD TYPE=F|V[,LENGTH=(n)]`.
  * `F` records are padded with blanks, or cut, to `LENGTH`, or else to the longest
    record.
  * As in DFSORT, a field of a `V` record counts the 4-byte record descriptor word,
    so its data starts at position 5, and `(1,2,BI,A)` sorts by length.
* **The files** are found as other files are: `$DD_SORTIN` and `$DD_SORTOUT`, or else
  `sortin` and `sortout`. A data set prefix (the argument after the procedures)
  replaces `SORT` in those names. `PUTENV('DD_SORTIN=data.txt')` names them from the
  program. Text files hold one record a line; for fixed-length binary records, use
  `$DD_SORTIN=/data.bin,type(fixed),recsize(80),append(n)`.
* **The return code** is 0, or 16 when the sort failed. The reason is written to
  stderr, as DFSORT writes its messages. An E15 that sets 16, or an E35 that sets 16,
  ends the sort with 16. A return code other than 8, 12 and 16 from E15, or 4 and 16
  from E35, raises `ERROR`.
* E15 may end without `RETURN` once it has called `PLIRETC(8)`, as IBM's examples do.
  The return code that the exits set is left as the program's return code, so call
  `PLIRETC` after the sort, as IBM advises.
* A record is a character string. A binary field in it must come from a record file,
  since a `CHARACTER` overlay of a structure does not hold its binary fields here.
* `tests/sort_ibm.pli` runs IBM's four examples, and `tests/sort_more.pli` the formats,
  the options and the failures.

### Mainframe data

By default `plic` holds data the way a workstation program would: characters are
ASCII (Latin-1), `FLOAT` is IEEE, and structures have no padding. Records written by
z/OS programs can be read as they are with these options:

| Option | `*PROCESS` | Effect |
|---|---|---|
| `--map=ibm` | `MAP(IBM)` | Structures are mapped by IBM's rules: `ALIGNED` items (the default for all but strings and pictures) on their halfword, fullword or doubleword, `UNALIGNED` bit strings packed into bits, and arrays of structures interleaved |
| `--ebcdic`, `--ebcdic=CP` | `DEFAULT(EBCDIC)`, `CODEPAGE(CP)` | Characters are held in EBCDIC: code page 037 by default, or 1140, 1047, 500 or 1148 |
| `--hexadec` | `DEFAULT(HEXADEC)` | `FLOAT` values are held in IBM's hexadecimal floating point; `FLOAT BIN(21)` takes 4 bytes |
| `--mainframe` | `MAINFRAME` | All three |

`MAP(IBM)` (and `MAP(PLIC)`, the default) and `MAINFRAME` are `plic`'s own `*PROCESS`
options; IBM's compilers always map structures their way. An option for one of the
three overrides `MAINFRAME`, wherever it is on the line:

```
plic --mainframe -r payroll.pli
*PROCESS MAINFRAME DEFAULT(IEEE);
```

In the IDE, **Run > Mainframe Data** compiles every program as `--mainframe`. The
example `examples/mainframe.pli` writes a file of employee records the way a z/OS
program would, shows the bytes of one, and reads them back.

* **Mapping:** IBM's pairing rules leave as little padding as they can. In
  `DCL 1 S, 2 C CHAR(1), 2 F FIXED BIN(31);`, the structure starts 3 bytes past a
  fullword, so `F` follows `C` at once and `STORAGE(S)` is 5. `STORAGE`, `LOCATION`,
  `BITLOCATION`, record I/O, `BASED` overlays and `ADDR` all follow the map
  (`tests/map_ibm.pli` maps the example structure of IBM's Language Reference).
  `UNION`s, and structures with `REFER` or `WIDECHAR` members, keep `plic`'s own layout.
* **EBCDIC:** characters are EBCDIC bytes wherever bytes are seen: record I/O,
  overlays, `UNSPEC`, `HEX`, `RANK`, `BYTE`, `COLLATE`, `HIGH` and `LOW`, hex constants
  (`'C1'X` is `'A'`), the XML built-ins, and the sort. Comparisons and sorts follow the
  EBCDIC order: lower case before upper case, letters before digits.
  Text in variables is still Unicode, and the console shows it as usual.
* **Files:** `CHARSET(EBCDIC|ASCII|ASIS)`, in the title or `ENVIRONMENT`, says how a
  file's characters are held. A text file is ASCII unless it says `CHARSET(EBCDIC)`
  (an EBCDIC text file in code page 037, or that of `DEFAULT(EBCDIC)`: lines end
  with NL, `'15'X`). Records of bytes (`TYPE(FIXED)`,
  the length prefixes below, `REGIONAL`, `INDEXED`) are as in storage. `TYPE(LLZZ)`
  reads and writes records with a 4-byte RDW (the length, counting the RDW, and two
  zero bytes), as variable-length records come from z/OS. `TYPE(LL)` has a 2-byte
  length that counts itself, `TYPE(VARMS)` a 2-byte big-endian length that does not,
  and `TYPE(VARLS)` the same little-endian. These four also work without the options
  above.
* `DEFAULT(EBCDIC)` and `DEFAULT(HEXADEC)` take effect for the whole program as the
  main procedure was compiled. Collation is EBCDIC even for files of ASCII text,
  which the sort translates.

### The preprocessor

Before compiling, the preprocessor (the PL/I macro facility) runs the `%`
statements and rewrites the source text:

* `%INCLUDE member;`, `%INCLUDE 'path/file.inc';`, `%INCLUDE SYSLIB(member);` and
  several at once separated by commas. `%XINCLUDE` includes a file only once.
* **Where included files are found:** a member `NAME` is looked for as
  `NAME.inc`, `.cpy`, `.mac`, `.pli` or `.pl1`, in lower case or as written, and
  then in any case (`%INCLUDE 'diomod.dcl'` finds `DIOMOD.DCL`). The
  search covers the including file's directory, then the `-I` directories. For
  `SYSLIB(NAME)`, a directory named by the environment variable `DD_SYSLIB` is
  searched first.
* `%DECLARE` (`%DCL`) names `FIXED` or `CHARACTER` preprocessor variables. An
  assignment such as `%N = 5;` sets a value.
* **Replacement:** an active variable's name is replaced by its value everywhere
  in the source text after it, except in strings and comments. The replacement is
  scanned again, so it may contain other active names.
  `%DEACTIVATE N;` stops the replacement, and `%ACTIVATE N;` restarts it.
* `%REPLACE NAME BY value [, NAME BY value]...;` (an IBM and Iron Spring extension) is
  short for `%DECLARE NAME CHARACTER; %NAME = 'value';`: from there on, `NAME` is replaced
  by the value, such as `500`, `'1'B` or `'text'`.
* `%IF cond %THEN unit; [%ELSE unit;]`. A unit is a `%` statement, or a
  `%DO; ... %END;` group that can hold program text.
* `%DO I = a TO b [BY c]; ... %END;` and `%DO WHILE (cond); ... %END;` repeat
  the text inside them.
* `%L: statement` labels a statement, and `%GO TO L;` (or `%GOTO L;`) goes there. The
  label must be in the same statement list as the `%GO TO` or in a list that contains it.
  So a jump can leave a `%DO` group but not go into one. Preprocessor procedures
  can use labels and `GO TO` too.
* Preprocessor procedures, written `%NAME: PROC(A, B) RETURNS(CHAR|FIXED); ...
  %END;`, use `DCL`, assignments, `IF`, `DO` and `RETURN` without `%`. One is
  invoked by its name in the program text, as in `NAME(x, y)`, which is replaced
  by the value it returns. It can also be called in a preprocessor expression.
  Arguments may be left out: `PARMSET(A)` says whether `A` was given.
* `%SELECT [(expr)]; %WHEN (e [, e]...) unit ... [%OTHERWISE unit] %END;` chooses
  one unit, as the `SELECT` statement does. A unit is a `%` statement or a `%DO`
  group. With no subject, each `%WHEN` holds conditions.
* `%ITERATE [label];` goes on to the next time through a `%DO` loop, and
  `%LEAVE [label];` ends it. Without a label, they act on the innermost `%DO` group.
  In a preprocessor procedure, `SELECT`, `ITERATE` and `LEAVE` are written without `%`.
* `%NOTE('message', code)` prints a note. A code of 4 makes it a warning, and 8 or
  more makes it an error.
* **Built-ins:** `LENGTH SUBSTR INDEX TRIM UPPERCASE LOWERCASE COPY REPEAT QUOTE
  MAX MIN ABS MOD COUNTER COMPILETIME COMPILEDATE PARMSET`.
* `%PAGE %SKIP %PRINT %NOPRINT %PUSH %POP` are accepted. They have no effect,
  since there is no listing.

Compile errors and run-time conditions give the line in the file it came from, for
example `at line 7 of emprec.inc`.

### The 48-character set

The first PL/I compilers also took programs punched on keypunches and printed on
printers that had no `> < ¬ | & : ; %`. A program in this 48-character set spells
those operators as words and pairs of characters:

| 48 | 60 | 48 | 60 | 48 | 60 |
|----|----|----|----|----|----|
| `GT` | `>` | `NE` | `¬=` | `NOT` | `¬` |
| `GE` | `>=` | `NG` | `¬>` | `AND` | `&` |
| `LT` | `<` | `NL` | `¬<` | `OR` | `\|` |
| `LE` | `<=` | `CAT` | `\|\|` | `PT` | `->` |
| `..` | `:` | `,.` | `;` | `//` | `%` |

```pli
*PROCESS CHARSET(48);
 OLD.. PROCEDURE OPTIONS(MAIN),.
    DECLARE I FIXED BINARY,.
    DO I = 1 TO 10,.
       IF I GT 3 AND NOT (I = 5) THEN PUT SKIP LIST('I IS ' CAT I),.
    END,.
 END OLD,.
```

A `*PROCESS` line with `CHARSET(48)` (or `CS(48)`, as IBM's PL/I (F) compiler
spelled the option) before the first statement chooses it for that file and the
files it includes; `--charset=48` chooses it for all the sources. As in PL/I (F),
the source is converted before the preprocessor runs. Strings and comments are left
as they are. `,.` followed by a digit stays a comma and a number (`INIT(1,.5)`). The
operator words are reserved, so they cannot be names, and the 60-character symbols
can still be used. `examples/keypunch.pli` is a longer example. Later IBM compilers dropped the 48-character set: Enterprise PL/I
uses `//` for a comment to the end of the line.

```sh
./plic -r main.pli util.pli           # two units, run at once
./plic -c util.pli -o util.jar        # object library
./plic main.pli util.jar -o prog.jar  # link it in
```

An external procedure becomes a class with the procedure's name. The linker records the
units of a program in a generated class, `PLI$Units`, so their `STATIC` and `EXTERNAL`
variables are set up before the main procedure starts.

## How it works

| Stage | File | |
|---|---|---|
| Lexer | `Lexer.java` | case-insensitive; `/* */` comments; `'..'B` bit and `'..'X` hex strings; `¬ ~ ^` all mean NOT; `*PROCESS` lines are skipped; `Charset48.java` converts the 48-character set first |
| Parser | `Parser.java` | recursive descent; keywords are not reserved (`IF = 1;` is an assignment) |
| Resolver | `Resolver.java`, `Builtins.java`, `TypeRules.java` | scopes, implicit declarations, PL/I conversion rules, closure analysis for nested procedures |
| Code generator | `CodeGen.java`, `Code.java`, `ClassFile.java` | writes class files directly (version 49, so no stack-map frames are needed) |
| Runtime | `src/pli/runtime` | stream I/O, conversions, strings, conditions, storage management, tasking; copied into every output jar |

* Every scalar variable lives in a one-element array, a "cell", so arguments are passed by
  reference as PL/I requires. Array elements passed as arguments use copy-in/copy-out.
  Expressions and mismatched types are passed as dummy arguments.
* Nested procedures are lambda-lifted. Each one receives the cells of the enclosing
  variables it uses, directly or through the procedures it calls. Recursion therefore
  sees the right activation.
* A GO TO out of a nested procedure or an ON-unit throws a signal. The procedure that
  owns the label catches it.
* A `CONTROLLED` variable is a stack of generations (`pli.runtime.Ctl`) held in a static
  field. `ALLOCATE` pushes a cell or array, `FREE` pops it, and every reference uses the
  top one.
* A `BASED` allocation is a record (`pli.runtime.Rec`) holding the storage of each
  elementary item of the variable, and a `POINTER` is a reference to it. `P->X` fetches
  item *k* of the record that `P` points to. `ADDR(X)` gives a pointer to `X`'s own
  storage, so a based variable of the same type can overlay it. There is no raw memory,
  so pointer arithmetic and overlaying storage of a *different* type are impossible; the
  latter raises `ERROR`. Using freed storage, or a `NULL` pointer, also raises `ERROR`.
* A task is a Java thread that runs the procedure with its arguments by reference, so
  tasks share variables as PL/I tasks do. Each thread has its own ON-units, starting as
  a copy of its parent's. Each `PUT` statement holds an output lock, so lines from
  different tasks never mix. `WAIT` notices when every running task is waiting for
  events that none of them will complete, and raises `ERROR` instead of hanging.

## Supported language

**Program structure:** `PROCEDURE OPTIONS(MAIN)`, nested and external (top-level)
procedures. `M: PROC(PARM) OPTIONS(MAIN); DCL PARM CHAR(100) VARYING;` gets the
command line (`plic -r m.pli -- a b` gives `'a b'`). Also `RECURSIVE`, `RETURNS(...)`, parameters including `(*)` array bounds and
`CHAR(*)`, `BEGIN` blocks, and labels. A parenthesized argument, as in `CALL P((X))`, is
passed as a dummy (a copy). A source file can have CR LF line ends, and a Ctrl-Z
(`'1A'x`) ends it, as in CP/M and DOS files.

**Data:** `FIXED BINARY(p)`, `FIXED DECIMAL(p,q)` (exact, using BigDecimal), `FLOAT
DECIMAL/BINARY(p)`, `CHARACTER(n) [VARYING | VARYINGZ]`, `WIDECHAR(n)`, `UCHAR(n)`, `GRAPHIC(n)`,
`BIT(n)`, and arrays with any number of
dimensions and bounds `(lo:hi)`. Bounds can be expressions for automatic arrays.
Structures can be nested (`DCL 1 A, 2 B, 3 C ...`) and members can be named with full
or partial qualification. Also supported: `INITIAL` with repetition factors (`(5)0`,
`(*)'1'B`, `(N-1)0` with a constant expression), `STATIC`, `CONTROLLED`, `BASED`, factored declarations `DCL (A,B) FIXED`, the PL/I default
attributes (`FIXED` alone means `FIXED DEC(5)`, and a scale factor means `FIXED`:
`DEC(7,2)` is `FIXED DEC(7,2)`), and implicit declaration (names
starting I–N are `FIXED BIN(15)`, others `FLOAT DEC(6)`, with a warning).

**More declarations and statements:**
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

**Arrays of structures:** `DCL 1 T(10), 2 NAME CHAR(8), 2 POS(3), 3 X FLOAT` gives
members the dimensions of the structures that contain them. You can write the
subscripts after any part of the name: `T(2).POS(3).X`, `T.POS.X(2,3)` and
`X(2,3)` all name the same element. Partial qualification can leave out middle levels,
as in `T.X`. `T(I) = T(J)` assigns a whole element, `T(1).POS = 0` assigns all of its
members, and data lists expand an element into its members. A whole array of
structures can be assigned, but it must be written element by element in a data
list (`(T(I) DO I = 1 TO 10)`).

**LIKE and BY NAME:** `DCL 1 COPY LIKE EMP;` gives `COPY` the members of structure `EMP`,
with their attributes and dimensions. `EMP`'s own dimension and storage class are not
copied, so `DCL 1 TEAM(3) LIKE EMP` and `DCL 1 P BASED(Q) LIKE EMP` work too. The
structure may be declared later in the program. `T = S, BY NAME;` assigns only the
members whose names, relative to the structure, are the same in `T` and `S`, whatever
their order. An expression may hold several structures: `T = A + B, BY NAME;` uses the
names that all three have. A structure without dimensions is copied into every element of
an array of structures.

**DEFINED:** a `DEFINED` item has no storage of its own; it names (part of) another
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

**REFER (self-defining structures):** in a `BASED` structure, `2 TEXT CHAR(N REFER(LEN))`
and `2 VALS(N REFER(COUNT)) FLOAT` take their length and bound from the expression at
`ALLOCATE`. Then `ALLOCATE` stores the value in the member named by `REFER`, which must
be an earlier `FIXED` scalar of the same structure.

**PICTURE:** `PIC '$$$,$$9V.99'`, `PIC 'ZZ9'`, `PIC 'S999'`, `PIC '99/99/9999'`, `PIC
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

**COMPLEX:** `DCL Z COMPLEX FLOAT DEC(16)`, `COMPLEX FIXED DEC(7,2)` and `COMPLEX
FIXED BIN`. Imaginary constants are written `2I`, `1.5E3I`, and `3+4I` is an
expression.
* The operators `+ - * / **` and prefix `-` work on complex values. Mixed real and
  complex operands make a complex result, and `=` and `^=` compare.
* Built-ins: `REAL IMAG CPLX(re, im) COMPLEX CONJG`, and `ABS` (the modulus).
  `SQRT EXP LOG SIN COS TAN SINH COSH TANH` give the principal complex value.
* Assigning a complex value to a real variable takes the real part.
* `PUT LIST` writes `3+4I`, and `GET LIST` reads that form. In `PUT EDIT` a complex
  value takes two format items, one for the real part and one for the imaginary part.

**Types:**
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
    padding unless `--map=ibm` is given: see [mainframe data](#mainframe-data).)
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

**Statements:** assignment, including multiple targets `A, B = 0`, compound forms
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

**Storage management:**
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

**Tasking:**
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

**Operators:** `** prefix+ prefix- ^ * / + - || = ^= < > <= >= ^< ^> & | ^`, with PL/I
precedence. Infix `^` (or `¬`) is exclusive or, with the priority of `|`. Comparisons pad CHAR with blanks and BIT with zeros.
`&`, `|` and `^` on a number or a `CHAR` string first convert it to a bit string, as
`BIT(x)` does, so `A & M` with `A` and `M` `FIXED BIN(16)` works on their 16 bits. (A
decimal constant becomes a short bit string: `'1'B & 1` is `'0'B`, as in IBM PL/I.)

**Stream I/O:**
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

**Files:**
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
    Latin-1 ([mainframe data](#mainframe-data) is EBCDIC and hexadecimal floating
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

**Conditions:** `ENDFILE(f)`, `ZERODIVIDE`, `SUBSCRIPTRANGE` (always checked),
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

**Built-ins:** `ABS MOD REM MAX MIN SIGN SQRT SIN COS TAN ASIN ACOS ATAN SINH COSH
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
  [below](#json).
* **Sorting:** `PLISRTA`, `PLISRTB`, `PLISRTC` and `PLISRTD`, described
  [below](#sorting-plisrta-to-plisrtd).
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

**Structure parameters:** `P: PROC(S); DCL 1 S, 2 X FIXED BIN, 2 Y CHAR(4);` takes a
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

**FETCH and RELEASE:** `DCL PLUGIN ENTRY(...); FETCH PLUGIN;` loads `PLUGIN.jar`, an
object library made with `plic -c plugin.pli -o PLUGIN.jar`, while the program runs.
* `FETCH` looks in the path from `TITLE(...)`, then in the `PLI_FETCH` path, the
  program's directory and the current directory.
* A call of a fetched entry fetches it first if needed.
* `RELEASE PLUGIN;` unloads it, so the next call fetches it again.
* A fetched procedure is not linked into the program.

## Deliberate differences from IBM PL/I

* Storage is kept per item, with no byte layout. So `DEFINED` follows PL/I's rules for
  simple, iSUB and string-overlay defining. Overlays that depend on the byte layout,
  such as a `FIXED BIN` on a `CHAR` string, are rejected. A `DEFINED` item cannot be
  `BASED`, a parameter, or used with `->`, and a structure that is `DEFINED` cannot
  be transmitted by record I/O.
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

## Making a release

1. Set `VERSION` in `src/pli/compiler/Main.java` and commit it.
2. Tag the commit with the same version and push the tag: `git tag v0.2 && git push origin v0.2`.

The `release` workflow builds `plic.jar` and checks that the tag matches `plic --version`.
It then runs the tests, packages the release with `./dist.sh` and publishes it on GitHub.
The `playground` workflow publishes the playground for the same tag.
`./dist.sh` also works locally; it writes the packages to `dist/`.

## License

This project is licensed under the [Apache License 2.0](LICENSE).

Compiled programs contain a copy of the runtime. Your own programs can still use any license
you like. The runtime inside them stays under Apache-2.0, which mainly asks that you include
its license text when you distribute it.
