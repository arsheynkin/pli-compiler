#!/bin/sh
# Generates the API documentation from the source comments: build/javadoc/index.html.
# Private members are included, since most of the compiler is package-private.
# Like build.sh, it works with a JDK that has no javadoc launcher (using the jdk.javadoc module).
set -e
cd "$(dirname "$0")"
V=$(sed -n 's/.*static final String VERSION = "\(.*\)";.*/\1/p' src/pli/compiler/Main.java)
rm -rf build/javadoc build/javadoc-src
# a copy of src whose comments javadoc reads as the plain text they are (tools/JavadocSource.java)
java tools/JavadocSource.java src build/javadoc-src
if command -v javadoc >/dev/null 2>&1; then JAVADOC="javadoc"; else JAVADOC="java -m jdk.javadoc/jdk.javadoc.internal.tool.Main"; fi
$JAVADOC -d build/javadoc -sourcepath build/javadoc-src -subpackages pli -private -Xdoclint:none \
    -encoding UTF-8 -docencoding UTF-8 -charset UTF-8 -notimestamp -quiet \
    -windowtitle "plic $V" -doctitle "plic $V: a PL/I compiler for the JVM"
rm -rf build/javadoc-src
echo "built build/javadoc/index.html"
