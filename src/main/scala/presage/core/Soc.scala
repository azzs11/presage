package presage.core

import chisel3._
import chisel3.util._

class LoadWord extends Bundle {
  val addr = UInt(32.W)
  val data = UInt(32.W)
}

class StoreEvent extends Bundle {
  val addr = UInt(32.W)
  val data = UInt(32.W)
  val mask = UInt(4.W)
}

/** Unified memory with one fetch port and one data port.
  *
  * With `syncRead`, reads return data the cycle after the address is given, as block RAM does, and
  * a read of a word written in the same cycle returns the new data. Otherwise reads are
  * combinational. Addresses wrap modulo the memory size. `load` writes a whole word and takes
  * priority over the data port.
  */
class UnifiedMemory(bytes: Int, syncRead: Boolean = false) extends Module {
  require(isPow2(bytes) && bytes >= 4)
  private val words = bytes / 4
  private val aw = log2Ceil(words)

  val io = IO(new Bundle {
    val inst = Flipped(new InstPort)
    val data = Flipped(new DataPort)
    val load = Flipped(Valid(new LoadWord))
  })

  private def index(a: UInt) = a(aw + 1, 2)
  private def bytesOf(w: UInt) = w.asTypeOf(Vec(4, UInt(8.W)))

  // One write port: the load port, when active, replaces the data port's request.
  private val load = io.load.valid
  private val wen = load || io.data.wen
  private val waddr = index(Mux(load, io.load.bits.addr, io.data.waddr))
  private val wdata = bytesOf(Mux(load, io.load.bits.data, io.data.wdata))
  private val wmask = Mux(load, "b1111".U(4.W), io.data.wmask).asBools

  if (syncRead) {
    val mem = SyncReadMem(words, Vec(4, UInt(8.W)), SyncReadMem.WriteFirst)
    io.inst.data := mem.read(index(io.inst.addr)).asUInt
    io.data.rdata := mem.read(index(io.data.raddr)).asUInt
    when(wen)(mem.write(waddr, wdata, wmask))
  } else {
    val mem = Mem(words, Vec(4, UInt(8.W)))
    io.inst.data := mem.read(index(io.inst.addr)).asUInt
    io.data.rdata := mem.read(index(io.data.raddr)).asUInt
    when(wen)(mem.write(waddr, wdata, wmask))
  }
}

sealed trait CoreKind
object CoreKind {
  case object SingleCycle extends CoreKind
  case object Pipelined extends CoreKind
  val all: Seq[CoreKind] = Seq(SingleCycle, Pipelined)
}

/** Core plus memory, with a load port for the testbench, a monitor of every store, the core's
  * retirement trace, and the number of cycles since reset (for testbenches that let the simulator
  * run freely between stores).
  */
class Soc(
    memBytes: Int = 64 * 1024,
    kind: CoreKind = CoreKind.Pipelined,
    cfg: CoreConfig = CoreConfig()
) extends Module {
  val io = IO(new Bundle {
    val load = Flipped(Valid(new LoadWord))
    val store = Valid(new StoreEvent)
    val rvfi = Option.when(cfg.rvfi)(Output(new Rvfi(cfg.xrq)))
    val trace = Option.when(cfg.trace)(Output(new PipeTrace))
    val cycle = Output(UInt(64.W))
  })
  val cycles = RegInit(0.U(64.W))
  cycles := cycles + 1.U
  io.cycle := cycles
  val core: CoreModule = kind match {
    case CoreKind.SingleCycle => Module(new SingleCycleCore(cfg))
    case CoreKind.Pipelined   => Module(new PipelinedCore(cfg))
  }
  val memory = Module(new UnifiedMemory(memBytes, syncRead = kind == CoreKind.Pipelined))

  memory.io.inst <> core.io.imem
  memory.io.data <> core.io.dmem
  memory.io.data.wen := core.io.dmem.wen && !reset.asBool
  memory.io.load := io.load
  io.rvfi.foreach(_ := core.io.rvfi.get)
  io.trace.foreach(_ := core.io.trace.get)

  io.store.valid := memory.io.data.wen
  io.store.bits.addr := core.io.dmem.waddr
  io.store.bits.data := core.io.dmem.wdata
  io.store.bits.mask := core.io.dmem.wmask
}
