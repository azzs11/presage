package presage.core

import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Commit, Coverage, Elf, RandomProgram, SocRunner, Toolchain}

/** The cores built with M, with Xrq and with both, with the combinational and the iterative
  * multiply/divide unit, against Spike with the same extensions.
  *
  * For each configuration:
  *   - Directed programs (riscv-tests rv32um for M, programs/xrq for Xrq) must pass on both cores
  *     and on Spike.
  *   - The Xrq programs and random programs that mix the extension's instructions and edge operands
  *     into RV32I: every retirement must match Spike's on both cores. (riscv-tests are compared by
  *     exit code only, as in ProgramSpec: their setup writes satp, which this machine-mode core
  *     traps on and Spike accepts.)
  *   - Every RV32I test program still passes.
  *   - Coverage must hit every RV32I and extension bin.
  *
  * Random seeds come from EXT_SEEDS ("first:count", default "1000:40"), for each configuration.
  */
class ExtensionSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024
  private val Base = SocRunner.Base

  private val Configs = Seq(
    "m" -> CoreConfig(m = true),
    "xrq" -> CoreConfig(xrq = true),
    "m-xrq" -> CoreConfig(m = true, xrq = true),
    // The iterative multiply/divide unit at its slowest, a middle and its fastest setting
    "m-iter1" -> CoreConfig(m = true, iterative = Some(IterParams(1, 1))),
    "xrq-iter4" -> CoreConfig(xrq = true, iterative = Some(IterParams(4, 4))),
    "m-xrq-iter8" -> CoreConfig(m = true, xrq = true, iterative = Some(IterParams(8, 2))),
    "m-xrq-iter32" -> CoreConfig(m = true, xrq = true, iterative = Some(IterParams(32, 32)))
  )

  private val seeds: Seq[Long] = {
    val Array(first, count) = sys.env.getOrElse("EXT_SEEDS", "1000:40").split(":").map(_.toLong)
    first until first + count
  }

  private def elves(dir: String): Seq[Path] = {
    val d = Paths.get(dir)
    if (!Files.isDirectory(d)) Seq.empty
    else Files.list(d).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)
  }

  private def random(label: String, cfg: CoreConfig, seed: Long): Path = {
    val out = Paths.get(s"build/random-$label")
    Files.createDirectories(out)
    val src = out.resolve(s"seed$seed.S")
    val elf = out.resolve(s"seed$seed.elf")
    Files.writeString(src, RandomProgram(seed, cfg = cfg))
    assert(Toolchain.assemble(src, elf, cfg), s"$label seed $seed does not assemble")
    elf
  }

  /** RV32I programs that test what an extension changes, and so must differ on its cores. */
  private def notFor(cfg: CoreConfig): Map[String, String] =
    if (cfg.xrq)
      Map("trap.elf" -> "checks that the custom-0 opcode and CSR 0x7c0 are illegal, as on RV32I")
    else Map.empty

  "the Spike extension, the programs and riscv-tests build" in {
    assert(Toolchain.buildSpikeXrq(), "spike-xrq/build.sh failed")
    assert(Toolchain.run(Seq("make", "-s", "-C", "programs")) == 0)
    assert(Toolchain.run(Seq("scripts/build-riscv-tests.sh")) == 0)
  }

  for ((label, cfg) <- Configs) {
    s"$label: directed and random programs retire identically on both cores and Spike" in {
      val directed =
        (if (cfg.m) elves("build/riscv-tests-m") else Nil) ++
          (if (cfg.xrq) elves("build/programs/xrq") else Nil)
      assert(directed.nonEmpty, s"no directed $label programs")
      val programs: Seq[(String, Path)] =
        directed.map(p => p.getFileName.toString -> p) ++
          seeds.map(s => s"seed $s" -> random(label, cfg, s))
      val riscvTests = (name: String) => name.startsWith("rv32")
      val expected = programs.map { case (name, path) =>
        val elf = Elf.load(path)
        val want =
          if (riscvTests(name)) None
          else Some(Toolchain.spikeCommits(path, elf.symbols("tohost"), Base, cfg))
        (name, path, elf, want)
      }
      val failures = Seq.newBuilder[String]
      for ((name, path) <- programs if riscvTests(name)) {
        val code = Toolchain.spikeExit(path, cfg)
        if (code != 0) failures += s"spike $name: exit $code"
      }
      val coverage = new Coverage(cfg)
      for (kind <- CoreKind.all) {
        simulate(new Soc(MemBytes, kind, cfg)) { dut =>
          val runner = new SocRunner(dut, MemBytes)
          for ((name, path, elf, want) <- expected) {
            val result = runner.run(elf, 200000L, trace = true)
            if (kind == CoreKind.Pipelined) coverage.add(result.trace)
            if (result.code != 0 && name.endsWith(".elf"))
              failures += s"$kind $name: exit ${result.code}"
            for (want <- want) {
              val got = result.trace.map(Commit.fromRvfi)
              val i = got.zipAll(want, null, null).indexWhere { case (a, b) => a != b }
              if (i >= 0)
                failures += s"$kind $name ($path): retirement $i\n  core:  ${got.lift(i)}\n" +
                  s"  spike: ${want.lift(i)}"
            }
          }
        }
      }
      val all = failures.result()
      assert(all.isEmpty, all.take(10).mkString("\n", "\n", ""))
      info(s"${programs.size} programs match Spike on both cores")

      val report = Paths.get(s"build/random-$label/coverage.txt")
      Files.writeString(report, coverage.report + "\n")
      assert(
        coverage.missing.isEmpty,
        s"coverage bins never hit: ${coverage.missing.mkString(", ")}"
      )
      info(s"all ${coverage.bins.size} coverage bins hit; counts in $report")
    }

    s"$label: RV32I programs still pass" in {
      val skip = notFor(cfg)
      val programs = elves("build/programs").filterNot(p => skip.contains(p.getFileName.toString))
      assert(programs.nonEmpty)
      val failures = Seq.newBuilder[String]
      for (kind <- CoreKind.all) {
        simulate(new Soc(MemBytes, kind, cfg)) { dut =>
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
}
