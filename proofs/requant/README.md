# Requantization proofs

Machine-checked equivalence between TensorFlow Lite Micro's int8
requantization arithmetic and RISC-V instruction sequences, for every input
allowed by TFLite Micro's contract: RVV 1.0 fixed-point instructions, the
draft P extension (v0.6), and Xrq, presage's own requantization
instructions. Xrq's implementations, the Spike extension and the Chisel
datapath, are proved equal to the same specification.

The reference side is TFLite Micro's own code, unmodified, compiled with
clang from a pinned commit (`scripts/fetch-tflm.sh`). It is not
re-written by hand. SAW symbolically executes the LLVM bitcode and z3
proves it equal to Cryptol models of the instructions.

```
proofs/requant/run.sh
```

Needs `clang`, `saw` 1.6 (with `cryptol` and `z3`), `yosys`, `sbt`,
`spike` and a RISC-V GCC on `PATH`.

## Files

| File | Contents |
|---|---|
| `tflm.cc` | C entry points around TFLite Micro's functions |
| `Rvv.cry` | RVV 1.0 instruction models (sections 3.8 and 12 of the spec) and the sequences |
| `Pext.cry` | P v0.6 instruction models and the sequences |
| `Xrq.cry` | The Xrq specification |
| `Contracts.cry` | Input contracts taken from TFLite Micro's checks |
| `requant.saw` | TFLite Micro against each instruction set |
| `spike_xrq.c` | C entry points around the Spike extension's semantics (`spike-xrq/xrq.h`) |
| `impl.saw` | The Spike extension and the Chisel datapath against `Xrq.cry` |
| `crosscheck.py` | Runs every instruction model against Spike |

## Lemmas

Reference: tflite-micro `dfa2fe57c3cb6bb3460dac5e3d001176349ae8f1`,
`tensorflow/lite/micro/kernels/internal/{fixedpoint.h,common.cc}`, built
with `-O1 -DNDEBUG`.

| | TFLite Micro | RVV sequence (vxrm = rnu) | Inputs |
|---|---|---|---|
| L1 | `SaturatingRoundingDoublingHighMul` | `vsmul` | all |
| L2 | `RoundingDivideByPOT` | `vsra` 31, `vsadd`, `vssra` (the add is skipped when the exponent is 0) | exponent 0..31 |
| L3 | `MultiplyByQuantizedMultiplier`, double rounding (default) | `vsll`, `vsmul`, then the L2 sequence | shift −31..30, `x << max(shift,0)` fits in int32 |
| L4 | `MultiplyByQuantizedMultiplier`, `TFLITE_SINGLE_ROUNDING` | `vwmul`, `vnclip.wx` by `31 − shift` | shift −31..30, result fits in int32 |

The script also asks the solver for disagreements, and finds them:

- `vsmul` under `rne`, `rdn` or `rod` differs from L1.
- A plain `vssra` differs from `RoundingDivideByPOT` under every vxrm mode.
  Under `rnu`, x = −2^29 and exponent 30 (exactly −0.5) gives 0, where
  TFLite Micro gives −1. TFLite Micro rounds ties away from zero, and no
  RVV rounding mode does.
- The L2 sequence without the exponent-0 guard is wrong.
- Double and single rounding disagree on inputs inside both contracts, so a
  bit-exact claim has to name the mode.

By L1–L4 each such witness is also a disagreement with TFLite Micro.

## P extension (draft v0.6)

The P models are transcribed from the Operation pseudocode of
riscv/riscv-p-spec at `99bb02c`. No simulator runs v0.6, so C1–C5 first
prove each P model equal to its Spike-checked RVV counterpart
(`mulqr` = `vsmul` rnu, `sadd` = `vsadd`, `wmul` = `vwmul`, `nclipr` =
`vnclip` rnu, `sshar` by −e = `vssra` rnu). P1–P4 then repeat L1–L4:

| | TFLite Micro | P v0.6 sequence |
|---|---|---|
| P1 | `SaturatingRoundingDoublingHighMul` | `mulqr` |
| P2 | `RoundingDivideByPOT` | `srai` 31, `sadd`, `sshar` by −e |
| P3 | double rounding | `sll`, `mulqr`, then the P2 sequence |
| P4 | single rounding | `wmul`, `nclipr` by `31 − shift` |

`sshar` rounds ties up, like `vssra`, so it alone also misses
`RoundingDivideByPOT`. These results hold for the draft; the extension
is not ratified.

## Xrq

Custom-0 opcode, R-type, funct7 0:

| funct3 | Instruction | Result |
|---|---|---|
| 000 | `rq.mulh rd, rs1, rs2` | round(rs1 · rs2 / 2^31), ties up; MIN · MIN gives MAX |
| 001 | `rq.rshr rd, rs1, rs2` | round(rs1 / 2^rs2[4:0]), ties away from zero |
| 010 | `rq.mulsr rd, rs1, rs2` | round(rs1 · rs2 / 2^(31 − s)), ties up, clipped to int32; s = CSR `rqshift` (0x7c0) clamped to −31..30 |
| 011 | `rq.clip rd, rs1, rs2` | min(max(rs1, sext(rs2[15:0])), sext(rs2[31:16])) |

| | Proved |
|---|---|
| R1 | `SaturatingRoundingDoublingHighMul` = `rq.mulh` |
| R2 | `RoundingDivideByPOT` = `rq.rshr` |
| R3 | double rounding = `sll`, `rq.mulh`, `rq.rshr` |
| R4 | single rounding = `csrw rqshift`, `rq.mulsr` |
| R5 | `rq.mulsr` always uses a shift TFLite Micro accepts |
| S1–S4 | the Spike extension's C (`spike-xrq/xrq.h`) = `Xrq.cry`, per instruction |
| H1–H4 | the Chisel `XrqUnit`, through Yosys, = `Xrq.cry`, per instruction, for every `rqshift` |
| M1–M4 | the riscv-formal instruction models (`formal/insns`) accept exactly their encoding and write `Xrq.cry`'s result, for every operand, register and `rqshift` |

M1–M4 make the riscv-formal checks of the Xrq cores (`scripts/formal.sh
single-xrq` and `pipelined-xrq`) checks against the same specification. The
cores' decode, forwarding, stalls and the `rqshift` CSR are also tested
against Spike with the extension by `ExtensionSpec`.

## Trust base

- clang's translation of the C and C++ to LLVM, and SAW's LLVM semantics.
- Yosys's reading of the emitted SystemVerilog, and SAW's netlist import.
- z3.
- `Rvv.cry` as a reading of the RVV specification. `crosscheck.py` runs
  every model against Spike on edge cases (every pair of boundary values,
  exact ties at every shift for both signs, ignored high shift bits) and
  random operands, and fails on any difference.
