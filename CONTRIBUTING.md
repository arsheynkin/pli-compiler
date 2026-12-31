# Contributing to plic

Thank you for your interest. Reports of programs that don't compile or run differently
from IBM PL/I are the most useful contributions of all: they show what real code needs.

## Reporting a problem

[Open an issue](https://github.com/arsheynkin/pli-compiler/issues/new/choose) and choose
the form that fits:

* **Bug:** plic crashes, rejects a valid program, or gives a wrong result.
* **Difference from IBM PL/I:** a program behaves differently under plic than under IBM's
  compiler. Check [COMPATIBILITY.md](COMPATIBILITY.md) first: some differences are
  deliberate.
* **Feature request:** a statement, built-in function or option that plic doesn't have.

The smallest program that shows the problem helps most. Cut it down until removing anything
more makes the problem go away. Please include the output of `plic --version` and
`java -version`.

Questions, ideas and programs you've run with plic are welcome in
[Discussions](https://github.com/arsheynkin/pli-compiler/discussions). Issues are for
problems to fix.

Don't post code you may not share. A program from your employer is usually not yours to
publish, so write a small program of your own that shows the same thing.

## Changing plic

[Developing plic](docs/development.md) explains how to build it, run the tests and how the
compiler is organized. In short:

```sh
./build.sh                      # needs only a JDK 17 or later
tests/fetch-libs.sh             # the database jars some tests use
ROSETTA=0 tests/run.sh          # the regression tests
```

Before you start on something large, open an issue to talk about it, so that the work fits
with the rest of plic.

A pull request should:

* **Come with a test.** Add `tests/NAME.pli` and record its expected output in
  `tests/NAME.out` (`tests/run.sh --update` records all of them; check the diff). A test for
  an error message is a program that fails to compile, as in `tests/err_*.pli`.
* **Pass the whole suite** on Linux. The CI also runs it on Windows and macOS.
* **Follow IBM where IBM has a rule.** plic follows IBM Enterprise PL/I for z/OS. Say in
  the pull request which part of IBM's Language Reference or Programming Guide the change
  follows. Where plic differs on purpose, the difference goes in
  [COMPATIBILITY.md](COMPATIBILITY.md).
* **Update the documentation:** the page in [docs/](docs/README.md) that describes the
  feature, and a line under "Unreleased" in [CHANGELOG.md](CHANGELOG.md).
* **Keep plic free of dependencies.** The compiler, runtime and IDE use only the JDK, and
  `plic.jar` must keep working on Java 17. `./build.sh` compiles with `-Xlint:all`: please
  don't add warnings.

Match the style of the code around your change: comments say why, error messages say what
is wrong and, where they can, what to write instead.

## Licensing

plic is licensed under the [Apache License 2.0](LICENSE). By sending a pull request, you
agree that your contribution is licensed under it too (section 5 of the license).

Only send code you wrote yourself, or code whose license allows it to be included under
Apache-2.0; say where such code comes from. Test programs taken from elsewhere need a
compatible license: Rosetta Code's programs, for example, are under the GNU FDL, so they
stay out of the repository (`tests/rosetta/` is git-ignored).
