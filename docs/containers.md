# Alpine containers

[`scripts/container.py`](../scripts/container.py) pulls an Alpine-based image from Docker Hub and
runs it in an app's storage: no root, daemon, VM or tracer. Optional: no app gets it unless it takes
`libldjail.so` from the release.

```sh
scripts/container.py pull redis:alpine redis
scripts/container.py run redis
```

**It maps paths, it does not isolate.** A container has the app's rights, files and network; a
program with its own `svc` reaches Android's root. Run only images you would run without one.

## How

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

## Limits

- **Links:** the kernel follows an absolute symlink from Android's root, so `pull` and `symlink()`
  write the container's root into it and `readlink` hides it. A pulled container cannot move.
- **`..`** stops at the root in a path, not in a relative symlink's target.
- **Static programs**, most Go ones, never meet the loader: `execve` refuses them, by name on
  stderr. glibc images do not run; `pull` says so.
- **Ids:** everything the app owns reads as root's; `chown`, `setuid` and `setgroups` succeed and
  change nothing.
- **Hard links** are copies, since SELinux refuses `link()`; a socket is renamed.
- **Sockets:** `getsockname` of a unix socket shows the host's path, or its folder's descriptor when
  that is longer than `sun_path`.
- **Ports** open on the phone's own interfaces; below 1024 they are refused.
- Not here: `docker build`, volumes, other registries, users, limits.
