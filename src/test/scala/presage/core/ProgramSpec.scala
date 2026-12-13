package presage.core

import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters._
import scala.sys.process._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Elf, RunResult, SocRunner}

/** Runs the project's test programs and the riscv-tests on both cores and on Spike.
  *
  * Every program must give the same exit code on all three, and the two cores must retire the same
  * instructions with the same effects (RVFI traces compared record by record).
  */
class ProgramSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024
  private val MaxCycles = 200000L

  /** riscv-tests this core does not run, and why. */
  private val Excluded = Map(
    "rv32ui-p-fence_i" -> "needs Zifencei (does not build for rv32i_zicsr)",
    "rv32ui-p-ma_data" -> "expects misaligned loads/stores to succeed; this core traps them",
    "rv32mi-p-zicntr" -> "needs the cycle/time/instret counters (Zicntr)",
    "rv32mi-p-instret_overflow" -> "needs the minstret counter",
    "rv32mi-p-pmpaddr" -> "needs physical memory protection (PMP) CSRs"
  )

  private def elves(dir: String): Seq[Path] = {
    val d = Paths.get(dir)
    if (!Files.isDirectory(d)) Seq.empty
    else Files.list(d).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)
  }
  private def name(p: Path) = p.getFileName.toString.stripSuffix(".elf")

  private def spike(elf: Path): Int =
    Seq("spike", "--isa=rv32i_zicsr", elf.toString) ! ProcessLogger(_ => (), _ => ())

  "test programs and riscv-tests build" in {
    assert(Seq("make", "-s", "-C", "programs").! == 0)
    assert(Seq("scripts/build-riscv-tests.sh").! == 0)
  }

  "every program gives the same exit code on both cores and Spike, with identical traces" in {
    val expected: Seq[(Path, Long)] =
      elves("build/programs").map(_ -> 0L) ++
        elves("build/programs/selftest").map(_ -> 7L) ++
        elves("build/riscv-tests").filterNot(p => Excluded.contains(name(p))).map(_ -> 0L)
    assert(expected.size > 50, "riscv-tests missing")

    val results: Map[CoreKind, Seq[RunResult]] = CoreKind.all.map { kind =>
      kind -> {
        var out = Seq.empty[RunResult]
        simulate(new Soc(MemBytes, kind)) { dut =>
          val runner = new SocRunner(dut, MemBytes)
          out = expected.map { case (path, _) =>
            runner.run(Elf.load(path), MaxCycles, trace = true)
          }
        }
        out
      }
    }.toMap

    val single = results(CoreKind.SingleCycle)
    val piped = results(CoreKind.Pipelined)
    val failures = Seq.newBuilder[String]
    for ((((path, code), s), p) <- expected.zip(single).zip(piped)) {
      val n = name(path)
      info(f"$n%-26s exit ${p.code}  cycles: single ${s.cycles}%5d  pipelined ${p.cycles}%5d")
      if (s.code != code) failures += s"$n: single-cycle exit ${s.code}, expected $code"
      if (p.code != code) failures += s"$n: pipelined exit ${p.code}, expected $code"
      val sp = spike(path)
      if (sp != code) failures += s"$n: spike exit $sp, expected $code"
      val diverge = s.trace.zipAll(p.trace, null, null).indexWhere { case (a, b) => a != b }
      if (diverge >= 0)
        failures += s"$n: traces differ at retirement $diverge\n  single:    " +
          s"${s.trace.lift(diverge)}\n  pipelined: ${p.trace.lift(diverge)}"
    }
    val all = failures.result()
    assert(all.isEmpty, all.mkString("\n", "\n", ""))
  }
}
