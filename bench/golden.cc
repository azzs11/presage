// Host reference for the benchmark: TensorFlow Lite Micro's own code, unmodified.
//
// Reads build/bench/model.h (written by bench/model.py), computes each layer's
// per-channel multipliers and shifts as TFLM's CalculateOpDataFullyConnected does
// (micro/kernels/fully_connected_common.cc) with TFLM's QuantizeMultiplier, runs
// TFLM's reference FullyConnectedPerChannel on every test image, and compares the
// outputs with the TFLite interpreter's. Then writes the header the bare-metal
// benchmark is built from: the layers' tensors and parameters, and the first N
// test images with the reference outputs they must produce.
//
// Built twice by bench/run.sh: TFLM's default double rounding, and with
// TFLITE_SINGLE_ROUNDING=1.
//
// Usage: golden <images-for-the-core> <output-header>
#include <cstdio>
#include <cstdlib>
#include <vector>

#include "model.h"
#include "tensorflow/lite/micro/kernels/internal/quantization_util.h"
#include "tensorflow/lite/micro/kernels/internal/reference/integer_ops/fully_connected.h"

namespace {

struct Layer {
  int in, out;
  bool relu;
  const int8_t* weights;
  const int32_t* bias;
  float input_scale, output_scale;
  const float* weight_scales;
  int32_t input_zp, output_zp;
  std::vector<int32_t> multiplier;
  std::vector<int> shift;
  int32_t act_min, act_max;
};

void prepare(Layer& l) {
  for (int i = 0; i < l.out; ++i) {
    // As CalculateOpDataFullyConnected, per channel.
    const double filter_scale = static_cast<double>(l.weight_scales[i]);
    const double effective = static_cast<double>(l.input_scale) * filter_scale /
                             static_cast<double>(l.output_scale);
    int32_t significand;
    int shift;
    tflite::micro::QuantizeMultiplier(effective, &significand, &shift);
    l.multiplier.push_back(significand);
    l.shift.push_back(shift);
  }
  // As CalculateActivationRangeQuantizedImpl: ReLU's lower bound is the quantized 0.0,
  // which is the output zero point.
  l.act_min = l.relu ? std::max<int32_t>(-128, l.output_zp) : -128;
  l.act_max = 127;
}

void run(const Layer& l, const int8_t* in, int8_t* out) {
  tflite::FullyConnectedParams p{};
  p.input_offset = -l.input_zp;
  p.weights_offset = 0;
  p.output_offset = l.output_zp;
  p.quantized_activation_min = l.act_min;
  p.quantized_activation_max = l.act_max;
  // RuntimeShape has no initializer-list constructor: give each shape's dimensions explicitly.
  const int32_t in_dims[] = {1, l.in}, filter_dims[] = {l.out, l.in}, bias_dims[] = {l.out},
                out_dims[] = {1, l.out};
  tflite::RuntimeShape is(2, in_dims), fs(2, filter_dims), bs(1, bias_dims), os(2, out_dims);
  tflite::micro::reference_integer_ops::FullyConnectedPerChannel<int8_t, int8_t, int8_t, int32_t>(
      p, l.multiplier.data(), l.shift.data(), is, in, fs, l.weights, bs, l.bias, os, out);
}

void array(FILE* f, const char* type, const char* name, const int64_t* v, size_t n) {
  std::fprintf(f, "static const %s %s[%zu] = {", type, name, n);
  for (size_t i = 0; i < n; ++i) std::fprintf(f, "%s%lld", i ? "," : "", (long long)v[i]);
  std::fprintf(f, "};\n");
}

template <typename T>
void array(FILE* f, const char* type, const char* name, const T* v, size_t n) {
  std::vector<int64_t> w(v, v + n);
  array(f, type, name, w.data(), n);
}

}  // namespace

int main(int argc, char** argv) {
  if (argc != 3) {
    std::fprintf(stderr, "usage: golden <images-for-the-core> <output-header>\n");
    return 2;
  }
  const int n_core = std::atoi(argv[1]);
#ifdef TFLITE_SINGLE_ROUNDING
  const char* mode = "single";
#else
  const char* mode = "double";
#endif
  Layer l1{L1_IN, L1_OUT, L1_RELU != 0, L1_WEIGHTS, L1_BIAS, L1_INPUT_SCALE, L1_OUTPUT_SCALE,
           L1_WEIGHT_SCALES, L1_INPUT_ZP, L1_OUTPUT_ZP, {}, {}, 0, 0};
  Layer l2{L2_IN, L2_OUT, L2_RELU != 0, L2_WEIGHTS, L2_BIAS, L2_INPUT_SCALE, L2_OUTPUT_SCALE,
           L2_WEIGHT_SCALES, L2_INPUT_ZP, L2_OUTPUT_ZP, {}, {}, 0, 0};
  prepare(l1);
  prepare(l2);

  std::vector<int8_t> expected(MODEL_TESTS * L2_OUT);
  int differ = 0, differ_ref = 0, correct = 0;
  for (int t = 0; t < MODEL_TESTS; ++t) {
    int8_t hidden[L1_OUT];
    int8_t* out = &expected[t * L2_OUT];
    run(l1, &TEST_INPUTS[t * L1_IN], hidden);
    run(l2, hidden, out);
    bool same = true, same_ref = true;
    int best = 0;
    for (int k = 0; k < L2_OUT; ++k) {
      if (out[k] != INTERPRETER_OUTPUTS[t * L2_OUT + k]) same = false;
      if (out[k] != INTERPRETER_REFERENCE_OUTPUTS[t * L2_OUT + k]) same_ref = false;
      if (out[k] > out[best]) best = k;
    }
    differ += !same;
    differ_ref += !same_ref;
    correct += best == TEST_LABELS[t];
  }
  std::printf("%s rounding: TFLM reference on %d test images: accuracy %d/%d; images "
              "differing from the TFLite interpreter: %d (default kernels), %d (reference "
              "kernels)\n",
              mode, MODEL_TESTS, correct, MODEL_TESTS, differ, differ_ref);

  if (n_core < 1 || n_core > MODEL_TESTS) return 2;
  FILE* f = std::fopen(argv[2], "w");
  if (!f) return 1;
  std::fprintf(f, "// Generated by bench/golden.cc (%s rounding). Do not edit.\n", mode);
  std::fprintf(f, "#include <stdint.h>\n#define BENCH_IMAGES %d\n", n_core);
  const Layer* ls[] = {&l1, &l2};
  for (int i = 0; i < 2; ++i) {
    const Layer& l = *ls[i];
    char name[64];
    std::fprintf(f, "#define L%d_IN %d\n#define L%d_OUT %d\n", i + 1, l.in, i + 1, l.out);
    std::fprintf(f, "#define L%d_INPUT_OFFSET %d\n#define L%d_OUTPUT_OFFSET %d\n", i + 1,
                 -l.input_zp, i + 1, l.output_zp);
    std::fprintf(f, "#define L%d_ACT_MIN %d\n#define L%d_ACT_MAX %d\n", i + 1, l.act_min, i + 1,
                 l.act_max);
    std::snprintf(name, sizeof name, "L%d_WEIGHTS", i + 1);
    array(f, "int8_t", name, l.weights, size_t(l.in) * l.out);
    std::snprintf(name, sizeof name, "L%d_BIAS", i + 1);
    array(f, "int32_t", name, l.bias, l.out);
    std::snprintf(name, sizeof name, "L%d_MULTIPLIER", i + 1);
    array(f, "int32_t", name, l.multiplier.data(), l.out);
    std::snprintf(name, sizeof name, "L%d_SHIFT", i + 1);
    array(f, "int", name, l.shift.data(), l.out);
  }
  array(f, "int8_t", "BENCH_INPUTS", TEST_INPUTS, size_t(n_core) * L1_IN);
  array(f, "int8_t", "BENCH_EXPECTED", expected.data(), size_t(n_core) * L2_OUT);
  std::fclose(f);
  return 0;
}
