/* musl's <sys/stat.h> and <linux/stat.h> both define struct statx: musl's gets another name. */
#pragma once
#ifndef __ASSEMBLER__
#define statx musl_statx
#define statx_timestamp musl_statx_timestamp
#include <sys/stat.h>
#undef statx
#undef statx_timestamp
#endif
