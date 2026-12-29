#!/usr/bin/env bash
# The gate: the lab's Android versions agree (ds-mobile's versions.py), shellcheck-free bash syntax of
# the scripts, ktlint, detekt and the JVM tests; then the loaders' build, which runs each one's test.c
# on it. --fast skips the loader. 77 without a JDK 17-21, or for the loader without Docker or an
# arm64 Alpine host.
set -euo pipefail
cd "$(dirname "$0")"

command -v java >/dev/null || [[ -n "${JAVA_HOME:-}" ]] || { echo "no JDK" >&2; exit 77; }
FAST=false
[[ "${1:-}" == "--fast" ]] && FAST=true

LAB=$(git -C "$(pwd -P)/.." rev-parse --show-toplevel 2>/dev/null || true)
VERSIONS="$LAB/projects/design-system/ds-mobile/scripts/versions.py"
if [[ -f "$VERSIONS" ]]; then python3 "$VERSIONS" --app sysroot
else echo "versions: no ds-mobile checkout in the lab, versions not compared"; fi

for s in scripts/*.sh native/recipe.sh native/*/build.sh check.sh dist.sh; do bash -n "$s"; done
python3 -m py_compile scripts/lock.py scripts/container.py
# The marker and the slot's size are one contract between the C and the Kotlin.
grep -q "define ANDROID_ROOT_MARKER \"$(sed -n 's/.*const val MARKER = "\(.*\)"/\1/p' sysroot/src/main/kotlin/ink/partwright/sysroot/RootSlot.kt)\"" \
    native/musl/android.h || { echo "FAIL: RootSlot.MARKER differs from android.h" >&2; exit 1; }
grep -q "define ANDROID_ROOT_MAX $(sed -n 's/.*const val SIZE = \([0-9]*\)/\1/p' sysroot/src/main/kotlin/ink/partwright/sysroot/RootSlot.kt)$" \
    native/musl/android.h || { echo "FAIL: RootSlot.SIZE differs from ANDROID_ROOT_MAX" >&2; exit 1; }

./gradlew ktlintCheck detekt :sysroot:test --console=plain -q
$FAST && { echo "OK (fast)"; exit 0; }
scripts/build-loader.sh
echo "OK"
