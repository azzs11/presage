# Xrq instructions: values at the rounding and saturation edges, and the
# pipeline hazards around them (forwarding, load-use, rqshift writes).
#include "test.h"
#include "xrq.h"

TEST_BEGIN

  # rq.mulh: round(a * b / 2^31), ties toward +inf
  li a0, 0x40000000          # 0.5 * 0.5 = 0.25
  li a1, 0x40000000
  RQ_MULH(a2, a0, a1)
  CHECK(1, a2, 0x20000000)
  li a0, 0x80000000          # MIN * MIN saturates
  RQ_MULH(a2, a0, a0)
  CHECK(2, a2, 0x7fffffff)
  li a1, 0x40000000          # -1 * 0.5
  RQ_MULH(a2, a0, a1)
  CHECK(3, a2, 0xc0000000)
  li a0, 1                   # 1 * 2^30 / 2^31 = 0.5, rounds to 1
  RQ_MULH(a2, a0, a1)
  CHECK(4, a2, 1)
  li a0, -1                  # -0.5 rounds to 0
  RQ_MULH(a2, a0, a1)
  CHECK(5, a2, 0)

  # rq.rshr: round(a / 2^e), ties away from zero
  li a0, -3                  # -1.5 -> -2
  li a1, 1
  RQ_RSHR(a2, a0, a1)
  CHECK(10, a2, -2)
  li a0, 3                   # 1.5 -> 2
  RQ_RSHR(a2, a0, a1)
  CHECK(11, a2, 2)
  li a0, -5                  # -1.25 -> -1
  li a1, 2
  RQ_RSHR(a2, a0, a1)
  CHECK(12, a2, -1)
  li a0, -6                  # -1.5 -> -2
  RQ_RSHR(a2, a0, a1)
  CHECK(13, a2, -2)
  li a0, 1234                # shift 0 leaves the value
  RQ_RSHR(a2, a0, zero)
  CHECK(14, a2, 1234)
  li a0, 8                   # only rs2[4:0] counts: 33 -> 1
  li a1, 33
  RQ_RSHR(a2, a0, a1)
  CHECK(15, a2, 4)
  li a0, 0xc0000000          # -2^30 / 2^31 = -0.5 -> -1
  li a1, 31
  RQ_RSHR(a2, a0, a1)
  CHECK(16, a2, -1)
  li a0, 0x7fffffff          # just under 1 -> 1
  RQ_RSHR(a2, a0, a1)
  CHECK(17, a2, 1)

  # rq.mulsr: round(a * b / 2^(31 - rqshift)), clipped
  csrw RQSHIFT, zero
  li a0, 0x40000000
  RQ_MULSR(a2, a0, a0)       # rqshift written just before: stall path
  CHECK(20, a2, 0x20000000)
  li a0, 0x80000000          # MIN * MIN = 2^31 after the shift: clipped
  RQ_MULSR(a2, a0, a0)
  CHECK(21, a2, 0x7fffffff)
  li t0, -1
  csrw RQSHIFT, t0
  li a0, 0x40000000          # 2^60 / 2^32
  RQ_MULSR(a2, a0, a0)
  CHECK(22, a2, 0x10000000)
  li t0, 100                 # clamped to 30 on use: divide by 2
  csrw RQSHIFT, t0
  csrr a3, RQSHIFT           # the CSR itself keeps 100
  CHECK(23, a3, 100)
  li a0, 3                   # 1.5 -> 2
  li a1, 1
  RQ_MULSR(a2, a0, a1)
  CHECK(24, a2, 2)
  li a0, 0x40000000          # 2^32 / 2 = 2^31: clipped
  li a1, 4
  RQ_MULSR(a2, a0, a1)
  CHECK(25, a2, 0x7fffffff)
  li t0, -100                # clamped to -31: divide by 2^62
  csrw RQSHIFT, t0
  li a0, 0x80000000
  RQ_MULSR(a2, a0, a0)
  CHECK(26, a2, 1)
  csrrwi zero, RQSHIFT, 0    # immediate form, then set bits with csrrs
  li t0, 2
  csrrs zero, RQSHIFT, t0    # rqshift = 2: multiply by 4, divide by 2^31
  li a0, 0x40000000
  li a1, 1
  RQ_MULSR(a2, a0, a1)       # 2^30 * 4 / 2^31 = 2
  CHECK(27, a2, 2)

  # rq.clip: min(max(a, lo), hi), lo = rs2[15:0], hi = rs2[31:16]
  li a1, 0x007fff80          # lo -128, hi 127
  li a0, 200
  RQ_CLIP(a2, a0, a1)
  CHECK(30, a2, 127)
  li a0, -200
  RQ_CLIP(a2, a0, a1)
  CHECK(31, a2, -128)
  li a0, 5
  RQ_CLIP(a2, a0, a1)
  CHECK(32, a2, 5)
  li a1, 0xfff6000a          # lo 10 above hi -10: hi wins
  RQ_CLIP(a2, zero, a1)
  CHECK(33, a2, -10)

  # Forwarding: each result feeds the next instruction directly
  li a0, 0x40000000
  RQ_MULH(a2, a0, a0)        # 0x20000000
  RQ_RSHR(a3, a2, a1)        # a1 = 0xfff6000a: shift 10 -> 0x80000
  addi a4, a3, 1
  CHECK(40, a4, 0x80001)
  la t1, data
  lw a0, 0(t1)               # load-use into an Xrq instruction
  RQ_RSHR(a2, a0, a0)        # data = 0x00000021: shift 1 -> 0x10 (16.5 -> 17)
  CHECK(41, a2, 17)
  RQ_MULH(zero, a0, a0)      # rd = x0 stays zero
  CHECK(42, zero, 0)

TEST_END

  .data
  .align 2
data:
  .word 0x00000021
