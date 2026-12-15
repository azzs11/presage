// NMSIS-NN's RVV requantization of an int32m4 vector, one lane (--rvv).
#include <riscv_vector.h>  // NMSIS gets this from its core header
#define RISCV_MATH_VECTOR_ZVE32X
#include "riscv_nnsupportfunctions.h"

int32_t rq(int32_t x, int32_t m, int32_t s) { return riscv_nn_requantize_m4_rvv((vint32m4_t){x}, 1, m, s).v; }
