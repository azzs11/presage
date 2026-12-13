#!/usr/bin/env bash
# Build and install Spike, the RISC-V reference simulator, at a pinned commit.
# Usage: scripts/install-spike.sh [prefix]   (default prefix: ~/.local)
set -euo pipefail

SPIKE_COMMIT=6e069e9faefe19a68502cc884e8414513fbd0a98
PREFIX=${1:-$HOME/.local}
SRC=${SPIKE_SRC:-$PREFIX/src/riscv-isa-sim}

if [ ! -d "$SRC/.git" ]; then
  git clone --quiet https://github.com/riscv-software-src/riscv-isa-sim.git "$SRC"
fi
cd "$SRC"
git fetch --quiet origin
git checkout --quiet "$SPIKE_COMMIT"
git submodule update --init --recursive --quiet
mkdir -p build && cd build
../configure --prefix="$PREFIX" >/dev/null
make -j"$(getconf _NPROCESSORS_ONLN)" >/dev/null
make install >/dev/null
echo "spike $SPIKE_COMMIT installed to $PREFIX/bin"
