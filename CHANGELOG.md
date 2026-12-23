# sysroot

## Current state — 2026-12-23

Carved out of coderote: the loader and the package installer coderote runs its tools on, with the
root no longer compiled in.

- One loader for every app: the root is written into its copy at install.
- Package groups from a lock an app writes with `lock.py`, verified against Alpine's signed index.
- Not yet: a published release; anketa as the second consumer.
