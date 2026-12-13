# Loads and stores of every width, sign and zero extension, byte lanes.
#include "test.h"

TEST_BEGIN
  la a0, buf
  lw  a1, 0(a0);  CHECK(1, a1, 0x80ff7f01)
  lb  a1, 0(a0);  CHECK(2, a1, 0x01)
  lb  a1, 1(a0);  CHECK(3, a1, 0x7f)
  lb  a1, 2(a0);  CHECK(4, a1, -1)
  lbu a1, 2(a0);  CHECK(5, a1, 0xff)
  lb  a1, 3(a0);  CHECK(6, a1, -128)
  lh  a1, 0(a0);  CHECK(7, a1, 0x7f01)
  lh  a1, 2(a0);  CHECK(8, a1, 0xffff80ff)
  lhu a1, 2(a0);  CHECK(9, a1, 0x80ff)
  li a2, 0x12345678
  sw a2, 4(a0);   lw a1, 4(a0); CHECK(10, a1, 0x12345678)
  li a2, 0xaa
  sb a2, 5(a0);   lw a1, 4(a0); CHECK(11, a1, 0x1234aa78)
  li a2, 0xbeef
  sh a2, 6(a0);   lw a1, 4(a0); CHECK(12, a1, 0xbeefaa78)
  sb a2, 4(a0);   lw a1, 4(a0); CHECK(13, a1, 0xbeefaaef)
  sh a2, 4(a0);   lw a1, 4(a0); CHECK(14, a1, 0xbeefbeef)
  addi a3, a0, 8
  sw a2, -4(a3);  lw a1, 4(a0); CHECK(15, a1, 0xbeef)
  lw x0, 0(a0);   CHECK(16, x0, 0)
TEST_END

  .section .data
  .align 4
buf:
  .word 0x80ff7f01, 0, 0, 0
