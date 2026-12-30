# Design

What a consuming app gets, what it keeps, and why the library is cut where it is.

## The parts

- **The loader**, `libldmusl.so`: our musl ([loader.md](loader.md)), one prebuilt file for every
  app, its root written at install. aarch64 only.
- **`:sysroot`**, one Kotlin/JVM module, `ink.partwright:sysroot`, no Android dependency, so its
  tests run on any JDK; commons-compress is its one dependency.
  - `Sysroot`: the tree under a root folder: the loader's copy, `etc/` (resolv.conf, passwd, the
    zone, the library path), `run/`, `dev/shm/`, `bin/sh`, and `environment()`, the variables Alpine's
    programs need. `open`: an app adds PATH entries (`path`), its own CA bundle (`caBundle`) and
    variables over `environment`, and more folders over `prepare`.
  - `PackageInstaller`, `PackageLock`, `AlpineTrust`, `AlpineKeys`: package groups from Alpine's
    mirror, verified and patched ([packages.md](packages.md)). Groups are strings; the app maps its
    own enum of tools onto them.
  - `Fetcher`, `HttpsFetcher`, `VerificationException`: the download seam. `HttpsFetcher` is HTTPS
    only, redirects only to hosts the caller names, resumes a partial file.

- **Containers**, optional: `libldjail.so`, `libtawcroot.so` and `scripts/container.py`, Docker
  images in app storage ([containers.md](containers.md)). No Kotlin for it.

## What stays in the app

targetSdk 28 (since 29 an app may not `execve` or `mmap(PROT_EXEC)` its own data files, SELinux's
`app_data_file`), the lock and its spec, the uid and resolvers passed in, the CA bundle and every
variable that is the app's policy (coderote's proxy, toolchains, GitHub broker), and the UI.

## local-llm's process runner stays out

coderote's `LocalLlm` (start `python3.14 -m local_llm`, supervise, restart with backoff, rotate the
log) is not in this library, and not a second module of it. It versions with local-llm, not with
musl or Alpine: its argv, the state's `config.toml` schema and the `/admin` API change with a
local-llm release, while this library changes with a musl or Alpine branch. In here it would force a
sysroot release for every local-llm change. Its home is a Kotlin module in local-llm's repository,
released beside the server it starts; until that exists, anketa copies coderote's runner. What it
needs from here is only `Sysroot.environment()` and the `python` group's `usr/bin/python3.14`.

## Versions

`gradle/libs.versions.toml` holds exactly coderote's pins (Kotlin 2.5.0, commons-compress 1.28.0,
JUnit 5.11.3, ktlint 12.1.2, detekt 1.23.7) and android-build's convention plugins 0.4.0; the
wrapper is coderote's Gradle 9.9.4. ds-mobile's `versions.py` compares them in `check.sh`. No NDK:
the loader builds with Alpine's gcc in a container or on the phone, never in a consumer's Gradle.
