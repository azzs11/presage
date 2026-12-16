#!/usr/bin/env bash
# The P4 benchmark, end to end:
#   1. bench/model.py      train, convert (TFLite, int8) and export the model
#   2. bench/golden.cc     TFLM's reference on the host, both rounding modes:
#                          multipliers, expected outputs, comparison with TFLite
#   3. host check          the kernels against TFLM's reference on every test
#                          image, with the Spike extension's C semantics
#   4. cross-compile       bench/infer.cc for rv32i and rv32im, TFLM, loop
#                          and Xrq kernels, double and single rounding
#   5. BenchSpec           every program on both cores: outputs must equal TFLM's
#                          reference; cycles per image to build/bench/cycles.csv
#   6. bench/cost.sh       hardware-cost proxy to build/bench/cost.csv
#   7. bench/sky130.sh     sky130 area and critical path to build/bench/sky130.csv
#   8. bench/sta.sh        OpenSTA clock period to build/bench/sta.csv
#   9. bench/report.py     build/bench/RESULTS.md from the above
#
# Needs uv, clang++, sbt, verilator, yosys, docker, and a RISC-V GCC with newlib and
# libstdc++ for rv32i/rv32im (RISCV_PREFIX, default the pinned xPack
# riscv-none-elf-gcc 15.2.0-1 in ~/.local/opt).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
IMAGES=${BENCH_IMAGES:-16}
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

mkdir -p "$B/elf"
rm -f "$B"/elf/*.elf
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
        -Wl,--gc-sections,--no-warn-rwx-segments -nostartfiles -static -T bench/link.ld $flags $extra \
        "-DBENCH_DATA=\"core_$mode.h\"" -I "$B" -I build/tflm \
        bench/crt0.S bench/infer.cc $TFLM/common.cc -o "$B/elf/$isa-$kernel-$mode.elf"
    done
  done
done
"${RISCV_PREFIX}size" "$B"/elf/*.elf

sbt -batch "testOnly presage.core.BenchSpec"
bench/cost.sh
bench/sky130.sh
bench/sta.sh
python3 bench/report.py "$B"
