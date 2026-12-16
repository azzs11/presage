#!/usr/bin/env bash
# Fetch the pinned TFLite Micro sources used as the requantization reference.
#   fetch-tflm.sh [dir] [head]
# With "head", fetch the default branch as it is now and print its commit.
set -euo pipefail
COMMIT=dfa2fe57c3cb6bb3460dac5e3d001176349ae8f1
DIR=${1:-build/tflm}
if [ "${2:-}" = head ]; then
  rm -rf "$DIR"
  git clone -q --filter=blob:none --no-checkout https://github.com/tensorflow/tflite-micro "$DIR"
  git -C "$DIR" sparse-checkout set tensorflow/lite
  git -C "$DIR" checkout -q
  git -C "$DIR" rev-parse HEAD
  exit 0
fi
if [ -d "$DIR/.git" ] && [ "$(git -C "$DIR" rev-parse HEAD)" = "$COMMIT" ]; then exit 0; fi
rm -rf "$DIR"
git clone -q --filter=blob:none --no-checkout https://github.com/tensorflow/tflite-micro "$DIR"
git -C "$DIR" sparse-checkout set tensorflow/lite
git -C "$DIR" checkout -q "$COMMIT"
