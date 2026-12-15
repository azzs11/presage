// Host stand-in for <string.h>: the harnesses compile freestanding for one
// fixed target, and the code under proof only declares these.
#pragma once
#include <stddef.h>
void *memcpy(void *, const void *, size_t);
void *memset(void *, int, size_t);
