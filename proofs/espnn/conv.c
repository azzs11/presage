// ESP-NN's ESP32-P4 convolution fast requantization against its own exact
// path. esp_nn_conv_requant_fast_ok, esp_nn_conv_requant_params and
// esp_nn_multiply_by_quantized_mult are the library's code, unmodified. The
// two loops of esp_nn_conv_requant_lanes_fast are inline asm, so their
// arithmetic is transcribed here: mulhsu as RV32M defines it, esp.addx2 as
// rd = rs1 + 2 * rs2, srai/sra as arithmetic shifts.
#include <common_functions.h>
#include "esp_nn_conv_requant_riscv_pie.h"

__attribute__((noinline)) int32_t mulhsu(int32_t a, uint32_t b) {
  return (int32_t)(((int64_t)a * (int64_t)(uint64_t)b) >> 32);
}

int32_t ok(int32_t res, int32_t comb, int32_t mult, int32_t shift, int32_t bound, int32_t off) {
  return esp_nn_conv_requant_fast_ok(comb, mult, shift, bound, off) && bound >= 0 &&
         res <= bound && res >= -bound;
}

int32_t ref(int32_t res, int32_t comb, int32_t mult, int32_t shift, int32_t off) {
  return esp_nn_multiply_by_quantized_mult(res + comb, mult, shift) + off;
}

// The four-lane asm loop: x = c2 + 2 res; a = mulhsu(x, m2); a += 2 (a >> 31);
// a += rnd; a >>= e1.
int32_t quad(int32_t res, int32_t comb, int32_t mult, int32_t shift, int32_t off) {
  int32_t p[3];
  esp_nn_conv_requant_params(comb, mult, shift, off, p);
  int32_t e1 = 1 - shift;
  int32_t x = (int32_t)((uint32_t)p[0] + 2u * (uint32_t)res);
  int32_t a = mulhsu(x, (uint32_t)p[1]);
  int32_t t = a >> 31;
  a = (int32_t)((uint32_t)a + 2u * (uint32_t)t);
  a = (int32_t)((uint32_t)a + (uint32_t)p[2]);
  return a >> e1;
}

// The scalar tail loop, which takes the sign from x2 instead of a.
int32_t tail(int32_t res, int32_t comb, int32_t mult, int32_t shift, int32_t off) {
  int32_t p[3];
  esp_nn_conv_requant_params(comb, mult, shift, off, p);
  int32_t e1 = 1 - shift;
  int32_t x2 = res * 2 + p[0];
  int32_t a = mulhsu(x2, (uint32_t)p[1]);
  int32_t sg = x2 >> 31;
  return (a + p[2] + sg + sg) >> e1;
}
