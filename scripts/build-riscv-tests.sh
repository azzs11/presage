#!/usr/bin/env bash
# Build the rv32ui-p and rv32mi-p riscv-tests at a pinned commit for an
# RV32I + Zicsr core. Output: build/riscv-tests/<suite>-p-<test>.elf
set -euo pipefail

TESTS_COMMIT=61d7d4863db26c864aeeb84c8381b614b762085e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SRC=${RISCV_TESTS_SRC:-$ROOT/build/riscv-tests-src}
OUT=$ROOT/build/riscv-tests
CROSS=${CROSS:-$(command -v riscv64-elf-gcc >/dev/null 2>&1 && echo riscv64-elf- || echo riscv64-unknown-elf-)}

if [ ! -d "$SRC/.git" ]; then
  git clone --quiet https://github.com/riscv-software-src/riscv-tests.git "$SRC"
fi
git -C "$SRC" fetch --quiet origin
git -C "$SRC" checkout --quiet "$TESTS_COMMIT"
git -C "$SRC" submodule update --init --quiet env

mkdir -p "$OUT"
for suite in rv32ui rv32mi; do
  for src in "$SRC/isa/$suite"/*.S; do
    name=$suite-p-$(basename "$src" .S)
    if ! "${CROSS}gcc" -march=rv32i_zicsr -mabi=ilp32 -static -mcmodel=medany \
        -fvisibility=hidden -nostdlib -nostartfiles \
        -I"$SRC/env/p" -I"$SRC/isa/macros/scalar" -T"$SRC/env/p/link.ld" \
        "$src" -o "$OUT/$name.elf" 2>"$OUT/$name.log"; then
      echo "does not build for rv32i_zicsr: $name"
    else
      rm -f "$OUT/$name.log"
    fi
  done
done
