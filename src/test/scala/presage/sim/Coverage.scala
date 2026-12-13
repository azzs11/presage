package presage.sim

import scala.collection.mutable
import presage.core.Rv32i

/** Functional coverage from retirement traces.
  *
  * Bins: every instruction retired without trapping; every branch both taken and not taken; each
  * trap kind; and every read-after-write distance 1..3 for each producer kind (ALU, load, CSR) on
  * each source operand, which in the pipeline are the forwarding and stall cases.
  */
final class Coverage {
  import Coverage._
  private val hits = mutable.Map.empty[String, Long].withDefaultValue(0L)

  def add(trace: Seq[Retire]): Unit = {
    var last = List.empty[(Int, String)] // (rd, producer kind) of the last 3 retirements
    for (r <- trace) {
      val name = decode(r.insn)
      if (r.trap) hits(s"trap:${trapKind(name)}") += 1
      else {
        hits(s"insn:$name") += 1
        if (Branches(name))
          hits(s"branch:$name:${if (r.pcWdata != r.pc + 4) "taken" else "not-taken"}") += 1
        for ((src, port) <- Seq(r.rs1Addr -> "rs1", r.rs2Addr -> "rs2") if src != 0) {
          val d = last.indexWhere(_._1 == src)
          if (d >= 0) hits(s"raw:${last(d)._2}:$port:distance-${d + 1}") += 1
        }
      }
      val produced = if (r.rdAddr != 0) (r.rdAddr, producer(name)) else (0, "none")
      last = (produced :: last).take(3)
    }
  }

  def missing: Seq[String] = AllBins.filterNot(hits.contains)
  def report: String = AllBins.map(b => f"${hits(b)}%8d  $b").mkString("\n")
}

object Coverage {
  private val Branches = Set("beq", "bne", "blt", "bge", "bltu", "bgeu")
  private val Loads = Set("lb", "lh", "lw", "lbu", "lhu")

  def decode(insn: Long): String =
    Rv32i.all
      .find { i =>
        i.pattern.zipWithIndex.forall { case (c, k) =>
          c == '?' || ((insn >> (31 - k)) & 1) == (c - '0')
        }
      }
      .map(_.name)
      .getOrElse("illegal")

  private def trapKind(name: String): String = name match {
    case "illegal"                             => "illegal"
    case "ecall"                               => "ecall"
    case "ebreak"                              => "ebreak"
    case n if Loads(n)                         => "load-misaligned"
    case "sb" | "sh" | "sw"                    => "store-misaligned"
    case n if Branches(n) || n.startsWith("j") => "jump-misaligned"
    case n if n.startsWith("csr")              => "csr-illegal"
    case n                                     => s"unexpected-$n"
  }

  private def producer(name: String): String =
    if (Loads(name)) "load" else if (name.startsWith("csr")) "csr" else "alu"

  val AllBins: Seq[String] = {
    // ecall and ebreak always trap; they are counted in the trap bins.
    val insns = Rv32i.all.map(_.name).filterNot(Set("ecall", "ebreak")).map(n => s"insn:$n")
    val branches =
      for (b <- Branches.toSeq.sorted; t <- Seq("taken", "not-taken")) yield s"branch:$b:$t"
    val traps =
      Seq("illegal", "ecall", "ebreak", "load-misaligned", "store-misaligned", "jump-misaligned")
        .map(t => s"trap:$t")
    val raw = for {
      p <- Seq("alu", "load", "csr")
      port <- Seq("rs1", "rs2")
      d <- 1 to 3
    } yield s"raw:$p:$port:distance-$d"
    insns ++ branches ++ traps ++ raw
  }
}
