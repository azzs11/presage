// Replays the solver's disagreements with the real RVV intrinsics: muRISCV-NN
// compiled unmodified by GCC for rv32imv, run on Spike, against TensorFlow
// Lite Micro's MultiplyByQuantizedMultiplier compiled from its own source.
// WITNESSES (from libs.saw, via run.sh) lists {function, x, m, s}. Exit code
// 0: every witness disagrees on Spike too; otherwise bit i marks witness i.
#include <riscv_vector.h>
#include "tensorflow/lite/micro/kernels/internal/common.h"
extern "C" {
#define USE_VEXT
#include "muriscv_nn_support_functions.h"
}

struct Witness { int fn; int32_t x, m, s; };
static const Witness kWitnesses[] = WITNESSES;

static int32_t lib(int fn, int32_t x, int32_t m, int32_t s) {
  size_t vl = __riscv_vsetvl_e32m8(1);
  switch (fn) {
    case 8: return __riscv_vmv_x_s_i32m8_i32(
        muriscv_nn_requantize_vec(__riscv_vmv_v_x_i32m8(x, vl), m, s, vl));
    case 4: return __riscv_vmv_x_s_i32m4_i32(
        muriscv_nn_requantize_vint32m4(__riscv_vmv_v_x_i32m4(x, vl), m, s, vl));
    default: return __riscv_vmv_x_s_i32m2_i32(muriscv_nn_requantize_vint32m2(
        __riscv_vmv_v_x_i32m2(x, vl), __riscv_vmv_v_x_i32m2(m, vl), __riscv_vmv_v_x_i32m2(s, vl), vl));
  }
}

extern "C" int main() {
  int bad = 0;
  for (unsigned i = 0; i < sizeof kWitnesses / sizeof kWitnesses[0]; i++) {
    const Witness &w = kWitnesses[i];
    if (lib(w.fn, w.x, w.m, w.s) == tflite::micro::MultiplyByQuantizedMultiplier(w.x, w.m, w.s)) bad |= 1 << i;
  }
  return bad;
}
