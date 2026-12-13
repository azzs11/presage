package presage

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec

class AdderSpec extends AnyFreeSpec with ChiselSim {
  "Adder wraps modulo 2^width" in {
    simulate(new Adder(8)) { dut =>
      val cases = Seq((0, 0), (3, 4), (200, 100), (255, 1), (255, 255))
      for ((a, b) <- cases) {
        dut.io.a.poke(a.U)
        dut.io.b.poke(b.U)
        dut.io.sum.expect(((a + b) % 256).U)
      }
    }
  }
}
