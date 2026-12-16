#!/usr/bin/env bash
# Kernel-level proofs (kernels.saw): TFLite Micro's reference fully-connected
# kernel and the benchmark's loop and Xrq kernels (bench/fc.h) == Kernels.cry,
# double and single rounding, for every input the preconditions allow, at a
# fixed shape: KERNEL_IN inputs, KERNEL_OUT outputs (default 4 and 3).
# Needs clang and saw 1.6 (with z3).
set -euo pipefail
cd "$(dirname "$0")/../.."
IN=${KERNEL_IN:-4}
OUT=${KERNEL_OUT:-3}
scripts/fetch-tflm.sh build/tflm
mkdir -p build/proofs
for kernel in tflm loop xrq; do
  for mode in double single; do
    flags=(-DKERNEL_IN="$IN" -DKERNEL_OUT="$OUT")
    if [ $mode = single ]; then flags+=(-DTFLITE_SINGLE_ROUNDING=1); fi
    if [ $kernel = loop ]; then flags+=(-DBENCH_LOOP); fi
    if [ $kernel = xrq ]; then flags+=(-DBENCH_XRQ -DBENCH_HOST); fi
    # No inlining, so the requantization calls stay calls the proof can replace.
    clang++ -std=c++17 -O1 -fno-inline -DNDEBUG "${flags[@]}" -I . -I build/tflm -I spike-xrq \
      -emit-llvm -c proofs/kernels/kernels.cc -o "build/proofs/fc_${kernel}_$mode.bc"
  done
done
printf 'let n_in = %d;\nlet n_out = %d;\nlet n_w = %d;\n' "$IN" "$OUT" $((IN * OUT)) \
  >build/proofs/kernel_shape.saw
echo "shape: $IN inputs, $OUT outputs"
(cd proofs/kernels && CRYPTOLPATH=../requant saw kernels.saw)
