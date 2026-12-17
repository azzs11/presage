package presage.sim

import java.lang.ProcessBuilder.Redirect
import java.nio.file.{Files, Path, Paths}
import presage.core.CoreConfig

/** Assembler and Spike invocations shared by the tests. */
object Toolchain {
  val SpikeXrq: Path = Paths.get("build/spike-xrq/libxrq.so")

  private def onPath(tool: String): Boolean =
    sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).exists { d =>
      d.nonEmpty && Files.isExecutable(Paths.get(d, tool))
    }

  val cross: String = if (onPath("riscv64-elf-gcc")) "riscv64-elf-" else "riscv64-unknown-elf-"

  /** Runs a command with no input, standard output discarded and errors shown; returns its exit
    * code.
    */
  def run(cmd: Seq[String]): Int = {
    val pb = new java.lang.ProcessBuilder(cmd: _*)
    pb.redirectInput(Redirect.from(new java.io.File("/dev/null")))
    pb.redirectOutput(Redirect.DISCARD).redirectError(Redirect.INHERIT)
    pb.start().waitFor()
  }

  /** Builds the test programs once per test run; suites run in parallel and share build/. */
  lazy val programs: Int = synchronized(run(Seq("make", "-s", "-C", "programs")))

  /** Builds the riscv-tests once per test run (the script updates a git checkout, which two suites
    * must not do at once).
    */
  lazy val riscvTests: Int = synchronized(run(Seq("scripts/build-riscv-tests.sh")))

  /** The -march of a configuration. Xrq needs nothing: programs use .insn. */
  def march(cfg: CoreConfig): String = if (cfg.m) "rv32im_zicsr" else "rv32i_zicsr"

  def assemble(src: Path, elf: Path, cfg: CoreConfig = CoreConfig()): Boolean =
    run(
      Seq(
        s"${cross}gcc",
        s"-march=${march(cfg)}",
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
    ) == 0

  /** Builds the Xrq Spike extension. */
  def buildSpikeXrq(): Boolean = run(Seq("spike-xrq/build.sh")) == 0

  def spikeArgs(cfg: CoreConfig): Seq[String] =
    if (cfg.xrq) Seq(s"--isa=${march(cfg)}_xrq", s"--extlib=$SpikeXrq")
    else Seq(s"--isa=${march(cfg)}")

  /** Spike's exit code for a program. */
  def spikeExit(elf: Path, cfg: CoreConfig): Int = {
    val pb = new java.lang.ProcessBuilder((Seq("spike") ++ spikeArgs(cfg) :+ elf.toString): _*)
    pb.redirectInput(Redirect.from(new java.io.File("/dev/null")))
    pb.redirectOutput(Redirect.DISCARD).redirectError(Redirect.DISCARD)
    pb.start().waitFor()
  }

  /** Spike's retirements from `base` up to and including the store to tohost. The commit log is
    * kept next to the program.
    */
  def spikeCommits(elf: Path, tohost: Long, base: Long, cfg: CoreConfig): Vector[Commit] = {
    val log = Paths.get(elf.toString.stripSuffix(".elf") + ".spike.log")
    val cmd = (Seq("spike") ++ spikeArgs(cfg) ++ Seq("-l", "--log-commits", elf.toString))
    val pb = new java.lang.ProcessBuilder(cmd: _*)
    pb.redirectInput(Redirect.from(new java.io.File("/dev/null")))
    pb.redirectError(log.toFile).redirectOutput(Redirect.DISCARD)
    assert(pb.start().waitFor() == 0, s"spike failed on $elf")
    val all = Commit.fromSpikeLog(log, base)
    val end = all.indexWhere(c => c.store.exists { case (a, d, _) => a == tohost && d != 0 })
    assert(end >= 0, s"spike never wrote tohost for $elf")
    all.take(end + 1)
  }
}
