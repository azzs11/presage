package presage.core

import chisel3._
import chisel3.util._
import presage.core.Fields._

object CoreParams {
  val ResetVector = BigInt("80000000", 16)
}

/** Build-time options shared by both cores.
  *
  * @param m
  *   the M extension (multiply and divide)
  * @param xrq
  *   the Xrq requantization instructions and the rqshift CSR
  * @param altops
  *   for riscv-formal only: XrqUnit's multiplier and MulDivUnit's results are replaced (see those
  *   units)
  * @param trace
  *   a port showing every pipeline stage each cycle, for the web view (pipelined core only); off,
  *   it changes nothing in the generated hardware
  * @param iterative
  *   M instructions and the Xrq multiplies in IterMulDivUnit, which holds the instruction in EX
  *   until done; otherwise in the combinational MulDivUnit and XrqUnit
  * @param rvfi
  *   the RVFI port (riscv-formal); off, its registers have no reader and synthesis removes them,
  *   for area comparisons with cores built without it
  */
final case class CoreConfig(
    m: Boolean = false,
    xrq: Boolean = false,
    altops: Boolean = false,
    trace: Boolean = false,
    iterative: Option[IterParams] = None,
    rvfi: Boolean = true
) {

  /** Whether any instruction can take more than one cycle in EX. */
  def multiCycle: Boolean = iterative.isDefined && (m || xrq)
}

/** IterMulDivUnit's bits of multiplier and quotient per cycle. */
final case class IterParams(mulBits: Int, divBits: Int)

/** One pipeline stage's contents in a cycle. */
class StageSlot extends Bundle {
  val valid = Bool()
  val pc = UInt(32.W)
  val inst = UInt(32.W)
}

/** The pipelined core's state in one cycle, for tracing. `fetch` holds the instruction word that
  * arrives this cycle; a redirect squashes fetch and decode (exRedirect) or also execute
  * (memRedirect, a trap or mret). Forwarding sources: 0 register file, 1 EX/MEM, 2 MEM/WB.
  * `exBusy`: EX holds a multi-cycle instruction (the iterative unit) this cycle.
  */
class PipeTrace extends Bundle {
  val fetch = new StageSlot
  val decode = new StageSlot
  val execute = new StageSlot
  val memory = new StageSlot
  val writeback = new StageSlot
  val stall = Bool()
  val exRedirect = Bool()
  val memRedirect = Bool()
  val trap = Bool()
  val fwdRs1 = UInt(2.W)
  val fwdRs2 = UInt(2.W)
  val exBusy = Bool()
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

/** RVFI channel of one CSR: masks of the bits read and written, and their values. */
class RvfiCsr extends Bundle {
  val rmask = UInt(32.W)
  val wmask = UInt(32.W)
  val rdata = UInt(32.W)
  val wdata = UInt(32.W)
}

/** RISC-V Formal Interface: one retired instruction (or trap) per valid cycle. Memory fields use
  * word-aligned addresses with byte-lane masks.
  */
class Rvfi(xrq: Boolean = false) extends Bundle {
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
  val csrRqshift = if (xrq) Some(new RvfiCsr) else None
}

class CoreIO(cfg: CoreConfig = CoreConfig()) extends Bundle {
  val imem = new InstPort
  val dmem = new DataPort
  val rvfi = Option.when(cfg.rvfi)(Output(new Rvfi(cfg.xrq)))
  val trace = Option.when(cfg.trace)(Output(new PipeTrace))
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

class Decode(cfg: CoreConfig = CoreConfig()) extends Module {
  val io = IO(new Bundle {
    val in = Input(new FetchOut)
    val rs1Addr = Output(UInt(5.W))
    val rs2Addr = Output(UInt(5.W))
    val rs1Data = Input(UInt(32.W))
    val rs2Data = Input(UInt(32.W))
    val out = Output(new DecodeOut)
  })
  val inst = io.in.inst
  val ctrl = Fields.tableFor(cfg).decode(inst)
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
class Execute(cfg: CoreConfig = CoreConfig()) extends Module {
  val io = IO(new Bundle {
    val valid = Input(Bool()) // an instruction is in EX
    val kill = Input(Bool()) // it is being squashed
    val pc = Input(UInt(32.W))
    val inst = Input(UInt(32.W))
    val imm = Input(UInt(32.W))
    val rs1 = Input(UInt(32.W))
    val rs2 = Input(UInt(32.W))
    val ctrl = Input(Fields.table.bundle)
    val rqshift = Input(UInt(32.W))
    val alu = Output(UInt(32.W)) // address for loads and stores
    val result = Output(UInt(32.W)) // value for rd, unless a load, CSR read or jump
    val busy = Output(Bool()) // the instruction needs more cycles in EX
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
  io.result := alu.io.out
  io.busy := false.B
  val funct3 = io.inst(14, 12)
  if (cfg.xrq) {
    val rq = Module(new XrqUnit(cfg.altops, withMul = !cfg.multiCycle))
    rq.io.op := funct3
    rq.io.a := io.rs1
    rq.io.b := io.rs2
    rq.io.rqshift := io.rqshift
    when(c(IsXrq))(io.result := rq.io.out)
  }
  if (cfg.m && !cfg.multiCycle) {
    val md = Module(new MulDivUnit(cfg.altops))
    md.io.op := funct3
    md.io.a := io.rs1
    md.io.b := io.rs2
    when(c(IsMulDiv))(io.result := md.io.out)
  }
  cfg.iterative.filter(_ => cfg.multiCycle).foreach { p =>
    val unit = Module(new IterMulDivUnit(p.mulBits, p.divBits, cfg.altops))
    val xrqMul = c(IsXrq) && (funct3 === Xrq.Op.Mulh.U || funct3 === Xrq.Op.Mulsr.U)
    val long = io.valid && (xrqMul || (if (cfg.m) c(IsMulDiv) else false.B))
    unit.io.req := long
    unit.io.xrq := c(IsXrq)
    unit.io.op := funct3
    unit.io.a := io.rs1
    unit.io.b := io.rs2
    unit.io.rqshift := io.rqshift
    unit.io.kill := io.kill
    io.busy := long && !unit.io.done
    when(long)(io.result := unit.io.out)
  }
  io.target := Mux(c(Jalr), Cat(alu.io.out(31, 1), 0.U(1.W)), io.pc + io.imm)
  io.misaligned := taken && io.target(1, 0) =/= 0.U
  io.redirect := taken && !io.misaligned
}
