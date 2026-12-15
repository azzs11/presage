// One-lane stand-in for <riscv_vector.h>, so library code written with RVV
// intrinsics compiles to plain LLVM that SAW can execute. Each vector holds
// one element; the requantization helpers proved here are lane-wise (no
// slides, gathers or reductions), so one lane covers every lane.
//
// The arithmetic intrinsics call shim_vsmul_rnu, shim_vsra and shim_vsll,
// which libs.saw proves equal to the Spike-checked models in proofs/requant/Rvv.cry.
// Mask-agnostic (_tum) inactive lanes take SHIM_MA_ONES ? all ones : the old
// value; RVV 1.0 section 3.4.3 allows either.
#pragma once
#include <stddef.h>
#include <stdint.h>

#ifndef SHIM_MA_ONES
#define SHIM_MA_ONES 0
#endif

enum { __RISCV_VXRM_RNU = 0, __RISCV_VXRM_RNE = 1, __RISCV_VXRM_RDN = 2, __RISCV_VXRM_ROD = 3 };


// RVV 1.0 section 3.8, roundoff_signed(v, d) for 1 <= d <= 63.
static inline int64_t shim_roundoff(int64_t v, unsigned d, unsigned vxrm) {
  uint64_t u = (uint64_t)v;
  unsigned half = (u >> (d - 1)) & 1;
  unsigned below = d > 1 && (u & ((1ull << (d - 1)) - 1)) != 0;
  unsigned lsb = (u >> d) & 1;
  unsigned r = vxrm == 0 ? half
             : vxrm == 1 ? (half & (below | lsb))
             : vxrm == 2 ? 0
             : ((lsb ^ 1) & (half | below));
  return (v >> d) + r;
}

static inline int32_t shim_vsmul_any(int32_t a, int32_t b, unsigned vxrm) {
  int64_t r = shim_roundoff((int64_t)a * b, 31, vxrm);
  return r > INT32_MAX ? INT32_MAX : r < INT32_MIN ? INT32_MIN : (int32_t)r;
}
// vsmul under rnu, the mode both libraries use. Not inlined, so the proofs
// can replace its calls by its proved specification.
__attribute__((noinline)) static int32_t shim_vsmul_rnu(int32_t a, int32_t b) {
  return shim_vsmul_any(a, b, __RISCV_VXRM_RNU);
}
static inline int32_t shim_vsmul(int32_t a, int32_t b, unsigned vxrm) {
  return vxrm == __RISCV_VXRM_RNU ? shim_vsmul_rnu(a, b) : shim_vsmul_any(a, b, vxrm);
}
static inline int32_t shim_vsra(int32_t x, uint32_t s) { return x >> (s & 31); }
static inline int32_t shim_vsll(int32_t x, uint32_t s) { return (int32_t)((uint32_t)x << (s & 31)); }

static inline int32_t shim_add(int32_t a, int32_t b) { return (int32_t)((uint32_t)a + (uint32_t)b); }
static inline int32_t shim_sub(int32_t a, int32_t b) { return (int32_t)((uint32_t)a - (uint32_t)b); }

#define SHIM_LMUL(L, B)                                                                          \
  typedef struct { int32_t v; } vint32##L##_t;                                                   \
  typedef struct { uint32_t v; } vuint32##L##_t;                                                 \
  typedef struct { _Bool v; } vbool##B##_t;                                                      \
  static inline vint32##L##_t __riscv_vmv_v_x_i32##L(int32_t x, size_t vl) {                    \
    (void)vl; return (vint32##L##_t){x}; }                                                       \
  static inline int32_t __riscv_vmv_x_s_i32##L##_i32(vint32##L##_t a) { return a.v; }           \
  static inline vint32##L##_t __riscv_vsmul_vx_i32##L(vint32##L##_t a, int32_t b, unsigned m,   \
      size_t vl) { (void)vl; return (vint32##L##_t){shim_vsmul(a.v, b, m)}; }                    \
  static inline vint32##L##_t __riscv_vsmul_vv_i32##L(vint32##L##_t a, vint32##L##_t b,         \
      unsigned m, size_t vl) { (void)vl; return (vint32##L##_t){shim_vsmul(a.v, b.v, m)}; }      \
  static inline vint32##L##_t __riscv_vsra_vx_i32##L(vint32##L##_t a, size_t s, size_t vl) {    \
    (void)vl; return (vint32##L##_t){shim_vsra(a.v, (uint32_t)s)}; }                             \
  static inline vint32##L##_t __riscv_vsra_vv_i32##L(vint32##L##_t a, vuint32##L##_t s,         \
      size_t vl) { (void)vl; return (vint32##L##_t){shim_vsra(a.v, s.v)}; }                      \
  static inline vint32##L##_t __riscv_vsll_vx_i32##L(vint32##L##_t a, size_t s, size_t vl) {    \
    (void)vl; return (vint32##L##_t){shim_vsll(a.v, (uint32_t)s)}; }                             \
  static inline vint32##L##_t __riscv_vsll_vv_i32##L(vint32##L##_t a, vuint32##L##_t s,         \
      size_t vl) { (void)vl; return (vint32##L##_t){shim_vsll(a.v, s.v)}; }                      \
  static inline vint32##L##_t __riscv_vand_vx_i32##L(vint32##L##_t a, int32_t b, size_t vl) {   \
    (void)vl; return (vint32##L##_t){a.v & b}; }                                                 \
  static inline vint32##L##_t __riscv_vand_vv_i32##L(vint32##L##_t a, vint32##L##_t b,          \
      size_t vl) { (void)vl; return (vint32##L##_t){a.v & b.v}; }                                \
  static inline vint32##L##_t __riscv_vsub_vx_i32##L(vint32##L##_t a, int32_t b, size_t vl) {   \
    (void)vl; return (vint32##L##_t){shim_sub(a.v, b)}; }                                        \
  static inline vint32##L##_t __riscv_vmax_vx_i32##L(vint32##L##_t a, int32_t b, size_t vl) {   \
    (void)vl; return (vint32##L##_t){a.v > b ? a.v : b}; }                                       \
  static inline vint32##L##_t __riscv_vneg_v_i32##L(vint32##L##_t a, size_t vl) {               \
    (void)vl; return (vint32##L##_t){shim_sub(0, a.v)}; }                                        \
  static inline vuint32##L##_t __riscv_vreinterpret_v_i32##L##_u32##L(vint32##L##_t a) {        \
    return (vuint32##L##_t){(uint32_t)a.v}; }                                                    \
  static inline vbool##B##_t __riscv_vmslt_vx_i32##L##_b##B(vint32##L##_t a, int32_t b,         \
      size_t vl) { (void)vl; return (vbool##B##_t){a.v < b}; }                                   \
  static inline vbool##B##_t __riscv_vmsgt_vv_i32##L##_b##B(vint32##L##_t a, vint32##L##_t b,   \
      size_t vl) { (void)vl; return (vbool##B##_t){a.v > b.v}; }                                 \
  static inline vint32##L##_t __riscv_vadd_vx_i32##L##_tumu(vbool##B##_t k, vint32##L##_t old,  \
      vint32##L##_t a, int32_t b, size_t vl) {                                                   \
    (void)vl; return (vint32##L##_t){k.v ? shim_add(a.v, b) : old.v}; }                          \
  static inline vint32##L##_t __riscv_vadd_vx_i32##L##_tum(vbool##B##_t k, vint32##L##_t old,   \
      vint32##L##_t a, int32_t b, size_t vl) {                                                   \
    (void)vl; return (vint32##L##_t){k.v ? shim_add(a.v, b) : SHIM_MA_ONES ? -1 : old.v}; }

SHIM_LMUL(m2, 16)
SHIM_LMUL(m4, 8)
SHIM_LMUL(m8, 4)

// Declared only, for other helpers in the same headers (memcpy, memset);
// the proved functions do not call them, so no definition is linked.
typedef struct { int8_t v; } vint8m8_t;
size_t __riscv_vsetvl_e8m8(size_t avl);
vint8m8_t __riscv_vle8_v_i8m8(const int8_t *p, size_t vl);
void __riscv_vse8_v_i8m8(int8_t *p, vint8m8_t v, size_t vl);
vint8m8_t __riscv_vmv_v_x_i8m8(int8_t x, size_t vl);
