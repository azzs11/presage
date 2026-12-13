# Pipeline hazards: forwarding from every stage, load-use and CSR-use
# stalls, store-then-load, and squashing after branches, jumps and traps.
# Correct on any core; the labelled pairs are also used to check the
# pipeline's timing.
#include "test.h"

TEST_BEGIN
  li a1, 5
  addi a2, a1, 1;          CHECK(1, a2, 6)
  li a1, 7
  nop
  addi a2, a1, 1;          CHECK(2, a2, 8)
  li a1, 9
  nop
  nop
  addi a2, a1, 1;          CHECK(3, a2, 10)
  li a1, 3
  li a2, 4
  add a3, a1, a2;          CHECK(4, a3, 7)
  li a1, 1
  li a1, 2
  addi a2, a1, 0;          CHECK(5, a2, 2)
  addi x0, x0, 5
  addi a2, x0, 0;          CHECK(6, a2, 0)

  la a0, data
t_ld:
  lw a1, 0(a0)
t_use:
  addi a2, a1, 1;          CHECK(7, a2, 0x11)
  lw a1, 0(a0)
  sw a1, 4(a0)
  lw a3, 4(a0);            CHECK(8, a3, 0x10)
  lw a1, 8(a0)
  lw a2, 0(a1);            CHECK(9, a2, 0x10)
  lw a1, 0(a0)
  li a2, 0x10
  TEST_NUM(10)
  bne a1, a2, fail
  li a1, 0x55
  sw a1, 12(a0)
  lw a2, 12(a0);           CHECK(11, a2, 0x55)
  li a1, 0x77
  csrw mscratch, a1
  csrr a2, mscratch
  addi a3, a2, 1;          CHECK(12, a3, 0x78)

  TEST_NUM(13)
  jal ra, 1f
1:
  la t1, 1b
  bne ra, t1, fail

  li a1, 0
t_br:
  beq x0, x0, t_br_target
  addi a1, a1, 1
  addi a1, a1, 1
t_br_target:
  CHECK(14, a1, 0)
  li a1, 0
  j 1f
  addi a1, a1, 1
  addi a1, a1, 1
1:
  CHECK(15, a1, 0)

  la t0, handler
  csrw mtvec, t0
  li a1, 0
  li s1, -1
  ecall
  addi a1, a1, 1
  CHECK(16, s1, 0)
  CHECK(17, a1, 1)

  li a1, 3
  li a2, 3
  TEST_NUM(18)
  bne a1, a2, fail

t_ind0:
  addi t0, zero, 1
t_ind1:
  addi t1, zero, 2
  j pass

  .align 2
handler:
  mv s1, a1
  csrr t0, mepc
  addi t0, t0, 4
  csrw mepc, t0
  mret
TEST_END

  .section .data
  .align 4
data:
  .word 0x10, 0, data, 0
