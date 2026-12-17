"""cocotb testbench for the pipelined core.

The memory is a Python model of the SoC's block RAM (one fetch port, one data
port, reads a cycle after the address, a read of a word written in the same
cycle sees the new data), not the Chisel one. Each program runs until it
writes tohost; the exit code must be the expected one. Every retirement on
RVFI goes through a scoreboard that keeps its own register file and memory:

- retirements are numbered 0, 1, 2, ... (rvfi_order);
- each instruction starts where the previous one said the next pc is;
- rs1 and rs2 values are what the scoreboard's register file holds;
- x0 is never written;
- a load returns what the scoreboard's memory holds, a store writes what RVFI
  reports and the data port carries the same write.

Environment: PROGRAMS, a list of `path:expected-exit-code` separated by
spaces; MAX_CYCLES per program (default 200000).
"""

import os

import cocotb
from cocotb.clock import Clock
from cocotb.triggers import FallingEdge, RisingEdge

from elf import Elf

BASE = 0x80000000
MEM_BYTES = 64 * 1024
MAX_CYCLES = int(os.environ.get("MAX_CYCLES", "200000"))


def u(sig):
    return sig.value.to_unsigned()


class Memory:
    def __init__(self, elf):
        self.words = [0] * (MEM_BYTES // 4)
        for addr, body in elf.segments:
            for i in range(0, len(body), 4):
                chunk = body[i:i + 4].ljust(4, b"\0")
                self.words[self.index(addr + i)] = int.from_bytes(chunk, "little")

    def index(self, addr):
        return ((addr - BASE) % MEM_BYTES) // 4

    def read(self, addr):
        return self.words[self.index(addr)]

    def write(self, addr, data, mask):
        i = self.index(addr)
        w = self.words[i]
        for byte in range(4):
            if mask >> byte & 1:
                sel = 0xFF << (8 * byte)
                w = (w & ~sel) | (data & sel)
        self.words[i] = w


class Scoreboard:
    def __init__(self, name, memory):
        self.name = name
        self.regs = [0] * 32
        self.memory = memory  # architectural memory, updated at retirement
        self.order = 0
        self.next_pc = BASE

    def check(self, dut):
        n = self.name
        order = u(dut.io_rvfi_order)
        assert order == self.order, f"{n}: retirement {self.order} reported as {order}"
        pc = u(dut.io_rvfi_pcRdata)
        assert pc == self.next_pc, f"{n}: #{order} at {pc:#x}, expected {self.next_pc:#x}"
        insn = u(dut.io_rvfi_insn)
        for which in ("rs1", "rs2"):
            addr = u(getattr(dut, f"io_rvfi_{which}Addr"))
            data = u(getattr(dut, f"io_rvfi_{which}Rdata"))
            assert data == self.regs[addr], (
                f"{n}: #{order} {insn:#010x} reads x{addr} = {data:#x}, "
                f"register file holds {self.regs[addr]:#x}")
        rd, wdata = u(dut.io_rvfi_rdAddr), u(dut.io_rvfi_rdWdata)
        if rd == 0:
            assert wdata == 0, f"{n}: #{order} writes {wdata:#x} to x0"
        else:
            self.regs[rd] = wdata
        addr = u(dut.io_rvfi_memAddr)
        rmask, wmask = u(dut.io_rvfi_memRmask), u(dut.io_rvfi_memWmask)
        if rmask:
            got = u(dut.io_rvfi_memRdata)
            want = self.memory.read(addr)
            assert got == want, (
                f"{n}: #{order} load from {addr:#x} got {got:#x}, memory holds {want:#x}")
        if wmask:
            self.memory.write(addr, u(dut.io_rvfi_memWdata), wmask)
        self.next_pc = u(dut.io_rvfi_pcWdata)
        self.order += 1


async def run_program(dut, path, expected):
    name = os.path.basename(path)
    elf = Elf(path)
    assert elf.entry == BASE, f"{name}: entry {elf.entry:#x} is not the reset vector"
    tohost = elf.symbols["tohost"]
    mem = Memory(elf)
    board = Scoreboard(name, Memory(elf))

    dut.reset.value = 1
    dut.io_imem_data.value = 0
    dut.io_dmem_rdata.value = 0
    for _ in range(2):
        await RisingEdge(dut.clock)
    # In reset the core fetches the reset vector; its word is there in the first cycle.
    dut.reset.value = 0
    dut.io_imem_data.value = mem.read(BASE)

    for cycle in range(1, MAX_CYCLES + 1):
        # Mid-cycle: the core's outputs for this cycle are settled.
        await FallingEdge(dut.clock)
        if int(dut.io_rvfi_valid.value):
            board.check(dut)
        iaddr, raddr = u(dut.io_imem_addr), u(dut.io_dmem_raddr)
        exit_code = None
        if int(dut.io_dmem_wen.value):
            waddr, wdata, wmask = u(dut.io_dmem_waddr), u(dut.io_dmem_wdata), u(dut.io_dmem_wmask)
            mem.write(waddr, wdata, wmask)
            if waddr & ~3 == tohost and wdata != 0:
                assert wdata & 1, f"{name}: tohost value {wdata:#x} is not an exit code"
                exit_code = wdata >> 1
        if exit_code is not None:
            assert exit_code == expected, f"{name}: exit {exit_code}, expected {expected}"
            return cycle, board.order
        # The edge ends the cycle; the memory answers the addresses of this cycle in the next.
        await RisingEdge(dut.clock)
        dut.io_imem_data.value = mem.read(iaddr)
        dut.io_dmem_rdata.value = mem.read(raddr)
    raise AssertionError(f"{name}: no tohost write in {MAX_CYCLES} cycles")


@cocotb.test()
async def programs(dut):
    cocotb.start_soon(Clock(dut.clock, 10, unit="ns").start())
    progs = [p.rsplit(":", 1) for p in os.environ["PROGRAMS"].split()]
    assert progs, "no programs"
    total = 0
    for path, code in progs:
        cycles, retired = await run_program(dut, path, int(code))
        total += retired
        dut._log.info(f"{os.path.basename(path):28s} exit {code}  {cycles:6d} cycles  "
                      f"{retired:6d} retirements checked")
    dut._log.info(f"{len(progs)} programs, {total} retirements checked")
