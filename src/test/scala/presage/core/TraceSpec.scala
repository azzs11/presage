package presage.core

import java.nio.file.{Files, Path, Paths}
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec
import presage.sim.{Elf, PipeCycle, PipeTraceFile, SocRunner, Toolchain}

/** The pipelined core's trace port (CoreConfig.trace), which feeds the web view in web/.
  *
  * Every test program runs on the pipelined core with the port, and the trace must agree with RVFI
  * and with how the pipeline moves instructions:
  *   - WB holds an instruction exactly when RVFI retires one, and it is that instruction.
  *   - Each retired instruction was in MEM the cycle before, in EX the cycle before that, and in ID
  *     and IF before then, with the same instruction word.
  *   - A stall without a redirect holds IF and ID.
  *   - The core with the port retires exactly what the core without it retires.
  *
  * Each program's trace is written to build/web/traces, with an index, for scripts/web-traces.sh.
  */
class TraceSpec extends AnyFreeSpec with ChiselSim {
  private val MemBytes = 64 * 1024
  private val Out = Paths.get("build/web/traces")
  private val MaxCycles = 200000L

  private def elves(dir: String): Seq[Path] = {
    val d = Paths.get(dir)
    if (!Files.isDirectory(d)) Seq.empty
    else Files.list(d).iterator.asScala.filter(_.toString.endsWith(".elf")).toSeq.sortBy(_.toString)
  }

  private def name(p: Path): String = p.getFileName.toString.stripSuffix(".elf")

  /** Runs each program with the trace port; returns its cycles up to the retirement of the tohost
    * store, and the RVFI retirements.
    */
  private def traced(cfg: CoreConfig, programs: Seq[Path]) = {
    val results = ArrayBuffer.empty[(Path, Vector[PipeCycle], presage.sim.RunResult)]
    simulate(new Soc(MemBytes, CoreKind.Pipelined, cfg.copy(trace = true))) { dut =>
      val runner = new SocRunner(dut, MemBytes)
      val t = dut.io.trace.get
      def u(d: chisel3.UInt): Long = d.peekValue().asBigInt.toLong
      for (p <- programs) {
        val cycles = ArrayBuffer.empty[PipeCycle]
        val sample = (_: Long) => {
          val stages = Vector(t.fetch, t.decode, t.execute, t.memory, t.writeback).map { s =>
            Option.when(s.valid.peekBoolean())((u(s.pc), u(s.inst)))
          }
          val flags = (if (t.stall.peekBoolean()) 1 else 0) |
            (if (t.exRedirect.peekBoolean()) 2 else 0) |
            (if (t.memRedirect.peekBoolean()) 4 else 0) |
            (if (t.trap.peekBoolean()) 8 else 0) |
            (u(t.fwdRs1).toInt << 4) | (u(t.fwdRs2).toInt << 6)
          cycles += PipeCycle(stages, flags)
          ()
        }
        val result = runner.run(Elf.load(p), MaxCycles, trace = true, onCycle = sample)
        assert(result.code == 0, s"${name(p)}: exit ${result.code}")
        results += ((p, cycles.take(result.trace.last.cycle.toInt).toVector, result))
      }
    }
    results.toSeq
  }

  private def plain(cfg: CoreConfig, programs: Seq[Path]) = {
    val traces = ArrayBuffer.empty[Vector[presage.sim.Retire]]
    simulate(new Soc(MemBytes, CoreKind.Pipelined, cfg)) { dut =>
      val runner = new SocRunner(dut, MemBytes)
      for (p <- programs) traces += runner.run(Elf.load(p), MaxCycles, trace = true).trace
    }
    traces.toSeq
  }

  /** Every way the trace can disagree with RVFI or the pipeline, as messages. */
  private def check(prog: String, cycles: Vector[PipeCycle], retired: Seq[presage.sim.Retire]) = {
    val errs = ArrayBuffer.empty[String]
    val byCycle = retired.map(r => (r.cycle - 1).toInt -> r).toMap
    def at(i: Int, s: Int) = if (i >= 0 && i < cycles.length) cycles(i).stages(s) else None
    for (i <- cycles.indices) {
      (at(i, 4), byCycle.get(i)) match {
        case (Some((pc, w)), Some(r)) if pc == r.pc && w == r.insn =>
        case (None, None)                                          =>
        case (wb, r) => errs += f"$prog cycle ${i + 1}: WB $wb, RVFI ${r.map(_.pc)}"
      }
      if (
        cycles(i).stall && !cycles(i).exRedirect && !cycles(i).memRedirect && i + 1 < cycles.length
      )
        for (s <- 0 to 1 if at(i, s).isDefined && at(i + 1, s) != at(i, s))
          errs += s"$prog cycle ${i + 1}: stage $s not held by the stall"
    }
    for ((i, r) <- byCycle.toSeq.sortBy(_._1)) {
      val me = Some((r.pc, r.insn))
      if (at(i - 1, 3) != me)
        errs += f"$prog: ${r.pc}%08x retired at ${i + 1} was not in MEM before"
      if (at(i - 2, 2) != me) errs += f"$prog: ${r.pc}%08x retired at ${i + 1} was not in EX before"
      val id = (i - 3 to 0 by -1).find(j => at(j, 1) == me)
      val fetched = id.flatMap(d => (d - 1 to 0 by -1).find(j => at(j, 0) == me))
      if (fetched.isEmpty)
        errs += f"$prog: ${r.pc}%08x retired at ${i + 1} never went through IF, ID"
    }
    errs.toSeq
  }

  "programs build" in {
    assert(Toolchain.run(Seq("make", "-s", "-C", "programs")) == 0)
  }

  "the trace agrees with RVFI and the pipeline, and the traces are written" in {
    val groups = Seq(
      (CoreConfig(), elves("build/programs"), "RV32I"),
      (CoreConfig(xrq = true), elves("build/programs/xrq"), "Xrq")
    )
    val source = PipeTraceFile.source()
    val index = ArrayBuffer.empty[(String, String)]
    val errs = ArrayBuffer.empty[String]
    for ((cfg, programs, label) <- groups) {
      assert(programs.nonEmpty, s"no $label programs")
      val runs = traced(cfg, programs)
      val reference = plain(cfg, programs)
      for (((p, cycles, result), ref) <- runs.zip(reference)) {
        errs ++= check(name(p), cycles, result.trace)
        if (result.trace != ref) errs += s"${name(p)}: the traced core retires differently"
        val writes = result.trace.collect {
          case r if r.rdAddr != 0 => (r.cycle - 1).toInt -> (r.rdAddr, r.rdWdata)
        }.toMap
        val file = s"${name(p)}.json"
        assert(!index.exists(_._1 == file), s"two programs named ${name(p)}")
        PipeTraceFile.write(
          Out.resolve(file),
          name(p),
          cfg.xrq,
          cycles,
          writes,
          PipeTraceFile.disassemble(p),
          source
        )
        index += file -> s"${name(p)} ($label, ${cycles.length} cycles)"
      }
    }
    PipeTraceFile.writeIndex(Out, index.toSeq)
    assert(errs.isEmpty, errs.take(20).mkString("\n", "\n", ""))
  }
}
