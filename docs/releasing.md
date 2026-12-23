# Releasing

1. Bump `version` in `sysroot/build.gradle.kts` and add a dated head to `CHANGELOG.md`.
2. `./check.sh`, then `scripts/build-loader.sh`: its last line is the loader's sha256.
3. Commit, tag `v<version>` locally (consumers in the lab pin it at once), push `main` without the
   tag.
4. Run the `release` workflow (Actions, or `gh workflow run release.yml`): on an arm64 runner it
   gates, builds the loader, tags and publishes `libldmusl.so`, `COPYRIGHT.musl` and `SHA256SUMS`.
5. Compare the release's `SHA256SUMS` with step 2. Equal: done. Different (Alpine's gcc moved
   between the two builds): consumers pin the release's hash, and the local tag is moved to the
   pushed one.
