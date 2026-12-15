// CMSIS-NN's arm_nn_requantize. Build with -DCMSIS_NN_USE_SINGLE_ROUNDING
// and --rounding single for its single-rounding variant.
#include "arm_nnsupportfunctions.h"

int32_t rq(int32_t x, int32_t m, int32_t s) { return arm_nn_requantize(x, m, s); }
