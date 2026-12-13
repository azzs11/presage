/* Self-checking test programs.
 *
 * gp holds the current test number. A program ends by writing
 * (code << 1) | 1 to tohost: code 0 is a pass, otherwise the number of
 * the failing test. Spike and the core's testbench read the same word.
 */
#ifndef TEST_H
#define TEST_H

#define TEST_BEGIN                \
  .section .text.init;            \
  .globl _start;                  \
_start:                           \
  la t0, unexpected_trap;         \
  csrw mtvec, t0;                 \
  li gp, 0;

#define TEST_NUM(n) li gp, n

/* Fail test n unless reg == val. Clobbers t6. */
#define CHECK(n, reg, val)        \
  li gp, n;                       \
  li t6, val;                     \
  bne reg, t6, fail;

#define TEST_END                  \
pass:                             \
  li a0, 1;                       \
  j write_tohost;                 \
fail:                             \
  slli a0, gp, 1;                 \
  ori a0, a0, 1;                  \
write_tohost:                     \
  la t0, tohost;                  \
  sw a0, 0(t0);                   \
  sw zero, 4(t0);                 \
1:j 1b;                           \
  .align 2;                       \
unexpected_trap:                  \
  li gp, 999;                     \
  j fail;                         \
  .section .tohost, "aw", @progbits; \
  .align 6;                       \
  .globl tohost;                  \
tohost: .dword 0;                 \
  .globl fromhost;                \
fromhost: .dword 0;

#endif
