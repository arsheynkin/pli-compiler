# Developing plic

## Building and testing

```sh
./build.sh                      # builds plic.jar (needs only a JDK 17+)
tests/fetch-libs.sh             # the jars some tests need (H2, Derby); without them those tests are skipped
tests/run.sh                    # regression tests
ROSETTA=0 tests/run.sh          # the same, without the Rosetta Code programs
./javadoc.sh                    # the API documentation from the source comments: build/javadoc/index.html
```

The API documentation of the latest release is published with the playground:
[arsheynkin.github.io/pli-compiler/api](https://arsheynkin.github.io/pli-compiler/api/).

Each `tests/NAME.pli` is compiled and run, and its output, messages and exit code are compared with
`tests/NAME.out`. `tests/run.sh --update` records new expected output. The comments at the top of
`tests/run.sh` list the other files a test can have (`NAME.in`, `NAME.args`, `NAME.needs`).
The `tests` workflow runs the suite on Linux (JDK 17 and 21), Windows and macOS.

A local copy may also have `tests/rosetta/`: Rosetta Code programs with the output this
compiler gave for them, checked by `tests/rosetta/run.sh` (`--update` records new output).
It is listed in `.gitignore` and is not committed, because the programs are Rosetta
Code's (GNU FDL 1.3).

## How it works

| Stage | File | |
|---|---|---|
| Lexer | `Lexer.java` | case-insensitive; `/* */` comments; `'..'B` bit and `'..'X` hex strings; `¬ ~ ^` all mean NOT; `*PROCESS` lines are skipped; `Charset48.java` converts the 48-character set first |
| Parser | `Parser.java` | recursive descent; keywords are not reserved (`IF = 1;` is an assignment) |
| Resolver | `Resolver.java`, `Resolve*.java`, `ResolverBase.java`, `Builtins.java`, `TypeRules.java` | scopes, implicit declarations, PL/I conversion rules, closure analysis for nested procedures; see below |
| Code generator | `CodeGen.java`, `Gen*.java`, `MethodGen.java`, `AppendLoops.java`, `Code.java`, `ClassFile.java` | writes class files directly (version 49, so no stack-map frames are needed); see below |
| Runtime | `src/pli/runtime` | stream I/O, conversions, strings, conditions, storage management, tasking; copied into every output jar |

The resolver and the code generator are each in parts: a chain of classes, each adding
to the one before. The resolver's, from the first:

| Class | Resolves |
|---|---|
| `ResolverBase` | the resolver's state; the linkage of external procedures (imports and exports) |
| `ResolveDecls`, `ResolveDeclItems`, `ResolveTypes` | declarations, the first pass: blocks, `LIKE`, `DEFINE`, `DEFAULT`, items, `UNION` layouts, `GENERIC`, `ENTRY` |
| `ResolveStmts` | statements, the second pass |
| `ResolveArrays` | array expressions |
| `ResolveStorageStmts` | storage and tasking statements |
| `ResolveExprs` | expressions: types, literals, operators |
| `ResolveRefs` | references: names, qualifiers, subscripts, `DEFINED` |
| `ResolveCalls` | calls of Java methods and procedures |
| `Resolver` | the driver (`run`) and which variables nested procedures use |

In the code generator, `CodeGen` makes a program's class: its fields, the `main` method
and the static initializer. Each JVM method (a procedure, an ENTRY point of one, or an
ON-unit) is made by a `MethodGen`, the last class of the code generator's chain:

| Class | Generates |
|---|---|
| `GenBase` | the state for one method, storage of variables, byte layouts of overlays, temporaries, conversions |
| `GenExpr` | expressions: operators, comparisons, references |
| `GenCalls` | calls of procedures, `ENTRY` variables, Java methods and fetched procedures |
| `GenBuiltinCases`, `GenBuiltins` | built-in functions and pseudovariables |
| `GenBlocks` | block entry, ON-units and GO TO handlers, creating and initializing variables, `ALLOCATE`, `FREE` |
| `GenStatements` | assignments and most statements |
| `GenControl` | `IF`, `DO`, `SELECT`, `LEAVE`, `RETURN` |
| `GenStreamIO` | `PUT` and `GET` |
| `MethodGen` | the method itself: procedure entry, ENTRY points, ON-units |

A part may call a method of a later part through the abstract declarations at the top of
`GenBase` (the resolver's are in `ResolverBase`): when a new method is called from an
earlier part, javac asks for one.
`AppendLoops` finds the loops that build a string with `S = S || x`, which the code
generator keeps in a `StringBuilder` while they run.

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

## Making a release

1. In `CHANGELOG.md`, rename the `## Unreleased` section to the version and the date:
   `## 0.9 — 2027-01-05`.
2. Set `VERSION` in `src/pli/compiler/Main.java` to the same version, and commit both.
3. Tag the commit with the version and push the tag: `git tag v0.9 && git push origin main v0.9`.

The `release` workflow builds `plic.jar` and checks that the tag matches `plic --version`.
It takes the release notes from the version's section of `CHANGELOG.md`, and stops if there
is none. It then runs the tests, packages the release with `./dist.sh` and publishes it on GitHub.
The `playground` workflow publishes the playground and the API documentation for the same tag.
`./dist.sh` also works locally; it writes the packages to `dist/`.
