#!/usr/bin/env bash
# Show that the properties in formal/sva catch real bugs: each mutant below
# breaks one mechanism in the RTL that scripts/sva.sh emitted, and bounded
# model checking from reset must then find a trace that violates a property.
# Run scripts/sva.sh first.
#   scripts/sva-mutants.sh
# Prints, per mutant, the assertion that caught it; exits non-zero if a mutant
# survives (the properties missed a bug) or a mutation point is missing (the
# RTL changed and this list needs updating).
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
SVA=$ROOT/build/sva
OUT=$SVA/mutants

rm -rf "$OUT"
mkdir -p "$OUT"
# Each line: name | config | file | perl substitution | what it breaks.
fail=0
while IFS='|' read -r name config file subst what; do
  [ -n "$name" ] || continue
  src=$SVA/$config
  [ -f "$src/check.sby" ] || { echo "run scripts/sva.sh $config first" >&2; exit 2; }
  d=$OUT/$name
  cp -R "$src" "$d"
  rm -rf "$d"/check_* "$d"/*.log
  f=$d/rtl/$file
  cp "$f" "$f.orig"
  perl -0pi -e "$subst" "$f"
  if cmp -s "$f" "$f.orig"; then
    echo "$name: mutation point not found in $config/$file"
    fail=1
    continue
  fi
  rm "$f.orig"
  if (cd "$d" && sby -f check.sby bmc < /dev/null > bmc.log 2>&1); then
    echo "$name ($what): SURVIVED"
    fail=1
  else
    loc=$(grep -oE "failed assertion [^ ]+ at [a-z_]+\.sv:[0-9]+" "$d/bmc.log" | head -1 |
          sed -E 's/.* at ([a-z_]+\.sv):([0-9]+)/\1 \2/')
    if [ -z "$loc" ]; then
      echo "$name ($what): bmc did not fail on an assertion"
      grep -E "ERROR|summary" "$d/bmc.log" | head -5
      fail=1
      continue
    fi
    read -r pf line <<< "$loc"
    # The property comment above the failing assertion names it (P1..P13, U1..U3).
    tag=$(head -n "$line" "$d/$pf" | grep -oE '// [PU][0-9]+\.' | tail -1 | tr -d '/ .')
    echo "$name ($what): caught by $tag ($pf:$line)"
  fi
done <<'EOF'
no-interlock|pipelined-m-xrq-iter|PipelinedCore.sv|s/assign stall =\n    ifid_valid/assign stall = 1'b0 &\n    ifid_valid/|load-use interlock removed
no-csr-interlock|pipelined-m-xrq-iter|PipelinedCore.sv|s/idCtrl_xrq & ifid_inst\[14:12\] == 3'h2/1'b0 & ifid_inst[14:12] == 3'h2/|rq.mulsr no longer waits for a CSR access
no-mem-forward|pipelined-m-xrq-iter|PipelinedCore.sv|s/(wire +rs1FromMem = _rs1FromWb_T) & memFwdOk/$1 & 1'b0/|rs1 never forwarded from EX/MEM
no-flush|pipelined|PipelinedCore.sv|s/ifid_valid <= ~_GEN_1 & /ifid_valid <= ~memRedirect & /|a taken branch does not flush IF/ID
store-on-trap|pipelined|PipelinedCore.sv|s/(wire +store = exmem_valid & exmem_ctrl_memWrite) & ~trap;/$1;/|a trapping store still writes memory
slow-unit|pipelined-m-xrq-iter|IterMulDivUnit.sv|s/count <= 6'h4;/count <= 6'h3f;/|the iterative unit takes 63 steps, not 4
early-done|iter-unit|IterMulDivUnit.sv|s/count <= 6'h4;/count <= 6'h3;/|the iterative unit answers a cycle early
done-on-kill|iter-unit|IterMulDivUnit.sv|s/assign io_done = _io_done_T & ~io_kill;/assign io_done = _io_done_T;/|done rises in the cycle of a kill
EOF
exit $fail
