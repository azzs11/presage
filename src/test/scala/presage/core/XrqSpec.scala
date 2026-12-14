package presage.core

import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Commit, Coverage, Elf, RandomProgram, SocRunner, Toolchain}

/** The cores built with Xrq, against Spike with the Xrq extension.
  *
  *   - The Xrq test programs (programs/xrq) and random programs that mix Xrq instructions, rqshift
  *     accesses and edge values into RV32I: every retirement must match Spike's on both cores.
  *   - Every RV32I test program still passes on the Xrq cores.
  *   - Coverage must hit every RV32I and Xrq bin.
  *
  * Random seeds come from XRQ_SEEDS ("first:count", default "1000:40").
  */
class XrqSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024
  private val Out = Paths.get("build/random-xrq")
  private val Base = SocRunner.Base
  private val Cfg = CoreConfig(xrq = true)

  private val seeds: Seq[Long] = {
    val Array(first, count) = sys.env.getOrElse("XRQ_SEEDS", "1000:40").split(":").map(_.toLong)
    first until first + count
  }

  private def elves(dir: String): Seq[Path] = {
    val d = Paths.get(dir)
    if (!Files.isDirectory(d)) Seq.empty
    else Files.list(d).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)
  }

  private def random(seed: Long): Path = {
    Files.createDirectories(Out)
    val src = Out.resolve(s"seed$seed.S")
    val elf = Out.resolve(s"seed$seed.elf")
    Files.writeString(src, RandomProgram(seed, xrq = true))
    assert(Toolchain.assemble(src, elf), s"seed $seed does not assemble")
    elf
  }

  "the Spike extension and the programs build" in {
    assert(Toolchain.buildSpikeXrq(), "spike-xrq/build.sh failed")
    assert(Toolchain.run(Seq("make", "-s", "-C", "programs")) == 0)
  }

  "Xrq programs retire identically on both cores and Spike" in {
    val programs: Seq[(String, Path)] =
      elves("build/programs/xrq").map(p => p.getFileName.toString -> p) ++
        seeds.map(s => s"seed $s" -> random(s))
    assert(programs.exists(_._1.endsWith(".elf")), "no Xrq test programs")
    val expected = programs.map { case (label, path) =>
      val elf = Elf.load(path)
      (label, path, elf, Toolchain.spikeCommits(path, elf.symbols("tohost"), Base, xrq = true))
    }

    val failures = Seq.newBuilder[String]
    val coverage = new Coverage(xrq = true)
    for (kind <- CoreKind.all) {
      simulate(new Soc(MemBytes, kind, Cfg)) { dut =>
        val runner = new SocRunner(dut, MemBytes)
        for ((label, path, elf, want) <- expected) {
          val result = runner.run(elf, 200000L, trace = true)
          if (kind == CoreKind.Pipelined) coverage.add(result.trace)
          if (result.code != 0 && label.endsWith(".elf"))
            failures += s"$kind $label: exit ${result.code}"
          val got = result.trace.map(Commit.fromRvfi)
          val i = got.zipAll(want, null, null).indexWhere { case (a, b) => a != b }
          if (i >= 0)
            failures += s"$kind $label ($path): retirement $i\n  core:  ${got.lift(i)}\n" +
              s"  spike: ${want.lift(i)}"
          else if (kind == CoreKind.Pipelined) info(s"$label: ${got.size} retirements match")
        }
      }
    }
    val all = failures.result()
    assert(all.isEmpty, all.take(10).mkString("\n", "\n", ""))

    Files.writeString(Out.resolve("coverage.txt"), coverage.report + "\n")
    assert(coverage.missing.isEmpty, s"coverage bins never hit: ${coverage.missing.mkString(", ")}")
    info(s"all ${coverage.bins.size} coverage bins hit; counts in ${Out.resolve("coverage.txt")}")
  }

  /** RV32I programs that test what Xrq changes, and so must differ on an Xrq core. */
  private val NotForXrq = Map(
    "trap.elf" -> "checks that the custom-0 opcode and CSR 0x7c0 are illegal, as on plain RV32I"
  )

  "RV32I programs still pass on the Xrq cores" in {
    val programs =
      elves("build/programs").filterNot(p => NotForXrq.contains(p.getFileName.toString))
    assert(programs.nonEmpty)
    val failures = Seq.newBuilder[String]
    for (kind <- CoreKind.all) {
      simulate(new Soc(MemBytes, kind, Cfg)) { dut =>
        val runner = new SocRunner(dut, MemBytes)
        for (p <- programs) {
          val code = runner.run(Elf.load(p), 200000L).code
          if (code != 0) failures += s"$kind ${p.getFileName}: exit $code"
        }
      }
    }
    val all = failures.result()
    assert(all.isEmpty, all.mkString("\n", "\n", ""))
  }
}
