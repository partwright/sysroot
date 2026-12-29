#!/usr/bin/env bash
# The container engine for images not built on musl (docs/containers.md): tawcroot at a pinned commit
# with tawcroot.patch. The jail's test.c runs inside a scratch root on it, linked statically.
# Run by scripts/build-loader.sh as musl/build.sh is. Env: NATIVE, OUT.
set -euo pipefail

COMMIT=dbbb0028b95c229b61c32f65f5d3138e68b210e1
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
cd "$work"

# By commit, whose hash covers the content.
git init -q tawc
cd tawc
git fetch -q --depth 1 https://github.com/wmww/tawc "$COMMIT"
git -c advice.detachedHead=false checkout -q FETCH_HEAD
[[ $(git rev-parse HEAD) == "$COMMIT" ]] || { echo "tawcroot is not at $COMMIT"; exit 1; }
patch -p1 -s -i "$NATIVE/trap/tawcroot.patch"
make -s -j"$(nproc)" -C tawcroot ABI=aarch64 CC=gcc READELF=readelf STRIP=strip OUT="$work/built" \
    EXTRA_CFLAGS="-include $NATIVE/trap/musl_stat.h -ffile-prefix-map=$work=/build" tawcroot
engine="$work/built/libtawcroot.so"

root=$work/box/rootfs
mkdir -p "$root/bin" "$root/etc" "$root/tmp" "$root/dev/shm" "$root/proc"
echo "only inside" > "$root/etc/inside"
gcc -static -O2 -Wall -Werror -DTRAP -o "$root/bin/t" "$NATIVE/jail/test.c"
printf 'int main(void) { return 0; }\n' > "$work/static.c"
gcc -static -o "$root/bin/static" "$work/static.c"
printf '#!/bin/t  word \n' > "$root/bin/script"
chmod 755 "$root/bin/script"
(cd "$root" && "$engine" -r "$root" -b /proc:/proc -- /bin/t)

install -m 755 "$engine" "$OUT/libtawcroot.so"
install -m 644 LICENSE.MIT "$OUT/COPYRIGHT.tawcroot"
