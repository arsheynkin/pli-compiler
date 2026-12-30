# The IDE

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
  [Calling Java methods](java.md)). It works like `plic -cp`. Add entries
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
  next to the program as `NAME.deps`, so `plic` uses it too (see [linking](compiler.md#external-procedures-and-linking)). An error in a
  dependency can be clicked to open that file at the line.
* **Examples** opens 50 bundled programs (see `examples/`), and **Help ▸ Quick
  Reference** (F1) summarises the language.
* **Help ▸ Built-in Functions** (Shift+F1) describes all 323 built-in functions,
  subroutines and pseudovariables by category, with their arguments and, for about
  150 of them, an example. Type in its search box to find one by name or by what it
  does. With the caret on a built-in's name, Shift+F1 opens its page. **Insert** (or
  Enter, or a double-click) puts a call into the editor.
* **File ▸ Export Runnable Jar** writes a stand-alone `.jar`.
