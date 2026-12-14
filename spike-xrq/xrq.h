/* Xrq instruction semantics (proofs/requant/Xrq.cry is the specification).
 * Shared by the Spike extension and the proof that this C matches the spec.
 * Right shifts of negative values are arithmetic, as clang and GCC define them.
 */
#ifndef XRQ_H
#define XRQ_H

#include <stdint.h>

#define XRQ_OPCODE 0x0b
#define XRQ_MASK 0xfe00707fu
#define XRQ_MATCH(funct3) (((uint32_t)(funct3) << 12) | XRQ_OPCODE)
#define XRQ_RQSHIFT 0x7c0

/* rq.mulh: round(a * b / 2^31), ties toward +inf; MIN * MIN gives MAX. */
static inline uint32_t xrq_mulh(uint32_t a, uint32_t b) {
  if (a == 0x80000000u && b == 0x80000000u) return 0x7fffffffu;
  int64_t p = (int64_t)(int32_t)a * (int64_t)(int32_t)b;
  return (uint32_t)((p + ((int64_t)1 << 30)) >> 31);
}

/* rq.rshr: round(a / 2^e), e = b[4:0], ties away from zero. */
static inline uint32_t xrq_rshr(uint32_t a, uint32_t b) {
  unsigned e = b & 31u;
  if (e == 0) return a;
  int32_t x = (int32_t)a;
  uint32_t rem = a & ((1u << e) - 1u);
  uint32_t half = 1u << (e - 1u);
  int up = rem > half || (rem == half && x >= 0);
  return (uint32_t)((x >> e) + up);
}

/* The shift rq.mulsr uses: rqshift clamped to -31..30. */
static inline int32_t xrq_shift(uint32_t rqshift) {
  int32_t s = (int32_t)rqshift;
  return s < -31 ? -31 : s > 30 ? 30 : s;
}

/* rq.mulsr: round(a * b / 2^(31 - shift)), ties toward +inf, clipped to int32. */
static inline uint32_t xrq_mulsr(uint32_t a, uint32_t b, uint32_t rqshift) {
  int ts = 31 - xrq_shift(rqshift);
  int64_t p = (int64_t)(int32_t)a * (int64_t)(int32_t)b;
  int64_t r = (p + ((int64_t)1 << (ts - 1))) >> ts;
  if (r > INT32_MAX) return 0x7fffffffu;
  if (r < INT32_MIN) return 0x80000000u;
  return (uint32_t)r;
}

/* rq.clip: min(max(a, sext(b[15:0])), sext(b[31:16])). */
static inline uint32_t xrq_clip(uint32_t a, uint32_t b) {
  int32_t x = (int32_t)a;
  int32_t lo = (int16_t)(uint16_t)(b & 0xffffu);
  int32_t hi = (int16_t)(uint16_t)(b >> 16);
  int32_t y = x < lo ? lo : x;
  return (uint32_t)(y > hi ? hi : y);
}

#endif
