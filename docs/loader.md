# The loader

Alpine's musl 1.2.6-r3 from Alpine 3.24, built from its own recipe by hand in
[`native/musl/build.sh`](../native/musl/build.sh) from [`native/recipe.sh`](../native/recipe.sh),
shared with the container loader ([containers.md](containers.md)): no abuild, apk or root, so it
runs on an arm64 Linux host with gcc (the phone, with coderote's C tool) and in an arm64 Alpine
container elsewhere ([`build-loader.sh`](../scripts/build-loader.sh)). It checks the recipe's
sha512sums, applies its patches, then ours ([`android.patch`](../native/musl/android.patch), calling
[`android.c`](../native/musl/android.c)), and takes abuild's default flags plus 16 KB segment
alignment, which Android 15+ checks. The scratch folder is mapped out of the debug info
(`-ffile-prefix-map`), so two runs give the same sha256; without it the build ID differed.

## The root slot

Every redirect below needs the sysroot's absolute path, which differs per app and per user
(`/data/user/<n>/<package>/files/root`). It is not compiled in: `android.c` holds
`__android_root_slot`, 256 bytes of writable data starting with the marker `@SYSROOT-ROOT-SLOT@`.
[`Sysroot.prepare()`](../sysroot/src/main/kotlin/ink/partwright/sysroot/Sysroot.kt) copies
`libldmusl.so` from `nativeLibraryDir` into `<root>/lib/ld-musl-aarch64.so.1` with the root written
over the marker, NUL-terminated
([`RootSlot`](../sysroot/src/main/kotlin/ink/partwright/sysroot/RootSlot.kt)), and rewrites the copy
only when that result differs. Every musl process maps the loader as its libc, so each reads the
same slot; no environment variable is involved, which a program that clears its environment (Codex's
MCP servers, ssh) would lose.

- Why not compile it in: coderote's second-package test had to byte-patch four copies of a path of
  the same length; anketa is a second app. conda rewrites a placeholder prefix at install the same
  way.
- Why not derive it from the loader's own path: the kernel hands the loader its path only through
  the program's `PT_INTERP` or `argv[0]`, and a loader started from `nativeLibraryDir` would name a
  root that is not the sysroot.
- An unwritten slot reads as an empty root: every redirect falls back to the stock path, so the
  built file still runs as plain musl.
- Paths are built into stack buffers of `ANDROID_PATH_BUF` (288 bytes) at each call: no state to
  initialise, so the redirects work before the loader's own start-up has run, and in a vfork child.

`test.c` runs on a copy whose slot names a scratch root, written as the Kotlin does.

What the patch answers for Android, fix by fix: [android.md](android.md).
