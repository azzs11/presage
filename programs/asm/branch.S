# Conditional branches, jal and jalr link values, and two small loops.
#include "test.h"

TEST_BEGIN
  li a1, -1
  li a2, 1
  TEST_NUM(1);  beq  a1, a1, 1f; j fail; 1:
  TEST_NUM(2);  beq  a1, a2, fail
  TEST_NUM(3);  bne  a1, a2, 1f; j fail; 1:
  TEST_NUM(4);  bne  a1, a1, fail
  TEST_NUM(5);  blt  a1, a2, 1f; j fail; 1:
  TEST_NUM(6);  blt  a2, a1, fail
  TEST_NUM(7);  bge  a2, a1, 1f; j fail; 1:
  TEST_NUM(8);  bge  a1, a2, fail
  TEST_NUM(9);  bge  a1, a1, 1f; j fail; 1:
  TEST_NUM(10); bltu a2, a1, 1f; j fail; 1:
  TEST_NUM(11); bltu a1, a2, fail
  TEST_NUM(12); bgeu a1, a2, 1f; j fail; 1:
  TEST_NUM(13); bgeu a2, a1, fail

  TEST_NUM(14)
  jal t0, jal_target
jal_link:
  j fail
jal_target:
  la t1, jal_link
  bne t0, t1, fail

  TEST_NUM(15)
  la t2, jalr_target
  jalr t0, 0(t2)
jalr_link:
  j fail
jalr_target:
  la t1, jalr_link
  bne t0, t1, fail

  TEST_NUM(16)
  la t2, jalr_odd_target
  jalr t0, 1(t2)
  j fail
jalr_odd_target:

  TEST_NUM(17)
  la t0, jalr_same_target
  jalr t0, 0(t0)
jalr_same_link:
  j fail
jalr_same_target:
  la t1, jalr_same_link
  bne t0, t1, fail

  li a3, 0
  li a4, 1
  li a5, 101
1:
  add a3, a3, a4
  addi a4, a4, 1
  bne a4, a5, 1b
  CHECK(18, a3, 5050)

  li a3, 0
  li a4, 1
  li a5, 10
1:
  add t0, a3, a4
  mv a3, a4
  mv a4, t0
  addi a5, a5, -1
  bnez a5, 1b
  CHECK(19, a3, 55)
TEST_END
