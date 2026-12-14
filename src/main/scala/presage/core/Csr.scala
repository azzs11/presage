package presage.core

import chisel3._
import chisel3.util._

object CsrAddr {
  val Mstatus = 0x300
  val Misa = 0x301
  val Mie = 0x304
  val Mtvec = 0x305
  val Mstatush = 0x310
  val Mscratch = 0x340
  val Mepc = 0x341
  val Mcause = 0x342
  val Mtval = 0x343
  val Mip = 0x344
  val Mvendorid = 0xf11
  val Marchid = 0xf12
  val Mimpid = 0xf13
  val Mhartid = 0xf14
  val Tselect = 0x7a0
  val Tdata1 = 0x7a1
  val Tdata2 = 0x7a2
  val Rqshift = 0x7c0 // Xrq
}

object Cause {
  val InstMisaligned = 0
  val IllegalInst = 2
  val Breakpoint = 3
  val LoadMisaligned = 4
  val StoreMisaligned = 6
  val EcallM = 11
}

class TrapInfo extends Bundle {
  val pc = UInt(32.W)
  val cause = UInt(32.W)
  val tval = UInt(32.W)
}

/** Machine-mode CSRs for an M-only hart without interrupts.
  *
  * mstatus keeps MIE and MPIE; MPP reads as M. mie and mip read zero. mtvec is direct mode only.
  * The trigger CSRs exist but read zero, the encoding for a hart without debug triggers. With Xrq,
  * rqshift is a plain read/write register.
  */
class CsrFile(cfg: CoreConfig = CoreConfig()) extends Module {
  val io = IO(new Bundle {
    val addr = Input(UInt(12.W))
    val cmd = Input(UInt(2.W)) // funct3(1,0): 1 write, 2 set, 3 clear
    val src = Input(UInt(32.W))
    val writes = Input(Bool()) // instruction would write the CSR
    val wen = Input(Bool()) // commit the write (CSR instruction, no trap)
    val rdata = Output(UInt(32.W))
    val illegal = Output(Bool())
    val trap = Input(Valid(new TrapInfo))
    val mret = Input(Bool())
    val mtvec = Output(UInt(32.W))
    val mepc = Output(UInt(32.W))
    val rqshift = Output(UInt(32.W))
    val wdata = Output(UInt(32.W)) // value a CSR write stores
  })

  val mie = RegInit(false.B)
  val mpie = RegInit(false.B)
  val mtvec = RegInit(0.U(32.W))
  val mscratch = RegInit(0.U(32.W))
  val mepc = RegInit(0.U(32.W))
  val mcause = RegInit(0.U(32.W))
  val mtval = RegInit(0.U(32.W))
  val rqshift = RegInit(0.U(32.W))

  val mstatus = Cat(0.U(19.W), "b11".U(2.W), 0.U(3.W), mpie, 0.U(3.W), mie, 0.U(3.W))
  val misa = (BigInt("40000100", 16) | (if (cfg.m) BigInt(1) << 12 else 0)).U(32.W) // MXL=32, I, M

  val readable = Seq(
    CsrAddr.Mstatus -> mstatus,
    CsrAddr.Misa -> misa,
    CsrAddr.Mie -> 0.U,
    CsrAddr.Mtvec -> mtvec,
    CsrAddr.Mstatush -> 0.U,
    CsrAddr.Mscratch -> mscratch,
    CsrAddr.Mepc -> mepc,
    CsrAddr.Mcause -> mcause,
    CsrAddr.Mtval -> mtval,
    CsrAddr.Mip -> 0.U,
    CsrAddr.Mvendorid -> 0.U,
    CsrAddr.Marchid -> 0.U,
    CsrAddr.Mimpid -> 0.U,
    CsrAddr.Mhartid -> 0.U,
    // No debug triggers: tselect reads 0 and tdata1 reports type 0 (no trigger).
    CsrAddr.Tselect -> 0.U,
    CsrAddr.Tdata1 -> 0.U,
    CsrAddr.Tdata2 -> 0.U
  ) ++ (if (cfg.xrq) Seq(CsrAddr.Rqshift -> rqshift) else Nil)

  val known = readable.map { case (a, _) => io.addr === a.U }.reduce(_ || _)
  val readOnly = io.addr(11, 10) === "b11".U
  io.illegal := !known || (io.writes && readOnly)
  io.rdata := MuxLookup(io.addr, 0.U)(readable.map { case (a, v) => a.U -> v })

  val wdata = MuxLookup(io.cmd, io.src)(
    Seq(
      2.U -> (io.rdata | io.src),
      3.U -> (io.rdata & ~io.src)
    )
  )

  io.wdata := wdata

  when(io.trap.valid) {
    mepc := io.trap.bits.pc
    mcause := io.trap.bits.cause
    mtval := io.trap.bits.tval
    mpie := mie
    mie := false.B
  }.elsewhen(io.mret) {
    mie := mpie
    mpie := true.B
  }.elsewhen(io.wen && io.writes) {
    switch(io.addr) {
      is(CsrAddr.Mstatus.U) {
        mie := wdata(3)
        mpie := wdata(7)
      }
      is(CsrAddr.Mtvec.U)(mtvec := Cat(wdata(31, 2), 0.U(2.W)))
      is(CsrAddr.Mscratch.U)(mscratch := wdata)
      is(CsrAddr.Mepc.U)(mepc := Cat(wdata(31, 2), 0.U(2.W)))
      is(CsrAddr.Mcause.U)(mcause := wdata)
      is(CsrAddr.Mtval.U)(mtval := wdata)
    }
    if (cfg.xrq) {
      when(io.addr === CsrAddr.Rqshift.U)(rqshift := wdata)
    }
  }

  io.mtvec := mtvec
  io.mepc := mepc
  io.rqshift := rqshift
}
