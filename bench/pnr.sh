#!/usr/bin/env bash
# Place and route to GDS on sky130 (decision: OpenROAD-flow-scripts in Docker,
# image pinned to ORFS commit 81a1a5bf6, the commit bench/sky130.sh takes its
# liberty file from). For each configuration in PNR_CONFIGS (core-config names
# as in build/bench/cost, emitted by bench/cost.sh) and for lowRISC's Ibex as
# ORFS ships it, the flow synthesizes, floorplans, places, builds the clock
# tree, routes and writes GDS. Constraints (bench/pnr/constraint.sdc.in): one
# clock; inputs and outputs given 20% of the period each, as in ORFS's Ibex
# constraints. The target period is PNR_PERIOD (ns) for every design, Ibex
# included, so the designs are routed under the same conditions.
# Each presage configuration is routed with and without its RVFI port
# (-norvfi): Ibex as ORFS ships it has none.
# Reported from the flow's final metrics: standard-cell area, worst setup
# slack and the clock it allows, total power at the target clock with the
# flow's default switching activity, routing DRC errors, and ORFS's
# equivalence check of the synthesized and the routed netlist.
# Writes build/bench/pnr.csv; GDS and reports stay in build/bench/pnr/<design>.
# Needs docker; the image is amd64 only (slow under emulation on arm64).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
IMAGE=openroad/orfs:26Q4-737-g81a1a5bf6
. bench/configs.sh
PNR_CONFIGS=${PNR_CONFIGS:-$PNR_DEFAULT}
PERIOD=${PNR_PERIOD:-8.0}
JOBS=${PNR_JOBS:-2}
OUT=build/bench/pnr
mkdir -p "$OUT"
command -v docker >/dev/null || { echo "docker not found" >&2; exit 1; }

run() { # design
  local d=$1 dir=$OUT/$1 cfg
  rm -rf "$dir"
  mkdir -p "$dir"
  if [ "$d" = ibex ]; then
    # Ibex's own SDC, with the clock set to the common target
    docker run --rm --platform linux/amd64 "$IMAGE" cat \
      /OpenROAD-flow-scripts/flow/designs/sky130hd/ibex/constraint.sdc |
      sed "s/^set clk_period .*/set clk_period $PERIOD/" >"$dir/constraint.sdc"
    printf 'include /OpenROAD-flow-scripts/flow/designs/sky130hd/ibex/config.mk\nexport SDC_FILE = /work/constraint.sdc\n' \
      >"$dir/config.mk"
    cfg=/work/config.mk
  else
    local src=build/bench/cost/$d top=PipelinedCore
    [ -f "$src/filelist.f" ] || { echo "no Verilog for $d: run bench/cost.sh" >&2; return 1; }
    case $d in single-*) top=SingleCycleCore ;; esac
    mkdir -p "$dir/src"
    cp "$src"/*.sv "$dir/src/"
    sed -e "s/@TOP@/$top/" -e "s/@PERIOD@/$PERIOD/" bench/pnr/constraint.sdc.in >"$dir/constraint.sdc"
    sed -e "s/@NAME@/$d/" -e "s/@TOP@/$top/" bench/pnr/config.mk.in >"$dir/config.mk"
    cfg=/work/config.mk
  fi
  # The flow's parallel make can race on its output directories: run it serially.
  docker run --rm --platform linux/amd64 -v "$ROOT/$dir:/work" "$IMAGE" bash -c \
    "cd /OpenROAD-flow-scripts && source env.sh >/dev/null && cd flow && \
     make DESIGN_CONFIG=$cfg WORK_HOME=/work/flow >/work/flow.log 2>&1" ||
    { echo "flow failed for $d, see $dir/flow.log" >&2; tail -20 "$dir/flow.log" >&2; return 1; }
}
export -f run
export OUT IMAGE PERIOD ROOT
# PNR_ONLY: run the flow for these designs only (the others keep their results).
# PNR_REPORT_ONLY=1: run no flow, only collect the results.
if [ -z "${PNR_REPORT_ONLY:-}" ]; then
  printf '%s\n' ${PNR_ONLY:-ibex $PNR_CONFIGS} | xargs -P "$JOBS" -I{} bash -c 'run "$1"' _ {}
fi

echo "design,period_ns,area_um2,utilization,setup_ws_ns,fmax_mhz,power_mw,drc_errors,lec" >build/bench/pnr.csv
for d in ibex $PNR_CONFIGS; do
  logs=$(ls -d "$OUT/$d"/flow/logs/sky130hd/*/base)
  gds=$(ls "$OUT/$d"/flow/results/sky130hd/*/base/6_final.gds)
  [ -s "$gds" ] || { echo "no GDS for $d" >&2; exit 1; }
  lec=$(grep -q "Circuits are IDENTICAL" "$logs/6_final_lec_check.log" && echo identical || echo "not shown")
  python3 - "$logs" "$d" "$PERIOD" "$lec" <<'PY' | tee -a build/bench/pnr.csv
import json, sys
logs, d, period, lec = sys.argv[1:]
m = json.load(open(f"{logs}/6_report.json"))
r = json.load(open(f"{logs}/5_2_route.json"))
print(",".join([d, period,
  f"{m['finish__design__instance__area__stdcell']:.0f}",
  f"{m['finish__design__instance__utilization']:.3f}",
  f"{m['finish__timing__setup__ws']:.3f}",
  f"{m['finish__timing__fmax__clock:core_clock'] / 1e6:.1f}",
  f"{m['finish__power__total'] * 1e3:.2f}",
  str(int(r['detailedroute__route__drc_errors'])), lec]))
PY
done
