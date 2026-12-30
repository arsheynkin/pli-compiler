# Calling Java methods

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

## Java objects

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
then `Connection`, `PreparedStatement` and `ResultSet` methods. The [PLIDB](databases.md#databases-plidb) library is still the
shorter way to use a database.

## Callbacks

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
