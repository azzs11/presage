// The benchmark: a fully-connected int8 model (the 64-32-10 MLP, or MLPerf Tiny's
// AD01) on BENCH_IMAGES test inputs, bare metal.
//
// BENCH_DATA names the header bench/golden.cc wrote for the model and the rounding
// mode the program is built with (TFLITE_SINGLE_ROUNDING or not): the layers'
// tensors, multipliers and shifts, the forward pass, the inputs, and TFLM's
// reference outputs.
//
// Kernels (bench/fc.h): TFLM's reference FullyConnectedPerChannel by default;
// BENCH_LOOP, a plain loop calling TFLM's MultiplyByQuantizedMultiplier, the
// control for BENCH_XRQ; BENCH_XRQ, that loop with requantization and the clamp
// done by Xrq instructions (for double rounding sll, rq.mulh, rq.rshr; for single
// rounding csrw rqshift, rq.mulsr; then rq.clip).
//
// Before each image the program stores its index + 1 to `bench_marker`, and
// stores 0 after it; the simulator counts the cycles in between. main returns the
// number of output bytes that differ from TFLM's reference, at most 255: 0 is a pass.
#include <stdint.h>

#include BENCH_DATA
#include "fc.h"

// In .data, not .bss: the start-up code's clearing of .bss must not store to it.
#ifdef __riscv
__attribute__((section(".data")))
#endif
volatile uint32_t bench_marker = 0;

namespace {

#define BENCH_LAYER(i)                                                                 \
  const Layer L##i = {L##i##_IN,           L##i##_OUT,           L##i##_WEIGHTS,           \
                      L##i##_BIAS,         L##i##_MULTIPLIER,    L##i##_SHIFT,             \
                      L##i##_INPUT_OFFSET, L##i##_OUTPUT_OFFSET, L##i##_ACT_MIN, L##i##_ACT_MAX};
BENCH_LAYER_LIST(BENCH_LAYER)

}  // namespace

extern "C" int main() {
  int wrong = 0;
  for (int i = 0; i < BENCH_IMAGES; ++i) {
    int8_t out[BENCH_OUT];
    bench_marker = i + 1;
    BENCH_FORWARD(layer, &BENCH_INPUTS[i * BENCH_IN], out);
    bench_marker = 0;
    for (int k = 0; k < BENCH_OUT; ++k) wrong += out[k] != BENCH_EXPECTED[i * BENCH_OUT + k];
  }
  return wrong > 255 ? 255 : wrong;  // an exit status keeps 8 bits: never let it wrap to 0
}
