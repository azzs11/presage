"""Write RESULTS.md from the benchmark's outputs. Every number here is read from a
file bench/run.sh produced; nothing is typed in.

Usage: report.py <bench-build-dir>
"""
import csv
import json
import pathlib
import statistics
import subprocess
import sys

B = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "build/bench")


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout.strip()


def main():
    model = json.load(open(B / "model.json"))
    cycles = list(csv.DictReader(open(B / "cycles.csv")))
    cost = list(csv.DictReader(open(B / "cost.csv")))
    sky = {(r["core"], r["config"]): r for r in csv.DictReader(open(B / "sky130.csv"))}
    sta = {(r["core"], r["config"]): r for r in csv.DictReader(open(B / "sta.csv"))}
    golden = {m: (B / f"golden-{m}.txt").read_text().strip() for m in ("double", "single")}
    commit = git("describe", "--tags", "--always")
    dirty = bool(git("status", "--porcelain"))

    by_unit = {}
    for r in cycles:
        key = (r["core"], r["isa"], r["kernel"], r["rounding"], r["unit"])
        by_unit.setdefault(key, []).append(int(r["cycles"]))
    groups = {k[:4]: v for k, v in by_unit.items() if k[4] == "comb"}
    units = sorted({k[4] for k in by_unit if k[4] != "comb"}, key=lambda u: int(u[1:]))
    groups_all = by_unit
    images = {len(v) for v in by_unit.values()}
    assert len(images) == 1, images

    out = []
    out.append("# Benchmark results\n")
    out.append(f"Produced by `bench/run.sh` at commit `{commit}`"
               f"{' with uncommitted changes' if dirty else ''}. "
               "Every number below is read from that run's output files.\n")
    out.append("## Model\n")
    out.append(f"64-32-10 MLP on scikit-learn's 8x8 digits, trained with seed {model['seed']} "
               f"(TensorFlow {model['versions']['tensorflow']}), converted to int8 with "
               "per-channel weights by the TFLite converter. Test accuracy: float "
               f"{model['float_test_accuracy']:.4f}, int8 (TFLite interpreter) "
               f"{model['int8_test_accuracy']:.4f}, on {len(model['test_labels'])} test images.\n")
    out.append("TensorFlow Lite Micro's reference kernel on the host, against the TFLite "
               "interpreter on the same model:\n")
    for m in ("double", "single"):
        out.append(f"- {golden[m]}")
    out.append("")
    out.append(f"## Cycles per inference ({images.pop()} images, every output byte equal to "
               "TFLM's reference)\n")
    out.append("`tflm`: TFLM's reference kernel, unmodified. `loop`: a plain loop "
               "over the same arithmetic, calling TFLM's own requantization function. `xrq`: "
               "that loop with requantization and clamping by Xrq instructions. The gain from "
               "the instructions alone is `xrq` against `loop`; `loop` against `tflm` is the "
               "gain from the simpler loop. Mean cycles per image (min-max).\n")
    out.append("| core | rounding | isa | kernel | cycles | vs rv32i tflm | vs loop, same isa |")
    out.append("|---|---|---|---|---:|---:|---:|")
    for core in ("SingleCycle", "Pipelined"):
        for rounding in ("double", "single"):
            base = statistics.mean(groups[(core, "rv32i", "tflm", rounding)])
            for isa in ("rv32i", "rv32im"):
                loop = statistics.mean(groups[(core, isa, "loop", rounding)])
                for kernel in ("tflm", "loop", "xrq"):
                    v = groups[(core, isa, kernel, rounding)]
                    mean = statistics.mean(v)
                    out.append(f"| {core} | {rounding} | {isa} | {kernel} | "
                               f"{mean:,.0f} ({min(v):,}-{max(v):,}) | {base / mean:.2f}x | {loop / mean:.2f}x |")
    out.append("")
    out.append("## Hardware-cost proxy\n")
    out.append("Yosys generic synthesis (`bench/cost.sh`): cells and Yosys's CMOS transistor "
               "estimate. A proxy for comparing configurations, not area: the multiplier and "
               "divider are combinational.\n")
    out.append("| core | config | cells | transistors (est.) | vs rv32i |")
    out.append("|---|---|---:|---:|---:|")
    for core in ("single", "pipelined"):
        base = next(int(r["cmos_transistors"]) for r in cost
                    if r["core"] == core and r["config"] == "rv32i")
        for r in (r for r in cost if r["core"] == core and "-i" not in r["config"]):
            t = int(r["cmos_transistors"])
            out.append(f"| {core} | {r['config']} | {int(r['cells']):,} | {t:,} | "
                       f"{t / base:.2f}x |")
    out.append("")
    out.append("## Standard cells (sky130)\n")
    out.append("`bench/sky130.sh`: SkyWater sky130 HD cells at the typical corner (25 C, 1.8 V), "
               "mapped by Yosys and sized by ABC. `bench/sta.sh` then times each mapped netlist "
               "with OpenSTA: one ideal clock, the library's default wire-load model, inputs and "
               "outputs at zero external delay (memory access time left out). The period includes "
               "clock-to-q and setup; ABC's delay, shown for comparison, is combinational only. "
               "Pre-placement timing, not signoff. In these configurations the multiplier and divider "
               "are combinational, "
               "and the register file is flip-flops.\n")
    out.append("| core | config | area (um^2) | vs rv32i | ABC path (ns) | STA period (ns) | "
               "fmax (MHz) |")
    out.append("|---|---|---:|---:|---:|---:|---:|")
    for core in ("single", "pipelined"):
        base = float(sky[(core, "rv32i")]["area_um2"])
        for cfg in ("rv32i", "rv32im", "rv32i-xrq", "rv32im-xrq"):
            r = sky[(core, cfg)]
            area, abc = float(r["area_um2"]), float(r["path_ps"]) / 1000
            ns = float(sta[(core, cfg)]["period_ps"]) / 1000
            out.append(f"| {core} | {cfg} | {area:,.0f} | {area / base:.2f}x | {abc:.2f} | "
                       f"{ns:.2f} | {1000 / ns:.0f} |")
    out.append("")
    out.append("Worst path, as the registers (or ports) it joins:\n")
    out.append("| core | config | from | to |")
    out.append("|---|---|---|---|")
    for core in ("single", "pipelined"):
        for cfg in ("rv32i", "rv32im", "rv32i-xrq", "rv32im-xrq"):
            r = sta[(core, cfg)]
            out.append(f"| {core} | {cfg} | `{r['startpoint']}` | `{r['endpoint']}` |")
    out.append("")
    out.append("## Time per inference\n")
    out.append("Mean cycles per image times the STA period above: `loop` on the core without Xrq, "
               "`xrq` on the core with it, so the Xrq kernel pays for any longer path.\n")
    out.append("| core | rounding | isa | loop (us) | xrq (us) | loop / xrq |")
    out.append("|---|---|---|---:|---:|---:|")
    names = {"SingleCycle": "single", "Pipelined": "pipelined"}
    for core in ("SingleCycle", "Pipelined"):
        for rounding in ("double", "single"):
            for isa in ("rv32i", "rv32im"):
                t = {}
                for kernel, cfg in (("loop", isa), ("xrq", isa + "-xrq")):
                    ns = float(sta[(names[core], cfg)]["period_ps"]) / 1000
                    t[kernel] = statistics.mean(groups[(core, isa, kernel, rounding)]) * ns / 1000
                out.append(f"| {core} | {rounding} | {isa} | {t['loop']:,.1f} | {t['xrq']:,.1f} | "
                           f"{t['loop'] / t['xrq']:.2f}x |")
    out.append("")
    if units:
        out.extend(iterative_section(units, groups_all, sky, sta))
    if (B / "ad-cycles.csv").exists():
        out.extend(ad_section(sky, sta))
    if (B / "pnr.csv").exists():
        out.extend(pnr_section(groups_all))
    (B / "RESULTS.md").write_text("\n".join(out))
    print(f"wrote {B / 'RESULTS.md'}")


def iterative_section(units, cycles, sky, sta):
    """The sweep of the iterative multiply/divide unit against the combinational units."""
    names = {"SingleCycle": "single", "Pipelined": "pipelined"}
    rows = (("rv32im", "loop", "rv32im"), ("rv32im", "xrq", "rv32im-xrq"), ("rv32i", "xrq", "rv32i-xrq"))
    out = ["## Iterative multiply/divide unit\n",
           "The same programs on cores whose M instructions and Xrq multiplies run in the "
           "iterative unit (`IterMulDivUnit`): `iN` takes N bits of the multiplier per cycle, so a "
           "multiply holds EX for 32/N + 2 cycles; the divider does 1 quotient bit per cycle. "
           "`comb` is the combinational unit of the tables above. Area and period as in the "
           "sky130 table; time is mean cycles per image times the period. Every run gives "
           "TFLM's outputs.\n",
           "| core | isa | kernel | unit | area (um^2) | STA period (ns) | cycles (double) | "
           "time (us, double) | cycles (single) | time (us, single) |",
           "|---|---|---|---|---:|---:|---:|---:|---:|---:|"]
    best = []
    for core in ("SingleCycle", "Pipelined"):
        for isa, kernel, cfg in rows:
            times = {}
            for unit in ["comb"] + units:
                c = cfg if unit == "comb" else f"{cfg}-{unit}"
                key = (names[core], c)
                if key not in sky or key not in sta:
                    continue
                area = float(sky[key]["area_um2"])
                ns = float(sta[key]["period_ps"]) / 1000
                cells = []
                for rounding in ("double", "single"):
                    v = cycles[(core, isa, kernel, rounding, unit)]
                    mean = statistics.mean(v)
                    cells += [f"{mean:,.0f}", f"{mean * ns / 1000:,.1f}"]
                    if rounding == "double":
                        times[unit] = (mean * ns / 1000, area)
                out.append(f"| {core} | {isa} | {kernel} | {unit} | {area:,.0f} | {ns:.2f} | "
                           + " | ".join(cells) + " |")
            fastest = min(times, key=lambda u: times[u][0])
            best.append((core, isa, kernel, fastest, times))
    out.append("")
    out.append("Fastest unit per kernel (double rounding), against the combinational unit:\n")
    out.append("| core | isa | kernel | fastest | time (us) | comb (us) | speedup | area vs comb |")
    out.append("|---|---|---|---|---:|---:|---:|---:|")
    for core, isa, kernel, fastest, times in best:
        t, a = times[fastest]
        tc, ac = times["comb"]
        out.append(f"| {core} | {isa} | {kernel} | {fastest} | {t:,.1f} | {tc:,.1f} | "
                   f"{tc / t:.2f}x | {a / ac:.2f}x |")
    out.append("")
    return out


def ad_section(sky, sta):
    """MLPerf Tiny's anomaly-detection model on the cores (bench/ad.py)."""
    A = B / "ad"
    model = json.load(open(A / "model.json"))
    golden = {m: (A / f"golden-{m}.txt").read_text().strip() for m in ("double", "single")}
    by = {}
    for r in csv.DictReader(open(B / "ad-cycles.csv")):
        by.setdefault((r["core"], r["isa"], r["kernel"], r["rounding"], r["unit"]), []).append(
            int(r["cycles"]))
    windows = {len(v) for v in by.values()}
    assert len(windows) == 1, windows
    layers = model["layers"]
    shape = "-".join(str(l["shape"][1]) for l in layers[:1]) + "-" + "-".join(
        str(l["shape"][0]) for l in layers)
    macs = sum(l["shape"][0] * l["shape"][1] for l in layers)
    score = model["anomaly_score"]
    names = {"SingleCycle": "single", "Pipelined": "pipelined"}
    out = ["## MLPerf Tiny anomaly detection (AD01)\n",
           f"MLCommons' int8 reference model for MLPerf Tiny's anomaly-detection task, as "
           f"shipped ({model['source']}): {len(layers)} fully-connected layers, {shape}, "
           f"{macs:,} multiply-accumulates per inference. Input: the ToyCar clip of the reference "
           f"submission, {len(model['inputs'])} windows of 5 log-mel frames, quantized as the "
           "reference submission does. Anomaly score (mean squared error of the reconstruction, "
           f"TFLite interpreter): mean {statistics.mean(score):.3f}, range "
           f"{min(score):.3f}-{max(score):.3f}. The detection AUC needs the DCASE evaluation "
           "set, which is not run here.\n",
           "TensorFlow Lite Micro's reference kernel on the host, against the TFLite interpreter, "
           "on every window:\n"]
    for m in ("double", "single"):
        out.append(f"- {golden[m]}")
    out.append("")
    out.append(f"On the cores, {windows.pop()} windows per program, every output byte equal to "
               "TFLM's reference. Time is mean cycles per window times the STA period of the "
               "core's configuration in the tables above.\n")
    out.append("| core | rounding | isa | kernel | unit | cycles per window | cycles per MAC | "
               "time (ms) |")
    out.append("|---|---|---|---|---|---:|---:|---:|")
    order = {"rv32i": 0, "rv32im": 1, "tflm": 0, "loop": 1, "xrq": 2, "comb": -1}
    keys = sorted(by, key=lambda k: (k[0] != "SingleCycle", k[3], order[k[1]], order[k[2]],
                                     order.get(k[4], int(k[4][1:]) if k[4][1:].isdigit() else 99)))
    for core, isa, kernel, rounding, unit in keys:
        v = by[(core, isa, kernel, rounding, unit)]
        mean = statistics.mean(v)
        cfg = isa + ("-xrq" if kernel == "xrq" else "") + ("" if unit == "comb" else f"-{unit}")
        key = (names[core], cfg)
        t = f"{mean * float(sta[key]['period_ps']) / 1e9:,.2f}" if key in sta else "-"
        spread = "" if min(v) == max(v) else f" ({min(v):,}-{max(v):,})"
        out.append(f"| {core} | {rounding} | {isa} | {kernel} | {unit} | {mean:,.0f}{spread} | "
                   f"{mean / macs:.2f} | {t} |")
    out.append("")
    return out


def pnr_section(groups):
    """Place and route to GDS (bench/pnr.sh); `groups` maps (core, isa, kernel, rounding,
    unit) to the cycles of each image."""
    rows = list(csv.DictReader(open(B / "pnr.csv")))
    period = {r["period_ns"] for r in rows}
    assert len(period) == 1, period
    base = next(float(r["area_um2"]) for r in rows if r["design"] == "pipelined-rv32i")
    out = ["## Place and route (sky130, OpenROAD)\n",
           "`bench/pnr.sh`: OpenROAD-flow-scripts (Docker image pinned) from Verilog to GDS on "
           f"sky130 HD, every design with the same {period.pop()} ns clock target and 20% of "
           "the period as input and output delay. Ibex is lowRISC's core as ORFS ships it "
           "(RV32IMC, fast multiplier, flip-flop register file), constrained the same way. "
           "Post-route numbers from the flow: standard-cell area, worst setup slack, the "
           "clock that slack allows, total power at the target clock with the flow's default "
           "switching activity (not activity from the benchmark), routing DRC errors, and the "
           "flow's equivalence check of the synthesized against the routed netlist. A design "
           "ending -norvfi is the same core built without its RVFI port (riscv-formal's "
           "interface; CoreConfig.rvfi off), which `scripts/rvfi-equiv.sh` proves equal to the "
           "default build on every other output. Ibex as ORFS ships it has no RVFI, so the "
           "-norvfi rows are the ones to compare with it.\n",
           "| design | area (um^2) | vs pipelined rv32i | utilization | setup slack (ns) | "
           "fmax (MHz) | power (mW) | DRC errors | equivalence |",
           "|---|---:|---:|---:|---:|---:|---:|---:|---|"]
    for r in rows:
        a = float(r["area_um2"])
        out.append(f"| {r['design']} | {a:,.0f} | {a / base:.2f}x | {float(r['utilization']):.2f} | "
                   f"{float(r['setup_ws_ns']):.3f} | {float(r['fmax_mhz']):.1f} | "
                   f"{float(r['power_mw']):.2f} | {r['drc_errors']} | {r['lec']} |")
    out.append("")

    area = {r["design"]: float(r["area_um2"]) for r in rows}
    fmax = {r["design"]: float(r["fmax_mhz"]) for r in rows}
    pairs = [(d, d + "-norvfi") for d in area if d + "-norvfi" in area]
    if pairs and "ibex" in area:
        out.append("What RVFI costs, and each core without it against Ibex (area "
                   f"{area['ibex']:,.0f} um^2, fmax {fmax['ibex']:.1f} MHz):\n")
        out.append("| design | area with RVFI | area without | RVFI share of area | "
                   "fmax without (MHz) | area vs Ibex | fmax vs Ibex |")
        out.append("|---|---:|---:|---:|---:|---:|---:|")
        for d, n in pairs:
            out.append(f"| {d} | {area[d]:,.0f} | {area[n]:,.0f} | "
                       f"{1 - area[n] / area[d]:.1%} | {fmax[n]:.1f} | "
                       f"{area[n] / area['ibex']:.2f}x | {fmax[n] / fmax['ibex']:.2f}x |")
        out.append("")

    # Each placed core runs the kernels its configuration was built for: rv32i runs tflm and
    # loop, an -xrq core runs xrq, with the unit the design name ends in (comb if none).
    ad = {}
    if (B / "ad-cycles.csv").exists():
        for r in csv.DictReader(open(B / "ad-cycles.csv")):
            key = (r["core"], r["isa"], r["kernel"], r["rounding"], r["unit"])
            ad.setdefault(key, []).append(int(r["cycles"]))
    timed = []
    for r in rows:
        name = r["design"]
        if not name.startswith("pipelined-"):
            continue
        parts = [p for p in name.split("-")[1:] if p != "norvfi"]
        isa = parts[0]
        unit = parts[-1] if parts[-1].startswith("i") and parts[-1][1:].isdigit() else "comb"
        kernels = ("xrq",) if "xrq" in parts else ("tflm", "loop")
        for kernel in kernels:
            timed.append((name, float(r["fmax_mhz"]), isa, kernel, unit))
    out.append("Time per inference at the post-route clock (fmax above), pipelined core, double "
               "rounding: mean cycles from the tables above divided by fmax. Each design runs the "
               "kernels its configuration has.\n")
    out.append("| design | kernel | unit | MLP cycles | MLP (us) | AD01 cycles | AD01 (ms) |")
    out.append("|---|---|---|---:|---:|---:|---:|")
    for name, fmax, isa, kernel, unit in timed:
        key = ("Pipelined", isa, kernel, "double", unit)
        mlp = statistics.mean(groups[key])
        cells = f"{mlp:,.0f} | {mlp / fmax:,.1f}"
        if key in ad:
            a = statistics.mean(ad[key])
            cells += f" | {a:,.0f} | {a / fmax / 1000:,.2f}"
        else:
            cells += " | - | -"
        out.append(f"| {name} | {kernel} | {unit} | {cells} |")
    out.append("")
    return out


if __name__ == "__main__":
    main()
