#!/usr/bin/env python3
"""Check the Cryptol RVV models in Rvv.cry against Spike's RVV implementation.

Generates edge-case and random operands, runs each instruction on Spike
(rv32gcv) and evaluates the matching Cryptol model, then compares every
result. A transcription error in Rvv.cry shows up as a disagreement here.

Usage: crosscheck.py [seed] [count]
"""
import os
import random
import re
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
OUT = os.path.join(ROOT, "build", "proofs", "crosscheck")
MODES = ["rnu", "rne", "rdn", "rod"]
CC = "riscv64-elf-gcc" if shutil.which("riscv64-elf-gcc") else "riscv64-unknown-elf-gcc"
M32 = 0xFFFFFFFF


def operands(rng, n):
    """Return (a, b, s): data operands, multiplier operands, shift operands."""
    edge = [0, 1, 2, 3, M32, M32 - 1, 0x7FFFFFFF, 0x80000000, 0x80000001, 0x7FFFFFFE,
            0x40000000, 0xC0000000, 0x3FFFFFFF, 0xC0000001]
    a, b, s = [], [], []
    # Every edge pair, shift cycling through 0..63.
    for i, x in enumerate(edge):
        for j, y in enumerate(edge):
            a.append(x)
            b.append(y)
            s.append((i * len(edge) + j) % 64)
    # Exact ties for every shift, both signs, with multiplier 1 so the
    # widened product keeps the tie.
    for e in range(1, 32):
        for _ in range(8):
            k = rng.getrandbits(31 - e) if e < 31 else 0
            v = ((k << e) | (1 << (e - 1))) & M32
            for x in (v, (-v) & M32):
                a.append(x)
                b.append(1)
                s.append(e | (rng.getrandbits(27) << 5))  # high bits must be ignored
    while len(a) < n:
        a.append(rng.getrandbits(32))
        b.append(rng.getrandbits(32))
        s.append(rng.getrandbits(32))
    return a[:n], b[:n], s[:n]


def word_block(name, vals):
    lines = [f"  .globl {name}", f"{name}:"]
    lines += [f"  .word 0x{v:08x}" for v in vals]
    return "\n".join(lines)


# Each result array: (label, assembly body). v1 = a, v2 = b, v3 = s, result in v8.
OPS = (
    [(f"vsmul_{m}", m, "vsmul.vv v8, v1, v2") for m in MODES]
    + [(f"vssra_{m}", m, "vssra.vv v8, v1, v3") for m in MODES]
    + [("vsadd", "rnu", "vsadd.vv v8, v1, v2"),
       ("vsra", "rnu", "vsra.vv v8, v1, v3"),
       ("vsll", "rnu", "vsll.vv v8, v1, v3")]
    + [(f"vnclip_{m}", m, "vwmul.vv v4, v1, v2\n  vnclip.wv v8, v4, v3") for m in MODES]
)


def program(a, b, s):
    n = len(a)
    body = []
    for label, mode, insns in OPS:
        body.append(f"""
  csrwi vxrm, {MODES.index(mode)}
  li a3, {n}
  la a0, in_a
  la a1, in_b
  la a2, in_s
  la a4, res_{label}
1:vsetvli t0, a3, e32, m1, ta, ma
  vle32.v v1, (a0)
  vle32.v v2, (a1)
  vle32.v v3, (a2)
  {insns}
  vse32.v v8, (a4)
  slli t1, t0, 2
  add a0, a0, t1
  add a1, a1, t1
  add a2, a2, t1
  add a4, a4, t1
  sub a3, a3, t0
  bnez a3, 1b""")
    # vwmul results, stored as 64-bit elements.
    body.append(f"""
  li a3, {n}
  la a0, in_a
  la a1, in_b
  la a4, res_vwmul
1:vsetvli t0, a3, e32, m1, ta, ma
  vle32.v v1, (a0)
  vle32.v v2, (a1)
  vwmul.vv v4, v1, v2
  vsetvli zero, t0, e64, m2, ta, ma
  vse64.v v4, (a4)
  slli t1, t0, 2
  add a0, a0, t1
  add a1, a1, t1
  slli t1, t0, 3
  add a4, a4, t1
  sub a3, a3, t0
  bnez a3, 1b""")
    results = "\n".join(f"  .globl res_{l}\nres_{l}: .space {4 * n}" for l, _, _ in OPS)
    return f"""#include "test.h"
TEST_BEGIN
  li t0, 0x600   /* mstatus.VS = dirty */
  csrs mstatus, t0
{''.join(body)}
  j pass
TEST_END
  .data
  .align 4
{word_block("in_a", a)}
{word_block("in_b", b)}
{word_block("in_s", s)}
  .align 4
  .globl begin_signature
begin_signature:
{results}
  .globl res_vwmul
res_vwmul: .space {8 * n}
  .globl end_signature
end_signature:
"""


def run(cmd, **kw):
    r = subprocess.run(cmd, capture_output=True, text=True, **kw)
    if r.returncode != 0:
        sys.exit(f"{' '.join(cmd)} failed:\n{r.stdout}{r.stderr}")
    return r.stdout


def spike_results(a, b, s):
    n = len(a)
    src = os.path.join(OUT, "crosscheck.S")
    elf = os.path.join(OUT, "crosscheck.elf")
    sig = os.path.join(OUT, "crosscheck.sig")
    with open(src, "w") as f:
        f.write(program(a, b, s))
    common = os.path.join(ROOT, "programs", "common")
    run([CC, "-march=rv32gcv", "-mabi=ilp32", "-nostdlib", "-nostartfiles",
         f"-I{common}", f"-T{common}/link.ld", "-o", elf, src])
    run(["spike", "--isa=rv32gcv", f"+signature={sig}", "+signature-granularity=4", elf])
    words = [int(line, 16) for line in open(sig).read().split()]
    out = {}
    for i, (label, _, _) in enumerate(OPS):
        out[label] = words[i * n:(i + 1) * n]
    base = len(OPS) * n
    out["vwmul"] = [words[base + 2 * i] | (words[base + 2 * i + 1] << 32) for i in range(n)]
    return out


def cryptol_results(a, b, s):
    n = len(a)
    lit = lambda vs: "[" + ", ".join(f"0x{v:08x}" for v in vs) + "]"
    script = os.path.join(OUT, "expected.icry")
    exprs = {
        **{f"vsmul_{m}": f"[vsmul {m} x y | x <- as | y <- bs]" for m in MODES},
        **{f"vssra_{m}": f"[vssra {m} x z | x <- as | z <- ss]" for m in MODES},
        "vsadd": "[vsadd x y | x <- as | y <- bs]",
        "vsra": "[vsra x z | x <- as | z <- ss]",
        "vsll": "[vsll x z | x <- as | z <- ss]",
        **{f"vnclip_{m}": f"[vnclip {m} (vwmul x y) z | x <- as | y <- bs | z <- ss]"
           for m in MODES},
        "vwmul": "[vwmul x y | x <- as | y <- bs]",
    }
    with open(script, "w") as f:
        f.write(f":load {os.path.join(HERE, 'Rvv.cry')}\n:set base=16\n")
        f.write(f"let as = {lit(a)} : [{n}][32]\n")
        f.write(f"let bs = {lit(b)} : [{n}][32]\n")
        f.write(f"let ss = {lit(s)} : [{n}][32]\n")
        for label, e in exprs.items():
            f.write(f"{e}\n")
    text = run(["cryptol", "-b", script])
    lists = re.findall(r"\[([0-9a-fx, \n]*)\]", text)
    if len(lists) != len(exprs):
        sys.exit(f"cryptol: expected {len(exprs)} result lists, got {len(lists)}\n{text[:2000]}")
    return {label: [int(v, 16) for v in re.findall(r"0x[0-9a-f]+", body)]
            for label, body in zip(exprs, lists)}


def main():
    seed = int(sys.argv[1]) if len(sys.argv) > 1 else 0
    count = int(sys.argv[2]) if len(sys.argv) > 2 else 4096
    os.makedirs(OUT, exist_ok=True)
    rng = random.Random(seed)
    a, b, s = operands(rng, count)
    got = spike_results(a, b, s)
    want = cryptol_results(a, b, s)
    bad = 0
    for label in want:
        mism = [i for i in range(count) if got[label][i] != want[label][i]]
        status = "ok" if not mism else f"{len(mism)} MISMATCHES"
        print(f"{label:12s} {count} cases {status}")
        for i in mism[:3]:
            print(f"    a=0x{a[i]:08x} b=0x{b[i]:08x} s=0x{s[i]:08x} "
                  f"spike=0x{got[label][i]:x} model=0x{want[label][i]:x}")
        bad += len(mism)
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
