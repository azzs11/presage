package presage.core

import chisel3._
import chisel3.util._
import presage.core.Fields._

object CoreParams {
  val ResetVector = BigInt("80000000", 16)
}

class InstPort extends Bundle {
  val addr = Output(UInt(32.W))
  val data = Input(UInt(32.W))
}

/** Data memory port. Reads use `raddr`; writes use `waddr`, which differ in the pipeline. */
class DataPort extends Bundle {
  val raddr = Output(UInt(32.W))
  val rdata = Input(UInt(32.W))
  val waddr = Output(UInt(32.W))
  val wdata = Output(UInt(32.W))
  val wmask = Output(UInt(4.W))
  val wen = Output(Bool())
}

/** RISC-V Formal Interface: one retired instruction (or trap) per valid cycle. Memory fields use
  * word-aligned addresses with byte-lane masks.
  */
class Rvfi extends Bundle {
  val valid = Bool()
  val order = UInt(64.W)
  val insn = UInt(32.W)
  val trap = Bool()
  val halt = Bool()
  val intr = Bool()
  val mode = UInt(2.W)
  val ixl = UInt(2.W)
  val rs1Addr = UInt(5.W)
  val rs2Addr = UInt(5.W)
  val rs1Rdata = UInt(32.W)
  val rs2Rdata = UInt(32.W)
  val rdAddr = UInt(5.W)
  val rdWdata = UInt(32.W)
  val pcRdata = UInt(32.W)
  val pcWdata = UInt(32.W)
  val memAddr = UInt(32.W)
  val memRmask = UInt(4.W)
  val memWmask = UInt(4.W)
  val memRdata = UInt(32.W)
  val memWdata = UInt(32.W)
}

class CoreIO extends Bundle {
  val imem = new InstPort
  val dmem = new DataPort
  val rvfi = Output(new Rvfi)
}

abstract class CoreModule extends Module {
  val io: CoreIO
}

/** Load/store byte-lane helpers shared by both cores. */
object Lsu {
  def misaligned(size: UInt, off: UInt): Bool =
    (size === 1.U && off(0)) || (size === 2.U && off =/= 0.U)

  def storeData(size: UInt, d: UInt): UInt =
    MuxLookup(size, d)(Seq(0.U -> Fill(4, d(7, 0)), 1.U -> Fill(2, d(15, 0))))

  def mask(size: UInt, off: UInt): UInt =
    MuxLookup(size, "b1111".U(4.W))(
      Seq(0.U -> ("b0001".U(4.W) << off)(3, 0), 1.U -> ("b0011".U(4.W) << off)(3, 0))
    )

  def loadValue(funct3: UInt, off: UInt, word: UInt): UInt = {
    val s = word >> Cat(off, 0.U(3.W))
    MuxLookup(funct3, s)(
      Seq(
        0.U -> Cat(Fill(24, s(7)), s(7, 0)),
        1.U -> Cat(Fill(16, s(15)), s(15, 0)),
        4.U -> s(7, 0),
        5.U -> s(15, 0)
      )
    )
  }
}

/** Exception sources of one instruction, highest priority first, and the trap they raise. */
object Traps {
  def apply(causes: Seq[(Bool, (Int, UInt))]): (Bool, UInt, UInt) = (
    causes.map(_._1).reduce(_ || _),
    PriorityMux(causes.map { case (v, (k, _)) => v -> k.U(32.W) }),
    PriorityMux(causes.map { case (v, (_, t)) => v -> t })
  )
}

class FetchOut extends Bundle {
  val pc = UInt(32.W)
  val inst = UInt(32.W)
}

class DecodeOut extends Bundle {
  val pc = UInt(32.W)
  val inst = UInt(32.W)
  val rs1 = UInt(32.W)
  val rs2 = UInt(32.W)
  val imm = UInt(32.W)
  val ctrl = Fields.table.bundle
}

class Fetch extends Module {
  val io = IO(new Bundle {
    val next = Input(UInt(32.W))
    val imem = new InstPort
    val out = Output(new FetchOut)
  })
  val pc = RegInit(CoreParams.ResetVector.U(32.W))
  pc := io.next
  io.imem.addr := pc
  io.out.pc := pc
  io.out.inst := io.imem.data
}

class Decode extends Module {
  val io = IO(new Bundle {
    val in = Input(new FetchOut)
    val rs1Addr = Output(UInt(5.W))
    val rs2Addr = Output(UInt(5.W))
    val rs1Data = Input(UInt(32.W))
    val rs2Data = Input(UInt(32.W))
    val out = Output(new DecodeOut)
  })
  val inst = io.in.inst
  val ctrl = Fields.table.decode(inst)
  val imm = Module(new ImmGen)
  imm.io.inst := inst
  imm.io.kind := ctrl(ImmType)

  io.rs1Addr := inst(19, 15)
  io.rs2Addr := inst(24, 20)
  io.out.pc := io.in.pc
  io.out.inst := inst
  io.out.rs1 := io.rs1Data
  io.out.rs2 := io.rs2Data
  io.out.imm := imm.io.out
  io.out.ctrl := ctrl
}

/** ALU, branch condition and jump target for one instruction, given its operand values. */
class Execute extends Module {
  val io = IO(new Bundle {
    val pc = Input(UInt(32.W))
    val inst = Input(UInt(32.W))
    val imm = Input(UInt(32.W))
    val rs1 = Input(UInt(32.W))
    val rs2 = Input(UInt(32.W))
    val ctrl = Input(Fields.table.bundle)
    val alu = Output(UInt(32.W))
    val redirect = Output(Bool())
    val target = Output(UInt(32.W))
    val misaligned = Output(Bool())
  })
  val c = io.ctrl
  val alu = Module(new AluUnit)
  alu.io.op := c(AluOp)
  alu.io.a := Mux(c(ASrc) === ASel.Pc.U, io.pc, io.rs1)
  alu.io.b := Mux(c(BSrc) === BSel.Imm.U, io.imm, io.rs2)

  val br = Module(new BranchUnit)
  br.io.funct3 := io.inst(14, 12)
  br.io.a := io.rs1
  br.io.b := io.rs2

  val taken = c(Jal) || c(Jalr) || (c(Branch) && br.io.taken)
  io.alu := alu.io.out
  io.target := Mux(c(Jalr), Cat(alu.io.out(31, 1), 0.U(1.W)), io.pc + io.imm)
  io.misaligned := taken && io.target(1, 0) =/= 0.U
  io.redirect := taken && !io.misaligned
}
