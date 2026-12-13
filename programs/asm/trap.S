# CSR instructions and machine-mode traps: ecall, ebreak, illegal
# instructions and CSRs, misaligned loads, stores and jump targets.
# The handler records mcause, mepc, mtval and mstatus in s1-s4 and
# resumes at the next instruction.
#include "test.h"

TEST_BEGIN
  li a1, 0x1234
  csrw mscratch, a1
  csrr a2, mscratch;           CHECK(1, a2, 0x1234)
  li a3, 0xf0
  csrrs a2, mscratch, a3;      CHECK(2, a2, 0x1234)
  csrr a2, mscratch;           CHECK(3, a2, 0x12f4)
  li a3, 0x4
  csrrc a2, mscratch, a3
  csrr a2, mscratch;           CHECK(4, a2, 0x12f0)
  csrrwi a2, mscratch, 5;      CHECK(5, a2, 0x12f0)
  csrr a2, mscratch;           CHECK(6, a2, 5)
  csrrsi a2, mscratch, 2
  csrr a2, mscratch;           CHECK(7, a2, 7)
  csrrci a2, mscratch, 1
  csrr a2, mscratch;           CHECK(8, a2, 6)
  csrr a2, mhartid;            CHECK(9, a2, 0)

  la t0, handler
  csrw mtvec, t0

t_ecall:
  ecall
  CHECK(10, s1, 11)
  TEST_NUM(11); la t1, t_ecall; bne s2, t1, fail

t_ebreak:
  ebreak
  CHECK(12, s1, 3)
  TEST_NUM(13); la t1, t_ebreak; bne s3, t1, fail

  .word 0x0000000b
  CHECK(14, s1, 2)
  CHECK(15, s3, 0x0000000b)

  li s1, -1
  csrr a2, 0x7c0
  CHECK(16, s1, 2)

  li s1, -1
  csrw mhartid, a1
  CHECK(17, s1, 2)

  la a0, buf
  addi a0, a0, 1
  li a1, 77
  lw a1, 0(a0)
  CHECK(18, s1, 4)
  TEST_NUM(19); bne s3, a0, fail
  CHECK(20, a1, 77)

  sh a1, 0(a0)
  CHECK(21, s1, 6)
  TEST_NUM(22); bne s3, a0, fail

  la t2, misaligned_target
  addi t2, t2, 2
  li a1, 55
t_jump:
  jalr a1, 0(t2)
  CHECK(23, s1, 0)
  CHECK(24, a1, 55)
  TEST_NUM(25); la t1, t_jump; bne s2, t1, fail
  TEST_NUM(26); bne s3, t2, fail

  csrsi mstatus, 8
  ecall
  andi s4, s4, 0x88;           CHECK(27, s4, 0x80)
  csrr a2, mstatus
  andi a2, a2, 0x88;           CHECK(28, a2, 0x88)
  csrci mstatus, 8
  j pass

  .align 2
misaligned_target:
  j fail
  j fail

  .align 2
handler:
  csrr s1, mcause
  csrr s2, mepc
  csrr s3, mtval
  csrr s4, mstatus
  csrr t0, mepc
  addi t0, t0, 4
  csrw mepc, t0
  mret
TEST_END

  .section .data
  .align 4
buf:
  .word 0, 0
