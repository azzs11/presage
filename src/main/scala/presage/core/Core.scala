package presage.core

import chisel3._
import chisel3.util._
import presage.core.Fields._

/** Single-cycle RV32I core with machine-mode traps. */
class Core extends Module {
  val io = IO(new Bundle {
    val imem = new InstPort
    val dmem = new DataPort
  })

  val fetch = Module(new Fetch)
  val dec = Module(new Decode)
  val ex = Module(new Execute)
  val mem = Module(new MemoryAccess)
  val wb = Module(new WriteBack)
  val rf = Module(new RegFile)
  val csr = Module(new CsrFile)

  io.imem <> fetch.io.imem
  dec.io.in := fetch.io.out
  rf.io.rs1 := dec.io.rs1Addr
  rf.io.rs2 := dec.io.rs2Addr
  dec.io.rs1Data := rf.io.rd1
  dec.io.rs2Data := rf.io.rd2
  ex.io.in := dec.io.out

  val d = dec.io.out
  val c = d.ctrl
  val inst = d.inst
  val funct3 = inst(14, 12)

  // CSR access
  val zimm = inst(19, 15)
  csr.io.addr := inst(31, 20)
  csr.io.cmd := funct3(1, 0)
  csr.io.src := Mux(funct3(2), zimm.pad(32), d.rs1)
  csr.io.writes := funct3(1, 0) === 1.U || zimm =/= 0.U

  // Memory access
  mem.io.addr := ex.io.alu
  mem.io.storeData := d.rs2
  mem.io.funct3 := funct3
  mem.io.read := c(MemRead)
  mem.io.write := c(MemWrite)
  io.dmem <> mem.io.dmem

  // Exceptions, highest priority first
  val illegal = !c(Legal) || (c(Csr) && csr.io.illegal)
  val causes = Seq(
    illegal -> (Cause.IllegalInst, inst),
    c(Ebreak) -> (Cause.Breakpoint, d.pc),
    c(Ecall) -> (Cause.EcallM, 0.U(32.W)),
    ex.io.misaligned -> (Cause.InstMisaligned, ex.io.target),
    mem.io.loadMisaligned -> (Cause.LoadMisaligned, ex.io.alu),
    mem.io.storeMisaligned -> (Cause.StoreMisaligned, ex.io.alu)
  )
  val trap = causes.map(_._1).reduce(_ || _)
  mem.io.kill := trap

  csr.io.trap.valid := trap
  csr.io.trap.bits.pc := d.pc
  csr.io.trap.bits.cause := PriorityMux(causes.map { case (v, (k, _)) => v -> k.U(32.W) })
  csr.io.trap.bits.tval := PriorityMux(causes.map { case (v, (_, t)) => v -> t })
  csr.io.mret := c(Mret) && !trap
  csr.io.wen := c(Csr) && !trap

  // Write-back
  wb.io.sel := c(WbSel)
  wb.io.alu := ex.io.alu
  wb.io.mem := mem.io.loadData
  wb.io.pc := d.pc
  wb.io.csr := csr.io.rdata
  rf.io.wen := c(RegWrite) && !trap
  rf.io.rd := inst(11, 7)
  rf.io.wdata := wb.io.wdata

  // Next PC
  fetch.io.next := MuxCase(
    d.pc + 4.U,
    Seq(
      trap -> csr.io.mtvec,
      c(Mret) -> csr.io.mepc,
      ex.io.redirect -> ex.io.target
    )
  )
}
