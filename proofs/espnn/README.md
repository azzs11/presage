# ESP-NN's ESP32-P4 fast paths

ESP-NN, Espressif's NN kernel library, has hand-derived requantization fast
paths for the ESP32-P4 and ESP32-S31 (RISC-V with Espressif's PIE vector
extension). Each one folds TFLite Micro's two roundings into a single high
multiply and one shift, and each comes with a derivation in a comment and a
claim of bit-exactness. The derivations had been checked on the host over a
range of parameters. Here they are proved for every input their
preconditions admit.

```
proofs/espnn/run.sh
```

Needs `clang` and SAW 1.6 (with `z3`). About three minutes.

ESP-NN at `52d2742`:

| File | Fast path |
|---|---|
| `src/convolution/esp_nn_conv_requant_riscv_pie.h` | convolution requantization: a four-lane asm loop and a scalar tail loop |
| `src/basic_math/esp_nn_mul_s8_riscv_pie.c` | elementwise mul: `mul_rq` and the PIE step |
| `src/basic_math/esp_nn_add_s8_riscv_pie.c` | elementwise add: `add_requant`, and the PIE input and output stages |

## Results

| | Proved, for every input the fast path's precondition admits |
|---|---|
| C0 | the precondition used below is the library's `esp_nn_conv_requant_fast_ok` |
| C1 | the convolution loops compute `quadA`/`tailA` of `mulhsu(2x, 2M)` |
| C2 | `quadA`, `tailA` over 4P equal TFLite Micro's double rounding over P, plus the output offset (shift −21..−1, \|x\| < 2^29) |
| M1 | `mul_rq_init` + `mul_rq` compute `mulA` of the high word of 4p · mult, clamped |
| M2 | `mulA` over 4P equals TFLite Micro over P (shift −20..0, \|p\| ≤ 255²) |
| M3 | the PIE step, which takes the sign from `t` rather than from `p`, equals the same |
| A0 | `add_in_consts` splits every multiplier the fast path takes into s16 halves, m = mh · 2^16 + ml |
| A1 | `add_requant` equals TFLite Micro for \|val\| < 2^29, mult ≥ 0, every right shift |
| A2 | the input stage over t = ⌊v · m / 2^R⌋ equals TFLite Micro (L 14..20, shift −20..0) |
| A3 | the output stage equals TFLite Micro (\|s\| < 2^29) |
| X1 | the exact path, `esp_nn_multiply_by_quantized_mult`, computes `espDiv (espSrdhm P s ovf)` of its own product, every shift −31..30 |
| X2 | that formula equals TFLite Micro's double rounding over any P with the range and sign facts a product of two int32 has |
| X3 | `requantDouble` (TFLite Micro, by L3) is the same rounding over the same product |

All of them hold: the derivations are right, and the exact path equals
TFLite Micro for every input in TFLite Micro's contract, including the
`INT32_MIN · INT32_MIN` saturation.

## How

A direct proof stalls: the fast paths multiply 2x by 2M, the reference
multiplies x by M, and no SMT solver here relates two different 64-bit
multipliers in reasonable time. So each proof is split at the product:

1. The kernel's code equals a formula over its one high multiply (C1, M1;
   A1 needs no split, its product is the reference's). In C1, `mulhsu` is
   kept uninterpreted.
2. Over a free 64-bit product P, the formula equals TFLite Micro's double
   rounding (C2, M2, M3, A2, A3). This step is linear and takes the solver
   milliseconds per shift.
3. `refP`, TFLite Micro's double rounding over P, is `requantDouble` of
   `proofs/requant` for shift ≤ 0, which L3 proves equal to TFLite Micro's
   code.

The exact path needs the same split for a different reason: its rounding
nudge follows the signs of the inputs, TFLite Micro's the sign of the
product, and relating the two directly makes the solver reason about
multiplication (`tools/rqcheck` on it runs for hours). X2 instead takes the
product as a free variable constrained only by facts every product of two
int32 values satisfies: its range, its sign against the inputs' signs, and
that 2^62 arises only from `INT32_MIN · INT32_MIN`. The solver confirmed
the range matters: with a looser bound it produced a counterexample at a
product no pair of int32 values can reach.

Two mutants check that step 2 is not vacuous: without the sign term, or
with the product's bound relaxed, the solver finds a counterexample.

## Trust base

As `proofs/requant`, plus:

- The facts about a product of two int32 values that X2 assumes (range,
  sign, and when it equals 2^62).
- The ring identities that join step 1 to step 2:
  mulhsu(2x, 2M) = ⌊4xM / 2^32⌋, (4p) · m = 4 (p · m), and
  v · m = v · mh · 2^16 + v · ml. They hold for integers, and the bounds keep
  every product inside 64 bits.
- The asm, transcribed. The convolution's two loops (`conv.c`) and the PIE
  steps (`mulT`, `addIn` in `Esp.cry`) are transcribed from the source. The
  PIE instruction semantics come from the code's comments, not from a
  simulator: `esp.addx2` as rs1 + 2 · rs2, and `esp.vmul.s32.s16xs16` as
  shifting its products right by SAR with floor.
- `host/`: an empty stand-in for ESP-IDF's `soc/soc.h` and a declaration-only
  `string.h`, which the requantization code does not use. The harnesses are
  compiled freestanding for AArch64 on every host, because the library's
  asm names RISC-V registers that clang rejects on x86; the code proved is
  target-independent C.
