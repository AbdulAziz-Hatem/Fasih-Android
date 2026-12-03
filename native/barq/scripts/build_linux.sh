#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cmake -B build_linux -DCMAKE_BUILD_TYPE=Release
cmake --build build_linux -j"$(nproc)"
mkdir -p linux
cp -f build_linux/libbarq.so linux/libbarq.so
cp -f build_linux/barq linux/barq
if command -v strip >/dev/null 2>&1; then
  strip --strip-unneeded linux/libbarq.so
  strip --strip-unneeded linux/barq
fi
echo "Built Linux: linux/libbarq.so and linux/barq"
