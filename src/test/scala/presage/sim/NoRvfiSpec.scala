package presage.sim

import java.nio.file.{Files, Path, Paths}
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.core.{CoreConfig, CoreKind, IterParams, Soc}

/** A core built without the RVFI port (CoreConfig.rvfi off) runs the test programs and riscv-tests
  * exactly as the verified build does: the same exit code, cycle count and stores (cycle, address,
  * data), on both cores, with the combinational and the iterative units. scripts/rvfi-equiv.sh
  * proves the same for every input, on the bench place-and-route configurations.
  */
class NoRvfiSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024

  private def elves(dir: String): Seq[Path] = {
    val d = Paths.get(dir)
    if (!Files.isDirectory(d)) Seq.empty
    else Files.list(d).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)
  }

  private type Run = (Long, Long, Seq[(Long, Long, Long)])

  private def runAll(kind: CoreKind, cfg: CoreConfig, programs: Seq[Path]): Seq[Run] = {
    var out = Seq.empty[Run]
    simulate(new Soc(MemBytes, kind, cfg)) { dut =>
      val runner = new SocRunner(dut, MemBytes)
      out = programs.map { p =>
        val stores = ArrayBuffer.empty[(Long, Long, Long)]
        val r = runner.runStores(Elf.load(p), 200000L, (c, a, d) => stores += ((c, a, d)))
        (r.code, r.cycles, stores.toSeq)
      }
    }
    out
  }

  "the build without RVFI runs programs as the default build does" in {
    assert(Toolchain.programs == 0)
    assert(Toolchain.riscvTests == 0)
    val programs = elves("build/programs") ++ elves("build/riscv-tests").take(12)
    assert(programs.size > 12)
    val configs = Seq(
      CoreConfig(),
      CoreConfig(m = true, xrq = true),
      CoreConfig(m = true, xrq = true, iterative = Some(IterParams(8, 1)))
    )
    for (cfg <- configs; kind <- CoreKind.all) {
      val a = runAll(kind, cfg, programs)
      val b = runAll(kind, cfg.copy(rvfi = false), programs)
      for ((p, (x, y)) <- programs.zip(a.zip(b)))
        assert(x == y, s"$kind $cfg ${p.getFileName}: with RVFI $x, without ${y}")
    }
  }
}
