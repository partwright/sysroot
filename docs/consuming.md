# Consuming it

Both apps take the library the same way: the Kotlin as a composite build pinned by tag, the loader
as the release's asset pinned by sha256, one file, `sysroot.toml`, holding both pins.

## Why this way

| Way                                     | Phone build                                 | Verdict                                                                      |
|-----------------------------------------|---------------------------------------------|------------------------------------------------------------------------------|
| Composite build at a tag, loader pinned | git clone and one download; no NDK, no auth | taken: the pattern of `vendor/ds-mobile` and `local-llm.toml`                |
| JitPack from the public repo            | no auth                                     | a third party builds the root of trust of every process, unpinned            |
| GitHub Packages                         | a token even for public packages            | out                                                                          |
| Maven Central                           | anonymous                                   | signing and an account for a two-app library; later, if a stranger adopts it |

The loader is never built by a consumer: building it needs an arm64 Alpine host or Docker. A release
before a push is usable: with the release unreachable and a lab checkout holding the tag,
`fetch-sysroot.sh` builds the loader from that tag and checks it against the same pin, which the
reproducible build makes possible.

## Steps

1. Copy [`scripts/fetch-sysroot.sh`](../scripts/fetch-sysroot.sh) into the app's `scripts/`,
   unchanged, and write `sysroot.toml` at the app's root:

   ```toml
   repo = "partwright/sysroot"
   tag = "v0.1.0"
   # libldmusl.so's sha256, as the release's SHA256SUMS lists it.
   sha256 = "<64 hex>"
   jnilibs = "app/src/main/jniLibs/arm64-v8a"
   ```

   No `tag` links the lab checkout live and builds its loader, for working on both at once.
2. Gitignore `vendor/` and the jniLibs folder; run the script from the gate and before `preBuild`
   (coderote's `fetchSysroot` task), and add `libldmusl.so` to the APK's required natives.
3. `settings.gradle.kts`: `if (file("vendor/sysroot").exists()) includeBuild("vendor/sysroot")`; the
   module that holds the app's sysroot: `implementation("ink.partwright:sysroot")`.
4. The app: `targetSdk = 28`, `abiFilters += "arm64-v8a"` (an x86_64 slice gets no loader), and
   `useLegacyPackaging = true` for jniLibs, so Android extracts `libldmusl.so` into
   `nativeLibraryDir`.
5. A lock: a spec such as `python = "python3"` and `uv run <sysroot>/scripts/lock.py spec.toml
   src/main/resources/<pkg>/alpine.lock`.
6. At start, off the main thread:

   ```kotlin
   val sysroot = Sysroot(File(filesDir, "root"), File(applicationInfo.nativeLibraryDir), resolvers, Process.myUid())
   val installer = PackageInstaller(sysroot, PackageLock.parse(lockText), AlpineKeys.trust(), HttpsFetcher())
   sysroot.prepare()                  // the loader with this root, resolv.conf, passwd
   installer.install(setOf("python")) // verified, unpacked, patched
   ProcessBuilder(File(sysroot.root, "usr/bin/python3.14").path, "-c", "print(1)")
       .apply { environment().clear(); environment().putAll(sysroot.environment()) }
   ```

   Call `prepare()` again after a network change: it rewrites resolv.conf.
7. Optional, for toolchains installed by hand: pass `patchFolders = { listOf(<bin folders>) }` and
   call `patchPrograms()` before a session; it returns the programs it could not patch, and why
   ([android.md](android.md)).
