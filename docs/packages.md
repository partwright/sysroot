# Packages

The app downloads each package from Alpine's mirror (`dl-cdn.alpinelinux.org/alpine/v3.24`) at
install time instead of carrying it in the APK: git is GPL-2.0 while the APK stays permissive, and a
download follows Alpine's security revisions, which a pin in the APK would not. Alpine, because the
loader is musl: Alpine's aarch64 packages run on it unchanged.

## The lock

Each app writes its own: a TOML spec of groups, each a list of packages asked for, resolved by
[`lock.py`](../scripts/lock.py) into `<group> <repo> <name>` lines, the dependency closure as `apk
fetch -R` builds it, `install_if` included, from indexes checked against the library's signing keys.
No Docker, so it runs on a Mac and the phone. Names only: versions come from the live index, so a
new dependency in a stable branch needs a rerun. `musl`, `busybox`, `ssl_client` and
`ca-certificates` are skipped: ours replaces musl, and Android has toybox. Every lock carries a
`patchelf` group, which the installer brings along. `no_closure` takes a group by name only
(coderote's JDK, whose closure drags in AWT and jmods).

## Trust chain

Alpine's v2 chain, checked in
[`Alpine.kt`](../sysroot/src/main/kotlin/ink/partwright/sysroot/Alpine.kt) before a byte of a
package lands:

1. `APKINDEX.tar.gz` is two gzip members; the first holds an RSA signature over the second's raw
   bytes, by a key named in the entry and shipped in this library.
2. Each index record carries `C:Q1<base64>`, the SHA-1 of the package's control segment.
3. The control segment's `.PKGINFO` names the package and carries `datahash`, the SHA-256 of the
   data segment.

Archive paths that leave the root are refused. A failed check leaves no file.

## Install

`PackageInstaller` downloads four packages at once (the CDN rates each connection), then verifies
and unpacks in lock order, since packages share paths. Absolute symlinks point into the root; hard
links become copies. Scripts' `#!` lines are rewritten to the root's interpreter or
`/system/bin/env`; programs get the root's loader as `PT_INTERP` by patchelf, itself run through the
loader and never patched. Records go under `records` (default `var/lib/sysroot`): a file per group
and per package, listing what it placed.

- **Patch revision:** a package's record carries its version and the patch revision, so a change to
  the patching reinstalls everything, as a new Alpine revision would. Records land only after the
  whole run is patched, so an interrupted install is redone, never trusted half-patched.


`remove` drops a group and every package no remaining group needs; `usage` counts a package shared
by two groups once, under shared libraries; `problems` reads the records for a missing package, a
missing file in a loader-reached folder, or a program that names another interpreter.
