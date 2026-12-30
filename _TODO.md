26.12.24 · impact: high · effort: 1d
- ✅ 🗺️ Redirect compiled-in data paths: figlet, fortune and nethack's launcher look in `/usr/share`
  and `/var/games`, outside the root

26.12.24 · impact: med · effort: 4h
- ✅ 🎲 nethack dies of SIGSYS (status 31) at start on the emulator: find the blocked syscall the trap
  misses

26.12.24 · impact: med · effort: 4h
- ✏️ Map the calls that write a name under the Linux-only folders (`mkdir`, `rename`, `unlink`,
  `bind`), and `/tmp`

26.12.29 · impact: high · effort: 1w
- ✅ 🐧 glibc as a second container loader, so Debian and Ubuntu images run without proot; research
  first: Cortex, DroidDeck

26.12.30 · impact: med · effort: 1h
- 🕐 Node and Java miss summer time: ICU refuses a `TZ` path with digits; try redirecting
  `/etc/localtime` in our musl
