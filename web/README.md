# Pipeline view

A static page that shows programs going through the five-stage pipeline cycle
by cycle: which instruction is in which stage, stalls, redirects (taken
branches and jumps in EX, traps and `mret` in MEM), operand forwarding into EX,
and register writes at WB. The top part is a pipeline diagram, one row per
fetched instruction and one column per cycle. The lanes below it show the
control signals like a logic analyser.

## Running it

```
scripts/web-traces.sh                # record traces into web/traces
python3 -m http.server -d web 8000   # then open http://localhost:8000
```

`scripts/web-traces.sh` runs `TraceSpec`. That test runs every test program on
the pipelined core built with `CoreConfig(trace = true)`. It checks that each
trace agrees with the core's RVFI retirements and with how instructions move
through the pipeline, then writes the traces. Nothing on the page is typed in
by hand. Each trace records the commit it was made from. A trace file can also
be opened directly with "Open trace…".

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
