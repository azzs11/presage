#!/usr/bin/env bash
# Requantization in RISC-V NN libraries against TensorFlow Lite Micro:
# muRISCV-NN and NMSIS RVV helpers, compiled unmodified against a one-lane
# intrinsics shim, proved or refuted by SAW (libs.saw); every refutation is
# replayed with the real intrinsics on Spike (replay.c).
# Needs clang, saw 1.6 (with z3), spike and the xPack riscv-none-elf-gcc 15.
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/fetch-tflm.sh build/tflm
scripts/fetch-nnlibs.sh build/nnlibs
XPACK=${XPACK:-$HOME/.local/opt/xpack-riscv-none-elf-gcc-15.2.0-1}
L=build/nnlibs
mkdir -p build/proofs
clang++ -std=c++17 -O1 -DNDEBUG -I build/tflm -emit-llvm -c proofs/requant/tflm.cc \
  -o build/proofs/tflm_double.bc
C=(clang -std=c11 -O1 -emit-llvm -c -I proofs/libs/shim)
for ma in 0 1; do
  "${C[@]}" -DLIB_MURISCV -DSHIM_MA_ONES=$ma -I $L/muriscv-nn/Include proofs/libs/libs.c \
    -o build/proofs/muriscv_ma$ma.bc
done
for ma in 0 1; do
  "${C[@]}" -DLIB_MURISCV -DSHIM_MA_ONES=$ma -I $L/muriscv-nn-fix/Include proofs/libs/libs.c \
    -o build/proofs/muriscv_fix_ma$ma.bc
done
"${C[@]}" -DLIB_NMSIS -I proofs/libs/nmsis-host -I $L/nmsis/NMSIS/NN/Include -I $L/nmsis/NMSIS/DSP/Include \
  proofs/libs/libs.c -o build/proofs/nmsis.bc
(cd proofs/libs && saw libs.saw) | tee build/proofs/libs.log
# Replay the refutations found with mask-agnostic lanes kept (the ones Spike
# can reproduce) on Spike, with GCC's real RVV intrinsics.
W=$(awk '/mask-agnostic lanes set to all ones/{exit}
  /disagreement for muriscv_m/{fn=substr($3, 10)+0}
  /^ *x = /{x=$3} /^ *m = /{m=$3} /^ *s = /{printf "{%d,(int32_t)%sU,(int32_t)%sU,(int32_t)%sU},", fn, x, m, $3}' \
  build/proofs/libs.log)
[ "$(grep -o '},' <<<"$W" | wc -l)" -eq 3 ] || { echo "expected 3 witnesses"; exit 1; }
sed 's/^2:call main/2:li t0, 0x600\n  csrs mstatus, t0\n  call main/' bench/crt0.S > build/proofs/crt0v.S
"$XPACK/bin/riscv-none-elf-g++" -std=c++17 -O1 -march=rv32imv -mabi=ilp32 -nostartfiles \
  -fno-exceptions -fno-rtti -DNDEBUG -T bench/link.ld "-DWITNESSES={$W}" \
  -I build/tflm -I $L/muriscv-nn/Include build/proofs/crt0v.S proofs/libs/replay.cc \
  build/tflm/tensorflow/lite/micro/kernels/internal/common.cc -o build/proofs/replay.elf
out=$(spike --isa=rv32imv -m0x80000000:0x10000 build/proofs/replay.elf 2>&1) || true
[ -z "$out" ] || { echo "replay failed: $out"; exit 1; }  # spike prints only on failure
echo "replayed on Spike: $W"
