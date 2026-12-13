package presage.core

import scala.util.Random
import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec

object AluRef {
  private val M = 0xffffffffL

  def apply(op: Int, a: Long, b: Long): Long = {
    val sh = (b & 31).toInt
    (op match {
      case Alu.Add   => a + b
      case Alu.Sub   => a - b
      case Alu.Sll   => a << sh
      case Alu.Slt   => if (a.toInt < b.toInt) 1L else 0L
      case Alu.Sltu  => if (a < b) 1L else 0L
      case Alu.Xor   => a ^ b
      case Alu.Srl   => a >>> sh
      case Alu.Sra   => (a.toInt >> sh).toLong
      case Alu.Or    => a | b
      case Alu.And   => a & b
      case Alu.CopyB => b
    }) & M
  }
}

class AluSpec extends AnyFreeSpec with ChiselSim {
  private val ops = Seq(
    Alu.Add,
    Alu.Sub,
    Alu.Sll,
    Alu.Slt,
    Alu.Sltu,
    Alu.Xor,
    Alu.Srl,
    Alu.Sra,
    Alu.Or,
    Alu.And,
    Alu.CopyB
  )
  private val edges = Seq(0L, 1L, 31L, 32L, 0x7fffffffL, 0x80000000L, 0xffffffffL)

  "ALU matches the reference on edge and random operands" in {
    val rnd = new Random(1)
    val operands = (for (a <- edges; b <- edges) yield (a, b)) ++
      Seq.fill(2000)((rnd.nextInt().toLong & 0xffffffffL, rnd.nextInt().toLong & 0xffffffffL))
    simulate(new AluUnit) { dut =>
      for (op <- ops; (a, b) <- operands) {
        dut.io.op.poke(op.U)
        dut.io.a.poke(a.U(32.W))
        dut.io.b.poke(b.U(32.W))
        dut.io.out.expect(BigInt(AluRef(op, a, b)), s"op $op a=$a b=$b")
      }
    }
  }
}
