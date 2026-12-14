// The benchmark: the 64-32-10 MLP on BENCH_IMAGES test images, bare metal.
//
// BENCH_DATA names the header bench/golden.cc wrote for the rounding mode the
// program is built with (TFLITE_SINGLE_ROUNDING or not): the layers' tensors,
// multipliers and shifts, the input images, and TFLM's reference outputs.
//
// Kernels:
//   default      TensorFlow Lite Micro's reference FullyConnectedPerChannel,
//                unmodified, with its MultiplyByQuantizedMultiplier
//   BENCH_LOOP   a plain loop over the same arithmetic, calling TFLM's
//                MultiplyByQuantizedMultiplier: the control for BENCH_XRQ
//   BENCH_XRQ    the BENCH_LOOP loop with requantization and the activation clamp
//                done by Xrq instructions: for double rounding sll, rq.mulh, rq.rshr;
//                for single rounding csrw rqshift, rq.mulsr (proofs/requant,
//                R3 and R4); then rq.clip
//
// Before each image the program stores its index + 1 to `bench_marker`, and
// stores 0 after it; the simulator counts the cycles in between. main returns the
// number of output bytes that differ from TFLM's reference, at most 255: 0 is a pass.
#include <stdint.h>

#include <algorithm>

#include BENCH_DATA

#ifdef BENCH_XRQ
#include "tensorflow/lite/micro/kernels/internal/types.h"
#else
#include "tensorflow/lite/micro/kernels/internal/reference/integer_ops/fully_connected.h"
#endif

// In .data, not .bss: the start-up code's clearing of .bss must not store to it.
#ifdef __riscv
__attribute__((section(".data")))
#endif
volatile uint32_t bench_marker = 0;

namespace {

struct Layer {
  int in, out;
  const int8_t* weights;
  const int32_t* bias;
  const int32_t* multiplier;
  const int* shift;
  int32_t input_offset, output_offset, act_min, act_max;
};

const Layer L1 = {L1_IN, L1_OUT, L1_WEIGHTS, L1_BIAS, L1_MULTIPLIER, L1_SHIFT,
                  L1_INPUT_OFFSET, L1_OUTPUT_OFFSET, L1_ACT_MIN, L1_ACT_MAX};
const Layer L2 = {L2_IN, L2_OUT, L2_WEIGHTS, L2_BIAS, L2_MULTIPLIER, L2_SHIFT,
                  L2_INPUT_OFFSET, L2_OUTPUT_OFFSET, L2_ACT_MIN, L2_ACT_MAX};

#ifdef BENCH_XRQ

#ifdef BENCH_HOST
// Host check of this kernel (bench/run.sh): the instructions are replaced by the Spike
// extension's C semantics, proved equal to proofs/requant/Xrq.cry (impl.saw, S1-S4).
#include "xrq.h"
[[maybe_unused]] uint32_t host_rqshift;
#define RQ(f3, a, b) RQ_HOST_##f3(a, b)
#define RQ_HOST_0(a, b) static_cast<int32_t>(xrq_mulh(a, b))
#define RQ_HOST_1(a, b) static_cast<int32_t>(xrq_rshr(a, b))
#define RQ_HOST_2(a, b) static_cast<int32_t>(xrq_mulsr(a, b, host_rqshift))
#define RQ_HOST_3(a, b) static_cast<int32_t>(xrq_clip(a, b))
#define SET_RQSHIFT(v) (host_rqshift = static_cast<uint32_t>(v))
#else
#define SET_RQSHIFT(v) asm volatile("csrw 0x7c0, %0" : : "r"(v))
#define RQ(f3, a, b)                                                          \
  ({                                                                         \
    int32_t r_;                                                              \
    asm volatile(".insn r 0x0b, " #f3 ", 0, %0, %1, %2" : "=r"(r_) : "r"(a), "r"(b)); \
    r_;                                                                      \
  })
#endif
#endif  // BENCH_XRQ

#if defined(BENCH_XRQ) || defined(BENCH_LOOP)

void layer(const Layer& l, const int8_t* in, int8_t* out) {
#ifdef BENCH_XRQ
  // rq.clip bounds: low half the minimum, high half the maximum.
  const int32_t bounds = (l.act_max << 16) | (l.act_min & 0xffff);
#endif
  for (int c = 0; c < l.out; ++c) {
    int32_t acc = 0;
    for (int d = 0; d < l.in; ++d) {
      int32_t input_val = in[d];
      int32_t filter_val = l.weights[c * l.in + d];
      acc += filter_val * (input_val + l.input_offset);
    }
    acc += l.bias[c];
    const int shift = l.shift[c];
#ifndef BENCH_XRQ
    int32_t scaled = tflite::MultiplyByQuantizedMultiplier(acc, l.multiplier[c], shift);
    scaled = std::min(std::max(scaled + l.output_offset, l.act_min), l.act_max);
    out[c] = static_cast<int8_t>(scaled);
#else
#ifdef TFLITE_SINGLE_ROUNDING
    SET_RQSHIFT(shift);
    int32_t scaled = RQ(2, acc, l.multiplier[c]);
#else
    const int left = shift > 0 ? shift : 0;
    const int right = shift > 0 ? 0 : -shift;
    const int32_t shifted = static_cast<int32_t>(static_cast<uint32_t>(acc) << left);  // sll
    int32_t scaled = RQ(1, RQ(0, shifted, l.multiplier[c]), right);
#endif
    out[c] = static_cast<int8_t>(RQ(3, scaled + l.output_offset, bounds));
#endif
  }
}

#else

void layer(const Layer& l, const int8_t* in, int8_t* out) {
  tflite::FullyConnectedParams p{};
  p.input_offset = l.input_offset;
  p.weights_offset = 0;
  p.output_offset = l.output_offset;
  p.quantized_activation_min = l.act_min;
  p.quantized_activation_max = l.act_max;
  const int32_t in_dims[] = {1, l.in}, filter_dims[] = {l.out, l.in}, bias_dims[] = {l.out},
                out_dims[] = {1, l.out};
  tflite::RuntimeShape is(2, in_dims), fs(2, filter_dims), bs(1, bias_dims), os(2, out_dims);
  tflite::micro::reference_integer_ops::FullyConnectedPerChannel<int8_t, int8_t, int8_t, int32_t>(
      p, l.multiplier, l.shift, is, in, fs, l.weights, bs, l.bias, os, out);
}

#endif

}  // namespace

extern "C" int main() {
  int wrong = 0;
  for (int i = 0; i < BENCH_IMAGES; ++i) {
    int8_t hidden[L1_OUT], out[L2_OUT];
    bench_marker = i + 1;
    layer(L1, &BENCH_INPUTS[i * L1_IN], hidden);
    layer(L2, hidden, out);
    bench_marker = 0;
    for (int k = 0; k < L2_OUT; ++k) wrong += out[k] != BENCH_EXPECTED[i * L2_OUT + k];
  }
  return wrong > 255 ? 255 : wrong;  // an exit status keeps 8 bits: never let it wrap to 0
}
