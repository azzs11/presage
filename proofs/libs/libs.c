// Scalar entry points around the RVV requantization helpers of muRISCV-NN
// and NMSIS, compiled unmodified against shim/riscv_vector.h. One lane, so
// each entry point is a function of (x, multiplier, shift).
#include <riscv_vector.h>

int32_t shim_vsra_e(int32_t x, uint32_t s) { return shim_vsra(x, s); }
int32_t shim_vsll_e(int32_t x, uint32_t s) { return shim_vsll(x, s); }

#if defined(LIB_MURISCV)
#define USE_VEXT
#include "muriscv_nn_support_functions.h"

int32_t muriscv_m8(int32_t x, int32_t m, int32_t s) {
  return muriscv_nn_requantize_vec((vint32m8_t){x}, m, s, 1).v;
}
int32_t muriscv_m4(int32_t x, int32_t m, int32_t s) {
  return muriscv_nn_requantize_vint32m4((vint32m4_t){x}, m, s, 1).v;
}
int32_t muriscv_m2(int32_t x, int32_t m, int32_t s) {
  return muriscv_nn_requantize_vint32m2((vint32m2_t){x}, (vint32m2_t){m}, (vint32m2_t){s}, 1).v;
}
#elif defined(LIB_NMSIS)
#define RISCV_MATH_VECTOR_ZVE32X
#include "riscv_nnsupportfunctions.h"

int32_t nmsis_m4(int32_t x, int32_t m, int32_t s) {
  return riscv_nn_requantize_m4_rvv((vint32m4_t){x}, 1, m, s).v;
}
int32_t nmsis_m8(int32_t x, int32_t m, int32_t s) {
  return riscv_nn_requantize_m8_rvv((vint32m8_t){x}, 1, m, s).v;
}
#endif
