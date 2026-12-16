# Kernel-level proofs

The requantization proofs (`proofs/requant`) cover one function. These cover
whole fully-connected kernels: accumulation, input and output offsets, bias,
requantization, the activation clamp and the int8 store, for every input,
weight, bias, multiplier, shift, offset and activation bound that TensorFlow
Lite Micro's preconditions allow.

| Proof | Kernel | Rounding |
|---|---|---|
| K1, K2 | TFLite Micro's reference `FullyConnectedPerChannel`, unmodified | double, single |
| K3, K4 | the benchmark's loop kernel (`bench/fc.h`, `BENCH_LOOP`) | double, single |
| K5, K6 | the benchmark's Xrq kernel (`bench/fc.h`, `BENCH_XRQ`), with the Spike extension's C semantics in place of the instructions | double, single |
| K7, K8 | CMSIS-NN's `arm_fully_connected_s8`, unmodified, pure C path (per-tensor multiplier and shift) | double (shift -30..30), single |

Each kernel is proved equal to `fc` in `Kernels.cry`, so they are equal to
each other. The Xrq kernel proved here is the code the benchmark runs on the
cores; on the cores the instructions replace the C semantics, which
`proofs/requant` (S1-S4, H1-H4, M1-M4) proves equal to the same Xrq
specification.

CMSIS-NN unrolls its output loop by three, so the default shape (4 outputs)
runs both its unrolled and its remainder path.

```
proofs/kernels/run.sh                          # 4 inputs, 4 outputs
KERNEL_IN=8 KERNEL_OUT=2 proofs/kernels/run.sh
```

Needs `clang` and `saw` 1.6 (with `z3`); fetches TFLite Micro and CMSIS-NN at pinned commits.

## How

The proofs are compositional. In each kernel's bitcode, its requantization
calls are first proved against their specifications (TFLite Micro's
`MultiplyByQuantizedMultiplier` against `xrqDouble`/`xrqSingle`, as R3/R4;
the `xrq_*` C functions against `Xrq.cry`, as S1-S4). The kernel proof then
uses those proved specifications in place of the calls, and the solver keeps
`rqMulh`, `rqRshr` and `rqMulsr` uninterpreted, so it never redoes the
requantization reasoning. Bitcode is compiled with `-fno-inline` so the calls
stay calls.

## What it found

CMSIS-NN's `arm_nn_divide_by_power_of_two` computes `(1 << exponent) - 1`,
a signed overflow (undefined behaviour in C) for exponent 31, which
`arm_nn_requantize` reaches with shift -31, a shift TFLite Micro produces and
both functions document as valid. SAW reports it; UBSan confirms it at run
time. K7 therefore covers shifts -30..30. Reported upstream as
[ARM-software/CMSIS-NN#296](https://github.com/ARM-software/CMSIS-NN/issues/296).

## Preconditions

From TFLite Micro: input and output offsets in int8 zero-point range,
activation bounds within int8 and ordered, shifts in -31..30, the double or
single rounding contract on every accumulator, and no int32 overflow when the
output offset is added. Bias is bounded by 2^30, which keeps the int32
accumulation from overflowing (signed overflow is undefined in C, and SAW
checks it).

## Limits

- Fixed shapes: SAW unrolls the loops, so each run proves one shape. It is not
  a proof for every layer size.
- CMSIS-NN is compiled without LLVM's optimization passes (at -O1 clang
  passes its unused `kernel_sum` argument as a poison value, which SAW 1.6
  cannot evaluate) and with its always-inline helpers made plain static
  inline functions, so they stay calls; no arithmetic is changed. CMSIS-NN's
  multipliers are taken as not negative, as TFLite produces them.
- The kernels are compiled for the host by clang, not for RISC-V by GCC; the
  cross-compiled benchmark binaries are checked by running them (every output
  byte equal to TFLite Micro's).
