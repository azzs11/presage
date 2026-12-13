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

/** Unified memory with one fetch port and one data port, both read combinationally.
  *
  * Addresses wrap modulo the memory size; the base address is implied by the high bits being
  * ignored. `load` writes a whole word and takes priority over the data port.
  */
class UnifiedMemory(bytes: Int) extends Module {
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

  val mem = Mem(words, Vec(4, UInt(8.W)))
  io.inst.data := mem.read(index(io.inst.addr)).asUInt
  io.data.rdata := mem.read(index(io.data.addr)).asUInt

  // One write port: the load port, when active, replaces the data port's request.
  val load = io.load.valid
  val waddr = Mux(load, io.load.bits.addr, io.data.addr)
  val wdata = Mux(load, io.load.bits.data, io.data.wdata)
  val wmask = Mux(load, "b1111".U(4.W), io.data.wmask)
  when(load || io.data.wen) {
    mem.write(index(waddr), bytesOf(wdata), wmask.asBools)
  }
}

/** Core plus memory, with a load port for the testbench and a monitor of every store. */
class Soc(memBytes: Int = 64 * 1024) extends Module {
  val io = IO(new Bundle {
    val load = Flipped(Valid(new LoadWord))
    val store = Valid(new StoreEvent)
  })
  val core = Module(new Core)
  val memory = Module(new UnifiedMemory(memBytes))

  memory.io.inst <> core.io.imem
  memory.io.data <> core.io.dmem
  memory.io.data.wen := core.io.dmem.wen && !reset.asBool
  memory.io.load := io.load

  io.store.valid := memory.io.data.wen
  io.store.bits.addr := core.io.dmem.addr
  io.store.bits.data := core.io.dmem.wdata
  io.store.bits.mask := core.io.dmem.wmask
}
