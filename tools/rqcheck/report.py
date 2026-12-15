"""Summarise rqcheck's SAW log: shifts by result, and one witness per shift
range. Exit status: 0 proved for every input in the contract; 3 proved for
every multiplier >= 0 (all TFLite produces) but not for negative ones;
1 a difference with multiplier >= 0."""
import re
import sys

log, src, fn, rounding = sys.argv[1:5]
lines = open(log).read().splitlines()
if "RQ reference ok" not in lines:
    sys.exit("rqcheck: the reference check did not run; see the SAW log")


def signed(v):
    v = int(v)
    return v - (1 << 32) if v >= 1 << 31 else v


results = {}  # variant -> {shift: (status, witness)}
for i, line in enumerate(lines):
    m = re.fullmatch(r"RQ (\S+) (-?\d+) (all|nonneg|none)", line)
    if not m:
        continue
    variant, k, status = m.group(1), int(m.group(2)), m.group(3)
    witness = None
    if status != "all":
        nums = re.findall(r"\d+", lines[i + 1])
        witness = [signed(n) for n in nums]
    results.setdefault(variant, {})[k] = (status, witness)

WHAT = {
    "all": "equal for every input in the contract",
    "nonneg": "equal only for multiplier >= 0 (all that TFLite's QuantizeMultiplier produces)",
    "none": "differs, even for multiplier >= 0",
}


def runs(shifts):
    out, start = [], None
    for k in sorted(shifts):
        if start is None:
            start = prev = k
        elif k == prev + 1:
            prev = k
        else:
            out.append((start, prev))
            start = prev = k
    if start is not None:
        out.append((start, prev))
    return out


print(f"{src}: {fn} against TensorFlow Lite Micro, {rounding} rounding")
seen = set()
for variant, res in results.items():
    if variant != "scalar":
        reading = "inactive lanes keep their value" if variant == "ma-kept" else "inactive lanes become all ones"
        print(f"\n  mask-agnostic {reading}:")
    for status in ("all", "nonneg", "none"):
        shifts = [k for k, (s, _) in res.items() if s == status]
        if not shifts:
            continue
        seen.add(status)
        spans = ", ".join(f"{a}" if a == b else f"{a}..{b}" for a, b in runs(shifts))
        print(f"    shift {spans}: {WHAT[status]}")
        if status != "all":
            for a, b in runs(shifts):
                x, m, got, want = res[a][1]
                print(f"      e.g. x={x} multiplier={m} shift={a}: {fn} gives {got}, TFLite Micro {want}")
print()
if "none" in seen:
    print("  NOT EQUAL: the witnesses above are inputs TFLite can produce")
    sys.exit(1)
if "nonneg" in seen:
    print("  proved for every multiplier TFLite produces; differs only for negative multipliers")
    sys.exit(3)
print("  proved for every input in the contract")
