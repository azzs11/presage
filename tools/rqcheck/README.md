# rqcheck

Checks a requantization function against TensorFlow Lite Micro's
`MultiplyByQuantizedMultiplier` and answers with either a proof or the
inputs where the two disagree. It is the machinery of `proofs/requant` and
`proofs/libs`, packaged so it can be pointed at code it has never seen.

## Use

Write a few lines of C that put the code under test behind one signature:

```c
#include "arm_nnsupportfunctions.h"

int32_t rq(int32_t x, int32_t m, int32_t s) { return arm_nn_requantize(x, m, s); }
```

then

```
tools/rqcheck/rqcheck -I path/to/CMSIS-NN/Include cmsis-nn.c
```

```
cmsis-nn.c: rq against TensorFlow Lite Micro, double rounding
    shift -31..30: equal only for multiplier >= 0 (all that TFLite's QuantizeMultiplier produces)
      e.g. x=-2147483648 multiplier=-2147483648 shift=-31: rq gives -1, TFLite Micro 1

  proved for every multiplier TFLite produces; differs only for negative multipliers
```

| Option | |
|---|---|
| `--rounding double\|single` | the TFLite Micro mode the code claims to match; default `double` |
| `--rvv` | compile against `proofs/libs/shim/riscv_vector.h`, a one-lane stand-in for the RVV intrinsics, once for each reading RVV allows of mask-agnostic lanes |
| `--fn NAME` | entry point, default `rq` |
| `--shifts A..B` | a sub-range of TFLite Micro's −31..30 |
| `--solver` | `z3` (default), `yices` or `bitwuzla` |
| `-I`, `-D` | passed to clang |
| `--keep DIR` | keep the bitcode, the generated SAW script and its log |
| `--tflm DIR` | use these TensorFlow Lite Micro sources as the reference instead of the pinned commit |

Exit status: 0 proved for every input in TFLite Micro's contract; 3 proved
for every multiplier TFLite produces (`m >= 0`) but not for negative ones;
1 a difference TFLite can produce. Needs `clang` and SAW 1.6 with its
solvers on `PATH`.

## What a result means

The code is compiled by clang and symbolically executed by SAW, so the
answer is about the code as compiled, not a model of it. For each shift the
solver either proves the function equal to TFLite Micro for every `x` and
`multiplier` in the contract (the shift in range, and the intermediate
values TFLite Micro itself requires to fit), or returns a counterexample.
The reference is TFLite Micro's own code at a pinned commit, also compiled
by clang; at the start of every run it is proved equal to the Cryptol model
that the per-shift proofs use.

Code whose rounding follows the signs of the inputs rather than the sign of
the product, as ESP-NN's does, makes the solver reason about
multiplication, and the run can take hours. `proofs/espnn` shows the split
that handles it.

Not checked: undefined behaviour (values are those of the code as clang
compiled it), and anything outside the function, such as how a kernel
chooses the shift. With `--rvv`, the function must be lane-wise, and the
one-lane intrinsics are trusted as in `proofs/libs`.

## Known answers

`test.sh` runs these and checks each exit status; CI runs it.

| Library | Code | Result |
|---|---|---|
| CMSIS-NN `f71cc00` | `arm_nn_requantize`, single rounding | proved for every input |
| CMSIS-NN `f71cc00` | `arm_nn_requantize`, double rounding | proved for every multiplier TFLite produces; at `INT32_MIN` its non-saturating doubling multiply wraps |
| ESP-NN `52d2742` | `esp_nn_multiply_by_quantized_mult` | the solver stalls (hours per shift near 0); proved instead in `proofs/espnn` (X1–X3) |
| muRISCV-NN `dc4865c` | `muriscv_nn_requantize_vint32m4` | differs for positive shifts ([muriscv-nn#117](https://github.com/tum-ei-eda/muriscv-nn/issues/117)) |
| muRISCV-NN fix `c29025b` | same | proved ([muriscv-nn#119](https://github.com/tum-ei-eda/muriscv-nn/pull/119)) |
| NMSIS `dc728b9` | `riscv_nn_requantize_m4_rvv` | proved |

The wrappers are in `examples/`; `scripts/fetch-nnlibs.sh` fetches the
sources.
