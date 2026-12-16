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

Each kernel is proved equal to `fc` in `Kernels.cry`, so they are equal to
each other. The Xrq kernel proved here is the code the benchmark runs on the
cores; on the cores the instructions replace the C semantics, which
`proofs/requant` (S1-S4, H1-H4, M1-M4) proves equal to the same Xrq
specification.

```
proofs/kernels/run.sh                          # 4 inputs, 3 outputs
KERNEL_IN=8 KERNEL_OUT=2 proofs/kernels/run.sh
```

Needs `clang` and `saw` 1.6 (with `z3`).

## How

The proofs are compositional. In each kernel's bitcode, its requantization
calls are first proved against their specifications (TFLite Micro's
`MultiplyByQuantizedMultiplier` against `xrqDouble`/`xrqSingle`, as R3/R4;
the `xrq_*` C functions against `Xrq.cry`, as S1-S4). The kernel proof then
uses those proved specifications in place of the calls, and the solver keeps
`rqMulh`, `rqRshr` and `rqMulsr` uninterpreted, so it never redoes the
requantization reasoning. Bitcode is compiled with `-fno-inline` so the calls
stay calls.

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
- The kernels are compiled for the host by clang, not for RISC-V by GCC; the
  cross-compiled benchmark binaries are checked by running them (every output
  byte equal to TFLite Micro's).
