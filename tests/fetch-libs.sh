#!/bin/sh
# Downloads the jars some tests need (NAME.needs lists them) into tests/lib; they are not in git.
# Without them, tests/run.sh skips those tests.
cd "$(dirname "$0")"
set -e
fetch() { # fetch FILE URL SHA1
    if [ -f "$1" ] && [ "$(sha1sum "$1" | cut -d' ' -f1)" = "$3" ]; then return; fi
    curl -sfL -o "$1.part" "$2"
    if [ "$(sha1sum "$1.part" | cut -d' ' -f1)" != "$3" ]; then
        rm -f "$1.part"
        echo "fetch-libs: $1 from $2 does not have the expected SHA-1" >&2
        exit 1
    fi
    mv "$1.part" "$1"
    echo "fetched $1"
}
# H2, a database written in Java (tests/db_h2.pli uses it through JDBC)
fetch lib/h2.jar https://repo1.maven.org/maven2/com/h2database/h2/2.6.260/h2-2.6.260.jar \
    3fa96403ae12b5a62ab2b1b97b5e0a0630f9822a
