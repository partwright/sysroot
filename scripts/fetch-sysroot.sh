#!/usr/bin/env bash
# An app copies this file into its own scripts/ unchanged; sysroot's docs/consuming.md says why.
#
# Puts the sysroot library pinned in the app's sysroot.toml into its build:
#   - the Kotlin, as vendor/sysroot for settings.gradle.kts to includeBuild: a clone of the tag,
#     cached once per machine in ~/.cache/sysroot/<tag>/, from a lab checkout up the tree that holds
#     the tag, else from GitHub; with no tag, a link to that checkout, live;
#   - the loader, as <jnilibs>/libldmusl.so: the release's asset, checked against the pin and the
#     release's SHA256SUMS; with the release unreachable and a checkout holding the tag, built from
#     the cached clone (Docker on a Mac) and checked against the same pin; with no tag, built live.
# A stamp beside it, .sysroot-<hash>, names the pin it came from. 77 without git or curl, with the
# release unreachable and nothing to build it from; 1 on a hash mismatch. --force refetches.
set -euo pipefail
cd "$(dirname "$0")/.."

PIN=sysroot.toml
sha256() { if command -v sha256sum >/dev/null; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
# `key = "value"` lines only: the pin's shape, not general TOML.
value() { awk -F'"' -v k="$1" '$0 ~ "^"k" *=" { print $2; exit }' "$PIN"; }
REPO=$(value repo)
TAG=$(value tag)
PINNED=$(value sha256)
JNILIBS=$(value jnilibs)
[[ -n "$REPO" && -n "$JNILIBS" ]] || { echo "fetch-sysroot: $PIN needs repo and jnilibs" >&2; exit 1; }
[[ -z "$TAG" || -n "$PINNED" ]] || { echo "fetch-sysroot: $PIN pins $TAG without its sha256" >&2; exit 1; }
HASH=$(cat "$PIN" "$0" | sha256 | cut -c1-12)
STAMP="$JNILIBS/.sysroot-$HASH"
command -v git >/dev/null || { echo "fetch-sysroot: git not installed"; exit 77; }

# The first repository up the tree holding projects/mobile/sysroot.
checkout() {
    local dir root
    dir="$(dirname "$PWD")"
    while root="$(git -C "$dir" rev-parse --show-toplevel 2>/dev/null)"; do
        [[ -d "$root/projects/mobile/sysroot" ]] && { echo "$root/projects/mobile/sysroot"; return; }
        dir="$(dirname "$root")"
    done
    return 1
}

# A tag is immutable: cloned once per machine, made in a scratch folder and moved into place.
pinned() {
    local cache="$HOME/.cache/sysroot" url="https://github.com/$REPO" source build
    if [[ ! -d "$cache/$TAG/sysroot" ]]; then
        # The checkout wins when it holds the tag, so a release needs no push to be used here.
        if source="$(checkout)" && git -C "$source" rev-parse --quiet --verify "refs/tags/$TAG" >/dev/null; then
            url="file://$source"
        fi
        mkdir -p "$cache"
        build="$(mktemp -d "$cache/.$TAG.XXXXXX")"
        git -c advice.detachedHead=false clone --quiet --branch "$TAG" --depth 1 "$url" "$build/sysroot" ||
            { rm -rf "$build"; echo "fetch-sysroot: cannot clone $TAG from $url"; exit 77; }
        rm -rf "${cache:?}/$TAG"
        mv "$build/sysroot" "$cache/$TAG"
        rm -rf "$build"
    fi
    echo "$cache/$TAG"
}

if [[ -n "$TAG" ]]; then source=$(pinned); else
    source=$(checkout) || { echo "fetch-sysroot: no tag pinned and no checkout up the tree" >&2; exit 1; }
fi
mkdir -p vendor
[[ "$(readlink vendor/sysroot 2>/dev/null)" == "$source" ]] || { rm -rf vendor/sysroot; ln -s "$source" vendor/sysroot; }

[[ -f "$JNILIBS/libldmusl.so" && -f "$STAMP" && "${1:-}" != "--force" ]] && exit 0
mkdir -p "$JNILIBS"
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT

# The release's asset, or 77 when it is out of reach.
released() {
    command -v curl >/dev/null || return 77
    local base="${SYSROOT_RELEASE_URL:-https://github.com/$REPO/releases/download/$TAG}" listed
    curl -fsSL --retry 2 -o "$work/SHA256SUMS" "$base/SHA256SUMS" || return 77
    curl -fsSL --retry 2 -o "$work/libldmusl.so" "$base/libldmusl.so" || return 77
    listed=$(awk '{ n = $2; sub(/^\*/, "", n) } n == "libldmusl.so" { print $1 }' "$work/SHA256SUMS")
    [[ "$listed" == "$(sha256 "$work/libldmusl.so" | cut -d' ' -f1)" ]] ||
        { echo "fetch-sysroot: libldmusl.so does not match the release's SHA256SUMS" >&2; exit 1; }
}

built() {
    local code=0
    "$source/scripts/build-loader.sh" >&2 || code=$?
    (( code == 0 )) || return "$code"
    cp "$source/build/loader/libldmusl.so" "$work/libldmusl.so"
}

if [[ -n "$TAG" ]]; then
    code=0
    released || code=$?
    if (( code == 77 )); then
        echo "fetch-sysroot: $REPO $TAG not reachable; building it from $source" >&2
        code=0
        built || code=$?
    fi
    (( code == 0 )) || exit "$code"
    got=$(sha256 "$work/libldmusl.so" | cut -d' ' -f1)
    [[ "$got" == "$PINNED" ]] || { echo "fetch-sysroot: libldmusl.so hashes to $got; $PIN pins $PINNED" >&2; exit 1; }
else
    built
fi
rm -f "$JNILIBS"/.sysroot-*
install -m 755 "$work/libldmusl.so" "$JNILIBS/libldmusl.so"
touch "$STAMP"
echo "sysroot ${TAG:-live} -> $JNILIBS/libldmusl.so ($(sha256 "$JNILIBS/libldmusl.so" | cut -c1-16))"
