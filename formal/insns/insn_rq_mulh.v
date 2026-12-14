// riscv-formal instruction model for rq.mulh (Xrq, custom-0).
// proofs/requant/Xrq.cry is the specification; proofs/requant/impl.saw proves
// this model equal to it.

module rvfi_insn_rq_mulh (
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
`ifdef RISCV_FORMAL_ALTOPS
  // the core built with altops makes the same replacement (see XrqUnit)
  wire signed [63:0] prod = {a, b} ^ 64'h 5ca1ab1e_0ddba115;
`else
  wire signed [63:0] prod = $signed({{32{a[31]}}, a}) * $signed({{32{b[31]}}, b});
`endif

  // round(a * b / 2^31), ties toward +inf; MIN * MIN gives MAX
  wire signed [63:0] rounded = (prod + 64'sd 1073741824) >>> 31;
  wire [31:0] result = (a == 32'h 80000000 && b == 32'h 80000000) ? 32'h 7fffffff
                                                                  : rounded[31:0];

  assign spec_valid = rvfi_valid && !insn_padding && insn_funct7 == 7'b 0000000 &&
                      insn_funct3 == 3'b 000 && insn_opcode == 7'b 0001011;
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
