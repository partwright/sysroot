# What the loader answers for Android

Each fix lives inside our musl ([loader.md](loader.md)) or in `Sysroot.environment()`, and each was
a program dying on the phone first.

- **Our musl:** [`native/musl`](../native/musl) answers inside libc what Android lacks: blocked
  syscalls, scripts, `/bin/sh`, unpatched programs, `/proc/self/exe`. One layer under every musl
  program and whatever it downloads; a library preloaded into each program, which it replaced in
  coderote, missed musl's own `system` and `popen`. Outside it: static programs, Go's execs, which
  skip libc, and anything bionic. `build-loader.sh` runs [`test.c`](../native/musl/test.c) on every
  build.
- **Interpreter:** programs name `/lib/ld-musl-aarch64.so.1`. patchelf, itself from Alpine and run
  through the loader, rewrites it to the sysroot's copy of our loader, so the kernel starts a tool
  by itself and `ps` shows its name. patchelf is never patched, since it would rewrite itself while
  mapped. A program nobody patched (uv's Python, a JDK) is started through the loader by `execve`.
- **A static program's child:** a static program's `execve` never meets our musl, so the kernel
  looks for the stock interpreter and answers `ENOENT`: rustup's proxies could not start `rustc`,
  nor could any crate's build script. `Sysroot.patchPrograms()` rewrites the interpreter of programs
  directly in the folders an app passes as `patchFolders`, as the installer does for packages. Off
  by default, since it changes files the app did not install: a checksum over them, or an updater
  that patches binaries, sees a difference. A program installed later waits for the next call.
- **`/proc/self/exe`:** a program started through the loader would read the loader's path there and
  start the loader in its own place: Claude's embedded ugrep and bfs died on `cannot load -G`, the
  JDK on `cannot load -version`. `readlink`, `realpath` and `open` answer with the program. Reads of
  another process's `/proc/<pid>/exe` still name the loader.
- **Library path:** musl reads `<loader>/../../etc/ld-musl-aarch64.path`, which lists the sysroot's
  `lib` and `usr/lib`.
- **DNS:** our musl reads `<root>/etc/resolv.conf`, which `Sysroot.prepare()` writes from the
  resolvers the app passes (`ConnectivityManager`), so every child resolves, not only a process
  holding a descriptor. c-ares, which libcurl (so git over HTTPS) and Node's `dns.resolve` use,
  opens `/etc/resolv.conf` itself; our musl turns an open of exactly that path into the sysroot's.
  Go resolves names itself from `/etc/resolv.conf`, so the environment sets `GODEBUG=netdns=cgo`,
  which hands lookups to musl.
- **Seccomp:** Android's app filter kills a process with SIGSYS for a blocked syscall. Node's libuv
  calls `io_uring_setup` (425) at startup and died. A handler our loader installs turns the trap
  into `ENOSYS`, which libuv already handles by falling back to epoll.
- **Shebangs:** `#!/usr/bin/env` and `#!/usr/bin/python3` name paths Android lacks. Installed
  scripts are rewritten at install. Later ones go through our `execve`, which maps a missing
  interpreter into the sysroot, else to `/system/bin`. A program run by such a path, as
  `subprocess.run(["/usr/bin/env", ...])` or a Makefile's `/bin/bash`, maps into the sysroot only:
  `execvp` tries every `PATH` entry, and a `/system/bin` fallback there ran Android's mksh for a
  bare `sh` (npm's scripts, node's spawn) before the sysroot's entry came up. Outside the Linux-only
  folders below only `execve` maps: `stat` and `access` of `/bin/bash` still answer for Android.
- **Linux-only folders:** Android has no `/usr`, `/var`, `/opt`, `/home`, `/srv`, `/run`, `/root` or
  `/media`, so a path under one can only mean the sysroot's, and packages compile such paths in:
  figlet found no font in `/usr/share/figlet`, fortune no file in `/usr/share/fortune`, nethack's
  launcher could not `cd /var/games/nethack`. `open`, `fopen`, `stat`, `access` and `chdir` take
  such a path into the sysroot without asking Android. Not mapped: `/etc`, `/bin` and `/tmp`, which
  Android has, beyond the files named here; and calls that write a name (`mkdir`, `rename`,
  `unlink`, a socket's `bind`).
- **`set*id`:** the filter traps `setuid`, `setgid`, their `re` and `res` forms and `setgroups`, and
  musl makes those calls with every signal blocked, where a trap kills instead of reaching the
  handler: nethack, dropping privileges it never had, died of SIGSYS at start. Ours answers without
  the syscall, 0 when nothing would change and `EPERM` otherwise, as the kernel would; `setgroups`
  is `EPERM`. `setfsuid` and `setfsgid`, which ncurses calls around every terminfo read at a trap
  each, answer with the effective id.
- **Thread stacks:** SELinux refuses to make a page executable when it has merged with the running
  thread's stack. Java asks for threads without a guard page and died on that two starts in three,
  so our musl gives every thread at least one.
- **`accept`:** Android's filter allows only `accept4`, so our `accept` calls that.
- **`/dev/shm`:** missing, so every named semaphore failed with `ENOENT`, and with it Python's
  `multiprocessing` locks and pools. `sem_open` and `shm_open` use the sysroot's `dev/shm`, which
  `Sysroot.prepare()` makes. `sem_open` publishes a semaphore with `link()`, which SELinux refuses
  in app storage (`EACCES`); ours uses `renameat2(RENAME_NOREPLACE)`, as atomic and as exclusive.
  The folder is on disk, not tmpfs: a process that dies between create and unlink leaves a file.
- **Hard links of sockets:** the same refusal stopped ssh's `ControlMaster`, which binds its socket
  under a temporary name and links it to `ControlPath`: every connection paid a handshake. `link`
  and `linkat` of a socket fall back to the same rename; a regular file keeps `EACCES`, since a move
  would take its old name away, which the caller of a link does not expect.
- **gcc:** looks for libc's headers and crt files in `/usr/include` and `/usr/lib`; `C_INCLUDE_PATH`
  and `LIBRARY_PATH` name the sysroot's. g++ takes `CPLUS_INCLUDE_PATH`, with libstdc++'s
  `c++/<version>` dirs ahead of libc's: its `<cstdlib>` reaches `<stdlib.h>` by `#include_next`,
  which searches only directories after its own (unverified on the phone).
- **`/bin/sh`:** exists on Android, as mksh on bionic, whose own execs fail on such scripts: every
  coderote agent hook did. Our `execve` takes `/bin/sh`, as a program or a `#!` line, to the
  sysroot's `bin/sh`: bash, else zsh, which reads sh by that name. `/system/bin/sh` stays Android's.
- **`/etc/passwd`:** Android has none, so musl's `getpwuid` found nobody and ssh exited at start.
  Our musl redirects that one open to the sysroot's, which `Sysroot.prepare()` writes: one line for
  the app's uid, named as bionic names it, homed where the app says (`passwdHome`).
- **Hardcoded paths:** `/etc/ssl`, `/usr/libexec/git-core`, ICU data under `/usr/share/icu`, npm's
  `/etc/npmrc` and `/usr/local` and zsh's functions under `/usr/share/zsh` are redirected through
  variables in `Sysroot.environment()`. zsh never reads its module path from the environment, so the
  loader retries a failed `dlopen` of an absolute path inside the sysroot; without it an interactive
  zsh has no line editor.
- **Time zone:** Android sets no `TZ`, and the tree has no zoneinfo unless `tzdata` is installed. No
  short value suits every runtime: musl reads a POSIX rule, which Bun and static Go take for UTC;
  they read `Europe/Berlin`, which musl takes for UTC without the file. So `TZ` is the absolute path
  of `etc/zoneinfo/<zone>`, a file `Sysroot.environment()` writes with this year's rule and no
  history; musl, Go, Python and Bun read it whole. Node and Java get the standard offset alone, an
  hour behind in summer: Node's ICU takes no `TZ` with a digit in it, and app storage is under
  `/data/user/0`. `tzdata`'s own file wins once installed.
- **uv:** finds no libc to match a download to, since it looks for the loader in `/lib`, so it runs
  on the sysroot's Python and downloads none (`UV_PYTHON_PREFERENCE`, `UV_PYTHON_DOWNLOADS`).
- **By name:** `PATH` is the home's `.local/bin`, `usr/local/bin`, `usr/bin`, `bin`, then
  `/system/bin`; an app puts its own folders ahead by overriding `Sysroot.path`.
