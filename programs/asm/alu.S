# Register-register and immediate arithmetic, shifts, compares, lui, auipc.
#include "test.h"

TEST_BEGIN
  li a1, 7
  li a2, -3
  add  a3, a1, a2;  CHECK(1, a3, 4)
  sub  a3, a1, a2;  CHECK(2, a3, 10)
  sub  a3, a2, a1;  CHECK(3, a3, -10)
  li a4, 0x0ff0
  li a5, 0x00ff
  and  a3, a4, a5;  CHECK(4, a3, 0x00f0)
  or   a3, a4, a5;  CHECK(5, a3, 0x0fff)
  xor  a3, a4, a5;  CHECK(6, a3, 0x0f0f)
  slt  a3, a2, a1;  CHECK(7, a3, 1)
  slt  a3, a1, a2;  CHECK(8, a3, 0)
  sltu a3, a2, a1;  CHECK(9, a3, 0)
  sltu a3, a1, a2;  CHECK(10, a3, 1)
  li a6, 0x80000001
  sll  a3, a6, a1;  CHECK(11, a3, 0x00000080)
  srl  a3, a6, a1;  CHECK(12, a3, 0x01000000)
  sra  a3, a6, a1;  CHECK(13, a3, 0xff000000)
  li a7, 33
  sll  a3, a1, a7;  CHECK(14, a3, 14)
  addi  a3, a1, -8;     CHECK(15, a3, -1)
  slti  a3, a2, -2;     CHECK(16, a3, 1)
  sltiu a3, a1, -1;     CHECK(17, a3, 1)
  xori  a3, a1, -1;     CHECK(18, a3, -8)
  ori   a3, a4, 0x00f;  CHECK(19, a3, 0x0fff)
  andi  a3, a4, 0x0f0;  CHECK(20, a3, 0x0f0)
  slli  a3, a6, 31;     CHECK(21, a3, 0x80000000)
  srli  a3, a6, 31;     CHECK(22, a3, 1)
  srai  a3, a6, 31;     CHECK(23, a3, 0xffffffff)
  lui   a3, 0xabcde;    CHECK(24, a3, 0xabcde000)
  TEST_NUM(25)
here:
  auipc a3, 1
  la a4, here
  li t5, 0x1000
  add a4, a4, t5
  bne a3, a4, fail
  add x0, a1, a1;       CHECK(26, x0, 0)
TEST_END
