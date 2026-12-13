#!/usr/bin/env bash
# Run riscv-formal on one core: scripts/formal.sh <single|pipelined> [jobs]
# Needs yosys, sby and boolector on PATH (OSS CAD Suite). Prints one line per
# check and exits non-zero if any check fails.
set -euo pipefail

FORMAL_COMMIT=c992aa61fdfe0846c5ed90324c596202a1c69b76
KIND=${1:?usage: formal.sh <single|pipelined> [jobs]}
JOBS=${2:-$(getconf _NPROCESSORS_ONLN)}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
RF=$ROOT/build/riscv-formal

case $KIND in
  single)    MODULE=SingleCycleCore ;;
  pipelined) MODULE=PipelinedCore ;;
  *) echo "unknown core: $KIND" >&2; exit 2 ;;
esac

if [ ! -d "$RF/.git" ]; then
  git clone --quiet https://github.com/YosysHQ/riscv-formal.git "$RF"
fi
git -C "$RF" fetch --quiet origin
git -C "$RF" checkout --quiet "$FORMAL_COMMIT"

CORE=presage_$KIND
DIR=$RF/cores/$CORE
rm -rf "$DIR"
mkdir -p "$DIR/rtl"
(cd "$ROOT" && sbt -batch "runMain presage.Emit $KIND $DIR/rtl") >/dev/null
cp "$ROOT/formal/wrapper.sv" "$DIR/"

FILES=$(cd "$DIR/rtl" && ls *.sv | sed "s|^|@basedir@/cores/@core@/rtl/|")
python3 - "$ROOT/formal/checks.cfg.in" "$DIR/checks.cfg" "$MODULE" "$FILES" <<'PY'
import sys
src, dst, module, files = sys.argv[1:]
text = open(src).read().replace("@CORE@", module).replace("@FILES@", files)
open(dst, "w").write(text)
PY

cd "$DIR"
python3 ../../checks/genchecks.py
make -C checks -j"$JOBS" -k >/dev/null 2>&1 || true

fail=0
for d in checks/*/; do
  name=$(basename "$d")
  status=$(cat "$d/status" 2>/dev/null || echo "NO RESULT")
  echo "$name $status"
  case $status in PASS*) ;; *) fail=1 ;; esac
done
exit $fail
