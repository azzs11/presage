# Benchmark results

Produced by `bench/run.sh` at commit `bench-v3`. Every number below is read from that run's output files.

## Model

64-32-10 MLP on scikit-learn's 8x8 digits, trained with seed 0 (TensorFlow 2.22.0), converted to int8 with per-channel weights by the TFLite converter. Test accuracy: float 0.9667, int8 (TFLite interpreter) 0.9667, on 360 test images.

TensorFlow Lite Micro's reference kernel on the host, against the TFLite interpreter on the same model:

- double rounding: TFLM reference on 360 test images: accuracy 348/360; images differing from the TFLite interpreter: 9 (default kernels), 9 (reference kernels)
- single rounding: TFLM reference on 360 test images: accuracy 348/360; images differing from the TFLite interpreter: 0 (default kernels), 0 (reference kernels)

## Cycles per inference (16 images, every output byte equal to TFLM's reference)

`tflm`: TFLM's reference kernel, unmodified. `loop`: a plain loop over the same arithmetic, calling TFLM's own requantization function. `xrq`: that loop with requantization and clamping by Xrq instructions. The gain from the instructions alone is `xrq` against `loop`; `loop` against `tflm` is the gain from the simpler loop. Mean cycles per image (min-max).

| core | rounding | isa | kernel | cycles | vs rv32i tflm | vs loop, same isa |
|---|---|---|---|---:|---:|---:|
| SingleCycle | double | rv32i | tflm | 318,197 (317,708-318,710) | 1.00x | 0.96x |
| SingleCycle | double | rv32i | loop | 305,452 (304,963-305,965) | 1.04x | 1.00x |
| SingleCycle | double | rv32i | xrq | 283,160 (283,160-283,160) | 1.12x | 1.08x |
| SingleCycle | double | rv32im | tflm | 26,630 (26,624-26,636) | 11.95x | 0.84x |
| SingleCycle | double | rv32im | loop | 22,338 (22,332-22,344) | 14.24x | 1.00x |
| SingleCycle | double | rv32im | xrq | 20,605 (20,605-20,605) | 15.44x | 1.08x |
| SingleCycle | single | rv32i | tflm | 317,127 (316,641-317,638) | 1.00x | 0.96x |
| SingleCycle | single | rv32i | loop | 304,382 (303,896-304,893) | 1.04x | 1.00x |
| SingleCycle | single | rv32i | xrq | 282,824 (282,824-282,824) | 1.12x | 1.08x |
| SingleCycle | single | rv32im | tflm | 25,477 (25,473-25,480) | 12.45x | 0.83x |
| SingleCycle | single | rv32im | loop | 21,185 (21,181-21,188) | 14.97x | 1.00x |
| SingleCycle | single | rv32im | xrq | 20,269 (20,269-20,269) | 15.65x | 1.05x |
| Pipelined | double | rv32i | tflm | 433,316 (432,675-433,986) | 1.00x | 0.97x |
| Pipelined | double | rv32i | loop | 421,048 (420,408-421,719) | 1.03x | 1.00x |
| Pipelined | double | rv32i | xrq | 392,902 (392,902-392,902) | 1.10x | 1.07x |
| Pipelined | double | rv32im | tflm | 31,893 (31,891-31,894) | 13.59x | 0.87x |
| Pipelined | double | rv32im | loop | 27,603 (27,601-27,604) | 15.70x | 1.00x |
| Pipelined | double | rv32im | xrq | 25,389 (25,389-25,389) | 17.07x | 1.09x |
| Pipelined | single | rv32i | tflm | 432,078 (431,440-432,746) | 1.00x | 0.97x |
| Pipelined | single | rv32i | loop | 419,811 (419,173-420,479) | 1.03x | 1.00x |
| Pipelined | single | rv32i | xrq | 392,566 (392,566-392,566) | 1.10x | 1.07x |
| Pipelined | single | rv32im | tflm | 30,571 (30,568-30,575) | 14.13x | 0.86x |
| Pipelined | single | rv32im | loop | 26,281 (26,278-26,285) | 16.44x | 1.00x |
| Pipelined | single | rv32im | xrq | 25,095 (25,095-25,095) | 17.22x | 1.05x |

## Hardware-cost proxy

Yosys generic synthesis (`bench/cost.sh`): cells and Yosys's CMOS transistor estimate. A proxy for comparing configurations, not area: the multiplier and divider are combinational.

| core | config | cells | transistors (est.) | vs rv32i |
|---|---|---:|---:|---:|
| single | rv32i | 11,035 | 87,422 | 1.00x |
| single | rv32im | 31,867 | 238,522 | 2.73x |
| single | rv32i-xrq | 20,636 | 154,322 | 1.77x |
| single | rv32im-xrq | 34,490 | 254,978 | 2.92x |
| pipelined | rv32i | 12,948 | 116,850 | 1.00x |
| pipelined | rv32im | 33,371 | 265,836 | 2.28x |
| pipelined | rv32i-xrq | 22,675 | 186,906 | 1.60x |
| pipelined | rv32im-xrq | 36,278 | 287,634 | 2.46x |

## Standard cells (sky130)

`bench/sky130.sh`: SkyWater sky130 HD cells at the typical corner (25 C, 1.8 V), mapped by Yosys and sized by ABC. `bench/sta.sh` then times each mapped netlist with OpenSTA: one ideal clock, the library's default wire-load model, inputs and outputs at zero external delay (memory access time left out). The period includes clock-to-q and setup; ABC's delay, shown for comparison, is combinational only. Pre-placement timing, not signoff. The multiplier and divider are combinational, and the register file is flip-flops.

| core | config | area (um^2) | vs rv32i | ABC path (ns) | STA period (ns) | fmax (MHz) |
|---|---|---:|---:|---:|---:|---:|
| single | rv32i | 71,589 | 1.00x | 5.80 | 7.21 | 139 |
| single | rv32im | 216,287 | 3.02x | 63.55 | 64.20 | 16 |
| single | rv32i-xrq | 131,043 | 1.83x | 11.58 | 13.91 | 72 |
| single | rv32im-xrq | 229,570 | 3.21x | 63.59 | 64.57 | 15 |
| pipelined | rv32i | 96,987 | 1.00x | 4.32 | 5.29 | 189 |
| pipelined | rv32im | 231,382 | 2.39x | 63.93 | 64.92 | 15 |
| pipelined | rv32i-xrq | 156,222 | 1.61x | 11.51 | 12.43 | 80 |
| pipelined | rv32im-xrq | 249,070 | 2.57x | 65.27 | 66.23 | 15 |

Worst path, as the registers (or ports) it joins:

| core | config | from | to |
|---|---|---|---|
| single | rv32i | `io_imem_data[18]` | `rf.regs_15[0]` |
| single | rv32im | `io_imem_data[23]` | `rf.regs_29[31]` |
| single | rv32i-xrq | `csr.rqshift[31]` | `rf.regs_31[0]` |
| single | rv32im-xrq | `io_imem_data[20]` | `rf.regs_31[29]` |
| pipelined | rv32i | `memwb_rvfi_insn[11]` | `exmem_next[31]` |
| pipelined | rv32im | `memwb_rvfi_insn[11]` | `exmem_result[27]` |
| pipelined | rv32i-xrq | `memwb_rvfi_insn[11]` | `exmem_result[4]` |
| pipelined | rv32im-xrq | `memwb_rvfi_insn[11]` | `exmem_result[29]` |

## Time per inference

Mean cycles per image times the STA period above: `loop` on the core without Xrq, `xrq` on the core with it, so the Xrq kernel pays for any longer path.

| core | rounding | isa | loop (us) | xrq (us) | loop / xrq |
|---|---|---|---:|---:|---:|
| SingleCycle | double | rv32i | 2,201.4 | 3,937.6 | 0.56x |
| SingleCycle | double | rv32im | 1,434.2 | 1,330.5 | 1.08x |
| SingleCycle | single | rv32i | 2,193.7 | 3,933.0 | 0.56x |
| SingleCycle | single | rv32im | 1,360.2 | 1,308.8 | 1.04x |
| Pipelined | double | rv32i | 2,228.6 | 4,883.4 | 0.46x |
| Pipelined | double | rv32im | 1,792.1 | 1,681.5 | 1.07x |
| Pipelined | single | rv32i | 2,222.1 | 4,879.2 | 0.46x |
| Pipelined | single | rv32im | 1,706.3 | 1,662.0 | 1.03x |
