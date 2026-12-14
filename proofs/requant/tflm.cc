// C entry points for the TFLite Micro requantization helpers, so the proofs
// can name them. The bodies are TFLite Micro's own code, unmodified.
// common.cc is included whole so one translation unit holds every body.
#include "tensorflow/lite/micro/kernels/internal/common.cc"

extern "C" {

int32_t tflm_srdhm(int32_t a, int32_t b) {
  return tflite::micro::SaturatingRoundingDoublingHighMul(a, b);
}

int32_t tflm_rdbpot(int32_t x, int exponent) {
  return tflite::micro::RoundingDivideByPOT(x, exponent);
}

int32_t tflm_mbqm(int32_t x, int32_t multiplier, int shift) {
  return tflite::micro::MultiplyByQuantizedMultiplier(x, multiplier, shift);
}

}
