"""Table of the weekly requantization checks (scripts/observatory.sh) from the
JSON files they wrote.

Usage: observatory-report.py <dir>
"""
import json
import pathlib
import sys

MEANING = {0: "equal for every input", 3: "equal for every multiplier TFLite produces",
           1: "differs for inputs TFLite produces"}


def meaning(s):
    return MEANING.get(s, f"rqcheck failed (exit {s})")


def main():
    rows = [json.loads(p.read_text()) for p in sorted(pathlib.Path(sys.argv[1]).glob("*.json"))]
    if not rows:
        sys.exit("no results")
    cases = {}
    for r in rows:
        cases.setdefault(r["case"], []).append(r)
    head_tflm = rows[0]["head"]["tflm"][:12]
    print(f"Requantization in NN libraries against TensorFlow Lite Micro "
          f"(default branch, {head_tflm}).\n")
    print("| library | rounding | commit now | result now | at the pinned commit | |")
    print("|---|---|---|---|---|---|")
    changed = False
    for case, rs in sorted(cases.items()):
        # A case is as strong as its weakest shift range: 1 over 3 over 0.
        order = {1: 3, 3: 2, 0: 1}
        worst = lambda k: max((r[k]["status"] for r in rs), key=lambda s: order.get(s, 4))
        now, then = worst("head"), worst("pinned")
        diff = any(r["head"]["status"] != r["pinned"]["status"] for r in rs)
        changed |= diff
        print(f"| {rs[0]['library']} | {rs[0]['rounding']} | {rs[0]['head']['commit'][:12]} | "
              f"{meaning(now)} | {meaning(then)} | {'**changed**' if diff else ''} |")
    shifts = sorted({r["shifts"] for r in rows})
    print(f"\nShift ranges checked: {', '.join(shifts)}.")
    sys.exit(1 if changed else 0)


if __name__ == "__main__":
    main()
