"""Build the project site: the landing page, the weekly upstream table, and the
pipeline view (web/, with traces recorded by scripts/web-traces.sh).

Usage: site.py <observatory-results-dir> <output-dir>

The upstream page is generated from the JSON files scripts/observatory.sh
wrote; with none, it says so rather than showing anything.
"""
import html
import json
import pathlib
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MEANING = {0: ("equal for every input", "ok"),
           3: ("equal for every multiplier TFLite produces", "ok"),
           1: ("differs for inputs TFLite produces", "bad")}
ORDER = {1: 3, 3: 2, 0: 1}
NAMES = {"cmsis-nn": "CMSIS-NN", "nmsis": "NMSIS", "muriscv-nn": "muRISCV-NN", "esp-nn": "ESP-NN"}
REPOS = {"cmsis-nn": "ARM-software/CMSIS-NN", "nmsis": "Nuclei-Software/NMSIS",
         "muriscv-nn": "tum-ei-eda/muriscv-nn", "esp-nn": "espressif/esp-nn"}


def cell(status):
    text, cls = MEANING.get(status, (f"check failed (exit {status})", "bad"))
    return f'<span class="{cls}">{html.escape(text)}</span>'


def upstream(results):
    rows = [json.loads(p.read_text()) for p in sorted(results.glob("*.json"))] if results.is_dir() else []
    head = ["<!DOCTYPE html>", '<html lang="en"><head><meta charset="utf-8">',
            '<meta name="viewport" content="width=device-width, initial-scale=1">',
            "<title>presage: libraries against TFLite Micro</title>",
            '<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Instrument+Sans:wght@400;600;700&family=JetBrains+Mono:wght@400;600&display=swap">',
            '<link rel="stylesheet" href="../site.css"></head><body>',
            '<header><div class="wrap"><h1>NN libraries against TensorFlow Lite Micro</h1>',
            "<p>Each library's requantization, compiled from its default branch as it is now, "
            "proved equal to TensorFlow Lite Micro's own code, also from its default branch, "
            "for every input in TFLite Micro's contract, or refuted with an input where they "
            "differ. Next to it, the result at the commits the project pins.</p></div></header>",
            '<main><div class="wrap">']
    body = []
    if not rows:
        body.append("<p>No results yet: the weekly check has not finished a run.</p>")
    else:
        cases = {}
        for r in rows:
            cases.setdefault(r["case"], []).append(r)
        tflm = rows[0]["head"]["tflm"]
        body.append("<table><thead><tr><th>library</th><th>rounding</th><th>commit now</th>"
                    "<th>now</th><th>at the pinned commit</th></tr></thead><tbody>")
        for case, rs in sorted(cases.items()):
            worst = lambda k: max((r[k]["status"] for r in rs), key=lambda s: ORDER.get(s, 4))
            changed = any(r["head"]["status"] != r["pinned"]["status"] for r in rs)
            lib = rs[0]["library"]
            commit = rs[0]["head"]["commit"]
            link = f'https://github.com/{REPOS[lib]}/commit/{commit}'
            cls = ' class="changed"' if changed else ""
            body.append(f'<tr{cls}><td>{NAMES.get(lib, lib)}</td>'
                        f'<td>{html.escape(rs[0]["rounding"])}</td>'
                        f'<td><a href="{link}"><code>{commit[:12]}</code></a></td>'
                        f'<td>{cell(worst("head"))}</td><td>{cell(worst("pinned"))}</td></tr>')
        body.append("</tbody></table>")
        shifts = ", ".join(sorted({r["shifts"] for r in rows}))
        body.append(f'<p class="note">TensorFlow Lite Micro at <a href="https://github.com/tensorflow/tflite-micro/commit/{tflm}">'
                    f"<code>{tflm[:12]}</code></a>. Shift ranges: {html.escape(shifts)}. "
                    "Single rounding is TFLite Micro's TFLITE_SINGLE_ROUNDING mode. "
                    'A highlighted row changed since the pinned commit. The method and its limits are in '
                    '<a href="https://github.com/azzs11/presage/tree/main/tools/rqcheck">tools/rqcheck</a>.</p>')
    tail = ['<p><a href="../">presage</a></p></div></main></body></html>']
    return "\n".join(head + body + tail)


def main():
    results, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
    if out.exists():
        shutil.rmtree(out)
    commit = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True,
                            text=True, check=True).stdout.strip()
    out.mkdir(parents=True)
    shutil.copy(ROOT / "site/site.css", out / "site.css")
    index = (ROOT / "site/index.html").read_text().replace("@COMMIT@", commit).replace("@SHORT@", commit[:12])
    (out / "index.html").write_text(index)
    (out / "upstream").mkdir()
    (out / "upstream/index.html").write_text(upstream(results))
    shutil.copytree(ROOT / "web", out / "pipeline", ignore=shutil.ignore_patterns("README.md"))
    if not (out / "pipeline/traces/index.json").exists():
        sys.exit("web/traces is empty: run scripts/web-traces.sh first")
    print(f"wrote {out}")


if __name__ == "__main__":
    main()
