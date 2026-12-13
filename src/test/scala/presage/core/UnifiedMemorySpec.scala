package presage.core

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.freespec.AnyFreeSpec

class UnifiedMemorySpec extends AnyFreeSpec with ChiselSim {
  "byte-masked stores change only their lanes" in {
    simulate(new UnifiedMemory(64)) { dut =>
      val cases = Seq(
        1 -> 0x123456aaL,
        2 -> 0x1234aa78L,
        4 -> 0x12aa5678L,
        8 -> 0xaa345678L,
        3 -> 0x1234aaaaL,
        12 -> 0xaaaa5678L,
        15 -> 0xaaaaaaaaL
      )
      for ((mask, want) <- cases) {
        dut.io.data.wen.poke(false.B)
        dut.io.load.valid.poke(true.B)
        dut.io.load.bits.addr.poke(4.U)
        dut.io.load.bits.data.poke(0x12345678L.U)
        dut.clock.step()
        dut.io.load.valid.poke(false.B)
        dut.io.data.waddr.poke(4.U)
        dut.io.data.wdata.poke(0xaaaaaaaaL.U)
        dut.io.data.wmask.poke(mask.U)
        dut.io.data.wen.poke(true.B)
        dut.clock.step()
        dut.io.data.wen.poke(false.B)
        dut.io.data.raddr.poke(4.U)
        dut.io.data.rdata.expect(BigInt(want), s"mask $mask")
      }
    }
  }

  "the load port wins over a simultaneous store" in {
    simulate(new UnifiedMemory(64)) { dut =>
      dut.io.load.valid.poke(true.B)
      dut.io.load.bits.addr.poke(8.U)
      dut.io.load.bits.data.poke(0x11111111L.U)
      dut.io.data.waddr.poke(8.U)
      dut.io.data.raddr.poke(8.U)
      dut.io.data.wdata.poke(0x22222222L.U)
      dut.io.data.wmask.poke(15.U)
      dut.io.data.wen.poke(true.B)
      dut.clock.step()
      dut.io.load.valid.poke(false.B)
      dut.io.data.wen.poke(false.B)
      dut.io.data.rdata.expect(BigInt(0x11111111L))
    }
  }

  "synchronous read returns data a cycle later, and new data for a word written that cycle" in {
    simulate(new UnifiedMemory(64, syncRead = true)) { dut =>
      dut.io.load.valid.poke(true.B)
      dut.io.load.bits.addr.poke(4.U)
      dut.io.load.bits.data.poke(0x12345678L.U)
      dut.io.data.wen.poke(false.B)
      dut.clock.step()
      dut.io.load.valid.poke(false.B)
      dut.io.data.raddr.poke(4.U)
      dut.clock.step()
      dut.io.data.rdata.expect(BigInt(0x12345678L))
      dut.io.data.waddr.poke(4.U)
      dut.io.data.wdata.poke(0xaaaaaaaaL.U)
      dut.io.data.wmask.poke(2.U)
      dut.io.data.wen.poke(true.B)
      dut.clock.step()
      dut.io.data.wen.poke(false.B)
      dut.io.data.rdata.expect(BigInt(0x1234aa78L), "read during write")
    }
  }
}
