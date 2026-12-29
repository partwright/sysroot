/* Runs inside a scratch root under a freshly built container engine: the jail's loader, or with TRAP
 * tawcroot, which starts static programs too. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <semaphore.h>
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;
static int failed;

static void check(const char *what, int ok) {
    printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) printf("     errno %d %s\n", errno, strerror(errno));
    failed |= !ok;
}

static const char *slurp(const char *path) {
    static char text[256];
    int fd = open(path, O_RDONLY);
    ssize_t n = fd < 0 ? -1 : read(fd, text, sizeof text - 1);
    if (fd >= 0) close(fd);
    text[n > 0 ? n : 0] = 0;
    return text;
}

static void put(const char *path, const char *text) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0 || write(fd, text, strlen(text)) < 0) check(path, 0);
    close(fd);
}

static const char *link_of(const char *path) {
    static char text[4096];
    ssize_t n = readlink(path, text, sizeof text - 1);
    text[n > 0 ? n : 0] = 0;
    return text;
}

static int spawn(const char *path, char *const argv[]) {
    pid_t pid;
    int status, err = posix_spawn(&pid, path, 0, 0, argv, environ);
    if (err) return -err;
    waitpid(pid, &status, 0);
    return WIFEXITED(status) ? WEXITSTATUS(status) : 1000 + WTERMSIG(status);
}

static void paths(void) {
    char cwd[4096];
    struct stat st;
    check("open under the root", !strcmp(slurp("/etc/inside"), "only inside\n"));
    check("the host's path is no path here", access("/data", F_OK) && access("/sbin/apk", F_OK));
    check("getcwd is /", getcwd(cwd, sizeof cwd) && !strcmp(cwd, "/"));
    check("chdir, getcwd", !chdir("/tmp") && getcwd(cwd, sizeof cwd) && !strcmp(cwd, "/tmp"));
    check(".. stops at the root", !strcmp(slurp("../../../../../../../../../../../../etc/inside"), "only inside\n"));
    check("absolute .. stops too", !strcmp(slurp("/../../../../../../../../../etc/inside"), "only inside\n"));
    check("raw syscall()", syscall(SYS_faccessat, AT_FDCWD, "/etc/inside", R_OK) == 0);
    mkdir("a", 0755), mkdir("a/b", 0755), symlink("a/b", "s"), put("a/w", "in a");
    check(".. after a symlink is the kernel's", !strcmp(slurp("s/../w"), "in a"));
#ifndef TRAP
    check("chroot to / only", !chroot("/") && chroot("/tmp") == -1 && errno == EPERM);
#endif
    check("everything is root's", !stat("a", &st) && !st.st_uid && !st.st_gid && !getuid());
}

static void links(void) {
    struct stat st;
    check("symlink, absolute", !symlink("/etc/inside", "l") && !strcmp(slurp("l"), "only inside\n"));
    check("readlink hides the root", !strcmp(link_of("l"), "/etc/inside"));
    check("lstat's size agrees", !lstat("l", &st) && st.st_size == strlen("/etc/inside"));
    check("/proc/self/exe", !strcmp(link_of("/proc/self/exe"), "/bin/t"));
    check("/proc/self/cwd", !strcmp(link_of("/proc/self/cwd"), "/tmp"));
    put("f", "text"), put("empty", "");
    check("link", !link("f", "f2") && !strcmp(slurp("f2"), "text"));
    check("link of an empty file", !link("empty", "e2") && !stat("e2", &st) && !st.st_size);
    check("link keeps an existing name", link("f", "empty") == -1 && errno == EEXIST);
    check("rename", !rename("/tmp/f2", "/tmp/f3") && !access("f3", F_OK) && access("f2", F_OK));
}

/* The whole sockaddr_storage as length, as many callers pass it. */
static void sockets(void) {
    struct sockaddr_storage room = {0};
    struct sockaddr_un *sa = (void *)&room;
    char got[3] = "";
    sa->sun_family = AF_UNIX;
    memset(sa->sun_path, 'x', 90);
    memcpy(sa->sun_path, "/tmp/", 5);
    int s = socket(AF_UNIX, SOCK_STREAM, 0), c = socket(AF_UNIX, SOCK_STREAM, 0);
    check("bind, a name of 90 bytes", !bind(s, (void *)sa, sizeof *sa) && !listen(s, 1));
#ifdef TRAP
    /* The kernel itself refuses the longer length. */
    check("connect", !connect(c, (void *)sa, sizeof *sa));
#else
    check("connect, sockaddr_storage", !connect(c, (void *)sa, sizeof room));
#endif
    int a = accept(s, 0, 0);
    check("accept", a >= 0 && write(c, "hi", 2) == 2 && read(a, got, 2) == 2 && !strcmp(got, "hi"));
    check("connect to nothing is an error", connect(c, 0, 16) == -1 && errno == EFAULT);
}

static void programs(void) {
    char *self[] = {"t", "child", "x", 0}, *script[] = {"script", "x", 0};
    check("spawn", spawn("/bin/t", self) == 7);
    check("script, its argument and path", spawn("/bin/script", script) == 8);
    check("missing", spawn("/bin/none", self) == -ENOENT);
#ifdef TRAP
    check("static", spawn("/bin/static", self) == 0);
#else
    check("static refused", spawn("/bin/static", self) == -EACCES);
#endif
    size_t n = 20000;
    char **many = calloc(n + 1, sizeof *many);
    for (size_t i = 0; i < n; i++) many[i] = i == 1 ? "count" : "x";
    check("20000 arguments", spawn("/bin/t", many) == 9);
    free(many);
}

/* A copy instead of a rename would give each opener a semaphore of its own. */
static void semaphore(void) {
    sem_t *s = sem_open("/jail", O_CREAT | O_EXCL, 0600, 0);
    check("sem_open", s != SEM_FAILED);
    char *child[] = {"t", "post", 0};
    if (s != SEM_FAILED) check("another process posts it", spawn("/bin/t", child) == 0 && !sem_trywait(s));
    sem_unlink("/jail");
}

int main(int argc, char **argv) {
    if (argc > 2 && !strcmp(argv[1], "child")) return 7;
    if (argc > 1 && !strcmp(argv[1], "word"))
        return argc == 4 && !strcmp(argv[0], "/bin/t") && !strcmp(argv[2], "/bin/script") && !strcmp(argv[3], "x") ? 8 : 1;
    if (argc > 1 && !strcmp(argv[1], "count")) return argc == 20000 ? 9 : 1;
    if (argc > 1 && !strcmp(argv[1], "post")) {
        sem_t *s = sem_open("/jail", 0);
        return s == SEM_FAILED || sem_post(s);
    }
    paths();
    links();
    sockets();
    programs();
    semaphore();
    return failed;
}
