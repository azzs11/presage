// presage pipeline view. Reads traces written by the simulator (format in web/README.md) and
// draws a pipeline diagram, instructions by cycle, above logic-analyser lanes.
"use strict";

// Canvas colours come from the stylesheet, so the drawing follows the light and dark themes.
const COLORS = {};
function readColors() {
  const probe = document.body;
  for (const k of ["peach", "light", "mid", "ink", "muted", "line", "panel", "zebra", "sel", "warn", "cell-ink"]) {
    probe.style.color = `var(--${k})`;
    COLORS[k === "cell-ink" ? "cellInk" : k] = getComputedStyle(probe).color;
  }
  probe.style.color = "";
}

// One line per program, from the comment at the top of each test file in programs/.
const ABOUT = {
  alu: "Arithmetic, shifts, compares, lui and auipc. The calm one: not a single stall.",
  branch: "Branches, jal, jalr and two small loops. Mostly a study in fetching the wrong thing.",
  hazards: "Forwarding from every stage, load-use and CSR-use stalls, squashes. Everything the pipeline finds inconvenient, in one file.",
  mem: "Loads and stores of every width, sign and zero extension, byte lanes.",
  trap: "ecall, ebreak, illegal instructions and misaligned accesses. Things go wrong here on purpose, and the handler tidies up.",
  xrq: "The four Xrq requantization instructions at their rounding edges, and the hazards around them.",
};
const STAGES = ["IF", "ID", "EX", "MEM", "WB"];
const SHORT = ["F", "D", "E", "M", "W"];
const FLAG = { stall: 1, exRedirect: 2, memRedirect: 4, trap: 8 };
const FWD = ["", "EX/MEM", "MEM/WB"];
let LABEL_W = 250;
const HEADER_H = 26;
const ROW_H = 20;
const ZOOMS = [10, 14, 18, 24, 30, 38, 48];

const $ = (id) => document.getElementById(id);
const hex = (n) => (n >>> 0).toString(16).padStart(8, "0");

const state = {
  trace: null, // parsed trace file
  rows: [], // instruction instances, in fetch order
  visible: [], // rows shown (squashed ones may be hidden)
  zoom: 3,
  selected: null, // selected cycle index
  name: null, // program shown, from traces/index.json
};

// ---------------------------------------------------------------- model

function flagsOf(c) {
  const f = c[5];
  return {
    stall: !!(f & FLAG.stall),
    exRedirect: !!(f & FLAG.exRedirect),
    memRedirect: !!(f & FLAG.memRedirect),
    trap: !!(f & FLAG.trap),
    fwd1: (f >> 4) & 3,
    fwd2: (f >> 6) & 3,
  };
}

// Follow each fetched instruction through the stages. In this pipeline WB, MEM and EX always
// take the instruction from the stage before; ID and IF keep theirs on a stall; a redirect in
// EX squashes IF and ID, one in MEM (trap or mret) squashes IF, ID and EX.
function buildRows(trace) {
  const rows = [];
  let prev = [null, null, null, null, null];
  let prevFlags = null;
  trace.cycles.forEach((c, i) => {
    const f = flagsOf(c);
    const occ = [null, null, null, null, null];
    for (let s = 4; s >= 0; s--) {
      const pc = c[s];
      if (pc === null) continue;
      let from = null;
      let held = false;
      const alive = (r) => r && !r.squashedAt;
      if (s >= 2) from = prev[s - 1];
      else if (prevFlags && prevFlags.stall && alive(prev[s]) && prev[s].pc === pc) {
        from = prev[s];
        held = true;
      } else if (s === 1) from = prev[0];
      if (!alive(from) || from.pc !== pc) from = null;
      if (!from) {
        from = { pc, cells: [], squashedAt: null, retiredAt: null, broken: s !== 0 };
        rows.push(from);
      }
      from.cells.push({ cycle: i, stage: s, held });
      if (s === 4) {
        from.retiredAt = i;
        if (c.length > 6) from.write = [c[6], c[7]];
      }
      occ[s] = from;
    }
    const squash = f.memRedirect ? 3 : f.exRedirect ? 2 : 0;
    for (let s = 0; s < squash; s++) if (occ[s]) occ[s].squashedAt = i;
    if (f.memRedirect && occ[3]) occ[3].redirected = true;
    if (occ[2] && (f.fwd1 || f.fwd2)) {
      const cell = occ[2].cells[occ[2].cells.length - 1];
      cell.fwd = [f.fwd1, f.fwd2];
    }
    prev = occ;
    prevFlags = f;
  });
  return rows;
}

function stats(trace, rows) {
  let retired = 0, stalls = 0, flushes = 0, traps = 0, fwds = 0;
  for (const c of trace.cycles) {
    const f = flagsOf(c);
    if (c[4] !== null) retired++;
    if (f.stall) stalls++;
    if (f.exRedirect) flushes++;
    if (f.memRedirect) traps++;
    if (f.fwd1) fwds++;
    if (f.fwd2) fwds++;
  }
  const squashed = rows.filter((r) => r.squashedAt !== null).length;
  const cycles = trace.cycles.length;
  return [
    ["cycles", cycles],
    ["instructions retired", retired],
    ["cycles per instruction", retired ? (cycles / retired).toFixed(2) : "–"],
    ["stall cycles", stalls, true],
    ["taken branches and jumps", flushes, true],
    ["traps and mret", traps, true],
    ["fetches thrown away", squashed, true],
    ["operands forwarded", fwds],
  ];
}

function asm(pc) {
  const e = state.trace.insns[hex(pc)];
  return e ? e[1] : "?";
}

function word(pc) {
  const e = state.trace.insns[hex(pc)];
  return e ? e[0] : "????????";
}

// ---------------------------------------------------------------- drawing

const pipe = $("pipe");
const lanes = $("lanes");
const scroller = $("scroller");
const spacer = $("spacer");

function cellW() {
  return ZOOMS[state.zoom];
}

function setupCanvas(canvas, w, h) {
  const dpr = window.devicePixelRatio || 1;
  canvas.width = Math.round(w * dpr);
  canvas.height = Math.round(h * dpr);
  canvas.style.width = w + "px";
  canvas.style.height = h + "px";
  const ctx = canvas.getContext("2d");
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  return ctx;
}

function layout() {
  if (!state.trace) return;
  LABEL_W = Math.round(Math.min(250, Math.max(130, scroller.clientWidth * 0.34)));
  const n = state.trace.cycles.length;
  spacer.style.width = LABEL_W + n * cellW() + 16 + "px";
  spacer.style.height = HEADER_H + state.visible.length * ROW_H + 8 + "px";
  draw();
}

function draw() {
  if (!state.trace) return;
  drawPipe();
  drawLanes();
}

function visibleCycles(width) {
  const w = cellW();
  const first = Math.max(0, Math.floor(scroller.scrollLeft / w));
  const last = Math.min(state.trace.cycles.length - 1, Math.ceil((scroller.scrollLeft + width - LABEL_W) / w));
  return [first, last];
}

function cycleX(i) {
  return LABEL_W + i * cellW() - scroller.scrollLeft;
}

function drawPipe() {
  const W = scroller.clientWidth;
  const H = scroller.clientHeight;
  const ctx = setupCanvas(pipe, W, H);
  const w = cellW();
  ctx.fillStyle = COLORS.panel;
  ctx.fillRect(0, 0, W, H);

  const [c0, c1] = visibleCycles(W);
  const firstRow = Math.max(0, Math.floor(scroller.scrollTop / ROW_H));
  const lastRow = Math.min(state.visible.length - 1, firstRow + Math.ceil(H / ROW_H) + 1);
  const rowY = (k) => HEADER_H + k * ROW_H - scroller.scrollTop;

  // selected cycle band
  if (state.selected !== null) {
    ctx.fillStyle = COLORS.sel;
    ctx.fillRect(cycleX(state.selected), 0, w, H);
  }

  // cells
  ctx.textAlign = "center";
  ctx.textBaseline = "middle";
  ctx.font = `600 ${Math.min(11, w * 0.42)}px "JetBrains Mono", ui-monospace, monospace`;
  for (let k = firstRow; k <= lastRow; k++) {
    const r = state.visible[k];
    const y = rowY(k);
    if (k % 2) {
      ctx.fillStyle = COLORS.zebra;
      ctx.fillRect(LABEL_W, y, W, ROW_H);
    }
    for (const cell of r.cells) {
      if (cell.cycle < c0 - 1 || cell.cycle > c1 + 1) continue;
      const x = cycleX(cell.cycle);
      const squashed = r.squashedAt === cell.cycle;
      ctx.fillStyle = cell.held ? COLORS.peach : cell.stage === 4 ? COLORS.mid : COLORS.light;
      if (squashed) ctx.fillStyle = COLORS.peach;
      roundRect(ctx, x + 1, y + 2, w - 2, ROW_H - 4, 3);
      ctx.fill();
      if (squashed) hatch(ctx, x + 1, y + 2, w - 2, ROW_H - 4);
      if (cell.fwd) {
        ctx.fillStyle = COLORS.mid;
        ctx.fillRect(x + 2, y + ROW_H - 6, w - 4, 3);
      }
      if (w >= 18) {
        ctx.fillStyle = cell.stage === 4 && !cell.held && !squashed ? "#ffffff" : COLORS.cellInk;
        ctx.fillText(w >= 30 ? STAGES[cell.stage] : SHORT[cell.stage], x + w / 2, y + ROW_H / 2);
      }
    }
  }

  // label column
  ctx.fillStyle = COLORS.panel;
  ctx.fillRect(0, 0, LABEL_W, H);
  ctx.textAlign = "left";
  ctx.font = '12px "JetBrains Mono", ui-monospace, monospace';
  for (let k = firstRow; k <= lastRow; k++) {
    const r = state.visible[k];
    const y = rowY(k) + ROW_H / 2;
    ctx.fillStyle = COLORS.muted;
    const tx = LABEL_W >= 200 ? 54 : 10;
    if (tx > 10) ctx.fillText(hex(r.pc).slice(4), 10, y);
    ctx.fillStyle = r.squashedAt !== null ? COLORS.muted : COLORS.ink;
    ctx.fillText(clip(ctx, asm(r.pc), LABEL_W - tx - 10), tx, y);
    if (r.squashedAt !== null) {
      const tw = Math.min(ctx.measureText(asm(r.pc)).width, LABEL_W - tx - 10);
      ctx.strokeStyle = COLORS.warn;
      ctx.lineWidth = 1.5;
      ctx.beginPath();
      ctx.moveTo(tx, y);
      ctx.lineTo(tx + tw, y);
      ctx.stroke();
    }
  }
  ctx.strokeStyle = COLORS.line;
  ctx.lineWidth = 1;
  line(ctx, LABEL_W - 0.5, 0, LABEL_W - 0.5, H);

  // cycle header
  ctx.fillStyle = COLORS.panel;
  ctx.fillRect(0, 0, W, HEADER_H);
  line(ctx, 0, HEADER_H - 0.5, W, HEADER_H - 0.5);
  ctx.fillStyle = COLORS.muted;
  ctx.font = '11px "Instrument Sans", system-ui, sans-serif';
  ctx.textAlign = "center";
  const every = w >= 30 ? 1 : w >= 18 ? 2 : 5;
  for (let i = c0; i <= c1; i++) {
    if ((i + 1) % every) continue;
    ctx.fillText(String(i + 1), cycleX(i) + w / 2, HEADER_H / 2);
  }
  ctx.textAlign = "left";
  ctx.fillStyle = COLORS.ink;
  ctx.font = '600 12px "Instrument Sans", system-ui, sans-serif';
  if (LABEL_W >= 200) ctx.fillText("pc", 10, HEADER_H / 2);
  ctx.fillText("instruction", LABEL_W >= 200 ? 54 : 10, HEADER_H / 2);
}

const LANES = [
  { name: "clock", kind: "clock" },
  { name: "stall", kind: "bit", get: (f) => f.stall },
  { name: "EX redirect", kind: "bit", get: (f) => f.exRedirect },
  { name: "MEM redirect", kind: "bit", get: (f) => f.memRedirect },
  { name: "fwd rs1", kind: "bus", get: (f) => f.fwd1 },
  { name: "fwd rs2", kind: "bus", get: (f) => f.fwd2 },
  { name: "retire", kind: "bit", get: (f, c) => c[4] !== null },
];
const LANE_H = 22;

function drawLanes() {
  const W = scroller.clientWidth;
  const H = LANES.length * LANE_H + 8;
  const ctx = setupCanvas(lanes, W, H);
  const w = cellW();
  ctx.fillStyle = COLORS.panel;
  ctx.fillRect(0, 0, W, H);
  const [c0, c1] = visibleCycles(W);

  if (state.selected !== null) {
    ctx.fillStyle = COLORS.sel;
    ctx.fillRect(cycleX(state.selected), 0, w, H);
  }

  LANES.forEach((lane, k) => {
    const top = 4 + k * LANE_H;
    const hi = top + 4;
    const lo = top + LANE_H - 4;
    ctx.lineWidth = 1.5;
    ctx.strokeStyle = lane.name === "stall" || lane.name.includes("redirect") ? COLORS.warn : COLORS.mid;
    ctx.beginPath();
    let prevY = null;
    for (let i = c0; i <= c1; i++) {
      const x = cycleX(i);
      const c = state.trace.cycles[i];
      const f = flagsOf(c);
      if (lane.kind === "clock") {
        ctx.moveTo(x, lo);
        ctx.lineTo(x, hi);
        ctx.lineTo(x + w / 2, hi);
        ctx.lineTo(x + w / 2, lo);
        ctx.lineTo(x + w, lo);
      } else if (lane.kind === "bit") {
        const y = lane.get(f, c) ? hi : lo;
        if (prevY === null) ctx.moveTo(x, y);
        else if (prevY !== y) ctx.lineTo(x, y);
        ctx.lineTo(x + w, y);
        prevY = y;
      } else {
        const v = lane.get(f, c);
        const mid = (hi + lo) / 2;
        if (v) {
          ctx.moveTo(x, mid);
          ctx.lineTo(x + 2, hi);
          ctx.lineTo(x + w - 2, hi);
          ctx.lineTo(x + w, mid);
          ctx.lineTo(x + w - 2, lo);
          ctx.lineTo(x + 2, lo);
          ctx.closePath();
          ctx.moveTo(x + w, mid);
        } else {
          ctx.moveTo(x, mid);
          ctx.lineTo(x + w, mid);
        }
      }
    }
    ctx.stroke();
    if (lane.kind === "bus" && w >= 38) {
      ctx.fillStyle = COLORS.ink;
      ctx.font = '10px "Instrument Sans", system-ui, sans-serif';
      ctx.textAlign = "center";
      ctx.textBaseline = "middle";
      for (let i = c0; i <= c1; i++) {
        const v = lane.get(flagsOf(state.trace.cycles[i]));
        if (v) ctx.fillText(v === 1 ? "MEM" : "WB", cycleX(i) + w / 2, (hi + lo) / 2);
      }
    }
  });

  ctx.fillStyle = COLORS.panel;
  ctx.fillRect(0, 0, LABEL_W, H);
  ctx.fillStyle = COLORS.ink;
  ctx.font = '12px "Instrument Sans", system-ui, sans-serif';
  ctx.textAlign = "left";
  ctx.textBaseline = "middle";
  LANES.forEach((lane, k) => ctx.fillText(lane.name, 10, 4 + k * LANE_H + LANE_H / 2));
  ctx.strokeStyle = COLORS.line;
  ctx.lineWidth = 1;
  line(ctx, LABEL_W - 0.5, 0, LABEL_W - 0.5, H);
}

function roundRect(ctx, x, y, w, h, r) {
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.arcTo(x + w, y, x + w, y + h, r);
  ctx.arcTo(x + w, y + h, x, y + h, r);
  ctx.arcTo(x, y + h, x, y, r);
  ctx.arcTo(x, y, x + w, y, r);
  ctx.closePath();
}

function hatch(ctx, x, y, w, h) {
  ctx.save();
  ctx.beginPath();
  ctx.rect(x, y, w, h);
  ctx.clip();
  ctx.strokeStyle = COLORS.panel;
  ctx.lineWidth = 2;
  for (let d = -h; d < w; d += 6) line(ctx, x + d, y + h, x + d + h, y);
  ctx.restore();
}

function line(ctx, x0, y0, x1, y1) {
  ctx.beginPath();
  ctx.moveTo(x0, y0);
  ctx.lineTo(x1, y1);
  ctx.stroke();
}

function clip(ctx, text, max) {
  if (ctx.measureText(text).width <= max) return text;
  while (text.length > 1 && ctx.measureText(text + "…").width > max) text = text.slice(0, -1);
  return text + "…";
}

// ---------------------------------------------------------------- detail panel

function escape(s) {
  return s.replace(/[&<>"]/g, (ch) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[ch]));
}

function showDetail() {
  const el = $("detail");
  if (state.selected === null) {
    el.innerHTML = '<h2>Pick a cycle</h2><p class="sub">Any cycle. Click the diagram or the lanes, or press → to start at the beginning.</p>';
    return;
  }
  const i = state.selected;
  const c = state.trace.cycles[i];
  const f = flagsOf(c);
  let html = `<h2>Cycle ${i + 1}</h2><p class="sub">of ${state.trace.cycles.length}</p><table>`;
  STAGES.forEach((name, s) => {
    const pc = c[s];
    html += `<tr><td>${name}</td><td>`;
    html += pc === null
      ? '<span class="bubble">bubble</span>'
      : `<code>${escape(asm(pc))}</code><br><code class="pc">${hex(pc)} · ${word(pc)}</code>`;
    html += "</td></tr>";
  });
  html += '</table><ul class="notes">';
  if (f.stall) html += '<li class="warn">Stall: ID waits for an operand, EX gets a bubble.</li>';
  if (f.exRedirect) html += '<li class="warn">Taken branch or jump: IF and ID are thrown away.</li>';
  if (f.memRedirect) html += `<li class="warn">${f.trap ? "Trap" : "mret"}: IF, ID and EX are thrown away.</li>`;
  if (f.fwd1) html += `<li>rs1 forwarded from ${FWD[f.fwd1]}.</li>`;
  if (f.fwd2) html += `<li>rs2 forwarded from ${FWD[f.fwd2]}.</li>`;
  if (c.length > 6) html += `<li>WB writes x${c[6]} = 0x${hex(c[7])}.</li>`;
  html += "</ul>";
  el.innerHTML = html;
}

function select(i) {
  if (!state.trace) return;
  state.selected = Math.max(0, Math.min(state.trace.cycles.length - 1, i));
  const w = cellW();
  const x = LABEL_W + state.selected * w;
  if (x - LABEL_W < scroller.scrollLeft || x + w > scroller.scrollLeft + scroller.clientWidth) {
    scroller.scrollLeft = x - LABEL_W - (scroller.clientWidth - LABEL_W) / 2;
  }
  const k = state.visible.findIndex((r) => r.cells.some((c) => c.cycle === state.selected));
  const y = HEADER_H + k * ROW_H;
  if (k >= 0 && (y < scroller.scrollTop + HEADER_H || y + 5 * ROW_H > scroller.scrollTop + scroller.clientHeight)) {
    scroller.scrollTop = Math.max(0, y - HEADER_H - 2 * ROW_H);
  }
  draw();
  showDetail();
  writeHash();
}

// ---------------------------------------------------------------- loading

function load(trace, label) {
  if (!trace || trace.format !== "presage-pipe-trace/1" || !Array.isArray(trace.cycles)) {
    throw new Error("not a presage pipeline trace");
  }
  state.trace = trace;
  state.rows = buildRows(trace);
  applyFilter();
  state.selected = null;
  scroller.scrollLeft = 0;
  scroller.scrollTop = 0;
  $("stats").innerHTML = stats(trace, state.rows)
    .map(([k, v, hot]) => `<div class="stat${hot && v > 0 ? " hot" : ""}"><b>${v}</b><span>${k}</span></div>`)
    .join("");
  const src = trace.source || {};
  $("source").textContent =
    `${label}: ${trace.core} core${trace.xrq ? " with Xrq" : ""}` +
    (src.commit ? `, recorded at commit ${src.commit}${src.dirty ? " with uncommitted changes" : ""}` : "");
  const broken = state.rows.filter((r) => r.broken).length;
  if (broken) console.warn(`${broken} instructions entered mid-pipeline; the trace may be cut`);
  layout();
  showDetail();
}

function applyFilter() {
  const hide = $("hideSquashed").checked;
  state.visible = hide ? state.rows.filter((r) => r.squashedAt === null) : state.rows;
}

async function fetchJson(url) {
  const res = await fetch(url);
  if (!res.ok) throw new Error(`${url}: ${res.status}`);
  return res.json();
}

function error(msg) {
  $("stats").innerHTML = `<div class="stat"><b>No trace</b><span>${escape(msg)}</span></div>`;
}

// The address keeps the program and the selected cycle as #program or #program-cycle.
function readHash() {
  const m = /^#([a-z0-9]+)(?:-(\d+))?$/.exec(location.hash);
  return m ? { name: m[1], cycle: m[2] ? Number(m[2]) : null } : {};
}

function writeHash() {
  if (!state.name) return;
  const h = "#" + state.name + (state.selected !== null ? "-" + (state.selected + 1) : "");
  if (location.hash !== h) history.replaceState(null, "", h);
}

let index = [];

function renderPrograms() {
  $("programs").innerHTML = index
    .map((t) => {
      const name = t.file.replace(/\.json$/, "");
      const cycles = (/(\d+) cycles/.exec(t.title) || [])[1];
      return `<button type="button" class="prog" role="radio" id="prog-${escape(name)}" data-name="${escape(name)}"` +
        ` aria-checked="${name === state.name}"><b>${escape(name)}${cycles ? `<small>${cycles} cycles</small>` : ""}</b>` +
        `<span>${escape(ABOUT[name] || t.title)}</span></button>`;
    })
    .join("");
}

async function show(name, cycle) {
  const t = index.find((x) => x.file === name + ".json") || index.find((x) => x.file === "hazards.json") || index[0];
  if (!t) return;
  state.name = t.file.replace(/\.json$/, "");
  renderPrograms();
  load(await fetchJson("traces/" + t.file), state.name);
  if (cycle >= 1) select(cycle - 1);
  writeHash();
}

async function init() {
  readColors();
  try {
    index = (await fetchJson("traces/index.json")).traces;
    const h = readHash();
    await show(h.name, h.cycle);
  } catch (e) {
    error("Generate traces with scripts/web-traces.sh, or open a trace file. " + e.message);
  }
  $("programs").addEventListener("click", (ev) => {
    const b = ev.target.closest(".prog");
    if (b) show(b.dataset.name).catch((e) => error(e.message));
  });
  window.addEventListener("hashchange", () => {
    const h = readHash();
    if (h.name && h.name !== state.name) show(h.name, h.cycle).catch((e) => error(e.message));
    else if (h.cycle && state.trace) select(h.cycle - 1);
  });
}

$("file").addEventListener("change", async (ev) => {
  const file = ev.target.files[0];
  if (!file) return;
  try {
    load(JSON.parse(await file.text()), file.name);
    state.name = null;
    renderPrograms();
    history.replaceState(null, "", location.pathname);
  } catch (e) {
    error(e.message);
  }
});

$("hideSquashed").addEventListener("change", () => {
  applyFilter();
  layout();
});

function zoom(d) {
  const centre = (scroller.scrollLeft + scroller.clientWidth / 2 - LABEL_W) / cellW();
  state.zoom = Math.max(0, Math.min(ZOOMS.length - 1, state.zoom + d));
  layout();
  scroller.scrollLeft = centre * cellW() - scroller.clientWidth / 2 + LABEL_W;
}

$("zoomIn").addEventListener("click", () => zoom(1));
$("zoomOut").addEventListener("click", () => zoom(-1));
scroller.addEventListener("scroll", draw, { passive: true });
window.addEventListener("resize", layout);
// Redraw when the theme changes, from the system or from the page's data-theme attribute.
const themeWatch = new MutationObserver(() => { readColors(); draw(); });
themeWatch.observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme"] });
matchMedia("(prefers-color-scheme: dark)").addEventListener("change", () => { readColors(); draw(); });
document.fonts && document.fonts.ready.then(draw);

function clickCycle(ev, canvas) {
  const rect = canvas.getBoundingClientRect();
  const x = ev.clientX - rect.left;
  if (x < LABEL_W || !state.trace) return;
  select(Math.floor((x - LABEL_W + scroller.scrollLeft) / cellW()));
}
pipe.addEventListener("click", (ev) => clickCycle(ev, pipe));
lanes.addEventListener("click", (ev) => clickCycle(ev, lanes));
lanes.addEventListener("wheel", (ev) => {
  scroller.scrollLeft += ev.deltaX || ev.deltaY;
  ev.preventDefault();
}, { passive: false });

document.addEventListener("keydown", (ev) => {
  if (ev.target.tagName === "INPUT" || ev.target.closest(".prog")) return;
  if (ev.key === "ArrowRight") select((state.selected ?? -1) + 1);
  else if (ev.key === "ArrowLeft") select((state.selected ?? 1) - 1);
  else if (ev.key === "+" || ev.key === "=") zoom(1);
  else if (ev.key === "-") zoom(-1);
  else return;
  ev.preventDefault();
});

init();
