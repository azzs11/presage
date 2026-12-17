#!/usr/bin/env bash
# The P4 benchmark, end to end:
#   1. bench/model.py      train, convert (TFLite, int8) and export the model
#   2. bench/golden.cc     TFLM's reference on the host, both rounding modes:
#                          multipliers, expected outputs, comparison with TFLite
#   3. host check          the kernels against TFLM's reference on every test
#                          image, with the Spike extension's C semantics
#   4. cross-compile       bench/infer.cc for rv32i and rv32im, TFLM, loop
#                          and Xrq kernels, double and single rounding
#   5. AD01                the same steps 2-4 for MLPerf Tiny's anomaly-detection
#                          model and ToyCar clip (bench/ad.py), in build/bench/ad
#   6. BenchSpec           every program on both cores: outputs must equal TFLM's
#                          reference; cycles per image to build/bench/cycles.csv,
#                          per AD01 window to build/bench/ad-cycles.csv
#   7. bench/cost.sh       hardware-cost proxy to build/bench/cost.csv
#   8. bench/sky130.sh     sky130 area and critical path to build/bench/sky130.csv
#   9. bench/sta.sh        OpenSTA clock period to build/bench/sta.csv
#  10. bench/report.py     build/bench/RESULTS.md from the above
#
# Needs uv, clang++, sbt, verilator, yosys, docker, and a RISC-V GCC with newlib and
# libstdc++ for rv32i/rv32im (RISCV_PREFIX, default the pinned xPack
# riscv-none-elf-gcc 15.2.0-1 in ~/.local/opt).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
IMAGES=${BENCH_IMAGES:-16}
AD_WINDOWS=${BENCH_AD_WINDOWS:-2}
B=build/bench
XPACK=$HOME/.local/opt/xpack-riscv-none-elf-gcc-15.2.0-1/bin/riscv-none-elf-
RISCV_PREFIX=${RISCV_PREFIX:-$XPACK}
TFLM=build/tflm/tensorflow/lite/micro/kernels/internal

scripts/fetch-tflm.sh build/tflm
uv run --no-project --python 3.12 --with tensorflow==2.22.0 --with scikit-learn==1.10.0 \
  --with numpy==2.5.5 python bench/model.py "$B" 2>&1 | grep 'test accuracy'

for mode in double single; do
  flags=""
  if [ $mode = single ]; then flags=-DTFLITE_SINGLE_ROUNDING=1; fi
  clang++ -std=c++17 -O1 -Wall -fsanitize=address,undefined $flags -I "$B" -I build/tflm \
    bench/golden.cc $TFLM/quantization_util.cc $TFLM/common.cc -o "$B/golden-$mode"
  "$B/golden-$mode" 360 "$B/all_$mode.h" | tee "$B/golden-$mode.txt"
  "$B/golden-$mode" "$IMAGES" "$B/core_$mode.h" >/dev/null
  for kernel in tflm loop xrq; do
    extra=""
    if [ $kernel = xrq ]; then extra="-DBENCH_XRQ -DBENCH_HOST"; fi
    if [ $kernel = loop ]; then extra=-DBENCH_LOOP; fi
    clang++ -std=c++17 -O1 -Wall -Wno-main -fsanitize=address,undefined $flags $extra \
      "-DBENCH_DATA=\"all_$mode.h\"" -I "$B" -I build/tflm -I spike-xrq bench/infer.cc \
      $TFLM/common.cc -o "$B/host-$kernel-$mode"
    "$B/host-$kernel-$mode" || { echo "host check failed: $kernel $mode" >&2; exit 1; }
  done
done
echo "host check: all three kernels equal TFLM's reference on all 360 images, both modes"

cross() { # <header dir> <linker script> <output dir>
  mkdir -p "$3"
  rm -f "$3"/*.elf
  for isa in rv32i rv32im; do
    for kernel in tflm loop xrq; do
      for mode in double single; do
        flags=""
        if [ $mode = single ]; then flags=-DTFLITE_SINGLE_ROUNDING=1; fi
        extra=""
        if [ $kernel = xrq ]; then extra=-DBENCH_XRQ; fi
        if [ $kernel = loop ]; then extra=-DBENCH_LOOP; fi
        "${RISCV_PREFIX}g++" -march=${isa}_zicsr -mabi=ilp32 -O2 -DNDEBUG -std=c++17 \
          -fno-exceptions -fno-rtti -fno-threadsafe-statics -ffunction-sections \
          -Wl,--gc-sections,--no-warn-rwx-segments -nostartfiles -static -T "$2" $flags $extra \
          "-DBENCH_DATA=\"core_$mode.h\"" -I "$1" -I build/tflm \
          bench/crt0.S bench/infer.cc $TFLM/common.cc -o "$3/$isa-$kernel-$mode.elf"
      done
    done
  done
  "${RISCV_PREFIX}size" "$3"/*.elf
}
cross "$B" bench/link.ld "$B/elf"

# AD01: the model and clip as MLCommons ships them, through the same steps.
A=$B/ad
uv run --no-project --python 3.12 --with tensorflow==2.22.0 --with numpy==2.5.5 \
  python bench/ad.py "$A" 2>&1 | grep '^AD01'
for mode in double single; do
  flags=""
  if [ $mode = single ]; then flags=-DTFLITE_SINGLE_ROUNDING=1; fi
  clang++ -std=c++17 -O1 -Wall -fsanitize=address,undefined $flags -I "$A" -I build/tflm \
    bench/golden.cc $TFLM/quantization_util.cc $TFLM/common.cc -o "$A/golden-$mode"
  "$A/golden-$mode" 196 "$A/all_$mode.h" | tee "$A/golden-$mode.txt"
  "$A/golden-$mode" "$AD_WINDOWS" "$A/core_$mode.h" >/dev/null
  for kernel in tflm loop xrq; do
    extra=""
    if [ $kernel = xrq ]; then extra="-DBENCH_XRQ -DBENCH_HOST"; fi
    if [ $kernel = loop ]; then extra=-DBENCH_LOOP; fi
    clang++ -std=c++17 -O1 -Wall -Wno-main -fsanitize=address,undefined $flags $extra \
      "-DBENCH_DATA=\"all_$mode.h\"" -I "$A" -I build/tflm -I spike-xrq bench/infer.cc \
      $TFLM/common.cc -o "$A/host-$kernel-$mode"
    "$A/host-$kernel-$mode" || { echo "AD01 host check failed: $kernel $mode" >&2; exit 1; }
  done
done
echo "AD01 host check: all three kernels equal TFLM's reference on all 196 windows, both modes"
# The weights need more than the 64 KiB the MLP runs in.
sed 's/LENGTH = 64K/LENGTH = 512K/' bench/link.ld >"$A/link.ld"
cross "$A" "$A/link.ld" "$B/elf-ad"

sbt -batch "testOnly presage.core.BenchSpec"
bench/cost.sh
bench/sky130.sh
bench/sta.sh
python3 bench/report.py "$B"
