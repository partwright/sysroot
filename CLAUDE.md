# sysroot

The Alpine root two lab apps run Linux programs from: our musl loader with its root written at
install, and a Kotlin/JVM installer for Alpine packages through their signed index. Consumers:
coderote and anketa, by `scripts/fetch-sysroot.sh` and `sysroot.toml`. Its own public repository,
ignored by the lab repo, Apache-2.0.

## Commands

- `./check.sh`: versions against the lab's apps, the marker and slot size shared by C and Kotlin,
  ktlint, detekt, JVM tests, then `scripts/build-loader.sh`, which runs each loader's `test.c` on
  it; `--fast` skips the loader. 77 without a JDK, or without Docker or an arm64 Alpine host.
- `uv run scripts/lock.py <spec.toml> <alpine.lock>`: an app's lock.
- `scripts/publish.sh --dry-run X.Y.Z`, then `scripts/publish.sh X.Y.Z`: a release, built by
  `release.yml` on the pushed tag; the dry run's loader sha256 is the release's
  ([docs/releasing.md](docs/releasing.md)).

## Rules

- **Nothing app-specific in here**: no package name, path, host or policy of coderote's or anketa's.
  An app passes its root, uid, resolvers, lock and fetcher, and overrides `Sysroot`'s open members.
- **A change to `native/musl` or `native/recipe.sh` changes the loader's sha256**: consumers' pins
  fail until bumped, so ship it as a release.
- **Public repository**: no owner name, email, tailnet host or private path; the lab's privacy scan
  covers it.
- **Research pending.** Read `.cache/sysroot/research/prior-art.md` and `alternatives.md` before the
  next design decision, put the variants beside the current design for the owner, then delete this
  rule.

## Docs

[design.md](docs/design.md), [loader.md](docs/loader.md), [android.md](docs/android.md),
[packages.md](docs/packages.md), [containers.md](docs/containers.md),
[consuming.md](docs/consuming.md), [releasing.md](docs/releasing.md),
[research/glibc.md](docs/research/glibc.md): Debian images without proot.
