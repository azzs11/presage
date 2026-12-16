#!/usr/bin/env bash
# Standard-cell synthesis of every core configuration on SkyWater sky130: the
# HD library at its typical corner (25 C, 1.8 V). Yosys maps the design onto
# the library's cells and ABC sizes the gates, then reports the mapped area
# and the longest combinational path between registers. That delay is ABC's
# estimate without wire load: a lower bound on the clock period, not signoff
# timing (bench/sta.sh times the mapped netlist). Reads the Verilog
# bench/cost.sh emitted to build/bench/cost.
# Writes build/bench/sky130.csv. Needs yosys (with ABC) and curl.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
# The library as the OpenROAD flow scripts ship it, at a pinned commit.
LIB=build/sky130/sky130_fd_sc_hd__tt_025C_1v80.lib
URL=https://raw.githubusercontent.com/The-OpenROAD-Project/OpenROAD-flow-scripts/81a1a5bf6e18718e20945ebf44b687bebc7a966f/flow/platforms/sky130hd/lib/sky130_fd_sc_hd__tt_025C_1v80.lib
SHA=ec0e1067a35c8bf20b11e58d1e8ac53326067e4dac84a125cc1b917a3518d0d9
command -v yosys >/dev/null || { echo "yosys not found" >&2; exit 1; }
sha() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }
if [ ! -f "$LIB" ] || [ "$(sha "$LIB")" != "$SHA" ]; then
  mkdir -p "$(dirname "$LIB")"
  curl -sSLf -o "$LIB" "$URL"
  [ "$(sha "$LIB")" = "$SHA" ] || { echo "sky130 library checksum mismatch" >&2; exit 1; }
fi
OUT=build/bench/cost
CONFIGS="rv32i rv32im rv32i-xrq rv32im-xrq"
for core in single pipelined; do
  for cfg in $CONFIGS; do
    [ -f "$OUT/$core-$cfg/filelist.f" ] || { echo "run bench/cost.sh first" >&2; exit 1; }
  done
done

map() {
  local dir=$1 top=PipelinedCore
  case $dir in */single-*) top=SingleCycleCore ;; esac
  yosys -q -l "$dir/sky130.log" -p "read_liberty -lib $LIB; read_verilog -sv $dir/*.sv; \
    synth -flatten -top $top; delete t:\$scopeinfo; dfflibmap -liberty $LIB; \
    abc -liberty $LIB -script +strash;dch;map,-B,0.9;topo;stime,-c;buffer,-c;upsize,-c;dnsize,-c;stime,-p; \
    opt_clean; write_verilog -noattr -noexpr $dir/sky130.v; tee -o $dir/sky130_stat.txt stat -liberty $LIB" >/dev/null 2>&1 ||
    { tail "$dir/sky130.log" >&2; return 1; }
}
export -f map
export LIB
printf '%s\n' "$OUT"/*-rv32* | xargs -P "${COST_JOBS:-4}" -I{} bash -c 'map "$1"' _ {}

echo "core,config,area_um2,path_ps" > build/bench/sky130.csv
for core in single pipelined; do
  for cfg in $CONFIGS; do
    dir=$OUT/$core-$cfg
    # Every cell must be a library cell: a leftover Yosys primitive has no area.
    if grep -q '\$_' "$dir/sky130_stat.txt"; then echo "unmapped cells in $core $cfg" >&2; exit 1; fi
    area=$(awk '/Chip area for module/ {print $NF; exit}' "$dir/sky130_stat.txt")
    # The last report is after gate sizing.
    path=$(grep -o 'Delay = *[0-9.]* ps' "$dir/sky130.log" | tail -1 | awk '{print $3}')
    if [ -z "$area" ] || [ -z "$path" ]; then echo "no area or delay for $core $cfg" >&2; exit 1; fi
    echo "$core,$cfg,$area,$path" | tee -a build/bench/sky130.csv
  done
done
