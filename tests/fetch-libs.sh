#!/bin/sh
# Downloads the jars some tests need (NAME.needs lists them) into tests/lib; they are not in git.
# Without them, tests/run.sh skips those tests.
cd "$(dirname "$0")"
set -e
# the SHA-1 of a file (macOS has shasum, not sha1sum)
sha1() { if command -v sha1sum >/dev/null 2>&1; then sha1sum "$1"; else shasum -a 1 "$1"; fi | cut -d' ' -f1; }
fetch() { # fetch FILE URL SHA1
    if [ -f "$1" ] && [ "$(sha1 "$1")" = "$3" ]; then return; fi
    curl -sfL -o "$1.part" "$2"
    if [ "$(sha1 "$1.part")" != "$3" ]; then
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
# Apache Derby, a database written in Java with stored procedures (tests/sql_derby.pli)
fetch lib/derby.jar https://repo1.maven.org/maven2/org/apache/derby/derby/10.16.1.1/derby-10.16.1.1.jar \
    f9ca2054b3e33ec3f3f19df4a7490352d82de54a
fetch lib/derbyshared.jar https://repo1.maven.org/maven2/org/apache/derby/derbyshared/10.16.1.1/derbyshared-10.16.1.1.jar \
    77a3ec6b9791c7c29c76148c5d56fc1f3f12d638
