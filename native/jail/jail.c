/*
 * A container's root inside its libc: every system call with a path that musl makes is rewritten
 * here before the kernel sees it, with no tracer (docs/containers.md). Hooked in by jail.patch.
 * Runs before relocation and between vfork and exec: raw calls only, no errno, no allocation.
 */
#define _GNU_SOURCE
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stddef.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <ucontext.h>
/* This file's own calls reach the kernel; everybody else's come here. */
#define JAIL_RAW
#include "syscall.h"
#include "kstat.h"
#include "jail.h"

#define RAW(...) __syscall(__VA_ARGS__)
#define LOADER "/lib/ld-musl-aarch64.so.1"
#define OURS "/.rt/ld.so"

/* Never const: container.py writes the root over the marker in the container's copy. */
hidden char __jail_root[JAIL_ROOT_MAX] = JAIL_ROOT_MARKER;
static char program[PATH_MAX];
static int uid = -1;

static size_t rootlen(void) { return __jail_root[0] == '/' ? strlen(__jail_root) : 0; }

/* The part of a host path past the root, or 0. */
static const char *guest(const char *p)
{
	size_t r = rootlen();
	if (!r || strncmp(p, __jail_root, r) || (p[r] && p[r] != '/')) return 0;
	return p[r] ? p + r : "/";
}

static int under(const char *p, const char *top)
{
	size_t n = strlen(top);
	return !strncmp(p, top, n) && (!p[n] || p[n] == '/');
}

/* The kernel's own trees stay Android's. */
static int shared(const char *p)
{
	return under(p, "/proc") || under(p, "/sys") || (under(p, "/dev") && !under(p, "/dev/shm"));
}

static int dotdot(const char *p)
{
	for (; (p = strstr(p, "..")); p += 2)
		if ((!p[2] || p[2] == '/')) return 1;
	return 0;
}

/* The lowest depth the path reaches, starting [depth] folders below the root. */
static int lowest(const char *p, int depth)
{
	int low = depth;
	while (*p) {
		while (*p == '/') p++;
		size_t n = strcspn(p, "/");
		if (n == 2 && p[0] == '.' && p[1] == '.') depth--;
		else if (n && !(n == 1 && *p == '.')) depth++;
		if (depth < low) low = depth;
		p += n;
	}
	return low;
}

/* Appends [p] to the clean absolute path in [out], [n] long, `..` stopping at the root. */
static size_t clean(char *out, size_t n, const char *p)
{
	while (*p) {
		while (*p == '/') p++;
		size_t c = strcspn(p, "/");
		if (c == 2 && p[0] == '.' && p[1] == '.') { while (n && out[--n] != '/'); }
		else if (c && !(c == 1 && *p == '.')) {
			if (n + c + 2 > PATH_MAX) return 0;
			out[n++] = '/';
			memcpy(out + n, p, c);
			n += c;
		}
		p += c;
	}
	if (!n) out[n++] = '/';
	out[n] = 0;
	return n;
}

static int is_self_exe(const char *p)
{
	if (!program[0] || strncmp(p, "/proc/", 6)) return 0;
	p += 6;
	if (!strncmp(p, "self/", 5)) return !strcmp(p + 5, "exe");
	long pid = 0;
	const char *d = p;
	while (*p >= '0' && *p <= '9' && p - d < 9) pid = 10*pid + (*p++ - '0');
	return p != d && !strcmp(p, "/exe") && pid == RAW(SYS_getpid);
}

static const char *join(const char *p, char *buf)
{
	size_t r = rootlen(), n = strlen(p);
	if (r + n >= PATH_MAX) return "";
	memcpy(buf, __jail_root, r);
	memcpy(buf + r, p, n + 1);
	return buf;
}

static void fdlink(char *buf, int fd)
{
	char d[12];
	int n = 0;
	memcpy(buf, "/proc/self/fd/", 14);
	do d[n++] = '0' + fd % 10; while (fd /= 10);
	for (buf += 14; n; ) *buf++ = d[--n];
	*buf = 0;
}

static const char *dots(int dfd, const char *p, char *buf);

/* A guest path as the kernel must see it. */
static const char *host(int dfd, const char *p, char *buf)
{
	if (!p || !*p || !rootlen()) return p;
	if (dotdot(p)) return dots(dfd, p, buf);
	if (*p != '/') return p;
	if (is_self_exe(p)) return join(program, buf);
	if (shared(p) || guest(p)) return p;
	return join(p, buf);
}

/* `..` needs help only where it would climb over the root. */
static __attribute__((noinline)) const char *dots(int dfd, const char *p, char *buf)
{
	char at[PATH_MAX], out[PATH_MAX];
	const char *base = "/";
	if (*p != '/') {
		long n;
		if (dfd == AT_FDCWD) n = RAW(SYS_getcwd, at, sizeof at) - 1;
		else {
			char link[32];
			fdlink(link, dfd);
			n = RAW(SYS_readlinkat, AT_FDCWD, link, at, sizeof at - 1);
		}
		if (n <= 0) return p;
		at[n] = 0;
		base = guest(at) ? guest(at) : at;
		int depth = 0;
		for (const char *q = base; *q; q++) depth += *q == '/' && q[1];
		if (!shared(base) && lowest(p, depth) >= 0) return p;
	} else {
		if (guest(p)) return p;
		if (!shared(p) && lowest(p, 0) >= 0) return join(p, buf);
	}
	size_t n = clean(out, 0, base);
	if (n == 1) n = 0;
	if (!clean(out, n, p)) return "";
	return shared(out) ? memcpy(buf, out, strlen(out) + 1) : join(out, buf);
}

void __jail_set_program(int fd)
{
	char link[32], at[PATH_MAX];
	fdlink(link, fd);
	long n = RAW(SYS_readlinkat, AT_FDCWD, link, at, sizeof at - 1);
	at[n > 0 ? n : 0] = 0;
	const char *g = guest(at);
	if (!g) g = at;
	memcpy(program, g, strlen(g) + 1);
	const char *b = strrchr(program, '/');
	if (b) RAW(SYS_prctl, 15, b + 1);
}

/* Android's app filter kills on a blocked call; callers have a fallback for ENOSYS. */
static void on_sigsys(int sig, siginfo_t *info, void *context)
{
	((ucontext_t *)context)->uc_mcontext.regs[0] = (unsigned long)-ENOSYS;
}

void __jail_start(void)
{
	struct sigaction action = { .sa_sigaction = on_sigsys, .sa_flags = SA_SIGINFO|SA_RESTART };
	sigaction(SIGSYS, &action, 0);
}

static unsigned me(void) { return uid < 0 ? uid = RAW(SYS_getuid) : uid; }

/* What the app owns is root's, its group too: a cache folder has a group of its own. */
static void own(unsigned *u, unsigned *g)
{
	if (*u == me()) *u = *g = 0;
}

static long read_link(int dfd, const char *p, char *out, size_t size)
{
	char buf[PATH_MAX], got[PATH_MAX];
	if (p && is_self_exe(p)) {
		size_t n = strlen(program);
		if (n > size) n = size;
		memcpy(out, program, n);
		return n;
	}
	long n = RAW(SYS_readlinkat, dfd, host(dfd, p, buf), got, sizeof got - 1);
	if (n < 0) return n;
	got[n] = 0;
	const char *g = guest(got);
	if (g) n = strlen(g);
	else g = got;
	if (n > size) n = size;
	memcpy(out, g, n);
	return n;
}

static long stat_at(int dfd, const char *p, struct kstat *st, int flags)
{
	char buf[PATH_MAX];
	const char *h = host(dfd, p, buf);
	long r = RAW(SYS_newfstatat, dfd, h, st, flags);
	if (r) return r;
	own((unsigned *)&st->st_uid, (unsigned *)&st->st_gid);
	if (S_ISLNK(st->st_mode) && st->st_size > rootlen()) {
		char got[PATH_MAX];
		long n = read_link(dfd, h, got, sizeof got);
		if (n > 0) st->st_size = n;
	}
	return 0;
}

/* SELinux bars hard links in app storage: a socket moves, a file is copied. */
static long hard_link(int d1, const char *a, int d2, const char *b, int flag)
{
	long r = RAW(SYS_linkat, d1, a, d2, b, flag);
	if (r != -EACCES && r != -EPERM) return r;
	struct kstat st;
	char link[32];
	if (!*a) { fdlink(link, d1); a = link; flag = AT_SYMLINK_FOLLOW; }
	if (RAW(SYS_newfstatat, d1, a, &st, flag & AT_SYMLINK_FOLLOW ? 0 : AT_SYMLINK_NOFOLLOW)) return r;
	if (S_ISSOCK(st.st_mode)) return RAW(SYS_renameat2, d1, a, d2, b, 1);
	if (!S_ISREG(st.st_mode)) return r;
	int in = RAW(SYS_openat, d1, a, O_RDONLY|O_CLOEXEC), out;
	if (in < 0) return in;
	out = RAW(SYS_openat, d2, b, O_WRONLY|O_CREAT|O_EXCL|O_CLOEXEC, st.st_mode & 07777);
	if (out < 0) { RAW(SYS_close, in); return out; }
	off_t at = 0;
	r = 0;
	while (at < st.st_size && (r = RAW(SYS_sendfile, out, in, &at, st.st_size - at)) > 0);
	RAW(SYS_close, in);
	RAW(SYS_close, out);
	if (at == st.st_size) return 0;
	RAW(SYS_unlinkat, d2, b, 0);
	return r < 0 ? r : -EIO;
}

static long sym_link(const char *target, int dfd, const char *p)
{
	char buf[PATH_MAX], t[PATH_MAX];
	if (*target == '/' && !shared(target) && !guest(target)) target = join(target, t);
	return RAW(SYS_symlinkat, target, dfd, host(dfd, p, buf));
}

/* A host path outgrows sun_path, so the socket is reached through its folder's descriptor. */
static __attribute__((noinline)) long unix_socket(int nr, int fd, const struct sockaddr_un *sa, socklen_t len)
{
	char path[sizeof sa->sun_path + 1] = {0}, buf[PATH_MAX];
	struct sockaddr_un to = { .sun_family = AF_UNIX };
	/* Callers pass a whole sockaddr_storage too. */
	size_t given = len - offsetof(struct sockaddr_un, sun_path);
	memcpy(path, sa->sun_path, given < sizeof sa->sun_path ? given : sizeof sa->sun_path);
	const char *h = host(AT_FDCWD, path, buf);
	if (h == path) return RAW(nr, fd, sa, len);
	size_t n = strlen(h);
	int dir = -1;
	if (n < sizeof to.sun_path) memcpy(to.sun_path, h, n + 1);
	else {
		char *base = strrchr(buf, '/');
		*base++ = 0;
		dir = RAW(SYS_openat, AT_FDCWD, buf, O_PATH|O_DIRECTORY|O_CLOEXEC);
		if (dir < 0) return dir;
		fdlink(to.sun_path, dir);
		size_t k = strlen(to.sun_path);
		if (k + strlen(base) + 2 > sizeof to.sun_path) { RAW(SYS_close, dir); return -ENAMETOOLONG; }
		to.sun_path[k++] = '/';
		memcpy(to.sun_path + k, base, strlen(base) + 1);
	}
	long r = RAW(nr, fd, &to, sizeof to);
	if (dir >= 0) RAW(SYS_close, dir);
	return r;
}

static void say(const char *a, const char *b)
{
	RAW(SYS_write, 2, a, strlen(a));
	RAW(SYS_write, 2, b, strlen(b));
	RAW(SYS_write, 2, "\n", 1);
}

enum { MUSL = 1, SCRIPT, LDSO };

/* What a file is to exec; a script's first line goes into [line]. */
static __attribute__((noinline)) long kind(const char *h, char *line, size_t size)
{
	Elf64_Ehdr eh;
	Elf64_Phdr ph;
	char name[sizeof LOADER];
	long r = RAW(SYS_faccessat, AT_FDCWD, h, 1);
	if (r) return r;
	int fd = RAW(SYS_openat, AT_FDCWD, h, O_RDONLY|O_CLOEXEC|O_NONBLOCK);
	if (fd < 0) return fd;
	long n = RAW(SYS_pread64, fd, line, size - 1, 0);
	line[n > 0 ? n : 0] = 0;
	r = n < 0 ? -EACCES : -ENOEXEC;
	if (n > 2 && line[0] == '#' && line[1] == '!') r = SCRIPT;
	else if (n >= sizeof eh && !memcmp(line, ELFMAG, SELFMAG)) {
		memcpy(&eh, line, sizeof eh);
		r = -EACCES;
		for (int i = 0; i < eh.e_phnum; i++) {
			if (RAW(SYS_pread64, fd, &ph, sizeof ph, eh.e_phoff + i*sizeof ph) != sizeof ph) break;
			if (ph.p_type != PT_INTERP) continue;
			if (ph.p_filesz == sizeof name && RAW(SYS_pread64, fd, name, sizeof name, ph.p_offset) == sizeof name
			    && !memcmp(name, LOADER, sizeof name)) r = MUSL;
			else r = -ENOENT;
		}
		const char *b = strrchr(h, '/');
		if (r == -EACCES && b && (!strncmp(b, "/ld-musl-", 9) || !strncmp(b, "/libc.musl-", 11))) r = LDSO;
		if (r == -EACCES) say("jail: a static program would leave the root, refused: ", h);
	}
	RAW(SYS_close, fd);
	return r;
}

static __attribute__((noinline)) long exec(const char *path, char *const argv[], char *const envp[])
{
	char buf[PATH_MAX], loader[PATH_MAX], line[256], line2[256];
	char *interp = 0, *arg = 0;
	if (!rootlen() || !path) return RAW(SYS_execve, path, argv, envp);
	long k = kind(host(AT_FDCWD, path, buf), line, sizeof line);
	if (k < 0) return k;
	if (k == SCRIPT) {
		line[strcspn(line, "\n")] = 0;
		interp = line + 2 + strspn(line + 2, " \t");
		arg = interp + strcspn(interp, " \t\r");
		if (*arg) *arg++ = 0;
		arg += strspn(arg, " \t\r");
		size_t n = strlen(arg);
		while (n && strchr(" \t\r", arg[n-1])) arg[--n] = 0;
		k = kind(host(AT_FDCWD, interp, buf), line2, sizeof line2);
		if (k < 0) return k;
		if (k != MUSL) return -ENOEXEC;
	}
	size_t argc = 0, n = 0;
	while (argv && argv[argc]) argc++;
	const char *out[argc + 9];
	join(OURS, loader);
	out[n++] = loader;
	if (k == MUSL) {
		out[n++] = "--argv0";
		out[n++] = interp ? interp : argc ? argv[0] : path;
		out[n++] = "--";
		/* The next loader's /proc/self/exe would be itself. */
		out[n++] = interp ? interp : is_self_exe(path) ? program : path;
	}
	if (interp) {
		if (*arg) out[n++] = arg;
		out[n++] = path;
	}
	for (size_t i = 1; i < argc; i++) out[n++] = argv[i];
	out[n] = 0;
	return RAW(SYS_execve, loader, out, envp);
}

hidden long __jail(long n, long a, long b, long c, long d, long e, long f)
{
	char buf[PATH_MAX], buf2[PATH_MAX];
	long r;
#define P(x) ((const char *)(x))
	switch (n) {
	case SYS_openat: case SYS_faccessat: case SYS_faccessat2: case SYS_mkdirat: case SYS_unlinkat:
	case SYS_mknodat: case SYS_fchmodat: case SYS_utimensat: case 437: case 452:
		return RAW(n, a, host(a, P(b), buf), c, d, e, f);
	case SYS_newfstatat: return stat_at(a, P(b), (void *)c, d);
	case SYS_fstat:
		r = RAW(n, a, b);
		if (!r) own((unsigned *)&((struct kstat *)b)->st_uid, (unsigned *)&((struct kstat *)b)->st_gid);
		return r;
	case SYS_statx:
		r = RAW(n, a, host(a, P(b), buf), c, d, e);
		if (!r) own((unsigned *)(e + 20), (unsigned *)(e + 24));
		return r;
	case SYS_readlinkat: return read_link(a, P(b), (char *)c, d);
	/* An app cannot give files away: root's chown succeeds and changes nothing. */
	case SYS_fchownat: return *P(b) ? RAW(SYS_newfstatat, a, host(a, P(b), buf), &(struct kstat){0}, AT_SYMLINK_NOFOLLOW) : 0;
	case SYS_chdir: case SYS_truncate: case SYS_statfs:
	case SYS_setxattr: case SYS_lsetxattr: case SYS_getxattr: case SYS_lgetxattr:
	case SYS_listxattr: case SYS_llistxattr: case SYS_removexattr: case SYS_lremovexattr:
		return RAW(n, host(AT_FDCWD, P(a), buf), b, c, d, e, f);
	case SYS_inotify_add_watch: return RAW(n, a, host(AT_FDCWD, P(b), buf), c);
	case SYS_renameat: case SYS_renameat2:
		return RAW(n, a, host(a, P(b), buf), c, host(c, P(d), buf2), e);
	case SYS_linkat: return hard_link(a, host(a, P(b), buf), c, host(c, P(d), buf2), e);
	case SYS_symlinkat: return sym_link(P(a), b, P(c));
	case SYS_getcwd: {
		r = RAW(n, buf, sizeof buf);
		if (r < 0) return r;
		const char *g = guest(buf);
		if (!g) g = buf;
		r = strlen(g) + 1;
		if (r > b) return -ERANGE;
		memcpy((char *)a, g, r);
		return r;
	}
	case SYS_chroot: {
		const char *h = host(AT_FDCWD, P(a), buf);
		if (h && !strcmp(h, ".")) h = RAW(SYS_getcwd, buf, sizeof buf) > 0 ? buf : 0;
		const char *g = h ? guest(h) : 0;
		return g && !g[strspn(g, "/")] ? 0 : -EPERM;
	}
	case SYS_execve: return exec(P(a), (void *)b, (void *)c);
	case SYS_connect: case SYS_bind:
		if (rootlen() && b && c > 2 && ((struct sockaddr_un *)b)->sun_family == AF_UNIX && ((struct sockaddr_un *)b)->sun_path[0])
			return unix_socket(n, a, (void *)b, c);
		return RAW(n, a, b, c);
	/* Android's filter lets an app call accept4 only. */
	case SYS_accept: return RAW(SYS_accept4, a, b, c, 0);
	case SYS_getuid: case SYS_geteuid: case SYS_getgid: case SYS_getegid:
	case SYS_setuid: case SYS_setgid: case SYS_setreuid: case SYS_setregid: case SYS_setresuid: case SYS_setresgid:
	case SYS_setgroups: case SYS_setfsuid: case SYS_setfsgid: case SYS_fchown:
		return 0;
	case SYS_getresuid: case SYS_getresgid:
		*(int *)a = *(int *)b = *(int *)c = 0;
		return 0;
	}
	return RAW(n, a, b, c, d, e, f);
}
