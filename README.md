# presage

A small RISC-V (RV32I) core in Chisel, with requantization instructions for
int8 neural-network inference that are proved to compute exactly what
TensorFlow Lite Micro computes.

Optimized int8 kernels and accelerators have a habit of drifting from the
framework's reference arithmetic, usually by one in the last place, usually
on a rounding tie or a saturation edge, and usually discovered by someone
else. The standard defence is test vectors, which catch the cases somebody
thought of. presage takes the more stubborn route: it connects TFLite
Micro's own source code to the instruction specification and on to the
hardware with machine-checked proofs, using only open tools. When a proof
fails, the solver hands back the exact input that breaks it, which turns out
to be the more useful half.

The long version, with what it found in other people's code and how it
compares with related work, is [docs/WRITEUP.md](docs/WRITEUP.md).

The project site, <https://azzs11.github.io/presage/>, has the pipeline view
and this week's results of the libraries against TFLite Micro.

## What is here

- **Two RV32I cores** sharing one decoder and datapath pieces: a single-cycle
  core and a five-stage pipeline (forwarding, load-use stall, branches
  resolved in EX, precise machine-mode traps). Both report every retired
  instruction on RVFI.
- **Xrq**, four optional instructions in the custom-0 opcode, plus one CSR:

  | Instruction | Result |
  |---|---|
  | `rq.mulh rd, rs1, rs2` | round(rs1 · rs2 / 2^31), ties up; MIN · MIN gives MAX |
  | `rq.rshr rd, rs1, rs2` | round(rs1 / 2^rs2[4:0]), ties away from zero |
  | `rq.mulsr rd, rs1, rs2` | round(rs1 · rs2 / 2^(31 − s)), clipped to int32; s = CSR `rqshift` (0x7c0) clamped to −31..30 |
  | `rq.clip rd, rs1, rs2` | min(max(rs1, sext(rs2[15:0])), sext(rs2[31:16])) |

  TFLite Micro's default (double-rounding) requantization is `sll`,
  `rq.mulh`, `rq.rshr`. Its single-rounding mode is `csrw rqshift` once per
  channel, then `rq.mulsr`.
- **Proofs for standard instruction sets.** For RVV 1.0 and the draft P
  extension (v0.6) the proofs show which sequences equal TFLite Micro.
  Neither has a rounding shift that rounds ties away from zero, as TFLite
  Micro does, and the proofs give the exact sequence that fixes this.
- **Proofs on other people's code.** The same method, applied to the NN
  kernel libraries that ship requantization for small cores: muRISCV-NN,
  NMSIS, CMSIS-NN and ESP-NN, including ESP-NN's hand-derived ESP32-P4 fast
  paths. One of them was wrong; see Status.
- **rqcheck**, the method as a tool (`tools/rqcheck`): give it a C wrapper
  around any requantization function and it returns a proof that the
  function equals TFLite Micro, or the inputs where it doesn't.

## Verification

| What | How |
|---|---|
| Both cores implement RV32I, and with Xrq, RV32I + Xrq | riscv-formal: per-instruction, register, PC, uniqueness, causality, illegal-instruction and CSR checks (`scripts/formal.sh`); for the Xrq multiplies, the riscv-formal ALTOPS method, with the multiply arithmetic proved by SAW |
| Both cores match the reference simulator | riscv-tests and project programs on both cores and Spike; random programs compared with Spike retirement by retirement, with functional coverage |
| TFLite Micro = RVV, P v0.6 and Xrq sequences | SAW proofs on TFLite Micro's unmodified code compiled by clang, for every input in its contract (`proofs/requant`) |
| Spike's Xrq extension, the Chisel Xrq datapath and the riscv-formal Xrq models = the Xrq specification | SAW proofs against one Cryptol specification, `proofs/requant/Xrq.cry` |
| Whole fully-connected kernels (TFLite Micro's reference, the benchmark's loop and Xrq kernels, CMSIS-NN's `arm_fully_connected_s8`) = one Cryptol specification | Compositional SAW proofs at fixed shapes, reusing the requantization proofs as overrides (`proofs/kernels`) |
| Instruction models = Spike | every RVV model run against Spike on edge cases and random operands |
| muRISCV-NN and NMSIS RVV requantization = TFLite Micro, or a counterexample | SAW proofs on the libraries' unmodified headers through a one-lane intrinsics shim; counterexamples replayed on Spike (`proofs/libs`) |
| ESP-NN's ESP32-P4 fast paths (convolution, mul, add) = TFLite Micro | SAW proofs on the library's code, split at the product so the solver only sees linear arithmetic (`proofs/espnn`) |
| rqcheck gives the right answer | known answers on CMSIS-NN, muRISCV-NN (bug and fix) and NMSIS (`tools/rqcheck/test.sh`) |
| The libraries still equal TFLite Micro as both change | every week, rqcheck on each library's and TFLite Micro's default branch over the whole shift range, against the result at the pinned commits (`scripts/observatory.sh`, workflow "Requantization upstream") |
| The M, Xrq and M+Xrq cores match Spike with the same extensions | riscv-tests rv32um, Xrq programs, and random programs mixing the extensions into RV32I, retirement by retirement (`ExtensionSpec`) |
| The pipeline's mechanisms work: flushes, load-use and CSR interlocks, the hold of a multi-cycle instruction, forwarding priority, stores, retirement order, and no deadlock (at most 4 cycles between retirements on RV32I, 9 with the 8-bit iterative unit, both bounds reached) | SystemVerilog assertions on the core's trace port, with the checker's own instruction decode, proved for every reachable state with SymbiYosys (PDR); every property's trigger is covered (`formal/sva`, `scripts/sva.sh`) |
| The iterative unit answers in exactly the cycles its contract states, and never after a kill | the same, on the unit alone |
| Those properties catch real bugs | eight injected RTL bugs (interlock removed, flush lost, forwarding cut, trapping store, wrong latency, ...), each found by bounded model checking from reset and named by the property it breaks (`scripts/sva-mutants.sh`) |
| The build without RVFI, used for the area comparison with Ibex, behaves as the verified build | Yosys sequential equivalence of every other output, both cores, the four placed configurations (`scripts/rvfi-equiv.sh`); the test programs give the same exit codes, cycles and stores (`NoRvfiSpec`) |
| The unit and the core work outside Chisel's own simulator | cocotb on Verilator (`tb/cocotb`, `scripts/cocotb.sh`): the iterative unit against a Python reference of M and Xrq with random operands, timing and kills, closing 57 coverage bins; the M+Xrq core running 60 programs on a Python memory model, every retirement checked by a Python scoreboard, cycle counts equal to ChiselSim's |

See `proofs/requant/README.md` for the lemmas, the counterexamples the
solver finds (for example where plain `vssra` misses TFLite Micro's
rounding), and the trust base.

## Layout

| Path | Contents |
|---|---|
| `src/main/scala/presage/core` | cores, decoder, CSRs, Xrq datapath, SoC |
| `src/test/scala/presage` | unit tests, program and differential tests, coverage |
| `programs` | self-checking assembly test programs |
| `formal` | riscv-formal wrapper, configuration, Xrq instruction models, patch |
| `formal/sva` | pipeline and iterative-unit properties, SymbiYosys configuration |
| `tb/cocotb` | cocotb testbenches, Python reference and scoreboard |
| `proofs/requant` | Cryptol models and SAW proofs |
| `proofs/kernels` | whole fully-connected kernels against TFLite Micro |
| `proofs/libs` | the same proofs on RISC-V NN libraries' requantization |
| `proofs/espnn` | ESP-NN's ESP32-P4 requantization fast paths |
| `tools/rqcheck` | the requantization checker, its examples and known answers |
| `spike-xrq` | Spike extension for Xrq |
| `bench` | benchmark: model export, kernels, cost proxy, report |
| `scripts` | pinned tool and test-suite builds, formal runner, trace recording |
| `web` | pipeline view (static page) |

## Running

Requirements: JDK 17, sbt, Verilator, a RISC-V GCC, Spike (built by
`scripts/install-spike.sh`), the OSS CAD Suite for riscv-formal, and SAW 1.6
for the proofs.

```
sbt test                         # unit, program, differential and Xrq tests
scripts/formal.sh pipelined      # riscv-formal on a core (also single, *-xrq)
scripts/sva.sh                   # pipeline and unit properties (SymbiYosys)
scripts/sva-mutants.sh           # injected bugs the properties must catch
scripts/cocotb.sh                # cocotb testbenches (also needs uv)
scripts/rvfi-equiv.sh            # core without RVFI = verified core (yosys)
proofs/requant/run.sh            # the requantization proofs
proofs/kernels/run.sh            # whole fully-connected kernels
proofs/libs/run.sh               # muRISCV-NN and NMSIS requantization
proofs/espnn/run.sh              # ESP-NN fast paths
tools/rqcheck/test.sh            # rqcheck on code with known answers
scripts/observatory.sh nmsis-double -2..2   # one weekly upstream check
bench/run.sh                     # benchmark (also needs uv, clang, yosys)
```

`DIFF_SEEDS` and `EXT_SEEDS` (`first:count`) choose the random programs.

## Status

Done: both cores and their verification, the requantization proofs, Xrq
in both cores, in Spike and as riscv-formal models (both Xrq cores pass
riscv-formal), the M extension, the pipeline view below, a benchmark,
rqcheck, and proofs on the requantization of four NN kernel libraries:

| Library | Result |
|---|---|
| NMSIS | RVV helpers equal TFLite Micro |
| CMSIS-NN | equal in single rounding; in double rounding, equal for every multiplier TFLite produces |
| ESP-NN | ESP32-P4 fast paths for convolution, mul and add equal TFLite Micro, and so does its exact path, for every input |
| muRISCV-NN | RVV helpers differ for positive shifts: [muriscv-nn#117](https://github.com/tum-ei-eda/muriscv-nn/issues/117), with a fix, itself proved, in [#119](https://github.com/tum-ei-eda/muriscv-nn/pull/119) |

## Benchmark

`bench/run.sh` runs two int8 models on both cores, for RV32I, RV32IM and each
with Xrq, in both rounding modes, with the M and Xrq multiplies either
combinational or in an iterative unit (1 to 32 multiplier bits per cycle). It
fails if any output byte differs from TFLite Micro's reference. The models are
a small MLP trained on 8x8 digits and MLCommons' MLPerf Tiny anomaly-detection
model (AD01, 264,192 multiply-accumulates) on the reference ToyCar clip. The
script records cycles, a Yosys cost proxy, and sky130 area with OpenSTA timing
for 44 core configurations. `bench/pnr.sh` takes four of them, each with and
without its riscv-formal trace port, and lowRISC's Ibex as a reference,
through OpenROAD to a routed layout.
[RESULTS.md](RESULTS.md) holds the tables from tag `bench-v5`.

The short version: Xrq cuts 1.2%–8.0% of the cycles of the same loop
without it, while the M extension alone is worth 13.7x–16.4x. Requantization
happens once per output and multiply-accumulates once per weight, so this is
the expected result, and presage makes no speedup claim. The point of Xrq is
that its rounding is right, and provably so.

Real cells make it less flattering:

- Before placement, Xrq lengthens the clock period by 13%–95%, against the
  same core without it, when the multiplier is iterative: Xrq's rounding and
  clamping sit in the execute stage, and the worst paths end in its result
  register or in the multiply unit. So the Xrq kernel is slower in wall time
  than the plain loop, 0.53x–0.95x as fast.
- After place and route with the 8-bit iterative unit, the gap mostly closes
  on the verified build. Xrq costs 6.5% of fmax (113.6 against 121.5 MHz), 19%
  more area and 7% more power. One MLP inference takes 331.4 µs against
  329.8 µs for the loop.
- Without the trace port, the plain core shrinks more than the Xrq core, so
  Xrq's share grows. It costs 11.2% of fmax (109.6 against 123.4 MHz), 25%
  more area and 7% more power, and takes 343.5 µs per inference against
  324.7 µs. Each figure comes from one routing run at one target, and the Xrq
  core routed a little slower without the port than with it (109.6 against
  113.6 MHz), so read small fmax differences with care.
- Ibex as ORFS builds it has no trace port. Without it, the RV32IM core with
  the 8-bit unit is 0.79x Ibex's area and 0.78x its power, at 1.01x its fmax,
  under the same constraints. The port is 13.7%–15.2% of the area of the
  cores without Xrq and 9.0%–9.6% of the cores with it. Ibex also does more:
  it has compressed instructions and a faster multiplier.

A cheaper Xrq would pipeline its rounding step. That version is not built.

## Pipeline view

`web/` is a static page for watching the pipelined core run the test
programs one cycle at a time: a pipeline diagram on top, logic-analyser lanes
for stalls, redirects and forwarding underneath, and a panel that explains
any cycle you click. The traces are recorded from the simulated core and
checked against its RVFI retirements first (`scripts/web-traces.sh`), so the
page can't flatter the hardware. See `web/README.md`.

There is no FPGA target and no tapeout: the layouts stop at OpenROAD's routed
design.

## Using the core

Releases publish the Chisel library to this repository's GitHub Packages
Maven registry. GitHub asks for a token with `read:packages` even for public
packages:

```scala
resolvers += "presage" at "https://maven.pkg.github.com/azzs11/presage"
credentials += Credentials("GitHub Package Registry", "maven.pkg.github.com",
  "<github user>", sys.env("GITHUB_TOKEN"))
libraryDependencies += "io.github.azzs11" %% "presage" % "0.1.0"
```

```scala
import presage.core._
// RV32IM with Xrq, multiplies in the iterative unit at 8 bits per cycle
val core = new PipelinedCore(CoreConfig(m = true, xrq = true,
  iterative = Some(IterParams(8, 1))))
```

## License

Apache License 2.0; see [LICENSE](LICENSE).
