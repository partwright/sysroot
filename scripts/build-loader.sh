#!/usr/bin/env bash
# Our musl as build/loader/libldmusl.so (native/musl/build.sh, docs/loader.md) and the containers' as
# libldjail.so and libtawcroot.so beside it (native/jail/build.sh, native/trap/build.sh,
# docs/containers.md). On an arm64 Alpine $ALPINE host it runs there; elsewhere in an arm64 Alpine
# container, since only that
# gcc reproduces the pinned bytes (another host's, Ubuntu's, also fortifies test.c against glibc).
# 77 with neither. --force rebuilds. Prints libldmusl.so's sha256 last.
set -euo pipefail
cd "$(dirname "$0")/.."

ALPINE=3.24
MUSL_VERSION=1.2.6-r3
OUT=build/loader
sha256() { if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
# The script is hashed too: a changed flag must rebuild.
NATIVE_HASH=$(cat native/recipe.sh native/musl/* native/jail/* native/trap/* "$0" | sha256 | cut -c1-12)
STAMP="$OUT/.musl-$MUSL_VERSION-$NATIVE_HASH"

if [[ ! -f "$OUT/libldmusl.so" || ! -f "$OUT/libldjail.so" || ! -f "$OUT/libtawcroot.so" || ! -f "$STAMP" || "${1:-}" == "--force" ]]; then
    work=$(mktemp -d)
    trap 'rm -r "$work"' EXIT
    vars=(ALPINE="$ALPINE" MUSL_VERSION="$MUSL_VERSION")
    if [[ "$(uname -sm)" = "Linux aarch64" ]] && grep -qs "^$ALPINE\." /etc/alpine-release &&
        command -v gcc >/dev/null; then
        env "${vars[@]}" NATIVE="$PWD/native" OUT="$work" bash native/musl/build.sh
        env "${vars[@]}" NATIVE="$PWD/native" OUT="$work" bash native/jail/build.sh
        env NATIVE="$PWD/native" OUT="$work" bash native/trap/build.sh
    elif command -v docker >/dev/null && docker info >/dev/null 2>&1; then
        docker run --rm --platform linux/arm64 -v "$work:/out" -v "$PWD/native:/native:ro" \
            -e NATIVE=/native -e OUT=/out "${vars[@]/#/--env=}" "alpine:$ALPINE" sh -euc '
apk add -q bash curl gcc binutils musl-dev make linux-headers patch patchelf grep git
bash /native/musl/build.sh
bash /native/jail/build.sh
bash /native/trap/build.sh'
    else
        echo "build-loader: not an arm64 Alpine $ALPINE host with gcc, and no Docker"
        exit 77
    fi
    mkdir -p "$OUT"
    rm -f "$OUT"/.musl-*
    install -m 755 "$work/libldmusl.so" "$work/libldjail.so" "$work/libtawcroot.so" "$OUT/"
    install -m 644 "$work/COPYRIGHT.musl" "$work/COPYRIGHT.tawcroot" "$OUT/"
    touch "$STAMP"
fi
sha256 "$OUT/libldmusl.so" | cut -d' ' -f1
