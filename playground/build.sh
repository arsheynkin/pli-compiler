#!/bin/sh
# Builds the browser playground into build/playground (or the folder given as $1):
# the page, plic.jar, playground.jar (the launcher) and the examples that work there.
# Run ./build.sh first. Serve the folder over HTTP with range requests (CheerpJ needs them).
set -e
cd "$(dirname "$0")/.."
[ -f plic.jar ] || { echo "plic.jar is missing: run ./build.sh first" >&2; exit 1; }
OUT=${1:-build/playground}
if command -v javac >/dev/null 2>&1; then JAVAC="javac"; else JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"; fi
if command -v jar >/dev/null 2>&1; then JAR="jar"; else JAR="java -m jdk.jartool/sun.tools.jar.Main"; fi
V=$(sed -n 's/.*static final String VERSION = "\(.*\)";.*/\1/p' src/pli/compiler/Main.java)

rm -rf "$OUT" build/playground-classes
mkdir -p "$OUT/examples" build/playground-classes
$JAVAC -Xlint:all --release 17 -d build/playground-classes playground/java/pli/playground/*.java
$JAR --create --file "$OUT/playground.jar" -C build/playground-classes .
cp plic.jar "$OUT/plic.jar"
cp playground/index.html playground/runner.html playground/playground.css playground/playground.js "$OUT/"
cp icons/pli-ide.svg "$OUT/icon.svg"

# Examples that need what a browser page cannot give: Java classes beyond the JDK, a
# window, a database driver, network connections (network.pli, rest.pli). parallel.pli is left out because its
# four CPU-bound tasks take about a minute here.
SKIP="network.pli rest.pli javacall.pli javaptr.pli calculator.pli database.pli embeddedsql.pli dynsql.pli parallel.pli"
{
  printf '{"version": "%s", "examples": [' "$V"
  sep=""
  grep -v '^#' examples/index.txt | while IFS='|' read -r file category title; do
    file=$(echo "$file" | xargs); category=$(echo "$category" | xargs); title=$(echo "$title" | sed 's/^ *//; s/ *$//')
    [ -n "$file" ] || continue
    case " $SKIP " in *" $file "*) continue ;; esac
    cp "examples/$file" "$OUT/examples/$file"
    printf '%s\n  {"file": "%s", "category": "%s", "title": "%s"}' "$sep" "$file" "$category" \
      "$(printf '%s' "$title" | sed 's/\\/\\\\/g; s/"/\\"/g')"
    sep=","
  done
  printf '\n]}\n'
} > "$OUT/examples.json"
echo "built $OUT (plic $V, $(grep -c '"file"' "$OUT/examples.json") examples)"
