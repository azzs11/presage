// Host stand-in for NMSIS's nmsis_core.h, which holds RISC-V inline assembly
// the proof host cannot compile. Gives the compiler macros the NN headers use.
#pragma once
#define __STATIC_FORCEINLINE __attribute__((always_inline)) static inline
#define __STATIC_INLINE static inline
#define __RESTRICT __restrict
#define __ALIGNED(x) __attribute__((aligned(x)))
#define __PACKED __attribute__((packed))
#define __ASM __asm
// Declared only: used by other helpers in the same header, not by the
// requantization functions, so never linked.
#include <stdint.h>
uint32_t __LW(volatile void *addr);
void __SW(volatile void *addr, uint32_t val);
int32_t __SSAT(int32_t val, uint32_t sat);
