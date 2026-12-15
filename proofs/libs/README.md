# Requantization in RISC-V NN libraries

The RVV requantization helpers of two open RISC-V neural-network libraries,
checked against TensorFlow Lite Micro's `MultiplyByQuantizedMultiplier`
(default, double rounding) with the lemmas of `proofs/requant`.

```
proofs/libs/run.sh
```

Needs `clang`, `saw` 1.6 (with `z3`), `spike` and the xPack
`riscv-none-elf-gcc` 15.2 (`XPACK`, default `~/.local/opt/...`).

| Library | Commit | Functions |
|---|---|---|
| muRISCV-NN | `dc4865c` | `muriscv_nn_requantize_vec`, `muriscv_nn_requantize_vint32m4`, `muriscv_nn_requantize_vint32m2` |
| muRISCV-NN, proposed fix ([#119](https://github.com/tum-ei-eda/muriscv-nn/pull/119)) | `c29025b` (fork) | same three |
| NMSIS (NN) | `dc728b9` | `riscv_nn_requantize_m4_rvv`, `riscv_nn_requantize_m8_rvv` |

## Method

The library headers are compiled unmodified by clang against
`shim/riscv_vector.h`, a one-lane stand-in for the RVV intrinsics, so SAW can
execute them. Every proved function is lane-wise (no slides, gathers or
reductions), so one lane stands for all. The shim's `vsmul` (rnu), `vsra`
and `vsll` are proved equal to the Spike-checked models in
`proofs/requant/Rvv.cry` (Q1–Q3); and, or, add, sub, compare and select are
one C operator each. RVV lets mask-agnostic (`_tum`) inactive lanes either
keep their value or become all ones (spec section 3.4.3); the shim builds
both, `SHIM_MA_ONES=0` and `1`.

Proofs go one shift at a time over TFLite Micro's range −31..30, against the
L3 sequence, which `proofs/requant` proves equal to TFLite Micro's code.
`nmsis-host/nmsis_core.h` replaces NMSIS's core header, which holds RISC-V
assembly the host compiler cannot build, with the few macros the NN headers
use.

## Results

| | Proved |
|---|---|
| N1–N2 | NMSIS `_m4_rvv`, `_m8_rvv` = TFLite Micro, for every input in its contract |
| U1–U3 | muRISCV-NN's three helpers = TFLite Micro for shift ≤ 0, when mask-agnostic lanes keep their value |
| F1–F3 | the proposed fix = TFLite Micro, for every input in its contract, whether mask-agnostic lanes keep their value or become all ones |

The solver finds disagreements with TFLite Micro's own code, with a
multiplier as TFLite's `QuantizeMultiplier` produces it (2^30 ≤ m < 2^31)
and x in int16:

- **Shift > 0, all three muRISCV-NN helpers.** `requantize_vec` and
  `_vint32m4` multiply the *multiplier* by 2^shift
  (`multiplier * (1 << LEFT_SHIFT(shift))`), which overflows int32 (and is
  undefined behaviour in C) for any such multiplier; TFLite Micro shifts x.
  `_vint32m2` negates the shift into an unsigned shift amount and never
  shifts left. `_vint32m2` is used by `muriscv_nn_vec_mat_mult_t_s8`
  (fully connected) and the depthwise-convolution kernels.
  `run.sh` replays each of these witnesses on Spike with GCC's real RVV
  intrinsics and TFLite Micro compiled from source (`replay.cc`), and fails
  unless every one disagrees there too.
- **Mask-agnostic lanes, shift ≤ 0.** muRISCV-NN's rounding step uses
  `vadd_vx_*_tum`. Where an inactive lane becomes all ones, as RVV allows,
  the threshold is −1 and the result rounds up wrongly. NMSIS uses `_tumu`
  and is not affected. Spike keeps inactive lanes, so this one is shown by
  the solver only.

Reported as [muriscv-nn#117](https://github.com/tum-ei-eda/muriscv-nn/issues/117).

## Trust base

As `proofs/requant`, plus: the one-lane reading of the intrinsics in
`shim/riscv_vector.h` beyond Q1–Q3, and the lane-wise argument above.
