package presage.sim

import scala.collection.mutable.ArrayBuffer
import chisel3._
import chisel3.simulator.PeekPokeAPI._
import presage.core.{CoreParams, Soc}

/** One retired instruction as reported on RVFI. `cycle` is excluded from equality. */
final case class Retire(
    pc: Long,
    insn: Long,
    trap: Boolean,
    rs1Addr: Int,
    rs2Addr: Int,
    rs1Rdata: Long,
    rs2Rdata: Long,
    rdAddr: Int,
    rdWdata: Long,
    pcWdata: Long,
    memAddr: Long,
    memRmask: Int,
    memWmask: Int,
    memRdata: Long,
    memWdata: Long,
    rqshift: Option[Long] = None // rqshift as read, when the instruction read it
)(val cycle: Long) {
  override def toString: String =
    f"[$cycle%5d] pc=$pc%08x insn=$insn%08x trap=$trap rd=x$rdAddr=$rdWdata%08x " +
      f"next=$pcWdata%08x mem=$memAddr%08x r$memRmask%x/$memRdata%08x w$memWmask%x/$memWdata%08x"
}

/** Exit code written to tohost (0 is a pass), cycles from reset release to that store, and the
  * retirement trace up to and including the instruction that made it.
  */
final case class RunResult(code: Long, cycles: Long, trace: Vector[Retire])

object SocRunner {
  val Base = CoreParams.ResetVector.toLong
  val Drain = 8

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
}

/** Runs programs one after another on one simulated SoC. Before each program, memory is rewritten
  * only where it may differ from the new image: words whose loaded value differs, and every word
  * the previous program stored to. Each program therefore starts from exactly its own image, with
  * the rest of memory zero.
  */
class SocRunner(dut: Soc, memBytes: Int) {
  import SocRunner._
  private var loaded = Option.empty[Array[Long]]
  private val dirty = scala.collection.mutable.Set.empty[Int]

  private def u(d: UInt): Long = d.peekValue().asBigInt.toLong

  private def sample(cycle: Long): Option[Retire] = {
    val r = dut.io.rvfi.getOrElse(sys.error("a trace needs the RVFI port"))
    if (!r.valid.peekBoolean()) None
    else
      Some(
        Retire(
          u(r.pcRdata),
          u(r.insn),
          r.trap.peekBoolean(),
          u(r.rs1Addr).toInt,
          u(r.rs2Addr).toInt,
          u(r.rs1Rdata),
          u(r.rs2Rdata),
          u(r.rdAddr).toInt,
          u(r.rdWdata),
          u(r.pcWdata),
          u(r.memAddr),
          u(r.memRmask).toInt,
          u(r.memWmask).toInt,
          u(r.memRdata),
          u(r.memWdata),
          r.csrRqshift.flatMap(f => Option.when(u(f.rmask) != 0)(u(f.rdata)))
        )(cycle)
      )
  }

  /** Load the program with the core held in reset and release it; returns tohost's address. On
    * return the core is out of reset and no cycle has run.
    */
  private def start(elf: Elf): Long = {
    val tohost = elf.symbols.getOrElse("tohost", sys.error("program has no tohost symbol"))
    require(elf.entry == Base, f"entry 0x${elf.entry}%08x is not the reset vector")
    dut.reset.poke(true.B)
    dut.io.load.valid.poke(true.B)
    val next = image(elf, memBytes)
    for (i <- next.indices if loaded.forall(_(i) != next(i)) || dirty(i)) {
      dut.io.load.bits.addr.poke((Base + 4L * i).U(32.W))
      dut.io.load.bits.data.poke(next(i).U(32.W))
      dut.clock.step()
    }
    loaded = Some(next)
    dirty.clear()
    dut.io.load.valid.poke(false.B)
    dut.clock.step()
    dut.reset.poke(false.B)
    tohost
  }

  /** As `run` without a trace, but the simulator runs freely from one store to the next, so the
    * testbench only acts on stores: much faster for long programs. `onStore` gets the cycle number
    * (counted as `run` counts it), the address and the data of every store. The cycle numbers, exit
    * code and stores are the same as `run`'s (SocRunnerSpec).
    */
  def runStores(
      elf: Elf,
      maxCycles: Long,
      onStore: (Long, Long, Long) => Unit = (_, _, _) => ()
  ): RunResult = {
    val tohost = start(elf)
    var exit = Option.empty[(Long, Long)]
    while (exit.isEmpty) {
      val left = maxCycles - (u(dut.io.cycle) + 1)
      if (left < 0) sys.error(s"no tohost write after $maxCycles cycles")
      dut.clock.stepUntil(dut.io.store.valid, 1, math.min(left + 1, 1L << 20).toInt)
      if (dut.io.store.valid.peekBoolean()) {
        val cycle = u(dut.io.cycle) + 1 // the cycle `run` counts: 1 is the first after reset
        if (cycle > maxCycles) sys.error(s"no tohost write after $maxCycles cycles")
        val saddr = u(dut.io.store.bits.addr)
        val data = u(dut.io.store.bits.data)
        dirty += (((saddr - Base) & (memBytes - 1)) / 4).toInt
        onStore(cycle, saddr, data)
        if (saddr == tohost && data != 0) {
          require((data & 1) == 1, s"tohost value $data is not an exit code")
          exit = Some((data >> 1, cycle))
        }
        dut.clock.step()
      }
    }
    RunResult(exit.get._1, exit.get._2, Vector.empty)
  }

  /** Load the program with the core held in reset, release it, and run until tohost is written.
    * With `trace`, RVFI is sampled every cycle and a few extra cycles are run so that the tohost
    * store itself retires. `onCycle` is called every cycle, before the clock edge, with the cycle
    * number.
    */
  def run(
      elf: Elf,
      maxCycles: Long,
      trace: Boolean = false,
      onCycle: Long => Unit = _ => ()
  ): RunResult = {
    val tohost = start(elf)
    val retired = ArrayBuffer.empty[Retire]
    var cycles = 0L
    var exit = Option.empty[(Long, Long)]
    var drainLeft = Drain
    while (exit.isEmpty || (trace && drainLeft > 0)) {
      if (cycles >= maxCycles) sys.error(s"no tohost write after $maxCycles cycles")
      cycles += 1
      if (trace) sample(cycles).foreach(retired += _)
      onCycle(cycles)
      val store = dut.io.store
      val stored = store.valid.peekBoolean()
      val saddr = if (stored) u(store.bits.addr) else 0L
      if (stored) dirty += (((saddr - Base) & (memBytes - 1)) / 4).toInt
      if (exit.isEmpty) {
        if (stored && saddr == tohost) {
          val v = u(store.bits.data)
          if (v != 0) {
            require((v & 1) == 1, s"tohost value $v is not an exit code")
            exit = Some((v >> 1, cycles))
          }
        }
      } else drainLeft -= 1
      dut.clock.step()
    }

    val last =
      retired.indexWhere(r => r.memWmask != 0 && r.memAddr == (tohost & ~3L) && r.memWdata != 0)
    require(!trace || last >= 0, "the tohost store did not retire")
    RunResult(exit.get._1, exit.get._2, retired.take(last + 1).toVector)
  }
}
