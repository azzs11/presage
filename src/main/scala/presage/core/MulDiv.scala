package presage.core

import chisel3._
import chisel3.util._

/** Datapath of the M extension, combinational (decision: single-cycle MUL and DIV in EX).
  *
  * Division follows the RISC-V rules: x / 0 gives all ones and x % 0 gives x; MIN / -1 gives MIN
  * and MIN % -1 gives 0.
  *
  * With `altops` every result is replaced by riscv-formal's alternative operation for that
  * instruction ((rs1 + rs2) or (rs1 - rs2), XOR a per-instruction constant), as riscv-formal's
  * RISCV_FORMAL_ALTOPS models expect: its solvers cannot handle 32-bit multipliers and dividers in
  * reasonable time, and the checks then cover decode, operands and writeback. The arithmetic itself
  * is tested against Spike.
  */
class MulDivUnit(altops: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val op = Input(UInt(3.W)) // funct3
    val a = Input(UInt(32.W))
    val b = Input(UInt(32.W))
    val out = Output(UInt(32.W))
  })
  import MulDivUnit._
  private val a = io.a
  private val b = io.b

  val results: Seq[(Int, UInt)] =
    if (altops)
      AltOps.map { case (op, (add, mask)) =>
        op -> (Mux(add.B, a + b, a - b) ^ mask.U(32.W))
      }
    else {
      val ss = (a.asSInt * b.asSInt).asUInt // 64 bits
      val su = (a.asSInt * Cat(0.U(1.W), b).asSInt).asUInt(63, 0)
      val uu = a * b
      val Min = "h80000000".U(32.W)
      val Ones = "hffffffff".U(32.W)
      val zero = b === 0.U
      val overflow = a === Min && b === Ones
      val divS = Mux(zero, Ones, Mux(overflow, Min, (a.asSInt / b.asSInt).asUInt(31, 0)))
      val remS = Mux(zero, a, Mux(overflow, 0.U, (a.asSInt % b.asSInt).asUInt(31, 0)))
      val divU = Mux(zero, Ones, a / b)
      val remU = Mux(zero, a, a % b)
      Seq(
        Mul -> ss(31, 0),
        Mulh -> ss(63, 32),
        Mulhsu -> su(63, 32),
        Mulhu -> uu(63, 32),
        Div -> divS,
        Divu -> divU,
        Rem -> remS,
        Remu -> remU
      )
    }
  io.out := MuxLookup(io.op, 0.U)(results.map { case (op, v) => op.U -> v })
}

object MulDivUnit {
  val Mul = 0
  val Mulh = 1
  val Mulhsu = 2
  val Mulhu = 3
  val Div = 4
  val Divu = 5
  val Rem = 6
  val Remu = 7

  /** riscv-formal's RISCV_FORMAL_ALTOPS operations (insns/insn_*.v at the pinned commit): whether
    * the operands are added (else subtracted), and the low 32 bits of the XOR constant.
    */
  val AltOps: Seq[(Int, (Boolean, BigInt))] = Seq(
    Mul -> (true, BigInt("5876063e", 16)),
    Mulh -> (true, BigInt("f6583fb7", 16)),
    Mulhsu -> (false, BigInt("ecfbe137", 16)),
    Mulhu -> (true, BigInt("949ce5e8", 16)),
    Div -> (false, BigInt("7f8529ec", 16)),
    Divu -> (false, BigInt("10e8fd70", 16)),
    Rem -> (false, BigInt("8da68fa5", 16)),
    Remu -> (false, BigInt("3138d0e1", 16))
  )
}
