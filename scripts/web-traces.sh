#!/usr/bin/env bash
# Record the pipeline traces shown by the web view: runs every test program on the
# pipelined core with its trace port (TraceSpec, which also checks each trace against
# RVFI), then copies the traces to web/traces. Serve with: python3 -m http.server -d web
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
sbt -batch "testOnly presage.core.TraceSpec"
rm -rf web/traces
mkdir -p web/traces
cp build/web/traces/*.json web/traces/
ls web/traces
