#!/usr/bin/env bash
# Run the cocotb testbenches in tb/cocotb on Verilator:
#   scripts/cocotb.sh [muldiv] [core]
# muldiv: IterMulDivUnit (M and Xrq, 4 multiplier and 2 quotient bits per
#   cycle) against the Python reference, with random timing and kills.
# core: the pipelined core with M, Xrq and that unit, running the test
#   programs and riscv-tests against a Python memory and RVFI scoreboard.
# Needs verilator (OSS CAD Suite) and uv; cocotb is installed into
# build/cocotb/venv. OPS and SEED pass through to the unit test.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/build/cocotb
BENCHES=${*:-muldiv core}
mkdir -p "$OUT"
# cocotb, pinned, in a virtualenv of its own (not OSS CAD Suite's Python, whose
# libpython does not load from elsewhere on macOS).
COCOTB=2.1.0
VENV=$OUT/venv
if [ ! -x "$VENV/bin/python" ] || ! "$VENV/bin/python" -c "import cocotb, sys;
sys.exit(cocotb.__version__ != '$COCOTB')" 2>/dev/null; then
  rm -rf "$VENV"
  uv venv --quiet --python 3.12 "$VENV"
  uv pip install --quiet --python "$VENV/bin/python" "cocotb==$COCOTB"
fi
PATH="$VENV/bin:$PATH"
unset PYTHONHOME PYTHONPATH
PY=$VENV/bin/python
MUL=4 DIV=2

: > "$OUT/emit.txt"
for b in $BENCHES; do
  case $b in
    muldiv) echo "iter-unit $OUT/muldiv/rtl m xrq iter=$MUL/$DIV" >> "$OUT/emit.txt" ;;
    core)   echo "pipelined $OUT/core/rtl m xrq iter=$MUL/$DIV" >> "$OUT/emit.txt" ;;
    *) echo "unknown bench: $b" >&2; exit 2 ;;
  esac
  rm -rf "${OUT:?}/$b"
done
(cd "$ROOT" && sbt -batch "runMain presage.Emit batch $OUT/emit.txt") > "$OUT/emit.log" 2>&1 ||
  { cat "$OUT/emit.log"; exit 1; }

fail=0
for b in $BENCHES; do
  case $b in
    muldiv)
      args=(IterMulDivUnit test_muldiv "MUL_BITS=$MUL" "DIV_BITS=$DIV"
            "OPS=${OPS:-20000}" "SEED=${SEED:-1}") ;;
    core)
      (cd "$ROOT" && make -s -C programs && scripts/build-riscv-tests.sh) >/dev/null
      progs=""
      # trap.elf checks that custom-0 and CSR 0x7c0 are illegal, as on RV32I: not on
      # this core (ExtensionSpec leaves it out too).
      for p in "$ROOT"/build/programs/*.elf "$ROOT"/build/programs/xrq/*.elf; do
        [ "$(basename "$p")" = trap.elf ] || progs+="$p:0 "
      done
      for p in "$ROOT"/build/programs/selftest/*.elf; do progs+="$p:7 "; done
      # As ProgramSpec: tests for features the core does not have are left out.
      for p in "$ROOT"/build/riscv-tests/*.elf; do
        case $(basename "$p" .elf) in
          rv32ui-p-fence_i|rv32ui-p-ma_data|rv32mi-p-zicntr|rv32mi-p-instret_overflow|rv32mi-p-pmpaddr) ;;
          *) progs+="$p:0 " ;;
        esac
      done
      args=(PipelinedCore test_core "PROGRAMS=$progs") ;;
  esac
  if "$PY" "$ROOT/tb/cocotb/run.py" "$OUT/$b/rtl" "${args[0]}" "${args[1]}" "$OUT/$b/sim" \
       "${args[@]:2}" > "$OUT/$b.log" 2>&1; then
    echo "$b: PASS"
  else
    echo "$b: FAIL (build/cocotb/$b.log)"
    fail=1
  fi
  grep -E "answers checked|programs, |FAIL|Error|assert" "$OUT/$b.log" | grep -v "^ *$" | tail -5 || true
done
exit $fail
