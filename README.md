# sysroot

Alpine Linux, moved into an Android app's private storage and told it is at home.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/modules.dark.svg"> <img
    src="docs/readme/modules.light.svg" width="100%" alt="your Android app on top, the sysroot frame
    under it, the Android kernel of a stock, unrooted phone at the bottom. 1: the app asks sysroot's
    PackageInstaller to install cmatrix; 2: it downloads the package from Alpine, checks the
    signatures and puts it in the sysroot; 3: the app runs cmatrix, whose libc calls go to sysroot's
    musl loader, which answers what Android lacks and makes the syscalls to the kernel">
  </picture>
</p>

`cmatrix` is the green rain from The Matrix in a terminal, and `sl` a steam locomotive that crosses
the screen when you mistype `ls`. Both run, beside Python and git.

## Why

Android runs a Linux kernel and keeps Linux from its apps: no `/etc/passwd`, a `/bin/sh` that is
mksh, and a seccomp filter that kills Node for asking whether `io_uring` exists. Every program that
died on the phone earned a line in our patch to Alpine's musl: ssh quit because nobody lived in
`/etc/passwd`, Java died two starts in three over a stack page SELinux would not make executable.
Eighteen such fixes later ([docs/android.md](docs/android.md)), Python, git and zsh run on a stock,
unrooted phone, each believing it is on Alpine, and nobody has the heart to tell them.

## Use

Needs an arm64 phone and an app at targetSdk 28: from 29 on, Android forbids an app to run its own
files, so the app stays in 2018 on purpose. Building the loader takes a JDK 21 and Docker or an
arm64 Alpine host; a consuming app needs neither, it downloads the loader pinned by sha256.

```kotlin
val sysroot = Sysroot(
    root = File(filesDir, "root"),
    nativeDir = File(applicationInfo.nativeLibraryDir),
    resolvers = resolvers, // () -> List<String>
    uid = Process.myUid(),
)
val installer = PackageInstaller(
    sysroot = sysroot,
    lock = PackageLock.parse(lockText),
    trust = AlpineKeys.trust(),
    fetcher = HttpsFetcher(),
)
// The loader with this root, resolv.conf, passwd.
sysroot.prepare()
// Verified, unpacked, patched.
installer.install(setOf("python"))
```

`./check.sh` builds the loader and runs [`native/musl/test.c`](native/musl/test.c) on it. Wiring it
into an app, the lock and the pins: [docs/consuming.md](docs/consuming.md); how it is cut:
[docs/design.md](docs/design.md).

A Docker image, Alpine's or Debian's, runs in the same storage, with no root and no isolation
either: [docs/containers.md](docs/containers.md).

## Contact

Write me: partwright.reply@proton.me
