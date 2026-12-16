/* C entry point for CMSIS-NN's arm_fully_connected_s8 (pure C path: no DSP or
 * MVE), unmodified, at the fixed shape KERNEL_IN x KERNEL_OUT, with the same
 * arguments as kernels.cc's kernel_fc but one multiplier and shift for the
 * tensor (CMSIS-NN's fully-connected s8 is per tensor). The two library
 * sources are included whole so one translation unit holds every body. */
#include <stddef.h>

#include "Source/FullyConnectedFunctions/arm_fully_connected_s8.c"
#include "Source/NNSupportFunctions/arm_nn_vec_mat_mult_t_s8.c"

void cmsis_fc(const int8_t *input, const int8_t *weights, const int32_t *bias,
              int32_t multiplier, int32_t shift, int32_t input_offset, int32_t output_offset,
              int32_t act_min, int32_t act_max, int8_t *output) {
  const cmsis_nn_context ctx = {NULL, 0};
  const cmsis_nn_fc_params fc = {input_offset, 0, output_offset, {act_min, act_max}};
  const cmsis_nn_per_tensor_quant_params q = {multiplier, shift};
  const cmsis_nn_dims in = {1, 1, 1, KERNEL_IN}, filter = {KERNEL_IN, 1, 1, KERNEL_OUT},
                      bias_dims = {1, 1, 1, KERNEL_OUT}, out = {1, 1, 1, KERNEL_OUT};
  arm_fully_connected_s8(&ctx, &fc, &q, &in, input, &filter, weights, &bias_dims, bias, &out,
                         output);
}
