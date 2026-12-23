# Releasing

Built here and uploaded with `gh`, not by CI: the loader is reproducible (`-ffile-prefix-map`, a
pinned Alpine and musl), so a workstation's build is the release, and a runner's cold Gradle and
Docker cache cost minutes for nothing. CI rebuilds afterwards as a clean-room check.

1. Bump `version` in `sysroot/build.gradle.kts` and add a dated head to `CHANGELOG.md`.
2. `./check.sh` (Docker running on a Mac): the gate, the loader's build and `test.c` on it.
3. `LAB_DIST=$PWD/release ./dist.sh`: `libldmusl.so`, `COPYRIGHT.musl` and `SHA256SUMS` in
   `release/`.
4. Commit, `git tag v<version>`, `git push origin main v<version>`.
5. `gh release create v<version> --title v<version> --notes-file CHANGELOG.md release/*`.
6. `gh workflow run release.yml -f tag=v<version>`: an arm64 runner checks out the tag, gates and
   fails unless its loader hashes to the release's `SHA256SUMS`. A failure means the build is not
   reproducible from the tag alone (an Alpine mirror moved a build dependency, say): fix that before
   consumers pin.
7. Consumers pin the tag and `SHA256SUMS`'s hash in their `sysroot.toml`. A tag held only in the lab
   checkout is usable before step 4: `fetch-sysroot.sh` builds it from there and checks the pin.
