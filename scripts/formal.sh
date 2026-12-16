#!/usr/bin/env bash
# Run riscv-formal on one core:
#   scripts/formal.sh <single|pipelined>[-m][-xrq][-iter] [jobs]
# -m builds the core with the M extension and checks rv32im. -xrq builds it with
# Xrq and adds its instruction models (formal/insns) and the rqshift CSR;
# formal/insn-csr.patch, applied to the pinned riscv-formal, lets an instruction
# model read one CSR. With either, the core is built with altops and checked
# under RISCV_FORMAL_ALTOPS (see MulDivUnit, XrqUnit and IterMulDivUnit).
# -iter puts the M instructions and Xrq multiplies in the iterative unit with 16
# bits per cycle (4 cycles in EX), so the checks cover the wait and the kill
# within the depths below, and adds a liveness check.
# Needs yosys, sby and boolector on PATH (OSS CAD Suite). Prints one line per
# check and exits non-zero if any check fails.
set -euo pipefail

FORMAL_COMMIT=c992aa61fdfe0846c5ed90324c596202a1c69b76
KIND=${1:?usage: formal.sh <single|pipelined>[-m][-xrq][-iter] [jobs]}
JOBS=${2:-$(getconf _NPROCESSORS_ONLN)}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
RF=$ROOT/build/riscv-formal

BASE=${KIND%%-*}
M=""; XRQ=""; ITER=""
case $KIND in *-m|*-m-*) M=m ;; esac
case $KIND in *-xrq|*-xrq-*) XRQ=xrq ;; esac
case $KIND in *-iter) ITER=iter=16/16 ;; esac
[ "$BASE${M:+-m}${XRQ:+-xrq}${ITER:+-iter}" = "$KIND" ] || { echo "unknown core: $KIND" >&2; exit 2; }
[ -z "$ITER" ] || [ -n "$M$XRQ" ] || { echo "-iter needs -m or -xrq" >&2; exit 2; }
ISA=rv32i${M}${XRQ:+_Xrq}
case $BASE in
  single)    MODULE=SingleCycleCore ;;
  pipelined) MODULE=PipelinedCore ;;
  *) echo "unknown core: $KIND" >&2; exit 2 ;;
esac

if [ ! -d "$RF/.git" ]; then
  git clone --quiet https://github.com/YosysHQ/riscv-formal.git "$RF"
fi
git -C "$RF" fetch --quiet origin
git -C "$RF" checkout --quiet --force "$FORMAL_COMMIT"
git -C "$RF" apply "$ROOT/formal/insn-csr.patch"
cp "$ROOT"/formal/insns/insn_*.v "$RF/insns/"
for isa in rv32i rv32im; do
  { cat "$RF/insns/isa_$isa.txt"; printf 'rq_mulh\nrq_rshr\nrq_mulsr\nrq_clip\n'; } \
    > "$RF/insns/isa_${isa}_Xrq.txt"
done

CORE=presage_${KIND//-/_}
DIR=$RF/cores/$CORE
rm -rf "$DIR"
mkdir -p "$DIR/rtl"
# Cores with M or Xrq are built with altops: the checks then cover everything but the
# multipliers and divider, whose arithmetic is proved (Xrq, proofs/requant) or tested
# against Spike (M, ExtensionSpec).
ALTOPS=""
if [ -n "$M$XRQ" ]; then ALTOPS=altops; fi
(cd "$ROOT" && sbt -batch "runMain presage.Emit $BASE $DIR/rtl $M $XRQ $ALTOPS $ITER") >/dev/null
cp "$ROOT/formal/wrapper.sv" "$DIR/"

FILES=$(cd "$DIR/rtl" && ls *.sv | sed "s|^|@basedir@/cores/@core@/rtl/|")
python3 - "$ROOT/formal/checks.cfg.in" "$DIR/checks.cfg" "$MODULE" "$FILES" "$ISA" "$XRQ" "$ALTOPS" "$ITER" <<'PY'
import sys
src, dst, module, files, isa, xrq, altops, iterative = sys.argv[1:]
text = open(src).read().replace("@CORE@", module).replace("@FILES@", files)
text = text.replace("isa rv32i\n", f"isa {isa}\n")
if altops:
    text = text.replace("[defines]\n", "[defines]\n`define RISCV_FORMAL_ALTOPS\n")
if iterative:
    text = text.replace("cover      1    20\n", "cover      1    20\nliveness   1 10 30\n")
if xrq:
    text = text.replace("[defines]\n", "[defines]\n`define PRESAGE_XRQ\n")
    text += "\n[custom_csrs]\n7c0 m rqshift any\n"
open(dst, "w").write(text)
PY

cd "$DIR"
python3 ../../checks/genchecks.py
if [ -n "$XRQ" ]; then
  # rq.mulsr reads rqshift: give its model the CSR through the patch's defines.
  for f in checks/insn_rq_mulsr_ch*.sby; do
    python3 - "$f" <<'PY'
import sys
p = sys.argv[1]
s = open(p).read()
model = "`define RISCV_FORMAL_INSN_MODEL rvfi_insn_rq_mulsr\n"
assert model in s, p
s = s.replace(model, model + "`define RISCV_FORMAL_INSN_CSR_RDATA rvfi_csr_rqshift_rdata\n"
                            "`define RISCV_FORMAL_INSN_CSR_RMASK rvfi_csr_rqshift_rmask\n")
open(p, "w").write(s)
PY
  done
fi
make -C checks -j"$JOBS" -k >/dev/null 2>&1 || true

fail=0
for d in checks/*/; do
  name=$(basename "$d")
  status=$(cat "$d/status" 2>/dev/null || echo "NO RESULT")
  echo "$name $status"
  case $status in PASS*) ;; *) fail=1 ;; esac
done
exit $fail
