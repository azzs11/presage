// Microarchitectural properties of the pipelined core, checked with SymbiYosys.
//
// riscv-formal (scripts/formal.sh) checks what each retired instruction does.
// These check how the pipeline gets there: flushes, stalls, the hold of a
// multi-cycle instruction, forwarding, the load-use interlock, stores, the
// retirement order, and that the pipeline never stops retiring.
//
// The core is built with its trace port (PipeTrace), which shows each stage's
// valid bit, pc and instruction and the control signals. Instruction fetch and
// load data are unconstrained: the solver picks any program and any memory.
// The checker decodes instructions itself and does not use the core's decoder;
// where it needs to know that an instruction is legal (an illegal one traps
// and never uses its operands), it only claims so for encodings it is sure
// of.
//
// PRESAGE_XRQ: the core has Xrq (rq.mulsr reads the rqshift CSR in EX).
// PRESAGE_M: the core has the M extension.
// PRESAGE_ITER: M and the Xrq multiplies run in the iterative unit.
// PRESAGE_GAP: the most cycles allowed between two retirements.

module pipeline_props (
  input clock,
  input reset
);
  (* anyseq *) wire [31:0] imem_data;
  (* anyseq *) wire [31:0] dmem_rdata;

  wire [31:0] imem_addr, dmem_raddr, dmem_waddr, dmem_wdata;
  wire [3:0]  dmem_wmask;
  wire        dmem_wen;

  wire        rvfi_valid;
  wire [63:0] rvfi_order;
  wire [4:0]  rvfi_rd_addr;

  wire        f_valid, d_valid, e_valid, m_valid, w_valid;
  wire [31:0] f_pc, d_pc, e_pc, m_pc, w_pc;
  wire [31:0] f_inst, d_inst, e_inst, m_inst, w_inst;
  wire        stall, ex_redirect, mem_redirect, trap, ex_busy;
  wire [1:0]  fwd_rs1, fwd_rs2;

  PipelinedCore uut (
    .clock                    (clock),
    .reset                    (reset),
    .io_imem_addr             (imem_addr),
    .io_imem_data             (imem_data),
    .io_dmem_raddr            (dmem_raddr),
    .io_dmem_rdata            (dmem_rdata),
    .io_dmem_waddr            (dmem_waddr),
    .io_dmem_wdata            (dmem_wdata),
    .io_dmem_wmask            (dmem_wmask),
    .io_dmem_wen              (dmem_wen),
    .io_rvfi_valid            (rvfi_valid),
    .io_rvfi_order            (rvfi_order),
    .io_rvfi_insn             (),
    .io_rvfi_trap             (),
    .io_rvfi_halt             (),
    .io_rvfi_intr             (),
    .io_rvfi_mode             (),
    .io_rvfi_ixl              (),
    .io_rvfi_rs1Addr          (),
    .io_rvfi_rs2Addr          (),
    .io_rvfi_rs1Rdata         (),
    .io_rvfi_rs2Rdata         (),
    .io_rvfi_rdAddr           (rvfi_rd_addr),
    .io_rvfi_rdWdata          (),
    .io_rvfi_pcRdata          (),
    .io_rvfi_pcWdata          (),
    .io_rvfi_memAddr          (),
    .io_rvfi_memRmask         (),
    .io_rvfi_memWmask         (),
    .io_rvfi_memRdata         (),
    .io_rvfi_memWdata         (),
`ifdef PRESAGE_XRQ
    .io_rvfi_csrRqshift_rmask (),
    .io_rvfi_csrRqshift_wmask (),
    .io_rvfi_csrRqshift_rdata (),
    .io_rvfi_csrRqshift_wdata (),
`endif
    .io_trace_fetch_valid     (f_valid),
    .io_trace_fetch_pc        (f_pc),
    .io_trace_fetch_inst      (f_inst),
    .io_trace_decode_valid    (d_valid),
    .io_trace_decode_pc       (d_pc),
    .io_trace_decode_inst     (d_inst),
    .io_trace_execute_valid   (e_valid),
    .io_trace_execute_pc      (e_pc),
    .io_trace_execute_inst    (e_inst),
    .io_trace_memory_valid    (m_valid),
    .io_trace_memory_pc       (m_pc),
    .io_trace_memory_inst     (m_inst),
    .io_trace_writeback_valid (w_valid),
    .io_trace_writeback_pc    (w_pc),
    .io_trace_writeback_inst  (w_inst),
    .io_trace_stall           (stall),
    .io_trace_exRedirect      (ex_redirect),
    .io_trace_memRedirect     (mem_redirect),
    .io_trace_trap            (trap),
    .io_trace_fwdRs1          (fwd_rs1),
    .io_trace_fwdRs2          (fwd_rs2),
    .io_trace_exBusy          (ex_busy)
  );

  // ---------------- Instruction decode (the checker's own) ----------------
  function [4:0] rd_of(input [31:0] i);  rd_of  = i[11:7];  endfunction
  function [4:0] rs1_of(input [31:0] i); rs1_of = i[19:15]; endfunction
  function [4:0] rs2_of(input [31:0] i); rs2_of = i[24:20]; endfunction

  // Result available only in MEM: a load or a CSR access, legal encodings.
  function late_writer(input [31:0] i);
    late_writer =
      (i[6:0] == 7'b0000011 && i[14:12] != 3'd3 && i[14:12] != 3'd6 && i[14:12] != 3'd7) ||
      (i[6:0] == 7'b1110011 && i[14:12] != 3'd0 && i[14:12] != 3'd4);
  endfunction

  // Result available in EX: encodings that are legal and write rd.
  function early_writer(input [31:0] i);
    early_writer =
      i[6:0] == 7'b0110111 ||                                // lui
      i[6:0] == 7'b0010111 ||                                // auipc
      i[6:0] == 7'b1101111 ||                                // jal
      (i[6:0] == 7'b1100111 && i[14:12] == 3'd0) ||          // jalr
      (i[6:0] == 7'b0010011 && i[14:12] == 3'd0) ||          // addi
      (i[6:0] == 7'b0110011 && i[31:25] == 7'd0);            // add .. and
  endfunction

  // Legal encodings that read rs1 / rs2.
  function reads_rs1(input [31:0] i);
    reads_rs1 =
      (i[6:0] == 7'b0010011 && i[14:12] == 3'd0) ||          // addi
      (i[6:0] == 7'b0110011 && i[31:25] == 7'd0) ||          // add .. and
      (i[6:0] == 7'b1100111 && i[14:12] == 3'd0) ||          // jalr
      (i[6:0] == 7'b0000011 && i[14:12] != 3'd3 && i[14:12] != 3'd6 && i[14:12] != 3'd7) ||
      (i[6:0] == 7'b0100011 && i[14:12] <= 3'd2) ||          // stores
      (i[6:0] == 7'b1100011 && i[14:12] != 3'd2 && i[14:12] != 3'd3); // branches
  endfunction
  function reads_rs2(input [31:0] i);
    reads_rs2 =
      (i[6:0] == 7'b0110011 && i[31:25] == 7'd0) ||
      (i[6:0] == 7'b0100011 && i[14:12] <= 3'd2) ||
      (i[6:0] == 7'b1100011 && i[14:12] != 3'd2 && i[14:12] != 3'd3);
  endfunction

  function is_store(input [31:0] i); is_store = i[6:0] == 7'b0100011; endfunction
  function is_csr(input [31:0] i);
    is_csr = i[6:0] == 7'b1110011 && i[14:12] != 3'd0 && i[14:12] != 3'd4;
  endfunction
  function is_mulsr(input [31:0] i);
    is_mulsr = i[6:0] == 7'b0001011 && i[14:12] == 3'd2 && i[31:25] == 7'd0;
  endfunction

  // ---------------- Checker state ----------------
  reg        past_valid = 1'b0;
  reg [63:0] retired = 64'd0;
  reg [7:0]  gap = 8'd0;    // cycles since the last retirement (or reset)

  always @(posedge clock) begin
    past_valid <= 1'b1;
    if (reset) begin
      retired <= 64'd0;
      gap <= 8'd0;
    end else begin
      if (rvfi_valid) retired <= retired + 64'd1;
      gap <= rvfi_valid ? 8'd0 : (gap == 8'hff ? gap : gap + 8'd1);
    end
  end

  // Reset in the first cycle only.
  always @(*) begin
    if (!past_valid) assume (reset);
    else assume (!reset);
  end

  // Out of reset: not the first cycle, and reset was low in the previous one.
  reg run = 1'b0;
  always @(posedge clock) run <= !reset;

  always @(posedge clock) begin
    if (run) begin
      // P1. Retirements are numbered 0, 1, 2, ... with no gaps or repeats.
      if (rvfi_valid) assert (rvfi_order == retired);

      // P2. A trap or mret in MEM empties IF/ID, ID/EX and EX/MEM.
      if ($past(mem_redirect)) assert (!d_valid && !e_valid && !m_valid);

      // P3. A taken branch or jump in EX empties IF/ID and ID/EX.
      if ($past(ex_redirect && !mem_redirect)) assert (!d_valid && !e_valid);

      // P4. A load-use stall holds IF and IF/ID and sends a bubble into EX.
      if ($past(stall && !ex_redirect && !mem_redirect && !ex_busy)) begin
        assert (d_valid == $past(d_valid) && d_pc == $past(d_pc) && d_inst == $past(d_inst));
        assert (f_pc == $past(f_pc));
        assert (!e_valid);
      end

      // P5. A multi-cycle instruction holds EX and everything behind it; MEM gets bubbles.
      if ($past(ex_busy && !mem_redirect)) begin
        assert (e_valid && e_pc == $past(e_pc) && e_inst == $past(e_inst));
        assert (d_valid == $past(d_valid) && d_pc == $past(d_pc) && d_inst == $past(d_inst));
        assert (f_pc == $past(f_pc));
        assert (!m_valid);
      end

      // P6. Only an instruction in EX can make EX busy, and a redirect from MEM wins.
      if (ex_busy) assert (e_valid && !mem_redirect && !ex_redirect);

      // P7. A trap redirects, and a redirect from MEM needs an instruction in MEM.
      if (trap) assert (mem_redirect);
      if (mem_redirect) assert (m_valid);
      if (ex_redirect) assert (e_valid && !mem_redirect);
    end
  end

  // Forwarding and interlock, combinational in the current cycle.
  always @(*) begin
    if (run && e_valid && !mem_redirect) begin
      // P8. No legal instruction in EX reads a register that a load or CSR access in MEM
      // is still producing: the interlock held it in ID.
      if (m_valid && late_writer(m_inst) && rd_of(m_inst) != 5'd0) begin
        assert (!(reads_rs1(e_inst) && rs1_of(e_inst) == rd_of(m_inst)));
        assert (!(reads_rs2(e_inst) && rs2_of(e_inst) == rd_of(m_inst)));
      end

      // P9. Forwarding takes the youngest value: from EX/MEM when the instruction in MEM
      // writes the register in EX, otherwise from MEM/WB when the retiring one does.
      if (reads_rs1(e_inst) && rs1_of(e_inst) != 5'd0) begin
        if (m_valid && early_writer(m_inst) && rd_of(m_inst) == rs1_of(e_inst))
          assert (fwd_rs1 == 2'd1);
        else if (!(m_valid && rd_of(m_inst) == rs1_of(e_inst)) &&
                 rvfi_valid && rvfi_rd_addr == rs1_of(e_inst))
          assert (fwd_rs1 == 2'd2);
      end
      if (reads_rs2(e_inst) && rs2_of(e_inst) != 5'd0) begin
        if (m_valid && early_writer(m_inst) && rd_of(m_inst) == rs2_of(e_inst))
          assert (fwd_rs2 == 2'd1);
        else if (!(m_valid && rd_of(m_inst) == rs2_of(e_inst)) &&
                 rvfi_valid && rvfi_rd_addr == rs2_of(e_inst))
          assert (fwd_rs2 == 2'd2);
      end

`ifdef PRESAGE_XRQ
      // P10. rq.mulsr never reads rqshift in EX while a CSR access sits in MEM.
      if (is_mulsr(e_inst)) assert (!(m_valid && is_csr(m_inst)));
`endif
    end

    if (run) begin
      // P11. A forwarding source is real: EX/MEM holds a valid instruction writing that
      // register, or MEM/WB retires one.
      if (fwd_rs1 == 2'd1) assert (e_valid && m_valid && rd_of(m_inst) == rs1_of(e_inst));
      if (fwd_rs1 == 2'd2) assert (e_valid && rvfi_valid && rvfi_rd_addr == rs1_of(e_inst));
      if (fwd_rs2 == 2'd1) assert (e_valid && m_valid && rd_of(m_inst) == rs2_of(e_inst));
      if (fwd_rs2 == 2'd2) assert (e_valid && rvfi_valid && rvfi_rd_addr == rs2_of(e_inst));
      assert (fwd_rs1 != 2'd3 && fwd_rs2 != 2'd3);

      // P12. The core writes memory only for a store in MEM that does not trap.
      if (dmem_wen) assert (m_valid && is_store(m_inst) && !trap);

      // P13. The pipeline never stops retiring: at most PRESAGE_GAP cycles between two
      // retirements, whatever the program.
      assert (gap <= `PRESAGE_GAP);
    end
  end

  // Reachability: each mechanism above happens at all (a property that holds only because
  // its condition never occurs would prove nothing).
  always @(posedge clock) begin
    if (run) begin
      cover (stall);
      cover (ex_redirect);
      cover (mem_redirect && trap);
      cover (mem_redirect && !trap);                         // mret
      cover (fwd_rs1 == 2'd1 && fwd_rs2 == 2'd2);
      cover (dmem_wen);
`ifdef PRESAGE_ITER
      cover (ex_busy);
`endif
`ifdef PRESAGE_M
      // A trap in MEM kills a multiply or divide entering EX.
      cover (mem_redirect && e_valid && e_inst[6:0] == 7'b0110011 && e_inst[31:25] == 7'd1);
`endif
      cover (gap == `PRESAGE_GAP);                           // the bound is tight
    end
  end
endmodule
