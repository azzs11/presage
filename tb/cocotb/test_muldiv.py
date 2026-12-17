"""cocotb testbench for IterMulDivUnit.

Random requests, with operands biased toward corner values, random gaps
between requests and random kills. Each answer is checked against the Python
reference (reference.py), and its latency against the unit's contract: done
in the last cycle of the operation, 32 / MUL_BITS + 2 cycles from the request
for a multiply and 32 / DIV_BITS + 2 for a divide, and never after a kill.
The test fails unless every coverage bin was hit.

Environment: MUL_BITS, DIV_BITS (as the unit was built), OPS (requests,
default 20000), SEED.
"""

import os
import random
from collections import Counter

import cocotb
from cocotb.clock import Clock
from cocotb.triggers import FallingEdge, ReadOnly, RisingEdge

import reference as ref

MUL_BITS = int(os.environ.get("MUL_BITS", "8"))
DIV_BITS = int(os.environ.get("DIV_BITS", "1"))
OPS = int(os.environ.get("OPS", "20000"))

CORNERS = [0, 1, 2, 0xFFFFFFFF, 0xFFFFFFFE, 0x80000000, 0x7FFFFFFF, 0x80000001, 0x40000000]


def operand(rng):
    r = rng.random()
    if r < 0.35:
        return rng.choice(CORNERS)
    if r < 0.5:
        return rng.getrandbits(8) if rng.random() < 0.5 else ref.u32(-rng.getrandbits(8))
    return rng.getrandbits(32)


def operand_class(x):
    if x in (0, 1, 0xFFFFFFFF):
        return "small"
    if x in (0x80000000, 0x7FFFFFFF, 0x80000001):
        return "extreme"
    return "other"


def rqshift(rng):
    r = rng.random()
    if r < 0.3:
        return ref.u32(rng.choice([-32, -31, -30, -1, 0, 1, 29, 30, 31, 0x7FFFFFFF, -(1 << 31)]))
    return ref.u32(rng.randint(-40, 40))


def latency(xrq, op):
    return 32 // (DIV_BITS if ref.is_div(xrq, op) else MUL_BITS) + 2


@cocotb.test()
async def random_requests(dut):
    seed = int(os.environ.get("SEED", "1"))
    rng = random.Random(seed)
    dut._log.info(f"MUL_BITS={MUL_BITS} DIV_BITS={DIV_BITS} OPS={OPS} seed={seed}")

    cocotb.start_soon(Clock(dut.clock, 10, unit="ns").start())
    dut.io_req.value = 0
    dut.io_kill.value = 0
    dut.io_xrq.value = 0
    dut.io_op.value = 0
    dut.io_a.value = 0
    dut.io_b.value = 0
    dut.io_rqshift.value = 0
    dut.reset.value = 1
    for _ in range(2):
        await RisingEdge(dut.clock)
    dut.reset.value = 0

    cov = Counter()
    done_ops = 0
    back_to_back = False
    while done_ops < OPS:
        # Pick the next request.
        xrq = rng.random() < 0.3
        op = rng.choice([ref.RQ_MULH, ref.RQ_MULSR]) if xrq else rng.randrange(8)
        a, b, sh = operand(rng), operand(rng), rqshift(rng)
        if not xrq and op >= ref.DIV and rng.random() < 0.1:
            b = 0
        lat = latency(xrq, op)
        kill_at = rng.randrange(lat) if rng.random() < 0.08 else None

        for cycle in range(lat):
            await FallingEdge(dut.clock)
            dut.io_req.value = 1
            dut.io_xrq.value = int(xrq)
            dut.io_op.value = op
            # The unit latches operands when it starts; scramble them afterwards to show it.
            scramble = cycle > 0 and rng.random() < 0.5
            dut.io_a.value = rng.getrandbits(32) if scramble else a
            dut.io_b.value = rng.getrandbits(32) if scramble else b
            dut.io_rqshift.value = rng.getrandbits(32) if scramble else sh
            kill = kill_at == cycle
            dut.io_kill.value = int(kill)
            await ReadOnly()
            done = int(dut.io_done.value)
            if kill:
                assert not done, f"done in the cycle of a kill (cycle {cycle} of {lat})"
                cov["killed"] += 1
                break
            if cycle < lat - 1:
                assert not done, f"done after {cycle + 1} cycles, expected {lat}"
                continue
            assert done, f"no done after {lat} cycles (xrq={xrq} op={op})"
            got = dut.io_out.value.to_unsigned()
            want = ref.unit_op(xrq, op, a, b, sh)
            assert got == want, (
                f"xrq={xrq} op={op} a={a:#010x} b={b:#010x} rqshift={sh:#010x}: "
                f"got {got:#010x}, want {want:#010x}"
            )
            done_ops += 1
            kind = ("rq" if xrq else "m") + str(op)
            cov[kind] += 1
            cov[f"{kind}/{operand_class(a)}/{operand_class(b)}"] += 1
            if back_to_back:
                cov["back-to-back"] += 1

        # Gap before the next request: none (back to back: the next request comes in the
        # cycle after done or the kill), or a few idle cycles.
        gap = 0 if rng.random() < 0.5 else rng.randint(1, 3)
        back_to_back = gap == 0
        for _ in range(gap):
            await FallingEdge(dut.clock)
            dut.io_req.value = 0
            dut.io_kill.value = 0
            await ReadOnly()
            assert not int(dut.io_done.value), "done with no request"

    bins = [f"m{op}" for op in range(8)] + ["rq0", "rq2", "killed", "back-to-back"]
    bins += [f"{k}/{x}/{y}" for k in ("m0", "m1", "m4", "rq0", "rq2")
             for x in ("small", "extreme", "other") for y in ("small", "extreme", "other")]
    missing = [b for b in bins if cov[b] == 0]
    dut._log.info(f"{done_ops} answers checked, {cov['killed']} kills; coverage: "
                  f"{len(bins) - len(missing)}/{len(bins)} bins")
    assert not missing, f"coverage bins not hit: {missing}"
