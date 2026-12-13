package presage.core

import java.nio.file.{Files, Path, Paths}
import scala.sys.process._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Commit, Coverage, Elf, RandomProgram, SocRunner}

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

  private val cross =
    if (Seq("sh", "-c", "command -v riscv64-elf-gcc").!(ProcessLogger(_ => ())) == 0) "riscv64-elf-"
    else "riscv64-unknown-elf-"

  private def build(seed: Long): Path = {
    Files.createDirectories(Out)
    val src = Out.resolve(s"seed$seed.S")
    val elf = Out.resolve(s"seed$seed.elf")
    Files.writeString(src, RandomProgram(seed))
    val cmd = Seq(
      s"${cross}gcc",
      "-march=rv32i_zicsr",
      "-mabi=ilp32",
      "-nostdlib",
      "-nostartfiles",
      "-static",
      "-Iprograms/common",
      "-Tprograms/common/link.ld",
      "-Wl,--no-warn-rwx-segments",
      src.toString,
      "-o",
      elf.toString
    )
    assert(cmd.! == 0, s"seed $seed does not assemble")
    elf
  }

  /** Spike's retirements, up to and including the store to tohost. */
  private def spike(elf: Path, tohost: Long): Vector[Commit] = {
    val log = Paths.get(elf.toString.stripSuffix(".elf") + ".spike.log")
    val pb = new java.lang.ProcessBuilder(
      "spike",
      "--isa=rv32i_zicsr",
      "-l",
      "--log-commits",
      elf.toString
    )
    pb.redirectError(log.toFile).redirectOutput(java.lang.ProcessBuilder.Redirect.DISCARD)
    assert(pb.start().waitFor() == 0, s"spike failed on $elf")
    val all = Commit.fromSpikeLog(log, Base)
    val end = all.indexWhere(c => c.store.exists { case (a, d, _) => a == tohost && d != 0 })
    assert(end >= 0, "spike never wrote tohost")
    all.take(end + 1)
  }

  "random programs retire identically on both cores and Spike" in {
    val programs = seeds.map { s =>
      val elf = build(s)
      val e = Elf.load(elf)
      (s, elf, e, spike(elf, e.symbols("tohost")))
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
      s"all ${Coverage.AllBins.size} coverage bins hit; counts in ${Out.resolve("coverage.txt")}"
    )
  }
}
