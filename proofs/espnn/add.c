// ESP-NN's ESP32-P4 elementwise add, included whole and unmodified, with an
// entry point for its scalar requantization (espnn.saw).
#include "esp_nn_add_s8_riscv_pie.c"
int32_t add_rq(int32_t val, int32_t mult, int32_t neg_shift) { return add_requant(val, mult, neg_shift); }
int32_t ref(int32_t x, int32_t mult, int32_t shift) { return esp_nn_multiply_by_quantized_mult(x, mult, shift); }

// add_in_consts splits m into s16 halves with m = mh * 2^16 + ml.
int32_t split_ok(int32_t m) {
  int32_t mh, ml, k, sm;
  add_in_consts(m, 0, &mh, &ml, &k, &sm);
  return (int64_t)mh * 65536 + ml == m && mh >= -32768 && mh <= 32767 && ml >= -32768 && ml <= 32767;
}
