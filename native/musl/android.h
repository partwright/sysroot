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
hidden const char *__android_path(const char *, char *);
hidden void __android_start(void);
hidden int __android_execve(const char *, char *const *, char *const *);
/* A raw syscall's result: 0 or -errno. */
hidden int __android_linkat(int, const char *, int, const char *, int);

#endif
