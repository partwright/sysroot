#!/usr/bin/env bash
# The release's assets, which scripts/release.sh builds for CI to upload (docs/releasing.md): the
# loaders, musl's copyright notice and SHA256SUMS.
# 77 without Docker or an arm64 Alpine host.
set -euo pipefail
cd "$(dirname "$0")"
OUT="${LAB_DIST:-$(git rev-parse --show-toplevel)/dist/$(basename "$PWD")}"
mkdir -p "$OUT"
scripts/build-loader.sh
cp build/loader/libldmusl.so build/loader/libldjail.so build/loader/COPYRIGHT.musl "$OUT/"
(cd "$OUT" && { sha256sum libldmusl.so libldjail.so 2>/dev/null || shasum -a 256 libldmusl.so libldjail.so; } > SHA256SUMS)
echo "built:"
find "$OUT" -type f | sed "s|^$OUT|  dist/$(basename "$PWD")|"
