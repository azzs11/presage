"""Python reference for the operations of IterMulDivUnit: the M extension and
the Xrq multiplies. Written from the RISC-V M specification and from
proofs/requant/Xrq.cry, independently of the Chisel and the C (xrq.h)."""

MASK = 0xFFFFFFFF
MIN = -(1 << 31)
MAX = (1 << 31) - 1

# funct3 of the M instructions
MUL, MULH, MULHSU, MULHU, DIV, DIVU, REM, REMU = range(8)
# funct3 of the Xrq instructions the unit runs
RQ_MULH, RQ_MULSR = 0, 2


def s32(x):
    x &= MASK
    return x - (1 << 32) if x & 0x80000000 else x


def u32(x):
    return x & MASK


def _div_trunc(a, b):
    """Integer division rounding toward zero, as RISC-V divides."""
    q = abs(a) // abs(b)
    return q if (a < 0) == (b < 0) else -q


def m_op(op, a, b):
    """Result of M instruction `op` on 32-bit register values a, b."""
    sa, sb, ua, ub = s32(a), s32(b), u32(a), u32(b)
    if op == MUL:
        return u32(sa * sb)
    if op == MULH:
        return u32((sa * sb) >> 32)
    if op == MULHSU:
        return u32((sa * ub) >> 32)
    if op == MULHU:
        return u32((ua * ub) >> 32)
    if op == DIV:
        if sb == 0:
            return MASK
        if sa == MIN and sb == -1:
            return u32(MIN)
        return u32(_div_trunc(sa, sb))
    if op == DIVU:
        return MASK if ub == 0 else ua // ub
    if op == REM:
        if sb == 0:
            return ua
        if sa == MIN and sb == -1:
            return 0
        return u32(sa - sb * _div_trunc(sa, sb))
    if op == REMU:
        return ua if ub == 0 else ua % ub
    raise ValueError(op)


def rq_mulh(a, b):
    """rq.mulh: a * b / 2^31 rounded half up; MIN * MIN saturates to MAX."""
    sa, sb = s32(a), s32(b)
    if sa == MIN and sb == MIN:
        return u32(MAX)
    return u32((sa * sb + (1 << 30)) >> 31)


def rq_mulsr(a, b, rqshift):
    """rq.mulsr: a * b / 2^(31 - s) rounded half up and clipped to int32, where s is
    rqshift (signed) clamped to -31..30."""
    s = max(-31, min(30, s32(rqshift)))
    t = 31 - s
    r = (s32(a) * s32(b) + (1 << (t - 1))) >> t
    return u32(max(MIN, min(MAX, r)))


def unit_op(xrq, op, a, b, rqshift):
    if xrq:
        if op == RQ_MULH:
            return rq_mulh(a, b)
        if op == RQ_MULSR:
            return rq_mulsr(a, b, rqshift)
        raise ValueError(op)
    return m_op(op, a, b)


def is_div(xrq, op):
    return not xrq and op >= DIV
