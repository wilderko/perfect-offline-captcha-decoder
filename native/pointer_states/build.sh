#!/usr/bin/env bash
# Build pointer_states against the pinned llama.cpp release into ./build.
# Needs cmake and a C++17 compiler.  On Linux with GPU offload also: glslc libvulkan-dev
# and pass GGML_VULKAN=ON.
set -euo pipefail
LLAMA_CPP_TAG=b12819
here="$(cd "$(dirname "$0")" && pwd)"
out="$here/build"
src="$out/llama.cpp-$LLAMA_CPP_TAG"
mkdir -p "$out"
if [ ! -d "$src" ]; then
  curl -fsSL "https://github.com/ggml-org/llama.cpp/archive/refs/tags/$LLAMA_CPP_TAG.tar.gz" | tar -xz -C "$out"
fi
cmake -S "$here" -B "$out/cmake" -DCMAKE_BUILD_TYPE=Release -DLLAMA_CPP_SRC="$src" -DGGML_VULKAN="${GGML_VULKAN:-OFF}"
cmake --build "$out/cmake" --target pointer_states -j "$(nproc 2>/dev/null || sysctl -n hw.ncpu)"
cp "$out/cmake/pointer_states" "$out/pointer_states${EXE_SUFFIX:-}"
echo "$out/pointer_states (llama.cpp $LLAMA_CPP_TAG)"
