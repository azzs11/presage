#!/usr/bin/env bash
# Check the microarchitectural properties in formal/sva with SymbiYosys:
#   scripts/sva.sh [config ...]
# Configs: pipelined (RV32I), pipelined-m-xrq-iter (RV32IM with Xrq, multiplies
# and divides in the iterative unit at 8 bits per cycle), iter-unit (the unit
# alone, M and Xrq, 8 bits per cycle). Default: all three.
#
# Each config runs two tasks: prove (PDR: the properties hold in every
# reachable state, not just to a depth) and cover (each mechanism the
# properties talk about is reachable, and the retirement-gap bound is
# reached, so it is tight: 4 cycles for the refill after a trap, plus 5 while
# a 6-cycle multiply or divide holds EX). Cores with M or Xrq are built with
# altops: the properties are about control, not arithmetic, which is checked
# elsewhere (proofs/requant, ExtensionSpec, tb/cocotb).
# Needs yosys, sby and bitwuzla on PATH (OSS CAD Suite). Exits non-zero if any
# task fails.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/build/sva
CONFIGS=${*:-pipelined pipelined-m-xrq-iter iter-unit}

# config -> Emit arguments, property file, defines, prove depth, cover depth
setup() {
  case $1 in
    pipelined)
      EMIT="pipelined trace"; PROPS=pipeline_props; DEFINES="-DPRESAGE_GAP=@GAP@"
      GAP=4; DEPTH=12; COVER_DEPTH=16 ;;
    pipelined-m-xrq-iter)
      EMIT="pipelined m xrq altops trace iter=8/8"; PROPS=pipeline_props
      DEFINES="-DPRESAGE_XRQ -DPRESAGE_M -DPRESAGE_ITER -DPRESAGE_GAP=@GAP@"
      GAP=9; DEPTH=16; COVER_DEPTH=20 ;;
    iter-unit)
      EMIT="iter-unit m xrq altops iter=8/8"; PROPS=muldiv_props
      DEFINES="-DMUL_BITS=8 -DDIV_BITS=8"; GAP=0; DEPTH=12; COVER_DEPTH=12 ;;
    *) echo "unknown config: $1" >&2; exit 2 ;;
  esac
  DEFINES=${DEFINES//@GAP@/$GAP}
}

for c in $CONFIGS; do setup "$c"; done   # reject unknown configs before building

# Emit every config in one sbt run.
BATCH=$OUT/emit.txt
mkdir -p "$OUT"
: > "$BATCH"
for c in $CONFIGS; do
  setup "$c"
  rm -rf "${OUT:?}/$c"
  mkdir -p "$OUT/$c/rtl"
  read -r kind rest <<< "$EMIT"
  echo "$kind $OUT/$c/rtl $rest" >> "$BATCH"
done
(cd "$ROOT" && sbt -batch "runMain presage.Emit batch $BATCH") > "$OUT/emit.log" 2>&1 ||
  { cat "$OUT/emit.log"; exit 1; }

fail=0
for c in $CONFIGS; do
  setup "$c"
  d=$OUT/$c
  cp "$ROOT/formal/sva/$PROPS.sv" "$d/"
  rtl=$(cd "$d/rtl" && ls *.sv | tr '\n' ' ')
  files=$(cd "$d/rtl" && ls *.sv | sed 's|^|rtl/|')
  {
    sed -e "s|@DEPTH@|$DEPTH|" -e "s|@COVER_DEPTH@|$COVER_DEPTH|" \
        -e "s|@DEFINES@|$DEFINES|g" -e "s|@PROPS@|$PROPS|g" -e "s|@RTL@|$rtl|" \
        -e '/@FILES@/d' "$ROOT/formal/sva/check.sby.in"
    echo "$files"
  } > "$d/check.sby"
  for task in prove cover; do
    if (cd "$d" && sby -f check.sby "$task" > "$task.log" 2>&1); then
      echo "$c $task: PASS"
    else
      echo "$c $task: FAIL (build/sva/$c/$task.log)"
      grep -E "Assert failed|Unreached cover|summary" "$d/$task.log" | head -20 || true
      fail=1
    fi
  done
done
exit $fail
