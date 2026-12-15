#!/usr/bin/env bash
# Fetch the pinned NN library sources whose requantization is checked in
# proofs/libs, proofs/espnn and the rqcheck examples.
set -euo pipefail
DIR=${1:-build/nnlibs}
fetch() { # name url commit path
  local d="$DIR/$1"
  if [ -d "$d/.git" ] && [ "$(git -C "$d" rev-parse HEAD)" = "$3" ]; then return; fi
  rm -rf "$d"
  git clone -q --filter=blob:none --no-checkout "$2" "$d"
  git -C "$d" sparse-checkout set $4
  git -C "$d" checkout -q "$3"
}
fetch muriscv-nn https://github.com/tum-ei-eda/muriscv-nn \
  dc4865c25bcd14adca40c8db53fa1336f5675405 Include
# The fix proposed upstream (tum-ei-eda/muriscv-nn#119).
fetch muriscv-nn-fix https://github.com/azzs11/muriscv-nn \
  c29025b26dc95d5db424aad2dafe7566216af403 Include
fetch nmsis https://github.com/Nuclei-Software/NMSIS \
  dc728b988b6562868d311a2e14b5d9f8ebbd26b0 "NMSIS/NN/Include NMSIS/DSP/Include"
fetch esp-nn https://github.com/espressif/esp-nn \
  52d274223e3df576a56d97846bb851ad4cd43633 "include src"
fetch cmsis-nn https://github.com/ARM-software/CMSIS-NN \
  f71cc0028b81cfc68e9251368e0fc35d62cf15ff Include
