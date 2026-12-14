package presage.sim

import java.lang.ProcessBuilder.Redirect
import java.nio.file.{Files, Path, Paths}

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

  def assemble(src: Path, elf: Path): Boolean =
    run(
      Seq(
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
    ) == 0

  /** Builds the Xrq Spike extension. */
  def buildSpikeXrq(): Boolean = run(Seq("spike-xrq/build.sh")) == 0

  def spikeArgs(xrq: Boolean): Seq[String] =
    if (xrq) Seq("--isa=rv32i_zicsr_xrq", s"--extlib=$SpikeXrq") else Seq("--isa=rv32i_zicsr")

  /** Spike's exit code for a program. */
  def spikeExit(elf: Path, xrq: Boolean): Int = {
    val pb = new java.lang.ProcessBuilder((Seq("spike") ++ spikeArgs(xrq) :+ elf.toString): _*)
    pb.redirectInput(Redirect.from(new java.io.File("/dev/null")))
    pb.redirectOutput(Redirect.DISCARD).redirectError(Redirect.DISCARD)
    pb.start().waitFor()
  }

  /** Spike's retirements from `base` up to and including the store to tohost. The commit log is
    * kept next to the program.
    */
  def spikeCommits(elf: Path, tohost: Long, base: Long, xrq: Boolean): Vector[Commit] = {
    val log = Paths.get(elf.toString.stripSuffix(".elf") + ".spike.log")
    val cmd = (Seq("spike") ++ spikeArgs(xrq) ++ Seq("-l", "--log-commits", elf.toString))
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
