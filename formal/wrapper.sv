// riscv-formal wrapper: the core alone, with instruction and load data left
// unconstrained so the solver can choose any instruction stream and memory
// contents. PRESAGE_CORE names the core module (SingleCycleCore or
// PipelinedCore); both have the same ports. PRESAGE_XRQ adds the rqshift CSR
// channel of a core built with Xrq.

module rvfi_wrapper (
  input clock,
  input reset,
  `RVFI_OUTPUTS
);
  (* keep *) `rvformal_rand_reg [31:0] imem_data;
  (* keep *) `rvformal_rand_reg [31:0] dmem_rdata;

  (* keep *) wire [31:0] imem_addr;
  (* keep *) wire [31:0] dmem_raddr;
  (* keep *) wire [31:0] dmem_waddr;
  (* keep *) wire [31:0] dmem_wdata;
  (* keep *) wire [3:0]  dmem_wmask;
  (* keep *) wire        dmem_wen;

  `PRESAGE_CORE uut (
    .clock             (clock),
    .reset             (reset),
    .io_imem_addr      (imem_addr),
    .io_imem_data      (imem_data),
    .io_dmem_raddr     (dmem_raddr),
    .io_dmem_rdata     (dmem_rdata),
    .io_dmem_waddr     (dmem_waddr),
    .io_dmem_wdata     (dmem_wdata),
    .io_dmem_wmask     (dmem_wmask),
    .io_dmem_wen       (dmem_wen),
    .io_rvfi_valid     (rvfi_valid),
    .io_rvfi_order     (rvfi_order),
    .io_rvfi_insn      (rvfi_insn),
    .io_rvfi_trap      (rvfi_trap),
    .io_rvfi_halt      (rvfi_halt),
    .io_rvfi_intr      (rvfi_intr),
    .io_rvfi_mode      (rvfi_mode),
    .io_rvfi_ixl       (rvfi_ixl),
    .io_rvfi_rs1Addr   (rvfi_rs1_addr),
    .io_rvfi_rs2Addr   (rvfi_rs2_addr),
    .io_rvfi_rs1Rdata  (rvfi_rs1_rdata),
    .io_rvfi_rs2Rdata  (rvfi_rs2_rdata),
    .io_rvfi_rdAddr    (rvfi_rd_addr),
    .io_rvfi_rdWdata   (rvfi_rd_wdata),
    .io_rvfi_pcRdata   (rvfi_pc_rdata),
    .io_rvfi_pcWdata   (rvfi_pc_wdata),
    .io_rvfi_memAddr   (rvfi_mem_addr),
    .io_rvfi_memRmask  (rvfi_mem_rmask),
    .io_rvfi_memWmask  (rvfi_mem_wmask),
    .io_rvfi_memRdata  (rvfi_mem_rdata),
    .io_rvfi_memWdata  (rvfi_mem_wdata)
`ifdef PRESAGE_XRQ
   ,.io_rvfi_csrRqshift_rmask (rvfi_csr_rqshift_rmask),
    .io_rvfi_csrRqshift_wmask (rvfi_csr_rqshift_wmask),
    .io_rvfi_csrRqshift_rdata (rvfi_csr_rqshift_rdata),
    .io_rvfi_csrRqshift_wdata (rvfi_csr_rqshift_wdata)
`endif
  );
endmodule
