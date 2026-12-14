package presage.sim

import scala.util.Random
import presage.core.CoreConfig

/** Random RV32I + Zicsr test programs that always terminate.
  *
  *   - Branches and jumps only go forward, so every program ends.
  *   - Loads and stores use s0 as base, inside a 4 KiB data window, mostly aligned.
  *   - Source registers favour recent destinations, to exercise forwarding and stalls.
  *   - A trap handler resumes at the next instruction, so illegal instructions, ecall, ebreak and
  *     misaligned accesses can appear anywhere. The handler uses t6 only.
  *   - s0 and t6 are never destinations of generated instructions.
  *   - With Xrq, a fifth of the instructions are Xrq instructions, rqshift accesses, or constants
  *     at their edges: rounding ties, the most negative value, and shifts outside -31..30.
  *   - With M, a fifth are M instructions or their edge operands: zero, -1 and the most negative
  *     value.
  */
object RandomProgram {
  private[sim] val Reserved = Set(8, 31) // s0, t6
  private[sim] val Free = (0 until 32).filterNot(Reserved)

  def apply(seed: Long, length: Int = 300, cfg: CoreConfig = CoreConfig()): String =
    new Gen(new Random(seed), length, cfg).program
}

private class Gen(r: Random, n: Int, cfg: CoreConfig) {
  import RandomProgram._

  private val out = new StringBuilder
  private var recent = List.empty[Int]

  private def emit(s: String): Unit = out ++= "  " ++= s ++= "\n"
  private def x(i: Int) = s"x$i"

  private def rd(): Int = {
    val d = Free(r.nextInt(Free.size))
    if (d != 0) recent = (d :: recent).take(4)
    d
  }
  private def rs(): Int =
    if (recent.nonEmpty && r.nextInt(2) == 0) recent(r.nextInt(recent.size))
    else r.nextInt(32)
  private def imm12(): Int = r.nextInt(4096) - 2048
  private def offset(size: Int): Int = {
    val o = r.nextInt(4096) - 2048
    if (r.nextInt(5) == 0) o else o & ~(size - 1)
  }
  private def target(i: Int): String = s"L${math.min(n, i + 1 + r.nextInt(10))}"

  private val rOps = Seq("add", "sub", "sll", "slt", "sltu", "xor", "srl", "sra", "or", "and")
  private val iOps = Seq("addi", "slti", "sltiu", "xori", "ori", "andi")
  private val shOps = Seq("slli", "srli", "srai")
  private val loads = Seq("lb" -> 1, "lh" -> 2, "lw" -> 4, "lbu" -> 1, "lhu" -> 2)
  private val store = Seq("sb" -> 1, "sh" -> 2, "sw" -> 4)
  private val brs = Seq("beq", "bne", "blt", "bge", "bltu", "bgeu")
  private val csrs = Seq("csrrw", "csrrs", "csrrc")
  private val csris = Seq("csrrwi", "csrrsi", "csrrci")

  private def pick[T](s: Seq[T]): T = s(r.nextInt(s.size))

  private val Rqshift = "0x7c0"
  private def rq(f3: Int, d: Int, a: Int, b: Int): Unit =
    emit(s".insn r 0x0b, $f3, 0, ${x(d)}, ${x(a)}, ${x(b)}")

  /** A value at an Xrq edge: a tie for some shift, either sign; the most negative value; a clip
    * bound pair; or a shift near the clamp limits.
    */
  private def edgeValue(): Long = r.nextInt(5) match {
    case 0 =>
      val e = 1 + r.nextInt(31)
      val tie = ((r.nextLong() << e) | (1L << (e - 1))) & 0xffffffffL
      if (r.nextBoolean()) tie else (-tie) & 0xffffffffL
    case 1 => 0x80000000L
    case 2 => ((r.nextInt(256) - 128L) << 16 | (r.nextInt(256) - 128L) & 0xffff) & 0xffffffffL
    case 3 => (r.nextInt(81) - 40L) & 0xffffffffL
    case _ => r.nextInt() & 0xffffffffL
  }

  private def xrqInstruction(): Unit = r.nextInt(12) match {
    case 0 | 1 => emit(f"li ${x(rd())}, 0x${edgeValue()}%x")
    case 2     => emit(s"csrw $Rqshift, ${x(rs())}")
    case 3     => emit(s"csrrwi ${x(rd())}, $Rqshift, ${r.nextInt(32)}")
    case 4     => emit(s"csrr ${x(rd())}, $Rqshift")
    case 5 => // a rounding tie for rq.rshr, with high bits in the shift register that must be ignored
      val e = 1 + r.nextInt(31)
      val tie = ((r.nextLong() << e) | (1L << (e - 1))) & 0xffffffffL
      val v = if (r.nextBoolean()) tie else (-tie) & 0xffffffffL
      val a = rd()
      emit(f"li ${x(a)}, 0x$v%x")
      val b = rd()
      emit(s"li ${x(b)}, ${(r.nextInt(1 << 20) << 5) | e}")
      rq(1, rd(), a, b)
    case 6 => // rq.mulsr right after an rqshift write
      emit(s"csrw $Rqshift, ${x(rs())}")
      rq(2, rd(), rs(), rs())
    case _ => rq(r.nextInt(4), rd(), rs(), rs())
  }

  private val mOps = presage.core.M.all.map(_.name)

  private def mInstruction(): Unit = r.nextInt(8) match {
    case 0 | 1 => emit(f"li ${x(rd())}, 0x${pick(Seq(0L, 0xffffffffL, 0x80000000L, 1L))}%x")
    case 2 => // MIN / -1 and MIN % -1
      val a = rd()
      emit(s"li ${x(a)}, 0x80000000")
      val b = rd()
      emit(s"li ${x(b)}, -1")
      emit(s"${pick(Seq("div", "rem"))} ${x(rd())}, ${x(a)}, ${x(b)}")
    case _ => emit(s"${pick(mOps)} ${x(rd())}, ${x(rs())}, ${x(rs())}")
  }

  private def instruction(i: Int): Unit = {
    val extensions = Seq(cfg.m -> (() => mInstruction()), cfg.xrq -> (() => xrqInstruction()))
      .collect { case (true, f) => f }
    if (extensions.nonEmpty && r.nextInt(5) < extensions.size) pick(extensions)()
    else rv32i(i)
  }

  private def rv32i(i: Int): Unit = r.nextInt(100) match {
    case k if k < 25 => emit(s"${pick(rOps)} ${x(rd())}, ${x(rs())}, ${x(rs())}")
    case k if k < 40 => emit(s"${pick(iOps)} ${x(rd())}, ${x(rs())}, ${imm12()}")
    case k if k < 47 => emit(s"${pick(shOps)} ${x(rd())}, ${x(rs())}, ${r.nextInt(32)}")
    case k if k < 50 => emit(s"lui ${x(rd())}, ${r.nextInt(1 << 20)}")
    case k if k < 52 => emit(s"auipc ${x(rd())}, ${r.nextInt(1 << 20)}")
    case k if k < 66 =>
      val (op, size) = pick(loads)
      emit(s"$op ${x(rd())}, ${offset(size)}(s0)")
    case k if k < 76 =>
      val (op, size) = pick(store)
      emit(s"$op ${x(rs())}, ${offset(size)}(s0)")
    case k if k < 84 => emit(s"${pick(brs)} ${x(rs())}, ${x(rs())}, ${target(i)}")
    case k if k < 87 => emit(s"jal ${x(rd())}, ${target(i)}")
    case k if k < 90 =>
      var base = rd()
      while (base == 0) base = rd()
      emit(s"la ${x(base)}, ${target(i)}")
      val skew = if (r.nextInt(6) == 0) 2 else 0 // misaligned target: traps
      emit(s"jalr ${x(rd())}, $skew(${x(base)})")
    case k if k < 94 => emit(s"${pick(csrs)} ${x(rd())}, mscratch, ${x(rs())}")
    case k if k < 96 => emit(s"${pick(csris)} ${x(rd())}, mscratch, ${r.nextInt(32)}")
    case 96          => emit("ecall")
    case 97          => emit("ebreak")
    case 98          => emit(".word 0") // illegal instruction
    case _           => emit("fence")
  }

  def program: String = {
    out ++= "#include \"test.h\"\n\nTEST_BEGIN\n"
    emit("la t6, handler")
    emit("csrw mtvec, t6")
    for (i <- Free if i != 0) emit(s"li ${x(i)}, ${r.nextInt()}")
    emit("la s0, data + 2048")
    for (i <- 0 until n) {
      out ++= s"L$i:\n"
      instruction(i)
    }
    out ++= s"L$n:\n"
    emit("j pass")
    out ++= "\n  .align 2\nhandler:\n"
    emit("csrr t6, mepc")
    emit("addi t6, t6, 4")
    emit("csrw mepc, t6")
    emit("mret")
    out ++= "TEST_END\n\n  .section .data\n  .align 4\ndata:\n"
    for (_ <- 0 until 1024) emit(f".word 0x${r.nextInt()}%08x")
    out.toString
  }
}
