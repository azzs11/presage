package presage.core

import scala.util.Random
import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec

/** The M instructions and the Xrq multiplies, from the RISC-V specification and
  * proofs/requant/Xrq.cry, on unsigned 32-bit values held in Longs.
  */
object MulDivRef {
  private val M32 = 0xffffffffL
  private def s(x: Long): BigInt = BigInt(x.toInt)
  private def u(x: Long): BigInt = BigInt(x & M32)
  private def low(v: BigInt): Long = (v & BigInt(M32)).toLong
  private val Min = 0x80000000L
  private val Max = 0x7fffffffL

  def m(op: Int, a: Long, b: Long): Long = {
    import MulDivUnit._
    op match {
      case Mul    => low(s(a) * s(b))
      case Mulh   => low((s(a) * s(b)) >> 32)
      case Mulhsu => low((s(a) * u(b)) >> 32)
      case Mulhu  => low((u(a) * u(b)) >> 32)
      case Div =>
        if (b == 0) M32 else if (a == Min && b == M32) Min else low(s(a) / s(b))
      case Divu => if (b == 0) M32 else low(u(a) / u(b))
      case Rem =>
        if (b == 0) a else if (a == Min && b == M32) 0L else low(s(a) % s(b))
      case Remu => if (b == 0) a else low(u(a) % u(b))
    }
  }

  def rqMulh(a: Long, b: Long): Long =
    if (a == Min && b == Min) Max else low((s(a) * s(b) + (BigInt(1) << 30)) >> 31)

  def rqMulsr(a: Long, b: Long, rqshift: Long): Long = {
    val shift = s(rqshift).max(-31).min(30)
    val ts = (31 - shift).toInt
    val v = (s(a) * s(b) + (BigInt(1) << (ts - 1))) >> ts
    low(v.max(s(Min)).min(s(Max)))
  }
}

class IterMulDivSpec extends AnyFreeSpec with ChiselSim {
  private val edges = Seq(0L, 1L, 2L, 3L, 0x7fffffffL, 0x80000000L, 0x80000001L, 0xfffffffeL,
    0xffffffffL, 0x40000000L, 0x0000ffffL, 0xffff0000L)
  private val shifts = Seq(-40L, -31L, -30L, -1L, 0L, 1L, 29L, 30L, 31L, 100L).map(_ & 0xffffffffL)
  private val Sweep = Seq((1, 1), (2, 2), (4, 4), (8, 1), (16, 8), (32, 32))

  private def operands(n: Int, seed: Long): Seq[(Long, Long)] = {
    val rnd = new Random(seed)
    def r() = rnd.nextInt().toLong & 0xffffffffL
    (for (a <- edges; b <- edges) yield (a, b)) ++ Seq.fill(n)((r(), r()))
  }

  /** Runs one operation; checks its latency and result. */
  private def run(
      dut: IterMulDivUnit,
      xrq: Boolean,
      op: Int,
      a: Long,
      b: Long,
      sh: Long,
      latency: Int,
      want: Long
  ): Unit = {
    dut.io.req.poke(true.B)
    dut.io.xrq.poke(xrq.B)
    dut.io.op.poke(op.U)
    dut.io.a.poke(a.U(32.W))
    dut.io.b.poke(b.U(32.W))
    dut.io.rqshift.poke(sh.U(32.W))
    dut.io.kill.poke(false.B)
    var cycles = 1
    while (!dut.io.done.peek().litToBoolean) {
      assert(cycles < latency, s"xrq=$xrq op $op a=$a b=$b: not done after $cycles cycles")
      dut.clock.step()
      cycles += 1
    }
    assert(cycles == latency, s"xrq=$xrq op $op: done after $cycles cycles, expected $latency")
    dut.io.out.expect(BigInt(want), s"xrq=$xrq op $op a=$a b=$b rqshift=$sh")
    dut.clock.step()
    dut.io.req.poke(false.B)
  }

  for ((mulBits, divBits) <- Sweep) {
    val mulLat = 32 / mulBits + 2
    val divLat = 32 / divBits + 2
    s"mulBits=$mulBits divBits=$divBits: every M and Xrq multiply on edge and random operands" in {
      val ops = operands(if (mulBits == 1) 150 else 600, mulBits * 100 + divBits)
      simulate(new IterMulDivUnit(mulBits, divBits)) { dut =>
        dut.reset.poke(true.B)
        dut.clock.step()
        dut.reset.poke(false.B)
        for ((a, b) <- ops; op <- 0 until 8) {
          val lat = if (op >= 4) divLat else mulLat
          run(dut, false, op, a, b, 0, lat, MulDivRef.m(op, a, b))
        }
        for ((a, b) <- ops) {
          run(dut, true, Xrq.Op.Mulh, a, b, 0, mulLat, MulDivRef.rqMulh(a, b))
        }
        for ((a, b) <- ops.take(200); sh <- shifts) {
          run(dut, true, Xrq.Op.Mulsr, a, b, sh, mulLat, MulDivRef.rqMulsr(a, b, sh))
        }
      }
    }

    s"mulBits=$mulBits divBits=$divBits: a killed operation leaves the unit ready" in {
      simulate(new IterMulDivUnit(mulBits, divBits)) { dut =>
        dut.reset.poke(true.B)
        dut.clock.step()
        dut.reset.poke(false.B)
        for (killAt <- 0 until divLat) {
          dut.io.req.poke(true.B)
          dut.io.xrq.poke(false.B)
          dut.io.op.poke(MulDivUnit.Div.U)
          dut.io.a.poke(1234567.U(32.W))
          dut.io.b.poke(89.U(32.W))
          dut.io.kill.poke(false.B)
          dut.clock.step(killAt)
          dut.io.kill.poke(true.B)
          dut.io.done.expect(false.B, "done while killed")
          dut.clock.step()
          dut.io.kill.poke(false.B)
          dut.io.req.poke(false.B)
          dut.clock.step()
          run(
            dut,
            false,
            MulDivUnit.Mulhsu,
            0xfedcba98L,
            0x87654321L,
            0,
            mulLat,
            MulDivRef.m(MulDivUnit.Mulhsu, 0xfedcba98L, 0x87654321L)
          )
        }
      }
    }
  }
}
