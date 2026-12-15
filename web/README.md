# Pipeline view

A static page for watching presage's five-stage pipeline run real programs,
one clock cycle at a time. It answers the question every pipeline eventually
raises, which is "what on earth was it doing in cycle 87?"

The top half is a pipeline diagram: one row per fetched instruction, one
column per cycle, each square showing which stage the instruction was in.
Below it, the same run is drawn as logic-analyser lanes: clock, stall,
redirects from EX and MEM, the forwarding source of each operand, and
retirements. Click a cycle to see what every stage held, which registers got
written, and why anything was thrown away.

## Running it

```
scripts/web-traces.sh                # record traces into web/traces
python3 -m http.server -d web 8000   # then open http://localhost:8000
```

A plain `file://` open won't work, because the page fetches its traces and
browsers have opinions about that.

## Where the traces come from

`scripts/web-traces.sh` runs `TraceSpec`, which runs every test program on the
pipelined core built with `CoreConfig(trace = true)`. Before a trace is
written, the test checks it against the core's RVFI retirements and against
the rules for how instructions move through the pipeline. Nothing on the page
is typed in by hand, and each trace records the commit it came from, so a
screenshot can always be traced back to the hardware that produced it.

`web/traces` is generated, so it isn't in git. Any trace file in the format
below can also be opened with "Open a trace file" at the bottom of the page.

## Links

The address keeps the program and the selected cycle: `#hazards` opens the
hazards program, `#hazards-42` opens it at cycle 42. Handy for pointing
someone at the exact cycle where things went sideways.

## Trace format (`presage-pipe-trace/1`)

```
{
  "format": "presage-pipe-trace/1",
  "program": "hazards", "core": "pipelined", "xrq": false,
  "source": { "commit": "abc1234", "dirty": false },
  "stages": ["IF", "ID", "EX", "MEM", "WB"],
  "insns": { "80000000": ["00000093", "li ra,0"], ... },
  "cycles": [ [if, id, ex, mem, wb, flags, rd?, value?], ... ]
}
```

- `insns` maps each pc seen (8 hex digits) to its instruction word and
  assembler text.
- Each cycle gives, per stage, the pc it holds, or `null` for a bubble. Then
  come the flags: bit 0 stall, bit 1 EX redirect, bit 2 MEM redirect, bit 3
  trap. Bits 4–5 give the rs1 forwarding source and bits 6–7 the rs2 source
  (0 register file, 1 EX/MEM, 2 MEM/WB).
- When WB writes a register, the cycle also has `rd` and the value written.
- IF shows the instruction word arriving from memory that cycle.
