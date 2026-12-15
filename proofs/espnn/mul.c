// ESP-NN's ESP32-P4 elementwise mul, included whole and unmodified, with
// entry points for its requantization (espnn.saw).
#include "esp_nn_mul_s8_riscv_pie.c"

int32_t mul_fast(int32_t p, int32_t off, int32_t mult, int32_t shift, int32_t lo, int32_t hi) {
  mul_rq_t q;
  mul_rq_init(&q, off, mult, shift, lo, hi);
  return mul_rq(p * 4, &q);
}
int32_t mul_ok(int32_t off1, int32_t off2, int32_t off, int32_t mult, int32_t shift, int32_t lo, int32_t hi) {
  return mul_fast_ok(off1, off2, off, mult, shift, lo, hi);
}
int32_t ref(int32_t x, int32_t mult, int32_t shift) {
  return esp_nn_multiply_by_quantized_mult(x, mult, shift);
}
