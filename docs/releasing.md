# Releasing

Built by CI on a pushed tag. [`release.yml`](../.github/workflows/release.yml) runs on every `v*`
tag on an arm64 Linux runner, where `build-loader.sh` builds in an arm64 Alpine container natively,
as on a Mac, because only Alpine's gcc reproduces the loader: it runs
[`scripts/release.sh`](../scripts/release.sh), which refuses a version `sysroot/build.gradle.kts` or
the CHANGELOG lacks, then `./check.sh` (the loader's build and `test.c` on it) and `dist.sh`, and
`gh release create --verify-tag` uploads `libldmusl.so`, `libldjail.so`, `libtawcroot.so`, their
copyright notices and `SHA256SUMS` with the CHANGELOG section as the notes.
[`scripts/publish.sh`](../scripts/publish.sh) only tags and pushes.

The loader is reproducible (`-ffile-prefix-map`, a pinned Alpine and musl), so
`scripts/publish.sh --dry-run`, which runs the same `release.sh` here (Docker on a Mac), prints the
sha256 the release will carry. A consumer may pin that hash before the release exists; a mismatch
means the build is not reproducible from the tree alone (an Alpine mirror moved a build dependency,
say): fix that, as the next version, before consumers pin.

## Steps

1. Bump `version` in `sysroot/build.gradle.kts` and turn `## Unreleased` in `CHANGELOG.md` into `##
   X.Y.Z - <date>`; commit on `main`.
2. `scripts/publish.sh --dry-run X.Y.Z`: every check as a warning, then `release.sh` into
   `release/vX.Y.Z/`, ending with the loader's sha256 and the notes. Run it: a tag the workflow then
   fails on is public already and never moves.
3. `scripts/publish.sh X.Y.Z`: refuses a dirty tree, another branch than `main`, a version or
   CHANGELOG section the tree lacks, a local tag on another commit, an origin other than
   `partwright/sysroot`, or the tag already on GitHub. It tags HEAD, pushes `main` and the tag
   atomically, and prints the release run to watch.
4. A run that failed outside the tree (a flake, an outage): `gh run rerun`. A cause in the tree: the
   next version. A published tag is never moved or deleted.
5. Consumers pin the tag and `SHA256SUMS`'s hash in their `sysroot.toml`. A tag held only in the lab
   checkout is usable before step 3: `fetch-sysroot.sh` builds it from there and checks the pin.

## Clean-room check

`gh workflow run release.yml -f tag=vX.Y.Z` rebuilds a published tag with that tag's own `check.sh`
and `dist.sh`, and fails unless its binaries hash to the release's `SHA256SUMS`; it uploads nothing.
v0.1.0 was uploaded from a workstation, so this is how it is checked.
