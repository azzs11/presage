package presage.sim

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters._

/** One retired instruction in a form both Spike's commit log and RVFI can produce. Register writes
  * to x0 are dropped; memory accesses use byte addresses and access size.
  */
final case class Commit(
    pc: Long,
    insn: Long,
    trap: Boolean,
    rd: Option[(Int, Long)],
    load: Option[Long],
    store: Option[(Long, Long, Int)]
) {
  override def toString: String = {
    val w = rd.map { case (r, v) => f" x$r=$v%08x" }.getOrElse("")
    val l = load.map(a => f" load@$a%08x").getOrElse("")
    val s = store.map { case (a, d, b) => f" store$b@$a%08x=$d%x" }.getOrElse("")
    f"pc=$pc%08x insn=$insn%08x${if (trap) " TRAP" else ""}$w$l$s"
  }
}

object Commit {
  def fromRvfi(t: Retire): Commit = {
    def lane(mask: Int) = Integer.numberOfTrailingZeros(mask)
    val store = Option.when(t.memWmask != 0) {
      val off = lane(t.memWmask)
      val bytes = Integer.bitCount(t.memWmask)
      (t.memAddr + off, (t.memWdata >>> (8 * off)) & ((1L << (8 * bytes)) - 1), bytes)
    }
    Commit(
      t.pc,
      t.insn,
      t.trap,
      Option.when(t.rdAddr != 0)(t.rdAddr -> t.rdWdata),
      Option.when(t.memRmask != 0)(t.memAddr + lane(t.memRmask)),
      store
    )
  }

  private val Retired = raw"core\s+\d+: \d 0x([0-9a-f]+) \(0x([0-9a-f]+)\)(.*)".r
  private val Executed = raw"core\s+\d+: 0x([0-9a-f]+) \(0x([0-9a-f]+)\).*".r
  private val Exception = raw"core\s+\d+: exception \S+, epc 0x([0-9a-f]+)".r

  /** Parse `spike -l --log-commits` output, keeping instructions at or above `from`. */
  def fromSpikeLog(log: Path, from: Long): Vector[Commit] = {
    var lastInsn = Map.empty[Long, Long]
    val out = Vector.newBuilder[Commit]
    for (line <- Files.readAllLines(log).asScala) line match {
      case Retired(pc, insn, rest) =>
        val p = java.lang.Long.parseLong(pc, 16)
        if (p >= from) out += parseEffects(p, java.lang.Long.parseLong(insn, 16), rest)
      case Exception(epc) =>
        val p = java.lang.Long.parseLong(epc, 16)
        if (p >= from) out += Commit(p, lastInsn.getOrElse(p, -1L), true, None, None, None)
      case Executed(pc, insn) =>
        lastInsn = Map(java.lang.Long.parseLong(pc, 16) -> java.lang.Long.parseLong(insn, 16))
      case _ =>
    }
    out.result()
  }

  private def parseEffects(pc: Long, insn: Long, rest: String): Commit = {
    val tokens = rest.trim.split("\\s+").filter(_.nonEmpty).toList
    def hex(s: String) = java.lang.Long.parseLong(s.stripPrefix("0x"), 16)
    var rd = Option.empty[(Int, Long)]
    var load = Option.empty[Long]
    var store = Option.empty[(Long, Long, Int)]
    def loop(ts: List[String]): Unit = ts match {
      case reg :: v :: tail if reg.matches("x\\d+") =>
        val n = reg.drop(1).toInt
        if (n != 0) rd = Some(n -> hex(v))
        loop(tail)
      case "mem" :: a :: d :: tail if d.startsWith("0x") =>
        store = Some((hex(a), hex(d), (d.length - 2) / 2))
        loop(tail)
      case "mem" :: a :: tail =>
        load = Some(hex(a))
        loop(tail)
      case _ :: tail => loop(tail) // CSR writes and anything else
      case Nil       =>
    }
    loop(tokens)
    Commit(pc, insn, false, rd, load, store)
  }
}
