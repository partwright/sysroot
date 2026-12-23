# sysroot

An Alpine-shaped root inside an Android app's private storage, for apps that run real Linux programs
(Python, git, bash, zsh) on a stock, unrooted phone at targetSdk 28:

- **a musl loader built for Android**: Alpine's musl with a patch that rewrites `execve` by
  `PT_INTERP` and `#!`, redirects `resolv.conf`, `passwd` and `/proc/self/exe`, turns seccomp's
  SIGSYS into `ENOSYS`, gives every thread a guard page and keeps `/dev/shm` in the root. The root
  is written into the loader's copy at install, so one build serves every app
  ([docs/loader.md](docs/loader.md), [docs/android.md](docs/android.md));
- **a Kotlin installer** that downloads Alpine's aarch64 packages at run time, checks the signed
  index, control and data hashes, unpacks and repoints each program at the loader
  ([docs/packages.md](docs/packages.md)).

No Alpine package ships in an APK built with it. Use: [docs/consuming.md](docs/consuming.md);
design: [docs/design.md](docs/design.md); releases: [docs/releasing.md](docs/releasing.md).

Apache-2.0 ([LICENSE](LICENSE)). The loader is musl (MIT, its notice ships as `COPYRIGHT.musl` in
every release) with this repository's patch.
