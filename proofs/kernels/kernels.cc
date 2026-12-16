// C entry point for one of the benchmark's fully-connected kernels (bench/fc.h),
// at a fixed shape (KERNEL_IN inputs, KERNEL_OUT outputs), so kernels.saw can
// name it. The kernel is chosen as in the benchmark: TFLite Micro's reference
// FullyConnectedPerChannel by default, BENCH_LOOP or BENCH_XRQ (with BENCH_HOST:
// the Spike extension's C semantics in place of the instructions).
// common.cc is included whole so one translation unit holds every body.
#include "tensorflow/lite/micro/kernels/internal/common.cc"
#include "bench/fc.h"

extern "C" void kernel_fc(const int8_t* input, const int8_t* weights, const int32_t* bias,
                          const int32_t* multiplier, const int* shift, int32_t input_offset,
                          int32_t output_offset, int32_t act_min, int32_t act_max,
                          int8_t* output) {
  const Layer l = {KERNEL_IN,  KERNEL_OUT,   weights,       bias,    multiplier,
                   shift,      input_offset, output_offset, act_min, act_max};
  layer(l, input, output);
}
