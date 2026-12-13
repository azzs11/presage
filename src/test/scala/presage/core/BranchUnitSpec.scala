package presage.core

import scala.util.Random
import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec

class BranchUnitSpec extends AnyFreeSpec with ChiselSim {
  private def ref(f3: Int, a: Long, b: Long): Boolean = f3 match {
    case 0 => a == b
    case 1 => a != b
    case 4 => a.toInt < b.toInt
    case 5 => a.toInt >= b.toInt
    case 6 => a < b
    case 7 => a >= b
  }

  "branch conditions match the reference" in {
    val rnd = new Random(2)
    val edges = Seq(0L, 1L, 0x7fffffffL, 0x80000000L, 0xffffffffL)
    val operands = (for (a <- edges; b <- edges) yield (a, b)) ++
      Seq.fill(1000) {
        val a = rnd.nextInt().toLong & 0xffffffffL
        (a, if (rnd.nextBoolean()) a else rnd.nextInt().toLong & 0xffffffffL)
      }
    simulate(new BranchUnit) { dut =>
      for (f3 <- Seq(0, 1, 4, 5, 6, 7); (a, b) <- operands) {
        dut.io.funct3.poke(f3.U)
        dut.io.a.poke(a.U(32.W))
        dut.io.b.poke(b.U(32.W))
        dut.io.taken.expect(ref(f3, a, b).B, s"funct3 $f3 a=$a b=$b")
      }
    }
  }
}
