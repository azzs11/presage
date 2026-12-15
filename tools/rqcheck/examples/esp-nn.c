// ESP-NN's exact requantization, esp_nn_multiply_by_quantized_mult.
#include <common_functions.h>

int32_t rq(int32_t x, int32_t m, int32_t s) { return esp_nn_multiply_by_quantized_mult(x, m, s); }
