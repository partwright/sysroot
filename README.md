# sysroot

Alpine Linux, moved into an Android app's private storage and told it is at home.

<p>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/modules.dark.svg"> <img
    src="docs/readme/modules.light.svg" height="320" alt="modules: the Alpine mirror sends signed
    packages to PackageInstaller, native/musl becomes libldmusl.so in a GitHub release pinned by
    sha256; both land in the Sysroot, which starts python, git and zsh on the Android kernel">
  </picture>
</p>

## Why

Android runs a Linux kernel and keeps Linux from its apps: no `/etc/passwd`, a `/bin/sh` that is
mksh, and a seccomp filter that kills Node for asking whether `io_uring` exists. Every program that
died on the phone earned a line in our patch to Alpine's musl: ssh quit because nobody lived in
`/etc/passwd`, Java died two starts in three over a stack page SELinux would not make executable.
Sixteen such fixes later ([docs/android.md](docs/android.md)), Python, git and zsh run on a stock,
unrooted phone, each believing it is on Alpine, and nobody has the heart to tell them.

## Use

Needs an arm64 phone and an app at targetSdk 28: from 29 on, Android forbids an app to run its own
files, so the app stays in 2018 on purpose. Building the loader takes a JDK 21 and Docker or an
arm64 Alpine host; a consuming app needs neither, it downloads the loader pinned by sha256.

```kotlin
val sysroot = Sysroot(File(filesDir, "root"), File(applicationInfo.nativeLibraryDir), resolvers, Process.myUid())
val installer = PackageInstaller(sysroot, PackageLock.parse(lockText), AlpineKeys.trust(), HttpsFetcher())
sysroot.prepare()                  // the loader with this root, resolv.conf, passwd
installer.install(setOf("python")) // verified, unpacked, patched
```

`./check.sh` builds the loader and runs [`native/musl/test.c`](native/musl/test.c) on it. Wiring it
into an app, the lock and the pins: [docs/consuming.md](docs/consuming.md); how it is cut:
[docs/design.md](docs/design.md).

## Contact

Write me: partwright.reply@proton.me
