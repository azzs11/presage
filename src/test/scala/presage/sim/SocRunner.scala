package presage.sim

import chisel3._
import chisel3.simulator.PeekPokeAPI._
import presage.core.{CoreParams, Soc}

/** Exit code as written to tohost (0 is a pass) and cycles until that store, inclusive. */
final case class RunResult(code: Long, cycles: Long)

object SocRunner {
  private val Base = CoreParams.ResetVector.toLong

  /** Words to write into memory: the whole memory zeroed, then every loadable segment. */
  def image(elf: Elf, memBytes: Int): Array[Long] = {
    val words = new Array[Long](memBytes / 4)
    for (seg <- elf.segments; (byte, i) <- seg.bytes.zipWithIndex) {
      val addr = seg.addr + i
      require(
        addr >= Base && addr < Base + memBytes,
        f"segment byte at 0x$addr%08x is outside memory"
      )
      val w = ((addr - Base) / 4).toInt
      val shift = 8 * ((addr - Base) % 4).toInt
      words(w) = words(w) & ~(0xffL << shift) | ((byte & 0xffL) << shift)
    }
    words
  }

  /** Load the program with the core held in reset, release it, and run until tohost is written. */
  def run(dut: Soc, elf: Elf, memBytes: Int, maxCycles: Long): RunResult = {
    val tohost = elf.symbols.getOrElse("tohost", sys.error("program has no tohost symbol"))
    require(elf.entry == Base, f"entry 0x${elf.entry}%08x is not the reset vector")

    dut.reset.poke(true.B)
    dut.io.load.valid.poke(true.B)
    for ((word, i) <- image(elf, memBytes).zipWithIndex) {
      dut.io.load.bits.addr.poke((Base + 4L * i).U(32.W))
      dut.io.load.bits.data.poke(word.U(32.W))
      dut.clock.step()
    }
    dut.io.load.valid.poke(false.B)
    dut.clock.step()
    dut.reset.poke(false.B)

    var cycles = 0L
    while (true) {
      if (cycles >= maxCycles) sys.error(s"no tohost write after $maxCycles cycles")
      cycles += 1
      val store = dut.io.store
      if (store.valid.peekBoolean() && store.bits.addr.peekValue().asBigInt == tohost) {
        val v = store.bits.data.peekValue().asBigInt.toLong
        if (v != 0) {
          require((v & 1) == 1, s"tohost value $v is not an exit code")
          return RunResult(v >> 1, cycles)
        }
      }
      dut.clock.step()
    }
    throw new IllegalStateException("unreachable")
  }
}
