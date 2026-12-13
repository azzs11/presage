package presage.core

import chisel3._
import chisel3.util._

/** 32 x 32-bit register file, two combinational read ports, x0 reads zero.
  *
  * With `bypass`, a read of the register being written this cycle returns the new value. The
  * single-cycle core must not use it: its write data depends on its read data.
  */
class RegFile(bypass: Boolean) extends Module {
  val io = IO(new Bundle {
    val rs1 = Input(UInt(5.W))
    val rs2 = Input(UInt(5.W))
    val rd1 = Output(UInt(32.W))
    val rd2 = Output(UInt(32.W))
    val wen = Input(Bool())
    val rd = Input(UInt(5.W))
    val wdata = Input(UInt(32.W))
  })
  val regs = Reg(Vec(32, UInt(32.W)))
  private def read(a: UInt): UInt = {
    val stored = regs(a)
    val value = if (bypass) Mux(io.wen && io.rd === a, io.wdata, stored) else stored
    Mux(a === 0.U, 0.U, value)
  }
  io.rd1 := read(io.rs1)
  io.rd2 := read(io.rs2)
  when(io.wen && io.rd =/= 0.U) { regs(io.rd) := io.wdata }
}

class ImmGen extends Module {
  val io = IO(new Bundle {
    val inst = Input(UInt(32.W))
    val kind = Input(UInt(Imm.W.W))
    val out = Output(UInt(32.W))
  })
  val i = io.inst
  val sign = i(31)
  io.out := MuxLookup(io.kind, 0.U)(
    Seq(
      Imm.I.U -> Cat(Fill(21, sign), i(30, 20)),
      Imm.S.U -> Cat(Fill(21, sign), i(30, 25), i(11, 7)),
      Imm.B.U -> Cat(Fill(20, sign), i(7), i(30, 25), i(11, 8), 0.U(1.W)),
      Imm.U.U -> Cat(i(31, 12), 0.U(12.W)),
      Imm.J.U -> Cat(Fill(12, sign), i(19, 12), i(20), i(30, 21), 0.U(1.W))
    )
  )
}

class AluUnit extends Module {
  val io = IO(new Bundle {
    val op = Input(UInt(Alu.W.W))
    val a = Input(UInt(32.W))
    val b = Input(UInt(32.W))
    val out = Output(UInt(32.W))
  })
  val shamt = io.b(4, 0)
  io.out := MuxLookup(io.op, 0.U)(
    Seq(
      Alu.Add.U -> (io.a + io.b),
      Alu.Sub.U -> (io.a - io.b),
      Alu.Sll.U -> (io.a << shamt)(31, 0),
      Alu.Slt.U -> (io.a.asSInt < io.b.asSInt).asUInt,
      Alu.Sltu.U -> (io.a < io.b).asUInt,
      Alu.Xor.U -> (io.a ^ io.b),
      Alu.Srl.U -> (io.a >> shamt),
      Alu.Sra.U -> (io.a.asSInt >> shamt).asUInt,
      Alu.Or.U -> (io.a | io.b),
      Alu.And.U -> (io.a & io.b),
      Alu.CopyB.U -> io.b
    )
  )
}

/** Branch condition from funct3. Encodings 010 and 011 never reach here: they decode as illegal. */
class BranchUnit extends Module {
  val io = IO(new Bundle {
    val funct3 = Input(UInt(3.W))
    val a = Input(UInt(32.W))
    val b = Input(UInt(32.W))
    val taken = Output(Bool())
  })
  val eq = io.a === io.b
  val lt = io.a.asSInt < io.b.asSInt
  val ltu = io.a < io.b
  io.taken := MuxLookup(io.funct3, false.B)(
    Seq(
      "b000".U -> eq,
      "b001".U -> !eq,
      "b100".U -> lt,
      "b101".U -> !lt,
      "b110".U -> ltu,
      "b111".U -> !ltu
    )
  )
}
