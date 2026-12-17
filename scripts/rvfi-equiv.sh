#!/usr/bin/env bash
# The core without its RVFI port (CoreConfig.rvfi off, the build bench/pnr.sh
# places and routes against Ibex) is equivalent to the verified core on every
# other output: memory ports, for every input sequence from reset. For both
# cores and every configuration in PNR_BASE (bench/configs.sh): Yosys maps both
# netlists to gates and flip-flops, drops the RVFI outputs from the default
# build, pairs signals by name (equiv_make; the next PC into Fetch is left
# unpaired: its two low bits reach only RVFI, and synthesis sets them freely
# once RVFI is gone), and proves each pair equal by
# simulation-free induction (equiv_simple, equiv_induct); equiv_status -assert
# fails if any pair is unproven.
# Needs sbt and yosys. Writes build/rvfi-equiv/<core>-<config>/equiv.log.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
. bench/configs.sh
OUT=build/rvfi-equiv
command -v yosys >/dev/null || { echo "yosys not found" >&2; exit 1; }
rm -rf "$OUT"
mkdir -p "$OUT"

for core in single pipelined; do
  for c in $PNR_BASE; do
    echo "$core $OUT/$core-$c/gold $(emit_opts $c)"
    echo "$core $OUT/$core-$c/gate $(emit_opts $c-norvfi)"
  done
done >"$OUT/emit.txt"
sbt -batch "runMain presage.Emit batch $OUT/emit.txt" >/dev/null

check() { # dir
  local dir=$1 top=PipelinedCore
  case $dir in */single-*) top=SingleCycleCore ;; esac
  load() { echo "read_verilog -sv $dir/$1/*.sv; prep -top $top; flatten; memory_map; opt -full; \
    rename $top $1; design -stash $1;"; }
  yosys -q -l "$dir/equiv.log" -p "$(load gold) $(load gate) \
    design -copy-from gold -as gold gold; design -copy-from gate -as gate gate; \
    delete -port gold/io_rvfi_*; opt_clean; \
    equiv_make -blacklist $OUT/unpaired.txt gold gate equiv; hierarchy -top equiv; \
    equiv_simple -seq 5; equiv_induct -seq 5; equiv_status -assert" >/dev/null 2>&1 ||
    { echo "FAIL $dir"; tail -5 "$dir/equiv.log" >&2; return 1; }
  echo "PASS $dir: $(grep -o 'Found [0-9]* \$equiv cells.*' "$dir/equiv.log" | head -1)"
}
echo fetch.io_next >"$OUT/unpaired.txt"
export -f check
export OUT
ls -d "$OUT"/*/ | sed 's:/$::' | xargs -P "${EQUIV_JOBS:-4}" -I{} bash -c 'check "$1"' _ {}
