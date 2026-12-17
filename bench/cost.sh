#!/usr/bin/env bash
# Hardware-cost proxy for each core configuration: Yosys generic synthesis
# (synth -flatten, flip-flops legalized to plain D flip-flops), then the total
# cell count and Yosys's CMOS transistor estimate (stat -tech cmos). A proxy for
# comparing configurations, not area.
# Writes build/bench/cost.csv. Needs sbt and yosys. COST_JOBS: parallel syntheses.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
OUT=build/bench/cost
. bench/configs.sh
command -v yosys >/dev/null || { echo "yosys not found" >&2; exit 1; }
rm -rf "$OUT"
mkdir -p "$OUT"

for core in single pipelined; do
  for cfg in $CONFIGS; do
    echo "$core $OUT/$core-$cfg $(emit_opts $cfg)"
  done
done >"$OUT/emit.txt"
# Without RVFI: Verilog for bench/pnr.sh only, not in cost.csv.
for c in $PNR_BASE; do
  echo "pipelined $OUT/pipelined-$c-norvfi $(emit_opts $c-norvfi)"
done >>"$OUT/emit.txt"
sbt -batch "runMain presage.Emit batch $OUT/emit.txt" >/dev/null

# $scopeinfo cells only record the flattened hierarchy: drop them. Flip-flops with enable
# or synchronous reset become plain flip-flops and gates, which the CMOS estimate covers.
synth() {
  local dir=$1 top=PipelinedCore
  case $dir in */single-*) top=SingleCycleCore ;; esac
  yosys -q -p "read_verilog -sv $dir/*.sv; synth -flatten -top $top; delete t:\$scopeinfo; \
    dfflegalize -cell \$_DFF_P_ 01; opt_clean; \
    tee -o $dir/stat.txt stat; tee -o $dir/cmos.txt stat -tech cmos" >"$dir/yosys.log" 2>&1 ||
    { tail "$dir/yosys.log" >&2; return 1; }
}
export -f synth
printf '%s\n' "$OUT"/*-rv32* | xargs -P "${COST_JOBS:-4}" -I{} bash -c 'synth "$1"' _ {}

echo "core,config,cells,cmos_transistors" > build/bench/cost.csv
for core in single pipelined; do
  for cfg in $CONFIGS; do
    dir=$OUT/$core-$cfg
    cells=$(awk '$2 == "cells" {print $1; exit}' "$dir/stat.txt")
    cmos=$(awk '/Estimated number of transistors:/ {print $NF; exit}' "$dir/cmos.txt")
    # A trailing + means some cells have no transistor estimate: the number is a lower bound.
    case $cmos in *+) echo "lower-bound transistor estimate for $core $cfg" >&2; exit 1 ;; esac
    if [ -z "$cells" ] || [ -z "$cmos" ]; then echo "no counts for $core $cfg" >&2; exit 1; fi
    echo "$core,$cfg,$cells,$cmos" | tee -a build/bench/cost.csv
  done
done
