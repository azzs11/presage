package presage.sim

import java.lang.ProcessBuilder.Redirect
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters._

/** One cycle of the pipelined core's trace port: the pc and instruction word in each stage (IF, ID,
  * EX, MEM, WB; None for a bubble) and the control signals, packed as the web view reads them: bit
  * 0 stall, 1 EX redirect, 2 MEM redirect, 3 trap, 4-5 rs1 forwarding source, 6-7 rs2 (0 register
  * file, 1 EX/MEM, 2 MEM/WB).
  */
final case class PipeCycle(stages: Vector[Option[(Long, Long)]], flags: Int) {
  def stall: Boolean = (flags & 1) != 0
  def exRedirect: Boolean = (flags & 2) != 0
  def memRedirect: Boolean = (flags & 4) != 0
}

/** Writes pipeline traces in the web view's format, presage-pipe-trace/1 (described in
  * web/README.md).
  */
object PipeTraceFile {
  private val Abi = Vector(
    "zero",
    "ra",
    "sp",
    "gp",
    "tp",
    "t0",
    "t1",
    "t2",
    "s0",
    "s1",
    "a0",
    "a1",
    "a2",
    "a3",
    "a4",
    "a5",
    "a6",
    "a7",
    "s2",
    "s3",
    "s4",
    "s5",
    "s6",
    "s7",
    "s8",
    "s9",
    "s10",
    "s11",
    "t3",
    "t4",
    "t5",
    "t6"
  )
  private val XrqNames = Vector("rq.mulh", "rq.rshr", "rq.mulsr", "rq.clip")

  /** Standard output of a command run with no input; fails if it exits non-zero. */
  def capture(cmd: Seq[String]): String = {
    val out = Files.createTempFile("presage", ".out")
    try {
      val pb = new java.lang.ProcessBuilder(cmd: _*)
      pb.redirectInput(Redirect.from(new java.io.File("/dev/null")))
      pb.redirectOutput(out.toFile).redirectError(Redirect.INHERIT)
      val code = pb.start().waitFor()
      require(code == 0, s"${cmd.mkString(" ")} exited with $code")
      Files.readString(out)
    } finally Files.deleteIfExists(out)
  }

  /** The assembler text of every instruction in the program's code, by address, from objdump. Xrq
    * instructions, which objdump shows as .insn, get their names.
    */
  def disassemble(elf: Path): Map[Long, String] = {
    val Line = """^\s*([0-9a-f]+):\s+([0-9a-f]{8})\s+(.+)$""".r
    capture(Seq(s"${Toolchain.cross}objdump", "-d", elf.toString)).linesIterator.collect {
      case Line(addr, word, text) =>
        val w = java.lang.Long.parseLong(word, 16)
        val asm = xrqName(w).getOrElse(text.trim.replaceFirst("\t", " ").replace("\t", ""))
        java.lang.Long.parseLong(addr, 16) -> asm
    }.toMap
  }

  def xrqName(w: Long): Option[String] =
    Option.when((w & 0x7f) == 0x0b && (w >>> 25) == 0 && ((w >>> 12) & 7) < 4) {
      val r = (lo: Int) => Abi(((w >>> lo) & 31).toInt)
      s"${XrqNames(((w >>> 12) & 7).toInt)} ${r(7)},${r(15)},${r(20)}"
    }

  private def str(s: String): String =
    "\"" + s.flatMap {
      case '"'          => "\\\""
      case '\\'         => "\\\\"
      case c if c < ' ' => f"\\u${c.toInt}%04x"
      case c            => c.toString
    } + "\""

  /** The commit the simulator was built from, and whether the working tree differed from it. */
  def source(): (String, Boolean) = {
    val commit = capture(Seq("git", "rev-parse", "--short", "HEAD")).trim
    val dirty = capture(Seq("git", "status", "--porcelain", "--untracked-files=no")).trim.nonEmpty
    (commit, dirty)
  }

  /** Writes one trace. `writes` gives, by cycle index, the register WB writes (rd, value). */
  def write(
      out: Path,
      program: String,
      xrq: Boolean,
      cycles: Seq[PipeCycle],
      writes: Map[Int, (Int, Long)],
      asm: Map[Long, String],
      source: (String, Boolean)
  ): Unit = {
    val words = scala.collection.mutable.LinkedHashMap.empty[Long, Long]
    for (c <- cycles; (pc, w) <- c.stages.flatten) {
      val seen = words.getOrElseUpdate(pc, w)
      require(seen == w, f"two instruction words at pc $pc%08x")
    }
    val sb = new StringBuilder
    sb ++= "{\"format\":\"presage-pipe-trace/1\",\"program\":" + str(program)
    sb ++= ",\"core\":\"pipelined\",\"xrq\":" + xrq
    sb ++= ",\"source\":{\"commit\":" + str(source._1) + ",\"dirty\":" + source._2 + "}"
    sb ++= ",\"stages\":[\"IF\",\"ID\",\"EX\",\"MEM\",\"WB\"],\"insns\":{"
    sb ++= words.toSeq
      .sortBy(_._1)
      .map { case (pc, w) =>
        val text = asm.getOrElse(pc, xrqName(w).getOrElse(f".word 0x$w%08x"))
        str(f"$pc%08x") + ":[" + str(f"$w%08x") + "," + str(text) + "]"
      }
      .mkString(",")
    sb ++= "},\"cycles\":[\n"
    sb ++= cycles.zipWithIndex
      .map { case (c, i) =>
        val stages = c.stages.map(_.fold("null")(_._1.toString))
        val wb = writes.get(i).map { case (rd, v) => s",$rd,$v" }.getOrElse("")
        (stages :+ c.flags.toString).mkString("[", ",", wb + "]")
      }
      .mkString(",\n")
    sb ++= "\n]}\n"
    Files.createDirectories(out.getParent)
    Files.writeString(out, sb.toString)
  }

  /** Writes index.json listing the traces in `dir` as (file, title). */
  def writeIndex(dir: Path, entries: Seq[(String, String)]): Unit =
    Files.writeString(
      dir.resolve("index.json"),
      entries
        .map { case (f, t) => s"{\"file\":${str(f)},\"title\":${str(t)}}" }
        .mkString("{\"traces\":[\n", ",\n", "\n]}\n")
    )
}
