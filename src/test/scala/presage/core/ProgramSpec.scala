package presage.core

import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters._
import scala.sys.process._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Elf, SocRunner}

/** Runs every self-checking program on the core and on Spike; both must report the same exit code.
  */
class ProgramSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024
  private val MaxCycles = 100000L
  private val Out = Paths.get("build/programs")

  private def elves(dir: Path): Seq[Path] =
    Files.list(dir).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)

  private def spike(elf: Path): Int =
    Seq("spike", "--isa=rv32i_zicsr", elf.toString) ! ProcessLogger(_ => (), _ => ())

  "test programs build" in {
    assert(Seq("make", "-s", "-C", "programs").! == 0)
  }

  "programs pass on the core and on Spike; the self-test fails on both" in {
    val expected = elves(Out).map(_ -> 0L) ++ elves(Out.resolve("selftest")).map(_ -> 7L)
    assert(expected.nonEmpty)
    simulate(new Soc(MemBytes)) { dut =>
      for ((path, code) <- expected) {
        val result = SocRunner.run(dut, Elf.load(path), MemBytes, MaxCycles)
        info(s"${path.getFileName}: exit ${result.code}, ${result.cycles} cycles")
        assert(result.code == code, s"core: ${path.getFileName}")
        assert(spike(path) == code, s"spike: ${path.getFileName}")
      }
    }
  }
}
