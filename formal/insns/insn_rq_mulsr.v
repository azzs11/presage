// riscv-formal instruction model for rq.mulsr (Xrq, custom-0).
// proofs/requant/Xrq.cry is the specification; proofs/requant/impl.saw proves
// this model equal to it.

module rvfi_insn_rq_mulsr (
  input                                 rvfi_valid,
  input  [`RISCV_FORMAL_ILEN   - 1 : 0] rvfi_insn,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_pc_rdata,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_rs1_rdata,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_rs2_rdata,
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_mem_rdata,
  // rqshift, passed in by the RISCV_FORMAL_INSN_CSR_* extension of rvfi_insn_check
  input  [`RISCV_FORMAL_XLEN   - 1 : 0] rvfi_insn_csr_rdata,
  output [`RISCV_FORMAL_XLEN   - 1 : 0] spec_insn_csr_rmask,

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

  // round(a * b / 2^(31 - s)), ties toward +inf, clipped to int32,
  // with s = rqshift clamped to -31..30
  wire signed [31:0] s_raw = rvfi_insn_csr_rdata;
  wire signed [31:0] s = s_raw < -32'sd 31 ? -32'sd 31 : s_raw > 32'sd 30 ? 32'sd 30 : s_raw;
  wire [5:0] ts = 6'd 31 - s[5:0];
  wire signed [64:0] sum = $signed({prod[63], prod}) + $signed({1'b 0, 64'd 1 << (ts - 6'd 1)});
  wire signed [64:0] scaled = sum >>> ts;
  wire [31:0] result = scaled > 65'sd 2147483647 ? 32'h 7fffffff :
                       scaled < -65'sd 2147483648 ? 32'h 80000000 : scaled[31:0];
  assign spec_insn_csr_rmask = {`RISCV_FORMAL_XLEN{1'b 1}};

  assign spec_valid = rvfi_valid && !insn_padding && insn_funct7 == 7'b 0000000 &&
                      insn_funct3 == 3'b 010 && insn_opcode == 7'b 0001011;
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
