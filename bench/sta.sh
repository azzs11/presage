#!/usr/bin/env bash
# Static timing of every sky130 netlist bench/sky130.sh wrote, with OpenSTA
# (tools/opensta, a pinned commit, run in Docker). One ideal clock; inputs and
# outputs constrained to it with zero external delay, so memory access time
# is left out, as in bench/sky130.sh; inputs switch instantly and outputs
# drive no load. Wire load is the library's default model ("Small"). The
# minimum period is the test period minus the worst setup slack: it includes
# clock-to-q and setup, unlike ABC's delay. Pre-placement STA, not signoff.
# Writes build/bench/sta.csv and one timing report per configuration (sta.txt
# next to its netlist), with the registers or ports the worst path joins.
# Needs docker.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
IMAGE=presage-opensta
LIB=build/sky130/sky130_fd_sc_hd__tt_025C_1v80.lib
OUT=build/bench/cost
CONFIGS="rv32i rv32im rv32i-xrq rv32im-xrq"
# Longer than any path, so every slack is positive.
PERIOD=200
command -v docker >/dev/null || { echo "docker not found" >&2; exit 1; }
docker image inspect "$IMAGE" >/dev/null 2>&1 || docker build -q -t "$IMAGE" tools/opensta >/dev/null

echo "core,config,period_ps,abc_ps,startpoint,endpoint" > build/bench/sta.csv
for core in single pipelined; do
  top=PipelinedCore
  if [ $core = single ]; then top=SingleCycleCore; fi
  for cfg in $CONFIGS; do
    dir=$OUT/$core-$cfg
    [ -f "$dir/sky130.v" ] || { echo "run bench/sky130.sh first" >&2; exit 1; }
    docker run --rm -v "$ROOT:/w" -e LIB=/w/$LIB -e NETLIST=/w/$dir/sky130.v -e TOP=$top \
      -e PERIOD=$PERIOD "$IMAGE" -no_init -no_splash -exit /w/bench/sta.tcl \
      >"$dir/sta.txt" 2>&1 || { tail "$dir/sta.txt" >&2; exit 1; }
    if grep -qiE '^(error|warning)|unconstrained endpoints' "$dir/sta.txt"; then
      echo "STA check failed for $core $cfg, see $dir/sta.txt" >&2; exit 1
    fi
    slack=$(awk '/^worst slack max/ {print $4}' "$dir/sta.txt")
    start=$(awk '/^path_from/ {print $2}' "$dir/sta.txt")
    end=$(awk '/^path_to/ {print $2}' "$dir/sta.txt")
    [ -n "$slack" ] && [ -n "$start" ] || { echo "no path for $core $cfg" >&2; exit 1; }
    ps=$(awk -v p=$PERIOD -v s="$slack" 'BEGIN {printf "%.0f", (p - s) * 1000}')
    abc=$(awk -F, -v c=$core -v g=$cfg '$1 == c && $2 == g {print $4}' build/bench/sky130.csv)
    # STA adds clock-to-q, setup and wire load to ABC's combinational delay.
    awk -v a="$abc" -v p="$ps" 'BEGIN {exit !(p >= a)}' ||
      { echo "STA period below ABC's bound for $core $cfg: a constraint is missing" >&2; exit 1; }
    echo "$core,$cfg,$ps,$abc,$start,$end" | tee -a build/bench/sta.csv
  done
done
