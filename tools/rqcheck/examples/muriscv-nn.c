// muRISCV-NN's RVV requantization of an int32m4 vector, one lane (--rvv).
#define USE_VEXT
#include "muriscv_nn_support_functions.h"

int32_t rq(int32_t x, int32_t m, int32_t s) {
  return muriscv_nn_requantize_vint32m4((vint32m4_t){x}, m, s, 1).v;
}
