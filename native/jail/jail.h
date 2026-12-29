#ifndef JAIL_H
#define JAIL_H
/* container.py writes the container's root over it: the marker and the size are one contract. */
#define JAIL_ROOT_MARKER "@SYSROOT-JAIL-ROOT@"
#define JAIL_ROOT_MAX 256

hidden long __jail(long, long, long, long, long, long, long);
hidden void __jail_set_program(int);
hidden void __jail_start(void);

/* The calls jail.c answers; 437 is openat2, 452 fchmodat2. */
#define JAIL_NR(n) ((n)==SYS_openat || (n)==SYS_faccessat || (n)==SYS_faccessat2 || (n)==SYS_mkdirat \
	|| (n)==SYS_unlinkat || (n)==SYS_mknodat || (n)==SYS_fchmodat || (n)==SYS_utimensat \
	|| (n)==SYS_newfstatat || (n)==SYS_fstat || (n)==SYS_statx || (n)==SYS_readlinkat \
	|| (n)==SYS_fchownat || (n)==SYS_chdir || (n)==SYS_truncate || (n)==SYS_statfs \
	|| (n)==SYS_setxattr || (n)==SYS_lsetxattr || (n)==SYS_getxattr || (n)==SYS_lgetxattr \
	|| (n)==SYS_listxattr || (n)==SYS_llistxattr || (n)==SYS_removexattr || (n)==SYS_lremovexattr \
	|| (n)==SYS_inotify_add_watch || (n)==SYS_renameat || (n)==SYS_renameat2 || (n)==SYS_linkat \
	|| (n)==SYS_symlinkat || (n)==SYS_getcwd || (n)==SYS_chroot || (n)==SYS_execve \
	|| (n)==SYS_connect || (n)==SYS_bind || (n)==SYS_accept || (n)==SYS_getuid || (n)==SYS_geteuid \
	|| (n)==SYS_getgid || (n)==SYS_getegid || (n)==SYS_setuid || (n)==SYS_setgid \
	|| (n)==SYS_setreuid || (n)==SYS_setregid || (n)==SYS_setresuid || (n)==SYS_setresgid \
	|| (n)==SYS_setgroups || (n)==SYS_setfsuid || (n)==SYS_setfsgid || (n)==SYS_fchown \
	|| (n)==SYS_getresuid || (n)==SYS_getresgid || (n)==437 || (n)==452)

#ifndef JAIL_RAW
/* A call known at compile time to carry no path stays one svc. */
static inline __attribute__((always_inline)) long __jailed(long n, long a, long b, long c, long d, long e, long f)
{
	if (__builtin_constant_p(n) && !JAIL_NR(n)) return __syscall6(n, a, b, c, d, e, f);
	return __jail(n, a, b, c, d, e, f);
}
#endif
#endif
