// riscv-formal instruction model for rq.rshr (Xrq, custom-0).
// proofs/requant/Xrq.cry is the specification; proofs/requant/impl.saw proves
// this model equal to it.

module rvfi_insn_rq_rshr (
  input                                 rvfi_valid,
  input  [`RISCV_FORMAL_ILEN   - 1 : 0] rvfi_insn,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_pc_rdata,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_rs1_rdata,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_rs2_rdata,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_mem_rdata,

  output                                spec_valid,
  output                                spec_trap,
  output [                       4 : 0] spec_rs1_addr,
  output [                       4 : 0] spec_rs2_addr,
  output [                       4 : 0] spec_rd_addr,
  output [`RISCV_FORMAL_XLEN   - 1 : 0] spec_rd_wdata,
  output [`RISCV_FORMAL_XLEN   - 1 : 0] spec_pc_wdata,
  output [`RISCV_FORMAL_XLEN   - 1 : 0] spec_mem_addr,
  output [`RISCV_FORMAL_XLEN/8 - 1 : 0] spec_mem_rmask,
  output [`RISCV_FORMAL_XLEN/8 - 1 : 0] spec_mem_wmask,
  output [`RISCV_FORMAL_XLEN   - 1 : 0] spec_mem_wdata
);
  wire [`RISCV_FORMAL_ILEN-1:0] insn_padding = rvfi_insn >> 16 >> 16;
  wire [6:0] insn_funct7 = rvfi_insn[31:25];
  wire [4:0] insn_rs2    = rvfi_insn[24:20];
  wire [4:0] insn_rs1    = rvfi_insn[19:15];
  wire [2:0] insn_funct3 = rvfi_insn[14:12];
  wire [4:0] insn_rd     = rvfi_insn[11: 7];
  wire [6:0] insn_opcode = rvfi_insn[ 6: 0];

  wire [31:0] a = rvfi_rs1_rdata;
  wire [31:0] b = rvfi_rs2_rdata;

  // round(a / 2^e), e = b[4:0], ties away from zero
  wire [4:0] e = b[4:0];
  wire [31:0] rem = a & ((32'd 1 << e) - 32'd 1);
  wire [31:0] half = (32'd 1 << e) >> 1;
  wire up = e != 0 && (rem > half || (rem == half && !a[31]));
  // A signed wire of its own: mixed with the unsigned `up`, >>> would be a logical shift.
  wire signed [31:0] shifted = $signed(a) >>> e;
  wire [31:0] result = shifted + {31'd 0, up};

  assign spec_valid = rvfi_valid && !insn_padding && insn_funct7 == 7'b 0000000 &&
                      insn_funct3 == 3'b 001 && insn_opcode == 7'b 0001011;
  assign spec_rs1_addr = insn_rs1;
  assign spec_rs2_addr = insn_rs2;
  assign spec_rd_addr = insn_rd;
  assign spec_rd_wdata = spec_rd_addr ? result : 0;
  assign spec_pc_wdata = rvfi_pc_rdata + 4;

  assign spec_trap = 0;
  assign spec_mem_addr = 0;
  assign spec_mem_rmask = 0;
  assign spec_mem_wmask = 0;
  assign spec_mem_wdata = 0;
endmodule
