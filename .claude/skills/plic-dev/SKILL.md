---
name: plic-dev
description: How to work on plic, the PL/I compiler for the JVM in this repository. Use it for any change to the compiler, runtime, IDE, tests or docs; for adding or recording a regression test; for checking that a refactoring leaves the compiler's output unchanged; and for making a release.
---

# Working on plic

plic compiles PL/I to JVM class files. Read `docs/development.md` first: it has the build
and test commands, how the compiler works (the stages, and the parts of the resolver and
the code generator) and how to make a release. This skill adds what that page leaves out.

## Build and test

```sh
./build.sh                  # plic.jar; needs only a JDK 17+; deletes build/ each time
ROSETTA=0 tests/run.sh      # the regression tests, without the Rosetta Code programs
tests/run.sh                # with them, when tests/rosetta/ exists (it is not in git)
```

Run the regression tests after every change to `src/`. Two Rosetta programs
(`Date_format`) print today's date and always differ; every other failure is real.

## Adding a test

A test is `tests/NAME.pli` with its expected output in `tests/NAME.out`. The output is
standard output and standard error together, then a line `[exit N]`. To record one test
(from `tests/`; give it its `.in` file when it has one):

```sh
cd tests
a=$(../plic -r NAME.pli $(cat NAME.args 2>/dev/null) < NAME.in 2>&1; echo "[exit $?]")   # or </dev/null
printf '%s\n' "$a" > NAME.out
```

Read the recorded output before you keep it: it is what the test will require from then
on. `tests/run.sh --update` records every test at once; use it only when many outputs
change on purpose, and check the diff.

A new test changes the test count, which is written in `README.md` and `COMPATIBILITY.md`.
Update both.

## Rules of the repository

- **No windows.** Run programs and tests with `DISPLAY` unset, so that nothing opens a window
  on the developer's screen. The test runner does this itself.
- **`tests/rosetta/` is never committed.** The programs are Rosetta Code's (GNU FDL 1.3).
- **`plic.cmd` has CRLF line ends** in git. Keep them when you edit it.
- **Every change a user can see gets a line in `CHANGELOG.md`**, under `## Unreleased`, in
  `### Added`, `### Changed` or `### Fixed`. Say what now happens, in plain words, and what
  happened before when it was a bug. A release's notes are taken from this file.
- **Docs are in `docs/`**, one page per subject, with `docs/README.md` as the index. Keep the
  README short.
- **Messages** have the form `file:line: error: text` or `file:line: warning: text`. Say what is
  wrong and, when it helps, what to write instead. Use `Resolver.n(count, word)` and
  `Resolver.given(...)` for counts, never "argument(s)".
- **Compiled programs call `pli.runtime.RT` and `RTX` by name.** Don't rename or move a public
  method there: jars built by an earlier plic would stop working. Add new methods instead.
- **The playground runs plic in a browser (CheerpJ)**, where stack traces have no line numbers.
  Code that depends on line numbers at run time must also work with
  `JDK_JAVA_OPTIONS=-Dplic.trackLines=true`.

## Size of files and methods

Keep files and methods small enough to read at once:

- **A file: at most about 800 lines.** One subject per file. When a file would grow past
  that, put the new code in a new class, or split the file first. The resolver and the code
  generator show how: a chain of classes, each adding to the one before (see
  `docs/development.md`).
- **A method: at most about 80 lines.** It does one thing and fits on a screen or two. When it
  grows, move the parts out into methods whose names say what they do, instead of adding
  comments that mark the steps.
- **A `switch` over many cases** (built-ins, statement kinds) may be longer, when each case is
  short and the cases don't share local variables. A case of more than about 20 lines
  becomes a method of its own.

Some files and methods are already larger: `RT`, `RTX`, `Parser`, `Ide`, `PFile`,
`Preprocessor`, `Builtins`, `genBuiltin` and `Builtins.resolve`, among others. Don't make
them larger. Put new code in a new class or method, and split an old one when you are
changing it anyway. Keep a split apart from other changes, in a commit of its own, and
check it as described below. `RT` and `RTX` can gain classes, but their public methods must
stay where they are (see above).

## Checking a refactoring

A change that should not alter what the compiler produces (moving code, renaming, splitting
a class) is checked by comparing its output with the previous compiler's:

1. Build the previous commit in a `git worktree` somewhere outside the repository, and copy its
   `plic` and `plic.jar` away.
2. Compile every program with each compiler: `plic -o X.jar NAME.pli` (plus the compiler
   options from `NAME.args`) for `tests/*.pli`, `examples/*.pli`, `src/pli/ide/examples/*.pli`
   and the Rosetta programs. Unpack the class files, leaving out `META-INF/` and the runtime
   (`pli/runtime`, `pli/db`, `pli/http`). Keep each compiler's messages too.
3. Compare the two trees: the class files and the messages must be the same, byte for byte.
   `macros.pli` always differs, because it puts `COMPILETIME()` into its class. The programs
   that don't compile are the error tests.

The compiler's output is reproducible. If the same compiler gives two different outputs, an
iteration order depends on identity hash codes, for example a `HashMap` keyed by objects
that have no `hashCode`. Use a `LinkedHashMap`, or compare with
`JDK_JAVA_OPTIONS="-XX:+UnlockExperimentalVMOptions -XX:hashCode=2"` for both compilers.

## Releases

`docs/development.md` ("Making a release") has the steps. Before tagging:

- The `## Unreleased` section of `CHANGELOG.md` becomes `## X — YYYY-MM-DD`, and `VERSION` in
  `src/pli/compiler/Main.java` becomes `X`. Both go in one commit, "Version X".
- A `vX` tag runs the `tests`, `release` and `playground` workflows. `release` stops if
  the CHANGELOG has no section for X, or if `plic --version` doesn't match the tag.
- A 0.x version is published as a GitHub pre-release.
- Check with `gh run list` that all three workflows succeed. Then check the release page and
  the playground, which should show the new version.
