package presage.core

import chisel3._
import chisel3.util._
import presage.core.Fields._

class IfId extends Bundle {
  val valid = Bool()
  val pc = UInt(32.W)
  val inst = UInt(32.W)
}

class IdEx extends Bundle {
  val valid = Bool()
  val pc = UInt(32.W)
  val inst = UInt(32.W)
  val rs1 = UInt(32.W)
  val rs2 = UInt(32.W)
  val imm = UInt(32.W)
  val ctrl = Fields.table.bundle
}

class ExMem extends Bundle {
  val valid = Bool()
  val pc = UInt(32.W)
  val inst = UInt(32.W)
  val ctrl = Fields.table.bundle
  val addr = UInt(32.W) // ALU output: memory address or result
  val result = UInt(32.W) // value written to rd, unless a load or CSR read
  val rs1 = UInt(32.W) // operand values after forwarding
  val rs2 = UInt(32.W)
  val target = UInt(32.W)
  val misTarget = Bool()
  val next = UInt(32.W) // next PC when no trap
  val rqshift = UInt(32.W) // rqshift as read in EX, for RVFI
}

class MemWb(xrq: Boolean) extends Bundle {
  val wen = Bool()
  val rd = UInt(5.W)
  val wdata = UInt(32.W)
  val rvfi = new Rvfi(xrq)
}

/** Five-stage RV32I pipeline: IF, ID, EX, MEM, WB.
  *
  *   - Memory reads are synchronous. The fetch address is the PC the IF stage will hold next cycle;
  *     the load address is issued in EX and the data used in MEM.
  *   - Results forward from EX/MEM and MEM/WB into EX; the register file passes WB's write through
  *     to ID. A load or CSR read followed by a use stalls one cycle.
  *   - Branches and jumps resolve in EX, predicted not taken: a taken one flushes IF and ID.
  *   - Exceptions, CSR accesses and mret take effect in MEM, the single commit point, and flush
  *     every younger instruction. Nothing architectural changes before MEM.
  *   - With Xrq, rq.mulsr reads rqshift in EX. It waits in ID while a CSR instruction is in EX, so
  *     that instruction has committed by the time rq.mulsr reads.
  *   - With an iterative multiply/divide unit (CoreConfig.iterative), an M instruction or Xrq
  *     multiply holds EX until the unit is done: IF and ID wait and MEM receives bubbles. A trap or
  *     mret in MEM squashes it like any younger instruction.
  */
class PipelinedCore(cfg: CoreConfig = CoreConfig()) extends CoreModule {
  val io = IO(new CoreIO(cfg))

  val ifid = RegInit(0.U.asTypeOf(new IfId))
  val idex = RegInit(0.U.asTypeOf(new IdEx))
  val exmem = RegInit(0.U.asTypeOf(new ExMem))
  val memwb = RegInit(0.U.asTypeOf(new MemWb(cfg.xrq)))

  val rf = Module(new RegFile(bypass = true))
  val csr = Module(new CsrFile(cfg))

  // Signals from later stages that steer earlier ones
  val memRedirect = Wire(Bool())
  val memTarget = Wire(UInt(32.W))
  val exRedirect = Wire(Bool())
  val exTarget = Wire(UInt(32.W))
  val stall = Wire(Bool())
  val exBusy = Wire(Bool()) // EX holds a multi-cycle instruction

  // ---------------- IF ----------------
  val pc = RegInit(CoreParams.ResetVector.U(32.W))
  val pcNext = MuxCase(
    pc + 4.U,
    Seq(memRedirect -> memTarget, exRedirect -> exTarget, (stall || exBusy) -> pc)
  )
  pc := pcNext
  io.imem.addr := Mux(reset.asBool, CoreParams.ResetVector.U, pcNext)

  when(memRedirect || exRedirect) {
    ifid.valid := false.B
  }.elsewhen(!stall && !exBusy) {
    ifid.valid := true.B
    ifid.pc := pc
    ifid.inst := io.imem.data
  }

  // ---------------- ID ----------------
  val idInst = ifid.inst
  val idCtrl = Fields.tableFor(cfg).decode(idInst)
  val immGen = Module(new ImmGen)
  immGen.io.inst := idInst
  immGen.io.kind := idCtrl(ImmType)
  val idRs1 = idInst(19, 15)
  val idRs2 = idInst(24, 20)
  rf.io.rs1 := idRs1
  rf.io.rs2 := idRs2

  // A load or CSR read in EX produces its value in MEM: a dependent instruction waits a cycle.
  val exRd = idex.inst(11, 7)
  val exLateData = idex.valid && idex.ctrl(RegWrite) && (idex.ctrl(MemRead) || idex.ctrl(Csr))
  val useStall = exLateData && exRd =/= 0.U &&
    ((idCtrl(UsesRs1) && idRs1 === exRd) || (idCtrl(UsesRs2) && idRs2 === exRd))
  val idMulsr = idCtrl(IsXrq) && idInst(14, 12) === Xrq.Op.Mulsr.U
  val csrStall = idMulsr && idex.valid && idex.ctrl(Csr)
  stall := ifid.valid && (useStall || csrStall)

  when(memRedirect) {
    idex.valid := false.B
  }.elsewhen(exBusy) {
    // EX keeps its instruction (and its forwarded operands, below)
  }.elsewhen(exRedirect || stall) {
    idex.valid := false.B
  }.otherwise {
    idex.valid := ifid.valid
    idex.pc := ifid.pc
    idex.inst := idInst
    idex.rs1 := rf.io.rd1
    idex.rs2 := rf.io.rd2
    idex.imm := immGen.io.out
    idex.ctrl := idCtrl
  }

  // ---------------- EX ----------------
  val exRs1Addr = idex.inst(19, 15)
  val exRs2Addr = idex.inst(24, 20)
  val memRd = exmem.inst(11, 7)
  val memFwdOk = exmem.valid && exmem.ctrl(RegWrite) && !exmem.ctrl(MemRead) && !exmem.ctrl(Csr)
  // Forwarding selects: from EX/MEM (the younger producer) first, then MEM/WB. The trace port
  // reports these same signals.
  private def fromMem(addr: UInt) = addr =/= 0.U && memFwdOk && memRd === addr
  private def fromWb(addr: UInt) = addr =/= 0.U && memwb.wen && memwb.rd === addr
  val rs1FromMem = fromMem(exRs1Addr)
  val rs1FromWb = fromWb(exRs1Addr)
  val rs2FromMem = fromMem(exRs2Addr)
  val rs2FromWb = fromWb(exRs2Addr)
  val exRs1 = Mux(rs1FromMem, exmem.result, Mux(rs1FromWb, memwb.wdata, idex.rs1))
  val exRs2 = Mux(rs2FromMem, exmem.result, Mux(rs2FromWb, memwb.wdata, idex.rs2))
  // While EX waits, the stages its operands were forwarded from drain; keep the forwarded values,
  // which RVFI reports when the instruction retires.
  when(exBusy) {
    idex.rs1 := exRs1
    idex.rs2 := exRs2
  }

  val ex = Module(new Execute(cfg))
  ex.io.valid := idex.valid
  ex.io.kill := memRedirect
  ex.io.pc := idex.pc
  ex.io.inst := idex.inst
  ex.io.imm := idex.imm
  ex.io.rs1 := exRs1
  ex.io.rs2 := exRs2
  ex.io.ctrl := idex.ctrl
  ex.io.rqshift := csr.io.rqshift

  exBusy := idex.valid && ex.io.busy && !memRedirect
  exRedirect := idex.valid && ex.io.redirect && !memRedirect
  exTarget := ex.io.target
  io.dmem.raddr := ex.io.alu

  exmem.valid := idex.valid && !memRedirect && !exBusy
  exmem.pc := idex.pc
  exmem.inst := idex.inst
  exmem.ctrl := idex.ctrl
  exmem.addr := ex.io.alu
  exmem.result := Mux(idex.ctrl(WbSel) === Wb.Pc4.U, idex.pc + 4.U, ex.io.result)
  exmem.rs1 := exRs1
  exmem.rs2 := exRs2
  exmem.target := ex.io.target
  exmem.misTarget := ex.io.misaligned
  exmem.next := Mux(ex.io.redirect, ex.io.target, idex.pc + 4.U)
  exmem.rqshift := csr.io.rqshift

  // ---------------- MEM (commit point) ----------------
  val m = exmem
  val mc = m.ctrl
  val funct3 = m.inst(14, 12)
  val size = funct3(1, 0)
  val off = m.addr(1, 0)
  val mis = Lsu.misaligned(size, off)

  val zimm = m.inst(19, 15)
  csr.io.addr := m.inst(31, 20)
  csr.io.cmd := funct3(1, 0)
  csr.io.src := Mux(funct3(2), zimm.pad(32), m.rs1)
  csr.io.writes := funct3(1, 0) === 1.U || zimm =/= 0.U

  val illegal = !mc(Legal) || (mc(Csr) && csr.io.illegal)
  val (anyExc, cause, tval) = Traps(
    Seq(
      illegal -> (Cause.IllegalInst, m.inst),
      mc(Ebreak) -> (Cause.Breakpoint, m.pc),
      mc(Ecall) -> (Cause.EcallM, 0.U(32.W)),
      m.misTarget -> (Cause.InstMisaligned, m.target),
      (mc(MemRead) && mis) -> (Cause.LoadMisaligned, m.addr),
      (mc(MemWrite) && mis) -> (Cause.StoreMisaligned, m.addr)
    )
  )
  val trap = m.valid && anyExc
  val mret = m.valid && mc(Mret) && !trap

  csr.io.trap.valid := trap
  csr.io.trap.bits.pc := m.pc
  csr.io.trap.bits.cause := cause
  csr.io.trap.bits.tval := tval
  csr.io.mret := mret
  csr.io.wen := m.valid && mc(Csr) && !trap

  memRedirect := trap || mret
  memTarget := Mux(trap, csr.io.mtvec, csr.io.mepc)

  val mask = Lsu.mask(size, off)
  val store = m.valid && mc(MemWrite) && !trap
  val load = m.valid && mc(MemRead) && !trap
  io.dmem.waddr := m.addr
  io.dmem.wdata := Lsu.storeData(size, m.rs2)
  io.dmem.wmask := mask
  io.dmem.wen := store

  val loadData = Lsu.loadValue(funct3, off, io.dmem.rdata)
  val wdata = MuxLookup(mc(WbSel), m.result)(
    Seq(Wb.Mem.U -> loadData, Wb.Csr.U -> csr.io.rdata)
  )
  val rd = m.inst(11, 7)
  val wen = m.valid && mc(RegWrite) && !trap && rd =/= 0.U

  memwb.wen := wen
  memwb.rd := rd
  memwb.wdata := wdata

  val r = memwb.rvfi
  r.valid := m.valid
  r.order := 0.U
  r.insn := m.inst
  r.trap := trap
  r.halt := false.B
  r.intr := false.B
  r.mode := 3.U
  r.ixl := 1.U
  r.rs1Addr := Mux(mc(UsesRs1), m.inst(19, 15), 0.U)
  r.rs2Addr := Mux(mc(UsesRs2), m.inst(24, 20), 0.U)
  r.rs1Rdata := Mux(mc(UsesRs1), m.rs1, 0.U)
  r.rs2Rdata := Mux(mc(UsesRs2), m.rs2, 0.U)
  r.rdAddr := Mux(wen, rd, 0.U)
  r.rdWdata := Mux(wen, wdata, 0.U)
  r.pcRdata := m.pc
  r.pcWdata := Mux(memRedirect, memTarget, m.next)
  r.memAddr := Mux(load || store, Cat(m.addr(31, 2), 0.U(2.W)), 0.U)
  r.memRmask := Mux(load, mask, 0.U)
  r.memWmask := Mux(store, mask, 0.U)
  r.memRdata := Mux(load, io.dmem.rdata, 0.U)
  r.memWdata := Mux(store, io.dmem.wdata, 0.U)
  r.csrRqshift.foreach { f =>
    val csrHit = m.valid && mc(Csr) && !trap && m.inst(31, 20) === CsrAddr.Rqshift.U
    val mulsr = m.valid && mc(IsXrq) && funct3 === Xrq.Op.Mulsr.U && !trap
    val write = csrHit && csr.io.writes
    f.rmask := Mux(csrHit || mulsr, ~0.U(32.W), 0.U)
    f.rdata := Mux(csrHit, csr.io.rqshift, Mux(mulsr, m.rqshift, 0.U))
    f.wmask := Mux(write, ~0.U(32.W), 0.U)
    f.wdata := Mux(write, csr.io.wdata, 0.U)
  }

  // ---------------- WB ----------------
  rf.io.wen := memwb.wen
  rf.io.rd := memwb.rd
  rf.io.wdata := memwb.wdata

  io.rvfi.foreach { r =>
    val order = RegInit(0.U(64.W))
    when(memwb.rvfi.valid)(order := order + 1.U)
    r := memwb.rvfi
    r.order := order
  }

  // ---------------- Trace (CoreConfig.trace) ----------------
  io.trace.foreach { t =>
    def slot(s: StageSlot, valid: Bool, pc: UInt, inst: UInt): Unit = {
      s.valid := valid
      s.pc := pc
      s.inst := inst
    }
    slot(t.fetch, !reset.asBool, pc, io.imem.data)
    slot(t.decode, ifid.valid, ifid.pc, ifid.inst)
    slot(t.execute, idex.valid, idex.pc, idex.inst)
    slot(t.memory, exmem.valid, exmem.pc, exmem.inst)
    slot(t.writeback, memwb.rvfi.valid, memwb.rvfi.pcRdata, memwb.rvfi.insn)
    t.stall := stall
    t.exRedirect := exRedirect
    t.memRedirect := memRedirect
    t.trap := trap
    def source(used: Bool, mem: Bool, wb: Bool): UInt =
      Mux(!idex.valid || !used, 0.U, Mux(mem, 1.U, Mux(wb, 2.U, 0.U)))
    t.fwdRs1 := source(idex.ctrl(UsesRs1), rs1FromMem, rs1FromWb)
    t.fwdRs2 := source(idex.ctrl(UsesRs2), rs2FromMem, rs2FromWb)
    t.exBusy := exBusy
  }
}
