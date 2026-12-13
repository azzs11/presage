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

class DataPort extends Bundle {
  val addr = Output(UInt(32.W))
  val wdata = Output(UInt(32.W))
  val wmask = Output(UInt(4.W))
  val wen = Output(Bool())
  val rdata = Input(UInt(32.W))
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

class Execute extends Module {
  val io = IO(new Bundle {
    val in = Input(new DecodeOut)
    val alu = Output(UInt(32.W))
    val redirect = Output(Bool())
    val target = Output(UInt(32.W))
    val misaligned = Output(Bool())
  })
  val c = io.in.ctrl
  val alu = Module(new AluUnit)
  alu.io.op := c(AluOp)
  alu.io.a := Mux(c(ASrc) === ASel.Pc.U, io.in.pc, io.in.rs1)
  alu.io.b := Mux(c(BSrc) === BSel.Imm.U, io.in.imm, io.in.rs2)

  val br = Module(new BranchUnit)
  br.io.funct3 := io.in.inst(14, 12)
  br.io.a := io.in.rs1
  br.io.b := io.in.rs2

  io.alu := alu.io.out
  io.target := Mux(c(Jalr), Cat(alu.io.out(31, 1), 0.U(1.W)), io.in.pc + io.in.imm)
  io.redirect := c(Jal) || c(Jalr) || (c(Branch) && br.io.taken)
  io.misaligned := io.redirect && io.target(1, 0) =/= 0.U
}

class MemoryAccess extends Module {
  val io = IO(new Bundle {
    val addr = Input(UInt(32.W))
    val storeData = Input(UInt(32.W))
    val funct3 = Input(UInt(3.W))
    val read = Input(Bool())
    val write = Input(Bool())
    val kill = Input(Bool())
    val dmem = new DataPort
    val loadData = Output(UInt(32.W))
    val loadMisaligned = Output(Bool())
    val storeMisaligned = Output(Bool())
  })
  val size = io.funct3(1, 0)
  val off = io.addr(1, 0)
  val misaligned = (size === 1.U && off(0)) || (size === 2.U && off =/= 0.U)
  io.loadMisaligned := io.read && misaligned
  io.storeMisaligned := io.write && misaligned

  val d = io.storeData
  io.dmem.addr := io.addr
  io.dmem.wdata := MuxLookup(size, d)(Seq(0.U -> Fill(4, d(7, 0)), 1.U -> Fill(2, d(15, 0))))
  io.dmem.wmask := MuxLookup(size, "b1111".U)(
    Seq(0.U -> ("b0001".U << off)(3, 0), 1.U -> ("b0011".U << off)(3, 0))
  )
  io.dmem.wen := io.write && !io.kill

  val shifted = io.dmem.rdata >> Cat(off, 0.U(3.W))
  io.loadData := MuxLookup(io.funct3, shifted)(
    Seq(
      0.U -> Cat(Fill(24, shifted(7)), shifted(7, 0)),
      1.U -> Cat(Fill(16, shifted(15)), shifted(15, 0)),
      4.U -> shifted(7, 0),
      5.U -> shifted(15, 0)
    )
  )
}

class WriteBack extends Module {
  val io = IO(new Bundle {
    val sel = Input(UInt(Wb.W.W))
    val alu = Input(UInt(32.W))
    val mem = Input(UInt(32.W))
    val pc = Input(UInt(32.W))
    val csr = Input(UInt(32.W))
    val wdata = Output(UInt(32.W))
  })
  io.wdata := MuxLookup(io.sel, io.alu)(
    Seq(Wb.Mem.U -> io.mem, Wb.Pc4.U -> (io.pc + 4.U), Wb.Csr.U -> io.csr)
  )
}
