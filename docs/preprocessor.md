# The preprocessor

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

## The 48-character set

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
