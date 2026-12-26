#!/bin/sh
# Builds plic.jar: the PL/I compiler, its run-time library and the IDE.
# Works with a JDK that has no javac/jar launchers, using the jdk.compiler and jdk.jartool modules.
set -e
cd "$(dirname "$0")"
rm -rf build
mkdir -p build/classes
if command -v javac >/dev/null 2>&1; then JAVAC="javac"; else JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"; fi
if command -v jar >/dev/null 2>&1; then JAR="jar"; else JAR="java -m jdk.jartool/sun.tools.jar.Main"; fi
$JAVAC -Xlint:all -Xlint:-serial --release 17 -d build/classes $(find src -name '*.java')
mkdir -p build/classes/pli/ide/examples
cp src/pli/ide/examples/* build/classes/pli/ide/examples/
mkdir -p build/classes/pli/include
cp src/pli/include/* build/classes/pli/include/
cp src/pli/ide/reference.txt src/pli/ide/builtins.txt build/classes/pli/ide/
# a new file, renamed over the old one: a running IDE keeps reading the jar it started with
$JAR --create --file plic.new.jar --main-class pli.compiler.Main -C build/classes .
mv -f plic.new.jar plic.jar
echo "built plic.jar"
