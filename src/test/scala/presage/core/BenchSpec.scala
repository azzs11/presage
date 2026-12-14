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
  */
class BenchSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024
  private val Dir = Paths.get("build/bench/elf")

  private def programs: Seq[Path] =
    if (!Files.isDirectory(Dir)) Nil
    else
      Files.list(Dir).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)

  "every benchmark program gives TFLM's outputs; cycles per image are recorded" in {
    assume(programs.nonEmpty, s"no benchmark programs in $Dir: run bench/run.sh")
    val rows = ArrayBuffer("core,isa,kernel,rounding,image,cycles")
    val failures = ArrayBuffer.empty[String]
    for (p <- programs; kind <- CoreKind.all) {
      val name = p.getFileName.toString.stripSuffix(".elf")
      val Array(isa, kernel, rounding) = name.split("-")
      val cfg = CoreConfig(m = isa == "rv32im", xrq = kernel == "xrq")
      val elf = Elf.load(p)
      val marker =
        elf.symbols.getOrElse("bench_marker", sys.error(s"$name has no bench_marker symbol"))
      simulate(new Soc(MemBytes, kind, cfg)) { dut =>
        val runner = new SocRunner(dut, MemBytes)
        var open = Option.empty[(Long, Long)] // (image, start cycle)
        val sample = (cycle: Long) => {
          val st = dut.io.store
          if (st.valid.peekBoolean() && st.bits.addr.peekValue().asBigInt.toLong == marker) {
            val v = st.bits.data.peekValue().asBigInt.toLong
            open match {
              case Some((image, start)) if v == 0 =>
                rows += s"$kind,$isa,$kernel,$rounding,$image,${cycle - start}"
                open = None
              case None if v != 0 => open = Some((v, cycle))
              case other          => failures += s"$kind $name: marker $v while open $other"
            }
          }
          ()
        }
        val result = runner.run(elf, 50000000L, onCycle = sample)
        if (result.code != 0) failures += s"$kind $name: exit ${result.code}"
        info(s"$kind $name: exit ${result.code}, ${result.cycles} cycles in all")
      }
    }
    Files.writeString(Paths.get("build/bench/cycles.csv"), rows.mkString("", "\n", "\n"))
    assert(failures.isEmpty, failures.mkString("\n", "\n", ""))
  }
}
