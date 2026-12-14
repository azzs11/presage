package presage.sim

import scala.collection.mutable
import presage.core.{CoreConfig, CsrAddr, Fields}

/** Functional coverage from retirement traces.
  *
  * Bins: every instruction retired without trapping; every branch both taken and not taken; each
  * trap kind; and every read-after-write distance 1..3 for each producer kind (ALU, load, CSR) on
  * each source operand, which in the pipeline are the forwarding and stall cases.
  *
  * With Xrq, also: Xrq results as producers; rounding ties of both signs for rq.rshr; the
  * saturating operand pair of rq.mulh; rq.mulsr with rqshift outside -31..30 and with a clipped
  * result; rq.clip at each bound and inside; and rq.mulsr right after a write to rqshift (the
  * pipeline's CSR stall).
  *
  * With M, also: M results as producers; division and remainder by zero; and the overflowing MIN /
  * -1.
  */
final class Coverage(cfg: CoreConfig = CoreConfig()) {
  import Coverage._
  private val hits = mutable.Map.empty[String, Long].withDefaultValue(0L)

  def add(trace: Seq[Retire]): Unit = {
    var last = List.empty[(Int, String)] // (rd, producer kind) of the last 3 retirements
    var lastWroteRqshift = false
    for (r <- trace) {
      val name = decode(r.insn, cfg)
      if (r.trap) hits(s"trap:${trapKind(name)}") += 1
      else {
        hits(s"insn:$name") += 1
        if (Branches(name))
          hits(s"branch:$name:${if (r.pcWdata != r.pc + 4) "taken" else "not-taken"}") += 1
        for ((src, port) <- Seq(r.rs1Addr -> "rs1", r.rs2Addr -> "rs2") if src != 0) {
          val d = last.indexWhere(_._1 == src)
          if (d >= 0) hits(s"raw:${last(d)._2}:$port:distance-${d + 1}") += 1
        }
        if (cfg.xrq) xrqBins(name, r, lastWroteRqshift).foreach(b => hits(b) += 1)
        if (cfg.m) mBins(name, r).foreach(b => hits(b) += 1)
      }
      val produced = if (r.rdAddr != 0) (r.rdAddr, producer(name)) else (0, "none")
      last = (produced :: last).take(3)
      lastWroteRqshift =
        !r.trap && name.startsWith("csr") && ((r.insn >> 20) & 0xfff) == CsrAddr.Rqshift
    }
  }

  val bins: Seq[String] = allBins(cfg)
  def missing: Seq[String] = bins.filterNot(hits.contains)
  def report: String = bins.map(b => f"${hits(b)}%8d  $b").mkString("\n")
}

object Coverage {
  private val Branches = Set("beq", "bne", "blt", "bge", "bltu", "bgeu")
  private val Loads = Set("lb", "lh", "lw", "lbu", "lhu")
  private val Int32Min = BigInt(Int.MinValue)
  private val Int32Max = BigInt(Int.MaxValue)

  def decode(insn: Long, cfg: CoreConfig = CoreConfig()): String =
    Fields
      .instructions(cfg)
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
    if (Loads(name)) "load"
    else if (name.startsWith("csr")) "csr"
    else if (name.startsWith("rq.")) "xrq"
    else if (MulDiv(name)) "muldiv"
    else "alu"

  private val MulDiv = presage.core.M.all.map(_.name).toSet
  private val Divides = Set("div", "divu", "rem", "remu")

  /** Operand-value bins of one retired M instruction. */
  private def mBins(name: String, r: Retire): Seq[String] =
    if (!Divides(name)) Nil
    else
      Seq(
        Option.when(r.rs2Rdata == 0)(s"m:$name:by-zero"),
        Option.when(
          (name == "div" || name == "rem") && r.rs1Rdata == 0x80000000L && r.rs2Rdata == 0xffffffffL
        )(s"m:$name:overflow")
      ).flatten

  private def signed(v: Long): Long = v.toInt.toLong

  /** Operand-value bins of one retired Xrq instruction. These classify inputs; they check nothing.
    */
  private def xrqBins(name: String, r: Retire, afterRqshiftWrite: Boolean): Seq[String] = {
    val a = signed(r.rs1Rdata)
    val b = signed(r.rs2Rdata)
    name match {
      case "rq.mulh" =>
        Seq("xrq:mulh:saturate").filter(_ => a == Int.MinValue && b == Int.MinValue)
      case "rq.rshr" =>
        val e = (b & 31).toInt
        val rem = r.rs1Rdata & ((1L << e) - 1)
        if (e != 0 && rem == (1L << (e - 1)))
          Seq(if (a < 0) "xrq:rshr:tie-negative" else "xrq:rshr:tie-positive")
        else Nil
      case "rq.mulsr" =>
        val raw = r.rqshift.map(signed).getOrElse(0L)
        val shift = math.max(-31L, math.min(30L, raw))
        val ts = (31 - shift).toInt
        val exact = (BigInt(a) * BigInt(b) + (BigInt(1) << (ts - 1))) >> ts
        Seq(
          Option.when(raw != shift)("xrq:mulsr:shift-clamped"),
          Option.when(exact > Int32Max || exact < Int32Min)("xrq:mulsr:clipped"),
          Option.when(afterRqshiftWrite)("xrq:mulsr:after-rqshift-write")
        ).flatten
      case "rq.clip" =>
        val lo = (b << 48) >> 48
        val hi = (b << 32) >> 48
        Seq(
          if (lo > hi) "xrq:clip:empty-range"
          else if (a < lo) "xrq:clip:below"
          else if (a > hi) "xrq:clip:above"
          else "xrq:clip:inside"
        )
      case _ => Nil
    }
  }

  def allBins(cfg: CoreConfig): Seq[String] = {
    // ecall and ebreak always trap; they are counted in the trap bins.
    val insns =
      Fields.instructions(cfg).map(_.name).filterNot(Set("ecall", "ebreak")).map(n => s"insn:$n")
    val branches =
      for (b <- Branches.toSeq.sorted; t <- Seq("taken", "not-taken")) yield s"branch:$b:$t"
    val traps =
      Seq("illegal", "ecall", "ebreak", "load-misaligned", "store-misaligned", "jump-misaligned")
        .map(t => s"trap:$t")
    val producers = Seq("alu", "load", "csr") ++ (if (cfg.m) Seq("muldiv") else Nil) ++
      (if (cfg.xrq) Seq("xrq") else Nil)
    val raw = for {
      p <- producers
      port <- Seq("rs1", "rs2")
      d <- 1 to 3
    } yield s"raw:$p:$port:distance-$d"
    val mValues =
      if (!cfg.m) Nil
      else Divides.toSeq.sorted.map(n => s"m:$n:by-zero") ++ Seq("m:div:overflow", "m:rem:overflow")
    val xrqValues =
      if (!cfg.xrq) Nil
      else
        Seq(
          "xrq:mulh:saturate",
          "xrq:rshr:tie-negative",
          "xrq:rshr:tie-positive",
          "xrq:mulsr:shift-clamped",
          "xrq:mulsr:clipped",
          "xrq:mulsr:after-rqshift-write",
          "xrq:clip:below",
          "xrq:clip:above",
          "xrq:clip:inside",
          "xrq:clip:empty-range"
        )
    insns ++ branches ++ traps ++ raw ++ mValues ++ xrqValues
  }

  val AllBins: Seq[String] = allBins(CoreConfig())
}
