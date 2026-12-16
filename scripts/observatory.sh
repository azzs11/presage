#!/usr/bin/env bash
# One case of the weekly check of NN libraries' requantization against
# TensorFlow Lite Micro: rqcheck on a library's requantization for a range of
# shifts, once with the library and TFLite Micro at their pinned commits and
# once at their default branches as they are now. The pinned result is the
# expected one; a different result now means a change upstream changed what is
# true.
#   scripts/observatory.sh <case> [A..B]
# Cases: cmsis-nn-single, cmsis-nn-double, muriscv-nn-double, nmsis-double,
# esp-nn-double. Shifts default to TFLite Micro's whole range, -31..30.
# Writes build/observatory/<case>_<A>_<B>.json and exits 1 if the results differ.
# scripts/observatory-report.py turns the JSON files into a table.
# Needs clang, saw 1.6 (with z3) and git.
set -euo pipefail
cd "$(dirname "$0")/.."
CASE=${1:?usage: observatory.sh <case> [A..B]}
SHIFTS=${2:--31..30}
O=build/observatory
X=tools/rqcheck/examples
mkdir -p "$O/head" "$O/pinned"
if [ ! -f "$O/head/nnlibs/commits.txt" ]; then
  scripts/fetch-tflm.sh "$O/head/tflm" head >"$O/head/tflm.commit"
  scripts/fetch-nnlibs.sh "$O/head/nnlibs" head
fi
if [ ! -d "$O/pinned/tflm/.git" ]; then
  scripts/fetch-tflm.sh "$O/pinned/tflm"
  scripts/fetch-nnlibs.sh "$O/pinned/nnlibs"
fi

args() { # library tree
  local L=$1
  case $CASE in
    cmsis-nn-single) echo "--rounding single -DCMSIS_NN_USE_SINGLE_ROUNDING -I $L/cmsis-nn/Include $X/cmsis-nn.c" ;;
    cmsis-nn-double) echo "-I $L/cmsis-nn/Include $X/cmsis-nn.c" ;;
    muriscv-nn-double) echo "--rvv -I $L/muriscv-nn/Include $X/muriscv-nn.c" ;;
    nmsis-double) echo "--rvv -I proofs/libs/nmsis-host -I $L/nmsis/NMSIS/NN/Include -I $L/nmsis/NMSIS/DSP/Include $X/nmsis.c" ;;
    esp-nn-double) echo "-I $L/esp-nn/src/common $X/esp-nn.c" ;;
    *) echo "unknown case $CASE" >&2; exit 2 ;;
  esac
}
lib=${CASE%-*}
tag=${CASE}_${SHIFTS%..*}_${SHIFTS#*..}
status=()
for mode in pinned head; do
  got=0
  # shellcheck disable=SC2046
  tools/rqcheck/rqcheck --tflm "$O/$mode/tflm" --shifts "$SHIFTS" $(args "$O/$mode/nnlibs") \
    >"$O/$tag.$mode.txt" 2>&1 || got=$?
  status+=("$got")
done
headc=$(awk -v n="$lib" '$1 == n {print $3}' "$O/head/nnlibs/commits.txt")
pinc=$(git -C "$O/pinned/nnlibs/$lib" rev-parse HEAD)
cat >"$O/$tag.json" <<J
{"case":"$CASE","library":"$lib","rounding":"${CASE##*-}","shifts":"$SHIFTS",
 "pinned":{"commit":"$pinc","tflm":"$(git -C "$O/pinned/tflm" rev-parse HEAD)","status":${status[0]}},
 "head":{"commit":"$headc","tflm":"$(cat "$O/head/tflm.commit")","status":${status[1]}}}
J
echo "$CASE shifts $SHIFTS: pinned ${status[0]}, head ${status[1]}"
[ "${status[0]}" = "${status[1]}" ]
