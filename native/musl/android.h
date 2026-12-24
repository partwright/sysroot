#ifndef ANDROID_H
#define ANDROID_H

#include <features.h>
#include <limits.h>
#include <stddef.h>

/* The root's slot in the loader's data, written per app at install (docs/loader.md). */
#define ANDROID_ROOT_MARKER "@SYSROOT-ROOT-SLOT@"
/* NUL included; Kotlin's RootSlot.SIZE. */
#define ANDROID_ROOT_MAX 256
#define ANDROID_PATH_BUF (ANDROID_ROOT_MAX + 32)
/* A caller's path moved into the root: any length the kernel takes. */
#define ANDROID_REDIRECT_BUF PATH_MAX
/* Android has no /dev/shm. */
#define ANDROID_SHM "/dev/shm/"

/* The loader's five, an argument, the script, the null. */
#define ANDROID_EXEC_WORDS 8
/* posix_spawn's child stack is sized by hand. */
#define ANDROID_EXEC_STACK 8192

hidden const char *__android_root(void);
/* 0 when root plus path overflow ANDROID_PATH_BUF. */
hidden char *__android_join(char *buf, const char *path);
hidden void __android_set_program(int);
hidden const char *__android_program(const char *);
/* The buffer holds ANDROID_REDIRECT_BUF. */
hidden const char *__android_path(const char *, char *);
/* 0 outside an app's root; else the raw result of a set*id call, made without the syscall. */
hidden int __android_sandboxed(void);
hidden int __android_setxid(int, int, int, int);
hidden void __android_start(void);
hidden int __android_execve(const char *, char *const *, char *const *);
/* A raw syscall's result: 0 or -errno. */
hidden int __android_linkat(int, const char *, int, const char *, int);

#endif
