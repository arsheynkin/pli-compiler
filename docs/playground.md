# The playground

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
