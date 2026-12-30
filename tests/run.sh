#!/bin/sh
# Regression tests: compiles and runs each tests/*.pli, comparing stdout+stderr+exit code
# with tests/NAME.out, then the Rosetta Code programs in tests/rosetta (ROSETTA=0 skips them).
# Use "tests/run.sh --update" to record new expected output.
#   NAME.in    standard input for the program (default: none)
#   NAME.args  more compiler arguments, e.g. other source files or -L lib
#   NAME.needs files the test needs that are not in git (tests/fetch-libs.sh gets them); without
#              them the test is skipped
# Files the programs create should be named *.tmp; they are removed after each test.
cd "$(dirname "$0")"
# no test may open a window (calculator_example reads its keys from SYSIN when there is no display)
unset DISPLAY WAYLAND_DISPLAY
# PLIC=... runs the tests with another launcher. By default, Java is told there is no display (on
# Windows and macOS there always is one)
PLIC="${PLIC:-java -Djava.awt.headless=true -jar ../plic.jar}"
pass=0; fail=0; skip=0
# a test that hangs fails after 2 minutes (where there is a timeout command: not on macOS)
LIMIT=""
command -v timeout >/dev/null 2>&1 && LIMIT="timeout 120"
# the Java classes that tests call through OPTIONS(JAVA) (javacall.args: -cp java)
if command -v javac >/dev/null 2>&1; then javac -cp ../plic.jar -d java java/*/*.java
else java -m jdk.compiler/com.sun.tools.javac.Main -cp ../plic.jar -d java java/*/*.java; fi || exit 2
for src in *.pli; do
    name=${src%.pli}
    if [ -f "$name.needs" ]; then
        missing=""
        for f in $(cat "$name.needs"); do [ -e "$f" ] || missing="$missing $f"; done
        if [ -n "$missing" ]; then
            skip=$((skip + 1))
            echo "SKIP: $name (needs$missing: run tests/fetch-libs.sh)"
            continue
        fi
    fi
    input=/dev/null
    [ -f "$name.in" ] && input="$name.in"
    extra=""
    [ -f "$name.args" ] && extra=$(cat "$name.args")
    # a class path is written with ':' in NAME.args; Windows separates its parts with ';'
    case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) extra=$(printf '%s' "$extra" | sed 's/:/;/g') ;; esac
    # shellcheck disable=SC2086
    actual=$($LIMIT $PLIC -r "$src" $extra < "$input" 2>&1; echo "[exit $?]")
    rm -f ./*.tmp
    if [ "$1" = "--update" ]; then
        printf '%s\n' "$actual" > "$name.out"
        echo "recorded $name"
        continue
    fi
    if [ "$actual" = "$(cat "$name.out" 2>/dev/null)" ]; then
        pass=$((pass + 1))
    else
        fail=$((fail + 1))
        echo "FAIL: $name"
        printf '%s\n' "$actual" | diff "$name.out" - | head -20
    fi
done
[ "$1" = "--update" ] && exit 0

# a stand-alone jar must run with only the run-time library it carries
tmp=$(mktemp -d)
for prog in hello tasks linkedlist; do
    if $PLIC -o "$tmp/$prog.jar" "$prog.pli" 2>/dev/null \
        && [ "$(cd "$tmp" && java -jar "$prog.jar" 2>&1; echo "[exit $?]")" = "$(cat "$prog.out")" ]; then
        pass=$((pass + 1))
    else
        fail=$((fail + 1))
        echo "FAIL: java -jar $prog.jar"
    fi
done

# FETCH: a procedure compiled on its own (plic -c) is loaded when the program runs
if $PLIC -c -o "$tmp/PLUGIN.jar" lib/plugin.pli 2>/dev/null && $PLIC -o "$tmp/fetchmain.jar" lib/fetchmain.pli 2>/dev/null \
    && [ "$(cd "$tmp" && java -jar fetchmain.jar 2>&1; echo "[exit $?]")" = "$(cat lib/fetchmain.expected)" ]; then
    pass=$((pass + 1))
else
    fail=$((fail + 1))
    echo "FAIL: FETCH"
fi
rm -rf "$tmp"

echo "$pass passed, $fail failed$([ $skip -gt 0 ] && echo ", $skip skipped")"
ok=$fail

# the Rosetta Code programs, if this copy has them (they are not in git): skip with ROSETTA=0
if [ -x rosetta/run.sh ] && [ "${ROSETTA:-1}" != 0 ]; then
    rosetta/run.sh || ok=1
fi
[ $ok -eq 0 ]
