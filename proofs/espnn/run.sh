#!/usr/bin/env bash
# ESP-NN's ESP32-P4 requantization fast paths against TensorFlow Lite Micro
# (espnn.saw). Needs clang and saw 1.6 (with z3).
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/fetch-nnlibs.sh build/nnlibs
E=build/nnlibs/esp-nn
mkdir -p build/proofs
for f in conv mul add exact; do
  # The library's inline asm names RISC-V registers (x0..x31), which clang
  # accepts on AArch64 and rejects on x86, so build for AArch64 everywhere.
  clang -std=gnu11 -O1 -emit-llvm -c -Wno-asm-operand-widths -DCONFIG_IDF_TARGET_ESP32P4=1 \
    --target=aarch64-unknown-linux-gnu -ffreestanding -nostdinc \
    -isystem "$(clang -print-resource-dir)/include" -I proofs/espnn/host -I $E/src/common -I $E/include -I $E/src/convolution -I $E/src/basic_math \
    proofs/espnn/$f.c -o build/proofs/espnn_$f.bc
done
(cd proofs/espnn && CRYPTOLPATH=../requant saw espnn.saw) | tee build/proofs/espnn.log |
  grep -E '^[A-Z][0-9]:'
