package presage.core

import chisel3._
import chisel3.util.BitPat
import chisel3.util.experimental.decode._

object Alu {
  val W = 4
  val Add = 0
  val Sub = 1
  val Sll = 2
  val Slt = 3
  val Sltu = 4
  val Xor = 5
  val Srl = 6
  val Sra = 7
  val Or = 8
  val And = 9
  val CopyB = 10
}

object ASel {
  val W = 1
  val Rs1 = 0
  val Pc = 1
}

object BSel {
  val W = 1
  val Rs2 = 0
  val Imm = 1
}

object Imm {
  val W = 3
  val I = 0
  val S = 1
  val B = 2
  val U = 3
  val J = 4
}

object Wb {
  val W = 2
  val Alu = 0
  val Mem = 1
  val Pc4 = 2
  val Csr = 3
}

/** Control signals for one instruction, as plain Scala values. */
final case class Ctrl(
    alu: Int = Alu.Add,
    aSel: Int = ASel.Rs1,
    bSel: Int = BSel.Imm,
    imm: Int = Imm.I,
    regWrite: Boolean = false,
    wb: Int = Wb.Alu,
    memRead: Boolean = false,
    memWrite: Boolean = false,
    branch: Boolean = false,
    jal: Boolean = false,
    jalr: Boolean = false,
    csr: Boolean = false,
    ecall: Boolean = false,
    ebreak: Boolean = false,
    mret: Boolean = false,
    rs1: Boolean = false,
    rs2: Boolean = false,
    xrq: Boolean = false,
    mulDiv: Boolean = false
)

final case class Insn(name: String, pattern: String, ctrl: Ctrl) extends DecodePattern {
  def bitPat: BitPat = BitPat("b" + pattern)
}

object Rv32i {
  private def r(name: String, f7: String, f3: String, alu: Int) =
    Insn(
      name,
      f7 + "??????????" + f3 + "?????0110011",
      Ctrl(alu = alu, bSel = BSel.Rs2, regWrite = true, rs1 = true, rs2 = true)
    )
  private def i(name: String, f3: String, alu: Int) =
    Insn(
      name,
      "?????????????????" + f3 + "?????0010011",
      Ctrl(alu = alu, regWrite = true, rs1 = true)
    )
  private def sh(name: String, f7: String, f3: String, alu: Int) =
    Insn(
      name,
      f7 + "??????????" + f3 + "?????0010011",
      Ctrl(alu = alu, regWrite = true, rs1 = true)
    )
  private def br(name: String, f3: String) =
    Insn(
      name,
      "?????????????????" + f3 + "?????1100011",
      Ctrl(imm = Imm.B, branch = true, rs1 = true, rs2 = true)
    )
  private def ld(name: String, f3: String) =
    Insn(
      name,
      "?????????????????" + f3 + "?????0000011",
      Ctrl(regWrite = true, wb = Wb.Mem, memRead = true, rs1 = true)
    )
  private def st(name: String, f3: String) =
    Insn(
      name,
      "?????????????????" + f3 + "?????0100011",
      Ctrl(imm = Imm.S, memWrite = true, rs1 = true, rs2 = true)
    )
  private def csr(name: String, f3: String): Insn =
    Insn(
      name,
      "?????????????????" + f3 + "?????1110011",
      Ctrl(regWrite = true, wb = Wb.Csr, csr = true, rs1 = !f3.startsWith("1"))
    )
  private def sys(name: String, bits: String, ctrl: Ctrl) = Insn(name, bits, ctrl)

  val all: Seq[Insn] = Seq(
    Insn(
      "lui",
      "?????????????????????????0110111",
      Ctrl(alu = Alu.CopyB, imm = Imm.U, regWrite = true)
    ),
    Insn(
      "auipc",
      "?????????????????????????0010111",
      Ctrl(aSel = ASel.Pc, imm = Imm.U, regWrite = true)
    ),
    Insn(
      "jal",
      "?????????????????????????1101111",
      Ctrl(imm = Imm.J, regWrite = true, wb = Wb.Pc4, jal = true)
    ),
    Insn(
      "jalr",
      "?????????????????000?????1100111",
      Ctrl(regWrite = true, wb = Wb.Pc4, jalr = true, rs1 = true)
    ),
    br("beq", "000"),
    br("bne", "001"),
    br("blt", "100"),
    br("bge", "101"),
    br("bltu", "110"),
    br("bgeu", "111"),
    ld("lb", "000"),
    ld("lh", "001"),
    ld("lw", "010"),
    ld("lbu", "100"),
    ld("lhu", "101"),
    st("sb", "000"),
    st("sh", "001"),
    st("sw", "010"),
    i("addi", "000", Alu.Add),
    i("slti", "010", Alu.Slt),
    i("sltiu", "011", Alu.Sltu),
    i("xori", "100", Alu.Xor),
    i("ori", "110", Alu.Or),
    i("andi", "111", Alu.And),
    sh("slli", "0000000", "001", Alu.Sll),
    sh("srli", "0000000", "101", Alu.Srl),
    sh("srai", "0100000", "101", Alu.Sra),
    r("add", "0000000", "000", Alu.Add),
    r("sub", "0100000", "000", Alu.Sub),
    r("sll", "0000000", "001", Alu.Sll),
    r("slt", "0000000", "010", Alu.Slt),
    r("sltu", "0000000", "011", Alu.Sltu),
    r("xor", "0000000", "100", Alu.Xor),
    r("srl", "0000000", "101", Alu.Srl),
    r("sra", "0100000", "101", Alu.Sra),
    r("or", "0000000", "110", Alu.Or),
    r("and", "0000000", "111", Alu.And),
    Insn("fence", "?????????????????000?????0001111", Ctrl()),
    sys("ecall", "00000000000000000000000001110011", Ctrl(ecall = true)),
    sys("ebreak", "00000000000100000000000001110011", Ctrl(ebreak = true)),
    sys("mret", "00110000001000000000000001110011", Ctrl(mret = true)),
    csr("csrrw", "001"),
    csr("csrrs", "010"),
    csr("csrrc", "011"),
    csr("csrrwi", "101"),
    csr("csrrsi", "110"),
    csr("csrrci", "111")
  )
}

/** M: multiply and divide (MulDivUnit). */
object M {
  private def m(name: String, f3: String) =
    Insn(
      name,
      "0000001??????????" + f3 + "?????0110011",
      Ctrl(bSel = BSel.Rs2, regWrite = true, rs1 = true, rs2 = true, mulDiv = true)
    )
  val all: Seq[Insn] = Seq(
    m("mul", "000"),
    m("mulh", "001"),
    m("mulhsu", "010"),
    m("mulhu", "011"),
    m("div", "100"),
    m("divu", "101"),
    m("rem", "110"),
    m("remu", "111")
  )
}

/** Xrq: requantization instructions in the custom-0 opcode (proofs/requant/Xrq.cry). */
object Xrq {
  val Opcode = "0001011"
  object Op {
    val Mulh = 0
    val Rshr = 1
    val Mulsr = 2
    val Clip = 3
  }
  private def rq(name: String, f3: String) =
    Insn(
      name,
      "0000000??????????" + f3 + "?????" + Opcode,
      Ctrl(bSel = BSel.Rs2, regWrite = true, rs1 = true, rs2 = true, xrq = true)
    )
  val all: Seq[Insn] = Seq(
    rq("rq.mulh", "000"),
    rq("rq.rshr", "001"),
    rq("rq.mulsr", "010"),
    rq("rq.clip", "011")
  )
}

class BoolField(val name: String, f: Ctrl => Boolean) extends BoolDecodeField[Insn] {
  override def default: BitPat = n
  def genTable(op: Insn): BitPat = if (f(op.ctrl)) y else n
}

class UIntField(val name: String, w: Int, f: Ctrl => Int) extends DecodeField[Insn, UInt] {
  def chiselType: UInt = UInt(w.W)
  def genTable(op: Insn): BitPat = BitPat(f(op.ctrl).U(w.W))
}

/** Decoder fields. Unlisted encodings decode with every Bool field false. */
object Fields {
  object Legal extends BoolField("legal", _ => true)
  object AluOp extends UIntField("alu", Alu.W, _.alu)
  object ASrc extends UIntField("aSel", ASel.W, _.aSel)
  object BSrc extends UIntField("bSel", BSel.W, _.bSel)
  object ImmType extends UIntField("imm", Imm.W, _.imm)
  object WbSel extends UIntField("wb", Wb.W, _.wb)
  object RegWrite extends BoolField("regWrite", _.regWrite)
  object MemRead extends BoolField("memRead", _.memRead)
  object MemWrite extends BoolField("memWrite", _.memWrite)
  object Branch extends BoolField("branch", _.branch)
  object Jal extends BoolField("jal", _.jal)
  object Jalr extends BoolField("jalr", _.jalr)
  object Csr extends BoolField("csr", _.csr)
  object Ecall extends BoolField("ecall", _.ecall)
  object Ebreak extends BoolField("ebreak", _.ebreak)
  object Mret extends BoolField("mret", _.mret)
  object UsesRs1 extends BoolField("usesRs1", _.rs1)
  object UsesRs2 extends BoolField("usesRs2", _.rs2)
  object IsXrq extends BoolField("xrq", _.xrq)
  object IsMulDiv extends BoolField("mulDiv", _.mulDiv)

  val all: Seq[DecodeField[Insn, _ <: Data]] = Seq(
    Legal,
    AluOp,
    ASrc,
    BSrc,
    ImmType,
    WbSel,
    RegWrite,
    MemRead,
    MemWrite,
    Branch,
    Jal,
    Jalr,
    Csr,
    Ecall,
    Ebreak,
    Mret,
    UsesRs1,
    UsesRs2,
    IsXrq,
    IsMulDiv
  )

  def instructions(cfg: CoreConfig): Seq[Insn] =
    Rv32i.all ++ (if (cfg.m) M.all else Nil) ++ (if (cfg.xrq) Xrq.all else Nil)

  /** Decoder for a configuration. Every configuration has the same bundle type as `table`. */
  def tableFor(cfg: CoreConfig): DecodeTable[Insn] = new DecodeTable(instructions(cfg), all)
  def table: DecodeTable[Insn] = tableFor(CoreConfig())
}
