#!/usr/bin/env bash
# The container loader (docs/containers.md): the same Alpine musl as musl/build.sh, with jail.c under
# its system calls in place of android.c. test.c runs inside a scratch root on it.
# Run by scripts/build-loader.sh as musl/build.sh is. Env: ALPINE, MUSL_VERSION, NATIVE, OUT.
set -euo pipefail

work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
cd "$work"

. "$NATIVE/recipe.sh"
patch -p1 -s -i "$NATIVE/jail/jail.patch"
cp "$NATIVE/jail/jail.c" "$NATIVE/jail/jail.h" src/internal/
echo "$version" > VERSION
(./configure --prefix=/usr --sysconfdir=/etc --enable-debug > configure.log &&
    make -j"$(nproc)" lib/libc.so > make.log 2>&1) || { tail -c 4000 make.log; exit 1; }
cd ..
built="musl-$version/lib/libc.so"
marker=$(sed -n 's/^#define JAIL_ROOT_MARKER "\(.*\)"$/\1/p' "$NATIVE/jail/jail.h")
[[ $(grep -caF "$marker" "$built") == 1 ]] || { echo "the jail's marker is not in the loader once"; exit 1; }

# A root holding the test and nothing else: no shell, so the test is its own script interpreter.
jail=$work/jail
mkdir -p "$jail/.rt" "$jail/bin" "$jail/etc" "$jail/tmp" "$jail/dev/shm"
cp "$built" "$jail/.rt/ld.so"
at=$(grep -obUaF "$marker" "$jail/.rt/ld.so" | cut -d: -f1)
printf '%s\0' "$jail" | dd of="$jail/.rt/ld.so" bs=1 seek="$at" conv=notrunc status=none
echo "only inside" > "$jail/etc/inside"
gcc -O2 -Wall -Werror -DHOST="\"$jail\"" -o "$jail/bin/t" "$NATIVE/jail/test.c"
printf 'int main(void) { return 0; }\n' > static.c
gcc -static -o "$jail/bin/static" static.c
printf '#!/bin/t  word \n' > "$jail/bin/script"
chmod 755 "$jail/bin/script"
(cd "$jail" && "$jail/.rt/ld.so" --argv0 t -- /bin/t)

strip -o "$OUT/libldjail.so" "$built"
