#!/usr/bin/env bash
# Kernel-level proofs (kernels.saw): TFLite Micro's reference fully-connected
# kernel and the benchmark's loop and Xrq kernels (bench/fc.h) == Kernels.cry,
# double and single rounding, for every input the preconditions allow, at a
# fixed shape: KERNEL_IN inputs, KERNEL_OUT outputs (default 4 and 4); and
# CMSIS-NN's arm_fully_connected_s8, unmodified, against the same definition.
# Needs clang and saw 1.6 (with z3).
set -euo pipefail
cd "$(dirname "$0")/../.."
IN=${KERNEL_IN:-4}
OUT=${KERNEL_OUT:-4}
scripts/fetch-tflm.sh build/tflm
scripts/fetch-nnlibs.sh build/nnlibs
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
# CMSIS-NN, pure C path, double and single rounding. Its requantization helper
# is declared always-inline; here it is a plain static inline function, so
# with -fno-inline it stays a call the proof can replace (no arithmetic changes).
C=build/nnlibs/cmsis-nn
for mode in double single; do
  flags=(-DKERNEL_IN="$IN" -DKERNEL_OUT="$OUT" "-D__STATIC_FORCEINLINE=static inline")
  if [ $mode = single ]; then flags+=(-DCMSIS_NN_USE_SINGLE_ROUNDING); fi
  # No LLVM passes: at -O1 clang passes the unused kernel_sum argument as poison,
  # which SAW 1.6 cannot evaluate.
  clang -std=c11 -O1 -Xclang -disable-llvm-passes "${flags[@]}" -I $C -I $C/Include -emit-llvm -c \
    proofs/kernels/cmsis.c -o "build/proofs/fc_cmsis_$mode.bc"
done
printf 'let n_in = %d;\nlet n_out = %d;\nlet n_w = %d;\n' "$IN" "$OUT" $((IN * OUT)) \
  >build/proofs/kernel_shape.saw
echo "shape: $IN inputs, $OUT outputs"
(cd proofs/kernels && CRYPTOLPATH=../requant saw kernels.saw)
