// The benchmark's fully-connected kernels (bench/infer.cc), in a header of their
// own so proofs/kernels can prove the same code against TFLite Micro.
//
//   default      TensorFlow Lite Micro's reference FullyConnectedPerChannel
//   BENCH_LOOP   a plain loop over the same arithmetic, calling TFLM's
//                MultiplyByQuantizedMultiplier
//   BENCH_XRQ    the BENCH_LOOP loop with requantization and the clamp done by Xrq
//                instructions; with BENCH_HOST, by the Spike extension's C semantics
#ifndef BENCH_FC_H
#define BENCH_FC_H

#include <stdint.h>

#include <algorithm>

#ifdef BENCH_XRQ
#include "tensorflow/lite/micro/kernels/internal/types.h"
#else
#include "tensorflow/lite/micro/kernels/internal/reference/integer_ops/fully_connected.h"
#endif

namespace {

struct Layer {
  int in, out;
  const int8_t* weights;
  const int32_t* bias;
  const int32_t* multiplier;
  const int* shift;
  int32_t input_offset, output_offset, act_min, act_max;
};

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

#endif  // BENCH_FC_H
