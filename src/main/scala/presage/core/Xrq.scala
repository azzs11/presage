package presage.core

import chisel3._
import chisel3.util._

/** Datapath of the Xrq instructions. proofs/requant/Xrq.cry is the specification.
  *
  *   - rq.mulh: round(a * b / 2^31), ties toward +inf; MIN * MIN gives MAX.
  *   - rq.rshr: round(a / 2^b[4:0]), ties away from zero.
  *   - rq.mulsr: round(a * b / 2^(31 - s)), ties toward +inf, clipped to int32, where s is rqshift
  *     clamped to -31..30.
  *   - rq.clip: min(max(a, sext(b[15:0])), sext(b[31:16])).
  *
  * With `altops` the 64-bit product is replaced by {a, b} XOR a constant, as riscv-formal's
  * RISCV_FORMAL_ALTOPS does for multipliers, which its solvers cannot reason about in reasonable
  * time. The instruction models (formal/insns) make the same replacement under that define, so the
  * riscv-formal checks then cover decode, operands, rqshift and writeback; the arithmetic with the
  * real product is proved separately (proofs/requant/impl.saw, H1-H4 and M1-M4).
  *
  * Without `withMul` the unit has no multiplier and computes only rq.rshr and rq.clip: the
  * multiplies are then in IterMulDivUnit.
  */
class XrqUnit(altops: Boolean = false, withMul: Boolean = true) extends Module {
  val io = IO(new Bundle {
    val op = Input(UInt(3.W)) // funct3
    val a = Input(UInt(32.W))
    val b = Input(UInt(32.W))
    val rqshift = Input(UInt(32.W))
    val out = Output(UInt(32.W))
  })
  private val Min = "h80000000".U(32.W)
  private val Max = "h7fffffff".U(32.W)

  val a = io.a.asSInt
  val b = io.b.asSInt
  val prod = // 64 bits, shared by rq.mulh and rq.mulsr
    if (!withMul) 0.S(64.W)
    else if (altops) (Cat(io.a, io.b) ^ "h5ca1ab1e0ddba115".U(64.W)).asSInt
    else a * b

  // rq.mulh
  val mulhSat = io.a === Min && io.b === Min
  val mulh = Mux(mulhSat, Max, ((prod +& (BigInt(1) << 30).S) >> 31).asUInt(31, 0))

  // rq.rshr
  val e = io.b(4, 0)
  val ones = "hffffffff".U(32.W)
  val low = ~((ones << e)(31, 0)) // bits below the shift
  val half = ((1.U(32.W) << e)(31, 0)) >> 1
  val rem = io.a & low
  val up = e =/= 0.U && (rem > half || (rem === half && !io.a(31)))
  val rshr = ((a >> e).asUInt + up.asUInt)(31, 0)

  // rq.mulsr
  val s = io.rqshift.asSInt
  val shift = Mux(s < -31.S, -31.S(32.W), Mux(s > 30.S, 30.S(32.W), s))
  val ts = (31.S(33.W) - shift).asUInt(5, 0) // 1..62
  val round = (1.U(64.W) << (ts - 1.U))(63, 0)
  val sum = prod +& Cat(0.U(1.W), round).asSInt
  val scaled = sum >> ts
  val mulsr = Mux(
    scaled > Max.zext,
    Max,
    Mux(scaled < Min.asSInt, Min, scaled.asUInt(31, 0))
  )

  // rq.clip
  val lo = io.b(15, 0).asSInt
  val hi = io.b(31, 16).asSInt
  val atLeastLo = Mux(a < lo, lo.pad(32), a)
  val clip = Mux(atLeastLo > hi, hi.pad(32), atLeastLo).asUInt

  io.out := MuxLookup(io.op, 0.U)(
    Seq(
      Xrq.Op.Mulh.U -> mulh,
      Xrq.Op.Rshr.U -> rshr,
      Xrq.Op.Mulsr.U -> mulsr,
      Xrq.Op.Clip.U -> clip
    )
  )
}
