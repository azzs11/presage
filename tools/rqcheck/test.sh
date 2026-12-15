#!/usr/bin/env bash
# rqcheck on library code with known answers: each case must give its
# expected exit status (0 proved, 3 proved for TFLite's multipliers only,
# 1 a difference TFLite can produce).
set -euo pipefail
cd "$(dirname "$0")/../.."
scripts/fetch-nnlibs.sh build/nnlibs
L=build/nnlibs X=tools/rqcheck/examples
fail=0
expect() { # status, rqcheck arguments...
  local want=$1; shift
  local got=0
  tools/rqcheck/rqcheck "$@" > build/rqcheck.out 2>&1 || got=$?
  if [ "$got" = "$want" ]; then echo "ok   ($got) $*"; else
    echo "FAIL (got $got, want $want) $*"; cat build/rqcheck.out; fail=1; fi
}
expect 0 --rounding single -DCMSIS_NN_USE_SINGLE_ROUNDING -I $L/cmsis-nn/Include $X/cmsis-nn.c
expect 3 -I $L/cmsis-nn/Include $X/cmsis-nn.c
expect 1 --rvv --shifts 1..2 -I $L/muriscv-nn/Include $X/muriscv-nn.c
expect 0 --rvv --shifts -2..2 -I $L/muriscv-nn-fix/Include $X/muriscv-nn.c
expect 0 --rvv --shifts -2..2 -I proofs/libs/nmsis-host -I $L/nmsis/NMSIS/NN/Include \
  -I $L/nmsis/NMSIS/DSP/Include $X/nmsis.c
exit $fail
