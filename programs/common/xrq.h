/* Xrq instructions (custom-0 opcode) for the assembler, and the rqshift CSR. */
#ifndef XRQ_ASM_H
#define XRQ_ASM_H

#define RQSHIFT 0x7c0
#define RQ_MULH(rd, rs1, rs2)  .insn r 0x0b, 0, 0, rd, rs1, rs2
#define RQ_RSHR(rd, rs1, rs2)  .insn r 0x0b, 1, 0, rd, rs1, rs2
#define RQ_MULSR(rd, rs1, rs2) .insn r 0x0b, 2, 0, rd, rs1, rs2
#define RQ_CLIP(rd, rs1, rs2)  .insn r 0x0b, 3, 0, rd, rs1, rs2

#endif
