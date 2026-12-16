package presage.core

import chisel3._
import chisel3.util._

/** Iterative unit for the M extension and the Xrq multiplies (rq.mulh, rq.mulsr), as in decision
  * 0015.
  *
  * A request is a level: `req` stays high while the instruction waits. From idle the unit latches
  * the operands and rqshift, then
  *
  *   - multiplies `mulBits` bits of b per cycle into a shift-right accumulator: the adder is 33 +
  *     mulBits + 2 bits wide, not 64. The accumulator holds a x b with b read as unsigned; the
  *     correction for a negative signed b, and Xrq's rounding constant, are added in the last
  *     cycle, which also does Xrq's saturation, shift and clip.
  *   - divides magnitudes `divBits` quotient bits per cycle (restoring), fixing signs in the last
  *     cycle. x / 0 gives all ones and x % 0 gives x; MIN / -1 gives MIN and MIN % -1 gives 0,
  *     which the unsigned path already produces.
  *
  * `done` is high in that last cycle, with `out` valid; the requester takes the result in that
  * cycle and the unit is idle in the next. `kill` abandons the operation. A multiply takes 32 /
  * mulBits + 2 cycles from the request, a divide 32 / divBits + 2.
  *
  * With `altops` the unit keeps its timing but returns riscv-formal's alternative results, as
  * MulDivUnit and XrqUnit do, so the formal checks cover the waiting and the kill.
  */
class IterMulDivUnit(mulBits: Int, divBits: Int, altops: Boolean = false) extends Module {
  require(Seq(1, 2, 4, 8, 16, 32).contains(mulBits), "mulBits must divide 32")
  require(Seq(1, 2, 4, 8, 16, 32).contains(divBits), "divBits must divide 32")
  val io = IO(new Bundle {
    val req = Input(Bool())
    val xrq = Input(Bool()) // an Xrq multiply; otherwise an M instruction
    val op = Input(UInt(3.W)) // funct3
    val a = Input(UInt(32.W))
    val b = Input(UInt(32.W))
    val rqshift = Input(UInt(32.W))
    val kill = Input(Bool())
    val done = Output(Bool())
    val out = Output(UInt(32.W))
  })
  import MulDivUnit._
  private val Min = "h80000000".U(32.W)
  private val Max = "h7fffffff".U(32.W)
  private val Ones = "hffffffff".U(32.W)

  import IterMulDivUnit.State
  val state = RegInit(State.Idle)
  val count = Reg(UInt(log2Ceil(33).W))

  // Latched request
  val xrq = Reg(Bool())
  val op = Reg(UInt(3.W))
  val a = Reg(UInt(32.W))
  val b = Reg(UInt(32.W))
  val rqshift = Reg(UInt(32.W))

  // Multiplier: hi is floor(V / 2^(w k)), lo the low bits of V shifted in, where V = a * (b mod
  // 2^(w k)) after k steps. aExt is a sign- or zero-extended to 33 bits; bRest the unread bits.
  val aExt = Reg(SInt(33.W))
  val bRest = Reg(UInt(32.W))
  val hi = Reg(SInt(34.W))
  val lo = Reg(UInt(32.W))

  // Divider: magnitudes, partial remainder, quotient (holding the unread dividend bits)
  val divisor = Reg(UInt(32.W))
  val rem = Reg(UInt(32.W))
  val quot = Reg(UInt(32.W))

  private def isDiv(xrq: Bool, op: UInt) = !xrq && op(2)
  private def mulSigned(xrq: Bool, op: UInt) = xrq || op =/= Mulhu.U // a signed
  private def bSigned(xrq: Bool, op: UInt) = xrq || op === Mulh.U || op === Mul.U

  val start = io.req && state === State.Idle && !io.kill
  when(start) {
    xrq := io.xrq
    op := io.op
    a := io.a
    b := io.b
    rqshift := io.rqshift
    aExt := Mux(mulSigned(io.xrq, io.op), io.a.asSInt.pad(33), io.a.zext)
    bRest := io.b
    hi := 0.S
    lo := 0.U
    val signedDiv = io.op === Div.U || io.op === Rem.U
    divisor := Mux(signedDiv && io.b(31), -io.b, io.b)
    quot := Mux(signedDiv && io.a(31), -io.a, io.a)
    rem := 0.U
    when(isDiv(io.xrq, io.op)) {
      state := State.Div
      count := (32 / divBits).U
    }.otherwise {
      state := State.Mul
      count := (32 / mulBits).U
    }
  }

  when(state === State.Mul) {
    val chunk = bRest(mulBits - 1, 0)
    val sum = hi +& (aExt * chunk.zext) // 34 + mulBits + 1 bits
    hi := (sum >> mulBits)(33, 0).asSInt
    lo := (if (mulBits == 32) sum(31, 0) else Cat(sum(mulBits - 1, 0), lo(31, mulBits)))
    bRest := bRest >> mulBits
    count := count - 1.U
    when(count === 1.U)(state := State.Last)
  }

  when(state === State.Div) {
    var r = rem
    var q = quot
    for (_ <- 0 until divBits) {
      val shifted = Cat(r, q(31)) // 33 bits
      val diff = shifted -& divisor
      val fits = !diff(33) // shifted >= divisor
      r = Mux(fits, diff(31, 0), shifted(31, 0))
      q = Cat(q(30, 0), fits)
    }
    rem := r
    quot := q
    count := count - 1.U
    when(count === 1.U)(state := State.Last)
  }

  when(state === State.Last || io.kill)(state := State.Idle)

  // ---------------- Last cycle ----------------
  val v = Cat(hi, lo).asSInt // 66 bits: a * b, b read as unsigned
  val corr = Mux(bSigned(xrq, op) && b(31), (aExt << 32).asSInt, 0.S) // b signed: b_u - 2^32
  val product = // a * b, 66 bits
    if (altops) (Cat(a, b) ^ "h5ca1ab1e0ddba115".U(64.W)).asSInt.pad(66)
    else (v - corr)(65, 0).asSInt

  // Xrq, as XrqUnit with the product above
  val s = rqshift.asSInt
  val shift = Mux(s < -31.S, -31.S(32.W), Mux(s > 30.S, 30.S(32.W), s))
  val ts = (31.S(33.W) - shift).asUInt(5, 0) // 1..62
  val roundMulsr = (1.U(64.W) << (ts - 1.U))(63, 0)
  val round = Mux(op === Xrq.Op.Mulh.U, (BigInt(1) << 30).U(64.W), roundMulsr)
  val sum = product +& Cat(0.U(1.W), round).asSInt
  val mulhSat = a === Min && b === Min
  val mulh = Mux(mulhSat, Max, (sum >> 31).asUInt(31, 0))
  val scaled = sum >> ts
  val mulsr = Mux(scaled > Max.zext, Max, Mux(scaled < Min.asSInt, Min, scaled.asUInt(31, 0)))
  val xrqOut = Mux(op === Xrq.Op.Mulh.U, mulh, mulsr)

  // M
  val p = product.asUInt
  val signedDiv = op === Div.U || op === Rem.U
  val negQ = signedDiv && (a(31) =/= b(31))
  val negR = signedDiv && a(31)
  val q = Mux(negQ, -quot, quot)
  val r = Mux(negR, -rem, rem)
  val zero = b === 0.U
  val mOut =
    if (altops)
      MuxLookup(op, 0.U)(AltOps.map { case (o, (add, mask)) =>
        o.U -> (Mux(add.B, a + b, a - b) ^ mask.U(32.W))
      })
    else
      MuxLookup(op, 0.U)(
        Seq(
          Mul.U -> p(31, 0),
          Mulh.U -> p(63, 32),
          Mulhsu.U -> p(63, 32),
          Mulhu.U -> p(63, 32),
          Div.U -> Mux(zero, Ones, q),
          Divu.U -> Mux(zero, Ones, quot),
          Rem.U -> Mux(zero, a, r),
          Remu.U -> Mux(zero, a, rem)
        )
      )

  io.done := state === State.Last && !io.kill
  io.out := Mux(xrq, xrqOut, mOut)
}

object IterMulDivUnit {
  object State extends ChiselEnum { val Idle, Mul, Div, Last = Value }
}
