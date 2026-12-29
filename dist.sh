#!/usr/bin/env bash
# The release's assets, which scripts/release.sh builds for CI to upload (docs/releasing.md): the
# loaders, tawcroot, the copyright notices of musl and tawcroot, and SHA256SUMS.
# 77 without Docker or an arm64 Alpine host.
set -euo pipefail
cd "$(dirname "$0")"
OUT="${LAB_DIST:-$(git rev-parse --show-toplevel)/dist/$(basename "$PWD")}"
mkdir -p "$OUT"
scripts/build-loader.sh
BINARIES=(libldmusl.so libldjail.so libtawcroot.so)
(cd build/loader && cp "${BINARIES[@]}" COPYRIGHT.musl COPYRIGHT.tawcroot "$OUT/")
(cd "$OUT" && { sha256sum "${BINARIES[@]}" 2>/dev/null || shasum -a 256 "${BINARIES[@]}"; } > SHA256SUMS)
echo "built:"
find "$OUT" -type f | sed "s|^$OUT|  dist/$(basename "$PWD")|"
