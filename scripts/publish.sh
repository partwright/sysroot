#!/usr/bin/env bash
# Tags HEAD as v<version> and pushes main with the tag (docs/releasing.md); the release workflow
# gates, builds and uploads once the tag lands.
#   scripts/publish.sh VERSION            refuse unless every check passes, then tag and push
#   scripts/publish.sh --dry-run VERSION  the checks as warnings, then scripts/release.sh here, as
#                                         the workflow runs it; nothing tagged or pushed
# Dry-run assets land in release/v<version>; the loader is reproducible, so its hash is the one
# the release will carry.
set -euo pipefail
cd "$(dirname "$0")/.."
REPO=partwright/sysroot
BRANCH=main

dry=""
[ "${1:-}" = "--dry-run" ] && { dry=1; shift; }
version=${1:?usage: scripts/publish.sh [--dry-run] VERSION}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "publish: $version is not X.Y.Z" >&2; exit 2; }
tag=v$version
for tool in gh git; do
  command -v "$tool" >/dev/null || { echo "publish: $tool not installed" >&2; exit 77; }
done

head=$(git rev-parse HEAD)
problems=()
[ -z "$(git status --porcelain)" ] || problems+=("uncommitted or untracked files")
[ "$(git branch --show-current)" = "$BRANCH" ] || problems+=("not on $BRANCH")
grep -qx "version = \"$version\"" sysroot/build.gradle.kts ||
  problems+=("sysroot/build.gradle.kts is not $version")
grep -q "^## $version - " CHANGELOG.md || problems+=("CHANGELOG.md has no '## $version - <date>' section")
local_tag=$(git rev-parse -q --verify "refs/tags/$tag^{commit}" || true)
[ -z "$local_tag" ] || [ "$local_tag" = "$head" ] || problems+=("local $tag is ${local_tag:0:7}, not HEAD")
origin=$(git remote get-url origin 2>/dev/null || true)
[[ "$origin" == *"github.com"[:/]"$REPO"* ]] || problems+=("origin is '$origin', not $REPO")
listed=$(git ls-remote origin "refs/tags/$tag" 2>/dev/null) || { echo "publish: origin unreachable" >&2; exit 77; }
[ -z "$listed" ] || problems+=("$tag exists on GitHub")
[ -n "$dry" ] || gh auth status >/dev/null 2>&1 || problems+=("gh not logged in")
if [ ${#problems[@]} -gt 0 ]; then
  printf 'publish: %s\n' "${problems[@]}" >&2
  [ -n "$dry" ] || exit 1
  echo "publish: dry run goes on; a real run stops here" >&2
fi

if [ -n "$dry" ]; then
  scripts/release.sh "$version" "release/$tag"
  echo "publish: dry run, nothing tagged or pushed; notes:"
  cat "release/$tag/notes.md"
  exit 0
fi

[ -n "$local_tag" ] || git tag -a "$tag" -m "sysroot $version"
git push --atomic origin "$BRANCH" "refs/tags/$tag"
# The run the tag started; GitHub lists it a few seconds after the push.
run=""
for _ in 1 2 3 4 5 6 7 8 9 10; do
  run=$(gh run list --repo "$REPO" --workflow release.yml --commit "$head" --limit 1 --json url -q '.[0].url' 2>/dev/null || true)
  [ -z "$run" ] || break
  sleep 3
done
echo "publish: pushed $BRANCH and $tag at ${head:0:7}; the release builds at ${run:-https://github.com/$REPO/actions/workflows/release.yml}"
