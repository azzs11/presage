# Core configurations the benchmark builds, sourced by bench/cost.sh, bench/sky130.sh
# and bench/sta.sh.
#   rv32i, rv32im, rv32i-xrq, rv32im-xrq   combinational multiply/divide (MulDivUnit, XrqUnit)
#   <config>-i<N>                          the iterative unit (IterMulDivUnit) with N multiplier
#                                          bits and 1 quotient bit per cycle
# BENCH_UNITS lists the N to build (default "1 2 4 8 16 32"); set it empty for the
# combinational configurations only.
BENCH_UNITS=${BENCH_UNITS-1 2 4 8 16 32}
CONFIGS="rv32i rv32im rv32i-xrq rv32im-xrq"
for n in $BENCH_UNITS; do
  CONFIGS="$CONFIGS rv32im-i$n rv32i-xrq-i$n rv32im-xrq-i$n"
done

# Emit's options for a configuration name.
emit_opts() {
  local cfg=$1 opts=""
  case $cfg in rv32im*) opts="$opts m" ;; esac
  case $cfg in *-xrq*) opts="$opts xrq" ;; esac
  case $cfg in *-i[0-9]*) opts="$opts iter=${cfg##*-i}/1" ;; esac
  echo "$opts"
}
