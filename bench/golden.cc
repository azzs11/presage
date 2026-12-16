// Host reference for the benchmark: TensorFlow Lite Micro's own code, unmodified.
//
// Reads the model header (bench/model.py or bench/ad.py; MODEL_HEADER, default
// model.h), computes each layer's
// per-channel multipliers and shifts as TFLM's CalculateOpDataFullyConnected does
// (micro/kernels/fully_connected_common.cc) with TFLM's QuantizeMultiplier, runs
// TFLM's reference FullyConnectedPerChannel on every test input, and compares the
// outputs with the TFLite interpreter's. Then writes the header the bare-metal
// benchmark is built from: the layers' tensors and parameters, the forward pass
// as a sequence of layer calls, and the first N test inputs with the reference
// outputs they must produce.
//
// Built twice by bench/run.sh: TFLM's default double rounding, and with
// TFLITE_SINGLE_ROUNDING=1.
//
// Usage: golden <images-for-the-core> <output-header>
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <vector>

#ifndef MODEL_HEADER
#define MODEL_HEADER "model.h"
#endif
#include MODEL_HEADER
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
#define MODEL_LAYER(i)                                                                  \
  Layer{L##i##_IN,         L##i##_OUT,         L##i##_RELU != 0, L##i##_WEIGHTS, L##i##_BIAS, \
        L##i##_INPUT_SCALE, L##i##_OUTPUT_SCALE, L##i##_WEIGHT_SCALES, L##i##_INPUT_ZP,       \
        L##i##_OUTPUT_ZP,  {},                 {},               0,              0},
  std::vector<Layer> layers = {MODEL_LAYER_LIST(MODEL_LAYER)};
  for (Layer& l : layers) prepare(l);
  const int n_in = layers.front().in, n_out = layers.back().out;

  std::vector<int8_t> expected(size_t(MODEL_TESTS) * n_out);
  int differ = 0, differ_ref = 0;
  [[maybe_unused]] int correct = 0;
  for (int t = 0; t < MODEL_TESTS; ++t) {
    std::vector<int8_t> a(&TEST_INPUTS[size_t(t) * n_in], &TEST_INPUTS[size_t(t) * n_in] + n_in);
    for (const Layer& l : layers) {
      std::vector<int8_t> b(l.out);
      run(l, a.data(), b.data());
      a.swap(b);
    }
    int8_t* out = &expected[size_t(t) * n_out];
    std::copy(a.begin(), a.end(), out);
    bool same = true, same_ref = true;
    int best = 0;
    for (int k = 0; k < n_out; ++k) {
      if (out[k] != INTERPRETER_OUTPUTS[size_t(t) * n_out + k]) same = false;
      if (out[k] != INTERPRETER_REFERENCE_OUTPUTS[size_t(t) * n_out + k]) same_ref = false;
      if (out[k] > out[best]) best = k;
    }
    differ += !same;
    differ_ref += !same_ref;
#ifdef MODEL_HAS_LABELS
    correct += best == TEST_LABELS[t];
#endif
  }
#ifdef MODEL_HAS_LABELS
  std::printf("%s rounding: TFLM reference on %d test images: accuracy %d/%d; images "
              "differing from the TFLite interpreter: %d (default kernels), %d (reference "
              "kernels)\n",
              mode, MODEL_TESTS, correct, MODEL_TESTS, differ, differ_ref);
#else
  // Without labels (AD01) also how far apart: output bytes that differ, and by how much.
  long bytes = 0;
  int worst = 0;
  for (size_t k = 0; k < expected.size(); ++k) {
    const int d = std::abs(expected[k] - INTERPRETER_OUTPUTS[k]);
    bytes += d != 0;
    worst = std::max(worst, d);
  }
  std::printf("%s rounding: TFLM reference on %d test inputs; inputs differing from the "
              "TFLite interpreter: %d (default kernels), %d (reference kernels); output "
              "bytes differing: %ld of %zu, by at most %d\n",
              mode, MODEL_TESTS, differ, differ_ref, bytes, expected.size(), worst);
#endif

  if (n_core < 1 || n_core > MODEL_TESTS) return 2;
  FILE* f = std::fopen(argv[2], "w");
  if (!f) return 1;
  std::fprintf(f, "// Generated by bench/golden.cc (%s rounding). Do not edit.\n", mode);
  std::fprintf(f, "#include <stdint.h>\n#define BENCH_IMAGES %d\n", n_core);
  const int n_layers = int(layers.size());
  std::fprintf(f, "#define BENCH_IN %d\n#define BENCH_OUT %d\n#define BENCH_LAYER_LIST(X)", n_in,
               n_out);
  for (int i = 1; i <= n_layers; ++i) std::fprintf(f, " X(%d)", i);
  // The forward pass, one call per layer, each into its own buffer.
  std::fprintf(f, "\n#define BENCH_FORWARD(layer, in, out) do {");
  for (int i = 1; i < n_layers; ++i) std::fprintf(f, " int8_t a%d[L%d_OUT];", i, i);
  for (int i = 1; i <= n_layers; ++i) {
    std::fprintf(f, " layer(L%d, ", i);
    if (i == 1) std::fprintf(f, "in"); else std::fprintf(f, "a%d", i - 1);
    if (i == n_layers) std::fprintf(f, ", out);"); else std::fprintf(f, ", a%d);", i);
  }
  std::fprintf(f, " } while (0)\n");
  for (int i = 0; i < n_layers; ++i) {
    const Layer& l = layers[size_t(i)];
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
  array(f, "int8_t", "BENCH_INPUTS", TEST_INPUTS, size_t(n_core) * n_in);
  array(f, "int8_t", "BENCH_EXPECTED", expected.data(), size_t(n_core) * n_out);
  std::fclose(f);
  return 0;
}
