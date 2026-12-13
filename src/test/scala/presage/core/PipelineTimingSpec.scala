package presage.core

import java.nio.file.Paths
import scala.sys.process._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Elf, SocRunner}

/** Cycle costs of the pipeline's hazards, measured as the gap between retirements of labelled
  * instructions in programs/asm/hazards.S. The single-cycle core retires one per cycle.
  */
class PipelineTimingSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024

  private def gaps(kind: CoreKind): Map[String, Long] = {
    assert(Seq("make", "-s", "-C", "programs").! == 0)
    val elf = Elf.load(Paths.get("build/programs/hazards.elf"))
    var out = Map.empty[String, Long]
    simulate(new Soc(MemBytes, kind)) { dut =>
      val result = new SocRunner(dut, MemBytes).run(elf, 100000L, trace = true)
      assert(result.code == 0)
      def at(label: String): Long = {
        val pc = elf.symbols(label)
        result.trace.find(_.pc == pc).getOrElse(sys.error(s"$label never retired")).cycle
      }
      out = Map(
        "independent" -> (at("t_ind1") - at("t_ind0")),
        "load-use" -> (at("t_use") - at("t_ld")),
        "taken branch" -> (at("t_br_target") - at("t_br"))
      )
    }
    out
  }

  "pipelined: 1 cycle apart when independent, 1 bubble after load-use, 2 after a taken branch" in {
    assert(
      gaps(CoreKind.Pipelined) == Map("independent" -> 1, "load-use" -> 2, "taken branch" -> 3)
    )
  }

  "single-cycle: every instruction retires one cycle after the previous" in {
    assert(
      gaps(CoreKind.SingleCycle) == Map("independent" -> 1, "load-use" -> 1, "taken branch" -> 1)
    )
  }
}
