#!/bin/sh
# Cross-compile 64-bit Windows barq.dll, barq.lib, and barq.exe from Linux or macOS.
# Needs zig on PATH or: python3 -m pip install ziglang
set -eu
cd "$(dirname "$0")/.."
mkdir -p build/windows windows
if command -v zig >/dev/null 2>&1; then
  ZIG_CXX="zig c++"
else
  ZIG_CXX="python3 -m ziglang c++"
fi
COMMON_FLAGS="-target x86_64-windows-gnu -march=x86_64_v3 -O3 -std=c++17 -D_LIBCPP_ENABLE_CXX17_REMOVED_FEATURES -Icpp/include"
$ZIG_CXX $COMMON_FLAGS -DBARQ_EXPORTS -DTASHKEEL_EXPORTS -c cpp/src/diacritizer.cpp -o build/windows/diacritizer.obj
$ZIG_CXX $COMMON_FLAGS -shared -DBARQ_EXPORTS -DTASHKEEL_EXPORTS \
  build/windows/diacritizer.obj cpp/src/c_api.cpp \
  -Wl,--out-implib,windows/barq.lib -o windows/barq.dll
$ZIG_CXX $COMMON_FLAGS \
  build/windows/diacritizer.obj cpp/src/cli.cpp -lshell32 -o windows/barq.exe
echo "Built Windows: windows/barq.dll, windows/barq.lib, windows/barq.exe"
