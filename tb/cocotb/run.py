"""Build a design with Verilator and run one cocotb test module on it.

    run.py <rtl-dir> <toplevel> <test-module> <build-dir> [NAME=VALUE ...]

The NAME=VALUE pairs reach the test as environment variables. Exits non-zero
if a test fails.
"""

import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from cocotb_tools.runner import get_runner


def main():
    rtl, top, module, build = sys.argv[1:5]
    rtl, build = Path(rtl).resolve(), Path(build).resolve()
    env = dict(a.split("=", 1) for a in sys.argv[5:])
    sources = sorted(rtl.glob("*.sv"))
    runner = get_runner("verilator")
    runner.build(
        sources=sources,
        hdl_toplevel=top,
        build_dir=build,
        build_args=["-Wno-fatal", "-Wno-lint", "-Wno-style"],
        always=True,
    )
    results = runner.test(
        hdl_toplevel=top,
        test_module=module,
        test_dir=str(Path(__file__).parent),
        build_dir=build,
        extra_env=env,
        results_xml=str(build / "results.xml"),
    )
    if not Path(results).exists():
        sys.exit("the simulation wrote no results")
    tree = ET.parse(results)
    failures = tree.findall(".//failure") + tree.findall(".//error")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
