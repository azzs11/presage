package presage.sim

import java.nio.file.{Files, Path, Paths}
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.core.{CoreConfig, CoreKind, IterParams, Soc}

/** `SocRunner.runStores`, which lets the simulator run freely between stores, sees exactly what
  * `SocRunner.run` sees cycle by cycle: the same exit code, cycle count, and stores (cycle,
  * address, data), for the test programs and riscv-tests on both cores, with and without the
  * iterative multiply/divide unit.
  */
class SocRunnerSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024

  private def elves(dir: String): Seq[Path] = {
    val d = Paths.get(dir)
    if (!Files.isDirectory(d)) Seq.empty
    else Files.list(d).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)
  }

  "runStores gives run's exit code, cycles and stores" in {
    assert(Toolchain.programs == 0)
    assert(Toolchain.riscvTests == 0)
    val programs = elves("build/programs") ++ elves("build/riscv-tests").take(12)
    assert(programs.size > 12)
    val configs = Seq(
      CoreConfig(),
      CoreConfig(m = true, xrq = true, iterative = Some(IterParams(4, 1)))
    )
    for (cfg <- configs; kind <- CoreKind.all) {
      simulate(new Soc(MemBytes, kind, cfg)) { dut =>
        val runner = new SocRunner(dut, MemBytes)
        for (p <- programs) {
          val elf = Elf.load(p)
          val slow = ArrayBuffer.empty[(Long, Long, Long)]
          val a = runner.run(
            elf,
            200000L,
            onCycle = c => {
              val st = dut.io.store
              if (st.valid.peekBoolean())
                slow += ((
                  c,
                  st.bits.addr.peekValue().asBigInt.toLong,
                  st.bits.data.peekValue().asBigInt.toLong
                ))
            }
          )
          val fast = ArrayBuffer.empty[(Long, Long, Long)]
          val b = runner.runStores(elf, 200000L, (c, addr, data) => fast += ((c, addr, data)))
          val what = s"$kind $cfg ${p.getFileName}"
          assert(a.code == b.code && a.cycles == b.cycles, s"$what: run $a, runStores $b")
          assert(slow == fast, s"$what: stores differ")
        }
      }
    }
  }
}
