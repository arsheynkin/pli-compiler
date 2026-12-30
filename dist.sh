#!/bin/sh
# Packages a release: dist/plic-VERSION.zip and .tar.gz, plic.jar on its own and SHA256SUMS.
# Run ./build.sh first. The version comes from Main.VERSION.
set -e
cd "$(dirname "$0")"
[ -f plic.jar ] || { echo "plic.jar is missing: run ./build.sh first" >&2; exit 1; }
V=$(sed -n 's/.*static final String VERSION = "\(.*\)";.*/\1/p' src/pli/compiler/Main.java)
[ -n "$V" ] || { echo "cannot find VERSION in Main.java" >&2; exit 1; }
N=plic-$V
rm -rf dist
mkdir -p "dist/$N"
cp plic.jar plic pli-ide plic.cmd pli-ide.cmd install-desktop.sh LICENSE README.md COMPATIBILITY.md CHANGELOG.md CONTRIBUTING.md "dist/$N/"
cp -r icons "dist/$N/icons"
cp -r docs "dist/$N/docs"
cp -rL examples "dist/$N/examples"
rm -f "dist/$N"/examples/*.jar
chmod 755 "dist/$N/plic" "dist/$N/pli-ide" "dist/$N/install-desktop.sh"
(cd dist && tar --owner=0 --group=0 --numeric-owner -czf "$N.tar.gz" "$N" && zip -qr "$N.zip" "$N")
cp plic.jar dist/plic.jar
(cd dist && sha256sum "$N.tar.gz" "$N.zip" plic.jar > SHA256SUMS)
rm -rf "dist/$N"
echo "$V"
