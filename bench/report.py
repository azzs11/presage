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

    groups = {}
    for r in cycles:
        key = (r["core"], r["isa"], r["kernel"], r["rounding"])
        groups.setdefault(key, []).append(int(r["cycles"]))
    images = {len(v) for v in groups.values()}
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
        for r in (r for r in cost if r["core"] == core):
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
               "Pre-placement timing, not signoff. The multiplier and divider are combinational, "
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
    (B / "RESULTS.md").write_text("\n".join(out))
    print(f"wrote {B / 'RESULTS.md'}")


if __name__ == "__main__":
    main()
