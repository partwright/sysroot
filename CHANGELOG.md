# sysroot

## 0.1.9 - 2026-12-30

The loader is the same bytes.

- `Sysroot.environment()` sets `TZ` to a file with the device's zone, so programs that take no POSIX
  rule, Bun and static Go among them, show local time without `tzdata`
  ([docs/android.md](docs/android.md)). An app that set `TZ` itself drops it.

## 0.1.8 - 2026-12-29

The loader is the same bytes. Nothing changes for an app that does not ask for it.

- `scripts/container.py` runs images not built on musl, Debian's and Ubuntu's among them, on a
  second engine, `libtawcroot.so`: [tawcroot](https://github.com/wmww/tawc) (MIT) at a pinned commit
  with `accept` answered on arm64 ([docs/containers.md](docs/containers.md)).
- A container gets the host's CA bundle when `SSL_CERT_FILE`, `CURL_CA_BUNDLE` or `GIT_SSL_CAINFO`
  names one.

## 0.1.7 - 2026-12-29

The loader is the same bytes. Nothing changes for an app that does not ask for it.

- `scripts/container.py` and a second loader, `libldjail.so`: Alpine-based Docker images run in app
  storage with no root, VM or tracer. It maps paths and does not isolate
  ([docs/containers.md](docs/containers.md)).

## 0.1.6 - 2026-12-29

The loader is the same bytes. Nothing changes for an app that does not ask for it.

- `Sysroot(patchFolders = ...)` and `patchPrograms()`: programs installed by hand, a Rust toolchain
  say, get our loader as their interpreter, so static programs can start them: rustup's proxies,
  cargo's build scripts, Go's execs. Off unless an app names folders.

## 0.1.5 - 2026-12-24

A new loader: bump the tag and its sha256.

- Paths under `/usr`, `/var`, `/opt`, `/home`, `/srv`, `/run`, `/root` and `/media` open, stat and
  `chdir` into the sysroot, so a package's compiled-in data folder is found: figlet, fortune and
  nethack run as packaged.
- `setuid`, `setgid`, their `re` and `res` forms, `setgroups`, `setfsuid` and `setfsgid` answer
  without the syscall Android's filter traps; a program that drops privileges no longer dies of
  SIGSYS.

## 0.1.4 - 2026-12-23

A new loader: bump the tag and its sha256.

- `link` and `linkat` of a socket rename it where SELinux refuses the hard link, so ssh's
  `ControlMaster` works in app storage; a regular file is refused as before.

## 0.1.3 - 2026-12-23

Nothing for a consumer to change; the loader is the same bytes. The loader builds in the Alpine
container on every host but Alpine itself, CI's Ubuntu runner included: Ubuntu's gcc gives other
bytes and fortifies the test against glibc, which stopped 0.1.2's release run.

## 0.1.2 - 2026-12-23

Nothing for a consumer to change; the loader is the same bytes. The recipe comes from GitHub's
mirror of aports, which CI runners can reach; 0.1.1's release run never got past it.

## 0.1.1 - 2026-12-23

Nothing for a consumer to change; the loader is the same bytes.

- Releases are built by GitHub Actions on a pushed tag (`release.yml`, `scripts/release.sh`);
  `scripts/publish.sh` tags and pushes, `--dry-run` builds the same assets here and prints the
  loader's sha256, which the release will carry. Started by hand with a tag, the workflow rebuilds
  it and compares the hash with the published `SHA256SUMS`.

## 0.1.0 - 2026-12-23

Carved out of coderote: the loader and the package installer coderote runs its tools on, with the
root no longer compiled in.

- One loader for every app: the root is written into its copy at install.
- Package groups from a lock an app writes with `lock.py`, verified against Alpine's signed index.
- Not yet: anketa as the second consumer.
