# Benchmark results

Produced by `bench/run.sh` at commit `bench-v2`. Every number below is read from that run's output files.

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

`bench/sky130.sh`: SkyWater sky130 HD cells at the typical corner (25 C, 1.8 V), mapped by Yosys and sized by ABC. The path is ABC's longest register-to-register delay without wire load: a lower bound on the clock period, not signoff timing. The multiplier and divider are combinational, and the register file is flip-flops.

| core | config | area (um^2) | vs rv32i | path (ns) | fmax bound (MHz) |
|---|---|---:|---:|---:|---:|
| single | rv32i | 71,589 | 1.00x | 5.80 | 172 |
| single | rv32im | 216,287 | 3.02x | 63.55 | 16 |
| single | rv32i-xrq | 131,043 | 1.83x | 11.58 | 86 |
| single | rv32im-xrq | 229,570 | 3.21x | 63.59 | 16 |
| pipelined | rv32i | 96,987 | 1.00x | 4.32 | 232 |
| pipelined | rv32im | 231,382 | 2.39x | 63.93 | 16 |
| pipelined | rv32i-xrq | 156,222 | 1.61x | 11.51 | 87 |
| pipelined | rv32im-xrq | 249,070 | 2.57x | 65.27 | 15 |

## Time per inference

Mean cycles per image times the path above: `loop` on the core without Xrq, `xrq` on the core with it, so the Xrq kernel pays for any longer path.

| core | rounding | isa | loop (us) | xrq (us) | loop / xrq |
|---|---|---|---:|---:|---:|
| SingleCycle | double | rv32i | 1,771.2 | 3,279.6 | 0.54x |
| SingleCycle | double | rv32im | 1,419.6 | 1,310.3 | 1.08x |
| SingleCycle | single | rv32i | 1,765.0 | 3,275.7 | 0.54x |
| SingleCycle | single | rv32im | 1,346.3 | 1,288.9 | 1.04x |
| Pipelined | double | rv32i | 1,817.4 | 4,523.2 | 0.40x |
| Pipelined | double | rv32im | 1,764.6 | 1,657.1 | 1.06x |
| Pipelined | single | rv32i | 1,812.1 | 4,519.3 | 0.40x |
| Pipelined | single | rv32im | 1,680.1 | 1,637.9 | 1.03x |
