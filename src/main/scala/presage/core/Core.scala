package presage.core

import chisel3._
import chisel3.util._
import presage.core.Fields._

/** Single-cycle RV32I core with machine-mode traps. Needs combinational-read memory.
  *
  * With an iterative multiply/divide unit (CoreConfig.iterative), an M instruction or Xrq multiply
  * takes several cycles: the core holds its PC and the fetched instruction word, and retires the
  * instruction in the cycle the unit finishes.
  */
class SingleCycleCore(cfg: CoreConfig = CoreConfig()) extends CoreModule {
  require(!cfg.trace, "only the pipelined core has a trace port")
  val io = IO(new CoreIO(cfg))

  val fetch = Module(new Fetch)
  val dec = Module(new Decode(cfg))
  val ex = Module(new Execute(cfg))
  val rf = Module(new RegFile(bypass = false))
  val csr = Module(new CsrFile(cfg))

  io.imem <> fetch.io.imem
  dec.io.in := fetch.io.out
  // While a multi-cycle instruction waits, keep its word rather than refetching it.
  val busy = Wire(Bool())
  if (cfg.multiCycle) {
    val held = RegNext(busy, false.B)
    val heldInst = Reg(UInt(32.W))
    when(held)(dec.io.in.inst := heldInst)
    heldInst := dec.io.in.inst
  }
  rf.io.rs1 := dec.io.rs1Addr
  rf.io.rs2 := dec.io.rs2Addr
  dec.io.rs1Data := rf.io.rd1
  dec.io.rs2Data := rf.io.rd2

  val d = dec.io.out
  val c = d.ctrl
  val inst = d.inst
  val funct3 = inst(14, 12)
  val size = funct3(1, 0)

  ex.io.valid := true.B
  ex.io.kill := false.B
  ex.io.pc := d.pc
  ex.io.inst := inst
  ex.io.imm := d.imm
  ex.io.rs1 := d.rs1
  ex.io.rs2 := d.rs2
  ex.io.ctrl := c
  ex.io.rqshift := csr.io.rqshift

  // CSR access
  val zimm = inst(19, 15)
  csr.io.addr := inst(31, 20)
  csr.io.cmd := funct3(1, 0)
  csr.io.src := Mux(funct3(2), zimm.pad(32), d.rs1)
  csr.io.writes := funct3(1, 0) === 1.U || zimm =/= 0.U

  // Memory access
  val addr = ex.io.alu
  val off = addr(1, 0)
  val mis = Lsu.misaligned(size, off)
  val loadMis = c(MemRead) && mis
  val storeMis = c(MemWrite) && mis

  val illegal = !c(Legal) || (c(Csr) && csr.io.illegal)
  val (trap, cause, tval) = Traps(
    Seq(
      illegal -> (Cause.IllegalInst, inst),
      c(Ebreak) -> (Cause.Breakpoint, d.pc),
      c(Ecall) -> (Cause.EcallM, 0.U(32.W)),
      ex.io.misaligned -> (Cause.InstMisaligned, ex.io.target),
      loadMis -> (Cause.LoadMisaligned, addr),
      storeMis -> (Cause.StoreMisaligned, addr)
    )
  )

  val mask = Lsu.mask(size, off)
  io.dmem.raddr := addr
  io.dmem.waddr := addr
  io.dmem.wdata := Lsu.storeData(size, d.rs2)
  io.dmem.wmask := mask
  io.dmem.wen := c(MemWrite) && !trap
  val loadData = Lsu.loadValue(funct3, off, io.dmem.rdata)

  csr.io.trap.valid := trap
  csr.io.trap.bits.pc := d.pc
  csr.io.trap.bits.cause := cause
  csr.io.trap.bits.tval := tval
  csr.io.mret := c(Mret) && !trap
  csr.io.wen := c(Csr) && !trap

  // Write-back
  val wdata = MuxLookup(c(WbSel), ex.io.result)(
    Seq(Wb.Mem.U -> loadData, Wb.Pc4.U -> (d.pc + 4.U), Wb.Csr.U -> csr.io.rdata)
  )
  val rd = inst(11, 7)
  busy := ex.io.busy // long instructions never trap
  val wen = c(RegWrite) && !trap && rd =/= 0.U && !busy
  rf.io.wen := wen
  rf.io.rd := rd
  rf.io.wdata := wdata

  val next = MuxCase(
    d.pc + 4.U,
    Seq(trap -> csr.io.mtvec, c(Mret) -> csr.io.mepc, ex.io.redirect -> ex.io.target)
  )
  fetch.io.next := Mux(busy, d.pc, next)

  // Retirement: one instruction per cycle
  io.rvfi.foreach { r =>
    val order = RegInit(0.U(64.W))
    when(!busy)(order := order + 1.U)
    r.valid := !busy
    r.order := order
    r.insn := inst
    r.trap := trap
    r.halt := false.B
    r.intr := false.B
    r.mode := 3.U
    r.ixl := 1.U
    r.rs1Addr := Mux(c(UsesRs1), inst(19, 15), 0.U)
    r.rs2Addr := Mux(c(UsesRs2), inst(24, 20), 0.U)
    r.rs1Rdata := Mux(c(UsesRs1), d.rs1, 0.U)
    r.rs2Rdata := Mux(c(UsesRs2), d.rs2, 0.U)
    r.rdAddr := Mux(wen, rd, 0.U)
    r.rdWdata := Mux(wen, wdata, 0.U)
    r.pcRdata := d.pc
    r.pcWdata := next
    val access = (c(MemRead) || c(MemWrite)) && !trap
    r.memAddr := Mux(access, Cat(addr(31, 2), 0.U(2.W)), 0.U)
    r.memRmask := Mux(c(MemRead) && !trap, mask, 0.U)
    r.memWmask := Mux(c(MemWrite) && !trap, mask, 0.U)
    r.memRdata := Mux(c(MemRead) && !trap, io.dmem.rdata, 0.U)
    r.memWdata := Mux(c(MemWrite) && !trap, io.dmem.wdata, 0.U)
    r.csrRqshift.foreach { f =>
      val csrHit = c(Csr) && !trap && inst(31, 20) === CsrAddr.Rqshift.U
      val mulsr = c(IsXrq) && funct3 === Xrq.Op.Mulsr.U && !trap
      val write = csrHit && csr.io.writes
      f.rmask := Mux(csrHit || mulsr, ~0.U(32.W), 0.U)
      f.rdata := Mux(csrHit || mulsr, csr.io.rqshift, 0.U)
      f.wmask := Mux(write, ~0.U(32.W), 0.U)
      f.wdata := Mux(write, csr.io.wdata, 0.U)
    }
  }
}
