#!/usr/bin/env bash
# Alpine's musl recipe by hand (native/recipe.sh), so it needs no abuild, apk or root, then our patch.
# test.c runs on a copy whose root slot names a scratch root (docs/loader.md).
# Run by scripts/build-loader.sh, on an arm64 Alpine host or in an Alpine container; arm64 gcc, GNU
# grep and patchelf on PATH. Env: ALPINE, MUSL_VERSION, NATIVE, OUT.
set -euo pipefail

work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
cd "$work"

. "$NATIVE/recipe.sh"
patch -p1 -s -i "$NATIVE/musl/android.patch"
cp "$NATIVE/musl/android.c" src/process/
echo "$version" > VERSION
cd ..

cp "$NATIVE/musl/android.h" "musl-$version/src/internal/android.h"
(cd "musl-$version" && ./configure --prefix=/usr --sysconfdir=/etc --enable-debug > configure.log &&
    make -j"$(nproc)" > make.log 2>&1) || { tail -c 4000 "musl-$version/make.log"; exit 1; }
built="musl-$version/lib/libc.so"
marker=$(sed -n 's/^#define ANDROID_ROOT_MARKER "\(.*\)"$/\1/p' "$NATIVE/musl/android.h")
[[ $(grep -caF "$marker" "$built") == 1 ]] || { echo "the root slot's marker is not in the loader once"; exit 1; }
troot=$work/troot

# The test's own root: our loader, a resolv.conf, a passwd, a /dev/shm, and an unpatched dynamic shell that only our
# loader starts, as the phone's tools are. busybox would not do: the app's seccomp kills it.
mkdir -p "$troot/lib" "$troot/etc" "$troot/bin" "$troot/missing" "$troot/dev/shm" t
cp "$built" "$troot/lib/ld-musl-aarch64.so.1"
# What the app's RootSlot does at install: the root over the marker, NUL-terminated.
at=$(grep -obUaF "$marker" "$troot/lib/ld-musl-aarch64.so.1" | cut -d: -f1)
printf '%s\0' "$troot" | dd of="$troot/lib/ld-musl-aarch64.so.1" bs=1 seek="$at" conv=notrunc status=none
bash=$(command -v bash)
cp "$bash" "$troot/bin/sh"
patchelf --set-interpreter /lib/ld-musl-aarch64.so.1 "$troot/bin/sh"
prefix=${bash%/bin/bash}
prefix=${prefix%/usr}
printf '%s\n' "$prefix/lib" "$prefix/usr/lib" > "$troot/etc/ld-musl-aarch64.path"
echo "nameserver 192.0.2.1" > "$troot/etc/resolv.conf"
echo "u0_a4242:x:4242:4242::/tools-home:/bin/sh" > "$troot/etc/passwd"
# /usr and /var are the sysroot's: the shell's libraries stay reachable, the probe exists only here.
ln -s "$prefix/usr" "$troot/usr"
mkdir -p "$troot/var/probe"
echo probe > "$troot/var/probe/data"
cd t
printf "#!/bin/sh\n[ -n \"\$QUIET\" ] || (IFS=\"|\"; echo \"\$*\")\n" > "$troot/missing/interp"
printf "#!/missing/interp  -e \n" > script.sh
printf "#!/bin/sh\nreadlink /proc/\$\$/exe\n" > sh.sh
printf "#!/missing/absent\n" > nowhere.sh
echo plain > plain
chmod 755 "$troot/missing/interp" script.sh sh.sh nowhere.sh
gcc -O2 -Wall -Werror -DROOT="\"$troot\"" -o t "$NATIVE/musl/test.c"
"$troot/lib/ld-musl-aarch64.so.1" ./t
cd ..

# As abuild packages it: stripped.
strip -o "$OUT/libldmusl.so" "$built"
# musl's MIT notice travels with every binary built from it.
cp "musl-$version/COPYRIGHT" "$OUT/COPYRIGHT.musl"
