# Benchmark results

Produced by `bench/run.sh` at commit `bench-v5`. Every number below is read from that run's output files.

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

`bench/sky130.sh`: SkyWater sky130 HD cells at the typical corner (25 C, 1.8 V), mapped by Yosys and sized by ABC. `bench/sta.sh` then times each mapped netlist with OpenSTA: one ideal clock, the library's default wire-load model, inputs and outputs at zero external delay (memory access time left out). The period includes clock-to-q and setup; ABC's delay, shown for comparison, is combinational only. Pre-placement timing, not signoff. In these configurations the multiplier and divider are combinational, and the register file is flip-flops.

| core | config | area (um^2) | vs rv32i | ABC path (ns) | STA period (ns) | fmax (MHz) |
|---|---|---:|---:|---:|---:|---:|
| single | rv32i | 71,589 | 1.00x | 5.80 | 7.21 | 139 |
| single | rv32im | 216,287 | 3.02x | 63.55 | 64.20 | 16 |
| single | rv32i-xrq | 131,043 | 1.83x | 11.58 | 13.91 | 72 |
| single | rv32im-xrq | 229,570 | 3.21x | 63.59 | 64.57 | 15 |
| pipelined | rv32i | 97,615 | 1.00x | 4.28 | 5.28 | 190 |
| pipelined | rv32im | 233,121 | 2.39x | 64.07 | 65.17 | 15 |
| pipelined | rv32i-xrq | 156,570 | 1.60x | 11.35 | 12.26 | 82 |
| pipelined | rv32im-xrq | 248,378 | 2.54x | 64.08 | 65.13 | 15 |

Worst path, as the registers (or ports) it joins:

| core | config | from | to |
|---|---|---|---|
| single | rv32i | `io_imem_data[18]` | `rf.regs_15[0]` |
| single | rv32im | `io_imem_data[23]` | `rf.regs_29[31]` |
| single | rv32i-xrq | `csr.rqshift[31]` | `rf.regs_31[0]` |
| single | rv32im-xrq | `io_imem_data[20]` | `rf.regs_31[29]` |
| pipelined | rv32i | `memwb_rvfi_insn[11]` | `exmem_next[31]` |
| pipelined | rv32im | `memwb_rvfi_insn[11]` | `exmem_result[26]` |
| pipelined | rv32i-xrq | `memwb_rvfi_insn[11]` | `exmem_result[1]` |
| pipelined | rv32im-xrq | `memwb_rvfi_insn[11]` | `exmem_result[31]` |

## Time per inference

Mean cycles per image times the STA period above: `loop` on the core without Xrq, `xrq` on the core with it, so the Xrq kernel pays for any longer path.

| core | rounding | isa | loop (us) | xrq (us) | loop / xrq |
|---|---|---|---:|---:|---:|
| SingleCycle | double | rv32i | 2,201.4 | 3,937.6 | 0.56x |
| SingleCycle | double | rv32im | 1,434.2 | 1,330.5 | 1.08x |
| SingleCycle | single | rv32i | 2,193.7 | 3,933.0 | 0.56x |
| SingleCycle | single | rv32im | 1,360.2 | 1,308.8 | 1.04x |
| Pipelined | double | rv32i | 2,221.9 | 4,817.8 | 0.46x |
| Pipelined | double | rv32im | 1,799.0 | 1,653.6 | 1.09x |
| Pipelined | single | rv32i | 2,215.3 | 4,813.6 | 0.46x |
| Pipelined | single | rv32im | 1,712.9 | 1,634.4 | 1.05x |

## Iterative multiply/divide unit

The same programs on cores whose M instructions and Xrq multiplies run in the iterative unit (`IterMulDivUnit`): `iN` takes N bits of the multiplier per cycle, so a multiply holds EX for 32/N + 2 cycles; the divider does 1 quotient bit per cycle. `comb` is the combinational unit of the tables above. Area and period as in the sky130 table; time is mean cycles per image times the period. Every run gives TFLM's outputs.

| core | isa | kernel | unit | area (um^2) | STA period (ns) | cycles (double) | time (us, double) | cycles (single) | time (us, single) |
|---|---|---|---|---:|---:|---:|---:|---:|---:|
| SingleCycle | rv32im | loop | comb | 216,287 | 64.20 | 22,338 | 1,434.2 | 21,185 | 1,360.2 |
| SingleCycle | rv32im | loop | i1 | 91,806 | 10.20 | 104,640 | 1,067.6 | 103,487 | 1,055.9 |
| SingleCycle | rv32im | loop | i2 | 92,062 | 10.31 | 64,736 | 667.4 | 63,583 | 655.5 |
| SingleCycle | rv32im | loop | i4 | 94,966 | 8.39 | 44,784 | 375.6 | 43,631 | 365.9 |
| SingleCycle | rv32im | loop | i8 | 100,215 | 11.53 | 34,808 | 401.4 | 33,655 | 388.1 |
| SingleCycle | rv32im | loop | i16 | 109,765 | 10.18 | 29,820 | 303.4 | 28,667 | 291.7 |
| SingleCycle | rv32im | loop | i32 | 129,970 | 11.52 | 27,326 | 314.7 | 26,173 | 301.4 |
| SingleCycle | rv32im | xrq | comb | 229,570 | 64.57 | 20,605 | 1,330.5 | 20,269 | 1,308.8 |
| SingleCycle | rv32im | xrq | i1 | 107,124 | 13.19 | 101,521 | 1,338.8 | 101,185 | 1,334.3 |
| SingleCycle | rv32im | xrq | i2 | 109,048 | 12.76 | 62,289 | 794.6 | 61,953 | 790.3 |
| SingleCycle | rv32im | xrq | i4 | 112,118 | 13.60 | 42,673 | 580.3 | 42,337 | 575.7 |
| SingleCycle | rv32im | xrq | i8 | 116,470 | 13.38 | 32,865 | 439.9 | 32,529 | 435.4 |
| SingleCycle | rv32im | xrq | i16 | 125,573 | 13.47 | 27,961 | 376.7 | 27,625 | 372.2 |
| SingleCycle | rv32im | xrq | i32 | 143,699 | 13.06 | 25,509 | 333.1 | 25,173 | 328.7 |
| SingleCycle | rv32i | xrq | comb | 131,043 | 13.91 | 283,160 | 3,937.6 | 282,824 | 3,933.0 |
| SingleCycle | rv32i | xrq | i1 | 109,798 | 13.77 | 284,546 | 3,918.2 | 284,210 | 3,913.6 |
| SingleCycle | rv32i | xrq | i2 | 108,196 | 13.07 | 283,874 | 3,711.1 | 283,538 | 3,706.7 |
| SingleCycle | rv32i | xrq | i4 | 111,147 | 13.37 | 283,538 | 3,789.8 | 283,202 | 3,785.3 |
| SingleCycle | rv32i | xrq | i8 | 116,652 | 13.25 | 283,370 | 3,755.5 | 283,034 | 3,751.0 |
| SingleCycle | rv32i | xrq | i16 | 125,231 | 12.94 | 283,286 | 3,664.3 | 282,950 | 3,660.0 |
| SingleCycle | rv32i | xrq | i32 | 145,932 | 13.55 | 283,244 | 3,838.5 | 282,908 | 3,834.0 |
| Pipelined | rv32im | loop | comb | 233,121 | 65.17 | 27,603 | 1,799.0 | 26,281 | 1,712.9 |
| Pipelined | rv32im | loop | i1 | 115,289 | 7.51 | 109,905 | 825.9 | 108,583 | 816.0 |
| Pipelined | rv32im | loop | i2 | 116,497 | 5.62 | 70,001 | 393.3 | 68,679 | 385.9 |
| Pipelined | rv32im | loop | i4 | 118,865 | 5.75 | 50,049 | 287.9 | 48,727 | 280.3 |
| Pipelined | rv32im | loop | i8 | 124,640 | 6.62 | 40,073 | 265.2 | 38,751 | 256.5 |
| Pipelined | rv32im | loop | i16 | 133,915 | 7.05 | 35,085 | 247.3 | 33,763 | 238.0 |
| Pipelined | rv32im | loop | i32 | 154,703 | 8.25 | 32,591 | 269.0 | 31,269 | 258.1 |
| Pipelined | rv32im | xrq | comb | 248,378 | 65.13 | 25,389 | 1,653.6 | 25,095 | 1,634.4 |
| Pipelined | rv32im | xrq | i1 | 135,713 | 10.70 | 106,305 | 1,137.7 | 106,011 | 1,134.5 |
| Pipelined | rv32im | xrq | i2 | 137,531 | 10.95 | 67,073 | 734.2 | 66,779 | 731.0 |
| Pipelined | rv32im | xrq | i4 | 139,231 | 10.45 | 47,457 | 495.7 | 47,163 | 492.7 |
| Pipelined | rv32im | xrq | i8 | 143,784 | 10.77 | 37,649 | 405.6 | 37,355 | 402.5 |
| Pipelined | rv32im | xrq | i16 | 154,202 | 10.28 | 32,745 | 336.7 | 32,451 | 333.7 |
| Pipelined | rv32im | xrq | i32 | 174,720 | 11.12 | 30,293 | 336.7 | 29,999 | 333.5 |
| Pipelined | rv32i | xrq | comb | 156,570 | 12.26 | 392,902 | 4,817.8 | 392,566 | 4,813.6 |
| Pipelined | rv32i | xrq | i1 | 135,299 | 10.47 | 394,288 | 4,129.8 | 393,952 | 4,126.3 |
| Pipelined | rv32i | xrq | i2 | 135,196 | 10.48 | 393,616 | 4,127.1 | 393,280 | 4,123.5 |
| Pipelined | rv32i | xrq | i4 | 138,333 | 10.44 | 393,280 | 4,104.3 | 392,944 | 4,100.8 |
| Pipelined | rv32i | xrq | i8 | 143,274 | 10.79 | 393,112 | 4,241.7 | 392,776 | 4,238.1 |
| Pipelined | rv32i | xrq | i16 | 153,272 | 10.63 | 393,028 | 4,178.3 | 392,692 | 4,174.7 |
| Pipelined | rv32i | xrq | i32 | 173,668 | 10.81 | 392,986 | 4,249.0 | 392,650 | 4,245.3 |

Fastest unit per kernel (double rounding), against the combinational unit:

| core | isa | kernel | fastest | time (us) | comb (us) | speedup | area vs comb |
|---|---|---|---|---:|---:|---:|---:|
| SingleCycle | rv32im | loop | i16 | 303.4 | 1,434.2 | 4.73x | 0.51x |
| SingleCycle | rv32im | xrq | i32 | 333.1 | 1,330.5 | 3.99x | 0.63x |
| SingleCycle | rv32i | xrq | i16 | 3,664.3 | 3,937.6 | 1.07x | 0.96x |
| Pipelined | rv32im | loop | i16 | 247.3 | 1,799.0 | 7.27x | 0.57x |
| Pipelined | rv32im | xrq | i16 | 336.7 | 1,653.6 | 4.91x | 0.62x |
| Pipelined | rv32i | xrq | i4 | 4,104.3 | 4,817.8 | 1.17x | 0.88x |

## MLPerf Tiny anomaly detection (AD01)

MLCommons' int8 reference model for MLPerf Tiny's anomaly-detection task, as shipped (github.com/mlcommons/tiny@4addd0fa08d216e20637637874e084895f289da4): 10 fully-connected layers, 640-128-128-128-128-8-128-128-128-128-640, 264,192 multiply-accumulates per inference. Input: the ToyCar clip of the reference submission, 196 windows of 5 log-mel frames, quantized as the reference submission does. Anomaly score (mean squared error of the reconstruction, TFLite interpreter): mean 10.265, range 8.098-12.469. The detection AUC needs the DCASE evaluation set, which is not run here.

TensorFlow Lite Micro's reference kernel on the host, against the TFLite interpreter, on every window:

- double rounding: TFLM reference on 196 test inputs; inputs differing from the TFLite interpreter: 196 (default kernels), 196 (reference kernels); output bytes differing: 39954 of 125440, by at most 12
- single rounding: TFLM reference on 196 test inputs; inputs differing from the TFLite interpreter: 0 (default kernels), 0 (reference kernels); output bytes differing: 0 of 125440, by at most 0

On the cores, 2 windows per program, every output byte equal to TFLM's reference. Time is mean cycles per window times the STA period of the core's configuration in the tables above.

| core | rounding | isa | kernel | unit | cycles per window | cycles per MAC | time (ms) |
|---|---|---|---|---|---:|---:|---:|
| SingleCycle | double | rv32i | tflm | comb | 34,646,960 (34,646,861-34,647,058) | 131.14 | 249.70 |
| SingleCycle | double | rv32i | loop | comb | 33,150,934 (33,150,835-33,151,032) | 125.48 | 238.92 |
| SingleCycle | double | rv32i | xrq | comb | 32,188,204 | 121.84 | 447.61 |
| SingleCycle | double | rv32i | xrq | i8 | 32,196,564 | 121.87 | 426.70 |
| SingleCycle | double | rv32im | tflm | comb | 2,756,110 (2,756,109-2,756,110) | 10.43 | 176.96 |
| SingleCycle | double | rv32im | tflm | i8 | 4,093,790 (4,093,789-4,093,790) | 15.50 | 47.21 |
| SingleCycle | double | rv32im | loop | comb | 2,247,490 (2,247,489-2,247,490) | 8.51 | 144.30 |
| SingleCycle | double | rv32im | loop | i8 | 3,593,530 (3,593,529-3,593,530) | 13.60 | 41.44 |
| SingleCycle | double | rv32im | xrq | comb | 2,178,863 | 8.25 | 140.69 |
| SingleCycle | double | rv32im | xrq | i8 | 3,516,543 | 13.31 | 47.07 |
| SingleCycle | single | rv32i | tflm | comb | 34,603,919 (34,603,722-34,604,116) | 130.98 | 249.39 |
| SingleCycle | single | rv32i | loop | comb | 33,107,893 (33,107,696-33,108,090) | 125.32 | 238.61 |
| SingleCycle | single | rv32i | xrq | comb | 32,174,828 | 121.79 | 447.42 |
| SingleCycle | single | rv32i | xrq | i8 | 32,183,188 | 121.82 | 426.52 |
| SingleCycle | single | rv32im | tflm | comb | 2,709,824 (2,709,823-2,709,825) | 10.26 | 173.98 |
| SingleCycle | single | rv32im | tflm | i8 | 4,047,504 (4,047,503-4,047,505) | 15.32 | 46.68 |
| SingleCycle | single | rv32im | loop | comb | 2,201,204 (2,201,203-2,201,205) | 8.33 | 141.33 |
| SingleCycle | single | rv32im | loop | i8 | 3,547,244 (3,547,243-3,547,245) | 13.43 | 40.91 |
| SingleCycle | single | rv32im | xrq | comb | 2,165,487 | 8.20 | 139.83 |
| SingleCycle | single | rv32im | xrq | i8 | 3,503,167 | 13.26 | 46.89 |
| Pipelined | double | rv32i | tflm | comb | 46,608,098 (46,607,965-46,608,230) | 176.42 | 245.95 |
| Pipelined | double | rv32i | loop | comb | 45,147,026 (45,146,893-45,147,158) | 170.89 | 238.24 |
| Pipelined | double | rv32i | xrq | comb | 43,929,438 | 166.28 | 538.66 |
| Pipelined | double | rv32i | xrq | i8 | 43,937,798 | 166.31 | 474.09 |
| Pipelined | double | rv32im | tflm | comb | 3,305,260 (3,305,258-3,305,261) | 12.51 | 215.42 |
| Pipelined | double | rv32im | tflm | i8 | 4,642,940 (4,642,938-4,642,941) | 17.57 | 30.73 |
| Pipelined | double | rv32im | loop | comb | 2,796,650 (2,796,648-2,796,651) | 10.59 | 182.27 |
| Pipelined | double | rv32im | loop | i8 | 4,142,690 (4,142,688-4,142,691) | 15.68 | 27.42 |
| Pipelined | double | rv32im | xrq | comb | 2,708,949 | 10.25 | 176.43 |
| Pipelined | double | rv32im | xrq | i8 | 4,046,629 | 15.32 | 43.60 |
| Pipelined | single | rv32i | tflm | comb | 46,558,337 (46,558,074-46,558,600) | 176.23 | 245.69 |
| Pipelined | single | rv32i | loop | comb | 45,097,265 (45,097,002-45,097,528) | 170.70 | 237.98 |
| Pipelined | single | rv32i | xrq | comb | 43,916,062 | 166.23 | 538.50 |
| Pipelined | single | rv32i | xrq | i8 | 43,924,422 | 166.26 | 473.94 |
| Pipelined | single | rv32im | tflm | comb | 3,252,286 (3,252,285-3,252,287) | 12.31 | 211.97 |
| Pipelined | single | rv32im | tflm | i8 | 4,589,966 (4,589,965-4,589,967) | 17.37 | 30.38 |
| Pipelined | single | rv32im | loop | comb | 2,743,676 (2,743,675-2,743,677) | 10.39 | 178.82 |
| Pipelined | single | rv32im | loop | i8 | 4,089,716 (4,089,715-4,089,717) | 15.48 | 27.07 |
| Pipelined | single | rv32im | xrq | comb | 2,697,245 | 10.21 | 175.67 |
| Pipelined | single | rv32im | xrq | i8 | 4,034,925 | 15.27 | 43.47 |

## Place and route (sky130, OpenROAD)

`bench/pnr.sh`: OpenROAD-flow-scripts (Docker image pinned) from Verilog to GDS on sky130 HD, every design with the same 8.0 ns clock target and 20% of the period as input and output delay. Ibex is lowRISC's core as ORFS ships it (RV32IMC, fast multiplier, flip-flop register file), constrained the same way. Post-route numbers from the flow: standard-cell area, worst setup slack, the clock that slack allows, total power at the target clock with the flow's default switching activity (not activity from the benchmark), routing DRC errors, and the flow's equivalence check of the synthesized against the routed netlist. A design ending -norvfi is the same core built without its RVFI port (riscv-formal's interface; CoreConfig.rvfi off), which `scripts/rvfi-equiv.sh` proves equal to the default build on every other output. Ibex as ORFS ships it has no RVFI, so the -norvfi rows are the ones to compare with it.

| design | area (um^2) | vs pipelined rv32i | utilization | setup slack (ns) | fmax (MHz) | power (mW) | DRC errors | equivalence |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| ibex | 164,987 | 1.39x | 0.64 | -0.197 | 122.1 | 30.41 | 0 | identical |
| pipelined-rv32i | 118,851 | 1.00x | 0.55 | -0.111 | 123.3 | 24.14 | 0 | identical |
| pipelined-rv32im-i8 | 151,188 | 1.27x | 0.54 | -0.232 | 121.5 | 29.02 | 0 | identical |
| pipelined-rv32im-xrq-i8 | 179,583 | 1.51x | 0.55 | -0.802 | 113.6 | 31.18 | 0 | identical |
| pipelined-rv32i-xrq-i8 | 182,231 | 1.53x | 0.56 | -0.929 | 112.0 | 31.28 | 0 | identical |
| pipelined-rv32i-norvfi | 100,787 | 0.85x | 0.53 | -0.079 | 123.8 | 20.13 | 0 | identical |
| pipelined-rv32im-i8-norvfi | 130,418 | 1.10x | 0.52 | -0.106 | 123.4 | 23.74 | 0 | identical |
| pipelined-rv32im-xrq-i8-norvfi | 163,477 | 1.38x | 0.56 | -1.126 | 109.6 | 25.47 | 0 | identical |
| pipelined-rv32i-xrq-i8-norvfi | 164,824 | 1.39x | 0.56 | -0.705 | 114.9 | 24.93 | 0 | identical |

What RVFI costs, and each core without it against Ibex (area 164,987 um^2, fmax 122.1 MHz):

| design | area with RVFI | area without | RVFI share of area | fmax without (MHz) | area vs Ibex | fmax vs Ibex |
|---|---:|---:|---:|---:|---:|---:|
| pipelined-rv32i | 118,851 | 100,787 | 15.2% | 123.8 | 0.61x | 1.01x |
| pipelined-rv32im-i8 | 151,188 | 130,418 | 13.7% | 123.4 | 0.79x | 1.01x |
| pipelined-rv32im-xrq-i8 | 179,583 | 163,477 | 9.0% | 109.6 | 0.99x | 0.90x |
| pipelined-rv32i-xrq-i8 | 182,231 | 164,824 | 9.6% | 114.9 | 1.00x | 0.94x |

Time per inference at the post-route clock (fmax above), pipelined core, double rounding: mean cycles from the tables above divided by fmax. Each design runs the kernels its configuration has.

| design | kernel | unit | MLP cycles | MLP (us) | AD01 cycles | AD01 (ms) |
|---|---|---|---:|---:|---:|---:|
| pipelined-rv32i | tflm | comb | 433,316 | 3,514.3 | 46,608,098 | 378.01 |
| pipelined-rv32i | loop | comb | 421,048 | 3,414.8 | 45,147,026 | 366.16 |
| pipelined-rv32im-i8 | tflm | i8 | 44,153 | 363.4 | 4,642,940 | 38.21 |
| pipelined-rv32im-i8 | loop | i8 | 40,073 | 329.8 | 4,142,690 | 34.10 |
| pipelined-rv32im-xrq-i8 | xrq | i8 | 37,649 | 331.4 | 4,046,629 | 35.62 |
| pipelined-rv32i-xrq-i8 | xrq | i8 | 393,112 | 3,509.9 | 43,937,798 | 392.30 |
| pipelined-rv32i-norvfi | tflm | comb | 433,316 | 3,500.1 | 46,608,098 | 376.48 |
| pipelined-rv32i-norvfi | loop | comb | 421,048 | 3,401.0 | 45,147,026 | 364.68 |
| pipelined-rv32im-i8-norvfi | tflm | i8 | 44,153 | 357.8 | 4,642,940 | 37.63 |
| pipelined-rv32im-i8-norvfi | loop | i8 | 40,073 | 324.7 | 4,142,690 | 33.57 |
| pipelined-rv32im-xrq-i8-norvfi | xrq | i8 | 37,649 | 343.5 | 4,046,629 | 36.92 |
| pipelined-rv32i-xrq-i8-norvfi | xrq | i8 | 393,112 | 3,421.3 | 43,937,798 | 382.40 |
