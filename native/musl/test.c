/*
 * Runs under the freshly built loader, inside build-musl.sh's container: a broken one starts
 * nothing on the phone, patchelf included. Paths under /missing exist only in the sysroot.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <limits.h>
#include <pthread.h>
#include <pwd.h>
#include <semaphore.h>
#include <signal.h>
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <stddef.h>
#include <string.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <netinet/in.h>
#include <sys/fsuid.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;
static int failed;

static void expect(const char *what, const char *got, const char *want) {
    int ok = !strcmp(got, want);
    printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) printf("     got  %s\n     want %s\n", got, want);
    failed |= !ok;
}

static const char *run(const char *command) {
    static char out[4096];
    FILE *p = popen(command, "r");
    size_t n = p ? fread(out, 1, sizeof out - 1, p) : 0;
    out[n] = 0;
    if (p) pclose(p);
    if (n && out[n - 1] == '\n') out[n - 1] = 0;
    return out;
}

static int spawn(const char *path, char *const argv[]) {
    pid_t pid;
    int status, err = posix_spawn(&pid, path, 0, 0, argv, environ);
    if (err) return -err;
    waitpid(pid, &status, 0);
    return WIFEXITED(status) ? WEXITSTATUS(status) : 1000 + WTERMSIG(status);
}

static const char *number(int n) {
    static char text[2][16];
    static int i;
    i = !i;
    snprintf(text[i], sizeof text[i], "%d", n);
    return text[i];
}

#define MANY 20000

static void *idle(void *arg) { return arg; }

/* Traps one syscall for this process, as Android's filter does; 0 when the filter is in. */
static int trap(int nr) {
    struct sock_filter code[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, nr, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog filter = {sizeof code / sizeof *code, code};
    return prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) || prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &filter);
}

/* musl makes set*id calls with every signal blocked, where a trap kills; 0 when setuid() returns. */
static int setuid_filtered(void) {
    if (trap(SYS_setuid)) return 3;
    return setuid(getuid()) ? errno : 0;
}

/* Blocks accept, then connects to itself; 0 when accept() still works. */
static int accept_filtered(void) {
    struct sockaddr_in a = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
    socklen_t len = sizeof a;
    int server = socket(AF_INET, SOCK_STREAM, 0), client = socket(AF_INET, SOCK_STREAM, 0);
    if (bind(server, (void *)&a, len) || listen(server, 1) || getsockname(server, (void *)&a, &len)) return 1;
    if (connect(client, (void *)&a, len)) return 2;
    if (trap(SYS_accept)) return 3;
    if (syscall(SYS_accept, server, 0, 0) != -1 || errno != ENOSYS) return 4;
    return accept(server, 0, 0) < 0 ? errno : 0;
}

/* ssh's ControlMaster publishes its socket this way; SELinux bars the hard link in app storage. */
static int socket_links(void) {
    struct sockaddr_un mux = {.sun_family = AF_UNIX, .sun_path = "mux.tmp"};
    struct stat st;
    int s = socket(AF_UNIX, SOCK_STREAM, 0);
    int bound = !bind(s, (struct sockaddr *)&mux, sizeof mux);
    int linked = bound && !link("mux.tmp", "mux") && !stat("mux", &st) && S_ISSOCK(st.st_mode);
    int taken = bound && link("mux", "mux") < 0 && errno == EEXIST;
    unlink("mux.tmp");
    unlink("mux");
    close(s);
    return linked | taken << 1;
}

int main(int argc, char **argv) {
    char self[PATH_MAX], buf[PATH_MAX];
    if (argc > 1 && !strcmp(argv[1], "count")) return argc == MANY ? 7 : 8;
    if (argc > 1 && !strcmp(argv[1], "argv0")) return puts(argv[0]) < 0;

    if (!realpath("t", self)) return 2;
    ssize_t n = readlink("/proc/self/exe", buf, sizeof buf - 1);
    buf[n < 0 ? 0 : n] = 0;
    expect("readlink of /proc/self/exe is the program", buf, self);
    expect("realpath agrees", realpath("/proc/self/exe", buf) ? buf : strerror(errno), self);
    char link[32];
    snprintf(link, sizeof link, "/proc/%d/exe", getppid());
    n = readlink(link, buf, sizeof buf - 1);
    buf[n < 0 ? 0 : n] = 0;
    expect("another process's exe is left to the kernel", number(strcmp(buf, self) != 0), "1");
    expect("a short buffer truncates", number(readlink("/proc/self/exe", buf, 3)), "3");
    /* `; :` keeps the shell alive: a last command replaces it, and would be asked about itself. */
    expect("popen's shell runs on our loader", run("readlink /proc/$$/exe; :"), ROOT "/lib/ld-musl-aarch64.so.1");
    expect("system() runs a script with a missing interpreter", number(WEXITSTATUS(system("./script.sh >/dev/null; exit 3"))), "3");
    expect("a missing interpreter comes from the sysroot, its argument and the script's kept",
           run("./script.sh 'a b' c"), "-e|./script.sh|a b|c");
    expect("a #!/bin/sh script's shell is the sysroot's", run("./sh.sh"), ROOT "/lib/ld-musl-aarch64.so.1");
    expect("an unpatched program keeps the argv[0] it was given", run("exec -a renamed ./t argv0"), "renamed");

    static char *many[MANY + 1];
    for (int i = 0; i < MANY; i++) many[i] = i ? "x" : "t";
    many[1] = "count";
    expect("posix_spawn passes 20000 arguments", number(spawn("./t", many)), "7");
    char *one[] = {"x", 0};
    expect("a program Android lacks runs from the sysroot", run("/missing/interp 'a b' c"), "a b|c");
    setenv("QUIET", "1", 1);
    expect("posix_spawn finds it there too", number(spawn("/missing/interp", one)), "0");
    unsetenv("QUIET");
    expect("a path found nowhere is ENOENT", number(spawn("/missing/absent", one)), number(-ENOENT));
    /* On the phone /system/bin/sh exists: a PATH entry without sh must not run it. */
    expect("a missing program is never Android's of that name", number(spawn("/missing/sh", one)), number(-ENOENT));
    /* posix_spawnp searches as execvp does; the sysroot's sh is bash, Android's mksh has no BASH_VERSION. */
    char *bash_only[] = {"sh", "-c", "[ -n \"$BASH_VERSION\" ]", 0};
    char *path = strdup(getenv("PATH"));
    setenv("PATH", "/missing:" ROOT "/bin", 1);
    pid_t found;
    int searched = -1;
    if (!posix_spawnp(&found, "sh", 0, 0, bash_only, environ)) waitpid(found, &searched, 0);
    expect("a PATH search walks past a missing entry to the sysroot's sh", number(WEXITSTATUS(searched)), "0");
    setenv("PATH", path, 1);
    free(path);
    expect("a missing file is ENOENT", number(spawn("./absent", one)), number(-ENOENT));
    expect("a file without x is EACCES", number(spawn("./plain", one)), number(-EACCES));
    expect("an interpreter found nowhere is ENOENT", number(spawn("./nowhere.sh", one)), number(-ENOENT));

    pid_t pid = vfork();
    if (!pid) {
        execve("./script.sh", (char *[]){"s", 0}, (char *[]){"QUIET=1", 0});
        _exit(99);
    }
    int status;
    waitpid(pid, &status, 0);
    expect("execve after vfork", number(WEXITSTATUS(status)), "0");
    int fd = open("/etc/resolv.conf", O_RDONLY);
    n = read(fd, buf, sizeof buf - 1);
    buf[n < 0 ? 0 : n] = 0;
    expect("/etc/resolv.conf is the sysroot's", buf, "nameserver 192.0.2.1\n");
    struct passwd *pw = getpwuid(4242);
    expect("getpwuid reads the sysroot's passwd", pw ? pw->pw_dir : "", "/tools-home");
    FILE *data = fopen("/var/probe/data", "r");
    expect("a file under /var is the sysroot's", data && fgets(buf, sizeof buf, data) ? buf : "", "probe\n");
    struct stat st;
    expect("stat and access find it there", number(!stat("/var/probe/data", &st) && !access("/var/probe/data", R_OK)), "1");
    int here = open(".", O_RDONLY);
    expect("chdir goes there", number(!chdir("/var/probe") && !access("data", R_OK) && !fchdir(here)), "1");
    expect("a set*id that changes nothing succeeds", number(!setuid(getuid()) && !setgid(getgid()) && !setreuid(-1, -1)), "1");
    expect("one that would change an id is refused", number(setuid(getuid() + 1) < 0 && errno == EPERM), "1");
    expect("setgroups is refused", number(setgroups(0, 0) < 0 && errno == EPERM), "1");
    expect("setfsuid answers with the effective id", number(setfsuid(getuid()) == geteuid() && setfsgid(getgid()) == getegid()), "1");
    pid = fork();
    if (!pid) _exit(setuid_filtered());
    waitpid(pid, &status, 0);
    expect("setuid() survives a filter that traps it", number(WIFEXITED(status) ? WEXITSTATUS(status) : 1000 + WTERMSIG(status)), "0");
    pthread_attr_t attr;
    pthread_t thread;
    size_t guard = 0;
    pthread_attr_init(&attr);
    pthread_attr_setguardsize(&attr, 0);
    if (!pthread_create(&thread, &attr, idle, 0)) {
        pthread_getattr_np(thread, &attr);
        pthread_attr_getguardsize(&attr, &guard);
        pthread_join(thread, 0);
    }
    expect("a thread that asks for no guard page has one", number(guard > 0), "1");
    pid = fork();
    if (!pid) _exit(accept_filtered());
    waitpid(pid, &status, 0);
    expect("accept() works where only accept4 is allowed", number(WIFEXITED(status) ? WEXITSTATUS(status) : -1), "0");
    sem_t *sem = sem_open("/coderote-test", O_CREAT|O_EXCL, 0600, 0);
    int posted = sem != SEM_FAILED && !sem_post(sem) && !sem_trywait(sem);
    expect("a named semaphore lives in the sysroot's /dev/shm", number(posted), "1");
    expect("and unlinks from there", number(!sem_unlink("/coderote-test")), "1");
    expect("a socket bound under a temporary name links to its own", number(socket_links() & 1), "1");
    expect("and a second link onto it is refused as taken", number(socket_links() >> 1 & 1), "1");
    raise(SIGSYS);
    expect("SIGSYS is survived", "alive", "alive");
    return failed;
}
