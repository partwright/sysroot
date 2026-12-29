# glibc images without proot

Research of 2026-12-29 on a Galaxy S26 Ultra, Android 17, 4 KB pages, an app of targetSdk 28.
Marks: **verified** means the source was read or the experiment run, **inferred** and **unknown**
say so.

## Conclusion

- **Do not build a patched glibc.** The musl plan does not carry over, and it is not needed: a
  seccomp filter of our own with an in-process SIGSYS handler ran Ubuntu's unmodified glibc 2.39
  under a rewritten root, at microseconds a call (verified, below).
- The same mechanism does not care about libc, so it should also take static and Go programs, which
  [our jail loader](../containers.md) refuses (verified with a static Go program).
- It exists:
  [tawcroot](https://github.com/wmww/tawc/tree/dbbb0028b95c229b61c32f65f5d3138e68b210e1/tawcroot),
  MIT, freestanding C. **It passed our prototype**: stock Debian, Python and MySQL images run, after
  removing two `#if` guards around `accept` ([Prototype](#prototype)).
- The gain over proot is speed on file-heavy work and process starts, not new programs: proot
  already runs Debian images. If that slowness bothers nobody, build nothing.

## Prior art

Cortex and DroidDeck share names with unrelated projects; these are the ones whose code starts glibc
programs from an app's storage.

| Project                                                                                                                | Mechanism                                                                                                                    | glibc                                         | Licence                                                                                                                                                    | Last change |
|------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------|
| [Cortex](https://github.com/ssfuisu/cortex/tree/1936928e809cf7553b822cfcbc81a165c005ba43)                              | `LD_PRELOAD` hook; `svc` sites patched in the image's `ld.so` and libc; static and Go files patched before their first start | Ubuntu's 2.43, `libc6` held; 2.36 or newer    | Apache-2.0                                                                                                                                                 | 2026-12-28  |
| [DroidDeck, fork](https://github.com/The412Banner/DroidDeck/tree/3f3b4618436bddd0bf3ef33cf50d589afea2c500)             | Cortex's hook, extended with mounts, shared memory and re-patching                                                           | the image's                                   | app GPL-3.0; hook folder carries Apache-2.0                                                                                                                | 2026-12-28  |
| [cccodroid](https://github.com/greyoak111/cccodroid/tree/a67f2985e766a13215ddad8eb5df74aa34441c77)                     | Termux's `ld.so` with its prefix rewritten; a preloaded SIGSYS handler answers `ENOSYS`; no root mapping                     | Termux's 2.44                                 | Apache-2.0                                                                                                                                                 | 2026-12-28  |
| [Termux glibc-packages](https://github.com/termux-pacman/glibc-packages/tree/3d99b6682f8c74ad82bda39315325189d8d34966) | glibc rebuilt with patches and Termux's prefix; `grun` rewrites a program's interpreter with patchelf                        | 2.44                                          | recipes MIT; glibc's own on the patches (inferred)                                                                                                         | 2026-10-22  |
| [alr](https://github.com/Meapri/alr-termux/tree/c9d64e20063bf3c5775b0f2bb9af077e50c682e4)                              | `LD_PRELOAD` for paths; ptrace only for Android's traps; tawcroot for static and Go programs                                 | stock Ubuntu 24.04 and 26.04                  | MIT                                                                                                                                                        | 2026-10-12  |
| [tawcroot](https://github.com/wmww/tawc/tree/dbbb0028b95c229b61c32f65f5d3138e68b210e1/tawcroot)                        | own seccomp trap and ELF loader, nothing patched, no ptrace                                                                  | any; Arch and Debian sid are its main targets | [sources MIT](https://github.com/wmww/tawc/blob/dbbb0028b95c229b61c32f65f5d3138e68b210e1/notes/licensing.md), the APK GPL-3.0 for a Termux part outside it | 2026-12-19  |

All verified in source. The official `Droid-Deck/DroidDeck` answers 404 to us, repository and API,
though its organisation's listing names it, so the fork stands in; whether they still match is
unknown. What each teaches:

- **Cortex** shows the price of a preload shim. libc's internal calls never pass the exported names,
  so each function that takes a path is wrapped by hand: 19,703 lines of C in its hook. Programs
  that issue their own `svc` need [two more
  mechanisms](https://github.com/ssfuisu/cortex/blob/1936928e809cf7553b822cfcbc81a165c005ba43/docs/TECHNICAL.md?plain=1#L58).
- **DroidDeck** hit the upgrade problem: `apt` replaces a patched libc, and the next exec dies. Its
  [patcher](https://github.com/The412Banner/DroidDeck/blob/3f3b4618436bddd0bf3ef33cf50d589afea2c500/app/src/main/java/com/droiddeck/launcher/runtime/ElfSeccompPatch.kt)
  also rewrites terminal requests, since SELinux refuses glibc 2.42's `TCGETS2` on an app's pty.
- **Termux** needs its own package set: its glibc looks under Termux's prefix, not an image's root.
- **alr** left the trap out at first and added it because Go and static programs [could not be
  reached
  otherwise](https://github.com/Meapri/alr-termux/blob/c9d64e20063bf3c5775b0f2bb9af077e50c682e4/docs/adr/0010-tawcroot-lane.md).
  It measured 0.5 to 0.65 µs a trap on a Snapdragon 8 Elite.

## What Android breaks in glibc

Already answered in musl, the same for glibc ([android.md](../android.md)): `set*id`, `accept`,
`link()`, no `/dev/shm`, `/etc` files, `io_uring`, scripts, `/proc/self/exe`. glibc reaches two of
them its own way:
[`accept`](https://github.com/bminor/glibc/blob/glibc-2.41/sysdeps/unix/sysv/linux/accept.c#L26) is
the blocked call, and
[`sem_open`](https://github.com/bminor/glibc/blob/glibc-2.41/sysdeps/pthread/sem_open.c#L170)
publishes with `link`.

New with glibc:

- **Start-up.** [`set_robust_list` and
  `rseq`](https://github.com/bminor/glibc/blob/glibc-2.41/sysdeps/nptl/dl-tls_init_tp.c#L93) run in
  `ld.so` before any preloaded library exists, and both are trapped. A preload alone can never start
  glibc (verified by experiment 1).
- **`posix_spawn` drops the handler.** [Since `clone3` with
  `CLONE_CLEAR_SIGHAND`](https://github.com/bminor/glibc/blob/glibc-2.39/sysdeps/unix/sysv/linux/spawni.c#L403)
  the kernel resets SIGSYS in the child, which dies on its first trap. Android's [current
  allowlist](https://android.googlesource.com/platform/bionic/+/refs/heads/main/libc/SECCOMP_ALLOWLIST_COMMON.TXT)
  permits `clone3`, so the fallback no longer happens by itself: we must answer `ENOSYS` (verified
  by experiment 3). The fallback resets handlers one by one, so `rt_sigaction` on SIGSYS must lie.
- **NSS.** `files` and `dns` are built in; [others are
  `dlopen`ed](https://github.com/bminor/glibc/blob/glibc-2.41/nss/nss_module.c#L187) and must match
  libc's build.
- **Cancellation** loads `libgcc_s.so.1`; without it `pthread_cancel` aborts (verified).

Not a problem: `faccessat2`, `openat2`, `close_range`, `statx`, `epoll_pwait2` and `setresuid` pass
this phone's filter (verified); Ubuntu's libc and `ld.so` have 64 KB segment alignment, enough for
16 KB pages; bionic's TLS alignment rule belongs to bionic's linker, which is not involved.
`ld.so.cache` and locale files are plain opens, mapped like any path (inferred).

## Where to intercept

| Variant                       | Covers                         | Why it loses, or wins                                                                                                        |
|-------------------------------|--------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| (a) our glibc for the image's | dynamic glibc programs         | two files plus every `GLIBC_PRIVATE` user must match; images newer than ours fail; `apt` replaces it; LGPL source to publish |
| (b) patch the image's libc    | dynamic; static with more work | 565 `svc` sites in Ubuntu's libc and `ld.so`; repeated after each upgrade; files differ from their package                   |
| (c) `LD_PRELOAD`              | what goes through exports      | needs (b) to start at all; thousands of lines of wrappers; blind to static, Go and raw calls                                 |
| (d) own seccomp trap          | anything making a syscall      | **wins**: nothing in the image changes; costs a signal per path call and owning SIGSYS                                       |
| (e) proot                     | anything                       | works today; slow per path call; stays the fallback                                                                          |

On (a): one new glibc does serve older programs. Ours, linked against 2.31 and needing
`libpthread.so.0`, ran on 2.39, which ships that library as a stub (verified). The reverse fails by
design, as symbol versions only grow. In Ubuntu 24.04 `libm`, `libresolv`, `librt`, `libnsl` and the
NSS modules import `GLIBC_PRIVATE` symbols (verified with `objdump -T`), so all are replaced
together.

On (d), a **user-notification** listener was granted here too (verified), but it wakes another
process per call, which is proot's cost again (inferred), so the trap is better.

A filter survives `execve` and a handler does not. So every `execve` must re-enter our program,
whose own `svc` sits at a fixed address the filter exempts: static, not PIE, loading the target
itself.

## Experiments

The files came from an Ubuntu 24.04 arm64 image, glibc 2.39, copied and unmodified. The probe is
about 200 lines of our C.

1. `./ld-linux-aarch64.so.1 --library-path . ./true`: exit 159, SIGSYS. A small tracer that answered
   `ENOSYS` to each trap named two, syscalls 99 (`set_robust_list`) and 293 (`rseq`), both in
   `ld.so`; then `true`, `cat` and `ls -la` ended with 0.
2. `trapjail ROOT /usr/bin/cat /etc/os-release`, with no tracer: maps the image's `ld.so`, traps
   five kinds of path call, prints Ubuntu's file, not Android's. `ls -l /` lists the root, with an
   error for the xattr calls the probe does not map.
3. `trapjail ROOT /usr/bin/guest`, our own test program, three runs: `fork` and `exec`,
   `posix_spawn` opening a file in the child, four threads doing 2000 `stat`s each with all signals
   blocked, `pthread_cancel` and `getpwnam` pass. With `clone3` left alone, `posix_spawn`'s child
   died of SIGSYS and 0 of 50 spawns succeeded; with `ENOSYS`, 50 of 50 in 24 to 42 ms. `sem_open`
   fails for lack of `/dev/shm`, as expected.
4. `trapjail bench`, 50,000 `fstatat` a round, five rounds: 1.03 to 1.35 µs direct, 1.82 to 1.83 µs
   trapped and rewritten. Later runs, the phone warmer, gave 1.5 to 2.4 and 2.5 to 4.3 µs. The jail
   loader's 2.8 µs and proot's 83 µs ([containers.md](../containers.md)) come from another harness:
   the trap is in the jail's class, not proot's; do not read it as faster than the jail.

Real programs ran under tawcroot instead of the probe: [Prototype](#prototype).

## What it unlocks

Checked in PyPI's, Docker Hub's and Alpine 3.24's aarch64 indexes on the day (verified).

- **Wheels with a manylinux arm64 build and no musllinux one**: torch, tensorflow, jaxlib, numba and
  llvmlite, ray, triton, vllm, pymupdf, ctranslate2, xgboost, lightgbm, duckdb, playwright. Alpine
  packages none of the first five. It does package onnxruntime, OpenCV and scikit-learn, for its own
  Python only.
- **Images with arm64 and no Alpine variant**: `mysql`. `mongo` has none either, but `mongo:8`
  cannot run on this phone, under proot included ([Prototype](#prototype)). Alpine packages MariaDB
  instead of MySQL, and neither MongoDB, Elasticsearch nor Swift.
- **Playwright's Firefox and WebKit**: [glibc
  only](https://github.com/microsoft/playwright/blob/main/docs/src/docker.md). Chromium is in Alpine
  already.
- **Not unlocked**: Google's x86-64 Android tools, `docker build`, isolation. A program's own
  seccomp sandbox cannot stack: tawcroot [accepts and ignores
  it](https://github.com/wmww/tawc/blob/dbbb0028b95c229b61c32f65f5d3138e68b210e1/notes/tawcroot/status.md?plain=1#L90),
  so a browser runs without it.

The list is short: machine learning in Python, and one database. All of it can be tried under proot
today. [gcompat](https://git.adelielinux.org/adelie/gcompat) adds glibc's missing names to musl for
programs already built. It may do for a small command-line tool, not for torch or a whole Debian
root (inferred).

## Licences

- (d) ships no glibc: the user pulls it inside the image, so sysroot stays Apache-2.0 with nothing
  to add (inferred, not legal advice).
- tawcroot is MIT: copying needs its notice. Cortex's hook is Apache-2.0: copying needs its notice
  and a note of changes. DroidDeck's additions sit in a GPL-3.0 app beside an Apache text, so read
  them and copy nothing.
- (a) and a shipped, patched libc from (b) mean LGPL-2.1: publish the exact source, patches and
  build.

## Prototype

2026-12-29, same phone: tawcroot at the pinned commit, started by a scratch copy of `container.py`
that leaves an image's absolute links as they are and binds `/dev`, `/proc` and `/sys`. Built on the
phone with Zig's clang and GNU ld; gcc against musl's headers fails on a second `struct statx`. All
verified:

- **`debian:13`**: `apt-get install git golang-go redis-server file` in 43 s; a static Go program
  with 200 goroutines, a child process and HTTPS; Redis serving `redis-benchmark`; git over HTTPS
  from GitLab and Debian. GitHub was refused, "certificate signer not trusted", under proot too: the
  app this ran in answers for GitHub with a CA of its own, which the image does not know. Not Debian
  and not the trap; `container.py` now hands the host's bundle over.
- **`python:3.14`**: `pip install torch numpy`, a matrix product on 8 threads and a backward pass;
  `multiprocessing` by fork, spawn and forkserver, a named semaphore, `DataLoader` workers, a hard
  link with a count of 2.
- **`mysql:9`**: hung at first. `mysqld` calls `accept`, which Android blocks; tawcroot turns it
  into `accept4` on x86-64 only, though its comment names Android. With its two `#if` guards
  removed, a table was created, written and read, and the server shut down cleanly.
- **`mongo:8`**: aborts at start, under proot too. Its tcmalloc asks for addresses such as
  `0x6c9e40000000`, above the 39 bits an app has here. No interception can fix that.

| Job, `python:3.14` image, median of 3 interleaved | proot   | tawcroot |
|---------------------------------------------------|---------|----------|
| `lstat` of 1540 files, 20 times                   | 5.09 s  | 0.42 s   |
| 50 process starts                                 | 0.118 s | 0.071 s  |
| start a container, `echo`, one run                | 0.21 s  | 0.08 s   |

No program died with 159. Only git, MongoDB and the benchmark ran under proot for comparison.

Unknown: long sessions, Chromium, Playwright, programs that install their own SIGSYS handler, other
phones and Android versions.

## Outcome

Built as the second engine of `container.py` ([containers.md](../containers.md)): the jail keeps
musl images, tawcroot takes the rest. Alpine's gcc builds it after all, with musl's `struct statx`
renamed. The price is 22,000 lines of someone else's C to follow. Writing our own trap lost: the
prototype needed two guards removed, not a rewrite. proot stays the answer for what fails.
