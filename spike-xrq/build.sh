#!/usr/bin/env bash
# Build the Xrq Spike extension against an installed Spike.
# Usage: spike-xrq/build.sh [spike-prefix] [output]
set -euo pipefail
PREFIX=${1:-$(dirname "$(dirname "$(command -v spike)")")}
OUT=${2:-build/spike-xrq/libxrq.so}
mkdir -p "$(dirname "$OUT")"
HERE=$(dirname "$0")
FLAGS=(-std=c++20 -O2 -shared -fPIC -I"$PREFIX/include" -I"$PREFIX/include/riscv" -I"$HERE")
if [ "$(uname)" = Darwin ]; then FLAGS+=(-undefined dynamic_lookup); fi
${CXX:-c++} "${FLAGS[@]}" "$HERE/xrq_spike.cc" -o "$OUT"
echo "$OUT"
