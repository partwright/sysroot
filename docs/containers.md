# Containers

[`scripts/container.py`](../scripts/container.py) pulls an image from Docker Hub and runs it in an
app's storage: no root, daemon, VM or tracer. Optional: no app gets it unless it takes an engine
from the release, `libldjail.so` for images built on musl, `libtawcroot.so` for the rest.

```sh
scripts/container.py pull redis:alpine redis
scripts/container.py run redis
scripts/container.py pull debian:13 debian
scripts/container.py run debian bash
```

**It maps paths, it does not isolate.** A container has the app's rights, files and network; a
program with its own `svc` reaches Android's root from the jail. Run only images you would run
without one.

## Images on musl: the jail

Android refuses an app `unshare`, so Docker's own way, a mount namespace, is closed. proot rewrites
paths from outside: ptrace stops the program at each call. A musl program makes nearly all its calls
through libc, so [`native/jail/jail.c`](../native/jail/jail.c) rewrites them there: the root goes
before each path, and comes off what `getcwd` and `readlink` return. A call known at compile time to
carry no path stays one `svc`.

A second loader, not a mode of the first: the sysroot's maps a few Linux-only folders and leaves the
rest to Android, a container must not see Android at all. Both come from one recipe
([`native/recipe.sh`](../native/recipe.sh)). The root sits in a slot, as in
[loader.md](loader.md#the-root-slot).

Galaxy S26 Ultra, Android 17, Alpine 3.25.1, medians of 3 interleaved runs of the prototype, against
Termux's proot:

| Job                             | proot  | here   |
|---------------------------------|--------|--------|
| one `lstat`                     | 83 µs  | 2.8 µs |
| `lstat` of 1540 files, 20 times | 4.01 s | 0.12 s |
| start a container, `echo`       | 0.18 s | 0.07 s |

## Every other image: tawcroot

`pull` looks for musl's loader in the image; without it `run` starts
[tawcroot](https://github.com/wmww/tawc/tree/dbbb0028b95c229b61c32f65f5d3138e68b210e1/tawcroot),
MIT. It installs a seccomp filter of its own that traps each system call naming a path and rewrites
the path in a SIGSYS handler, in the same process. No libc is involved, so glibc, static and Go
programs run and nothing in the image changes. Why this one, and what it was measured against:
[research/glibc.md](research/glibc.md).

- [`native/trap/build.sh`](../native/trap/build.sh) builds it from the pinned commit with Alpine's
  gcc and runs the jail's [`test.c`](../native/jail/test.c) on it, linked statically. glibc images
  are tried by hand on the phone: the build has none.
- [`tawcroot.patch`](../native/trap/tawcroot.patch) turns `accept`, which Android blocks, into
  `accept4` on arm64 too: `mysqld` spun on `ENOSYS`. Drop it once upstream has it.
- The jail stays for musl: 441 lines of ours against 22,000 of theirs, and no signal per call.

## Certificates

`run` copies the bundle that `SSL_CERT_FILE`, `CURL_CA_BUNDLE` or `GIT_SSL_CAINFO` names into the
container and points the same variable at it. An app may answer for a host with a CA of its own,
which no image knows: git refused GitHub with "certificate signer not trusted". Programs that bring
their own bundle, Python's `requests` and Node among them, do not read these variables.

## Limits of the jail

- **Links:** the kernel follows an absolute symlink from Android's root, so `pull` and `symlink()`
  write the container's root into it and `readlink` hides it. A pulled container cannot move.
- **`..`** stops at the root in a path, not in a relative symlink's target.
- **Static programs**, most Go ones, never meet the loader: `execve` refuses them, by name on
  stderr.
- **Ids:** everything the app owns reads as root's; `chown`, `setuid` and `setgroups` succeed and
  change nothing.
- **Hard links** are copies, since SELinux refuses `link()`; a socket is renamed.
- **Sockets:** `getsockname` of a unix socket shows the host's path, or its folder's descriptor when
  that is longer than `sun_path`.
- **Ports** open on the phone's own interfaces; below 1024 they are refused.

## Limits of tawcroot

- **MongoDB 8** aborts at start, under proot too: its allocator asks for addresses beyond the 39
  bits an app has.
- **Postgres** cannot start: it refuses to run as root, and as its own user finds its data folder
  owned by root, as every file here is. The same holds for any program that checks both.
- **A program's own seccomp sandbox** is accepted and not applied: sshd and browsers run without it.
- **Hard links** are kept by tawcroot in `DIR/tawcroot`, so copy DIR whole. DIR may move.
- More: its [status
  notes](https://github.com/wmww/tawc/blob/dbbb0028b95c229b61c32f65f5d3138e68b210e1/notes/tawcroot/status.md).

Neither has `docker build`, volumes, other registries, users or limits.
