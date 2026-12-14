package presage.core

import java.nio.file.{Files, Path, Paths}
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Commit, Coverage, Elf, RandomProgram, SocRunner, Toolchain}

/** Random programs run on both cores and on Spike; every retirement must match Spike's.
  *
  * Seeds come from DIFF_SEEDS ("first:count", default "0:40"). A failing seed's program is left in
  * build/random for reproduction.
  */
class DifferentialSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024
  private val Out = Paths.get("build/random")
  private val Base = SocRunner.Base

  private val seeds: Seq[Long] = {
    val Array(first, count) = sys.env.getOrElse("DIFF_SEEDS", "0:40").split(":").map(_.toLong)
    first until first + count
  }

  private def build(seed: Long): Path = {
    Files.createDirectories(Out)
    val src = Out.resolve(s"seed$seed.S")
    val elf = Out.resolve(s"seed$seed.elf")
    Files.writeString(src, RandomProgram(seed))
    assert(Toolchain.assemble(src, elf), s"seed $seed does not assemble")
    elf
  }

  "random programs retire identically on both cores and Spike" in {
    val programs = seeds.map { s =>
      val elf = build(s)
      val e = Elf.load(elf)
      (s, elf, e, Toolchain.spikeCommits(elf, e.symbols("tohost"), Base, CoreConfig()))
    }
    val failures = Seq.newBuilder[String]
    val coverage = new Coverage
    for (kind <- CoreKind.all) {
      simulate(new Soc(MemBytes, kind)) { dut =>
        val runner = new SocRunner(dut, MemBytes)
        for ((seed, path, elf, expected) <- programs) {
          val trace = runner.run(elf, 100000L, trace = true).trace
          if (kind == CoreKind.Pipelined) coverage.add(trace)
          val got = trace.map(Commit.fromRvfi)
          val i = got.zipAll(expected, null, null).indexWhere { case (a, b) => a != b }
          if (i >= 0)
            failures += s"$kind seed $seed ($path): retirement $i\n  core:  ${got.lift(i)}\n" +
              s"  spike: ${expected.lift(i)}"
          else if (kind == CoreKind.Pipelined) info(s"seed $seed: ${got.size} retirements match")
        }
      }
    }
    val all = failures.result()
    assert(all.isEmpty, all.take(10).mkString("\n", "\n", ""))

    Files.writeString(Out.resolve("coverage.txt"), coverage.report + "\n")
    assert(coverage.missing.isEmpty, s"coverage bins never hit: ${coverage.missing.mkString(", ")}")
    info(
      s"all ${coverage.bins.size} coverage bins hit; counts in ${Out.resolve("coverage.txt")}"
    )
  }
}
