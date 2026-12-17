// Protocol and latency of IterMulDivUnit, checked with SymbiYosys.
//
// The unit's contract (IterMulDiv.scala): a request is a level held until
// `done` or `kill`; from idle the unit starts, and `done` rises exactly in the
// last cycle of the operation, 32 / MUL_BITS + 2 cycles from the request for a
// multiply and 32 / DIV_BITS + 2 for a divide; the unit is idle in the cycle
// after `done`; `kill` abandons the operation and the unit is idle in the next
// cycle. The pipeline's timing, and so the cycle counts of the benchmark, rest
// on this. The checker keeps its own count from the request and does not look
// inside the unit.

module muldiv_props (
  input clock,
  input reset
);
  (* anyseq *) wire        req;
  (* anyseq *) wire        xrq;
  (* anyseq *) wire [2:0]  op;
  (* anyseq *) wire [31:0] a, b, rqshift;
  (* anyseq *) wire        kill;
  wire        done;
  wire [31:0] out;

  IterMulDivUnit uut (
    .clock      (clock),
    .reset      (reset),
    .io_req     (req),
    .io_xrq     (xrq),
    .io_op      (op),
    .io_a       (a),
    .io_b       (b),
    .io_rqshift (rqshift),
    .io_kill    (kill),
    .io_done    (done),
    .io_out     (out)
  );

  localparam MUL_CYCLES = 32 / `MUL_BITS + 2;
  localparam DIV_CYCLES = 32 / `DIV_BITS + 2;

  reg       past_valid = 1'b0;
  reg       busy = 1'b0;      // the checker's view: an operation is running
  reg [6:0] left = 7'd0;      // cycles until its done, when busy

  wire start = req && !busy && !kill;
  wire is_div = !xrq && op[2];

  always @(posedge clock) begin
    past_valid <= 1'b1;
    if (reset || kill) begin
      busy <= 1'b0;
    end else if (start) begin
      busy <= 1'b1;
      left <= (is_div ? DIV_CYCLES : MUL_CYCLES) - 2;
    end else if (busy) begin
      if (left == 7'd0) busy <= 1'b0;
      else left <= left - 7'd1;
    end
  end

  // Reset in the first cycle only. The requester holds its request until done or kill.
  always @(*) begin
    if (!past_valid) assume (reset);
    else assume (!reset);
  end
  always @(posedge clock)
    if (past_valid && $past(req && !done && !kill)) assume (req);

  // Out of reset: not the first cycle, and reset was low in the previous one.
  reg run = 1'b0;
  always @(posedge clock) run <= !reset;

  always @(*) begin
    if (run) begin
      // U1. done rises exactly in the last cycle of the operation, and only then.
      assert (done == (busy && left == 7'd0 && !kill));
      // U2. done answers a request.
      if (done) assert (req);
    end
  end

  always @(posedge clock) begin
    if (run) begin
      // U3. After done or a kill the unit is idle: a request in the next cycle starts a new
      // operation with its full latency (U1 then times it from that request).
      if ($past(done || kill)) assert (!done);
    end
  end

  always @(posedge clock) begin
    if (run) begin
      cover (done && !is_div && !xrq);
      cover (done && xrq);
      cover (done && is_div);
      cover ($past(busy) && kill);
      cover ($past(done) && start);                          // back to back
    end
  end
endmodule
