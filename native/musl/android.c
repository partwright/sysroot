/*
 * What Android lacks, answered inside our musl, so every program on it is covered: the agent, the
 * tools and musl builds nobody patched (docs/loader.md). Hooked in by android.patch.
 * Runs between vfork and exec: raw syscalls only, no errno, no allocation.
 */
#define _GNU_SOURCE
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <ucontext.h>
#include <unistd.h>
#include "android.h"
#include "kstat.h"
#include "syscall.h"

#define LOADER "/lib/ld-musl-aarch64.so.1"
#define SH "/bin/sh"
#define SYSTEM_BIN "/system/bin/"
#define SHEBANG_MAX 256

/* Never const: the app writes its root over the marker in its copy of the loader. */
hidden char __android_root_slot[ANDROID_ROOT_MAX] = ANDROID_ROOT_MARKER;

const char *__android_root(void)
{
	return __android_root_slot[0] == '/' ? __android_root_slot : "";
}

char *__android_join(char *buf, const char *path)
{
	const char *root = __android_root();
	size_t r = strnlen(root, ANDROID_ROOT_MAX - 1), n = strlen(path);
	if (r + n >= ANDROID_PATH_BUF) return 0;
	memcpy(buf, root, r);
	memcpy(buf + r, path, n + 1);
	return buf;
}

/* Set by the loader when it was started by hand: the kernel's /proc/self/exe names the loader then. */
static char program[PATH_MAX];

void __android_set_program(int fd)
{
	char link[15 + 3*sizeof(int)];
	__procfdname(link, fd);
	long n = __syscall(SYS_readlinkat, AT_FDCWD, link, program, sizeof program - 1);
	program[n > 0 ? n : 0] = 0;
}

/* `self`, or this process's number, which is what realpath reads `self` as. */
static int names_self(const char *path)
{
	if (strncmp(path, "/proc/", 6)) return 0;
	path += 6;
	if (!strncmp(path, "self/", 5)) return !strcmp(path + 5, "exe");
	unsigned pid = 0;
	const char *digits = path;
	while (*path >= '0' && *path <= '9' && path - digits < 9) pid = 10*pid + (*path++ - '0');
	return path != digits && !strcmp(path, "/exe") && pid == __syscall(SYS_getpid);
}

const char *__android_program(const char *path)
{
	return program[0] && path && names_self(path) ? program : 0;
}

/* A Linux root's top folders that Android has none of: a package's compiled-in /usr/share/figlet or
 * /var/games/nethack can only mean the sysroot's. */
static const char *const linux_only[] = { "/usr", "/var", "/opt", "/home", "/srv", "/run", "/root", "/media", 0 };

static int linux_only_path(const char *path)
{
	for (const char *const *top = linux_only; *top; top++) {
		size_t n = strlen(*top);
		if (!strncmp(path, *top, n) && (!path[n] || path[n] == '/')) return 1;
	}
	return 0;
}

const char *__android_path(const char *path, char *buf)
{
	const char *self = __android_program(path);
	if (self) return self;
	if (!path || !__android_sandboxed()) return path;
	/* c-ares, so libcurl and git, opens it itself; getpwuid reads passwd, and ssh exits without an entry. */
	if (strcmp(path, "/etc/resolv.conf") && strcmp(path, "/etc/passwd") && !linux_only_path(path)) return path;
	const char *root = __android_root();
	size_t r = strlen(root), n = strlen(path);
	if (r + n >= ANDROID_REDIRECT_BUF) return path;
	memcpy(buf, root, r);
	memcpy(buf + r, path, n + 1);
	return buf;
}

int __android_sandboxed(void)
{
	return __android_root_slot[0] == '/';
}

static int same(unsigned want, unsigned have)
{
	return want == -1U || want == have;
}

/* The app's filter traps every set*id, and musl makes those calls with all signals blocked, where a
 * trap kills (nethack, at start). An app cannot change its ids anyway: a call that changes nothing
 * succeeds, any other is refused as the kernel would refuse it. */
int __android_setxid(int nr, int id, int eid, int sid)
{
	unsigned r = 0, e = 0, s = 0;
	int group = nr == SYS_setgid || nr == SYS_setregid || nr == SYS_setresgid;
	__syscall(group ? SYS_getresgid : SYS_getresuid, &r, &e, &s);
	int kept;
	if (nr == SYS_setuid || nr == SYS_setgid) kept = (unsigned)id == e;
	else if (nr == SYS_setreuid || nr == SYS_setregid) kept = same(id, r) && same(eid, e);
	else kept = same(id, r) && same(eid, e) && same(sid, s);
	return kept ? 0 : -EPERM;
}

/* The app's seccomp filter kills on a blocked syscall; ENOSYS is what callers have a fallback for. */
static void on_sigsys(int sig, siginfo_t *info, void *context)
{
	((ucontext_t *)context)->uc_mcontext.regs[0] = (unsigned long)-ENOSYS;
}

void __android_start(void)
{
	struct sigaction action = { .sa_sigaction = on_sigsys, .sa_flags = SA_SIGINFO|SA_RESTART };
	sigaction(SIGSYS, &action, 0);
}

struct plan {
	const char *target;
	const char *arg;
	int script;
	int load;
	char line[SHEBANG_MAX];
	char interp[ANDROID_ROOT_MAX + SHEBANG_MAX];
	/* The program as run: the caller's path, or the sysroot's copy of one Android lacks. */
	const char *path;
	char found[ANDROID_ROOT_MAX + SHEBANG_MAX];
	char loader[ANDROID_PATH_BUF];
};

static int runnable(const char *path)
{
	return !__syscall(SYS_faccessat, AT_FDCWD, path, X_OK);
}

/* O_NONBLOCK: a FIFO must fail in exec, not hang here. */
static int open_file(const char *path)
{
	return __syscall(SYS_openat, AT_FDCWD, path, O_RDONLY|O_CLOEXEC|O_NONBLOCK|O_LARGEFILE);
}

static int read_at(int fd, void *buf, size_t size, off_t at)
{
	return __syscall(SYS_pread64, fd, buf, size, at) == size;
}

/* An ELF naming musl's stock loader, as every musl build does until patchelf rewrites it. */
static int wants_loader(int fd)
{
	Elf64_Ehdr eh;
	Elf64_Phdr ph;
	char name[sizeof LOADER];
	if (!read_at(fd, &eh, sizeof eh, 0) || memcmp(eh.e_ident, ELFMAG, SELFMAG)
	    || eh.e_ident[EI_CLASS] != ELFCLASS64) return 0;
	for (int i = 0; i < eh.e_phnum; i++) {
		if (!read_at(fd, &ph, sizeof ph, eh.e_phoff + i*sizeof ph)) return 0;
		if (ph.p_type == PT_INTERP)
			return ph.p_filesz == sizeof name && read_at(fd, name, sizeof name, ph.p_offset)
			    && !memcmp(name, LOADER, sizeof name);
	}
	return 0;
}

static int path_wants_loader(const char *path)
{
	int fd = open_file(path);
	if (fd < 0) return 0;
	int wants = wants_loader(fd);
	__syscall(SYS_close, fd);
	return wants;
}

/* The sysroot's copy of an absolute path, else 0; into [buf]. */
static const char *in_root(const char *path, char buf[static ANDROID_ROOT_MAX + SHEBANG_MAX])
{
	const char *root = __android_root();
	size_t r = strnlen(root, ANDROID_ROOT_MAX - 1), n = strlen(path);
	if (n >= SHEBANG_MAX) return 0;
	memcpy(buf, root, r);
	memcpy(buf + r, path, n + 1);
	return runnable(buf) ? buf : 0;
}

/* An interpreter's sysroot copy, else Android's program of that name, else 0; into [buf]. */
static const char *mapped(const char *path, char buf[static ANDROID_ROOT_MAX + SHEBANG_MAX])
{
	if (in_root(path, buf)) return buf;
	if (strlen(path) >= SHEBANG_MAX) return 0;
	const char *base = strrchr(path, '/') + 1;
	memcpy(buf, SYSTEM_BIN, sizeof SYSTEM_BIN - 1);
	memcpy(buf + sizeof SYSTEM_BIN - 1, base, strlen(base) + 1);
	return runnable(buf) ? buf : 0;
}

/* /bin/sh exists, but as mksh on bionic, below which nothing here applies. */
static const char *interpreter(const char *path, struct plan *p)
{
	return !strcmp(path, SH) || !runnable(path) ? mapped(path, p->interp) : path;
}

static void plan_script(struct plan *p)
{
	p->line[strcspn(p->line, "\n")] = 0;
	char *name = p->line + 2 + strspn(p->line + 2, " \t");
	char *arg = name + strcspn(name, " \t\r");
	if (*arg) *arg++ = 0;
	arg += strspn(arg, " \t\r");
	size_t n = strlen(arg);
	while (n && strchr(" \t\r", arg[n-1])) arg[--n] = 0;
	if (*name != '/' || !(p->target = interpreter(name, p))) return;
	p->arg = arg;
	p->script = 1;
	p->load = path_wants_loader(p->target);
}

static void make_plan(const char *path, struct plan *p)
{
	p->target = 0;
	p->script = p->load = 0;
	p->path = path;
	if (!strcmp(path, SH)) {
		p->target = mapped(path, p->interp);
		p->load = p->target && path_wants_loader(p->target);
		return;
	}
	/*
	 * A path Android lacks, such as /usr/bin/env: the sysroot's copy only. Never Android's program
	 * of that name, as for an interpreter: execvp tries each PATH entry, and a missing one would
	 * turn `sh` into /system/bin/sh before the sysroot's entry was reached.
	 */
	if (*path == '/' && __syscall(SYS_faccessat, AT_FDCWD, path, F_OK)) {
		if (!(path = in_root(path, p->found))) return;
		p->path = p->target = path;
	}
	int fd;
	if (!runnable(path) || (fd = open_file(path)) < 0) return;
	long n = __syscall(SYS_pread64, fd, p->line, sizeof p->line - 1, 0);
	if (n > 2 && p->line[0] == '#' && p->line[1] == '!') {
		p->line[n] = 0;
		plan_script(p);
	} else if (wants_loader(fd)) {
		p->target = path;
		p->load = 1;
	}
	__syscall(SYS_close, fd);
}

int __android_execve(const char *path, char *const argv[], char *const envp[])
{
	struct plan p;
	if (!path) return __syscall(SYS_execve, path, argv, envp);
	make_plan(path, &p);
	if (!p.target) return __syscall(SYS_execve, path, argv, envp);

	size_t argc = 0, n = 0;
	while (argv && argv[argc]) argc++;
	const char *out[argc + ANDROID_EXEC_WORDS];
	const char *argv0 = p.script || !argc ? p.target : argv[0];
	if (p.load && !__android_join(p.loader, LOADER)) return -ENAMETOOLONG;
	if (p.load) {
		out[n++] = p.loader;
		out[n++] = "--argv0";
		out[n++] = argv0;
		out[n++] = "--";
		out[n++] = p.target;
	} else {
		out[n++] = argv0;
	}
	if (p.script) {
		if (*p.arg) out[n++] = p.arg;
		out[n++] = p.path;
	}
	for (size_t i = 1; i < argc; i++) out[n++] = argv[i];
	out[n] = 0;
	return __syscall(SYS_execve, p.load ? p.loader : p.target, out, envp);
}

/* SELinux bars hard links in app storage. Linking a socket is how ssh's ControlMaster and others
 * publish one bound under a temporary name, so a socket moves instead: as atomic, as exclusive. A
 * regular file keeps the refusal, since a move would take its old name away. */
int __android_linkat(int fd1, const char *existing, int fd2, const char *new, int flag)
{
	struct kstat st;
	long r = __syscall(SYS_linkat, fd1, existing, fd2, new, flag);
	if ((r == -EACCES || r == -EPERM) &&
	    !__syscall(SYS_newfstatat, fd1, existing, &st, flag & AT_SYMLINK_FOLLOW ? 0 : AT_SYMLINK_NOFOLLOW) &&
	    S_ISSOCK(st.st_mode))
		r = __syscall(SYS_renameat2, fd1, existing, fd2, new, RENAME_NOREPLACE);
	return r;
}
