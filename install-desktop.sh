#!/bin/sh
# Adds the PL/I IDE to the desktop's application menu (Linux, freedesktop.org menus).
# The menu entry points to this copy of plic: run the script again if you move it.
set -e
here=$(cd "$(dirname "$(readlink -f "$0")")" && pwd)
apps=${XDG_DATA_HOME:-$HOME/.local/share}/applications
mkdir -p "$apps"
cat > "$apps/pli-ide.desktop" <<END
[Desktop Entry]
Version=1.0
Type=Application
Name=PL/I IDE
GenericName=PL/I Development Environment
Comment=Write, compile and run PL/I programs
Exec="$here/pli-ide" %f
Icon=$here/icons/pli-ide.svg
Terminal=false
Categories=Development;IDE;
Keywords=PL/I;PL1;compiler;
StartupNotify=true
StartupWMClass=pli-ide-Ide
END
chmod 755 "$apps/pli-ide.desktop"
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$apps" 2>/dev/null || true
echo "added $apps/pli-ide.desktop"
