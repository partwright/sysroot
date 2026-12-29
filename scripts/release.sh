#!/usr/bin/env bash
# The release assets of the tree this script sits in (docs/releasing.md): refuses a version the
# Gradle build or the CHANGELOG lacks, runs the gate, then dist.sh; the binaries, copyright notices,
# SHA256SUMS and the CHANGELOG's section as notes.md in OUT. Run by the release workflow on a
# pushed tag and by `scripts/publish.sh --dry-run`, so both build alike.
#   scripts/release.sh VERSION OUT
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:?usage: scripts/release.sh VERSION OUT}
out=${2:?usage: scripts/release.sh VERSION OUT}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "release: $version is not X.Y.Z" >&2; exit 2; }

problems=()
grep -qx "version = \"$version\"" sysroot/build.gradle.kts ||
  problems+=("sysroot/build.gradle.kts is not $version")
notes=$(awk -v v="$version" '
  index($0, "## " v " - ") == 1 { on = 1; next }
  on && /^## / { exit }
  on && (seen || NF) { seen = 1; print }' CHANGELOG.md)
[ -n "$notes" ] || problems+=("CHANGELOG.md has no '## $version - <date>' section")
if [ ${#problems[@]} -gt 0 ]; then
  printf 'release: %s\n' "${problems[@]}" >&2
  exit 1
fi

rm -rf "$out" && mkdir -p "$out"
out=$(cd "$out" && pwd -P)
./check.sh
LAB_DIST=$out ./dist.sh
sha=$(awk '$2 == "libldmusl.so" { print $1 }' "$out/SHA256SUMS")
printf '%s\n\nlibldmusl.so sha256 `%s`, the hash a consumer pins in sysroot.toml.\n' "$notes" "$sha" \
  >"$out/notes.md"
echo "release: built $version from $(git rev-parse --short HEAD); libldmusl.so $sha"
