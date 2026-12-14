#!/usr/bin/env bash
# Run riscv-formal on one core:
#   scripts/formal.sh <single|pipelined|single-xrq|pipelined-xrq> [jobs]
# The -xrq variants build the core with Xrq and add its instruction models
# (formal/insns) and the rqshift CSR. formal/insn-csr.patch lets an instruction
# model read one CSR; it is applied to the pinned riscv-formal.
# Needs yosys, sby and boolector on PATH (OSS CAD Suite). Prints one line per
# check and exits non-zero if any check fails.
set -euo pipefail

FORMAL_COMMIT=c992aa61fdfe0846c5ed90324c596202a1c69b76
KIND=${1:?usage: formal.sh <single|pipelined|single-xrq|pipelined-xrq> [jobs]}
JOBS=${2:-$(getconf _NPROCESSORS_ONLN)}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
RF=$ROOT/build/riscv-formal

XRQ=""
case $KIND in
  *-xrq) XRQ=xrq; BASE=${KIND%-xrq} ;;
  *)     BASE=$KIND ;;
esac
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
{ cat "$RF/insns/isa_rv32i.txt"; printf 'rq_mulh\nrq_rshr\nrq_mulsr\nrq_clip\n'; } \
  > "$RF/insns/isa_rv32i_Xrq.txt"

CORE=presage_${KIND//-/_}
DIR=$RF/cores/$CORE
rm -rf "$DIR"
mkdir -p "$DIR/rtl"
# Xrq cores are built with altops (see XrqUnit): the checks then cover everything but the
# multiplier, whose arithmetic proofs/requant proves.
ALTOPS=${XRQ:+altops}
(cd "$ROOT" && sbt -batch "runMain presage.Emit $BASE $DIR/rtl $XRQ $ALTOPS") >/dev/null
cp "$ROOT/formal/wrapper.sv" "$DIR/"

FILES=$(cd "$DIR/rtl" && ls *.sv | sed "s|^|@basedir@/cores/@core@/rtl/|")
python3 - "$ROOT/formal/checks.cfg.in" "$DIR/checks.cfg" "$MODULE" "$FILES" "$XRQ" <<'PY'
import sys
src, dst, module, files, xrq = sys.argv[1:]
text = open(src).read().replace("@CORE@", module).replace("@FILES@", files)
if xrq:
    text = text.replace("isa rv32i", "isa rv32i_Xrq")
    text = text.replace("[defines]\n", "[defines]\n`define PRESAGE_XRQ\n`define RISCV_FORMAL_ALTOPS\n")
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
