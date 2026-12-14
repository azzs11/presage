#!/usr/bin/env bash
# Requantization proofs:
#   requant.saw  TFLite Micro == RVV 1.0, P v0.6 and Xrq sequences
#   impl.saw     Spike extension C, the Chisel datapath and the riscv-formal
#                instruction models (formal/insns) == Xrq.cry
# Needs clang, saw (1.6, with z3), cryptol, yosys, sbt, spike and a RISC-V GCC on PATH.
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/fetch-tflm.sh build/tflm
mkdir -p build/proofs
for mode in double single; do
  flags=""
  if [ "$mode" = single ]; then flags="-DTFLITE_SINGLE_ROUNDING=1"; fi
  clang++ -std=c++17 -O1 -DNDEBUG $flags -I build/tflm \
    -emit-llvm -c proofs/requant/tflm.cc -o "build/proofs/tflm_$mode.bc"
done
clang -std=c11 -O1 -I spike-xrq -emit-llvm -c proofs/requant/spike_xrq.c \
  -o build/proofs/spike_xrq.bc
sbt -batch "runMain presage.Emit xrq-unit build/proofs/xrq-unit"
yosys -q -p "read_verilog -sv build/proofs/xrq-unit/XrqUnit.sv; prep -top XrqUnit -flatten; \
  write_json build/proofs/xrq_unit.json"
yosys -q -p "read_verilog -sv -DRISCV_FORMAL_ILEN=32 -DRISCV_FORMAL_XLEN=32 formal/insns/insn_rq_*.v; \
  prep; write_json build/proofs/insn_models.json"
python3 proofs/requant/crosscheck.py "${CROSSCHECK_SEED:-0}" "${CROSSCHECK_COUNT:-4096}"
saw proofs/requant/requant.saw
saw proofs/requant/impl.saw
