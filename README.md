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
./pli-ide                       # the IDE
```

## What it does

* **PL/I as IBM Enterprise PL/I has it:** structures, arrays, `BASED`, `CONTROLLED` and
  `DEFINED` storage, `PICTURE`, `COMPLEX`, ON-units and conditions, stream and record
  I/O, the preprocessor, tasking, and over 300 built-in functions. See
  [the language](docs/language.md) and the [compatibility notes](COMPATIBILITY.md).
* **An IDE** with a debugger, code completion, a built-in function reference and 50
  example programs ([the IDE](docs/ide.md)).
* **Mainframe data:** IBM's structure mapping, EBCDIC, packed and zoned decimal and
  hexadecimal floating point, so records written by z/OS programs can be read as they
  are ([mainframe data](docs/mainframe.md)).
* **Embedded SQL** (`EXEC SQL`) on any JDBC database, with cursors, dynamic SQL, the
  SQLCA and the SQLDA ([databases](docs/databases.md)).
* **Calling Java:** static and instance methods, Java objects as `HANDLE JAVA`, and PL/I
  procedures as callbacks ([calling Java](docs/java.md)).
* **Libraries:** HTTP for REST services, IBM's JSON and XML built-ins, and IBM's sort
  interface ([libraries](docs/libraries.md)).
* **Separate compilation:** external procedures in several files, object libraries, and
  `FETCH` ([the compiler](docs/compiler.md)).

It is tested by 184 regression tests on Linux, Windows and macOS, and by 256 Rosetta Code
programs.

## Download

Each [release](https://github.com/arsheynkin/pli-compiler/releases) has:
* `plic-VERSION.zip` and `plic-VERSION.tar.gz`: the compiler, the IDE, launchers for
  Linux and macOS (`plic`, `pli-ide`) and Windows (`plic.cmd`, `pli-ide.cmd`), the examples
  and this documentation.
* `plic.jar` on its own: `java -jar plic.jar file.pli` compiles a program, and
  `java -cp plic.jar pli.ide.Ide` starts the IDE.
* `SHA256SUMS`, to check the downloads.

All you need is Java 17 or later. `plic.cmd` is tested on Windows in CI; `pli-ide.cmd`
has not been tested on Windows yet.
On Linux, `./install-desktop.sh` adds the IDE to the desktop's application menu.

What changed in each version is in [CHANGELOG.md](CHANGELOG.md).

## Documentation

| | |
|---|---|
| [The command-line compiler](docs/compiler.md) | options, external procedures and linking, object libraries |
| [The IDE](docs/ide.md) | the editor, running and debugging, projects and dependencies |
| [The playground](docs/playground.md) | PL/I in the browser, and how the page works |
| [The language](docs/language.md) | what plic supports, statement by statement, and its deliberate differences |
| [The preprocessor](docs/preprocessor.md) | `%INCLUDE`, `%DECLARE`, preprocessor procedures, the 48-character set |
| [Mainframe data](docs/mainframe.md) | IBM structure mapping, EBCDIC, hexadecimal floating point, record formats |
| [Databases](docs/databases.md) | the PLIDB library and embedded SQL (`EXEC SQL`) |
| [Calling Java](docs/java.md) | Java methods, objects and callbacks |
| [HTTP, JSON, XML and sorting](docs/libraries.md) | PLIHTTP, the JSON and XML built-ins, PLISRTA to PLISRTD |
| [Compatibility with IBM PL/I](COMPATIBILITY.md) | what differs from IBM Enterprise PL/I for z/OS |
| [Developing plic](docs/development.md) | building, the tests, how the compiler works, making a release |

## Contributing

Reports of programs that plic gets wrong, or that behave differently under IBM PL/I, are
very welcome: see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

This project is licensed under the [Apache License 2.0](LICENSE).

Compiled programs contain a copy of the runtime. Your own programs can still use any license
you like. The runtime inside them stays under Apache-2.0, which mainly asks that you include
its license text when you distribute it.
