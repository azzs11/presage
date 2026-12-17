# Core configurations the benchmark builds, sourced by bench/cost.sh, bench/sky130.sh
# and bench/sta.sh.
#   rv32i, rv32im, rv32i-xrq, rv32im-xrq   combinational multiply/divide (MulDivUnit, XrqUnit)
#   <config>-i<N>                          the iterative unit (IterMulDivUnit) with N multiplier
#                                          bits and 1 quotient bit per cycle
#   <config>-norvfi                        built without the RVFI port (CoreConfig.rvfi off),
#                                          for place and route only (bench/pnr.sh)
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
  case $cfg in *-norvfi) opts=" norvfi"; cfg=${cfg%-norvfi} ;; esac
  case $cfg in rv32im*) opts="$opts m" ;; esac
  case $cfg in *-xrq*) opts="$opts xrq" ;; esac
  case $cfg in *-i[0-9]*) opts="$opts iter=${cfg##*-i}/1" ;; esac
  echo "$opts"
}

# Pipelined configurations placed and routed by bench/pnr.sh, each with and without RVFI.
PNR_BASE="rv32i rv32im-i8 rv32im-xrq-i8 rv32i-xrq-i8"
PNR_DEFAULT=""
for c in $PNR_BASE; do PNR_DEFAULT="$PNR_DEFAULT pipelined-$c"; done
for c in $PNR_BASE; do PNR_DEFAULT="$PNR_DEFAULT pipelined-$c-norvfi"; done
