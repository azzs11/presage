package presage.core

import java.nio.file.{Files, Path, Paths}
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Elf, SocRunner}

/** Cycles per inference of the benchmark (bench/infer.cc), built by bench/run.sh into
  * build/bench/elf/<isa>-<kernel>-<rounding>.elf.
  *
  * Each program runs on both cores, built with the extensions its name says (m for rv32im, Xrq for
  * the xrq kernel). It must exit 0: every output byte equal to TensorFlow Lite Micro's reference.
  * The cycles of each image are counted between the program's stores to bench_marker. Results go to
  * build/bench/cycles.csv. Cancelled when the programs have not been built.
  *
  * A program that uses M or Xrq also runs with the iterative multiply/divide unit, once for each N
  * in BENCH_UNITS (default "1 2 4 8 16 32"): N multiplier bits and 1 quotient bit per cycle, unit
  * "iN" in the results; "comb" is the combinational unit.
  *
  * The same for MLPerf Tiny's anomaly-detection model (bench/ad.py), built into build/bench/elf-ad,
  * in 512 KiB of memory, with the units in BENCH_AD_UNITS (default "8"); results in
  * build/bench/ad-cycles.csv.
  */
class BenchSpec extends AnyFreeSpec with ChiselSim {
  private def units(variable: String, default: String): Seq[Int] =
    sys.env
      .getOrElse(variable, default)
      .split("\\s+")
      .filter(_.nonEmpty)
      .map(_.toInt)
      .toSeq

  private def programs(dir: Path): Seq[Path] =
    if (!Files.isDirectory(dir)) Nil
    else
      Files.list(dir).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)

  /** Runs every program in `dir` on both cores and each unit, checks it exits 0, and writes the
    * cycles of each input between the bench_marker stores to `csv`.
    */
  private def sweep(dir: Path, memBytes: Int, unitBits: Seq[Int], csv: Path, maxCycles: Long) = {
    assume(programs(dir).nonEmpty, s"no benchmark programs in $dir: run bench/run.sh")
    val rows = ArrayBuffer("core,isa,kernel,rounding,unit,image,cycles")
    val failures = ArrayBuffer.empty[String]
    val runs = for {
      p <- programs(dir)
      Array(isa, kernel, rounding) = p.getFileName.toString.stripSuffix(".elf").split("-")
      base = CoreConfig(m = isa == "rv32im", xrq = kernel == "xrq")
      unit <- "comb" +: (if (base.m || base.xrq) unitBits.map(n => s"i$n") else Nil)
      kind <- CoreKind.all
    } yield {
      val cfg =
        if (unit == "comb") base else base.copy(iterative = Some(IterParams(unit.tail.toInt, 1)))
      (p, isa, kernel, rounding, unit, cfg, kind)
    }
    for ((p, isa, kernel, rounding, unit, cfg, kind) <- runs) {
      val name = s"${p.getFileName.toString.stripSuffix(".elf")} ($unit)"
      val elf = Elf.load(p)
      val marker =
        elf.symbols.getOrElse("bench_marker", sys.error(s"$name has no bench_marker symbol"))
      simulate(new Soc(memBytes, kind, cfg)) { dut =>
        val runner = new SocRunner(dut, memBytes)
        var open = Option.empty[(Long, Long)] // (image, start cycle)
        // The simulator runs freely between stores (SocRunner.runStores, checked equal to the
        // cycle-by-cycle runner in SocRunnerSpec).
        val onStore: (Long, Long, Long) => Unit = (cycle, addr, v) =>
          if (addr == marker) {
            open match {
              case Some((image, start)) if v == 0 =>
                rows += s"$kind,$isa,$kernel,$rounding,$unit,$image,${cycle - start}"
                open = None
              case None if v != 0 => open = Some((v, cycle))
              case other          => failures += s"$kind $name: marker $v while open $other"
            }
          }
        val result = runner.runStores(elf, maxCycles, onStore)
        if (result.code != 0) failures += s"$kind $name: exit ${result.code}"
        info(s"$kind $name: exit ${result.code}, ${result.cycles} cycles in all")
        println(s"$kind $name: exit ${result.code}, ${result.cycles} cycles in all")
      }
    }
    Files.writeString(csv, rows.mkString("", "\n", "\n"))
    assert(failures.isEmpty, failures.mkString("\n", "\n", ""))
  }

  "every benchmark program gives TFLM's outputs; cycles per image are recorded" in {
    sweep(
      Paths.get("build/bench/elf"),
      64 * 1024,
      units("BENCH_UNITS", "1 2 4 8 16 32"),
      Paths.get("build/bench/cycles.csv"),
      50000000L
    )
  }

  "MLPerf Tiny AD01 gives TFLM's outputs; cycles per window are recorded" in {
    sweep(
      Paths.get("build/bench/elf-ad"),
      512 * 1024,
      units("BENCH_AD_UNITS", "8"),
      Paths.get("build/bench/ad-cycles.csv"),
      400000000L
    )
  }
}
