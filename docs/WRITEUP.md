# presage: requantization, proved

This is the long version of the README: what presage set out to show, how it
shows it, what it found along the way, and where it sits next to other
work. Every number here comes from a script in this repository; the
benchmark numbers come from tag `bench-v5` ([RESULTS.md](../RESULTS.md)).

## The problem

An int8 neural network spends most of its arithmetic on multiply-accumulates,
which are easy to get right: integers add the same way everywhere. The
awkward part comes once per output, when a 32-bit accumulator is scaled back
down to int8. TensorFlow Lite Micro (TFLM) does this with
`MultiplyByQuantizedMultiplier`, a fixed-point multiply followed by a
rounding shift, with saturation at both ends and a specific rule for ties.
By default it rounds twice: once in `SaturatingRoundingDoublingHighMul`
(ties up) and once in `RoundingDivideByPOT` (ties away from zero). A build
flag, `TFLITE_SINGLE_ROUNDING`, switches to a single rounding instead. The
two modes give different answers for some inputs.

Every optimized kernel library, accelerator and compiler backend has to
reproduce this exactly, or its outputs drift from the reference by one in
the last place. The drift is small, and so it tends to be found late, by
someone comparing outputs and wondering why 9 images disagree. The usual
defence is test vectors. Test vectors are good at finding the bugs someone
thought to test for. Rounding ties at a particular shift, a multiplier at
the top of its range, or an inactive vector lane holding something
unexpected are exactly the cases nobody thought to test for.

Standard RISC-V does not make this easier. RVV 1.0 has the right multiply
(`vsmul` under round-to-nearest-up matches `SaturatingRoundingDoublingHighMul`
for every input), but none of its rounding modes rounds ties away from zero,
so its rounding shift `vssra` disagrees with `RoundingDivideByPOT`. The
draft P extension (v0.6) has the same gap in `sshar`. Both can be fixed with
a short sequence, provided you know the sequence and trust it.

## What presage does

presage is a small RV32I core in Chisel, in single-cycle and five-stage
pipelined forms, with an optional extension, Xrq, of four requantization
instructions in the custom-0 opcode:

| Instruction | Result |
|---|---|
| `rq.mulh` | round(rs1 · rs2 / 2^31), ties up; MIN · MIN gives MAX |
| `rq.rshr` | round(rs1 / 2^rs2[4:0]), ties away from zero |
| `rq.mulsr` | round(rs1 · rs2 / 2^(31 − s)), clipped to int32; s from CSR `rqshift` |
| `rq.clip` | clamp rs1 to the int16 bounds packed in rs2 |

TFLM's default requantization is `sll`, `rq.mulh`, `rq.rshr`. Single
rounding is `rq.mulsr` after setting `rqshift` once per channel.

None of that is the interesting part on its own; plenty of cores have grown
a fused requantize instruction. The interesting part is the chain of proofs
that ties TFLM's source code to the gates:

1. **TFLM's code equals the instruction specification.** TFLM's own
   `fixedpoint.h` and `common.cc`, unmodified and compiled by clang from a
   pinned commit, are symbolically executed by SAW and proved equal, by z3,
   to Cryptol models of the instructions, for every input TFLM's contract
   allows. This is done for Xrq, for RVV 1.0 sequences and for P v0.6
   sequences (`proofs/requant`, lemmas L1–L4, P1–P4, R1–R5).
2. **The implementations equal the specification.** The Spike extension's C
   code (S1–S4) and the Chisel datapath after Yosys synthesis (H1–H4) are
   proved equal to the same Cryptol specification, `Xrq.cry`.
3. **The cores implement the ISA.** riscv-formal checks both cores, with and
   without Xrq. Its Xrq instruction models are themselves proved to accept
   exactly the right encoding and to write `Xrq.cry`'s result (M1–M4), so
   the riscv-formal run is a check against the same specification rather
   than against a third, hand-written opinion.
4. **Simulation agrees.** riscv-tests, project programs and random programs
   run on both cores and on Spike, compared retirement by retirement,
   including programs that mix Xrq and M into RV32I.

The RVV instruction models are not taken on faith either: `crosscheck.py`
runs every one of them against Spike on boundary values, exact ties at every
shift for both signs, and random operands.

What is trusted: clang's translation to LLVM, SAW's LLVM semantics and
netlist import, Yosys's reading of the generated SystemVerilog, z3, and the
Cryptol models as a reading of the RVV and P specifications (the RVV ones
checked against Spike as above; the P ones only against their RVV
counterparts, since nothing runs P v0.6).

## What the solver says when it disagrees

A proof that fails comes with a counterexample, which is often more useful
than the proof. A few the solver produced:

- Plain `vssra` under `rnu` gives 0 for x = −2^29 shifted right by 30
  (exactly −0.5). TFLM gives −1. No RVV rounding mode gives −1 here.
- `vsmul` under any rounding mode other than `rnu` misses
  `SaturatingRoundingDoublingHighMul`.
- The fix-up sequence for the rounding shift is wrong without its guard for
  a zero exponent.
- Double and single rounding disagree on inputs inside both contracts, so
  "bit-exact with TFLM" means nothing until it names the mode.

## Applying it to real libraries

Proving your own instructions is a closed world. The same machinery was then
pointed at the RVV requantization code of two open RISC-V NN libraries,
compiled unmodified against a one-lane stand-in for the RVV intrinsics
(`proofs/libs`). The functions involved are lane-wise, so one lane stands
for all; the stand-in's arithmetic intrinsics are themselves proved equal to
the Spike-checked models.

- **NMSIS-NN**: both helpers are equal to TFLM for every input in its
  contract.
- **muRISCV-NN**: all three helpers disagree with TFLM for positive shifts.
  Two multiply the multiplier rather than the input by 2^shift, which
  overflows int32 (undefined behaviour in C) for any multiplier TFLite's
  converter produces; the third never shifts left at all. Each
  counterexample is replayed on Spike with GCC's real intrinsics and TFLM
  compiled from source, and the script fails unless Spike disagrees too.
  Separately, the rounding step's masked add is mask-agnostic, so a core that
  fills inactive lanes with ones, as RVV allows, rounds some negative values
  the wrong way. Spike keeps inactive lanes, so that one shows up only in
  the proof.

These were reported upstream as
[muriscv-nn#117](https://github.com/tum-ei-eda/muriscv-nn/issues/117), with a
proposed fix in [#119](https://github.com/tum-ei-eda/muriscv-nn/pull/119).
The fix is proved equal to TFLM for every input in its contract under both
readings of mask-agnostic lanes (F1–F3). While building that fix, it turned
out the library's Spike unit tests in CI were not running at all and
passing anyway; that is
[#118](https://github.com/tum-ei-eda/muriscv-nn/issues/118). At the time of
writing all three are open.

Two more libraries, chosen because they ship requantization that someone
had worked hard to make fast:

- **CMSIS-NN** (Arm): in single-rounding mode, equal to TFLM for every input.
  In double-rounding mode, equal for every multiplier TFLite produces; at a
  multiplier of `INT32_MIN`, which TFLite never produces, its deliberately
  non-saturating doubling multiply wraps. That is a design choice, and now a
  proved one.
- **ESP-NN** (Espressif): its ESP32-P4 kernels for convolution,
  elementwise mul and elementwise add each fold TFLM's two roundings into a
  single high multiply (`mulhsu`) and one shift, with the derivation written
  out in a comment and checked on the host over a range of parameters.
  All three derivations are right, for every input their preconditions
  admit, and so is its exact path, for every input (`proofs/espnn`). Proving it took a trick: the fast paths multiply
  2x by 2M where the reference multiplies x by M, and no solver here would
  relate two different 64-bit multipliers in reasonable time. Splitting the
  proof at the product leaves the solver only linear arithmetic, which it
  finishes in milliseconds per shift, plus one ring identity
  ((2x)(2M) = 4xM) stated in the trust base. Two deliberately broken
  variants confirm the split proof is not vacuous.

## Whole kernels

Requantization is one function. `proofs/kernels` proves whole fully-connected
kernels: TFLM's reference `FullyConnectedPerChannel`, the benchmark's plain
loop and its Xrq kernel, each in both rounding modes, equal to one Cryptol
definition of the layer, covering accumulation, offsets, bias, requantization,
clamp and the int8 store, for every input TFLM's preconditions allow. The
proofs are compositional: inside each kernel's bitcode the requantization
calls are first proved against their specifications, then those proved
specifications stand in for the calls and stay uninterpreted in the solver,
so the kernel proof is about the kernel's structure, not the multiplier
again. The Xrq kernel proved is the same source the cores run (`bench/fc.h`).
The same proof covers CMSIS-NN's `arm_fully_connected_s8`, unmodified, in
both rounding modes, and it found undefined behaviour there: for shift -31,
which TFLite Micro produces and CMSIS-NN documents as valid, its rounding
divide computes `(1 << 31) - 1`, a signed overflow
([CMSIS-NN#296](https://github.com/ARM-software/CMSIS-NN/issues/296)). The
shapes are fixed and small; this is a proof per shape, not for every layer
size.

## A tool, not a one-off

Everything above was first done by hand, one library at a time. `rqcheck`
packages it: a few lines of C put the function under test behind
`int32_t rq(int32_t x, int32_t multiplier, int32_t shift)`, and the tool
compiles it, proves the TFLM reference equal to the model it checks against,
then for each of the 62 shifts either proves the function equal to TFLM or
prints a concrete counterexample with both answers. It separates "wrong for
some multiplier TFLite produces" from "wrong only for negative multipliers",
handles RVV code through the one-lane intrinsics stand-in under both
readings of mask-agnostic lanes, and checks either rounding mode. Its CI
test runs it on code whose answers are known: CMSIS-NN in both modes, the
muRISCV-NN bug and its fix, and NMSIS.

## Checking the pipeline itself

riscv-formal checks the contract at the retirement port: each instruction
does what the ISA says. It does not say why, so a pipeline that got the
right answer through a lucky path would pass. presage also states the
mechanisms as SystemVerilog assertions and proves them with SymbiYosys
(`formal/sva`):

- after a trap or mret the three younger stages are empty;
- after a taken branch IF/ID and ID/EX are empty;
- a load-use stall holds the fetch PC and IF/ID and sends a bubble into EX;
- a multi-cycle multiply holds EX and everything behind it;
- no instruction in EX reads a register that a load in MEM is still
  producing;
- `rq.mulsr` never reads rqshift while a CSR write is in flight;
- forwarding takes the youngest producer;
- memory is written only by a store that does not trap;
- retirements are numbered without gaps;
- the pipeline never stops retiring.

Open-source Yosys cannot read `bind` or SVA sequences, so the assertions
are immediate ones with `$past`. They watch the core through its trace
port, which the forwarding mux and the trace now share. The checker decodes
instructions itself, so a bug in the core's decoder cannot hide behind it.

The proofs use PDR, not a bounded depth, so the properties hold in every
reachable state. Each property's trigger is also covered, and the
no-deadlock bound is tight. On RV32I a retirement comes at most 4 cycles
after the last (the refill after a trap); with the 8-bit iterative unit it
is 9, the refill plus the 5 cycles a multiply holds EX. Neither bound
proves at one less. The iterative unit gets its own properties: it answers
in exactly the cycle its contract states, and never in the cycle of a kill.

A proof that cannot fail shows nothing, so `scripts/sva-mutants.sh` breaks
the RTL eight ways. It removes the interlock, loses the flush, cuts
forwarding, lets a trapping store write, and slows, speeds up or mis-kills
the unit. Bounded model checking from reset must find each bug, and the
script reports which property caught it. All eight are caught, each by
the property written for it.

The same core also runs outside Chisel's simulator, under cocotb on
Verilator (`tb/cocotb`). The memory and the reference model are written
again in Python:

- The iterative unit takes random M and Xrq requests: operands biased to
  corner values, random gaps and kills, and operands scrambled after the
  unit has latched them. It is checked against a Python reference written
  from the M specification and the Cryptol one, until 57 coverage bins are
  hit.
- The core runs 60 test programs and riscv-tests on a Python model of the
  block RAM. A Python scoreboard with its own register file and memory
  checks every one of the 17,969 retirements. The cycle counts equal
  ChiselSim's, program by program.

## What it costs, and what it buys

The benchmark runs a 64-32-10 int8 MLP on scikit-learn's 8x8 digits, with
TFLM's own fully-connected kernel and an Xrq kernel, on both cores, with and
without the M extension, in both rounding modes. Every run checks every
output byte against TFLM's reference and fails on any difference.

Against a plain loop doing the same arithmetic on the same ISA, Xrq is
1.05x–1.09x faster per inference. The M extension, for comparison, makes the
same loop 13.7x–16.0x faster on its own. This is the expected shape:
requantization runs once per output, the multiply-accumulates run once per
weight, and Xrq does nothing for the latter.

On the cost side, Yosys's generic-synthesis cell count, which is a proxy
and not area, puts Xrq at 1.77x the cells of the single-cycle RV32I core and
1.60x for the pipelined one. Next to RV32IM, which already has a
multiplier, Xrq adds 8% (single-cycle) and 9% (pipelined) in cells.

Cells are not silicon, so the benchmark also maps every core onto the SkyWater
sky130 HD library at the typical corner, reads the area, and times each
netlist with OpenSTA: an ideal clock, the library's wire-load model, and
memory outside the core at zero delay. The period includes clock-to-q and
setup, but nothing is placed or routed, so it is not timing signoff. Area
tells the same story as the cell count: Xrq is 1.83x (single-cycle) and 1.61x
(pipelined) the RV32I core, and 6% and 8% on top of RV32IM.

Timing tells a worse one. Xrq's multiply, nudge and shift are one
combinational path, and on a core without a multiplier that path becomes the
clock: 7.2 ns to 13.9 ns single-cycle, 5.3 ns to 12.4 ns pipelined. In the
single-cycle core the worst path starts at Xrq's shift CSR; in the pipeline it
runs from MEM/WB through forwarding into the EX/MEM result register. Multiply
cycles by the period and the Xrq kernel on RV32I takes 1.8x (single-cycle) and
2.2x (pipelined) as long as the plain loop. On RV32IM the combinational
divider already sits at 64–65 ns, Xrq moves it by 2% at most, and the cycle
gain survives as 1.03x–1.08x in wall time.

A combinational 32x32 multiplier and divider is not what a small core ships,
so the multiplies of both M and Xrq can also run in one shared iterative unit
that takes N multiplier bits per cycle (N from 1 to 32) and one quotient bit
per cycle. Every program runs on every N and still gives TFLM's bytes. On
RV32IM the iterative unit takes 0.42x–0.66x the area and shortens the period
from about 65 ns to 5.6–11.5 ns, so a pipelined MLP inference drops from 1,799 µs to
247 µs at N = 16 despite the extra cycles. Xrq on these cores still cuts
cycles, by 2.2%–7.1%, but now its rounding and clamping, not the divider,
set the execute stage: before placement the period grows by 13%–95% and the
Xrq kernel ends up 0.53x–0.95x as fast as the plain loop in wall time.

Pre-placement timing with a wire-load model is pessimistic, so four
pipelined configurations, and lowRISC's Ibex for reference, go through
OpenROAD-flow-scripts to a routed sky130 layout at one 8 ns target. Each
presage configuration is routed twice: as verified, and without the RVFI
port that riscv-formal reads. A Yosys sequential equivalence check proves
the second build equal to the first on every other output. All
nine route with no DRC errors, and the flow's equivalence check finds each
routed netlist identical to its synthesized one. With the 8-bit unit, Xrq
costs 6.5% of fmax (113.6 against 121.5 MHz), 19% area and 7% power, and the
cycles it saves almost pay for it: 331.4 µs per MLP inference against
329.8 µs for the loop. The RVFI port is 13.7%–15.2% of the area of the
plain cores and 9.0%–9.6% of the Xrq cores, so without it Xrq's relative
cost grows: 11.2% of fmax, 25% area and 7% power, and 343.5 µs against
324.7 µs per inference. Ibex as ORFS builds it has no RVFI. Against it, the
RV32IM core without the port is 0.79x the area and 0.78x the power at 1.01x
the fmax, though Ibex has compressed instructions and a faster multiplier.
These are single routing runs at one target: the Xrq core even routed
slightly slower without the port (109.6 against 113.6 MHz), so small fmax
differences are not meaningful. The power
figures use the flow's default switching activity, not activity from the
benchmark.

The same holds on a model from a real benchmark suite: MLCommons' int8
MLPerf Tiny anomaly-detection model (ten fully-connected layers, 264,192
multiply-accumulates) on the reference ToyCar clip. With 128-wide layers,
requantization is an even smaller share, and Xrq saves 1.2%–3.1% of the
cycles. A pipelined RV32IM core with the 8-bit unit runs one window in
4.14 million cycles, 34.1 ms at its post-route clock.

So Xrq is not a speedup story, and presage does not pretend it is. Its
value is that the rounding is right by construction, and that the proof
chain can be pointed at someone else's code and return either a proof or a
concrete counterexample.

One more benchmark observation, recorded rather than explained: on the
host, TFLM's reference kernel in its default double-rounding mode
disagrees with the TFLite interpreter on 9 of the 360 test images; in
single-rounding mode, on none. On the anomaly-detection model the gap is
wider: in double rounding every one of the 196 windows differs, in 39,954 of
125,440 output bytes, by at most 12; in single rounding, nothing differs.

## Related work

The question asked before starting was whether this had already been done.
The search covered requantization proofs, verified instruction selection
for fixed-point code, custom-instruction verification on RISC-V, and recent
RISC-V NN accelerators. The closest work, and how presage differs:

| Work | What it does | Difference |
|---|---|---|
| tinymind requantizer proof ([PR #247](https://github.com/danmcleran/tinymind/pull/247), Nov 2026) | CBMC proves its requantizer free of undefined behaviour and equal to gemmlowp's two-step definition, written as an int64 model, for every input at every shift −31..31 | The closest in spirit. C only: no instructions, ISA or hardware, and the reference is a re-written model rather than TFLM's code |
| coralnpu fused requantization ([PR #49](https://github.com/ounuvar/coralnpu/pull/49), Nov 2026) | Adds `vrequant.vv`/`vrqclamp.vx` to an RVV core, SEW=32, matching gemmlowp rounding | Checked by Verilator/cocotb tests against a C reference and co-simulation against Spike and MPACT. Simulation only |
| Pitchfork ([ASPLOS 2023](https://dspace.mit.edu/handle/1721.1/153625)) | Fixed-point IR for Halide with a `rounding_mul_shr` operation; lifting rules verified with Rosette; targets Arm, x86, Hexagon, with RISC-V discussed | Verifies lifting into its IR; lowering to target instructions is left as future work. No requantization reference, no hardware |
| BOLT ([arXiv 2609.30651](https://arxiv.org/abs/2609.30651), Sep 2026) | Proves compiler-to-accelerator mappings equivalent for ML accelerators (FlexASR, HLSCNN) with Z3 | Accelerator numerics are uninterpreted functions, so rounding is not modelled |
| Revolta ([arXiv 2612.14258](https://arxiv.org/abs/2612.14258), Dec 2026) | Verifies 841 GPU and accelerator ML kernels (PTX, AMD, Trainium) against mathematical specifications; found bugs in 111 | Floating-point kernels on GPU ISAs; no int8 requantization, no RISC-V |
| SALTyRN ([arXiv 2612.01113](https://arxiv.org/abs/2612.01113), Dec 2026) | Translates Arm Neon kernels to RVV and checks each pair equivalent with SMT for a fixed shape and vector length; 35 XNNPACK kernels, including the int8 requantizing `qs8-vcvt` | Kernel against kernel, not against the framework's reference; trusts hand-written intrinsic models; no hardware |
| Galois, AES extension to Piccolo ([CARRV 2018](https://carrv.github.io/2018/papers/CARRV_2018_paper_5.pdf)) | SAW proves a Bluespec AES unit on an RV32I core, and software AES, against one Cryptol specification | The same one-spec, hardware-and-software pattern, for cryptography; no ISA-level or riscv-formal check |
| LePallas ([arXiv 2612.14168](https://arxiv.org/abs/2612.14168), Dec 2026) | Proves TPU Pallas kernels equivalent to JAX references in Lean | Floating-point kernels on TPU; no int8 requantization, no RISC-V |
| LACE ([arXiv 2608.02915](https://arxiv.org/abs/2608.02915), Aug 2026) | Adds custom instructions to RISC-V cores and checks them with riscv-formal | Uses riscv-formal for custom instructions, as presage does; no link to a software reference |
| RVXV, RISC-V Unified Database, CoreDSL | One description of an instruction generates a simulator, tests, docs or HLS | Generation, not proof against a framework's arithmetic |

Rake and Hydride (synthesis-based instruction selection for vector ISAs)
and the bit-precise verification of quantized networks (for example
Henzinger et al.) sit nearby but answer different questions: which
instructions to pick, and what a network does, rather than whether a
kernel's arithmetic equals the reference.

As far as this search found, presage is the only work that connects an ML
framework's requantization source code, unmodified, through an instruction
specification to a pipelined core's RTL with machine-checked proofs, in both
rounding modes and with free tools. The search was thorough but not
exhaustive, so that claim is "not found elsewhere", not "first".

## Limits

- No silicon and no FPGA. The 44-configuration sweep uses mapped cells and
  OpenSTA with a wire-load model; only nine designs are placed and routed,
  at one corner, and their power uses the flow's default switching activity.
  None of it is signoff.
- Whole kernels are proved only for the fully-connected kernels in
  `proofs/kernels`, and only at fixed small shapes (the loops are unrolled).
  The library proofs cover requantization; the rest of those kernels is not
  proved.
- The P extension results hold for draft v0.6, which may change.
- The library proofs assume lane-wise functions and the one-lane reading of
  the intrinsics; both are stated in `proofs/libs`.
- The ESP-NN proofs transcribe the kernels' inline assembly, take the
  ESP32-P4 vector instructions' semantics from the code's comments, and
  rely on three ring identities checked by hand (`proofs/espnn`).
- The pipeline properties see the core through its trace port, not every
  internal register, and the checker's decode claims legality only for the
  encodings it lists. The cores under those proofs are built with
  riscv-formal's alternative arithmetic, as the riscv-formal runs are: the
  properties are about control, and the arithmetic is covered elsewhere.
- riscv-formal checks are bounded model checks to the configured depth, as
  usual for riscv-formal.

## Reproducing it

```
sbt test
scripts/formal.sh pipelined-xrq
proofs/requant/run.sh
proofs/libs/run.sh
proofs/espnn/run.sh
tools/rqcheck/test.sh
bench/run.sh
```

CI runs the tests, the riscv-formal checks, every proof suite and the
rqcheck known answers on every push. Tool versions are pinned in `scripts/`.
